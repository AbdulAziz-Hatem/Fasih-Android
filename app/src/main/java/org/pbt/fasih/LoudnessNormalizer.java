package org.pbt.fasih;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Brings every voice to the same loudness, the level of mainstream speech engines.
 *
 * <p>RHVoice voices are recorded and trained quietly (about -26 LUFS) and each at its own level.
 * Each voice gets a fixed gain: a provisional one at first, then the exact one measured
 * (ITU-R BS.1770 integrated loudness) over its first {@link #MEASURE_SECONDS} seconds of real
 * speech, saved per voice and version. The gain is static, so speech keeps its natural dynamics;
 * a {@link PeakLimiter} after it keeps peaks below -1 dBFS.
 */
public final class LoudnessNormalizer {

    /** Target loudness of normal speech, in LUFS. */
    public static final double TARGET_LUFS = -15.5;  // lands near -16 LUFS once the limiter has worked
    /** Extra level of "boost volume" (target -11 LUFS). */
    public static final double BOOST_DB = 5.0;
    /** Gain used until a voice has been measured: typical RHVoice voices are near -25.5 LUFS. */
    private static final double PROVISIONAL_GAIN_DB = 9.5;
    private static final double MAX_GAIN_DB = 18.0;
    private static final double MIN_GAIN_DB = -6.0;
    private static final double MEASURE_SECONDS = 30.0;

    private static final String PREFS = "fasih_loudness";
    private static final ConcurrentHashMap<String, Double> GAINS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, LoudnessMeter> METERS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Boolean> MEASURED = new ConcurrentHashMap<>();

    private LoudnessNormalizer() {
    }

    /** Linear gain for {@code voice}, including boost when asked. */
    public static double linearGain(Context context, String voice, boolean boost) {
        double db = gainDb(context, voice) + (boost ? BOOST_DB : 0.0);
        return Math.pow(10.0, db / 20.0);
    }

    private static double gainDb(Context context, String voice) {
        String key = key(context, voice);
        Double cached = GAINS.get(key);
        if (cached != null) {
            return cached;
        }
        double gain = PROVISIONAL_GAIN_DB;
        if (context != null) {
            try {
                SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                if (prefs.contains(key)) {
                    gain = prefs.getFloat(key, (float) PROVISIONAL_GAIN_DB);
                }
            } catch (Throwable ignored) {
            }
        }
        GAINS.put(key, gain);
        return gain;
    }

    /** True while the voice still has no measured gain (its speech should be fed to {@link #measure}). */
    public static boolean needsMeasurement(Context context, String voice) {
        if (context == null || voice == null) {
            return false;
        }
        String key = key(context, voice);
        Boolean known = MEASURED.get(key);
        if (known == null) {
            try {
                known = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(key);
            } catch (Throwable t) {
                known = true;
            }
            MEASURED.put(key, known);
        }
        return !known;
    }

    /**
     * Feeds raw engine audio of {@code voice} (before any gain). When enough speech has been heard,
     * the exact gain is computed and saved; later utterances use it.
     */
    public static void measure(Context context, String voice, short[] samples, int sampleRate) {
        if (context == null || voice == null || samples == null || samples.length == 0) {
            return;
        }
        String key = key(context, voice);
        LoudnessMeter meter = METERS.get(key);
        if (meter == null || meter.sampleRate() != sampleRate) {
            meter = new LoudnessMeter(sampleRate);
            METERS.put(key, meter);
        }
        meter.process(samples);
        if (meter.measuredSeconds() < MEASURE_SECONDS) {
            return;
        }
        double lufs = meter.integratedLoudness();
        METERS.remove(key);
        if (Double.isNaN(lufs) || Double.isInfinite(lufs)) {
            return;
        }
        double gain = Math.max(MIN_GAIN_DB, Math.min(MAX_GAIN_DB, TARGET_LUFS - lufs));
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat(key, (float) gain).apply();
        } catch (Throwable ignored) {
        }
        GAINS.put(key, gain);
        MEASURED.put(key, true);
    }

    private static final ConcurrentHashMap<String, String> KEYS = new ConcurrentHashMap<>();
    private static volatile long keysBuiltAt;

    /** Voice name plus installed version, so an updated voice is measured again (cached for a minute). */
    private static String key(Context context, String voice) {
        long now = System.currentTimeMillis();
        if (now - keysBuiltAt > 60000L) {
            KEYS.clear();
            keysBuiltAt = now;
        }
        String cached = KEYS.get(voice);
        if (cached != null) {
            return cached;
        }
        String version = "";
        try {
            version = VoiceVersionHelper.getInstalledVersionStringById(context, voice);
        } catch (Throwable ignored) {
        }
        String key = voice.toLowerCase(Locale.ROOT) + "@" + (version == null ? "" : version);
        KEYS.put(voice, key);
        return key;
    }
}

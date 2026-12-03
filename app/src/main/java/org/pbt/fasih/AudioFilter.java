package org.pbt.fasih;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

/**
 * Per-utterance audio chain: volume boost / high-pass filtering
 * ({@link PcmProcessor}) followed by optional resampling to 48 kHz
 * ({@link StreamingPcmResampler}).
 *
 * When "separate secondary settings" is on, the secondary (non-Arabic) voice
 * gets its own boost, high-pass and 48 kHz settings. The voice that is
 * currently speaking is published in {@link #activeVoice}.
 */
public final class AudioFilter {
    private static final int OUTPUT_RATE_48K = 48000;
    private static final int GAIN_NORMAL = 50;

    /** Name of the voice currently being synthesised (set by the service). */
    public static volatile String activeVoice;

    private final PcmProcessor processor;
    private final PcmProcessor secProcessor;
    private final StreamingPcmResampler resampler;
    private final boolean separateSecondary;
    private final boolean use48khz;
    private final boolean boostPrimary;
    private final boolean boostSecondary;

    /** Whether "boost volume" is on for {@code voice} (the secondary voice may have its own switch). */
    public boolean isBoosted(String voice) {
        return voice != null && !BilingualHelper.isArabicVoice(voice) ? boostSecondary : boostPrimary;
    }

    public AudioFilter(Context context, int sampleRate) {
        boolean boostVolume = false;
        int highPass = 0;
        boolean wants48khz = false;
        boolean separate = false;
        boolean secBoostVolume = false;
        int secHighPass = 0;
        boolean secWants48khz = false;
        if (context != null) {
            try {
                SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
                boostVolume = prefs.getBoolean("boost_volume", false);
                highPass = prefs.getInt("high_pass_filter", 0);
                wants48khz = prefs.getBoolean("use_48khz", false);
                separate = prefs.getBoolean("separate_secondary_settings", false);
                secBoostVolume = prefs.getBoolean("sec_boost_volume", false);
                secHighPass = prefs.getInt("sec_high_pass_filter", 0);
                secWants48khz = prefs.getBoolean("sec_use_48khz", false);
            } catch (Throwable ignored) {
                // Keep the defaults for whatever could not be read.
            }
        }
        this.separateSecondary = separate;
        // Volume boost is part of loudness normalization (Player); these only filter.
        this.boostPrimary = boostVolume;
        this.boostSecondary = separate ? secBoostVolume : boostVolume;
        this.processor = new PcmProcessor(sampleRate, 1, GAIN_NORMAL, highPass);
        this.secProcessor = new PcmProcessor(sampleRate, 1, GAIN_NORMAL, secHighPass);

        String voice = activeVoice;
        if (separate && voice != null && !BilingualHelper.isArabicVoice(voice)) {
            wants48khz = secWants48khz;
        }
        this.use48khz = wants48khz;
        this.resampler = wants48khz
                ? new StreamingPcmResampler(sampleRate, 1, OUTPUT_RATE_48K, 1)
                : null;
    }

    public short[] finish() {
        if (!use48khz || resampler == null) {
            return new short[0];
        }
        return resampler.finish();
    }

    public int getEffectiveSampleRate(int sampleRate) {
        return use48khz ? OUTPUT_RATE_48K : sampleRate;
    }

    public boolean is48khz() {
        return use48khz;
    }

    public short[] process(short[] samples) {
        return process(samples, activeVoice);
    }

    public short[] process(short[] samples, String voice) {
        if (samples == null || samples.length == 0) {
            return samples;
        }
        boolean secondary = separateSecondary && voice != null && !BilingualHelper.isArabicVoice(voice);
        short[] out = (secondary ? secProcessor : processor).process(samples);
        if (use48khz && resampler != null) {
            return resampler.process(out);
        }
        return out;
    }
}

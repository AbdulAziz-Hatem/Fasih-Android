package org.pbt.fasih;

import android.content.Context;
import android.os.Process;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Text clean-up before synthesis (invisible characters, decorative symbols, divider lines),
 * fixes for numbers the diacritizer gets wrong, and voice warm-up so the first sentence spoken
 * with a voice is not delayed by loading it.
 */
public final class ArabicSymbolHelper {
    private static final String DIGITS = "0-9\\u0660-\\u0669\\u06F0-\\u06F9";
    private static final Pattern PAT_INVISIBLE = Pattern.compile("[\\u00AD\\u061C\\u200B\\u200C\\u200E\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]+");
    private static final Pattern PAT_WEIRD_SPACES = Pattern.compile("[\\u00A0\\u2000-\\u200A\\u202F\\u205F\\u3000]+");
    private static final Pattern PAT_DECORATIVE = Pattern.compile("[~\\u301C\\uFF5E\\u0640\\uFD3E\\uFD3F\\u06DD\\u06DE\\u06E9^`|\\u00A6\\u2022\\u2023\\u2043\\u204C\\u204D\\u2219\\u2500-\\u25FF\\u2605\\u2606\\u2610-\\u2612\\u2720-\\u2757\\u2765-\\u2767\\u2794-\\u27BE]");
    private static final Pattern PAT_DIVIDER_RUNS = Pattern.compile("(?:[-=*#_\\\\<>]{3,}|/{3,}|\\.{4,})");
    private static final Pattern PAT_EDGE_UNDERSCORE = Pattern.compile("(?<!\\S)_+|_+(?!\\S)");
    private static final Pattern PAT_LEADING_PLUS = Pattern.compile("(?<![\\p{L}\\p{N}_+])\\+\\s*(?=[0-9\\u0660-\\u0669\\u06F0-\\u06F9])");
    private static final Pattern PAT_STRAY_ZWJ_VS = Pattern.compile("[\\u200C\\u200D\\uFE0E\\uFE0F]+");
    private static final Pattern PAT_MULTI_SPACE = Pattern.compile("[ \\t]{2,}");
    private static final Pattern PAT_LEAD_BOUNDARY_PUNCT = Pattern.compile("^[\\s,\\u060C;\\u061B:]+|^(?:[.!?\\u061F]+)(?:\\s+|$)");
    private static final Pattern PAT_WAAHID_DIAC = Pattern.compile("(?<=^|[^\\p{L}])\\u0648[\\u064B-\\u065F\\u0670]*(?:\\u0627[\\u064B-\\u065F\\u0670]+\\u062D([\\u064B-\\u065F\\u0670]*)|[\\u0623\\u0625][\\u064B-\\u065F\\u0670]*\\u062D\\u0650)\\u062F");
    private static final Pattern PAT_ITHN_DIAC = Pattern.compile("(?<=^|[^\\p{L}])[\\u0627\\u0623\\u0625][\\u064B-\\u065F\\u0670]*\\u062B[\\u064B-\\u065F\\u0670]*\\u0646([\\u064B-\\u065F\\u0670]*(?:\\u0627[\\u064B-\\u065F\\u0670]*\\u0646|\\u062A[\\u064B-\\u065F\\u0670]*\\u0627[\\u064B-\\u065F\\u0670]*\\u0646|\\u0627|\\u062A[\\u064B-\\u065F\\u0670]*\\u0627)(?![\\p{L}]))");
    private static final String[] DIGIT_WORDS = {"صِفْر", "وَاحِد", "إِثْنَان", "ثَلَاثَة", "أَرْبَعَة", "خَمْسَة", "سِتَّة", "سَبْعَة", "ثَمَانِيَة", "تِسْعَة"};

    private static final Object WARM_LOCK = new Object();
    /** Voices already loaded once, per engine instance. */
    private static final Map<TTSEngine, Set<String>> WARMED_VOICES = new WeakHashMap<>();
    private static final AtomicBoolean PREWARM_RUNNING = new AtomicBoolean(false);
    /** A voice to warm up first; set by the service, taken by the warm-up thread. */
    private static volatile String pendingPriorityVoice = null;

    /** At most this many voices are warmed up per run, within this time. */
    private static final int MAX_VOICES_PER_RUN = 4;
    private static final long RUN_TIME_LIMIT_MS = 30000;
    /** A warm-up starts only after this long without any request (see RHVoiceService.quietForMs). */
    private static final long QUIET_BEFORE_WARMUP_MS = 1500;

    /** Throws the warm-up audio away. */
    private static final TTSClient DISCARD_CLIENT = new TTSClient() {
        @Override
        public boolean playSpeech(short[] samples) {
            return true;
        }

        @Override
        public boolean setSampleRate(int sampleRate) {
            return true;
        }
    };

    private ArabicSymbolHelper() {
    }

    public static boolean isPunctuationOnlyChunk(String text) {
        return EmojiPipelineHelper.isPunctuationOnlyChunk(text);
    }

    /** The Arabic name of a text that is one digit (Western, Arabic-Indic or Persian), else null. */
    public static String getSingleDigitName(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        String trimmed = cleanInvisible(text).trim();
        if (trimmed.length() != 1) {
            return null;
        }
        char c = trimmed.charAt(0);
        if (c >= '0' && c <= '9') {
            return DIGIT_WORDS[c - '0'];
        }
        if (c >= '\u0660' && c <= '\u0669') {
            return DIGIT_WORDS[c - '\u0660'];
        }
        if (c >= '\u06F0' && c <= '\u06F9') {
            return DIGIT_WORDS[c - '\u06F0'];
        }
        return null;
    }

    /** Drops commas, colons and sentence-end marks a chunk starts with. */
    public static String stripLeadingBoundaryPunctuation(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return PAT_LEAD_BOUNDARY_PUNCT.matcher(text).replaceFirst("");
    }

    /** Corrects the diacritics the diacritizer puts on "واحد" and "اثنان/اثنتان". */
    public static String fixPostDiacritizerNumbers(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        if (text.indexOf('\u062D') >= 0) {
            Matcher m = PAT_WAAHID_DIAC.matcher(text);
            StringBuffer out = new StringBuffer();
            while (m.find()) {
                String vowel = m.group(1) != null ? m.group(1) : "\u0650";
                m.appendReplacement(out, "وَاح" + Matcher.quoteReplacement(vowel) + "د");
            }
            m.appendTail(out);
            text = out.toString();
        }
        if (text.indexOf('\u062B') >= 0) {
            return PAT_ITHN_DIAC.matcher(text).replaceAll("إِثْن$1");
        }
        return text;
    }

    /** Removes invisible formatting characters and turns unusual spaces into ordinary ones. */
    public static String cleanInvisible(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return PAT_WEIRD_SPACES.matcher(PAT_INVISIBLE.matcher(text).replaceAll("")).replaceAll(" ");
    }

    /** Removes joiners and variation selectors left over after emoji handling. */
    public static String cleanPostEmoji(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return PAT_MULTI_SPACE.matcher(PAT_STRAY_ZWJ_VS.matcher(text).replaceAll("")).replaceAll(" ");
    }

    public static boolean containsLatin(String text) {
        if (text == null) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                return true;
            }
        }
        return false;
    }

    public static String preprocessContinuous(String text) {
        return preprocessContinuous(text, true);
    }

    /**
     * Clean-up for running text: invisible characters, tatweel, divider lines (-----, =====),
     * decorative symbols (emojis are kept), underscores at word edges, and optionally a "+" before
     * a number, which is read as "زائد".
     */
    public static String preprocessContinuous(String text, boolean readLeadingPlus) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String cleaned = cleanInvisible(text).replace("\u0640", "");
        cleaned = PAT_DIVIDER_RUNS.matcher(cleaned).replaceAll(" ");
        cleaned = EmojiPipelineHelper.stripDecorativePreservingEmojis(cleaned, PAT_DECORATIVE);
        cleaned = PAT_EDGE_UNDERSCORE.matcher(cleaned).replaceAll(" ");
        if (readLeadingPlus) {
            Matcher m = PAT_LEADING_PLUS.matcher(cleaned);
            if (m.find()) {
                cleaned = m.replaceAll(" زَائِدٌ ");
            }
        }
        return PAT_MULTI_SPACE.matcher(cleaned).replaceAll(" ");
    }

    // ---------------------------------------------------------------------------------------------
    // Voice warm-up
    // ---------------------------------------------------------------------------------------------

    private static String voiceKey(String voice) {
        return voice == null ? "" : voice.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isVoiceWarmed(TTSEngine engine, String voice) {
        String key = voiceKey(voice);
        if (engine == null || key.isEmpty()) {
            return false;
        }
        synchronized (WARM_LOCK) {
            Set<String> warmed = WARMED_VOICES.get(engine);
            return warmed != null && warmed.contains(key);
        }
    }

    private static void markVoiceWarmed(TTSEngine engine, String voice) {
        String key = voiceKey(voice);
        if (engine == null || key.isEmpty()) {
            return;
        }
        synchronized (WARM_LOCK) {
            Set<String> warmed = WARMED_VOICES.get(engine);
            if (warmed == null) {
                warmed = new HashSet<>();
                WARMED_VOICES.put(engine, warmed);
            }
            warmed.add(key);
        }
    }

    /** One letter in the voice's script: speaking it loads the voice. */
    private static String warmUpTextFor(TTSEngine engine, String voice) {
        try {
            List<VoiceInfo> voices = engine.getVoices();
            if (voices == null) {
                return "ا";
            }
            for (VoiceInfo info : voices) {
                if (info == null || !voice.equalsIgnoreCase(info.getName())) {
                    continue;
                }
                LanguageInfo language = info.getLanguage();
                if (language == null) {
                    return "ا";
                }
                String code = language.getAlpha2Code();
                if (code != null && !"ar".equalsIgnoreCase(code)) {
                    return "a";
                }
                String name = language.getName();
                return name == null || name.toLowerCase(Locale.ROOT).startsWith("arabic") ? "ا" : "a";
            }
            return "ا";
        } catch (Throwable t) {
            return "ا";
        }
    }

    /** Loads {@code voice} by speaking one silent letter; false when it was already loaded or failed. */
    public static boolean warmUpSingleVoice(TTSEngine engine, String voice) {
        if (engine == null || voice == null || voice.trim().isEmpty()) {
            return false;
        }
        String name = voice.trim();
        if (isVoiceWarmed(engine, name)) {
            return false;
        }
        try {
            SynthesisParameters params = new SynthesisParameters();
            params.setVoiceProfile(name);
            params.setRate(1.0);
            params.setPitch(1.0);
            params.setVolume(0.0);
            engine.speak(warmUpTextFor(engine, name), params, DISCARD_CLIENT);
            markVoiceWarmed(engine, name);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Loads the default primary and secondary voices. */
    public static void warmUpVoice(Context context, TTSEngine engine) {
        if (engine == null) {
            return;
        }
        try {
            String primary = VoiceSelectorHelper.resolveVoice(context, null);
            if (primary == null || primary.isEmpty()) {
                primary = "Zayd";
            }
            warmUpSingleVoice(engine, primary);
            String secondary = VoiceSelectorHelper.resolveSecondaryVoice(context);
            if (secondary != null && !secondary.isEmpty() && !secondary.equalsIgnoreCase(primary)) {
                warmUpSingleVoice(engine, secondary);
            }
        } catch (Throwable ignored) {
        }
    }

    /** {@code priorityVoice} (if any), then the default primary and secondary voices, not yet loaded. */
    public static List<String> getUnwarmedVoices(Context context, TTSEngine engine, String priorityVoice) {
        if (engine == null) {
            return Collections.emptyList();
        }
        Set<String> candidates = new LinkedHashSet<>();
        if (priorityVoice != null && !priorityVoice.trim().isEmpty()) {
            candidates.add(priorityVoice.trim());
        }
        if (context != null) {
            try {
                String primary = VoiceSelectorHelper.resolveVoice(context, null);
                if (primary != null && !primary.isEmpty()) {
                    candidates.add(primary);
                }
                String secondary = VoiceSelectorHelper.resolveSecondaryVoice(context);
                if (secondary != null && !secondary.isEmpty()) {
                    candidates.add(secondary);
                }
            } catch (Throwable ignored) {
            }
        }
        List<String> unwarmed = new ArrayList<>();
        for (String voice : candidates) {
            if (!isVoiceWarmed(engine, voice)) {
                unwarmed.add(voice);
            }
        }
        return unwarmed;
    }

    /**
     * Loads the voices that will be needed, one at a time, on a low-priority thread, borrowing the
     * engine only while nothing is being spoken. A voice passed while a run is active is warmed up
     * by that run or by a new run right after it.
     */
    public static void scheduleAllVoicesWarmup(final RHVoiceService service,
                                               final RHVoiceService.TtsManager ttsManager,
                                               String priorityVoice) {
        if (service == null || ttsManager == null) {
            return;
        }
        if (priorityVoice != null && !priorityVoice.trim().isEmpty()) {
            pendingPriorityVoice = priorityVoice.trim();
        }
        if (!PREWARM_RUNNING.compareAndSet(false, true)) {
            return;
        }
        Thread thread = new Thread(() -> {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            } catch (Throwable ignored) {
            }
            try {
                warmUpVoices(service, ttsManager);
            } catch (Throwable ignored) {
            } finally {
                PREWARM_RUNNING.set(false);
            }
            // A voice requested while this run was finishing gets a run of its own.
            String next = pendingPriorityVoice;
            if (next != null && ttsManager.isEngineReady()) {
                pendingPriorityVoice = null;
                scheduleAllVoicesWarmup(service, ttsManager, next);
            }
        }, "RHVoice-AllVoiceWarm");
        thread.setDaemon(true);
        thread.start();
    }

    private static void warmUpVoices(RHVoiceService service, RHVoiceService.TtsManager ttsManager)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + RUN_TIME_LIMIT_MS;
        Thread.sleep(500);
        int warmed = 0;
        while (System.currentTimeMillis() < deadline && warmed < MAX_VOICES_PER_RUN && ttsManager.isEngineReady()) {
            if (service.isSpeaking() || service.quietForMs() < QUIET_BEFORE_WARMUP_MS) {
                Thread.sleep(250);
                continue;
            }
            String priority = pendingPriorityVoice;
            pendingPriorityVoice = null;
            RHVoiceService.Tts tts = ttsManager.acquireForPrewarm();
            if (tts == null) {
                Thread.sleep(200);                       // the engine is busy or reloading
                continue;
            }
            List<String> unwarmed;
            try {
                unwarmed = getUnwarmedVoices(service, tts.engine, priority);
                if (!unwarmed.isEmpty()) {
                    warmUpSingleVoice(tts.engine, unwarmed.get(0));
                    warmed++;
                }
            } finally {
                ttsManager.release(tts);
            }
            if (unwarmed.isEmpty()) {
                return;
            }
            Thread.sleep(80);                            // let a waiting request take the engine
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Audio thread priority
    // ---------------------------------------------------------------------------------------------

    public static void boostAudioThread() {
        boostAudioThreadPriority();
    }

    /** Raises the calling thread to audio priority; returns its previous priority. */
    public static int boostAudioThreadPriority() {
        try {
            int previous = Process.getThreadPriority(Process.myTid());
            if (previous > Process.THREAD_PRIORITY_AUDIO) {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            }
            return previous;
        } catch (Throwable t) {
            return 0;
        }
    }

    public static void restoreThreadPriority(int priority) {
        if (priority != Process.THREAD_PRIORITY_AUDIO) {
            try {
                Process.setThreadPriority(priority);
            } catch (Throwable ignored) {
            }
        }
    }
}

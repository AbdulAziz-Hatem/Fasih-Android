package org.pbt.fasih;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeechService;
import android.speech.tts.Voice;
import android.util.Log;

import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ServiceLifecycleDispatcher;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import androidx.preference.PreferenceManager;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class RHVoiceService extends TextToSpeechService implements LifecycleOwner {

    public static final String KEY_PARAM_TEST_VOICE = "org.pbt.fasih.param_test_voice";
    public static final String ACTION_CHECK_DATA = "org.pbt.fasih.ACTION_CHECK_DATA";
    public static final String ACTION_CONFIG_CHANGE = "org.pbt.fasih.ACTION_CONFIG_CHANGE";

    private static final String TAG = "FasihTTS";

    /** Release the engine and the diacritizer after 30 minutes without speech. */
    private static final long IDLE_RELEASE_DELAY_MS = 30 * 60 * 1000;
    /** After the last client unbinds, release sooner (10 minutes). */
    private static final long UNBIND_RELEASE_DELAY_MS = 10 * 60 * 1000;

    private static final int ENGINE_SAMPLE_RATE = 24000;
    private static final String TATWEEL = "ـ";
    /** Pauses shorter than this are left to the natural gap between chunks. */
    private static final int MIN_INSERTED_PAUSE_MS = 23;
    /** Roughly what the gate/segment flush already adds between chunks. */
    private static final int PAUSE_OVERLAP_MS = 20;

    public static class Tts {
        public TTSEngine engine = null;
        public List<AndroidVoiceInfo> voices = new ArrayList<>();
        public Map<String, LanguageInfo> languageIndex = new HashMap<>();
        public Map<String, AndroidVoiceInfo> voiceIndex = new HashMap<>();

        public Tts() {
        }

        public Tts(Tts other, boolean passEngine) {
            this.voices = other.voices;
            this.languageIndex = other.languageIndex;
            this.voiceIndex = other.voiceIndex;
            if (!passEngine) {
                return;
            }
            this.engine = other.engine;
            other.engine = null;
        }
    }

    /**
     * Owns the single native engine. A synthesis request borrows it with
     * {@link #acquireForSynthesis()} and gives it back with {@link #release(Tts)}.
     * Voice pre-warming borrows it too ({@link #acquireForPrewarm()}); synthesis
     * waits for a running warm-up to hand the engine back.
     */
    public static class TtsManager {
        private Tts tts;
        private boolean done;
        private boolean warming;

        private void waitWhileWarmingLocked() {
            while (!done && warming) {
                try {
                    wait(50);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }

        public synchronized void reset(Tts newTts) {
            if (newTts == null) {
                throw new IllegalArgumentException();
            }
            if (tts != null && tts.engine != null) {
                tts.engine.shutdown();
            }
            tts = newTts;
        }

        public synchronized void destroy() {
            done = true;
            if (tts != null && tts.engine != null) {
                tts.engine.shutdown();
            }
            warming = false;
            tts = null;
            notifyAll();
        }

        public synchronized void unload() {
            if (tts != null && tts.engine != null) {
                try {
                    tts.engine.shutdown();
                } catch (Throwable ignored) {
                }
                tts.engine = null;
            }
            warming = false;
            notifyAll();
        }

        public synchronized boolean isEngineReady() {
            // While a warm-up holds the engine it is still "ready": it comes back shortly.
            return !done && tts != null && (tts.engine != null || warming) && !tts.voices.isEmpty();
        }

        public synchronized Tts acquireForSynthesis() {
            waitWhileWarmingLocked();
            if (done || tts == null || tts.engine == null || tts.voices.isEmpty()) {
                return null;
            }
            return new Tts(tts, true);
        }

        public synchronized Tts acquireForPrewarm() {
            if (done || tts == null || tts.engine == null || tts.voices.isEmpty()) {
                return null;
            }
            warming = true;
            return new Tts(tts, true);
        }

        public synchronized void release(Tts usedTts) {
            if (usedTts == null || usedTts.engine == null) {
                throw new IllegalArgumentException();
            }
            if (done || (tts != null && tts.engine != null)) {
                usedTts.engine.shutdown();
            } else {
                tts = new Tts(usedTts, true);
            }
            warming = false;
            notifyAll();
        }

        public synchronized Tts get() {
            if (tts == null) {
                return null;
            }
            return new Tts(tts, false);
        }
    }

    private final TtsManager ttsManager = new TtsManager();
    private volatile boolean speaking = false;
    private List<String> paths = new ArrayList<>();
    private Handler handler;
    private ArabicDiacritizer diacritizer;

    private final Object initLock = new Object();
    private volatile boolean isInitComplete = false;
    private volatile CountDownLatch initLatch = new CountDownLatch(1);

    private final Runnable idleReleaseRunnable = () ->
            new Thread(this::releaseIfIdle, "RHVoice-IdleRelease").start();

    /**
     * Prepares the next chunk while the current one is spoken. It runs at normal priority (not the
     * audio priority of the synthesis thread), so it never competes with the sound being produced.
     */
    private final ExecutorService prefetchExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT);
            } catch (Throwable ignored) {
            }
            r.run();
        }, "RHVoice-Prefetch");
        t.setDaemon(true);
        return t;
    });
    private volatile Future<?> currentPrefetchFuture = null;

    private final ServiceLifecycleDispatcher lifecycleDispatcher = new ServiceLifecycleDispatcher(this);

    private DictionaryManager.UserDict userDictionary;

    private final BroadcastReceiver configReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (userDictionary != null) {
                // Reloads only when the dictionary file actually changed.
                userDictionary.checkAndReload();
            }
            syncDiacritizerModel();
            if (ConsonantRepairHelper.shouldReloadEngine(RHVoiceService.this, intent)) {
                ConsonantRepairHelper.submitReload(RHVoiceService.this::reloadEngineAfterRepair);
            } else {
                kickVoiceWarmup(null);
            }
        }
    };

    private void releaseIfIdle() {
        synchronized (initLock) {
            if (speaking) {
                scheduleIdleRelease(IDLE_RELEASE_DELAY_MS);
                return;
            }
            Log.i(TAG, "Releasing TTS engine and diacritizer after the idle timeout to save RAM and battery");
            if (diacritizer != null) {
                diacritizer.release();
            }
            ttsManager.unload();
            isInitComplete = false;
            initLatch = new CountDownLatch(1);
        }
    }

    private void scheduleIdleRelease(long delayMs) {
        if (handler != null) {
            handler.removeCallbacks(idleReleaseRunnable);
            handler.postDelayed(idleReleaseRunnable, delayMs);
        }
    }

    private void cancelIdleRelease() {
        if (handler != null) {
            handler.removeCallbacks(idleReleaseRunnable);
        }
    }

    private boolean modelsReady() {
        return isInitComplete && ttsManager.isEngineReady() && diacritizer != null && diacritizer.isLoaded();
    }

    private void triggerModelPreload() {
        cancelIdleRelease();
        new Thread(() -> {
            ArabicSymbolHelper.boostAudioThread();
            synchronized (initLock) {
                if (modelsReady()) {
                    return;
                }
                long start = System.currentTimeMillis();
                try {
                    loadModelsLocked(true);
                    isInitComplete = true;
                    Log.i(TAG, "Models preloaded and warmed up in " + (System.currentTimeMillis() - start) + "ms");
                    initLatch.countDown();
                    kickVoiceWarmup(null);
                } catch (Throwable t) {
                    Log.e(TAG, "Preload failed", t);
                    initLatch.countDown();
                } finally {
                    scheduleIdleRelease(IDLE_RELEASE_DELAY_MS);
                }
            }
        }, "RHVoice-Preload").start();
    }

    /**
     * Loads everything speech needs, with {@link #initLock} held. The native engine (voices and
     * their warm-up) loads on a thread of its own while the dictionaries and the diacritizer load
     * here, so a cold start takes about as long as the slower of the two instead of their sum.
     *
     * @param warmUp also run the diacritizer once, so the first request does not pay for it
     */
    private void loadModelsLocked(boolean warmUp) {
        // Assets first: both the engine and the diacritizer read the copied files.
        AssetExtractor.copyAssets(getApplicationContext());
        Thread engineThread = null;
        if (!ttsManager.isEngineReady()) {
            engineThread = new Thread(() -> {
                ArabicSymbolHelper.boostAudioThread();
                initializeEngine();
            }, "RHVoice-EngineInit");
            engineThread.start();
        }
        try {
            DictionaryManager.loadDefault(getApplicationContext());
            if (warmUp) {
                DictionaryManager.initEmojiAsync(getApplicationContext());
            }
            if (diacritizer == null) {
                diacritizer = new ArabicDiacritizer(getApplicationContext());
            }
            if (warmUp) {
                if (diacritizer.load()) {
                    diacritizer.warmup();
                }
            } else if (!diacritizer.isLoaded()) {
                diacritizer.load();
            }
        } finally {
            joinUninterruptibly(engineThread);
        }
    }

    private static void joinUninterruptibly(Thread thread) {
        if (thread == null) {
            return;
        }
        boolean interrupted = false;
        while (thread.isAlive()) {
            try {
                thread.join();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void ensureModelsReadySynchronous() {
        synchronized (initLock) {
            if (modelsReady()) {
                return;
            }
            try {
                loadModelsLocked(false);
                isInitComplete = true;
            } catch (Throwable t) {
                Log.e(TAG, "ensureModelsReadySynchronous error", t);
            } finally {
                initLatch.countDown();
            }
            kickVoiceWarmup(null);
        }
    }

    /** Synthesis output: post filter, user audio filter, silence gate, then the callback. */
    public class Player implements TTSClient, SegmentFinishable {
        private final SynthesisCallback callback;
        private int sampleRate;
        private final AudioPostFilter postFilter = new AudioPostFilter();
        private final AudioFilter audioFilter;
        private final FasihAudioGate audioGate = new FasihAudioGate();
        private final PeakLimiter limiter = new PeakLimiter(ENGINE_SAMPLE_RATE);
        private String segmentVoice;
        private double segmentVolume = 1.0;
        /** Run once when the engine delivers the next audio (see {@link #runOnFirstSound}). */
        private Runnable firstSoundAction;

        // Reusable buffer to avoid GC pressure from per-call allocations.
        // Grown lazily on first use or when a larger buffer is needed.
        private ByteBuffer reusableBuffer;
        private byte[] reusableBytes;

        /** Runs {@code action} (on the synthesis thread) when the engine next delivers audio; null clears it. */
        void runOnFirstSound(Runnable action) {
            firstSoundAction = action;
        }

        public Player(SynthesisCallback callback) {
            this.callback = callback;
            this.audioFilter = new AudioFilter(getApplicationContext(), ENGINE_SAMPLE_RATE);
        }

        @Override
        public boolean setSampleRate(int sr) {
            if (sampleRate != 0) {
                return true;
            }
            sampleRate = audioFilter != null ? audioFilter.getEffectiveSampleRate(sr) : sr;
            postFilter.reset();
            audioGate.reset(sampleRate);
            callback.start(sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1);
            return true;
        }

        @Override
        public boolean playSpeech(short[] samples) {
            if (!speaking) {
                return false;
            }
            if (samples == null || samples.length == 0) {
                return true;
            }
            Runnable action = firstSoundAction;
            if (action != null) {
                firstSoundAction = null;
                action.run();
            }
            postFilter.process(samples);
            String voice = segmentVoice != null ? segmentVoice : AudioFilter.activeVoice;
            if (voice != null && LoudnessNormalizer.needsMeasurement(RHVoiceService.this, voice)) {
                LoudnessNormalizer.measure(RHVoiceService.this, voice, samples, ENGINE_SAMPLE_RATE);
            }
            boolean boost = audioFilter != null && audioFilter.isBoosted(voice);
            double gain = LoudnessNormalizer.linearGain(RHVoiceService.this, voice, boost) * segmentVolume;
            limiter.setGain(gain);
            audioGate.setInputGain(gain);
            return writeProcessed(limiter.process(samples), voice);
        }

        /** Same voice settings (high-pass, 48 kHz) and silence gate for every path to the output. */
        private boolean writeProcessed(short[] limited, String voice) {
            if (limited == null || limited.length == 0) {
                return true;
            }
            short[] filtered = audioFilter != null ? audioFilter.process(limited, voice) : limited;
            if (filtered == null || filtered.length == 0) {
                return true;
            }
            short[] gated = audioGate.processChunk(filtered);
            if (gated == null || gated.length == 0) {
                return true;
            }
            return writeOutput(gated);
        }

        @Override
        public void beginSegment(String voice, double volume) {
            segmentVoice = voice;
            segmentVolume = volume > 0.0 ? volume : 0.0;
        }

        /** Flushes the gate at a chunk boundary so an inserted pause follows real audio. */
        @Override
        public void finishSegment() {
            writeProcessed(limiter.flush(), segmentVoice);
            short[] tail = audioGate.finishChunk(false);
            if (tail != null && tail.length > 0) {
                writeOutput(tail);
            }
        }

        public void playSilenceMs(int ms) {
            if (ms <= 0 || !speaking || sampleRate <= 0) {
                return;
            }
            int frames = sampleRate * Math.min(ms, 1500) / 1000;
            if (frames > 0) {
                writeOutput(new short[frames]);
            }
        }

        public void finish() {
            writeProcessed(limiter.flush(), segmentVoice);
            if (audioFilter != null) {
                short[] rest = audioFilter.finish();
                if (rest != null && rest.length > 0) {
                    short[] gated = audioGate.processChunk(rest);
                    if (gated != null && gated.length > 0) {
                        writeOutput(gated);
                    }
                }
            }
            short[] tail = audioGate.finishChunk(true);
            if (tail != null && tail.length > 0) {
                writeOutput(tail);
            }
            PausePunctuationHelper.clearSession(this);
        }

        private boolean writeOutput(short[] samples) {
            if (!speaking) {
                return false;
            }
            if (samples == null || samples.length == 0) {
                return true;
            }
            int needed = samples.length * 2;
            if (reusableBuffer == null || reusableBuffer.capacity() < needed) {
                reusableBuffer = ByteBuffer.allocate(needed);
                reusableBuffer.order(ByteOrder.LITTLE_ENDIAN);
                reusableBytes = reusableBuffer.array();
            }
            reusableBuffer.clear();
            reusableBuffer.asShortBuffer().put(samples);
            final int size = callback.getMaxBufferSize();
            int offset = 0;
            while (offset < needed) {
                if (!speaking) {
                    return false;
                }
                int count = Math.min(size, needed - offset);
                if (callback.audioAvailable(reusableBytes, offset, count) != TextToSpeech.SUCCESS) {
                    return false;
                }
                offset += count;
            }
            return true;
        }
    }

    @Override
    public Lifecycle getLifecycle() {
        return lifecycleDispatcher.getLifecycle();
    }

    public boolean isSpeaking() {
        return speaking;
    }

    /** Uptime of the last start, end or stop of a request. */
    private volatile long lastRequestActivity;

    /**
     * How long no request has started, ended or been stopped. A background warm-up waits for a
     * quiet moment, so it does not take the engine between the quick requests of fast navigation
     * (loading a Premium voice can take a while, and the next request would wait for it).
     */
    public long quietForMs() {
        return android.os.SystemClock.uptimeMillis() - lastRequestActivity;
    }

    @Override
    public void onCreate() {
        userDictionary = new DictionaryManager.UserDict(this);
        LocalBroadcastManager.getInstance(this)
                .registerReceiver(configReceiver, new IntentFilter(ACTION_CONFIG_CHANGE));
        diacritizer = new ArabicDiacritizer(this);
        handler = new Handler(Looper.getMainLooper());
        lifecycleDispatcher.onServicePreSuperOnCreate();

        paths = VoiceCatalog.buildDynamicResourcePaths(this);

        super.onCreate();

        // Start preloading models immediately in background:
        triggerModelPreload();
    }

    private void initializeEngine() {
        if (ttsManager.isEngineReady()) {
            return;
        }
        AssetExtractor.copyAssets(this);
        paths = VoiceCatalog.buildDynamicResourcePaths(this);
        Tts tts = new Tts();
        try {
            tts.engine = new TTSEngine("", Config.getDir(this).getAbsolutePath(), paths, "", CoreLogger.instance);
            List<VoiceInfo> engineVoices = tts.engine.getVoices();
            if (engineVoices.isEmpty()) {
                Log.e(TAG, "No voices found");
                CrashReporter.reportProblem(this, "RHVoiceService.initialize", "No voices found in paths " + paths);
                tts.engine.shutdown();
                return;
            }
            for (VoiceInfo engineVoice : engineVoices) {
                AndroidVoiceInfo nextVoice = new AndroidVoiceInfo(engineVoice);
                tts.voices.add(nextVoice);
                tts.voiceIndex.put(nextVoice.getName().toLowerCase(), nextVoice);
                LanguageInfo engineLanguage = engineVoice.getLanguage();
                tts.languageIndex.put(engineLanguage.getAlpha3Code(), engineLanguage);
            }
            ArabicSymbolHelper.warmUpVoice(this, tts.engine);
            ttsManager.reset(tts);
        } catch (Throwable e) {
            Log.e(TAG, "Engine init failed", e);
            CrashReporter.captureError(this, "RHVoiceService.initializeEngine", e);
        }
    }

    /** Pre-warms the installed voices (or just {@code voiceName}) in the background. */
    public void kickVoiceWarmup(String voiceName) {
        ArabicSymbolHelper.scheduleAllVoicesWarmup(this, ttsManager, voiceName);
    }

    /** Called after the consonant-repair patch changed voice data on disk. */
    public void reloadEngineAfterRepair() {
        boolean reloaded;
        synchronized (initLock) {
            Context context = getApplicationContext();
            if (context == null) {
                context = this;
            }
            ConsonantRepairHelper.syncIfNeeded(context);
            reloaded = isInitComplete;
            if (reloaded) {
                ttsManager.unload();
                initializeEngine();
            }
        }
        if (reloaded) {
            kickVoiceWarmup(null);
        }
    }

    /** Loads the diacritizer again if the selected model changed and it was released. */
    public void syncDiacritizerModel() {
        if (diacritizer == null || diacritizer.isLoaded()) {
            return;
        }
        triggerModelPreload();
    }

    public String diacritizeArabicChunk(String text) {
        return FasihPrepHelper.diacritizeChunk(this, diacritizer, text);
    }

    @Override
    public IBinder onBind(Intent intent) {
        cancelIdleRelease();
        triggerModelPreload();
        lifecycleDispatcher.onServicePreSuperOnBind();
        return super.onBind(intent);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        scheduleIdleRelease(UNBIND_RELEASE_DELAY_MS);
        return super.onUnbind(intent);
    }

    @Override
    public void onStart(Intent intent, int startId) {
        lifecycleDispatcher.onServicePreSuperOnStart();
        super.onStart(intent, startId);
    }

    @Override
    public void onDestroy() {
        cancelIdleRelease();
        try {
            LocalBroadcastManager.getInstance(this).unregisterReceiver(configReceiver);
        } catch (Exception ignored) {
        }
        if (diacritizer != null) {
            diacritizer.release();
            diacritizer = null;
        }
        prefetchExecutor.shutdownNow();
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }
        ttsManager.destroy();
        lifecycleDispatcher.onServicePreSuperOnDestroy();
        super.onDestroy();
    }

    @Override
    protected String[] onGetLanguage() {
        // Some devices have locales without an ISO-3 code; never throw here.
        return FasihCache.safeLanguage(Locale.getDefault());
    }

    @Override
    public String onGetDefaultVoiceNameFor(String lang, String country, String variant) {
        // Under the name the voice has in onGetVoices(), so TextToSpeech.getVoice() finds it.
        return VoiceCatalog.systemNameOf(this, VoiceSelectorHelper.getDefaultPrimaryVoice(this));
    }

    @Override
    public List<Voice> onGetVoices() {
        return VoiceCatalog.buildAndroidTtsVoices(this);
    }

    @Override
    public int onIsValidVoiceName(String voiceName) {
        return VoiceCatalog.isValidInstalledVoiceName(this, voiceName);
    }

    @Override
    public int onLoadVoice(String voiceName) {
        // setVoice() from another app loads its own choice; setLanguage() loads the default.
        // Neither changes the user's default voice.
        VoiceSelectorHelper.recordLoadedVoice(this, voiceName);
        kickVoiceWarmup(VoiceSelectorHelper.resolveVoice(this, voiceName));
        return TextToSpeech.SUCCESS;
    }

    @Override
    protected int onIsLanguageAvailable(String language, String country, String variant) {
        // Fasih reads every language: Arabic natively, the rest through the secondary voice.
        return TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE;
    }

    @Override
    protected int onLoadLanguage(String language, String country, String variant) {
        return onIsLanguageAvailable(language, country, variant);
    }

    @Override
    protected void onStop() {
        speaking = false;
        lastRequestActivity = android.os.SystemClock.uptimeMillis();
        SpeechRequests.stopAll();
        Future<?> f = currentPrefetchFuture;
        if (f != null) {
            f.cancel(true);
            currentPrefetchFuture = null;
        }
    }

    private static boolean isPunctuationOnly(String text) {
        return EmojiPipelineHelper.isPunctuationOnly(text);
    }

    private static final java.util.regex.Pattern SSML_TAG = java.util.regex.Pattern.compile("<[^>]*>");

    /** SSML from another app: an XML prolog or a speak element, or prosody tags in plain text. */
    static boolean isSsml(String text) {
        if (text == null) {
            return false;
        }
        String head = text.trim();
        return head.startsWith("<?xml") || head.startsWith("<speak")
                || text.contains("<prosody") || text.contains("</prosody>");
    }

    /**
     * Prepares only the text between the tags; tags and their attributes (rate="150%",
     * time="500ms") reach the engine exactly as the app wrote them.
     */
    private String processSsmlText(String ssml) {
        java.util.regex.Matcher tag = SSML_TAG.matcher(ssml);
        StringBuilder out = new StringBuilder(ssml.length() + 64);
        int pos = 0;
        while (tag.find()) {
            out.append(processSsmlTextNode(ssml.substring(pos, tag.start())));
            out.append(tag.group());
            pos = tag.end();
        }
        out.append(processSsmlTextNode(ssml.substring(pos)));
        return out.toString();
    }

    private String processSsmlTextNode(String node) {
        if (node.trim().isEmpty()) {
            return node;
        }
        String processed = processArabicText(node, false);
        return processed != null ? processed : node;
    }

    private String processArabicText(String text) {
        return processArabicText(text, false);
    }

    /**
     * A lone Arabic letter that a screen reader sends wrapped in punctuation, invisible marks or
     * SSML while echoing typed or deleted characters ("ل،", "\u200Fل", "ﻝ", a prosody tag) is read
     * by its name, as while exploring the keyboard: the request becomes the letter itself, or in
     * SSML the letter is replaced by its name.
     */
    private String nameLoneLetter(String text, boolean ssml) {
        if (!ssml && text.length() == 1 && ArabicTextNormalizer.foldedLetter(text, 0) == null) {
            return text;
        }
        int index = ArabicTextNormalizer.loneLetterIndex(text, ssml);
        if (index < 0) {
            return text;
        }
        String letter = ArabicTextNormalizer.foldedLetter(text, index);
        if (letter == null || !ssml) {
            return letter != null ? letter : text;
        }
        String name = processArabicText(letter, true);
        if (name == null || name.trim().isEmpty()) {
            return text;
        }
        int end = index + Character.charCount(text.codePointAt(index));
        return text.substring(0, index) + name + text.substring(end);
    }

    private String processArabicText(String text, boolean isSingleCharRequest) {
        VoiceCustomizationHelper.syncSettings(this);
        if (text == null) {
            return null;
        }

        if (isSingleCharRequest && !UserDictEngine.isSinglePlaceholder(text)) {
            String digit = ArabicSymbolHelper.getSingleDigitName(text);
            if (digit != null) {
                return digit;
            }
            String single = ArabicTextNormalizer.getSingleCharName(text);
            if (single != null && !single.isEmpty()) {
                String symbol = EmojiPipelineHelper.maybeDiacritizeSingleSymbol(this, single);
                if (symbol != null) {
                    return symbol;
                }
                return FasihPrepHelper.markWasl(FasihPrepHelper.pausalEnding(FasihPrepHelper.alifFatha(single)));
            }
        }

        if (text.trim().isEmpty()) {
            return text;
        }

        boolean tracked = PausePunctuationHelper.enterChunkTracked(text);
        try {
            if (!isSingleCharRequest) {
                text = ArabicSymbolHelper.cleanInvisible(text);
            }
            boolean bilingual = PreferenceManager.getDefaultSharedPreferences(getApplicationContext())
                    .getBoolean("use_bilingual", true);
            ArabicTextNormalizer.useBilingual = bilingual;
            if (bilingual) {
                return BilingualHelper.processMixed(this, text);
            }
            return FasihPrepHelper.processSingleFallback(this, diacritizer, text, isSingleCharRequest);
        } finally {
            PausePunctuationHelper.exitChunk(tracked);
        }
    }

    /** Preprocesses one chunk (on the synthesis thread for the first chunk, else on the prefetch thread). */
    private String prefetchChunk(String chunk, int contextScript) {
        BilingualSegmenter.setContextScript(contextScript);
        try {
            String processed = processArabicText(chunk, false);
            return processed != null ? processed.replace(TATWEEL, "") : null;
        } catch (Exception e) {
            return chunk.replace(TATWEEL, "");
        } finally {
            BilingualSegmenter.clearContextScript();
        }
    }

    /**
     * For each chunk, the language a letterless chunk (a number alone on its line) should take:
     * the language of the chunk before it, else of the chunk after it, else of the phone.
     */
    private static int[] contextScripts(List<String> chunks) {
        int[] scripts = new int[chunks.size()];
        int deviceScript = "ar".equals(java.util.Locale.getDefault().getLanguage())
                ? BilingualSegmenter.SCRIPT_ARABIC : BilingualSegmenter.SCRIPT_SECONDARY;
        int previous = 0;
        for (int i = 0; i < chunks.size(); i++) {
            int own = BilingualSegmenter.lastLetterScript(chunks.get(i));
            if (own != 0) {
                scripts[i] = BilingualSegmenter.firstLetterScript(chunks.get(i));
                previous = own;
                continue;
            }
            int context = previous;
            for (int j = i + 1; context == 0 && j < chunks.size(); j++) {
                context = BilingualSegmenter.firstLetterScript(chunks.get(j));
            }
            scripts[i] = context != 0 ? context : deviceScript;
        }
        return scripts;
    }

    private static int readPercentPref(SharedPreferences prefs, String key) {
        // Older builds stored these as strings, newer ones as ints.
        try {
            return Integer.parseInt(prefs.getString(key, "100"));
        } catch (Exception e) {
            try {
                return prefs.getInt(key, 100);
            } catch (Exception ignored) {
                return 100;
            }
        }
    }

    @Override
    protected void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
        SpeechRequests.bind(SpeechRequests.current());
        try {
            synthesize(request, callback);
        } finally {
            SpeechRequests.unbind();
        }
    }

    private void synthesize(SynthesisRequest request, SynthesisCallback callback) {
        lastRequestActivity = android.os.SystemClock.uptimeMillis();
        ArabicSymbolHelper.boostAudioThread();
        cancelIdleRelease();
        if (!isInitComplete || !ttsManager.isEngineReady()) {
            // Do not block on the preload latch: ensureModelsReadySynchronous()
            // takes the init lock and so waits for a running preload anyway.
            if (!ttsManager.isEngineReady() || diacritizer == null || !diacritizer.isLoaded()) {
                ensureModelsReadySynchronous();
            }
        }

        Tts tts = ttsManager.acquireForSynthesis();
        if (tts == null) {
            Log.e(TAG, "Engine not ready");
            callback.error();
            return;
        }
        try {
            speaking = true;
            String rawText = request.getText();
            // A non-Arabic voice chosen by the calling app reads the whole text on its own.
            String directVoice = VoiceSelectorHelper.requestedSecondaryVoice(this, request.getVoiceName());
            if (rawText != null) {
                // Decorated letters (𝐇𝐞𝐥𝐥𝐨, Ⓐ, ᴀʙᴄ...) become plain before anything else reads them.
                rawText = DecoratedTextNormalizer.normalize(rawText);
                if (userDictionary != null) {
                    rawText = userDictionary.applyReplacements(rawText);
                }
                rawText = DictionaryManager.applyDefaultRulesProtected(rawText);
            }

            final SynthesisParameters params = new SynthesisParameters();
            String requestVoice = VoiceSelectorHelper.resolveVoice(this, request.getVoiceName());
            VoiceSelectorHelper.setRequestPrimaryVoice(
                    requestVoice.equalsIgnoreCase(VoiceSelectorHelper.getDefaultPrimaryVoice(this)) ? null : requestVoice);
            params.setVoiceProfile(requestVoice);

            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(getApplicationContext());
            double appRate = readPercentPref(prefs, "language.ara.rate") / 100.0;
            double appPitch = readPercentPref(prefs, "language.ara.pitch") / 100.0;
            double appVolume = readPercentPref(prefs, "language.ara.volume") / 100.0;

            double requestRate = extractRequestRate(request, request.getSpeechRate());
            double requestPitch = extractRequestPitch(request, request.getPitch());
            BilingualHelper.lastRequestRate = requestRate;
            BilingualHelper.lastRequestPitch = requestPitch;
            double requestVolume = extractRequestVolume(request);

            VoiceCustomizationHelper.syncSettings(this);
            double rate = VoiceCustomizationHelper.calculatePrimaryRate(this, appRate, requestRate);
            double pitch = VoiceCustomizationHelper.calculatePrimaryPitch(this, appPitch, requestPitch);
            double volume = appVolume * requestVolume;
            if (volume < 0.0) {
                volume = 0.0;
            }
            if (volume > 4.0) {
                volume = 4.0;
            }
            params.setRate(rate);
            params.setPitch(pitch);
            params.setVolume(volume);

            boolean isSsml = isSsml(rawText);
            if (isSsml) {
                params.setSSMLMode(true);
            }
            if (directVoice == null && rawText != null) {
                rawText = nameLoneLetter(rawText, isSsml);
            }
            if (directVoice != null) {
                if (!isSsml && rawText != null) {
                    rawText = PhoneNumberHelper.restore(PhoneNumberHelper.apply(this, rawText));
                }
                Player player = new Player(callback);
                player.setSampleRate(ENGINE_SAMPLE_RATE);
                BilingualHelper.speakPrepared(this, tts.engine, player,
                        BilingualHelper.prepareDirect(this, rawText, directVoice, params), params);
                player.finish();
                callback.done();
                return;
            }
            // Symbols and punctuation are read at the chosen punctuation level;
            // a single typed character keeps its own reading below.
            if (!isSsml && rawText != null && rawText.trim().length() > 1) {
                // Phone numbers first: their "+", "-" and brackets must not be read as symbols.
                rawText = PhoneNumberHelper.apply(this, rawText);
                rawText = SymbolReadingHelper.apply(this, rawText);
                rawText = PhoneNumberHelper.restore(rawText);
            }

            Player player = new Player(callback);
            player.setSampleRate(ENGINE_SAMPLE_RATE);

            if (!VoiceManagerHelper.tryHandleTestVoice(this, request, tts.engine, player, params)) {
                boolean isSingleChar = rawText != null
                        && (rawText.length() == 1
                            || rawText.trim().length() == 1
                            || rawText.trim().isEmpty()
                            || ArabicTextNormalizer.getSingleCharName(rawText) != null)
                        && !EmojiPipelineHelper.shouldBypassSingleCharForCustomEmojiVoice(this, rawText);

                if (isSsml || (rawText != null && isSingleChar)) {
                    String text = rawText;
                    try {
                        text = isSsml ? processSsmlText(rawText) : processArabicText(rawText, isSingleChar);
                    } catch (Exception e) {
                        Log.e(TAG, "Preprocessing failed", e);
                    }
                    if (text != null) {
                        text = text.replace(TATWEEL, "");
                    }
                    LongTextSafetyHelper.synthesizeSafely(this, tts.engine, player, text, params);
                } else if (rawText != null) {
                    speakChunks(tts, player, params, PausePunctuationHelper.prepareAndRegister(player, rawText, this));
                }
            }

            player.finish();
            callback.done();
        } catch (Throwable e) {
            Log.e(TAG, "Synthesis error", e);
            CrashReporter.captureError(this, "RHVoiceService.onSynthesizeText", e);
            callback.error();
        } finally {
            VoiceSelectorHelper.setRequestPrimaryVoice(null);
            speaking = false;
            lastRequestActivity = android.os.SystemClock.uptimeMillis();
            ttsManager.release(tts);
            scheduleIdleRelease(IDLE_RELEASE_DELAY_MS);
        }
    }

    /**
     * Speaks the chunks one by one while the next chunk is preprocessed on the
     * prefetch thread, inserting the planned pause after each chunk.
     */
    private void speakChunks(Tts tts, Player player, final SynthesisParameters params, List<String> chunks) {
        if (chunks.isEmpty()) {
            return;
        }
        final int[] contextScripts = contextScripts(chunks);
        final int generation = SpeechRequests.current();
        BilingualHelper.PreparedChunk first = prepareChunk(chunks.get(0), contextScripts[0], params);

        // The chunk after the one being spoken is prepared on the prefetch thread. Its preparation
        // starts when the current chunk's first sound has been delivered, so it never delays it.
        final Prefetch prefetch = new Prefetch(chunks, contextScripts, params, generation);
        for (int i = 0; i < chunks.size(); i++) {
            if (!speaking) {
                prefetch.cancel();
                break;
            }
            BilingualHelper.PreparedChunk chunk = i == 0 ? first : prefetch.take(i);
            final int following = i + 1;
            if (following < chunks.size()) {
                player.runOnFirstSound(() -> prefetch.start(following));
            }
            if (chunk != null) {
                try {
                    BilingualHelper.speakPrepared(this, tts.engine, player, chunk, params);
                } catch (Throwable t) {
                    Log.e(TAG, "Chunk synthesis error, skipping broken chunk safely", t);
                }
            }
            player.runOnFirstSound(null);
            if (following < chunks.size()) {
                prefetch.start(following);              // no sound came: start it now
            }
            if (chunk != null && following < chunks.size() && speaking) {
                int pauseMs = PausePunctuationHelper.getPauseAfterChunk(player, i);
                if (pauseMs > MIN_INSERTED_PAUSE_MS) {
                    player.finishSegment();
                    player.playSilenceMs(pauseMs - PAUSE_OVERLAP_MS);
                }
            }
        }
        currentPrefetchFuture = null;
    }

    /** The preparation of one chunk ahead on the prefetch thread, for {@link #speakChunks}. */
    private final class Prefetch {
        private final List<String> chunks;
        private final int[] contextScripts;
        private final SynthesisParameters params;
        private final int generation;
        private int index = -1;
        private Future<BilingualHelper.PreparedChunk> future;

        Prefetch(List<String> chunks, int[] contextScripts, SynthesisParameters params, int generation) {
            this.chunks = chunks;
            this.contextScripts = contextScripts;
            this.params = params;
            this.generation = generation;
        }

        /** Starts preparing chunk {@code i}, unless it has already been started. */
        void start(int i) {
            if (index == i || i >= chunks.size()) {
                return;
            }
            final String text = chunks.get(i);
            final int script = contextScripts[i];
            index = i;
            future = prefetchExecutor.submit(() -> {
                SpeechRequests.bind(generation);
                try {
                    if (SpeechRequests.isStale()) {
                        return null;                    // stopped before it started
                    }
                    return prepareChunk(text, script, params);
                } finally {
                    SpeechRequests.unbind();
                }
            });
            currentPrefetchFuture = future;
        }

        /** Chunk {@code i}, prepared ahead when possible, else here. */
        BilingualHelper.PreparedChunk take(int i) {
            if (index == i && future != null) {
                try {
                    return future.get();
                } catch (Exception e) {
                    // Interrupted or failed: prepared here below, as before.
                }
            }
            return prepareChunk(chunks.get(i), contextScripts[i], params);
        }

        void cancel() {
            if (future != null) {
                future.cancel(true);
            }
            currentPrefetchFuture = null;
        }
    }

    /**
     * Processes one chunk and prepares the segments of each voice, all on the calling thread.
     * Null when there is nothing to speak (or preparation failed, as a broken chunk was skipped before).
     */
    private BilingualHelper.PreparedChunk prepareChunk(String chunk, int contextScript, SynthesisParameters params) {
        String text = prefetchChunk(chunk, contextScript);
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        try {
            return BilingualHelper.prepare(this, text, params);
        } catch (Throwable t) {
            Log.e(TAG, "Chunk preparation error, skipping broken chunk safely", t);
            return null;
        }
    }

    private double normalizeParamValue(double value) {
        if (value < 0.0) {
            return 1.0;
        }
        // Values given in percent (e.g. 150) are scaled to a factor (1.5).
        return value >= 10.0 ? value / 100.0 : value;
    }

    private double normalizeRateValue(double value) {
        if (value <= 0.0) {
            return 1.0;
        }
        return value >= 10.0 ? value / 100.0 : value;
    }

    private static Double readPositiveParam(Bundle params, String[] keys) {
        for (String key : keys) {
            if (!params.containsKey(key)) {
                continue;
            }
            Object value = params.get(key);
            if (value instanceof Number) {
                double d = ((Number) value).doubleValue();
                if (d > 0.0 && Math.abs(d - 1.0) > 0.001) {
                    return d;
                }
            } else if (value instanceof String) {
                try {
                    double d = Double.parseDouble((String) value);
                    if (d > 0.0 && Math.abs(d - 1.0) > 0.001) {
                        return d;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return null;
    }

    private double extractRequestRate(SynthesisRequest request, int speechRate) {
        if (request == null) {
            return 1.0;
        }
        if (speechRate > 0 && speechRate != 100) {
            return normalizeRateValue(speechRate);
        }
        Bundle params = request.getParams();
        if (params != null) {
            Double fromParams = readPositiveParam(params, new String[]{"rate", "speechRate", "speech_rate", "speed"});
            if (fromParams != null) {
                return normalizeRateValue(fromParams);
            }
        }
        if (speechRate > 0) {
            return normalizeRateValue(speechRate);
        }
        return 1.0;
    }

    private double extractRequestPitch(SynthesisRequest request, int pitch) {
        if (request == null) {
            return 1.0;
        }
        if (pitch > 0 && pitch != 100) {
            return normalizeParamValue(pitch);
        }
        Bundle params = request.getParams();
        if (params != null) {
            Double fromParams = readPositiveParam(params, new String[]{"pitch", "speechPitch", "speech_pitch"});
            if (fromParams != null) {
                return normalizeParamValue(fromParams);
            }
        }
        if (pitch > 0) {
            return normalizeParamValue(pitch);
        }
        return 1.0;
    }

    private double extractRequestVolume(SynthesisRequest request) {
        if (request == null) {
            return 1.0;
        }
        Bundle params = request.getParams();
        if (params != null) {
            String[] keys = {TextToSpeech.Engine.KEY_PARAM_VOLUME, "volume", "speech_volume", "speechVolume"};
            for (String key : keys) {
                if (!params.containsKey(key)) {
                    continue;
                }
                Object value = params.get(key);
                if (value instanceof Number) {
                    double d = ((Number) value).doubleValue();
                    if (d >= 0.0) {
                        return normalizeParamValue(d);
                    }
                } else if (value instanceof String) {
                    try {
                        double d = Double.parseDouble((String) value);
                        if (d >= 0.0) {
                            return normalizeParamValue(d);
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return 1.0;
    }
}

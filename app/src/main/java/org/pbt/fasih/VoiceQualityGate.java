package org.pbt.fasih;

import java.util.Arrays;

/**
 * Pure DSP audio quality gatekeeper for zero-config Voice Studio recordings.
 * Evaluates ambient room quietness and per-sentence recordings at 24 kHz mono PCM-16.
 */
public final class VoiceQualityGate {
    public static final int SAMPLE_RATE = 24000;
    public static final int FRAME_MS = 20;
    public static final int FRAME_SAMPLES = (SAMPLE_RATE * FRAME_MS) / 1000; // 480 samples
    public static final int TRIM_PAD_SAMPLES = (SAMPLE_RATE * 150) / 1000; // 150 ms padding

    public static final long ROOM_CHECK_MIN_MS = 2000L;
    public static final long MIN_SENTENCE_MS = 1500L;
    public static final long MIN_ACTIVE_SPEECH_MS = 800L;
    public static final long MAX_SENTENCE_MS = 20000L;

    public static final double FULL_SCALE = 32768.0;
    public static final int CLIP_THRESHOLD = 32112; // ~98% of Short.MAX_VALUE
    public static final int MAX_CLIPPED_SAMPLES = 10;
    public static final double MAX_CLIP_RATIO = 0.001;

    public static final double MAX_ROOM_MEDIAN_DBFS = -38.0;
    public static final double MAX_ROOM_P90_DBFS = -31.0;
    public static final double MIN_SPEECH_DBFS = -34.0;
    public static final double MAX_SPEECH_DBFS = -7.0;
    public static final double MIN_SNR_DB = 18.0;
    public static final double MAX_ENV_DRIFT_DB = 8.0;
    public static final double ENV_DRIFT_FLOOR_DBFS = -42.0;

    public enum FailureReason {
        NONE,
        MIC_DEAD,
        TOO_SHORT,
        TOO_LONG,
        CLIPPING,
        TOO_QUIET,
        TOO_LOUD,
        NOISY_BACKGROUND,
        ENVIRONMENT_CHANGED
    }

    public static final class RoomCheckResult {
        public final boolean passed;
        public final FailureReason reason;
        public final double medianNoiseDbfs;
        public final double p90NoiseDbfs;
        public final int peakAbs;

        public RoomCheckResult(boolean passed, FailureReason reason,
                               double medianNoiseDbfs, double p90NoiseDbfs, int peakAbs) {
            this.passed = passed;
            this.reason = reason;
            this.medianNoiseDbfs = medianNoiseDbfs;
            this.p90NoiseDbfs = p90NoiseDbfs;
            this.peakAbs = peakAbs;
        }
    }

    public static final class TakeResult {
        public final boolean passed;
        public final FailureReason reason;
        public final long durationMs;
        public final long activeSpeechMs;
        public final double speechRmsDbfs;
        public final double estimatedNoiseDbfs;
        public final double estimatedSnrDb;
        public final int clippedCount;
        public final int peakAbs;

        public TakeResult(boolean passed, FailureReason reason, long durationMs, long activeSpeechMs,
                          double speechRmsDbfs, double estimatedNoiseDbfs, double estimatedSnrDb,
                          int clippedCount, int peakAbs) {
            this.passed = passed;
            this.reason = reason;
            this.durationMs = durationMs;
            this.activeSpeechMs = activeSpeechMs;
            this.speechRmsDbfs = speechRmsDbfs;
            this.estimatedNoiseDbfs = estimatedNoiseDbfs;
            this.estimatedSnrDb = estimatedSnrDb;
            this.clippedCount = clippedCount;
            this.peakAbs = peakAbs;
        }
    }

    private VoiceQualityGate() {
    }

    /** Evaluates a ~3-second silent ambient noise sample before starting a session. */
    public static RoomCheckResult evaluateRoomNoise(short[] samples) {
        if (samples == null || samples.length == 0) {
            return new RoomCheckResult(false, FailureReason.MIC_DEAD, -100.0, -100.0, 0);
        }
        long durationMs = (samples.length * 1000L) / SAMPLE_RATE;
        if (durationMs < ROOM_CHECK_MIN_MS) {
            return new RoomCheckResult(false, FailureReason.TOO_SHORT, -100.0, -100.0, 0);
        }
        int peak = computePeakAbs(samples);
        if (peak <= 2) {
            return new RoomCheckResult(false, FailureReason.MIC_DEAD, -100.0, -100.0, peak);
        }
        double[] frameDb = computeFrameRmsDbfs(samples);
        if (frameDb.length == 0) {
            return new RoomCheckResult(false, FailureReason.TOO_SHORT, -100.0, -100.0, peak);
        }
        double[] sorted = frameDb.clone();
        Arrays.sort(sorted);
        double median = percentile(sorted, 0.50);
        double p90 = percentile(sorted, 0.90);
        if (median > MAX_ROOM_MEDIAN_DBFS || p90 > MAX_ROOM_P90_DBFS) {
            return new RoomCheckResult(false, FailureReason.NOISY_BACKGROUND, median, p90, peak);
        }
        return new RoomCheckResult(true, FailureReason.NONE, median, p90, peak);
    }

    /** Evaluates a single sentence recording against duration, clipping, level, SNR, and drift gates. */
    public static TakeResult evaluateTake(short[] samples, double baselineNoiseDbfs) {
        if (samples == null || samples.length == 0) {
            return new TakeResult(false, FailureReason.MIC_DEAD, 0, 0, -100.0, -100.0, 0.0, 0, 0);
        }
        long durationMs = (samples.length * 1000L) / SAMPLE_RATE;
        if (durationMs < MIN_SENTENCE_MS) {
            return new TakeResult(false, FailureReason.TOO_SHORT, durationMs, 0, -100.0, -100.0, 0.0, 0, 0);
        }
        if (durationMs > MAX_SENTENCE_MS) {
            return new TakeResult(false, FailureReason.TOO_LONG, durationMs, 0, -100.0, -100.0, 0.0, 0, 0);
        }

        int peakAbs = 0;
        int clippedCount = 0;
        for (short s : samples) {
            int abs = Math.abs((int) s);
            if (abs > peakAbs) {
                peakAbs = abs;
            }
            if (abs >= CLIP_THRESHOLD) {
                clippedCount++;
            }
        }
        if (peakAbs <= 5) {
            return new TakeResult(false, FailureReason.MIC_DEAD, durationMs, 0, -100.0, -100.0, 0.0, clippedCount, peakAbs);
        }
        double clipRatio = (double) clippedCount / samples.length;
        if (clippedCount >= MAX_CLIPPED_SAMPLES || clipRatio > MAX_CLIP_RATIO) {
            return new TakeResult(false, FailureReason.CLIPPING, durationMs, 0, -100.0, -100.0, 0.0, clippedCount, peakAbs);
        }

        double[] frameDb = computeFrameRmsDbfs(samples);
        if (frameDb.length == 0) {
            return new TakeResult(false, FailureReason.TOO_SHORT, durationMs, 0, -100.0, -100.0, 0.0, clippedCount, peakAbs);
        }
        double estimatedNoiseDbfs = estimateNoiseFloorDbfs(frameDb, -10.0);
        double speechGateDbfs = Math.max(-42.0, Math.min(-34.0, estimatedNoiseDbfs + 8.0));

        int activeFrames = 0;
        double activeSumSq = 0.0;
        long activeSampleCount = 0;
        for (int f = 0; f < frameDb.length; f++) {
            if (frameDb[f] >= speechGateDbfs) {
                activeFrames++;
                int start = f * FRAME_SAMPLES;
                int end = Math.min(samples.length, start + FRAME_SAMPLES);
                for (int i = start; i < end; i++) {
                    double v = samples[i];
                    activeSumSq += v * v;
                }
                activeSampleCount += (end - start);
            }
        }

        long activeSpeechMs = activeFrames * (long) FRAME_MS;
        double speechRmsDbfs = activeSampleCount > 0
                ? toDbfs(Math.sqrt(activeSumSq / activeSampleCount))
                : -100.0;
        double estimatedSnrDb = speechRmsDbfs - estimatedNoiseDbfs;

        if (activeSpeechMs < MIN_ACTIVE_SPEECH_MS) {
            return new TakeResult(false, FailureReason.TOO_SHORT, durationMs, activeSpeechMs,
                    speechRmsDbfs, estimatedNoiseDbfs, estimatedSnrDb, clippedCount, peakAbs);
        }
        if (speechRmsDbfs < MIN_SPEECH_DBFS) {
            return new TakeResult(false, FailureReason.TOO_QUIET, durationMs, activeSpeechMs,
                    speechRmsDbfs, estimatedNoiseDbfs, estimatedSnrDb, clippedCount, peakAbs);
        }
        if (speechRmsDbfs > MAX_SPEECH_DBFS) {
            return new TakeResult(false, FailureReason.TOO_LOUD, durationMs, activeSpeechMs,
                    speechRmsDbfs, estimatedNoiseDbfs, estimatedSnrDb, clippedCount, peakAbs);
        }
        if (estimatedSnrDb < MIN_SNR_DB) {
            return new TakeResult(false, FailureReason.NOISY_BACKGROUND, durationMs, activeSpeechMs,
                    speechRmsDbfs, estimatedNoiseDbfs, estimatedSnrDb, clippedCount, peakAbs);
        }
        if (!Double.isNaN(baselineNoiseDbfs)
                && estimatedNoiseDbfs > ENV_DRIFT_FLOOR_DBFS
                && (estimatedNoiseDbfs - baselineNoiseDbfs) > MAX_ENV_DRIFT_DB) {
            return new TakeResult(false, FailureReason.ENVIRONMENT_CHANGED, durationMs, activeSpeechMs,
                    speechRmsDbfs, estimatedNoiseDbfs, estimatedSnrDb, clippedCount, peakAbs);
        }

        return new TakeResult(true, FailureReason.NONE, durationMs, activeSpeechMs,
                speechRmsDbfs, estimatedNoiseDbfs, estimatedSnrDb, clippedCount, peakAbs);
    }

    /**
     * Trims excessive leading/trailing silence while retaining 150 ms padding around speech.
     */
    public static short[] trimSilence(short[] samples) {
        if (samples == null || samples.length == 0) {
            return new short[0];
        }
        double[] frameDb = computeFrameRmsDbfs(samples);
        if (frameDb.length == 0) {
            return samples.clone();
        }
        double noiseFloor = estimateNoiseFloorDbfs(frameDb, -15.0);
        double gate = Math.max(-45.0, Math.min(-35.0, noiseFloor + 6.0));

        int firstActive = -1;
        int lastActive = -1;
        for (int f = 0; f < frameDb.length; f++) {
            if (frameDb[f] >= gate) {
                if (firstActive == -1) {
                    firstActive = f;
                }
                lastActive = f;
            }
        }
        if (firstActive == -1) {
            return samples.clone();
        }
        int startSample = Math.max(0, firstActive * FRAME_SAMPLES - TRIM_PAD_SAMPLES);
        int endSample = Math.min(samples.length, (lastActive + 1) * FRAME_SAMPLES + TRIM_PAD_SAMPLES);
        return Arrays.copyOfRange(samples, startSample, endSample);
    }

    /** Maps a live PCM buffer chunk to a [0.0, 1.0] UI meter level (-60 dBFS to -6 dBFS). */
    public static float computeLiveLevel(short[] samples, int count) {
        if (samples == null || count <= 0) {
            return 0f;
        }
        int n = Math.min(samples.length, count);
        double sumSq = 0.0;
        for (int i = 0; i < n; i++) {
            double v = samples[i];
            sumSq += v * v;
        }
        double dbfs = toDbfs(Math.sqrt(sumSq / n));
        double norm = (dbfs + 60.0) / 54.0;
        if (norm < 0.0) return 0f;
        if (norm > 1.0) return 1f;
        return (float) norm;
    }

    private static double estimateNoiseFloorDbfs(double[] frameDb, double capDbfs) {
        double[] sorted = frameDb.clone();
        Arrays.sort(sorted);
        int firstNonZero = 0;
        while (firstNonZero < sorted.length && sorted[firstNonZero] <= -92.0) {
            firstNonZero++;
        }
        int start = (firstNonZero < sorted.length) ? firstNonZero : 0;
        int avail = sorted.length - start;
        int idx = start + Math.min(avail - 1, Math.max(0, Math.min(2, avail / 20)));
        return Math.min(capDbfs, sorted[idx]);
    }

    private static int computePeakAbs(short[] samples) {
        int peak = 0;
        for (short s : samples) {
            int abs = Math.abs((int) s);
            if (abs > peak) {
                peak = abs;
            }
        }
        return peak;
    }

    private static double[] computeFrameRmsDbfs(short[] samples) {
        int fullFrames = samples.length / FRAME_SAMPLES;
        int rem = samples.length % FRAME_SAMPLES;
        int totalFrames = fullFrames + (rem >= FRAME_SAMPLES / 3 ? 1 : 0);
        double[] out = new double[totalFrames];
        for (int f = 0; f < totalFrames; f++) {
            int start = f * FRAME_SAMPLES;
            int end = Math.min(samples.length, start + FRAME_SAMPLES);
            double sumSq = 0.0;
            for (int i = start; i < end; i++) {
                double v = samples[i];
                sumSq += v * v;
            }
            out[f] = toDbfs(Math.sqrt(sumSq / (end - start)));
        }
        return out;
    }

    private static double percentile(double[] sorted, double p) {
        if (sorted.length == 0) {
            return -100.0;
        }
        int idx = (int) Math.floor(p * (sorted.length - 1));
        idx = Math.max(0, Math.min(sorted.length - 1, idx));
        return sorted[idx];
    }

    public static double toDbfs(double rms) {
        if (rms <= 1e-9) {
            return -100.0;
        }
        double db = 20.0 * Math.log10(rms / FULL_SCALE);
        return Math.max(-100.0, db);
    }
}

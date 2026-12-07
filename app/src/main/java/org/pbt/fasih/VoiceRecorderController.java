package org.pbt.fasih;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Manages zero-config 24 kHz mono PCM-16 audio capture via AudioRecord and WAV playback review.
 */
public final class VoiceRecorderController {
    public interface CaptureListener {
        void onLevelChanged(float normalizedLevel, long elapsedMs);
        void onCaptureComplete(short[] samples, boolean reachedMaxDuration);
        void onCaptureError(String detail);
    }

    public interface PlaybackListener {
        void onPlaybackStarted();
        void onPlaybackFinished();
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean capturing = new AtomicBoolean(false);
    private final ExecutorService captureExecutor = Executors.newSingleThreadExecutor();
    private MediaPlayer mediaPlayer;

    public boolean isCapturing() {
        return capturing.get();
    }

    /**
     * Starts capturing 24 kHz mono PCM-16 samples until stopCapture() or maxDurationMs is reached.
     * Caller must ensure RECORD_AUDIO permission is already granted.
     */
    public synchronized void startCapture(final long maxDurationMs, final CaptureListener listener) {
        if (capturing.get() || captureExecutor.isShutdown()) {
            return;
        }
        stopPlayback();
        capturing.set(true);
        captureExecutor.execute(() -> runCaptureLoop(maxDurationMs, listener));
    }

    public synchronized void stopCapture() {
        capturing.set(false);
    }

    public synchronized void release() {
        capturing.set(false);
        stopPlayback();
        captureExecutor.shutdownNow();
    }

    public synchronized void startPlayback(File wavFile, final PlaybackListener listener) {
        stopPlayback();
        if (wavFile == null || !wavFile.isFile()) {
            if (listener != null) {
                mainHandler.post(listener::onPlaybackFinished);
            }
            return;
        }
        MediaPlayer player = new MediaPlayer();
        mediaPlayer = player;
        try {
            player.setDataSource(wavFile.getAbsolutePath());
            player.setOnCompletionListener(mp -> {
                stopPlayback();
                if (listener != null) {
                    mainHandler.post(listener::onPlaybackFinished);
                }
            });
            player.setOnErrorListener((mp, what, extra) -> {
                stopPlayback();
                if (listener != null) {
                    mainHandler.post(listener::onPlaybackFinished);
                }
                return true;
            });
            player.prepare();
            player.start();
            if (listener != null) {
                mainHandler.post(listener::onPlaybackStarted);
            }
        } catch (IOException | RuntimeException e) {
            stopPlayback();
            if (listener != null) {
                mainHandler.post(listener::onPlaybackFinished);
            }
        }
    }

    public synchronized void stopPlayback() {
        if (mediaPlayer != null) {
            try {
                if (mediaPlayer.isPlaying()) {
                    mediaPlayer.stop();
                }
            } catch (RuntimeException ignored) {
            }
            try {
                mediaPlayer.release();
            } catch (RuntimeException ignored) {
            }
            mediaPlayer = null;
        }
    }

    @SuppressWarnings("MissingPermission")
    private void runCaptureLoop(long maxDurationMs, CaptureListener listener) {
        final int sampleRate = VoiceQualityGate.SAMPLE_RATE;
        final int minBufBytes = AudioRecord.getMinBufferSize(
                sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBufBytes <= 0) {
            capturing.set(false);
            postError(listener, "AudioRecord buffer query failed: " + minBufBytes);
            return;
        }
        int bufBytes = Math.max(minBufBytes * 2, sampleRate / 2);
        AudioRecord record = createAudioRecord(sampleRate, bufBytes);
        if (record == null) {
            capturing.set(false);
            postError(listener, "Unable to initialize AudioRecord at 24 kHz");
            return;
        }

        final int maxSamples = (int) ((maxDurationMs * sampleRate) / 1000L);
        short[] captured = new short[Math.max(sampleRate, maxSamples)];
        short[] chunk = new short[VoiceQualityGate.FRAME_SAMPLES * 2]; // 40 ms chunks
        int totalRead = 0;
        boolean reachedMax = false;
        long lastUiUpdateMs = 0L;

        try {
            record.startRecording();
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                postError(listener, "AudioRecord did not enter RECORDING state");
                return;
            }
            while (capturing.get()) {
                int remaining = maxSamples - totalRead;
                if (remaining <= 0) {
                    reachedMax = true;
                    break;
                }
                int toRead = Math.min(chunk.length, remaining);
                int read = record.read(chunk, 0, toRead);
                if (read > 0) {
                    System.arraycopy(chunk, 0, captured, totalRead, read);
                    totalRead += read;
                    long now = System.currentTimeMillis();
                    if (listener != null && (now - lastUiUpdateMs >= 60L || totalRead >= maxSamples)) {
                        lastUiUpdateMs = now;
                        final float level = VoiceQualityGate.computeLiveLevel(chunk, read);
                        final long elapsedMs = (totalRead * 1000L) / sampleRate;
                        mainHandler.post(() -> listener.onLevelChanged(level, elapsedMs));
                    }
                } else if (read < 0) {
                    postError(listener, "AudioRecord.read returned error: " + read);
                    return;
                }
            }
        } catch (RuntimeException e) {
            postError(listener, e.getMessage() != null ? e.getMessage() : "Audio capture failed");
            return;
        } finally {
            capturing.set(false);
            try {
                if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    record.stop();
                }
            } catch (RuntimeException ignored) {
            }
            try {
                record.release();
            } catch (RuntimeException ignored) {
            }
        }

        final short[] result = Arrays.copyOf(captured, totalRead);
        final boolean maxHit = reachedMax;
        if (listener != null) {
            mainHandler.post(() -> listener.onCaptureComplete(result, maxHit));
        }
    }

    @SuppressWarnings("MissingPermission")
    private AudioRecord createAudioRecord(int sampleRate, int bufferSizeBytes) {
        int[] sources = new int[]{
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
        };
        for (int source : sources) {
            try {
                AudioRecord ar = new AudioRecord(
                        source,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufferSizeBytes);
                if (ar.getState() == AudioRecord.STATE_INITIALIZED) {
                    return ar;
                }
                ar.release();
            } catch (IllegalArgumentException | SecurityException ignored) {
            }
        }
        return null;
    }

    private void postError(CaptureListener listener, String detail) {
        if (listener != null) {
            mainHandler.post(() -> listener.onCaptureError(detail));
        }
    }
}

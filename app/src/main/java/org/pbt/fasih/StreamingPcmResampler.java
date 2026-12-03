package org.pbt.fasih;

import java.util.Arrays;

/**
 * Streaming sample-rate and channel converter for 16-bit PCM using
 * Catmull-Rom (cubic Hermite) interpolation. Input arrives in arbitrary
 * chunks; a few frames of history are kept so chunk borders do not click.
 */
public final class StreamingPcmResampler {
    /** Frames kept before the read position for the interpolation window. */
    private static final int TAIL_KEEP = 3;

    private final int sourceRate;
    private final int sourceChannels;
    private final int targetRate;
    private final int targetChannels;
    /** Source frames advanced per output frame. */
    private final double sourceStep;
    private final boolean identity;

    /** Input frames already converted to the target channel layout. */
    private float[] history;
    private int historyFrames;
    /** Read position in {@link #history}, in source frames. */
    private double nextPosition;
    private boolean started;
    private boolean finished;

    public StreamingPcmResampler(int sourceRate, int sourceChannels, int targetRate, int targetChannels) {
        this.sourceRate = Math.max(1, sourceRate);
        this.sourceChannels = Math.max(1, sourceChannels);
        this.targetRate = Math.max(1, targetRate);
        this.targetChannels = Math.max(1, targetChannels);
        this.sourceStep = (double) this.sourceRate / this.targetRate;
        this.identity = this.sourceRate == this.targetRate && this.sourceChannels == this.targetChannels;
        this.history = new float[0];
        this.historyFrames = 0;
        this.nextPosition = 0.0;
        this.started = false;
        this.finished = false;
    }

    /** Converts one chunk; output for the last couple of input frames waits for more input. */
    public short[] process(short[] samples) {
        if (finished || samples == null || samples.length == 0) {
            return new short[0];
        }
        if (identity) {
            return samples;
        }
        int frames = samples.length / sourceChannels;
        if (frames <= 0) {
            return new short[0];
        }
        appendInputFrames(samples, frames);
        if (!started) {
            started = true;
            nextPosition = 0.0;
        }
        // Interpolating at p needs frames up to p + 2.
        double limit = Math.max(0.0, historyFrames - 2);
        if (nextPosition >= limit) {
            return new short[0];
        }
        short[] out = interpolateUntil(limit);
        compactHistory();
        return out;
    }

    /** Flushes the remaining frames; the resampler cannot be used afterwards. */
    public short[] finish() {
        if (finished) {
            return new short[0];
        }
        finished = true;
        if (identity || historyFrames == 0) {
            return new short[0];
        }
        double limit = historyFrames;
        if (nextPosition >= limit) {
            return new short[0];
        }
        short[] out = interpolateUntil(limit);
        history = new float[0];
        historyFrames = 0;
        return out;
    }

    private short[] interpolateUntil(double limit) {
        int capacity = Math.max(1, (int) Math.ceil((limit - nextPosition) / sourceStep) + 1);
        short[] out = new short[targetChannels * capacity];
        int written = 0;
        while (nextPosition < limit) {
            if (written >= capacity) {
                capacity *= 2;
                out = Arrays.copyOf(out, targetChannels * capacity);
            }
            emitInterpolatedFrame(out, written, nextPosition);
            written++;
            nextPosition += sourceStep;
        }
        return written == capacity ? out : Arrays.copyOf(out, written * targetChannels);
    }

    private void appendInputFrames(short[] samples, int frames) {
        int needed = (historyFrames + frames) * targetChannels;
        if (history.length < needed) {
            history = Arrays.copyOf(history, Math.max(needed, history.length * 2 + targetChannels * frames));
        }
        int base = historyFrames * targetChannels;
        for (int frame = 0; frame < frames; frame++) {
            int src = sourceChannels * frame;
            int dst = base + targetChannels * frame;
            if (sourceChannels == 1 && targetChannels == 2) {
                float mono = samples[src];
                history[dst] = mono;
                history[dst + 1] = mono;
            } else if (sourceChannels >= 2 && targetChannels == 1) {
                double sum = 0.0;
                for (int ch = 0; ch < sourceChannels; ch++) {
                    sum += samples[src + ch];
                }
                history[dst] = (float) (sum / sourceChannels);
            } else {
                for (int ch = 0; ch < targetChannels; ch++) {
                    history[dst + ch] = samples[src + Math.min(ch, sourceChannels - 1)];
                }
            }
        }
        historyFrames += frames;
    }

    private void emitInterpolatedFrame(short[] out, int outFrame, double position) {
        int index = (int) Math.floor(position);
        double t = position - index;
        double t2 = t * t;
        double t3 = t2 * t;
        int f0 = clampFrame(index - 1);
        int f1 = clampFrame(index);
        int f2 = clampFrame(index + 1);
        int f3 = clampFrame(index + 2);
        int outBase = targetChannels * outFrame;
        for (int ch = 0; ch < targetChannels; ch++) {
            double p0 = history[targetChannels * f0 + ch];
            double p1 = history[targetChannels * f1 + ch];
            double p2 = history[targetChannels * f2 + ch];
            double halfP0 = -0.5 * p0;
            double halfP3 = history[targetChannels * f3 + ch] * 0.5;
            double a = halfP0 + p1 * 1.5 - 1.5 * p2 + halfP3;
            double b = p0 - 2.5 * p1 + 2.0 * p2 - halfP3;
            double c = halfP0 + p2 * 0.5;
            long value = Math.round(a * t3 + b * t2 + c * t + p1);
            if (value > Short.MAX_VALUE) {
                value = Short.MAX_VALUE;
            } else if (value < Short.MIN_VALUE) {
                value = Short.MIN_VALUE;
            }
            out[outBase + ch] = (short) value;
        }
    }

    private int clampFrame(int frame) {
        if (frame < 0) {
            return 0;
        }
        int last = historyFrames - 1;
        return frame > last ? last : frame;
    }

    /** Drops frames that are no longer needed by the interpolation window. */
    private void compactHistory() {
        int drop = (int) Math.floor(nextPosition) - TAIL_KEEP;
        if (drop <= 0) {
            return;
        }
        int keep = historyFrames - drop;
        if (keep > 0) {
            System.arraycopy(history, targetChannels * drop, history, 0, targetChannels * keep);
            historyFrames = keep;
        } else {
            historyFrames = 0;
        }
        nextPosition -= drop;
    }
}

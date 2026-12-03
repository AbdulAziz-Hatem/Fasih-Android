package org.pbt.fasih;

/**
 * Look-ahead peak limiter for 16-bit mono speech: a gain stage followed by a limiter that sees
 * each peak {@link #LOOKAHEAD_MS} ms before it plays and lowers the level smoothly, so no sample
 * ever exceeds -1 dBFS and nothing is clipped. The audio is delayed by the look-ahead; call
 * {@link #flush()} at the end of a segment to get the held samples.
 */
public final class PeakLimiter {
    private static final double CEILING = 0.891 * 32767.0;   // -1 dBFS
    private static final double LOOKAHEAD_MS = 5.0;
    private static final double RELEASE_MS = 80.0;

    private final int lookahead;
    private final double releaseCoeff;
    private final double[] delay;
    private final double[] needed;     // gain each delayed sample needs
    private int pos;
    private int filled;
    private double envelope = 1.0;
    private double gain = 1.0;

    public PeakLimiter(int sampleRate) {
        int rate = sampleRate > 0 ? sampleRate : 24000;
        lookahead = Math.max(1, (int) Math.round(rate * LOOKAHEAD_MS / 1000.0));
        releaseCoeff = Math.exp(-1.0 / (rate * RELEASE_MS / 1000.0));
        delay = new double[lookahead];
        needed = new double[lookahead];
    }

    /** Linear gain applied before limiting (normalization, boost and volume together). */
    public void setGain(double gain) {
        this.gain = gain > 0.0 ? gain : 0.0;
    }

    public short[] process(short[] samples) {
        if (samples == null || samples.length == 0) {
            return samples;
        }
        short[] out = new short[samples.length];
        int outCount = 0;
        for (short s : samples) {
            double x = s * gain;
            double require = Math.abs(x) > CEILING ? CEILING / Math.abs(x) : 1.0;
            if (filled < lookahead) {
                delay[pos] = x;
                needed[pos] = require;
                pos = (pos + 1) % lookahead;
                filled++;
                continue;
            }
            double y = delay[pos];
            double yNeeds = needed[pos];
            delay[pos] = x;
            needed[pos] = require;
            pos = (pos + 1) % lookahead;
            out[outCount++] = toShort(y * nextGain(yNeeds));
        }
        if (outCount == out.length) {
            return out;
        }
        short[] trimmed = new short[outCount];
        System.arraycopy(out, 0, trimmed, 0, outCount);
        return trimmed;
    }

    /** The smallest gain any sample in the window needs; reached instantly, released slowly. */
    private double nextGain(double outgoing) {
        double min = outgoing;
        for (double n : needed) {
            if (n < min) {
                min = n;
            }
        }
        envelope = min < envelope ? min : min + releaseCoeff * (envelope - min);
        return envelope;
    }

    /** Returns the samples still held by the look-ahead and empties it. */
    public short[] flush() {
        short[] out = new short[filled];
        int start = (pos - filled + lookahead) % lookahead;
        for (int i = 0; i < filled; i++) {
            int idx = (start + i) % lookahead;
            double own = needed[idx];
            needed[idx] = 1.0;
            out[i] = toShort(delay[idx] * nextGain(own));
        }
        filled = 0;
        pos = 0;
        return out;
    }

    private static short toShort(double v) {
        long r = Math.round(v);
        if (r > Short.MAX_VALUE) {
            return Short.MAX_VALUE;
        }
        if (r < Short.MIN_VALUE) {
            return Short.MIN_VALUE;
        }
        return (short) r;
    }
}

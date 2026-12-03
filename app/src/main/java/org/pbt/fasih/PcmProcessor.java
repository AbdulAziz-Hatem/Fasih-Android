package org.pbt.fasih;

/**
 * Volume and tone processing for 16-bit PCM: an optional high-pass filter
 * (RBJ biquad, Q = 1/√2), a gain stage, and when the gain boosts the signal a
 * compressor that also reacts to sibilance, followed by a soft clipper.
 */
public final class PcmProcessor {
    private static final double COMP_RANGE = 7000.0;
    private static final double COMP_THRESHOLD = 20000.0;
    private static final double MAX_HPF_HZ = 210.0;
    private static final double MIN_HPF_HZ = 35.0;
    private static final double SOFT_HEADROOM = 5800.0;
    private static final double SOFT_KNEE = 26000.0;

    /** Gain setting that leaves the level unchanged. */
    private static final int UNITY_GAIN_SETTING = 50;

    final int sampleRate;
    final int channels;
    final float gain;
    final boolean highPassEnabled;

    // High-pass biquad coefficients (transposed direct form II).
    private final double b0;
    private final double b1;
    private final double b2;
    private final double a1;
    private final double a2;
    private final double[] z1;
    private final double[] z2;

    // Compressor state, per channel.
    private final double[] env;
    private final double[] sibEnv;
    private final double[] prevHpSample;
    private final double attackCoeff;
    private final double releaseCoeff;
    private final double sibReleaseCoeff;

    /**
     * @param gainSetting     0..100, where 50 is unity gain
     * @param highPassSetting 0 = off, 1..100 maps exponentially to 35..210 Hz
     */
    public PcmProcessor(int sampleRate, int channels, int gainSetting, int highPassSetting) {
        this.sampleRate = sampleRate <= 0 ? 24000 : sampleRate;
        this.channels = channels <= 0 ? 1 : channels;

        if (gainSetting == UNITY_GAIN_SETTING) {
            gain = 1.0f;
        } else if (gainSetting < UNITY_GAIN_SETTING) {
            gain = (float) Math.pow(Math.max(0, gainSetting) / 50.0, 1.8);
        } else {
            // Up to 2.85x at 100.
            gain = ((Math.min(100, gainSetting) - 50) / 50.0f) * 1.85f + 1.0f;
        }

        if (highPassSetting > 0) {
            double cutoffHz = MIN_HPF_HZ * Math.pow(MAX_HPF_HZ / MIN_HPF_HZ, (Math.min(100, highPassSetting) - 1) / 99.0);
            double nyquistLimit = this.sampleRate * 0.4;
            if (cutoffHz > nyquistLimit) {
                cutoffHz = nyquistLimit;
            }
            double omega = 2.0 * Math.PI * cutoffHz / this.sampleRate;
            double cos = Math.cos(omega);
            double alpha = Math.sin(omega) / Math.sqrt(2.0);
            double norm = 1.0 + alpha;
            double onePlusCos = 1.0 + cos;
            b0 = 0.5 * onePlusCos / norm;
            b1 = -onePlusCos / norm;
            b2 = b0;
            a1 = -2.0 * cos / norm;
            a2 = (1.0 - alpha) / norm;
            highPassEnabled = true;
        } else {
            b0 = 1.0;
            b1 = 0.0;
            b2 = 0.0;
            a1 = 0.0;
            a2 = 0.0;
            highPassEnabled = false;
        }

        z1 = new double[this.channels];
        z2 = new double[this.channels];
        env = new double[this.channels];
        sibEnv = new double[this.channels];
        prevHpSample = new double[this.channels];
        attackCoeff = Math.exp(-1.0 / (this.sampleRate * 0.0004));
        releaseCoeff = Math.exp(-1.0 / (this.sampleRate * 0.065));
        sibReleaseCoeff = Math.exp(-1.0 / (this.sampleRate * 0.008));
    }

    /** Returns processed samples (a new array), or the input when nothing is enabled. */
    public short[] process(short[] samples) {
        if (samples == null || samples.length == 0) {
            return samples;
        }
        if (gain == 1.0f && !highPassEnabled) {
            return samples;
        }
        short[] out = new short[samples.length];
        double gainFactor = gain;
        boolean compress = gainFactor > 1.0;
        for (int i = 0; i < samples.length; i++) {
            int ch = i % channels;
            double x = samples[i];
            if (highPassEnabled) {
                double y = b0 * x + z1[ch];
                z1[ch] = b1 * x - a1 * y + z2[ch];
                z2[ch] = b2 * x - a2 * y;
                x = y;
            }
            double value = x * gainFactor;
            if (compress) {
                // Sibilance: fast changes in the filtered signal push the envelope up.
                double delta = Math.abs(x - prevHpSample[ch]) * 0.65;
                prevHpSample[ch] = x;
                double sib = sibEnv[ch];
                sib = delta > sib
                        ? delta + attackCoeff * (sib - delta)
                        : delta + sibReleaseCoeff * (sib - delta);
                sibEnv[ch] = sib;

                double level = Math.abs(value);
                double target = Math.max(level, 0.85 * level + sib * gainFactor * 0.25);
                double envelope = env[ch];
                envelope = target > envelope
                        ? target + attackCoeff * 0.25 * (envelope - target)
                        : target + releaseCoeff * (envelope - target);
                env[ch] = envelope;

                double reduction = 1.0;
                if (envelope > COMP_THRESHOLD) {
                    double over = envelope - COMP_THRESHOLD;
                    reduction = (over / (over + COMP_RANGE) * COMP_RANGE + COMP_THRESHOLD) / envelope;
                }
                value *= reduction;
            }
            double magnitude = Math.abs(value);
            if (magnitude > SOFT_KNEE) {
                double limited = Math.tanh((magnitude - SOFT_KNEE) / SOFT_HEADROOM) * SOFT_HEADROOM + SOFT_KNEE;
                value = value < 0.0 ? -limited : limited;
            }
            long rounded = Math.round(value);
            if (rounded > Short.MAX_VALUE) {
                rounded = Short.MAX_VALUE;
            } else if (rounded < Short.MIN_VALUE) {
                rounded = Short.MIN_VALUE;
            }
            out[i] = (short) rounded;
        }
        return out;
    }
}

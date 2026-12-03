package org.pbt.fasih;

/**
 * Integrated loudness per ITU-R BS.1770-4 (mono): K-weighting, 400 ms blocks with 75 % overlap,
 * an absolute gate at -70 LUFS and a relative gate 10 LU below the ungated mean.
 */
public final class LoudnessMeter {
    private static final double ABSOLUTE_GATE_LUFS = -70.0;
    private static final int BINS = 800;                  // 0.1 LU bins from -70 to +10 LUFS

    private final int sampleRate;
    // K-weighting: high-shelf (stage 1) and high-pass (stage 2) biquads.
    private final double a1s, a2s, b0s, b1s, b2s;
    private final double a1h, a2h, b0h, b1h, b2h;
    private double z1s, z2s, z1h, z2h;

    private final int step;                                // 100 ms
    private final double[] stepEnergy = new double[4];     // last four 100 ms steps make a block
    private int stepsFilled;
    private int stepPos;
    private double currentSum;
    private int currentCount;

    private final long[] histogram = new long[BINS];
    private final double[] histogramEnergy = new double[BINS];
    private long blocks;

    public LoudnessMeter(int sampleRate) {
        this.sampleRate = sampleRate;
        this.step = Math.max(1, sampleRate / 10);
        // Stage 1 shelf (BS.1770 coefficients re-derived for any sample rate).
        double f0 = 1681.974450955533, g = 3.999843853973347, q = 0.7071752369554196;
        double k = Math.tan(Math.PI * f0 / sampleRate);
        double vh = Math.pow(10.0, g / 20.0);
        double vb = Math.pow(vh, 0.4996667741545416);
        double a0 = 1.0 + k / q + k * k;
        b0s = (vh + vb * k / q + k * k) / a0;
        b1s = 2.0 * (k * k - vh) / a0;
        b2s = (vh - vb * k / q + k * k) / a0;
        a1s = 2.0 * (k * k - 1.0) / a0;
        a2s = (1.0 - k / q + k * k) / a0;
        // Stage 2 high-pass.
        double f1 = 38.13547087602444, q1 = 0.5003270373238773;
        double k1 = Math.tan(Math.PI * f1 / sampleRate);
        double a01 = 1.0 + k1 / q1 + k1 * k1;
        b0h = 1.0;
        b1h = -2.0;
        b2h = 1.0;
        a1h = 2.0 * (k1 * k1 - 1.0) / a01;
        a2h = (1.0 - k1 / q1 + k1 * k1) / a01;
    }

    public int sampleRate() {
        return sampleRate;
    }

    public void process(short[] samples) {
        for (short sample : samples) {
            double x = sample / 32768.0;
            double y = b0s * x + z1s;
            z1s = b1s * x - a1s * y + z2s;
            z2s = b2s * x - a2s * y;
            double h = b0h * y + z1h;
            z1h = b1h * y - a1h * h + z2h;
            z2h = b2h * y - a2h * h;
            currentSum += h * h;
            if (++currentCount == step) {
                stepEnergy[stepPos] = currentSum / step;
                stepPos = (stepPos + 1) % 4;
                currentSum = 0.0;
                currentCount = 0;
                if (stepsFilled < 4) {
                    stepsFilled++;
                }
                if (stepsFilled == 4) {
                    addBlock((stepEnergy[0] + stepEnergy[1] + stepEnergy[2] + stepEnergy[3]) / 4.0);
                }
            }
        }
    }

    private void addBlock(double meanSquare) {
        if (meanSquare <= 0.0) {
            return;
        }
        double lufs = -0.691 + 10.0 * Math.log10(meanSquare);
        if (lufs < ABSOLUTE_GATE_LUFS) {
            return;
        }
        int bin = (int) Math.round((lufs - ABSOLUTE_GATE_LUFS) * 10.0);
        bin = Math.max(0, Math.min(BINS - 1, bin));
        histogram[bin]++;
        histogramEnergy[bin] += meanSquare;
        blocks++;
    }

    /** Seconds of speech above the absolute gate measured so far. */
    public double measuredSeconds() {
        return blocks * 0.1;
    }

    /** Gated integrated loudness in LUFS, or NaN when nothing loud enough was heard. */
    public double integratedLoudness() {
        double sum = 0.0;
        long n = 0;
        for (int i = 0; i < BINS; i++) {
            sum += histogramEnergy[i];
            n += histogram[i];
        }
        if (n == 0) {
            return Double.NaN;
        }
        double relativeGate = -0.691 + 10.0 * Math.log10(sum / n) - 10.0;
        double gatedSum = 0.0;
        long gatedN = 0;
        for (int i = 0; i < BINS; i++) {
            double binLufs = ABSOLUTE_GATE_LUFS + i / 10.0;
            if (binLufs >= relativeGate) {
                gatedSum += histogramEnergy[i];
                gatedN += histogram[i];
            }
        }
        if (gatedN == 0) {
            return Double.NaN;
        }
        return -0.691 + 10.0 * Math.log10(gatedSum / gatedN);
    }
}

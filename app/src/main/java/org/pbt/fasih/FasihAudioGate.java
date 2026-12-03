package org.pbt.fasih;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Cleans up engine output between chunks:
 * <ul>
 *   <li>trims leading silence (keeping 8 ms before the first sound),</li>
 *   <li>holds back trailing silence so only a short tail is played at a
 *       chunk end (15 ms between segments, 60 ms at the very end),</li>
 *   <li>runs a look-ahead peak limiter in blocks of {@value #BLOCK} samples
 *       so loud passages never clip.</li>
 * </ul>
 */
public final class FasihAudioGate {
    private static final int BLOCK = 48;
    /** Limiter ceiling: 97% of full scale. */
    private static final double CEIL = 32767 * 0.97;
    /** Maximum gain increase per block while recovering. */
    private static final double RELEASE = 1.024;
    /** Samples within ±50 count as silence. */
    private static final int SILENCE_TH = 50;
    /** Silence threshold in output units: follows the loudness gain so trimming matches the raw engine level. */
    private int silenceTh = SILENCE_TH;

    private static final int SEGMENT_TAIL_MS = 15;
    private static final int FINAL_TAIL_MS = 60;

    private int sampleRate = 24000;
    /** True until the first non-silent sample of a segment. */
    private boolean leading = true;
    private final List<short[]> heldSilence = new ArrayList<>();

    // Limiter state.
    private double[] heldBlock = null;
    private double heldPeak = 0.0;
    private double limiterGain = 1.0;
    private final double[] blockBufA = new double[BLOCK];
    private final double[] blockBufB = new double[BLOCK];
    private boolean useBufA = true;
    /** Samples left over that did not fill a whole block. */
    private double[] carry = new double[0];

    public synchronized void reset(int sampleRate) {
        this.sampleRate = sampleRate <= 0 ? 24000 : sampleRate;
        leading = true;
        heldSilence.clear();
        heldBlock = null;
        useBufA = true;
        heldPeak = 0.0;
        limiterGain = 1.0;
        carry = new double[0];
    }

    /** Gates and limits one chunk; returns null when nothing is ready to play yet. */
    public synchronized short[] processChunk(short[] samples) {
        if (samples == null || samples.length == 0) {
            return null;
        }
        short[] gated = gate(samples);
        if (gated == null || gated.length == 0) {
            return null;
        }
        return limitLookahead(gated);
    }

    /**
     * Ends a segment: emits a short silent tail and flushes the limiter.
     *
     * @param end true at the end of the utterance (longer tail); false between
     *            segments, after which leading silence is trimmed again
     */
    public synchronized short[] finishChunk(boolean end) {
        short[] tail = buildTail(end);
        short[] limitedTail = tail != null && tail.length > 0 ? limitLookahead(tail) : null;
        short[] flushed = flushLimiter();
        if (!end) {
            leading = true;
        }
        int tailLen = limitedTail != null ? limitedTail.length : 0;
        int flushedLen = flushed != null ? flushed.length : 0;
        int total = tailLen + flushedLen;
        if (total == 0) {
            return null;
        }
        short[] out = new short[total];
        if (tailLen > 0) {
            System.arraycopy(limitedTail, 0, out, 0, tailLen);
        }
        if (flushedLen > 0) {
            System.arraycopy(flushed, 0, out, tailLen, flushedLen);
        }
        return out;
    }

    /** Called with the gain applied before the gate, so silence is judged on the engine's own level. */
    public synchronized void setInputGain(double gain) {
        double th = SILENCE_TH * (gain > 0 ? gain : 1.0);
        silenceTh = (int) Math.min(2000, Math.max(SILENCE_TH / 4, Math.round(th)));
    }

    private boolean isSilent(short sample) {
        return sample < silenceTh && sample > -silenceTh;
    }

    private short[] gate(short[] samples) {
        int max = Integer.MIN_VALUE;
        int min = Integer.MAX_VALUE;
        for (short sample : samples) {
            if (sample > max) {
                max = sample;
            }
            if (sample < min) {
                min = sample;
            }
        }
        boolean allSilent = max < silenceTh && min > -silenceTh;

        if (leading) {
            if (allSilent) {
                return null;
            }
            int firstSound = 0;
            for (int i = 0; i < samples.length; i++) {
                if (!isSilent(samples[i])) {
                    firstSound = i;
                    break;
                }
            }
            // Keep 8 ms (1/125 s) before the first sound.
            int start = Math.max(0, firstSound - sampleRate / 125);
            leading = false;
            if (start != 0) {
                samples = Arrays.copyOfRange(samples, start, samples.length);
            }
            return splitTrailingSilence(samples);
        }

        if (allSilent) {
            heldSilence.add(samples);
            return null;
        }
        if (!heldSilence.isEmpty()) {
            // Silence between sounds is real speech timing: play it.
            int total = samples.length;
            for (short[] held : heldSilence) {
                total += held.length;
            }
            short[] joined = new short[total];
            int pos = 0;
            for (short[] held : heldSilence) {
                System.arraycopy(held, 0, joined, pos, held.length);
                pos += held.length;
            }
            System.arraycopy(samples, 0, joined, pos, samples.length);
            heldSilence.clear();
            samples = joined;
        }
        return splitTrailingSilence(samples);
    }

    /** Returns the audio up to the last sound and holds the silence after it. */
    private short[] splitTrailingSilence(short[] samples) {
        int last = samples.length - 1;
        while (last >= 0 && isSilent(samples[last])) {
            last--;
        }
        if (last >= samples.length - 1) {
            return samples;
        }
        int soundLen = last + 1;
        short[] sound = Arrays.copyOfRange(samples, 0, soundLen);
        heldSilence.add(Arrays.copyOfRange(samples, soundLen, samples.length));
        return sound;
    }

    private short[] buildTail(boolean end) {
        if (heldSilence.isEmpty()) {
            return null;
        }
        int maxTail = sampleRate * (end ? FINAL_TAIL_MS : SEGMENT_TAIL_MS) / 1000;
        if (maxTail <= 0) {
            heldSilence.clear();
            return null;
        }
        int held = 0;
        for (short[] chunk : heldSilence) {
            held += chunk.length;
        }
        int tailLen = Math.min(held, maxTail);
        short[] tail = new short[tailLen];
        int pos = 0;
        for (short[] chunk : heldSilence) {
            int n = Math.min(chunk.length, tailLen - pos);
            if (n <= 0) {
                break;
            }
            System.arraycopy(chunk, 0, tail, pos, n);
            pos += n;
        }
        heldSilence.clear();
        return tail;
    }

    private static double blockPeak(double[] block, int length) {
        double peak = 0.0;
        for (int i = 0; i < length; i++) {
            double magnitude = Math.abs(block[i]);
            if (magnitude > peak) {
                peak = magnitude;
            }
        }
        return peak;
    }

    /**
     * Limits whole blocks. Each block is held back by one block so its gain
     * can already account for the peak of the block that follows it.
     */
    public synchronized short[] limitLookahead(short[] samples) {
        if (samples == null || samples.length == 0) {
            return null;
        }
        int carried = carry.length;
        int available = samples.length + carried;
        int blockSamples = (available / BLOCK) * BLOCK;
        int capacity = (heldBlock != null ? heldBlock.length : 0) + blockSamples;
        short[] out = new short[capacity];
        int written = 0;
        for (int blockStart = 0; blockStart < blockSamples; blockStart += BLOCK) {
            double[] block = useBufA ? blockBufA : blockBufB;
            useBufA = !useBufA;
            for (int i = 0; i < BLOCK; i++) {
                int pos = blockStart + i;
                block[i] = pos < carried ? carry[pos] : samples[pos - carried];
            }
            double peak = blockPeak(block, BLOCK);
            written = emitHeld(peak, out, written);
            heldBlock = block;
            heldPeak = peak;
        }
        int rest = available - blockSamples;
        double[] newCarry = new double[rest];
        for (int i = 0; i < rest; i++) {
            int pos = blockSamples + i;
            newCarry[i] = pos < carried ? carry[pos] : samples[pos - carried];
        }
        carry = newCarry;
        if (written == 0) {
            return null;
        }
        return written == capacity ? out : Arrays.copyOf(out, written);
    }

    /** Emits the held block and whatever is left in {@link #carry}. */
    public synchronized short[] flushLimiter() {
        int capacity = (heldBlock != null ? heldBlock.length : 0) + carry.length;
        if (capacity == 0) {
            carry = new double[0];
            heldBlock = null;
            heldPeak = 0.0;
            return null;
        }
        short[] out = new short[capacity];
        double[] rest = carry;
        carry = new double[0];
        double restPeak = rest.length > 0 ? blockPeak(rest, rest.length) : 0.0;
        int written = emitHeld(restPeak, out, 0);
        heldBlock = rest;
        heldPeak = restPeak;
        written = emitHeld(0.0, out, written);
        heldBlock = null;
        heldPeak = 0.0;
        if (written == 0) {
            return null;
        }
        return written == capacity ? out : Arrays.copyOf(out, written);
    }

    /**
     * Writes the held block with a gain ramp from the current limiter gain to
     * the gain that keeps both this block and the next one under the ceiling.
     */
    private int emitHeld(double nextPeak, short[] out, int offset) {
        double[] block = heldBlock;
        if (block == null || block.length == 0) {
            return offset;
        }
        double startGain = Math.min(limiterGain, CEIL / Math.max(heldPeak, 1.0E-9));
        double endGain = Math.min(
                Math.min(1.0, CEIL / Math.max(Math.max(heldPeak, nextPeak), 1.0E-9)),
                Math.min(RELEASE * startGain, 1.0));
        double step = (endGain - startGain) / block.length;
        double gain = startGain;
        for (double sample : block) {
            gain += step;
            long value = Math.round(sample * gain);
            if (value > Short.MAX_VALUE) {
                value = Short.MAX_VALUE;
            } else if (value < Short.MIN_VALUE) {
                value = Short.MIN_VALUE;
            }
            out[offset++] = (short) value;
        }
        limiterGain = endGain;
        return offset;
    }
}

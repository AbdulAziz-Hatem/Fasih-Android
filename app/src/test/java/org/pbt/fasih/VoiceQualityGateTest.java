package org.pbt.fasih;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class VoiceQualityGateTest {
    private static final int SR = VoiceQualityGate.SAMPLE_RATE;

    private static short[] generateTone(double f0Hz, double durationSec, double amp, int padMs) {
        int pad = (SR * padMs) / 1000;
        int speech = (int) Math.round(durationSec * SR);
        short[] out = new short[pad * 2 + speech];
        for (int i = 0; i < out.length; i++) {
            double v = 0.0;
            if (i >= pad && i < pad + speech) {
                double t = (double) (i - pad) / SR;
                v = amp * (0.7 * Math.sin(2.0 * Math.PI * f0Hz * t)
                        + 0.3 * Math.sin(4.0 * Math.PI * f0Hz * t));
            } else {
                v = 0.0002 * Math.sin(i * 0.1); // ~ -74 dBFS floor
            }
            double clamped = Math.max(-32767.0, Math.min(32767.0, v * 32767.0));
            out[i] = (short) Math.round(clamped);
        }
        return out;
    }

    @Test
    public void roomNoiseGateAcceptsQuietAndRejectsNoisy() {
        short[] quietRoom = new short[SR * 3];
        for (int i = 0; i < quietRoom.length; i++) {
            quietRoom[i] = (short) (20.0 * Math.sin(i * 0.13)); // ~ -64 dBFS
        }
        VoiceQualityGate.RoomCheckResult ok = VoiceQualityGate.evaluateRoomNoise(quietRoom);
        assertTrue(ok.passed);
        assertEquals(VoiceQualityGate.FailureReason.NONE, ok.reason);

        short[] noisyRoom = new short[SR * 3];
        for (int i = 0; i < noisyRoom.length; i++) {
            noisyRoom[i] = (short) (1800.0 * Math.sin(i * 0.21)); // ~ -28 dBFS
        }
        VoiceQualityGate.RoomCheckResult fail = VoiceQualityGate.evaluateRoomNoise(noisyRoom);
        assertFalse(fail.passed);
        assertEquals(VoiceQualityGate.FailureReason.NOISY_BACKGROUND, fail.reason);
    }

    @Test
    public void takeGateAcceptsCleanSpeechAndRejectsBadTakes() {
        short[] clean = generateTone(175.0, 2.2, 0.16, 200);
        VoiceQualityGate.TakeResult ok = VoiceQualityGate.evaluateTake(clean, -62.0);
        assertTrue("Expected clean speech to pass, got " + ok.reason, ok.passed);
        assertTrue(ok.estimatedSnrDb >= 18.0);

        short[] clipped = generateTone(175.0, 2.2, 1.4, 200);
        VoiceQualityGate.TakeResult failClip = VoiceQualityGate.evaluateTake(clipped, -62.0);
        assertFalse(failClip.passed);
        assertEquals(VoiceQualityGate.FailureReason.CLIPPING, failClip.reason);

        short[] quiet = generateTone(175.0, 2.2, 0.004, 200);
        VoiceQualityGate.TakeResult failQuiet = VoiceQualityGate.evaluateTake(quiet, -62.0);
        assertFalse(failQuiet.passed);
        assertEquals(VoiceQualityGate.FailureReason.TOO_QUIET, failQuiet.reason);

        short[] tooShort = generateTone(175.0, 0.4, 0.16, 100);
        VoiceQualityGate.TakeResult failShort = VoiceQualityGate.evaluateTake(tooShort, -62.0);
        assertFalse(failShort.passed);
        assertEquals(VoiceQualityGate.FailureReason.TOO_SHORT, failShort.reason);

        // Leading startup zero-frames (60 ms) should not mask noisy room floor
        short[] noisyWithZeros = generateTone(175.0, 2.0, 0.14, 250);
        int zeroLead = (SR * 60) / 1000;
        for (int i = 0; i < noisyWithZeros.length; i++) {
            if (i < zeroLead) {
                noisyWithZeros[i] = 0;
            } else if (i < (SR * 250) / 1000 || i >= noisyWithZeros.length - (SR * 250) / 1000) {
                noisyWithZeros[i] = (short) (1800.0 * Math.sin(i * 0.27)); // ~ -28 dBFS noise
            }
        }
        VoiceQualityGate.TakeResult failNoisy = VoiceQualityGate.evaluateTake(noisyWithZeros, -62.0);
        assertFalse(failNoisy.passed);
        assertTrue(failNoisy.estimatedNoiseDbfs > -40.0);
    }

    @Test
    public void trimSilenceShrinksExcessivePadding() {
        short[] padded = generateTone(140.0, 1.5, 0.15, 1000);
        short[] trimmed = VoiceQualityGate.trimSilence(padded);
        assertTrue(trimmed.length < padded.length);
        assertTrue(trimmed.length >= (int) (1.5 * SR));
    }

    @Test
    public void sanitizeVoiceIdProducesSafeAsciiIdentifier() {
        assertEquals("Tariq_1", VoiceAdaptRunner.sanitizeVoiceId("Tariq_1!!"));
        assertEquals("MyVoice", VoiceAdaptRunner.sanitizeVoiceId("صوتي"));
        assertEquals("MyVoice", VoiceAdaptRunner.sanitizeVoiceId("123bad"));
        assertEquals("MyVoice", VoiceAdaptRunner.sanitizeVoiceId(""));
    }
}

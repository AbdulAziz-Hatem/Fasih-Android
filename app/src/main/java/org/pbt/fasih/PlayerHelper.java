package org.pbt.fasih;

import android.speech.tts.SynthesisCallback;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Writes 16-bit PCM to a {@link SynthesisCallback} in chunks the callback accepts. */
public class PlayerHelper {

    /**
     * @param bufferHolder reusable byte buffer, grown when needed (one element)
     * @param bytesHolder  the backing array of that buffer (one element)
     * @return false when speech was stopped or the callback refused the audio
     */
    public static boolean writeSamples(RHVoiceService service, SynthesisCallback callback,
                                       ByteBuffer[] bufferHolder, byte[][] bytesHolder, short[] samples) {
        if (service != null && !service.isSpeaking()) {
            return false;
        }
        if (samples == null || samples.length == 0) {
            return true;
        }
        int byteCount = samples.length * 2;
        ByteBuffer buffer = bufferHolder[0];
        if (buffer == null || buffer.capacity() < byteCount) {
            buffer = ByteBuffer.allocate(byteCount);
            buffer.order(ByteOrder.LITTLE_ENDIAN);
            bufferHolder[0] = buffer;
            bytesHolder[0] = buffer.array();
        }
        buffer.clear();
        buffer.asShortBuffer().put(samples);
        int maxChunk = callback.getMaxBufferSize();
        byte[] bytes = bytesHolder[0];
        int offset = 0;
        while (offset < byteCount) {
            if (service != null && !service.isSpeaking()) {
                return false;
            }
            int count = Math.min(maxChunk, byteCount - offset);
            if (callback.audioAvailable(bytes, offset, count) != android.speech.tts.TextToSpeech.SUCCESS) {
                return false;
            }
            offset += count;
        }
        return true;
    }
}

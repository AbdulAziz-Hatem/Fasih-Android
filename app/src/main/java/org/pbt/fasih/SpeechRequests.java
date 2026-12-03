package org.pbt.fasih;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tells work done for a speech request that the request has been stopped. When a screen reader
 * moves on quickly, it stops each utterance soon after it starts; the diacritization still running
 * for it (on the synthesis thread or the prefetch thread) then stops at its next check instead of
 * finishing, so it neither delays nor slows the next utterance. Its result is never spoken: the
 * stopped request no longer speaks anything.
 */
final class SpeechRequests {
    private static final AtomicInteger GENERATION = new AtomicInteger();
    private static final ThreadLocal<int[]> OWN = new ThreadLocal<>();

    private SpeechRequests() {
    }

    /** The request being started now. */
    static int current() {
        return GENERATION.get();
    }

    /** Called from onStop(): every request started before is stopped. */
    static void stopAll() {
        GENERATION.incrementAndGet();
    }

    /** The calling thread now works for {@code generation} (see {@link #current}). */
    static void bind(int generation) {
        OWN.set(new int[]{generation});
    }

    static void unbind() {
        OWN.remove();
    }

    /** True on a thread working for a request that has been stopped since; false anywhere else. */
    static boolean isStale() {
        int[] own = OWN.get();
        return own != null && own[0] != GENERATION.get();
    }
}

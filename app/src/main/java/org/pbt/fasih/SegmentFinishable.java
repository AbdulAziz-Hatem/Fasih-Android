package org.pbt.fasih;

/** An audio client that is told where the segments of each voice begin and end. */
public interface SegmentFinishable {
    /** A segment spoken by {@code voice} at {@code volume} (linear, 1 = unchanged) starts. */
    default void beginSegment(String voice, double volume) {
    }

    void finishSegment();
}

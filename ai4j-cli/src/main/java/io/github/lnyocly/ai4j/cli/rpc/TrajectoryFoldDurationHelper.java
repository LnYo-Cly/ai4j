package io.github.lnyocly.ai4j.cli.rpc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persists and replays independent per-segment durations for multi-segment interleaved
 * assistant replies ({@code foldSegmentCount > 1}) so each folded header can display its own
 * elapsed time instead of only the aggregate turn duration.
 *
 * <p>Kept as a standalone helper so the ratcheted {@code TrajectoryLedger} line count does not grow.</p>
 */
public final class TrajectoryFoldDurationHelper {

    /** Metadata key holding the serialized per-segment durations list. */
    public static final String METADATA_KEY = "foldSegmentDurations";
    /** Metadata key holding the number of fold segments in the turn. */
    public static final String SEGMENT_COUNT_KEY = "foldSegmentCount";
    /** Default segment kind when callers do not distinguish thinking vs. steps. */
    public static final String KIND_STEP = "step";
    /** Segment kind for model thinking blocks. */
    public static final String KIND_THINKING = "thinking";

    private TrajectoryFoldDurationHelper() {
    }

    /** Immutable duration record for one fold segment of an assistant reply. */
    public static final class FoldSegmentDuration {
        private final int segmentIndex;
        private final String kind;
        private final long startedAtEpochMs;
        private final long endedAtEpochMs;
        private final long durationMs;

        public FoldSegmentDuration(int segmentIndex, String kind,
                                   long startedAtEpochMs, long endedAtEpochMs, long durationMs) {
            this.segmentIndex = segmentIndex;
            this.kind = (kind == null || kind.trim().isEmpty()) ? KIND_STEP : kind.trim();
            this.startedAtEpochMs = startedAtEpochMs;
            this.endedAtEpochMs = endedAtEpochMs;
            this.durationMs = durationMs < 0L
                    ? Math.max(0L, endedAtEpochMs - startedAtEpochMs)
                    : durationMs;
        }

        public int getSegmentIndex() {
            return segmentIndex;
        }

        public String getKind() {
            return kind;
        }

        public long getStartedAtEpochMs() {
            return startedAtEpochMs;
        }

        public long getEndedAtEpochMs() {
            return endedAtEpochMs;
        }

        public long getDurationMs() {
            return durationMs;
        }
    }

    /**
     * Normalizes a batch of recorded segment durations: drops nulls, sorts by
     * {@code segmentIndex}, and derives missing durations from start/end timestamps.
     */
    public static List<FoldSegmentDuration> recordSegments(List<FoldSegmentDuration> rawSegments) {
        if (rawSegments == null || rawSegments.isEmpty()) {
            return Collections.emptyList();
        }
        List<FoldSegmentDuration> out = new ArrayList<FoldSegmentDuration>();
        for (FoldSegmentDuration segment : rawSegments) {
            if (segment != null) {
                out.add(segment);
            }
        }
        Collections.sort(out, new Comparator<FoldSegmentDuration>() {
            @Override
            public int compare(FoldSegmentDuration a, FoldSegmentDuration b) {
                return Integer.compare(a.getSegmentIndex(), b.getSegmentIndex());
            }
        });
        return out;
    }

    /** Serializes segment durations into a JSON-friendly wire list. */
    public static List<Map<String, Object>> toWireList(List<FoldSegmentDuration> segments) {
        if (segments == null || segments.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(segments.size());
        for (FoldSegmentDuration segment : segments) {
            if (segment == null) {
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<String, Object>();
            entry.put("segmentIndex", Integer.valueOf(segment.getSegmentIndex()));
            entry.put("kind", segment.getKind());
            entry.put("startedAtEpochMs", Long.valueOf(segment.getStartedAtEpochMs()));
            entry.put("endedAtEpochMs", Long.valueOf(segment.getEndedAtEpochMs()));
            entry.put("durationMs", Long.valueOf(segment.getDurationMs()));
            out.add(entry);
        }
        return out;
    }

    /** Parses a wire list (as produced by {@link #toWireList}) back into segment durations. */
    @SuppressWarnings("unchecked")
    public static List<FoldSegmentDuration> fromWireList(Object wire) {
        if (!(wire instanceof List)) {
            return Collections.emptyList();
        }
        List<FoldSegmentDuration> out = new ArrayList<FoldSegmentDuration>();
        int fallbackIndex = 0;
        for (Object item : (List<?>) wire) {
            if (!(item instanceof Map)) {
                fallbackIndex++;
                continue;
            }
            Map<String, Object> map = (Map<String, Object>) item;
            int index = map.get("segmentIndex") instanceof Number
                    ? ((Number) map.get("segmentIndex")).intValue() : fallbackIndex;
            long started = asLong(map.get("startedAtEpochMs"));
            long ended = asLong(map.get("endedAtEpochMs"));
            long duration = map.get("durationMs") instanceof Number
                    ? ((Number) map.get("durationMs")).longValue() : -1L;
            String kind = map.get("kind") == null ? KIND_STEP : String.valueOf(map.get("kind"));
            out.add(new FoldSegmentDuration(index, kind, started, ended, duration));
            fallbackIndex++;
        }
        return recordSegments(out);
    }

    /**
     * Attaches the per-segment durations and segment count to a turn metadata map so they
     * survive persistence and replay for multi-segment interleaved replies.
     */
    public static void attachToTurnMetadata(Map<String, Object> metadata,
                                            List<FoldSegmentDuration> segments) {
        if (metadata == null) {
            return;
        }
        List<FoldSegmentDuration> normalized = recordSegments(segments);
        metadata.put(SEGMENT_COUNT_KEY, Integer.valueOf(normalized.size()));
        metadata.put(METADATA_KEY, toWireList(normalized));
    }

    /** Reads per-segment durations back from a persisted turn metadata map. */
    public static List<FoldSegmentDuration> readFromTurnMetadata(Map<String, Object> metadata) {
        if (metadata == null) {
            return Collections.emptyList();
        }
        return fromWireList(metadata.get(METADATA_KEY));
    }

    /** Returns the fold segment count recorded in turn metadata (0 when absent). */
    public static int segmentCount(Map<String, Object> metadata) {
        if (metadata == null) {
            return 0;
        }
        Object raw = metadata.get(SEGMENT_COUNT_KEY);
        if (raw instanceof Number) {
            return ((Number) raw).intValue();
        }
        return readFromTurnMetadata(metadata).size();
    }

    /** Returns the duration for one segment index, or {@code -1L} when not present. */
    public static long durationForSegment(List<FoldSegmentDuration> segments, int segmentIndex) {
        if (segments == null) {
            return -1L;
        }
        for (FoldSegmentDuration segment : segments) {
            if (segment != null && segment.getSegmentIndex() == segmentIndex) {
                return segment.getDurationMs();
            }
        }
        return -1L;
    }

    private static long asLong(Object raw) {
        if (raw instanceof Number) {
            return ((Number) raw).longValue();
        }
        if (raw == null) {
            return 0L;
        }
        try {
            return Long.parseLong(String.valueOf(raw).trim());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }
}

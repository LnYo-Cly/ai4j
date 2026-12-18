package io.github.lnyocly.ai4j.cli.rpc;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Verifies multi-segment fold durations ({@code foldSegmentCount = 3}) persist to turn metadata
 * and replay with independent per-segment {@code durationMs}.
 */
public class TrajectoryFoldDurationTest {

    @Test
    public void persistsAndReplaysThreeIndependentFoldSegments() {
        List<TrajectoryFoldDurationHelper.FoldSegmentDuration> raw = new ArrayList<TrajectoryFoldDurationHelper.FoldSegmentDuration>();
        raw.add(new TrajectoryFoldDurationHelper.FoldSegmentDuration(2, "step", 3000L, 4200L, 1200L));
        raw.add(new TrajectoryFoldDurationHelper.FoldSegmentDuration(0, "thinking", 1000L, 1600L, 600L));
        raw.add(new TrajectoryFoldDurationHelper.FoldSegmentDuration(1, "step", 1600L, 3000L, -1L));

        List<TrajectoryFoldDurationHelper.FoldSegmentDuration> recorded =
                TrajectoryFoldDurationHelper.recordSegments(raw);
        Assert.assertEquals(3, recorded.size());
        Assert.assertEquals(0, recorded.get(0).getSegmentIndex());
        Assert.assertEquals(1, recorded.get(1).getSegmentIndex());
        Assert.assertEquals(2, recorded.get(2).getSegmentIndex());
        Assert.assertEquals(1400L, recorded.get(1).getDurationMs());

        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        TrajectoryFoldDurationHelper.attachToTurnMetadata(metadata, recorded);
        Assert.assertEquals(3, TrajectoryFoldDurationHelper.segmentCount(metadata));

        // Simulate persistence round-trip through JSON-like nested maps/lists.
        Map<String, Object> replayedMetadata = new LinkedHashMap<String, Object>();
        replayedMetadata.put(TrajectoryFoldDurationHelper.SEGMENT_COUNT_KEY, metadata.get(TrajectoryFoldDurationHelper.SEGMENT_COUNT_KEY));
        List<Map<String, Object>> wire = new ArrayList<Map<String, Object>>();
        for (Object item : (List<?>) metadata.get(TrajectoryFoldDurationHelper.METADATA_KEY)) {
            Map<?, ?> src = (Map<?, ?>) item;
            Map<String, Object> copy = new LinkedHashMap<String, Object>();
            for (Map.Entry<?, ?> e : src.entrySet()) {
                copy.put(String.valueOf(e.getKey()), e.getValue());
            }
            wire.add(copy);
        }
        replayedMetadata.put(TrajectoryFoldDurationHelper.METADATA_KEY, wire);

        List<TrajectoryFoldDurationHelper.FoldSegmentDuration> replayed =
                TrajectoryFoldDurationHelper.readFromTurnMetadata(replayedMetadata);
        Assert.assertEquals(3, replayed.size());
        Assert.assertEquals("thinking", replayed.get(0).getKind());
        Assert.assertEquals(600L, replayed.get(0).getDurationMs());
        Assert.assertEquals(1400L, replayed.get(1).getDurationMs());
        Assert.assertEquals(1200L, replayed.get(2).getDurationMs());
        Assert.assertEquals(600L, TrajectoryFoldDurationHelper.durationForSegment(replayed, 0));
        Assert.assertEquals(1400L, TrajectoryFoldDurationHelper.durationForSegment(replayed, 1));
        Assert.assertEquals(1200L, TrajectoryFoldDurationHelper.durationForSegment(replayed, 2));
        Assert.assertEquals(-1L, TrajectoryFoldDurationHelper.durationForSegment(replayed, 9));
    }

    @Test
    public void emptyOrMissingMetadataYieldsNoSegments() {
        Assert.assertTrue(TrajectoryFoldDurationHelper.readFromTurnMetadata(null).isEmpty());
        Assert.assertTrue(TrajectoryFoldDurationHelper.readFromTurnMetadata(
                Collections.<String, Object>emptyMap()).isEmpty());
        Assert.assertTrue(TrajectoryFoldDurationHelper.fromWireList("not-a-list").isEmpty());
        Assert.assertEquals(0, TrajectoryFoldDurationHelper.segmentCount(null));
    }

    @Test
    public void toWireListRoundTripsThroughFromWireList() {
        List<TrajectoryFoldDurationHelper.FoldSegmentDuration> segments = Arrays.asList(
                new TrajectoryFoldDurationHelper.FoldSegmentDuration(0, null, 10L, 30L, 20L),
                new TrajectoryFoldDurationHelper.FoldSegmentDuration(1, "step", 30L, 100L, 70L));
        List<Map<String, Object>> wire = TrajectoryFoldDurationHelper.toWireList(segments);
        Assert.assertEquals(2, wire.size());
        Assert.assertEquals("step", wire.get(0).get("kind"));
        List<TrajectoryFoldDurationHelper.FoldSegmentDuration> parsed =
                TrajectoryFoldDurationHelper.fromWireList(wire);
        Assert.assertEquals(2, parsed.size());
        Assert.assertEquals(20L, parsed.get(0).getDurationMs());
        Assert.assertEquals(70L, parsed.get(1).getDurationMs());
    }
}

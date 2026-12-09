package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Bounded read-only result from {@link TaskSurfaceOverlapEngine}, carrying honest
 * truncation metadata whenever active tasks exceed the configured scan cap.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class SurfaceOverlapReport {

    @Builder.Default
    private List<SurfaceOverlapAdvisory> overlaps = new ArrayList<SurfaceOverlapAdvisory>();

    private boolean truncated;
    private int candidateCount;
    private int cap;

    public static SurfaceOverlapReport empty(int cap) {
        return SurfaceOverlapReport.builder()
                .overlaps(new ArrayList<SurfaceOverlapAdvisory>())
                .truncated(false)
                .candidateCount(0)
                .cap(cap)
                .build();
    }
}

package io.github.lnyocly.ai4j.rag.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * Result of {@link AuditSampler#sample(BenchmarkReport)}, containing all low-score /
 * entity-contaminated bad cases plus stratified random samples for human review.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AuditSampleSet {

    private String reportRunId;

    private long seed;

    @Builder.Default
    private List<BenchmarkCaseResult> badCases = Collections.emptyList();

    @Builder.Default
    private List<BenchmarkCaseResult> randomSamples = Collections.emptyList();

    @Builder.Default
    private List<BenchmarkCaseResult> allSamples = Collections.emptyList();
}

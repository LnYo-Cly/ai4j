package io.github.lnyocly.ai4j.rag.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.rag.RagEvaluation;
import io.github.lnyocly.ai4j.rag.RagJudgeEvaluation;
import io.github.lnyocly.ai4j.rag.RagResult;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * Per-case execution outcome produced by {@link RagBenchmarkRunner}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class BenchmarkCaseResult {

    private String caseId;

    private String query;

    private RagEvaluation retrievalEvaluation;

    private RagJudgeEvaluation judgeEvaluation;

    private boolean crossEntityContaminated;

    @Builder.Default
    private boolean mustContainPassed = true;

    @Builder.Default
    private boolean mustNotContainPassed = true;

    @Builder.Default
    private FailureAttribution failureAttribution = FailureAttribution.NONE;

    private boolean passed;

    private long latencyMs;

    private long totalTokens;

    @Builder.Default
    private List<String> retrievedHitIds = Collections.emptyList();

    private String answer;

    private RagResult ragResult;
}

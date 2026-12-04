package io.github.lnyocly.ai4j.rag.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Single ground-truth evaluation test case for enterprise RAG retrieval and generation benchmarking.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class EvalCase {

    private String caseId;

    private String query;

    private String dataset;

    @Builder.Default
    private List<String> expectedDocIds = Collections.emptyList();

    @Builder.Default
    private List<String> expectedChunkIds = Collections.emptyList();

    @Builder.Default
    private List<String> targetEntities = Collections.emptyList();

    private String referenceAnswer;

    @Builder.Default
    private List<String> mustContain = Collections.emptyList();

    @Builder.Default
    private List<String> mustNotContain = Collections.emptyList();

    @Builder.Default
    private List<String> tags = Collections.emptyList();

    private String difficulty;

    @Builder.Default
    private Map<String, Object> metadata = Collections.emptyMap();
}

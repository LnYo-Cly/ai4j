package io.github.lnyocly.ai4j.rag.pipeline;

import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagGenerationUsage;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagResult;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * Grounded RAG answer payload returned by {@link RagPipeline#ask} and {@link RagPipeline#askStream}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class RagAskResponse {

    private String query;

    private String answer;

    private RagResult ragResult;

    @Builder.Default
    private List<RagCitation> citations = Collections.emptyList();

    @Builder.Default
    private List<RagCitation> usedCitations = Collections.emptyList();

    @Builder.Default
    private List<String> usedCitationIds = Collections.emptyList();

    @Builder.Default
    private List<RagMediaRef> mediaRefs = Collections.emptyList();

    @Builder.Default
    private RagConfidenceStatus confidenceStatus = RagConfidenceStatus.SUFFICIENT;

    @Builder.Default
    private List<String> candidateEntities = Collections.emptyList();

    private boolean abstained;

    private boolean disambiguationRequested;

    private RagGenerationUsage generationUsage;
}

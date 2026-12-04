package io.github.lnyocly.ai4j.rag.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.rag.RagHit;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * Human-in-the-loop annotation record bridging synthetic generation, online feedback harvesting,
 * gold benchmark dataset curation, and contrastive hard-negative training export.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AnnotationCase {

    public enum Status {
        DRAFT,
        PENDING,
        APPROVED,
        REJECTED
    }

    public enum SourceType {
        MANUAL,
        SYNTHETIC,
        ONLINE_FEEDBACK
    }

    private String annotationId;

    @Builder.Default
    private Status status = Status.DRAFT;

    @Builder.Default
    private SourceType sourceType = SourceType.MANUAL;

    private EvalCase evalCase;

    @Builder.Default
    private List<RagHit> candidateHits = Collections.emptyList();

    @Builder.Default
    private List<String> positiveChunkIds = Collections.emptyList();

    @Builder.Default
    private List<String> hardNegativeChunkIds = Collections.emptyList();

    @Builder.Default
    private FailureAttribution failureAttribution = FailureAttribution.NONE;

    private String annotator;

    private String reviewerNote;

    private long createdAtEpochMs;

    private long updatedAtEpochMs;
}

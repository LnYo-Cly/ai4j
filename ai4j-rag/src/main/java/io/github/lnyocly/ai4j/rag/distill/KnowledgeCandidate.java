package io.github.lnyocly.ai4j.rag.distill;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.rag.RagCitation;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * Candidate knowledge entry distilled from production feedback or conversations, subject to
 * conflict detection and explicit human approval before ingestion into the knowledge base.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class KnowledgeCandidate {

    public enum Status {
        PENDING_REVIEW,
        CONFLICT_DETECTED,
        APPROVED,
        REJECTED
    }

    private String candidateId;

    @Builder.Default
    private Status status = Status.PENDING_REVIEW;

    @Builder.Default
    private KnowledgeLayer layer = KnowledgeLayer.VERIFIED_QA;

    private String question;

    private String canonicalAnswer;

    @Builder.Default
    private List<String> applicabilityEntities = Collections.emptyList();

    private String version;

    private String sourceSessionId;

    private String sourceFeedbackId;

    private Double confidence;

    @Builder.Default
    private List<RagCitation> conflictingCitations = Collections.emptyList();

    private String approvedBy;

    private Long approvedAtEpochMs;

    private Long expiresAtEpochMs;
}

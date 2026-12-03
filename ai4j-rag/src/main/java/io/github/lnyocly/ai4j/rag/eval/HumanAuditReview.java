package io.github.lnyocly.ai4j.rag.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Human audit judgment for a sampled benchmark case, used to calibrate LLM judges via
 * {@link HumanJudgeAgreement}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class HumanAuditReview {

    private String caseId;

    private boolean humanPassed;

    private Double humanFaithfulnessScore;

    private Double humanRelevanceScore;

    private FailureAttribution humanAttribution;

    private String reviewer;

    private String note;
}

package io.github.lnyocly.ai4j.rag.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Calibration statistics comparing human audit verdicts/scores against automated LLM judge outputs.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class HumanJudgeAgreement {

    private int comparedCases;

    private int agreedCases;

    /** Percentage agreement (in [0.0, 1.0]) between human pass/fail verdicts and LLM judge verdicts. */
    private double agreementRate;

    /** Mean absolute error between human faithfulness score and LLM judge faithfulness score. */
    private double faithfulnessMae;

    /** Mean absolute error between human relevance score and LLM judge answer-relevance score. */
    private double relevanceMae;

    /** Overall mean absolute error across all paired numeric scores. */
    private double overallMae;

    private int scoreComparedCount;
}

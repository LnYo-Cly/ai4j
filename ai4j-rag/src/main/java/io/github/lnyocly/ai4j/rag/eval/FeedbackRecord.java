package io.github.lnyocly.ai4j.rag.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.rag.RagResult;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Online user feedback record captured from production RAG interactions for bad-case harvesting
 * and controlled knowledge distillation.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class FeedbackRecord {

    public enum Rating {
        THUMBS_UP,
        THUMBS_DOWN,
        CORRECTED
    }

    private String feedbackId;

    private String sessionId;

    private String query;

    private String answer;

    private String dataset;

    private Rating rating;

    private FailureAttribution failureAttribution;

    private String correctedAnswer;

    private String userComment;

    private RagResult ragResult;

    private String userId;

    private long timestampEpochMs;
}

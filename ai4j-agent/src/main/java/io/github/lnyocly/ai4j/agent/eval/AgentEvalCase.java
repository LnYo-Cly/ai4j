package io.github.lnyocly.ai4j.agent.eval;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.agent.replay.NodeIoRecord;
import io.github.lnyocly.ai4j.rag.RagCitation;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * End-to-end Agent evaluation and fine-tuning flywheel record built from captured
 * {@link NodeIoRecord} traces plus optional human feedback or reference answers.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AgentEvalCase {

    public enum Rating {
        THUMBS_UP,
        THUMBS_DOWN,
        CORRECTED
    }

    private String caseId;

    private String runId;

    private String sessionId;

    private String modelId;

    private String userInput;

    private String systemPrompt;

    @Builder.Default
    private List<CapturedToolCall> toolCalls = Collections.emptyList();

    @Builder.Default
    private List<RagCitation> retrievedCitations = Collections.emptyList();

    private String finalAnswer;

    private String reasoningText;

    private String referenceAnswer;

    private Rating rating;

    private String correctedAnswer;

    private String failureAttribution;

    private Long totalInputTokens;

    private Long totalOutputTokens;

    private Long totalLatencyMs;

    @Builder.Default
    private List<String> tags = Collections.emptyList();

    @Builder.Default
    private Map<String, Object> metadata = Collections.emptyMap();

    /**
     * Original in-memory {@link NodeIoRecord}s captured for this run (when available),
     * enabling live single-variable replay via {@link io.github.lnyocly.ai4j.agent.replay.NodeReplayer}.
     */
    @JsonIgnore
    @Builder.Default
    private List<NodeIoRecord> capturedRecords = Collections.emptyList();

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class CapturedToolCall {
        private String callId;
        private String name;
        private String arguments;
        private String output;
        private Boolean ok;
        private String error;
        private Long durationMs;
        private Object trace;
    }
}

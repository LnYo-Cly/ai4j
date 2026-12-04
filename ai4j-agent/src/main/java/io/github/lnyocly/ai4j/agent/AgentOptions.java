package io.github.lnyocly.ai4j.agent;

import io.github.lnyocly.ai4j.listener.StreamExecutionOptions;
import lombok.Builder;
import lombok.Data;

@Data
@Builder(toBuilder = true)
public class AgentOptions {

    /**
     * A non-positive value means that the runtime has no implicit step cap.
     * Callers that need a bounded invocation must provide a positive value.
     */
    public static final int DEFAULT_MAX_STEPS = 0;

    /**
     * A non-positive value means that the runtime has no implicit wall-clock timeout cap.
     * Callers that need a bounded invocation must provide a positive value.
     */
    public static final long DEFAULT_WALL_CLOCK_TIMEOUT_MS = 0L;
    public static final long UNLIMITED_TOKEN_BUDGET = -1L;
    public static final int DEFAULT_MAX_HEAL_ATTEMPTS = 2;

    @Builder.Default
    private int maxSteps = DEFAULT_MAX_STEPS;

    @Builder.Default
    private boolean stream = false;

    @Builder.Default
    private StreamExecutionOptions streamExecution = StreamExecutionOptions.builder().build();

    @Builder.Default
    private long wallClockTimeoutMillis = DEFAULT_WALL_CLOCK_TIMEOUT_MS;

    @Builder.Default
    private long maxTokenBudget = UNLIMITED_TOKEN_BUDGET;

    @Builder.Default
    private int maxHealAttempts = DEFAULT_MAX_HEAL_ATTEMPTS;
}

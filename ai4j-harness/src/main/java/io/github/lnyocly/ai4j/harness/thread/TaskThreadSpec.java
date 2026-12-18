package io.github.lnyocly.ai4j.harness.thread;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** Creation parameters for a persistent Commander {@code TaskThread}. */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class TaskThreadSpec {

    public static final long DEFAULT_ZERO_ACTIVE_CHILDREN_GRACE_TTL_MS = 60L * 1000L;
    public static final long DEFAULT_MAX_IDLE_TTL_MS = 24L * 60L * 60L * 1000L;

    private String threadId;
    private String scopeKey;
    private String parentTaskId;
    private String parentExecutionId;
    private String commanderActorId;
    @Builder.Default
    private List<String> childExecutionIds = new ArrayList<String>();
    @Builder.Default
    private long zeroActiveChildrenGraceTtlMs = DEFAULT_ZERO_ACTIVE_CHILDREN_GRACE_TTL_MS;
    @Builder.Default
    private long maxIdleTtlMs = DEFAULT_MAX_IDLE_TTL_MS;
}

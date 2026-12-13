package io.github.lnyocly.ai4j.harness;

/**
 * Durable authoritative state store. Implementations must provide atomic update
 * semantics, return detached snapshots from load(), and advance HarnessState.version
 * on every accepted update. Completion uses this version to reject stale gate results.
 */
public interface HarnessStore extends AutoCloseable {

    /**
     * Loads a full detached {@link HarnessState} snapshot.
     *
     * @deprecated Reserved for cold archive, export, and legacy migration paths only.
     *             Hot runtime reads MUST use {@link HarnessIncrementalAccess#of(HarnessStore)}
     *             and indexed entity queries ({@link HarnessIncrementalStore#getEntity},
     *             {@link HarnessIncrementalStore#listEntitiesByType}, etc.).
     */
    @Deprecated
    HarnessState load();

    HarnessState update(HarnessStateMutation mutation);

    @Override
    default void close() {
    }
}

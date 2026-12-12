package io.github.lnyocly.ai4j.harness;

import java.util.Locale;

/**
 * Authoritative availability scope for a task/submission artifact across machines.
 */
public enum ArtifactAvailabilityScope {
    /** Bytes are persisted in the Hub {@link HarnessBlobStore} and downloadable across machines. */
    CENTER_PUBLISHED,
    /** Artifact is referenced via a pushed git commit/branch/path rather than stored in the Hub blob store. */
    REPO_REF,
    /** Artifact exists only on the originating machine and MUST NOT be served from host OS paths. */
    LOCAL_ONLY;

    public static ArtifactAvailabilityScope fromName(String raw) {
        String trimmed = HarnessSupport.trimToNull(raw);
        if (trimmed == null) {
            return null;
        }
        String normalized = trimmed.toUpperCase(Locale.ROOT).replace('-', '_');
        try {
            return ArtifactAvailabilityScope.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw new HarnessValidationException(
                    "Invalid availabilityScope: " + raw + " (expected CENTER_PUBLISHED | REPO_REF | LOCAL_ONLY)");
        }
    }
}

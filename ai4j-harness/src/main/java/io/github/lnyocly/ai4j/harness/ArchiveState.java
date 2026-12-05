package io.github.lnyocly.ai4j.harness;

/**
 * Lifecycle state of an entry in {@code ai4j_harness_archive_index}.
 */
public enum ArchiveState {
    /** Phase 1 soft archive: exported to {@link HarnessBlobStore} and hidden from hot cursors; DB rows still intact. */
    ARCHIVED,
    /** Phase 2 physical purge: verified against {@link HarnessBlobStore} SHA-256 and physically deleted from hot tables. */
    PURGED
}

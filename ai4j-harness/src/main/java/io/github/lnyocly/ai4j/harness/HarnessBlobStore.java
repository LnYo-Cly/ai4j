package io.github.lnyocly.ai4j.harness;

import java.util.Map;

/**
 * Pluggable Claim-Check external blob storage SPI for large execution logs,
 * evidence payloads, and typed artifacts.
 *
 * <p>All implementations MUST enforce tenant-isolated addressing by
 * {@code <tenantId>/<harnessId>/<sha256>}, content-addressed deduplication
 * within {@code (tenantId, harnessId)}, and strict path-traversal rejection.
 * Zero cloud credentials are stored in the Harness database ledger.</p>
 */
public interface HarnessBlobStore extends AutoCloseable {

    /** URI prefix placed in {@code contentRef} or log pointers for offloaded blobs. */
    String BLOB_URI_PREFIX = "harness-blob://";

    /** Stable storage backend identifier persisted in {@code ai4j_harness_blobs.storage_backend}. */
    String getBackendId();

    /**
     * Stores bytes under {@code <tenantId>/<harnessId>/<sha256>} (idempotent and
     * content-addressed per tenant + harness) and returns a metadata record.
     */
    HarnessBlobRecord put(String tenantId,
                          String harnessId,
                          byte[] content,
                          String contentType,
                          String entityType,
                          String entityId,
                          String createdBy,
                          Map<String, Object> metadata);

    /**
     * Reads raw blob bytes for {@code (tenantId, harnessId, sha256)}.
     * Throws {@link HarnessConflictException} with
     * {@link HarnessBlobKeys#ERROR_BLOB_PATH_TRAVERSAL} on invalid segments or
     * {@link HarnessBlobKeys#ERROR_BLOB_NOT_FOUND} when absent.
     */
    byte[] get(String tenantId, String harnessId, String sha256);

    /**
     * Reads raw blob bytes for {@code record} after verifying that
     * {@code callerTenantId} matches {@code record.getTenantId()}.
     */
    byte[] get(String callerTenantId, HarnessBlobRecord record);

    /** Returns {@code true} if the blob exists under {@code (tenantId, harnessId, sha256)}. */
    boolean exists(String tenantId, String harnessId, String sha256);

    /** Deletes the blob under {@code (tenantId, harnessId, sha256)} if present. */
    boolean delete(String tenantId, String harnessId, String sha256);

    @Override
    void close();
}

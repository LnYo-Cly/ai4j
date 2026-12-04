package io.github.lnyocly.ai4j.harness;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.UUID;

/**
 * Default central local-filesystem implementation of {@link HarnessBlobStore}.
 *
 * <p>Stores objects at {@code <rootDir>/<tenantId>/<harnessId>/<sha256>} using
 * atomic temp-file writes, content-addressed deduplication within each
 * {@code (tenantId, harnessId)}, strict path normalization checks, and symlink
 * rejection to prevent directory traversal or cross-tenant reads.</p>
 */
public final class LocalHarnessBlobStore implements HarnessBlobStore {

    public static final String BACKEND_ID = "local";

    private final Path rootDir;

    public LocalHarnessBlobStore(Path rootDir) {
        if (rootDir == null) {
            throw new IllegalArgumentException("blob store root directory is required");
        }
        this.rootDir = rootDir.toAbsolutePath().normalize();
    }

    public Path getRootDir() {
        return rootDir;
    }

    @Override
    public String getBackendId() {
        return BACKEND_ID;
    }

    @Override
    public HarnessBlobRecord put(String tenantId,
                                 String harnessId,
                                 byte[] content,
                                 String contentType,
                                 String entityType,
                                 String entityId,
                                 String createdBy,
                                 Map<String, Object> metadata) {
        String safeTenant = HarnessBlobKeys.requireSafeTenantId(tenantId);
        String safeHarness = HarnessBlobKeys.requireSafeHarnessId(harnessId);
        byte[] bytes = content == null ? new byte[0] : content;
        String sha256 = HarnessBlobKeys.sha256Hex(bytes);
        String key = HarnessBlobKeys.storageKey(safeTenant, safeHarness, sha256);

        Path target = resolveSafePath(safeTenant, safeHarness, sha256);
        try {
            Path parent = target.getParent();
            if (parent == null) {
                throw new HarnessStoreException("invalid blob target path: " + target);
            }
            Files.createDirectories(parent);
            assertNoSymlinkAncestors(safeTenant, parent);

            if (!Files.exists(target)) {
                Path tmp = parent.resolve(".tmp-" + sha256 + "-"
                        + UUID.randomUUID().toString().replace("-", ""));
                try {
                    Files.write(tmp, bytes);
                    try {
                        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException fallback) {
                        if (!Files.exists(target)) {
                            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                        }
                    } catch (java.nio.file.FileAlreadyExistsException dedupRace) {
                        // Content-addressed: identical SHA-256 already written concurrently.
                    }
                } finally {
                    Files.deleteIfExists(tmp);
                }
            } else if (Files.isSymbolicLink(target)) {
                throw new HarnessConflictException(HarnessBlobKeys.ERROR_BLOB_PATH_TRAVERSAL,
                        "blob target must not be a symbolic link: " + key);
            }
        } catch (IOException e) {
            throw new HarnessStoreException("failed to store local blob " + key + ": " + e.getMessage(), e);
        }

        return HarnessBlobRecord.builder()
                .blobId(HarnessSupport.valueOrGenerated(null, "blob_"))
                .tenantId(safeTenant)
                .harnessId(safeHarness)
                .sha256(sha256)
                .storageBackend(BACKEND_ID)
                .storageKey(key)
                .contentType(HarnessSupport.trimToNull(contentType) == null
                        ? "application/octet-stream" : contentType.trim())
                .sizeBytes(bytes.length)
                .entityType(HarnessSupport.trimToNull(entityType))
                .entityId(HarnessSupport.trimToNull(entityId))
                .createdBy(HarnessSupport.trimToNull(createdBy))
                .createdAtEpochMs(HarnessSupport.now())
                .metadata(HarnessSupport.copyMap(metadata))
                .build();
    }

    @Override
    public byte[] get(String tenantId, String harnessId, String sha256) {
        String safeTenant = HarnessBlobKeys.requireSafeTenantId(tenantId);
        String safeHarness = HarnessBlobKeys.requireSafeHarnessId(harnessId);
        String safeSha = HarnessBlobKeys.requireSafeSha256(sha256);
        Path target = resolveSafePath(safeTenant, safeHarness, safeSha);
        if (!Files.exists(target)) {
            throw new HarnessConflictException(HarnessBlobKeys.ERROR_BLOB_NOT_FOUND,
                    "blob not found: " + HarnessBlobKeys.storageKey(safeTenant, safeHarness, safeSha));
        }
        if (Files.isSymbolicLink(target) || Files.isDirectory(target)) {
            throw new HarnessConflictException(HarnessBlobKeys.ERROR_BLOB_PATH_TRAVERSAL,
                    "illegal blob file type: " + HarnessBlobKeys.storageKey(safeTenant, safeHarness, safeSha));
        }
        try {
            assertNoSymlinkAncestors(safeTenant, target.getParent());
            return Files.readAllBytes(target);
        } catch (IOException e) {
            throw new HarnessStoreException("failed to read local blob: " + e.getMessage(), e);
        }
    }

    @Override
    public byte[] get(String callerTenantId, HarnessBlobRecord record) {
        HarnessBlobKeys.assertTenantMatch(callerTenantId, record);
        return get(record.getTenantId(), record.getHarnessId(), record.getSha256());
    }

    @Override
    public boolean exists(String tenantId, String harnessId, String sha256) {
        String safeTenant = HarnessBlobKeys.requireSafeTenantId(tenantId);
        String safeHarness = HarnessBlobKeys.requireSafeHarnessId(harnessId);
        String safeSha = HarnessBlobKeys.requireSafeSha256(sha256);
        Path target = resolveSafePath(safeTenant, safeHarness, safeSha);
        return Files.isRegularFile(target) && !Files.isSymbolicLink(target);
    }

    @Override
    public boolean delete(String tenantId, String harnessId, String sha256) {
        String safeTenant = HarnessBlobKeys.requireSafeTenantId(tenantId);
        String safeHarness = HarnessBlobKeys.requireSafeHarnessId(harnessId);
        String safeSha = HarnessBlobKeys.requireSafeSha256(sha256);
        Path target = resolveSafePath(safeTenant, safeHarness, safeSha);
        if (Files.isSymbolicLink(target)) {
            throw new HarnessConflictException(HarnessBlobKeys.ERROR_BLOB_PATH_TRAVERSAL,
                    "refusing to delete symbolic link: " + safeSha);
        }
        try {
            return Files.deleteIfExists(target);
        } catch (IOException e) {
            throw new HarnessStoreException("failed to delete local blob: " + e.getMessage(), e);
        }
    }

    @Override
    public void close() {
        // Nothing to release for local filesystem store.
    }

    private Path resolveSafePath(String safeTenant, String safeHarness, String safeSha) {
        Path tenantRoot = rootDir.resolve(safeTenant).normalize();
        if (!tenantRoot.startsWith(rootDir)) {
            throw new HarnessConflictException(HarnessBlobKeys.ERROR_BLOB_PATH_TRAVERSAL,
                    "tenant path escaped blob root: " + safeTenant);
        }
        Path target = tenantRoot.resolve(safeHarness).resolve(safeSha).normalize();
        if (!target.startsWith(tenantRoot)) {
            throw new HarnessConflictException(HarnessBlobKeys.ERROR_BLOB_PATH_TRAVERSAL,
                    "blob path escaped tenant root: " + safeHarness + "/" + safeSha);
        }
        return target;
    }

    private void assertNoSymlinkAncestors(String safeTenant, Path dir) {
        Path tenantRoot = rootDir.resolve(safeTenant).normalize();
        if (Files.isSymbolicLink(rootDir) || Files.isSymbolicLink(tenantRoot)) {
            throw new HarnessConflictException(HarnessBlobKeys.ERROR_BLOB_PATH_TRAVERSAL,
                    "blob directory must not be a symbolic link");
        }
        if (dir != null && Files.isSymbolicLink(dir)) {
            throw new HarnessConflictException(HarnessBlobKeys.ERROR_BLOB_PATH_TRAVERSAL,
                    "blob harness directory must not be a symbolic link");
        }
    }
}

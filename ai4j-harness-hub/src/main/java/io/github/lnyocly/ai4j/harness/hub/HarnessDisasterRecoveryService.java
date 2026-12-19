package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.HarnessBlobKeys;
import io.github.lnyocly.ai4j.harness.HarnessBlobStore;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.WriterEpochFence;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Backup and isolated empty-database disaster recovery service for {@code ai4j-harness-hub}
 * ({@code T28}). Exports all Harness JDBC ledger tables together with {@link HarnessBlobStore}
 * payloads into a checksummed bundle, restores into an isolated empty JDBC database and empty
 * {@link HarnessBlobStore}, verifies SHA-256 blob integrity, increments
 * {@code restoreAuthorityEpoch}, and strictly fences stale pre-restore leases and node tokens.
 */
public final class HarnessDisasterRecoveryService {

    public static final String MANIFEST_FILE_NAME = "backup-manifest.json";
    public static final String ERROR_EPOCH_FENCED = "EPOCH_FENCED";
    public static final String ERROR_STALE_AUTHORITY_AFTER_RESTORE = "STALE_AUTHORITY_AFTER_RESTORE";
    public static final String ERROR_BLOB_INTEGRITY_MISMATCH = "BLOB_INTEGRITY_MISMATCH";
    public static final String ERROR_TARGET_NOT_EMPTY = "TARGET_DATABASE_NOT_EMPTY";
    public static final String ERROR_BACKUP_CORRUPTED = "BACKUP_CORRUPTED";

    private static final String TABLE_HEADS = "ai4j_harness_heads";
    private static final String TABLE_EVENTS = "ai4j_harness_events";
    private static final String TABLE_ENTITIES = "ai4j_harness_entities";
    private static final String TABLE_LEASES = "ai4j_harness_leases";
    private static final String TABLE_BLOBS = "ai4j_harness_blobs";
    private static final String TABLE_NODES = "ai4j_harness_nodes";

    public HarnessBackupManifest exportBackup(DataSource sourceDs,
                                              HarnessBlobStore sourceBlobStore,
                                              Path backupDir) {
        return exportBackup(sourceDs, sourceBlobStore, backupDir, null);
    }

    /**
     * Exports a versioned backup bundle from {@code sourceDs} and {@code sourceBlobStore}
     * into {@code backupDir}. Pass explicit {@code explicitTenants} when connecting to
     * PostgreSQL under non-superuser {@code FORCE ROW LEVEL SECURITY}.
     */
    public HarnessBackupManifest exportBackup(DataSource sourceDs,
                                              HarnessBlobStore sourceBlobStore,
                                              Path backupDir,
                                              List<String> explicitTenants) {
        if (sourceDs == null || sourceBlobStore == null || backupDir == null) {
            throw new IllegalArgumentException("sourceDs, sourceBlobStore, and backupDir are required");
        }
        HarnessSqlDialect dialect = HarnessSqlDialect.detect(sourceDs);
        Path root = backupDir.toAbsolutePath().normalize();
        Path tablesDir = root.resolve("tables");
        Path blobsDir = root.resolve("blobs");
        ensureDirectories(tablesDir, blobsDir);

        Set<String> presentTables = HarnessDisasterRecoverySql.listExistingTables(sourceDs, dialect);
        List<String> tenants = (explicitTenants != null && !explicitTenants.isEmpty())
                ? normalizeTenants(explicitTenants)
                : HarnessDisasterRecoverySql.collectDistinctTenants(sourceDs, dialect, presentTables);

        String backupId = "bkp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        long now = System.currentTimeMillis();
        long[] maxEpoch = new long[]{0L};
        Map<String, Long> tableRowCounts = new LinkedHashMap<String, Long>();
        Map<String, String> tableFiles = new LinkedHashMap<String, String>();
        Map<String, String> tableChecksums = new LinkedHashMap<String, String>();
        Map<String, Long> entityCounts = new LinkedHashMap<String, Long>();
        List<HarnessBackupManifest.BlobEntry> blobEntries = new ArrayList<HarnessBackupManifest.BlobEntry>();
        Set<String> seenBlobKeys = new LinkedHashSet<String>();

        for (H2ToPostgresMigrationSql.TableSpec spec : H2ToPostgresMigrationSql.ALL_TABLES) {
            if (!presentTables.contains(spec.tableName)) {
                continue;
            }
            List<List<Object>> allRows = new ArrayList<List<Object>>();
            for (String tenantId : tenants) {
                List<List<Object>> tenantRows = HarnessDisasterRecoverySql.readTableRowsForTenant(
                        sourceDs, dialect, spec, tenantId);
                for (List<Object> row : tenantRows) {
                    inspectRowForManifest(spec.tableName, row, maxEpoch, entityCounts,
                            sourceBlobStore, blobsDir, blobEntries, seenBlobKeys);
                    allRows.add(row);
                }
            }
            String relFile = "tables/" + spec.tableName + ".json";
            byte[] jsonBytes = HarnessJson.toJson(allRows).getBytes(StandardCharsets.UTF_8);
            writeBytes(root.resolve(relFile), jsonBytes);
            tableRowCounts.put(spec.tableName, Long.valueOf(allRows.size()));
            tableFiles.put(spec.tableName, relFile);
            tableChecksums.put(spec.tableName, HarnessBlobKeys.sha256Hex(jsonBytes));
        }

        HarnessBackupManifest manifest = new HarnessBackupManifest();
        manifest.setSchemaVersion(HarnessBackupManifest.SCHEMA_VERSION);
        manifest.setBackupId(backupId);
        manifest.setCreatedAtEpochMs(now);
        manifest.setSourceDialect(dialect.name());
        manifest.setTenants(tenants);
        manifest.setPreviousAuthorityEpoch(maxEpoch[0]);
        manifest.setTableRowCounts(tableRowCounts);
        manifest.setTableFiles(tableFiles);
        manifest.setTableChecksums(tableChecksums);
        manifest.setEntityCounts(entityCounts);
        manifest.setBlobs(blobEntries);

        writeBytes(root.resolve(MANIFEST_FILE_NAME),
                HarnessJson.toJson(manifest).getBytes(StandardCharsets.UTF_8));
        return manifest;
    }

    /**
     * Restores a backup bundle into an isolated empty JDBC target database and empty
     * {@link HarnessBlobStore}, verifying SHA-256 checksums, bumping {@code restoreAuthorityEpoch},
     * and fencing all pre-restore leases and edge node authorities.
     */
    public HarnessBackupManifest.RestoreReport restoreIntoEmptyTarget(Path backupDir,
                                                                      DataSource targetDs,
                                                                      HarnessBlobStore targetBlobStore) {
        if (backupDir == null || targetDs == null || targetBlobStore == null) {
            throw new IllegalArgumentException("backupDir, targetDs, and targetBlobStore are required");
        }
        Path root = backupDir.toAbsolutePath().normalize();
        HarnessBackupManifest manifest = readAndValidateManifest(root);
        HarnessSqlDialect targetDialect = HarnessSqlDialect.detect(targetDs);

        boolean hasDirectory = manifest.getTableFiles().containsKey("ai4j_harness_directory_depts")
                || manifest.getTableFiles().containsKey("ai4j_harness_directory_members");
        HarnessDisasterRecoverySql.initializeTargetSchema(targetDs, targetDialect, hasDirectory);
        assertTargetDatabaseIsEmpty(targetDs, targetDialect, manifest.getTenants());

        int blobsRestored = 0;
        int blobsVerified = 0;
        for (HarnessBackupManifest.BlobEntry blob : manifest.getBlobs()) {
            byte[] bytes = readBytes(resolveSafeChild(root, blob.getRelativeFile()));
            String actualSha = HarnessBlobKeys.sha256Hex(bytes);
            if (!actualSha.equalsIgnoreCase(blob.getSha256())) {
                throw new HarnessConflictException(ERROR_BLOB_INTEGRITY_MISMATCH,
                        "Blob SHA-256 mismatch for " + blob.getStorageKey()
                                + ": expected=" + blob.getSha256() + ", actual=" + actualSha);
            }
            targetBlobStore.put(blob.getTenantId(), blob.getHarnessId(), bytes,
                    blob.getContentType(), blob.getEntityType(), blob.getEntityId(),
                    blob.getCreatedBy(), blob.getMetadata());
            blobsRestored++;

            byte[] readBack = targetBlobStore.get(blob.getTenantId(), blob.getHarnessId(), blob.getSha256());
            if (!HarnessBlobKeys.sha256Hex(readBack).equalsIgnoreCase(blob.getSha256())) {
                throw new HarnessConflictException(ERROR_BLOB_INTEGRITY_MISMATCH,
                        "Restored blob read-back verification failed for " + blob.getStorageKey());
            }
            blobsVerified++;
        }

        Map<String, List<List<Object>>> rowsByTable = loadAndVerifyTableDumps(root, manifest);
        long restoreAuthorityEpoch = Math.max(1L, manifest.getPreviousAuthorityEpoch() + 1L);
        long restoreNow = System.currentTimeMillis();
        Map<String, Long> restoredByTable = new LinkedHashMap<String, Long>();
        int[] fencedCounters = new int[]{0, 0};

        for (String tenantId : manifest.getTenants()) {
            restoreSingleTenant(targetDs, targetDialect, tenantId, manifest.getBackupId(),
                    restoreAuthorityEpoch, restoreNow, rowsByTable, restoredByTable, fencedCounters);
        }
        long totalRows = 0L;
        for (Long count : restoredByTable.values()) {
            totalRows += count.longValue();
        }

        long[] readable = countReadableGovernanceEntities(targetDs, targetDialect, manifest.getTenants());
        boolean verified = blobsRestored == manifest.getBlobs().size()
                && blobsVerified == manifest.getBlobs().size()
                && restoreAuthorityEpoch > manifest.getPreviousAuthorityEpoch();

        return new HarnessBackupManifest.RestoreReport(
                manifest.getBackupId(), targetDialect.name(), manifest.getTenants(),
                totalRows, restoredByTable, blobsRestored, blobsVerified,
                manifest.getPreviousAuthorityEpoch(), restoreAuthorityEpoch,
                fencedCounters[0], fencedCounters[1],
                readable[0], readable[1], readable[2], verified);
    }

    /**
     * Strictly enforces post-restore write authority: rejects any stale pre-restore epoch or
     * pre-restore node token with structured {@code EPOCH_FENCED} /
     * {@code STALE_AUTHORITY_AFTER_RESTORE} conflict errors.
     */
    public void verifyPostRestoreWriteAuthority(HarnessCommandGateway gateway,
                                                String nodeId,
                                                long presentedAuthorityEpoch) {
        if (gateway == null) {
            throw new IllegalArgumentException("HarnessCommandGateway is required");
        }
        WriterEpochFence fence = gateway.currentWriterEpoch();
        long currentEpoch = fence == null ? 0L : fence.getEpoch();
        if (presentedAuthorityEpoch < currentEpoch) {
            throw new HarnessConflictException(ERROR_EPOCH_FENCED,
                    ERROR_STALE_AUTHORITY_AFTER_RESTORE + ": presented authority epoch "
                            + presentedAuthorityEpoch + " is stale behind restored authority epoch " + currentEpoch);
        }
        if (nodeId != null && !nodeId.trim().isEmpty()) {
            FleetNodeRecord node = gateway.getState().getFleetNodes().get(nodeId.trim());
            if (node == null || node.getStatus() != FleetNodeStatus.ACTIVE
                    || node.getWriterEpochAtJoin() < currentEpoch) {
                throw new HarnessConflictException(ERROR_STALE_AUTHORITY_AFTER_RESTORE,
                        ERROR_EPOCH_FENCED + ": node '" + nodeId + "' holds stale pre-restore authority"
                                + " (required epoch >= " + currentEpoch + "); re-enroll node after restore");
            }
        }
    }

    private static Map<String, List<List<Object>>> loadAndVerifyTableDumps(Path root,
                                                                           HarnessBackupManifest manifest) {
        Map<String, List<List<Object>>> rowsByTable = new LinkedHashMap<String, List<List<Object>>>();
        for (H2ToPostgresMigrationSql.TableSpec spec : H2ToPostgresMigrationSql.ALL_TABLES) {
            String relFile = manifest.getTableFiles().get(spec.tableName);
            if (relFile == null) {
                continue;
            }
            byte[] raw = readBytes(resolveSafeChild(root, relFile));
            String expectedSha = manifest.getTableChecksums().get(spec.tableName);
            if (expectedSha == null || !expectedSha.equalsIgnoreCase(HarnessBlobKeys.sha256Hex(raw))) {
                throw new HarnessConflictException(ERROR_BACKUP_CORRUPTED,
                        "Table dump checksum mismatch for " + spec.tableName);
            }
            rowsByTable.put(spec.tableName, parseTableRows(raw));
        }
        return rowsByTable;
    }

    private static void restoreSingleTenant(DataSource targetDs,
                                            HarnessSqlDialect dialect,
                                            String tenantId,
                                            String backupId,
                                            long restoreAuthorityEpoch,
                                            long restoreNow,
                                            Map<String, List<List<Object>>> rowsByTable,
                                            Map<String, Long> restoredByTable,
                                            int[] fencedCounters) {
        try (Connection conn = targetDs.getConnection()) {
            boolean originalAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                if (dialect == HarnessSqlDialect.POSTGRESQL) {
                    HarnessDisasterRecoverySql.bindPgTenant(conn, tenantId);
                }
                for (H2ToPostgresMigrationSql.TableSpec spec : H2ToPostgresMigrationSql.ALL_TABLES) {
                    List<List<Object>> tableRows = rowsByTable.get(spec.tableName);
                    if (tableRows == null || tableRows.isEmpty()) {
                        continue;
                    }
                    String insertSql = dialect == HarnessSqlDialect.POSTGRESQL
                            ? spec.pgUpsertSql
                            : HarnessDisasterRecoverySql.H2_INSERT_BY_TABLE.get(spec.tableName);
                    long inserted = 0L;
                    try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                        for (List<Object> rawRow : tableRows) {
                            if (rawRow.isEmpty() || !tenantId.equals(asString(rawRow.get(0)))) {
                                continue;
                            }
                            List<Object> row = transformRowForRestore(spec.tableName, rawRow, backupId,
                                    restoreAuthorityEpoch, restoreNow, fencedCounters);
                            HarnessDisasterRecoverySql.bindRowValues(ps, row, spec.columnTypes);
                            ps.addBatch();
                            inserted++;
                            if (inserted % 200L == 0L) {
                                ps.executeBatch();
                            }
                        }
                        if (inserted % 200L != 0L) {
                            ps.executeBatch();
                        }
                    }
                    Long prev = restoredByTable.get(spec.tableName);
                    restoredByTable.put(spec.tableName, Long.valueOf((prev == null ? 0L : prev.longValue()) + inserted));
                }
                conn.commit();
            } catch (SQLException ex) {
                HarnessDisasterRecoverySql.rollbackQuietly(conn);
                throw new IllegalStateException("Failed restoring tenant '" + tenantId + "': " + ex.getMessage(), ex);
            } catch (RuntimeException ex) {
                HarnessDisasterRecoverySql.rollbackQuietly(conn);
                throw ex;
            } finally {
                HarnessDisasterRecoverySql.restoreAutoCommitQuietly(conn, originalAutoCommit);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Connection error restoring tenant '" + tenantId + "'", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> transformRowForRestore(String tableName,
                                                       List<Object> rawRow,
                                                       String backupId,
                                                       long restoreAuthorityEpoch,
                                                       long restoreNow,
                                                       int[] fencedCounters) {
        List<Object> row = new ArrayList<Object>(rawRow);
        if (TABLE_HEADS.equals(tableName)) {
            row.set(5, Long.valueOf(restoreAuthorityEpoch));
            row.set(6, "restore-authority:" + backupId);
            row.set(7, Long.valueOf(restoreNow));
            row.set(9, Long.valueOf(restoreNow));
        } else if (TABLE_EVENTS.equals(tableName)) {
            // Backups exported before the event schema_version column existed carry 14
            // columns; restore them as legacy v1 events instead of binding NULL.
            if (row.size() < 15) {
                row.add(Integer.valueOf(HarnessEventRecord.LEGACY_SCHEMA_VERSION));
            }
        } else if (TABLE_LEASES.equals(tableName)) {
            String status = asString(row.get(8));
            if (!"RELEASED".equalsIgnoreCase(status) && !"EXPIRED".equalsIgnoreCase(status)) {
                row.set(8, "EXPIRED");
                row.set(14, Long.valueOf(restoreNow));
                row.set(16, Long.valueOf(restoreNow));
                String payloadJson = asString(row.get(17));
                if (payloadJson != null && !payloadJson.trim().isEmpty()) {
                    Map<String, Object> payload = new LinkedHashMap<String, Object>(HarnessJson.parseMap(payloadJson));
                    payload.put("status", "EXPIRED");
                    payload.put("releasedAtEpochMs", Long.valueOf(restoreNow));
                    Object rawMeta = payload.get("metadata");
                    Map<String, Object> meta = rawMeta instanceof Map
                            ? new LinkedHashMap<String, Object>((Map<String, Object>) rawMeta)
                            : new LinkedHashMap<String, Object>();
                    meta.put("fencedByRestoreEpoch", Long.valueOf(restoreAuthorityEpoch));
                    meta.put("fenceCode", ERROR_STALE_AUTHORITY_AFTER_RESTORE);
                    payload.put("metadata", meta);
                    row.set(17, HarnessJson.toJson(payload));
                }
                fencedCounters[0]++;
            }
        } else if (TABLE_NODES.equals(tableName)) {
            String status = asString(row.get(5));
            if (!"REVOKED".equalsIgnoreCase(status)) {
                String reason = ERROR_STALE_AUTHORITY_AFTER_RESTORE + ":epoch=" + restoreAuthorityEpoch;
                row.set(5, FleetNodeStatus.REVOKED.name());
                row.set(19, Long.valueOf(restoreNow));
                row.set(20, reason);
                row.set(22, Long.valueOf(restoreNow));
                String payloadJson = asString(row.get(23));
                if (payloadJson != null && !payloadJson.trim().isEmpty()) {
                    Map<String, Object> payload = new LinkedHashMap<String, Object>(HarnessJson.parseMap(payloadJson));
                    payload.put("status", FleetNodeStatus.REVOKED.name());
                    payload.put("unregisteredAtEpochMs", Long.valueOf(restoreNow));
                    payload.put("unregisterReason", reason);
                    row.set(23, HarnessJson.toJson(payload));
                }
                fencedCounters[1]++;
            }
        }
        return row;
    }

    private static void inspectRowForManifest(String tableName,
                                              List<Object> row,
                                              long[] maxEpoch,
                                              Map<String, Long> entityCounts,
                                              HarnessBlobStore sourceBlobStore,
                                              Path blobsDir,
                                              List<HarnessBackupManifest.BlobEntry> blobEntries,
                                              Set<String> seenBlobKeys) {
        if (TABLE_HEADS.equals(tableName)) {
            maxEpoch[0] = Math.max(maxEpoch[0], asLong(row.get(5)));
        } else if (TABLE_LEASES.equals(tableName)) {
            maxEpoch[0] = Math.max(maxEpoch[0], asLong(row.get(9)));
        } else if (TABLE_NODES.equals(tableName)) {
            maxEpoch[0] = Math.max(maxEpoch[0], asLong(row.get(10)));
        } else if (TABLE_ENTITIES.equals(tableName)) {
            String type = asString(row.get(2));
            if (type != null) {
                Long prev = entityCounts.get(type);
                entityCounts.put(type, Long.valueOf((prev == null ? 0L : prev.longValue()) + 1L));
            }
        } else if (TABLE_BLOBS.equals(tableName)) {
            String tenantId = asString(row.get(0));
            String harnessId = asString(row.get(1));
            String sha256 = asString(row.get(3));
            String key = HarnessBlobKeys.storageKey(tenantId, harnessId, sha256);
            if (!seenBlobKeys.add(key)) {
                return;
            }
            byte[] payload = sourceBlobStore.get(tenantId, harnessId, sha256);
            if (!HarnessBlobKeys.sha256Hex(payload).equalsIgnoreCase(sha256)) {
                throw new HarnessConflictException(ERROR_BLOB_INTEGRITY_MISMATCH,
                        "Source blob checksum mismatch on export for " + key);
            }
            String relFile = "blobs/" + key;
            Path target = blobsDir.resolve(key).normalize();
            ensureDirectories(target.getParent());
            writeBytes(target, payload);

            HarnessBackupManifest.BlobEntry entry = new HarnessBackupManifest.BlobEntry();
            entry.setBlobId(asString(row.get(2)));
            entry.setTenantId(tenantId);
            entry.setHarnessId(harnessId);
            entry.setSha256(sha256);
            entry.setStorageBackend(asString(row.get(4)));
            entry.setStorageKey(asString(row.get(5)));
            entry.setContentType(asString(row.get(6)));
            entry.setSizeBytes(payload.length);
            entry.setEntityType(asString(row.get(8)));
            entry.setEntityId(asString(row.get(9)));
            entry.setCreatedBy(asString(row.get(10)));
            entry.setCreatedAtEpochMs(asLong(row.get(11)));
            String metaJson = asString(row.get(12));
            if (metaJson != null && !metaJson.trim().isEmpty()) {
                entry.setMetadata(HarnessJson.parseMap(metaJson));
            }
            entry.setRelativeFile(relFile);
            blobEntries.add(entry);
        }
    }

    private static void assertTargetDatabaseIsEmpty(DataSource targetDs,
                                                    HarnessSqlDialect dialect,
                                                    List<String> tenants) {
        try (Connection conn = targetDs.getConnection()) {
            if (dialect == HarnessSqlDialect.H2) {
                if (HarnessDisasterRecoverySql.querySingleLong(conn, HarnessDisasterRecoverySql.H2_COUNT_HEADS_SQL) > 0L
                        || HarnessDisasterRecoverySql.querySingleLong(conn, HarnessDisasterRecoverySql.H2_COUNT_ENTITIES_SQL) > 0L
                        || HarnessDisasterRecoverySql.querySingleLong(conn, HarnessDisasterRecoverySql.H2_COUNT_EVENTS_SQL) > 0L) {
                    throw new HarnessConflictException(ERROR_TARGET_NOT_EMPTY,
                            "Isolated restore target database must be empty before restore");
                }
                return;
            }
            boolean originalAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                for (String tenantId : tenants) {
                    HarnessDisasterRecoverySql.bindPgTenant(conn, tenantId);
                    if (HarnessDisasterRecoverySql.querySingleLong(conn, HarnessDisasterRecoverySql.H2_COUNT_HEADS_SQL) > 0L
                            || HarnessDisasterRecoverySql.querySingleLong(conn, HarnessDisasterRecoverySql.H2_COUNT_ENTITIES_SQL) > 0L
                            || HarnessDisasterRecoverySql.querySingleLong(conn, HarnessDisasterRecoverySql.H2_COUNT_EVENTS_SQL) > 0L) {
                        throw new HarnessConflictException(ERROR_TARGET_NOT_EMPTY,
                                "Isolated restore target PostgreSQL database is not empty for tenant " + tenantId);
                    }
                }
            } finally {
                HarnessDisasterRecoverySql.rollbackQuietly(conn);
                HarnessDisasterRecoverySql.restoreAutoCommitQuietly(conn, originalAutoCommit);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed checking target database emptiness: " + ex.getMessage(), ex);
        }
    }

    private static long[] countReadableGovernanceEntities(DataSource targetDs,
                                                          HarnessSqlDialect dialect,
                                                          List<String> tenants) {
        long submissions = 0L;
        long decisions = 0L;
        long artifacts = 0L;
        try (Connection conn = targetDs.getConnection()) {
            boolean originalAutoCommit = conn.getAutoCommit();
            if (dialect == HarnessSqlDialect.POSTGRESQL) {
                conn.setAutoCommit(false);
            }
            try {
                for (String tenantId : tenants) {
                    if (dialect == HarnessSqlDialect.POSTGRESQL) {
                        HarnessDisasterRecoverySql.bindPgTenant(conn, tenantId);
                    }
                    try (PreparedStatement ps = conn.prepareStatement(HarnessDisasterRecoverySql.COUNT_ENTITIES_BY_TYPE_SQL)) {
                        ps.setString(1, tenantId);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                String type = rs.getString(1);
                                long cnt = rs.getLong(2);
                                if ("SUBMISSION".equals(type)) {
                                    submissions += cnt;
                                } else if ("DECISION".equals(type)) {
                                    decisions += cnt;
                                } else if ("TYPED_ARTIFACT".equals(type)) {
                                    artifacts += cnt;
                                }
                            }
                        }
                    }
                }
            } finally {
                if (dialect == HarnessSqlDialect.POSTGRESQL) {
                    HarnessDisasterRecoverySql.rollbackQuietly(conn);
                    HarnessDisasterRecoverySql.restoreAutoCommitQuietly(conn, originalAutoCommit);
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed counting restored governance entities: " + ex.getMessage(), ex);
        }
        return new long[]{submissions, decisions, artifacts};
    }

    private static HarnessBackupManifest readAndValidateManifest(Path root) {
        Path manifestPath = root.resolve(MANIFEST_FILE_NAME);
        if (!Files.isRegularFile(manifestPath)) {
            throw new HarnessConflictException(ERROR_BACKUP_CORRUPTED, "Backup manifest missing at " + manifestPath);
        }
        HarnessBackupManifest manifest = HarnessJson.fromJson(
                new String(readBytes(manifestPath), StandardCharsets.UTF_8), HarnessBackupManifest.class);
        if (manifest == null || !HarnessBackupManifest.SCHEMA_VERSION.equals(manifest.getSchemaVersion())) {
            throw new HarnessConflictException(ERROR_BACKUP_CORRUPTED, "Unsupported backup manifest schema version");
        }
        return manifest;
    }

    @SuppressWarnings("unchecked")
    private static List<List<Object>> parseTableRows(byte[] raw) {
        List<Object> outer = HarnessJson.fromJson(new String(raw, StandardCharsets.UTF_8), List.class);
        if (outer == null) {
            return Collections.emptyList();
        }
        List<List<Object>> rows = new ArrayList<List<Object>>(outer.size());
        for (Object item : outer) {
            if (item instanceof List) {
                rows.add((List<Object>) item);
            }
        }
        return rows;
    }

    private static Path resolveSafeChild(Path root, String relativePath) {
        if (relativePath == null || relativePath.trim().isEmpty()) {
            throw new HarnessConflictException(ERROR_BACKUP_CORRUPTED, "Empty relative path in backup manifest");
        }
        Path resolved = root.resolve(relativePath).toAbsolutePath().normalize();
        if (!resolved.startsWith(root)) {
            throw new HarnessConflictException(ERROR_BACKUP_CORRUPTED, "Path traversal rejected: " + relativePath);
        }
        return resolved;
    }

    private static List<String> normalizeTenants(List<String> raw) {
        Set<String> set = new TreeSet<String>();
        for (String t : raw) {
            if (t != null && !t.trim().isEmpty()) {
                set.add(t.trim());
            }
        }
        return new ArrayList<String>(set);
    }

    private static String asString(Object val) {
        return val == null ? null : String.valueOf(val);
    }

    private static long asLong(Object val) {
        if (val instanceof Number) {
            return ((Number) val).longValue();
        }
        return val == null ? 0L : Long.parseLong(String.valueOf(val));
    }

    private static void ensureDirectories(Path... dirs) {
        for (Path dir : dirs) {
            if (dir != null) {
                try {
                    Files.createDirectories(dir);
                } catch (IOException ex) {
                    throw new IllegalStateException("Cannot create directory: " + dir, ex);
                }
            }
        }
    }

    private static void writeBytes(Path path, byte[] bytes) {
        try {
            Files.write(path, bytes);
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot write backup file: " + path, ex);
        }
    }

    private static byte[] readBytes(Path path) {
        try {
            return Files.readAllBytes(path);
        } catch (IOException ex) {
            throw new HarnessConflictException(ERROR_BACKUP_CORRUPTED, "Missing or unreadable backup file: " + path);
        }
    }
}

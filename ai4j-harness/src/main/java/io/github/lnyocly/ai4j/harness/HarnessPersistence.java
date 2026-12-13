package io.github.lnyocly.ai4j.harness;

import javax.sql.DataSource;
import java.nio.file.Path;

/** Factory and lifecycle wrapper for a durable Harness store. */
public final class HarnessPersistence implements AutoCloseable {

    private final HarnessStore store;
    private final String harnessId;

    private HarnessPersistence(HarnessStore store, String harnessId) {
        this.store = store;
        this.harnessId = harnessId;
    }

    public static HarnessPersistence file(Path directory) {
        return file(FileHarnessConfig.builder().directory(directory).build());
    }

    public static HarnessPersistence file(FileHarnessConfig config) {
        if (config == null || config.getDirectory() == null) {
            throw new IllegalArgumentException("file harness directory is required");
        }
        String harnessId = normalizeHarnessId(config.getHarnessId());
        return new HarnessPersistence(new FileHarnessStore(config.toBuilder().harnessId(harnessId).build()), harnessId);
    }

    public static HarnessPersistence jdbc(DataSource dataSource, String harnessId) {
        String normalized = normalizeHarnessId(harnessId);
        return new HarnessPersistence(new JdbcHarnessStore(dataSource, normalized), normalized);
    }

    public static HarnessPersistence jdbc(DataSource dataSource,
                                          String harnessId,
                                          int journalRetentionVersions) {
        String normalized = normalizeHarnessId(harnessId);
        return new HarnessPersistence(new JdbcHarnessStore(dataSource, normalized,
                journalRetentionVersions), normalized);
    }

    /** Creates a JDBC persistence wrapper pinned to an explicit tenant id. */
    public static HarnessPersistence jdbcForTenant(DataSource dataSource,
                                                   String tenantId,
                                                   String harnessId) {
        String normalized = normalizeHarnessId(harnessId);
        return new HarnessPersistence(JdbcHarnessStore.forTenant(dataSource, tenantId, normalized), normalized);
    }

    /** Creates a multi-tenant JDBC persistence wrapper requiring {@link TenantContext} per call. */
    public static HarnessPersistence jdbcMultiTenant(DataSource dataSource, String harnessId) {
        String normalized = normalizeHarnessId(harnessId);
        return new HarnessPersistence(JdbcHarnessStore.multiTenant(dataSource, normalized), normalized);
    }

    /** Wraps a pre-configured {@link JdbcHarnessStore}. */
    public static HarnessPersistence jdbc(JdbcHarnessStore store) {
        if (store == null) {
            throw new IllegalArgumentException("JdbcHarnessStore is required");
        }
        return new HarnessPersistence(store, store.getHarnessId());
    }

    public HarnessStore getStore() {
        return store;
    }

    HarnessStore openStore() {
        return store;
    }

    boolean ownsStore(HarnessStore candidate) {
        return candidate != null && store == candidate;
    }

    public String getHarnessId() {
        return harnessId;
    }

    @Override
    public void close() {
        store.close();
    }

    private static String normalizeHarnessId(String value) {
        if (value == null || value.trim().isEmpty()) {
            return "default";
        }
        return value.trim();
    }
}

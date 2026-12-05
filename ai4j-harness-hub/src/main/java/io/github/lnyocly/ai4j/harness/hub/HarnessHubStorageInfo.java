package io.github.lnyocly.ai4j.harness.hub;

/**
 * Immutable summary of the resolved storage backend for {@code ai4j-harness-hub}
 * (never contains credentials).
 */
public final class HarnessHubStorageInfo {

    private final String mode;
    private final String dialect;
    private final String sanitizedUrl;
    private final String dataDir;

    public HarnessHubStorageInfo(String mode, String dialect, String sanitizedUrl, String dataDir) {
        this.mode = mode;
        this.dialect = dialect;
        this.sanitizedUrl = sanitizedUrl;
        this.dataDir = dataDir;
    }

    public String getMode() {
        return mode;
    }

    public String getDialect() {
        return dialect;
    }

    public String getSanitizedUrl() {
        return sanitizedUrl;
    }

    public String getDataDir() {
        return dataDir;
    }
}

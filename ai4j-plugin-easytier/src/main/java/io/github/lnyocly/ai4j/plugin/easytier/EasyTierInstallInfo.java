package io.github.lnyocly.ai4j.plugin.easytier;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Host detection result for externally-installed {@code easytier-core} and {@code easytier-cli} binaries.
 */
public final class EasyTierInstallInfo {

    public static final String DEFAULT_INSTALL_GUIDANCE =
            "Install EasyTier externally (https://github.com/EasyTier/EasyTier/releases) and ensure easytier-core and easytier-cli are on PATH, or configure AI4J_EASYTIER_CORE_BIN / AI4J_EASYTIER_CLI_BIN.";

    private final boolean available;
    private final String coreBinaryPath;
    private final String cliBinaryPath;
    private final String version;
    private final String message;
    private final String installGuidance;

    public EasyTierInstallInfo(boolean available,
                               String coreBinaryPath,
                               String cliBinaryPath,
                               String version,
                               String message,
                               String installGuidance) {
        this.available = available;
        this.coreBinaryPath = coreBinaryPath;
        this.cliBinaryPath = cliBinaryPath;
        this.version = version;
        this.message = message;
        this.installGuidance = installGuidance == null ? DEFAULT_INSTALL_GUIDANCE : installGuidance;
    }

    public boolean isAvailable() {
        return available;
    }

    public String getCoreBinaryPath() {
        return coreBinaryPath;
    }

    public String getCliBinaryPath() {
        return cliBinaryPath;
    }

    public String getVersion() {
        return version;
    }

    public String getMessage() {
        return message;
    }

    public String getInstallGuidance() {
        return installGuidance;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("available", Boolean.valueOf(available));
        out.put("coreBinaryPath", coreBinaryPath);
        out.put("cliBinaryPath", cliBinaryPath);
        out.put("version", version);
        out.put("message", message);
        out.put("installGuidance", installGuidance);
        return out;
    }
}

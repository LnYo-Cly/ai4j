package io.github.lnyocly.ai4j.plugin.auth.directory;

import java.util.Locale;

/**
 * Supported enterprise organization directory platforms for read-only mirroring.
 */
public enum DirectoryProviderType {

    FEISHU("feishu", "https://open.feishu.cn", "0"),
    DINGTALK("dingtalk", "https://oapi.dingtalk.com", "1"),
    WECOM("wecom", "https://qyapi.weixin.qq.com", "1");

    private final String id;
    private final String defaultApiBaseUrl;
    private final String defaultRootDepartmentId;

    DirectoryProviderType(String id, String defaultApiBaseUrl, String defaultRootDepartmentId) {
        this.id = id;
        this.defaultApiBaseUrl = defaultApiBaseUrl;
        this.defaultRootDepartmentId = defaultRootDepartmentId;
    }

    public String getId() {
        return id;
    }

    public String getDefaultApiBaseUrl() {
        return defaultApiBaseUrl;
    }

    public String getDefaultRootDepartmentId() {
        return defaultRootDepartmentId;
    }

    public static DirectoryProviderType fromId(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("directory provider type must not be null");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (DirectoryProviderType value : values()) {
            if (value.id.equals(normalized) || value.name().toLowerCase(Locale.ROOT).equals(normalized)) {
                return value;
            }
        }
        throw new IllegalArgumentException("unsupported directory provider type: " + raw);
    }
}

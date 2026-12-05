package io.github.lnyocly.ai4j.plugin.auth.directory;

/**
 * Strictly read-only SPI for fetching an organization directory snapshot from an external
 * enterprise HR/IM platform (Feishu, DingTalk, or WeCom).
 *
 * <p>By contract, implementations MUST NEVER expose write-back operations to external HR/IM systems.</p>
 */
public interface EnterpriseDirectoryClient {

    /** Platform supported by this read-only client. */
    DirectoryProviderType providerType();

    /**
     * Fetches the visible departments and active members for the tenant specified by {@code config}.
     */
    DirectorySnapshot fetchSnapshot(TenantDirectoryConfig config);
}

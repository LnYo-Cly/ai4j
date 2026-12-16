package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TenantContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves effective per-tenant {@link HubAuthModels.HubAuthSettings} by merging
 * DB-persisted Web Admin overrides on top of environment / Spring property defaults,
 * backed by a short-TTL bounded L1 cache to eliminate DB hot-path amplification under high QPS.
 */
final class HubAuthSettingsResolver {

    private static final long CACHE_TTL_MILLIS = 5_000L;
    private static final int MAX_CACHE_ENTRIES = 2_048;

    private final JdbcHubAuthStore store;
    private final HarnessHubProperties properties;
    private final ConcurrentHashMap<String, CachedSettings> cache = new ConcurrentHashMap<String, CachedSettings>();

    HubAuthSettingsResolver(JdbcHubAuthStore store, HarnessHubProperties properties) {
        this.store = store;
        this.properties = properties == null ? new HarnessHubProperties() : properties;
    }

    HubAuthModels.HubAuthSettings resolve(String tenantId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        long now = System.currentTimeMillis();
        CachedSettings hit = cache.get(normTenant);
        if (hit != null && hit.expiresAtEpochMs > now) {
            return hit.settings.copy();
        }
        HubAuthModels.HubAuthSettings envDefaults = buildEnvDefaults();
        HubAuthModels.HubAuthSettings stored = store.loadSettings(normTenant);
        HubAuthModels.HubAuthSettings resolved;
        if (stored == null) {
            resolved = envDefaults;
        } else {
            HubAuthModels.HubAuthSettings merged = stored.copy();
            if (HarnessSupport.trimToNull(merged.oidcClientSecret) == null
                    && HarnessSupport.trimToNull(envDefaults.oidcClientSecret) != null) {
                merged.oidcClientSecret = envDefaults.oidcClientSecret;
            }
            if (HarnessSupport.trimToNull(merged.proxySharedSecret) == null
                    && HarnessSupport.trimToNull(envDefaults.proxySharedSecret) != null) {
                merged.proxySharedSecret = envDefaults.proxySharedSecret;
            }
            resolved = merged;
        }
        if (cache.size() >= MAX_CACHE_ENTRIES) {
            cache.clear();
        }
        cache.put(normTenant, new CachedSettings(resolved.copy(), now + CACHE_TTL_MILLIS));
        return resolved;
    }

    void invalidateCache(String tenantId) {
        if (tenantId == null) {
            cache.clear();
        } else {
            cache.remove(TenantContext.normalizeTenantId(tenantId));
        }
    }

    private static final class CachedSettings {
        final HubAuthModels.HubAuthSettings settings;
        final long expiresAtEpochMs;

        CachedSettings(HubAuthModels.HubAuthSettings settings, long expiresAtEpochMs) {
            this.settings = settings;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }
    }

    HubAuthModels.HubAuthSettings update(String tenantId, Map<String, Object> patch) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        HubAuthModels.HubAuthSettings current = resolve(normTenant);
        if (patch == null) {
            return current;
        }
        if (patch.containsKey("oidcEnabled")) {
            current.oidcEnabled = asBoolean(patch.get("oidcEnabled"), current.oidcEnabled);
        }
        if (patch.containsKey("oidcDisplayName")) {
            current.oidcDisplayName = asString(patch.get("oidcDisplayName"), current.oidcDisplayName);
        }
        if (patch.containsKey("oidcIssuer")) {
            current.oidcIssuer = asString(patch.get("oidcIssuer"), "");
        }
        if (patch.containsKey("oidcClientId")) {
            current.oidcClientId = asString(patch.get("oidcClientId"), "");
        }
        if (patch.containsKey("oidcClientSecret")) {
            String nextSecret = asString(patch.get("oidcClientSecret"), "");
            if (!nextSecret.isEmpty()) {
                current.oidcClientSecret = nextSecret;
            }
        }
        if (asBoolean(patch.get("clearOidcClientSecret"), false)) {
            current.oidcClientSecret = "";
        }
        if (patch.containsKey("oidcAuthorizationEndpoint")) {
            current.oidcAuthorizationEndpoint = asString(patch.get("oidcAuthorizationEndpoint"), "");
        }
        if (patch.containsKey("oidcTokenEndpoint")) {
            current.oidcTokenEndpoint = asString(patch.get("oidcTokenEndpoint"), "");
        }
        if (patch.containsKey("oidcJwksUri")) {
            current.oidcJwksUri = asString(patch.get("oidcJwksUri"), "");
        }
        if (patch.containsKey("oidcScopes")) {
            current.oidcScopes = asString(patch.get("oidcScopes"), "openid profile email");
        }
        if (patch.containsKey("oidcSubjectClaim")) {
            current.oidcSubjectClaim = asString(patch.get("oidcSubjectClaim"), "sub");
        }
        if (patch.containsKey("oidcEmailClaim")) {
            current.oidcEmailClaim = asString(patch.get("oidcEmailClaim"), "email");
        }
        if (patch.containsKey("oidcNameClaim")) {
            current.oidcNameClaim = asString(patch.get("oidcNameClaim"), "name");
        }
        if (patch.containsKey("oidcRolesClaim")) {
            current.oidcRolesClaim = asString(patch.get("oidcRolesClaim"), "roles");
        }
        if (patch.containsKey("oidcTenantClaim")) {
            current.oidcTenantClaim = asString(patch.get("oidcTenantClaim"), "tenant_id");
        }
        if (patch.containsKey("oidcAdminGroups")) {
            current.oidcAdminGroups = asStringList(patch.get("oidcAdminGroups"));
        }

        if (patch.containsKey("proxyEnabled")) {
            current.proxyEnabled = asBoolean(patch.get("proxyEnabled"), current.proxyEnabled);
        }
        if (patch.containsKey("proxyDisplayName")) {
            current.proxyDisplayName = asString(patch.get("proxyDisplayName"), current.proxyDisplayName);
        }
        if (patch.containsKey("proxyUserHeader")) {
            current.proxyUserHeader = asString(patch.get("proxyUserHeader"), "X-Forwarded-User");
        }
        if (patch.containsKey("proxyEmailHeader")) {
            current.proxyEmailHeader = asString(patch.get("proxyEmailHeader"), "X-Forwarded-Email");
        }
        if (patch.containsKey("proxyNameHeader")) {
            current.proxyNameHeader = asString(patch.get("proxyNameHeader"), "X-Forwarded-Preferred-Username");
        }
        if (patch.containsKey("proxyGroupsHeader")) {
            current.proxyGroupsHeader = asString(patch.get("proxyGroupsHeader"), "X-Forwarded-Groups");
        }
        if (patch.containsKey("proxyTenantHeader")) {
            current.proxyTenantHeader = asString(patch.get("proxyTenantHeader"), "X-Ai4j-Tenant-Id");
        }
        if (patch.containsKey("proxySharedSecret")) {
            String nextSecret = asString(patch.get("proxySharedSecret"), "");
            if (!nextSecret.isEmpty()) {
                current.proxySharedSecret = nextSecret;
            }
        }
        if (asBoolean(patch.get("clearProxySharedSecret"), false)) {
            current.proxySharedSecret = "";
        }
        if (patch.containsKey("proxyAdminGroups")) {
            current.proxyAdminGroups = asStringList(patch.get("proxyAdminGroups"));
        }
        if (patch.containsKey("bootstrapAdminEmails")) {
            current.bootstrapAdminEmails = asStringList(patch.get("bootstrapAdminEmails"));
        }
        HubAuthModels.HubAuthSettings saved = store.saveSettings(normTenant, current);
        invalidateCache(normTenant);
        return saved;
    }

    private HubAuthModels.HubAuthSettings buildEnvDefaults() {
        HubAuthModels.HubAuthSettings s = new HubAuthModels.HubAuthSettings();
        HarnessHubProperties.Auth auth = properties.getAuth();
        if (auth != null) {
            s.oidcEnabled = auth.isOidcEnabled();
            s.oidcDisplayName = fallback(auth.getOidcDisplayName(), s.oidcDisplayName);
            s.oidcIssuer = fallback(auth.getOidcIssuer(), "");
            s.oidcClientId = fallback(auth.getOidcClientId(), "");
            s.oidcClientSecret = fallback(auth.getOidcClientSecret(), "");
            s.oidcAuthorizationEndpoint = fallback(auth.getOidcAuthorizationEndpoint(), "");
            s.oidcTokenEndpoint = fallback(auth.getOidcTokenEndpoint(), "");
            s.oidcJwksUri = fallback(auth.getOidcJwksUri(), "");
            s.oidcScopes = fallback(auth.getOidcScopes(), s.oidcScopes);
            s.oidcAdminGroups = parseCsv(auth.getOidcAdminGroups());

            s.proxyEnabled = auth.isProxyEnabled();
            s.proxyDisplayName = fallback(auth.getProxyDisplayName(), s.proxyDisplayName);
            s.proxyUserHeader = fallback(auth.getProxyUserHeader(), s.proxyUserHeader);
            s.proxyEmailHeader = fallback(auth.getProxyEmailHeader(), s.proxyEmailHeader);
            s.proxyNameHeader = fallback(auth.getProxyNameHeader(), s.proxyNameHeader);
            s.proxyGroupsHeader = fallback(auth.getProxyGroupsHeader(), s.proxyGroupsHeader);
            s.proxyTenantHeader = fallback(auth.getProxyTenantHeader(), s.proxyTenantHeader);
            s.proxySharedSecret = fallback(auth.getProxySharedSecret(), "");
            s.proxyAdminGroups = parseCsv(auth.getProxyAdminGroups());
            s.bootstrapAdminEmails = parseCsv(auth.getBootstrapAdminEmails());
        }
        return s;
    }

    static List<String> parseCsv(String raw) {
        List<String> out = new ArrayList<String>();
        if (raw == null || raw.trim().isEmpty()) {
            return out;
        }
        for (String part : raw.split("[,;\\s]+")) {
            String trimmed = HarnessSupport.trimToNull(part);
            if (trimmed != null && !out.contains(trimmed)) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static List<String> asStringList(Object value) {
        if (value == null) {
            return new ArrayList<String>();
        }
        if (value instanceof String) {
            return parseCsv((String) value);
        }
        List<String> out = new ArrayList<String>();
        if (value instanceof Iterable) {
            for (Object item : (Iterable<?>) value) {
                String trimmed = item == null ? null : HarnessSupport.trimToNull(String.valueOf(item));
                if (trimmed != null && !out.contains(trimmed)) {
                    out.add(trimmed);
                }
            }
        }
        return out;
    }

    private static String asString(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String trimmed = String.valueOf(value).trim();
        return trimmed.isEmpty() ? fallback : trimmed;
    }

    private static boolean asBoolean(Object value, boolean fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        String s = String.valueOf(value).trim();
        if ("true".equalsIgnoreCase(s)) {
            return true;
        }
        if ("false".equalsIgnoreCase(s)) {
            return false;
        }
        return fallback;
    }

    private static String fallback(String value, String def) {
        String trimmed = HarnessSupport.trimToNull(value);
        return trimmed == null ? def : trimmed;
    }
}

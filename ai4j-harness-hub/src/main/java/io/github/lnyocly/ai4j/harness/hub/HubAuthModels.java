package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.auth.TenantRole;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Domain models for Hub managed accounts, durable sessions, and dynamic OIDC / Trusted Proxy settings.
 */
final class HubAuthModels {

    private HubAuthModels() {
    }

    static final class HubAccountRecord {
        String tenantId;
        String principalId;
        String username;
        String displayName;
        String email;
        String passwordHash;
        Set<TenantRole> roles = new LinkedHashSet<TenantRole>();
        boolean root;
        boolean active = true;
        long createdAtEpochMs;
        long updatedAtEpochMs;

        Map<String, Object> toPublicView() {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("tenantId", tenantId);
            out.put("principalId", principalId);
            out.put("username", username);
            out.put("displayName", displayName);
            out.put("email", email);
            List<String> roleNames = new ArrayList<String>();
            if (roles != null) {
                for (TenantRole role : roles) {
                    if (role != null) {
                        roleNames.add(role.name());
                    }
                }
            }
            out.put("roles", roleNames);
            out.put("isRoot", Boolean.valueOf(root));
            out.put("active", Boolean.valueOf(active));
            out.put("createdAtEpochMs", Long.valueOf(createdAtEpochMs));
            out.put("updatedAtEpochMs", Long.valueOf(updatedAtEpochMs));
            return out;
        }
    }

    static final class HubSessionRecord {
        String tenantId;
        String tokenHash;
        String principalId;
        String displayName;
        String email;
        Set<TenantRole> roles = new LinkedHashSet<TenantRole>();
        String authSource;
        String deviceId;
        long issuedAtEpochMs;
        long expiresAtEpochMs;
        boolean revoked;
    }

    static final class HubAuthSettings {
        boolean oidcEnabled;
        String oidcDisplayName = "Enterprise SSO (OIDC)";
        String oidcIssuer = "";
        String oidcClientId = "";
        String oidcClientSecret = "";
        String oidcAuthorizationEndpoint = "";
        String oidcTokenEndpoint = "";
        String oidcJwksUri = "";
        String oidcScopes = "openid profile email";
        String oidcSubjectClaim = "sub";
        String oidcEmailClaim = "email";
        String oidcNameClaim = "name";
        String oidcRolesClaim = "roles";
        String oidcTenantClaim = "tenant_id";
        List<String> oidcAdminGroups = new ArrayList<String>();

        boolean proxyEnabled;
        String proxyDisplayName = "Corporate Gateway (Beyond / Proxy)";
        String proxyUserHeader = "X-Forwarded-User";
        String proxyEmailHeader = "X-Forwarded-Email";
        String proxyNameHeader = "X-Forwarded-Preferred-Username";
        String proxyGroupsHeader = "X-Forwarded-Groups";
        String proxyTenantHeader = "X-Ai4j-Tenant-Id";
        String proxySharedSecret = "";
        List<String> proxyAdminGroups = new ArrayList<String>();

        List<String> bootstrapAdminEmails = new ArrayList<String>();
        long updatedAtEpochMs;

        HubAuthSettings copy() {
            HubAuthSettings c = new HubAuthSettings();
            c.oidcEnabled = this.oidcEnabled;
            c.oidcDisplayName = this.oidcDisplayName;
            c.oidcIssuer = this.oidcIssuer;
            c.oidcClientId = this.oidcClientId;
            c.oidcClientSecret = this.oidcClientSecret;
            c.oidcAuthorizationEndpoint = this.oidcAuthorizationEndpoint;
            c.oidcTokenEndpoint = this.oidcTokenEndpoint;
            c.oidcJwksUri = this.oidcJwksUri;
            c.oidcScopes = this.oidcScopes;
            c.oidcSubjectClaim = this.oidcSubjectClaim;
            c.oidcEmailClaim = this.oidcEmailClaim;
            c.oidcNameClaim = this.oidcNameClaim;
            c.oidcRolesClaim = this.oidcRolesClaim;
            c.oidcTenantClaim = this.oidcTenantClaim;
            c.oidcAdminGroups = this.oidcAdminGroups == null
                    ? new ArrayList<String>() : new ArrayList<String>(this.oidcAdminGroups);
            c.proxyEnabled = this.proxyEnabled;
            c.proxyDisplayName = this.proxyDisplayName;
            c.proxyUserHeader = this.proxyUserHeader;
            c.proxyEmailHeader = this.proxyEmailHeader;
            c.proxyNameHeader = this.proxyNameHeader;
            c.proxyGroupsHeader = this.proxyGroupsHeader;
            c.proxyTenantHeader = this.proxyTenantHeader;
            c.proxySharedSecret = this.proxySharedSecret;
            c.proxyAdminGroups = this.proxyAdminGroups == null
                    ? new ArrayList<String>() : new ArrayList<String>(this.proxyAdminGroups);
            c.bootstrapAdminEmails = this.bootstrapAdminEmails == null
                    ? new ArrayList<String>() : new ArrayList<String>(this.bootstrapAdminEmails);
            c.updatedAtEpochMs = this.updatedAtEpochMs;
            return c;
        }

        /** Returns an admin-readable view that NEVER leaks raw OIDC client secret or proxy shared secret. */
        Map<String, Object> toSanitizedAdminView(String tenantId) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("tenantId", tenantId);
            out.put("oidcEnabled", Boolean.valueOf(oidcEnabled));
            out.put("oidcDisplayName", safe(oidcDisplayName, "Enterprise SSO (OIDC)"));
            out.put("oidcIssuer", safe(oidcIssuer, ""));
            out.put("oidcClientId", safe(oidcClientId, ""));
            out.put("oidcClientSecretConfigured", Boolean.valueOf(oidcClientSecret != null && !oidcClientSecret.trim().isEmpty()));
            out.put("oidcAuthorizationEndpoint", safe(oidcAuthorizationEndpoint, ""));
            out.put("oidcTokenEndpoint", safe(oidcTokenEndpoint, ""));
            out.put("oidcJwksUri", safe(oidcJwksUri, ""));
            out.put("oidcScopes", safe(oidcScopes, "openid profile email"));
            out.put("oidcSubjectClaim", safe(oidcSubjectClaim, "sub"));
            out.put("oidcEmailClaim", safe(oidcEmailClaim, "email"));
            out.put("oidcNameClaim", safe(oidcNameClaim, "name"));
            out.put("oidcRolesClaim", safe(oidcRolesClaim, "roles"));
            out.put("oidcTenantClaim", safe(oidcTenantClaim, "tenant_id"));
            out.put("oidcAdminGroups", oidcAdminGroups == null ? Collections.emptyList() : oidcAdminGroups);

            out.put("proxyEnabled", Boolean.valueOf(proxyEnabled));
            out.put("proxyDisplayName", safe(proxyDisplayName, "Corporate Gateway (Beyond / Proxy)"));
            out.put("proxyUserHeader", safe(proxyUserHeader, "X-Forwarded-User"));
            out.put("proxyEmailHeader", safe(proxyEmailHeader, "X-Forwarded-Email"));
            out.put("proxyNameHeader", safe(proxyNameHeader, "X-Forwarded-Preferred-Username"));
            out.put("proxyGroupsHeader", safe(proxyGroupsHeader, "X-Forwarded-Groups"));
            out.put("proxyTenantHeader", safe(proxyTenantHeader, "X-Ai4j-Tenant-Id"));
            out.put("proxySharedSecretConfigured", Boolean.valueOf(proxySharedSecret != null && !proxySharedSecret.trim().isEmpty()));
            out.put("proxyAdminGroups", proxyAdminGroups == null ? Collections.emptyList() : proxyAdminGroups);
            out.put("bootstrapAdminEmails", bootstrapAdminEmails == null ? Collections.emptyList() : bootstrapAdminEmails);
            out.put("updatedAtEpochMs", Long.valueOf(updatedAtEpochMs));
            return out;
        }

        private static String safe(String v, String fallback) {
            return v == null || v.trim().isEmpty() ? fallback : v.trim();
        }
    }
}

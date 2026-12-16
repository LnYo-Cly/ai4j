package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.plugin.auth.oidc.OidcAuthConfig;
import io.github.lnyocly.ai4j.plugin.auth.oidc.OidcHttpFetcher;
import io.github.lnyocly.ai4j.plugin.auth.oidc.OidcJwtVerifier;

import org.springframework.beans.factory.DisposableBean;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Orchestrates browser OIDC Authorization Code + PKCE (S256), Beyond / Zero-Trust Trusted Proxy
 * header exchange, and short-lived single-use {@code sso_*} handoff codes for both Web GUI and Desktop.
 */
final class HubSsoFlowService implements DisposableBean {

    static final long PENDING_STATE_TTL_MILLIS = 5L * 60L * 1000L;
    static final long ONE_TIME_CODE_TTL_MILLIS = 120_000L;
    private static final long DISCOVERY_CACHE_TTL_MILLIS = 5L * 60L * 1000L;
    private static final long SSO_PRUNE_INTERVAL_MILLIS = 5L * 60L * 1000L;
    private static final String FLOW_KIND_OIDC_STATE = "OIDC_STATE";
    private static final String FLOW_KIND_SSO_GRANT = "SSO_GRANT";

    interface TokenExchangeClient {
        Map<String, Object> exchangeAuthorizationCode(String tokenEndpoint,
                                                      String clientId,
                                                      String clientSecret,
                                                      String code,
                                                      String redirectUri,
                                                      String codeVerifier);

        Map<String, Object> fetchDiscoveryDocument(String discoveryUrl);
    }

    private final JdbcHubAuthStore authStore;
    private final HubAuthSettingsResolver settingsResolver;
    private final HubManagedIdentityProvider hubAuth;
    private final JdbcRbacAuthorizer rbacAuthorizer;
    private final String defaultTenantId;
    private final TokenExchangeClient tokenClient;
    private final OidcHttpFetcher oidcHttpFetcher;
    private final LongSupplier clock;

    private final ConcurrentHashMap<String, CachedDiscovery> discoveryCache =
            new ConcurrentHashMap<String, CachedDiscovery>();
    private final AtomicLong lastPruneEpochMs = new AtomicLong(0L);
    private final ExecutorService pruneExecutor = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "ai4j-hub-sso-prune");
            t.setDaemon(true);
            return t;
        }
    });

    HubSsoFlowService(JdbcHubAuthStore authStore,
                      HubAuthSettingsResolver settingsResolver,
                      HubManagedIdentityProvider hubAuth,
                      JdbcRbacAuthorizer rbacAuthorizer,
                      String defaultTenantId) {
        this(authStore, settingsResolver, hubAuth, rbacAuthorizer, defaultTenantId,
                new JdkTokenExchangeClient(), new OidcHttpFetcher.JdkDefault(), System::currentTimeMillis);
    }

    HubSsoFlowService(JdbcHubAuthStore authStore,
                      HubAuthSettingsResolver settingsResolver,
                      HubManagedIdentityProvider hubAuth,
                      JdbcRbacAuthorizer rbacAuthorizer,
                      String defaultTenantId,
                      TokenExchangeClient tokenClient,
                      OidcHttpFetcher oidcHttpFetcher,
                      LongSupplier clock) {
        this.authStore = authStore;
        this.settingsResolver = settingsResolver;
        this.hubAuth = hubAuth;
        this.rbacAuthorizer = rbacAuthorizer;
        this.defaultTenantId = TenantContext.normalizeTenantId(defaultTenantId);
        this.tokenClient = tokenClient == null ? new JdkTokenExchangeClient() : tokenClient;
        this.oidcHttpFetcher = oidcHttpFetcher == null ? new OidcHttpFetcher.JdkDefault() : oidcHttpFetcher;
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    String buildOidcAuthorizeUrl(String tenantId,
                                 String clientMode,
                                 String callbackBaseUrl,
                                 String desktopRedirectUri,
                                 String desktopState) {
        String normTenant = resolveTenant(tenantId);
        HubAuthModels.HubAuthSettings s = settingsResolver.resolve(normTenant);
        if (!s.oidcEnabled) {
            throw new HarnessValidationException("OIDC_DISABLED", "OIDC SSO is not enabled for tenant " + normTenant);
        }
        String clientId = HarnessSupport.trimToNull(s.oidcClientId);
        if (clientId == null) {
            throw new HarnessValidationException("OIDC_MISCONFIGURED", "oidcClientId is required");
        }
        String authEndpoint = resolveAuthorizationEndpoint(s);
        if (authEndpoint == null) {
            throw new HarnessValidationException("OIDC_MISCONFIGURED", "oidcAuthorizationEndpoint or oidcIssuer discovery is required");
        }
        boolean desktop = "desktop".equalsIgnoreCase(HarnessSupport.trimToNull(clientMode));
        String validatedLoopback = desktop ? validateLoopbackRedirectUri(desktopRedirectUri) : null;
        String serverCallbackUri = trimTrailingSlash(callbackBaseUrl) + "/api/harness/auth/oidc/callback";

        String state = HubPasswordCrypto.generateOpaqueSecret("st_", 24);
        String codeVerifier = HubPasswordCrypto.generateOpaqueSecret("", 32);
        String codeChallenge = HubPasswordCrypto.pkceS256Challenge(codeVerifier);
        long now = clock.getAsLong();
        schedulePruneExpiredSsoFlows(now);
        PendingAuthState pending = new PendingAuthState(
                normTenant, codeVerifier, serverCallbackUri, desktop, validatedLoopback,
                HarnessSupport.trimToNull(desktopState), now + PENDING_STATE_TTL_MILLIS);
        authStore.insertSsoFlow(
                HubPasswordCrypto.sha256Hex(state), FLOW_KIND_OIDC_STATE, normTenant,
                HarnessJson.toJson(pending), pending.expiresAtEpochMs);

        String scopes = HarnessSupport.trimToNull(s.oidcScopes) == null ? "openid profile email" : s.oidcScopes.trim();
        String sep = authEndpoint.contains("?") ? "&" : "?";
        return authEndpoint + sep
                + "response_type=code"
                + "&client_id=" + urlEncode(clientId)
                + "&redirect_uri=" + urlEncode(serverCallbackUri)
                + "&scope=" + urlEncode(scopes)
                + "&state=" + urlEncode(state)
                + "&code_challenge=" + urlEncode(codeChallenge)
                + "&code_challenge_method=S256";
    }

    CallbackOutcome handleOidcCallback(String code, String state, String oidcError, String oidcErrorDesc) {
        if (HarnessSupport.trimToNull(oidcError) != null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS,
                    "OIDC provider returned error: " + oidcError
                            + (oidcErrorDesc == null ? "" : " (" + oidcErrorDesc + ")"));
        }
        String cleanCode = HarnessSupport.trimToNull(code);
        String cleanState = HarnessSupport.trimToNull(state);
        if (cleanCode == null || cleanState == null) {
            throw new HarnessValidationException("code and state are required");
        }
        long now = clock.getAsLong();
        String pendingJson = authStore.consumeSsoFlowAtomically(
                HubPasswordCrypto.sha256Hex(cleanState), FLOW_KIND_OIDC_STATE, now);
        PendingAuthState pending = pendingJson == null
                ? null : HarnessJson.fromJson(pendingJson, PendingAuthState.class);
        if (pending == null || pending.expiresAtEpochMs <= now) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_TOKEN_EXPIRED, "OIDC login state is invalid or expired");
        }
        HubAuthModels.HubAuthSettings s = settingsResolver.resolve(pending.tenantId);
        if (!s.oidcEnabled) {
            throw new HarnessValidationException("OIDC_DISABLED", "OIDC SSO is not enabled");
        }
        String tokenEndpoint = resolveTokenEndpoint(s);
        if (tokenEndpoint == null) {
            throw new HarnessValidationException("OIDC_MISCONFIGURED", "oidcTokenEndpoint or oidcIssuer discovery is required");
        }
        Map<String, Object> tokenResp = tokenClient.exchangeAuthorizationCode(
                tokenEndpoint, s.oidcClientId, s.oidcClientSecret, cleanCode, pending.serverCallbackUri, pending.codeVerifier);
        String idToken = tokenResp == null ? null : HarnessSupport.trimToNull(asStr(tokenResp.get("id_token")));
        if (idToken == null) {
            idToken = tokenResp == null ? null : HarnessSupport.trimToNull(asStr(tokenResp.get("access_token")));
        }
        if (idToken == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN, "OIDC token endpoint did not return id_token");
        }

        OidcJwtVerifier verifier = buildVerifier(s, pending.tenantId);
        OidcJwtVerifier.VerifiedOidcToken verified = verifier.verify(idToken);
        AuthPrincipal oidcPrincipal = verified.getPrincipal();
        String principalId = resolveOidcPrincipalId(oidcPrincipal, verified.getClaims());
        String email = resolveOidcEmail(oidcPrincipal, verified.getClaims());
        String displayName = HarnessSupport.trimToNull(oidcPrincipal.getDisplayName()) != null
                ? oidcPrincipal.getDisplayName() : (email != null ? email : principalId);

        Set<TenantRole> roles = new LinkedHashSet<TenantRole>();
        if (oidcPrincipal.getRoles() != null) {
            roles.addAll(oidcPrincipal.getRoles());
        }
        if (matchesAnyGroup(s.oidcAdminGroups, extractClaimGroups(verified.getClaims(), s.oidcRolesClaim))) {
            roles.add(TenantRole.TENANT_ADMIN);
            if (rbacAuthorizer != null) {
                rbacAuthorizer.grantRole(pending.tenantId, principalId, TenantRole.TENANT_ADMIN, "oidc-admin-group", "oidc");
            }
        }

        AuthSession session = hubAuth.issueSession(
                pending.tenantId, principalId, displayName, email, roles, "oidc-pkce", null);
        String oneTimeCode = issueOneTimeGrant(session);
        return new CallbackOutcome(pending.tenantId, oneTimeCode, pending.desktop, pending.desktopRedirectUri, pending.desktopState);
    }

    /** Exchanges verified Beyond / Corporate Gateway Trusted Proxy headers into a durable Hub session. */
    ProxyOutcome exchangeTrustedProxy(String tenantIdParam,
                                      Map<String, String> headers,
                                      String clientMode,
                                      String desktopRedirectUri,
                                      String desktopState) {
        Map<String, String> lowerHeaders = normalizeHeaders(headers);
        String initialTenant = resolveTenant(tenantIdParam);
        HubAuthModels.HubAuthSettings s = settingsResolver.resolve(initialTenant);
        String headerTenant = lookupHeader(lowerHeaders, s.proxyTenantHeader);
        String normTenant = resolveTenant(headerTenant != null ? headerTenant : initialTenant);
        if (!normTenant.equals(initialTenant)) {
            s = settingsResolver.resolve(normTenant);
        }
        if (!s.proxyEnabled) {
            throw new HarnessValidationException("PROXY_AUTH_DISABLED",
                    "Trusted Proxy / Beyond authentication is not enabled for tenant " + normTenant);
        }
        String configuredSecret = HarnessSupport.trimToNull(s.proxySharedSecret);
        if (configuredSecret != null) {
            String supplied = lookupHeader(lowerHeaders, "X-Ai4j-Proxy-Secret");
            if (!HubPasswordCrypto.constantTimeEquals(configuredSecret, supplied)) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "invalid trusted proxy shared secret");
            }
        }
        String user = lookupHeader(lowerHeaders, s.proxyUserHeader);
        String email = lookupHeader(lowerHeaders, s.proxyEmailHeader);
        String name = lookupHeader(lowerHeaders, s.proxyNameHeader);
        String principalId = user != null ? user : email;
        if (principalId == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "missing trusted proxy identity header (" + s.proxyUserHeader + ")");
        }
        String groupsRaw = lookupHeader(lowerHeaders, s.proxyGroupsHeader);
        List<String> groups = HubAuthSettingsResolver.parseCsv(groupsRaw);
        Set<TenantRole> roles = new LinkedHashSet<TenantRole>();
        if (matchesAnyGroup(s.proxyAdminGroups, groups)) {
            roles.add(TenantRole.TENANT_ADMIN);
            if (rbacAuthorizer != null) {
                rbacAuthorizer.grantRole(normTenant, principalId, TenantRole.TENANT_ADMIN, "proxy-admin-group", "trusted-proxy");
            }
        }
        AuthSession session = hubAuth.issueSession(
                normTenant, principalId, name != null ? name : principalId, email, roles, "trusted-proxy", null);
        boolean desktop = "desktop".equalsIgnoreCase(HarnessSupport.trimToNull(clientMode));
        String validatedLoopback = desktop ? validateLoopbackRedirectUri(desktopRedirectUri) : null;
        String oneTimeCode = desktop ? issueOneTimeGrant(session) : null;
        return new ProxyOutcome(session, oneTimeCode, desktop, validatedLoopback, HarnessSupport.trimToNull(desktopState));
    }

    AuthSession exchangeOneTimeCode(String code) {
        String clean = HarnessSupport.trimToNull(code);
        if (clean == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN, "SSO exchange code is required");
        }
        long now = clock.getAsLong();
        String grantJson = authStore.consumeSsoFlowAtomically(
                HubPasswordCrypto.sha256Hex(clean), FLOW_KIND_SSO_GRANT, now);
        if (grantJson == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN, "SSO exchange code is invalid, expired, or already used");
        }
        OneTimeSsoGrant grant = HarnessJson.fromJson(grantJson, OneTimeSsoGrant.class);
        if (grant == null || HarnessSupport.trimToNull(grant.accessToken) == null
                || HarnessSupport.trimToNull(grant.principalId) == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN, "SSO exchange code payload invalid");
        }
        return grant.toAuthSession();
    }

    static String renderDesktopHandoffHtml(String oneTimeCode, String loopbackUrl, String desktopState) {
        String escapedCode = escapeHtml(oneTimeCode);
        String targetUrl = null;
        if (loopbackUrl != null) {
            String sep = loopbackUrl.contains("?") ? "&" : "?";
            targetUrl = loopbackUrl + sep + "sso_code=" + urlEncode(oneTimeCode)
                    + (desktopState == null ? "" : "&state=" + urlEncode(desktopState));
        }
        StringBuilder html = new StringBuilder();
        html.append("<!doctype html><html><head><meta charset=\"utf-8\"><title>AI4J Studio Sign-In</title>");
        html.append("<style>body{font-family:system-ui,-apple-system,sans-serif;background:#f7f7f5;color:#18181b;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0}");
        html.append(".card{background:#fff;border:1px solid #e4e4e7;border-radius:14px;padding:28px;max-width:440px;width:90%;box-shadow:0 8px 30px rgba(0,0,0,.06)}");
        html.append("code{display:block;background:#f4f4f5;padding:10px 12px;border-radius:8px;word-break:break-all;font-size:13px;margin:12px 0}");
        html.append("button{background:#18181b;color:#fff;border:0;border-radius:8px;padding:8px 14px;font-size:13px;cursor:pointer}</style></head><body><div class=\"card\">");
        html.append("<h2 style=\"margin:0 0 8px;font-size:18px\">Sign-In Complete</h2>");
        html.append("<p style=\"margin:0 0 12px;font-size:13px;color:#52525b\">");
        html.append(targetUrl != null
                ? "Returning to AI4J Studio automatically. If the app did not catch the redirect, copy the one-time code below:"
                : "Copy this one-time sign-in code and paste it into AI4J Studio:");
        html.append("</p><code id=\"sso-code\">").append(escapedCode).append("</code>");
        html.append("<button type=\"button\" onclick=\"navigator.clipboard.writeText(document.getElementById('sso-code').textContent);this.textContent='Copied!'\">Copy One-Time Code</button>");
        if (targetUrl != null) {
            html.append("<script>window.setTimeout(function(){window.location.href=")
                    .append(HarnessJson.toJson(targetUrl)).append(";},250);</script>");
        }
        html.append("</div></body></html>");
        return html.toString();
    }

    static String validateLoopbackRedirectUri(String raw) {
        String trimmed = HarnessSupport.trimToNull(raw);
        if (trimmed == null) {
            return null;
        }
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            int port = uri.getPort();
            boolean validHost = "127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host);
            if (!"http".equalsIgnoreCase(scheme) || !validHost || port <= 0 || port > 65535) {
                throw new HarnessValidationException("INVALID_REDIRECT_URI",
                        "desktop redirectUri must target http://127.0.0.1:<port> or http://localhost:<port>");
            }
            return trimmed;
        } catch (IllegalArgumentException ex) {
            throw new HarnessValidationException("INVALID_REDIRECT_URI", "malformed redirectUri");
        }
    }

    private String issueOneTimeGrant(AuthSession session) {
        long now = clock.getAsLong();
        schedulePruneExpiredSsoFlows(now);
        String code = HubPasswordCrypto.generateOpaqueSecret("sso_", 24);
        long expiresAt = now + ONE_TIME_CODE_TTL_MILLIS;
        OneTimeSsoGrant grant = new OneTimeSsoGrant(session, expiresAt);
        String tenantId = session.getPrincipal() == null ? defaultTenantId : session.getPrincipal().getTenantId();
        authStore.insertSsoFlow(
                HubPasswordCrypto.sha256Hex(code), FLOW_KIND_SSO_GRANT, tenantId,
                HarnessJson.toJson(grant), expiresAt);
        return code;
    }

    private void schedulePruneExpiredSsoFlows(final long now) {
        long prev = lastPruneEpochMs.get();
        if (prev > 0L && now - prev < SSO_PRUNE_INTERVAL_MILLIS) {
            return;
        }
        if (!lastPruneEpochMs.compareAndSet(prev, now)) {
            return;
        }
        if (pruneExecutor.isShutdown()) {
            return;
        }
        try {
            pruneExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        authStore.pruneExpiredSsoFlows(now);
                    } catch (RuntimeException ignored) {
                        // Best-effort background expiry cleanup; never disrupts login hot path.
                    }
                }
            });
        } catch (RuntimeException ignored) {
            // Best-effort background expiry cleanup.
        }
    }

    @Override
    public void destroy() {
        pruneExecutor.shutdownNow();
    }

    private OidcJwtVerifier buildVerifier(HubAuthModels.HubAuthSettings s, String tenantId) {
        OidcAuthConfig.Builder cfg = OidcAuthConfig.builder()
                .issuer(HarnessSupport.trimToNull(s.oidcIssuer))
                .audience(HarnessSupport.trimToNull(s.oidcClientId))
                .jwksUri(HarnessSupport.trimToNull(s.oidcJwksUri))
                .authorizationEndpoint(HarnessSupport.trimToNull(s.oidcAuthorizationEndpoint))
                .defaultTenantId(tenantId)
                .subjectClaim(HarnessSupport.trimToNull(s.oidcSubjectClaim) == null ? "sub" : s.oidcSubjectClaim)
                .emailClaim(HarnessSupport.trimToNull(s.oidcEmailClaim) == null ? "email" : s.oidcEmailClaim)
                .displayNameClaim(HarnessSupport.trimToNull(s.oidcNameClaim) == null ? "name" : s.oidcNameClaim)
                .rolesClaim(HarnessSupport.trimToNull(s.oidcRolesClaim) == null ? "roles" : s.oidcRolesClaim)
                .tenantClaim(HarnessSupport.trimToNull(s.oidcTenantClaim) == null ? "tenant_id" : s.oidcTenantClaim)
                .httpFetcher(oidcHttpFetcher)
                .clock(clock);
        if (s.oidcAdminGroups != null && !s.oidcAdminGroups.isEmpty()) {
            Map<String, TenantRole> roleMap = new LinkedHashMap<String, TenantRole>();
            for (String grp : s.oidcAdminGroups) {
                if (HarnessSupport.trimToNull(grp) != null) {
                    roleMap.put(grp.trim(), TenantRole.TENANT_ADMIN);
                }
            }
            if (!roleMap.isEmpty()) {
                cfg.roleMapping(roleMap);
            }
        }
        return new OidcJwtVerifier(cfg.build());
    }

    private String resolveAuthorizationEndpoint(HubAuthModels.HubAuthSettings s) {
        String explicit = HarnessSupport.trimToNull(s.oidcAuthorizationEndpoint);
        if (explicit != null) {
            return explicit;
        }
        Map<String, Object> doc = fetchDiscovery(s);
        return doc == null ? null : HarnessSupport.trimToNull(asStr(doc.get("authorization_endpoint")));
    }

    private String resolveTokenEndpoint(HubAuthModels.HubAuthSettings s) {
        String explicit = HarnessSupport.trimToNull(s.oidcTokenEndpoint);
        if (explicit != null) {
            return explicit;
        }
        Map<String, Object> doc = fetchDiscovery(s);
        return doc == null ? null : HarnessSupport.trimToNull(asStr(doc.get("token_endpoint")));
    }

    private Map<String, Object> fetchDiscovery(HubAuthModels.HubAuthSettings s) {
        String issuer = HarnessSupport.trimToNull(s.oidcIssuer);
        if (issuer == null) {
            return null;
        }
        String url = trimTrailingSlash(issuer) + "/.well-known/openid-configuration";
        long now = clock.getAsLong();
        CachedDiscovery cached = discoveryCache.get(url);
        if (cached != null && cached.expiresAtEpochMs > now) {
            return cached.document;
        }
        Map<String, Object> doc = tokenClient.fetchDiscoveryDocument(url);
        if (doc != null) {
            if (discoveryCache.size() >= 256) {
                discoveryCache.clear();
            }
            discoveryCache.put(url, new CachedDiscovery(doc, now + DISCOVERY_CACHE_TTL_MILLIS));
        }
        return doc;
    }

    private String resolveTenant(String raw) {
        String t = HarnessSupport.trimToNull(raw);
        return TenantContext.normalizeTenantId(t == null ? defaultTenantId : t);
    }

    private static String resolveOidcPrincipalId(AuthPrincipal principal, Map<String, Object> claims) {
        String pid = HarnessSupport.trimToNull(principal.getPrincipalId());
        if (pid != null) {
            return pid;
        }
        if (claims != null) {
            String oid = HarnessSupport.trimToNull(asStr(claims.get("oid")));
            if (oid != null) {
                return oid;
            }
        }
        throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_INVALID_TOKEN, "missing sub/oid claim");
    }

    private static String resolveOidcEmail(AuthPrincipal principal, Map<String, Object> claims) {
        String email = HarnessSupport.trimToNull(principal.getEmail());
        if (email != null) {
            return email;
        }
        if (claims != null) {
            String pref = HarnessSupport.trimToNull(asStr(claims.get("preferred_username")));
            if (pref != null) {
                return pref;
            }
            return HarnessSupport.trimToNull(asStr(claims.get("upn")));
        }
        return null;
    }

    private static List<String> extractClaimGroups(Map<String, Object> claims, String rolesClaim) {
        List<String> groups = new ArrayList<String>();
        if (claims == null) {
            return groups;
        }
        for (String key : new String[]{rolesClaim, "roles", "groups"}) {
            if (key == null) {
                continue;
            }
            Object raw = claims.get(key);
            if (raw instanceof Collection) {
                for (Object item : (Collection<?>) raw) {
                    String s = item == null ? null : HarnessSupport.trimToNull(String.valueOf(item));
                    if (s != null) {
                        groups.add(s);
                    }
                }
            } else if (raw instanceof String) {
                groups.addAll(HubAuthSettingsResolver.parseCsv((String) raw));
            }
        }
        return groups;
    }

    private static boolean matchesAnyGroup(List<String> adminGroups, List<String> actualGroups) {
        if (adminGroups == null || adminGroups.isEmpty() || actualGroups == null || actualGroups.isEmpty()) {
            return false;
        }
        Set<String> expected = new LinkedHashSet<String>();
        for (String g : adminGroups) {
            if (g != null && !g.trim().isEmpty()) {
                expected.add(g.trim().toLowerCase(Locale.ROOT));
            }
        }
        for (String actual : actualGroups) {
            if (actual != null && expected.contains(actual.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, String> normalizeHeaders(Map<String, String> headers) {
        Map<String, String> lower = new LinkedHashMap<String, String>();
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    lower.put(e.getKey().trim().toLowerCase(Locale.ROOT), e.getValue().trim());
                }
            }
        }
        return lower;
    }

    private static String lookupHeader(Map<String, String> lowerHeaders, String headerName) {
        String key = HarnessSupport.trimToNull(headerName);
        if (key == null) {
            return null;
        }
        return HarnessSupport.trimToNull(lowerHeaders.get(key.toLowerCase(Locale.ROOT)));
    }

    private static String trimTrailingSlash(String url) {
        String s = url == null ? "" : url.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static String urlEncode(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8");
        } catch (UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String escapeHtml(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String asStr(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    static final class CallbackOutcome {
        final String tenantId;
        final String oneTimeCode;
        final boolean desktop;
        final String desktopRedirectUri;
        final String desktopState;

        CallbackOutcome(String tenantId, String oneTimeCode, boolean desktop, String desktopRedirectUri, String desktopState) {
            this.tenantId = tenantId;
            this.oneTimeCode = oneTimeCode;
            this.desktop = desktop;
            this.desktopRedirectUri = desktopRedirectUri;
            this.desktopState = desktopState;
        }
    }

    static final class ProxyOutcome {
        final AuthSession session;
        final String oneTimeCode;
        final boolean desktop;
        final String desktopRedirectUri;
        final String desktopState;

        ProxyOutcome(AuthSession session, String oneTimeCode, boolean desktop, String desktopRedirectUri, String desktopState) {
            this.session = session;
            this.oneTimeCode = oneTimeCode;
            this.desktop = desktop;
            this.desktopRedirectUri = desktopRedirectUri;
            this.desktopState = desktopState;
        }
    }

    private static final class CachedDiscovery {
        final Map<String, Object> document;
        final long expiresAtEpochMs;

        CachedDiscovery(Map<String, Object> document, long expiresAtEpochMs) {
            this.document = document;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }
    }

    static final class PendingAuthState {
        public String tenantId;
        public String codeVerifier;
        public String serverCallbackUri;
        public boolean desktop;
        public String desktopRedirectUri;
        public String desktopState;
        public long expiresAtEpochMs;

        public PendingAuthState() {
        }

        PendingAuthState(String tenantId, String codeVerifier, String serverCallbackUri,
                         boolean desktop, String desktopRedirectUri, String desktopState, long expiresAtEpochMs) {
            this.tenantId = tenantId;
            this.codeVerifier = codeVerifier;
            this.serverCallbackUri = serverCallbackUri;
            this.desktop = desktop;
            this.desktopRedirectUri = desktopRedirectUri;
            this.desktopState = desktopState;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }
    }

    static final class OneTimeSsoGrant {
        public String tenantId;
        public String principalId;
        public String displayName;
        public String email;
        public List<String> roles;
        public String authSource;
        public String accessToken;
        public String tokenType;
        public String sessionId;
        public long issuedAtEpochMs;
        public long sessionExpiresAtEpochMs;
        public long expiresAtEpochMs;

        public OneTimeSsoGrant() {
        }

        OneTimeSsoGrant(AuthSession session, long grantExpiresAtEpochMs) {
            AuthPrincipal p = session.getPrincipal();
            this.tenantId = p.getTenantId();
            this.principalId = p.getPrincipalId();
            this.displayName = p.getDisplayName();
            this.email = p.getEmail();
            this.roles = new ArrayList<String>();
            if (p.getRoles() != null) {
                for (TenantRole r : p.getRoles()) {
                    if (r != null) {
                        this.roles.add(r.name());
                    }
                }
            }
            Object src = p.getAttributes() == null ? null : p.getAttributes().get("authSource");
            this.authSource = src == null ? "sso" : String.valueOf(src);
            this.accessToken = session.getAccessToken();
            this.tokenType = session.getTokenType();
            this.sessionId = session.getSessionId();
            this.issuedAtEpochMs = session.getIssuedAtEpochMs();
            this.sessionExpiresAtEpochMs = session.getExpiresAtEpochMs();
            this.expiresAtEpochMs = grantExpiresAtEpochMs;
        }

        AuthSession toAuthSession() {
            Set<TenantRole> parsedRoles = new LinkedHashSet<TenantRole>();
            if (roles != null) {
                for (String r : roles) {
                    TenantRole tr = TenantRole.fromName(r);
                    if (tr != null) {
                        parsedRoles.add(tr);
                    }
                }
            }
            AuthPrincipal principal = AuthPrincipal.builder()
                    .principalId(principalId)
                    .tenantId(tenantId)
                    .displayName(displayName == null ? principalId : displayName)
                    .email(email)
                    .roles(parsedRoles)
                    .authenticatedAtEpochMs(issuedAtEpochMs)
                    .expiresAtEpochMs(sessionExpiresAtEpochMs)
                    .attribute("authSource", authSource == null ? "sso" : authSource)
                    .attribute("isRoot", Boolean.valueOf(HubManagedIdentityProvider.ROOT_PRINCIPAL_ID.equals(principalId)))
                    .build();
            return AuthSession.builder()
                    .principal(principal)
                    .accessToken(accessToken)
                    .tokenType(tokenType == null ? "Bearer" : tokenType)
                    .sessionId(sessionId)
                    .issuedAtEpochMs(issuedAtEpochMs)
                    .expiresAtEpochMs(sessionExpiresAtEpochMs)
                    .build();
        }
    }

    private static final class JdkTokenExchangeClient implements TokenExchangeClient {
        @Override
        public Map<String, Object> exchangeAuthorizationCode(String tokenEndpoint,
                                                             String clientId,
                                                             String clientSecret,
                                                             String code,
                                                             String redirectUri,
                                                             String codeVerifier) {
            StringBuilder form = new StringBuilder();
            form.append("grant_type=authorization_code")
                    .append("&code=").append(urlEncode(code))
                    .append("&redirect_uri=").append(urlEncode(redirectUri))
                    .append("&client_id=").append(urlEncode(clientId))
                    .append("&code_verifier=").append(urlEncode(codeVerifier));
            if (HarnessSupport.trimToNull(clientSecret) != null) {
                form.append("&client_secret=").append(urlEncode(clientSecret.trim()));
            }
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(tokenEndpoint).openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(10_000);
                conn.setReadTimeout(15_000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                conn.setRequestProperty("Accept", "application/json");
                byte[] payload = form.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(payload);
                }
                int status = conn.getResponseCode();
                String body = readStream(status >= 200 && status < 300 ? conn.getInputStream() : conn.getErrorStream());
                if (status < 200 || status >= 300) {
                    throw new HarnessAuthorizationException(
                            HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS,
                            "OIDC token exchange failed (HTTP " + status + ")");
                }
                return HarnessJson.parseMap(body);
            } catch (IOException ex) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS,
                        "OIDC token endpoint unreachable: " + ex.getMessage());
            }
        }

        @Override
        public Map<String, Object> fetchDiscoveryDocument(String discoveryUrl) {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(discoveryUrl).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(10_000);
                conn.setReadTimeout(10_000);
                conn.setRequestProperty("Accept", "application/json");
                int status = conn.getResponseCode();
                if (status < 200 || status >= 300) {
                    return null;
                }
                return HarnessJson.parseMap(readStream(conn.getInputStream()));
            } catch (IOException ex) {
                return null;
            }
        }

        private static String readStream(InputStream in) throws IOException {
            if (in == null) {
                return "";
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}

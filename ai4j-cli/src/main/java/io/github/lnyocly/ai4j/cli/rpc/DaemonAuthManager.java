package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ActorKind;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.plugin.channel.ChannelLongConnectionManager;

import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.LongSupplier;

/**
 * Multi-tier local daemon credential verifier, same-origin {@code HttpOnly} session cookie
 * manager, and scoped Agent/Worker credential issuer for {@link Ai4jHttpDaemonServer}.
 *
 * <p>Supports three distinct local credential tiers:</p>
 * <ol>
 *   <li>Owner / human session credential (daemon bearer token or same-origin {@code HttpOnly}
 *       session cookie) -> {@link HarnessActor#owner(String)} (or Hub-bound principal).</li>
 *   <li>Scoped Agent / Worker execution credentials issued by the daemon ->
 *       {@link HarnessActor#agent(String)} or {@link HarnessActor#worker(String)} (never human/owner).</li>
 *   <li>Paired Mobile device credentials ({@link MobileRemoteAccessService}) ->
 *       {@link HarnessActor#human(String)} with {@code mobile:<deviceId>} identity.</li>
 * </ol>
 */
public final class DaemonAuthManager {

    public static final long DEFAULT_COOKIE_TTL_MS = 24L * 60L * 60L * 1000L;
    public static final long DEFAULT_SCOPED_TTL_MS = 12L * 60L * 60L * 1000L;
    private static final int MAX_ACTIVE_COOKIES = 64;

    public static final class IssuedScopedCredential {
        private final String credentialId;
        private final String token;
        private final DaemonAuthContext.CredentialTier tier;
        private final HarnessActor actor;
        private final String runtimeSessionId;
        private final long expiresAtEpochMs;

        IssuedScopedCredential(String credentialId,
                               String token,
                               DaemonAuthContext.CredentialTier tier,
                               HarnessActor actor,
                               String runtimeSessionId,
                               long expiresAtEpochMs) {
            this.credentialId = credentialId;
            this.token = token;
            this.tier = tier;
            this.actor = actor;
            this.runtimeSessionId = runtimeSessionId;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }

        public String getCredentialId() {
            return credentialId;
        }

        public String getToken() {
            return token;
        }

        public DaemonAuthContext.CredentialTier getTier() {
            return tier;
        }

        public HarnessActor getActor() {
            return actor == null ? null : actor.toBuilder().build();
        }

        public String getRuntimeSessionId() {
            return runtimeSessionId;
        }

        public long getExpiresAtEpochMs() {
            return expiresAtEpochMs;
        }
    }

    public static final class BootstrapPageResult {
        public final byte[] htmlBytes;
        public final String setCookieHeader;

        BootstrapPageResult(byte[] htmlBytes, String setCookieHeader) {
            this.htmlBytes = htmlBytes;
            this.setCookieHeader = setCookieHeader;
        }
    }

    private static final class ScopedCredentialRecord {
        final String credentialId;
        final String tokenHash;
        final ActorKind actorKind;
        final String principalId;
        final String runtimeSessionId;
        final long issuedAtEpochMs;
        final long expiresAtEpochMs;
        volatile boolean revoked;

        ScopedCredentialRecord(String credentialId,
                               String tokenHash,
                               ActorKind actorKind,
                               String principalId,
                               String runtimeSessionId,
                               long issuedAtEpochMs,
                               long expiresAtEpochMs) {
            this.credentialId = credentialId;
            this.tokenHash = tokenHash;
            this.actorKind = actorKind;
            this.principalId = principalId;
            this.runtimeSessionId = runtimeSessionId;
            this.issuedAtEpochMs = issuedAtEpochMs;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }
    }

    private static final class SessionCookieRecord {
        final String tokenHash;
        final long expiresAtEpochMs;

        SessionCookieRecord(String tokenHash, long expiresAtEpochMs) {
            this.tokenHash = tokenHash;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }
    }

    private final String ownerToken;
    private final String localOwnerPrincipal;
    private final String defaultHubPrincipal;
    private final MobileRemoteAccessService mobileRemoteAccessService;
    private final DaemonSseTicketStore sseTicketStore;
    private final LongSupplier clockEpochMs;

    private final ConcurrentMap<String, ScopedCredentialRecord> scopedById =
            new ConcurrentHashMap<String, ScopedCredentialRecord>();
    private final ConcurrentMap<String, SessionCookieRecord> sessionCookies =
            new ConcurrentHashMap<String, SessionCookieRecord>();
    private final ConcurrentMap<String, String> hubPrincipalsByWorkspace =
            new ConcurrentHashMap<String, String>();

    public DaemonAuthManager(String ownerToken,
                             Map<String, String> env,
                             MobileRemoteAccessService mobileRemoteAccessService,
                             DaemonSseTicketStore sseTicketStore,
                             LongSupplier clockEpochMs) {
        this.ownerToken = trimToNull(ownerToken);
        String configuredOwner = env == null ? null : trimToNull(env.get("AI4J_OWNER_PRINCIPAL"));
        this.localOwnerPrincipal = configuredOwner == null ? "owner" : configuredOwner;
        this.defaultHubPrincipal = env == null ? null : trimToNull(env.get("AI4J_HUB_PRINCIPAL"));
        this.mobileRemoteAccessService = mobileRemoteAccessService;
        this.sseTicketStore = sseTicketStore == null ? new DaemonSseTicketStore(clockEpochMs) : sseTicketStore;
        this.clockEpochMs = clockEpochMs == null ? new LongSupplier() {
            @Override
            public long getAsLong() {
                return System.currentTimeMillis();
            }
        } : clockEpochMs;
    }

    public DaemonSseTicketStore getSseTicketStore() {
        return sseTicketStore;
    }

    public void bindHubPrincipal(Path workspace, String principalId) {
        String cleanPrincipal = trimToNull(principalId);
        if (workspace == null) {
            return;
        }
        String key = normalizeWorkspaceKey(workspace);
        if (cleanPrincipal == null) {
            hubPrincipalsByWorkspace.remove(key);
        } else {
            hubPrincipalsByWorkspace.put(key, cleanPrincipal);
        }
    }

    public IssuedScopedCredential issueScopedCredential(ActorKind kind,
                                                        String principalId,
                                                        String runtimeSessionId,
                                                        long ttlMillis) {
        if (kind != ActorKind.AGENT && kind != ActorKind.WORKER) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "Scoped execution credentials only allow AGENT or WORKER actor kinds, rejected: " + kind
            );
        }
        String cleanId = trimToNull(principalId);
        if (cleanId == null) {
            cleanId = kind == ActorKind.WORKER ? "worker" : "agent";
        }
        long now = clockEpochMs.getAsLong();
        long expiresAt = ttlMillis < 0L
                ? now + DEFAULT_SCOPED_TTL_MS
                : (ttlMillis == 0L ? Long.MAX_VALUE : now + ttlMillis);
        String prefix = kind == ActorKind.WORKER ? "ai4j_wrk_" : "ai4j_agt_";
        String plaintext = prefix + StandaloneDaemonAuthSupport.generateSecureToken();
        String hash = MobileRemoteAccessService.sha256Hex(plaintext);
        String credId = "cred_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        ScopedCredentialRecord record = new ScopedCredentialRecord(
                credId, hash, kind, cleanId, trimToNull(runtimeSessionId), now, expiresAt);
        scopedById.put(credId, record);
        HarnessActor actor = kind == ActorKind.WORKER ? HarnessActor.worker(cleanId) : HarnessActor.agent(cleanId);
        DaemonAuthContext.CredentialTier tier = kind == ActorKind.WORKER
                ? DaemonAuthContext.CredentialTier.WORKER
                : DaemonAuthContext.CredentialTier.AGENT;
        return new IssuedScopedCredential(credId, plaintext, tier, actor, record.runtimeSessionId, expiresAt);
    }

    public boolean revokeScopedCredential(String credentialId) {
        String id = trimToNull(credentialId);
        if (id == null) {
            return false;
        }
        ScopedCredentialRecord rec = scopedById.get(id);
        if (rec == null || rec.revoked) {
            return false;
        }
        rec.revoked = true;
        return true;
    }

    public List<Map<String, Object>> listScopedCredentials() {
        long now = clockEpochMs.getAsLong();
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (ScopedCredentialRecord rec : scopedById.values()) {
            if (rec == null || rec.revoked || now >= rec.expiresAtEpochMs) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("credentialId", rec.credentialId);
            row.put("actorKind", rec.actorKind.wireValue());
            row.put("principalId", rec.principalId);
            if (rec.runtimeSessionId != null) {
                row.put("runtimeSessionId", rec.runtimeSessionId);
            }
            row.put("issuedAtEpochMs", Long.valueOf(rec.issuedAtEpochMs));
            row.put("expiresAtEpochMs", Long.valueOf(rec.expiresAtEpochMs));
            out.add(row);
        }
        return out;
    }

    /**
     * Builds the web-hosted {@code index.html} response without injecting any plaintext token into
     * {@code window.__AI4J_BOOTSTRAP__}. For loopback same-site requests when auth is enabled,
     * issues an {@code HttpOnly; SameSite=Strict; Path=/} session cookie and emits
     * {@code authMode: "cookie"}.
     */
    public BootstrapPageResult prepareIndexHtmlBootstrap(byte[] rawIndexBytes,
                                                         Map<String, String> headers,
                                                         InetAddress clientAddress) {
        String html = new String(rawIndexBytes == null ? new byte[0] : rawIndexBytes, StandardCharsets.UTF_8);
        Map<String, Object> bootstrap = new LinkedHashMap<String, Object>();
        bootstrap.put("baseUrl", "/api");
        String fetchSite = headers == null ? null : headers.get("sec-fetch-site");
        boolean crossSite = fetchSite != null && "cross-site".equalsIgnoreCase(fetchSite.trim());
        boolean loopback = clientAddress != null && clientAddress.isLoopbackAddress();
        String setCookie = null;
        if (ownerToken != null && !crossSite && loopback) {
            String existing = extractCookie(headers == null ? null : headers.get("cookie"),
                    DaemonAuthContext.SESSION_COOKIE_NAME);
            String sessionCookie = isValidSessionCookie(existing) ? existing : issueSessionCookie();
            bootstrap.put("authMode", "cookie");
            setCookie = DaemonAuthContext.SESSION_COOKIE_NAME + "=" + sessionCookie
                    + "; HttpOnly; SameSite=Strict; Path=/";
        } else if (ownerToken == null) {
            bootstrap.put("authMode", "none");
        } else {
            bootstrap.put("authMode", "bearer");
        }
        String script = "<script>window.__AI4J_BOOTSTRAP__=" + CliJson.toJson(bootstrap) + ";</script>";
        int headClose = html.toLowerCase(Locale.ROOT).indexOf("</head>");
        String patched = headClose >= 0
                ? html.substring(0, headClose) + script + html.substring(headClose)
                : script + html;
        return new BootstrapPageResult(patched.getBytes(StandardCharsets.UTF_8), setCookie);
    }

    /**
     * Authenticates an HTTP request and derives its authoritative {@link DaemonAuthContext}.
     * Returns {@code null} when authentication fails (caller must respond with HTTP 401).
     */
    public DaemonAuthContext authenticateRequest(String method,
                                                 String path,
                                                 Map<String, String> query,
                                                 Map<String, String> headers,
                                                 InetAddress clientAddress,
                                                 Path activeWorkspace,
                                                 HarnessCenterBindingRoutes centerBindings) {
        Map<String, String> safeHeaders = headers == null ? new LinkedHashMap<String, String>() : headers;
        Map<String, String> safeQuery = query == null ? new LinkedHashMap<String, String>() : query;
        String delegationToken = trimToNull(safeHeaders.get(DaemonAuthContext.HEADER_DELEGATION_TOKEN));
        String requestSessionId = firstNonBlank(
                safeHeaders.get(DaemonAuthContext.HEADER_RUNTIME_SESSION_ID),
                safeHeaders.get(DaemonAuthContext.HEADER_SESSION_ID)
        );

        // 1. SSE ticket authentication on GET /event (fail closed if ?ticket= was supplied)
        if ("GET".equalsIgnoreCase(method) && "/event".equals(path)) {
            String rawTicket = trimToNull(safeQuery.get("ticket"));
            if (rawTicket != null) {
                DaemonSseTicketStore.ConsumedTicket consumed = sseTicketStore.consume(rawTicket);
                if (consumed == null) {
                    return null;
                }
                return consumed.getAuthContext().withRequestMetadata(delegationToken, requestSessionId);
            }
        }

        if (ownerToken == null) {
            return resolveOwnerContext(activeWorkspace, centerBindings, "no_auth")
                    .withRequestMetadata(delegationToken, requestSessionId);
        }

        String remoteAddr = clientAddress == null ? "unknown" : clientAddress.getHostAddress();

        // 2. Authorization: Bearer <token>
        String authHeader = safeHeaders.get("authorization");
        if (authHeader != null && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            DaemonAuthContext matched = resolveToken(
                    authHeader.substring(7).trim(), remoteAddr, activeWorkspace, centerBindings, "bearer");
            if (matched != null) {
                return matched.withRequestMetadata(delegationToken, requestSessionId);
            }
            return null;
        }

        // 3. X-AI4J-Token header
        String headerToken = safeHeaders.get(Ai4jHttpDaemonServer.HEADER_TOKEN);
        if (headerToken != null) {
            DaemonAuthContext matched = resolveToken(
                    headerToken.trim(), remoteAddr, activeWorkspace, centerBindings, "header");
            if (matched != null) {
                return matched.withRequestMetadata(delegationToken, requestSessionId);
            }
            return null;
        }

        // 4. Same-origin HttpOnly session cookie (loopback only + strict origin / Sec-Fetch-Site check)
        String sessionCookie = extractCookie(safeHeaders.get("cookie"), DaemonAuthContext.SESSION_COOKIE_NAME);
        if (sessionCookie != null && isSameOriginCookieRequestAllowed(method, safeHeaders, clientAddress)) {
            if (isValidSessionCookie(sessionCookie)) {
                return resolveOwnerContext(activeWorkspace, centerBindings, "cookie")
                        .withRequestMetadata(delegationToken, requestSessionId);
            }
        }

        // 5. Query ?token= is NEVER permitted on /event SSE or mutating endpoints;
        //    restricted strictly to read-only binary media endpoints (/files/raw, /knowledge/assets/*) for Tauri <img> tags.
        if ("GET".equalsIgnoreCase(method) && isMediaAssetQueryTokenRoute(path)) {
            String queryToken = trimToNull(safeQuery.get("token"));
            if (queryToken != null) {
                DaemonAuthContext matched = resolveToken(
                        queryToken, remoteAddr, activeWorkspace, centerBindings, "query_asset");
                if (matched != null) {
                    return matched.withRequestMetadata(delegationToken, requestSessionId);
                }
            }
        }

        return null;
    }

    /**
     * Handles {@code /remote/*} control endpoints after authentication &amp; RBAC enforcement.
     * Returns {@code null} when the path is not a handled remote route.
     */
    DaemonDelegationRoutes.Response handleRemoteHttp(String method,
                                                     String path,
                                                     ObjectNode body,
                                                     String host,
                                                     int boundPort,
                                                     ChannelLongConnectionManager channelLongConnectionManager) {
        if ("GET".equalsIgnoreCase(method) && "/remote/status".equals(path)) {
            return new DaemonDelegationRoutes.Response(200, "OK",
                    mobileRemoteAccessService.getStatus(host, boundPort));
        }
        if ("POST".equalsIgnoreCase(method) && "/remote/config".equals(path)) {
            Boolean nextEnabled = null;
            String nextPublicUrl = null;
            List<String> nextAllowedHosts = null;
            if (body != null) {
                if (body.has("enabled") && !body.get("enabled").isNull()) {
                    nextEnabled = Boolean.valueOf(CliJson.getBooleanValue(body, "enabled"));
                }
                if (body.has("publicUrl") && !body.get("publicUrl").isNull()) {
                    nextPublicUrl = CliJson.getString(body, "publicUrl");
                }
                if (body.has("allowedHosts") && !body.get("allowedHosts").isNull()) {
                    nextAllowedHosts = new ArrayList<String>();
                    JsonNode ah = body.get("allowedHosts");
                    if (ah.isArray()) {
                        ArrayNode arr = (ArrayNode) ah;
                        for (int i = 0; i < arr.size(); i++) {
                            String h = trimToNull(CliJson.getString(arr, i));
                            if (h != null) nextAllowedHosts.add(h);
                        }
                    } else if (ah.isTextual()) {
                        for (String part : ah.asText().split("[,\\s]+")) {
                            String h = trimToNull(part);
                            if (h != null) nextAllowedHosts.add(h);
                        }
                    }
                }
            }
            return new DaemonDelegationRoutes.Response(200, "OK",
                    mobileRemoteAccessService.updateConfig(nextEnabled, nextPublicUrl, nextAllowedHosts, host, boundPort));
        }
        if ("POST".equalsIgnoreCase(method) && "/remote/pair/create".equals(path)) {
            int ttlSeconds = MobileRemoteAccessService.DEFAULT_PAIRING_TTL_SECONDS;
            String label = null;
            if (body != null) {
                Integer ttlObj = CliJson.getInteger(body, "ttlSeconds");
                if (ttlObj != null) ttlSeconds = ttlObj.intValue();
                label = CliJson.getString(body, "label");
            }
            return new DaemonDelegationRoutes.Response(200, "OK",
                    mobileRemoteAccessService.createPairingToken(ttlSeconds, label, boundPort));
        }
        if ("GET".equalsIgnoreCase(method) && "/remote/devices".equals(path)) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("devices", mobileRemoteAccessService.listDevices());
            return new DaemonDelegationRoutes.Response(200, "OK", out);
        }
        if ("POST".equalsIgnoreCase(method) && "/remote/devices/revoke".equals(path)) {
            String deviceId = body == null ? null : trimToNull(CliJson.getString(body, "deviceId"));
            if (deviceId == null) {
                Map<String, Object> err = new LinkedHashMap<String, Object>();
                err.put("ok", Boolean.FALSE);
                err.put("error", "deviceId is required");
                return new DaemonDelegationRoutes.Response(400, "Bad Request", err);
            }
            boolean revoked = mobileRemoteAccessService.revokeDevice(deviceId);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("revoked", Boolean.valueOf(revoked));
            out.put("revokedDeviceId", deviceId);
            return new DaemonDelegationRoutes.Response(200, "OK", out);
        }
        if ("GET".equalsIgnoreCase(method) && "/remote/channels".equals(path)) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("channels", MobileRemoteAccessService.formatChannelsHealth(channelLongConnectionManager));
            return new DaemonDelegationRoutes.Response(200, "OK", out);
        }
        return null;
    }

    private DaemonAuthContext resolveToken(String candidate,
                                           String remoteAddr,
                                           Path activeWorkspace,
                                           HarnessCenterBindingRoutes centerBindings,
                                           String mechanism) {
        String trimmed = trimToNull(candidate);
        if (trimmed == null) {
            return null;
        }
        // Tier (a): Owner token
        if (StandaloneDaemonAuthSupport.constantTimeEquals(ownerToken, trimmed)) {
            return resolveOwnerContext(activeWorkspace, centerBindings, mechanism);
        }
        // Tier (b): Scoped Agent / Worker execution credential
        DaemonAuthContext scoped = authenticateScopedToken(trimmed, mechanism);
        if (scoped != null) {
            return scoped;
        }
        // Tier (c): Paired Mobile device credential
        if (mobileRemoteAccessService != null) {
            String deviceId = mobileRemoteAccessService.authenticateDeviceToken(trimmed, remoteAddr);
            if (deviceId != null) {
                return DaemonAuthContext.mobileDevice(deviceId, mechanism);
            }
        }
        return null;
    }

    private DaemonAuthContext authenticateScopedToken(String candidate, String mechanism) {
        byte[] candidateHash = MobileRemoteAccessService.sha256Hex(candidate).getBytes(StandardCharsets.UTF_8);
        long now = clockEpochMs.getAsLong();
        for (ScopedCredentialRecord rec : scopedById.values()) {
            if (rec == null || rec.revoked || now >= rec.expiresAtEpochMs) {
                continue;
            }
            byte[] storedHash = rec.tokenHash.getBytes(StandardCharsets.UTF_8);
            if (MessageDigest.isEqual(candidateHash, storedHash)) {
                return DaemonAuthContext.fromScopedKind(
                        rec.actorKind, rec.principalId, rec.credentialId, rec.runtimeSessionId, mechanism);
            }
        }
        return null;
    }

    private DaemonAuthContext resolveOwnerContext(Path activeWorkspace,
                                                  HarnessCenterBindingRoutes centerBindings,
                                                  String mechanism) {
        if (activeWorkspace != null) {
            String wsKey = normalizeWorkspaceKey(activeWorkspace);
            String boundPrincipal = hubPrincipalsByWorkspace.get(wsKey);
            if (boundPrincipal != null) {
                return DaemonAuthContext.hubOwner(boundPrincipal, mechanism);
            }
            if (defaultHubPrincipal != null && centerBindings != null) {
                try {
                    if (centerBindings.isWorkspaceBoundToCenter(activeWorkspace)) {
                        return DaemonAuthContext.hubOwner(defaultHubPrincipal, mechanism);
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }
        return DaemonAuthContext.owner(localOwnerPrincipal, mechanism);
    }

    private String issueSessionCookie() {
        long now = clockEpochMs.getAsLong();
        pruneExpiredCookies(now);
        if (sessionCookies.size() >= MAX_ACTIVE_COOKIES) {
            sessionCookies.clear();
        }
        String raw = StandaloneDaemonAuthSupport.generateSecureToken();
        String hash = MobileRemoteAccessService.sha256Hex(raw);
        sessionCookies.put(hash, new SessionCookieRecord(hash, now + DEFAULT_COOKIE_TTL_MS));
        return raw;
    }

    private boolean isValidSessionCookie(String rawCookie) {
        String trimmed = trimToNull(rawCookie);
        if (trimmed == null) {
            return false;
        }
        byte[] candidateHash = MobileRemoteAccessService.sha256Hex(trimmed).getBytes(StandardCharsets.UTF_8);
        long now = clockEpochMs.getAsLong();
        for (SessionCookieRecord rec : sessionCookies.values()) {
            if (rec == null || now >= rec.expiresAtEpochMs) {
                continue;
            }
            if (MessageDigest.isEqual(candidateHash, rec.tokenHash.getBytes(StandardCharsets.UTF_8))) {
                return true;
            }
        }
        return false;
    }

    private void pruneExpiredCookies(long now) {
        Iterator<Map.Entry<String, SessionCookieRecord>> it = sessionCookies.entrySet().iterator();
        while (it.hasNext()) {
            SessionCookieRecord rec = it.next().getValue();
            if (rec == null || now >= rec.expiresAtEpochMs) {
                it.remove();
            }
        }
    }

    static boolean isSameOriginCookieRequestAllowed(String method,
                                                    Map<String, String> headers,
                                                    InetAddress clientAddress) {
        if (clientAddress == null || !clientAddress.isLoopbackAddress()) {
            return false;
        }
        String fetchSite = trimToNull(headers.get("sec-fetch-site"));
        boolean fetchSiteSameOrigin = false;
        if (fetchSite != null) {
            String lower = fetchSite.toLowerCase(Locale.ROOT);
            if (!"same-origin".equals(lower) && !"none".equals(lower)) {
                return false;
            }
            fetchSiteSameOrigin = "same-origin".equals(lower);
        }
        String hostHeader = trimToNull(headers.get("host"));
        String origin = trimToNull(headers.get("origin"));
        if (origin != null) {
            return matchesHostAuthority(origin, hostHeader);
        }
        String referer = trimToNull(headers.get("referer"));
        if (referer != null) {
            return matchesHostAuthority(referer, hostHeader);
        }
        boolean mutating = method != null
                && !"GET".equalsIgnoreCase(method)
                && !"HEAD".equalsIgnoreCase(method);
        return !mutating || fetchSiteSameOrigin;
    }

    private static boolean matchesHostAuthority(String rawUrl, String hostHeader) {
        if (hostHeader == null) {
            return false;
        }
        try {
            URI uri = URI.create(rawUrl);
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            String authority = uri.getRawAuthority();
            if (authority == null || authority.trim().isEmpty()) {
                return false;
            }
            return authority.trim().equalsIgnoreCase(hostHeader.trim());
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    static String extractCookie(String cookieHeader, String cookieName) {
        if (cookieHeader == null || cookieName == null) {
            return null;
        }
        String[] parts = cookieHeader.split(";");
        for (String part : parts) {
            int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String name = part.substring(0, eq).trim();
            if (cookieName.equals(name)) {
                return trimToNull(part.substring(eq + 1));
            }
        }
        return null;
    }

    private static boolean isMediaAssetQueryTokenRoute(String path) {
        if (path == null) {
            return false;
        }
        return "/files/raw".equals(path) || path.startsWith("/knowledge/assets/");
    }

    private static String normalizeWorkspaceKey(Path workspace) {
        return workspace.toAbsolutePath().normalize().toString().replace('\\', '/').toLowerCase(Locale.ROOT);
    }

    private static String firstNonBlank(String a, String b) {
        String ca = trimToNull(a);
        return ca != null ? ca : trimToNull(b);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

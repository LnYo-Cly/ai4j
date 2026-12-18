package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Boot 2/3/4-compatible REST controller exposing 72-hour one-time Hub join invite links
 * ({@code /invites/**}) for zero-command-line onboarding of teammates and additional devices.
 *
 * <p>Plaintext invite tokens are returned exactly once at issuance and are persisted only as
 * SHA-256 hashes; probe/consume reject expired, revoked, already-consumed and fingerprint-mismatched
 * invites with actionable {@code nextStep} hints. Loopback center URLs surface a
 * {@code loopbackWarning} so the Desktop wizard can warn before the teammate tries to join.</p>
 */
@RestController
public class HarnessCenterInviteController {

    static final String ERROR_NOT_FOUND = "INVITE_NOT_FOUND";
    static final String ERROR_EXPIRED = "INVITE_EXPIRED";
    static final String ERROR_CONSUMED = "INVITE_ALREADY_CONSUMED";
    static final String ERROR_REVOKED = "INVITE_REVOKED";
    static final String ERROR_FINGERPRINT = "INVITE_FINGERPRINT_MISMATCH";

    static final String STATUS_ACTIVE = "ACTIVE";
    static final String STATUS_CONSUMED = "CONSUMED";
    static final String STATUS_REVOKED = "REVOKED";

    static final String KIND_TEAMMATE = "TEAMMATE";
    static final String KIND_SECOND_DEVICE = "SECOND_DEVICE";

    static final long INVITE_TTL_MILLIS = 72L * 60L * 60L * 1000L;
    static final String DEFAULT_FALLBACK_CENTER_URL = "http://127.0.0.1:8080";
    static final String ENTITY_TYPE = "center_invite";

    private final HarnessCenterSupport support;
    private final String configuredExternalUrl;
    private final String configuredMeshVirtualIp;
    private final String configuredCertFingerprint;
    private final String fallbackCenterUrl;
    private final LongSupplier clock;
    private final SecureRandom secureRandom = new SecureRandom();

    private final Map<String, InviteRecord> invitesById = new ConcurrentHashMap<String, InviteRecord>();
    private final Map<String, String> idByTokenHash = new ConcurrentHashMap<String, String>();

    public HarnessCenterInviteController(HarnessCommandGateway gateway,
                                         FleetCenterService fleetCenter,
                                         AiHarnessProperties properties,
                                         HarnessCenterSseHub sseHub,
                                         JdbcNodeOnboardingStore nodeOnboardingStore,
                                         HarnessAuthorizer authorizer,
                                         List<IdentityProvider> identityProviders,
                                         List<DirectoryResolver> directoryResolvers,
                                         ExtensionRegistry extensionRegistry,
                                         HarnessTenantWakePublisher wakePublisher) {
        this(gateway, fleetCenter, properties, sseHub, nodeOnboardingStore, authorizer,
                identityProviders, directoryResolvers, extensionRegistry, wakePublisher,
                "", "", "", DEFAULT_FALLBACK_CENTER_URL, null);
    }

    public HarnessCenterInviteController(HarnessCommandGateway gateway,
                                         FleetCenterService fleetCenter,
                                         AiHarnessProperties properties,
                                         HarnessCenterSseHub sseHub,
                                         JdbcNodeOnboardingStore nodeOnboardingStore,
                                         HarnessAuthorizer authorizer,
                                         List<IdentityProvider> identityProviders,
                                         List<DirectoryResolver> directoryResolvers,
                                         ExtensionRegistry extensionRegistry,
                                         HarnessTenantWakePublisher wakePublisher,
                                         String externalUrl,
                                         String meshVirtualIp,
                                         String certFingerprint,
                                         String fallbackCenterUrl,
                                         LongSupplier clock) {
        this.support = new HarnessCenterSupport(
                gateway, fleetCenter, properties, sseHub, nodeOnboardingStore,
                authorizer, identityProviders, directoryResolvers, extensionRegistry, wakePublisher);
        this.configuredExternalUrl = externalUrl == null ? "" : externalUrl.trim();
        this.configuredMeshVirtualIp = meshVirtualIp == null ? "" : meshVirtualIp.trim();
        this.configuredCertFingerprint = certFingerprint == null ? "" : certFingerprint.trim();
        this.fallbackCenterUrl = (fallbackCenterUrl == null || fallbackCenterUrl.trim().isEmpty())
                ? DEFAULT_FALLBACK_CENTER_URL : fallbackCenterUrl.trim();
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    // ---- Issue ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/invites")
    public ResponseEntity<Map<String, Object>> issueInvite(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) final Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        final String inviteKind = parseInviteKind(HarnessCenterSupport.asString(payload.get("inviteKind")));
        final List<Map<String, Object>> authorizedProjects = parseAuthorizedProjects(payload.get("authorizedProjects"));

        return support.executeAsUser(authorization, requestedTenant, AuthAction.ISSUE_NODE_INVITE,
                ENTITY_TYPE, null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        long now = clock.getAsLong();
                        String centerUrl = resolveReachableCenterUrl(
                                configuredExternalUrl, configuredMeshVirtualIp, fallbackCenterUrl);
                        boolean loopbackWarning = isLoopbackUrl(centerUrl);
                        String inviteId = "inv-" + randomToken(12);
                        String inviteToken = randomToken(32);
                        String tokenHash = sha256Hex(inviteToken);
                        InviteRecord record = new InviteRecord();
                        record.inviteId = inviteId;
                        record.tokenHash = tokenHash;
                        record.centerUrl = centerUrl;
                        record.loopbackWarning = loopbackWarning;
                        record.fingerprint = configuredCertFingerprint;
                        record.inviteKind = inviteKind;
                        record.authorizedProjects = authorizedProjects;
                        record.expiresAtEpochMs = now + INVITE_TTL_MILLIS;
                        record.createdAtEpochMs = now;
                        record.createdBy = principal.getPrincipalId();
                        record.status = STATUS_ACTIVE;
                        invitesById.put(inviteId, record);
                        idByTokenHash.put(tokenHash, inviteId);

                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("ok", Boolean.TRUE);
                        out.put("inviteId", inviteId);
                        out.put("inviteToken", inviteToken);
                        out.put("centerUrl", centerUrl);
                        out.put("loopbackWarning", Boolean.valueOf(loopbackWarning));
                        out.put("fingerprint", record.fingerprint);
                        out.put("inviteKind", inviteKind);
                        out.put("authorizedProjects", authorizedProjects);
                        out.put("expiresAtEpochMs", Long.valueOf(record.expiresAtEpochMs));
                        out.put("createdAtEpochMs", Long.valueOf(record.createdAtEpochMs));
                        out.put("createdBy", record.createdBy);
                        out.put("status", STATUS_ACTIVE);
                        return ResponseEntity.ok(out);
                    }
                });
    }

    // ---- Probe ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/invites/probe")
    public ResponseEntity<Map<String, Object>> probeInvite(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) final Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        final String inviteToken = HarnessCenterSupport.trimToNull(
                HarnessCenterSupport.asString(payload.get("inviteToken")));
        final String expectedFingerprint = HarnessCenterSupport.trimToNull(
                HarnessCenterSupport.asString(payload.get("expectedFingerprint")));
        final String clientReachableUrl = HarnessCenterSupport.trimToNull(
                HarnessCenterSupport.asString(payload.get("clientReachableUrl")));
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);

        return support.executeAsUser(authorization, requestedTenant, AuthAction.READ_NODES,
                ENTITY_TYPE, null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        InviteRecord record = findByToken(inviteToken);
                        if (record == null) {
                            return error(404, ERROR_NOT_FOUND,
                                    "invite link is invalid or unknown",
                                    "Ask the Hub owner to issue a fresh one-time invite link.");
                        }
                        ResponseEntity<Map<String, Object>> rejected = validateUsable(record);
                        if (rejected != null) {
                            return rejected;
                        }
                        if (expectedFingerprint != null && record.fingerprint != null
                                && !record.fingerprint.isEmpty()
                                && !record.fingerprint.equalsIgnoreCase(expectedFingerprint)) {
                            return error(409, ERROR_FINGERPRINT,
                                    "center fingerprint does not match the invite",
                                    "Verify you are connecting to the intended Hub and re-paste the invite link.");
                        }
                        boolean loopbackWarning = record.loopbackWarning
                                || isLoopbackUrl(clientReachableUrl);
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("ok", Boolean.TRUE);
                        out.put("inviteId", record.inviteId);
                        out.put("centerUrl", record.centerUrl);
                        out.put("loopbackWarning", Boolean.valueOf(loopbackWarning));
                        out.put("fingerprint", record.fingerprint);
                        out.put("inviteKind", record.inviteKind);
                        out.put("authorizedProjects", record.authorizedProjects);
                        out.put("expiresAtEpochMs", Long.valueOf(record.expiresAtEpochMs));
                        return ResponseEntity.ok(out);
                    }
                });
    }

    // ---- Consume ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/invites/consume")
    public ResponseEntity<Map<String, Object>> consumeInvite(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) final Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        final String inviteToken = HarnessCenterSupport.trimToNull(
                HarnessCenterSupport.asString(payload.get("inviteToken")));
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);

        return support.executeAsUser(authorization, requestedTenant, AuthAction.CREATE_WORK,
                ENTITY_TYPE, null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        InviteRecord record = findByToken(inviteToken);
                        if (record == null) {
                            return error(404, ERROR_NOT_FOUND,
                                    "invite link is invalid or unknown",
                                    "Ask the Hub owner to issue a fresh one-time invite link.");
                        }
                        synchronized (record) {
                            ResponseEntity<Map<String, Object>> rejected = validateUsable(record);
                            if (rejected != null) {
                                return rejected;
                            }
                            record.status = STATUS_CONSUMED;
                            record.consumedAtEpochMs = clock.getAsLong();
                            record.consumedBy = principal.getPrincipalId();
                            Map<String, Object> out = new LinkedHashMap<String, Object>();
                            out.put("ok", Boolean.TRUE);
                            out.put("consumed", Boolean.TRUE);
                            out.put("inviteId", record.inviteId);
                            out.put("centerUrl", record.centerUrl);
                            out.put("inviteKind", record.inviteKind);
                            out.put("authorizedProjects", record.authorizedProjects);
                            out.put("consumedAtEpochMs", Long.valueOf(record.consumedAtEpochMs));
                            out.put("consumedBy", record.consumedBy);
                            return ResponseEntity.ok(out);
                        }
                    }
                });
    }

    // ---- Revoke ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/invites/{inviteId}/revoke")
    public ResponseEntity<Map<String, Object>> revokeInvite(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("inviteId") final String inviteId) {
        return support.executeAsUser(authorization, tenantHeader, AuthAction.ISSUE_NODE_INVITE,
                ENTITY_TYPE, inviteId, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        InviteRecord record = inviteId == null ? null : invitesById.get(inviteId.trim());
                        if (record == null) {
                            return error(404, ERROR_NOT_FOUND,
                                    "invite is unknown",
                                    "List active invites or issue a new one-time invite link.");
                        }
                        synchronized (record) {
                            if (STATUS_CONSUMED.equals(record.status)) {
                                return error(409, ERROR_CONSUMED,
                                        "invite has already been consumed",
                                        "Issue a new one-time invite link for the next device.");
                            }
                            record.status = STATUS_REVOKED;
                            record.revokedAtEpochMs = clock.getAsLong();
                            Map<String, Object> out = new LinkedHashMap<String, Object>();
                            out.put("ok", Boolean.TRUE);
                            out.put("revoked", Boolean.TRUE);
                            out.put("inviteId", record.inviteId);
                            out.put("status", STATUS_REVOKED);
                            out.put("revokedAtEpochMs", Long.valueOf(record.revokedAtEpochMs));
                            return ResponseEntity.ok(out);
                        }
                    }
                });
    }

    // ---- Test introspection (never exposes plaintext token: only the hash is retained) ----

    Map<String, Object> describeInviteForTest(String inviteId) {
        InviteRecord record = invitesById.get(inviteId);
        if (record == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("inviteId", record.inviteId);
        out.put("tokenHash", record.tokenHash);
        out.put("centerUrl", record.centerUrl);
        out.put("loopbackWarning", Boolean.valueOf(record.loopbackWarning));
        out.put("fingerprint", record.fingerprint);
        out.put("inviteKind", record.inviteKind);
        out.put("authorizedProjects", record.authorizedProjects);
        out.put("expiresAtEpochMs", Long.valueOf(record.expiresAtEpochMs));
        out.put("createdAtEpochMs", Long.valueOf(record.createdAtEpochMs));
        out.put("createdBy", record.createdBy);
        out.put("status", record.status);
        out.put("consumedAtEpochMs", Long.valueOf(record.consumedAtEpochMs));
        out.put("consumedBy", record.consumedBy);
        out.put("revokedAtEpochMs", Long.valueOf(record.revokedAtEpochMs));
        return out;
    }

    // ---- Helpers ----

    private InviteRecord findByToken(String inviteToken) {
        if (inviteToken == null || inviteToken.isEmpty()) {
            return null;
        }
        String inviteId = idByTokenHash.get(sha256Hex(inviteToken));
        return inviteId == null ? null : invitesById.get(inviteId);
    }

    private ResponseEntity<Map<String, Object>> validateUsable(InviteRecord record) {
        synchronized (record) {
            if (STATUS_REVOKED.equals(record.status)) {
                return error(410, ERROR_REVOKED,
                        "invite has been revoked",
                        "Ask the Hub owner to issue a new one-time invite link.");
            }
            if (STATUS_CONSUMED.equals(record.status)) {
                return error(409, ERROR_CONSUMED,
                        "invite has already been consumed",
                        "One-time invite links can only be used once; ask the Hub owner for a new link.");
            }
            if (clock.getAsLong() > record.expiresAtEpochMs) {
                return error(410, ERROR_EXPIRED,
                        "invite has expired (valid for 72 hours)",
                        "Ask the Hub owner to issue a fresh one-time invite link.");
            }
            return null;
        }
    }

    private static ResponseEntity<Map<String, Object>> error(int status, String errorCode,
                                                             String message, String nextStep) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("ok", Boolean.FALSE);
        body.put("errorCode", errorCode);
        body.put("message", message);
        body.put("nextStep", nextStep);
        return ResponseEntity.status(status).body(body);
    }

    private static String parseInviteKind(String raw) {
        String value = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (value.isEmpty() || KIND_TEAMMATE.equals(value)) {
            return KIND_TEAMMATE;
        }
        if (KIND_SECOND_DEVICE.equals(value)) {
            return KIND_SECOND_DEVICE;
        }
        throw new HarnessValidationException("inviteKind must be TEAMMATE or SECOND_DEVICE: " + raw);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> parseAuthorizedProjects(Object raw) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (!(raw instanceof Collection)) {
            return out;
        }
        for (Object item : (Collection<?>) raw) {
            if (!(item instanceof Map)) {
                continue;
            }
            Map<String, Object> src = (Map<String, Object>) item;
            String projectId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(src.get("projectId")));
            if (projectId == null) {
                throw new HarnessValidationException("authorizedProjects[].projectId is required");
            }
            Map<String, Object> project = new LinkedHashMap<String, Object>();
            project.put("projectId", projectId);
            project.put("gitRemotes", HarnessCenterSupport.asStringList(src.get("gitRemotes")));
            project.put("defaultBranch", HarnessCenterSupport.trimToNull(
                    HarnessCenterSupport.asString(src.get("defaultBranch"))) == null
                    ? "main" : HarnessCenterSupport.asString(src.get("defaultBranch")).trim());
            out.add(project);
        }
        return out;
    }

    private String randomToken(int bytes) {
        byte[] buf = new byte[bytes];
        secureRandom.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /** Mirrors {@code HarnessHubProperties.resolveReachableCenterUrl} for the starter module. */
    static String resolveReachableCenterUrl(String externalUrl, String meshVirtualIp, String fallbackUrl) {
        String external = HarnessCenterSupport.trimToNull(externalUrl);
        if (external != null) {
            return stripTrailingSlash(external);
        }
        String mesh = HarnessCenterSupport.trimToNull(meshVirtualIp);
        if (mesh != null) {
            return "http://" + mesh + ":8080";
        }
        String fallback = HarnessCenterSupport.trimToNull(fallbackUrl);
        return fallback == null ? "" : stripTrailingSlash(fallback);
    }

    /** Mirrors {@code HarnessHubProperties.isLoopbackUrl} for the starter module. */
    static boolean isLoopbackUrl(String url) {
        String value = HarnessCenterSupport.trimToNull(url);
        if (value == null) {
            return false;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        return lower.contains("127.0.0.1")
                || lower.contains("localhost")
                || lower.contains("[::1]")
                || lower.startsWith("http://127.")
                || lower.startsWith("https://127.");
    }

    private static String stripTrailingSlash(String value) {
        String out = value;
        while (out.endsWith("/") && out.length() > 1) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    // ---- Uniform HTTP Exception Translation ----

    @ExceptionHandler(HarnessAuthorizationException.class)
    public ResponseEntity<Map<String, Object>> handleAuthorizationException(HarnessAuthorizationException ex) {
        String code = ex.getErrorCode() == null ? HarnessAuthorizationException.ERROR_FORBIDDEN : ex.getErrorCode();
        int status = HarnessCenterSupport.isUnauthenticatedCode(code) ? 401 : 403;
        return ResponseEntity.status(status).body(HarnessCenterSupport.errorBody(code, ex.getMessage()));
    }

    @ExceptionHandler(HarnessValidationException.class)
    public ResponseEntity<Map<String, Object>> handleValidationException(HarnessValidationException ex) {
        String code = ex.getErrorCode() == null ? "VALIDATION_ERROR" : ex.getErrorCode();
        return ResponseEntity.badRequest().body(HarnessCenterSupport.errorBody(code, ex.getMessage()));
    }

    private static final class InviteRecord {
        String inviteId;
        String tokenHash;
        String centerUrl;
        boolean loopbackWarning;
        String fingerprint;
        String inviteKind;
        List<Map<String, Object>> authorizedProjects;
        long expiresAtEpochMs;
        long createdAtEpochMs;
        String createdBy;
        volatile String status;
        long consumedAtEpochMs;
        String consumedBy;
        long revokedAtEpochMs;
    }
}

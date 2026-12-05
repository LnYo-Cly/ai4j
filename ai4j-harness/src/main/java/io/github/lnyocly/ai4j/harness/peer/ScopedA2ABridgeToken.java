package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Compact HMAC-SHA256 signed scoped token for cross-tenant {@code ai4j-a2a} peer bridging.
 *
 * <p>Format: {@code a2ab1.<base64url(claimsJson)>.<base64url(hmacSha256)>}. Every token is
 * bound to a single {@code (sourceTenantId, targetTenantId, scope, subject)} tuple and a short
 * expiration window. Verification uses constant-time comparison and never logs raw secrets.</p>
 */
public final class ScopedA2ABridgeToken {

    public static final String TOKEN_PREFIX = "a2ab1";
    public static final String ERROR_TOKEN_INVALID = "A2A_BRIDGE_TOKEN_INVALID";
    public static final String ERROR_TOKEN_EXPIRED = "A2A_BRIDGE_TOKEN_EXPIRED";
    public static final String ERROR_TOKEN_SCOPE_DENIED = "A2A_BRIDGE_SCOPE_DENIED";
    public static final String ERROR_TOKEN_TENANT_MISMATCH = "A2A_BRIDGE_TENANT_MISMATCH";

    private static final String HMAC_ALGO = "HmacSHA256";
    private static final long MAX_CLOCK_SKEW_MS = 30_000L;

    private ScopedA2ABridgeToken() {
    }

    /** Signs a short-lived scoped A2A bridge token using {@code secret}. */
    public static String issue(String secret,
                               String sourceTenantId,
                               String targetTenantId,
                               String scope,
                               String subjectActorId,
                               long issuedAtEpochMs,
                               long ttlMillis) {
        String normalizedSecret = requireSecret(secret);
        String src = TenantContext.normalizeTenantId(sourceTenantId);
        String dst = TenantContext.normalizeTenantId(targetTenantId);
        String validScope = CrossTenantA2ABridgePolicy.requireValidScope(scope);
        String subject = HarnessSupport.requireText(subjectActorId, "subjectActorId");
        long iat = issuedAtEpochMs > 0L ? issuedAtEpochMs : HarnessSupport.now();
        long effectiveTtl = ttlMillis <= 0L ? CrossTenantA2ABridgePolicy.DEFAULT_TOKEN_TTL_MILLIS : ttlMillis;
        long exp = iat + effectiveTtl;
        String tokenId = "a2at_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);

        Map<String, Object> claims = new LinkedHashMap<String, Object>();
        claims.put("src", src);
        claims.put("dst", dst);
        claims.put("scp", validScope);
        claims.put("sub", subject);
        claims.put("iat", Long.valueOf(iat));
        claims.put("exp", Long.valueOf(exp));
        claims.put("jti", tokenId);

        String payloadB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(HarnessJson.toJson(claims).getBytes(StandardCharsets.UTF_8));
        String signingInput = TOKEN_PREFIX + "." + payloadB64;
        String sigB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(hmacSha256(normalizedSecret, signingInput));
        return signingInput + "." + sigB64;
    }

    /**
     * Verifies cryptographic integrity, expiration, tenant bindings, and scope containment
     * of a scoped A2A bridge token.
     */
    public static Claims verify(String rawToken,
                                String secret,
                                String expectedSourceTenant,
                                String expectedTargetTenant,
                                String requiredScope,
                                long nowEpochMs) {
        String normalizedSecret = requireSecret(secret);
        String token = HarnessSupport.trimToNull(rawToken);
        if (token == null) {
            throw new HarnessAuthorizationException(ERROR_TOKEN_INVALID, "A2A bridge token is required");
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3 || !TOKEN_PREFIX.equals(parts[0])
                || parts[1].isEmpty() || parts[2].isEmpty()) {
            throw new HarnessAuthorizationException(ERROR_TOKEN_INVALID, "malformed A2A bridge token");
        }

        byte[] providedSig;
        byte[] payloadBytes;
        try {
            payloadBytes = Base64.getUrlDecoder().decode(parts[1]);
            providedSig = Base64.getUrlDecoder().decode(parts[2]);
        } catch (IllegalArgumentException ex) {
            throw new HarnessAuthorizationException(ERROR_TOKEN_INVALID, "invalid A2A bridge token encoding");
        }

        byte[] expectedSig = hmacSha256(normalizedSecret, parts[0] + "." + parts[1]);
        if (!MessageDigest.isEqual(expectedSig, providedSig)) {
            throw new HarnessAuthorizationException(ERROR_TOKEN_INVALID, "A2A bridge token signature mismatch");
        }

        Map<String, Object> rawClaims;
        try {
            rawClaims = HarnessJson.parseMap(new String(payloadBytes, StandardCharsets.UTF_8));
        } catch (RuntimeException ex) {
            throw new HarnessAuthorizationException(ERROR_TOKEN_INVALID, "invalid A2A bridge token claims");
        }
        if (rawClaims == null) {
            throw new HarnessAuthorizationException(ERROR_TOKEN_INVALID, "empty A2A bridge token claims");
        }

        String src = asTrimmedString(rawClaims.get("src"));
        String dst = asTrimmedString(rawClaims.get("dst"));
        String scp = asTrimmedString(rawClaims.get("scp"));
        String sub = asTrimmedString(rawClaims.get("sub"));
        String jti = asTrimmedString(rawClaims.get("jti"));
        long iat = asStrictLong(rawClaims.get("iat"));
        long exp = asStrictLong(rawClaims.get("exp"));

        if (src == null || dst == null || scp == null || sub == null || jti == null || iat <= 0L || exp <= iat) {
            throw new HarnessAuthorizationException(ERROR_TOKEN_INVALID, "incomplete A2A bridge token claims");
        }

        long now = nowEpochMs > 0L ? nowEpochMs : HarnessSupport.now();
        if (now >= exp) {
            throw new HarnessAuthorizationException(ERROR_TOKEN_EXPIRED, "A2A bridge token has expired");
        }
        if (iat > now + MAX_CLOCK_SKEW_MS) {
            throw new HarnessAuthorizationException(ERROR_TOKEN_INVALID, "A2A bridge token issued-at is in the future");
        }

        if (expectedSourceTenant != null && !TenantContext.normalizeTenantId(expectedSourceTenant).equals(src)) {
            throw new HarnessAuthorizationException(ERROR_TOKEN_TENANT_MISMATCH,
                    "A2A bridge token source tenant mismatch");
        }
        if (expectedTargetTenant != null && !TenantContext.normalizeTenantId(expectedTargetTenant).equals(dst)) {
            throw new HarnessAuthorizationException(ERROR_TOKEN_TENANT_MISMATCH,
                    "A2A bridge token target tenant mismatch");
        }
        if (requiredScope != null && !CrossTenantA2ABridgePolicy.requireValidScope(requiredScope).equals(scp)) {
            throw new HarnessAuthorizationException(ERROR_TOKEN_SCOPE_DENIED,
                    "A2A bridge token scope does not authorize '" + requiredScope + "'");
        }

        return new Claims(src, dst, scp, sub, iat, exp, jti);
    }

    private static String requireSecret(String secret) {
        String trimmed = HarnessSupport.trimToNull(secret);
        if (trimmed == null) {
            throw new HarnessAuthorizationException(
                    CrossTenantA2ABridgePolicy.ERROR_BRIDGE_SECRET_UNAVAILABLE,
                    "A2A bridge signing secret is not configured");
        }
        return trimmed;
    }

    private static byte[] hmacSha256(String secret, String data) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGO);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGO));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 unavailable in JVM", ex);
        }
    }

    private static String asTrimmedString(Object value) {
        return value == null ? null : HarnessSupport.trimToNull(String.valueOf(value));
    }

    private static long asStrictLong(Object value) {
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof String) {
            try {
                return Long.parseLong(((String) value).trim());
            } catch (NumberFormatException ignored) {
                return -1L;
            }
        }
        return -1L;
    }

    /** Verified immutable claims extracted from a {@link ScopedA2ABridgeToken}. */
    public static final class Claims {
        private final String sourceTenantId;
        private final String targetTenantId;
        private final String scope;
        private final String subjectActorId;
        private final long issuedAtEpochMs;
        private final long expiresAtEpochMs;
        private final String tokenId;

        Claims(String sourceTenantId,
               String targetTenantId,
               String scope,
               String subjectActorId,
               long issuedAtEpochMs,
               long expiresAtEpochMs,
               String tokenId) {
            this.sourceTenantId = sourceTenantId;
            this.targetTenantId = targetTenantId;
            this.scope = scope;
            this.subjectActorId = subjectActorId;
            this.issuedAtEpochMs = issuedAtEpochMs;
            this.expiresAtEpochMs = expiresAtEpochMs;
            this.tokenId = tokenId;
        }

        public String getSourceTenantId() {
            return sourceTenantId;
        }

        public String getTargetTenantId() {
            return targetTenantId;
        }

        public String getScope() {
            return scope;
        }

        public String getSubjectActorId() {
            return subjectActorId;
        }

        public long getIssuedAtEpochMs() {
            return issuedAtEpochMs;
        }

        public long getExpiresAtEpochMs() {
            return expiresAtEpochMs;
        }

        public String getTokenId() {
            return tokenId;
        }
    }
}

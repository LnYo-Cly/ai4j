package io.github.lnyocly.ai4j.plugin.auth.oidc;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure Java 8 OIDC/OAuth2 JWT verifier supporting RS256 (via JWKS / OIDC Discovery) and
 * explicitly-configured HS256, with strict algorithm, issuer, audience, and expiration checks.
 */
public final class OidcJwtVerifier {

    private static final String ALG_RS256 = "RS256";
    private static final String ALG_HS256 = "HS256";

    private final OidcAuthConfig config;
    private volatile DiscoveryCache discoveryCache;
    private volatile JwksCache jwksCache;

    public OidcJwtVerifier(OidcAuthConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("OidcAuthConfig is required");
        }
        this.config = config;
    }

    /** Returns the resolved OIDC issuer (explicit config takes precedence over Discovery). */
    public String resolveIssuer() {
        if (config.getIssuer() != null) {
            return config.getIssuer();
        }
        DiscoveryCache doc = loadDiscoveryIfNeeded();
        return doc == null ? null : doc.issuer;
    }

    /** Returns the resolved interactive authorization URL for Studio login shells. */
    public String resolveAuthorizationEndpoint() {
        if (config.getAuthorizationEndpoint() != null) {
            return config.getAuthorizationEndpoint();
        }
        DiscoveryCache doc = loadDiscoveryIfNeeded();
        return doc == null ? null : doc.authorizationEndpoint;
    }

    /**
     * Verifies a compact JWS JWT string and extracts its {@link VerifiedOidcToken}.
     * Always rejects {@code alg=none}, unknown algorithms, tampered signatures,
     * mismatched issuer/audience, and expired or not-yet-valid tokens.
     */
    public VerifiedOidcToken verify(String jwt) {
        String compact = HarnessSupport.trimToNull(jwt);
        if (compact == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "OIDC JWT must not be blank");
        }
        String[] parts = compact.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "malformed compact JWT structure");
        }

        Map<String, Object> header = decodeJsonObject(parts[0], "JWT header");
        Map<String, Object> claims = decodeJsonObject(parts[1], "JWT payload");
        byte[] signatureBytes = decodeBase64Url(parts[2], "JWT signature");
        byte[] signingInput = (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);

        String alg = stringClaim(header, "alg");
        if (alg == null || "none".equalsIgnoreCase(alg)) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "unsigned or missing JWT alg is forbidden");
        }
        if (ALG_RS256.equals(alg)) {
            String kid = stringClaim(header, "kid");
            verifyRs256(signingInput, signatureBytes, kid);
        } else if (ALG_HS256.equals(alg)) {
            verifyHs256(signingInput, signatureBytes);
        } else {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "unsupported JWT algorithm: " + alg);
        }

        validateRegisteredClaims(claims);
        return buildVerifiedToken(claims);
    }

    private void verifyRs256(byte[] signingInput, byte[] signatureBytes, String kid) {
        RSAPublicKey key = resolveRsaKey(kid, false);
        if (key == null && canFetchRemoteJwks()) {
            key = resolveRsaKey(kid, true);
        }
        if (key == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "no matching RSA JWK found for kid=" + kid);
        }
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(key);
            signature.update(signingInput);
            if (!signature.verify(signatureBytes)) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                        "RS256 JWT signature verification failed");
            }
        } catch (HarnessAuthorizationException authError) {
            throw authError;
        } catch (GeneralSecurityException error) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "RS256 verification error: " + error.getMessage());
        }
    }

    private void verifyHs256(byte[] signingInput, byte[] signatureBytes) {
        String secret = config.getHs256Secret();
        if (secret == null || secret.isEmpty()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "HS256 JWT rejected because hs256Secret is not configured");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expected = mac.doFinal(signingInput);
            if (!MessageDigest.isEqual(expected, signatureBytes)) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                        "HS256 JWT signature verification failed");
            }
        } catch (HarnessAuthorizationException authError) {
            throw authError;
        } catch (GeneralSecurityException error) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "HS256 verification error: " + error.getMessage());
        }
    }

    private void validateRegisteredClaims(Map<String, Object> claims) {
        long nowMillis = config.getClock().getAsLong();
        long nowSeconds = nowMillis / 1000L;
        long skew = config.getClockSkewSeconds();

        Long exp = longClaim(claims, "exp");
        if (exp == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "JWT is missing required exp claim");
        }
        if (nowSeconds - skew >= exp.longValue()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_TOKEN_EXPIRED,
                    "OIDC JWT expired at epoch seconds " + exp);
        }

        Long nbf = longClaim(claims, "nbf");
        if (nbf != null && nowSeconds + skew < nbf.longValue()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "OIDC JWT is not yet valid (nbf=" + nbf + ")");
        }

        String expectedIssuer = resolveIssuer();
        if (expectedIssuer != null) {
            String tokenIssuer = stringClaim(claims, "iss");
            if (!expectedIssuer.equals(tokenIssuer)) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                        "OIDC JWT issuer mismatch: expected '" + expectedIssuer + "', got '" + tokenIssuer + "'");
            }
        }

        String expectedAudience = config.getAudience();
        if (expectedAudience != null && !matchesAudience(claims.get("aud"), expectedAudience)) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "OIDC JWT audience does not include '" + expectedAudience + "'");
        }
    }

    private VerifiedOidcToken buildVerifiedToken(Map<String, Object> claims) {
        String subject = stringClaim(claims, config.getSubjectClaim());
        if (subject == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "OIDC JWT missing subject claim '" + config.getSubjectClaim() + "'");
        }
        String rawTenant = stringClaim(claims, config.getTenantClaim());
        if (rawTenant == null) {
            rawTenant = config.getDefaultTenantId();
        }
        if (rawTenant == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                    "OIDC JWT missing tenant claim '" + config.getTenantClaim() + "' and no defaultTenantId configured");
        }
        String tenantId = TenantContext.normalizeTenantId(rawTenant);

        String departmentId = stringClaim(claims, config.getDepartmentIdClaim());
        String departmentName = stringClaim(claims, config.getDepartmentNameClaim());
        String departmentPath = stringClaim(claims, config.getDepartmentPathClaim());
        String displayName = stringClaim(claims, config.getDisplayNameClaim());
        String email = stringClaim(claims, config.getEmailClaim());
        String jti = stringClaim(claims, "jti");

        EnumSet<TenantRole> roles = extractRoles(claims.get(config.getRolesClaim()));
        Long iat = longClaim(claims, "iat");
        Long exp = longClaim(claims, "exp");
        boolean issuedAtPresent = iat != null;
        long issuedAtMs = issuedAtPresent ? iat.longValue() * 1000L : 0L;
        long authenticatedAtMs = issuedAtPresent ? issuedAtMs : config.getClock().getAsLong();
        long expiresAtMs = exp != null ? exp.longValue() * 1000L : 0L;

        AuthPrincipal principal = AuthPrincipal.builder()
                .principalId(subject)
                .tenantId(tenantId)
                .displayName(displayName == null ? subject : displayName)
                .email(email)
                .departmentId(departmentId)
                .departmentPath(departmentPath)
                .authProvider(OidcIdentityProvider.PROVIDER_ID)
                .roles(roles)
                .attributes(claims)
                .authenticatedAtEpochMs(authenticatedAtMs)
                .expiresAtEpochMs(expiresAtMs)
                .build();

        DepartmentInfo department = null;
        if (departmentId != null) {
            department = DepartmentInfo.builder()
                    .tenantId(tenantId)
                    .departmentId(departmentId)
                    .name(departmentName == null ? departmentId : departmentName)
                    .path(departmentPath == null ? "/" + departmentId : departmentPath)
                    .build();
        }

        return new VerifiedOidcToken(principal, jti, issuedAtMs, issuedAtPresent, expiresAtMs, department, claims);
    }

    private EnumSet<TenantRole> extractRoles(Object rawRoles) {
        EnumSet<TenantRole> result = EnumSet.noneOf(TenantRole.class);
        if (rawRoles instanceof List) {
            for (Object item : (List<?>) rawRoles) {
                addMappedRole(result, item == null ? null : String.valueOf(item));
            }
        } else if (rawRoles instanceof String) {
            String[] tokens = ((String) rawRoles).split("[,\\s]+");
            for (String token : tokens) {
                addMappedRole(result, token);
            }
        }
        return result;
    }

    private void addMappedRole(EnumSet<TenantRole> target, String raw) {
        String trimmed = HarnessSupport.trimToNull(raw);
        if (trimmed == null) {
            return;
        }
        TenantRole mapped = config.getRoleMapping().get(trimmed.toLowerCase(Locale.ROOT));
        if (mapped != null) {
            target.add(mapped);
            return;
        }
        TenantRole direct = TenantRole.fromName(trimmed);
        if (direct != null) {
            target.add(direct);
        }
    }

    private RSAPublicKey resolveRsaKey(String kid, boolean forceRefresh) {
        JwksCache cache = loadJwks(forceRefresh);
        if (cache == null || cache.rsaKeys.isEmpty()) {
            return null;
        }
        if (kid != null) {
            return cache.rsaKeys.get(kid);
        }
        if (cache.rsaKeys.size() == 1) {
            return cache.rsaKeys.values().iterator().next();
        }
        return null;
    }

    private boolean canFetchRemoteJwks() {
        return config.getJwksUri() != null || config.getDiscoveryUri() != null;
    }

    private synchronized JwksCache loadJwks(boolean forceRefresh) {
        long now = config.getClock().getAsLong();
        JwksCache existing = this.jwksCache;
        if (!forceRefresh && existing != null && now < existing.expiresAtEpochMs) {
            return existing;
        }
        String jwksJson = config.getStaticJwksJson();
        if (jwksJson == null) {
            String uri = config.getJwksUri();
            if (uri == null) {
                DiscoveryCache doc = loadDiscoveryIfNeeded();
                uri = doc == null ? null : doc.jwksUri;
            }
            if (uri == null) {
                return existing;
            }
            try {
                jwksJson = config.getHttpFetcher().get(uri);
            } catch (IOException error) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                        "failed to fetch JWKS from " + uri + ": " + error.getMessage());
            }
        }
        Map<String, RSAPublicKey> parsed = parseJwks(jwksJson);
        JwksCache refreshed = new JwksCache(parsed, now + config.getJwksCacheTtlMillis());
        this.jwksCache = refreshed;
        return refreshed;
    }

    private synchronized DiscoveryCache loadDiscoveryIfNeeded() {
        if (config.getDiscoveryUri() == null) {
            return null;
        }
        long now = config.getClock().getAsLong();
        DiscoveryCache existing = this.discoveryCache;
        if (existing != null && now < existing.expiresAtEpochMs) {
            return existing;
        }
        try {
            String json = config.getHttpFetcher().get(config.getDiscoveryUri());
            Map<String, Object> doc = HarnessJson.parseMap(json);
            if (doc == null) {
                throw new IOException("empty OIDC discovery document");
            }
            DiscoveryCache refreshed = new DiscoveryCache(
                    stringClaim(doc, "issuer"),
                    stringClaim(doc, "jwks_uri"),
                    stringClaim(doc, "authorization_endpoint"),
                    now + config.getJwksCacheTtlMillis());
            this.discoveryCache = refreshed;
            return refreshed;
        } catch (IOException error) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "failed to fetch OIDC discovery from " + config.getDiscoveryUri() + ": " + error.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, RSAPublicKey> parseJwks(String jwksJson) {
        Map<String, Object> doc = HarnessJson.parseMap(jwksJson);
        if (doc == null) {
            return Collections.emptyMap();
        }
        Object rawKeys = doc.get("keys");
        if (!(rawKeys instanceof List)) {
            return Collections.emptyMap();
        }
        Map<String, RSAPublicKey> result = new LinkedHashMap<String, RSAPublicKey>();
        int idx = 0;
        for (Object item : (List<Object>) rawKeys) {
            if (!(item instanceof Map)) {
                continue;
            }
            Map<String, Object> jwk = (Map<String, Object>) item;
            String kty = stringClaim(jwk, "kty");
            if (!"RSA".equalsIgnoreCase(kty)) {
                continue;
            }
            String n = stringClaim(jwk, "n");
            String e = stringClaim(jwk, "e");
            if (n == null || e == null) {
                continue;
            }
            String kid = stringClaim(jwk, "kid");
            if (kid == null) {
                kid = "_default_" + (idx++);
            }
            result.put(kid, buildRsaPublicKey(n, e));
        }
        return Collections.unmodifiableMap(result);
    }

    private static RSAPublicKey buildRsaPublicKey(String nBase64Url, String eBase64Url) {
        try {
            BigInteger modulus = new BigInteger(1, decodeBase64Url(nBase64Url, "JWK modulus"));
            BigInteger exponent = new BigInteger(1, decodeBase64Url(eBase64Url, "JWK exponent"));
            KeyFactory factory = KeyFactory.getInstance("RSA");
            return (RSAPublicKey) factory.generatePublic(new RSAPublicKeySpec(modulus, exponent));
        } catch (GeneralSecurityException error) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "invalid RSA JWK parameters: " + error.getMessage());
        }
    }

    private static boolean matchesAudience(Object audClaim, String expectedAudience) {
        if (audClaim instanceof String) {
            return expectedAudience.equals(((String) audClaim).trim());
        }
        if (audClaim instanceof List) {
            for (Object item : (List<?>) audClaim) {
                if (item != null && expectedAudience.equals(String.valueOf(item).trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Map<String, Object> decodeJsonObject(String segment, String label) {
        byte[] bytes = decodeBase64Url(segment, label);
        String json = new String(bytes, StandardCharsets.UTF_8);
        try {
            Map<String, Object> map = HarnessJson.parseMap(json);
            if (map == null) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                        label + " must be a JSON object");
            }
            return map;
        } catch (RuntimeException error) {
            if (error instanceof HarnessAuthorizationException) {
                throw error;
            }
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "malformed " + label + " JSON");
        }
    }

    private static byte[] decodeBase64Url(String segment, String label) {
        try {
            return Base64.getUrlDecoder().decode(segment);
        } catch (IllegalArgumentException error) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "invalid base64url encoding in " + label);
        }
    }

    private static String stringClaim(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static Long longClaim(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof Number) {
            return Long.valueOf(((Number) value).longValue());
        }
        if (value instanceof String) {
            try {
                return Long.valueOf(Long.parseLong(((String) value).trim()));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static final class DiscoveryCache {
        private final String issuer;
        private final String jwksUri;
        private final String authorizationEndpoint;
        private final long expiresAtEpochMs;

        private DiscoveryCache(String issuer, String jwksUri, String authorizationEndpoint, long expiresAtEpochMs) {
            this.issuer = issuer;
            this.jwksUri = jwksUri;
            this.authorizationEndpoint = authorizationEndpoint;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }
    }

    private static final class JwksCache {
        private final Map<String, RSAPublicKey> rsaKeys;
        private final long expiresAtEpochMs;

        private JwksCache(Map<String, RSAPublicKey> rsaKeys, long expiresAtEpochMs) {
            this.rsaKeys = rsaKeys;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }
    }

    /** Verified OIDC token projection returned by {@link #verify(String)}. */
    public static final class VerifiedOidcToken {
        private final AuthPrincipal principal;
        private final String jti;
        private final long issuedAtEpochMs;
        private final boolean issuedAtClaimPresent;
        private final long expiresAtEpochMs;
        private final DepartmentInfo department;
        private final Map<String, Object> claims;

        public VerifiedOidcToken(AuthPrincipal principal,
                                 String jti,
                                 long issuedAtEpochMs,
                                 long expiresAtEpochMs,
                                 DepartmentInfo department,
                                 Map<String, Object> claims) {
            this(principal, jti, issuedAtEpochMs, issuedAtEpochMs > 0L, expiresAtEpochMs, department, claims);
        }

        public VerifiedOidcToken(AuthPrincipal principal,
                                 String jti,
                                 long issuedAtEpochMs,
                                 boolean issuedAtClaimPresent,
                                 long expiresAtEpochMs,
                                 DepartmentInfo department,
                                 Map<String, Object> claims) {
            this.principal = principal;
            this.jti = jti;
            this.issuedAtEpochMs = issuedAtEpochMs;
            this.issuedAtClaimPresent = issuedAtClaimPresent;
            this.expiresAtEpochMs = expiresAtEpochMs;
            this.department = department;
            this.claims = claims == null
                    ? Collections.<String, Object>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(claims));
        }

        public AuthPrincipal getPrincipal() {
            return principal;
        }

        public String getJti() {
            return jti;
        }

        public long getIssuedAtEpochMs() {
            return issuedAtEpochMs;
        }

        public boolean isIssuedAtClaimPresent() {
            return issuedAtClaimPresent;
        }

        public long getExpiresAtEpochMs() {
            return expiresAtEpochMs;
        }

        public DepartmentInfo getDepartment() {
            return department;
        }

        public Map<String, Object> getClaims() {
            return claims;
        }
    }
}

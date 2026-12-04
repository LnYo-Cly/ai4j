package io.github.lnyocly.ai4j.plugin.auth.oidc;

import io.github.lnyocly.ai4j.extension.Ai4jExtension;
import io.github.lnyocly.ai4j.extension.DiscoveredExtension;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionContext;
import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthServiceKeys;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class OidcAuthPluginTest {

    private static final String ISSUER = "https://sso.corp.example.com";
    private static final String AUDIENCE = "ai4j-studio-center";
    private static final String DISCOVERY_URL = ISSUER + "/.well-known/openid-configuration";
    private static final String JWKS_URL = ISSUER + "/oauth2/jwks";
    private static final String AUTH_URL = ISSUER + "/oauth2/authorize";

    private static KeyPair rsaKey1;
    private static KeyPair rsaKey2;

    @BeforeClass
    public static void generateEphemeralTestKeys() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        rsaKey1 = kpg.generateKeyPair();
        rsaKey2 = kpg.generateKeyPair();
    }

    @Test
    public void rs256DiscoveryJwksClaimsMappingKeyRotationAndDirectorySync() throws Exception {
        final AtomicLong clockMs = new AtomicLong(1_700_000_000_000L);
        final AtomicInteger jwksCalls = new AtomicInteger(0);
        final String jwksV1 = buildJwksJson("key-1", (RSAPublicKey) rsaKey1.getPublic());
        final String jwksV2 = buildDualJwksJson("key-1", (RSAPublicKey) rsaKey1.getPublic(),
                "key-2", (RSAPublicKey) rsaKey2.getPublic());
        final String discoveryJson = buildDiscoveryJson();

        OidcHttpFetcher fetcher = new OidcHttpFetcher() {
            @Override
            public String get(String url) throws IOException {
                if (DISCOVERY_URL.equals(url)) {
                    return discoveryJson;
                }
                if (JWKS_URL.equals(url)) {
                    int call = jwksCalls.incrementAndGet();
                    return call == 1 ? jwksV1 : jwksV2;
                }
                throw new IOException("unexpected URL: " + url);
            }
        };

        OidcAuthConfig config = OidcAuthConfig.builder()
                .discoveryUri(DISCOVERY_URL)
                .audience(AUDIENCE)
                .mapRole("corp-admin", TenantRole.TENANT_ADMIN)
                .mapRole("corp-dev", TenantRole.MEMBER)
                .httpFetcher(fetcher)
                .clock(clockMs::get)
                .build();

        OidcIdentityProvider provider = new OidcIdentityProvider(config);
        AuthCapabilityManifest manifest = provider.capabilityManifest();
        Assert.assertEquals(AuthCapabilityManifest.AuthMode.OIDC_SSO, manifest.getAuthMode());
        Assert.assertEquals(ISSUER, manifest.getIssuer());
        Assert.assertEquals(AUTH_URL, manifest.getInteractiveLoginUrl());

        long nowSec = clockMs.get() / 1000L;
        Map<String, Object> claims = baseClaims("emp-001", "tenant-corp", nowSec - 10, nowSec + 600);
        claims.put("name", "Lin Wei");
        claims.put("email", "lin.wei@corp.example.com");
        claims.put("department_id", "dept-ai");
        claims.put("department_name", "AI Platform");
        claims.put("department_path", "/rd/ai-platform");
        claims.put("roles", Arrays.asList("corp-admin", "corp-dev"));

        String jwt1 = signRs256("key-1", rsaKey1.getPrivate(), claims);
        AuthSession session = provider.authenticate(AuthCredentials.oidcJwt(jwt1));
        AuthPrincipal principal = session.getPrincipal();

        Assert.assertEquals("emp-001", principal.getPrincipalId());
        Assert.assertEquals("tenant-corp", principal.getTenantId());
        Assert.assertEquals("Lin Wei", principal.getDisplayName());
        Assert.assertEquals("dept-ai", principal.getDepartmentId());
        Assert.assertEquals("/rd/ai-platform", principal.getDepartmentPath());
        Assert.assertTrue(principal.hasRole(TenantRole.TENANT_ADMIN));
        Assert.assertTrue(principal.hasRole(TenantRole.MEMBER));

        // Directory resolver was populated from verified OIDC claims and stays tenant-fenced
        DirectoryResolver directory = provider.getDirectoryResolver();
        Assert.assertTrue(directory.findPrincipal("tenant-corp", "emp-001").isPresent());
        Assert.assertFalse(directory.findPrincipal("other-tenant", "emp-001").isPresent());
        Assert.assertEquals("AI Platform", directory.findDepartment("tenant-corp", "dept-ai").get().getName());
        Assert.assertEquals(1, directory.listDepartmentMembers("tenant-corp", "dept-ai").size());

        // Key rotation: unknown kid triggers JWKS refresh and succeeds with key-2
        String jwt2 = signRs256("key-2", rsaKey2.getPrivate(), claims);
        AuthPrincipal rotated = provider.verifyToken(jwt2);
        Assert.assertEquals("emp-001", rotated.getPrincipalId());
        Assert.assertEquals(2, jwksCalls.get());

        // Token revocation & subject revocation immediately block further verification
        provider.revokeToken(jwt2);
        assertVerifyFails(provider, jwt2, HarnessAuthorizationException.ERROR_TOKEN_REVOKED);

        // Subject-level revocation blocks previously issued jwt1 as well
        provider.revokeSubjectSessions("tenant-corp", "emp-001", null);
        assertVerifyFails(provider, jwt1, HarnessAuthorizationException.ERROR_TOKEN_REVOKED);
    }

    @Test
    public void forgedExpiredUnsignedAndWrongAudienceTokensRejected() throws Exception {
        final AtomicLong clockMs = new AtomicLong(1_700_000_000_000L);
        long nowSec = clockMs.get() / 1000L;
        String staticJwks = buildJwksJson("key-1", (RSAPublicKey) rsaKey1.getPublic());

        OidcAuthConfig rsOnlyConfig = OidcAuthConfig.builder()
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .staticJwksJson(staticJwks)
                .clockSkewSeconds(5L)
                .clock(clockMs::get)
                .build();
        OidcIdentityProvider provider = new OidcIdentityProvider(rsOnlyConfig);

        // 1. alg=none unsigned JWT MUST be rejected
        String algNoneJwt = base64Url("{\"alg\":\"none\",\"typ\":\"JWT\"}") + "."
                + base64Url(HarnessJson.toJson(baseClaims("hacker", "tenant-a", nowSec - 10, nowSec + 300))) + ".sig";
        assertVerifyFails(provider, algNoneJwt, HarnessAuthorizationException.ERROR_INVALID_TOKEN);

        // 2. Algorithm confusion: HS256 token rejected when hs256Secret is not configured
        String hsToken = signHs256("test-only-hmac-secret-0123456789",
                baseClaims("emp-hs", "tenant-a", nowSec - 10, nowSec + 300));
        assertVerifyFails(provider, hsToken, HarnessAuthorizationException.ERROR_INVALID_TOKEN);

        // 3. Forged / signed with wrong RSA key rejected
        String wrongKeyJwt = signRs256("key-1", rsaKey2.getPrivate(),
                baseClaims("forger", "tenant-a", nowSec - 10, nowSec + 300));
        assertVerifyFails(provider, wrongKeyJwt, HarnessAuthorizationException.ERROR_INVALID_TOKEN);

        // 4. Tampered payload rejected
        String validJwt = signRs256("key-1", rsaKey1.getPrivate(),
                baseClaims("emp-1", "tenant-a", nowSec - 10, nowSec + 300));
        String[] parts = validJwt.split("\\.");
        Map<String, Object> tamperedClaims = baseClaims("emp-1", "tenant-admin-takeover", nowSec - 10, nowSec + 300);
        String tamperedJwt = parts[0] + "." + base64Url(HarnessJson.toJson(tamperedClaims)) + "." + parts[2];
        assertVerifyFails(provider, tamperedJwt, HarnessAuthorizationException.ERROR_INVALID_TOKEN);

        // 5. Expired JWT rejected with AUTH_TOKEN_EXPIRED
        String expiredJwt = signRs256("key-1", rsaKey1.getPrivate(),
                baseClaims("emp-1", "tenant-a", nowSec - 600, nowSec - 100));
        assertVerifyFails(provider, expiredJwt, HarnessAuthorizationException.ERROR_TOKEN_EXPIRED);

        // 6. Wrong issuer rejected
        Map<String, Object> badIss = baseClaims("emp-1", "tenant-a", nowSec - 10, nowSec + 300);
        badIss.put("iss", "https://evil.example.com");
        assertVerifyFails(provider, signRs256("key-1", rsaKey1.getPrivate(), badIss),
                HarnessAuthorizationException.ERROR_INVALID_TOKEN);

        // 7. Wrong audience rejected
        Map<String, Object> badAud = baseClaims("emp-1", "tenant-a", nowSec - 10, nowSec + 300);
        badAud.put("aud", "other-app");
        assertVerifyFails(provider, signRs256("key-1", rsaKey1.getPrivate(), badAud),
                HarnessAuthorizationException.ERROR_INVALID_TOKEN);

        // 8. Missing tenant claim without defaultTenantId rejected fail-closed
        Map<String, Object> noTenant = baseClaims("emp-1", "tenant-a", nowSec - 10, nowSec + 300);
        noTenant.remove("tenant_id");
        assertVerifyFails(provider, signRs256("key-1", rsaKey1.getPrivate(), noTenant),
                HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED);

        // 9. Explicitly configured HS256 succeeds
        OidcIdentityProvider hsProvider = new OidcIdentityProvider(OidcAuthConfig.builder()
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .hs256Secret("test-only-hmac-secret-0123456789")
                .clock(clockMs::get)
                .build());
        AuthPrincipal hsPrincipal = hsProvider.verifyToken(hsToken);
        Assert.assertEquals("emp-hs", hsPrincipal.getPrincipalId());
        Assert.assertEquals("tenant-a", hsPrincipal.getTenantId());
    }

    @Test
    public void serviceLoaderDiscoversOidcPluginAndRespectsExplicitEnableGate() {
        ExtensionRegistry registry = ExtensionRegistry.discover();
        DiscoveredExtension found = null;
        for (DiscoveredExtension ext : registry.list()) {
            if (OidcAuthExtension.EXTENSION_ID.equals(ext.getManifest().getId())) {
                found = ext;
                break;
            }
        }
        Assert.assertNotNull("auth-oidc must be discovered via ServiceLoader", found);
        Assert.assertFalse(found.isEnabled());
        Assert.assertTrue(found.getManifest().hasCapability(ExtensionCapability.AUTH));
        Assert.assertTrue(found.getManifest().hasCapability(ExtensionCapability.DIRECTORY));
        Assert.assertFalse(registry.findService(HarnessAuthServiceKeys.IDENTITY_PROVIDER).isPresent());

        registry.enable(OidcAuthExtension.EXTENSION_ID);
        IdentityProvider provider = registry.service(HarnessAuthServiceKeys.IDENTITY_PROVIDER);
        DirectoryResolver directory = registry.service(HarnessAuthServiceKeys.DIRECTORY_RESOLVER);
        Assert.assertEquals(OidcIdentityProvider.PROVIDER_ID, provider.providerId());
        Assert.assertEquals(OidcDirectoryResolver.RESOLVER_ID, directory.resolverId());

        registry.disable(OidcAuthExtension.EXTENSION_ID);
        Assert.assertFalse(registry.findService(HarnessAuthServiceKeys.IDENTITY_PROVIDER).isPresent());
    }

    @Test
    public void subjectRevocationFailsClosedWhenJwtOmitsIatEvenAfterClockAdvances() throws Exception {
        final AtomicLong clockMs = new AtomicLong(1_760_000_000_000L);
        long nowSec = clockMs.get() / 1000L;
        OidcAuthConfig config = OidcAuthConfig.builder()
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .hs256Secret("test-only-hmac-secret-0123456789")
                .clock(clockMs::get)
                .build();
        OidcIdentityProvider provider = new OidcIdentityProvider(config);

        Map<String, Object> noIatClaims = baseClaims("emp-no-iat", "tenant-a", nowSec - 10, nowSec + 3600);
        noIatClaims.remove("iat");
        String noIatJwt = signHs256("test-only-hmac-secret-0123456789", noIatClaims);

        // Before revocation, JWT without iat validates normally
        Assert.assertEquals("emp-no-iat", provider.verifyToken(noIatJwt).getPrincipalId());

        // Revoke subject sessions and advance clock well past the +1s cutoff margin
        provider.revokeSubjectSessions("tenant-a", "emp-no-iat", null);
        clockMs.addAndGet(10_000L);

        // Must still fail closed with AUTH_TOKEN_REVOKED
        assertVerifyFails(provider, noIatJwt, HarnessAuthorizationException.ERROR_TOKEN_REVOKED);

        // A newly issued JWT carrying an iat strictly after cutoff succeeds
        long afterCutoffSec = clockMs.get() / 1000L;
        String freshJwt = signHs256("test-only-hmac-secret-0123456789",
                baseClaims("emp-no-iat", "tenant-a", afterCutoffSec, afterCutoffSec + 3600));
        Assert.assertEquals("emp-no-iat", provider.verifyToken(freshJwt).getPrincipalId());
    }

    @Test
    public void extensionUsesHostProvidedConfigWithoutDuplicateServiceKeyError() throws Exception {
        final AtomicLong clockMs = new AtomicLong(1_760_000_000_000L);
        long nowSec = clockMs.get() / 1000L;
        final OidcAuthConfig hostConfig = OidcAuthConfig.builder()
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .hs256Secret("host-provided-hmac-secret-0123456789")
                .clock(clockMs::get)
                .build();
        Ai4jExtension hostConfigExt = new Ai4jExtension() {
            @Override
            public ExtensionManifest manifest() {
                return ExtensionManifest.builder()
                        .id("host-oidc-config")
                        .name("Host OIDC Config")
                        .version("1.0.0")
                        .capability(ExtensionCapability.AUTH)
                        .build();
            }

            @Override
            public void apply(ExtensionContext context) {
                context.provide(OidcAuthExtension.CONFIG_SERVICE_KEY, hostConfig);
            }
        };

        ExtensionRegistry registry = ExtensionRegistry.of(hostConfigExt, new OidcAuthExtension());
        registry.enable("host-oidc-config");
        registry.enable(OidcAuthExtension.EXTENSION_ID);

        IdentityProvider provider = registry.service(HarnessAuthServiceKeys.IDENTITY_PROVIDER);
        String jwt = signHs256("host-provided-hmac-secret-0123456789",
                baseClaims("emp-host", "tenant-a", nowSec - 5, nowSec + 600));
        Assert.assertEquals("emp-host", provider.verifyToken(jwt).getPrincipalId());
    }

    private static void assertVerifyFails(IdentityProvider provider, String jwt, String expectedCode) {
        try {
            provider.verifyToken(jwt);
            Assert.fail("Expected HarnessAuthorizationException " + expectedCode);
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(expectedCode, ex.getErrorCode());
        }
    }

    private static Map<String, Object> baseClaims(String sub, String tenantId, long iatSec, long expSec) {
        Map<String, Object> claims = new LinkedHashMap<String, Object>();
        claims.put("iss", ISSUER);
        claims.put("aud", Collections.singletonList(AUDIENCE));
        claims.put("sub", sub);
        claims.put("tenant_id", tenantId);
        claims.put("iat", Long.valueOf(iatSec));
        claims.put("exp", Long.valueOf(expSec));
        claims.put("jti", "jti-" + sub + "-" + iatSec);
        return claims;
    }

    private static String buildDiscoveryJson() {
        Map<String, Object> doc = new LinkedHashMap<String, Object>();
        doc.put("issuer", ISSUER);
        doc.put("jwks_uri", JWKS_URL);
        doc.put("authorization_endpoint", AUTH_URL);
        return HarnessJson.toJson(doc);
    }

    private static String buildJwksJson(String kid, RSAPublicKey publicKey) {
        return HarnessJson.toJson(Collections.singletonMap("keys",
                Collections.singletonList(buildRsaJwk(kid, publicKey))));
    }

    private static String buildDualJwksJson(String kid1, RSAPublicKey key1, String kid2, RSAPublicKey key2) {
        return HarnessJson.toJson(Collections.singletonMap("keys",
                Arrays.asList(buildRsaJwk(kid1, key1), buildRsaJwk(kid2, key2))));
    }

    private static Map<String, Object> buildRsaJwk(String kid, RSAPublicKey publicKey) {
        Map<String, Object> jwk = new LinkedHashMap<String, Object>();
        jwk.put("kty", "RSA");
        jwk.put("alg", "RS256");
        jwk.put("use", "sig");
        jwk.put("kid", kid);
        jwk.put("n", base64UrlUnsigned(publicKey.getModulus()));
        jwk.put("e", base64UrlUnsigned(publicKey.getPublicExponent()));
        return jwk;
    }

    private static String signRs256(String kid, PrivateKey privateKey, Map<String, Object> claims) throws Exception {
        Map<String, Object> header = new LinkedHashMap<String, Object>();
        header.put("alg", "RS256");
        header.put("typ", "JWT");
        header.put("kid", kid);
        String signingInput = base64Url(HarnessJson.toJson(header)) + "." + base64Url(HarnessJson.toJson(claims));
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(privateKey);
        sig.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        return signingInput + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(sig.sign());
    }

    private static String signHs256(String secret, Map<String, Object> claims) throws Exception {
        Map<String, Object> header = new LinkedHashMap<String, Object>();
        header.put("alg", "HS256");
        header.put("typ", "JWT");
        String signingInput = base64Url(HarnessJson.toJson(header)) + "." + base64Url(HarnessJson.toJson(claims));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] sig = mac.doFinal(signingInput.getBytes(StandardCharsets.US_ASCII));
        return signingInput + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(sig);
    }

    private static String base64Url(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String base64UrlUnsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] stripped = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, stripped, 0, stripped.length);
            bytes = stripped;
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}

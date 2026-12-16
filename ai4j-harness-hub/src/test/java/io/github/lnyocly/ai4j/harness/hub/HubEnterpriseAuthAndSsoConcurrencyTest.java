package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.plugin.auth.oidc.OidcHttpFetcher;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * End-to-end and concurrency verification for Hub Enterprise Auth, Day-0 temporary {@code root}
 * handover &amp; safe deletion, dynamic OIDC PKCE + atomic SQL CAS single-use SSO code exchange,
 * Beyond Trusted Proxy auth, multi-tenant isolation, and sub-millisecond cached token verification.
 */
public class HubEnterpriseAuthAndSsoConcurrencyTest {

    @Test
    public void bootstrapRootHandoverSafeDeleteDynamicOidcAndProjectContainerFlow() throws Exception {
        Path tempRoot = Files.createTempDirectory("ai4j-hub-enterprise-auth-");
        Path dataDir = tempRoot.resolve("data");
        ConfigurableApplicationContext ctx = null;
        try {
            HarnessHubCliArgs cli = HarnessHubCliArgs.parse(new String[]{
                    "--server.port=0",
                    "--ai4j.harness.multi-tenant=true",
                    "--ai4j.harness.hub.auth.local-enabled=false",
                    "--ai4j.harness.hub.ui.enabled=false",
                    "--ai4j.harness.hub.data-dir=" + dataDir.toAbsolutePath()
            });
            ctx = SpringApplication.run(HarnessHubApplication.class, cli.toSpringArgsArray());
            int port = resolveLocalPort(ctx);
            String base = "http://127.0.0.1:" + port;

            // 1. Fresh install created temporary bootstrap root with random 16-char password
            HubManagedIdentityProvider hubAuth = ctx.getBean(HubManagedIdentityProvider.class);
            String rootPassword = hubAuth.getLastGeneratedRootPasswordForTest();
            Assert.assertNotNull("Expected auto-generated bootstrap root password", rootPassword);
            Assert.assertTrue("Expected >=16 char strong root password", rootPassword.length() >= 16);

            HttpResult bootStatus = httpRequest("GET", base + "/api/harness/admin/bootstrap-status?tenantId=default", null, null);
            Assert.assertEquals(200, bootStatus.status);
            Map<String, Object> bootMap = HarnessJson.parseMap(bootStatus.body);
            Assert.assertEquals(Boolean.TRUE, bootMap.get("rootActive"));
            Assert.assertEquals(Boolean.FALSE, bootMap.get("hasNonRootAdmin"));
            Assert.assertEquals(Boolean.FALSE, bootMap.get("canDeleteRoot"));

            // 2. Login as temporary root
            Map<String, Object> loginReq = new LinkedHashMap<String, Object>();
            loginReq.put("providerId", "auth-hub");
            loginReq.put("tenantId", "default");
            loginReq.put("username", "root");
            loginReq.put("password", rootPassword);
            HttpResult loginRes = httpRequest("POST", base + "/api/harness/auth/login", null, loginReq);
            Assert.assertEquals(200, loginRes.status);
            Map<String, Object> sessionMap = HarnessJson.parseMap(loginRes.body);
            String rootToken = String.valueOf(sessionMap.get("accessToken"));
            Assert.assertTrue("Expected ahub_ token", rootToken.startsWith("ahub_"));

            // 3. Attempting to delete root BEFORE handover MUST be blocked with 409 ROOT_HANDOVER_REQUIRED
            HttpResult earlyDelete = httpRequest("POST", base + "/api/harness/admin/root/delete", rootToken,
                    Collections.<String, Object>singletonMap("tenantId", "default"));
            Assert.assertEquals(409, earlyDelete.status);
            Assert.assertTrue(earlyDelete.body.contains(HubManagedIdentityProvider.ERROR_ROOT_HANDOVER_REQUIRED));

            // 4. Configure OIDC dynamically via Admin API (no restart!) and verify secret is never leaked
            Map<String, Object> oidcCfg = new LinkedHashMap<String, Object>();
            oidcCfg.put("tenantId", "default");
            oidcCfg.put("oidcEnabled", Boolean.TRUE);
            oidcCfg.put("oidcDisplayName", "Entra ID SSO");
            oidcCfg.put("oidcIssuer", "https://login.example.internal/v2.0");
            oidcCfg.put("oidcClientId", "ai4j-hub-client");
            oidcCfg.put("oidcClientSecret", "super-secret-entra-value");
            oidcCfg.put("oidcAuthorizationEndpoint", "https://login.example.internal/authorize");
            oidcCfg.put("oidcTokenEndpoint", "https://login.example.internal/token");
            HttpResult saveCfgRes = httpRequest("PUT", base + "/api/harness/admin/auth/config", rootToken, oidcCfg);
            Assert.assertEquals(200, saveCfgRes.status);
            Assert.assertFalse("Client secret must never be returned", saveCfgRes.body.contains("super-secret-entra-value"));
            Assert.assertTrue(saveCfgRes.body.contains("\"oidcClientSecretConfigured\":true"));

            // /api/auth/methods immediately exposes auth-hub-oidc with zero restart
            HttpResult methodsRes = httpRequest("GET", base + "/api/auth/methods", null, null);
            Assert.assertEquals(200, methodsRes.status);
            Assert.assertTrue("Expected dynamic auth-hub-oidc method", methodsRes.body.contains("auth-hub-oidc"));
            Assert.assertTrue("Expected Entra ID SSO displayName", methodsRes.body.contains("Entra ID SSO"));

            // 5. Register a Project ledger container via POST /api/harness/projects
            Map<String, Object> projectReq = new LinkedHashMap<String, Object>();
            projectReq.put("projectId", "core-payments");
            projectReq.put("allowedRepoRemotes", Collections.singletonList("https://git.internal/org/core-payments.git"));
            projectReq.put("approvalRequired", Boolean.TRUE);
            HttpResult createProjRes = httpRequest("POST", base + "/api/harness/projects", rootToken, projectReq);
            Assert.assertEquals(200, createProjRes.status);
            Assert.assertTrue(createProjRes.body.contains("core-payments"));

            HttpResult listProjRes = httpRequest("GET", base + "/api/harness/projects", rootToken, null);
            Assert.assertEquals(200, listProjRes.status);
            Assert.assertTrue(listProjRes.body.contains("core-payments"));

            // 6. Create official non-root TENANT_ADMIN account 'alice', sign in, and delete bootstrap root
            Map<String, Object> aliceReq = new LinkedHashMap<String, Object>();
            aliceReq.put("username", "alice");
            aliceReq.put("displayName", "Alice Enterprise Admin");
            aliceReq.put("email", "alice@company.internal");
            aliceReq.put("password", "AliceStrongPass#2026");
            aliceReq.put("role", "TENANT_ADMIN");
            HttpResult aliceCreateRes = httpRequest("POST", base + "/api/harness/admin/accounts", rootToken, aliceReq);
            Assert.assertEquals(200, aliceCreateRes.status);
            Assert.assertTrue(aliceCreateRes.body.contains("\"canDeleteRoot\":true"));

            Map<String, Object> aliceLoginReq = new LinkedHashMap<String, Object>();
            aliceLoginReq.put("providerId", "auth-hub");
            aliceLoginReq.put("tenantId", "default");
            aliceLoginReq.put("username", "alice");
            aliceLoginReq.put("password", "AliceStrongPass#2026");
            HttpResult aliceLoginRes = httpRequest("POST", base + "/api/harness/auth/login", null, aliceLoginReq);
            Assert.assertEquals(200, aliceLoginRes.status);
            String aliceToken = String.valueOf(HarnessJson.parseMap(aliceLoginRes.body).get("accessToken"));

            // Delete root using alice's session
            HttpResult deleteRootRes = httpRequest("POST", base + "/api/harness/admin/root/delete", aliceToken,
                    Collections.<String, Object>singletonMap("tenantId", "default"));
            Assert.assertEquals(200, deleteRootRes.status);
            Assert.assertTrue(deleteRootRes.body.contains("\"rootActive\":false"));

            // Old root token MUST be invalidated immediately (even with L1 verify cache active!)
            HttpResult staleRootCall = httpRequest("GET", base + "/api/harness/auth/me", rootToken, null);
            Assert.assertEquals(401, staleRootCall.status);

            // Revoking TENANT_ADMIN from the LAST active admin (alice) MUST fail with 409 LAST_ADMIN_PROTECTED
            Map<String, Object> revokeLastReq = new LinkedHashMap<String, Object>();
            revokeLastReq.put("principalId", "alice");
            revokeLastReq.put("role", "TENANT_ADMIN");
            HttpResult revokeLastRes = httpRequest("POST", base + "/api/harness/admin/roles/revoke", aliceToken, revokeLastReq);
            Assert.assertEquals(409, revokeLastRes.status);
            Assert.assertTrue(revokeLastRes.body.contains(HubManagedIdentityProvider.ERROR_LAST_ADMIN_PROTECTED));
        } finally {
            if (ctx != null) {
                ctx.close();
            }
            deleteRecursively(tempRoot);
        }
    }

    @Test
    public void oidcPkceAtomicCasSingleUseReplayAndBeyondProxyFlow() throws Exception {
        JdbcDataSource ds = createUniqueH2DataSource("sso_cas_");
        JdbcHubAuthStore store = new JdbcHubAuthStore(ds, HarnessSqlDialect.H2, true);
        JdbcRbacAuthorizer rbac = new JdbcRbacAuthorizer(ds, HarnessSqlDialect.H2, true, true);
        HarnessHubProperties props = new HarnessHubProperties();
        HubAuthSettingsResolver resolver = new HubAuthSettingsResolver(store, props);
        HubManagedIdentityProvider hubAuth = new HubManagedIdentityProvider(
                store, rbac, resolver, "acme", true, HubManagedIdentityProvider.DEFAULT_SESSION_TTL_MILLIS,
                System::currentTimeMillis);

        // Generate RSA keypair + static JWKS JSON for offline RS256 OIDC verification
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        final RSAPublicKey rsaPub = (RSAPublicKey) kp.getPublic();
        final RSAPrivateKey rsaPriv = (RSAPrivateKey) kp.getPrivate();
        final String jwksJson = buildJwksJson("k1", rsaPub);
        final String issuer = "https://idp.acme.internal";
        final String clientId = "ai4j-acme-client";

        Map<String, Object> patch = new LinkedHashMap<String, Object>();
        patch.put("oidcEnabled", Boolean.TRUE);
        patch.put("oidcIssuer", issuer);
        patch.put("oidcClientId", clientId);
        patch.put("oidcClientSecret", "secret-xyz");
        patch.put("oidcAuthorizationEndpoint", issuer + "/authorize");
        patch.put("oidcTokenEndpoint", issuer + "/token");
        patch.put("oidcJwksUri", issuer + "/jwks");
        patch.put("oidcAdminGroups", Collections.singletonList("ai4j-admins"));
        patch.put("proxyEnabled", Boolean.TRUE);
        patch.put("proxySharedSecret", "beyond-gw-shared-secret");
        patch.put("proxyAdminGroups", Collections.singletonList("beyond-superadmins"));
        resolver.update("acme", patch);

        final String idToken = signRs256Jwt(rsaPriv, "k1", issuer, clientId,
                "bob@acme.internal", "Bob OIDC Admin", "bob@acme.internal",
                Arrays.asList("ai4j-admins", "eng"));

        HubSsoFlowService.TokenExchangeClient mockTokenClient = new HubSsoFlowService.TokenExchangeClient() {
            @Override
            public Map<String, Object> exchangeAuthorizationCode(String tokenEndpoint, String cid,
                                                                 String secret, String code,
                                                                 String redirectUri, String codeVerifier) {
                Assert.assertEquals(issuer + "/token", tokenEndpoint);
                Assert.assertEquals(clientId, cid);
                Assert.assertEquals("secret-xyz", secret);
                Assert.assertNotNull(codeVerifier);
                Assert.assertTrue(codeVerifier.length() >= 32);
                Map<String, Object> res = new LinkedHashMap<String, Object>();
                res.put("id_token", idToken);
                res.put("token_type", "Bearer");
                return res;
            }

            @Override
            public Map<String, Object> fetchDiscoveryDocument(String discoveryUrl) {
                return Collections.emptyMap();
            }
        };
        OidcHttpFetcher mockFetcher = new OidcHttpFetcher() {
            @Override
            public String get(String url) {
                return jwksJson;
            }
        };

        final HubSsoFlowService sso = new HubSsoFlowService(
                store, resolver, hubAuth, rbac, "acme", mockTokenClient, mockFetcher, System::currentTimeMillis);

        // Step 1: Authorize URL contains PKCE S256 challenge & state
        String authUrl = sso.buildOidcAuthorizeUrl("acme", "desktop", "https://hub.acme.internal",
                "http://127.0.0.1:45678/callback", "desk-state-1");
        Assert.assertTrue(authUrl.contains("code_challenge_method=S256"));
        String state = extractQueryParam(authUrl, "state");
        Assert.assertNotNull(state);

        // Step 2: Callback mints single-use sso_* exchange code
        HubSsoFlowService.CallbackOutcome cb = sso.handleOidcCallback("idp-auth-code-999", state, null, null);
        Assert.assertTrue(cb.desktop);
        Assert.assertTrue(cb.oneTimeCode.startsWith("sso_"));
        Assert.assertEquals("http://127.0.0.1:45678/callback", cb.desktopRedirectUri);

        // Step 3: 20 concurrent threads race to exchange the SAME one-time sso_* code -> EXACTLY 1 succeeds!
        final int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        final CountDownLatch ready = new CountDownLatch(threads);
        final CountDownLatch go = new CountDownLatch(1);
        final AtomicInteger successes = new AtomicInteger(0);
        final AtomicInteger failures = new AtomicInteger(0);
        List<Future<AuthSession>> futures = new ArrayList<Future<AuthSession>>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(new Callable<AuthSession>() {
                @Override
                public AuthSession call() throws Exception {
                    ready.countDown();
                    go.await(5, TimeUnit.SECONDS);
                    try {
                        AuthSession s = sso.exchangeOneTimeCode(cb.oneTimeCode);
                        successes.incrementAndGet();
                        return s;
                    } catch (HarnessAuthorizationException expected) {
                        failures.incrementAndGet();
                        return null;
                    }
                }
            }));
        }
        Assert.assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        AuthSession winner = null;
        for (Future<AuthSession> f : futures) {
            AuthSession s = f.get(10, TimeUnit.SECONDS);
            if (s != null) {
                winner = s;
            }
        }
        pool.shutdownNow();
        Assert.assertEquals("Atomic SQL CAS must allow exactly 1 single-use SSO exchange", 1, successes.get());
        Assert.assertEquals(threads - 1, failures.get());
        Assert.assertNotNull(winner);
        Assert.assertEquals("bob@acme.internal", winner.getPrincipal().getPrincipalId());
        Assert.assertTrue("Admin group must grant TENANT_ADMIN",
                winner.getPrincipal().hasRole(TenantRole.TENANT_ADMIN));

        // Step 4: Beyond / Trusted Proxy header auth checks shared secret & group mapping
        Map<String, String> badHeaders = new LinkedHashMap<String, String>();
        badHeaders.put("X-Ai4j-Proxy-Secret", "wrong-secret");
        badHeaders.put("X-Forwarded-User", "carol");
        try {
            sso.exchangeTrustedProxy("acme", badHeaders, "web", null, null);
            Assert.fail("Expected 401 on wrong Beyond proxy secret");
        } catch (HarnessAuthorizationException expected) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_UNAUTHENTICATED, expected.getErrorCode());
        }

        Map<String, String> goodHeaders = new LinkedHashMap<String, String>();
        goodHeaders.put("X-Ai4j-Proxy-Secret", "beyond-gw-shared-secret");
        goodHeaders.put("X-Forwarded-User", "carol");
        goodHeaders.put("X-Forwarded-Email", "carol@acme.internal");
        goodHeaders.put("X-Forwarded-Groups", "eng,beyond-superadmins");
        HubSsoFlowService.ProxyOutcome proxyOut = sso.exchangeTrustedProxy("acme", goodHeaders, "web", null, null);
        Assert.assertNotNull(proxyOut.session);
        Assert.assertEquals("carol", proxyOut.session.getPrincipal().getPrincipalId());
        Assert.assertTrue(proxyOut.session.getPrincipal().hasRole(TenantRole.TENANT_ADMIN));
    }

    @Test
    public void multiReplicaBootstrapRaceMultiTenantIsolationAndFastCachedVerify() throws Exception {
        JdbcDataSource ds = createUniqueH2DataSource("ha_conc_");
        JdbcHubAuthStore store = new JdbcHubAuthStore(ds, HarnessSqlDialect.H2, true);
        JdbcRbacAuthorizer rbac = new JdbcRbacAuthorizer(ds, HarnessSqlDialect.H2, true, true);
        HubAuthSettingsResolver resolver = new HubAuthSettingsResolver(store, new HarnessHubProperties());

        // 16 simulated replicas boot concurrently against the same DB
        final int replicas = 16;
        ExecutorService bootPool = Executors.newFixedThreadPool(replicas);
        final CountDownLatch bootLatch = new CountDownLatch(1);
        final AtomicInteger winners = new AtomicInteger(0);
        List<Future<?>> bootFutures = new ArrayList<Future<?>>();
        for (int i = 0; i < replicas; i++) {
            final HubManagedIdentityProvider replicaAuth = new HubManagedIdentityProvider(
                    store, rbac, resolver, "default", true,
                    HubManagedIdentityProvider.DEFAULT_SESSION_TTL_MILLIS, System::currentTimeMillis);
            bootFutures.add(bootPool.submit(new Runnable() {
                @Override
                public void run() {
                    try {
                        bootLatch.await(5, TimeUnit.SECONDS);
                        if (replicaAuth.ensureBootstrapRootIfNeeded(null) != null) {
                            winners.incrementAndGet();
                        }
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
            }));
        }
        bootLatch.countDown();
        for (Future<?> f : bootFutures) {
            f.get(10, TimeUnit.SECONDS);
        }
        bootPool.shutdownNow();
        Assert.assertEquals("Exactly one replica should create the bootstrap root row", 1, winners.get());

        // Multi-tenant high-concurrency verifyToken test (2 tenants, 50 concurrent workers x 40 ops = 2000 verifications)
        final HubManagedIdentityProvider sharedAuth = new HubManagedIdentityProvider(
                store, rbac, resolver, "default", true,
                HubManagedIdentityProvider.DEFAULT_SESSION_TTL_MILLIS, System::currentTimeMillis);
        final AuthSession sessionA = sharedAuth.issueSession(
                "tenant-alpha", "user-a", "User A", "a@alpha.io",
                EnumSet.of(TenantRole.MEMBER), "hub-account", null);
        final AuthSession sessionB = sharedAuth.issueSession(
                "tenant-beta", "user-b", "User B", "b@beta.io",
                EnumSet.of(TenantRole.WORK_OWNER), "hub-account", null);

        // Warm cache once
        Assert.assertEquals("tenant-alpha", sharedAuth.verifyToken(sessionA.getAccessToken()).getTenantId());
        Assert.assertEquals("tenant-beta", sharedAuth.verifyToken(sessionB.getAccessToken()).getTenantId());

        int workers = 50;
        final int iterationsPerWorker = 40;
        ExecutorService verifyPool = Executors.newFixedThreadPool(workers);
        long startNanos = System.nanoTime();
        List<Future<?>> verifyFutures = new ArrayList<Future<?>>();
        for (int w = 0; w < workers; w++) {
            final boolean isAlpha = (w % 2 == 0);
            verifyFutures.add(verifyPool.submit(new Runnable() {
                @Override
                public void run() {
                    for (int k = 0; k < iterationsPerWorker; k++) {
                        AuthPrincipal p = sharedAuth.verifyToken(
                                isAlpha ? sessionA.getAccessToken() : sessionB.getAccessToken());
                        Assert.assertEquals(isAlpha ? "tenant-alpha" : "tenant-beta", p.getTenantId());
                        Assert.assertEquals(isAlpha ? "user-a" : "user-b", p.getPrincipalId());
                    }
                }
            }));
        }
        for (Future<?> f : verifyFutures) {
            f.get(10, TimeUnit.SECONDS);
        }
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        verifyPool.shutdownNow();
        // 2,000 concurrent cached verifications across 50 threads must complete effortlessly well under 10ms/op
        Assert.assertTrue("Expected sub-millisecond cached verifyToken throughput, total ms=" + elapsedMs,
                elapsedMs < 2_000L);
    }

    // ---- Test Helpers ----

    private static JdbcDataSource createUniqueH2DataSource(String prefix) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + prefix + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        return ds;
    }

    private static String buildJwksJson(String kid, RSAPublicKey pub) {
        String n = base64UrlUnsigned(pub.getModulus().toByteArray());
        String e = base64UrlUnsigned(pub.getPublicExponent().toByteArray());
        Map<String, Object> key = new LinkedHashMap<String, Object>();
        key.put("kty", "RSA");
        key.put("kid", kid);
        key.put("use", "sig");
        key.put("alg", "RS256");
        key.put("n", n);
        key.put("e", e);
        return HarnessJson.toJson(Collections.<String, Object>singletonMap("keys", Collections.singletonList(key)));
    }

    private static String signRs256Jwt(RSAPrivateKey privateKey, String kid, String issuer, String audience,
                                       String subject, String name, String email, List<String> groups) throws Exception {
        Map<String, Object> header = new LinkedHashMap<String, Object>();
        header.put("alg", "RS256");
        header.put("typ", "JWT");
        header.put("kid", kid);
        long nowSec = System.currentTimeMillis() / 1000L;
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("iss", issuer);
        payload.put("aud", audience);
        payload.put("sub", subject);
        payload.put("name", name);
        payload.put("email", email);
        payload.put("groups", groups);
        payload.put("iat", Long.valueOf(nowSec));
        payload.put("exp", Long.valueOf(nowSec + 600L));

        String h = Base64.getUrlEncoder().withoutPadding().encodeToString(
                HarnessJson.toJson(header).getBytes(StandardCharsets.UTF_8));
        String p = Base64.getUrlEncoder().withoutPadding().encodeToString(
                HarnessJson.toJson(payload).getBytes(StandardCharsets.UTF_8));
        String signingInput = h + "." + p;
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(privateKey);
        sig.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        String s = Base64.getUrlEncoder().withoutPadding().encodeToString(sig.sign());
        return signingInput + "." + s;
    }

    private static String base64UrlUnsigned(byte[] raw) {
        byte[] stripped = raw;
        if (raw.length > 1 && raw[0] == 0) {
            stripped = new byte[raw.length - 1];
            System.arraycopy(raw, 1, stripped, 0, stripped.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(stripped);
    }

    private static String extractQueryParam(String rawUrl, String name) throws Exception {
        String query = URI.create(rawUrl).getRawQuery();
        if (query == null) {
            return null;
        }
        for (String pair : query.split("&")) {
            int idx = pair.indexOf('=');
            String k = idx >= 0 ? URLDecoder.decode(pair.substring(0, idx), "UTF-8") : pair;
            if (name.equals(k)) {
                return idx >= 0 ? URLDecoder.decode(pair.substring(idx + 1), "UTF-8") : "";
            }
        }
        return null;
    }

    private static int resolveLocalPort(ConfigurableApplicationContext ctx) {
        String portStr = ctx.getEnvironment().getProperty("local.server.port");
        Assert.assertNotNull("Expected local.server.port", portStr);
        return Integer.parseInt(portStr);
    }

    private static HttpResult httpRequest(String method, String url, String bearerToken, Map<String, Object> body)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5_000);
        conn.setReadTimeout(10_000);
        conn.setRequestProperty("Accept", "application/json");
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if (body != null) {
            byte[] bytes = HarnessJson.toJson(body).getBytes(StandardCharsets.UTF_8);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
        }
        int status = conn.getResponseCode();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String text = readStream(in);
        conn.disconnect();
        return new HttpResult(status, text);
    }

    private static String readStream(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = stream.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try {
            Files.walk(root).sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup.
                }
            });
        } catch (IOException ignored) {
            // Best-effort temp cleanup.
        }
    }

    private static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}

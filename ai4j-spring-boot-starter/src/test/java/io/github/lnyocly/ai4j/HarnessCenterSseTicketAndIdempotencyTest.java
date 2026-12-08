package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Contract tests for DEF-BRIDGE-05 (short-lived single-use SSE ticket, forbidding long-lived
 * Bearer tokens in URL query strings) and DEF-SDK-07 (idempotency receipt survival across rebuild).
 */
public class HarnessCenterSseTicketAndIdempotencyTest {

    private JdbcHarnessStore store;
    private HarnessCommandGateway gateway;
    private MockMvc mockMvc;

    private static final String TOKEN_A = "long-lived-bearer-tenant-a";

    @Before
    public void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:sse_ticket_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        this.store = JdbcHarnessStore.builder()
                .dataSource(ds)
                .harnessId("sse-ticket-harness")
                .requireTenantContext(true)
                .build();
        this.gateway = new HarnessCommandGateway(store);
        AiHarnessProperties props = new AiHarnessProperties();
        props.setMultiTenant(true);

        IdentityProvider idp = new IdentityProvider() {
            @Override
            public String providerId() {
                return "test-idp";
            }

            @Override
            public AuthCapabilityManifest capabilityManifest() {
                return AuthCapabilityManifest.builder()
                        .providerId("test-idp")
                        .displayName("Test IDP")
                        .authMode(AuthCapabilityManifest.AuthMode.PASSWORD_TOKEN)
                        .multiTenantSupported(true)
                        .build();
            }

            @Override
            public AuthSession authenticate(AuthCredentials credentials) {
                throw new UnsupportedOperationException();
            }

            @Override
            public AuthPrincipal verifyToken(String token) {
                if (TOKEN_A.equals(token)) {
                    return AuthPrincipal.builder()
                            .tenantId("tenant-a")
                            .principalId("alice")
                            .displayName("Alice")
                            .authProvider("test-idp")
                            .roles(EnumSet.of(TenantRole.TENANT_ADMIN))
                            .build();
                }
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_INVALID_TOKEN, "invalid token");
            }

            @Override
            public void revokeToken(String token) {
            }

            @Override
            public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            }
        };

        HarnessCenterController controller = new HarnessCenterController(
                gateway,
                new FleetCenterService(gateway),
                props,
                new HarnessCenterSseHub(0L),
                null,
                new JdbcRbacAuthorizer(ds, HarnessSqlDialect.detect(ds), true, true),
                Collections.singletonList(idp),
                Collections.emptyList(),
                null,
                null
        );
        this.mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @After
    public void tearDown() {
        if (gateway != null) {
            gateway.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void sseForbidsQueryBearerTokenAndEnforcesSingleUseTicket() throws Exception {
        // 1) Long-lived Bearer token in ?token= query param MUST fail closed with 401.
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/events/stream")
                        .param("token", TOKEN_A))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());

        // 2) Issue short-lived SSE ticket via POST /events/ticket with Authorization header.
        MvcResult ticketRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/events/ticket")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN_A))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> body = HarnessJson.fromJson(
                ticketRes.getResponse().getContentAsString(StandardCharsets.UTF_8), Map.class);
        String ticket = String.valueOf(body.get("ticket"));
        Assert.assertNotNull(ticket);
        Assert.assertTrue(ticket.startsWith("sse_"));
        Assert.assertNotEquals(TOKEN_A, ticket);

        // 3) Cross-tenant override with ticket MUST fail with 403.
        MvcResult ticketResCross = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/events/ticket")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN_A))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        String crossTicket = String.valueOf(HarnessJson.fromJson(
                ticketResCross.getResponse().getContentAsString(StandardCharsets.UTF_8), Map.class).get("ticket"));
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/events/stream")
                        .param("ticket", crossTicket)
                        .param("tenantId", "tenant-b"))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        // 4) First use of valid ticket succeeds.
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/events/stream")
                        .param("ticket", ticket))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.request().asyncStarted());

        // 5) Replaying the same ticket MUST fail with 401 (strictly single-use).
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/events/stream")
                        .param("ticket", ticket))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());

        // 6) Direct expiry check on HarnessSseTicketStore.
        HarnessSseTicketStore shortStore = new HarnessSseTicketStore(1L);
        AuthPrincipal p = AuthPrincipal.builder()
                .tenantId("tenant-a")
                .principalId("alice")
                .roles(EnumSet.of(TenantRole.TENANT_ADMIN))
                .build();
        HarnessSseTicketStore.IssuedTicket expiring = shortStore.issue(p, "tenant-a");
        long deadline = System.currentTimeMillis() + 50L;
        while (System.currentTimeMillis() <= expiring.expiresAtEpochMs && System.currentTimeMillis() < deadline) {
            Thread.yield();
        }
        try {
            shortStore.consume(expiring.ticket);
            Assert.fail("expired SSE ticket must be rejected");
        } catch (HarnessAuthorizationException expected) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_TOKEN_EXPIRED, expected.getErrorCode());
        }
    }

    @Test
    public void idempotencyReceiptsSurviveRebuildEntitiesFromEvents() {
        HarnessCenterIdempotencyStore idemStore = new HarnessCenterIdempotencyStore(store);
        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("taskId", "t-1");
            idemStore.save("tenant-a", "tasks:create", "idem-key-xyz", "t-1", 200, payload);
            Assert.assertNotNull(idemStore.find("tenant-a", "tasks:create", "idem-key-xyz"));

            store.rebuildEntitiesFromEvents();

            HarnessCenterIdempotencyStore.StoredReceipt afterRebuild =
                    idemStore.find("tenant-a", "tasks:create", "idem-key-xyz");
            Assert.assertNotNull("idempotency receipt must survive rebuildEntitiesFromEvents", afterRebuild);
            Assert.assertEquals("t-1", afterRebuild.getTargetId());
            Assert.assertEquals(200, afterRebuild.getStatusCode());
        }
    }
}

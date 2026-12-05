package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import org.junit.Assert;
import org.junit.Test;

/**
 * Unit tests for {@link CrossTenantA2ABridgePolicy} (fail-closed allowlist &amp; bidirectional
 * actor mapping) and {@link ScopedA2ABridgeToken} (HMAC-SHA256 signing &amp; scope/tenant verification).
 */
public class CrossTenantA2ABridgePolicyAndTokenTest {

    @Test
    public void defaultPolicyFailsClosedForAllTraffic() {
        CrossTenantA2ABridgePolicy policy = CrossTenantA2ABridgePolicy.denyAll();
        Assert.assertTrue(policy.isEmpty());
        try {
            policy.authorizeOutbound("tenant-a", "tenant-b", "http://127.0.0.1:8080/a2a", "peer.handoff");
            Assert.fail("Expected A2A_BRIDGE_DENIED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(CrossTenantA2ABridgePolicy.ERROR_BRIDGE_DENIED, ex.getErrorCode());
        }
        try {
            policy.authorizeInbound("tenant-a", "tenant-b", "peer.handoff");
            Assert.fail("Expected A2A_BRIDGE_DENIED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(CrossTenantA2ABridgePolicy.ERROR_BRIDGE_DENIED, ex.getErrorCode());
        }
    }

    @Test
    public void rejectsWildcardScopeAndSameTenantRules() {
        try {
            CrossTenantA2ABridgePolicy.RouteRule.builder()
                    .sourceTenantId("tenant-a")
                    .targetTenantId("tenant-b")
                    .targetAgentEndpoint("http://127.0.0.1:8080/a2a")
                    .allowedScope("*")
                    .tokenEnvRef("BRIDGE_SECRET_AB")
                    .build();
            Assert.fail("Wildcard scope must be rejected");
        } catch (HarnessValidationException expected) {
            Assert.assertTrue(expected.getMessage().contains("wildcard"));
        }

        try {
            CrossTenantA2ABridgePolicy.RouteRule.builder()
                    .sourceTenantId("tenant-a")
                    .targetTenantId("tenant-a")
                    .targetAgentEndpoint("http://127.0.0.1:8080/a2a")
                    .allowedScope("peer.handoff")
                    .tokenEnvRef("BRIDGE_SECRET_AA")
                    .build();
            Assert.fail("Same-tenant rule must be rejected");
        } catch (HarnessValidationException expected) {
            Assert.assertTrue(expected.getMessage().contains("distinct"));
        }
    }

    @Test
    public void allowlistEnforcesRouteScopeAndBidirectionalActorMapping() {
        CrossTenantA2ABridgePolicy policy = CrossTenantA2ABridgePolicy.builder()
                .allow(CrossTenantA2ABridgePolicy.RouteRule.builder()
                        .ruleId("ab-handoff")
                        .sourceTenantId("tenant-a")
                        .targetTenantId("tenant-b")
                        .targetAgentEndpoint("https://center-b.example.test/api/v1/harness/peers/a2a/inbound/")
                        .allowedScope("peer.handoff")
                        .tokenEnvRef("A2A_BRIDGE_AB_SECRET")
                        .outboundActorMapping("ceo-a", "ext-ceo-a")
                        .inboundActorMapping("ext-ceo-a", "partner:tenant-a:ceo")
                        .allowedTargetRecipient("ceo-b")
                        .build())
                .build();

        CrossTenantA2ABridgePolicy.RouteRule matched = policy.authorizeOutbound(
                "tenant-a", "tenant-b",
                "https://center-b.example.test/api/v1/harness/peers/a2a/inbound",
                "peer.handoff");
        Assert.assertEquals("ab-handoff", matched.getRuleId());
        Assert.assertEquals("ext-ceo-a", policy.mapOutboundActor(matched, "ceo-a"));
        Assert.assertEquals("partner:tenant-a:ceo", policy.mapInboundActor(matched, "ext-ceo-a"));
        Assert.assertEquals("a2a:tenant-a/other-agent", policy.mapInboundActor(matched, "other-agent"));
        Assert.assertEquals("ceo-b", policy.resolveInboundRecipient(matched, "ceo-b"));

        // Disallowed scope denied with A2A_BRIDGE_SCOPE_DENIED.
        try {
            policy.authorizeOutbound("tenant-a", "tenant-b",
                    "https://center-b.example.test/api/v1/harness/peers/a2a/inbound", "peer.admin");
            Assert.fail("Expected A2A_BRIDGE_SCOPE_DENIED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(CrossTenantA2ABridgePolicy.ERROR_BRIDGE_SCOPE_DENIED, ex.getErrorCode());
        }

        // Wrong endpoint denied with A2A_BRIDGE_DENIED.
        try {
            policy.authorizeOutbound("tenant-a", "tenant-b",
                    "https://evil.example.test/a2a", "peer.handoff");
            Assert.fail("Expected A2A_BRIDGE_DENIED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(CrossTenantA2ABridgePolicy.ERROR_BRIDGE_DENIED, ex.getErrorCode());
        }

        // Unlisted recipient denied with A2A_BRIDGE_RECIPIENT_DENIED.
        try {
            policy.resolveInboundRecipient(matched, "secret-worker-b");
            Assert.fail("Expected A2A_BRIDGE_RECIPIENT_DENIED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(CrossTenantA2ABridgePolicy.ERROR_BRIDGE_RECIPIENT_DENIED, ex.getErrorCode());
        }
    }

    @Test
    public void scopedTokenSignVerifyAndRejectTamperingExpiryScopeAndTenantSwap() {
        String secret = "test-bridge-hmac-secret-value";
        long now = 1_750_000_000_000L;
        String token = ScopedA2ABridgeToken.issue(
                secret, "tenant-a", "tenant-b", "peer.handoff", "ext-ceo-a", now, 60_000L);

        ScopedA2ABridgeToken.Claims claims = ScopedA2ABridgeToken.verify(
                token, secret, "tenant-a", "tenant-b", "peer.handoff", now + 10_000L);
        Assert.assertEquals("tenant-a", claims.getSourceTenantId());
        Assert.assertEquals("tenant-b", claims.getTargetTenantId());
        Assert.assertEquals("peer.handoff", claims.getScope());
        Assert.assertEquals("ext-ceo-a", claims.getSubjectActorId());

        // Expired token rejected.
        try {
            ScopedA2ABridgeToken.verify(token, secret, "tenant-a", "tenant-b", "peer.handoff", now + 60_001L);
            Assert.fail("Expected A2A_BRIDGE_TOKEN_EXPIRED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(ScopedA2ABridgeToken.ERROR_TOKEN_EXPIRED, ex.getErrorCode());
        }

        // Scope escalation rejected.
        try {
            ScopedA2ABridgeToken.verify(token, secret, "tenant-a", "tenant-b", "peer.admin", now + 1_000L);
            Assert.fail("Expected A2A_BRIDGE_SCOPE_DENIED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(ScopedA2ABridgeToken.ERROR_TOKEN_SCOPE_DENIED, ex.getErrorCode());
        }

        // Tenant swap rejected.
        try {
            ScopedA2ABridgeToken.verify(token, secret, "tenant-a", "tenant-c", "peer.handoff", now + 1_000L);
            Assert.fail("Expected A2A_BRIDGE_TENANT_MISMATCH");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(ScopedA2ABridgeToken.ERROR_TOKEN_TENANT_MISMATCH, ex.getErrorCode());
        }

        // Wrong secret or tampered signature rejected.
        try {
            ScopedA2ABridgeToken.verify(token, "wrong-secret", "tenant-a", "tenant-b", "peer.handoff", now + 1_000L);
            Assert.fail("Expected A2A_BRIDGE_TOKEN_INVALID");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(ScopedA2ABridgeToken.ERROR_TOKEN_INVALID, ex.getErrorCode());
        }
        String tampered = token.substring(0, token.length() - 2) + "xx";
        try {
            ScopedA2ABridgeToken.verify(tampered, secret, "tenant-a", "tenant-b", "peer.handoff", now + 1_000L);
            Assert.fail("Expected A2A_BRIDGE_TOKEN_INVALID on tampered token");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(ScopedA2ABridgeToken.ERROR_TOKEN_INVALID, ex.getErrorCode());
        }
    }
}

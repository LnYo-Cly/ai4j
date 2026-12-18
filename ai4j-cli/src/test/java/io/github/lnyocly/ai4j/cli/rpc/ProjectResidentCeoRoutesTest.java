package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoAction;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoActionContext;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoAuthorizationDecision;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoProposal;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Verifies project-isolated Resident CEO daemon routes ({@code /harness/resident-ceo/*}):
 * dual-project isolation on disk and in responses, Tier 2 fail-closed rejection,
 * {@code advisory-only} vs {@code approval-gated} + {@code trustedSenders}, session reset with
 * deterministic cold-start summary, proposal approve/reject (empty reason rejected), and
 * owner-only access control.
 */
public class ProjectResidentCeoRoutesTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;
    private Path isolatedHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        isolatedHome = tempFolder.newFolder("ai4j-resident-ceo-home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void isolatesProjectsEnforcesPolicyAndTierTwoFailClosedAndManagesProposalsAndSession() throws Exception {
        Path ceoRoot = isolatedHome.resolve(".ai4j").resolve("resident-ceo");

        // ---- Pre-seed two pending Tier 1 proposals on disk (before the daemon caches the project) ----
        ProjectResidentCeoService seed = new ProjectResidentCeoService(ceoRoot);
        ResidentCeoActionContext untrustedCtx = ResidentCeoActionContext.builder()
                .callerActorId("ceo:alice")
                .senderActorId("ceo:alice")
                .leaseOwnerPersonId("owner")
                .targetRef("peer-req-1")
                .summary("promote delegate request")
                .build();
        ResidentCeoAuthorizationDecision first = seed.evaluateAction(
                "project-alpha", "owner", ResidentCeoAction.PROMOTE_AND_DISPATCH, untrustedCtx);
        assertFalse(first.isAllowed());
        assertTrue(first.isRequiresApproval());
        ResidentCeoAuthorizationDecision second = seed.evaluateAction(
                "project-alpha", "owner", ResidentCeoAction.DOC_SYNC_PLAN, untrustedCtx);
        assertTrue(second.isRequiresApproval());

        // Tier 2 actions are permanently fail-closed denied even on the service directly.
        for (ResidentCeoAction tier2 : new ResidentCeoAction[]{
                ResidentCeoAction.MERGE_PR, ResidentCeoAction.TASK_COMPLETE,
                ResidentCeoAction.REVIEW_CONSENT, ResidentCeoAction.FORCE_TAKEOVER}) {
            ResidentCeoAuthorizationDecision denied = seed.evaluateAction(
                    "project-alpha", "owner", tier2, untrustedCtx);
            assertFalse("Tier 2 must never be allowed: " + tier2, denied.isAllowed());
            assertFalse(denied.isRequiresApproval());
            assertEquals(ResidentCeoAuthorizationDecision.REASON_TIER2_DENIED, denied.getReasonCode());
        }
        assertTrue(Files.isRegularFile(ceoRoot.resolve("project-alpha").resolve("owner").resolve("profile.json")));

        // ---- Start daemon ----
        Path ws = tempFolder.newFolder("ws-resident-ceo").toPath();
        Path daemonFile = tempFolder.newFolder("daemon-resident-ceo-home").toPath().resolve("daemon.json");
        String ownerToken = "owner-resident-ceo-001";
        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, ownerToken, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        daemon.start();
        try {
            String base = daemon.getUrl();
            DaemonAuthManager.IssuedScopedCredential agentCred = daemon.issueAgentCredential("agent-1", "sess-a1", 60_000L);

            // Access control: unauthenticated -> 401, agent -> 403.
            assertEquals(401, request("GET", base + "/harness/resident-ceo/profile?projectId=project-alpha", null, null).status);
            assertEquals(403, request("GET", base + "/harness/resident-ceo/profile?projectId=project-alpha",
                    agentCred.getToken(), null).status);

            // GET profile alpha: default advisory-only with 2 pending proposals pre-seeded; session present.
            HttpRes alphaProfile = request("GET", base + "/harness/resident-ceo/profile?projectId=project-alpha",
                    ownerToken, null);
            assertEquals(200, alphaProfile.status);
            ObjectNode alpha = CliJson.parseObject(alphaProfile.body);
            assertEquals("advisory-only", alpha.path("profile").path("policy").asText());
            assertTrue(alpha.path("profile").path("readOnly").asBoolean());
            assertTrue(alpha.path("profile").path("mcpDisabled").asBoolean());
            assertEquals(2, alpha.path("pendingProposals").asInt());
            String alphaSessionId = alpha.path("session").path("sessionId").asText();
            assertFalse(alphaSessionId.isEmpty());

            // GET profile beta: fresh, never polluted by project-alpha.
            ObjectNode beta = CliJson.parseObject(request("GET",
                    base + "/harness/resident-ceo/profile?projectId=project-beta", ownerToken, null).body);
            assertEquals("advisory-only", beta.path("profile").path("policy").asText());
            assertEquals(0, beta.path("pendingProposals").asInt());
            assertEquals(0, beta.path("profile").path("trustedSenders").size());
            String betaSessionId = beta.path("session").path("sessionId").asText();
            assertNotEquals(alphaSessionId, betaSessionId);

            // POST profile alpha: approval-gated + trusted sender ceo:bob auto-delegate.
            HttpRes updateAlpha = request("POST", base + "/harness/resident-ceo/profile", ownerToken,
                    "{\"projectId\":\"project-alpha\",\"policy\":\"approval-gated\",\"trustedSenders\":["
                            + "{\"actorId\":\"ceo:bob\",\"displayName\":\"Bob\",\"trustLevel\":\"auto-delegate\"}]}");
            assertEquals(200, updateAlpha.status);
            ObjectNode updatedAlpha = CliJson.parseObject(updateAlpha.body);
            assertEquals("approval-gated", updatedAlpha.path("profile").path("policy").asText());
            assertEquals(1, updatedAlpha.path("profile").path("trustedSenders").size());
            assertEquals("ceo:bob", updatedAlpha.path("profile").path("trustedSenders").get(0).path("actorId").asText());
            assertEquals(2, updatedAlpha.path("pendingProposals").asInt());

            // POST profile beta: persist its own profile; alpha must stay untouched.
            assertEquals(200, request("POST", base + "/harness/resident-ceo/profile", ownerToken,
                    "{\"projectId\":\"project-beta\",\"policy\":\"advisory-only\",\"trustedSenders\":[]}").status);
            ObjectNode alphaAfterBeta = CliJson.parseObject(request("GET",
                    base + "/harness/resident-ceo/profile?projectId=project-alpha", ownerToken, null).body);
            assertEquals("approval-gated", alphaAfterBeta.path("profile").path("policy").asText());
            assertEquals(1, alphaAfterBeta.path("profile").path("trustedSenders").size());
            assertEquals(2, alphaAfterBeta.path("pendingProposals").asInt());
            ObjectNode betaAfter = CliJson.parseObject(request("GET",
                    base + "/harness/resident-ceo/profile?projectId=project-beta", ownerToken, null).body);
            assertEquals(0, betaAfter.path("profile").path("trustedSenders").size());
            // Distinct on-disk directories per project.
            assertTrue(Files.isRegularFile(ceoRoot.resolve("project-alpha").resolve("owner").resolve("profile.json")));
            assertTrue(Files.isRegularFile(ceoRoot.resolve("project-beta").resolve("owner").resolve("profile.json")));

            // Proposals list for alpha has two pending.
            ObjectNode proposalsNode = CliJson.parseObject(request("GET",
                    base + "/harness/resident-ceo/proposals?projectId=project-alpha", ownerToken, null).body);
            assertEquals(2, proposalsNode.path("count").asInt());
            String pendingForApprove = proposalsNode.path("proposals").get(0).path("proposalId").asText();
            String pendingForReject = proposalsNode.path("proposals").get(1).path("proposalId").asText();

            // Tier 2 approve is fail-closed 403 regardless of proposal state.
            HttpRes tier2Approve = request("POST", base + "/harness/resident-ceo/proposals/" + pendingForApprove
                    + "/approve", ownerToken, "{\"projectId\":\"project-alpha\",\"action\":\"merge_pr\"}");
            assertEquals(403, tier2Approve.status);
            assertEquals(ProjectResidentCeoService.ERROR_TIER2_FORBIDDEN,
                    CliJson.parseObject(tier2Approve.body).path("errorCode").asText());
            HttpRes tier2ApproveTakeover = request("POST", base + "/harness/resident-ceo/proposals/" + pendingForApprove
                    + "/approve", ownerToken, "{\"projectId\":\"project-alpha\",\"action\":\"force_takeover\"}");
            assertEquals(403, tier2ApproveTakeover.status);

            // Approve proposal #1 (trust sender) -> APPROVED + trusted sender added.
            HttpRes approveRes = request("POST", base + "/harness/resident-ceo/proposals/" + pendingForApprove
                    + "/approve", ownerToken, "{\"projectId\":\"project-alpha\",\"targetNodeId\":\"edge-1\","
                    + "\"agentId\":\"agent-7\",\"trustSender\":true}");
            assertEquals(200, approveRes.status);
            ObjectNode approved = CliJson.parseObject(approveRes.body);
            assertTrue(approved.path("approved").asBoolean());
            assertEquals("APPROVED", approved.path("proposal").path("status").asText());
            assertEquals("edge-1", approved.path("proposal").path("approvedTargetNodeId").asText());
            assertEquals("agent-7", approved.path("proposal").path("approvedAgentId").asText());

            // Re-approving a decided proposal -> 409 conflict.
            assertEquals(409, request("POST", base + "/harness/resident-ceo/proposals/" + pendingForApprove
                    + "/approve", ownerToken, "{\"projectId\":\"project-alpha\",\"action\":\"promote_and_dispatch\"}").status);

            // Reject requires non-empty reason.
            HttpRes emptyReason = request("POST", base + "/harness/resident-ceo/proposals/" + pendingForReject
                    + "/reject", ownerToken, "{\"projectId\":\"project-alpha\",\"reason\":\"  \"}");
            assertEquals(400, emptyReason.status);
            assertEquals(ProjectResidentCeoService.ERROR_REASON_REQUIRED,
                    CliJson.parseObject(emptyReason.body).path("errorCode").asText());

            // Reject with reason -> REJECTED.
            HttpRes rejectedRes = request("POST", base + "/harness/resident-ceo/proposals/" + pendingForReject
                    + "/reject", ownerToken, "{\"projectId\":\"project-alpha\",\"reason\":\"not needed now\"}");
            assertEquals(200, rejectedRes.status);
            ObjectNode rejected = CliJson.parseObject(rejectedRes.body);
            assertTrue(rejected.path("rejected").asBoolean());
            assertEquals("REJECTED", rejected.path("proposal").path("status").asText());
            assertEquals("not needed now", rejected.path("proposal").path("rejectionReason").asText());

            // Session reset rotates session and returns deterministic cold-start summary.
            HttpRes resetRes = request("POST", base + "/harness/resident-ceo/reset", ownerToken,
                    "{\"projectId\":\"project-alpha\",\"reason\":\"turn_budget\"}");
            assertEquals(200, resetRes.status);
            ObjectNode reset = CliJson.parseObject(resetRes.body);
            assertTrue(reset.path("rotated").asBoolean());
            assertEquals(alphaSessionId, reset.path("previousSessionId").asText());
            String coldStart = reset.path("coldStartSummary").asText();
            assertTrue(coldStart.contains("project-alpha/owner"));
            assertTrue(coldStart.contains("rotated=turn_budget"));
            String nextSessionId = reset.path("nextSessionId").asText();
            assertNotEquals(alphaSessionId, nextSessionId);
            ObjectNode alphaAfterReset = CliJson.parseObject(request("GET",
                    base + "/harness/resident-ceo/profile?projectId=project-alpha", ownerToken, null).body);
            assertEquals(nextSessionId, alphaAfterReset.path("session").path("sessionId").asText());
            // Beta session untouched by alpha reset.
            ObjectNode betaAfterReset = CliJson.parseObject(request("GET",
                    base + "/harness/resident-ceo/profile?projectId=project-beta", ownerToken, null).body);
            assertEquals(betaSessionId, betaAfterReset.path("session").path("sessionId").asText());
        } finally {
            daemon.close();
        }

        // ---- Reload from disk with a fresh service: persisted policy/senders/session/proposals survive ----
        ProjectResidentCeoService reloaded = new ProjectResidentCeoService(ceoRoot);
        ProjectResidentCeoService.ProfileState alphaState = reloaded.stateFor("project-alpha", "owner");
        assertEquals("approval-gated", alphaState.profile.getPolicy().wireValue());
        assertTrue(alphaState.profile.findTrustedSender("ceo:bob") != null);
        assertTrue(alphaState.profile.findTrustedSender("ceo:alice") != null);
        assertEquals(ResidentCeoProposal.STATUS_APPROVED, alphaState.proposals.get(0).getStatus());
        assertEquals(ResidentCeoProposal.STATUS_REJECTED, alphaState.proposals.get(1).getStatus());

        // Trusted sender auto-delegates when approval-gated and no overlap; overlap or untrusted -> pending.
        ResidentCeoActionContext trustedCtx = ResidentCeoActionContext.builder()
                .callerActorId("ceo:alice")
                .senderActorId("ceo:alice")
                .leaseOwnerPersonId("owner")
                .highConfidenceSurfaceOverlap(false)
                .build();
        ResidentCeoAuthorizationDecision autoAllowed = reloaded.evaluateAction(
                "project-alpha", "owner", ResidentCeoAction.PROMOTE_AND_DISPATCH, trustedCtx);
        assertTrue(autoAllowed.isAllowed());
        assertEquals(ResidentCeoAuthorizationDecision.REASON_TRUSTED_AUTO_DELEGATE, autoAllowed.getReasonCode());

        ResidentCeoActionContext overlapCtx = residentCeoCtxWithOverlap("ceo:alice");
        ResidentCeoAuthorizationDecision overlapPending = reloaded.evaluateAction(
                "project-alpha", "owner", ResidentCeoAction.PROMOTE_AND_DISPATCH, overlapCtx);
        assertFalse(overlapPending.isAllowed());
        assertTrue(overlapPending.isRequiresApproval());
        assertEquals(ResidentCeoAuthorizationDecision.REASON_PENDING_APPROVAL_OVERLAP, overlapPending.getReasonCode());

        ResidentCeoActionContext untrustedAfterReload = residentCeoUntrustedCtx("ceo:carol");
        ResidentCeoAuthorizationDecision untrustedPending = reloaded.evaluateAction(
                "project-alpha", "owner", ResidentCeoAction.PROMOTE_AND_DISPATCH, untrustedAfterReload);
        assertTrue(untrustedPending.isRequiresApproval());
        assertEquals(ResidentCeoAuthorizationDecision.REASON_PENDING_APPROVAL_UNTRUSTED, untrustedPending.getReasonCode());

        // Project beta remains advisory-only on disk.
        ProjectResidentCeoService.ProfileState betaState = reloaded.stateFor("project-beta", "owner");
        assertEquals("advisory-only", betaState.profile.getPolicy().wireValue());
        assertTrue(betaState.proposals.isEmpty());
    }

    private static ResidentCeoActionContext residentCeoCtxWithOverlap(String sender) {
        return ResidentCeoActionContext.builder()
                .callerActorId(sender)
                .senderActorId(sender)
                .leaseOwnerPersonId("owner")
                .highConfidenceSurfaceOverlap(true)
                .build();
    }

    private static ResidentCeoActionContext residentCeoUntrustedCtx(String sender) {
        return ResidentCeoActionContext.builder()
                .callerActorId(sender)
                .senderActorId(sender)
                .leaseOwnerPersonId("owner")
                .highConfidenceSurfaceOverlap(false)
                .build();
    }

    private static HttpRes request(String method, String url, String bearerToken, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = conn.getResponseCode();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = in == null ? "" : new String(readAll(in), StandardCharsets.UTF_8);
        return new HttpRes(status, body);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private static final class HttpRes {
        final int status;
        final String body;

        HttpRes(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}

package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.ambient.evolve.TrajectoryRecord;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessEscalateSpec;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end tests for Slice 2 CLI Daemon Decisions routes, owner-only local credential
 * storage, post-settlement Advisory Decision Points (digest match vs drift),
 * {@link ProactiveSentinelBridge} Harness default provider takeover & fallback, and
 * {@link HarnessDreamEngine} {@code ProposalGateEvaluator} gating.
 */
public class HarnessDecisionsRoutesTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private String previousCredentialsProp;
    private Path isolatedCredentialsFile;

    @Before
    public void setUpCredentialsIsolation() throws Exception {
        previousCredentialsProp = System.getProperty(FileDecisionsCredentialStore.CREDENTIALS_FILE_PROPERTY);
        isolatedCredentialsFile = tmp.newFolder("isolated-creds").toPath().resolve("decisions-providers.json");
        System.setProperty(FileDecisionsCredentialStore.CREDENTIALS_FILE_PROPERTY, isolatedCredentialsFile.toString());
    }

    @After
    public void tearDownCredentialsIsolation() {
        if (previousCredentialsProp == null) {
            System.clearProperty(FileDecisionsCredentialStore.CREDENTIALS_FILE_PROPERTY);
        } else {
            System.setProperty(FileDecisionsCredentialStore.CREDENTIALS_FILE_PROPERTY, previousCredentialsProp);
        }
    }

    @Test
    public void httpAuthCrudSecretRedactionKeepKeyAndProbeEndToEnd() throws Exception {
        final List<String> seenAuthHeaders = new CopyOnWriteArrayList<String>();
        StubDecisionsHttpServer mockDecisions = new StubDecisionsHttpServer(new StubResponder() {
            @Override
            public StubReply respond(String path, String authHeader, String body) {
                if (authHeader != null) {
                    seenAuthHeaders.add(authHeader);
                }
                String resp = "{\"model\":\"decider-v1\",\"answers\":{"
                        + "\"health_check\":{\"type\":\"choice\",\"choice\":\"ok\",\"confidence\":0.99}}}";
                return new StubReply(200, resp);
            }
        });

        Path ws = tmp.newFolder("ws-http").toPath();
        Path daemonFile = tmp.newFolder("daemon-home").toPath().resolve("daemon.json");
        String token = "decisions-bearer-token-77";
        String secretKey = "sk-decisions-secret-987654";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        try {
            daemon.start();

            // 1. Unauthenticated requests MUST return 401
            assertEquals(401, http("GET", daemon.getUrl() + "/harness/decisions/providers", null, ws, null).status);
            assertEquals(401, http("POST", daemon.getUrl() + "/harness/decisions/providers/save", null, ws, "{}").status);
            assertEquals(401, http("GET", daemon.getUrl() + "/harness/decisions/settings", null, ws, null).status);
            assertEquals(401, http("GET", daemon.getUrl() + "/harness/decisions/points", null, ws, null).status);

            // 2. Authenticated save (create) with write-only apiKey + setDefault
            ObjectNode saveBody = CliJson.newObject();
            saveBody.put("providerId", "prov_primary");
            saveBody.put("name", "Local Decisions HTTP");
            saveBody.put("vendor", "decisions-http");
            saveBody.put("model", "decider-v1");
            saveBody.put("baseUrl", mockDecisions.baseUrl());
            saveBody.put("apiKey", secretKey);
            saveBody.put("setDefault", true);

            HttpResult created = http("POST", daemon.getUrl() + "/harness/decisions/providers/save",
                    token, ws, CliJson.toJson(saveBody));
            assertEquals(200, created.status);
            assertFalse("Plaintext secret must NEVER appear in HTTP response", created.body.contains(secretKey));
            ObjectNode createdJson = CliJson.parseObject(created.body);
            assertTrue(createdJson.path("ok").asBoolean());
            assertTrue(createdJson.path("created").asBoolean());
            assertEquals("prov_primary", createdJson.path("provider").path("providerId").asText());
            assertEquals("credential:v1:prov_primary", createdJson.path("provider").path("credentialRef").asText());
            assertTrue(createdJson.path("provider").path("hasSecret").asBoolean());
            String maskedKey = createdJson.path("provider").path("apiKeyMasked").asText();
            assertTrue(maskedKey.contains("****"));
            assertEquals("prov_primary", createdJson.path("settings").path("defaultProviderId").asText());

            // Verify secret lives ONLY in isolated local credential store, NEVER inside workspace .ai4j/harness
            assertTrue(Files.isRegularFile(isolatedCredentialsFile));
            String credRaw = new String(Files.readAllBytes(isolatedCredentialsFile), StandardCharsets.UTF_8);
            assertTrue(credRaw.contains(secretKey));
            assertWorkspaceContainsNoSecret(ws.resolve(".ai4j").resolve("harness"), secretKey);

            // 3. Update with blank / masked apiKey preserves stored secret
            ObjectNode updateBody = CliJson.newObject();
            updateBody.put("providerId", "prov_primary");
            updateBody.put("model", "decider-v2");
            updateBody.put("apiKey", "");
            HttpResult updated = http("POST", daemon.getUrl() + "/harness/decisions/providers/save",
                    token, ws, CliJson.toJson(updateBody));
            assertEquals(200, updated.status);
            assertFalse(updated.body.contains(secretKey));
            assertEquals("decider-v2", CliJson.parseObject(updated.body).path("provider").path("model").asText());
            assertTrue(CliJson.parseObject(updated.body).path("provider").path("hasSecret").asBoolean());

            // Also verify submitting the masked placeholder does not overwrite the real key
            ObjectNode maskedUpdate = CliJson.newObject();
            maskedUpdate.put("providerId", "prov_primary");
            maskedUpdate.put("apiKey", maskedKey);
            assertEquals(200, http("POST", daemon.getUrl() + "/harness/decisions/providers/save",
                    token, ws, CliJson.toJson(maskedUpdate)).status);

            // 4. Probe hits mock server with real preserved Bearer secret and persists probe status
            ObjectNode probeBody = CliJson.newObject();
            probeBody.put("providerId", "prov_primary");
            HttpResult probed = http("POST", daemon.getUrl() + "/harness/decisions/providers/probe",
                    token, ws, CliJson.toJson(probeBody));
            assertEquals(200, probed.status);
            assertFalse(probed.body.contains(secretKey));
            ObjectNode probeJson = CliJson.parseObject(probed.body);
            assertTrue(probeJson.path("ok").asBoolean());
            assertTrue(probeJson.path("probe").path("ok").asBoolean());
            assertEquals(200, probeJson.path("probe").path("statusCode").asInt());
            assertTrue(probeJson.path("provider").path("lastProbeOk").asBoolean());
            assertEquals("ok", probeJson.path("provider").path("lastProbeMessage").asText());
            assertTrue("Probe should have sent preserved Bearer secret",
                    seenAuthHeaders.contains("Bearer " + secretKey));

            // 5. GET providers & overview are redacted and expose decisions metadata
            HttpResult listRes = http("GET", daemon.getUrl() + "/harness/decisions/providers", token, ws, null);
            assertEquals(200, listRes.status);
            assertFalse(listRes.body.contains(secretKey));
            assertEquals(1, CliJson.parseObject(listRes.body).path("providers").size());
            assertEquals(7, CliJson.parseObject(listRes.body).path("vendors").size());

            HttpResult ovRes = http("GET", daemon.getUrl() + "/harness/overview", token, ws, null);
            assertEquals(200, ovRes.status);
            assertFalse(ovRes.body.contains(secretKey));
            ObjectNode ovJson = CliJson.parseObject(ovRes.body);
            assertEquals(1, ovJson.path("decisionsProviders").size());
            assertEquals("prov_primary", ovJson.path("decisionsSettings").path("defaultProviderId").asText());
            assertTrue(ovJson.path("decisionsPoints").size() >= 2);

            // 6. Negative validation checks: unsupported vendor, forbidden secret header, unsupported method
            ObjectNode badVendor = CliJson.newObject();
            badVendor.put("vendor", "non-existent-vendor");
            assertEquals(400, http("POST", daemon.getUrl() + "/harness/decisions/providers/save",
                    token, ws, CliJson.toJson(badVendor)).status);

            ObjectNode badHeaders = CliJson.newObject();
            badHeaders.put("providerId", "prov_bad_hdr");
            badHeaders.put("vendor", "decisions-http");
            badHeaders.put("baseUrl", mockDecisions.baseUrl());
            badHeaders.putObject("headers").put("Authorization", "Bearer leaked");
            assertEquals(400, http("POST", daemon.getUrl() + "/harness/decisions/providers/save",
                    token, ws, CliJson.toJson(badHeaders)).status);

            assertEquals(405, http("POST", daemon.getUrl() + "/harness/decisions/providers", token, ws, "{}").status);

            // 7. Settings HTTP GET/POST partial update + validation rejection
            ObjectNode settingsPatch = CliJson.newObject();
            settingsPatch.put("gateMode", "secondary-guard");
            settingsPatch.put("gateMinConfidence", 0.88d);
            HttpResult settingsUpd = http("POST", daemon.getUrl() + "/harness/decisions/settings/update",
                    token, ws, CliJson.toJson(settingsPatch));
            assertEquals(200, settingsUpd.status);
            ObjectNode settingsJson = CliJson.parseObject(settingsUpd.body);
            assertEquals("prov_primary", settingsJson.path("defaultProviderId").asText());
            assertEquals("secondary-guard", settingsJson.path("gateMode").asText());
            assertEquals(0.88d, settingsJson.path("gateMinConfidence").asDouble(), 0.0001d);

            HttpResult settingsGet = http("GET", daemon.getUrl() + "/harness/decisions/settings", token, ws, null);
            assertEquals(200, settingsGet.status);
            assertEquals("secondary-guard", CliJson.parseObject(settingsGet.body).path("gateMode").asText());

            HttpResult pointsGet = http("GET", daemon.getUrl() + "/harness/decisions/points", token, ws, null);
            assertEquals(200, pointsGet.status);
            assertTrue(CliJson.parseObject(pointsGet.body).path("points").size() >= 2);

            // Also verify JSON-RPC bridge (/rpc -> harness.decisions.*)
            ObjectNode rpcBody = CliJson.newObject();
            rpcBody.put("method", "harness.decisions.providers.list");
            HttpResult rpcRes = http("POST", daemon.getUrl() + "/rpc", token, ws, CliJson.toJson(rpcBody));
            assertEquals(200, rpcRes.status);
            assertFalse("RPC response must never leak secret", rpcRes.body.contains(secretKey));
            assertEquals(1, CliJson.parseObject(rpcRes.body).path("providers").size());

            ObjectNode badConf = CliJson.newObject();
            badConf.put("gateMinConfidence", 1.5d);
            assertEquals(400, http("POST", daemon.getUrl() + "/harness/decisions/settings/update",
                    token, ws, CliJson.toJson(badConf)).status);

            ObjectNode badMode = CliJson.newObject();
            badMode.put("gateMode", "invalid-mode");
            assertEquals(400, http("POST", daemon.getUrl() + "/harness/decisions/settings/update",
                    token, ws, CliJson.toJson(badMode)).status);

            // Verify multi-workspace credential isolation when two workspaces reuse the same providerId
            Path wsOther = tmp.newFolder("ws-http-other").toPath();
            String otherSecret = "sk-other-workspace-secret-111111";
            ObjectNode otherSave = CliJson.newObject();
            otherSave.put("providerId", "prov_primary");
            otherSave.put("vendor", "decisions-http");
            otherSave.put("model", "other-v1");
            otherSave.put("baseUrl", mockDecisions.baseUrl());
            otherSave.put("apiKey", otherSecret);
            assertEquals(200, http("POST", daemon.getUrl() + "/harness/decisions/providers/save",
                    token, wsOther, CliJson.toJson(otherSave)).status);

            // 8. Delete provider in ws clears ws defaultProviderId & ws secret without affecting wsOther's secret
            ObjectNode delBody = CliJson.newObject();
            delBody.put("providerId", "prov_primary");
            HttpResult deleted = http("POST", daemon.getUrl() + "/harness/decisions/providers/delete",
                    token, ws, CliJson.toJson(delBody));
            assertEquals(200, deleted.status);
            ObjectNode deletedJson = CliJson.parseObject(deleted.body);
            assertTrue(deletedJson.path("deleted").asBoolean());
            assertNull(CliJson.getString(deletedJson.path("settings"), "defaultProviderId"));

            String credAfterDelete = new String(Files.readAllBytes(isolatedCredentialsFile), StandardCharsets.UTF_8);
            assertFalse("Deleted workspace provider secret must be removed from credential store",
                    credAfterDelete.contains(secretKey));
            assertTrue("Other workspace's secret with the same providerId must remain intact",
                    credAfterDelete.contains(otherSecret));

            // Probing wsOther still sends wsOther's intact Bearer secret
            seenAuthHeaders.clear();
            ObjectNode otherProbe = CliJson.newObject();
            otherProbe.put("providerId", "prov_primary");
            assertEquals(200, http("POST", daemon.getUrl() + "/harness/decisions/providers/probe",
                    token, wsOther, CliJson.toJson(otherProbe)).status);
            assertTrue(seenAuthHeaders.contains("Bearer " + otherSecret));
        } finally {
            daemon.close();
            mockDecisions.close();
        }
    }

    @Test
    public void settingsPersistenceRestartAndAdvisoryPointDigestMatchVsDrift() throws Exception {
        final AtomicInteger callCount = new AtomicInteger(0);
        final AtomicReference<Integer> mockStatus = new AtomicReference<Integer>(Integer.valueOf(200));
        StubDecisionsHttpServer mockDecisions = new StubDecisionsHttpServer(new StubResponder() {
            @Override
            public StubReply respond(String path, String authHeader, String body) {
                callCount.incrementAndGet();
                if (mockStatus.get().intValue() != 200) {
                    return new StubReply(mockStatus.get().intValue(), "{\"error\":\"simulated failure\"}");
                }
                String resp = "{\"model\":\"audit-v1\",\"answers\":{"
                        + "\"risk_level\":{\"type\":\"choice\",\"choice\":\"medium\",\"confidence\":0.88},"
                        + "\"review_needed\":{\"type\":\"noul\",\"noul\":0.65}}}";
                return new StubReply(200, resp);
            }
        });

        Path ws = tmp.newFolder("ws-advisory").toPath();
        String submissionDigest;

        HarnessControlPlaneService cp1 = new HarnessControlPlaneService(ws, () -> "s1", () -> "agent:w", null);
        try {
            HarnessDecisionsRuntimeService rt1 = cp1.getDecisionsRuntime();
            ObjectNode saveProv = CliJson.newObject();
            saveProv.put("providerId", "prov_audit");
            saveProv.put("vendor", "decisions-http");
            saveProv.put("model", "audit-v1");
            saveProv.put("baseUrl", mockDecisions.baseUrl());
            rt1.saveProvider(saveProv, HarnessActor.human("owner"));

            submissionDigest = rt1.getAdvisoryEngine()
                    .getDeclaration(HarnessDecisionsRuntimeService.POINT_POST_SUBMISSION_RISK)
                    .computeDeclarationDigest();

            ObjectNode settingsReq = CliJson.newObject();
            settingsReq.put("defaultProviderId", "prov_audit");
            settingsReq.put("gateMode", "secondary-guard");
            settingsReq.put("gateMinConfidence", 0.91d);
            ArrayNode pts = settingsReq.putArray("enabledPoints");
            ObjectNode matchedPt = pts.addObject();
            matchedPt.put("pointId", HarnessDecisionsRuntimeService.POINT_POST_SUBMISSION_RISK);
            matchedPt.put("bindingDigestPrefix", submissionDigest.substring(0, 16));
            ObjectNode driftedPt = pts.addObject();
            driftedPt.put("pointId", HarnessDecisionsRuntimeService.POINT_POST_COMPLETION_RETRO);
            driftedPt.put("bindingDigestPrefix", "deadbeef00000000");

            rt1.updateSettings(settingsReq, HarnessActor.human("owner"));
        } finally {
            cp1.close();
        }

        // Restart fresh HarnessControlPlaneService on the same workspace and verify full recovery
        HarnessControlPlaneService cp2 = new HarnessControlPlaneService(ws, () -> "s2", () -> "agent:w", null);
        try {
            HarnessDecisionsRuntimeService rt2 = cp2.getDecisionsRuntime();
            Map<String, Object> restoredSettings = rt2.getSettingsPayload();
            assertEquals("prov_audit", restoredSettings.get("defaultProviderId"));
            assertEquals("secondary-guard", restoredSettings.get("gateMode"));
            assertEquals(0.91d, ((Number) restoredSettings.get("gateMinConfidence")).doubleValue(), 0.0001d);

            Map<String, Object> pointsPayload = rt2.listPointsPayload();
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> points = (List<Map<String, Object>>) pointsPayload.get("points");
            boolean sawMatch = false;
            boolean sawDrift = false;
            for (Map<String, Object> pt : points) {
                if (HarnessDecisionsRuntimeService.POINT_POST_SUBMISSION_RISK.equals(pt.get("pointId"))) {
                    assertEquals(Boolean.TRUE, pt.get("enabled"));
                    assertEquals(Boolean.TRUE, pt.get("digestMatches"));
                    sawMatch = true;
                } else if (HarnessDecisionsRuntimeService.POINT_POST_COMPLETION_RETRO.equals(pt.get("pointId"))) {
                    assertEquals(Boolean.TRUE, pt.get("enabled"));
                    assertEquals(Boolean.FALSE, pt.get("digestMatches"));
                    sawDrift = true;
                }
            }
            assertTrue(sawMatch);
            assertTrue(sawDrift);

            // Create -> start -> submit -> complete task
            ObjectNode createTask = CliJson.newObject();
            createTask.put("title", "Verify post-settlement advisory points");
            createTask.put("goal", "Check digest match evaluation and drift skip");
            @SuppressWarnings("unchecked")
            Map<String, Object> taskMap = (Map<String, Object>) cp2.createTask(createTask).get("task");
            String taskId = String.valueOf(taskMap.get("taskId"));

            ObjectNode submitParams = CliJson.newObject();
            submitParams.put("taskId", taskId);
            submitParams.put("completionClaim", "Ready for audit");
            cp2.submitTask(submitParams);
            assertTrue(rt2.awaitPendingAdvisoryEvaluations(5000L));
            assertEquals("Matched post-submission point should call provider once", 1, callCount.get());

            ObjectNode completeParams = CliJson.newObject();
            completeParams.put("taskId", taskId);
            cp2.completeTask(completeParams);
            assertTrue(rt2.awaitPendingAdvisoryEvaluations(5000L));
            assertEquals("Drifted post-completion point MUST NOT call provider", 1, callCount.get());
            assertEquals(TaskStatus.DONE, cp2.getGateway().getTask(taskId).getStatus());

            // Verify both EVALUATED and SKIPPED_DIGEST_MISMATCH appear in overview.recentDecisionPointEvaluations
            Map<String, Object> ov = cp2.overview("owner");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> evals = (List<Map<String, Object>>) ov.get("recentDecisionPointEvaluations");
            assertEquals(2, evals.size());
            boolean foundEvaluated = false;
            boolean foundDriftSkip = false;
            for (Map<String, Object> ev : evals) {
                if (HarnessDecisionsRuntimeService.POINT_POST_SUBMISSION_RISK.equals(ev.get("pointId"))) {
                    assertEquals("EVALUATED", ev.get("status"));
                    foundEvaluated = true;
                } else if (HarnessDecisionsRuntimeService.POINT_POST_COMPLETION_RETRO.equals(ev.get("pointId"))) {
                    assertEquals("SKIPPED_DIGEST_MISMATCH", ev.get("status"));
                    assertEquals("DIGEST_MISMATCH", ev.get("reason"));
                    foundDriftSkip = true;
                }
            }
            assertTrue(foundEvaluated);
            assertTrue(foundDriftSkip);

            // Negative non-blocking check: provider HTTP 500 must NEVER break submitTask settlement
            mockStatus.set(Integer.valueOf(500));
            ObjectNode createTask2 = CliJson.newObject();
            createTask2.put("title", "Verify non-blocking advisory failure");
            @SuppressWarnings("unchecked")
            String taskId2 = String.valueOf(((Map<String, Object>) cp2.createTask(createTask2).get("task")).get("taskId"));
            ObjectNode submit2 = CliJson.newObject();
            submit2.put("taskId", taskId2);
            cp2.submitTask(submit2);
            assertTrue(rt2.awaitPendingAdvisoryEvaluations(5000L));
            assertEquals(TaskStatus.IN_REVIEW, cp2.getGateway().getTask(taskId2).getStatus());

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> evalsAfterErr =
                    (List<Map<String, Object>>) cp2.overview("owner").get("recentDecisionPointEvaluations");
            assertEquals("ERROR_NON_BLOCKING", evalsAfterErr.get(0).get("status"));
        } finally {
            cp2.close();
            mockDecisions.close();
        }
    }

    @Test
    public void proactiveSentinelBridgeTakesOverHarnessDefaultProviderAndFallsBackCleanly() throws Exception {
        final AtomicInteger harnessProviderCalls = new AtomicInteger(0);
        StubDecisionsHttpServer mockDecisions = new StubDecisionsHttpServer(new StubResponder() {
            @Override
            public StubReply respond(String path, String authHeader, String body) {
                harnessProviderCalls.incrementAndGet();
                String resp = "{\"model\":\"sentinel-decisions-v1\",\"answers\":{"
                        + "\"triage\":{\"type\":\"choice\",\"choice\":\"WAKE_MAIN_AGENT\",\"confidence\":0.94},"
                        + "\"urgent\":{\"type\":\"noul\",\"noul\":0.81}}}";
                return new StubReply(200, resp);
            }
        });

        Path ws = tmp.newFolder("ws-sentinel").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-sent", () -> "agent:ceo", null);
        try {
            ProactiveSentinelBridge bridge = new ProactiveSentinelBridge(ws, cp, null);

            // 1. Legacy ambient.systemOne configured (no Harness Decisions Provider yet)
            ObjectNode legacyCfg = CliJson.newObject();
            legacyCfg.put("enabled", true);
            legacyCfg.put("apiHost", "https://api.typesafe.ai/");
            legacyCfg.put("apiKey", "ts-legacy-key-123");
            legacyCfg.put("model", "jev-latest");
            bridge.applyConfig(legacyCfg);

            Map<String, Object> beforeSnap = bridge.statusSnapshot();
            assertEquals(ProactiveSentinelBridge.BACKEND_TYPESAFE_SYSTEMONE, beforeSnap.get("backend"));
            assertEquals(ProactiveSentinelBridge.BACKEND_TYPESAFE_SYSTEMONE, beforeSnap.get("backendUsed"));
            assertNull(beforeSnap.get("providerId"));
            assertEquals("typesafe", beforeSnap.get("vendor"));
            assertEquals(Boolean.FALSE, beforeSnap.get("managedByHarnessDecisions"));

            // 2. Register Harness Decisions Provider -> Sentinel automatically takes over
            ObjectNode provReq = CliJson.newObject();
            provReq.put("providerId", "dprov_sentinel");
            provReq.put("vendor", "decisions-http");
            provReq.put("model", "sentinel-decisions-v1");
            provReq.put("baseUrl", mockDecisions.baseUrl());
            provReq.put("setDefault", true);
            cp.getDecisionsRuntime().saveProvider(provReq, HarnessActor.human("owner"));

            Map<String, Object> takeoverSnap = bridge.statusSnapshot();
            assertEquals(ProactiveSentinelBridge.BACKEND_HARNESS_DECISIONS, takeoverSnap.get("backend"));
            assertEquals(ProactiveSentinelBridge.BACKEND_HARNESS_DECISIONS, takeoverSnap.get("backendUsed"));
            assertEquals("dprov_sentinel", takeoverSnap.get("providerId"));
            assertEquals("decisions-http", takeoverSnap.get("vendor"));
            assertEquals("sentinel-decisions-v1", takeoverSnap.get("model"));
            assertEquals(Boolean.TRUE, takeoverSnap.get("managedByHarnessDecisions"));

            // Trigger a ledger delta (open escalation) and confirm evaluation routes through Harness Decisions Provider
            cp.getGateway().escalate(HarnessEscalateSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .question("Approve production deployment?")
                    .build(), HarnessActor.agent("worker"));
            ProactiveSentinelBridge.EvaluationBatch batch = bridge.evaluateWorkspaceSignals(Instant.now(), true);
            assertEquals(1, harnessProviderCalls.get());
            assertEquals(1, batch.wakeupCount);

            // 3. Disable Harness Decisions Provider -> automatic fallback to legacy ambient.systemOne
            ObjectNode disableReq = CliJson.newObject();
            disableReq.put("providerId", "dprov_sentinel");
            disableReq.put("enabled", false);
            cp.getDecisionsRuntime().saveProvider(disableReq, HarnessActor.human("owner"));

            Map<String, Object> disabledFallback = bridge.statusSnapshot();
            assertEquals(ProactiveSentinelBridge.BACKEND_TYPESAFE_SYSTEMONE, disabledFallback.get("backend"));
            assertNull(disabledFallback.get("providerId"));
            assertEquals("typesafe", disabledFallback.get("vendor"));
            assertEquals(Boolean.FALSE, disabledFallback.get("managedByHarnessDecisions"));

            // 4. Delete Harness Decisions Provider & clear legacy key -> deterministic rules fallback
            ObjectNode delReq = CliJson.newObject();
            delReq.put("providerId", "dprov_sentinel");
            cp.getDecisionsRuntime().deleteProvider(delReq, HarnessActor.human("owner"));

            ObjectNode clearLegacy = CliJson.newObject();
            clearLegacy.put("apiKey", "");
            bridge.applyConfig(clearLegacy);

            Map<String, Object> deterministicFallback = bridge.statusSnapshot();
            assertEquals(ProactiveSentinelBridge.BACKEND_DETERMINISTIC, deterministicFallback.get("backend"));
            assertNull(deterministicFallback.get("providerId"));
            assertEquals("deterministic", deterministicFallback.get("vendor"));
            assertEquals(Boolean.FALSE, deterministicFallback.get("managedByHarnessDecisions"));
        } finally {
            cp.close();
            mockDecisions.close();
        }
    }

    @Test
    public void dreamProposalGateSecondaryGuardAutoPromoteAndDegradedManualFallback() throws Exception {
        final AtomicReference<StubReply> nextGateReply = new AtomicReference<StubReply>(
                new StubReply(200, buildGateJson(0.92d, "block", 0.91d)));
        StubDecisionsHttpServer mockDecisions = new StubDecisionsHttpServer(new StubResponder() {
            @Override
            public StubReply respond(String path, String authHeader, String body) {
                return nextGateReply.get();
            }
        });

        try {
            // Case A: SECONDARY_GUARD blocks high-risk proposal during adoptProposal
            Path wsGuard = tmp.newFolder("ws-gate-guard").toPath();
            HarnessControlPlaneService cpGuard = new HarnessControlPlaneService(wsGuard, () -> "sg", () -> "agent:ceo", null);
            HarnessAmbientDaemon daemonGuard = new HarnessAmbientDaemon(
                    wsGuard, wsGuard.resolve(".ai4j").resolve("ambient.json"), cpGuard, null, null, null);
            try {
                configureDecisionsGate(cpGuard, mockDecisions.baseUrl(), "secondary-guard", 0.85d);
                seedContrastiveTrajectories(daemonGuard.getDreamEngine(), "guard");

                daemonGuard.runDreamNow();
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> props = (List<Map<String, Object>>) daemonGuard.getDreamEngine().statusSnapshot().get("proposals");
                assertFalse(props.isEmpty());
                Map<String, Object> first = props.get(0);
                assertEquals("PROPOSED", first.get("status"));
                assertEquals(Boolean.TRUE, first.get("gateBlocked"));

                ObjectNode adoptReq = CliJson.newObject();
                adoptReq.put("proposalId", String.valueOf(first.get("proposalId")));
                Map<String, Object> blockedRes = daemonGuard.adoptDreamProposal(adoptReq);
                assertEquals(Boolean.FALSE, blockedRes.get("ok"));
                assertEquals(Boolean.TRUE, blockedRes.get("blocked"));
                assertNotNull(blockedRes.get("reason"));
                assertTrue("Blocked proposal must not promote any HarnessRule",
                        cpGuard.getGateway().getState().getLearnedRules().isEmpty());
            } finally {
                daemonGuard.close();
                cpGuard.close();
            }

            // Case B: AUTO_PROMOTE above minConfidence auto-promotes during runDreamCycle
            nextGateReply.set(new StubReply(200, buildGateJson(0.05d, "promote", 0.94d)));
            Path wsAuto = tmp.newFolder("ws-gate-auto").toPath();
            HarnessControlPlaneService cpAuto = new HarnessControlPlaneService(wsAuto, () -> "sa", () -> "agent:ceo", null);
            HarnessAmbientDaemon daemonAuto = new HarnessAmbientDaemon(
                    wsAuto, wsAuto.resolve(".ai4j").resolve("ambient.json"), cpAuto, null, null, null);
            try {
                configureDecisionsGate(cpAuto, mockDecisions.baseUrl(), "auto-promote", 0.85d);
                seedContrastiveTrajectories(daemonAuto.getDreamEngine(), "auto");

                Map<String, Object> dreamRes = daemonAuto.runDreamNow();
                @SuppressWarnings("unchecked")
                Map<String, Object> consolidation = (Map<String, Object>) dreamRes.get("consolidation");
                assertTrue(((Number) consolidation.get("autoPromotedProposalsCount")).intValue() >= 1);

                @SuppressWarnings("unchecked")
                List<Map<String, Object>> props = (List<Map<String, Object>>) daemonAuto.getDreamEngine().statusSnapshot().get("proposals");
                assertEquals("PROMOTED", props.get(0).get("status"));
                assertEquals(Boolean.TRUE, props.get(0).get("autoPromoted"));
                @SuppressWarnings("unchecked")
                Map<String, Object> gateMeta = (Map<String, Object>) props.get(0).get("gateEvaluation");
                assertEquals("AUTO_PROMOTE", gateMeta.get("outcome"));
                assertFalse("Auto-promoted proposal must create real HarnessRule in ledger",
                        cpAuto.getGateway().getState().getLearnedRules().isEmpty());
            } finally {
                daemonAuto.close();
                cpAuto.close();
            }

            // Case C: AUTO_PROMOTE below minConfidence stays PROPOSED (ALLOW_MANUAL)
            nextGateReply.set(new StubReply(200, buildGateJson(0.08d, "promote", 0.62d)));
            Path wsLowConf = tmp.newFolder("ws-gate-lowconf").toPath();
            HarnessControlPlaneService cpLow = new HarnessControlPlaneService(wsLowConf, () -> "sl", () -> "agent:ceo", null);
            HarnessAmbientDaemon daemonLow = new HarnessAmbientDaemon(
                    wsLowConf, wsLowConf.resolve(".ai4j").resolve("ambient.json"), cpLow, null, null, null);
            try {
                configureDecisionsGate(cpLow, mockDecisions.baseUrl(), "auto-promote", 0.85d);
                seedContrastiveTrajectories(daemonLow.getDreamEngine(), "lowconf");

                daemonLow.runDreamNow();
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> props = (List<Map<String, Object>>) daemonLow.getDreamEngine().statusSnapshot().get("proposals");
                assertEquals("PROPOSED", props.get(0).get("status"));
                @SuppressWarnings("unchecked")
                Map<String, Object> gateMeta = (Map<String, Object>) props.get(0).get("gateEvaluation");
                assertEquals("ALLOW_MANUAL", gateMeta.get("outcome"));
                assertTrue(cpLow.getGateway().getState().getLearnedRules().isEmpty());
            } finally {
                daemonLow.close();
                cpLow.close();
            }

            // Case D: AUTO_PROMOTE with provider failure safely degrades to DEGRADED_MANUAL
            nextGateReply.set(new StubReply(500, "{\"error\":\"upstream outage\"}"));
            Path wsFail = tmp.newFolder("ws-gate-fail").toPath();
            HarnessControlPlaneService cpFail = new HarnessControlPlaneService(wsFail, () -> "sf", () -> "agent:ceo", null);
            HarnessAmbientDaemon daemonFail = new HarnessAmbientDaemon(
                    wsFail, wsFail.resolve(".ai4j").resolve("ambient.json"), cpFail, null, null, null);
            try {
                configureDecisionsGate(cpFail, mockDecisions.baseUrl(), "auto-promote", 0.85d);
                seedContrastiveTrajectories(daemonFail.getDreamEngine(), "fail");

                daemonFail.runDreamNow();
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> props = (List<Map<String, Object>>) daemonFail.getDreamEngine().statusSnapshot().get("proposals");
                assertEquals("PROPOSED", props.get(0).get("status"));
                @SuppressWarnings("unchecked")
                Map<String, Object> gateMeta = (Map<String, Object>) props.get(0).get("gateEvaluation");
                assertEquals("DEGRADED_MANUAL", gateMeta.get("outcome"));
                assertTrue(cpFail.getGateway().getState().getLearnedRules().isEmpty());

                // Owner manual adopt still works when provider is degraded
                ObjectNode adoptReq = CliJson.newObject();
                adoptReq.put("proposalId", String.valueOf(props.get(0).get("proposalId")));
                Map<String, Object> adopted = daemonFail.adoptDreamProposal(adoptReq);
                assertEquals(Boolean.TRUE, adopted.get("ok"));
                @SuppressWarnings("unchecked")
                Map<String, Object> adoptedProp = (Map<String, Object>) adopted.get("proposal");
                assertEquals("PROMOTED", adoptedProp.get("status"));
            } finally {
                daemonFail.close();
                cpFail.close();
            }
        } finally {
            mockDecisions.close();
        }
    }

    private static void configureDecisionsGate(HarnessControlPlaneService cp,
                                               String baseUrl,
                                               String gateMode,
                                               double minConfidence) {
        ObjectNode prov = CliJson.newObject();
        prov.put("providerId", "dprov_gate");
        prov.put("vendor", "decisions-http");
        prov.put("model", "gate-v1");
        prov.put("baseUrl", baseUrl);
        prov.put("maxRetries", 0);
        prov.put("setDefault", true);
        cp.getDecisionsRuntime().saveProvider(prov, HarnessActor.human("owner"));

        ObjectNode settings = CliJson.newObject();
        settings.put("gateMode", gateMode);
        settings.put("gateProviderId", "dprov_gate");
        settings.put("gateMinConfidence", minConfidence);
        cp.getDecisionsRuntime().updateSettings(settings, HarnessActor.human("owner"));
    }

    private static void seedContrastiveTrajectories(HarnessDreamEngine dream, String tag) {
        dream.captureTrajectory(TrajectoryRecord.builder()
                .trajectoryId("tr_ok_" + tag)
                .taskType("coding")
                .success(true)
                .steps(2)
                .totalTokens(100)
                .durationMillis(400)
                .toolSteps(Arrays.asList(
                        TrajectoryRecord.ToolStep.builder().toolName("read_file").success(true).build(),
                        TrajectoryRecord.ToolStep.builder().toolName("edit_file").success(true).build()))
                .build());
        dream.captureTrajectory(TrajectoryRecord.builder()
                .trajectoryId("tr_fail_" + tag)
                .taskType("coding")
                .success(false)
                .steps(3)
                .totalTokens(250)
                .durationMillis(1200)
                .toolSteps(Arrays.asList(
                        TrajectoryRecord.ToolStep.builder().toolName("edit_file").success(false).errorMessage("Blind edit").build()))
                .build());
    }

    private static String buildGateJson(double highRisk, String action, double confidence) {
        return "{\"model\":\"gate-v1\",\"answers\":{"
                + "\"high_risk\":{\"type\":\"noul\",\"noul\":" + highRisk + "},"
                + "\"action\":{\"type\":\"choice\",\"choice\":\"" + action + "\",\"confidence\":" + confidence + "}}}";
    }

    private static void assertWorkspaceContainsNoSecret(Path rootDir, String secret) throws IOException {
        if (!Files.exists(rootDir)) {
            return;
        }
        Files.walk(rootDir).forEach(path -> {
            if (Files.isRegularFile(path)) {
                try {
                    String content = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                    assertFalse("Plaintext secret leaked into workspace file: " + path, content.contains(secret));
                } catch (IOException ex) {
                    throw new RuntimeException(ex);
                }
            }
        });
    }

    private static HttpResult http(String method, String url, String token, Path workspace, String jsonBody)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        if (token != null) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        if (workspace != null) {
            conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_WORKSPACE, workspace.toString());
        }
        if (jsonBody != null) {
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
        }
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = stream == null ? "" : readAllUtf8(stream);
        return new HttpResult(status, body);
    }

    private static String readAllUtf8(InputStream stream) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        try (InputStream in = stream) {
            while ((n = in.read(buf)) >= 0) {
                baos.write(buf, 0, n);
            }
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private interface StubResponder {
        StubReply respond(String path, String authHeader, String body);
    }

    private static final class StubReply {
        final int status;
        final String body;

        StubReply(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private static final class StubDecisionsHttpServer implements AutoCloseable {
        private final HttpServer server;

        StubDecisionsHttpServer(final StubResponder responder) throws IOException {
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.server.createContext("/", new HttpHandler() {
                @Override
                public void handle(HttpExchange exchange) throws IOException {
                    String path = exchange.getRequestURI().getPath();
                    String auth = exchange.getRequestHeaders().getFirst("Authorization");
                    String body = readAllUtf8(exchange.getRequestBody());
                    StubReply reply = responder.respond(path, auth, body);
                    byte[] bytes = reply.body.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                    exchange.sendResponseHeaders(reply.status, bytes.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(bytes);
                    }
                }
            });
            this.server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}

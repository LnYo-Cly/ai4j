package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.GovernanceReviewService;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;

/**
 * Security &amp; governance contract tests for DEF-BRIDGE-02 (no silent ACCEPTED_RISK in signConsent)
 * and DEF-POOL-03 (zero plaintext secret leaks on probe/list/create and encrypted vault storage).
 */
public class HarnessSecurityContractTest {

    private Path tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-p1a-cli-sec-");
    }

    @After
    public void tearDown() throws Exception {
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (Exception ignored) {
                        }
                    });
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void signConsentRejectsUncoveredFindingsWithoutFabricatingAcceptedRisk() {
        Path workspace = tempDir.resolve("ws-consent");
        HarnessControlPlaneService service = new HarnessControlPlaneService(
                workspace, () -> "sess-sec", () -> "run-sec", null);
        try {
            Map<String, Object> created = service.createTask(CliJson.parseObject(
                    "{\"title\":\"Verify no silent ACCEPTED_RISK\",\"goal\":\"Reject uncovered findings\"}"));
            String taskId = String.valueOf(((Map<String, Object>) created.get("task")).get("taskId"));
            service.startTask(CliJson.parseObject("{\"taskId\":\"" + taskId + "\",\"targetNodeId\":\"local\"}"));
            Map<String, Object> submitted = service.submitTask(CliJson.parseObject(
                    "{\"taskId\":\"" + taskId + "\",\"completionClaim\":\"ready\"}"));
            Map<String, Object> sub = (Map<String, Object>) submitted.get("submission");
            String submissionId = String.valueOf(sub.get("submissionId"));
            String digest = String.valueOf(sub.get("submissionDigest"));

            service.submitExecutionReview(CliJson.parseObject(
                    "{\"submissionId\":\"" + submissionId + "\",\"verdict\":\"APPROVED\","
                            + "\"findings\":[{\"findingId\":\"f-sec-1\",\"severity\":\"BLOCKER\",\"summary\":\"Check input\"}]}"));

            // Calling signConsent with approved=true and NO dispositions MUST fail closed!
            try {
                service.signConsent(CliJson.parseObject(
                        "{\"submissionId\":\"" + submissionId + "\",\"submissionDigest\":\"" + digest
                                + "\",\"approved\":true,\"actor\":\"human:owner\"}"));
                Assert.fail("signConsent must NOT fabricate ACCEPTED_RISK when dispositions are omitted");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(GovernanceReviewService.ERROR_CONSENT_FINDINGS_UNCOVERED, expected.getErrorCode());
            }

            // Invalid disposition status MUST fail closed (never silently coerce to RESOLVED)
            try {
                service.signConsent(CliJson.parseObject(
                        "{\"submissionId\":\"" + submissionId + "\",\"submissionDigest\":\"" + digest
                                + "\",\"approved\":true,\"actor\":\"human:owner\","
                                + "\"dispositions\":[{\"findingId\":\"f-sec-1\",\"status\":\"NOT_A_REAL_STATUS\"}]}"));
                Assert.fail("invalid disposition status must fail closed");
            } catch (IllegalArgumentException expected) {
                Assert.assertNotNull(expected.getMessage());
            }

            // Explicit disposition succeeds
            Map<String, Object> signed = service.signConsent(CliJson.parseObject(
                    "{\"submissionId\":\"" + submissionId + "\",\"submissionDigest\":\"" + digest
                            + "\",\"approved\":true,\"actor\":\"human:owner\","
                            + "\"dispositions\":[{\"findingId\":\"f-sec-1\",\"status\":\"RESOLVED\",\"rationale\":\"fixed\"}]}"));
            Assert.assertNotNull(signed.get("consent"));
        } finally {
            service.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void runtimeSecretsNeverLeakOnProbeOrDiskAndLegacyPlaintextMigratesToVault() throws Exception {
        Path workspace = tempDir.resolve("ws-rt");
        Path configDir = tempDir.resolve("cfg-ai4j");
        Files.createDirectories(workspace);
        Files.createDirectories(configDir);

        String secretApiKey = "sk-super-secret-p1a-98765";
        String secretToken = "tok-bearer-p1a-54321";

        HarnessControlPlaneService cp = new HarnessControlPlaneService(
                workspace, () -> "sess-rt1", () -> "run-rt1", null);
        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                workspace, cp, null, () -> "gpt-test", null, null, configDir);
        try {
            Map<String, Object> createdRes = orch.createRuntimeInstance(CliJson.parseObject(
                    "{\"id\":\"rt-sec-1\",\"name\":\"Secret SDK\",\"runtimeType\":\"ai4j-sdk\","
                            + "\"providerId\":\"openai\",\"baseUrl\":\"https://api.example.test/v1\","
                            + "\"apiKey\":\"" + secretApiKey + "\",\"token\":\"" + secretToken + "\"}"));
            String createdJson = HarnessJson.toJson(createdRes);
            Assert.assertFalse("create response must not leak apiKey", createdJson.contains(secretApiKey));
            Assert.assertFalse("create response must not leak token", createdJson.contains(secretToken));
            Assert.assertEquals(Boolean.TRUE, ((Map<String, Object>) createdRes.get("runtime")).get("apiKeyConfigured"));

            Map<String, Object> probedRes = orch.probeRuntimeInstance(CliJson.parseObject("{\"id\":\"rt-sec-1\"}"));
            String probedJson = HarnessJson.toJson(probedRes);
            Assert.assertFalse("probe response must not leak apiKey", probedJson.contains(secretApiKey));
            Assert.assertFalse("probe response must not leak token", probedJson.contains(secretToken));
            Assert.assertEquals(Boolean.TRUE, ((Map<String, Object>) probedRes.get("runtime")).get("apiKeyConfigured"));

            String listJson = HarnessJson.toJson(orch.listRuntimeInstances());
            Assert.assertFalse("list response must not leak apiKey", listJson.contains(secretApiKey));
            Assert.assertFalse("list response must not leak token", listJson.contains(secretToken));

            // Disk metadata file MUST contain ZERO plaintext secrets and hold opaque credential:v1 refs!
            Path diskFile = configDir.resolve("runtime-instances.json");
            String diskJson = new String(Files.readAllBytes(diskFile), StandardCharsets.UTF_8);
            Assert.assertFalse("disk json must not contain plaintext apiKey", diskJson.contains(secretApiKey));
            Assert.assertFalse("disk json must not contain plaintext token", diskJson.contains(secretToken));
            Assert.assertTrue("disk json must store opaque credential ref",
                    diskJson.contains(RuntimeSecretVault.REF_PREFIX));

            // Vault decrypts cleanly internally
            RuntimeSecretVault vault = new RuntimeSecretVault(configDir);
            Assert.assertEquals(secretApiKey, vault.getSecret(RuntimeSecretVault.referenceFor("rt-sec-1", "apiKey")));
            Assert.assertEquals(secretToken, vault.getSecret(RuntimeSecretVault.referenceFor("rt-sec-1", "token")));
        } finally {
            orch.shutdown();
            cp.close();
        }

        // Legacy plaintext migration check: write plaintext runtime-instances.json and boot new orchestrator
        Path legacyCfg = tempDir.resolve("cfg-legacy");
        Files.createDirectories(legacyCfg);
        Path legacyFile = legacyCfg.resolve("runtime-instances.json");
        Files.write(legacyFile,
                ("[{\"id\":\"rt-old\",\"name\":\"Legacy\",\"runtimeType\":\"ai4j-sdk\",\"apiKey\":\""
                        + secretApiKey + "\"}]").getBytes(StandardCharsets.UTF_8));
        HarnessControlPlaneService cp2 = new HarnessControlPlaneService(
                workspace, () -> "sess-rt2", () -> "run-rt2", null);
        HarnessRuntimeOrchestrator orch2 = new HarnessRuntimeOrchestrator(
                workspace, cp2, null, () -> "gpt-test", null, null, legacyCfg);
        try {
            String rewritten = new String(Files.readAllBytes(legacyFile), StandardCharsets.UTF_8);
            Assert.assertFalse("legacy plaintext must be scrubbed on load", rewritten.contains(secretApiKey));
            RuntimeSecretVault vault2 = new RuntimeSecretVault(legacyCfg);
            Assert.assertEquals(secretApiKey, vault2.getSecret(RuntimeSecretVault.referenceFor("rt-old", "apiKey")));
        } finally {
            orch2.shutdown();
            cp2.close();
        }
    }
}

package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.GovernanceReviewService;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.TimeUnit;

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

    @Test
    @SuppressWarnings("unchecked")
    public void runtimeSecretVaultFailsClosedWithoutWipingSecretsOrOverwritingCorruptedKey() throws Exception {
        Path vaultDir = tempDir.resolve("cfg-vault-failclosed");
        Files.createDirectories(vaultDir);
        RuntimeSecretVault vault = new RuntimeSecretVault(vaultDir);

        String keepRef = vault.putSecret("rt-keep", "apiKey", "sk-keep-original-12345");
        Assert.assertNotNull(keepRef);
        Path vaultFile = vaultDir.resolve("runtime-secrets.vault");
        Path keyFile = vaultDir.resolve(".runtime-vault.key");
        byte[] originalVaultBytes = Files.readAllBytes(vaultFile);
        byte[] originalKeyBytes = Files.readAllBytes(keyFile);

        // 1) Corrupted vault file: mutating putSecret / removeRuntimeSecrets MUST fail closed without wiping vaultFile.
        byte[] corruptedVault = "v1:CORRUPTED_CIPHERTEXT".getBytes(StandardCharsets.UTF_8);
        Files.write(vaultFile, corruptedVault);
        try {
            vault.putSecret("rt-other", "apiKey", "sk-other-99999");
            Assert.fail("putSecret must fail closed when existing vault cannot be decrypted");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("runtime secret vault"));
        }
        try {
            vault.removeRuntimeSecrets("rt-other");
            Assert.fail("removeRuntimeSecrets must fail closed when existing vault cannot be decrypted");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("runtime secret vault"));
        }
        Assert.assertArrayEquals("corrupted vault file must not be overwritten with empty map",
                corruptedVault, Files.readAllBytes(vaultFile));

        // 2) Restore valid vault, corrupt key length: keyFile MUST NOT be overwritten with a new random key!
        Files.write(vaultFile, originalVaultBytes);
        byte[] badKey = "AAAA".getBytes(StandardCharsets.UTF_8);
        Files.write(keyFile, badKey);
        try {
            vault.putSecret("rt-third", "apiKey", "sk-third-11111");
            Assert.fail("putSecret must refuse to overwrite corrupted .runtime-vault.key");
        } catch (IllegalStateException expected) {
            Assert.assertNotNull(expected.getMessage());
        }
        Assert.assertArrayEquals("corrupted .runtime-vault.key must not be overwritten",
                badKey, Files.readAllBytes(keyFile));

        // 3) Restoring original key recovers the untouched original secret!
        Files.write(keyFile, originalKeyBytes);
        Assert.assertEquals("sk-keep-original-12345", vault.getSecret(keepRef));

        // 4) Failed vault persistence during legacy migration MUST NOT strip plaintext from runtime-instances.json
        //    (while still redacting client-facing listRuntimeInstances).
        Path failMigrateDir = tempDir.resolve("cfg-legacy-fail");
        Files.createDirectories(failMigrateDir);
        Files.write(failMigrateDir.resolve(".runtime-vault.key"), badKey);
        String legacySecret = "sk-legacy-do-not-lose-77777";
        Path instancesFile = failMigrateDir.resolve("runtime-instances.json");
        String legacyPayload = "[{\"id\":\"rt-legacy\",\"name\":\"Legacy\",\"runtimeType\":\"ai4j-sdk\","
                + "\"apiKey\":\"" + legacySecret + "\"}]";
        Files.write(instancesFile, legacyPayload.getBytes(StandardCharsets.UTF_8));

        Path ws = tempDir.resolve("ws-fail-mig");
        Files.createDirectories(ws);
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-fm", () -> "r-fm", null);
        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                ws, cp, null, () -> "gpt-test", null, null, failMigrateDir);
        try {
            String diskAfterLoad = new String(Files.readAllBytes(instancesFile), StandardCharsets.UTF_8);
            Assert.assertTrue("failed vault migration must preserve legacy plaintext on disk instead of losing it",
                    diskAfterLoad.contains(legacySecret));
            String listJson = HarnessJson.toJson(orch.listRuntimeInstances());
            Assert.assertFalse("client-facing list must still sanitize plaintext secret",
                    listJson.contains(legacySecret));
        } finally {
            orch.shutdown();
            cp.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void submitTaskForwardsCallerLeaseWithoutFabricatingAndResolvesExplicitCommitTree() throws Exception {
        Path gitWs = tempDir.resolve("ws-git-f2");
        Files.createDirectories(gitWs);
        runGit(gitWs, "init");
        runGit(gitWs, "config", "user.email", "test@ai4j.local");
        runGit(gitWs, "config", "user.name", "AI4J Test");
        Files.write(gitWs.resolve("a.txt"), "v1\n".getBytes(StandardCharsets.UTF_8));
        runGit(gitWs, "add", "a.txt");
        runGit(gitWs, "commit", "-m", "commit 1");
        String sha1 = WorkspaceGitRefHelper.captureGitRef(gitWs, "HEAD");
        String tree1 = WorkspaceGitRefHelper.captureGitRef(gitWs, "HEAD^{tree}");

        Files.write(gitWs.resolve("b.txt"), "v2\n".getBytes(StandardCharsets.UTF_8));
        runGit(gitWs, "add", "b.txt");
        runGit(gitWs, "commit", "-m", "commit 2");
        String sha2 = WorkspaceGitRefHelper.captureGitRef(gitWs, "HEAD");
        String tree2 = WorkspaceGitRefHelper.captureGitRef(gitWs, "HEAD^{tree}");
        Assert.assertNotNull(sha1);
        Assert.assertNotNull(tree1);
        Assert.assertNotEquals(sha1, sha2);
        Assert.assertNotEquals(tree1, tree2);

        HarnessControlPlaneService service = new HarnessControlPlaneService(
                gitWs, () -> "sess-f2", () -> "run-f2", null);
        try {
            // 1) Explicit commitSha without treeHash resolves <commitSha>^{tree}, NOT HEAD^{tree}.
            Map<String, Object> t1Res = service.createTask(CliJson.parseObject(
                    "{\"title\":\"Verify explicit commit tree\",\"goal\":\"Resolve commitSha^{tree}\"}"));
            String taskId1 = String.valueOf(((Map<String, Object>) t1Res.get("task")).get("taskId"));
            Map<String, Object> subRes = service.submitTask(CliJson.parseObject(
                    "{\"taskId\":\"" + taskId1 + "\",\"completionClaim\":\"pinned to commit 1\","
                            + "\"commitSha\":\"" + sha1 + "\"}"));
            Map<String, Object> sub = (Map<String, Object>) subRes.get("submission");
            Assert.assertEquals(sha1, sub.get("commitSha"));
            Assert.assertEquals("treeHash must match explicit commitSha^{tree} rather than HEAD^{tree}",
                    tree1, sub.get("treeHash"));

            // 2) Stale leaseId/fencingToken AND unfenced zombie worker MUST fail with EPOCH_FENCED!
            Map<String, Object> t2Res = service.createTask(CliJson.parseObject(
                    "{\"title\":\"Verify lease fencing\",\"goal\":\"Reject stale and zombie workers\"}"));
            String taskId2 = String.valueOf(((Map<String, Object>) t2Res.get("task")).get("taskId"));
            ExecutionRecord exec = service.getGateway().createExecution(
                    io.github.lnyocly.ai4j.harness.HarnessExecutionSpec.builder().taskId(taskId2).build());
            ExecutionRecord claimed1 = service.getGateway().claimExecution(exec.getExecutionId(), "w-zombie", 50L);
            String staleLeaseId = claimed1.getLeaseId();
            long staleFencing = claimed1.getFencingToken();
            service.getGateway().reclaimExpiredLeases(
                    System.currentTimeMillis() + 5_000L, true, 10,
                    io.github.lnyocly.ai4j.harness.HarnessActor.system("reclaimer"));
            ExecutionRecord claimed2 = service.getGateway().claimExecution(exec.getExecutionId(), "w-live", 60_000L);
            Assert.assertNotEquals(staleLeaseId, claimed2.getLeaseId());

            // 2a) Explicit stale leaseId/fencingToken rejected
            try {
                service.submitTask(CliJson.parseObject(
                        "{\"taskId\":\"" + taskId2 + "\",\"executionId\":\"" + exec.getExecutionId()
                                + "\",\"completionClaim\":\"stale submit\","
                                + "\"leaseId\":\"" + staleLeaseId + "\",\"fencingToken\":" + staleFencing + "}"));
                Assert.fail("stale leaseId/fencingToken must be rejected with EPOCH_FENCED");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, expected.getErrorCode());
            }

            // 2b) Zombie worker omitting leaseId/fencingToken MUST NOT get live worker's lease stamped onto it!
            try (DaemonAuthContext.Scope ignored = DaemonAuthContext.enter(DaemonAuthContext.worker("w-zombie"))) {
                service.submitTask(CliJson.parseObject(
                        "{\"taskId\":\"" + taskId2 + "\",\"executionId\":\"" + exec.getExecutionId()
                                + "\",\"completionClaim\":\"zombie submit\"}"));
                Assert.fail("zombie worker omitting leaseId must be rejected with EPOCH_FENCED");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, expected.getErrorCode());
            }

            // 2c) Live holder succeeds with its own lease
            try (DaemonAuthContext.Scope ignored = DaemonAuthContext.enter(DaemonAuthContext.worker("w-live"))) {
                Map<String, Object> okSub = service.submitTask(CliJson.parseObject(
                        "{\"taskId\":\"" + taskId2 + "\",\"executionId\":\"" + exec.getExecutionId()
                                + "\",\"completionClaim\":\"live submit\","
                                + "\"leaseId\":\"" + claimed2.getLeaseId() + "\",\"fencingToken\":"
                                + claimed2.getFencingToken() + "}"));
                Assert.assertNotNull(okSub.get("submission"));
            }
        } finally {
            service.close();
        }
    }

    private static void runGit(Path dir, String... args) throws Exception {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        Assert.assertTrue("git command timed out", p.waitFor(10L, TimeUnit.SECONDS));
        Assert.assertEquals("git command failed", 0, p.exitValue());
    }
}

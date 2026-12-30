package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Verifies zero-boilerplate ACP onboarding: local OAuth reuse stays {@code shared} (host
 * {@code HOME} preserved), relay configuration isolates and reaches the CLI with a preset-specific
 * environment, and repeated registration is idempotent without duplicating instances or replacing
 * stored secrets.
 */
public class AcpOnboardingIdempotencyTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void repeatedChatCreateReturnsExistingInstanceInsteadOfDuplicates() throws Exception {
        Path ws = tempFolder.newFolder("ws-chat-dup").toPath();
        Path cfg = tempFolder.newFolder("cfg-chat-dup").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-dup", () -> "agent", null);
        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(ws, cp, () -> null, () -> "m", null, null, cfg);
        try {
            ObjectNode params = MAPPER.createObjectNode();
            params.put("operation", "create");
            params.put("name", "kimi-acp");
            params.put("runtimeType", "acp");
            params.put("command", "kimi-acp-absent-cli");
            params.putArray("args").add("acp");

            List<String> ids = new ArrayList<String>();
            for (int i = 0; i < 4; i++) {
                Map<String, Object> res = HarnessRuntimePoolRoutes.handleRuntimeManageTool(params.deepCopy(), orch);
                Assert.assertEquals("attempt " + i, Boolean.valueOf(i > 0), res.get("existed"));
                @SuppressWarnings("unchecked")
                Map<String, Object> runtime = (Map<String, Object>) res.get("runtime");
                ids.add(String.valueOf(runtime.get("id")));
            }
            Assert.assertEquals(1, new java.util.HashSet<String>(ids).size());
            Assert.assertEquals(1, countAcpInstances(orch));

            // The chat tool keeps refusing plaintext credentials, so a retry can never swap keys.
            ObjectNode withKey = params.deepCopy();
            withKey.put("apiKey", "sk-chat-must-be-rejected");
            try {
                HarnessRuntimePoolRoutes.handleRuntimeManageTool(withKey, orch);
                Assert.fail("chat create must reject a plaintext apiKey");
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().contains("plaintext"));
            }
            Assert.assertEquals(1, countAcpInstances(orch));
        } finally {
            orch.shutdown();
            cp.close();
        }
    }

    @Test
    public void presetDefaultsFillLaunchCommandAndArgumentsWhenOmitted() throws Exception {
        Path cfg = tempFolder.newFolder("cfg-preset-fill").toPath();
        RuntimeSecretVault vault = new RuntimeSecretVault(cfg);
        List<Map<String, Object>> stored = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> presets = Arrays.asList(
                preset("kimi-acp", "kimi", "kimi", Arrays.asList("acp")),
                preset("opencode-acp", "opencode", "opencode", Arrays.asList("acp")),
                preset("codex-acp", "codex", "codex-acp", Collections.<String>emptyList()));

        // Neither command nor args: the detected preset supplies both, and local login is reused.
        ObjectNode byName = MAPPER.createObjectNode();
        byName.put("name", "kimi-acp");
        byName.put("runtimeType", "acp");
        List<Map<String, Object>> probes = new ArrayList<Map<String, Object>>();
        RuntimeInstanceRegistration.Result first = RuntimeInstanceRegistration.findOrBuild(byName, stored, vault, presets, entry -> {
            Assert.assertTrue("probe must precede publication", stored.isEmpty());
            probes.add(entry);
        });
        Assert.assertFalse(first.existed);
        Assert.assertEquals("kimi", first.entry.get("command"));
        Assert.assertEquals(Arrays.asList("acp"), first.entry.get("args"));
        Assert.assertEquals(AcpProcessIsolationSupport.MODE_SHARED, first.entry.get("isolationMode"));

        // A retry of the same registration resolves to the record already stored.
        RuntimeInstanceRegistration.Result retry = RuntimeInstanceRegistration.findOrBuild(byName.deepCopy(), stored, vault, presets, probes::add);
        Assert.assertTrue(retry.existed);
        Assert.assertSame(first.entry, retry.entry);
        Assert.assertEquals(Collections.singletonList(first.entry), probes);
        Assert.assertEquals(1, stored.size());

        // Command given, args omitted: the preset arguments are filled.
        ObjectNode commandOnly = MAPPER.createObjectNode();
        commandOnly.put("name", "OpenCode");
        commandOnly.put("runtimeType", "acp");
        commandOnly.put("command", "opencode");
        RuntimeInstanceRegistration.Result filled = RuntimeInstanceRegistration.findOrBuild(commandOnly, stored, vault, presets, probes::add);
        Assert.assertEquals(Arrays.asList("acp"), filled.entry.get("args"));

        // Explicit arguments are never overridden, and an unknown kind is left untouched.
        ObjectNode explicitArgs = MAPPER.createObjectNode();
        explicitArgs.put("name", "Kimi no-subcommand");
        explicitArgs.put("runtimeType", "acp");
        explicitArgs.put("command", "kimi");
        explicitArgs.putArray("args");
        Assert.assertEquals(Collections.emptyList(),
                RuntimeInstanceRegistration.findOrBuild(explicitArgs, stored, vault, presets, probes::add).entry.get("args"));

        ObjectNode unknown = MAPPER.createObjectNode();
        unknown.put("name", "my-private-agent");
        unknown.put("runtimeType", "acp");
        Assert.assertNull(RuntimeInstanceRegistration.findOrBuild(unknown, stored, vault, presets, probes::add).entry.get("command"));

        // Non-ACP registrations are never preset-filled.
        ObjectNode sdk = MAPPER.createObjectNode();
        sdk.put("name", "kimi-sdk");
        sdk.put("runtimeType", "ai4j-sdk");
        Assert.assertNull(RuntimeInstanceRegistration.findOrBuild(sdk, stored, vault, presets, probes::add).entry.get("command"));
    }

    @Test
    public void hostLoginReuseKeepsHomeWhileRelayConfigurationIsolates() throws Exception {
        Path ws = tempFolder.newFolder("ws-modes").toPath();
        Path cfg = tempFolder.newFolder("cfg-modes").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-modes", () -> "agent", null);
        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(ws, cp, () -> null, () -> "m", null, null, cfg);
        try {
            ObjectNode local = MAPPER.createObjectNode();
            local.put("name", "Local Kimi");
            local.put("runtimeType", "acp");
            local.put("command", "kimi-acp-absent-cli");
            local.putArray("args").add("acp");
            @SuppressWarnings("unchecked")
            Map<String, Object> localView = (Map<String, Object>) orch.createRuntimeInstance(local).get("runtime");
            Assert.assertEquals("shared", localView.get("isolationMode"));

            AcpProcessIsolationSupport.AcpIsolationPlan localPlan =
                    AcpProcessIsolationSupport.buildPlan(orch.resolveHydratedRuntimeById(String.valueOf(localView.get("id"))), cfg);
            Assert.assertEquals(AcpProcessIsolationSupport.MODE_SHARED, localPlan.getIsolationMode());
            Assert.assertNull(localPlan.getProfileRoot());
            Assert.assertFalse(localPlan.getInjectedEnv().containsKey("HOME"));
            Assert.assertFalse(localPlan.getInjectedEnv().containsKey("USERPROFILE"));
            Assert.assertFalse(localPlan.getInjectedEnv().containsKey("CLAUDE_CONFIG_DIR"));

            ObjectNode relay = MAPPER.createObjectNode();
            relay.put("name", "Relay Kimi");
            relay.put("runtimeType", "acp");
            relay.put("command", "kimi-acp-absent-cli");
            relay.putArray("args").add("acp");
            relay.put("baseUrl", "https://relay.example.test/v1");
            relay.put("apiKey", "sk-relay-mode-secret");
            @SuppressWarnings("unchecked")
            Map<String, Object> relayView = (Map<String, Object>) orch.createRuntimeInstance(relay).get("runtime");
            Assert.assertEquals("isolated", relayView.get("isolationMode"));

            AcpProcessIsolationSupport.AcpIsolationPlan relayPlan =
                    AcpProcessIsolationSupport.buildPlan(orch.resolveHydratedRuntimeById(String.valueOf(relayView.get("id"))), cfg);
            Assert.assertEquals(AcpProcessIsolationSupport.MODE_ISOLATED, relayPlan.getIsolationMode());
            Assert.assertNotNull(relayPlan.getProfileRoot());
            Assert.assertTrue(relayPlan.getProfileRoot().startsWith(cfg.resolve("acp-profiles")));
            Assert.assertEquals(relayPlan.getProfileRoot().resolve("home").toString(), relayPlan.getInjectedEnv().get("HOME"));
            Assert.assertEquals("sk-relay-mode-secret", relayPlan.getInjectedEnv().get("KIMI_API_KEY"));
            Assert.assertEquals("https://relay.example.test/v1", relayPlan.getInjectedEnv().get("KIMI_BASE_URL"));

            // A custom endpoint without a key must not inherit host credentials.
            ObjectNode keylessRelay = MAPPER.createObjectNode();
            keylessRelay.put("name", "Keyless Relay");
            keylessRelay.put("runtimeType", "acp");
            keylessRelay.put("command", "kimi-acp-absent-cli");
            keylessRelay.put("baseUrl", "https://relay.example.test/v1");
            @SuppressWarnings("unchecked")
            Map<String, Object> keylessView = (Map<String, Object>) orch.createRuntimeInstance(keylessRelay).get("runtime");
            Assert.assertEquals("isolated", keylessView.get("isolationMode"));

            // An explicit mode always wins over the default.
            ObjectNode explicitIsolated = MAPPER.createObjectNode();
            explicitIsolated.put("name", "Second OAuth Profile");
            explicitIsolated.put("runtimeType", "acp");
            explicitIsolated.put("command", "kimi-acp-absent-cli");
            explicitIsolated.put("isolationMode", "isolated");
            @SuppressWarnings("unchecked")
            Map<String, Object> explicitIsolatedView = (Map<String, Object>) orch.createRuntimeInstance(explicitIsolated).get("runtime");
            Assert.assertEquals("isolated", explicitIsolatedView.get("isolationMode"));

            ObjectNode explicitShared = MAPPER.createObjectNode();
            explicitShared.put("name", "Shared With Key");
            explicitShared.put("runtimeType", "acp");
            explicitShared.put("command", "kimi-acp-absent-cli");
            explicitShared.put("isolationMode", "shared");
            explicitShared.put("apiKey", "sk-explicit-shared");
            @SuppressWarnings("unchecked")
            Map<String, Object> explicitSharedView = (Map<String, Object>) orch.createRuntimeInstance(explicitShared).get("runtime");
            Assert.assertEquals("shared", explicitSharedView.get("isolationMode"));
        } finally {
            orch.shutdown();
            cp.close();
        }
    }

    @Test
    public void relayCredentialsMapToPresetEnvironmentAndStayOutOfResponsesAndDisk() throws Exception {
        Path root = tempFolder.newFolder("cfg-env-map").toPath();

        Map<String, String> kimi = AcpProcessIsolationSupport.buildPlan(
                acpRuntime("kimi-relay", "kimi", "kimi", "sk-kimi", "https://relay.example.test/v1"), root).getInjectedEnv();
        Assert.assertEquals("sk-kimi", kimi.get("KIMI_API_KEY"));
        Assert.assertEquals("https://relay.example.test/v1", kimi.get("KIMI_BASE_URL"));

        Map<String, String> dsh = AcpProcessIsolationSupport.buildPlan(
                acpRuntime("dsh-relay", "deepseek-harness", "dsh", "sk-dsh", "https://relay.example.test/v1"), root).getInjectedEnv();
        Assert.assertEquals("sk-dsh", dsh.get("DEEPSEEK_API_KEY"));
        Assert.assertEquals("https://relay.example.test/v1", dsh.get("DEEPSEEK_BASE_URL"));

        Map<String, String> opencode = AcpProcessIsolationSupport.buildPlan(
                acpRuntime("opencode-relay", "opencode", "opencode", "sk-opencode", "https://relay.example.test/v1"), root).getInjectedEnv();
        Assert.assertEquals("sk-opencode", opencode.get("OPENAI_API_KEY"));
        Assert.assertEquals("https://relay.example.test/v1", opencode.get("OPENAI_BASE_URL"));

        // The launch command outranks a brand name that merely mentions another provider.
        Map<String, Object> namedAfterBrand = acpRuntime("brand-name", null, "opencode", "sk-brand", "https://relay.example.test/v1");
        namedAfterBrand.put("name", "Kimi Relay via OpenCode");
        Map<String, String> brandEnv = AcpProcessIsolationSupport.buildPlan(namedAfterBrand, root).getInjectedEnv();
        Assert.assertEquals("sk-brand", brandEnv.get("OPENAI_API_KEY"));
        Assert.assertFalse(brandEnv.containsKey("KIMI_API_KEY"));

        Map<String, String> claude = AcpProcessIsolationSupport.buildPlan(
                acpRuntime("claude-relay", "claude", "claude-agent-acp", "sk-claude", "https://relay.example.test/v1"), root).getInjectedEnv();
        Assert.assertEquals("sk-claude", claude.get("ANTHROPIC_API_KEY"));
        Assert.assertEquals("https://relay.example.test/v1", claude.get("ANTHROPIC_BASE_URL"));

        Path ws = tempFolder.newFolder("ws-redaction").toPath();
        Path cfg = tempFolder.newFolder("cfg-redaction").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-redact", () -> "agent", null);
        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(ws, cp, () -> null, () -> "m", null, null, cfg);
        try {
            String secret = "sk-relay-never-plaintext";
            ObjectNode relay = MAPPER.createObjectNode();
            relay.put("id", "rt-relay-redaction");
            relay.put("name", "Relay Redaction");
            relay.put("runtimeType", "acp");
            relay.put("command", "kimi-acp-absent-cli");
            relay.put("baseUrl", "https://relay.example.test/v1");
            relay.put("apiKey", secret);
            ObjectNode secretEnv = relay.putObject("secretEnv");
            secretEnv.put("EXTRA_RELAY_TOKEN", "env-secret-never-plaintext");

            Map<String, Object> created = orch.createRuntimeInstance(relay);
            @SuppressWarnings("unchecked")
            Map<String, Object> view = (Map<String, Object>) created.get("runtime");
            Assert.assertEquals(Boolean.TRUE, view.get("apiKeyConfigured"));
            Assert.assertFalse(HarnessJson.toJson(created).contains(secret));
            Assert.assertFalse(HarnessJson.toJson(created).contains("env-secret-never-plaintext"));
            Assert.assertFalse(HarnessJson.toJson(orch.listRuntimeInstances()).contains(secret));
            Assert.assertFalse(HarnessJson.toJson(orch.listRuntimeInstances()).contains("env-secret-never-plaintext"));

            String disk = new String(Files.readAllBytes(cfg.resolve("runtime-instances.json")), StandardCharsets.UTF_8);
            Assert.assertFalse(disk.contains(secret));
            Assert.assertFalse(disk.contains("env-secret-never-plaintext"));
            Assert.assertTrue(disk.contains(RuntimeSecretVault.REF_PREFIX));

            // Positive control: the vault still resolves the key for internal launch use.
            RuntimeSecretVault vault = new RuntimeSecretVault(cfg);
            Assert.assertEquals(secret, vault.getSecret(RuntimeSecretVault.referenceFor("rt-relay-redaction", "apiKey")));
            Assert.assertEquals("env-secret-never-plaintext",
                    vault.getSecret(RuntimeSecretVault.referenceFor("rt-relay-redaction", "env:EXTRA_RELAY_TOKEN")));
        } finally {
            orch.shutdown();
            cp.close();
        }
    }

    @Test
    public void duplicateRelayCreateKeepsStoredSecretUntilExplicitUpdate() throws Exception {
        Path ws = tempFolder.newFolder("ws-secret-keep").toPath();
        Path cfg = tempFolder.newFolder("cfg-secret-keep").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-keep", () -> "agent", null);
        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(ws, cp, () -> null, () -> "m", null, null, cfg);
        try {
            ObjectNode first = relayParams("Relay Keep", "https://relay.example.test/v1", "sk-relay-first");
            Map<String, Object> created = orch.createRuntimeInstance(first);
            Assert.assertEquals(Boolean.FALSE, created.get("existed"));
            @SuppressWarnings("unchecked")
            String id = String.valueOf(((Map<String, Object>) created.get("runtime")).get("id"));

            ObjectNode retry = relayParams("relay keep", "https://relay.example.test/v1/", "sk-relay-second");
            Map<String, Object> retried = orch.createRuntimeInstance(retry);
            Assert.assertEquals(Boolean.TRUE, retried.get("existed"));
            @SuppressWarnings("unchecked")
            Map<String, Object> retriedView = (Map<String, Object>) retried.get("runtime");
            Assert.assertEquals(id, retriedView.get("id"));
            Assert.assertEquals(1, countAcpInstances(orch));

            RuntimeSecretVault vault = new RuntimeSecretVault(cfg);
            Assert.assertEquals("sk-relay-first", vault.getSecret(RuntimeSecretVault.referenceFor(id, "apiKey")));

            ObjectNode update = MAPPER.createObjectNode();
            update.put("id", id);
            update.put("apiKey", "sk-relay-second");
            orch.updateRuntimeInstance(update);
            Assert.assertEquals("sk-relay-second", vault.getSecret(RuntimeSecretVault.referenceFor(id, "apiKey")));

            ObjectNode local = MAPPER.createObjectNode();
            local.put("id", id);
            local.put("isolationMode", "shared");
            local.put("authMode", "subscription");
            local.put("clearRelayCredentials", true);
            orch.updateRuntimeInstance(local);
            Map<String, Object> restored = orch.resolveHydratedRuntimeById(id);
            Assert.assertNull(restored.get("baseUrl"));
            Assert.assertNull(restored.get("apiKey"));
            Assert.assertNull(vault.getSecret(RuntimeSecretVault.referenceFor(id, "apiKey")));
            Assert.assertEquals(1, countAcpInstances(orch));
        } finally {
            orch.shutdown();
            cp.close();
        }
    }

    @Test
    public void relayRetriesIgnoreHostCaseButPreserveDifferentPaths() throws Exception {
        Path ws = tempFolder.newFolder("ws-relay-paths").toPath();
        Path cfg = tempFolder.newFolder("cfg-relay-paths").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-relay", () -> "agent", null);
        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(ws, cp, () -> null, () -> "m", null, null, cfg);
        try {
            ObjectNode first = relayParams("Relay", "https://relay.example.test/Team/v1", null);
            Assert.assertEquals(Boolean.FALSE, orch.createRuntimeInstance(first).get("existed"));

            ObjectNode chat = first.deepCopy();
            chat.put("operation", "create");
            chat.put("baseUrl", "https://RELAY.example.test/Team/v1/");
            Assert.assertEquals(Boolean.TRUE, HarnessRuntimePoolRoutes.handleRuntimeManageTool(chat, orch).get("existed"));
            chat.put("baseUrl", "https://relay.example.test/team/v1");
            Assert.assertEquals(Boolean.FALSE, HarnessRuntimePoolRoutes.handleRuntimeManageTool(chat, orch).get("existed"));
            Assert.assertEquals(2, countAcpInstances(orch));
        } finally {
            orch.shutdown();
            cp.close();
        }
    }

    @Test
    public void explicitIdCreateReturnsExistingRecordUntilUpdated() throws Exception {
        Path ws = tempFolder.newFolder("ws-id").toPath();
        Path cfg = tempFolder.newFolder("cfg-id").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-id", () -> "agent", null);
        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(ws, cp, () -> null, () -> "m", null, null, cfg);
        try {
            ObjectNode create = MAPPER.createObjectNode();
            create.put("id", "rt-explicit");
            create.put("name", "Explicit SDK");
            create.put("runtimeType", "ai4j-sdk");
            create.put("model", "model-one");
            Assert.assertEquals(Boolean.FALSE, orch.createRuntimeInstance(create).get("existed"));

            ObjectNode again = MAPPER.createObjectNode();
            again.put("id", "rt-explicit");
            again.put("name", "Explicit SDK");
            again.put("runtimeType", "ai4j-sdk");
            again.put("model", "model-two");
            Map<String, Object> retried = orch.createRuntimeInstance(again);
            Assert.assertEquals(Boolean.TRUE, retried.get("existed"));
            @SuppressWarnings("unchecked")
            Map<String, Object> view = (Map<String, Object>) retried.get("runtime");
            Assert.assertEquals("model-one", view.get("model"));
            Assert.assertEquals(1, orch.runtimeInstances.size());

            ObjectNode update = MAPPER.createObjectNode();
            update.put("id", "rt-explicit");
            update.put("model", "model-two");
            @SuppressWarnings("unchecked")
            Map<String, Object> updated = (Map<String, Object>) orch.updateRuntimeInstance(update).get("runtime");
            Assert.assertEquals("model-two", updated.get("model"));
            Assert.assertEquals(1, orch.runtimeInstances.size());
        } finally {
            orch.shutdown();
            cp.close();
        }
    }

    @Test
    public void concurrentCreatesOfSameRegistrationRegisterOneInstance() throws Exception {
        Path ws = tempFolder.newFolder("ws-concurrent").toPath();
        Path cfg = tempFolder.newFolder("cfg-concurrent").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-conc", () -> "agent", null);
        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(ws, cp, () -> null, () -> "m", null, null, cfg);
        try {
            int threads = 8;
            final CountDownLatch start = new CountDownLatch(1);
            final CountDownLatch done = new CountDownLatch(threads);
            final AtomicInteger created = new AtomicInteger();
            final List<Exception> failures = new CopyOnWriteArrayList<Exception>();
            final List<Map<?, ?>> views = new CopyOnWriteArrayList<Map<?, ?>>();
            List<Thread> workers = new ArrayList<Thread>();
            for (int i = 0; i < threads; i++) {
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            start.await();
                            ObjectNode params = MAPPER.createObjectNode();
                            params.put("name", "Concurrent Kimi");
                            params.put("runtimeType", "acp");
                            params.put("command", "kimi-acp-absent-cli");
                            params.putArray("args").add("acp");
                            Map<String, Object> res = orch.createRuntimeInstance(params);
                            views.add((Map<?, ?>) res.get("runtime"));
                            if (Boolean.FALSE.equals(res.get("existed"))) {
                                created.incrementAndGet();
                            }
                        } catch (Exception ex) {
                            failures.add(ex);
                        } finally {
                            done.countDown();
                        }
                    }
                });
                workers.add(t);
                t.start();
            }
            start.countDown();
            Assert.assertTrue(done.await(30, TimeUnit.SECONDS));
            for (Thread t : workers) {
                t.join(5_000L);
            }
            if (!failures.isEmpty()) {
                throw new AssertionError("Concurrent registration failed", failures.get(0));
            }
            Assert.assertEquals(1, created.get());
            Assert.assertEquals(1, countAcpInstances(orch));
            Assert.assertEquals(threads, views.size());
            for (Map<?, ?> view : views) {
                Assert.assertEquals(views.get(0).get("id"), view.get("id"));
                Assert.assertEquals("blocked", view.get("health"));
            }
        } finally {
            orch.shutdown();
            cp.close();
        }
    }

    private static int countAcpInstances(HarnessRuntimeOrchestrator orch) {
        int count = 0;
        for (Map<String, Object> runtime : orch.listRuntimeInstances()) {
            if (HarnessRuntimeOrchestrator.RUNTIME_ACP.equals(runtime.get("runtimeType"))) {
                count++;
            }
        }
        return count;
    }

    private static Map<String, Object> preset(String id, String clientKind, String command, List<String> args) {
        Map<String, Object> preset = new LinkedHashMap<String, Object>();
        preset.put("id", id);
        preset.put("clientKind", clientKind);
        preset.put("command", command);
        preset.put("args", new ArrayList<String>(args));
        return preset;
    }

    private static Map<String, Object> acpRuntime(String id, String clientKind, String command, String apiKey, String baseUrl) {
        Map<String, Object> runtime = new LinkedHashMap<String, Object>();
        runtime.put("id", id);
        runtime.put("runtimeType", HarnessRuntimeOrchestrator.RUNTIME_ACP);
        if (clientKind != null) {
            runtime.put("clientKind", clientKind);
        }
        runtime.put("command", command);
        runtime.put("apiKey", apiKey);
        runtime.put("baseUrl", baseUrl);
        return runtime;
    }

    private static ObjectNode relayParams(String name, String baseUrl, String apiKey) {
        ObjectNode params = MAPPER.createObjectNode();
        params.put("name", name);
        params.put("runtimeType", "acp");
        params.put("command", "kimi-acp-absent-cli");
        params.putArray("args").add("acp");
        params.put("baseUrl", baseUrl);
        params.put("apiKey", apiKey);
        return params;
    }
}

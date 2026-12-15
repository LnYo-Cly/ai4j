package io.github.lnyocly.ai4j.cli.rpc;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic tests for {@link AcpClientDetector} and {@link AcpClientCatalog}:
 * existence-first gating, local version extraction, agent icon/kind inference,
 * Windows shim prioritization, and caching/refresh semantics.
 */
public class AcpClientDetectorTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void checksExistenceFirstAndSkipsVersionProbeForMissingClis() {
        final Map<String, Path> installed = new HashMap<String, Path>();
        installed.put("codex", Paths.get("/fake/bin/codex"));
        installed.put("opencode", Paths.get("/fake/bin/opencode"));
        installed.put("agy", Paths.get("/fake/bin/agy"));

        final List<String> probedBinaries = Collections.synchronizedList(new ArrayList<String>());
        AcpClientDetector detector = new AcpClientDetector(
                AcpClientCatalog.defaultSpecs(),
                new AcpClientDetector.ExecutableResolver() {
                    @Override
                    public Path resolve(String command) {
                        return installed.get(command);
                    }
                },
                new AcpClientDetector.VersionProber() {
                    @Override
                    public String probeRawVersion(Path executable, List<String> args) {
                        String name = executable.getFileName().toString();
                        probedBinaries.add(name);
                        if ("codex".equals(name)) return "codex-cli 0.164.0";
                        if ("opencode".equals(name)) return "1.19.0";
                        if ("agy".equals(name)) return "1.5.19";
                        return null;
                    }
                }
        );

        try {
            List<Map<String, Object>> presets = detector.listAcpPresets(true);
            Map<String, Map<String, Object>> byId = indexById(presets);

            // Core presets always appear; uninstalled optional presets (e.g. kimi, goose) are omitted
            assertTrue(byId.containsKey("ai4j-acp"));
            assertTrue(byId.containsKey("codex-acp"));
            assertTrue(byId.containsKey("claude-acp"));
            assertTrue(byId.containsKey("opencode-acp"));
            assertTrue(byId.containsKey("gemini-acp"));
            assertTrue(byId.containsKey("dsh-acp"));
            assertTrue("Installed optional CLI agy should be surfaced", byId.containsKey("agy-acp"));
            assertFalse("Missing optional CLI kimi should stay hidden", byId.containsKey("kimi-acp"));

            // Codex has local `codex` CLI without `codex-acp` bridge -> cli-only with real version + codex icon
            Map<String, Object> codex = byId.get("codex-acp");
            assertEquals(Boolean.TRUE, codex.get("installed"));
            assertEquals(Boolean.TRUE, codex.get("cliInstalled"));
            assertEquals(Boolean.FALSE, codex.get("acpAvailable"));
            assertEquals("cli-only", codex.get("detectionStatus"));
            assertEquals("codex", codex.get("detectedCommand"));
            assertEquals("codex", codex.get("icon"));
            assertEquals("0.164.0", codex.get("version"));
            assertEquals("codex-cli 0.164.0", codex.get("rawVersion"));

            // OpenCode has native `opencode acp` -> ready with version + opencode icon
            Map<String, Object> opencode = byId.get("opencode-acp");
            assertEquals(Boolean.TRUE, opencode.get("installed"));
            assertEquals(Boolean.TRUE, opencode.get("acpAvailable"));
            assertEquals("ready", opencode.get("detectionStatus"));
            assertEquals("opencode", opencode.get("icon"));
            assertEquals("1.19.0", opencode.get("version"));

            // Claude is missing -> never probed for version!
            Map<String, Object> claude = byId.get("claude-acp");
            assertEquals(Boolean.FALSE, claude.get("installed"));
            assertEquals("missing", claude.get("detectionStatus"));
            assertNull(claude.get("version"));
            assertEquals("claude", claude.get("icon"));

            // Confirm version prober was ONLY called for actually existing binaries
            assertTrue(probedBinaries.contains("codex"));
            assertTrue(probedBinaries.contains("opencode"));
            assertTrue(probedBinaries.contains("agy"));
            assertFalse(probedBinaries.contains("claude"));
            assertFalse(probedBinaries.contains("claude-agent-acp"));
            assertFalse(probedBinaries.contains("claude-code-acp"));
            assertFalse(probedBinaries.contains("gemini"));
            assertFalse(probedBinaries.contains("dsh"));

            // Detected installations list includes installed external CLIs with icon & version
            List<Map<String, Object>> installs = detector.listDetectedInstallations(false);
            assertEquals(3, installs.size());
        } finally {
            detector.shutdown();
        }
    }

    @Test
    public void extractsVersionsAcrossRealCliFormatsAndIgnoresNonVersionOutput() {
        assertEquals("0.164.0", AcpClientCatalog.extractVersion("codex-cli 0.164.0"));
        assertEquals("2.1.296", AcpClientCatalog.extractVersion("2.1.296 (Claude Code)"));
        assertEquals("1.19.0", AcpClientCatalog.extractVersion("1.19.0\n"));
        assertEquals("0.2.2-rc.3", AcpClientCatalog.extractVersion("0.2.2-rc.3"));
        assertEquals("0.68.0", AcpClientCatalog.extractVersion("\u001B[32mv0.68.0\u001B[0m"));
        assertEquals("3000.11.3", AcpClientCatalog.extractVersion("devin 3000.11.3 (9c803229faa4)"));
        assertNull(AcpClientCatalog.extractVersion("--version"));
        assertNull(AcpClientCatalog.extractVersion("usage: echo [string ...]"));
    }

    @Test
    public void infersAgentKindsAndIconsForRuntimesAndMergesInstallations() {
        assertEquals("codex", AcpClientCatalog.inferClientKind("codex-acp", "acp", null, null, "Codex"));
        assertEquals("codex", AcpClientCatalog.iconKeyForKind("codex"));
        assertEquals("claude", AcpClientCatalog.inferClientKind("claude-agent-acp", "acp", null, null, null));
        assertEquals("claude", AcpClientCatalog.inferClientKind("claude-code-acp", "acp", null, null, null));
        assertEquals("deepseek-harness", AcpClientCatalog.inferClientKind("dsh", "acp", null, null, null));
        assertEquals("deepseek", AcpClientCatalog.iconKeyForKind("deepseek-harness"));
        assertEquals("agy", AcpClientCatalog.inferClientKind(null, "ha:agy", "google", "ha:agy-neon", "AGY Neon"));
        assertEquals("ai4j", AcpClientCatalog.inferClientKind(null, "ai4j-sdk", null, "sdk-default", "AI4J SDK"));

        Map<String, Object> localCodex = new LinkedHashMap<String, Object>();
        localCodex.put("kindId", "codex");
        localCodex.put("version", "0.164.0");
        localCodex.put("icon", "codex");
        localCodex.put("executablePath", "/usr/local/bin/codex");

        Map<String, Object> haCodex = new LinkedHashMap<String, Object>();
        haCodex.put("kindId", "codex");
        haCodex.put("version", "codex-cli 0.164.0");
        haCodex.put("defaultModel", "gpt-6-astra");

        Map<String, Object> haDevin = new LinkedHashMap<String, Object>();
        haDevin.put("kindId", "devin");
        haDevin.put("version", "devin 3000.11.3 (9c803229faa4)");

        List<Map<String, Object>> merged = AcpClientCatalog.mergeDetectedInstallations(
                Collections.singletonList(localCodex),
                java.util.Arrays.asList(haCodex, haDevin)
        );
        assertEquals(2, merged.size());
        assertEquals("codex", merged.get(0).get("kindId"));
        assertEquals("gpt-6-astra", merged.get(0).get("defaultModel"));
        assertEquals("/usr/local/bin/codex", merged.get(0).get("executablePath"));
        assertEquals("devin", merged.get(1).get("kindId"));
        assertEquals("3000.11.3", merged.get(1).get("version"));
        assertEquals("devin", merged.get(1).get("icon"));
    }

    @Test
    public void cachesDetectionUntilForceRefreshAndProbesCommandExistenceFirst() throws Exception {
        final AtomicInteger probeCalls = new AtomicInteger(0);
        final java.util.concurrent.CountDownLatch bgDone = new java.util.concurrent.CountDownLatch(1);
        AcpClientDetector detector = new AcpClientDetector(
                Collections.singletonList(new AcpClientCatalog.PresetSpec(
                        "codex-acp", "Codex CLI", "codex", "codex",
                        "codex-acp", Collections.<String>emptyList(),
                        "codex", Collections.singletonList("--version"),
                        false, true, "Codex"
                )),
                new AcpClientDetector.ExecutableResolver() {
                    @Override
                    public Path resolve(String command) {
                        return "codex".equals(command) ? Paths.get("/bin/codex") : null;
                    }
                },
                new AcpClientDetector.VersionProber() {
                    @Override
                    public String probeRawVersion(Path executable, List<String> args) {
                        probeCalls.incrementAndGet();
                        return "codex-cli 0.164.0";
                    }
                },
                new Runnable() {
                    @Override
                    public void run() {
                        bgDone.countDown();
                    }
                }
        );

        try {
            // Cold non-blocking call immediately returns Phase 1 existence & triggers async Phase 2
            List<Map<String, Object>> fast = detector.listAcpPresets(false);
            assertEquals(1, fast.size());
            assertEquals(Boolean.TRUE, fast.get(0).get("installed"));
            assertEquals("codex", fast.get(0).get("icon"));
            assertTrue("Async version probe should notify callback", bgDone.await(3, java.util.concurrent.TimeUnit.SECONDS));

            // Subsequent passive reads use warm cache with populated version without re-probing
            List<Map<String, Object>> warm = detector.listAcpPresets(false);
            assertEquals("0.164.0", warm.get(0).get("version"));
            int afterWarm = probeCalls.get();
            detector.listAcpPresets(false);
            assertEquals("Cached detection should not re-run version probe", afterWarm, probeCalls.get());

            detector.listAcpPresets(true);
            assertEquals("forceRefresh=true should re-run version probe", afterWarm + 1, probeCalls.get());

            AcpClientDetector.CommandProbeResult missing = detector.probeCommand("nonexistent-cli", "Missing");
            assertFalse(missing.exists);
            assertNull(missing.version);
            assertEquals("Missing binary must not invoke version probe", afterWarm + 1, probeCalls.get());

            AcpClientDetector.CommandProbeResult found = detector.probeCommand("codex", "Codex CLI");
            assertTrue(found.exists);
            assertEquals("0.164.0", found.version);
            assertEquals("codex", found.icon);
            assertEquals(afterWarm + 2, probeCalls.get());
        } finally {
            detector.shutdown();
        }
    }

    @Test
    public void windowsResolverPrefersCmdOverExtensionlessShimAndProbesPathWithSpaces() throws Exception {
        File dirWithSpaces = temporaryFolder.newFolder("Agent CLI Bin");
        Path posixShim = dirWithSpaces.toPath().resolve("fake-codex");
        Path winCmd = dirWithSpaces.toPath().resolve("fake-codex.cmd");
        Files.write(posixShim, "#!/bin/sh\necho codex-cli 0.1.0\n".getBytes(StandardCharsets.UTF_8));
        Files.write(winCmd, "@echo off\r\necho codex-cli 0.164.0\r\n".getBytes(StandardCharsets.UTF_8));

        AcpClientDetector.SystemPathResolver winResolver =
                new AcpClientDetector.SystemPathResolver(dirWithSpaces.getAbsolutePath(), true);
        Path resolved = winResolver.resolve("fake-codex");
        assertNotNull(resolved);
        assertEquals("fake-codex.cmd", resolved.getFileName().toString());

        boolean isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        if (isWin) {
            AcpClientDetector.ProcessVersionProber prober = new AcpClientDetector.ProcessVersionProber(true, 4000L);
            String raw = prober.probeRawVersion(resolved, Collections.singletonList("--version"));
            assertNotNull("Expected version output from .cmd inside directory with spaces", raw);
            assertEquals("0.164.0", AcpClientCatalog.extractVersion(raw));
        }
    }

    @Test
    public void detectsAlternateClaudeBridgeAndSurfacesBridgeInstallHints() {
        final Map<String, Path> installed = new HashMap<String, Path>();
        installed.put("claude", Paths.get("/opt/homebrew/bin/claude"));
        installed.put("claude-code-acp", Paths.get("/opt/homebrew/bin/claude-code-acp"));
        installed.put("codex", Paths.get("/opt/homebrew/bin/codex"));

        AcpClientDetector detector = new AcpClientDetector(
                AcpClientCatalog.defaultSpecs(),
                new AcpClientDetector.ExecutableResolver() {
                    @Override
                    public Path resolve(String command) {
                        return installed.get(command);
                    }
                },
                new AcpClientDetector.VersionProber() {
                    @Override
                    public String probeRawVersion(Path executable, List<String> args) {
                        String name = executable.getFileName().toString();
                        if ("claude".equals(name)) return "2.1.337 (Claude Code)";
                        if ("codex".equals(name)) return "codex-cli 0.177.3";
                        return null;
                    }
                }
        );

        try {
            Map<String, Map<String, Object>> byId = indexById(detector.listAcpPresets(true));
            Map<String, Object> claude = byId.get("claude-acp");
            assertEquals(Boolean.TRUE, claude.get("acpAvailable"));
            assertEquals("ready", claude.get("detectionStatus"));
            assertEquals("claude-code-acp", claude.get("command"));
            assertEquals("claude-code-acp", claude.get("detectedCommand"));
            assertEquals("npm i -g @agentclientprotocol/claude-agent-acp", claude.get("bridgeInstallHint"));

            Map<String, Object> codex = byId.get("codex-acp");
            assertEquals(Boolean.FALSE, codex.get("acpAvailable"));
            assertEquals("cli-only", codex.get("detectionStatus"));
            assertEquals("npm i -g @zed-industries/codex-acp", codex.get("bridgeInstallHint"));
        } finally {
            detector.shutdown();
        }
    }

    @Test
    public void posixPathSupportRecoversMacOsMinimalLaunchdPathWithNvmAndLocalBins() throws Exception {
        File fakeHome = temporaryFolder.newFolder("mac-home");
        File fakeBrew = temporaryFolder.newFolder("opt-homebrew-bin");
        Path localBin = fakeHome.toPath().resolve(".local").resolve("bin");
        Path claudeLocal = fakeHome.toPath().resolve(".claude").resolve("local");
        Path nvmAliasDir = fakeHome.toPath().resolve(".nvm").resolve("alias");
        Path nvmV18 = fakeHome.toPath().resolve(".nvm").resolve("versions").resolve("node").resolve("v18.20.0").resolve("bin");
        Path nvmV22 = fakeHome.toPath().resolve(".nvm").resolve("versions").resolve("node").resolve("v22.14.0").resolve("bin");
        Path nvmV9 = fakeHome.toPath().resolve(".nvm").resolve("versions").resolve("node").resolve("v9.9.9").resolve("bin");
        Files.createDirectories(localBin);
        Files.createDirectories(claudeLocal);
        Files.createDirectories(nvmAliasDir);
        Files.createDirectories(nvmV18);
        Files.createDirectories(nvmV22);
        Files.createDirectories(nvmV9);
        Files.write(nvmAliasDir.resolve("default"), "22\n".getBytes(StandardCharsets.UTF_8));

        String marked = PosixPathSupport.extractMarkedPath(
                "Last login: Tue\n" + PosixPathSupport.PATH_MARKER_START
                        + fakeBrew.getAbsolutePath()
                        + PosixPathSupport.PATH_MARKER_END + "\n"
        );
        assertEquals(fakeBrew.getAbsolutePath(), marked);

        String effective = PosixPathSupport.buildEffectivePath(
                "/usr/bin" + File.pathSeparator + "/bin",
                null,
                fakeHome.toPath(),
                Collections.singletonList(fakeBrew.toPath()),
                true
        );
        assertTrue(effective.contains(fakeBrew.getAbsolutePath()));
        assertTrue(effective.contains(localBin.toString()));
        assertTrue(effective.contains(claudeLocal.toString()));
        assertTrue(effective.contains(nvmV22.toString()));
        assertTrue("nvm default v22 should precede v18",
                effective.indexOf(nvmV22.toString()) < effective.indexOf(nvmV18.toString()));
        assertTrue("semver v18 should precede v9",
                effective.indexOf(nvmV18.toString()) < effective.indexOf(nvmV9.toString()));
    }

    private static Map<String, Map<String, Object>> indexById(List<Map<String, Object>> list) {
        Map<String, Map<String, Object>> map = new LinkedHashMap<String, Map<String, Object>>();
        for (Map<String, Object> item : list) {
            map.put(String.valueOf(item.get("id")), item);
        }
        return map;
    }
}

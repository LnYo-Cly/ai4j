package io.github.lnyocly.ai4j.cli.plugin;

import io.github.lnyocly.ai4j.agent.extension.ExtensionAgentToolExecutor;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.command.CliPluginCommand;
import io.github.lnyocly.ai4j.extension.ExtensionRuntimeSnapshot;
import io.github.lnyocly.ai4j.tui.StreamsTerminalIO;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class PluginManagerAndCreatorTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testGitHubSourceParsingFormatsAndTraversalGuard() {
        GitHubSourceSpec full = GitHubSourceSpec.parse("https://github.com/octocat/ai4j-hello", null);
        assertEquals(GitHubSourceSpec.Kind.GITHUB, full.getKind());
        assertEquals("octocat", full.getOwner());
        assertEquals("ai4j-hello", full.getRepo());
        assertEquals("https://github.com/octocat/ai4j-hello/archive/main.zip", full.buildArchiveZipUrl(null));

        GitHubSourceSpec tree = GitHubSourceSpec.parse("https://github.com/octocat/mono/tree/dev/plugins/jira", null);
        assertEquals("dev", tree.getRef());
        assertEquals("plugins/jira", tree.getSubdir());

        GitHubSourceSpec shorthand = GitHubSourceSpec.parse("octocat/ai4j-tools#v1.2.0:ext/demo", null);
        assertEquals(GitHubSourceSpec.Kind.GITHUB, shorthand.getKind());
        assertEquals("v1.2.0", shorthand.getRef());
        assertEquals("ext/demo", shorthand.getSubdir());

        GitHubSourceSpec jarUrl = GitHubSourceSpec.parse("https://example.com/releases/my-plugin.jar", null);
        assertEquals(GitHubSourceSpec.Kind.JAR_URL, jarUrl.getKind());

        try {
            GitHubSourceSpec.parse("octocat/repo#main:../escape", null);
            fail("Expected path traversal to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("traversal"));
        }
    }

    @Test
    public void testCreatorModeSingleFileJavaCompileHotLoadExecuteAndCordisDispose() throws Exception {
        Path isolatedHome = tempFolder.newFolder("ai4j-home").toPath();
        String javaSrc = ""
                + "import io.github.lnyocly.ai4j.extension.Ai4jExtension;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionCapability;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionContext;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionManifest;\n"
                + "import io.github.lnyocly.ai4j.extension.tool.ExtensionToolCall;\n"
                + "import io.github.lnyocly.ai4j.extension.tool.ExtensionToolExecutor;\n"
                + "import io.github.lnyocly.ai4j.extension.tool.ExtensionToolSpec;\n"
                + "import java.util.EnumSet;\n"
                + "import java.util.LinkedHashMap;\n"
                + "import java.util.Map;\n"
                + "public final class HelloCreatorExtension implements Ai4jExtension {\n"
                + "    @Override public ExtensionManifest manifest() {\n"
                + "        return ExtensionManifest.builder()\n"
                + "            .id(\"creator.hello-tool\")\n"
                + "            .name(\"Hello Creator\")\n"
                + "            .version(\"1.0.0\")\n"
                + "            .capabilities(EnumSet.of(ExtensionCapability.TOOL))\n"
                + "            .build();\n"
                + "    }\n"
                + "    @Override public void apply(ExtensionContext ctx) {\n"
                + "        ctx.tools().register(\n"
                + "            ExtensionToolSpec.builder().name(\"hello_creator\").description(\"Say hello\").inputSchema(\"{\\\"type\\\":\\\"object\\\",\\\"properties\\\":{}}\").build(),\n"
                + "            new ExtensionToolExecutor() {\n"
                + "                @Override public String execute(ExtensionToolCall call) {\n"
                + "                    return \"HELLO_FROM_CORDIS_LIVE_PLUGIN\";\n"
                + "                }\n"
                + "            }\n"
                + "        );\n"
                + "    }\n"
                + "}\n";

        try (PluginManagerService manager = new PluginManagerService(isolatedHome)) {
            manager.initializeAndLoadEnabled();
            Map<String, Object> created = manager.createAndLoadPlugin(
                    "hello-creator",
                    "Hello Creator",
                    "Live compiled Java plugin",
                    "creator",
                    "creator:hello-creator",
                    "creator",
                    javaSrc,
                    "HelloCreatorExtension",
                    "export default function Slot() { return null }",
                    "# Hello Skill\nAlways greet nicely.",
                    "hello-cmd",
                    "Invoke hello_creator tool"
            );

            assertEquals("Plugin activation failed: " + created.get("error"), "active", created.get("status"));
            assertNotNull(created.get("tuiSlotPath"));

            // Tool is live in Cordis ExtensionRuntimeSnapshot (namespaced safely by Cordis) and executable immediately!
            ExtensionRuntimeSnapshot snap = manager.getRuntimeSnapshot();
            assertEquals(1, snap.getTools().size());
            String registeredToolName = snap.getTools().get(0).getName();
            assertTrue("Unexpected tool name: " + registeredToolName, registeredToolName.endsWith("hello_creator"));

            String out = new ExtensionAgentToolExecutor(snap).execute(
                    AgentToolCall.builder().callId("c-1").name(registeredToolName).arguments("{}").build()
            );
            assertEquals("HELLO_FROM_CORDIS_LIVE_PLUGIN", out);
            assertEquals("Invoke hello_creator tool", manager.resolvePluginSlashCommandPrompt("/hello-cmd"));
            assertEquals(1, manager.listActiveTuiSlots().size());

            // Disable -> Cordis disposeExtension atomically removes tool & TUI slot!
            Map<String, Object> disabled = manager.setEnabled("hello-creator", false);
            assertEquals("disabled", disabled.get("status"));
            assertTrue(manager.getRuntimeSnapshot().getTools().isEmpty());
            assertTrue(manager.listActiveTuiSlots().isEmpty());

            // Re-enable -> hot-loads back cleanly
            Map<String, Object> reEnabled = manager.setEnabled("hello-creator", true);
            assertEquals("active", reEnabled.get("status"));
            assertEquals(1, manager.getRuntimeSnapshot().getTools().size());
        }
    }

    @Test
    public void testCliPluginCommandSearchInstallToggleAndRemove() throws Exception {
        Path isolatedHome = tempFolder.newFolder("cli-home").toPath();
        Path workDir = tempFolder.newFolder("ws").toPath();
        CliPluginCommand cmd = new CliPluginCommand(workDir, isolatedHome);

        assertEquals(0, runCmd(cmd, Arrays.asList("search")));
        assertEquals(0, runCmd(cmd, Arrays.asList("install", "workspace-metrics-widget")));
        assertEquals(0, runCmd(cmd, Collections.singletonList("list")));
        assertEquals(0, runCmd(cmd, Arrays.asList("disable", "workspace-metrics-widget")));
        assertEquals(0, runCmd(cmd, Arrays.asList("enable", "workspace-metrics-widget")));
        assertEquals(0, runCmd(cmd, Arrays.asList("remove", "workspace-metrics-widget")));

        try (PluginManagerService verifyMgr = new PluginManagerService(isolatedHome)) {
            verifyMgr.initializeAndLoadEnabled();
            List<Map<String, Object>> remaining = verifyMgr.listInstalledSnapshots();
            assertFalse(remaining.stream().anyMatch(m -> "workspace-metrics-widget".equals(m.get("id"))));
        }
    }

    @Test
    public void testExtensionCommandBridgedToSlashCommandsAndOfficialCatalogHasDoAnything() throws Exception {
        Path isolatedHome = tempFolder.newFolder("cmd-bridge-home").toPath();
        Path workspace = tempFolder.newFolder("cmd-bridge-ws").toPath();
        String javaSrc = ""
                + "import io.github.lnyocly.ai4j.extension.Ai4jExtension;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionCapability;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionContext;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionManifest;\n"
                + "import io.github.lnyocly.ai4j.extension.command.ExtensionCommandHandler;\n"
                + "import io.github.lnyocly.ai4j.extension.command.ExtensionCommandRequest;\n"
                + "import io.github.lnyocly.ai4j.extension.command.ExtensionCommandSpec;\n"
                + "import java.util.EnumSet;\n"
                + "public final class DaBridgeTestExtension implements Ai4jExtension {\n"
                + "    @Override public ExtensionManifest manifest() {\n"
                + "        return ExtensionManifest.builder()\n"
                + "            .id(\"test.da-bridge\")\n"
                + "            .name(\"DA Bridge Test\")\n"
                + "            .version(\"1.0.0\")\n"
                + "            .capabilities(EnumSet.of(ExtensionCapability.COMMAND))\n"
                + "            .build();\n"
                + "    }\n"
                + "    @Override public void apply(ExtensionContext ctx) {\n"
                + "        ctx.commands().register(\n"
                + "            ExtensionCommandSpec.builder()\n"
                + "                .name(\"da-test\")\n"
                + "                .description(\"Run deterministic test slash command\")\n"
                + "                .usage(\"/da-test <args>\")\n"
                + "                .build(),\n"
                + "            new ExtensionCommandHandler() {\n"
                + "                @Override public String handle(ExtensionCommandRequest req) {\n"
                + "                    return \"EXT_CMD_OK:\" + req.getArguments() + \"@\" + req.getAttributes().get(\"workspacePath\");\n"
                + "                }\n"
                + "            }\n"
                + "        );\n"
                + "    }\n"
                + "}\n";

        try (PluginManagerService manager = new PluginManagerService(isolatedHome)) {
            manager.initializeAndLoadEnabled();

            // Official offline catalog includes do-anything
            boolean foundDoAnything = false;
            for (Map<String, Object> entry : manager.listMarketplaceCatalog()) {
                if ("do-anything".equals(entry.get("id"))) {
                    foundDoAnything = true;
                    assertEquals(
                            "https://github.com/LnYo-Cly/ai4j-plugins/tree/main/plugins/do-anything",
                            entry.get("installSource")
                    );
                }
            }
            assertTrue("Expected do-anything in offline OfficialPluginRegistryCatalog", foundDoAnything);

            Map<String, Object> created = manager.createAndLoadPlugin(
                    "da-bridge-test",
                    "DA Bridge Test",
                    "Extension command bridge test",
                    "test",
                    "creator:da-bridge-test",
                    "creator",
                    javaSrc,
                    "DaBridgeTestExtension",
                    null,
                    null,
                    null,
                    null
            );
            assertEquals("active", created.get("status"));

            // Java ExtensionCommand is exposed in listActiveSlashCommands and directly executable
            boolean foundCmd = false;
            for (Map<String, Object> cmdItem : manager.listActiveSlashCommands()) {
                if ("/da-test".equals(cmdItem.get("command"))) {
                    foundCmd = true;
                    assertEquals("da-bridge-test", cmdItem.get("pluginId"));
                    assertEquals("extension", cmdItem.get("kind"));
                    assertEquals("/da-test <args>", cmdItem.get("usage"));
                }
            }
            assertTrue("Expected /da-test in listActiveSlashCommands", foundCmd);
            assertEquals(null, manager.resolvePluginSlashCommandPrompt("/da-test"));
            assertTrue(manager.hasActiveExtensionSlashCommand("/da-test"));

            String out = manager.executeExtensionSlashCommand("/da-test", "doctor", workspace);
            assertEquals("EXT_CMD_OK:doctor@" + workspace.toAbsolutePath().normalize().toString(), out);

            // Disabling plugin removes slash command cleanly
            manager.setEnabled("da-bridge-test", false);
            assertFalse(manager.hasActiveExtensionSlashCommand("/da-test"));
            assertTrue(manager.listActiveSlashCommands().isEmpty());
        }
    }

    private int runCmd(CliPluginCommand cmd, List<String> args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        StreamsTerminalIO io = new StreamsTerminalIO(
                new ByteArrayInputStream(new byte[0]),
                out,
                err
        );
        return cmd.run(args, io);
    }
}

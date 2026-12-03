package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.cli.CliProtocol;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class StudioSystemPromptAndOutputStyleTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    @SuppressWarnings("unchecked")
    public void shouldPersistOutputStyleSettingAndExposeSchemaOptions() throws Exception {
        Path settingsFile = temporaryFolder.newFile("studio-settings.json").toPath();
        Files.deleteIfExists(settingsFile);
        RuntimeSettingsStore store = new RuntimeSettingsStore(settingsFile);
        assertEquals("auto", store.getString("agent", "outputStyle", "missing"));

        Map<String, Object> snapshot = store.getSnapshot(null, null);
        List<Map<String, Object>> sections = (List<Map<String, Object>>) snapshot.get("sections");
        boolean foundOutputStyleField = false;
        for (Map<String, Object> section : sections) {
            if ("agent".equals(section.get("id"))) {
                List<Map<String, Object>> fields = (List<Map<String, Object>>) section.get("fields");
                for (Map<String, Object> field : fields) {
                    if ("outputStyle".equals(field.get("key"))) {
                        foundOutputStyleField = true;
                        List<String> options = (List<String>) field.get("options");
                        assertNotNull(options);
                        assertTrue(options.contains("auto"));
                        assertTrue(options.contains("concise"));
                        assertTrue(options.contains("explanatory"));
                    }
                }
            }
        }
        assertTrue("agent.outputStyle field should appear in Settings schema", foundOutputStyleField);

        store.updateSection("agent", Collections.<String, Object>singletonMap("outputStyle", "explanatory"));
        assertEquals("explanatory", store.getString("agent", "outputStyle", "auto"));

        RuntimeSettingsStore reloaded = new RuntimeSettingsStore(settingsFile);
        assertEquals("explanatory", reloaded.getString("agent", "outputStyle", "auto"));
    }

    @Test
    public void shouldUnifyLayer2XmlSectionsInjectOutputStyleAndMeasureCombinedSystemTokens() throws Exception {
        // 1. XML structure of preset, plan overlay, team policy, and outputStyle addons
        String standard = RpcAgentFactory.ResilientReasoningModelClient.buildModeSystemPromptAddon("standard", false);
        assertTrue(standard.contains("<preset name=\"STANDARD\">"));
        assertTrue(standard.contains("</preset>"));

        String planOverlay = RpcAgentFactory.ResilientReasoningModelClient.buildModeSystemPromptAddon("standard", true);
        assertTrue(planOverlay.contains("<plan_mode_overlay>"));
        assertTrue(planOverlay.contains("</plan_mode_overlay>"));

        assertTrue(RpcAgentFactory.ResilientReasoningModelClient.TEAM_POLICY_GUIDANCE.contains("<team_collaboration>"));
        assertNull(RpcAgentFactory.ResilientReasoningModelClient.buildOutputStyleAddon("auto"));
        assertNull(RpcAgentFactory.ResilientReasoningModelClient.buildOutputStyleAddon("unknown-value"));
        assertTrue(RpcAgentFactory.ResilientReasoningModelClient.buildOutputStyleAddon("concise")
                .contains("<output_style name=\"concise\">"));
        assertTrue(RpcAgentFactory.ResilientReasoningModelClient.buildOutputStyleAddon("explanatory")
                .contains("<output_style name=\"explanatory\">"));

        // 2. End-to-end client enrichment + Layer 1/Layer 2 combined systemPromptTokens measurement
        final AtomicReference<AgentPrompt> captured = new AtomicReference<AgentPrompt>();
        AgentModelClient delegate = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                captured.set(prompt);
                return AgentModelResult.builder().outputText("ok").build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return create(prompt);
            }
        };
        final AtomicReference<String> liveStyle = new AtomicReference<String>("auto");
        final AtomicInteger measuredSysTokens = new AtomicInteger(-1);

        RpcAgentFactory.ResilientReasoningModelClient client =
                new RpcAgentFactory.ResilientReasoningModelClient(delegate, CliProtocol.CHAT, null, 1, 0L);
        client.setOutputStyleSupplier(liveStyle::get);
        client.setPromptBudgetListener((sysTok, toolTok) -> measuredSysTokens.set(sysTok));

        String largeLayer1SystemPrompt = "<workspace>\n"
                + "You are an AI4J coding agent operating inside a local workspace.\n"
                + "</workspace>\n"
                + "<instruction_priority>\nFollow rules in order.\n</instruction_priority>\n"
                + "<execution_policy>\nProceed through editing and targeted verification.\n</execution_policy>\n"
                + "Extra repository context line for deterministic token delta check across Layer 1 and Layer 2.";

        client.create(AgentPrompt.builder()
                .model("gpt-4o-mini")
                .systemPrompt(largeLayer1SystemPrompt)
                .instructions("Base instructions")
                .build());

        AgentPrompt autoPrompt = captured.get();
        assertNotNull(autoPrompt);
        assertFalse("auto outputStyle must inject 0 extra <output_style> tokens",
                autoPrompt.getInstructions().contains("<output_style"));
        int instructionsOnlyTokens = RpcAgentFactory.ResilientReasoningModelClient.estimateTokens(autoPrompt.getInstructions());
        assertTrue("measured systemPromptTokens must include Layer 1 systemPrompt + Layer 2 instructions",
                measuredSysTokens.get() > instructionsOnlyTokens + 30);

        liveStyle.set("concise");
        client.create(AgentPrompt.builder()
                .model("gpt-4o-mini")
                .systemPrompt(largeLayer1SystemPrompt)
                .instructions("Base instructions")
                .build());
        assertTrue(captured.get().getInstructions().contains("<output_style name=\"concise\">"));

        liveStyle.set("explanatory");
        client.create(AgentPrompt.builder()
                .model("gpt-4o-mini")
                .systemPrompt(largeLayer1SystemPrompt)
                .instructions("Base instructions")
                .build());
        assertTrue(captured.get().getInstructions().contains("<output_style name=\"explanatory\">"));
    }

    @Test
    public void shouldAlignStudioA2uiRulesWithBalancedActionBias() throws Exception {
        TuiA2uiBridge bridge = new TuiA2uiBridge(temporaryFolder.newFolder("ws-a2ui").toPath(), null);
        String prompt = bridge.buildStaticExpressPrompt();
        assertTrue(prompt.contains("<studio_a2ui_rules>"));
        assertTrue(prompt.contains("materially blocks correctness"));
        assertTrue(prompt.contains("not routine reversible choices"));
    }
}

package io.github.lnyocly.ai4j.coding.prompt;

import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.coding.CodingAgent;
import io.github.lnyocly.ai4j.coding.CodingAgentBuilder;
import io.github.lnyocly.ai4j.coding.CodingAgentOptions;
import io.github.lnyocly.ai4j.coding.tool.CodingToolNames;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class CodingContextPromptAssemblerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void shouldBuildXmlSectionedLayer1PromptWithBalancedActionBias() {
        WorkspaceContext workspace = WorkspaceContext.builder()
                .rootPath(tempFolder.getRoot().getAbsolutePath())
                .build();

        String prompt = CodingContextPromptAssembler.mergeSystemPrompt(
                null, workspace, CodingToolNames.allBuiltIn());

        assertNotNull(prompt);
        assertTrue(prompt.contains("<workspace>"));
        assertTrue(prompt.contains("</workspace>"));
        assertTrue(prompt.contains("<instruction_priority>"));
        assertTrue(prompt.contains("Plan Mode"));
        assertTrue(prompt.contains("<execution_policy>"));
        assertTrue(prompt.contains("Reply in the user's language"));
        assertTrue(prompt.contains("proceed through editing and targeted verification"));
        assertTrue(prompt.contains("Never edit files during pure Q&A"));
        assertTrue(prompt.contains("<tools>"));
        assertTrue(prompt.contains("glob to find files by path"));
        assertTrue(prompt.contains("grep (ripgrep) to search file contents"));
        assertTrue(prompt.contains("read before editing"));
        assertTrue(prompt.contains("write for new/whole files"));
        assertTrue(prompt.contains("apply_patch grammar"));
        // Calm, non-shouting framing per Claude Code / Codex guidance
        assertFalse(prompt.contains("CRITICAL:"));
        assertFalse(prompt.contains("YOU MUST"));
    }

    @Test
    public void shouldSwitchToReadOnlyPolicyAndOmitWriteToolsWhenToolViewIsReadOnly() {
        WorkspaceContext workspace = WorkspaceContext.builder()
                .rootPath(tempFolder.getRoot().getAbsolutePath())
                .build();

        String prompt = CodingContextPromptAssembler.mergeSystemPrompt(
                null, workspace, CodingToolNames.readOnlyBuiltIn());

        assertTrue(prompt.contains("<execution_policy>"));
        assertTrue(prompt.contains("Stay strictly read-only"));
        assertFalse(prompt.contains("proceed through editing"));
        assertFalse(prompt.contains("write for new/whole files"));
        assertFalse(prompt.contains("apply_patch grammar"));
        assertTrue(prompt.contains("glob to find files by path"));
        assertTrue(prompt.contains("grep (ripgrep) to search file contents"));
        assertTrue(prompt.contains("read to inspect files"));
        assertTrue(prompt.contains("bash for commands"));
    }

    @Test
    public void shouldPassVisibleToolNamesFromCodingAgentBuilderToPromptAssembler() {
        WorkspaceContext workspace = WorkspaceContext.builder()
                .rootPath(tempFolder.getRoot().getAbsolutePath())
                .build();
        AgentModelClient stubClient = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return AgentModelResult.builder().outputText("ok").build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return create(prompt);
            }
        };

        CodingAgent readOnlyAgent = new CodingAgentBuilder()
                .modelClient(stubClient)
                .model("stub-model")
                .workspaceContext(workspace)
                .codingOptions(CodingAgentOptions.builder().build())
                .visibleToolNames(CodingToolNames.readOnlyBuiltIn())
                .build();

        String readOnlySystemPrompt = readOnlyAgent.getDelegate().getContext().getSystemPrompt();
        assertNotNull(readOnlySystemPrompt);
        assertTrue(readOnlySystemPrompt.contains("Stay strictly read-only"));
        assertFalse(readOnlySystemPrompt.contains("write for new/whole files"));
        assertFalse(readOnlySystemPrompt.contains("apply_patch grammar"));

        CodingAgent fullAgent = new CodingAgentBuilder()
                .modelClient(stubClient)
                .model("stub-model")
                .workspaceContext(workspace)
                .codingOptions(CodingAgentOptions.builder().build())
                .build();

        String fullSystemPrompt = fullAgent.getDelegate().getContext().getSystemPrompt();
        assertNotNull(fullSystemPrompt);
        assertTrue(fullSystemPrompt.contains("proceed through editing and targeted verification"));
        assertTrue(fullSystemPrompt.contains("apply_patch grammar"));
    }
}

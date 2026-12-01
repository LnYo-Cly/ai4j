package io.github.lnyocly.ai4j.coding;

import io.github.lnyocly.ai4j.agent.memory.MemorySnapshot;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.util.AgentInputItem;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class CodingSessionRewindTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void shouldCountTruncateAndPreserveSystemPromptAndSummaryOnRewind() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-rewind").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("Rewind test workspace")
                .build();

        final List<AgentPrompt> capturedPrompts = new ArrayList<AgentPrompt>();
        AgentModelClient modelClient = new AgentModelClient() {
            private int turn = 0;

            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                capturedPrompts.add(prompt == null ? null : prompt.toBuilder().build());
                turn++;
                String reply = "Assistant reply #" + turn;
                return AgentModelResult.builder()
                        .outputText(reply)
                        .memoryItems(Collections.<Object>singletonList(AgentInputItem.message("assistant", reply)))
                        .build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return create(prompt);
            }
        };

        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .systemPrompt("STRICT_SYSTEM_PROMPT_KEEP")
                .workspaceContext(workspaceContext)
                .build();

        try (CodingSession session = agent.newSession()) {
            assertEquals(0, session.getMemoryItemCount());

            session.run("Turn one user request");
            int afterTurnOneCount = session.getMemoryItemCount();
            assertEquals(2, afterTurnOneCount);
            assertEquals(session.snapshot().getMemoryItemCount(), afterTurnOneCount);

            // Seed a compacted summary to ensure truncation preserves it
            session.getDelegate().getContext().getMemory().setSummary("Prior compacted summary");

            session.run("Turn two bad path");
            session.run("Turn three worse path");
            assertEquals(6, session.getMemoryItemCount());

            // No-op when targetCount >= current count
            session.truncateMemoryToItemCount(99);
            assertEquals(6, session.getMemoryItemCount());

            // Rewind back to end of Turn 1
            session.truncateMemoryToItemCount(afterTurnOneCount);
            assertEquals(afterTurnOneCount, session.getMemoryItemCount());
            assertEquals(afterTurnOneCount, session.snapshot().getMemoryItemCount());
            assertEquals("Prior compacted summary", session.exportState().getMemorySnapshot().getSummary());
            assertTrue(session.getDelegate().getContext().getSystemPrompt().contains("STRICT_SYSTEM_PROMPT_KEEP"));

            // Next run should only see summary + Turn 1 + new Turn 2 (never rolled-back Turn 2/3)
            session.run("Turn two replacement");
            AgentPrompt nextPrompt = capturedPrompts.get(capturedPrompts.size() - 1);
            String renderedItems = String.valueOf(nextPrompt.getItems());
            assertTrue(nextPrompt.getSystemPrompt().contains("STRICT_SYSTEM_PROMPT_KEEP"));
            assertTrue(renderedItems.contains("Prior compacted summary"));
            assertTrue(renderedItems.contains("Turn one user request"));
            assertTrue(renderedItems.contains("Turn two replacement"));
            assertFalse(renderedItems.contains("Turn two bad path"));
            assertFalse(renderedItems.contains("Turn three worse path"));

            // Truncating to <= 0 clears items safely
            session.truncateMemoryToItemCount(-5);
            assertEquals(0, session.getMemoryItemCount());
            assertEquals("Prior compacted summary", session.exportState().getMemorySnapshot().getSummary());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void shouldCopyMemoryPrefixSafelyForSessionForking() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-fork").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("Fork test workspace")
                .build();

        AgentModelClient modelClient = new AgentModelClient() {
            private int turn = 0;

            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                turn++;
                String reply = "Reply #" + turn;
                return AgentModelResult.builder()
                        .outputText(reply)
                        .memoryItems(Collections.<Object>singletonList(AgentInputItem.message("assistant", reply)))
                        .build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return create(prompt);
            }
        };

        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .build();

        try (CodingSession parent = agent.newSession("parent-session", null)) {
            parent.run("First turn");
            int forkPoint = parent.getMemoryItemCount();
            assertEquals(2, forkPoint);

            parent.run("Second turn only in parent");
            assertEquals(4, parent.getMemoryItemCount());

            assertTrue(parent.copyMemoryItemsUpTo(0).isEmpty());
            assertTrue(parent.copyMemoryItemsUpTo(-3).isEmpty());
            assertEquals(4, parent.copyMemoryItemsUpTo(50).size());

            List<Object> prefix = parent.copyMemoryItemsUpTo(forkPoint);
            assertEquals(forkPoint, prefix.size());
            assertTrue(String.valueOf(prefix).contains("First turn"));
            assertFalse(String.valueOf(prefix).contains("Second turn only in parent"));

            // Mutate copied prefix and verify parent memory is completely isolated
            if (prefix.get(0) instanceof Map) {
                ((Map<String, Object>) prefix.get(0)).put("mutated", "yes");
            }
            prefix.clear();

            assertEquals(4, parent.getMemoryItemCount());
            assertFalse(String.valueOf(parent.exportState().getMemorySnapshot().getItems()).contains("mutated"));

            // Fork a child session from the prefix copy
            List<Object> forkItems = parent.copyMemoryItemsUpTo(forkPoint);
            CodingSessionState forkedState = CodingSessionState.builder()
                    .sessionId("forked-session")
                    .workspaceRoot(workspaceRoot.toString())
                    .memorySnapshot(MemorySnapshot.from(forkItems, null))
                    .build();

            try (CodingSession child = agent.newSession(forkedState)) {
                assertNotNull(child);
                assertEquals(forkPoint, child.getMemoryItemCount());
                child.run("Divergent branch turn");
                assertEquals(forkPoint + 2, child.getMemoryItemCount());
                assertEquals(4, parent.getMemoryItemCount());
                assertFalse(String.valueOf(child.exportState().getMemorySnapshot().getItems())
                        .contains("Second turn only in parent"));
            }
        }
    }
}

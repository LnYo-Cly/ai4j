package io.github.lnyocly.ai4j.cli.session;

import io.github.lnyocly.ai4j.agent.memory.MemorySnapshot;
import io.github.lnyocly.ai4j.agent.util.AgentInputItem;
import io.github.lnyocly.ai4j.coding.CodingSessionCheckpoint;
import io.github.lnyocly.ai4j.coding.CodingSessionCompactResult;
import io.github.lnyocly.ai4j.coding.CodingSessionState;
import io.github.lnyocly.ai4j.coding.process.BashProcessStatus;
import io.github.lnyocly.ai4j.coding.process.StoredProcessSnapshot;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import io.github.lnyocly.ai4j.coding.session.CodingSessionDescriptor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class FileCodingSessionStoreTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void shouldSaveLoadAndListSessions() throws Exception {
        Path sessionDir = temporaryFolder.newFolder("session-store").toPath();
        FileCodingSessionStore store = new FileCodingSessionStore(sessionDir);

        StoredCodingSession saved = store.save(StoredCodingSession.builder()
                .sessionId("session-alpha")
                .rootSessionId("session-alpha")
                .provider("zhipu")
                .protocol("chat")
                .model("GLM-4.5-Flash")
                .workspace("workspace-a")
                .summary("alpha summary")
                .memoryItemCount(2)
                .processCount(1)
                .activeProcessCount(0)
                .restoredProcessCount(1)
                .state(CodingSessionState.builder()
                        .sessionId("session-alpha")
                        .workspaceRoot("workspace-a")
                        .memorySnapshot(MemorySnapshot.from(
                                Arrays.<Object>asList(
                                        AgentInputItem.userMessage("hello"),
                                        AgentInputItem.message("assistant", "world")
                                ),
                                null
                        ))
                        .processCount(1)
                        .checkpoint(CodingSessionCheckpoint.builder()
                                .goal("Continue session-alpha")
                                .doneItems(Collections.singletonList("Saved workspace state"))
                                .build())
                        .latestCompactResult(CodingSessionCompactResult.builder()
                                .sessionId("session-alpha")
                                .beforeItemCount(12)
                                .afterItemCount(3)
                                .summary("checkpoint summary")
                                .automatic(false)
                                .strategy("checkpoint-delta")
                                .deltaItemCount(5)
                                .checkpointReused(true)
                                .checkpoint(CodingSessionCheckpoint.builder()
                                        .goal("Continue session-alpha")
                                        .nextSteps(Collections.singletonList("Resume the next coding step"))
                                        .build())
                                .build())
                        .autoCompactFailureCount(2)
                        .autoCompactCircuitBreakerOpen(true)
                        .processSnapshots(Collections.singletonList(StoredProcessSnapshot.builder()
                                .processId("proc_demo")
                                .command("echo ready")
                                .workingDirectory("workspace-a")
                                .status(BashProcessStatus.STOPPED)
                                .startedAt(System.currentTimeMillis())
                                .endedAt(System.currentTimeMillis())
                                .lastLogOffset(10L)
                                .lastLogPreview("[stdout] ready")
                                .restored(true)
                                .controlAvailable(false)
                                .build()))
                        .build())
                .build());

        StoredCodingSession loaded = store.load("session-alpha");
        List<StoredCodingSession> sessions = store.list();

        assertNotNull(saved.getStorePath());
        assertNotNull(loaded);
        assertEquals("session-alpha", loaded.getSessionId());
        assertEquals("session-alpha", loaded.getRootSessionId());
        assertEquals("alpha summary", loaded.getSummary());
        assertEquals(1, loaded.getProcessCount());
        assertEquals(1, loaded.getRestoredProcessCount());
        assertNotNull(loaded.getState().getCheckpoint());
        assertNotNull(loaded.getState().getLatestCompactResult());
        assertEquals("checkpoint-delta", loaded.getState().getLatestCompactResult().getStrategy());
        assertEquals(2, loaded.getState().getAutoCompactFailureCount());
        assertTrue(loaded.getState().isAutoCompactCircuitBreakerOpen());
        assertEquals(1, loaded.getState().getProcessSnapshots().size());
        assertEquals(1, sessions.size());
        assertEquals("session-alpha", sessions.get(0).getSessionId());
        assertTrue(sessions.get(0).getUpdatedAtEpochMs() >= sessions.get(0).getCreatedAtEpochMs());
    }

    @Test
    public void shouldCacheSummariesByMtimeAndSizeAndInvalidateOnUpdateOrDelete() throws Exception {
        Path sessionDir = temporaryFolder.newFolder("session-store-cache").toPath();
        FileCodingSessionStore writerStore = new FileCodingSessionStore(sessionDir);
        writerStore.save(StoredCodingSession.builder()
                .sessionId("session-cached")
                .provider("openai")
                .protocol("responses")
                .model("gpt-5.4")
                .workspace("ws-cache")
                .summary("initial summary")
                .memoryItemCount(4)
                .state(CodingSessionState.builder()
                        .sessionId("session-cached")
                        .workspaceRoot("ws-cache")
                        .memorySnapshot(MemorySnapshot.from(
                                Collections.<Object>singletonList(AgentInputItem.userMessage("large history payload")),
                                null))
                        .build())
                .build());

        // Cold store reads and parses the file once on first list()
        FileCodingSessionStore coldStore = new FileCodingSessionStore(sessionDir);
        List<StoredCodingSession> firstList = coldStore.list();
        assertEquals(1, firstList.size());
        assertEquals("initial summary", firstList.get(0).getSummary());
        assertEquals(1L, coldStore.getListParseCount());

        // Repeated list() and listDescriptors() hit mtime+size cache with zero re-parse
        List<StoredCodingSession> secondList = coldStore.list();
        List<CodingSessionDescriptor> descriptors = coldStore.listDescriptors();
        assertEquals(1, secondList.size());
        assertEquals(1, descriptors.size());
        assertEquals("initial summary", descriptors.get(0).getSummary());
        assertEquals("Cached reads must not re-parse unchanged session JSON", 1L, coldStore.getListParseCount());

        // External file modification (different size + mtime) invalidates cache and refreshes summary
        Path file = sessionDir.resolve("session-cached.json");
        String updatedJson = new String(Files.readAllBytes(file), StandardCharsets.UTF_8)
                .replace("initial summary", "updated summary after external edit");
        Files.write(file, updatedJson.getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5_000L));

        List<CodingSessionDescriptor> refreshed = coldStore.listDescriptors();
        assertEquals(1, refreshed.size());
        assertEquals("updated summary after external edit", refreshed.get(0).getSummary());
        assertEquals("Modified file must invalidate summary cache and re-parse once", 2L, coldStore.getListParseCount());

        // Full load() still returns complete CodingSessionState with memory snapshot
        StoredCodingSession fullLoaded = coldStore.load("session-cached");
        assertNotNull(fullLoaded);
        assertNotNull(fullLoaded.getState());
        assertNotNull(fullLoaded.getState().getMemorySnapshot());

        // Deleting the file evicts it from both list results and cache
        Files.delete(file);
        assertEquals(0, coldStore.list().size());
        assertEquals(0, coldStore.getSummaryCacheSize());
    }
}

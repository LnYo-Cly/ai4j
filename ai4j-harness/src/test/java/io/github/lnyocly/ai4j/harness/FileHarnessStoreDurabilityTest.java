package io.github.lnyocly.ai4j.harness;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Crash-durability and recovery tests for {@link FileHarnessStore} after
 * {@code FileChannel.force(true)} hardening.
 */
public class FileHarnessStoreDurabilityTest {

    private Path tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-file-store-durability-");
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
    public void durableUpdatesAndEventsPersistCleanlyWithoutStrayTempFiles() throws Exception {
        Path storeDir = tempDir.resolve("clean-durable");
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(storeDir)
                .harnessId("dur-1")
                .build());
        HarnessCommandGateway gw = new HarnessCommandGateway(
                store, HarnessContract.builder().build(), HarnessActor.owner("alice"));
        try {
            TaskRecord t1 = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("t-dur-1").title("Durable Task 1").build());
            TaskRecord t2 = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("t-dur-2").title("Durable Task 2").build());
            Assert.assertEquals("t-dur-1", t1.getTaskId());
            Assert.assertEquals("t-dur-2", t2.getTaskId());

            WriterEpochFence fence = store.claimWriterEpoch("node-dur", 0L);
            Assert.assertEquals(1L, fence.getEpoch());
            MutationReceipt receipt = store.appendEventAndProject(HarnessEventRecord.builder()
                    .entityType(HarnessEntityIndex.TYPE_TASK)
                    .entityId("t-dur-3")
                    .eventType("task.created")
                    .writerEpoch(1L)
                    .actor("owner:alice")
                    .idempotencyKey("idem-dur-3")
                    .payloadJson("{\"taskId\":\"t-dur-3\",\"title\":\"Fenced Task\",\"status\":\"PLANNED\"}")
                    .build(), "PLANNED", "{\"taskId\":\"t-dur-3\",\"title\":\"Fenced Task\",\"status\":\"PLANNED\"}");
            Assert.assertEquals(MutationReceipt.Outcome.APPLIED, receipt.getOutcome());
        } finally {
            gw.close();
        }

        // Verify zero leftover .tmp-* files
        List<Path> tmpFiles = Files.list(storeDir)
                .filter(p -> p.getFileName().toString().contains(".tmp-"))
                .collect(Collectors.toList());
        Assert.assertTrue("No temporary files should remain after atomic rename", tmpFiles.isEmpty());

        // Reopen from disk and verify full durability
        FileHarnessStore reopened = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(storeDir)
                .harnessId("dur-1")
                .build());
        HarnessState state = reopened.load();
        Assert.assertNotNull(state.getTasks().get("t-dur-1"));
        Assert.assertNotNull(state.getTasks().get("t-dur-2"));
        Assert.assertNotNull(state.getTasks().get("t-dur-3"));
        Assert.assertEquals(1L, reopened.currentWriterEpoch().getEpoch());
        Assert.assertTrue(reopened.listEventsSince(0L, 50).size() >= 3);
    }

    @Test
    public void recoversFromCorruptSnapshotAndTrailingTornJournalLine() throws Exception {
        Path storeDir = tempDir.resolve("journal-recovery");
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(storeDir)
                .harnessId("dur-journal")
                .journalCompactionBytes(0L)
                .build());
        HarnessCommandGateway gw = new HarnessCommandGateway(
                store, HarnessContract.builder().build(), HarnessActor.owner("alice"));
        try {
            gw.createTask(HarnessTaskSpec.builder().taskId("t-rec-1").title("First").build());
            gw.createTask(HarnessTaskSpec.builder().taskId("t-rec-2").title("Second").build());
        } finally {
            gw.close();
        }

        // Simulate abrupt crash: corrupt state.json + append a torn trailing line to journal.jsonl
        Files.write(storeDir.resolve("state.json"), "{corrupt-half-written".getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        Files.write(storeDir.resolve("journal.jsonl"), "{\"version\":999,\"state\":{\"truncated".getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.APPEND, StandardOpenOption.WRITE);

        FileHarnessStore reopened = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(storeDir)
                .harnessId("dur-journal")
                .journalCompactionBytes(0L)
                .build());
        HarnessState recovered = reopened.load();
        Assert.assertNotNull("t-rec-1 must recover from journal", recovered.getTasks().get("t-rec-1"));
        Assert.assertNotNull("t-rec-2 must recover from journal", recovered.getTasks().get("t-rec-2"));
        Assert.assertEquals("Second", recovered.getTasks().get("t-rec-2").getTitle());
    }

    @Test
    public void recoversProjectedEntitiesWhenEntitiesSnapshotMissingAndEventsHasTornTail() throws Exception {
        Path storeDir = tempDir.resolve("events-recovery");
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(storeDir)
                .harnessId("dur-events")
                .build());
        HarnessCommandGateway gw = new HarnessCommandGateway(
                store, HarnessContract.builder().build(), HarnessActor.owner("alice"));
        try {
            gw.createTask(HarnessTaskSpec.builder().taskId("t-ev-1").title("Event One").build());
            gw.createTask(HarnessTaskSpec.builder().taskId("t-ev-2").title("Event Two").build());
        } finally {
            gw.close();
        }

        // Simulate crash mid-event-append with missing entities.json
        Files.deleteIfExists(storeDir.resolve("entities.json"));
        Files.write(storeDir.resolve("events.jsonl"), "{\"seq\":99,\"eventType\":\"torn".getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.APPEND, StandardOpenOption.WRITE);

        FileHarnessStore reopened = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(storeDir)
                .harnessId("dur-events")
                .build());
        int rebuiltCount = reopened.rebuildEntitiesFromEvents();
        Assert.assertTrue("Rebuilt entities count should include persisted tasks", rebuiltCount >= 2);
        CursorPage<HarnessEntityRecord> page = reopened.listEntitiesPage(HarnessEntityIndex.TYPE_TASK, null, null, 20);
        Assert.assertEquals(2, page.getItems().size());
    }
}

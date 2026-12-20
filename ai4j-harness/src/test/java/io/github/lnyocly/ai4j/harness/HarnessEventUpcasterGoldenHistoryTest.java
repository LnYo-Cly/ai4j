package io.github.lnyocly.ai4j.harness;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Frozen golden-history regression gate for versioned event upcasting:
 * legacy 1.x alias events and 2.0 events are cold-rebuilt identically,
 * upcasting is strictly idempotent, and physical samples stay byte-identical.
 */
public class HarnessEventUpcasterGoldenHistoryTest {

    private static final String FIXTURE_RESOURCE = "/history/golden-event-ledger.jsonl";

    @Test
    public void frozenGoldenHistoryColdRebuildsAndUpcastsIdempotently() throws Exception {
        byte[] fixtureBytes = readResource(FIXTURE_RESOURCE);
        String fixtureSha = HarnessDigests.sha256Hex(fixtureBytes);
        List<String> lines = nonBlankLines(fixtureBytes);
        Assert.assertEquals("golden fixture must contain legacy 1.x and 2.0 events", 4, lines.size());

        List<HarnessEventRecord> raw = new ArrayList<HarnessEventRecord>();
        for (String line : lines) {
            raw.add(HarnessJson.fromJson(line, HarnessEventRecord.class));
        }
        // Legacy 1.x alias lines without schemaVersion decode as v1; explicit 2.0 lines keep v2.
        Assert.assertEquals(1, raw.get(0).getSchemaVersion());
        Assert.assertEquals(1, raw.get(1).getSchemaVersion());
        Assert.assertEquals(2, raw.get(2).getSchemaVersion());
        Assert.assertEquals(2, raw.get(3).getSchemaVersion());
        Assert.assertEquals(1L, raw.get(0).getSeq());
        Assert.assertEquals("task.created", raw.get(0).getEventType());
        Assert.assertEquals("human:legacy-owner", raw.get(0).getActor());
        Assert.assertEquals(1700000001000L, raw.get(0).getTimestampEpochMs());

        HarnessEventUpcasterChain chain = HarnessEventUpcasterChain.standard();
        Assert.assertEquals(HarnessEventRecord.CURRENT_SCHEMA_VERSION, chain.targetVersion());
        List<HarnessEventRecord> upcasted = chain.upcastAll(raw);
        for (HarnessEventRecord event : upcasted) {
            Assert.assertEquals(HarnessEventRecord.CURRENT_SCHEMA_VERSION, event.getSchemaVersion());
            Assert.assertNotNull(event.getEntityType());
            Assert.assertNotNull(event.getEventId());
            Assert.assertNotNull(event.getPayloadJson());
        }
        Assert.assertEquals("TASK", upcasted.get(0).getEntityType());
        Assert.assertEquals("DECISION", upcasted.get(1).getEntityType());

        // Second upcast is strictly equal (idempotent) and input records are unmutated.
        for (int i = 0; i < upcasted.size(); i++) {
            HarnessEventRecord again = chain.upcast(upcasted.get(i));
            Assert.assertEquals(upcasted.get(i), again);
            Assert.assertEquals(HarnessJson.toJson(upcasted.get(i)), HarnessJson.toJson(again));
            Assert.assertEquals(i < 2 ? 1 : 2, raw.get(i).getSchemaVersion());
        }

        // Cold rebuild from a directory holding only the frozen sample as events.jsonl.
        Path storeDir = Files.createTempDirectory("ai4j-golden-history-");
        Path eventsFile = storeDir.resolve("events.jsonl");
        Files.write(eventsFile, fixtureBytes);
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(storeDir)
                .harnessId("golden-history")
                .build());
        try {
            List<HarnessEventRecord> read = store.listEventsSince(0L, 100);
            Assert.assertEquals(4, read.size());
            for (HarnessEventRecord event : read) {
                Assert.assertEquals(HarnessEventRecord.CURRENT_SCHEMA_VERSION, event.getSchemaVersion());
            }
            int rebuilt = store.rebuildEntitiesFromEvents();
            Assert.assertTrue("cold rebuild must project golden entities", rebuilt >= 3);
            CursorPage<HarnessEntityRecord> taskPage = store.listEntitiesPage("TASK", "ACTIVE", null, 10);
            Assert.assertEquals(1, taskPage.size());
            Assert.assertEquals("task-golden-1", taskPage.getItems().get(0).getEntityId());
            Assert.assertEquals("Frozen legacy task", taskPage.getItems().get(0).decode(TaskRecord.class).getTitle());
            Assert.assertNotNull(store.listEntitiesPage("FACT", "VALID", null, 10).getItems().get(0));
            Assert.assertEquals("dec-golden-1",
                    store.listEntitiesPage("DECISION", "SUPERSEDED", null, 10).getItems().get(0).getEntityId());
        } finally {
            store.close();
        }
        // Physical historical sample bytes must be untouched by read/rebuild.
        Assert.assertEquals(fixtureSha, HarnessDigests.sha256Hex(Files.readAllBytes(eventsFile)));
        Assert.assertEquals(fixtureSha, HarnessDigests.sha256Hex(readResource(FIXTURE_RESOURCE)));
    }

    @Test
    public void legacyMultiEventSameEntityColdRebuildIncrementsEntityVersion() throws Exception {
        Path storeDir = Files.createTempDirectory("ai4j-golden-multi-event-");
        StringBuilder jsonl = new StringBuilder();
        jsonl.append("{\"sequence\":1,\"type\":\"task.created\",\"entityId\":\"task-legacy-multi\",")
                .append("\"actorId\":\"human:legacy\",\"recordedAtEpochMs\":1700000010000,")
                .append("\"payload\":{\"taskId\":\"task-legacy-multi\",\"scopeKey\":\"legacy-scope\",")
                .append("\"title\":\"Legacy multi-event\",\"status\":\"PLANNED\",\"version\":1}}\n");
        jsonl.append("{\"sequence\":2,\"type\":\"task.status_updated\",\"entityId\":\"task-legacy-multi\",")
                .append("\"actorId\":\"human:legacy\",\"recordedAtEpochMs\":1700000011000,")
                .append("\"payload\":{\"status\":\"DONE\",\"version\":2}}\n");
        Path eventsFile = storeDir.resolve("events.jsonl");
        Files.write(eventsFile, jsonl.toString().getBytes(StandardCharsets.UTF_8));
        String sourceSha = HarnessDigests.sha256Hex(Files.readAllBytes(eventsFile));
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(storeDir)
                .harnessId("golden-multi-event")
                .build());
        try {
            List<HarnessEventRecord> read = store.listEventsSince(0L, 100);
            Assert.assertEquals(2, read.size());
            for (HarnessEventRecord event : read) {
                Assert.assertEquals(HarnessEventRecord.CURRENT_SCHEMA_VERSION, event.getSchemaVersion());
                Assert.assertEquals("legacy events without entityVersion must stay unpinned",
                        0L, event.getEntityVersion());
            }
            int rebuilt = store.rebuildEntitiesFromEvents();
            Assert.assertTrue("cold rebuild must project the legacy entity", rebuilt >= 1);
            CursorPage<HarnessEntityRecord> tasks = store.listEntitiesPage(
                    HarnessEntityIndex.TYPE_TASK, null, null, 10);
            Assert.assertEquals(1, tasks.size());
            HarnessEntityRecord entity = tasks.getItems().get(0);
            Assert.assertEquals("task-legacy-multi", entity.getEntityId());
            Assert.assertEquals("two legacy events for one entity must project versions 1 then 2",
                    2L, entity.getEntityVersion());
            Assert.assertEquals("DONE", entity.getStatus());
            Assert.assertEquals("Legacy multi-event", entity.decode(TaskRecord.class).getTitle());
        } finally {
            store.close();
        }
        Assert.assertEquals("physical legacy sample must stay untouched",
                sourceSha, HarnessDigests.sha256Hex(Files.readAllBytes(eventsFile)));
    }

    @Test
    public void newWritesPersistCurrentSchemaVersionAndLegacyRowsUpcastOnRead() throws Exception {
        Path storeDir = Files.createTempDirectory("ai4j-event-version-file-");
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(storeDir)
                .harnessId("versioned-file")
                .build());
        try {
            store.appendEventAndProject(HarnessEventRecord.builder()
                    .entityType("TASK").entityId("task-v2").eventType("task.created")
                    .expectedVersion(0L).writerEpoch(0L).actor("human:owner")
                    .timestampEpochMs(2000L).payloadJson("{\"status\":\"PLANNED\",\"title\":\"V2\"}").build());
            String rawLine = nonBlankLines(Files.readAllBytes(storeDir.resolve("events.jsonl"))).get(0);
            Assert.assertTrue("new physical event must carry schemaVersion 2: " + rawLine,
                    rawLine.contains("\"schemaVersion\":2"));
            Assert.assertEquals(2, store.listEventsSince(0L, 10).get(0).getSchemaVersion());
        } finally {
            store.close();
        }

        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:event_version_" + System.nanoTime() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        JdbcHarnessStore jdbc = new JdbcHarnessStore(ds, "versioned-jdbc");
        try {
            jdbc.appendEventAndProject(HarnessEventRecord.builder()
                    .entityType("TASK").entityId("task-jdbc").eventType("task.created")
                    .expectedVersion(0L).writerEpoch(0L).actor("human:owner")
                    .timestampEpochMs(3000L).payloadJson("{\"status\":\"PLANNED\",\"title\":\"J\"}").build());
            List<HarnessEventRecord> events = jdbc.listEventsSince(0L, 10);
            Assert.assertEquals(1, events.size());
            Assert.assertEquals(2, events.get(0).getSchemaVersion());
        } finally {
            jdbc.close();
        }
    }

    @Test
    public void chainValidatesOrderingAndComposesContiguousSteps() {
        final List<String> calls = new ArrayList<String>();
        HarnessEventUpcaster v2ToV3 = new HarnessEventUpcaster() {
            @Override
            public int fromVersion() {
                return 2;
            }

            @Override
            public int toVersion() {
                return 3;
            }

            @Override
            public HarnessEventRecord upcast(HarnessEventRecord event) {
                calls.add("v2->v3");
                Map<String, Object> payload = new LinkedHashMap<String, Object>(event.getPayload());
                payload.put("upgradedToV3", Boolean.TRUE);
                return event.toBuilder().payload(payload).build();
            }
        };
        HarnessEventUpcasterChain chain = HarnessEventUpcasterChain.of(Arrays.<HarnessEventUpcaster>asList(
                v2ToV3, new HarnessEventUpcasterChain.LegacyEventV1ToV2Upcaster()));
        Assert.assertEquals(3, chain.targetVersion());
        Assert.assertEquals(1, chain.upcasters().get(0).fromVersion());
        Assert.assertEquals(2, chain.upcasters().get(1).fromVersion());

        HarnessEventRecord legacy = new HarnessEventRecord(1L, "task.created", "task-1", "human:a", 1000L,
                Collections.<String, Object>singletonMap("title", "Legacy"));
        HarnessEventRecord once = chain.upcast(legacy);
        Assert.assertEquals(3, once.getSchemaVersion());
        Assert.assertEquals(Boolean.TRUE, once.getPayload().get("upgradedToV3"));
        Assert.assertEquals(1, calls.size());
        HarnessEventRecord twice = chain.upcast(once);
        Assert.assertEquals(once, twice);
        Assert.assertEquals("upcasting a v3 record must not re-run or mutate", 1, calls.size());

        final HarnessEventUpcaster gap = new HarnessEventUpcaster() {
            @Override
            public int fromVersion() {
                return 4;
            }

            @Override
            public int toVersion() {
                return 5;
            }

            @Override
            public HarnessEventRecord upcast(HarnessEventRecord event) {
                return event;
            }
        };
        try {
            HarnessEventUpcasterChain.of(Arrays.<HarnessEventUpcaster>asList(v2ToV3, gap));
            Assert.fail("non-contiguous chain must be rejected");
        } catch (HarnessValidationException expected) {
            Assert.assertTrue(expected.getMessage().contains("non-contiguous"));
        }
        HarnessEventUpcasterChain sorting = HarnessEventUpcasterChain.of(Arrays.<HarnessEventUpcaster>asList(
                v2ToV3, new HarnessEventUpcasterChain.LegacyEventV1ToV2Upcaster()));
        Assert.assertEquals(1, sorting.upcasters().get(0).fromVersion());
    }

    @Test
    public void archiveRestoreUpcastsLegacyBundleWithoutRewritingSourceBytes() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:archive_upcast_" + System.nanoTime() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        Path blobDir = Files.createTempDirectory("ai4j-archive-upcast-blobs-");
        try (JdbcHarnessStore store = new JdbcHarnessStore(ds, "h-golden-archive");
             LocalHarnessBlobStore blobStore = new LocalHarnessBlobStore(blobDir)) {
            String tenantId = TenantContext.DEFAULT_TENANT_ID;
            String harnessId = "h-golden-archive";
            Map<String, Object> entity = new LinkedHashMap<String, Object>();
            entity.put("entityType", "TASK");
            entity.put("entityId", "task-arch-1");
            entity.put("entityVersion", 1L);
            entity.put("status", "DONE");
            entity.put("updatedAtEpochMs", 1700000001000L);
            entity.put("payloadJson", "{\"taskId\":\"task-arch-1\",\"scopeKey\":\"s\",\"title\":\"Archived\",\"status\":\"DONE\"}");
            Map<String, Object> legacyEvent = new LinkedHashMap<String, Object>();
            legacyEvent.put("sequence", 1L);
            legacyEvent.put("type", "task.created");
            legacyEvent.put("entityId", "task-arch-1");
            legacyEvent.put("actorId", "human:legacy");
            legacyEvent.put("recordedAtEpochMs", 1700000001000L);
            legacyEvent.put("payload", Collections.<String, Object>singletonMap("title", "Archived"));
            StringBuilder jsonl = new StringBuilder();
            Map<String, Object> entityEnvelope = new LinkedHashMap<String, Object>();
            entityEnvelope.put("recordType", "ENTITY");
            entityEnvelope.put("data", entity);
            jsonl.append(HarnessJson.toJson(entityEnvelope)).append('\n');
            Map<String, Object> eventEnvelope = new LinkedHashMap<String, Object>();
            eventEnvelope.put("recordType", "EVENT");
            eventEnvelope.put("data", legacyEvent);
            jsonl.append(HarnessJson.toJson(eventEnvelope)).append('\n');
            byte[] bundleBytes = jsonl.toString().getBytes(StandardCharsets.UTF_8);
            HarnessBlobRecord bundleBlob = blobStore.put(tenantId, harnessId, bundleBytes,
                    "application/x-ndjson", "ARCHIVE_BUNDLE", "bundle", "human:owner", null);
            ArchiveManifest manifest = ArchiveManifest.builder()
                    .manifestId("manifest-golden-1").tenantId(tenantId).harnessId(harnessId)
                    .createdAtEpochMs(1700000002000L).bundleSha256(bundleBlob.getSha256())
                    .bundleStorageKey(bundleBlob.getStorageKey()).bundleSizeBytes(bundleBytes.length)
                    .entityCount(1).eventCount(1).relationCount(0)
                    .eventSeqs(Collections.singletonList(1L))
                    .entities(Collections.singletonList(ArchiveManifest.ArchivedEntityRef.builder()
                            .entityType("TASK").entityId("task-arch-1").status("DONE")
                            .entityVersion(1L).updatedAtEpochMs(1700000001000L).build()))
                    .build();
            byte[] manifestBytes = HarnessJson.toJson(manifest).getBytes(StandardCharsets.UTF_8);
            HarnessBlobRecord manifestBlob = blobStore.put(tenantId, harnessId, manifestBytes,
                    "application/json", "ARCHIVE_MANIFEST", "manifest", "human:owner", null);
            String sourceBundleSha = HarnessDigests.sha256Hex(bundleBytes);

            HarnessColdArchiveService archiver = new HarnessColdArchiveService(
                    store, new JdbcHarnessWatermarkStore(store), blobStore, null);
            ArchiveRestoreResult restored = archiver.restore(manifestBlob.getSha256());
            Assert.assertEquals(1, restored.getRestoredEvents());
            Assert.assertEquals(1, restored.getRestoredEntities());

            List<HarnessEventRecord> events = store.listEventsSince(0L, 10);
            Assert.assertEquals(1, events.size());
            Assert.assertEquals(HarnessEventRecord.CURRENT_SCHEMA_VERSION, events.get(0).getSchemaVersion());
            Assert.assertEquals("TASK", events.get(0).getEntityType());
            Assert.assertEquals("task.created", events.get(0).getEventType());
            Assert.assertEquals("human:legacy", events.get(0).getActor());

            // Source archive blob bytes stay byte-identical after restore.
            Assert.assertEquals(sourceBundleSha,
                    HarnessDigests.sha256Hex(blobStore.get(tenantId, harnessId, bundleBlob.getSha256())));
            Assert.assertEquals(sourceBundleSha, HarnessDigests.sha256Hex(bundleBytes));
        }
    }

    private static byte[] readResource(String resource) throws Exception {
        InputStream in = HarnessEventUpcasterGoldenHistoryTest.class.getResourceAsStream(resource);
        Assert.assertNotNull("missing test resource " + resource, in);
        try (InputStream stream = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = stream.read(buffer)) >= 0) {
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static List<String> nonBlankLines(byte[] bytes) {
        List<String> lines = new ArrayList<String>();
        for (String line : new String(bytes, StandardCharsets.UTF_8).split("\\r?\\n")) {
            if (!line.trim().isEmpty()) {
                lines.add(line.trim());
            }
        }
        return lines;
    }
}
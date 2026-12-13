package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end real-HTTP verification of {@code POST /harness/conflict/resolve}
 * against {@link Ai4jHttpDaemonServer} (F1): covers {@code merge-fields} with
 * {@code fieldDecisions}, {@code keep-local}, {@code adopt-remote} (including
 * {@code accepted_syncing}), and structured 400/401/404/409 error handling.
 */
public class HarnessConflictRoutesHttpTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void postHarnessConflictResolveWorksEndToEndOverHttp() throws Exception {
        Path ws = tmp.newFolder("ws-conflict-http").toPath();
        Path daemonFile = tmp.newFolder("daemon-conflict-home").toPath().resolve("daemon.json");
        Path edgeStateDir = tmp.newFolder("edge-conflict-state").toPath();
        String token = "conflict-bearer-token-99";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        FleetEdgeWorkerRunner edgeRunner = new FleetEdgeWorkerRunner(
                "http://center.local", "edge-http-1", "Edge HTTP 1", Collections.<String>emptyList(),
                50L, 60_000L, 5_000L, 1, edgeStateDir, 50L, 500L,
                new FleetEdgeWorkerRunner.EdgeCenterClient() {
                    @Override public boolean ensureReady() { return true; }
                    @Override public List<ExecutionRecord> claimExecutions(String n, String w, List<String> t, int m, long l, int p) { return Collections.emptyList(); }
                    @Override public void heartbeat(String n, String e, String l, long f, long d, int p) {}
                    @Override public void reportOutcome(String n, String k, HarnessExecutionOutcome o, int p) {}
                    @Override public void close() {}
                },
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(ExecutionRecord e, FleetEdgeWorkerRunner.ExecutionContext c) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput("ok", "ok", null);
                    }
                },
                System::currentTimeMillis);
        try {
            daemon.setFleetEdgeRunner(edgeRunner);
            daemon.start();

            // Create a real task via daemon HTTP routes and block it on conflict
            HttpResult createdResp = post(daemon.getUrl() + "/harness/task/create", token, ws,
                    "{\"taskId\":\"task-c1\",\"title\":\"Initial Title\",\"goal\":\"Initial Goal\"}");
            assertEquals(200, createdResp.status);
            HttpResult blockedResp = post(daemon.getUrl() + "/harness/task/transition", token, ws,
                    "{\"taskId\":\"task-c1\",\"status\":\"BLOCKED\",\"reason\":\"EPOCH_FENCED conflict\"}");
            assertEquals(200, blockedResp.status);

            // Persist a 3-way field conflict under workspace .ai4j/harness/conflicts/
            EdgeFencingConflictSupport.ConflictStore wsStore =
                    new EdgeFencingConflictSupport.ConflictStore(ws.resolve(".ai4j").resolve("harness"));
            Map<String, Object> fieldConflict = new LinkedHashMap<String, Object>();
            fieldConflict.put("field", "description");
            fieldConflict.put("baseValue", "Base description");
            fieldConflict.put("localValue", "Local description");
            fieldConflict.put("remoteValue", "Remote description");
            wsStore.record(EdgeFencingConflictSupport.EdgeSyncConflictRecord.builder()
                    .conflictId("conf-merge-1")
                    .code("FIELD_CONFLICT")
                    .taskId("task-c1")
                    .localBranch("feature/c1-local")
                    .remoteBranch("origin/main")
                    .localWorkPreserved(true)
                    .fieldConflicts(Collections.singletonList(fieldConflict))
                    .status(EdgeFencingConflictSupport.STATUS_PENDING)
                    .occurredAtEpochMs(System.currentTimeMillis())
                    .build());

            // Persist two takeover conflicts in the attached edge runner's ConflictStore
            edgeRunner.getConflictStore().record(EdgeFencingConflictSupport.EdgeSyncConflictRecord.builder()
                    .conflictId("conf-keep-local-1")
                    .code("EPOCH_FENCED")
                    .taskId("task-c1")
                    .localBranch("feature/c1-local")
                    .takenOverByNodeId("edge-backup")
                    .staleLeaseEpoch(2L)
                    .currentLeaseEpoch(3L)
                    .localWorkPreserved(true)
                    .status(EdgeFencingConflictSupport.STATUS_PENDING)
                    .occurredAtEpochMs(System.currentTimeMillis())
                    .build());
            edgeRunner.getConflictStore().record(EdgeFencingConflictSupport.EdgeSyncConflictRecord.builder()
                    .conflictId("conf-adopt-remote-1")
                    .code("EPOCH_FENCED")
                    .taskId("task-c1")
                    .localBranch("feature/c1-local")
                    .remoteBranch("origin/main")
                    .fieldConflicts(Collections.singletonList(fieldConflict))
                    .localWorkPreserved(true)
                    .status(EdgeFencingConflictSupport.STATUS_PENDING)
                    .occurredAtEpochMs(System.currentTimeMillis())
                    .build());

            // 1. Unauthenticated -> 401
            assertEquals(401, post(daemon.getUrl() + "/harness/conflict/resolve", null, ws, "{}").status);

            // 2. Validation errors -> 400
            HttpResult badNoId = post(daemon.getUrl() + "/harness/conflict/resolve", token, ws, "{\"strategy\":\"keep-local\"}");
            assertEquals(400, badNoId.status);
            assertFalse(CliJson.parseObject(badNoId.body).path("resolved").asBoolean());

            HttpResult badStrategy = post(daemon.getUrl() + "/harness/conflict/resolve", token, ws,
                    "{\"conflictId\":\"conf-merge-1\",\"strategy\":\"unknown-op\"}");
            assertEquals(400, badStrategy.status);

            HttpResult badMissingFields = post(daemon.getUrl() + "/harness/conflict/resolve", token, ws,
                    "{\"conflictId\":\"conf-merge-1\",\"resolution\":\"merge-fields\",\"fieldDecisions\":{}}");
            assertEquals(400, badMissingFields.status);

            // 3. Unknown conflictId -> 404
            HttpResult missing = post(daemon.getUrl() + "/harness/conflict/resolve", token, ws,
                    "{\"conflictId\":\"conf-does-not-exist\",\"strategy\":\"keep-local\"}");
            assertEquals(404, missing.status);
            ObjectNode missingJson = CliJson.parseObject(missing.body);
            assertFalse(missingJson.path("resolved").asBoolean());
            assertEquals("CONFLICT_NOT_FOUND", missingJson.path("errorCode").asText());

            // 4. merge-fields with Desktop payload shape (`resolution` + `fieldDecisions`) -> 200 resolved + durable task update
            String mergeBody = "{\"conflictId\":\"conf-merge-1\",\"resolution\":\"merge-fields\",\"taskId\":\"task-c1\","
                    + "\"fieldDecisions\":{\"description\":{\"choice\":\"remote\",\"value\":\"Remote description\"},"
                    + "\"title\":{\"choice\":\"custom\",\"value\":\"Merged W09 Title\"}}}";
            HttpResult merged = post(daemon.getUrl() + "/harness/conflict/resolve", token, ws, mergeBody);
            assertEquals(200, merged.status);
            ObjectNode mergedJson = CliJson.parseObject(merged.body);
            assertTrue(mergedJson.path("resolved").asBoolean());
            assertEquals("resolved", mergedJson.path("status").asText());
            assertEquals("merge-fields", mergedJson.path("strategy").asText());
            assertEquals("Remote description", mergedJson.path("appliedFields").path("description").asText());
            assertEquals("Merged W09 Title", mergedJson.path("appliedFields").path("title").asText());

            // Verify durable task update both via real HTTP GET /harness/overview and on-disk state.json
            HttpResult overview = get(daemon.getUrl() + "/harness/overview", token, ws);
            assertEquals(200, overview.status);
            JsonNode taskNode = null;
            for (JsonNode n : CliJson.parseObject(overview.body).path("tasks")) {
                if ("task-c1".equals(n.path("taskId").asText())) {
                    taskNode = n;
                    break;
                }
            }
            assertTrue("Updated task must appear in /harness/overview", taskNode != null);
            assertEquals("Merged W09 Title", taskNode.path("title").asText());
            assertEquals("ACTIVE", taskNode.path("status").asText());

            try (LocalSqliteStoreBootstrap.BootstrapResult boot = LocalSqliteStoreBootstrap.openForWorkspace(ws);
                 io.github.lnyocly.ai4j.harness.HarnessCommandGateway reloadedGw =
                         new io.github.lnyocly.ai4j.harness.HarnessCommandGateway(boot.harnessStore())) {
                TaskRecord updatedTask = reloadedGw.getTask("task-c1");
                assertEquals("Merged W09 Title", updatedTask.getTitle());
                assertEquals("Remote description", updatedTask.getMetadata().get("description"));
                assertEquals(TaskStatus.ACTIVE, updatedTask.getStatus());
                assertNull(updatedTask.getBlockedReason());
            }

            // Persisted conflict file on disk transitioned to RESOLVED; duplicate resolution returns 409
            EdgeFencingConflictSupport.ConflictStore reloadedWsStore =
                    new EdgeFencingConflictSupport.ConflictStore(ws.resolve(".ai4j").resolve("harness"));
            assertEquals(EdgeFencingConflictSupport.STATUS_RESOLVED, reloadedWsStore.find("conf-merge-1").getStatus());
            HttpResult dupMerge = post(daemon.getUrl() + "/harness/conflict/resolve", token, ws, mergeBody);
            assertEquals(409, dupMerge.status);
            assertEquals("CONFLICT_ALREADY_RESOLVED", CliJson.parseObject(dupMerge.body).path("errorCode").asText());

            // 5. keep-local against attached edgeRunner conflict store -> 200 resolved
            HttpResult kept = post(daemon.getUrl() + "/harness/conflict/resolve", token, ws,
                    "{\"conflictId\":\"conf-keep-local-1\",\"strategy\":\"keep-local\",\"reason\":\"Keep laptop work\"}");
            assertEquals(200, kept.status);
            ObjectNode keptJson = CliJson.parseObject(kept.body);
            assertTrue(keptJson.path("resolved").asBoolean());
            assertEquals("resolved", keptJson.path("status").asText());
            assertEquals("keep-local", keptJson.path("strategy").asText());
            assertTrue(keptJson.path("localWorkPreserved").asBoolean());
            assertEquals(EdgeFencingConflictSupport.STATUS_RESOLVED,
                    edgeRunner.getConflictStore().find("conf-keep-local-1").getStatus());

            // 6. adopt-remote with lagging projectedEventSeq=0 -> 200 accepted_syncing, then caught-up -> resolved
            HttpResult syncing = post(daemon.getUrl() + "/harness/conflict/resolve", token, ws,
                    "{\"conflictId\":\"conf-adopt-remote-1\",\"strategy\":\"adopt-remote\",\"projectedEventSeq\":0}");
            assertEquals(200, syncing.status);
            ObjectNode syncingJson = CliJson.parseObject(syncing.body);
            assertFalse(syncingJson.path("resolved").asBoolean());
            assertEquals("accepted_syncing", syncingJson.path("status").asText());
            assertTrue(syncingJson.path("acceptedSyncing").asBoolean());
            long acceptedSeq = syncingJson.path("acceptedEventSeq").asLong();
            assertTrue(acceptedSeq > 0L);
            assertEquals(EdgeFencingConflictSupport.STATUS_ACCEPTED_SYNCING,
                    edgeRunner.getConflictStore().find("conf-adopt-remote-1").getStatus());

            HttpResult settled = post(daemon.getUrl() + "/harness/conflict/resolve", token, ws,
                    "{\"conflictId\":\"conf-adopt-remote-1\",\"strategy\":\"adopt-remote\",\"projectedEventSeq\":" + (acceptedSeq + 10L) + "}");
            assertEquals(200, settled.status);
            ObjectNode settledJson = CliJson.parseObject(settled.body);
            assertTrue(settledJson.path("resolved").asBoolean());
            assertEquals("resolved", settledJson.path("status").asText());
            assertEquals(0, edgeRunner.getConflictStore().pendingCount());
        } finally {
            edgeRunner.close();
            daemon.close();
        }
    }

    private static HttpResult get(String urlStr, String bearerToken, Path workspace) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if (workspace != null) {
            conn.setRequestProperty("X-Ai4j-Workspace", workspace.toString());
        }
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        return new HttpResult(status, readStream(stream));
    }

    private static HttpResult post(String urlStr, String bearerToken, Path workspace, String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if (workspace != null) {
            conn.setRequestProperty("X-Ai4j-Workspace", workspace.toString());
        }
        byte[] bytes = jsonBody == null ? new byte[0] : jsonBody.getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(bytes);
        }
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = readStream(stream);
        return new HttpResult(status, body);
    }

    private static String readStream(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}

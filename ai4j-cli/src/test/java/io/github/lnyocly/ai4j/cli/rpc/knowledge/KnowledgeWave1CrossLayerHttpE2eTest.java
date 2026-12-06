package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.Ai4jHttpDaemonServer;
import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.LoadedDocument;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Wave 1 Capstone (W1-6) cross-layer live HTTP integration test against a real
 * {@link Ai4jHttpDaemonServer} on an ephemeral {@code 127.0.0.1:0} port with two isolated
 * workspaces A &amp; B, zero external API keys, and pure Java 8 {@link HttpURLConnection}.
 *
 * <p>Verifies end-to-end:
 * <ol>
 *   <li>Creating/saving a {@code PERSONAL} dataset in Workspace A survives switching to Workspace B
 *       and back to Workspace A with zero clobbering and live BM25F recall;</li>
 *   <li>Same-name {@code WORKSPACE}-scoped datasets in Workspace A vs Workspace B have strictly
 *       isolated Wiki pages and Eval datasets (including delete isolation);</li>
 *   <li>Shadow rebuild preserves document media assets and serves them via HTTP {@code 200} with
 *       {@code Access-Control-Allow-Origin} CORS header;</li>
 *   <li>{@code POST /knowledge/paths/inspect} accurately classifies Obsidian vault dirs, plain dirs,
 *       supported {@code .md} files, missing paths, and unsupported extensions, and
 *       {@code POST /knowledge/datasets/{id}/documents/upload} accepts {@code localFilePath} cleanly
 *       while rejecting missing/unsupported/conflicting payloads.</li>
 * </ol>
 */
public class KnowledgeWave1CrossLayerHttpE2eTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private String previousUserHome;
    private String previousKnowledgeHome;

    @Before
    public void isolateEnvironment() throws Exception {
        previousUserHome = System.getProperty("user.home");
        previousKnowledgeHome = System.getProperty("ai4j.knowledge.home");
        System.setProperty("user.home", temp.newFolder("w1-e2e-user-home").toPath().toString());
        System.setProperty("ai4j.knowledge.home", temp.newFolder("w1-e2e-kb-home").toPath().toString());
    }

    @After
    public void restoreEnvironment() {
        if (previousKnowledgeHome == null) {
            System.clearProperty("ai4j.knowledge.home");
        } else {
            System.setProperty("ai4j.knowledge.home", previousKnowledgeHome);
        }
        if (previousUserHome != null) {
            System.setProperty("user.home", previousUserHome);
        }
    }

    @Test
    public void testMultiWorkspacePersonalSurvivalWikiEvalIsolationShadowMediaAndPathInspect() throws Exception {
        Path kbHome = java.nio.file.Paths.get(System.getProperty("ai4j.knowledge.home"));
        Path wsA = temp.newFolder("w1-workspace-a").toPath();
        Path wsB = temp.newFolder("w1-workspace-b").toPath();
        String token = "w1-capstone-http-token";
        String origin = "http://localhost:5173";

        // Prepare real local filesystem fixtures for paths/inspect and localFilePath upload
        Path obsidianVault = temp.newFolder("obsidian-vault-dir").toPath();
        Files.createDirectories(obsidianVault.resolve(".obsidian"));
        Path normalDir = temp.newFolder("plain-docs-dir").toPath();
        Path localMd = temp.newFile("wave1-local-drop.md").toPath();
        Files.write(localMd,
                "# Wave 1 Local Drop Guide\n\nLoopback localFilePath ingestion indexes markdown without base64 bloat.\n"
                        .getBytes(StandardCharsets.UTF_8));
        Path unsupportedExe = temp.newFile("unsupported-tool.exe").toPath();
        Files.write(unsupportedExe, new byte[]{0x4D, 0x5A, 0x00, 0x02, 0x03});
        Path missingPath = wsA.resolve("does-not-exist-w1.md");

        try (Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, wsA,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null,
                ApprovalMode.SAFE, true, false, true, null)) {
            daemon.start();
            String baseUrl = daemon.getUrl();

            // ------------------------------------------------------------------
            // (a) PERSONAL dataset created in Workspace A survives A -> B -> A
            // ------------------------------------------------------------------
            HttpResult createPersonal = request(
                    baseUrl + "/knowledge/datasets", "POST", token, wsA, null,
                    "{\"id\":\"personal-notes\",\"name\":\"Personal Shared Notes\",\"scope\":\"PERSONAL\"}");
            assertEquals(201, createPersonal.status);

            HttpResult uploadPersonalA = request(
                    baseUrl + "/knowledge/datasets/personal-notes/documents/upload", "POST", token, wsA, null,
                    "{\"documentId\":\"note-alpha\",\"fileName\":\"alpha.md\",\"title\":\"Alpha Note\","
                            + "\"content\":\"# Alpha\\n\\nWave 1 personal circuit breaker cooldown is 30 seconds.\"}");
            assertEquals(200, uploadPersonalA.status);

            // Switch to Workspace B: verify PERSONAL dataset is visible, save WS-B dataset + write into PERSONAL
            HttpResult listInB = request(baseUrl + "/knowledge/datasets", "GET", token, wsB, null, null);
            assertEquals(200, listInB.status);
            assertTrue("Workspace B must observe Workspace A's PERSONAL dataset",
                    listInB.bodyText().contains("\"personal-notes\""));

            HttpResult createWsBOnly = request(
                    baseUrl + "/knowledge/datasets", "POST", token, wsB, null,
                    "{\"id\":\"ws-b-only\",\"name\":\"Workspace B Private\",\"scope\":\"WORKSPACE\"}");
            assertEquals(201, createWsBOnly.status);

            HttpResult uploadPersonalB = request(
                    baseUrl + "/knowledge/datasets/personal-notes/documents/upload", "POST", token, wsB, null,
                    "{\"documentId\":\"note-beta\",\"fileName\":\"beta.md\",\"title\":\"Beta Note\","
                            + "\"content\":\"# Beta\\n\\nWorkspace B added secondary failover notes.\"}");
            assertEquals(200, uploadPersonalB.status);

            // Switch back to Workspace A: PERSONAL dataset survives zero-clobber & reflects 2 docs; ws-b-only stays hidden
            HttpResult listBackInA = request(baseUrl + "/knowledge/datasets", "GET", token, wsA, null, null);
            assertEquals(200, listBackInA.status);
            assertTrue("PERSONAL dataset must survive switch A -> B -> A without clobbering",
                    listBackInA.bodyText().contains("\"personal-notes\""));
            assertFalse("Workspace B private dataset must not leak into Workspace A",
                    listBackInA.bodyText().contains("\"ws-b-only\""));

            HttpResult personalDetailA = request(
                    baseUrl + "/knowledge/datasets/personal-notes", "GET", token, wsA, null, null);
            assertEquals(200, personalDetailA.status);
            assertEquals(2, CliJson.parseObject(personalDetailA.bodyText()).path("documentCount").asInt());

            HttpResult bm25SearchA = request(
                    baseUrl + "/knowledge/search", "POST", token, wsA, null,
                    "{\"query\":\"secondary failover notes\",\"datasetIds\":[\"personal-notes\"]}");
            assertEquals(200, bm25SearchA.status);
            assertTrue("Local BM25F search in A must recall doc added from B",
                    bm25SearchA.bodyText().contains("note-beta"));

            // ------------------------------------------------------------------
            // (b) Same-name WORKSPACE datasets in A vs B isolate Wiki & Eval
            // ------------------------------------------------------------------
            HttpResult createTeamA = request(
                    baseUrl + "/knowledge/datasets", "POST", token, wsA, null,
                    "{\"id\":\"team-handbook\",\"name\":\"Team Handbook\",\"scope\":\"WORKSPACE\"}");
            assertEquals(201, createTeamA.status);
            HttpResult createTeamB = request(
                    baseUrl + "/knowledge/datasets", "POST", token, wsB, null,
                    "{\"id\":\"team-handbook\",\"name\":\"Team Handbook\",\"scope\":\"WORKSPACE\"}");
            assertEquals(201, createTeamB.status);

            assertEquals(200, request(
                    baseUrl + "/knowledge/datasets/team-handbook/documents/upload", "POST", token, wsA, null,
                    "{\"documentId\":\"doc-handbook\",\"fileName\":\"handbook.md\",\"title\":\"Handbook A\","
                            + "\"content\":\"# Workspace A Handbook\\n\\nAlpha SLA latency budget is 120ms.\"}").status);
            assertEquals(200, request(
                    baseUrl + "/knowledge/datasets/team-handbook/documents/upload", "POST", token, wsB, null,
                    "{\"documentId\":\"doc-handbook\",\"fileName\":\"handbook.md\",\"title\":\"Handbook B\","
                            + "\"content\":\"# Workspace B Handbook\\n\\nBeta SLA latency budget is 450ms.\"}").status);

            // Distinct Wiki pages under the exact same datasetId & slug across A vs B
            assertEquals(200, request(
                    baseUrl + "/knowledge/datasets/team-handbook/wiki/pages/sla-policy", "PUT", token, wsA, null,
                    "{\"title\":\"Alpha SLA Policy\",\"markdownBody\":\"Alpha-only SLA policy (120ms).\"}").status);
            assertEquals(200, request(
                    baseUrl + "/knowledge/datasets/team-handbook/wiki/pages/sla-policy", "PUT", token, wsB, null,
                    "{\"title\":\"Beta SLA Policy\",\"markdownBody\":\"Beta-only SLA policy (450ms).\"}").status);

            // Distinct Eval datasets under the exact same datasetId across A vs B
            assertEquals(200, request(
                    baseUrl + "/knowledge/datasets/team-handbook/eval-dataset", "PUT", token, wsA, null,
                    "{\"name\":\"Alpha Golden Eval\",\"version\":\"1.0\","
                            + "\"cases\":[{\"caseId\":\"a1\",\"query\":\"Alpha latency budget?\",\"mustContain\":[\"120ms\"]}]}").status);
            assertEquals(200, request(
                    baseUrl + "/knowledge/datasets/team-handbook/eval-dataset", "PUT", token, wsB, null,
                    "{\"name\":\"Beta Golden Eval\",\"version\":\"1.0\","
                            + "\"cases\":[{\"caseId\":\"b1\",\"query\":\"Beta latency budget?\",\"mustContain\":[\"450ms\"]}]}").status);

            HttpResult wikiPageA = request(
                    baseUrl + "/knowledge/datasets/team-handbook/wiki/pages/sla-policy", "GET", token, wsA, null, null);
            HttpResult wikiPageB = request(
                    baseUrl + "/knowledge/datasets/team-handbook/wiki/pages/sla-policy", "GET", token, wsB, null, null);
            assertEquals(200, wikiPageA.status);
            assertEquals(200, wikiPageB.status);
            assertTrue(wikiPageA.bodyText().contains("Alpha-only SLA policy (120ms)"));
            assertFalse(wikiPageA.bodyText().contains("Beta-only SLA policy"));
            assertTrue(wikiPageB.bodyText().contains("Beta-only SLA policy (450ms)"));
            assertFalse(wikiPageB.bodyText().contains("Alpha-only SLA policy"));

            HttpResult evalA = request(
                    baseUrl + "/knowledge/datasets/team-handbook/eval-dataset", "GET", token, wsA, null, null);
            HttpResult evalB = request(
                    baseUrl + "/knowledge/datasets/team-handbook/eval-dataset", "GET", token, wsB, null, null);
            assertEquals(200, evalA.status);
            assertEquals(200, evalB.status);
            assertEquals("Alpha Golden Eval", CliJson.parseObject(evalA.bodyText()).path("name").asText());
            assertEquals("Beta Golden Eval", CliJson.parseObject(evalB.bodyText()).path("name").asText());

            // Deleting team-handbook in Workspace A MUST NOT affect Workspace B's Wiki or Eval
            HttpResult deleteTeamA = request(
                    baseUrl + "/knowledge/datasets/team-handbook", "DELETE", token, wsA, null, null);
            assertEquals(200, deleteTeamA.status);

            HttpResult wikiPageBAfterDeleteA = request(
                    baseUrl + "/knowledge/datasets/team-handbook/wiki/pages/sla-policy", "GET", token, wsB, null, null);
            assertEquals(200, wikiPageBAfterDeleteA.status);
            assertTrue("Deleting Workspace A dataset must preserve Workspace B Wiki page",
                    wikiPageBAfterDeleteA.bodyText().contains("Beta-only SLA policy (450ms)"));

            HttpResult evalBAfterDeleteA = request(
                    baseUrl + "/knowledge/datasets/team-handbook/eval-dataset", "GET", token, wsB, null, null);
            assertEquals(200, evalBAfterDeleteA.status);
            assertEquals("Beta Golden Eval", CliJson.parseObject(evalBAfterDeleteA.bodyText()).path("name").asText());

            // ------------------------------------------------------------------
            // (c) Shadow rebuild preserves media assets & serves HTTP 200 + CORS
            // ------------------------------------------------------------------
            assertEquals(201, request(
                    baseUrl + "/knowledge/datasets", "POST", token, wsA, null,
                    "{\"id\":\"media-shadow-ds\",\"name\":\"Media Shadow DS\",\"scope\":\"WORKSPACE\"}").status);
            assertEquals(200, request(
                    baseUrl + "/knowledge/datasets/media-shadow-ds/documents/upload", "POST", token, wsA, null,
                    "{\"documentId\":\"doc-arch\",\"fileName\":\"arch.md\",\"title\":\"Architecture\","
                            + "\"content\":\"# Architecture\\n\\nEmbedded PNG architecture figure for shadow rebuild test.\"}").status);

            assertEquals(201, request(
                    baseUrl + "/knowledge/datasets", "POST", token, wsA, null,
                    "{\"id\":\"sibling-reindex-ds\",\"name\":\"Sibling Reindex DS\",\"scope\":\"WORKSPACE\"}").status);
            assertEquals(200, request(
                    baseUrl + "/knowledge/datasets/sibling-reindex-ds/documents/upload", "POST", token, wsA, null,
                    "{\"documentId\":\"doc-sib\",\"fileName\":\"sib.md\",\"title\":\"Sibling\","
                            + "\"content\":\"# Sibling\\n\\nShadow reindex target document.\"}").status);

            // Real minimal PNG payload swapped into live mediaStore via KnowledgeExecutionEngine.shadowRebuild
            final byte[] pngBytes = new byte[]{
                    (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                    0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
                    0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
                    0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, (byte) 0xC4, (byte) 0x89
            };
            KnowledgeStorageContext wsAStorage = new KnowledgeStorageContext(kbHome, wsA);
            DocumentParserLoaderAdapter mediaEmittingLoader =
                    new DocumentParserLoaderAdapter(new DocumentParserService(wsA)) {
                        @Override
                        public LoadedDocument load(IngestionSource source) throws Exception {
                            LoadedDocument base = super.load(source);
                            MediaAsset asset = MediaAsset.builder()
                                    .assetId("arch-diagram-png")
                                    .fileName("arch-diagram.png")
                                    .kind("image")
                                    .mimeType("image/png")
                                    .caption("Wave 1 Architecture Diagram")
                                    .bytes(pngBytes)
                                    .build();
                            return base.toBuilder().assets(Collections.singletonList(asset)).build();
                        }
                    };
            KnowledgeExecutionEngine shadowEngine = new KnowledgeExecutionEngine(mediaEmittingLoader);
            KnowledgeExecutionEngine.ShadowRebuildOutcome shadowOutcome = shadowEngine.shadowRebuild(
                    wsAStorage.getWorkspaceStores(),
                    "media-shadow-ds",
                    Collections.singletonList(new KnowledgeExecutionEngine.ReindexInput(
                            RagDocument.builder()
                                    .documentId("doc-arch")
                                    .title("Architecture")
                                    .sourceName("arch.md")
                                    .build(),
                            IngestionSource.builder()
                                    .name("arch.md")
                                    .content("# Architecture\n\nEmbedded PNG architecture figure for shadow rebuild test.")
                                    .build())),
                    RagPipelineProfile.autoRouting().toBuilder()
                            .retrievalMode(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY)
                            .build(),
                    null, null, null, null, null);
            assertEquals(1, shadowOutcome.documentCount);
            assertTrue(shadowOutcome.chunkCount > 0);

            // Also execute real HTTP POST /knowledge/datasets/sibling-reindex-ds/reindex
            // to prove HTTP shadow rebuild completes and preserves media-shadow-ds's swapped PNG asset
            HttpResult httpReindex = request(
                    baseUrl + "/knowledge/datasets/sibling-reindex-ds/reindex", "POST", token, wsA, null, "{}");
            assertEquals(200, httpReindex.status);
            JsonNode reindexJson = CliJson.parseObject(httpReindex.bodyText());
            assertEquals("sibling-reindex-ds", reindexJson.path("datasetId").asText());
            assertFalse(reindexJson.path("reindexRequired").asBoolean(true));

            Map<String, String> corsHeaders = Collections.singletonMap("Origin", origin);
            HttpResult assetGet = requestWithCorsOrigin(
                    baseUrl + "/knowledge/assets/media-shadow-ds/arch-diagram-png",
                    token, wsA, corsHeaders);
            assertEquals("Media asset must remain HTTP 200 after shadow rebuild", 200, assetGet.status);
            assertArrayEquals("Served PNG bytes must match swapped shadow asset", pngBytes, assetGet.body);
            assertNotNull("Content-Type header must be present", assetGet.header("content-type"));
            assertTrue("Content-Type must be image/png",
                    assetGet.header("content-type").toLowerCase(Locale.ROOT).contains("image/png"));
            assertEquals("Binary asset endpoint must include Access-Control-Allow-Origin",
                    origin, assetGet.header("access-control-allow-origin"));

            // ------------------------------------------------------------------
            // (d) POST /knowledge/paths/inspect & localFilePath upload contracts
            // ------------------------------------------------------------------
            List<String> inspectList = Arrays.asList(
                    obsidianVault.toString(),
                    normalDir.toString(),
                    localMd.toString(),
                    missingPath.toString(),
                    unsupportedExe.toString());
            HttpResult inspectRes = request(
                    baseUrl + "/knowledge/paths/inspect", "POST", token, wsA, null,
                    CliJson.toJson(Collections.singletonMap("paths", inspectList)));
            assertEquals(200, inspectRes.status);
            JsonNode items = CliJson.parseObject(inspectRes.bodyText()).path("items");
            assertEquals(5, items.size());

            // 0: Obsidian vault dir
            assertTrue(items.get(0).path("exists").asBoolean());
            assertTrue(items.get(0).path("isDir").asBoolean());
            assertTrue(items.get(0).path("isObsidianVault").asBoolean());
            assertTrue(items.get(0).path("supported").asBoolean());

            // 1: Plain directory
            assertTrue(items.get(1).path("exists").asBoolean());
            assertTrue(items.get(1).path("isDir").asBoolean());
            assertFalse(items.get(1).path("isObsidianVault").asBoolean());
            assertTrue(items.get(1).path("supported").asBoolean());

            // 2: Supported local .md file
            assertTrue(items.get(2).path("exists").asBoolean());
            assertFalse(items.get(2).path("isDir").asBoolean());
            assertTrue(items.get(2).path("supported").asBoolean());
            assertTrue(items.get(2).path("sizeBytes").asLong() > 0L);

            // 3: Missing path
            assertFalse(items.get(3).path("exists").asBoolean());
            assertFalse(items.get(3).path("supported").asBoolean());
            assertFalse(items.get(3).path("reason").asText("").isEmpty());

            // 4: Unsupported extension
            assertTrue(items.get(4).path("exists").asBoolean());
            assertFalse(items.get(4).path("supported").asBoolean());
            assertTrue(items.get(4).path("reason").asText("").toLowerCase(Locale.ROOT).contains("unsupported"));

            // localFilePath upload: valid .md succeeds; missing / unsupported / mutually-exclusive content rejected (400)
            assertEquals(201, request(
                    baseUrl + "/knowledge/datasets", "POST", token, wsA, null,
                    "{\"id\":\"local-drop-ds\",\"name\":\"Local Drop DS\",\"scope\":\"WORKSPACE\"}").status);

            HttpResult localUploadOk = request(
                    baseUrl + "/knowledge/datasets/local-drop-ds/documents/upload", "POST", token, wsA, null,
                    "{\"localFilePath\":" + CliJson.toJson(localMd.toString()) + ",\"documentId\":\"doc-local-md\"}");
            assertEquals(200, localUploadOk.status);

            HttpResult searchLocalDrop = request(
                    baseUrl + "/knowledge/search", "POST", token, wsA, null,
                    "{\"query\":\"without base64 bloat\",\"datasetIds\":[\"local-drop-ds\"]}");
            assertEquals(200, searchLocalDrop.status);
            assertTrue("Uploaded localFilePath document must be searchable via BM25F",
                    searchLocalDrop.bodyText().contains("doc-local-md"));

            HttpResult uploadMissing = request(
                    baseUrl + "/knowledge/datasets/local-drop-ds/documents/upload", "POST", token, wsA, null,
                    "{\"localFilePath\":" + CliJson.toJson(missingPath.toString()) + "}");
            assertEquals("Missing localFilePath must be rejected with HTTP 400", 400, uploadMissing.status);

            HttpResult uploadUnsupported = request(
                    baseUrl + "/knowledge/datasets/local-drop-ds/documents/upload", "POST", token, wsA, null,
                    "{\"localFilePath\":" + CliJson.toJson(unsupportedExe.toString()) + "}");
            assertEquals("Unsupported extension localFilePath must be rejected with HTTP 400",
                    400, uploadUnsupported.status);

            HttpResult uploadConflict = request(
                    baseUrl + "/knowledge/datasets/local-drop-ds/documents/upload", "POST", token, wsA, null,
                    "{\"localFilePath\":" + CliJson.toJson(localMd.toString()) + ",\"content\":\"conflict\"}");
            assertEquals("localFilePath combined with content must be rejected with HTTP 400",
                    400, uploadConflict.status);
        }
    }

    private static final OkHttpClient CORS_HTTP = new OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(5L, TimeUnit.SECONDS)
            .readTimeout(15L, TimeUnit.SECONDS)
            .build();

    @AfterClass
    public static void shutdownCorsClient() {
        CORS_HTTP.dispatcher().executorService().shutdown();
        CORS_HTTP.connectionPool().evictAll();
    }

    /**
     * Uses OkHttp for CORS Origin verification because JDK {@link HttpURLConnection}
     * strips the restricted {@code Origin} request header by default.
     */
    private static HttpResult requestWithCorsOrigin(String urlStr,
                                                    String token,
                                                    Path workspace,
                                                    Map<String, String> extraHeaders) throws IOException {
        Request.Builder rb = new Request.Builder().url(urlStr).get();
        if (token != null) {
            rb.header(Ai4jHttpDaemonServer.HEADER_TOKEN, token);
        }
        if (workspace != null) {
            rb.header(Ai4jHttpDaemonServer.HEADER_WORKSPACE, workspace.toString());
        }
        if (extraHeaders != null) {
            for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
                rb.header(entry.getKey(), entry.getValue());
            }
        }
        try (Response resp = CORS_HTTP.newCall(rb.build()).execute()) {
            byte[] bytes = resp.body() == null ? new byte[0] : resp.body().bytes();
            Map<String, String> headers = new LinkedHashMap<String, String>();
            for (String name : resp.headers().names()) {
                headers.put(name.toLowerCase(Locale.ROOT), resp.header(name));
            }
            return new HttpResult(resp.code(), headers, bytes);
        }
    }

    private static HttpResult request(String urlStr,
                                      String method,
                                      String token,
                                      Path workspace,
                                      Map<String, String> extraHeaders,
                                      String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection(Proxy.NO_PROXY);
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(20000);
            if (token != null) {
                conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_TOKEN, token);
            }
            if (workspace != null) {
                conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_WORKSPACE, workspace.toString());
            }
            if (extraHeaders != null) {
                for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
                    conn.setRequestProperty(entry.getKey(), entry.getValue());
                }
            }
            if (jsonBody != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payload);
                }
            } else if ("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method)) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(0);
            }
            int status = conn.getResponseCode();
            InputStream in = status >= 200 && status < 400 ? conn.getInputStream() : conn.getErrorStream();
            byte[] bodyBytes = readBytes(in);
            Map<String, String> headers = new LinkedHashMap<String, String>();
            for (Map.Entry<String, List<String>> h : conn.getHeaderFields().entrySet()) {
                if (h.getKey() != null && h.getValue() != null && !h.getValue().isEmpty()) {
                    headers.put(h.getKey().toLowerCase(Locale.ROOT), h.getValue().get(0));
                }
            }
            return new HttpResult(status, headers, bodyBytes);
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] readBytes(InputStream in) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = stream.read(buf)) >= 0) {
                if (n > 0) {
                    out.write(buf, 0, n);
                }
            }
            return out.toByteArray();
        }
    }

    private static final class HttpResult {
        final int status;
        final Map<String, String> headers;
        final byte[] body;

        HttpResult(int status, Map<String, String> headers, byte[] body) {
            this.status = status;
            this.headers = headers;
            this.body = body;
        }

        String bodyText() {
            return new String(body, StandardCharsets.UTF_8);
        }

        String header(String lowerName) {
            return headers.get(lowerName);
        }
    }
}

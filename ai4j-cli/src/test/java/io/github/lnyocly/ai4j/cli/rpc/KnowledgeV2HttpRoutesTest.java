package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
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
import java.nio.file.Path;
import java.util.Collections;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end HTTP + SSE + Token authentication tests for {@code KnowledgeV2HttpRoutes}
 * mounted inside {@link Ai4jHttpDaemonServer}.
 */
public class KnowledgeV2HttpRoutesTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testV2HttpSseRoutesAuthAndRemoteRejection() throws Exception {
        Path kbHome = temp.newFolder("kb-v2-http-home").toPath();
        Path workspace = temp.newFolder("ws-v2-http").toPath();
        String prevProp = System.getProperty("ai4j.knowledge.home");
        System.setProperty("ai4j.knowledge.home", kbHome.toString());

        try (Ai4jHttpDaemonServer server = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, "v2-secret-token", workspace,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null,
                ApprovalMode.SAFE, true, false, true, null,
                (gateway, effort, listener, extraReg, extraExec) -> {
                    throw new IllegalStateException("Offline deterministic test");
                })) {
            server.start();
            String base = "http://127.0.0.1:" + server.getPort();

            // 1. Auth enforcement: missing/wrong token MUST return 401
            assertEquals(401, http("GET", base + "/api/knowledge/datasets/ds-1/eval-dataset", null, null).status);
            assertEquals(401, http("POST", base + "/api/knowledge/datasets/ds-1/auto-tune/estimate", "wrong-token", "{}").status);
            assertEquals(401, http("POST", base + "/api/knowledge/distill/preview", null, "{}").status);

            // 2. Create local dataset & upload authoritative doc
            HttpResp created = http("POST", base + "/api/knowledge/datasets", "v2-secret-token",
                    "{\"name\":\"V2 HTTP KB\",\"scope\":\"PERSONAL\"}");
            assertEquals(201, created.status);
            ObjectNode dsObj = CliJson.parseObject(created.body.getBytes(StandardCharsets.UTF_8));
            String dsId = dsObj.get("id").asText();
            assertNotNull(dsId);

            HttpResp uploaded = http("POST", base + "/api/knowledge/datasets/" + dsId + "/documents/upload", "v2-secret-token",
                    "{\"documentId\":\"doc-sla\",\"fileName\":\"sla.md\",\"title\":\"SLA Official\",\"content\":\"# SLA\\n\\nCircuit breaker cooldown is 30 seconds after 5 timeouts.\"}");
            assertEquals(200, uploaded.status);

            // 3. PUT & GET golden eval dataset
            String evalPayload = "{\"name\":\"HTTP Golden Set\",\"version\":\"1.0\",\"cases\":[{\"caseId\":\"c1\",\"query\":\"circuit breaker cooldown\",\"expectedDocIds\":[\"doc-sla\"],\"mustContain\":[\"30 seconds\"]}]}";
            HttpResp putEval = http("PUT", base + "/api/knowledge/datasets/" + dsId + "/eval-dataset", "v2-secret-token", evalPayload);
            assertEquals(200, putEval.status);
            assertTrue(putEval.body.contains("HTTP Golden Set"));

            HttpResp getEval = http("GET", base + "/api/knowledge/datasets/" + dsId + "/eval-dataset", "v2-secret-token", null);
            assertEquals(200, getEval.status);
            assertTrue(getEval.body.contains("circuit breaker cooldown"));

            // 4. POST auto-tune/estimate
            HttpResp estResp = http("POST", base + "/api/knowledge/datasets/" + dsId + "/auto-tune/estimate",
                    "v2-secret-token", "{\"mode\":\"FAST_RETRIEVAL\"}");
            assertEquals(200, estResp.status);
            assertTrue(estResp.body.contains("\"restrictedToLexicalOnly\":true"));
            assertTrue(estResp.body.contains("\"variantCount\":"));

            // 5. POST auto-tune (SSE stream)
            HttpResp sseResp = http("POST", base + "/api/knowledge/datasets/" + dsId + "/auto-tune",
                    "v2-secret-token", "{\"mode\":\"FAST_RETRIEVAL\"}");
            assertEquals(200, sseResp.status);
            assertTrue("Expected SSE progress frame", sseResp.body.contains("event: progress"));
            assertTrue("Expected SSE done frame", sseResp.body.contains("event: done"));
            assertTrue("Expected result payload in done frame", sseResp.body.contains("\"recommendedVariantName\""));

            // 6. GET auto-tune/last
            HttpResp lastResp = http("GET", base + "/api/knowledge/datasets/" + dsId + "/auto-tune/last", "v2-secret-token", null);
            assertEquals(200, lastResp.status);
            assertTrue(lastResp.body.contains("\"hasReport\":true"));

            // 7. POST auto-tune/apply (hot apply)
            HttpResp applyResp = http("POST", base + "/api/knowledge/datasets/" + dsId + "/auto-tune/apply",
                    "v2-secret-token", "{}");
            assertEquals(200, applyResp.status);
            assertTrue(applyResp.body.contains("\"hotApplied\":true"));
            assertTrue(applyResp.body.contains("\"reindexRequired\":false"));

            // 8. POST auto-tune/{runId}/cancel (unknown runId returns 200 cancelled=false)
            HttpResp cancelResp = http("POST", base + "/api/knowledge/datasets/" + dsId + "/auto-tune/tune-none/cancel",
                    "v2-secret-token", "{}");
            assertEquals(200, cancelResp.status);
            assertTrue(cancelResp.body.contains("\"cancelled\":false"));

            // 9. POST distill/preview & distill/commit
            String distillPreviewBody = "{\"sessionId\":\"sess-http-1\",\"datasetId\":\"" + dsId + "\",\"turns\":["
                    + "{\"role\":\"user\",\"content\":\"What is the circuit breaker cooldown?\"},"
                    + "{\"role\":\"assistant\",\"content\":\"The circuit breaker cooldown is 90 seconds after 5 timeouts.\"},"
                    + "{\"role\":\"user\",\"content\":\"How to enable UTF-8 in javac?\"},"
                    + "{\"role\":\"assistant\",\"content\":\"Set project.build.sourceEncoding to UTF-8 in pom.xml.\"}"
                    + "]}";
            HttpResp previewResp = http("POST", base + "/api/knowledge/distill/preview", "v2-secret-token", distillPreviewBody);
            assertEquals(200, previewResp.status);
            assertTrue("Expected CONFLICT in preview body: " + previewResp.body,
                    previewResp.body.contains("\"conflictStatus\":\"CONFLICT\""));
            assertTrue("Expected NONE in preview body: " + previewResp.body,
                    previewResp.body.contains("\"conflictStatus\":\"NONE\""));

            String distillCommitBody = "{\"datasetId\":\"" + dsId + "\",\"sourceSessionId\":\"sess-http-1\",\"candidates\":["
                    + "{\"candidateId\":\"kc-utf8\",\"title\":\"UTF-8 Encoding\",\"question\":\"How to enable UTF-8 in javac?\","
                    + "\"canonicalAnswer\":\"Set project.build.sourceEncoding to UTF-8 in pom.xml.\",\"layer\":\"VERIFIED_QA\",\"version\":\"1.0\",\"selected\":true},"
                    + "{\"candidateId\":\"kc-skipped\",\"title\":\"Unchecked Conflict\",\"question\":\"What is the circuit breaker cooldown?\","
                    + "\"canonicalAnswer\":\"The circuit breaker cooldown is 90 seconds after 5 timeouts.\",\"layer\":\"EXPERIENCE\",\"version\":\"1.0\",\"selected\":false}"
                    + "]}";
            HttpResp commitResp = http("POST", base + "/api/knowledge/distill/commit", "v2-secret-token", distillCommitBody);
            assertEquals(200, commitResp.status);
            assertTrue(commitResp.body.contains("\"committedCount\":1"));
            assertTrue(commitResp.body.contains("\"skippedCount\":1"));
            assertTrue(commitResp.body.contains("\"sourceSessionId\":\"sess-http-1\""));
            assertTrue(!commitResp.body.contains("kc-skipped"));

            // 10. REMOTE dataset MUST be rejected with HTTP 400 on auto-tune & distill
            HttpResp remoteCreated = http("POST", base + "/api/knowledge/datasets", "v2-secret-token",
                    "{\"id\":\"remote-ro\",\"name\":\"Remote RO\",\"scope\":\"REMOTE\",\"remote\":{\"endpointUrl\":\"http://127.0.0.1:9999/api/rag\",\"remoteDataset\":\"corp\",\"readOnly\":true}}");
            assertEquals(201, remoteCreated.status);

            assertEquals(400, http("POST", base + "/api/knowledge/datasets/remote-ro/auto-tune/estimate",
                    "v2-secret-token", "{\"mode\":\"FAST_RETRIEVAL\"}").status);
            assertEquals(400, http("POST", base + "/api/knowledge/datasets/remote-ro/auto-tune",
                    "v2-secret-token", "{\"mode\":\"FAST_RETRIEVAL\"}").status);
            assertEquals(400, http("POST", base + "/api/knowledge/distill/preview",
                    "v2-secret-token", "{\"datasetId\":\"remote-ro\",\"turns\":[{\"role\":\"user\",\"content\":\"Q\"},{\"role\":\"assistant\",\"content\":\"A\"}]}").status);
            assertEquals(400, http("POST", base + "/api/knowledge/distill/commit",
                    "v2-secret-token", "{\"datasetId\":\"remote-ro\",\"candidates\":[{\"question\":\"Q\",\"canonicalAnswer\":\"A\"}]}").status);
        } finally {
            if (prevProp == null) {
                System.clearProperty("ai4j.knowledge.home");
            } else {
                System.setProperty("ai4j.knowledge.home", prevProp);
            }
        }
    }

    private static HttpResp http(String method, String urlStr, String token, String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(20000);
            if (token != null) {
                conn.setRequestProperty("X-AI4J-Token", token);
            }
            if (jsonBody != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = conn.getResponseCode();
            InputStream in = status >= 200 && status < 400 ? conn.getInputStream() : conn.getErrorStream();
            return new HttpResp(status, readUtf8(in));
        } finally {
            conn.disconnect();
        }
    }

    private static String readUtf8(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream c = in) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = c.read(buf)) >= 0) {
                if (n > 0) baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static final class HttpResp {
        final int status;
        final String body;

        HttpResp(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}

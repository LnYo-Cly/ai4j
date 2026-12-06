package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

public class FleetEdgeReviewExecutionContextTest {

    private HttpServer server;
    private String baseUrl;
    private Path stateDir;

    @Before
    public void setUp() throws Exception {
        stateDir = Files.createTempDirectory("ai4j-edge-review-ctx-");
    }

    @After
    public void tearDown() throws Exception {
        if (server != null) {
            server.stop(0);
        }
        FleetEdgeCenterClients.deleteQuietly(stateDir);
    }

    @Test
    public void testEdgeClaimPropagatesTagsAndExposesReviewExecutionContext() throws Exception {
        final AtomicReference<JsonNode> capturedClaimBody = new AtomicReference<JsonNode>();
        final AtomicReference<String> capturedClaimNodeHeader = new AtomicReference<String>();
        final AtomicReference<JsonNode> capturedOutcomeBody = new AtomicReference<JsonNode>();

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/harness/edge/claim", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                capturedClaimNodeHeader.set(exchange.getRequestHeaders().getFirst(HarnessControlPlaneProtocol.HEADER_NODE_ID));
                capturedClaimBody.set(CliJson.parseObject(readStream(exchange.getRequestBody())));
                String resp = "{"
                        + "\"claimed\":true,"
                        + "\"protocolVersion\":1,"
                        + "\"execution\":{"
                        + "\"executionId\":\"exec_review_42\","
                        + "\"taskId\":\"task_42\","
                        + "\"status\":\"RUNNING\","
                        + "\"leaseId\":\"lease_42\","
                        + "\"fencingToken\":7,"
                        + "\"executionKind\":\"REVIEW\","
                        + "\"agentId\":\"reviewer-pro\","
                        + "\"squadId\":\"squad-core\","
                        + "\"reviewSubmissionId\":\"sub_42\","
                        + "\"reviewSubmissionDigest\":\"sha256:deadbeef42\","
                        + "\"requiredTags\":[\"java\",\"review\"],"
                        + "\"excludedActors\":[\"agent:coder-1\"],"
                        + "\"excludedNodeIds\":[\"edge-impl-1\"]"
                        + "}}";
                writeJson(exchange, 200, resp);
            }
        });
        server.createContext("/api/harness/edge/outcome", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                capturedOutcomeBody.set(CliJson.parseObject(readStream(exchange.getRequestBody())));
                writeJson(exchange, 200, "{\"ok\":true}");
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        final AtomicReference<Boolean> sawReview = new AtomicReference<Boolean>(Boolean.FALSE);
        final AtomicReference<String> sawKind = new AtomicReference<String>();
        final AtomicReference<String> sawSubmissionId = new AtomicReference<String>();
        final AtomicReference<String> sawSubmissionDigest = new AtomicReference<String>();
        final AtomicReference<String> sawAgentId = new AtomicReference<String>();
        final AtomicReference<String> sawSquadId = new AtomicReference<String>();

        try (FleetEdgeWorkerRunner runner = FleetEdgeWorkerRunner.forControlPlaneHttp(
                baseUrl,
                "/api/harness",
                "tenant-review",
                "edge-review-1",
                "node-secret-token",
                "reviewer-pro",
                Arrays.asList(" java ", "review", "java", ""),
                1000L,
                60_000L,
                30_000L,
                HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION,
                stateDir,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(
                            ExecutionRecord execution,
                            FleetEdgeWorkerRunner.ExecutionContext context) {
                        sawReview.set(Boolean.valueOf(context.isReviewExecution()));
                        sawKind.set(context.getExecutionKind());
                        sawSubmissionId.set(context.getReviewSubmissionId());
                        sawSubmissionDigest.set(context.getReviewSubmissionDigest());
                        sawAgentId.set(context.getAgentId());
                        sawSquadId.set(context.getSquadId());
                        return new FleetEdgeWorkerRunner.ExecutionOutput(
                                "APPROVED: verified submission " + context.getReviewSubmissionId(),
                                "review-complete",
                                Collections.<String, Object>singletonMap("verdict", "APPROVED"));
                    }
                })) {
            int processed = runner.pollOnce();
            Assert.assertEquals(1, processed);
        }

        // Verify /edge/claim propagated normalized capability tags and identity metadata
        JsonNode claimBody = capturedClaimBody.get();
        Assert.assertNotNull(claimBody);
        Assert.assertEquals("edge-review-1", capturedClaimNodeHeader.get());
        Assert.assertEquals("reviewer-pro", CliJson.getString(claimBody, "agentId"));
        Assert.assertEquals("reviewer-pro", CliJson.getString(claimBody, "identity"));
        Assert.assertEquals(2, claimBody.get("tags").size());
        Assert.assertEquals("java", claimBody.get("tags").get(0).asText());
        Assert.assertEquals("review", claimBody.get("tags").get(1).asText());
        Assert.assertEquals(2, claimBody.get("workerTags").size());

        // Verify handler received REVIEW execution context cleanly
        Assert.assertEquals(Boolean.TRUE, sawReview.get());
        Assert.assertEquals(ExecutionRecord.KIND_REVIEW, sawKind.get());
        Assert.assertEquals("sub_42", sawSubmissionId.get());
        Assert.assertEquals("sha256:deadbeef42", sawSubmissionDigest.get());
        Assert.assertEquals("reviewer-pro", sawAgentId.get());
        Assert.assertEquals("squad-core", sawSquadId.get());

        // Verify reported outcome metadata retains review context
        JsonNode outcomeBody = capturedOutcomeBody.get();
        Assert.assertNotNull(outcomeBody);
        JsonNode checkpointState = outcomeBody.get("outcome").get("checkpointState");
        Assert.assertEquals("REVIEW", CliJson.getString(checkpointState, "executionKind"));
        Assert.assertEquals("sub_42", CliJson.getString(checkpointState, "reviewSubmissionId"));
        Assert.assertEquals("sha256:deadbeef42", CliJson.getString(checkpointState, "reviewSubmissionDigest"));
        Assert.assertEquals("reviewer-pro", CliJson.getString(checkpointState, "agentId"));
        Assert.assertEquals("APPROVED", CliJson.getString(checkpointState, "verdict"));
    }

    @Test
    public void testImplementationExecutionContextDefaultsCleanly() {
        ExecutionRecord impl = ExecutionRecord.builder()
                .executionId("exec_impl_1")
                .taskId("task_1")
                .agentId("coder-1")
                .build();
        FleetEdgeWorkerRunner.ExecutionContext ctx = new FleetEdgeWorkerRunner.ExecutionContext(impl);
        Assert.assertFalse(ctx.isReviewExecution());
        Assert.assertEquals(ExecutionRecord.KIND_IMPLEMENTATION, ctx.getExecutionKind());
        Assert.assertNull(ctx.getReviewSubmissionId());
        Assert.assertNull(ctx.getReviewSubmissionDigest());
        Assert.assertEquals("coder-1", ctx.getAgentId());
    }

    private static String readStream(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void writeJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}

package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.AcceptanceRecord;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * End-to-end Spring Boot runtime integration test verifying:
 * <ul>
 *   <li>Zero-config H2 single-file startup and cross-restart persistence</li>
 *   <li>Actuator probes ({@code /actuator/health}, {@code liveness}, {@code readiness}, {@code prometheus})
 *       and non-exposure of sensitive endpoints ({@code env}, {@code beans}, {@code heapdump})</li>
 *   <li>Same-origin Web GUI hosting ({@code static-dir} + SPA fallback) and {@code --no-ui} switch</li>
 *   <li>Scenario 4 opt-in public read-only board ({@code GET /api/public/harness/board}) 404 when off,
 *       strictly sanitized 200 JSON when on</li>
 * </ul>
 */
public class HarnessHubH2AndWebIntegrationTest {

    @Test
    public void defaultH2StartupPersistenceWebUiNoUiActuatorAndPublicBoardContract() throws Exception {
        Path tempRoot = Files.createTempDirectory("ai4j-hub-e2e-");
        Path dataDir = tempRoot.resolve("data");
        Path uiDir = tempRoot.resolve("ui-dist");
        Files.createDirectories(uiDir.resolve("assets"));
        Files.write(uiDir.resolve("index.html"),
                "<!doctype html><html><body><div id=\"root\">AI4J-STUDIO-WEB-GUI</div></body></html>"
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(uiDir.resolve("assets").resolve("app.js"),
                "console.info('ai4j-hub-ui');".getBytes(StandardCharsets.UTF_8));

        String workId;
        String activeTaskId;
        String reviewTaskId;
        String doneTaskId;

        // ---- Boot 1: Default H2 single-file, Web GUI enabled, public board disabled ----
        ConfigurableApplicationContext firstCtx = null;
        try {
            HarnessHubCliArgs cli = HarnessHubCliArgs.parse(new String[]{
                    "--server.port=0",
                    "--ai4j.harness.hub.data-dir=" + dataDir.toAbsolutePath(),
                    "--ai4j.harness.hub.ui.static-dir=" + uiDir.toAbsolutePath()
            });
            firstCtx = SpringApplication.run(HarnessHubApplication.class, cli.toSpringArgsArray());
            int port = resolveLocalPort(firstCtx);

            // 1. Actuator probes & Prometheus
            HttpResult health = httpGet("http://127.0.0.1:" + port + "/actuator/health");
            Assert.assertEquals(200, health.status);
            Assert.assertTrue(health.body.contains("\"UP\""));

            HttpResult liveness = httpGet("http://127.0.0.1:" + port + "/actuator/health/liveness");
            Assert.assertEquals(200, liveness.status);
            Assert.assertTrue(liveness.body.contains("\"UP\""));

            HttpResult readiness = httpGet("http://127.0.0.1:" + port + "/actuator/health/readiness");
            Assert.assertEquals(200, readiness.status);
            Assert.assertTrue(readiness.body.contains("\"UP\""));

            HttpResult prometheus = httpGet("http://127.0.0.1:" + port + "/actuator/prometheus");
            Assert.assertEquals(200, prometheus.status);
            Assert.assertTrue("Expected ai4j_harness_hub_status metric in prometheus scrape",
                    prometheus.body.contains("ai4j_harness_hub_status"));
            Assert.assertTrue("Expected sse_fanout_mode label in prometheus scrape",
                    prometheus.body.contains("sse_fanout_mode=\"LOCAL_ONLY\""));
            Assert.assertTrue("Expected ai4j_harness_hub_sse_subscribers metric in prometheus scrape",
                    prometheus.body.contains("ai4j_harness_hub_sse_subscribers"));

            // Sensitive actuator endpoints must NOT be exposed
            Assert.assertEquals(404, httpGet("http://127.0.0.1:" + port + "/actuator/env").status);
            Assert.assertEquals(404, httpGet("http://127.0.0.1:" + port + "/actuator/beans").status);
            Assert.assertEquals(404, httpGet("http://127.0.0.1:" + port + "/actuator/heapdump").status);

            // 2. Auth discovery
            HttpResult authMethods = httpGet("http://127.0.0.1:" + port + "/api/auth/methods");
            Assert.assertEquals(200, authMethods.status);
            Assert.assertTrue(authMethods.body.contains("auth-local"));

            // 3. Public board disabled by default -> 404
            HttpResult disabledBoard = httpGet("http://127.0.0.1:" + port + "/api/public/harness/board");
            Assert.assertEquals(404, disabledBoard.status);

            // 4. Web GUI static-dir + SPA History fallback + API/asset non-interception
            HttpResult rootHtml = httpGet("http://127.0.0.1:" + port + "/");
            Assert.assertEquals(200, rootHtml.status);
            Assert.assertTrue(rootHtml.body.contains("AI4J-STUDIO-WEB-GUI"));

            HttpResult assetJs = httpGet("http://127.0.0.1:" + port + "/assets/app.js");
            Assert.assertEquals(200, assetJs.status);
            Assert.assertTrue(assetJs.body.contains("ai4j-hub-ui"));

            HttpResult spaRoute = httpGet("http://127.0.0.1:" + port + "/works/work_demo_1");
            Assert.assertEquals(200, spaRoute.status);
            Assert.assertTrue(spaRoute.body.contains("AI4J-STUDIO-WEB-GUI"));

            Assert.assertEquals(404, httpGet("http://127.0.0.1:" + port + "/assets/missing.js").status);
            Assert.assertEquals(404, httpGet("http://127.0.0.1:" + port + "/api/nonexistent").status);

            // 5. Persist Work + Tasks with sensitive fields to H2 single-file store
            HarnessCommandGateway gateway = firstCtx.getBean(HarnessCommandGateway.class);
            try (TenantContext.Scope ignored = TenantContext.open("default")) {
                Map<String, Object> sensitiveMeta = new LinkedHashMap<String, Object>();
                sensitiveMeta.put("ownerEmail", "alice@secret.internal");
                sensitiveMeta.put("internalToken", "tok-never-leak");

                WorkRecord work = gateway.createWork(
                        "work_m1_public",
                        "scope-public",
                        "M1 Public Milestone",
                        "Confidential internal architecture goal",
                        sensitiveMeta,
                        HarnessActor.human("alice@secret.internal"));
                workId = work.getWorkId();

                TaskRecord tActive = gateway.createTask(HarnessTaskSpec.builder()
                        .scopeKey("scope-public")
                        .workId(workId)
                        .title("Deliver standalone Hub")
                        .goal("Private goal text")
                        .plan("Private plan text")
                        .priority(10)
                        .metadata(sensitiveMeta)
                        .build(), HarnessActor.human("alice@secret.internal"));
                activeTaskId = tActive.getTaskId();
                gateway.transitionTask(activeTaskId, TaskStatus.ACTIVE, null,
                        HarnessActor.human("alice@secret.internal"));

                TaskRecord tReview = gateway.createTask(HarnessTaskSpec.builder()
                        .scopeKey("scope-public")
                        .workId(workId)
                        .title("Review H2 migration")
                        .priority(20)
                        .metadata(sensitiveMeta)
                        .build(), HarnessActor.human("alice@secret.internal"));
                reviewTaskId = tReview.getTaskId();
                gateway.transitionTask(reviewTaskId, TaskStatus.ACTIVE, null,
                        HarnessActor.human("alice@secret.internal"));
                gateway.transitionTask(reviewTaskId, TaskStatus.IN_REVIEW, null,
                        HarnessActor.human("alice@secret.internal"));

                TaskRecord tDone = gateway.createTask(HarnessTaskSpec.builder()
                        .scopeKey("scope-public")
                        .workId(workId)
                        .title("Ship Dockerfile")
                        .priority(5)
                        .build(), HarnessActor.human("alice@secret.internal"));
                doneTaskId = tDone.getTaskId();
                gateway.transitionTask(doneTaskId, TaskStatus.ACTIVE, null,
                        HarnessActor.human("alice@secret.internal"));
                ExecutionRecord doneExec = gateway.createExecution(HarnessExecutionSpec.builder()
                        .taskId(doneTaskId)
                        .scopeKey("scope-public")
                        .inputSummary("Build container")
                        .build(), HarnessActor.human("alice@secret.internal"));
                ExecutionRecord claimed = gateway.claimExecution(doneExec.getExecutionId(), "worker-1", 60_000L);
                gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                        .executionId(claimed.getExecutionId())
                        .leaseId(claimed.getLeaseId())
                        .fencingToken(claimed.getFencingToken())
                        .status(ExecutionStatus.SUCCEEDED)
                        .outputText("Dockerfile built")
                        .build());
                EvidenceRecord ev = gateway.recordEvidence(HarnessEvidenceSpec.builder()
                        .scopeKey("scope-public")
                        .taskId(doneTaskId)
                        .executionId(claimed.getExecutionId())
                        .kind("build")
                        .summary("Container image built")
                        .build(), HarnessActor.human("alice@secret.internal"));
                SubmissionRecord doneSub = gateway.submitTask(doneTaskId, doneExec.getExecutionId(),
                        HarnessSubmissionSpec.builder()
                                .completionClaim("Dockerfile ready")
                                .evidenceIds(Collections.singletonList(ev.getEvidenceId()))
                                .build(),
                        HarnessActor.human("alice@secret.internal"));
                gateway.recordAcceptance(AcceptanceRecord.builder()
                        .acceptanceId("acc_dockerfile_1")
                        .taskId(doneTaskId)
                        .executionId(claimed.getExecutionId())
                        .submissionId(doneSub.getSubmissionId())
                        .checkId("build")
                        .status(HarnessAcceptanceStatus.PASS)
                        .build(), HarnessActor.human("bob-reviewer"));
                gateway.reviewSubmission(doneSub.getSubmissionId(), ReviewVerdict.APPROVED,
                        null, "Approved", HarnessActor.human("bob-reviewer"));
                gateway.completeTask(doneTaskId, doneSub.getSubmissionId(),
                        HarnessActor.human("alice@secret.internal"));
            }

            // Confirm single-file H2 DB file exists on disk
            Assert.assertTrue("Expected H2 file harness-hub.mv.db in " + dataDir,
                    Files.isRegularFile(dataDir.resolve("harness-hub.mv.db")));
        } finally {
            if (firstCtx != null) {
                firstCtx.close();
            }
        }

        // ---- Boot 2: Restart on same H2 data-dir with --no-ui + public board enabled ----
        ConfigurableApplicationContext secondCtx = null;
        try {
            HarnessHubCliArgs cli = HarnessHubCliArgs.parse(new String[]{
                    "--server.port=0",
                    "--ai4j.harness.hub.data-dir=" + dataDir.toAbsolutePath(),
                    "--no-ui",
                    "--ai4j.harness.hub.public-board.enabled=true",
                    "--ai4j.harness.hub.public-board.tenant-id=default",
                    "--ai4j.harness.hub.public-board.title=AI4J Public Roadmap",
                    "--ai4j.harness.hub.public-board.max-items=50"
            });
            secondCtx = SpringApplication.run(HarnessHubApplication.class, cli.toSpringArgsArray());
            int port = resolveLocalPort(secondCtx);

            // --no-ui disables static UI hosting completely
            Assert.assertEquals(404, httpGet("http://127.0.0.1:" + port + "/").status);
            Assert.assertEquals(404, httpGet("http://127.0.0.1:" + port + "/index.html").status);
            Assert.assertEquals(200, httpGet("http://127.0.0.1:" + port + "/actuator/health/readiness").status);

            // Public board returns persisted H2 data strictly sanitized
            HttpResult boardRes = httpGet("http://127.0.0.1:" + port + "/api/public/harness/board");
            Assert.assertEquals(200, boardRes.status);

            // Zero PII or confidential fields leaked
            Assert.assertFalse("Must never leak email PII", boardRes.body.contains("alice@secret.internal"));
            Assert.assertFalse("Must never leak internalToken", boardRes.body.contains("tok-never-leak"));
            Assert.assertFalse("Must never leak private goal", boardRes.body.contains("Confidential internal"));
            Assert.assertFalse("Must never leak private plan", boardRes.body.contains("Private plan text"));

            Map<String, Object> json = HarnessJson.parseMap(boardRes.body);
            Assert.assertEquals(Boolean.TRUE, json.get("enabled"));
            Assert.assertEquals("AI4J Public Roadmap", json.get("title"));
            Assert.assertEquals("default", json.get("tenantId"));
            Assert.assertTrue(((Number) json.get("generatedAtEpochMs")).longValue() > 0L);

            @SuppressWarnings("unchecked")
            Map<String, Object> summary = (Map<String, Object>) json.get("summary");
            Assert.assertEquals(1, ((Number) summary.get("totalWorks")).intValue());
            Assert.assertEquals(1, ((Number) summary.get("activeTasks")).intValue());
            Assert.assertEquals(1, ((Number) summary.get("inReviewTasks")).intValue());
            Assert.assertEquals(1, ((Number) summary.get("doneTasks")).intValue());

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> works = (List<Map<String, Object>>) json.get("works");
            Assert.assertEquals(1, works.size());
            Assert.assertEquals(workId, works.get(0).get("id"));
            Assert.assertEquals(4, works.get(0).size());
            Assert.assertTrue(works.get(0).containsKey("title"));
            Assert.assertTrue(works.get(0).containsKey("status"));
            Assert.assertTrue(works.get(0).containsKey("updatedAtEpochMs"));

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> tasks = (List<Map<String, Object>>) json.get("tasks");
            Assert.assertEquals(3, tasks.size());
            for (Map<String, Object> task : tasks) {
                Assert.assertEquals(6, task.size());
                Assert.assertTrue(task.containsKey("id"));
                Assert.assertTrue(task.containsKey("workId"));
                Assert.assertTrue(task.containsKey("title"));
                Assert.assertTrue(task.containsKey("status"));
                Assert.assertTrue(task.containsKey("priority"));
                Assert.assertTrue(task.containsKey("updatedAtEpochMs"));
            }
            Assert.assertTrue(boardRes.body.contains(activeTaskId));
            Assert.assertTrue(boardRes.body.contains(reviewTaskId));
            Assert.assertTrue(boardRes.body.contains(doneTaskId));
        } finally {
            if (secondCtx != null) {
                secondCtx.close();
            }
            deleteRecursively(tempRoot);
        }
    }

    private static int resolveLocalPort(ConfigurableApplicationContext ctx) {
        String raw = ctx.getEnvironment().getProperty("local.server.port");
        Assert.assertNotNull("local.server.port must be bound", raw);
        return Integer.parseInt(raw);
    }

    private static HttpResult httpGet(String urlStr) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = stream == null ? "" : readAll(stream);
        conn.disconnect();
        return new HttpResult(status, body);
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream closed = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = closed.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try {
            Files.walk(root)
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                            // Best-effort temp cleanup.
                        }
                    });
        } catch (IOException ignored) {
            // Best-effort temp cleanup.
        }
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

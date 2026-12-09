package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Verifies built-in SDK Harness daemon overlap awareness in {@link HarnessControlPlaneService}
 * and {@link HarnessOverlapBridgeSupport} without any external CLI dependency.
 */
public class HarnessControlPlaneSurfaceOverlapTest {

    private Path tempDir;
    private HarnessControlPlaneService service;

    @Before
    public void setUp() throws Exception {
        this.tempDir = Files.createTempDirectory("ai4j-cli-overlap-");
        this.service = new HarnessControlPlaneService(
                tempDir,
                () -> "sess-test",
                () -> "owner",
                () -> {
                });
    }

    @After
    public void tearDown() throws Exception {
        if (service != null) {
            service.close();
        }
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                        }
                    });
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void overviewCreateReceiptPreviewRelationClearingAndPromptInjectionWorkEndToEnd() {
        ObjectNode taskA = CliJson.newObject();
        taskA.put("taskId", "task_cli_a");
        taskA.put("title", "Fix payment retry guard");
        taskA.put("goal", "Prevent duplicate callback charge");
        taskA.put("plan", "## Execution Surface\n- payment/src/RetryIdempotencyGuard.java\n");
        taskA.put("targetNodeId", "edge-1");
        taskA.put("autoStart", true);
        service.createTask(taskA);

        // Pre-create preview finds active Task A
        ObjectNode previewParams = CliJson.newObject();
        previewParams.put("title", "Instrument retry guard metrics");
        previewParams.put("plan", "## Execution Surface\n- payment/src/RetryIdempotencyGuard.java\n");
        Map<String, Object> preview = service.previewTaskOverlaps(previewParams);
        List<Map<String, Object>> previewHits = (List<Map<String, Object>>) preview.get("overlaps");
        Assert.assertEquals(1, previewHits.size());
        Assert.assertEquals("task_cli_a", previewHits.get(0).get("targetTaskId"));

        // Creating Task B returns advisory overlappingTasks without blocking
        ObjectNode taskB = CliJson.newObject();
        taskB.put("taskId", "task_cli_b");
        taskB.put("title", "Instrument retry guard metrics");
        taskB.put("plan", "## Execution Surface\n- payment/src/RetryIdempotencyGuard.java\n");
        taskB.put("targetNodeId", "local");
        taskB.put("autoStart", true);
        Map<String, Object> createBRes = service.createTask(taskB);
        List<Map<String, Object>> receiptHits = (List<Map<String, Object>>) createBRes.get("overlappingTasks");
        Assert.assertEquals(1, receiptHits.size());
        Assert.assertEquals("task_cli_a", receiptHits.get(0).get("targetTaskId"));

        // overview() exposes surfaceOverlaps directly without inflating awaitingRuling
        Map<String, Object> ov = service.overview("owner");
        Map<String, Object> stats = (Map<String, Object>) ov.get("stats");
        Assert.assertEquals(0, ((Number) stats.get("awaitingRuling")).intValue());
        List<Map<String, Object>> surfaceOverlaps = (List<Map<String, Object>>) ov.get("surfaceOverlaps");
        Assert.assertEquals(1, surfaceOverlaps.size());

        // Worker prompt receives <collision> XML & Ambient wake receives Active Fleet Snapshot
        String injected = HarnessOverlapBridgeSupport.appendCollisionContext(
                service.getGateway(), "task_cli_b", "Base worker prompt");
        Assert.assertTrue(injected.contains("<collision ref=\"task/task_cli_a\""));
        String wakePrompt = HarnessOverlapBridgeSupport.appendAmbientWakeDigest(
                service.getGateway(), service.getScopeKey(), "Check fleet health");
        Assert.assertTrue(wakePrompt.contains("## Active Fleet Snapshot"));

        // Deliverables helper populates subP.deliverables from git diff files
        ObjectNode subP = CliJson.newObject();
        Map<String, Object> diffInfo = new LinkedHashMap<String, Object>();
        diffInfo.put("files", Arrays.asList("payment/src/RetryIdempotencyGuard.java"));
        HarnessOverlapBridgeSupport.attachSubmissionDeliverables(subP, diffInfo);
        Assert.assertEquals("payment/src/RetryIdempotencyGuard.java", subP.path("deliverables").get(0).asText());

        // Adding DEPENDS_ON via addTaskRelation clears the overlap immediately
        ObjectNode relParams = CliJson.newObject();
        relParams.put("type", "DEPENDS_ON");
        relParams.put("fromId", "task_cli_b");
        relParams.put("toId", "task_cli_a");
        Map<String, Object> relRes = service.addTaskRelation(relParams);
        List<Map<String, Object>> afterOverlaps = (List<Map<String, Object>>) relRes.get("surfaceOverlaps");
        Assert.assertEquals(Collections.emptyList(), afterOverlaps);
    }

    /** B-04 Regression: createTask receipt returns all 3 overlapping peers without newly created task consuming a Top-3 slot. */
    @Test
    @SuppressWarnings("unchecked")
    public void createTaskReceiptReturnsAllThreeOverlappingPeersWithoutSelfMatchConsumingSlot() {
        for (int i = 1; i <= 3; i++) {
            ObjectNode peer = CliJson.newObject();
            peer.put("taskId", "task_peer_" + i);
            peer.put("title", "Peer task " + i);
            peer.put("goal", "Modify shared router");
            peer.put("plan", "## Execution Surface\n- router/src/SharedRouter.java\n");
            peer.put("autoStart", true);
            service.createTask(peer);
        }

        ObjectNode incoming = CliJson.newObject();
        incoming.put("taskId", "task_incoming_4");
        incoming.put("title", "Incoming router refactor");
        incoming.put("goal", "Update shared router");
        incoming.put("plan", "## Execution Surface\n- router/src/SharedRouter.java\n");
        incoming.put("autoStart", false);

        Map<String, Object> receipt = service.createTask(incoming);
        List<Map<String, Object>> hits = (List<Map<String, Object>>) receipt.get("overlappingTasks");
        Assert.assertEquals("All 3 overlapping peers must appear in receipt Top-3 without self-match", 3, hits.size());
        for (Map<String, Object> hit : hits) {
            Assert.assertNotEquals("task_incoming_4", hit.get("targetTaskId"));
        }
    }
}

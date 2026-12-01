package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.runtime.CliHarnessSummarySupport;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies zero-external-CLI built-in Harness parity across:
 * <ul>
 *   <li>Out-of-the-box workflow presets and template inspection</li>
 *   <li>Automatic task package materialization (.ai4j/harness/tasks/&lt;id&gt;/) + custom HTML artifact scanning</li>
 *   <li>Enriched workProgress fields and task-mapped event projections for Daily Progress Timeline</li>
 *   <li>Built-in TUI /harness works, events.jsonl daily digest, show, and native task completion</li>
 * </ul>
 */
public class HarnessBuiltinParityTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    @SuppressWarnings("unchecked")
    public void testBuiltinControlPlaneAndTuiFullLifecycleParity() throws Exception {
        Path ws = tempFolder.newFolder("builtin-ws").toPath();
        HarnessControlPlaneService service = new HarnessControlPlaneService(
                ws,
                new Supplier<String>() {
                    @Override
                    public String get() {
                        return "sess-1";
                    }
                },
                new Supplier<String>() {
                    @Override
                    public String get() {
                        return "ai4j-agent";
                    }
                },
                null
        );
        try {
            // 1. Out-of-the-box presets & blueprints
            Map<String, Object> initialOv = service.overview("owner");
            List<Map<String, Object>> presets = (List<Map<String, Object>>) initialOv.get("presets");
            assertNotNull(presets);
            assertTrue(presets.size() >= 6);

            Map<String, Object> inspectedPreset = service.inspectEntity("preset", "technical-research");
            assertEquals("technical-research", inspectedPreset.get("id"));
            List<Map<String, Object>> templates = (List<Map<String, Object>>) inspectedPreset.get("templates");
            assertNotNull(templates);
            assertFalse(templates.isEmpty());

            List<Map<String, Object>> blueprints = (List<Map<String, Object>>) initialOv.get("agentBlueprints");
            assertTrue(blueprints.size() >= 3);

            // 2. Create Work + Task + Start + Fact + Custom HTML Artifact + Submit
            ObjectNode workParams = CliJson.parseObject("{\"title\":\"Built-in Delivery Wave\",\"goal\":\"Ship standalone Harness\"}");
            Map<String, Object> workRes = service.createWork(workParams);
            String workId = String.valueOf(((Map<String, Object>) workRes.get("work")).get("workId"));

            ObjectNode taskParams = CliJson.parseObject(
                    "{\"title\":\"Generate HTML summary report\",\"goal\":\"Produce an interactive HTML artifact\",\"plan\":\"1. Analyze\\n2. Render HTML\",\"verticalKind\":\"research\",\"workId\":\""
                            + workId + "\",\"autoStart\":true}");
            Map<String, Object> taskRes = service.createTask(taskParams);
            String taskId = String.valueOf(((Map<String, Object>) taskRes.get("task")).get("taskId"));

            service.recordFact(CliJson.parseObject(
                    "{\"taskId\":\"" + taskId + "\",\"statement\":\"Zero HA CLI dependency verified on JVM 8\",\"source\":\"unit-test\"}"));

            // Drop a real HTML deliverable inside the materialized artifacts/ folder
            Path htmlArtifact = ws.resolve(".ai4j").resolve("harness").resolve("tasks").resolve(taskId)
                    .resolve("artifacts").resolve("explainer.html");
            assertTrue(Files.isDirectory(htmlArtifact.getParent()));
            Files.write(htmlArtifact, "<html><body><h1>Builtin Report</h1></body></html>".getBytes(StandardCharsets.UTF_8));

            service.submitTask(CliJson.parseObject(
                    "{\"taskId\":\"" + taskId + "\",\"completionClaim\":\"Report generated\",\"deliverables\":[\"artifacts/explainer.html\"]}"));

            // 3. Verify readTaskDocs discovers artifacts/explainer.html + closeout.md + task_plan.md + progress.md + facts.md
            Map<String, Object> docsRes = service.readTaskDocs(taskId);
            List<Map<String, Object>> docs = (List<Map<String, Object>>) docsRes.get("docs");
            assertNotNull(docs);
            assertEquals("artifacts/explainer.html", docs.get(0).get("relativePath"));
            assertEquals("html", docs.get(0).get("kind"));
            boolean hasCloseout = false;
            boolean hasProgress = false;
            boolean hasFacts = false;
            for (Map<String, Object> d : docs) {
                String rel = String.valueOf(d.get("relativePath"));
                if ("closeout.md".equals(rel)) hasCloseout = true;
                if ("progress.md".equals(rel)) hasProgress = true;
                if ("facts.md".equals(rel)) hasFacts = true;
            }
            assertTrue(hasCloseout);
            assertTrue(hasProgress);
            assertTrue(hasFacts);

            // 4. Verify enriched overview: workProgress, artifactNames, and task-linked events
            Map<String, Object> ov = service.overview("owner");
            Map<String, Object> wpMap = (Map<String, Object>) ov.get("workProgress");
            Map<String, Object> wp = (Map<String, Object>) wpMap.get(workId);
            assertNotNull(wp);
            assertEquals(Integer.valueOf(1), wp.get("totalTasks"));
            assertEquals(Integer.valueOf(1), wp.get("pendingTasks"));
            assertTrue(((Number) wp.get("lastActivityAtEpochMs")).longValue() > 0L);

            List<Map<String, Object>> ovTasks = (List<Map<String, Object>>) ov.get("tasks");
            assertEquals(1, ovTasks.size());
            List<String> artifactNames = (List<String>) ovTasks.get(0).get("artifactNames");
            assertNotNull(artifactNames);
            assertTrue(artifactNames.contains("artifacts/explainer.html"));

            List<Map<String, Object>> ovEvents = (List<Map<String, Object>>) ov.get("events");
            boolean sawLinkedSubmission = false;
            for (Map<String, Object> ev : ovEvents) {
                if ("submission.created".equals(ev.get("type"))) {
                    List<String> refs = (List<String>) ev.get("entityRefs");
                    if (refs != null && refs.contains("task/" + taskId)) {
                        sawLinkedSubmission = true;
                    }
                }
            }
            assertTrue("submission.created should map back to taskId", sawLinkedSubmission);

            // 5. Verify TUI CliHarnessSummarySupport works with zero HA CLI: works, daily digests, show, and native complete
            CliHarnessSummarySupport tuiSupport = new CliHarnessSummarySupport(ws);
            CliHarnessSummarySupport.Snapshot snap = tuiSupport.loadSnapshot(true);
            assertTrue(snap.isAvailable());
            assertEquals("Harness 1 in review", snap.getFooterBadge());
            String boardText = CliHarnessSummarySupport.renderOutputText(
                    CliHarnessSummarySupport.formatBoardLines(snap, "overview"));
            assertTrue(boardText.contains("Built-in Delivery Wave"));
            assertTrue(boardText.contains("Recent Daily Progress:"));
            assertTrue(boardText.contains("Submitted"));

            String showText = CliHarnessSummarySupport.renderOutputText(tuiSupport.renderTaskDetailLines(taskId));
            assertTrue(showText.contains("artifacts/explainer.html"));
            assertTrue(showText.contains("Report generated"));

            String completeMsg = tuiSupport.completeTaskViaHa(taskId);
            assertTrue("Unexpected completeMsg: " + completeMsg, completeMsg.contains("Completed task"));
            CliHarnessSummarySupport.Snapshot afterComplete = tuiSupport.loadSnapshot(true);
            assertEquals(1, afterComplete.getDoneTasks());
            assertEquals(0, afterComplete.getOpenAttention());
        } finally {
            service.close();
        }
    }
}

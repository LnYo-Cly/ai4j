package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class HaCliBridgeAdapterTaskDocsTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    @SuppressWarnings("unchecked")
    public void testReadTaskDocsRecursivelyIncludesHtmlJsonAndSubdirectories() throws Exception {
        Path ws = tempFolder.getRoot().toPath();
        Path taskDir = ws.resolve("harness").resolve("tasks").resolve("task_demo_01-sample-slug");
        Path artifactsDir = taskDir.resolve("artifacts");
        Path executionsDir = taskDir.resolve("executions");
        Files.createDirectories(artifactsDir);
        Files.createDirectories(executionsDir);

        Files.write(artifactsDir.resolve("explainer.html"),
                "<html><body><h1>Demo Report</h1></body></html>".getBytes(StandardCharsets.UTF_8));
        Files.write(artifactsDir.resolve("matrix.md"),
                "# Matrix\n\n| A | B |".getBytes(StandardCharsets.UTF_8));
        Files.write(executionsDir.resolve("exe_001.md"),
                "# Execution 001".getBytes(StandardCharsets.UTF_8));
        Files.write(taskDir.resolve("task_plan.md"),
                "# Plan".getBytes(StandardCharsets.UTF_8));
        Files.write(taskDir.resolve("task-contract.json"),
                "{\"schema\":\"v1\"}".getBytes(StandardCharsets.UTF_8));
        Files.write(taskDir.resolve(".hidden.md"),
                "ignored".getBytes(StandardCharsets.UTF_8));

        HaCliBridgeAdapter adapter = new HaCliBridgeAdapter(ws);
        try {
            Map<String, Object> result = adapter.readTaskDocs("task_demo_01");
            assertEquals("harness/tasks/task_demo_01-sample-slug", result.get("packageDir"));
            List<Map<String, Object>> docs = (List<Map<String, Object>>) result.get("docs");
            assertNotNull(docs);
            assertEquals(5, docs.size());

            // Artifacts come first, then executions, then root files
            assertEquals("artifacts/explainer.html", docs.get(0).get("relativePath"));
            assertEquals("artifacts", docs.get(0).get("dir"));
            assertEquals("html", docs.get(0).get("kind"));
            assertTrue(String.valueOf(docs.get(0).get("content")).contains("Demo Report"));

            assertEquals("artifacts/matrix.md", docs.get(1).get("relativePath"));
            assertEquals("markdown", docs.get(1).get("kind"));

            assertEquals("executions/exe_001.md", docs.get(2).get("relativePath"));
            assertEquals("executions", docs.get(2).get("dir"));

            assertEquals("task_plan.md", docs.get(3).get("relativePath"));
            assertEquals("", docs.get(3).get("dir"));
            assertEquals("markdown", docs.get(3).get("kind"));

            assertEquals("task-contract.json", docs.get(4).get("relativePath"));
            assertEquals("json", docs.get(4).get("kind"));
        } finally {
            adapter.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testParseEventsAndWorkProgressCounts() {
        String eventReceiptJson = "{\"ok\":true,\"evidence\":\"{\\\"rows\\\":["
                + "{\\\"eventId\\\":\\\"ev-1\\\",\\\"revision\\\":3503,\\\"type\\\":\\\"schedule_run_settled\\\",\\\"occurredAt\\\":\\\"2026-11-27T03:21:35.467Z\\\",\\\"entityRefs\\\":[\\\"schedule/builtin\\\"]},"
                + "{\\\"eventId\\\":\\\"ev-2\\\",\\\"revision\\\":3494,\\\"type\\\":\\\"task_completed\\\",\\\"occurredAt\\\":\\\"2026-11-24T01:03:55.103Z\\\",\\\"entityRefs\\\":[\\\"execution/exe_1\\\",\\\"task/task_abc\\\"],\\\"actor\\\":{\\\"executorId\\\":\\\"antigravity\\\"}}"
                + "]}\"}";
        ObjectNode eventReceipt = CliJson.parseObjectOrNull(eventReceiptJson);
        List<Map<String, Object>> events = HaCliBridgeAdapter.parseEvents(eventReceipt);
        assertEquals(1, events.size());
        assertEquals("task_completed", events.get(0).get("type"));
        assertEquals("task", events.get(0).get("entityType"));
        assertEquals("task_abc", events.get(0).get("entityId"));
        assertEquals("antigravity", events.get(0).get("actorLabel"));
        assertTrue(((Number) events.get(0).get("timestampEpochMs")).longValue() > 0L);

        String workReceiptJson = "{\"ok\":true,\"rows\":[{\"taskId\":\"work_1\",\"title\":\"Core Refactor\",\"status\":\"active\",\"taskCount\":20,\"counts\":{\"done\":17,\"executing\":1,\"pending\":1,\"blocked\":0,\"planned\":1,\"cancelled\":0},\"lastActivityAt\":\"2026-11-24T01:03:55.103Z\"}]}";
        ObjectNode workReceipt = CliJson.parseObjectOrNull(workReceiptJson);
        Map<String, Object> progressMap = new LinkedHashMap<String, Object>();
        List<Map<String, Object>> works = HaCliBridgeAdapter.parseWorks(workReceipt, progressMap);
        assertEquals(1, works.size());
        Map<String, Object> prog = (Map<String, Object>) progressMap.get("work_1");
        assertNotNull(prog);
        assertEquals(Integer.valueOf(17), prog.get("doneTasks"));
        assertEquals(Integer.valueOf(1), prog.get("executingTasks"));
        assertEquals(Integer.valueOf(1), prog.get("pendingTasks"));
        assertTrue(((Number) prog.get("lastActivityAtEpochMs")).longValue() > 0L);
    }

    @Test
    public void testExtractConciseTaskGoalSkipsFrontmatterAndReadsGoalSection() throws Exception {
        Path ws = tempFolder.getRoot().toPath();
        Path taskDir = ws.resolve("harness").resolve("tasks").resolve("task_goal_demo");
        Files.createDirectories(taskDir);
        Files.write(taskDir.resolve("task_plan.md"),
                ("---\ntitle: Demo\n---\n\n# Demo Title\n\nTask Contract: v1\n\n## Goal\n\nMake the Harness GUI focus on human judgment and daily progress.\n\n## Context\nDetails\n")
                        .getBytes(StandardCharsets.UTF_8));
        String goal = HaCliBridgeAdapter.extractConciseTaskGoal(ws, "harness/tasks/task_goal_demo");
        assertEquals("Make the Harness GUI focus on human judgment and daily progress.", goal);
    }

    @Test
    public void testParseFactsDirectoryExtractsActiveFactsAndSkipsArchived() throws Exception {
        Path ws = tempFolder.getRoot().toPath();
        Path factsDir = ws.resolve("harness").resolve("facts");
        Files.createDirectories(factsDir);
        Files.write(factsDir.resolve("F-TEST0001.md"),
                ("# Facts\n\n### F-TEST0001\n\n"
                        + "- Statement: Bounded reads prevent multi-megabyte allocations during projection.\n"
                        + "- Evidence source: HaCliBridgeAdapter.readPrefixBytes\n"
                        + "- Observed at: 2026-11-29T01:00:00.000Z\n"
                        + "- Confidence: high\n"
                        + "- State: standing\n"
                        + "- Task: task_abc123\n").getBytes(StandardCharsets.UTF_8));
        Files.write(factsDir.resolve("F-TEST0002.md"),
                ("# Facts\n\n### F-TEST0002\n\n"
                        + "- Statement: Archived fact should be skipped.\n"
                        + "- State: archived\n").getBytes(StandardCharsets.UTF_8));

        List<Map<String, Object>> facts = HaCliBridgeAdapter.parseFactsDirectory(ws);
        assertEquals(1, facts.size());
        assertEquals("F-TEST0001", facts.get(0).get("factId"));
        assertEquals("task_abc123", facts.get(0).get("taskId"));
        assertEquals("high", facts.get(0).get("confidence"));
        assertTrue(String.valueOf(facts.get(0).get("statement")).contains("Bounded reads"));
    }
}

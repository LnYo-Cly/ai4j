package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.session.FileCodingSessionStore;
import io.github.lnyocly.ai4j.cli.session.StoredCodingSession;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * W06 regression & contract suite covering:
 * <ul>
 *   <li>T09: Session-Task weak-reference index, non-cascading archive/delete, and cross-session full task recovery</li>
 *   <li>T11: Honest versioned Deliverable DTOs ({@code submissionVersion}, {@code availabilityScope},
 *       {@code producer}, {@code accessibleLocation}, {@code verificationSummary}, {@code uncoveredItems})</li>
 * </ul>
 */
public class W06SessionTaskRecoveryTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;
    private Path isolatedHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        isolatedHome = tempFolder.newFolder("home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void testSessionMetadataWeakTaskIndexPersistsAcrossReloadAndArchiveDoesNotDropLinks() throws Exception {
        Path ws = tempFolder.newFolder("ws-meta-weak-index").toPath();
        SessionMetadataStore store = new SessionMetadataStore(ws);
        store.rename("sess-old-1", "Refactor auth timeout");
        store.linkTask("sess-old-1", "task_alpha");
        store.linkTask("sess-old-1", "task_beta");
        store.linkTask("sess-active-2", "task_beta");

        SessionMetadataStore.SessionMeta archived = store.setArchived("sess-old-1", true);
        assertTrue(archived.archived);
        assertTrue("archivedAt must be recorded when archiving", archived.archivedAt > 0L);
        assertFalse("archived session must be unpinned", archived.pinned);
        assertEquals("task_beta", archived.lastTaskId);
        assertEquals(Arrays.asList("task_alpha", "task_beta"), archived.linkedTaskIds);

        // Reload from disk to verify durable JSON persistence
        SessionMetadataStore reloaded = new SessionMetadataStore(ws);
        SessionMetadataStore.SessionMeta meta1 = reloaded.get("sess-old-1");
        assertNotNull(meta1);
        assertTrue(meta1.archived);
        assertEquals(archived.archivedAt, meta1.archivedAt);
        assertEquals("task_beta", meta1.lastTaskId);
        assertEquals(Arrays.asList("task_alpha", "task_beta"), meta1.linkedTaskIds);

        List<String> alphaSessions = reloaded.findSessionsForTask("task_alpha");
        assertEquals(Collections.singletonList("sess-old-1"), alphaSessions);

        List<String> betaSessions = reloaded.findSessionsForTask("task_beta");
        assertEquals(2, betaSessions.size());
        assertTrue(betaSessions.contains("sess-old-1"));
        assertTrue(betaSessions.contains("sess-active-2"));

        List<String> resumableIds = reloaded.findResumableTaskIds();
        assertTrue(resumableIds.contains("task_alpha"));
        assertTrue(resumableIds.contains("task_beta"));

        List<Map<String, Object>> resumableRefs = reloaded.findResumableTasks();
        Map<String, Object> alphaRef = findByKey(resumableRefs, "taskId", "task_alpha");
        assertNotNull(alphaRef);
        assertEquals(Boolean.TRUE, alphaRef.get("lastSessionArchived"));
        assertEquals("sess-old-1", alphaRef.get("lastSessionId"));
        assertEquals("Refactor auth timeout", alphaRef.get("lastSessionTitle"));

        // Unarchive resets archivedAt and preserves task links
        SessionMetadataStore.SessionMeta unarchived = reloaded.setArchived("sess-old-1", false);
        assertFalse(unarchived.archived);
        assertEquals(0L, unarchived.archivedAt);
        assertEquals(Arrays.asList("task_alpha", "task_beta"), unarchived.linkedTaskIds);

        // Unlink only removes weak link
        SessionMetadataStore.SessionMeta unlinked = reloaded.unlinkTask("sess-old-1", "task_beta");
        assertEquals(Collections.singletonList("task_alpha"), unlinked.linkedTaskIds);
        assertEquals("task_alpha", unlinked.lastTaskId);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testT09ArchiveAndDeleteSessionNeverCascadeCloseTaskAndNewSessionRecoversFullContext() throws Exception {
        Path ws = tempFolder.newFolder("ws-t09-recovery").toPath();
        // Seed a persisted session so /sessions lists and delete works cleanly
        Path sessionsDir = ws.resolve(".ai4j").resolve("sessions");
        new FileCodingSessionStore(sessionsDir).save(
                StoredCodingSession.builder()
                        .sessionId("sess-origin-09")
                        .provider("openai")
                        .protocol("chat")
                        .model("mock-gpt")
                        .workspace(ws.toString())
                        .summary("Fix checkout retry storm")
                        .createdAtEpochMs(System.currentTimeMillis() - 60000L)
                        .updatedAtEpochMs(System.currentTimeMillis() - 10000L)
                        .build()
        );

        try (TuiBridgeService service = new TuiBridgeService(
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                "openai",
                "chat",
                "mock-gpt",
                "test-local-key",
                "http://127.0.0.1:9999/",
                ApprovalMode.SAFE,
                false,
                false)) {

            // 1. Create governed task linked to sess-origin-09 with constraints & plan checklist
            ObjectNode createParams = CliJson.newObject();
            createParams.put("title", "Stabilize checkout retry storm");
            createParams.put("goal", "Eliminate duplicate payment retries while keeping idempotency intact");
            createParams.put("plan", "- [x] Add idempotency key check\n- [ ] Verify 503 backoff under soak test");
            createParams.put("primarySessionId", "sess-origin-09");
            createParams.put("autoStart", true);
            ObjectNode metaNode = CliJson.newObject();
            ArrayNode constraintsArr = CliJson.newArray();
            constraintsArr.add("Must remain Java 8 compatible");
            constraintsArr.add("Do not alter payment webhook signature format");
            metaNode.set("constraints", constraintsArr);
            createParams.set("metadata", metaNode);

            Map<String, Object> created = service.handleRequest("harness.task.create", createParams);
            Map<String, Object> createdTask = (Map<String, Object>) created.get("task");
            String taskId = String.valueOf(createdTask.get("taskId"));
            assertNotNull(taskId);
            assertEquals("sess-origin-09", createdTask.get("primarySessionId"));

            // Record fact, accepted decision, evidence, and two versioned submissions (v1 & v2)
            ObjectNode factP = CliJson.newObject();
            factP.put("taskId", taskId);
            factP.put("statement", "Duplicate retries occurred when HTTP 503 lacked jittered backoff.");
            factP.put("source", "load-test");
            service.handleRequest("harness.fact.record", factP);

            ObjectNode decP = CliJson.newObject();
            decP.put("taskId", taskId);
            decP.put("question", "Retry backoff strategy");
            decP.put("chosenOption", "Exponential jitter capped at 8s");
            decP.put("rationale", "Prevents thundering herd across replicas");
            Map<String, Object> decRes = service.handleRequest("harness.decision.propose", decP);
            String decisionId = String.valueOf(((Map<String, Object>) decRes.get("decision")).get("decisionId"));
            ObjectNode resolveDecP = CliJson.newObject();
            resolveDecP.put("decisionId", decisionId);
            resolveDecP.put("status", "ACCEPTED");
            service.handleRequest("harness.decision.resolve", resolveDecP);

            // Record evidence directly through gateway
            HarnessControlPlaneService cp = service.getHarnessControlPlane();
            io.github.lnyocly.ai4j.harness.EvidenceRecord evRec = cp.getGateway().recordEvidence(
                    io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec.builder()
                            .scopeKey(cp.getScopeKey())
                            .taskId(taskId)
                            .kind("test_report")
                            .summary("mvn test RetryPolicyTest: 14 passed, 0 failed")
                            .location("target/surefire-reports/RetryPolicyTest.txt")
                            .build(),
                    HarnessActor.agent("terra")
            );

            // Submission v1 (local-only draft)
            ObjectNode sub1 = CliJson.newObject();
            sub1.put("taskId", taskId);
            sub1.put("completionClaim", "Added idempotency guard and unit tests");
            sub1.put("verificationNotes", "mvn -pl ai4j-cli -Dtest=RetryPolicyTest test PASS");
            sub1.set("deliverables", CliJson.newArray().add("reports/retry-draft.html"));
            sub1.set("evidenceIds", CliJson.newArray().add(evRec.getEvidenceId()));
            sub1.set("knownGaps", CliJson.newArray().add("Soak test under 503 storm not executed yet"));
            try (DaemonAuthContext.Scope ignored = DaemonAuthContext.enter(DaemonAuthContext.agent("terra"))) {
                service.handleRequest("harness.task.submit", sub1);
            }

            // Return to ACTIVE and submit v2 with mixed scopes (LOCAL_ONLY, CENTER_PUBLISHED, REPO_REF)
            ObjectNode transActive = CliJson.newObject();
            transActive.put("taskId", taskId);
            transActive.put("status", "ACTIVE");
            transActive.put("reason", "Add center report and repo commit ref");
            service.handleRequest("harness.task.transition", transActive);

            ObjectNode sub2 = CliJson.newObject();
            sub2.put("taskId", taskId);
            sub2.put("completionClaim", "Published checkout retry report and verified backoff");
            sub2.put("verificationNotes", "mvn test + bench smoke passed (14/14)");
            sub2.set("deliverables", CliJson.newArray()
                    .add("reports/local-trace.html")
                    .add("https://center.ai4j.io/artifacts/checkout-retry-v2.html")
                    .add("commit:a1b2c3d4e5"));
            sub2.set("evidenceIds", CliJson.newArray().add(evRec.getEvidenceId()));
            sub2.set("residualRisks", CliJson.newArray().add("Production staging soak test pending"));
            try (DaemonAuthContext.Scope ignored = DaemonAuthContext.enter(DaemonAuthContext.agent("terra"))) {
                service.handleRequest("harness.task.submit", sub2);
            }

            // 2. Archive sess-origin-09 — MUST NOT cascade-close or mutate task
            ObjectNode archiveP = CliJson.newObject();
            archiveP.put("sessionId", "sess-origin-09");
            archiveP.put("archived", true);
            Map<String, Object> archiveRes = service.handleRequest("session.archive", archiveP);
            assertEquals(Boolean.TRUE, archiveRes.get("tasksPreserved"));

            TaskRecord taskAfterArchive = cp.getGateway().getTask(taskId);
            assertNotNull(taskAfterArchive);
            assertEquals("IN_REVIEW", taskAfterArchive.getStatus().name());
            assertEquals(1, cp.getGateway().listEvidenceInScope(cp.getScopeKey()).size());

            // Verify /sessions reflects archived + archivedAt + linkedTaskIds
            List<Map<String, Object>> sessionsList = (List<Map<String, Object>>) archiveRes.get("sessions");
            Map<String, Object> archivedRow = findByKey(sessionsList, "sessionId", "sess-origin-09");
            assertNotNull(archivedRow);
            assertEquals(Boolean.TRUE, archivedRow.get("archived"));
            assertNotNull(archivedRow.get("archivedAt"));
            List<String> rowLinkedTasks = (List<String>) archivedRow.get("linkedTaskIds");
            assertNotNull(rowLinkedTasks);
            assertTrue(rowLinkedTasks.contains(taskId));

            // 3. Open a brand-new session (session.clear) and recover full task context from overview
            service.handleRequest("session.clear", CliJson.newObject());
            Map<String, Object> overview = service.handleRequest("harness.overview", CliJson.newObject());
            List<Map<String, Object>> tasks = (List<Map<String, Object>>) overview.get("tasks");
            Map<String, Object> recoveredTask = findByKey(tasks, "taskId", taskId);
            assertNotNull("Task must remain visible in brand-new session overview", recoveredTask);
            assertEquals("IN_REVIEW", recoveredTask.get("status"));
            assertEquals(Boolean.TRUE, recoveredTask.get("primarySessionArchived"));
            assertNotNull(recoveredTask.get("primarySessionArchivedAt"));
            assertEquals(Boolean.TRUE, recoveredTask.get("resumableAcrossSessions"));
            assertEquals("v2", recoveredTask.get("latestSubmissionVersion"));

            Map<String, Object> ctx = (Map<String, Object>) recoveredTask.get("resumableContext");
            assertNotNull("resumableContext must be attached for T09 recovery", ctx);
            assertEquals("sess-origin-09", ctx.get("originSessionId"));
            assertEquals(Boolean.TRUE, ctx.get("originSessionArchived"));

            List<String> results = (List<String>) ctx.get("results");
            assertTrue(results.contains("Published checkout retry report and verified backoff"));
            assertTrue(results.contains("Duplicate retries occurred when HTTP 503 lacked jittered backoff."));

            List<String> constraints = (List<String>) ctx.get("constraints");
            assertTrue(constraints.contains("Must remain Java 8 compatible"));
            assertTrue(containsSubstring(constraints, "Exponential jitter capped at 8s"));

            List<Map<String, Object>> evList = (List<Map<String, Object>>) ctx.get("evidence");
            assertEquals(1, evList.size());
            assertEquals(evRec.getEvidenceId(), evList.get(0).get("evidenceId"));

            List<String> unfinished = (List<String>) ctx.get("unfinishedItems");
            assertTrue(unfinished.contains("Production staging soak test pending"));
            assertTrue(unfinished.contains("Verify 503 backoff under soak test"));

            // Verify versioned submissions & honest deliverable scopes (T11)
            List<Map<String, Object>> subs = (List<Map<String, Object>>) overview.get("submissions");
            assertEquals(2, subs.size());
            List<Map<String, Object>> delivs = (List<Map<String, Object>>) ctx.get("deliverables");
            assertEquals(4, delivs.size());

            Map<String, Object> localDeliv = findByKey(delivs, "accessibleLocation", "reports/local-trace.html");
            assertNotNull(localDeliv);
            assertEquals("v2", localDeliv.get("submissionVersion"));
            assertEquals(SessionDeliverableSupport.SCOPE_LOCAL_ONLY, localDeliv.get("availabilityScope"));
            assertEquals("agent:terra", localDeliv.get("producer"));
            assertEquals("mvn test + bench smoke passed (14/14)", localDeliv.get("verificationSummary"));
            assertTrue(((List<String>) localDeliv.get("uncoveredItems")).contains("Production staging soak test pending"));

            Map<String, Object> centerDeliv = findByKey(delivs, "accessibleLocation", "https://center.ai4j.io/artifacts/checkout-retry-v2.html");
            assertNotNull(centerDeliv);
            assertEquals("v2", centerDeliv.get("submissionVersion"));
            assertEquals(SessionDeliverableSupport.SCOPE_CENTER_PUBLISHED, centerDeliv.get("availabilityScope"));

            Map<String, Object> repoDeliv = findByKey(delivs, "accessibleLocation", "commit:a1b2c3d4e5");
            assertNotNull(repoDeliv);
            assertEquals("v2", repoDeliv.get("submissionVersion"));
            assertEquals(SessionDeliverableSupport.SCOPE_REPO_REF, repoDeliv.get("availabilityScope"));

            Map<String, Object> v1Draft = findByKey(delivs, "accessibleLocation", "reports/retry-draft.html");
            assertNotNull(v1Draft);
            assertEquals("v1", v1Draft.get("submissionVersion"));
            assertEquals(SessionDeliverableSupport.SCOPE_LOCAL_ONLY, v1Draft.get("availabilityScope"));

            // 4. Delete sess-origin-09 — MUST NOT cascade-close or remove the task or evidence!
            ObjectNode delP = CliJson.newObject();
            delP.put("sessionId", "sess-origin-09");
            Map<String, Object> delRes = service.handleRequest("session.delete", delP);
            assertEquals(Boolean.TRUE, delRes.get("deleted"));
            assertEquals(Boolean.TRUE, delRes.get("tasksPreserved"));

            TaskRecord taskAfterDelete = cp.getGateway().getTask(taskId);
            assertNotNull("Deleting session must NEVER delete governed task", taskAfterDelete);
            assertEquals("IN_REVIEW", taskAfterDelete.getStatus().name());
            assertEquals(1, cp.getGateway().listEvidenceInScope(cp.getScopeKey()).size());

            // 5. Rebind task into brand-new session sess-new-10 via transition
            ObjectNode resumeP = CliJson.newObject();
            resumeP.put("taskId", taskId);
            resumeP.put("status", "ACTIVE");
            resumeP.put("primarySessionId", "sess-new-10");
            resumeP.put("reason", "Resumed in new session");
            Map<String, Object> resumedRes = service.handleRequest("harness.task.transition", resumeP);
            Map<String, Object> resumedTask = (Map<String, Object>) resumedRes.get("task");
            assertEquals("sess-new-10", resumedTask.get("primarySessionId"));
            assertEquals(Boolean.FALSE, resumedTask.get("primarySessionArchived"));
            assertTrue(((List<String>) resumedTask.get("linkedSessionIds")).contains("sess-new-10"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testT11DeliverableHonestyPreventsLocalPathSpoofingAndPreservesMetadataOnReplay() {
        // 1. Raw local paths & spoofed CENTER_PUBLISHED on local file downgrade honestly to LOCAL_ONLY
        Map<String, Object> spoofed = new LinkedHashMap<String, Object>();
        spoofed.put("id", "d-local-spoof");
        spoofed.put("title", "Local Report");
        spoofed.put("path", "C:\\temp\\secret-local-report.html");
        spoofed.put("availabilityScope", "CENTER_PUBLISHED");
        spoofed.put("submissionVersion", Integer.valueOf(2));
        spoofed.put("producer", "agent:terra");
        spoofed.put("verificationSummary", "bun test: 12 pass");
        spoofed.put("uncoveredItems", Arrays.asList("Mobile Safari check", "Offline retry"));

        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        SessionDeliverableSupport.register(list, spoofed, "turn-1", "sess-1");
        assertEquals(1, list.size());
        Map<String, Object> norm = list.get(0);
        assertEquals(SessionDeliverableSupport.SCOPE_LOCAL_ONLY, norm.get("availabilityScope"));
        assertEquals("C:\\temp\\secret-local-report.html", norm.get("accessibleLocation"));
        assertEquals("v2", norm.get("submissionVersion"));
        assertEquals("agent:terra", norm.get("producer"));
        assertEquals("bun test: 12 pass", norm.get("verificationSummary"));
        assertEquals(Arrays.asList("Mobile Safari check", "Offline retry"), norm.get("uncoveredItems"));

        // 2. Loopback URL is honestly LOCAL_ONLY (never remote cross-device URL)
        Map<String, Object> loopback = new LinkedHashMap<String, Object>();
        loopback.put("id", "d-loopback");
        loopback.put("title", "Loopback Preview");
        loopback.put("path", "reports/preview.html");
        loopback.put("accessibleLocation", "http://127.0.0.1:4173/api/files/raw?path=reports/preview.html");
        SessionDeliverableSupport.normalizeDeliverable(loopback, "agent:local", null);
        assertEquals(SessionDeliverableSupport.SCOPE_LOCAL_ONLY, loopback.get("availabilityScope"));
        assertEquals("reports/preview.html", loopback.get("accessibleLocation"));

        // 3. Center URL -> CENTER_PUBLISHED; Git PR / commit -> REPO_REF
        Map<String, Object> center = new LinkedHashMap<String, Object>();
        center.put("id", "d-center");
        center.put("title", "Published Bundle");
        center.put("accessibleLocation", "center://acme/artifacts/art-88");
        SessionDeliverableSupport.normalizeDeliverable(center, "agent:terra", "1");
        assertEquals(SessionDeliverableSupport.SCOPE_CENTER_PUBLISHED, center.get("availabilityScope"));
        assertEquals("v1", center.get("submissionVersion"));

        Map<String, Object> repo = new LinkedHashMap<String, Object>();
        repo.put("id", "d-repo");
        repo.put("title", "PR #42");
        repo.put("accessibleLocation", "https://github.com/acme/ai4j-sdk/pull/42");
        SessionDeliverableSupport.normalizeDeliverable(repo, "agent:terra", "v3");
        assertEquals(SessionDeliverableSupport.SCOPE_REPO_REF, repo.get("availabilityScope"));
        assertEquals("v3", repo.get("submissionVersion"));

        // 4. Event replay preserves uncoveredItems array and honest fields
        Map<String, Object> toolJson = new LinkedHashMap<String, Object>();
        toolJson.put("presented", Boolean.TRUE);
        toolJson.put("deliverable", norm);
        SessionEvent ev = SessionEvent.builder()
                .sessionId("sess-1")
                .turnId("turn-1")
                .type(SessionEventType.TOOL_RESULT)
                .payload(Collections.<String, Object>singletonMap("output", CliJson.toJson(toolJson)))
                .build();
        List<Map<String, Object>> replayed = new ArrayList<Map<String, Object>>();
        SessionDeliverableSupport.restoreFromSessionEvents(replayed, Collections.singletonList(ev), "sess-1");
        assertEquals(1, replayed.size());
        assertEquals(SessionDeliverableSupport.SCOPE_LOCAL_ONLY, replayed.get(0).get("availabilityScope"));
        assertEquals("v2", replayed.get(0).get("submissionVersion"));
        assertEquals(Arrays.asList("Mobile Safari check", "Offline retry"), replayed.get(0).get("uncoveredItems"));

        // 5. HarnessOverlapBridgeSupport.attachSubmissionDeliverables keeps deliverables[] and stamps honest deliverableDtos[]
        ObjectNode subP = CliJson.newObject();
        subP.put("taskId", "task_w06");
        subP.put("actor", "agent:terra");
        subP.put("verificationNotes", "mvn test PASS");
        subP.set("knownGaps", CliJson.newArray().add("Windows ARM64 build not run"));
        Map<String, Object> diffInfo = new LinkedHashMap<String, Object>();
        diffInfo.put("files", Arrays.asList("src/Foo.java", "commit:deadbeef1"));
        HarnessOverlapBridgeSupport.attachSubmissionDeliverables(subP, diffInfo);

        assertEquals(2, subP.get("deliverables").size());
        assertEquals("v1", subP.get("submissionVersion").asText());
        JsonNode dtos = subP.get("deliverableDtos");
        assertNotNull(dtos);
        assertEquals(2, dtos.size());
        assertEquals("LOCAL_ONLY", dtos.get(0).get("availabilityScope").asText());
        assertEquals("src/Foo.java", dtos.get(0).get("accessibleLocation").asText());
        assertEquals("agent:terra", dtos.get(0).get("producer").asText());
        assertEquals("Windows ARM64 build not run", dtos.get(0).get("uncoveredItems").get(0).asText());
        assertEquals("REPO_REF", dtos.get(1).get("availabilityScope").asText());
        assertEquals("commit:deadbeef1", dtos.get(1).get("accessibleLocation").asText());
    }

    private static Map<String, Object> findByKey(List<Map<String, Object>> list, String key, String expected) {
        if (list == null) {
            return null;
        }
        for (Map<String, Object> item : list) {
            if (item != null && expected.equals(String.valueOf(item.get(key)))) {
                return item;
            }
        }
        return null;
    }

    private static boolean containsSubstring(List<String> list, String needle) {
        if (list == null) {
            return false;
        }
        for (String s : list) {
            if (s != null && s.contains(needle)) {
                return true;
            }
        }
        return false;
    }
}

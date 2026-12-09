package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.dispatch.DispatchRequest;
import io.github.lnyocly.ai4j.harness.dispatch.DispatchResult;
import io.github.lnyocly.ai4j.harness.dispatch.HarnessDispatchService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Verifies RFC #4998 built-in Java SDK Harness overlap extraction, guardrails,
 * bounded candidate scans, exclusions, dispatch XML budgeting, and agenda/wake digests.
 */
public class TaskSurfaceOverlapEngineTest {

    private static HarnessCommandGateway newMemoryGateway() {
        final HarnessState[] holder = new HarnessState[]{
                HarnessState.builder().harnessId("mem-overlap").build()
        };
        HarnessStore store = new HarnessStore() {
            @Override
            public synchronized HarnessState load() {
                return holder[0].copy();
            }

            @Override
            public synchronized HarnessState update(HarnessStateMutation mutation) {
                HarnessState next = holder[0].copy();
                mutation.apply(next);
                next.setVersion(next.getVersion() + 1L);
                holder[0] = next;
                return next.copy();
            }
        };
        return new HarnessCommandGateway(store);
    }

    private static HarnessCommandGateway newJdbcGateway() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:overlap_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(ds)
                .harnessId("jdbc-overlap")
                .autoInitializeSchema(true)
                .build();
        return new HarnessCommandGateway(store);
    }

    @Test
    public void extractsSectionAwarePolyglotPathsWithForbiddenExclusionsAndDirPrefixes() {
        String plan = "# Plan\n"
                + "## Required Reading\n"
                + "- ai4j-core/src/main/java/ReadOnlyRef.java\n"
                + "## Context\n"
                + "- docs/background.md\n"
                + "## Execution Surface\n"
                + "- pom.xml\n"
                + "- payment-service/src/main/java/com/acme/pay/RetryIdempotencyGuard.java\n"
                + "- ai4j-desktop/src/components/next-gen-preview/**\n"
                + "- 禁区：严禁修改 payment-service/src/main/java/com/acme/pay/LedgerCore.java\n"
                + "- Forbidden: Do not modify ai4j-cli/src/main/java/SecretConfig.java\n"
                + "- harness/tasks/task_1/task_plan.md\n"
                + "## Constraints\n"
                + "- Never touch ai4j-agent/src/main/java/AgentRuntime.java\n";

        DeclaredWriteSurfaceExtractor.ExtractedSurface surface =
                DeclaredWriteSurfaceExtractor.extractCached(plan);

        Assert.assertEquals(
                Collections.singletonList("payment-service/src/main/java/com/acme/pay/RetryIdempotencyGuard.java"),
                surface.getBusinessFiles());
        Assert.assertEquals(
                Collections.singletonList("ai4j-desktop/src/components/next-gen-preview/"),
                surface.getDirectoryPrefixes());
        Assert.assertEquals(
                Collections.singletonList("pom.xml"),
                surface.getHotspotFiles());

        // Business files sort before directory prefixes and hotspots
        List<String> ordered = surface.allDeclaredOrdered();
        Assert.assertEquals("payment-service/src/main/java/com/acme/pay/RetryIdempotencyGuard.java", ordered.get(0));
        Assert.assertEquals("ai4j-desktop/src/components/next-gen-preview/", ordered.get(1));
        Assert.assertEquals("pom.xml", ordered.get(2));
    }

    @Test
    public void detectsCrossEdgePreEditAndSubmitBundleOverlapsAndRespectsExclusions() {
        HarnessCommandGateway gw = newJdbcGateway();
        HarnessActor owner = HarnessActor.human("owner");

        TaskRecord taskA = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task_a")
                .scopeKey("repo-main")
                .title("Fix retry idempotency")
                .goal("Update payment retry guard")
                .plan("## Execution Surface\n- payment/src/main/java/RetryGuard.java\n- pom.xml\n")
                .targetNodeId("edge-1")
                .build(), owner);
        ExecutionRecord execA = gw.createExecution(HarnessExecutionSpec.builder()
                .taskId(taskA.getTaskId())
                .scopeKey("repo-main")
                .targetNodeId("edge-1")
                .build(), owner);
        gw.claimExecution(execA.getExecutionId(), "worker-1", 60_000L);

        TaskRecord taskB = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task_b")
                .scopeKey("repo-main")
                .title("Add payment retry metrics")
                .goal("Instrument payment retry guard")
                .plan("## Execution Surface\n- payment/src/main/java/RetryGuard.java\n")
                .targetNodeId("edge-2")
                .build(), owner);
        ExecutionRecord execB = gw.createExecution(HarnessExecutionSpec.builder()
                .taskId(taskB.getTaskId())
                .scopeKey("repo-main")
                .targetNodeId("edge-2")
                .build(), owner);
        gw.claimExecution(execB.getExecutionId(), "worker-2", 60_000L);

        // Directory prefix match (MEDIUM confidence)
        TaskRecord taskC = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task_c")
                .scopeKey("repo-main")
                .title("Refactor payment package")
                .goal("Clean up payment folder")
                .plan("## Execution Surface\n- payment/src/main/java/**\n")
                .targetNodeId("center")
                .build(), owner);
        ExecutionRecord execC = gw.createExecution(HarnessExecutionSpec.builder()
                .taskId(taskC.getTaskId())
                .scopeKey("repo-main")
                .targetNodeId("center")
                .build(), owner);
        gw.claimExecution(execC.getExecutionId(), "worker-3", 60_000L);

        // Dormant PLANNED task must NOT appear in active agenda overlaps
        gw.createTask(HarnessTaskSpec.builder()
                .taskId("task_planned")
                .scopeKey("repo-main")
                .title("Backlog retry refactor")
                .plan("## Execution Surface\n- payment/src/main/java/RetryGuard.java\n")
                .build(), owner);

        SupervisoryAgenda agenda = gw.projectAgenda("owner", "repo-main");
        Assert.assertTrue("overlaps must not inflate awaitingRuling", agenda.getAwaitingRuling().isEmpty());
        Assert.assertFalse(agenda.isSurfaceOverlapsTruncated());
        Assert.assertEquals(3, agenda.getSurfaceOverlaps().size());
        SurfaceOverlapAdvisory top = agenda.getSurfaceOverlaps().get(0);
        Assert.assertEquals(SurfaceOverlapAdvisory.CONFIDENCE_HIGH, top.getConfidence());
        Assert.assertEquals(Collections.singletonList("payment/src/main/java/RetryGuard.java"), top.getPaths());

        // Adding DEPENDS_ON between task_b -> task_a removes that pair immediately (zero WAL overlap events)
        gw.addRelation(HarnessRelationSpec.builder()
                .scopeKey("repo-main")
                .fromKind(EntityKind.TASK).fromId("task_b")
                .toKind(EntityKind.TASK).toId("task_a")
                .type(RelationType.DEPENDS_ON)
                .build(), owner);

        SupervisoryAgenda afterDep = gw.projectAgenda("owner", "repo-main");
        for (SurfaceOverlapAdvisory ov : afterDep.getSurfaceOverlaps()) {
            boolean isAB = ("task_a".equals(ov.getTaskId()) && "task_b".equals(ov.getTargetTaskId()))
                    || ("task_b".equals(ov.getTaskId()) && "task_a".equals(ov.getTargetTaskId()));
            Assert.assertFalse("DEPENDS_ON pair must be excluded", isAB);
        }

        // Submitted deliverables elevate source to submit_bundle
        gw.submitTask("task_a", execA.getExecutionId(), HarnessSubmissionSpec.builder()
                .completionClaim("Done")
                .deliverables(Arrays.asList("payment/src/main/java/RetryGuard.java"))
                .build(), HarnessActor.agent("worker-1"));
        SurfaceOverlapReport cHits = gw.findTaskSurfaceOverlaps("task_c");
        boolean foundSubmitSource = false;
        for (SurfaceOverlapAdvisory ov : cHits.getOverlaps()) {
            if ("task_a".equals(ov.getTargetTaskId())
                    && SurfaceOverlapAdvisory.SOURCE_SUBMIT_BUNDLE.equals(ov.getSource())) {
                foundSubmitSource = true;
            }
        }
        Assert.assertTrue("Submitted deliverables must surface as submit_bundle", foundSubmitSource);
    }

    @Test
    public void previewsCreateTimeOverlapsInjectsDispatchCollisionXmlAndBoundsWakeDigest() {
        HarnessCommandGateway gw = newJdbcGateway();
        HarnessActor owner = HarnessActor.human("owner");

        TaskRecord existing = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task_live_1")
                .scopeKey("repo-main")
                .title("支付回调幂等并发防重扣修复")
                .goal("修复 payment/RetryGuard.java 并发重放问题")
                .plan("## Execution Surface\n- payment/src/main/java/RetryGuard.java\n")
                .targetNodeId("edge-1")
                .build(), owner);
        ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                .taskId(existing.getTaskId())
                .scopeKey("repo-main")
                .targetNodeId("edge-1")
                .build(), owner);
        gw.claimExecution(exec.getExecutionId(), "worker-1", 60_000L);

        // Pre-create preview catches CJK bigram + title overlap even without file path
        SurfaceOverlapReport preview = gw.previewCreateTaskOverlaps(
                "repo-main",
                "支付回调幂等重放日志增强",
                "补充支付回调防重扣告警指标",
                null,
                null);
        Assert.assertEquals(1, preview.getOverlaps().size());
        Assert.assertEquals("task_live_1", preview.getOverlaps().get(0).getTargetTaskId());
        Assert.assertTrue(preview.getOverlaps().get(0).getTokenOverlapScore() >= 2);

        // Dispatch attaches advisory <collisions> XML without blocking
        TaskRecord incoming = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task_live_2")
                .scopeKey("repo-main")
                .title("Secondary retry adjustment")
                .plan("## Execution Surface\n- payment/src/main/java/RetryGuard.java\n")
                .build(), owner);
        HarnessDispatchService dispatchService = new HarnessDispatchService(gw);
        DispatchResult dispatchResult = dispatchService.dispatch(DispatchRequest.builder()
                .taskId(incoming.getTaskId())
                .scopeKey("repo-main")
                .requireEligibleNode(false)
                .build(), owner);
        Assert.assertNotNull(dispatchResult.getCollisionContextXml());
        Assert.assertTrue(dispatchResult.getCollisionContextXml().contains("<collision ref=\"task/task_live_1\""));
        Assert.assertTrue(dispatchResult.getCollisionContextXml().contains("node=\"edge-1\""));
        Assert.assertTrue(dispatchResult.getCollisionContextXml().contains("confidence=\"high\""));
        Assert.assertTrue(dispatchResult.getCollisionContextXml().getBytes(StandardCharsets.UTF_8).length
                <= TaskSurfaceOverlapEngine.DISPATCH_COLLISION_BUDGET_BYTES);

        // Resident wake digest stays strictly <= 2 KiB and omits foreign plan prose
        String wake = gw.buildResidentWakeDigest("repo-main");
        Assert.assertTrue(wake.contains("## Active Fleet Snapshot"));
        Assert.assertTrue(wake.contains("task_live_1"));
        Assert.assertTrue(wake.getBytes(StandardCharsets.UTF_8).length
                <= TaskSurfaceOverlapEngine.WAKE_DIGEST_BUDGET_BYTES);
    }

    @Test
    public void signalsHonestTruncationWhenActiveTasksExceedCap64() {
        HarnessCommandGateway gw = newMemoryGateway();
        HarnessActor owner = HarnessActor.human("owner");
        for (int i = 0; i < 66; i++) {
            TaskRecord t = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task_cap_" + i)
                    .scopeKey("repo-cap")
                    .title("Concurrent task " + i)
                    .plan("## Execution Surface\n- module/src/SharedService.java\n")
                    .build(), owner);
            ExecutionRecord e = gw.createExecution(HarnessExecutionSpec.builder()
                    .taskId(t.getTaskId())
                    .scopeKey("repo-cap")
                    .build(), owner);
            gw.claimExecution(e.getExecutionId(), "w-" + i, 60_000L);
        }

        SurfaceOverlapReport report = gw.projectSurfaceOverlaps("repo-cap");
        Assert.assertTrue("Over 64 active tasks must set truncated=true", report.isTruncated());
        Assert.assertEquals(TaskSurfaceOverlapEngine.MAX_OVERLAP_CANDIDATE_TASKS, report.getCandidateCount());
        String xml = TaskSurfaceOverlapEngine.renderCollisionContextXml(report);
        Assert.assertTrue(xml.contains("<warning ref=\"overlap-scan\">"));
        Assert.assertTrue(xml.getBytes(StandardCharsets.UTF_8).length
                <= TaskSurfaceOverlapEngine.DISPATCH_COLLISION_BUDGET_BYTES);
    }

    /** B-03 Regression: sibling subtasks under the same parentTaskId still receive pre-create overlap warnings while parent & ancestors stay excluded. */
    @Test
    public void previewCreateOverlapsFlagsSiblingSubtasksWhileExcludingParentAndAncestors() {
        HarnessCommandGateway gw = newJdbcGateway();
        HarnessActor owner = HarnessActor.human("owner");

        TaskRecord grandParent = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task_gp")
                .scopeKey("repo-fam")
                .title("Grandparent Epic")
                .plan("## Execution Surface\n- billing/src/main/java/InvoiceService.java\n")
                .build(), owner);
        TaskRecord parent = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task_parent")
                .parentTaskId(grandParent.getTaskId())
                .scopeKey("repo-fam")
                .title("Parent Feature")
                .plan("## Execution Surface\n- billing/src/main/java/InvoiceService.java\n")
                .build(), owner);
        TaskRecord sibling = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task_sibling_1")
                .parentTaskId(parent.getTaskId())
                .scopeKey("repo-fam")
                .title("Sibling Subtask A")
                .plan("## Execution Surface\n- billing/src/main/java/InvoiceService.java\n")
                .build(), owner);
        ExecutionRecord sibExec = gw.createExecution(HarnessExecutionSpec.builder()
                .taskId(sibling.getTaskId())
                .scopeKey("repo-fam")
                .build(), owner);
        gw.claimExecution(sibExec.getExecutionId(), "worker-sib", 60_000L);

        // Preview creating a second sibling under task_parent editing the same file
        SurfaceOverlapReport preview = gw.previewCreateTaskOverlaps(
                "repo-fam",
                "Sibling Subtask B",
                "Extend InvoiceService tax handling",
                "## Execution Surface\n- billing/src/main/java/InvoiceService.java\n",
                parent.getTaskId());

        Assert.assertEquals("Sibling subtask must produce a pre-create overlap advisory", 1, preview.getOverlaps().size());
        Assert.assertEquals("task_sibling_1", preview.getOverlaps().get(0).getTargetTaskId());
        Assert.assertEquals(SurfaceOverlapAdvisory.CONFIDENCE_HIGH, preview.getOverlaps().get(0).getConfidence());
    }

    /** N-03 Regression: goal paths survive plan ending with skipped heading, and collision XML uses per-path confidence. */
    @Test
    public void goalPathsSurviveSkippedHeadingAndCollisionXmlUsesPerPathConfidence() {
        HarnessCommandGateway gw = newJdbcGateway();
        HarnessActor owner = HarnessActor.human("owner");

        TaskRecord taskA = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task_n03_a")
                .scopeKey("repo-n03")
                .title("Modify Core Engine and pom")
                .goal("Edit core/src/main/java/EngineCore.java and pom.xml")
                .plan("## Required Reading\n- docs/ReadOnlyGuide.md\n")
                .build(), owner);
        ExecutionRecord execA = gw.createExecution(HarnessExecutionSpec.builder()
                .taskId(taskA.getTaskId()).scopeKey("repo-n03").build(), owner);
        gw.claimExecution(execA.getExecutionId(), "w-a", 60_000L);

        TaskRecord taskB = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task_n03_b")
                .scopeKey("repo-n03")
                .title("Update Core Engine and pom")
                .goal("Also touch core/src/main/java/EngineCore.java and pom.xml")
                .plan("## Constraints\n- Keep API backwards compatible\n")
                .build(), owner);
        ExecutionRecord execB = gw.createExecution(HarnessExecutionSpec.builder()
                .taskId(taskB.getTaskId()).scopeKey("repo-n03").build(), owner);
        gw.claimExecution(execB.getExecutionId(), "w-b", 60_000L);

        SurfaceOverlapReport report = gw.findTaskSurfaceOverlaps("task_n03_b");
        Assert.assertEquals("Goal paths must survive plans ending in skipped headings", 1, report.getOverlaps().size());
        String xml = TaskSurfaceOverlapEngine.renderCollisionContextXml(report);
        Assert.assertTrue("Business file must have confidence=high: " + xml,
                xml.contains("trace-path=\"core/src/main/java/EngineCore.java\"") && xml.contains("confidence=\"high\""));
        Assert.assertTrue("Hotspot pom.xml must emit confidence=low instead of inheriting pair high: " + xml,
                xml.contains("trace-path=\"pom.xml\"") && xml.contains("confidence=\"low\""));
    }

    /** B-04 Regression: excludeTaskId excludes self BEFORE Top-3 cap and BEFORE cap-64 truncation. */
    @Test
    public void previewCreateOverlapsExcludesSelfBeforeCap64AndTopThree() {
        HarnessCommandGateway gw = newMemoryGateway();
        HarnessActor owner = HarnessActor.human("owner");
        for (int i = 0; i < 64; i++) {
            gw.createTask(HarnessTaskSpec.builder()
                    .taskId("peer_" + i)
                    .scopeKey("repo-excl")
                    .title("Peer " + i)
                    .plan("## Execution Surface\n- svc/src/Shared.java\n")
                    .build(), owner);
        }
        TaskRecord created = gw.createTask(HarnessTaskSpec.builder()
                .taskId("created_self")
                .scopeKey("repo-excl")
                .title("Newly Created")
                .plan("## Execution Surface\n- svc/src/Shared.java\n")
                .build(), owner);

        SurfaceOverlapReport preview = gw.previewCreateTaskOverlaps(
                "repo-excl", created.getTitle(), created.getGoal(), created.getPlan(), null, created.getTaskId());
        Assert.assertFalse("Excluding self among 64 peers must not falsely trigger cap-64 truncation", preview.isTruncated());
        Assert.assertEquals(3, preview.getOverlaps().size());
        for (SurfaceOverlapAdvisory ov : preview.getOverlaps()) {
            Assert.assertNotEquals("created_self", ov.getTargetTaskId());
        }
    }
}

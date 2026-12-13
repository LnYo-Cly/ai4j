package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.channel.ChannelEndpoint;
import io.github.lnyocly.ai4j.ambient.channel.ChannelGateway;
import io.github.lnyocly.ai4j.ambient.channel.ChannelGateway.EscalationCallbackResult;
import io.github.lnyocly.ai4j.ambient.channel.ChannelType;
import io.github.lnyocly.ai4j.ambient.channel.CrossChannelEscalationCoordinator;
import io.github.lnyocly.ai4j.ambient.channel.EscalationCallback;
import io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard;
import io.github.lnyocly.ai4j.ambient.heartbeat.QuietHoursPolicy;
import io.github.lnyocly.ai4j.ambient.heartbeat.SupervisoryAgenda;
import io.github.lnyocly.ai4j.ambient.schedule.NaturalLanguageSchedulePlanner;
import io.github.lnyocly.ai4j.ambient.schedule.SchedulePermissionGuard;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessStateMutation;
import io.github.lnyocly.ai4j.harness.ScheduleMode;
import io.github.lnyocly.ai4j.harness.ScheduleRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunStatus;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class W16ScheduleDryRunAndOverrideTest {

    @Test
    public void dryRunIsStrictlySideEffectFreeAndFlagsUnassignedHost() {
        final AtomicInteger execCalls = new AtomicInteger(0);
        DoAnythingScheduleRunner runner = new DoAnythingScheduleRunner(
                Paths.get("."),
                null,
                new DoAnythingScheduleRunner.CommandExecutor() {
                    @Override
                    public DoAnythingScheduleRunner.CommandOutcome execute(List<String> command,
                                                                           Path workDir,
                                                                           Map<String, String> extraEnv,
                                                                           int timeoutSeconds) {
                        execCalls.incrementAndGet();
                        return new DoAnythingScheduleRunner.CommandOutcome(0, "{}", false);
                    }
                },
                "da"
        );

        NaturalLanguageSchedulePlanner planner = new NaturalLanguageSchedulePlanner();
        NaturalLanguageSchedulePlanner.SchedulePlanProposal proposal = planner.plan(
                "每天凌晨两点检查订单服务，失败时告诉我",
                "order-service",
                "Asia/Taipei",
                Collections.<String>emptyList()
        );

        Map<String, Object> preview = runner.dryRun(proposal);
        assertEquals("Dry-run must NEVER invoke subprocess executor", 0, execCalls.get());
        assertEquals(Boolean.TRUE, preview.get("dryRun"));
        assertEquals(Boolean.FALSE, preview.get("sideEffectsPerformed"));
        assertEquals(Boolean.TRUE, preview.get("readOnlyBoundary"));
        assertEquals(Boolean.FALSE, preview.get("hostReady"));
        assertEquals(NaturalLanguageSchedulePlanner.UNASSIGNED_HOST, preview.get("assignedHostId"));
        assertTrue(String.valueOf(preview.get("hostWarning")).contains("未分配可用宿主"));
        @SuppressWarnings("unchecked")
        List<String> steps = (List<String>) preview.get("simulatedSteps");
        assertNotNull(steps);
        assertTrue(steps.size() >= 3);
        @SuppressWarnings("unchecked")
        List<String> triggers = (List<String>) preview.get("nextTriggers");
        assertNotNull(triggers);
        assertEquals(3, triggers.size());
    }

    @Test
    public void runnerConsumesOneShotOverrideOnRunNAndRevertsToReadOnlyOnRunNPlusOne() {
        final List<Map<String, String>> capturedEnvs = new java.util.ArrayList<Map<String, String>>();
        DoAnythingScheduleRunner runner = new DoAnythingScheduleRunner(
                Paths.get("."),
                null,
                new DoAnythingScheduleRunner.CommandExecutor() {
                    @Override
                    public DoAnythingScheduleRunner.CommandOutcome execute(List<String> command,
                                                                           Path workDir,
                                                                           Map<String, String> extraEnv,
                                                                           int timeoutSeconds) {
                        capturedEnvs.add(new LinkedHashMap<String, String>(extraEnv));
                        return new DoAnythingScheduleRunner.CommandOutcome(0, "{\"ok\":true,\"cases\":1,\"passed\":1}", false);
                    }
                },
                "da"
        );
        SchedulePermissionGuard guard = new SchedulePermissionGuard();
        guard.registerBaseline("sched-orders", Arrays.asList("RUN_SPECIFIED_TESTS", "READ_LOGS"), false);
        guard.grantOneShotOverride("sched-orders", null, Collections.singletonList("APPLY_SINGLE_REPAIR_PATCH"),
                "alice", "feishu", "Approve single fix", 3600L, System.currentTimeMillis());
        runner.setPermissionGuard(guard);

        ScheduleRecord schedule = ScheduleRecord.builder()
                .scheduleId("sched-orders")
                .name("Order Nightly Check")
                .mode(ScheduleMode.DETECT)
                .cronExpression("0 2 * * *")
                .build();

        Map<String, Object> metaRun1 = new LinkedHashMap<String, Object>();
        metaRun1.put(DoAnythingScheduleRunner.META_ACTION_TYPE, DoAnythingScheduleRunner.ACTION_TYPE);
        metaRun1.put(DoAnythingScheduleRunner.META_TARGET, "cases/order-check.yaml");
        metaRun1.put(DoAnythingScheduleRunner.META_GENERATE_REPORT, Boolean.FALSE);
        metaRun1.put("runId", "run-1");

        DoAnythingScheduleRunner.RunOutcome run1 = runner.execute(schedule, metaRun1);
        assertTrue(run1.isSuccess());
        assertTrue(run1.isOverrideConsumed());
        assertTrue(run1.isWriteCapable());
        assertNotNull(run1.getConsumedOverrideId());
        assertEquals("ONE_SHOT_OVERRIDE", capturedEnvs.get(0).get("AI4J_EXECUTION_MODE"));
        assertEquals("true", capturedEnvs.get(0).get("AI4J_WRITE_CAPABLE"));

        // Run N+1 automatically reverts to read-only baseline
        Map<String, Object> metaRun2 = new LinkedHashMap<String, Object>(metaRun1);
        metaRun2.put("runId", "run-2");
        DoAnythingScheduleRunner.RunOutcome run2 = runner.execute(schedule, metaRun2);
        assertTrue(run2.isSuccess());
        assertFalse(run2.isOverrideConsumed());
        assertFalse(run2.isWriteCapable());
        assertEquals("READ_ONLY", capturedEnvs.get(1).get("AI4J_EXECUTION_MODE"));
        assertEquals("false", capturedEnvs.get(1).get("AI4J_WRITE_CAPABLE"));
        assertFalse(guard.getBaseline("sched-orders").isWriteCapable());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void harnessRuntimePoolRoutesWireAllSixW16EndpointsEndToEnd() {
        assertEquals("harness.schedule.propose", HarnessRuntimePoolRoutes.mapPostPathToRpc("/harness/schedule/propose"));
        assertEquals("harness.schedule.dry_run", HarnessRuntimePoolRoutes.mapPostPathToRpc("/harness/schedule/dry-run"));
        assertEquals("harness.schedule.override_once", HarnessRuntimePoolRoutes.mapPostPathToRpc("/harness/schedule/override-once"));
        assertEquals("harness.escalation.resolve_cross_channel", HarnessRuntimePoolRoutes.mapPostPathToRpc("/harness/escalation/resolve-cross-channel"));
        assertEquals("harness.digest.daily", HarnessRuntimePoolRoutes.mapPostPathToRpc("/harness/digest/daily"));
        assertEquals("harness.schedule.delete_or_pause", HarnessRuntimePoolRoutes.mapPostPathToRpc("/harness/schedule/delete-or-pause"));

        assertTrue(HarnessRuntimePoolRoutes.isPoolRpcMethod("harness.schedule.propose"));
        assertTrue(HarnessRuntimePoolRoutes.isPoolRpcMethod("harness.schedule.dry_run"));
        assertTrue(HarnessRuntimePoolRoutes.isPoolRpcMethod("harness.schedule.override_once"));
        assertTrue(HarnessRuntimePoolRoutes.isPoolRpcMethod("harness.escalation.resolve_cross_channel"));
        assertTrue(HarnessRuntimePoolRoutes.isPoolRpcMethod("harness.digest.daily"));
        assertTrue(HarnessRuntimePoolRoutes.isPoolRpcMethod("harness.schedule.delete_or_pause"));

        // 1. Propose NL plan
        ObjectNode proposeParams = CliJson.newObject();
        proposeParams.put("intent", "每天凌晨两点检查订单服务，失败时告诉我");
        proposeParams.put("timeZone", "Asia/Taipei");
        proposeParams.putArray("availableHostIds");
        Map<String, Object> propResp = HarnessRuntimePoolRoutes.handleRpc("harness.schedule.propose", proposeParams, null);
        assertEquals(Boolean.TRUE, propResp.get("ok"));
        Map<String, Object> prop = (Map<String, Object>) propResp.get("proposal");
        assertEquals("0 2 * * *", prop.get("cronExpression"));
        assertEquals("UNASSIGNED_HOST", prop.get("assignedHostId"));
        assertEquals(Boolean.FALSE, prop.get("canRun"));

        // 2. Dry-run
        ObjectNode dryParams = CliJson.newObject();
        dryParams.put("name", String.valueOf(prop.get("name")));
        dryParams.put("projectId", String.valueOf(prop.get("projectId")));
        dryParams.put("timeZone", "Asia/Taipei");
        dryParams.put("cronExpression", "0 2 * * *");
        dryParams.put("assignedHostId", "UNASSIGNED_HOST");
        Map<String, Object> dryResp = HarnessRuntimePoolRoutes.handleRpc("harness.schedule.dry_run", dryParams, null);
        assertEquals(Boolean.TRUE, dryResp.get("ok"));
        Map<String, Object> preview = (Map<String, Object>) dryResp.get("preview");
        assertEquals(Boolean.TRUE, preview.get("dryRun"));
        assertEquals(Boolean.FALSE, preview.get("sideEffectsPerformed"));

        // 3. One-shot override grant + consume + auto-revert
        ObjectNode ovrGrant = CliJson.newObject();
        ovrGrant.put("scheduleId", "sched-route-1");
        ovrGrant.put("approvedBy", "alice");
        ovrGrant.put("approvedChannel", "desktop");
        Map<String, Object> ovrResp = HarnessRuntimePoolRoutes.handleRpc("harness.schedule.override_once", ovrGrant, null);
        assertEquals(Boolean.TRUE, ovrResp.get("ok"));
        assertEquals(Boolean.FALSE, ovrResp.get("baselineMutated"));

        ObjectNode ovrConsume1 = CliJson.newObject();
        ovrConsume1.put("scheduleId", "sched-route-1");
        ovrConsume1.put("mode", "consume");
        ovrConsume1.put("runId", "run-1");
        Map<String, Object> perm1 = (Map<String, Object>) HarnessRuntimePoolRoutes.handleRpc("harness.schedule.override_once", ovrConsume1, null).get("permission");
        assertEquals(Boolean.TRUE, perm1.get("overrideConsumed"));
        assertEquals(Boolean.TRUE, perm1.get("writeCapable"));

        ObjectNode ovrConsume2 = CliJson.newObject();
        ovrConsume2.put("scheduleId", "sched-route-1");
        ovrConsume2.put("mode", "consume");
        ovrConsume2.put("runId", "run-2");
        Map<String, Object> perm2 = (Map<String, Object>) HarnessRuntimePoolRoutes.handleRpc("harness.schedule.override_once", ovrConsume2, null).get("permission");
        assertEquals(Boolean.FALSE, perm2.get("overrideConsumed"));
        assertEquals(Boolean.FALSE, perm2.get("writeCapable"));

        // 4. Cross-channel resolve CAS (200 first, 409 ESCALATION_ALREADY_RESOLVED second)
        ObjectNode regEsc = CliJson.newObject();
        regEsc.put("op", "register");
        regEsc.put("escalationId", "esc-route-409");
        regEsc.put("title", "订单服务异常修复");
        regEsc.put("scheduleId", "sched-route-1");
        regEsc.put("overrideScope", "ONE_SHOT_FIX");
        ArrayNode chArr = regEsc.putArray("channels");
        chArr.add("desktop").add("feishu").add("dingtalk").add("telegram");
        HarnessRuntimePoolRoutes.handleRpc("harness.escalation.resolve_cross_channel", regEsc, null);

        ObjectNode res1 = CliJson.newObject();
        res1.put("escalationId", "esc-route-409");
        res1.put("expectedVersion", 1);
        res1.put("action", "approve_once");
        res1.put("actorId", "alice");
        res1.put("channel", "feishu");
        res1.put("overrideScope", "ONE_SHOT_FIX");
        Map<String, Object> r1 = HarnessRuntimePoolRoutes.handleRpc("harness.escalation.resolve_cross_channel", res1, null);
        assertEquals(Boolean.TRUE, r1.get("ok"));
        assertEquals(Integer.valueOf(200), r1.get("status"));

        ObjectNode res2 = CliJson.newObject();
        res2.put("escalationId", "esc-route-409");
        res2.put("expectedVersion", 1);
        res2.put("action", "approve_once");
        res2.put("actorId", "bob");
        res2.put("channel", "desktop");
        Map<String, Object> r2 = HarnessRuntimePoolRoutes.handleRpc("harness.escalation.resolve_cross_channel", res2, null);
        assertEquals(Boolean.FALSE, r2.get("ok"));
        assertEquals(Integer.valueOf(409), r2.get("status"));
        assertEquals("ESCALATION_ALREADY_RESOLVED", r2.get("errorCode"));
        assertTrue(String.valueOf(r2.get("localizedMessageZh")).contains("已由飞书处理"));

        // 5. Daily digest deduplication
        ObjectNode dig1 = CliJson.newObject();
        dig1.put("dateKey", "2026-04-18");
        dig1.put("timeZone", "Asia/Shanghai");
        ObjectNode ev = dig1.putObject("recordEvent");
        ev.put("category", "ANOMALY");
        ev.put("entityId", "sched-route-1");
        ev.put("title", "订单检查异常");
        ev.put("summary", "连接超时");
        ev.put("occurredAtEpochMs", 1776470400000L);
        HarnessRuntimePoolRoutes.handleRpc("harness.digest.daily", dig1, null);
        Map<String, Object> digResp = HarnessRuntimePoolRoutes.handleRpc("harness.digest.daily", dig1, null);
        assertEquals(Boolean.TRUE, digResp.get("ok"));
        assertEquals(Integer.valueOf(1), digResp.get("deduplicatedEntryCount"));

        // 6. Pause vs Stop vs Delete require real control plane (tested in full in deleteOrPauseMutatesRealScheduleStateAndHonestlyReportsActiveRuns)
    }

    @Test
    public void defaultConstructedRunnerConsumesWorkspaceOverrideAndRevertsToReadOnly() throws Exception {
        Path tempWs = Files.createTempDirectory("ai4j-w16-f01-");
        final List<Map<String, String>> capturedEnvs = new java.util.ArrayList<Map<String, String>>();
        // Default-constructed runner WITHOUT calling setPermissionGuard(...)
        DoAnythingScheduleRunner runner = new DoAnythingScheduleRunner(
                tempWs,
                null,
                new DoAnythingScheduleRunner.CommandExecutor() {
                    @Override
                    public DoAnythingScheduleRunner.CommandOutcome execute(List<String> command,
                                                                           Path workDir,
                                                                           Map<String, String> extraEnv,
                                                                           int timeoutSeconds) {
                        capturedEnvs.add(new LinkedHashMap<String, String>(extraEnv));
                        return new DoAnythingScheduleRunner.CommandOutcome(0, "{\"ok\":true,\"cases\":1,\"passed\":1}", false);
                    }
                },
                "da"
        );

        // Grant one-shot override through the workspace-scoped ScheduleAutomationAndChannelSupport route
        ObjectNode grantParams = CliJson.newObject();
        grantParams.put("scheduleId", "sched-f01-default");
        grantParams.put("approvedBy", "alice");
        grantParams.put("approvedChannel", "feishu");
        ScheduleAutomationAndChannelSupport.forWorkspace(tempWs).overrideOnce(grantParams);

        ScheduleRecord schedule = ScheduleRecord.builder()
                .scheduleId("sched-f01-default")
                .name("Order Nightly Check")
                .mode(ScheduleMode.DETECT)
                .cronExpression("0 2 * * *")
                .build();
        Map<String, Object> meta1 = new LinkedHashMap<String, Object>();
        meta1.put(DoAnythingScheduleRunner.META_ACTION_TYPE, DoAnythingScheduleRunner.ACTION_TYPE);
        meta1.put(DoAnythingScheduleRunner.META_TARGET, "cases/order.yaml");
        meta1.put(DoAnythingScheduleRunner.META_GENERATE_REPORT, Boolean.FALSE);
        meta1.put("runId", "run-f01-1");

        DoAnythingScheduleRunner.RunOutcome r1 = runner.execute(schedule, meta1);
        assertTrue(r1.isOverrideConsumed());
        assertTrue(r1.isWriteCapable());
        assertEquals("ONE_SHOT_OVERRIDE", capturedEnvs.get(0).get("AI4J_EXECUTION_MODE"));
        assertEquals("true", capturedEnvs.get(0).get("AI4J_WRITE_CAPABLE"));
        assertNotNull(capturedEnvs.get(0).get("AI4J_OVERRIDE_ID"));

        Map<String, Object> meta2 = new LinkedHashMap<String, Object>(meta1);
        meta2.put("runId", "run-f01-2");
        DoAnythingScheduleRunner.RunOutcome r2 = runner.execute(schedule, meta2);
        assertFalse(r2.isOverrideConsumed());
        assertFalse(r2.isWriteCapable());
        assertEquals("READ_ONLY", capturedEnvs.get(1).get("AI4J_EXECUTION_MODE"));
        assertEquals("false", capturedEnvs.get(1).get("AI4J_WRITE_CAPABLE"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void deleteOrPauseMutatesRealScheduleStateAndHonestlyReportsActiveRuns() throws Exception {
        Path tempWs = Files.createTempDirectory("ai4j-w16-f02-");
        HarnessControlPlaneService cp = new HarnessControlPlaneService(tempWs, () -> "sess-f02", () -> "agent:sol", null);
        HarnessRuntimeOrchestrator orchestrator = new HarnessRuntimeOrchestrator(tempWs, cp, null, () -> "gpt-4o", null, null);
        try {
            ObjectNode createParams = CliJson.newObject();
            createParams.put("scheduleId", "sched-real-1");
            createParams.put("name", "Real Order Check");
            createParams.put("mode", "DETECT");
            createParams.put("cronExpression", "0 2 * * *");
            createParams.put("enabled", true);
            cp.createSchedule(createParams);
            assertTrue(cp.getStore().load().getSchedules().get("sched-real-1").isEnabled());

            // 1. PAUSE_FUTURE_TRIGGERS mutates real ScheduleRecord.enabled -> false
            ObjectNode pauseReq = CliJson.newObject();
            pauseReq.put("scheduleId", "sched-real-1");
            pauseReq.put("action", "PAUSE_FUTURE_TRIGGERS");
            Map<String, Object> pauseRes = (Map<String, Object>) HarnessRuntimePoolRoutes
                    .handleRpc("harness.schedule.delete_or_pause", pauseReq, orchestrator).get("result");
            assertEquals(Boolean.TRUE, pauseRes.get("keepHistory"));
            assertEquals(Boolean.FALSE, pauseRes.get("futureTriggersEnabled"));
            assertEquals(Boolean.FALSE, pauseRes.get("activeRunCancelled"));
            assertEquals(Boolean.FALSE, pauseRes.get("deleted"));
            assertFalse("Real schedule in store must be disabled", cp.getStore().load().getSchedules().get("sched-real-1").isEnabled());

            // 2. STOP_CURRENT_RUN with NO active run honestly reports activeRunCancelled=false
            ObjectNode stopReq = CliJson.newObject();
            stopReq.put("scheduleId", "sched-real-1");
            stopReq.put("action", "STOP_CURRENT_RUN");
            Map<String, Object> stopIdleRes = (Map<String, Object>) HarnessRuntimePoolRoutes
                    .handleRpc("harness.schedule.delete_or_pause", stopReq, orchestrator).get("result");
            assertEquals(Boolean.FALSE, stopIdleRes.get("activeRunCancelled"));

            // Seed a real CLAIMED run, then STOP_CURRENT_RUN cancels it and reports activeRunCancelled=true
            cp.getStore().update(new HarnessStateMutation() {
                @Override
                public HarnessState apply(HarnessState state) {
                    state.getScheduleRuns().put("srun-1", ScheduleRunRecord.builder()
                            .scheduleRunId("srun-1")
                            .scheduleId("sched-real-1")
                            .status(ScheduleRunStatus.CLAIMED)
                            .createdAtEpochMs(System.currentTimeMillis())
                            .build());
                    return state;
                }
            });
            Map<String, Object> stopActiveRes = (Map<String, Object>) HarnessRuntimePoolRoutes
                    .handleRpc("harness.schedule.delete_or_pause", stopReq, orchestrator).get("result");
            assertEquals(Boolean.TRUE, stopActiveRes.get("activeRunCancelled"));
            assertEquals(ScheduleRunStatus.FAILED, cp.getStore().load().getScheduleRuns().get("srun-1").getStatus());

            // 3. DELETE_SCHEDULE actually removes the real ScheduleRecord from store
            ObjectNode delReq = CliJson.newObject();
            delReq.put("scheduleId", "sched-real-1");
            delReq.put("action", "DELETE_SCHEDULE");
            Map<String, Object> delRes = (Map<String, Object>) HarnessRuntimePoolRoutes
                    .handleRpc("harness.schedule.delete_or_pause", delReq, orchestrator).get("result");
            assertEquals(Boolean.TRUE, delRes.get("deleted"));
            assertEquals(Boolean.FALSE, delRes.get("futureTriggersEnabled"));
            assertEquals(null, cp.getStore().load().getSchedules().get("sched-real-1"));
        } finally {
            orchestrator.shutdown();
            cp.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void productionWiringDesktopAndChannelGatewayShareCasAndOneShotOverride() throws Exception {
        Path tempWs = Files.createTempDirectory("ai4j-w16-f04-e2e-");
        HarnessControlPlaneService cp = new HarnessControlPlaneService(tempWs, () -> "sess-f04", () -> "agent:sol", null);
        HarnessRuntimeOrchestrator orchestrator = new HarnessRuntimeOrchestrator(tempWs, cp, null, () -> "gpt-4o", null, null);
        // Default-constructed ChannelGateway sharing cp.getGateway() WITHOUT calling setEscalationCoordinator(...)
        ChannelGateway channelGateway = new ChannelGateway(
                cp.getGateway(), new SupervisoryAgenda(), QuietHoursPolicy.disabled());
        try {
            channelGateway.authorizeOwner("owner-1");
            channelGateway.registerEndpoint(ChannelEndpoint.builder()
                    .endpointId("feishu-prod-1")
                    .channelType(ChannelType.FEISHU)
                    .displayName("Feishu Prod")
                    .trustedOwnerIds(Collections.singleton("owner-1"))
                    .enabled(true)
                    .build());

            // (a) Publish card with cardId="card_<escId>" and escalationId=null; Desktop resolves first -> IM callback 409 citing 桌面端
            String escA = "esc-prod-a";
            channelGateway.publishEscalationCard(EscalationOptionCard.builder()
                    .cardId("card_" + escA)
                    .escalationId(null)
                    .title("Order Check Failure")
                    .question("Approve single fix?")
                    .options(Arrays.asList(
                            EscalationOptionCard.EscalationOption.builder().optionId("approve_once").label("Approve once").build(),
                            EscalationOptionCard.EscalationOption.builder().optionId("reject").label("Reject").build()
                    ))
                    .build());

            ObjectNode desktopResolveA = CliJson.newObject();
            desktopResolveA.put("escalationId", escA);
            desktopResolveA.put("expectedVersion", 1L);
            desktopResolveA.put("action", "approve");
            desktopResolveA.put("actorId", "owner-desktop");
            desktopResolveA.put("channel", "desktop");
            Map<String, Object> desktopResA = HarnessRuntimePoolRoutes.handleRpc(
                    "harness.escalation.resolve_cross_channel", desktopResolveA, orchestrator);
            assertEquals(Boolean.TRUE, desktopResA.get("ok"));
            assertEquals(Integer.valueOf(200), desktopResA.get("status"));

            EscalationCallbackResult staleImA = channelGateway.handleEscalationCallback(EscalationCallback.builder()
                    .endpointId("feishu-prod-1")
                    .cardId("card_" + escA)
                    .escalationId(null)
                    .expectedVersion(1L)
                    .selectedOptionId("approve_once")
                    .responderId("owner-1")
                    .build());
            assertEquals(EscalationCallbackResult.Status.IGNORED_DUPLICATE, staleImA.getStatus());
            assertEquals(409, staleImA.getHttpStatus());
            assertEquals(CrossChannelEscalationCoordinator.ERROR_ALREADY_RESOLVED, staleImA.getErrorCode());
            assertEquals("desktop", staleImA.getResolvedChannel());
            assertTrue("Expected 桌面端 in stale IM feedback: " + staleImA.getLocalizedMessageZh(),
                    staleImA.getLocalizedMessageZh() != null && staleImA.getLocalizedMessageZh().contains("桌面端"));

            // (b) Publish card with cardId="card_<escId2>", escalationId=null, ONE_SHOT_FIX; Feishu IM approves first ->
            //     Desktop RPC returns 409 citing 飞书 AND default-constructed DoAnythingScheduleRunner consumes override once
            String escB = "esc-prod-b";
            String scheduleId = "sched-e2e-ovr";
            channelGateway.publishEscalationCard(EscalationOptionCard.builder()
                    .cardId("card_" + escB)
                    .escalationId(null)
                    .taskId(scheduleId)
                    .overrideScope("ONE_SHOT_FIX")
                    .title("Order Repair Approval")
                    .question("Approve one-shot repair?")
                    .options(Arrays.asList(
                            EscalationOptionCard.EscalationOption.builder().optionId("approve_once").label("Approve once").build(),
                            EscalationOptionCard.EscalationOption.builder().optionId("reject").label("Reject").build()
                    ))
                    .build());

            EscalationCallbackResult imApproveB = channelGateway.handleEscalationCallback(EscalationCallback.builder()
                    .endpointId("feishu-prod-1")
                    .cardId("card_" + escB)
                    .escalationId(null)
                    .expectedVersion(1L)
                    .overrideScope("ONE_SHOT_FIX")
                    .selectedOptionId("approve_once")
                    .responderId("owner-1")
                    .build());
            assertEquals(EscalationCallbackResult.Status.APPLIED, imApproveB.getStatus());
            assertEquals("feishu", imApproveB.getResolvedChannel());
            assertEquals(2L, imApproveB.getAuthoritativeVersion());

            ObjectNode desktopStaleB = CliJson.newObject();
            desktopStaleB.put("escalationId", escB);
            desktopStaleB.put("expectedVersion", 1L);
            desktopStaleB.put("action", "approve_once");
            desktopStaleB.put("actorId", "owner-desktop");
            desktopStaleB.put("channel", "desktop");
            Map<String, Object> desktopResB = HarnessRuntimePoolRoutes.handleRpc(
                    "harness.escalation.resolve_cross_channel", desktopStaleB, orchestrator);
            assertEquals(Boolean.FALSE, desktopResB.get("ok"));
            assertEquals(Integer.valueOf(409), desktopResB.get("status"));
            assertEquals(CrossChannelEscalationCoordinator.ERROR_ALREADY_RESOLVED, desktopResB.get("errorCode"));
            assertTrue("Expected 飞书 in stale Desktop feedback: " + desktopResB.get("localizedMessageZh"),
                    String.valueOf(desktopResB.get("localizedMessageZh")).contains("飞书"));

            final List<Map<String, String>> capturedEnvs = new java.util.ArrayList<Map<String, String>>();
            DoAnythingScheduleRunner runner = new DoAnythingScheduleRunner(
                    tempWs,
                    null,
                    new DoAnythingScheduleRunner.CommandExecutor() {
                        @Override
                        public DoAnythingScheduleRunner.CommandOutcome execute(List<String> command,
                                                                               Path workDir,
                                                                               Map<String, String> extraEnv,
                                                                               int timeoutSeconds) {
                            capturedEnvs.add(new LinkedHashMap<String, String>(extraEnv));
                            return new DoAnythingScheduleRunner.CommandOutcome(0, "{\"ok\":true,\"cases\":1,\"passed\":1}", false);
                        }
                    },
                    "da"
            );
            ScheduleRecord schedule = ScheduleRecord.builder()
                    .scheduleId(scheduleId)
                    .name("Order E2E Check")
                    .mode(ScheduleMode.DETECT)
                    .cronExpression("0 2 * * *")
                    .build();
            Map<String, Object> meta1 = new LinkedHashMap<String, Object>();
            meta1.put(DoAnythingScheduleRunner.META_ACTION_TYPE, DoAnythingScheduleRunner.ACTION_TYPE);
            meta1.put(DoAnythingScheduleRunner.META_TARGET, "cases/order.yaml");
            meta1.put(DoAnythingScheduleRunner.META_GENERATE_REPORT, Boolean.FALSE);
            meta1.put("runId", "run-e2e-1");

            DoAnythingScheduleRunner.RunOutcome run1 = runner.execute(schedule, meta1);
            assertTrue("Run 1 must consume IM-approved one-shot override", run1.isOverrideConsumed());
            assertTrue("Run 1 must be write-capable", run1.isWriteCapable());
            assertEquals("ONE_SHOT_OVERRIDE", capturedEnvs.get(0).get("AI4J_EXECUTION_MODE"));
            assertEquals("true", capturedEnvs.get(0).get("AI4J_WRITE_CAPABLE"));

            Map<String, Object> meta2 = new LinkedHashMap<String, Object>(meta1);
            meta2.put("runId", "run-e2e-2");
            DoAnythingScheduleRunner.RunOutcome run2 = runner.execute(schedule, meta2);
            assertFalse("Run 2 must automatically revert to read-only", run2.isOverrideConsumed());
            assertFalse("Run 2 must not be write-capable", run2.isWriteCapable());
            assertEquals("READ_ONLY", capturedEnvs.get(1).get("AI4J_EXECUTION_MODE"));
            assertEquals("false", capturedEnvs.get(1).get("AI4J_WRITE_CAPABLE"));
        } finally {
            channelGateway.dispose();
            orchestrator.shutdown();
            cp.close();
        }
    }
}

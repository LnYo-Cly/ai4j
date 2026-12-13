package io.github.lnyocly.ai4j.ambient;

import io.github.lnyocly.ai4j.ambient.channel.CrossChannelEscalationCoordinator;
import io.github.lnyocly.ai4j.ambient.heartbeat.QuietHoursPolicy;
import io.github.lnyocly.ai4j.ambient.schedule.ExecutionOverrideGrant;
import io.github.lnyocly.ai4j.ambient.schedule.NaturalLanguageSchedulePlanner;
import io.github.lnyocly.ai4j.ambient.schedule.SchedulePermissionGuard;
import org.junit.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class NaturalLanguagePlansAndChannelsTest {

    @Test
    public void nlPlannerParsesChineseAndEnglishIntentsWithTimezoneReadOnlyAndUnassignedHost() {
        NaturalLanguageSchedulePlanner planner = new NaturalLanguageSchedulePlanner();
        Instant fixedNow = ZonedDateTime.of(2026, 4, 18, 10, 0, 0, 0, ZoneId.of("Asia/Taipei")).toInstant();

        NaturalLanguageSchedulePlanner.SchedulePlanProposal zhProposal = planner.plan(
                NaturalLanguageSchedulePlanner.PlanningRequest.builder()
                        .intent("每天凌晨两点检查订单服务，失败时告诉我")
                        .timeZone("Asia/Taipei")
                        .availableHostIds(Collections.<String>emptyList())
                        .now(fixedNow)
                        .build()
        );

        assertEquals("订单服务", zhProposal.getProjectId());
        assertEquals("Asia/Taipei", zhProposal.getTimeZone());
        assertEquals("0 2 * * *", zhProposal.getCronExpression());
        assertTrue(zhProposal.getFirstRunAt().startsWith("2026-04-19T02:00:00+08:00"));
        assertEquals("DETECT", zhProposal.getMode());
        assertFalse(zhProposal.isWriteCapable());
        assertTrue(zhProposal.getAllowedOperations().contains("RUN_SPECIFIED_TESTS"));
        assertTrue(zhProposal.getAllowedOperations().contains("READ_LOGS"));
        assertEquals(NaturalLanguageSchedulePlanner.UNASSIGNED_HOST, zhProposal.getAssignedHostId());
        assertFalse(zhProposal.isCanRun());
        assertNotNull(zhProposal.getHostWarning());
        assertTrue(zhProposal.getHostWarning().contains("未分配可用宿主"));
        assertTrue(zhProposal.getMaxRunsPerDay() > 0);
        assertTrue(zhProposal.getMaxDurationSeconds() > 0);
        assertTrue(zhProposal.getNotifyTargets().contains("desktop"));
        assertFalse(zhProposal.getStopConditions().isEmpty());

        Map<String, Object> a2ui = zhProposal.getA2uiSuggestionCard();
        assertNotNull(a2ui);
        assertEquals("1.0", a2ui.get("version"));
        assertTrue(a2ui.containsKey("createSurface"));

        NaturalLanguageSchedulePlanner.SchedulePlanProposal enProposal = planner.plan(
                NaturalLanguageSchedulePlanner.PlanningRequest.builder()
                        .intent("Every Monday at 9:30 AM inspect billing-api and notify feishu on failure")
                        .timeZone("UTC")
                        .availableHostIds(Arrays.asList("edge-prod-01", "edge-prod-02"))
                        .now(fixedNow)
                        .build()
        );
        assertEquals("billing-api", enProposal.getProjectId());
        assertEquals("UTC", enProposal.getTimeZone());
        assertEquals("30 9 * * 1", enProposal.getCronExpression());
        assertEquals("edge-prod-01", enProposal.getAssignedHostId());
        assertTrue(enProposal.isCanRun());
        assertNull(enProposal.getHostWarning());
        assertFalse(enProposal.isWriteCapable());
        assertTrue(enProposal.getNotifyTargets().contains("feishu"));
    }

    @Test
    public void oneShotOverrideConsumesAtomicallyOnceAndRevertsToReadOnlyNextRun() throws Exception {
        final SchedulePermissionGuard guard = new SchedulePermissionGuard();
        guard.registerBaseline("sched-orders", Arrays.asList("RUN_SPECIFIED_TESTS", "READ_LOGS"), false);

        ExecutionOverrideGrant grant = guard.grantOneShotOverride(
                "sched-orders",
                null,
                Collections.singletonList("APPLY_SINGLE_REPAIR_PATCH"),
                "alice",
                "feishu",
                "Approve single fix for failed nightly check",
                3600L,
                1_760_000_000_000L
        );
        assertNotNull(grant.getOverrideId());
        assertFalse(grant.isConsumed());

        // Concurrent consumption attempt: only ONE run may consume the single-use grant
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<SchedulePermissionGuard.EffectiveRunPermission>> futures =
                    new ArrayList<Future<SchedulePermissionGuard.EffectiveRunPermission>>();
            for (int i = 0; i < 4; i++) {
                final String runId = "run-N-" + i;
                futures.add(pool.submit(new Callable<SchedulePermissionGuard.EffectiveRunPermission>() {
                    @Override
                    public SchedulePermissionGuard.EffectiveRunPermission call() {
                        return guard.consumeForRun("sched-orders", runId, 1_760_000_010_000L);
                    }
                }));
            }
            int consumedCount = 0;
            for (Future<SchedulePermissionGuard.EffectiveRunPermission> f : futures) {
                SchedulePermissionGuard.EffectiveRunPermission p = f.get();
                assertFalse("Baseline must never be mutated", p.isBaselineMutated());
                if (p.isOverrideConsumed()) {
                    consumedCount++;
                    assertTrue(p.isWriteCapable());
                    assertTrue(p.getEffectiveOperations().contains("APPLY_SINGLE_REPAIR_PATCH"));
                } else {
                    assertFalse(p.isWriteCapable());
                }
            }
            assertEquals("Exactly one caller may consume the single-use override", 1, consumedCount);
        } finally {
            pool.shutdownNow();
        }

        // Next scheduled trigger (run N+1) automatically reverts to read-only baseline
        SchedulePermissionGuard.EffectiveRunPermission nextRun =
                guard.consumeForRun("sched-orders", "run-N+1", 1_760_000_090_000L);
        assertFalse(nextRun.isOverrideConsumed());
        assertFalse(nextRun.isWriteCapable());
        assertFalse(nextRun.getEffectiveOperations().contains("APPLY_SINGLE_REPAIR_PATCH"));
        assertFalse(guard.getBaseline("sched-orders").isWriteCapable());
    }

    @Test
    public void crossChannelCoordinatorUsesCasVersioningPreventsDoubleApproveAndDeduplicatesDigest() throws Exception {
        SchedulePermissionGuard guard = new SchedulePermissionGuard();
        guard.registerBaseline("sched-orders", Arrays.asList("RUN_SPECIFIED_TESTS", "READ_LOGS"), false);
        QuietHoursPolicy quietHours = QuietHoursPolicy.ofHours(23, 8, ZoneId.of("Asia/Shanghai"));
        final CrossChannelEscalationCoordinator coordinator = new CrossChannelEscalationCoordinator(guard, quietHours);

        CrossChannelEscalationCoordinator.EscalationState state = coordinator.registerEscalation(
                "esc-order-1",
                "订单服务夜间巡检失败",
                "检测到数据库连接池耗尽，是否仅批准本次修复？",
                "sched-orders",
                "run-failed-1",
                CrossChannelEscalationCoordinator.OverrideScope.ONE_SHOT_FIX,
                Arrays.asList("desktop", "feishu", "dingtalk", "telegram")
        );
        assertEquals(1L, state.getVersion());
        assertEquals(CrossChannelEscalationCoordinator.Status.PENDING, state.getStatus());

        // Concurrent resolve clicks across Feishu, Desktop, DingTalk, and Telegram at expectedVersion=1
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<String> channels = Arrays.asList("feishu", "desktop", "dingtalk", "telegram");
        List<CrossChannelEscalationCoordinator.ResolutionResult> results =
                new ArrayList<CrossChannelEscalationCoordinator.ResolutionResult>();
        try {
            List<Future<CrossChannelEscalationCoordinator.ResolutionResult>> futures =
                    new ArrayList<Future<CrossChannelEscalationCoordinator.ResolutionResult>>();
            for (final String ch : channels) {
                futures.add(pool.submit(new Callable<CrossChannelEscalationCoordinator.ResolutionResult>() {
                    @Override
                    public CrossChannelEscalationCoordinator.ResolutionResult call() {
                        return coordinator.resolve(CrossChannelEscalationCoordinator.ResolveRequest.builder()
                                .escalationId("esc-order-1")
                                .expectedVersion(1L)
                                .action("approve_once")
                                .actorId("owner-" + ch)
                                .channel(ch)
                                .overrideScope(CrossChannelEscalationCoordinator.OverrideScope.ONE_SHOT_FIX)
                                .build());
                    }
                }));
            }
            for (Future<CrossChannelEscalationCoordinator.ResolutionResult> f : futures) {
                results.add(f.get());
            }
        } finally {
            pool.shutdownNow();
        }

        int accepted = 0;
        int conflicts = 0;
        for (CrossChannelEscalationCoordinator.ResolutionResult r : results) {
            if (r.isAccepted()) {
                accepted++;
                assertEquals(200, r.getHttpStatus());
                assertEquals(2L, r.getEscalation().getVersion());
                assertEquals(3, r.getInvalidations().size());
                assertNotNull("ONE_SHOT_FIX approval must issue one-shot grant", r.getGrantedOverride());
            } else {
                conflicts++;
                assertEquals(409, r.getHttpStatus());
                assertEquals(CrossChannelEscalationCoordinator.ERROR_ALREADY_RESOLVED, r.getErrorCode());
                assertTrue(r.getLocalizedMessageZh().contains("当前卡片已失效"));
            }
        }
        assertEquals("Exactly 1 channel resolve must succeed", 1, accepted);
        assertEquals("All 3 other channels must get 409 ESCALATION_ALREADY_RESOLVED", 3, conflicts);

        // Quiet hours + deduplicated daily digest
        long eventTs = ZonedDateTime.of(2026, 4, 18, 2, 15, 0, 0, ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
        coordinator.recordDigestEvent(CrossChannelEscalationCoordinator.DigestEvent.builder()
                .category(CrossChannelEscalationCoordinator.DigestCategory.ROUTINE_PASS)
                .entityId("sched-health")
                .title("Routine pass 1")
                .occurredAtEpochMs(eventTs)
                .build());
        coordinator.recordDigestEvent(CrossChannelEscalationCoordinator.DigestEvent.builder()
                .category(CrossChannelEscalationCoordinator.DigestCategory.ROUTINE_PASS)
                .entityId("sched-health")
                .title("Routine pass 2")
                .occurredAtEpochMs(eventTs + 60_000L)
                .build());
        coordinator.recordDigestEvent(CrossChannelEscalationCoordinator.DigestEvent.builder()
                .category(CrossChannelEscalationCoordinator.DigestCategory.ANOMALY)
                .entityId("sched-orders")
                .title("订单服务检查异常")
                .summary("首次超时")
                .occurredAtEpochMs(eventTs)
                .build());
        coordinator.recordDigestEvent(CrossChannelEscalationCoordinator.DigestEvent.builder()
                .category(CrossChannelEscalationCoordinator.DigestCategory.ANOMALY)
                .entityId("sched-orders")
                .title("订单服务检查异常")
                .summary("重试仍超时")
                .occurredAtEpochMs(eventTs + 120_000L)
                .build());

        Instant quietInstant = ZonedDateTime.of(2026, 4, 18, 2, 30, 0, 0, ZoneId.of("Asia/Shanghai")).toInstant();
        // N-01: null dateKey must derive targetDate from effectiveNow, not wall-clock LocalDate.now()
        CrossChannelEscalationCoordinator.DailyDigestReport digest =
                coordinator.buildDailyDigest(null, "Asia/Shanghai", quietHours, quietInstant);
        assertEquals("2026-04-18", digest.getDateKey());
        assertTrue(digest.isQuietNow());
        assertTrue(digest.isDeferredDuringQuietHours());
        assertEquals(2, digest.getSilentRoutinePassCount());
        assertEquals(1, digest.getDeduplicatedEntryCount());
        assertEquals(2, digest.getEntries().get(0).getOccurrenceCount());
        assertEquals("重试仍超时", digest.getEntries().get(0).getLatestSummary());
        assertEquals("ai4j://harness/schedules/sched-orders", digest.getEntries().get(0).getDeepLink());
    }

    @Test
    public void channelGatewayEnforcesVersionCasCrossCardConflictAndDesktopSync() {
        CrossChannelEscalationCoordinator shared = new CrossChannelEscalationCoordinator();
        io.github.lnyocly.ai4j.ambient.channel.ChannelGateway gateway =
                new io.github.lnyocly.ai4j.ambient.channel.ChannelGateway();
        gateway.setEscalationCoordinator(shared);
        gateway.authorizeOwner("owner-1");
        gateway.registerEndpoint(io.github.lnyocly.ai4j.ambient.channel.ChannelEndpoint.builder()
                .endpointId("ep-feishu")
                .channelType(io.github.lnyocly.ai4j.ambient.channel.ChannelType.FEISHU)
                .trustedOwnerIds(Collections.singleton("owner-1"))
                .enabled(true)
                .build());
        gateway.registerEndpoint(io.github.lnyocly.ai4j.ambient.channel.ChannelEndpoint.builder()
                .endpointId("ep-dingtalk")
                .channelType(io.github.lnyocly.ai4j.ambient.channel.ChannelType.DINGTALK)
                .trustedOwnerIds(Collections.singleton("owner-1"))
                .enabled(true)
                .build());

        io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard.EscalationOption approveOpt =
                io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard.EscalationOption.builder()
                        .optionId("approve_once").label("仅批准本次修复").overrideScope("ONE_SHOT_FIX").build();
        gateway.publishEscalationCard(io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard.builder()
                .cardId("card-feishu-1").escalationId("esc-cross-card").expectedVersion(1L)
                .title("跨卡片审批").question("批准本次修复？").options(Collections.singletonList(approveOpt)).build());
        gateway.publishEscalationCard(io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard.builder()
                .cardId("card-dingtalk-2").escalationId("esc-cross-card").expectedVersion(1L)
                .title("跨卡片审批").question("批准本次修复？").options(Collections.singletonList(approveOpt)).build());

        // 1. Stale expectedVersion=99 must be rejected with CONFLICT_STALE_VERSION
        io.github.lnyocly.ai4j.ambient.channel.ChannelGateway.EscalationCallbackResult wrongVer =
                gateway.handleEscalationCallback(io.github.lnyocly.ai4j.ambient.channel.EscalationCallback.builder()
                        .cardId("card-feishu-1").escalationId("esc-cross-card").expectedVersion(99L)
                        .endpointId("ep-feishu").responderId("owner-1").selectedOptionId("approve_once").build());
        assertEquals(io.github.lnyocly.ai4j.ambient.channel.ChannelGateway.EscalationCallbackResult.Status.CONFLICT_STALE_VERSION, wrongVer.getStatus());
        assertEquals(409, wrongVer.getHttpStatus());
        assertEquals(CrossChannelEscalationCoordinator.Status.PENDING, shared.getEscalation("esc-cross-card").getStatus());

        // 2. Valid resolve via Feishu succeeds and updates shared coordinator
        io.github.lnyocly.ai4j.ambient.channel.ChannelGateway.EscalationCallbackResult ok =
                gateway.handleEscalationCallback(io.github.lnyocly.ai4j.ambient.channel.EscalationCallback.builder()
                        .cardId("card-feishu-1").escalationId("esc-cross-card").expectedVersion(1L)
                        .endpointId("ep-feishu").responderId("owner-1").selectedOptionId("approve_once").build());
        assertEquals(io.github.lnyocly.ai4j.ambient.channel.ChannelGateway.EscalationCallbackResult.Status.APPLIED, ok.getStatus());
        assertEquals("feishu", ok.getResolvedChannel());
        assertEquals(2L, shared.getEscalation("esc-cross-card").getVersion());

        // 3. Different cardId on DingTalk targeting the SAME escalationId must fail with true Feishu attribution
        io.github.lnyocly.ai4j.ambient.channel.ChannelGateway.EscalationCallbackResult crossCard =
                gateway.handleEscalationCallback(io.github.lnyocly.ai4j.ambient.channel.EscalationCallback.builder()
                        .cardId("card-dingtalk-2").escalationId("esc-cross-card").expectedVersion(1L)
                        .endpointId("ep-dingtalk").responderId("owner-1").selectedOptionId("approve_once").build());
        assertEquals(io.github.lnyocly.ai4j.ambient.channel.ChannelGateway.EscalationCallbackResult.Status.IGNORED_DUPLICATE, crossCard.getStatus());
        assertEquals("feishu", crossCard.getResolvedChannel());
        assertTrue(crossCard.getLocalizedMessageZh().contains("已由飞书处理"));

        // 4. Desktop <-> IM sync: Desktop resolves a new escalation first, IM callback gets 409 citing 桌面端
        shared.registerEscalation("esc-desktop-first", "桌面优先", "测试", null, null,
                CrossChannelEscalationCoordinator.OverrideScope.STANDARD, Arrays.asList("desktop", "feishu"));
        gateway.publishEscalationCard(io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard.builder()
                .cardId("card-feishu-df").escalationId("esc-desktop-first").expectedVersion(1L)
                .title("桌面优先").question("批准？").options(Collections.singletonList(approveOpt)).build());
        CrossChannelEscalationCoordinator.ResolutionResult deskRes = shared.resolve(
                CrossChannelEscalationCoordinator.ResolveRequest.builder()
                        .escalationId("esc-desktop-first").expectedVersion(1L)
                        .action("approve").actorId("desktop-owner").channel("desktop").build());
        assertTrue(deskRes.isAccepted());

        io.github.lnyocly.ai4j.ambient.channel.ChannelGateway.EscalationCallbackResult imLate =
                gateway.handleEscalationCallback(io.github.lnyocly.ai4j.ambient.channel.EscalationCallback.builder()
                        .cardId("card-feishu-df").escalationId("esc-desktop-first").expectedVersion(1L)
                        .endpointId("ep-feishu").responderId("owner-1").selectedOptionId("approve_once").build());
        assertEquals(io.github.lnyocly.ai4j.ambient.channel.ChannelGateway.EscalationCallbackResult.Status.IGNORED_DUPLICATE, imLate.getStatus());
        assertEquals("desktop", imLate.getResolvedChannel());
        assertTrue(imLate.getLocalizedMessageZh().contains("已由桌面端处理"));
    }
}

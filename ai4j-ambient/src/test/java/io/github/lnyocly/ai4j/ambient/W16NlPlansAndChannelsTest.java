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

public class W16NlPlansAndChannelsTest {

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
        CrossChannelEscalationCoordinator.DailyDigestReport digest =
                coordinator.buildDailyDigest("2026-04-18", "Asia/Shanghai", quietHours, quietInstant);
        assertTrue(digest.isQuietNow());
        assertTrue(digest.isDeferredDuringQuietHours());
        assertEquals(2, digest.getSilentRoutinePassCount());
        assertEquals(1, digest.getDeduplicatedEntryCount());
        assertEquals(2, digest.getEntries().get(0).getOccurrenceCount());
        assertEquals("重试仍超时", digest.getEntries().get(0).getLatestSummary());
        assertEquals("ai4j://harness/schedules/sched-orders", digest.getEntries().get(0).getDeepLink());
    }
}

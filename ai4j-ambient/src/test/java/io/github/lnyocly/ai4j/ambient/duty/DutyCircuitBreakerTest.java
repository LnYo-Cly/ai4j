package io.github.lnyocly.ai4j.ambient.duty;

import io.github.lnyocly.ai4j.ambient.heartbeat.QuietHoursPolicy;
import io.github.lnyocly.ai4j.ambient.schedule.SchedulePermissionGuard;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies 24/7 Duty Agent fail-closed hard stops (D8):
 * budget ceilings (runs/tokens/cost per-schedule and global), quiet-hours hard block
 * with explicit one-shot human override, consecutive-failure circuit breaker tripping
 * to {@code PAUSED_CIRCUIT_OPEN}, global emergency kill-switch, and Needs You briefings.
 */
public class DutyCircuitBreakerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void enforcesPerScheduleAndGlobalBudgetCeilingsFailClosed() {
        DutyGuardrailPolicy policy = DutyGuardrailPolicy.builder()
                .globalMaxRunsPerDay(4)
                .globalMaxTokensPerDay(10_000L)
                .globalMaxCostUsdPerDay(1.00d)
                .defaultScheduleMaxRunsPerDay(2)
                .defaultScheduleMaxTokensPerDay(5_000L)
                .defaultScheduleMaxCostUsdPerDay(0.50d)
                .zoneId("UTC")
                .build();
        DutyCircuitBreakerService svc = new DutyCircuitBreakerService(policy);
        Instant day1 = ZonedDateTime.of(2026, 12, 13, 14, 0, 0, 0, ZoneId.of("UTC")).toInstant();

        // Schedule A: 2 runs allowed, 3rd run hard-blocked by per-schedule maxRunsPerDay=2
        assertTrue(svc.evaluateBeforeRun("sched-a", "Nightly Build", day1, false, null).isAllowed());
        svc.recordRunSuccess("sched-a", "Nightly Build", 1_000L, 0.10d, day1);
        assertTrue(svc.evaluateBeforeRun("sched-a", "Nightly Build", day1, false, null).isAllowed());
        svc.recordRunSuccess("sched-a", "Nightly Build", 1_000L, 0.10d, day1);

        DutyCircuitBreakerService.DutyEvaluationResult blockedRuns =
                svc.evaluateBeforeRun("sched-a", "Nightly Build", day1, false, null);
        assertFalse(blockedRuns.isAllowed());
        assertEquals(DutyCircuitBreakerService.CODE_BUDGET_EXCEEDED, blockedRuns.getCode());

        // Schedule B: token ceiling hard block
        svc.recordRunSuccess("sched-b", "Log Audit", 5_000L, 0.10d, day1);
        DutyCircuitBreakerService.DutyEvaluationResult blockedTokens =
                svc.evaluateBeforeRun("sched-b", "Log Audit", day1, false, null);
        assertFalse(blockedTokens.isAllowed());
        assertEquals(DutyCircuitBreakerService.CODE_BUDGET_EXCEEDED, blockedTokens.getCode());

        // Schedule C: cost ceiling hard block
        svc.recordRunSuccess("sched-c", "Costly Scan", 500L, 0.50d, day1);
        DutyCircuitBreakerService.DutyEvaluationResult blockedCost =
                svc.evaluateBeforeRun("sched-c", "Costly Scan", day1, false, null);
        assertFalse(blockedCost.isAllowed());
        assertEquals(DutyCircuitBreakerService.CODE_BUDGET_EXCEEDED, blockedCost.getCode());

        // Schedule D: global maxRunsPerDay=4 already consumed (2+1+1=4) -> hard-blocked globally!
        DutyCircuitBreakerService.DutyEvaluationResult blockedGlobal =
                svc.evaluateBeforeRun("sched-d", "Fresh Schedule", day1, false, null);
        assertFalse(blockedGlobal.isAllowed());
        assertEquals(DutyCircuitBreakerService.CODE_BUDGET_EXCEEDED, blockedGlobal.getCode());
        assertTrue(blockedGlobal.getReason().contains("Global"));

        // Next UTC day resets daily budgets cleanly
        Instant day2 = ZonedDateTime.of(2026, 12, 14, 9, 0, 0, 0, ZoneId.of("UTC")).toInstant();
        assertTrue(svc.evaluateBeforeRun("sched-a", "Nightly Build", day2, false, null).isAllowed());
        assertTrue(svc.evaluateBeforeRun("sched-d", "Fresh Schedule", day2, false, null).isAllowed());
    }

    @Test
    public void enforcesQuietHoursHardBlockUnlessActiveHumanOneShotOverrideExists() {
        DutyGuardrailPolicy policy = DutyGuardrailPolicy.builder()
                .quietHours(QuietHoursPolicy.ofHours(23, 8, ZoneId.of("Asia/Shanghai")))
                .zoneId("Asia/Shanghai")
                .build();
        DutyCircuitBreakerService svc = new DutyCircuitBreakerService(policy);
        SchedulePermissionGuard permGuard = new SchedulePermissionGuard();

        Instant quietTime = ZonedDateTime.of(2026, 12, 13, 2, 30, 0, 0, ZoneId.of("Asia/Shanghai")).toInstant();
        Instant activeTime = ZonedDateTime.of(2026, 12, 13, 14, 0, 0, 0, ZoneId.of("Asia/Shanghai")).toInstant();

        // Active daytime: allowed without override
        assertTrue(svc.evaluateBeforeRun("sched-q", "Health Check", activeTime, permGuard).isAllowed());

        // Quiet hours without override: hard-blocked fail-closed
        DutyCircuitBreakerService.DutyEvaluationResult blocked =
                svc.evaluateBeforeRun("sched-q", "Health Check", quietTime, permGuard);
        assertFalse(blocked.isAllowed());
        assertEquals(DutyCircuitBreakerService.CODE_QUIET_HOURS_BLOCKED, blocked.getCode());

        // Grant explicit human one-shot override -> allowed during quiet hours
        permGuard.grantOneShotOverride(
                "sched-q", null, Collections.singletonList("RUN_SPECIFIED_TESTS"),
                "owner", "desktop", "Emergency hotfix verification", 3600L, quietTime.toEpochMilli());
        DutyCircuitBreakerService.DutyEvaluationResult allowedViaOverride =
                svc.evaluateBeforeRun("sched-q", "Health Check", quietTime, permGuard);
        assertTrue(allowedViaOverride.isAllowed());
        assertTrue(allowedViaOverride.isQuietHoursOverrideApplied());
        assertNotNull(allowedViaOverride.getActiveOverrideId());

        // Once consumed by run, quiet hours immediately re-blocks next run
        permGuard.consumeForRun("sched-q", "run-1", quietTime.toEpochMilli());
        DutyCircuitBreakerService.DutyEvaluationResult blockedAgain =
                svc.evaluateBeforeRun("sched-q", "Health Check", quietTime, permGuard);
        assertFalse(blockedAgain.isAllowed());
        assertEquals(DutyCircuitBreakerService.CODE_QUIET_HOURS_BLOCKED, blockedAgain.getCode());
    }

    @Test
    public void tripsScheduleToPausedCircuitOpenAfterThreeConsecutiveFailuresAndRequiresHumanReset() {
        DutyCircuitBreakerService svc = new DutyCircuitBreakerService(DutyGuardrailPolicy.defaults());
        Instant t0 = Instant.parse("2026-12-13T10:00:00Z");

        // 2 failures followed by 1 success resets consecutive failure counter
        svc.recordRunFailure("sched-cb", "DB Backup", "timeout #1", 100L, 0.01d, t0);
        svc.recordRunFailure("sched-cb", "DB Backup", "timeout #2", 100L, 0.01d, t0.plusSeconds(10));
        assertTrue(svc.evaluateBeforeRun("sched-cb", "DB Backup", t0.plusSeconds(20), false, null).isAllowed());
        svc.recordRunSuccess("sched-cb", "DB Backup", 100L, 0.01d, t0.plusSeconds(30));
        assertEquals(0, svc.getLedger().getCircuitState("sched-cb").getConsecutiveFailures());

        // 3 consecutive failures trip circuit to PAUSED_CIRCUIT_OPEN
        svc.recordRunFailure("sched-cb", "DB Backup", "disk full #1", 100L, 0.01d, t0.plusSeconds(40));
        svc.recordRunFailure("sched-cb", "DB Backup", "disk full #2", 100L, 0.01d, t0.plusSeconds(50));
        DutyUsageLedger.ScheduleCircuitState tripped =
                svc.recordRunFailure("sched-cb", "DB Backup", "disk full #3", 100L, 0.01d, t0.plusSeconds(60));
        assertEquals(DutyUsageLedger.ScheduleCircuitStatus.PAUSED_CIRCUIT_OPEN, tripped.getStatus());
        assertEquals(3, tripped.getConsecutiveFailures());

        // Subsequent evaluation MUST fail closed with PAUSED_CIRCUIT_OPEN
        try {
            svc.assertAllowedOrThrow("sched-cb", "DB Backup", t0.plusSeconds(70), true, "ovr_1");
            fail("Expected DutyBlockedException for open circuit");
        } catch (DutyCircuitBreakerService.DutyBlockedException ex) {
            assertEquals(DutyCircuitBreakerService.CODE_PAUSED_CIRCUIT_OPEN, ex.getErrorCode());
            assertEquals("sched-cb", ex.getScheduleId());
        }

        // Structured Needs You briefing item emitted for tripped circuit
        List<DutyUsageLedger.DutyBriefingItem> needsYou = svc.getNeedsYouBriefings();
        assertFalse(needsYou.isEmpty());
        assertEquals(DutyCircuitBreakerService.CODE_PAUSED_CIRCUIT_OPEN, needsYou.get(0).getCode());
        assertEquals(DutyUsageLedger.BriefingSeverity.CRITICAL, needsYou.get(0).getSeverity());
        assertTrue(needsYou.get(0).isRequiresHumanAction());

        // Explicit human reset restores HEALTHY and clears Needs You item
        DutyUsageLedger.ScheduleCircuitState reset = svc.resetCircuit("sched-cb", "owner:alice", "Freed disk", t0.plusSeconds(120));
        assertEquals(DutyUsageLedger.ScheduleCircuitStatus.HEALTHY, reset.getStatus());
        assertEquals(0, reset.getConsecutiveFailures());
        assertEquals("owner:alice", reset.getLastResetBy());
        assertTrue(svc.evaluateBeforeRun("sched-cb", "DB Backup", t0.plusSeconds(130), false, null).isAllowed());
        assertTrue(svc.getNeedsYouBriefings().isEmpty());
    }

    @Test
    public void globalEmergencyKillSwitchBlocksAllSchedulesPersistsAndResumesCleanly() throws Exception {
        Path stateFile = tempFolder.newFolder("duty-state").toPath().resolve("duty-ledger.json");
        DutyCircuitBreakerService svc = new DutyCircuitBreakerService(DutyGuardrailPolicy.defaults(), stateFile);
        Instant now = Instant.parse("2026-12-13T12:00:00Z");

        assertFalse(svc.isGlobalPaused());
        assertTrue(svc.evaluateBeforeRun("sched-1", "Ops Watcher", now, false, null).isAllowed());

        // Activate emergency kill-switch
        svc.pauseAll("owner:root", "Incident response freeze", now);
        assertTrue(svc.isGlobalPaused());

        // Blocks ALL schedules even if one-shot override is true
        DutyCircuitBreakerService.DutyEvaluationResult blocked1 =
                svc.evaluateBeforeRun("sched-1", "Ops Watcher", now, true, "ovr-ignore");
        assertFalse(blocked1.isAllowed());
        assertEquals(DutyCircuitBreakerService.CODE_GLOBAL_DUTY_PAUSED, blocked1.getCode());

        DutyCircuitBreakerService.DutyEvaluationResult blocked2 =
                svc.evaluateBeforeRun("sched-2", "Another Job", now, false, null);
        assertFalse(blocked2.isAllowed());
        assertEquals(DutyCircuitBreakerService.CODE_GLOBAL_DUTY_PAUSED, blocked2.getCode());

        // Persisted across restart
        DutyCircuitBreakerService reloaded = new DutyCircuitBreakerService(DutyGuardrailPolicy.defaults(), stateFile);
        assertTrue(reloaded.isGlobalPaused());
        assertEquals(DutyCircuitBreakerService.CODE_GLOBAL_DUTY_PAUSED,
                reloaded.evaluateBeforeRun("sched-1", "Ops Watcher", now, false, null).getCode());

        Map<String, Object> snap = reloaded.statusSnapshot(now);
        assertEquals(Boolean.TRUE, snap.get("globalPaused"));
        assertTrue(((Number) snap.get("needsYouCount")).intValue() >= 1);

        // Resume restores normal execution and clears global pause Needs You item
        reloaded.resumeAll("owner:root", "Incident mitigated", now.plusSeconds(60));
        assertFalse(reloaded.isGlobalPaused());
        assertTrue(reloaded.evaluateBeforeRun("sched-1", "Ops Watcher", now.plusSeconds(65), false, null).isAllowed());
        assertEquals(0, reloaded.getNeedsYouBriefings().size());
    }
}

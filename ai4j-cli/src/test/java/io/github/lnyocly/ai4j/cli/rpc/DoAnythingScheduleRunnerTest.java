package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.channel.ChannelEndpoint;
import io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard;
import io.github.lnyocly.ai4j.ambient.channel.OutboundChannelMessage;
import io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService;
import io.github.lnyocly.ai4j.ambient.duty.DutyGuardrailPolicy;
import io.github.lnyocly.ai4j.ambient.duty.DutyUsageLedger;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunStatus;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies unattended {@code do-anything} RPA scheduled execution:
 * vault credential resolution into child process env only, secret scrubbing across
 * summaries/facts/IM alerts, automatic offline HTML report generation, and validation.
 */
public class DoAnythingScheduleRunnerTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void testDoAnythingScheduleResolvesSecretsGeneratesReportAndScrubsOutputs() throws Exception {
        Path ws = tmp.newFolder("ws-rpa-pass").toPath();
        Path credFile = tmp.newFile("rpa-creds.json").toPath();
        Path ambientCfg = tmp.newFile("ambient-rpa.json").toPath();

        String prevProp = System.getProperty(FileDecisionsCredentialStore.CREDENTIALS_FILE_PROPERTY);
        System.setProperty(FileDecisionsCredentialStore.CREDENTIALS_FILE_PROPERTY, credFile.toString());
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "sess-rpa", () -> "agent:ceo", null);
        HarnessAmbientDaemon daemon = new HarnessAmbientDaemon(ws, ambientCfg, cp, null, null);
        try {
            cp.getDecisionsRuntime().getCredentialStore().store("credential:v1:erp-pass", "SuperSecretPwd!99");

            final List<List<String>> capturedCommands = new ArrayList<List<String>>();
            final List<Map<String, String>> capturedEnvs = new ArrayList<Map<String, String>>();
            daemon.setDoAnythingScheduleRunner(new DoAnythingScheduleRunner(
                    ws,
                    cp.getDecisionsRuntime().getCredentialStore(),
                    new DoAnythingScheduleRunner.CommandExecutor() {
                        @Override
                        public DoAnythingScheduleRunner.CommandOutcome execute(List<String> command,
                                                                               Path workDir,
                                                                               Map<String, String> extraEnv,
                                                                               int timeoutSeconds) {
                            capturedCommands.add(new ArrayList<String>(command));
                            capturedEnvs.add(new java.util.LinkedHashMap<String, String>(extraEnv));
                            if (command.contains("run")) {
                                return new DoAnythingScheduleRunner.CommandOutcome(
                                        0,
                                        "{\"ok\":true,\"summary\":{\"cases\":2,\"filtered\":0,\"cases_passed\":2,\"cases_failed\":0,\"cases_errored\":0,\"steps\":8,\"duration_ms\":412},\"debug\":\"SuperSecretPwd!99\"}",
                                        false
                                );
                            }
                            return new DoAnythingScheduleRunner.CommandOutcome(0, "{\"ok\":true}", false);
                        }
                    },
                    "da"
            ));

            final List<String> sentMessages = new ArrayList<String>();
            daemon.registerTestTransport("feishu-test", new ChannelEndpoint.ChannelTransport() {
                @Override
                public void sendMessage(OutboundChannelMessage message) {
                    sentMessages.add(message.getText());
                }

                @Override
                public void sendEscalationCard(EscalationOptionCard card) {
                }
            });

            ObjectNode params = CliJson.newObject();
            params.put("name", "Daily ERP Sync");
            params.put("mode", "DETECT");
            params.put("cronExpression", "interval:3600");
            params.put("actionType", "do-anything");
            params.put("daTarget", "cases/erp-sync.yaml");
            params.put("daVarsFile", "vars/prod.yaml");
            ObjectNode creds = CliJson.newObject();
            creds.put("ERP_PASSWORD", "credential:v1:erp-pass");
            params.set("daCredentialRefs", creds);
            params.put("daGenerateReport", true);
            params.put("daNotifyMode", "always");

            Map<String, Object> created = cp.createSchedule(params);
            @SuppressWarnings("unchecked")
            Map<String, Object> schedMap = (Map<String, Object>) created.get("schedule");
            String scheduleId = String.valueOf(schedMap.get("scheduleId"));

            ObjectNode trigParams = CliJson.newObject();
            trigParams.put("scheduleId", scheduleId);
            Map<String, Object> triggerRes = daemon.triggerScheduleNow(trigParams);
            assertNotNull(triggerRes.get("run"));

            assertEquals(2, capturedCommands.size());
            List<String> runCmd = capturedCommands.get(0);
            assertTrue(runCmd.contains("run"));
            assertTrue(runCmd.contains("cases/erp-sync.yaml"));
            assertTrue(runCmd.contains("--vars-file"));
            assertTrue(runCmd.contains("vars/prod.yaml"));
            assertTrue(runCmd.contains("--record"));
            assertEquals("SuperSecretPwd!99", capturedEnvs.get(0).get("ERP_PASSWORD"));

            List<String> reportCmd = capturedCommands.get(1);
            assertTrue(reportCmd.contains("report"));
            assertTrue(reportCmd.contains("-o"));
            assertTrue("Report subprocess must not receive credentials", capturedEnvs.get(1).isEmpty());

            ScheduleRunRecord latestRun = null;
            for (ScheduleRunRecord runRec : cp.getGateway().getState().getScheduleRuns().values()) {
                if (scheduleId.equals(runRec.getScheduleId())) {
                    latestRun = runRec;
                }
            }
            assertNotNull(latestRun);
            assertTrue(latestRun.getSummary().contains("RPA PASS"));
            assertTrue(latestRun.getSummary().contains("2/2 cases"));
            assertTrue(latestRun.getSummary().contains("report=.da/scheduled-runs/"));
            assertFalse(latestRun.getSummary().contains("SuperSecretPwd!99"));

            boolean foundFact = false;
            for (FactRecord fact : cp.getGateway().getState().getFacts().values()) {
                if (fact.getStatement() != null && fact.getStatement().contains("Daily ERP Sync")) {
                    foundFact = true;
                    assertTrue(fact.getStatement().contains("RPA PASS"));
                    assertFalse("Secret must never leak to ledger facts", fact.getStatement().contains("SuperSecretPwd!99"));
                }
            }
            assertTrue("Expected durable HarnessFact for RPA schedule run", foundFact);

            assertEquals(1, sentMessages.size());
            assertTrue(sentMessages.get(0).contains("[RPA OK]"));
            assertTrue(sentMessages.get(0).contains("report=.da/scheduled-runs/"));
            assertFalse("Secret must never leak to IM channel", sentMessages.get(0).contains("SuperSecretPwd!99"));
        } finally {
            daemon.close();
            cp.close();
            if (prevProp == null) {
                System.clearProperty(FileDecisionsCredentialStore.CREDENTIALS_FILE_PROPERTY);
            } else {
                System.setProperty(FileDecisionsCredentialStore.CREDENTIALS_FILE_PROPERTY, prevProp);
            }
        }
    }

    @Test
    public void testDoAnythingScheduleFailureAlertsAndMissingCredentialFailsFast() throws Exception {
        Path ws = tmp.newFolder("ws-rpa-fail").toPath();
        Path credFile = tmp.newFile("rpa-creds-fail.json").toPath();
        Path ambientCfg = tmp.newFile("ambient-rpa-fail.json").toPath();

        String prevProp = System.getProperty(FileDecisionsCredentialStore.CREDENTIALS_FILE_PROPERTY);
        System.setProperty(FileDecisionsCredentialStore.CREDENTIALS_FILE_PROPERTY, credFile.toString());
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "sess-rpa-fail", () -> "agent:ceo", null);
        HarnessAmbientDaemon daemon = new HarnessAmbientDaemon(ws, ambientCfg, cp, null, null);
        try {
            cp.getDecisionsRuntime().getCredentialStore().store("credential:v1:db-pass", "TopSecretDb#42");
            final List<List<String>> invoked = new ArrayList<List<String>>();
            daemon.setDoAnythingScheduleRunner(new DoAnythingScheduleRunner(
                    ws,
                    cp.getDecisionsRuntime().getCredentialStore(),
                    new DoAnythingScheduleRunner.CommandExecutor() {
                        @Override
                        public DoAnythingScheduleRunner.CommandOutcome execute(List<String> command,
                                                                               Path workDir,
                                                                               Map<String, String> extraEnv,
                                                                               int timeoutSeconds) {
                            invoked.add(command);
                            return new DoAnythingScheduleRunner.CommandOutcome(
                                    1,
                                    "step 3 failed with password=TopSecretDb#42",
                                    false
                            );
                        }
                    },
                    "da"
            ));

            final List<String> alerts = new ArrayList<String>();
            daemon.registerTestTransport("dingtalk-test", new ChannelEndpoint.ChannelTransport() {
                @Override
                public void sendMessage(OutboundChannelMessage message) {
                    alerts.add(message.getText());
                }

                @Override
                public void sendEscalationCard(EscalationOptionCard card) {
                }
            });

            // 1. Failing da run triggers IM alert with secret redacted
            ObjectNode failSched = CliJson.newObject();
            failSched.put("name", "Checkout Watch");
            failSched.put("actionType", "do-anything");
            failSched.put("daTarget", "cases/checkout.yaml");
            failSched.put("daCredentialRefs", "DB_PASS=credential:v1:db-pass");
            failSched.put("daGenerateReport", false);
            failSched.put("daNotifyMode", "on_failure");
            @SuppressWarnings("unchecked")
            String failSchedId = String.valueOf(((Map<String, Object>) cp.createSchedule(failSched).get("schedule")).get("scheduleId"));

            ObjectNode trig1 = CliJson.newObject();
            trig1.put("scheduleId", failSchedId);
            daemon.triggerScheduleNow(trig1);
            assertEquals(1, invoked.size());
            assertEquals(1, alerts.size());
            assertTrue(alerts.get(0).contains("[RPA Alert]"));
            assertTrue(alerts.get(0).contains("[REDACTED]"));
            assertFalse(alerts.get(0).contains("TopSecretDb#42"));

            // 2. Unresolved credential fails fast without spawning da
            ObjectNode missingCredSched = CliJson.newObject();
            missingCredSched.put("name", "Missing Vault Secret");
            missingCredSched.put("actionType", "do-anything");
            missingCredSched.put("daTarget", "cases/checkout.yaml");
            missingCredSched.put("daCredentialRefs", "MISSING_KEY=credential:v1:does-not-exist");
            @SuppressWarnings("unchecked")
            String missingSchedId = String.valueOf(((Map<String, Object>) cp.createSchedule(missingCredSched).get("schedule")).get("scheduleId"));

            ObjectNode trig2 = CliJson.newObject();
            trig2.put("scheduleId", missingSchedId);
            daemon.triggerScheduleNow(trig2);
            assertEquals("Executor must not be called when credential is missing", 1, invoked.size());
            assertEquals(2, alerts.size());
            assertTrue(alerts.get(1).contains("MISSING_KEY"));
        } finally {
            daemon.close();
            cp.close();
            if (prevProp == null) {
                System.clearProperty(FileDecisionsCredentialStore.CREDENTIALS_FILE_PROPERTY);
            } else {
                System.setProperty(FileDecisionsCredentialStore.CREDENTIALS_FILE_PROPERTY, prevProp);
            }
        }
    }

    @Test
    public void testCreateScheduleValidationRejectsBadRpaConfig() throws Exception {
        Path ws = tmp.newFolder("ws-rpa-val").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "sess-rpa-val", () -> "agent:ceo", null);
        try {
            ObjectNode missingTarget = CliJson.newObject();
            missingTarget.put("name", "Broken RPA");
            missingTarget.put("actionType", "do-anything");
            try {
                cp.createSchedule(missingTarget);
                fail("Expected missing daTarget to throw");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("daTarget"));
            }

            ObjectNode badCredRef = CliJson.newObject();
            badCredRef.put("name", "Raw Secret Rejected");
            badCredRef.put("actionType", "do-anything");
            badCredRef.put("daTarget", "cases/a.yaml");
            badCredRef.put("daCredentialRefs", "API_KEY=sk-raw-plaintext-secret");
            try {
                cp.createSchedule(badCredRef);
                fail("Expected raw secret in daCredentialRefs to be rejected");
            } catch (RuntimeException expected) {
                assertNotNull(expected.getMessage());
            }

            ObjectNode badEnvName = CliJson.newObject();
            badEnvName.put("name", "Bad Env Name");
            badEnvName.put("actionType", "do-anything");
            badEnvName.put("daTarget", "cases/a.yaml");
            badEnvName.put("daCredentialRefs", "123-BAD=credential:v1:ok");
            try {
                cp.createSchedule(badEnvName);
                fail("Expected invalid env var name to be rejected");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("Invalid env var"));
            }
        } finally {
            cp.close();
        }
    }

    @Test
    public void testTickDrivenFailedDoAnythingScheduleCountsOnceAndTripsCircuitBreaker() throws Exception {
        Path ws = tmp.newFolder("ws-rpa-cb").toPath();
        Path ambientCfg = tmp.newFile("ambient-rpa-cb.json").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "sess-rpa-cb", () -> "agent:ceo", null);
        HarnessAmbientDaemon daemon = new HarnessAmbientDaemon(ws, ambientCfg, cp, null, null);
        try {
            DutyCircuitBreakerService duty = daemon.getDutyCircuitBreaker();
            DutyGuardrailPolicy policy = duty.getPolicy();
            policy.setMaxConsecutiveFailures(3);
            policy.setDefaultScheduleMaxRunsPerDay(10);
            policy.setGlobalMaxRunsPerDay(20);
            policy.setZoneId("UTC");
            duty.updatePolicy(policy, "owner:test", Instant.parse("2026-12-13T10:00:00Z"));

            final AtomicInteger failCalls = new AtomicInteger(0);
            final AtomicInteger passCalls = new AtomicInteger(0);
            daemon.setDoAnythingScheduleRunner(new DoAnythingScheduleRunner(
                    ws,
                    cp.getDecisionsRuntime().getCredentialStore(),
                    new DoAnythingScheduleRunner.CommandExecutor() {
                        @Override
                        public DoAnythingScheduleRunner.CommandOutcome execute(List<String> command,
                                                                               Path workDir,
                                                                               Map<String, String> extraEnv,
                                                                               int timeoutSeconds) {
                            if (command.contains("cases/always-fail.yaml")) {
                                int n = failCalls.incrementAndGet();
                                return new DoAnythingScheduleRunner.CommandOutcome(1, "failed attempt #" + n, false);
                            }
                            passCalls.incrementAndGet();
                            return new DoAnythingScheduleRunner.CommandOutcome(0, "{\"ok\":true,\"cases\":1,\"passed\":1}", false);
                        }
                    },
                    "da"
            ));

            ObjectNode failSched = CliJson.newObject();
            failSched.put("name", "Flaky Checkout RPA");
            failSched.put("cronExpression", "* * * * *");
            failSched.put("actionType", "do-anything");
            failSched.put("daTarget", "cases/always-fail.yaml");
            failSched.put("daGenerateReport", false);
            @SuppressWarnings("unchecked")
            String failSchedId = String.valueOf(((Map<String, Object>) cp.createSchedule(failSched).get("schedule")).get("scheduleId"));

            Instant t0 = ZonedDateTime.of(2026, 12, 13, 12, 0, 0, 0, ZoneOffset.UTC).toInstant();
            String dateKey = "2026-12-13";

            // Tick 1: failure counted ONCE (runs=1, consecutiveFailures=1, totalSuccesses=0, ScheduleRunStatus.FAILED)
            daemon.runTickAt(t0, false);
            assertEquals(1, failCalls.get());
            DutyUsageLedger.ScheduleCircuitState c1 = duty.getLedger().getCircuitState(failSchedId);
            assertEquals(1, c1.getConsecutiveFailures());
            assertEquals(1L, c1.getTotalFailures());
            assertEquals(0L, c1.getTotalSuccesses());
            assertEquals(DutyUsageLedger.ScheduleCircuitStatus.HEALTHY, c1.getStatus());
            assertEquals(1, duty.getLedger().getScheduleUsage(dateKey, failSchedId).getRuns());
            boolean sawFailedRun = false;
            for (ScheduleRunRecord r : cp.getGateway().getState().getScheduleRuns().values()) {
                if (failSchedId.equals(r.getScheduleId())) {
                    assertEquals(ScheduleRunStatus.FAILED, r.getStatus());
                    sawFailedRun = true;
                }
            }
            assertTrue("Failed RPA run must persist ScheduleRunStatus.FAILED", sawFailedRun);

            // Tick 2: failure counted ONCE (runs=2, consecutiveFailures=2)
            daemon.runTickAt(t0.plusSeconds(60), false);
            assertEquals(2, failCalls.get());
            DutyUsageLedger.ScheduleCircuitState c2 = duty.getLedger().getCircuitState(failSchedId);
            assertEquals(2, c2.getConsecutiveFailures());
            assertEquals(0L, c2.getTotalSuccesses());
            assertEquals(DutyUsageLedger.ScheduleCircuitStatus.HEALTHY, c2.getStatus());
            assertEquals(2, duty.getLedger().getScheduleUsage(dateKey, failSchedId).getRuns());

            // Tick 3: threshold reached -> trips PAUSED_CIRCUIT_OPEN (runs=3, consecutiveFailures=3)
            daemon.runTickAt(t0.plusSeconds(120), false);
            assertEquals(3, failCalls.get());
            DutyUsageLedger.ScheduleCircuitState c3 = duty.getLedger().getCircuitState(failSchedId);
            assertEquals(3, c3.getConsecutiveFailures());
            assertEquals(0L, c3.getTotalSuccesses());
            assertEquals(DutyUsageLedger.ScheduleCircuitStatus.PAUSED_CIRCUIT_OPEN, c3.getStatus());
            assertEquals(3, duty.getLedger().getScheduleUsage(dateKey, failSchedId).getRuns());

            // Tick 4: blocked by PAUSED_CIRCUIT_OPEN -> executor NOT called again, counters unchanged
            Map<String, Object> tick4 = daemon.runTickAt(t0.plusSeconds(180), false);
            assertEquals(3, failCalls.get());
            assertEquals(Integer.valueOf(0), tick4.get("schedulesTriggered"));
            assertTrue(String.valueOf(tick4.get("summary")).contains(DutyCircuitBreakerService.CODE_PAUSED_CIRCUIT_OPEN));
            assertEquals(3, duty.getLedger().getScheduleUsage(dateKey, failSchedId).getRuns());

            // Passing RPA schedule also counts ONCE per tick (not double-counted)
            ObjectNode passSched = CliJson.newObject();
            passSched.put("name", "Healthy Sync RPA");
            passSched.put("cronExpression", "* * * * *");
            passSched.put("actionType", "do-anything");
            passSched.put("daTarget", "cases/always-pass.yaml");
            passSched.put("daGenerateReport", false);
            @SuppressWarnings("unchecked")
            String passSchedId = String.valueOf(((Map<String, Object>) cp.createSchedule(passSched).get("schedule")).get("scheduleId"));

            daemon.runTickAt(t0.plusSeconds(240), false);
            assertEquals(1, passCalls.get());
            assertEquals(1, duty.getLedger().getScheduleUsage(dateKey, passSchedId).getRuns());
            assertEquals(1L, duty.getLedger().getCircuitState(passSchedId).getTotalSuccesses());
            assertEquals(0, duty.getLedger().getCircuitState(passSchedId).getConsecutiveFailures());
        } finally {
            daemon.close();
            cp.close();
        }
    }
}

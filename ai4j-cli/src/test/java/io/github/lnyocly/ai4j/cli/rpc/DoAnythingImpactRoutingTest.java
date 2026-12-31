package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.ScheduleMode;
import io.github.lnyocly.ai4j.harness.ScheduleRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunStatus;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Contract test for the production impact-routing path: a {@code do-anything}
 * schedule that declares changed paths must derive its {@code da} selection from
 * the declarative verification map through the real daemon entry point, execute
 * exactly the cases the real {@code da list} selected, record the coverage it
 * actually executed, and fail closed whenever the plan cannot be executed, the
 * selection turns out to be empty, or an impacted module gains no executed
 * verification at all.
 */
public class DoAnythingImpactRoutingTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final String VERIFICATION_MAP = "globalTriggers:\n"
            + "  - \"pom.xml\"\n"
            + "modules:\n"
            + "  - id: core\n"
            + "    paths: [\"core/src/**\"]\n"
            + "    contractPaths: [\"core/api/**\"]\n"
            + "    fastChecks: [\"mvn -pl core test\"]\n"
            + "    selectors:\n"
            + "      - project: real-core\n"
            + "        suite: core-e2e\n"
            + "        layer: e2e\n"
            + "        tags: [core]\n"
            + "  - id: service\n"
            + "    paths: [\"service/src/**\"]\n"
            + "    dependsOn: [core]\n"
            + "    selectors:\n"
            + "      - project: real-service\n"
            + "        suite: service-e2e\n"
            + "        layer: e2e\n"
            + "  - id: isolated\n"
            + "    paths: [\"isolated/src/**\"]\n"
            + "    fastChecks: [\"mvn -pl isolated test\"]\n";

    /** One module with two real selectors; the first may return no_match for a given changed path. */
    private static final String MULTI_SELECTOR_MAP = "globalTriggers:\n"
            + "  - \"pom.xml\"\n"
            + "modules:\n"
            + "  - id: core\n"
            + "    paths: [\"core/src/**\"]\n"
            + "    selectors:\n"
            + "      - project: real-core\n"
            + "        suite: core-e2e\n"
            + "        layer: e2e\n"
            + "      - project: real-core\n"
            + "        suite: core-fallback-e2e\n"
            + "        layer: e2e\n";

    /** A contract change whose transitive consumer declares no {@code da} selector at all. */
    private static final String UNVERIFIABLE_CONSUMER_MAP = "globalTriggers:\n"
            + "  - \"pom.xml\"\n"
            + "modules:\n"
            + "  - id: core\n"
            + "    paths: [\"core/src/**\"]\n"
            + "    contractPaths: [\"core/api/**\"]\n"
            + "    selectors:\n"
            + "      - project: real-core\n"
            + "        suite: core-e2e\n"
            + "        layer: e2e\n"
            + "  - id: downstream\n"
            + "    paths: [\"downstream/src/**\"]\n"
            + "    dependsOn: [core]\n"
            + "    fastChecks: [\"mvn -pl downstream test\"]\n";

    private static final class FakeDa implements DoAnythingScheduleRunner.CommandExecutor {

        private final List<List<String>> commands = new ArrayList<List<String>>();
        private final List<String> projectsSelectingNothing = new ArrayList<String>();
        private final List<String> noMatchSuites = new ArrayList<String>();
        private final List<String> runCasesWithoutResult = new ArrayList<String>();
        /** Null keeps the realistic per-case result the real {@code da run --output json} prints. */
        private String runOutput;
        private int runExitCode = 0;
        private int listExitCode = 0;
        private boolean listSelectsNothing;
        private String recordReportJson;

        @Override
        public DoAnythingScheduleRunner.CommandOutcome execute(List<String> command,
                                                               Path workDir,
                                                               Map<String, String> extraEnv,
                                                               int timeoutSeconds) {
            commands.add(new ArrayList<String>(command));
            if (command.contains("list")) {
                String suite = firstValueAfter(command, "--suite");
                if (suite != null && noMatchSuites.contains(suite)) {
                    return new DoAnythingScheduleRunner.CommandOutcome(2,
                            "{\"ok\":false,\"error\":{\"kind\":\"no_match\",\"message\":\"no case matched\"}}", false);
                }
                return new DoAnythingScheduleRunner.CommandOutcome(listExitCode, listJson(command), false);
            }
            if (command.contains("run")) {
                if (recordReportJson != null) {
                    writeRecordReport(command, workDir, recordReportJson);
                }
                return new DoAnythingScheduleRunner.CommandOutcome(runExitCode,
                        runOutput == null ? runJson(command) : runOutput, false);
            }
            return new DoAnythingScheduleRunner.CommandOutcome(0, "{\"ok\":true}", false);
        }

        private String listJson(List<String> command) {
            String project = firstValueAfter(command, "--project");
            if (listSelectsNothing || (project != null && projectsSelectingNothing.contains(project))) {
                return "{\"ok\":true,\"total_discovered\":2,\"selected_count\":0,\"cases\":[]}";
            }
            String file = project == null ? "cases/all.yaml" : "cases/" + project + ".yaml";
            return "{\"ok\":true,\"total_discovered\":2,\"selected_count\":1,"
                    + "\"cases\":[{\"file\":\"" + file + "\",\"matched_by\":[{\"kind\":\"changed_path\"}]}]}";
        }

        /** One passed case result per executed target, exactly like the real {@code da run --output json}. */
        private String runJson(List<String> command) {
            List<String> reported = new ArrayList<String>();
            int runIndex = command.indexOf("run");
            for (int i = runIndex + 1; i < command.size(); i++) {
                String arg = command.get(i);
                if (arg.startsWith("--")) {
                    break;
                }
                if (!runCasesWithoutResult.contains(arg)) {
                    reported.add(arg);
                }
            }
            StringBuilder json = new StringBuilder();
            json.append("{\"ok\":true,\"summary\":{\"cases\":").append(reported.size())
                    .append(",\"cases_passed\":").append(reported.size())
                    .append(",\"cases_failed\":0,\"cases_errored\":0,\"steps\":3},\"cases\":[");
            for (int i = 0; i < reported.size(); i++) {
                if (i > 0) {
                    json.append(',');
                }
                json.append("{\"file\":\"").append(reported.get(i)).append("\",\"status\":\"passed\"}");
            }
            return json.append("]}").toString();
        }

        private void writeRecordReport(List<String> command, Path workDir, String reportJson) {
            String recordDir = firstValueAfter(command, "--record");
            if (recordDir == null) {
                return;
            }
            Path caseDir = workDir.resolve(recordDir).resolve("0-probe");
            try {
                Files.createDirectories(caseDir);
                Files.write(caseDir.resolve("report.json"), reportJson.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // The assertion below reports the missing evidence.
            }
        }

        List<List<String>> commandsOf(String subCommand) {
            List<List<String>> matching = new ArrayList<List<String>>();
            for (List<String> command : commands) {
                if (command.contains(subCommand)) {
                    matching.add(command);
                }
            }
            return matching;
        }
    }

    private static String firstValueAfter(List<String> command, String flag) {
        for (int i = 0; i < command.size() - 1; i++) {
            if (flag.equals(command.get(i))) {
                return command.get(i + 1);
            }
        }
        return null;
    }

    private static List<String> valuesAfter(List<String> command, String flag) {
        List<String> values = new ArrayList<String>();
        for (int i = 0; i < command.size() - 1; i++) {
            if (flag.equals(command.get(i))) {
                values.add(command.get(i + 1));
            }
        }
        return values;
    }

    private static final class Fixture {
        final HarnessControlPlaneService controlPlane;
        final HarnessAmbientDaemon daemon;
        final FakeDa da;
        final Path workspace;

        Fixture(HarnessControlPlaneService controlPlane, HarnessAmbientDaemon daemon, FakeDa da, Path workspace) {
            this.controlPlane = controlPlane;
            this.daemon = daemon;
            this.da = da;
            this.workspace = workspace;
        }

        void close() {
            daemon.close();
            controlPlane.close();
        }
    }

    private Fixture newFixture(String name, boolean writeMap) throws Exception {
        return newFixture(name, writeMap ? VERIFICATION_MAP : null);
    }

    private Fixture newFixture(String name, String mapYaml) throws Exception {
        Path ws = tmp.newFolder(name).toPath();
        if (mapYaml != null) {
            Files.write(ws.resolve("verification-map.yaml"), mapYaml.getBytes(StandardCharsets.UTF_8));
        }
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "sess-" + name, () -> "agent:ceo", null);
        HarnessAmbientDaemon daemon = new HarnessAmbientDaemon(ws, tmp.newFile(name + "-ambient.json").toPath(), cp, null, null);
        FakeDa da = new FakeDa();
        daemon.setDoAnythingScheduleRunner(new DoAnythingScheduleRunner(
                ws, cp.getDecisionsRuntime().getCredentialStore(), da, "da"));
        return new Fixture(cp, daemon, da, ws);
    }

    private static String createRoutedSchedule(HarnessControlPlaneService cp, String name, String... changedPaths) {
        ObjectNode params = CliJson.newObject();
        params.put("name", name);
        params.put("actionType", "do-anything");
        params.put("daTarget", "cases");
        params.put("daGenerateReport", false);
        for (String changedPath : changedPaths) {
            params.withArray("daChangedPaths").add(changedPath);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> schedule = (Map<String, Object>) cp.createSchedule(params).get("schedule");
        return String.valueOf(schedule.get("scheduleId"));
    }

    private static void trigger(HarnessAmbientDaemon daemon, String scheduleId) {
        ObjectNode trigger = CliJson.newObject();
        trigger.put("scheduleId", scheduleId);
        daemon.triggerScheduleNow(trigger);
    }

    private static String factFor(HarnessControlPlaneService cp, String scheduleName) {
        for (FactRecord fact : cp.getGateway().getState().getFacts().values()) {
            if (fact.getStatement() != null && fact.getStatement().contains(scheduleName)) {
                return fact.getStatement();
            }
        }
        return null;
    }

    private static ScheduleRunRecord runRecord(HarnessControlPlaneService cp, String scheduleId) {
        ScheduleRunRecord latest = null;
        for (ScheduleRunRecord record : cp.getGateway().getState().getScheduleRuns().values()) {
            if (scheduleId.equals(record.getScheduleId())) {
                latest = record;
            }
        }
        return latest;
    }

    @Test
    public void leafChangeProbesPlanSelectorWithChangedFileAndRunsOnlySelectedCase() throws Exception {
        Fixture fixture = newFixture("ws-leaf", true);
        try {
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "Leaf routing",
                    "core/src/main/Leaf.java");
            trigger(fixture.daemon, scheduleId);

            List<List<String>> lists = fixture.da.commandsOf("list");
            assertEquals("one planned selector must produce one da list probe", 1, lists.size());
            List<String> list = lists.get(0);
            assertEquals(Arrays.asList("real-core"), valuesAfter(list, "--project"));
            assertEquals(Arrays.asList("core-e2e"), valuesAfter(list, "--suite"));
            assertEquals(Arrays.asList("e2e"), valuesAfter(list, "--layer"));
            assertEquals(Arrays.asList("core"), valuesAfter(list, "--tag"));
            assertEquals(Arrays.asList("core/src/main/Leaf.java"), valuesAfter(list, "--changed-file"));
            assertTrue("an empty selection must stay a readable result", list.contains("--allow-empty"));
            assertTrue("the probe must list the declared target", list.contains("cases"));

            List<List<String>> runs = fixture.da.commandsOf("run");
            assertEquals(1, runs.size());
            List<String> run = runs.get(0);
            assertTrue("only the selected case may run: " + run, run.contains("cases/real-core.yaml"));
            assertFalse("the selection is already resolved; no dimension filter is re-applied",
                    run.contains("--project"));
            assertFalse(run.contains("--changed-file"));
            assertFalse("routed runs must stay 0-token", run.contains("--allow-ai"));

            String fact = factFor(fixture.controlPlane, "Leaf routing");
            assertNotNull("routed run must record a ledger fact", fact);
            assertTrue(fact, fact.contains("RPA PASS"));
            assertTrue(fact, fact.contains("coverageScope=PARTIAL"));
            assertTrue(fact, fact.contains("coveredModules=[core]"));
            assertTrue(fact, fact.contains("selectors=[project=real-core,suite=core-e2e,layer=e2e,tag=core]"));
            assertTrue(fact, fact.contains("changedPaths=[core/src/main/Leaf.java]"));
            assertTrue(fact, fact.contains("selectedCases=[cases/real-core.yaml]"));
            assertTrue(fact, fact.contains("acceptance=PASS"));

            ScheduleRunRecord record = runRecord(fixture.controlPlane, scheduleId);
            assertNotNull(record);
            assertEquals(ScheduleRunStatus.COMPLETED, record.getStatus());
        } finally {
            fixture.close();
        }
    }

    @Test
    public void contractChangeProbesEveryPlanSelectorAndRunsTheUnionOfSelectedCases() throws Exception {
        Fixture fixture = newFixture("ws-contract", true);
        try {
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "Contract routing",
                    "core/api/Contract.java");
            trigger(fixture.daemon, scheduleId);

            List<List<String>> lists = fixture.da.commandsOf("list");
            assertEquals("impacted module plus transitive consumer must both be probed", 2, lists.size());
            List<String> projects = new ArrayList<String>();
            for (List<String> list : lists) {
                projects.addAll(valuesAfter(list, "--project"));
                assertEquals(Arrays.asList("core/api/Contract.java"), valuesAfter(list, "--changed-file"));
            }
            assertTrue(projects.contains("real-core"));
            assertTrue(projects.contains("real-service"));

            List<List<String>> runs = fixture.da.commandsOf("run");
            assertEquals("the union is executed once", 1, runs.size());
            assertTrue(runs.get(0).contains("cases/real-core.yaml"));
            assertTrue(runs.get(0).contains("cases/real-service.yaml"));

            String fact = factFor(fixture.controlPlane, "Contract routing");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("coverageScope=PARTIAL"));
            assertTrue(fact, fact.contains("coveredModules=[core, service]"));
            assertTrue(fact, fact.contains("selectedCases=[cases/real-core.yaml, cases/real-service.yaml]"));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void globalTriggerEscalatesToFullCoverageWithoutAnyFilter() throws Exception {
        Fixture fixture = newFixture("ws-global", true);
        try {
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "Global routing", "pom.xml");
            trigger(fixture.daemon, scheduleId);

            List<List<String>> lists = fixture.da.commandsOf("list");
            assertEquals(1, lists.size());
            assertTrue("a FULL escalation must not filter by selector", valuesAfter(lists.get(0), "--project").isEmpty());
            assertTrue("a FULL escalation must not filter by changed file",
                    valuesAfter(lists.get(0), "--changed-file").isEmpty());

            List<List<String>> runs = fixture.da.commandsOf("run");
            assertEquals(1, runs.size());
            assertTrue("a FULL escalation runs the whole target", runs.get(0).contains("cases"));
            assertFalse(runs.get(0).contains("--project"));

            String fact = factFor(fixture.controlPlane, "Global routing");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("coverageScope=FULL"));
            assertTrue(fact, fact.contains("coveredModules=[core, service, isolated]"));
            assertTrue(fact, fact.contains("selectors=[none]"));
            assertTrue(fact, fact.contains("globalTriggers=[pom.xml <- pom.xml]"));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void unmappedPathEscalatesToFullCoverage() throws Exception {
        Fixture fixture = newFixture("ws-unmapped", true);
        try {
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "Unmapped routing",
                    "scripts/unknown-tool.mjs");
            trigger(fixture.daemon, scheduleId);

            List<List<String>> runs = fixture.da.commandsOf("run");
            assertEquals(1, runs.size());
            assertTrue(runs.get(0).contains("cases"));

            String fact = factFor(fixture.controlPlane, "Unmapped routing");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("coverageScope=FULL"));
            assertTrue(fact, fact.contains("unmappedPaths=[scripts/unknown-tool.mjs]"));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void noCoveringCaseFailsClosedWithoutRunningDa() throws Exception {
        Fixture fixture = newFixture("ws-uncovered", true);
        try {
            fixture.da.listSelectsNothing = true;
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "Uncovered routing",
                    "isolated/src/main/Leaf.java");
            trigger(fixture.daemon, scheduleId);

            assertEquals("the planned selector must still be probed", 1, fixture.da.commandsOf("list").size());
            assertTrue("no case may run when nothing covers the change", fixture.da.commandsOf("run").isEmpty());
            ScheduleRunRecord record = runRecord(fixture.controlPlane, scheduleId);
            assertNotNull(record);
            assertEquals(ScheduleRunStatus.FAILED, record.getStatus());
            String fact = factFor(fixture.controlPlane, "Uncovered routing");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("no da case covers"));
            assertTrue(fact, fact.contains("isolated/src/main/Leaf.java"));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void failingSelectionProbeFailsClosedWithoutRunningDa() throws Exception {
        Fixture fixture = newFixture("ws-list-error", true);
        try {
            fixture.da.listExitCode = 3;
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "Broken selection",
                    "core/src/main/Leaf.java");
            trigger(fixture.daemon, scheduleId);

            assertTrue("a broken da list must not fall through to a run", fixture.da.commandsOf("run").isEmpty());
            ScheduleRunRecord record = runRecord(fixture.controlPlane, scheduleId);
            assertNotNull(record);
            assertEquals(ScheduleRunStatus.FAILED, record.getStatus());
            String fact = factFor(fixture.controlPlane, "Broken selection");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("could not resolve the impact-routed selection"));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void multiSelectorNoMatchSkipsEmptyProbeAndRunsRemainingCoveringCase() throws Exception {
        Fixture fixture = newFixture("ws-multi-selector-no-match", MULTI_SELECTOR_MAP);
        try {
            fixture.da.noMatchSuites.add("core-e2e");
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "Multi selector fallback",
                    "core/src/main/Leaf.java");
            trigger(fixture.daemon, scheduleId);

            List<List<String>> lists = fixture.da.commandsOf("list");
            assertEquals("both module selectors must be probed", 2, lists.size());
            List<List<String>> runs = fixture.da.commandsOf("run");
            assertEquals("a selector-level no_match must not abort the remaining selector", 1, runs.size());
            assertTrue(runs.get(0).contains("cases/real-core.yaml"));
            String fact = factFor(fixture.controlPlane, "Multi selector fallback");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("RPA PASS"));
            assertTrue(fact, fact.contains("coveredModules=[core]"));
            assertEquals(ScheduleRunStatus.COMPLETED, runRecord(fixture.controlPlane, scheduleId).getStatus());
        } finally {
            fixture.close();
        }
    }

    @Test
    public void unknownPathNoMatchFromEverySelectorFailsClosedWithoutRunningDa() throws Exception {
        Fixture fixture = newFixture("ws-all-no-match", MULTI_SELECTOR_MAP);
        try {
            fixture.da.noMatchSuites.add("core-e2e");
            fixture.da.noMatchSuites.add("core-fallback-e2e");
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "Unknown path all no-match",
                    "core/src/main/UncoveredByAnyCase.java");
            trigger(fixture.daemon, scheduleId);

            assertEquals(2, fixture.da.commandsOf("list").size());
            assertTrue("no selector yielding a case must fail closed before da run",
                    fixture.da.commandsOf("run").isEmpty());
            assertEquals(ScheduleRunStatus.FAILED, runRecord(fixture.controlPlane, scheduleId).getStatus());
            String fact = factFor(fixture.controlPlane, "Unknown path all no-match");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("no da case covers"));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void explicitSelectorsCombinedWithRoutingFailClosedWithoutRunningDa() throws Exception {
        Fixture fixture = newFixture("ws-conflict", true);
        try {
            ObjectNode params = CliJson.newObject();
            params.put("name", "Conflicting routing");
            params.put("actionType", "do-anything");
            params.put("daTarget", "cases");
            params.put("daGenerateReport", false);
            params.put("daProject", "real-core");
            params.putArray("daChangedPaths").add("core/src/main/Leaf.java");
            try {
                fixture.controlPlane.createSchedule(params);
                fail("schedule creation must reject routing combined with explicit selectors");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("daChangedPaths"));
            }

            // Metadata that reaches the runner with both selection sources must still fail closed.
            Map<String, Object> metadata = new LinkedHashMap<String, Object>();
            metadata.put(DoAnythingScheduleRunner.META_ACTION_TYPE, DoAnythingScheduleRunner.ACTION_TYPE);
            metadata.put(DoAnythingScheduleRunner.META_TARGET, "cases");
            metadata.put(DoAnythingScheduleRunner.META_GENERATE_REPORT, Boolean.FALSE);
            metadata.put(DoAnythingRunOptions.META_PROJECT, "real-core");
            metadata.put(DoAnythingImpactRouting.META_CHANGED_PATHS,
                    Collections.singletonList("core/src/main/Leaf.java"));
            DoAnythingScheduleRunner runner = new DoAnythingScheduleRunner(
                    fixture.workspace, fixture.controlPlane.getDecisionsRuntime().getCredentialStore(),
                    fixture.da, "da");
            DoAnythingScheduleRunner.RunOutcome outcome = runner.execute(
                    ScheduleRecord.builder()
                            .scheduleId("sched-conflict")
                            .name("Conflicting routing")
                            .mode(ScheduleMode.DETECT)
                            .cronExpression("interval:1800")
                            .build(),
                    metadata);

            assertFalse("two selection sources must never run", outcome.isSuccess());
            assertTrue("da must not start when two selection sources are declared", fixture.da.commands.isEmpty());
            assertTrue(outcome.getFactStatement(),
                    outcome.getFactStatement().contains("impact routing cannot be combined with explicit da selectors"));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void missingVerificationMapFailsClosedWithoutRunningDa() throws Exception {
        Fixture fixture = newFixture("ws-no-map", false);
        try {
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "Missing map routing",
                    "core/src/main/Leaf.java");
            trigger(fixture.daemon, scheduleId);

            assertTrue("da must not start without a readable verification map", fixture.da.commands.isEmpty());
            ScheduleRunRecord record = runRecord(fixture.controlPlane, scheduleId);
            assertNotNull(record);
            assertEquals(ScheduleRunStatus.FAILED, record.getStatus());
            String fact = factFor(fixture.controlPlane, "Missing map routing");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("verification map not found"));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void runReportingZeroExecutedCasesIsNeverCountedAsSuccess() throws Exception {
        Fixture fixture = newFixture("ws-empty", true);
        try {
            fixture.da.runOutput =
                    "{\"ok\":true,\"summary\":{\"cases\":0,\"cases_passed\":0,\"cases_failed\":0,\"cases_errored\":0,\"steps\":0}}";
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "Empty run",
                    "core/src/main/Leaf.java");
            trigger(fixture.daemon, scheduleId);

            assertEquals("the routed run must still be attempted", 1, fixture.da.commandsOf("run").size());
            ScheduleRunRecord record = runRecord(fixture.controlPlane, scheduleId);
            assertNotNull(record);
            assertEquals("an empty run must not be a passing run", ScheduleRunStatus.FAILED, record.getStatus());
            String fact = factFor(fixture.controlPlane, "Empty run");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("RPA FAIL"));
            assertTrue(fact, fact.contains("empty_selection"));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void recordedFailedCaseDowngradesAPassingExitCode() throws Exception {
        Fixture fixture = newFixture("ws-acceptance", true);
        try {
            fixture.da.recordReportJson = "{"
                    + "\"name\":\"probe case\",\"status\":\"failed\","
                    + "\"steps\":[{\"name\":\"cli.run\",\"status\":\"failed\","
                    + "\"assertions\":[{\"path\":\"$.ok\",\"comparison\":\"equals\",\"expected\":true,\"actual\":false,\"passed\":false}]}]}";
            ObjectNode params = CliJson.newObject();
            params.put("name", "Acceptance downgrade");
            params.put("actionType", "do-anything");
            params.put("daTarget", "cases");
            params.put("daGenerateReport", true);
            params.putArray("daChangedPaths").add("core/src/main/Leaf.java");
            @SuppressWarnings("unchecked")
            Map<String, Object> schedule = (Map<String, Object>) fixture.controlPlane.createSchedule(params).get("schedule");
            String scheduleId = String.valueOf(schedule.get("scheduleId"));
            trigger(fixture.daemon, scheduleId);

            ScheduleRunRecord record = runRecord(fixture.controlPlane, scheduleId);
            assertNotNull(record);
            assertEquals("exit 0 with a recorded failed case must not pass", ScheduleRunStatus.FAILED, record.getStatus());
            String fact = factFor(fixture.controlPlane, "Acceptance downgrade");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("acceptance=FAIL"));
            assertTrue(fact, fact.contains("probe case"));
            assertTrue(fact, fact.contains("$.ok"));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void scheduleWithoutChangedPathsKeepsLegacySelectionBehaviour() throws Exception {
        Fixture fixture = newFixture("ws-legacy", true);
        try {
            ObjectNode params = CliJson.newObject();
            params.put("name", "Legacy schedule");
            params.put("actionType", "do-anything");
            params.put("daTarget", "cases");
            params.put("daGenerateReport", false);
            params.put("daProject", "real-core");
            @SuppressWarnings("unchecked")
            Map<String, Object> schedule = (Map<String, Object>) fixture.controlPlane.createSchedule(params).get("schedule");
            String scheduleId = String.valueOf(schedule.get("scheduleId"));
            trigger(fixture.daemon, scheduleId);

            assertTrue("legacy schedules must not probe da list", fixture.da.commandsOf("list").isEmpty());
            List<List<String>> runs = fixture.da.commandsOf("run");
            assertEquals(1, runs.size());
            assertEquals(Arrays.asList("real-core"), valuesAfter(runs.get(0), "--project"));
            assertTrue(runs.get(0).contains("cases"));

            String fact = factFor(fixture.controlPlane, "Legacy schedule");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("RPA PASS"));
            assertFalse("legacy schedules must not grow a coverage record", fact.contains("coverageScope="));
            assertFalse("legacy schedules must not grow an acceptance verdict", fact.contains("acceptance="));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void plannedSelectorWithoutCoveringCaseFailsClosedWithoutRunningDa() throws Exception {
        Fixture fixture = newFixture("ws-partial-zero", true);
        try {
            fixture.da.projectsSelectingNothing.add("real-service");
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "Partial zero routing",
                    "core/api/Contract.java");
            trigger(fixture.daemon, scheduleId);

            assertEquals("every planned selector must still be probed", 2, fixture.da.commandsOf("list").size());
            assertTrue("a PARTIAL plan that cannot verify every impacted module must not run",
                    fixture.da.commandsOf("run").isEmpty());
            ScheduleRunRecord record = runRecord(fixture.controlPlane, scheduleId);
            assertNotNull(record);
            assertEquals(ScheduleRunStatus.FAILED, record.getStatus());

            String fact = factFor(fixture.controlPlane, "Partial zero routing");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("no da case covers"));
            assertTrue(fact, fact.contains("impacted module(s) [service]"));
            assertTrue("coverage must stay measured, not copied from the plan", fact.contains("coveredModules=[]"));
            assertTrue(fact, fact.contains("unverifiedModules=[core, service]"));
            assertFalse(fact, fact.contains("coveredModules=[core, service]"));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void transitiveConsumerWithoutAnySelectorFailsClosedWithoutRunningDa() throws Exception {
        Fixture fixture = newFixture("ws-unverifiable-consumer", UNVERIFIABLE_CONSUMER_MAP);
        try {
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "Unverifiable consumer routing",
                    "core/api/Contract.java");
            trigger(fixture.daemon, scheduleId);

            assertEquals("only the module that declares a selector can be probed",
                    1, fixture.da.commandsOf("list").size());
            assertTrue("a transitive consumer with no selector can never be verified by a PARTIAL run",
                    fixture.da.commandsOf("run").isEmpty());
            ScheduleRunRecord record = runRecord(fixture.controlPlane, scheduleId);
            assertNotNull(record);
            assertEquals(ScheduleRunStatus.FAILED, record.getStatus());

            String fact = factFor(fixture.controlPlane, "Unverifiable consumer routing");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("impacted module(s) [downstream]"));
            assertTrue(fact, fact.contains("coveredModules=[]"));
            assertTrue(fact, fact.contains("unverifiedModules=[core, downstream]"));
            assertFalse(fact, fact.contains("coveredModules=[core, downstream]"));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void moduleWhoseCaseNeverExecutedIsNeverReportedAsCovered() throws Exception {
        Fixture fixture = newFixture("ws-unexecuted", true);
        try {
            fixture.da.runCasesWithoutResult.add("cases/real-service.yaml");
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "Unexecuted module routing",
                    "core/api/Contract.java");
            trigger(fixture.daemon, scheduleId);

            assertEquals("the selected union is still attempted once", 1, fixture.da.commandsOf("run").size());
            ScheduleRunRecord record = runRecord(fixture.controlPlane, scheduleId);
            assertNotNull(record);
            assertEquals("a module with zero executed verification must fail closed",
                    ScheduleRunStatus.FAILED, record.getStatus());

            String fact = factFor(fixture.controlPlane, "Unexecuted module routing");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("RPA FAIL"));
            assertTrue("only the module with an executed passing case may be reported as covered",
                    fact.contains("coveredModules=[core]"));
            assertTrue(fact, fact.contains("unverifiedModules=[service]"));
            assertTrue(fact, fact.contains("unverified_modules=[service]"));
            assertFalse(fact, fact.contains("coveredModules=[core, service]"));
        } finally {
            fixture.close();
        }
    }

    @Test
    public void routedRunWithoutReadableCaseResultsIsNeverAPartialPass() throws Exception {
        Fixture fixture = newFixture("ws-no-evidence", true);
        try {
            fixture.da.runOutput = "{\"ok\":true,\"summary\":{\"cases\":1,\"cases_passed\":1,"
                    + "\"cases_failed\":0,\"cases_errored\":0,\"steps\":3}}";
            String scheduleId = createRoutedSchedule(fixture.controlPlane, "No evidence routing",
                    "core/src/main/Leaf.java");
            trigger(fixture.daemon, scheduleId);

            ScheduleRunRecord record = runRecord(fixture.controlPlane, scheduleId);
            assertNotNull(record);
            assertEquals("a run whose per-case results cannot be read must not claim PARTIAL coverage",
                    ScheduleRunStatus.FAILED, record.getStatus());

            String fact = factFor(fixture.controlPlane, "No evidence routing");
            assertNotNull(fact);
            assertTrue(fact, fact.contains("coveredModules=[]"));
            assertTrue(fact, fact.contains("unverifiedModules=[core]"));
            assertTrue(fact, fact.contains("no_executed_case_evidence"));
        } finally {
            fixture.close();
        }
    }
}

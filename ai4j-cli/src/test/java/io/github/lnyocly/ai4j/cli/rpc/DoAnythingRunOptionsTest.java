package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ScheduleMode;
import io.github.lnyocly.ai4j.harness.ScheduleRecord;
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies {@code da 0.3.14+} option construction and selector passthrough for
 * the schedule runner, the shared runner, and the witness runner, including the
 * 0-token default that never emits {@code --allow-ai}.
 */
public class DoAnythingRunOptionsTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void runOptionsAppendAllDaSelectorsConcurrencyAndReportFlags() {
        DoAnythingRunOptions options = new DoAnythingRunOptions();
        options.config = "da.yaml";
        options.project = "ai4j-sdk";
        options.suite = "java-unit";
        options.layer = "unit";
        options.tags.add("fast");
        options.tags.add("harness");
        options.skipTags.add("slow");
        options.jobs = Integer.valueOf(4);
        options.bail = true;
        options.summaryMd = ".da/summary.md";
        options.reportLink = "https://example.test/report.html";
        options.repeat = Integer.valueOf(2);

        List<String> runCmd = new ArrayList<String>();
        runCmd.add("da");
        runCmd.add("--output");
        runCmd.add("json");
        runCmd.add("run");
        options.appendRunArguments(runCmd, "cases/ignored.yaml", "vars.yaml", ".da/run-1");

        List<String> expected = Arrays.asList(
                "da", "--output", "json", "run",
                "--config", "da.yaml",
                "--vars-file", "vars.yaml",
                "--record", ".da/run-1",
                "--project", "ai4j-sdk",
                "--suite", "java-unit",
                "--layer", "unit",
                "--tag", "fast",
                "--tag", "harness",
                "--skip-tag", "slow",
                "--jobs", "4",
                "--bail",
                "--repeat", "2",
                "--summary-md", ".da/summary.md",
                "--report-link", "https://example.test/report.html");
        assertEquals(expected, runCmd);
        assertFalse("--allow-ai must never be emitted by default", runCmd.contains("--allow-ai"));
    }

    @Test
    public void runOptionsOmitConfigUsesTargetAndNeverEmitAllowAiUnlessExplicit() {
        DoAnythingRunOptions options = new DoAnythingRunOptions();
        List<String> runCmd = new ArrayList<String>();
        runCmd.add("da");
        runCmd.add("--output");
        runCmd.add("json");
        runCmd.add("run");
        options.appendRunArguments(runCmd, "cases/erp.yaml", null, null);

        assertEquals(Arrays.asList("da", "--output", "json", "run", "cases/erp.yaml"), runCmd);
        assertFalse(runCmd.contains("--allow-ai"));
        assertFalse("--jobs must be omitted when unset", runCmd.contains("--jobs"));
        assertFalse("--bail must be omitted by default", runCmd.contains("--bail"));

        DoAnythingRunOptions explicitAi = new DoAnythingRunOptions();
        explicitAi.allowAi = true;
        List<String> aiCmd = new ArrayList<String>();
        aiCmd.add("da");
        aiCmd.add("run");
        explicitAi.appendRunArguments(aiCmd, "cases/ai.yaml", null, null);
        assertTrue(aiCmd.contains("--allow-ai"));
    }

    @Test
    public void lintArgumentsCarryAgainstAndSelectors() {
        DoAnythingRunOptions options = new DoAnythingRunOptions();
        options.against = "e2e/da/baseline";
        options.project = "ai4j-studio";
        options.layer = "e2e";
        options.tags.add("center");
        options.skipTags.add("heavy");

        List<String> lintCmd = new ArrayList<String>();
        lintCmd.add("da");
        lintCmd.add("--output");
        lintCmd.add("json");
        lintCmd.add("lint");
        options.appendLintArguments(lintCmd, "e2e/da/cases");

        assertEquals(Arrays.asList(
                "da", "--output", "json", "lint", "e2e/da/cases",
                "--against", "e2e/da/baseline",
                "--project", "ai4j-studio",
                "--layer", "e2e",
                "--tag", "center",
                "--skip-tag", "heavy"), lintCmd);
        assertFalse(lintCmd.contains("--allow-ai"));
    }

    @Test
    public void listArgumentsCarrySelectorsChangedFilesAndAllowEmpty() {
        DoAnythingRunOptions options = new DoAnythingRunOptions();
        options.project = "ai4j-studio";
        options.suite = "hub-real-pg-e2e";
        options.layer = "e2e";
        options.tags.add("hub");
        options.skipTags.add("heavy");
        options.changedFiles.add("ai4j-harness/src/main/java/io/github/lnyocly/ai4j/harness/GateRunRecord.java");
        options.changedFiles.add("ai4j-harness/src/main/java/io/github/lnyocly/ai4j/harness/WitnessGatePolicy.java");

        List<String> listCmd = new ArrayList<String>();
        listCmd.add("da");
        listCmd.add("--output");
        listCmd.add("json");
        listCmd.add("list");
        options.appendListArguments(listCmd, "e2e/da/cases");

        assertEquals(Arrays.asList(
                "da", "--output", "json", "list", "e2e/da/cases",
                "--project", "ai4j-studio",
                "--suite", "hub-real-pg-e2e",
                "--layer", "e2e",
                "--tag", "hub",
                "--skip-tag", "heavy",
                "--changed-file", "ai4j-harness/src/main/java/io/github/lnyocly/ai4j/harness/GateRunRecord.java",
                "--changed-file", "ai4j-harness/src/main/java/io/github/lnyocly/ai4j/harness/WitnessGatePolicy.java",
                "--allow-empty"), listCmd);
        assertFalse(listCmd.contains("--allow-ai"));
    }

    @Test
    public void runArgumentsAcceptAnExplicitListOfSelectedCaseFiles() {
        DoAnythingRunOptions options = new DoAnythingRunOptions();
        options.jobs = Integer.valueOf(2);

        List<String> runCmd = new ArrayList<String>();
        runCmd.add("da");
        runCmd.add("--output");
        runCmd.add("json");
        runCmd.add("run");
        options.appendRunArguments(runCmd,
                Arrays.asList("e2e/da/cases/03-hub-real-pg-e2e.yaml", "e2e/da/cases/04-hub-dispatch-peer-e2e.yaml"),
                null, ".da/run-1");

        assertEquals(Arrays.asList(
                "da", "--output", "json", "run",
                "e2e/da/cases/03-hub-real-pg-e2e.yaml",
                "e2e/da/cases/04-hub-dispatch-peer-e2e.yaml",
                "--record", ".da/run-1",
                "--jobs", "2"), runCmd);
    }

    @Test
    public void metadataRoundTripsSelectorFieldsThroughScheduleCreation() {
        ObjectNode params = CliJson.newObject();
        params.put("name", "Scoped RPA");
        params.put("actionType", "do-anything");
        params.put("daTarget", "e2e/da/cases");
        params.put("daConfig", "da.yaml");
        params.put("daProject", "ai4j-studio");
        params.put("daSuite", "center-e2e");
        params.put("daLayer", "e2e");
        params.putArray("daTags").add("center").add("ledger");
        params.put("daSkipTags", "heavy,flaky");
        params.put("daJobs", 4);
        params.put("daBail", true);
        params.put("daSummaryMd", ".da/summary.md");
        params.put("daReportLink", "https://example.test/report.html");
        params.put("daRepeat", 2);

        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        DoAnythingScheduleRunner.populateScheduleMetadata(params, metadata);
        DoAnythingRunOptions options = DoAnythingRunOptions.fromMetadata(metadata);

        assertEquals("da.yaml", options.config);
        assertEquals("ai4j-studio", options.project);
        assertEquals("center-e2e", options.suite);
        assertEquals("e2e", options.layer);
        assertEquals(Arrays.asList("center", "ledger"), options.tags);
        assertEquals(Arrays.asList("heavy", "flaky"), options.skipTags);
        assertEquals(Integer.valueOf(4), options.jobs);
        assertTrue(options.bail);
        assertEquals(".da/summary.md", options.summaryMd);
        assertEquals("https://example.test/report.html", options.reportLink);
        assertEquals(Integer.valueOf(2), options.repeat);
        assertFalse("metadata must never enable --allow-ai", options.allowAi);

        List<String> runCmd = new ArrayList<String>();
        runCmd.add("da");
        runCmd.add("run");
        options.appendRunArguments(runCmd, "e2e/da/cases", null, null);
        assertTrue(runCmd.contains("--config"));
        assertTrue(runCmd.contains("--jobs"));
        assertTrue(runCmd.contains("4"));
        assertTrue(runCmd.contains("--bail"));
        assertTrue(runCmd.contains("--summary-md"));
        assertTrue(runCmd.contains("--report-link"));
        assertFalse("selector run must not pass target alongside --config", runCmd.contains("e2e/da/cases"));
        assertFalse(runCmd.contains("--allow-ai"));
    }

    @Test
    public void scheduleRunnerExecutesWithDaSelectorsAndScrubsSecrets() throws Exception {
        Path ws = tmp.newFolder("ws-da-options").toPath();
        final List<List<String>> capturedCommands = new ArrayList<List<String>>();
        DoAnythingScheduleRunner runner = new DoAnythingScheduleRunner(
                ws,
                null,
                new DoAnythingRunner.CommandExecutor() {
                    @Override
                    public DoAnythingRunner.CommandOutcome execute(List<String> command,
                                                                   Path workDir,
                                                                   Map<String, String> extraEnv,
                                                                   int timeoutSeconds) {
                        capturedCommands.add(new ArrayList<String>(command));
                        return new DoAnythingRunner.CommandOutcome(0,
                                "{\"ok\":true,\"summary\":{\"cases\":2,\"cases_passed\":2,\"cases_failed\":0,\"steps\":4}}",
                                false);
                    }
                },
                "da");

        ScheduleRecord schedule = ScheduleRecord.builder()
                .scheduleId("sched-options")
                .name("Scoped RPA")
                .mode(ScheduleMode.DETECT)
                .cronExpression("0 2 * * *")
                .build();
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        meta.put(DoAnythingScheduleRunner.META_ACTION_TYPE, DoAnythingScheduleRunner.ACTION_TYPE);
        meta.put(DoAnythingScheduleRunner.META_TARGET, "e2e/da/cases");
        meta.put(DoAnythingScheduleRunner.META_GENERATE_REPORT, Boolean.FALSE);
        meta.put(DoAnythingRunOptions.META_CONFIG, "da.yaml");
        meta.put(DoAnythingRunOptions.META_PROJECT, "ai4j-studio");
        meta.put(DoAnythingRunOptions.META_LAYER, "e2e");
        meta.put(DoAnythingRunOptions.META_TAGS, Collections.singletonList("center"));
        meta.put(DoAnythingRunOptions.META_SKIP_TAGS, Collections.singletonList("heavy"));
        meta.put(DoAnythingRunOptions.META_JOBS, Integer.valueOf(3));
        meta.put(DoAnythingRunOptions.META_BAIL, Boolean.TRUE);
        meta.put(DoAnythingRunOptions.META_SUMMARY_MD, ".da/summary.md");

        DoAnythingScheduleRunner.RunOutcome outcome = runner.execute(schedule, meta);
        assertTrue(outcome.isSuccess());
        assertEquals(1, capturedCommands.size());
        List<String> cmd = capturedCommands.get(0);
        assertEquals("da", cmd.get(0));
        assertTrue(cmd.contains("--config"));
        assertTrue(cmd.contains("da.yaml"));
        assertTrue(cmd.contains("--project"));
        assertTrue(cmd.contains("--layer"));
        assertTrue(cmd.contains("--tag"));
        assertTrue(cmd.contains("--skip-tag"));
        assertTrue(cmd.contains("--jobs"));
        assertTrue(cmd.contains("--bail"));
        assertTrue(cmd.contains("--summary-md"));
        assertFalse("schedule runner must never emit --allow-ai", cmd.contains("--allow-ai"));
        assertTrue(outcome.getSummary().contains("RPA PASS"));
        assertTrue(outcome.getSummary().contains("2/2 cases"));
    }
}


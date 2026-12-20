package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.WitnessRequest;
import io.github.lnyocly.ai4j.harness.WitnessResult;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies the thin {@code da} witness runner: {@code lint --against} ->
 * {@code run --record} -> optional {@code compare}, selector passthrough,
 * zero-token default (no {@code --allow-ai}), and secret scrubbing.
 */
public class DoAnythingWitnessRunnerTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void runsLintAgainstThenRunRecordWithSelectorsAndNeverAllowAi() throws Exception {
        Path ws = tmp.newFolder("ws-witness-pass").toPath();
        final List<List<String>> commands = new ArrayList<List<String>>();
        DoAnythingWitnessRunner runner = new DoAnythingWitnessRunner(
                ws,
                new DoAnythingRunner.CommandExecutor() {
                    @Override
                    public DoAnythingRunner.CommandOutcome execute(List<String> command,
                                                                   Path workDir,
                                                                   Map<String, String> extraEnv,
                                                                   int timeoutSeconds) {
                        commands.add(new ArrayList<String>(command));
                        if (command.contains("lint")) {
                            return new DoAnythingRunner.CommandOutcome(0, "{\"ok\":true,\"errors\":[]}", false);
                        }
                        return new DoAnythingRunner.CommandOutcome(0,
                                "{\"ok\":true,\"summary\":{\"cases\":2,\"cases_passed\":2,\"cases_failed\":0,\"steps\":6}}",
                                false);
                    }
                },
                "da");

        Map<String, Object> params = new LinkedHashMap<String, Object>();
        params.put(DoAnythingWitnessRunner.PARAM_AGAINST, "e2e/da/baseline");
        params.put(DoAnythingWitnessRunner.PARAM_PROJECT, "ai4j-studio");
        params.put(DoAnythingWitnessRunner.PARAM_SUITE, "center-e2e");
        params.put(DoAnythingWitnessRunner.PARAM_LAYER, "e2e");
        params.put(DoAnythingWitnessRunner.PARAM_TAGS, Arrays.asList("center", "ledger"));
        params.put(DoAnythingWitnessRunner.PARAM_SKIP_TAGS, "heavy");
        params.put(DoAnythingWitnessRunner.PARAM_JOBS, Integer.valueOf(4));
        params.put(DoAnythingWitnessRunner.PARAM_BAIL, Boolean.TRUE);
        params.put(DoAnythingWitnessRunner.PARAM_SUMMARY_MD, ".da/summary.md");
        params.put(DoAnythingWitnessRunner.PARAM_REPORT_LINK, "https://example.test/report.html");
        params.put(DoAnythingWitnessRunner.PARAM_RECORD_DIR, ".da/witness-run-1");

        WitnessResult result = runner.run(WitnessRequest.builder()
                .gateName("da-e2e")
                .command("e2e/da/cases")
                .parameters(params)
                .build());

        assertTrue(result.isPassed());
        assertEquals(0, result.getExitCode());
        assertTrue(result.getSummary().contains("PASS"));
        assertTrue(result.getSummary().contains("2/2 cases"));
        assertEquals(2, commands.size());

        List<String> lint = commands.get(0);
        assertTrue(lint.contains("lint"));
        assertTrue(lint.contains("e2e/da/cases"));
        assertTrue(lint.contains("--against"));
        assertTrue(lint.contains("e2e/da/baseline"));
        assertTrue(lint.contains("--project"));
        assertTrue(lint.contains("--tag"));
        assertFalse(lint.contains("--allow-ai"));

        List<String> run = commands.get(1);
        assertTrue(run.contains("run"));
        assertTrue(run.contains("--record"));
        assertTrue(run.contains(".da/witness-run-1"));
        assertTrue(run.contains("--suite"));
        assertTrue(run.contains("center-e2e"));
        assertTrue(run.contains("--layer"));
        assertTrue(run.contains("--skip-tag"));
        assertTrue(run.contains("--jobs"));
        assertTrue(run.contains("4"));
        assertTrue(run.contains("--bail"));
        assertTrue(run.contains("--summary-md"));
        assertTrue(run.contains("--report-link"));
        assertFalse("witness runner must never emit --allow-ai", run.contains("--allow-ai"));
        assertFalse("witness runner lint must never emit --allow-ai", lint.contains("--allow-ai"));
    }

    @Test
    public void lintFailureStopsBeforeRunningCases() throws Exception {
        Path ws = tmp.newFolder("ws-witness-lint-fail").toPath();
        final List<List<String>> commands = new ArrayList<List<String>>();
        DoAnythingWitnessRunner runner = new DoAnythingWitnessRunner(
                ws,
                new DoAnythingRunner.CommandExecutor() {
                    @Override
                    public DoAnythingRunner.CommandOutcome execute(List<String> command,
                                                                   Path workDir,
                                                                   Map<String, String> extraEnv,
                                                                   int timeoutSeconds) {
                        commands.add(new ArrayList<String>(command));
                        return new DoAnythingRunner.CommandOutcome(3, "{\"ok\":false,\"errors\":[\"weakened\"]}", false);
                    }
                },
                "da");

        WitnessResult result = runner.run(WitnessRequest.builder()
                .gateName("da-e2e")
                .command("e2e/da/cases")
                .build());

        assertFalse(result.isPassed());
        assertEquals(3, result.getExitCode());
        assertEquals(1, commands.size());
        assertTrue(commands.get(0).contains("lint"));
        assertTrue(result.getSummary().contains("da lint failed"));
    }

    @Test
    public void lintFailureScrubsSecretsFromOutputAndSummary() throws Exception {
        Path ws = tmp.newFolder("ws-witness-lint-secret").toPath();
        DoAnythingWitnessRunner runner = new DoAnythingWitnessRunner(
                ws,
                new DoAnythingRunner.CommandExecutor() {
                    @Override
                    public DoAnythingRunner.CommandOutcome execute(List<String> command,
                                                                   Path workDir,
                                                                   Map<String, String> extraEnv,
                                                                   int timeoutSeconds) {
                        return new DoAnythingRunner.CommandOutcome(3,
                                "{\"ok\":false,\"errors\":[\"weakened token=LintSecret#99\"]}", false);
                    }
                },
                "da");

        Map<String, Object> params = new LinkedHashMap<String, Object>();
        params.put("secretValues", Arrays.asList("LintSecret#99"));

        WitnessResult result = runner.run(WitnessRequest.builder()
                .gateName("da-e2e")
                .command("e2e/da/cases")
                .parameters(params)
                .build());

        assertFalse(result.isPassed());
        assertEquals(3, result.getExitCode());
        assertFalse("secret must be scrubbed from lint failure output",
                result.getOutput().contains("LintSecret#99"));
        assertTrue(result.getOutput().contains("[REDACTED]"));
        assertFalse("secret must be scrubbed from lint failure summary",
                result.getSummary().contains("LintSecret#99"));
        assertTrue(result.getSummary().contains("[REDACTED]"));
    }

    @Test
    public void optionalCompareDetectsRegressionAndScrubsSecrets() throws Exception {
        Path ws = tmp.newFolder("ws-witness-compare").toPath();
        Path recordDir = ws.resolve(".da/witness-run-2");
        Files.createDirectories(recordDir);
        final List<List<String>> commands = new ArrayList<List<String>>();
        DoAnythingWitnessRunner runner = new DoAnythingWitnessRunner(
                ws,
                new DoAnythingRunner.CommandExecutor() {
                    @Override
                    public DoAnythingRunner.CommandOutcome execute(List<String> command,
                                                                   Path workDir,
                                                                   Map<String, String> extraEnv,
                                                                   int timeoutSeconds) {
                        commands.add(new ArrayList<String>(command));
                        if (command.contains("compare")) {
                            return new DoAnythingRunner.CommandOutcome(1, "{\"ok\":true,\"regressed\":1}", false);
                        }
                        if (command.contains("lint")) {
                            return new DoAnythingRunner.CommandOutcome(0, "{\"ok\":true}", false);
                        }
                        return new DoAnythingRunner.CommandOutcome(0,
                                "{\"ok\":true,\"summary\":{\"cases\":1,\"cases_passed\":1},\"leak\":\"TopSecretValue#42\"}",
                                false);
                    }
                },
                "da");

        Map<String, Object> params = new LinkedHashMap<String, Object>();
        params.put(DoAnythingWitnessRunner.PARAM_RECORD_DIR, ".da/witness-run-2");
        params.put(DoAnythingWitnessRunner.PARAM_COMPARE_BASELINE, ".da/baseline-run");
        params.put("secretValues", Arrays.asList("TopSecretValue#42"));

        WitnessResult result = runner.run(WitnessRequest.builder()
                .gateName("da-e2e")
                .command("e2e/da/cases")
                .parameters(params)
                .build());

        assertFalse(result.isPassed());
        assertEquals(1, result.getExitCode());
        assertTrue(result.getSummary().contains("compare regressed"));
        assertEquals(3, commands.size());
        List<String> compare = commands.get(2);
        assertTrue(compare.contains("compare"));
        assertTrue(compare.contains(".da/baseline-run"));
        assertTrue(compare.contains(".da/witness-run-2"));
        assertFalse("secret value must be scrubbed from witness output",
                result.getOutput().contains("TopSecretValue#42"));
        assertTrue(result.getOutput().contains("[REDACTED]"));
        assertTrue(result.getArtifacts().containsKey("compareExitCode"));
    }

    @Test
    public void runJsonOkFalseFailsEvenWithZeroExitCode() throws Exception {
        Path ws = tmp.newFolder("ws-witness-ok-false").toPath();
        DoAnythingWitnessRunner runner = new DoAnythingWitnessRunner(
                ws,
                new DoAnythingRunner.CommandExecutor() {
                    @Override
                    public DoAnythingRunner.CommandOutcome execute(List<String> command,
                                                                   Path workDir,
                                                                   Map<String, String> extraEnv,
                                                                   int timeoutSeconds) {
                        if (command.contains("lint")) {
                            return new DoAnythingRunner.CommandOutcome(0, "{\"ok\":true}", false);
                        }
                        return new DoAnythingRunner.CommandOutcome(0,
                                "{\"ok\":false,\"summary\":{\"cases\":1,\"cases_passed\":0,\"cases_failed\":1}}",
                                false);
                    }
                },
                "da");

        Map<String, Object> params = new LinkedHashMap<String, Object>();
        params.put(DoAnythingWitnessRunner.PARAM_RECORD_DIR, ".da/witness-run-3");

        WitnessResult result = runner.run(WitnessRequest.builder()
                .gateName("da-e2e")
                .command("e2e/da/cases")
                .parameters(params)
                .build());

        assertFalse("da run JSON ok:false must not pass even on exit 0", result.isPassed());
        assertTrue(result.getSummary().contains("FAIL"));
    }

    @Test
    public void missingTargetFailsWithoutSpawnSubprocess() throws Exception {
        Path ws = tmp.newFolder("ws-witness-missing").toPath();
        final List<List<String>> commands = new ArrayList<List<String>>();
        DoAnythingWitnessRunner runner = new DoAnythingWitnessRunner(
                ws,
                new DoAnythingRunner.CommandExecutor() {
                    @Override
                    public DoAnythingRunner.CommandOutcome execute(List<String> command,
                                                                   Path workDir,
                                                                   Map<String, String> extraEnv,
                                                                   int timeoutSeconds) {
                        commands.add(new ArrayList<String>(command));
                        return new DoAnythingRunner.CommandOutcome(0, "{}", false);
                    }
                },
                "da");

        WitnessResult result = runner.run(WitnessRequest.builder().gateName("da-e2e").build());

        assertFalse(result.isPassed());
        assertEquals(2, result.getExitCode());
        assertTrue(commands.isEmpty());
        assertTrue(result.getSummary().contains("target is required"));
    }
}

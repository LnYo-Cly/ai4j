package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceContext;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceFinding;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceResult;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceStatus;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Execution mechanics of one scheduled {@code da} run: resolving an impact-routed
 * selection with the real {@code da list}, executing exactly the selected cases
 * with optional evidence recording and offline report generation, and turning the
 * recorded evidence into a structured acceptance verdict.
 *
 * <p>Every failure mode here fails closed: a broken {@code da list} probe, an
 * unreadable result, or a selection that resolves to no case stops the run before
 * any case executes.</p>
 */
final class DoAnythingScheduleExecution {

    private static final int LIST_TIMEOUT_SECONDS = 120;
    private static final int REPORT_TIMEOUT_CAP_SECONDS = 60;

    private final Path workspacePath;
    private final DoAnythingRunner.CommandExecutor executor;

    DoAnythingScheduleExecution(Path workspacePath, DoAnythingRunner.CommandExecutor executor) {
        this.workspacePath = workspacePath;
        this.executor = executor;
    }

    /** Result of probing the planned selectors with {@code da list}. */
    static final class Selection {

        private final List<String> caseFiles;
        private final List<String> selectorsWithoutCase;
        private final String failure;
        private final int failureExitCode;

        Selection(List<String> caseFiles, List<String> selectorsWithoutCase, String failure, int failureExitCode) {
            this.caseFiles = caseFiles == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(caseFiles));
            this.selectorsWithoutCase = selectorsWithoutCase == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(selectorsWithoutCase));
            this.failure = failure;
            this.failureExitCode = failureExitCode;
        }

        List<String> getCaseFiles() {
            return caseFiles;
        }

        List<String> getSelectorsWithoutCase() {
            return selectorsWithoutCase;
        }

        /** Non-null when the routed run must not start. */
        String getFailure() {
            return failure;
        }

        int getFailureExitCode() {
            return failureExitCode;
        }
    }

    /** One executed {@code da run} plus its optional offline report. */
    static final class RunResult {

        final int exitCode;
        final boolean timedOut;
        final String output;
        final DoAnythingRunner.RunStats stats;
        final String reportRelPath;
        final String reportNote;
        final boolean passed;
        final Path recordDir;

        RunResult(int exitCode, boolean timedOut, String output, DoAnythingRunner.RunStats stats,
                  String reportRelPath, String reportNote, boolean passed, Path recordDir) {
            this.exitCode = exitCode;
            this.timedOut = timedOut;
            this.output = output == null ? "" : output;
            this.stats = stats;
            this.reportRelPath = reportRelPath;
            this.reportNote = reportNote == null ? "" : reportNote;
            this.passed = passed;
            this.recordDir = recordDir;
        }
    }

    /**
     * Probes every planned selector with the real {@code da list} and returns the
     * union of the selected case files.
     */
    Selection resolveSelection(String bin,
                               DoAnythingImpactRouting routing,
                               String target,
                               List<String> resolvedSecrets) {
        List<String> selectedCases = new ArrayList<String>();
        List<String> selectorsWithoutCase = new ArrayList<String>();
        for (DoAnythingRunOptions probe : routing.getSelectionProbes()) {
            List<String> listCmd = new ArrayList<String>();
            listCmd.add(bin);
            listCmd.add("--output");
            listCmd.add("json");
            listCmd.add("list");
            probe.appendListArguments(listCmd, target);
            DoAnythingRunner.CommandOutcome listResult = executor.execute(
                    listCmd, workspacePath, Collections.<String, String>emptyMap(), LIST_TIMEOUT_SECONDS);
            if (listResult.timedOut || listResult.exitCode != 0) {
                return new Selection(null, null,
                        "could not resolve the impact-routed selection for " + probe.describeSelection()
                                + " (da list exit=" + listResult.exitCode + "): "
                                + truncate(DoAnythingRunner.scrubSecrets(listResult.output, resolvedSecrets), 320),
                        listResult.exitCode);
            }
            List<String> files = parseSelectedCaseFiles(listResult.output);
            if (files == null) {
                return new Selection(null, null,
                        "could not read the da list result for " + probe.describeSelection() + ": "
                                + truncate(DoAnythingRunner.scrubSecrets(listResult.output, resolvedSecrets), 320),
                        -1);
            }
            if (files.isEmpty()) {
                selectorsWithoutCase.add(probe.describeSelection());
            }
            for (String file : files) {
                if (!selectedCases.contains(file)) {
                    selectedCases.add(file);
                }
            }
        }
        if (selectedCases.isEmpty()) {
            return new Selection(null, null,
                    "refused impact-routed da run: no da case covers "
                            + routing.getCoverage().getChangedPaths() + " within the planned selectors "
                            + routing.getCoverage().getSelectors(),
                    -1);
        }
        return new Selection(selectedCases, selectorsWithoutCase, null, 0);
    }

    RunResult run(String bin,
                  DoAnythingRunOptions options,
                  List<String> targets,
                  String varsFile,
                  boolean generateReport,
                  String scheduleId,
                  Map<String, String> extraEnv,
                  List<String> resolvedSecrets,
                  int timeoutSeconds) {
        Path recordDir = null;
        if (generateReport) {
            recordDir = DoAnythingRunner.allocateRunDirectory(workspacePath, scheduleId, "scheduled-runs");
        }

        List<String> runCmd = new ArrayList<String>();
        runCmd.add(bin);
        runCmd.add("--output");
        runCmd.add("json");
        runCmd.add("run");
        options.appendRunArguments(runCmd, targets, varsFile,
                recordDir == null ? null : DoAnythingRunner.relativizeIfInsideWorkspace(workspacePath, recordDir));

        DoAnythingRunner.CommandOutcome runResult = executor.execute(runCmd, workspacePath, extraEnv, timeoutSeconds);
        String scrubbedRunOutput = DoAnythingRunner.scrubSecrets(runResult.output, resolvedSecrets);

        String reportRelPath = null;
        String reportNote = "";
        if (generateReport && recordDir != null) {
            Path reportHtml = recordDir.resolve("report.html");
            String recordArg = DoAnythingRunner.relativizeIfInsideWorkspace(workspacePath, recordDir);
            String reportArg = DoAnythingRunner.relativizeIfInsideWorkspace(workspacePath, reportHtml);
            List<String> reportCmd = new ArrayList<String>();
            reportCmd.add(bin);
            reportCmd.add("--output");
            reportCmd.add("json");
            reportCmd.add("report");
            reportCmd.add(recordArg);
            reportCmd.add("-o");
            reportCmd.add(reportArg);
            DoAnythingRunner.CommandOutcome reportResult = executor.execute(reportCmd, workspacePath,
                    Collections.<String, String>emptyMap(), Math.min(timeoutSeconds, REPORT_TIMEOUT_CAP_SECONDS));
            if (reportResult.exitCode == 0 && !reportResult.timedOut) {
                reportRelPath = reportArg;
                reportNote = " · report=" + reportRelPath;
            } else {
                String scrubbedReportErr = truncate(
                        DoAnythingRunner.scrubSecrets(reportResult.output, resolvedSecrets), 180);
                reportNote = " · report_error="
                        + (scrubbedReportErr.isEmpty() ? ("exit=" + reportResult.exitCode) : scrubbedReportErr);
            }
        }

        DoAnythingRunner.RunStats stats = DoAnythingRunner.parseRunJson(scrubbedRunOutput);
        boolean passed = !runResult.timedOut && runResult.exitCode == 0 && (stats == null || stats.ok);
        return new RunResult(runResult.exitCode, runResult.timedOut, scrubbedRunOutput, stats,
                reportRelPath, reportNote, passed, recordDir);
    }

    /** Structured acceptance verdict for the executed {@code da run}. */
    HarnessAcceptanceResult evaluateAcceptance(RunResult result) {
        DoAnythingAcceptanceEvaluator evaluator = new DoAnythingAcceptanceEvaluator();
        Map<String, Object> artifacts = new LinkedHashMap<String, Object>();
        artifacts.put(DoAnythingAcceptanceEvaluator.ARTIFACT_EXIT_CODE, Integer.valueOf(result.exitCode));
        if (result.recordDir != null) {
            artifacts.put(DoAnythingAcceptanceEvaluator.ARTIFACT_RECORD_DIR,
                    DoAnythingRunner.relativizeIfInsideWorkspace(workspacePath, result.recordDir));
        }
        HarnessAcceptanceResult evaluated = evaluator.evaluate(HarnessAcceptanceContext.builder()
                .workspace(workspacePath.toString())
                .artifacts(artifacts)
                .build());
        if (evaluated == null) {
            return HarnessAcceptanceResult.builder()
                    .checkId(DoAnythingAcceptanceEvaluator.DEFAULT_CHECK_ID)
                    .status(HarnessAcceptanceStatus.ERROR)
                    .summary("da acceptance evaluator returned no result")
                    .findings(new ArrayList<HarnessAcceptanceFinding>())
                    .build();
        }
        return evaluated;
    }

    static String describeFindings(HarnessAcceptanceResult acceptance) {
        StringBuilder text = new StringBuilder();
        text.append("acceptance ").append(acceptance.getStatus()).append(": ").append(acceptance.getSummary());
        List<HarnessAcceptanceFinding> findings = acceptance.getFindings();
        if (findings != null) {
            int limit = Math.min(findings.size(), 5);
            for (int i = 0; i < limit; i++) {
                HarnessAcceptanceFinding finding = findings.get(i);
                if (finding == null) {
                    continue;
                }
                text.append("\n- ").append(finding.getRequirementId()).append(": ").append(finding.getMessage());
            }
            if (findings.size() > limit) {
                text.append("\n- ... ").append(findings.size() - limit).append(" more finding(s)");
            }
        }
        return text.toString();
    }

    /**
     * Reads the {@code cases[].file} entries of a {@code da list --output json}
     * result. Returns {@code null} when the output is not readable JSON, so the
     * caller can fail closed instead of mistaking a parse failure for an empty
     * selection.
     */
    private static List<String> parseSelectedCaseFiles(String rawOutput) {
        if (rawOutput == null || rawOutput.trim().isEmpty()) {
            return null;
        }
        int start = rawOutput.indexOf('{');
        int end = rawOutput.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        List<String> files = new ArrayList<String>();
        try {
            JsonNode root = CliJson.parseObject(rawOutput.substring(start, end + 1));
            JsonNode cases = root == null ? null : root.get("cases");
            if (cases == null || !cases.isArray()) {
                return null;
            }
            for (JsonNode item : cases) {
                String file = item == null || !item.has("file")
                        ? null
                        : DoAnythingRunner.trimToNull(item.get("file").asText());
                if (file != null && !files.contains(file)) {
                    files.add(file);
                }
            }
        } catch (RuntimeException ex) {
            return null;
        }
        return files;
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, maxChars) + "...";
    }
}

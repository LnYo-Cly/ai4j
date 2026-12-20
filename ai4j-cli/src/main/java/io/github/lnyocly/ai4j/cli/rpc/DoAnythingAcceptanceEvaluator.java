package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceContext;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceEvaluator;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceFinding;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceResult;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceStatus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure, side-effect-free {@link HarnessAcceptanceEvaluator} that maps a
 * recorded {@code do-anything} ({@code da}) run to a
 * {@link HarnessAcceptanceResult}.
 *
 * <p>Inputs come solely from {@link HarnessAcceptanceContext#getArtifacts()}:</p>
 * <ul>
 *   <li>{@code exitCode} (required) — the {@code da run} process exit code;</li>
 *   <li>{@code recordDir} (optional) — a {@code da run --record} directory containing
 *       per-case {@code meta.json} and {@code report.json} files.</li>
 * </ul>
 *
 * <p>Exit code mapping: {@code 0} → {@code PASS}, {@code 1} → {@code FAIL}
 * (assertion failure), {@code 2} → {@code ERROR} (usage/configuration),
 * {@code 3} → {@code ERROR} (case validation), {@code 4} → {@code ERROR}
 * (case execution error), any other value → {@code ERROR} (unknown/interrupted).
 * The evaluator never launches processes and never writes files; it only reads
 * the already-recorded JSON files to build structured findings.</p>
 */
final class DoAnythingAcceptanceEvaluator implements HarnessAcceptanceEvaluator {

    static final String ARTIFACT_EXIT_CODE = "exitCode";
    static final String ARTIFACT_RECORD_DIR = "recordDir";
    static final String DEFAULT_CHECK_ID = "da-run";

    static final int EXIT_PASS = 0;
    static final int EXIT_ASSERTION_FAILED = 1;
    static final int EXIT_USAGE_OR_CONFIG = 2;
    static final int EXIT_CASE_INVALID = 3;
    static final int EXIT_CASE_ERROR = 4;
    static final int EXIT_UNKNOWN = 5;

    @Override
    public HarnessAcceptanceResult evaluate(HarnessAcceptanceContext context) {
        if (context == null) {
            return result(null, HarnessAcceptanceStatus.ERROR, "acceptance context is required",
                    Collections.<HarnessAcceptanceFinding>emptyList());
        }
        String checkId = stringArtifact(context, "checkId");
        if (checkId == null) {
            checkId = DEFAULT_CHECK_ID;
        }
        Integer exitCode = intArtifact(context, ARTIFACT_EXIT_CODE);
        if (exitCode == null) {
            return result(checkId, HarnessAcceptanceStatus.ERROR,
                    "missing required artifact `exitCode`; cannot evaluate da run acceptance",
                    Collections.<HarnessAcceptanceFinding>emptyList());
        }

        String recordDir = stringArtifact(context, ARTIFACT_RECORD_DIR);
        Path recordPath = resolvePath(context.getWorkspace(), recordDir);
        List<HarnessAcceptanceFinding> findings = new ArrayList<HarnessAcceptanceFinding>();
        List<String> caseSummaries = new ArrayList<String>();
        int failedCases = 0;
        int erroredCases = 0;
        if (recordPath != null) {
            collectFindings(recordPath, findings, caseSummaries);
            failedCases = countStatus(recordPath, "failed");
            erroredCases = countStatus(recordPath, "error");
        }

        HarnessAcceptanceStatus status = mapExitCode(exitCode.intValue());
        if (status == HarnessAcceptanceStatus.PASS && (failedCases > 0 || erroredCases > 0)) {
            status = erroredCases > 0 ? HarnessAcceptanceStatus.ERROR : HarnessAcceptanceStatus.FAIL;
        }
        if (status == HarnessAcceptanceStatus.PASS && !findings.isEmpty()) {
            status = HarnessAcceptanceStatus.FAIL;
        }
        if (status != HarnessAcceptanceStatus.PASS && findings.isEmpty()) {
            findings.add(HarnessAcceptanceFinding.builder()
                    .requirementId(checkId)
                    .message(describeExitCode(exitCode.intValue()))
                    .artifactLocation(recordDir)
                    .repairHint(repairHint(exitCode.intValue()))
                    .build());
        }

        StringBuilder summary = new StringBuilder();
        summary.append("da run exit=").append(exitCode).append(" -> ").append(status);
        if (!caseSummaries.isEmpty()) {
            summary.append(" (").append(failedCases).append(" failed, ")
                    .append(erroredCases).append(" errored of ").append(caseSummaries.size()).append(" case(s))");
        }
        if (!findings.isEmpty() && status != HarnessAcceptanceStatus.PASS) {
            summary.append(": ").append(findings.get(0).getMessage());
        }
        return result(checkId, status, summary.toString(), findings);
    }

    @Override
    public String getEvaluatorId() {
        return "ai4j-cli:do-anything-acceptance";
    }

    @Override
    public String getEvaluatorVersion() {
        return "v1";
    }

    static HarnessAcceptanceStatus mapExitCode(int exitCode) {
        switch (exitCode) {
            case EXIT_PASS:
                return HarnessAcceptanceStatus.PASS;
            case EXIT_ASSERTION_FAILED:
                return HarnessAcceptanceStatus.FAIL;
            case EXIT_USAGE_OR_CONFIG:
            case EXIT_CASE_INVALID:
            case EXIT_CASE_ERROR:
            default:
                return HarnessAcceptanceStatus.ERROR;
        }
    }

    static String describeExitCode(int exitCode) {
        switch (exitCode) {
            case EXIT_PASS:
                return "da run exited 0 (all selected cases passed)";
            case EXIT_ASSERTION_FAILED:
                return "da run exited 1 (one or more assertions failed)";
            case EXIT_USAGE_OR_CONFIG:
                return "da run exited 2 (usage or configuration error)";
            case EXIT_CASE_INVALID:
                return "da run exited 3 (case file validation failed)";
            case EXIT_CASE_ERROR:
                return "da run exited 4 (one or more cases errored during execution)";
            case EXIT_UNKNOWN:
                return "da run exited 5 (interrupted or unknown failure)";
            default:
                return "da run exited " + exitCode + " (unrecognized exit code)";
        }
    }

    private static String repairHint(int exitCode) {
        switch (exitCode) {
            case EXIT_ASSERTION_FAILED:
                return "Inspect the failing assertion paths in report.json and fix the behavior or expectation.";
            case EXIT_USAGE_OR_CONFIG:
                return "Check da selectors, --config/--record paths, and CLI arguments.";
            case EXIT_CASE_INVALID:
                return "Run `da lint` on the case files and fix validation errors.";
            case EXIT_CASE_ERROR:
                return "Inspect the errored step's environment/error message in report.json.";
            default:
                return "Re-run `da run` with the same selection and inspect the recorded evidence.";
        }
    }

    private static void collectFindings(Path recordDir,
                                        List<HarnessAcceptanceFinding> findings,
                                        List<String> caseSummaries) {
        if (findFiles(recordDir, "report.json").isEmpty()) {
            collectMetaFindings(recordDir, findings, caseSummaries);
            return;
        }
        for (Path report : findFiles(recordDir, "report.json")) {
            JsonNode root = readJson(report);
            if (root == null) {
                continue;
            }
            String caseName = text(root, "name");
            String caseStatus = text(root, "status");
            if (caseName != null && caseStatus != null) {
                caseSummaries.add(caseName + "=" + caseStatus);
            }
            JsonNode steps = root.get("steps");
            if (steps != null && steps.isArray()) {
                int stepIndex = 0;
                for (JsonNode step : steps) {
                    stepIndex++;
                    collectStepAssertions(report, caseName, caseStatus, stepIndex, step, findings);
                }
            }
            JsonNode error = root.get("error");
            if (error != null && error.isObject() && "error".equals(caseStatus)) {
                findings.add(HarnessAcceptanceFinding.builder()
                        .requirementId(caseName == null ? report.getParent().getFileName().toString() : caseName)
                        .message("case errored: " + text(error, "kind") + " - " + text(error, "message"))
                        .artifactLocation(report.toString())
                        .repairHint("Inspect the errored step's environment/error message in report.json.")
                        .build());
            }
        }
    }

    private static void collectStepAssertions(Path report,
                                              String caseName,
                                              String caseStatus,
                                              int stepIndex,
                                              JsonNode step,
                                              List<HarnessAcceptanceFinding> findings) {
        if (step == null || !step.isObject()) {
            return;
        }
        String stepName = text(step, "name");
        JsonNode assertions = step.get("assertions");
        if (assertions != null && assertions.isArray()) {
            for (JsonNode assertion : assertions) {
                if (assertion == null || !assertion.isObject()) {
                    continue;
                }
                if (assertion.has("passed") && assertion.get("passed").asBoolean(true)) {
                    continue;
                }
                String path = text(assertion, "path");
                String comparison = text(assertion, "comparison");
                String expected = text(assertion, "expected");
                String actual = text(assertion, "actual");
                String message = text(assertion, "message");
                StringBuilder text = new StringBuilder();
                text.append("assertion failed at step ").append(stepIndex);
                if (stepName != null) {
                    text.append(" (").append(stepName).append(")");
                }
                text.append(": ").append(path == null ? "$" : path);
                if (comparison != null) {
                    text.append(" ").append(comparison);
                }
                if (expected != null) {
                    text.append(" expected ").append(expected);
                }
                if (actual != null) {
                    text.append(", actual ").append(actual);
                }
                if (message != null) {
                    text.append(" (").append(message).append(")");
                }
                findings.add(HarnessAcceptanceFinding.builder()
                        .requirementId(caseName == null ? "case" : caseName)
                        .message(text.toString())
                        .artifactLocation(report.toString())
                        .repairHint("Fix the behavior or expectation for " + (path == null ? "the assertion" : path) + ".")
                        .build());
            }
        }
        JsonNode error = step.get("error");
        if (error != null && error.isObject() && "error".equals(text(step, "status"))) {
            findings.add(HarnessAcceptanceFinding.builder()
                    .requirementId(caseName == null ? "case" : caseName)
                    .message("step " + stepIndex + " errored: " + text(error, "kind") + " - " + text(error, "message"))
                    .artifactLocation(report.toString())
                    .repairHint("Inspect the errored step's environment/error message in report.json.")
                    .build());
        }
    }

    private static void collectMetaFindings(Path recordDir,
                                            List<HarnessAcceptanceFinding> findings,
                                            List<String> caseSummaries) {
        for (Path meta : findFiles(recordDir, "meta.json")) {
            JsonNode root = readJson(meta);
            if (root == null) {
                continue;
            }
            String caseName = text(root, "case_name");
            String caseStatus = text(root, "status");
            if (caseName != null && caseStatus != null) {
                caseSummaries.add(caseName + "=" + caseStatus);
            }
            if ("failed".equalsIgnoreCase(caseStatus) || "error".equalsIgnoreCase(caseStatus)) {
                findings.add(HarnessAcceptanceFinding.builder()
                        .requirementId(caseName == null ? meta.getParent().getFileName().toString() : caseName)
                        .message("recorded case " + caseName + " has status " + caseStatus
                                + " (no report.json recorded; see meta.json)")
                        .artifactLocation(meta.toString())
                        .repairHint("Re-run `da run --record` so report.json captures the failing assertions, then inspect it.")
                        .build());
            }
        }
    }

    private static int countStatus(Path recordDir, String status) {
        List<Path> reports = findFiles(recordDir, "report.json");
        boolean useMeta = reports.isEmpty();
        int count = 0;
        for (Path report : reports) {
            JsonNode root = readJson(report);
            if (root != null && status.equalsIgnoreCase(String.valueOf(text(root, "status")))) {
                count++;
            }
        }
        if (useMeta) {
            for (Path meta : findFiles(recordDir, "meta.json")) {
                JsonNode root = readJson(meta);
                if (root != null && status.equalsIgnoreCase(String.valueOf(text(root, "status")))) {
                    count++;
                }
            }
        }
        return count;
    }

    private static List<Path> findFiles(Path root, String fileName) {
        List<Path> found = new ArrayList<Path>();
        if (root == null || !Files.isDirectory(root)) {
            return found;
        }
        collectFiles(root, fileName, found, 0);
        Collections.sort(found);
        return found;
    }

    private static void collectFiles(Path dir, String fileName, List<Path> found, int depth) {
        if (depth > 4) {
            return;
        }
        List<Path> children;
        try {
            children = new ArrayList<Path>();
            java.util.stream.Stream<Path> stream = Files.list(dir);
            try {
                stream.forEach(children::add);
            } finally {
                stream.close();
            }
        } catch (IOException ignored) {
            return;
        }
        Collections.sort(children);
        for (Path child : children) {
            if (Files.isDirectory(child)) {
                collectFiles(child, fileName, found, depth + 1);
            } else if (child.getFileName() != null && fileName.equals(child.getFileName().toString())) {
                found.add(child);
            }
        }
    }

    private static JsonNode readJson(Path file) {
        try {
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) {
                return null;
            }
            return CliJson.parseObject(text);
        } catch (IOException ignored) {
            return null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Path resolvePath(String workspace, String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        Path path = Paths.get(value.trim());
        if (!path.isAbsolute() && workspace != null && !workspace.trim().isEmpty()) {
            path = Paths.get(workspace.trim()).resolve(path);
        }
        return path.normalize();
    }

    private static String stringArtifact(HarnessAcceptanceContext context, String key) {
        if (context == null || context.getArtifacts() == null) {
            return null;
        }
        Object value = context.getArtifacts().get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static Integer intArtifact(HarnessAcceptanceContext context, String key) {
        if (context == null || context.getArtifacts() == null) {
            return null;
        }
        Object value = context.getArtifacts().get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return Integer.valueOf(((Number) value).intValue());
        }
        try {
            return Integer.valueOf(Integer.parseInt(String.valueOf(value).trim()));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value.isTextual()) {
            String s = value.asText().trim();
            return s.isEmpty() ? null : s;
        }
        if (value.isValueNode()) {
            return value.asText();
        }
        return value.toString();
    }

    private static HarnessAcceptanceResult result(String checkId,
                                                  HarnessAcceptanceStatus status,
                                                  String summary,
                                                  List<HarnessAcceptanceFinding> findings) {
        return HarnessAcceptanceResult.builder()
                .checkId(checkId == null ? DEFAULT_CHECK_ID : checkId)
                .status(status)
                .summary(summary)
                .findings(new ArrayList<HarnessAcceptanceFinding>(findings))
                .build();
    }
}



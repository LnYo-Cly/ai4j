package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.WitnessRequest;
import io.github.lnyocly.ai4j.harness.WitnessResult;
import io.github.lnyocly.ai4j.harness.WitnessRunner;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Thin independent {@link WitnessRunner} adapter for {@code do-anything} ({@code da}).
 *
 * <p>Execution sequence for one witness gate request:</p>
 * <ol>
 *   <li>{@code da --output json lint <target> [--against <baseline>] [selectors]} — Goodhart
 *       assertion-weakening guard; a non-zero lint exit stops before running cases;</li>
 *   <li>{@code da --output json run <target> --record <dir> [selectors] [--jobs N] [--bail]
 *       [--repeat N] [--summary-md FILE] [--report-link LINK]} — deterministic replay;</li>
 *   <li>optional {@code da --output json compare <baselineDir> <recordDir>} when a baseline
 *       evidence directory is supplied.</li>
 * </ol>
 *
 * <p>The runner never appends {@code --allow-ai}: witness runs are strictly 0-token, and
 * any configured secrets are scrubbed from returned output.</p>
 */
final class DoAnythingWitnessRunner implements WitnessRunner {

    static final String PARAM_TARGET = "target";
    static final String PARAM_AGAINST = "against";
    static final String PARAM_CONFIG = "config";
    static final String PARAM_PROJECT = "project";
    static final String PARAM_SUITE = "suite";
    static final String PARAM_LAYER = "layer";
    static final String PARAM_TAGS = "tags";
    static final String PARAM_SKIP_TAGS = "skipTags";
    static final String PARAM_JOBS = "jobs";
    static final String PARAM_BAIL = "bail";
    static final String PARAM_REPEAT = "repeat";
    static final String PARAM_SUMMARY_MD = "summaryMd";
    static final String PARAM_REPORT_LINK = "reportLink";
    static final String PARAM_RECORD_DIR = "recordDir";
    static final String PARAM_COMPARE_BASELINE = "compareBaseline";
    static final String PARAM_SKIP_LINT = "skipLint";
    static final String PARAM_TIMEOUT_SECONDS = "timeoutSeconds";

    private static final int DEFAULT_TIMEOUT_SECONDS = 600;
    private static final int LINT_TIMEOUT_SECONDS = 120;
    private static final int COMPARE_TIMEOUT_SECONDS = 120;

    private final Path workspacePath;
    private final DoAnythingRunner.CommandExecutor executor;
    private final String binaryOverride;

    DoAnythingWitnessRunner(Path workspacePath, String binaryOverride) {
        this(workspacePath, DoAnythingRunner.defaultProcessExecutor(), binaryOverride);
    }

    DoAnythingWitnessRunner(Path workspacePath,
                            DoAnythingRunner.CommandExecutor executor,
                            String binaryOverride) {
        this.workspacePath = workspacePath == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : workspacePath.toAbsolutePath().normalize();
        this.executor = executor == null ? DoAnythingRunner.defaultProcessExecutor() : executor;
        this.binaryOverride = binaryOverride;
    }

    @Override
    public WitnessResult run(WitnessRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("witness request is required");
        }
        long startedAt = System.currentTimeMillis();
        Map<String, Object> params = request.getParameters() == null
                ? Collections.<String, Object>emptyMap() : request.getParameters();
        String target = firstNonBlank(request.getCommand(), DoAnythingRunOptions.stringValue(params.get(PARAM_TARGET)));
        if (target == null) {
            return failure(startedAt, 2, "da witness target is required (request.command or parameters.target)", null);
        }

        DoAnythingRunOptions options = optionsFrom(params);
        String bin = DoAnythingRunner.resolveBinary(binaryOverride);
        Path recordDir = resolveRecordDir(params, request);
        Map<String, Object> artifacts = new LinkedHashMap<String, Object>();
        List<String> secrets = secretValues(params);
        StringBuilder output = new StringBuilder();

        if (!booleanValue(params.get(PARAM_SKIP_LINT), false)) {
            List<String> lintCmd = new ArrayList<String>();
            lintCmd.add(bin);
            lintCmd.add("--output");
            lintCmd.add("json");
            lintCmd.add("lint");
            options.appendLintArguments(lintCmd, target);
            DoAnythingRunner.CommandOutcome lintOutcome = executor.execute(
                    lintCmd, workspacePath, Collections.<String, String>emptyMap(), LINT_TIMEOUT_SECONDS);
            artifacts.put("lintExitCode", Integer.valueOf(lintOutcome.exitCode));
            appendOutput(output, "lint", lintOutcome);
            if (lintOutcome.timedOut || lintOutcome.exitCode != 0) {
                return result(startedAt, lintOutcome.timedOut ? -1 : lintOutcome.exitCode, false,
                        DoAnythingRunner.scrubSecrets(output.toString(), secrets),
                        "da lint failed (exit=" + lintOutcome.exitCode + "): "
                                + truncate(DoAnythingRunner.scrubSecrets(lintOutcome.output, secrets), 320),
                        recordDir, artifacts);
            }
        }

        List<String> runCmd = new ArrayList<String>();
        runCmd.add(bin);
        runCmd.add("--output");
        runCmd.add("json");
        runCmd.add("run");
        options.appendRunArguments(runCmd, target, null,
                recordDir == null ? null : DoAnythingRunner.relativizeIfInsideWorkspace(workspacePath, recordDir));
        DoAnythingRunner.CommandOutcome runOutcome = executor.execute(
                runCmd, workspacePath, Collections.<String, String>emptyMap(), timeoutSeconds(params));
        artifacts.put("runExitCode", Integer.valueOf(runOutcome.exitCode));
        if (recordDir != null) {
            artifacts.put("recordDir", DoAnythingRunner.relativizeIfInsideWorkspace(workspacePath, recordDir));
        }
        appendOutput(output, "run", runOutcome);

        DoAnythingRunner.RunStats stats = DoAnythingRunner.parseRunJson(runOutcome.output);
        boolean passed = !runOutcome.timedOut && runOutcome.exitCode == 0
                && (stats == null || stats.ok);
        int effectiveExitCode = runOutcome.timedOut ? -1 : runOutcome.exitCode;
        String summary = "da witness " + (passed ? "PASS" : "FAIL") + " `" + target + "` (exit="
                + effectiveExitCode + ")";
        if (stats != null && stats.hasCounts) {
            summary += " " + stats.passed + "/" + stats.totalCases + " cases";
        }

        String compareBaseline = DoAnythingRunOptions.stringValue(params.get(PARAM_COMPARE_BASELINE));
        if (passed && compareBaseline != null && recordDir != null) {
            List<String> compareCmd = new ArrayList<String>();
            compareCmd.add(bin);
            compareCmd.add("--output");
            compareCmd.add("json");
            compareCmd.add("compare");
            compareCmd.add(compareBaseline);
            compareCmd.add(DoAnythingRunner.relativizeIfInsideWorkspace(workspacePath, recordDir));
            DoAnythingRunner.CommandOutcome compareOutcome = executor.execute(
                    compareCmd, workspacePath, Collections.<String, String>emptyMap(), COMPARE_TIMEOUT_SECONDS);
            artifacts.put("compareExitCode", Integer.valueOf(compareOutcome.exitCode));
            appendOutput(output, "compare", compareOutcome);
            if (compareOutcome.timedOut || compareOutcome.exitCode != 0) {
                passed = false;
                effectiveExitCode = compareOutcome.timedOut ? -1 : compareOutcome.exitCode;
                summary = "da witness compare regressed `" + target + "` (exit=" + effectiveExitCode + ")";
            }
        }

        return result(startedAt, effectiveExitCode, passed,
                DoAnythingRunner.scrubSecrets(output.toString(), secrets), summary, recordDir, artifacts);
    }

    static DoAnythingRunOptions optionsFrom(Map<String, Object> params) {
        DoAnythingRunOptions options = new DoAnythingRunOptions();
        options.config = DoAnythingRunOptions.stringValue(params.get(PARAM_CONFIG));
        options.project = DoAnythingRunOptions.stringValue(params.get(PARAM_PROJECT));
        options.suite = DoAnythingRunOptions.stringValue(params.get(PARAM_SUITE));
        options.layer = DoAnythingRunOptions.stringValue(params.get(PARAM_LAYER));
        options.tags.addAll(stringList(params.get(PARAM_TAGS)));
        options.skipTags.addAll(stringList(params.get(PARAM_SKIP_TAGS)));
        options.jobs = positiveInteger(params.get(PARAM_JOBS));
        options.bail = booleanValue(params.get(PARAM_BAIL), false);
        options.repeat = positiveInteger(params.get(PARAM_REPEAT));
        options.summaryMd = DoAnythingRunOptions.stringValue(params.get(PARAM_SUMMARY_MD));
        options.reportLink = DoAnythingRunOptions.stringValue(params.get(PARAM_REPORT_LINK));
        options.against = DoAnythingRunOptions.stringValue(params.get(PARAM_AGAINST));
        return options;
    }

    private Path resolveRecordDir(Map<String, Object> params, WitnessRequest request) {
        String explicit = DoAnythingRunOptions.stringValue(params.get(PARAM_RECORD_DIR));
        if (explicit != null) {
            Path path = Paths.get(explicit);
            return (path.isAbsolute() ? path : workspacePath.resolve(path)).normalize();
        }
        String prefix = firstNonBlank(request.getGateName(), "witness");
        return DoAnythingRunner.allocateRunDirectory(workspacePath, prefix, "witness-runs");
    }

    private static int timeoutSeconds(Map<String, Object> params) {
        Integer parsed = positiveInteger(params.get(PARAM_TIMEOUT_SECONDS));
        return parsed == null ? DEFAULT_TIMEOUT_SECONDS : Math.max(10, Math.min(3600, parsed.intValue()));
    }

    private static void appendOutput(StringBuilder output, String label, DoAnythingRunner.CommandOutcome outcome) {
        if (outcome == null || outcome.output == null || outcome.output.isEmpty()) {
            return;
        }
        if (output.length() > 0) {
            output.append('\n');
        }
        output.append("[").append(label).append("] ").append(outcome.output);
    }

    private static WitnessResult failure(long startedAt, int exitCode, String summary, String location) {
        return result(startedAt, exitCode, false, "", summary, location == null ? null : Paths.get(location), null);
    }

    private static WitnessResult result(long startedAt,
                                        int exitCode,
                                        boolean passed,
                                        String output,
                                        String summary,
                                        Path location,
                                        Map<String, Object> artifacts) {
        return WitnessResult.builder()
                .exitCode(exitCode)
                .passed(passed)
                .output(output)
                .summary(summary)
                .durationMillis(Math.max(0L, System.currentTimeMillis() - startedAt))
                .location(location == null ? null : location.toString())
                .artifacts(artifacts == null ? new LinkedHashMap<String, Object>() : artifacts)
                .build();
    }

    private static List<String> secretValues(Map<String, Object> params) {
        List<String> secrets = new ArrayList<String>();
        Object raw = params.get("secretValues");
        if (raw instanceof Collection) {
            for (Object item : (Collection<?>) raw) {
                String value = DoAnythingRunOptions.stringValue(item);
                if (value != null && value.length() >= 3) {
                    secrets.add(value);
                }
            }
        }
        return secrets;
    }

    private static List<String> stringList(Object raw) {
        List<String> out = new ArrayList<String>();
        if (raw == null) {
            return out;
        }
        if (raw instanceof Collection) {
            for (Object item : (Collection<?>) raw) {
                String value = DoAnythingRunOptions.stringValue(item);
                if (value != null) {
                    out.add(value);
                }
            }
            return out;
        }
        String text = DoAnythingRunOptions.stringValue(raw);
        if (text != null) {
            for (String part : text.split(",")) {
                String value = DoAnythingRunOptions.stringValue(part);
                if (value != null) {
                    out.add(value);
                }
            }
        }
        return out;
    }

    private static Integer positiveInteger(Object value) {
        if (value == null) {
            return null;
        }
        int parsed;
        if (value instanceof Number) {
            parsed = ((Number) value).intValue();
        } else {
            String text = DoAnythingRunOptions.stringValue(value);
            if (text == null) {
                return null;
            }
            try {
                parsed = Integer.parseInt(text);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return parsed > 0 ? Integer.valueOf(parsed) : null;
    }

    private static boolean booleanValue(Object value, boolean defaultVal) {
        if (value == null) {
            return defaultVal;
        }
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        String text = DoAnythingRunOptions.stringValue(value);
        if (text == null) {
            return defaultVal;
        }
        if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
            return false;
        }
        return defaultVal;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            String trimmed = DoAnythingRunOptions.stringValue(value);
            if (trimmed != null) {
                return trimmed;
            }
        }
        return null;
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, maxChars) + "...";
    }
}


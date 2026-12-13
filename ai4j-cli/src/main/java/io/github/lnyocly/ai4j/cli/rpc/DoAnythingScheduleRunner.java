package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.schedule.NaturalLanguageSchedulePlanner;
import io.github.lnyocly.ai4j.ambient.schedule.SchedulePermissionGuard;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.ScheduleContext;
import io.github.lnyocly.ai4j.harness.ScheduleRecord;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsCredentialResolver;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsSecretSupport;

import java.util.function.Consumer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Unattended RPA schedule runner for {@code do-anything} ({@code da}) YAML cases.
 *
 * <p>Resolves declared {@code credential:v1:<id>} and {@code env:<VAR>} bindings strictly
 * into the child {@code da} subprocess environment, optionally captures run evidence and
 * generates an offline HTML report, and scrubs resolved secret values from all summaries,
 * ledger facts, and outbound IM notifications.</p>
 */
final class DoAnythingScheduleRunner {

    static final String ACTION_TYPE = "do-anything";
    static final String META_ACTION_TYPE = "actionType";
    static final String META_TARGET = "daTarget";
    static final String META_VARS_FILE = "daVarsFile";
    static final String META_CREDENTIAL_REFS = "daCredentialRefs";
    static final String META_GENERATE_REPORT = "daGenerateReport";
    static final String META_NOTIFY_MODE = "daNotifyMode";
    static final String META_TIMEOUT_SECONDS = "daTimeoutSeconds";

    static final String NOTIFY_ON_FAILURE = "on_failure";
    static final String NOTIFY_ALWAYS = "always";

    private static final int DEFAULT_TIMEOUT_SECONDS = 300;
    private static final int MIN_TIMEOUT_SECONDS = 10;
    private static final int MAX_TIMEOUT_SECONDS = 3600;
    private static final int MAX_CAPTURE_BYTES = 64 * 1024;
    private static final Pattern ENV_VAR_PATTERN = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final DateTimeFormatter RUN_TS_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT).withZone(ZoneId.systemDefault());

    interface CommandExecutor {
        CommandOutcome execute(List<String> command,
                               Path workDir,
                               Map<String, String> extraEnv,
                               int timeoutSeconds);
    }

    static final class CommandOutcome {
        final int exitCode;
        final String output;
        final boolean timedOut;

        CommandOutcome(int exitCode, String output, boolean timedOut) {
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
            this.timedOut = timedOut;
        }
    }

    static final class RunOutcome {
        private final boolean success;
        private final int exitCode;
        private final String summary;
        private final String factStatement;
        private final String alertMessage;
        private final String reportPath;
        private final String notifyMode;
        private final boolean writeCapable;
        private final boolean overrideConsumed;
        private final String consumedOverrideId;
        private final long tokensUsed;
        private final double costUsd;

        RunOutcome(boolean success, int exitCode, String summary, String factStatement,
                   String alertMessage, String reportPath, String notifyMode) {
            this(success, exitCode, summary, factStatement, alertMessage, reportPath, notifyMode, false, false, null, 0L, 0.0d);
        }

        RunOutcome(boolean success, int exitCode, String summary, String factStatement,
                   String alertMessage, String reportPath, String notifyMode,
                   boolean writeCapable, boolean overrideConsumed, String consumedOverrideId,
                   long tokensUsed, double costUsd) {
            this.success = success; this.exitCode = exitCode; this.summary = summary;
            this.factStatement = factStatement; this.alertMessage = alertMessage;
            this.reportPath = reportPath; this.notifyMode = notifyMode;
            this.writeCapable = writeCapable; this.overrideConsumed = overrideConsumed;
            this.consumedOverrideId = consumedOverrideId;
            this.tokensUsed = Math.max(0L, tokensUsed);
            this.costUsd = (Double.isNaN(costUsd) || Double.isInfinite(costUsd)) ? 0.0d : Math.max(0.0d, costUsd);
        }

        boolean isWriteCapable() { return writeCapable; }
        boolean isOverrideConsumed() { return overrideConsumed; }
        String getConsumedOverrideId() { return consumedOverrideId; }
        long getTokensUsed() { return tokensUsed; }
        double getCostUsd() { return costUsd; }
        boolean isSuccess() { return success; }
        int getExitCode() { return exitCode; }
        String getSummary() { return summary; }
        String getFactStatement() { return factStatement; }
        String getAlertMessage() { return alertMessage; }
        String getReportPath() { return reportPath; }
        boolean shouldNotifyChannel() { return !success || NOTIFY_ALWAYS.equals(notifyMode); }
    }

    private final Path workspacePath;
    private final DecisionsCredentialResolver credentialResolver;
    private final CommandExecutor executor;
    private final String binaryOverride;
    private volatile SchedulePermissionGuard permissionGuard;
    private volatile io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService dutyCircuitBreaker;

    void setPermissionGuard(SchedulePermissionGuard permissionGuard) { this.permissionGuard = permissionGuard; }
    SchedulePermissionGuard getPermissionGuard() { return permissionGuard; }
    void setDutyCircuitBreaker(io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService d) { this.dutyCircuitBreaker = d; }
    io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService getDutyCircuitBreaker() { return dutyCircuitBreaker; }

    /** Side-effect-free dry-run preview for a proposed NL schedule plan. */
    Map<String, Object> dryRun(NaturalLanguageSchedulePlanner.SchedulePlanProposal proposal) {
        if (proposal == null) throw new IllegalArgumentException("proposal must not be null");
        return ScheduleAutomationAndChannelSupport.buildDryRunPreview(
                proposal.getName(), proposal.getProjectId(), proposal.getTimeZone(), proposal.getCronExpression(),
                proposal.getCheckCommand(), proposal.getAllowedOperations(), proposal.isWriteCapable(),
                proposal.getAssignedHostId(), proposal.getMaxRunsPerDay(), proposal.getMaxDurationSeconds());
    }

    /** Side-effect-free dry-run preview for an existing schedule record (never spawns subprocesses or writes files). */
    Map<String, Object> dryRun(ScheduleRecord schedule, Map<String, Object> metadata) {
        Map<String, Object> meta = metadata == null ? Collections.<String, Object>emptyMap() : metadata;
        String name = schedule == null ? "schedule-preview" : firstNonBlank(schedule.getName(), schedule.getScheduleId(), "schedule-preview");
        String projectId = firstNonBlank(trimToNull(meta.get("projectId")), schedule == null ? null : schedule.getScopeKey(), "default-project");
        String tz = firstNonBlank(trimToNull(meta.get("timeZone")), NaturalLanguageSchedulePlanner.DEFAULT_TIME_ZONE);
        String cron = schedule == null ? firstNonBlank(trimToNull(meta.get("cronExpression")), "0 2 * * *") : firstNonBlank(schedule.getCronExpression(), "0 2 * * *");
        String cmd = firstNonBlank(trimToNull(meta.get(META_TARGET)), trimToNull(meta.get("checkCommand")), "inspect --readonly");
        String host = firstNonBlank(schedule == null ? null : schedule.getTargetNodeId(), trimToNull(meta.get("assignedHostId")), NaturalLanguageSchedulePlanner.UNASSIGNED_HOST);
        boolean writeCap = schedule != null && "REMEDIATE".equalsIgnoreCase(String.valueOf(schedule.getMode()));
        return ScheduleAutomationAndChannelSupport.buildDryRunPreview(name, projectId, tz, cron, cmd,
                SchedulePermissionGuard.DEFAULT_READ_ONLY_OPS, writeCap, host,
                NaturalLanguageSchedulePlanner.DEFAULT_MAX_RUNS_PER_DAY, clampTimeout(parseInteger(meta.get(META_TIMEOUT_SECONDS))));
    }

    DoAnythingScheduleRunner(Path workspacePath, DecisionsCredentialResolver credentialResolver) {
        this(workspacePath, credentialResolver, defaultProcessExecutor(), null);
    }

    DoAnythingScheduleRunner(Path workspacePath,
                             DecisionsCredentialResolver credentialResolver,
                             CommandExecutor executor,
                             String binaryOverride) {
        this.workspacePath = workspacePath == null
                ? java.nio.file.Paths.get(".").toAbsolutePath().normalize()
                : workspacePath.toAbsolutePath().normalize();
        this.credentialResolver = credentialResolver;
        this.executor = executor == null ? defaultProcessExecutor() : executor;
        this.binaryOverride = trimToNull(binaryOverride);
    }

    static boolean isDoAnythingSchedule(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return false;
        }
        String actionType = trimToNull(metadata.get(META_ACTION_TYPE));
        if (ACTION_TYPE.equalsIgnoreCase(actionType)) {
            return true;
        }
        return trimToNull(metadata.get(META_TARGET)) != null;
    }

    static void populateScheduleMetadata(ObjectNode params, Map<String, Object> metadata) {
        if (params == null || metadata == null) {
            return;
        }
        String checkCommand = optionalParamString(params, "checkCommand");
        if (checkCommand != null) {
            metadata.put("checkCommand", checkCommand);
        }
        String prompt = optionalParamString(params, "prompt");
        if (prompt != null) {
            metadata.put("prompt", prompt);
        }
        String actionType = optionalParamString(params, META_ACTION_TYPE);
        String daTarget = optionalParamString(params, META_TARGET);
        if (daTarget != null && actionType == null) {
            actionType = ACTION_TYPE;
        }
        if (actionType != null) {
            if (ACTION_TYPE.equalsIgnoreCase(actionType)) {
                actionType = ACTION_TYPE;
            }
            metadata.put(META_ACTION_TYPE, actionType);
        }
        if (!ACTION_TYPE.equals(actionType)) {
            return;
        }
        if (daTarget == null) {
            throw new IllegalArgumentException("daTarget is required when actionType is 'do-anything'");
        }
        metadata.put(META_TARGET, daTarget);
        String daVarsFile = optionalParamString(params, META_VARS_FILE);
        if (daVarsFile != null) {
            metadata.put(META_VARS_FILE, daVarsFile);
        }
        if (params.has(META_CREDENTIAL_REFS) && !params.get(META_CREDENTIAL_REFS).isNull()) {
            Map<String, String> validatedRefs = parseAndValidateCredentialRefs(params.get(META_CREDENTIAL_REFS));
            if (!validatedRefs.isEmpty()) {
                metadata.put(META_CREDENTIAL_REFS, validatedRefs);
            }
        }
        boolean generateReport = !params.has(META_GENERATE_REPORT)
                || params.get(META_GENERATE_REPORT).asBoolean(true);
        metadata.put(META_GENERATE_REPORT, Boolean.valueOf(generateReport));
        metadata.put(META_NOTIFY_MODE, normalizeNotifyMode(optionalParamString(params, META_NOTIFY_MODE)));
        if (params.has(META_TIMEOUT_SECONDS) && params.get(META_TIMEOUT_SECONDS).isNumber()) {
            metadata.put(
                    META_TIMEOUT_SECONDS,
                    Integer.valueOf(clampTimeout(Integer.valueOf(params.get(META_TIMEOUT_SECONDS).asInt())))
            );
        }
    }

    String runForSchedule(ScheduleContext context, ScheduleRecord sched, Map<String, Object> meta,
                          String fallbackScheduleId, String scopeKey, Consumer<String> channelNotifier,
                          Instant effectiveNow, boolean dutyManagedByCaller) {
        RunOutcome rpa = execute(sched, meta, effectiveNow, !dutyManagedByCaller);
        context.recordUsage(rpa.getTokensUsed(), rpa.getCostUsd());
        context.recordFact(HarnessFactSpec.builder()
                .scopeKey(scopeKey)
                .statement(rpa.getFactStatement())
                .source("schedule:" + (sched == null ? fallbackScheduleId : sched.getScheduleId()))
                .confidence(rpa.isSuccess() ? "high" : "verified")
                .build());
        if (!rpa.isSuccess()) {
            context.emitAlert(rpa.getAlertMessage());
        }
        if (rpa.shouldNotifyChannel() && channelNotifier != null) {
            channelNotifier.accept(rpa.getAlertMessage());
        }
        if (!rpa.isSuccess()) {
            throw new IllegalStateException(rpa.getSummary());
        }
        return rpa.getSummary();
    }

    static CommandOutcome runWorkspaceShellCommand(Path workspacePath, String command, int timeoutSeconds) {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> cmd = isWindows
                ? java.util.Arrays.asList("cmd.exe", "/c", command)
                : java.util.Arrays.asList("sh", "-c", command);
        return defaultProcessExecutor().execute(cmd, workspacePath, Collections.<String, String>emptyMap(), timeoutSeconds);
    }

    private static String optionalParamString(ObjectNode params, String key) {
        if (params == null || !params.has(key) || params.get(key).isNull()) {
            return null;
        }
        return trimToNull(params.get(key).asText());
    }

    static Map<String, String> parseAndValidateCredentialRefs(Object raw) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (raw == null) {
            return out;
        }
        if (raw instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) raw;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String envName = trimToNull(entry.getKey());
                String ref = trimToNull(entry.getValue());
                if (envName == null && ref == null) {
                    continue;
                }
                addValidatedBinding(out, envName, ref);
            }
            return out;
        }
        if (raw instanceof JsonNode) {
            JsonNode node = (JsonNode) raw;
            if (node.isObject()) {
                java.util.Iterator<Map.Entry<String, JsonNode>> it = node.fields();
                while (it.hasNext()) {
                    Map.Entry<String, JsonNode> entry = it.next();
                    String envName = trimToNull(entry.getKey());
                    String ref = entry.getValue() == null || entry.getValue().isNull()
                            ? null
                            : trimToNull(entry.getValue().asText());
                    if (envName == null && ref == null) {
                        continue;
                    }
                    addValidatedBinding(out, envName, ref);
                }
                return out;
            }
            if (node.isTextual()) {
                return parseBindingsString(node.asText());
            }
            throw new IllegalArgumentException("daCredentialRefs must be a JSON object or ENV=credential:v1:<id> lines");
        }
        if (raw instanceof String) {
            return parseBindingsString((String) raw);
        }
        throw new IllegalArgumentException("Unsupported daCredentialRefs value");
    }

    static String normalizeNotifyMode(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            return NOTIFY_ON_FAILURE;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (NOTIFY_ON_FAILURE.equals(lower) || NOTIFY_ALWAYS.equals(lower)) {
            return lower;
        }
        throw new IllegalArgumentException("daNotifyMode must be 'on_failure' or 'always'");
    }

    static int clampTimeout(Integer raw) {
        if (raw == null) {
            return DEFAULT_TIMEOUT_SECONDS;
        }
        return Math.max(MIN_TIMEOUT_SECONDS, Math.min(MAX_TIMEOUT_SECONDS, raw.intValue()));
    }

    RunOutcome execute(ScheduleRecord schedule, Map<String, Object> metadata) {
        return execute(schedule, metadata, Instant.now(), true);
    }

    RunOutcome execute(ScheduleRecord schedule, Map<String, Object> metadata, Instant now, boolean manageDutyLifecycle) {
        Instant effectiveNow = now == null ? Instant.now() : now;
        String scheduleName = schedule == null ? "do-anything" : firstNonBlank(schedule.getName(), schedule.getScheduleId(), "do-anything");
        String scheduleId = schedule == null ? "sched" : firstNonBlank(schedule.getScheduleId(), "sched");
        Map<String, Object> meta = metadata == null ? Collections.<String, Object>emptyMap() : metadata;
        SchedulePermissionGuard guard = this.permissionGuard != null
                ? this.permissionGuard
                : ScheduleAutomationAndChannelSupport.forWorkspace(this.workspacePath).getPermissionGuard();
        if (manageDutyLifecycle && this.dutyCircuitBreaker != null) {
            this.dutyCircuitBreaker.assertAllowedOrThrow(scheduleId, scheduleName, effectiveNow, guard);
        }

        String target = trimToNull(meta.get(META_TARGET));
        if (target == null) {
            String msg = "RPA schedule `" + scheduleName + "` is missing required metadata field `daTarget`.";
            return finishOutcome(manageDutyLifecycle, scheduleId, scheduleName, effectiveNow,
                    new RunOutcome(false, -1, "RPA config error: missing daTarget", msg, "[RPA Failed] " + msg, null, NOTIFY_ON_FAILURE));
        }
        String varsFile = trimToNull(meta.get(META_VARS_FILE));
        boolean generateReport = parseBoolean(meta.get(META_GENERATE_REPORT), true);
        String notifyMode;
        try {
            notifyMode = normalizeNotifyMode(trimToNull(meta.get(META_NOTIFY_MODE)));
        } catch (IllegalArgumentException ex) {
            notifyMode = NOTIFY_ON_FAILURE;
        }
        int timeoutSeconds = clampTimeout(parseInteger(meta.get(META_TIMEOUT_SECONDS)));

        // Resolve vault credential references strictly into child process environment
        Map<String, String> extraEnv = new LinkedHashMap<String, String>();
        List<String> resolvedSecrets = new ArrayList<String>();
        try {
            Map<String, String> refs = parseAndValidateCredentialRefs(meta.get(META_CREDENTIAL_REFS));
            for (Map.Entry<String, String> binding : refs.entrySet()) {
                String envKey = binding.getKey();
                String ref = binding.getValue();
                String secret = credentialResolver == null ? null : trimToNull(credentialResolver.resolve(ref));
                if (secret == null) {
                    String err = "RPA schedule `" + scheduleName + "` could not resolve credential ref `"
                            + ref + "` for env `" + envKey + "`.";
                    return finishOutcome(manageDutyLifecycle, scheduleId, scheduleName, effectiveNow,
                            new RunOutcome(false, -1, "RPA credential missing: " + envKey, err, "[RPA Failed] " + err, null, notifyMode));
                }
                extraEnv.put(envKey, secret);
                resolvedSecrets.add(secret);
            }
        } catch (RuntimeException ex) {
            String err = "RPA schedule `" + scheduleName + "` invalid credential binding: " + ex.getMessage();
            return finishOutcome(manageDutyLifecycle, scheduleId, scheduleName, effectiveNow,
                    new RunOutcome(false, -1, "RPA invalid credential binding", err, "[RPA Failed] " + err, null, notifyMode));
        }

        String bin = resolveBinary();
        Path recordDir = null;
        if (generateReport) {
            recordDir = allocateRunDirectory(scheduleId);
        }

        List<String> runCmd = new ArrayList<String>();
        runCmd.add(bin);
        runCmd.add("--output");
        runCmd.add("json");
        runCmd.add("run");
        runCmd.add(target);
        if (varsFile != null) {
            runCmd.add("--vars-file");
            runCmd.add(varsFile);
        }
        if (recordDir != null) {
            runCmd.add("--record");
            runCmd.add(relativizeIfInsideWorkspace(recordDir));
        }

        String runId = firstNonBlank(trimToNull(meta.get("runId")), "run-" + UUID.randomUUID().toString().substring(0, 8));
        SchedulePermissionGuard.EffectiveRunPermission runPerm = guard == null
                ? null : guard.consumeForRun(scheduleId, runId);
        if (runPerm != null) {
            extraEnv.put("AI4J_EXECUTION_MODE", runPerm.isOverrideConsumed() ? "ONE_SHOT_OVERRIDE" : "READ_ONLY");
            extraEnv.put("AI4J_WRITE_CAPABLE", String.valueOf(runPerm.isWriteCapable()));
            if (runPerm.getConsumedOverrideId() != null) {
                extraEnv.put("AI4J_OVERRIDE_ID", runPerm.getConsumedOverrideId());
            }
        }

        CommandOutcome runResult = executor.execute(runCmd, workspacePath, extraEnv, timeoutSeconds);
        String scrubbedRunOutput = scrubSecrets(runResult.output, resolvedSecrets);

        String reportRelPath = null;
        String reportNote = "";
        if (generateReport && recordDir != null) {
            Path reportHtml = recordDir.resolve("report.html");
            String recordArg = relativizeIfInsideWorkspace(recordDir);
            String reportArg = relativizeIfInsideWorkspace(reportHtml);
            List<String> reportCmd = new ArrayList<String>();
            reportCmd.add(bin);
            reportCmd.add("--output");
            reportCmd.add("json");
            reportCmd.add("report");
            reportCmd.add(recordArg);
            reportCmd.add("-o");
            reportCmd.add(reportArg);
            CommandOutcome reportResult = executor.execute(reportCmd, workspacePath, Collections.<String, String>emptyMap(), Math.min(timeoutSeconds, 60));
            if (reportResult.exitCode == 0 && !reportResult.timedOut) {
                reportRelPath = reportArg;
                reportNote = " · report=" + reportRelPath;
            } else {
                String scrubbedReportErr = truncate(scrubSecrets(reportResult.output, resolvedSecrets), 180);
                reportNote = " · report_error=" + (scrubbedReportErr.isEmpty() ? ("exit=" + reportResult.exitCode) : scrubbedReportErr);
            }
        }

        ParsedRunStats stats = parseRunJson(scrubbedRunOutput);
        boolean passed = !runResult.timedOut && runResult.exitCode == 0 && (stats == null || stats.ok);
        String statusWord = passed ? "PASS" : (runResult.timedOut ? "TIMEOUT" : "FAIL");

        StringBuilder summary = new StringBuilder();
        summary.append("RPA ").append(statusWord).append(" `").append(target).append("`");
        if (stats != null && stats.hasCounts) {
            summary.append(" (").append(stats.passed).append("/").append(stats.totalCases).append(" cases");
            if (stats.steps > 0) {
                summary.append(", ").append(stats.steps).append(" steps");
            }
            if (stats.durationMs > 0) {
                summary.append(", ").append(stats.durationMs).append("ms");
            }
            summary.append(")");
        } else {
            summary.append(" (exit=").append(runResult.exitCode).append(")");
        }
        summary.append(reportNote);

        String summaryStr = scrubSecrets(summary.toString(), resolvedSecrets);
        StringBuilder fact = new StringBuilder();
        fact.append("Schedule `").append(scheduleName).append("` ").append(summaryStr);
        if (!passed && !scrubbedRunOutput.isEmpty()) {
            fact.append(":\n").append(truncate(scrubbedRunOutput, 1000));
        }

        String alertPrefix = passed ? "[RPA OK] " : "[RPA Alert] ";
        StringBuilder alert = new StringBuilder();
        alert.append(alertPrefix).append(scheduleName).append(" · ").append(summaryStr);
        if (!passed && !scrubbedRunOutput.isEmpty()) {
            alert.append("\n").append(truncate(scrubbedRunOutput, 320));
        }

        return finishOutcome(manageDutyLifecycle, scheduleId, scheduleName, effectiveNow, new RunOutcome(
                passed, runResult.exitCode, summaryStr,
                scrubSecrets(fact.toString(), resolvedSecrets), scrubSecrets(alert.toString(), resolvedSecrets),
                reportRelPath, notifyMode, runPerm != null && runPerm.isWriteCapable(),
                runPerm != null && runPerm.isOverrideConsumed(), runPerm == null ? null : runPerm.getConsumedOverrideId(),
                stats == null ? 0L : stats.tokensUsed, stats == null ? 0.0d : stats.costUsd));
    }

    private RunOutcome finishOutcome(boolean manageDutyLifecycle, String scheduleId, String scheduleName, Instant now, RunOutcome outcome) {
        if (manageDutyLifecycle && this.dutyCircuitBreaker != null && outcome != null) {
            if (outcome.isSuccess()) { this.dutyCircuitBreaker.recordRunSuccess(scheduleId, scheduleName, outcome.getTokensUsed(), outcome.getCostUsd(), now); }
            else { this.dutyCircuitBreaker.recordRunFailure(scheduleId, scheduleName, outcome.getSummary(), outcome.getTokensUsed(), outcome.getCostUsd(), now); }
        }
        return outcome;
    }

    private String resolveBinary() {
        if (binaryOverride != null) {
            return binaryOverride;
        }
        String envBin = trimToNull(System.getenv("DA_BIN"));
        return envBin != null ? envBin : "da";
    }

    private Path allocateRunDirectory(String scheduleId) {
        String safeId = scheduleId.replaceAll("[^A-Za-z0-9._-]", "_");
        if (safeId.length() > 36) {
            safeId = safeId.substring(0, 36);
        }
        String stamp = RUN_TS_FMT.format(Instant.now());
        String suffix = UUID.randomUUID().toString().substring(0, 4);
        Path base = workspacePath.resolve(".da").resolve("scheduled-runs");
        try {
            Files.createDirectories(base);
        } catch (IOException ignored) {
        }
        return base.resolve(safeId + "-" + stamp + "-" + suffix);
    }

    private String relativizeIfInsideWorkspace(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        if (normalized.startsWith(workspacePath)) {
            return workspacePath.relativize(normalized).toString().replace('\\', '/');
        }
        return normalized.toString();
    }

    private static Map<String, String> parseBindingsString(String text) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (text == null || text.trim().isEmpty()) {
            return out;
        }
        String[] lines = text.split("[\\r\\n,]+");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int eq = trimmed.indexOf('=');
            if (eq <= 0 || eq >= trimmed.length() - 1) {
                throw new IllegalArgumentException("Invalid credential binding '" + trimmed + "'; expected ENV_NAME=credential:v1:<id>");
            }
            addValidatedBinding(out, trimmed.substring(0, eq).trim(), trimmed.substring(eq + 1).trim());
        }
        return out;
    }

    private static void addValidatedBinding(Map<String, String> out, String envName, String rawRef) {
        if (envName == null || !ENV_VAR_PATTERN.matcher(envName).matches()) {
            throw new IllegalArgumentException("Invalid env var name in daCredentialRefs: " + envName);
        }
        String validRef = DecisionsSecretSupport.validateCredentialRef(rawRef);
        if (validRef == null) {
            throw new IllegalArgumentException("Credential ref is required for env var: " + envName);
        }
        out.put(envName, validRef);
    }

    static String scrubSecrets(String text, List<String> secrets) {
        if (text == null || text.isEmpty() || secrets == null || secrets.isEmpty()) {
            return text == null ? "" : text;
        }
        String scrubbed = text;
        for (String secret : secrets) {
            if (secret != null && secret.length() >= 3) {
                scrubbed = scrubbed.replace(secret, "[REDACTED]");
            }
        }
        return scrubbed;
    }

    private static ParsedRunStats parseRunJson(String rawOutput) {
        if (rawOutput == null || rawOutput.trim().isEmpty()) {
            return null;
        }
        int start = rawOutput.indexOf('{');
        int end = rawOutput.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            JsonNode root = CliJson.parseObject(rawOutput.substring(start, end + 1));
            if (root == null || !root.isObject()) {
                return null;
            }
            JsonNode summary = root.has("summary") && root.get("summary").isObject() ? root.get("summary") : root;
            int passed = intField(summary, "cases_passed", intField(summary, "passed", 0));
            int failed = intField(summary, "cases_failed", intField(summary, "failed", 0));
            int errored = intField(summary, "cases_errored", intField(summary, "errored", 0));
            int totalCases = intField(summary, "cases",
                    intField(summary, "total_cases", passed + failed + errored));
            int steps = intField(summary, "steps", intField(summary, "total_steps", 0));
            long durationMs = longField(summary, "duration_ms", longField(summary, "durationMs", 0L));
            boolean hasCounts = summary.has("cases_passed") || summary.has("cases_failed")
                    || summary.has("cases_errored") || summary.has("passed")
                    || summary.has("failed") || summary.has("cases") || summary.has("total_cases");
            boolean ok = root.has("ok")
                    ? root.get("ok").asBoolean(failed == 0 && errored == 0)
                    : (failed == 0 && errored == 0);
            JsonNode usage = root.has("usage") && root.get("usage").isObject() ? root.get("usage")
                    : (summary.has("usage") && summary.get("usage").isObject() ? summary.get("usage") : null);
            long tokensUsed = firstPositiveLong(
                    longField(usage, "total_tokens", 0L), longField(usage, "totalTokens", 0L),
                    longField(usage, "tokens_used", 0L), longField(usage, "tokensUsed", 0L),
                    longField(summary, "total_tokens", 0L), longField(summary, "totalTokens", 0L),
                    longField(summary, "tokens_used", 0L), longField(summary, "tokensUsed", 0L),
                    longField(root, "total_tokens", 0L), longField(root, "tokensUsed", 0L));
            double costUsd = firstPositiveDouble(
                    doubleField(usage, "cost_usd", 0.0d), doubleField(usage, "costUsd", 0.0d),
                    doubleField(usage, "estimated_cost_usd", 0.0d), doubleField(usage, "estimatedCostUsd", 0.0d),
                    doubleField(summary, "cost_usd", 0.0d), doubleField(summary, "costUsd", 0.0d),
                    doubleField(summary, "estimated_cost_usd", 0.0d), doubleField(summary, "estimatedCostUsd", 0.0d),
                    doubleField(root, "cost_usd", 0.0d), doubleField(root, "costUsd", 0.0d));
            return new ParsedRunStats(ok, hasCounts, totalCases, passed, steps, durationMs, tokensUsed, costUsd);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static int intField(JsonNode node, String field, int fallback) {
        return node != null && node.has(field) && node.get(field).isNumber() ? node.get(field).asInt(fallback) : fallback;
    }

    private static long longField(JsonNode node, String field, long fallback) {
        return node != null && node.has(field) && node.get(field).isNumber() ? node.get(field).asLong(fallback) : fallback;
    }

    private static double doubleField(JsonNode node, String field, double fallback) {
        return node != null && node.has(field) && node.get(field).isNumber() ? node.get(field).asDouble(fallback) : fallback;
    }

    private static long firstPositiveLong(long... values) {
        for (long v : values) { if (v > 0L) return v; }
        return 0L;
    }

    private static double firstPositiveDouble(double... values) {
        for (double v : values) { if (v > 0.0d && !Double.isNaN(v) && !Double.isInfinite(v)) return v; }
        return 0.0d;
    }

    private static final class ParsedRunStats {
        final boolean ok; final boolean hasCounts; final int totalCases; final int passed;
        final int steps; final long durationMs; final long tokensUsed; final double costUsd;

        ParsedRunStats(boolean ok, boolean hasCounts, int totalCases, int passed,
                       int steps, long durationMs, long tokensUsed, double costUsd) {
            this.ok = ok; this.hasCounts = hasCounts; this.totalCases = totalCases; this.passed = passed;
            this.steps = steps; this.durationMs = durationMs; this.tokensUsed = tokensUsed; this.costUsd = costUsd;
        }
    }

    private static CommandExecutor defaultProcessExecutor() {
        return new CommandExecutor() {
            @Override
            public CommandOutcome execute(List<String> command,
                                          Path workDir,
                                          Map<String, String> extraEnv,
                                          int timeoutSeconds) {
                try {
                    ProcessBuilder pb = new ProcessBuilder(command);
                    pb.directory(workDir.toFile());
                    pb.redirectErrorStream(true);
                    if (extraEnv != null && !extraEnv.isEmpty()) {
                        pb.environment().putAll(extraEnv);
                    }
                    final Process proc = pb.start();
                    final ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    Thread reader = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try (InputStream in = proc.getInputStream()) {
                                byte[] buf = new byte[4096];
                                int n;
                                while ((n = in.read(buf)) >= 0) {
                                    if (baos.size() < MAX_CAPTURE_BYTES) {
                                        int allowed = Math.min(n, MAX_CAPTURE_BYTES - baos.size());
                                        baos.write(buf, 0, allowed);
                                    }
                                }
                            } catch (IOException ignored) {
                            }
                        }
                    }, "ai4j-da-schedule-reader");
                    reader.setDaemon(true);
                    reader.start();

                    boolean finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);
                    if (!finished) {
                        proc.destroyForcibly();
                        reader.join(1000L);
                        return new CommandOutcome(-1, "Command timed out after " + timeoutSeconds + "s", true);
                    }
                    reader.join(2000L);
                    return new CommandOutcome(
                            proc.exitValue(),
                            new String(baos.toByteArray(), StandardCharsets.UTF_8).trim(),
                            false
                    );
                } catch (Exception ex) {
                    String msg = ex.getMessage() == null ? ex.toString() : ex.getMessage();
                    return new CommandOutcome(-1, msg, false);
                }
            }
        };
    }

    private static boolean parseBoolean(Object value, boolean defaultVal) {
        if (value == null) {
            return defaultVal;
        }
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        String text = trimToNull(value);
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

    private static Integer parseInteger(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return Integer.valueOf(((Number) value).intValue());
        }
        String text = trimToNull(value);
        if (text == null) {
            return null;
        }
        try {
            return Integer.valueOf(Integer.parseInt(text));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String trimToNull(Object value) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return "";
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, maxChars) + "...";
    }
}

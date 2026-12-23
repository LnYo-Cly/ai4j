package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.schedule.NaturalLanguageSchedulePlanner;
import io.github.lnyocly.ai4j.ambient.schedule.SchedulePermissionGuard;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceResult;
import io.github.lnyocly.ai4j.harness.HarnessAcceptanceStatus;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.ScheduleContext;
import io.github.lnyocly.ai4j.harness.ScheduleRecord;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsCredentialResolver;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsSecretSupport;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Unattended RPA schedule runner for {@code do-anything} ({@code da}) YAML cases.
 *
 * <p>Resolves declared {@code credential:v1:<id>} and {@code env:<VAR>} bindings strictly
 * into the child {@code da} subprocess environment, forwards optional {@code da 0.3.14+}
 * selectors and concurrency flags from schedule metadata (never {@code --allow-ai}),
 * optionally captures run evidence and generates an offline HTML report, and scrubs
 * resolved secret values from all summaries, ledger facts, and outbound IM notifications.</p>
 *
 * <p>When the metadata declares {@code daChangedPaths}, the selection is no longer taken
 * from the metadata: {@link DoAnythingImpactRouting} resolves a
 * {@code VerificationImpactPlan} from the declarative verification map, the real
 * {@code da list} binary resolves the planned selection, exactly the selected cases
 * are executed, and the executed coverage plus a structured acceptance verdict are
 * recorded with the run. A {@code PARTIAL} plan never reports coverage it did not
 * execute: an impacted module without a selected case stops the run before any case
 * starts, and an impacted module without executed passing evidence fails the run.</p>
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
    private static final Pattern ENV_VAR_PATTERN = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");

    interface CommandExecutor extends DoAnythingRunner.CommandExecutor {
        @Override
        CommandOutcome execute(List<String> command, Path workDir, Map<String, String> extraEnv, int timeoutSeconds);
    }

    static class CommandOutcome extends DoAnythingRunner.CommandOutcome {
        CommandOutcome(int exitCode, String output, boolean timedOut) {
            super(exitCode, output, timedOut);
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
        private final DoAnythingImpactRouting.Coverage coverage;
        private final HarnessAcceptanceResult acceptance;

        RunOutcome(boolean success, int exitCode, String summary, String factStatement,
                   String alertMessage, String reportPath, String notifyMode) {
            this(success, exitCode, summary, factStatement, alertMessage, reportPath, notifyMode, false, false, null, 0L, 0.0d);
        }

        RunOutcome(boolean success, int exitCode, String summary, String factStatement,
                   String alertMessage, String reportPath, String notifyMode,
                   boolean writeCapable, boolean overrideConsumed, String consumedOverrideId,
                   long tokensUsed, double costUsd) {
            this(success, exitCode, summary, factStatement, alertMessage, reportPath, notifyMode,
                    writeCapable, overrideConsumed, consumedOverrideId, tokensUsed, costUsd, null, null);
        }

        RunOutcome(boolean success, int exitCode, String summary, String factStatement,
                   String alertMessage, String reportPath, String notifyMode,
                   boolean writeCapable, boolean overrideConsumed, String consumedOverrideId,
                   long tokensUsed, double costUsd,
                   DoAnythingImpactRouting.Coverage coverage,
                   HarnessAcceptanceResult acceptance) {
            this.success = success; this.exitCode = exitCode; this.summary = summary;
            this.factStatement = factStatement; this.alertMessage = alertMessage;
            this.reportPath = reportPath; this.notifyMode = notifyMode;
            this.writeCapable = writeCapable; this.overrideConsumed = overrideConsumed;
            this.consumedOverrideId = consumedOverrideId;
            this.tokensUsed = Math.max(0L, tokensUsed);
            this.costUsd = (Double.isNaN(costUsd) || Double.isInfinite(costUsd)) ? 0.0d : Math.max(0.0d, costUsd);
            this.coverage = coverage;
            this.acceptance = acceptance;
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
        /** Impact coverage actually executed; null for schedules that do not declare changed paths. */
        DoAnythingImpactRouting.Coverage getCoverage() { return coverage; }
        /** Structured acceptance verdict; null for schedules that do not declare changed paths. */
        HarnessAcceptanceResult getAcceptance() { return acceptance; }
        boolean shouldNotifyChannel() { return !success || NOTIFY_ALWAYS.equals(notifyMode); }
    }

    private final Path workspacePath;
    private final DecisionsCredentialResolver credentialResolver;
    private final DoAnythingRunner.CommandExecutor executor;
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
        this(workspacePath, credentialResolver, DoAnythingRunner.defaultProcessExecutor(), null);
    }

    DoAnythingScheduleRunner(Path workspacePath,
                             DecisionsCredentialResolver credentialResolver,
                             DoAnythingRunner.CommandExecutor executor,
                             String binaryOverride) {
        this.workspacePath = workspacePath == null
                ? java.nio.file.Paths.get(".").toAbsolutePath().normalize()
                : workspacePath.toAbsolutePath().normalize();
        this.credentialResolver = credentialResolver;
        this.executor = executor == null ? DoAnythingRunner.defaultProcessExecutor() : executor;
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
        DoAnythingRunOptions.populateMetadata(params, metadata);
        if (params.has(DoAnythingImpactRouting.META_CHANGED_PATHS)
                && !params.get(DoAnythingImpactRouting.META_CHANGED_PATHS).isNull()) {
            metadata.put(DoAnythingImpactRouting.META_CHANGED_PATHS,
                    changedPathsParam(params.get(DoAnythingImpactRouting.META_CHANGED_PATHS)));
        }
        String verificationMap = optionalParamString(params, DoAnythingImpactRouting.META_VERIFICATION_MAP);
        if (verificationMap != null) {
            metadata.put(DoAnythingImpactRouting.META_VERIFICATION_MAP, verificationMap);
        }
        if (DoAnythingImpactRouting.isRequested(metadata)
                && DoAnythingRunOptions.fromMetadata(metadata).hasExplicitSelection()) {
            throw new IllegalArgumentException(
                    "daChangedPaths cannot be combined with explicit da selectors (daConfig/daProject/daSuite/daLayer/daTags/daSkipTags)");
        }
    }

    private static Object changedPathsParam(JsonNode node) {
        if (node != null && node.isArray()) {
            List<String> values = new ArrayList<String>();
            for (JsonNode item : node) {
                String value = trimToNull(item == null || item.isNull() ? null : item.asText());
                if (value != null) {
                    values.add(value);
                }
            }
            return values;
        }
        return node == null ? null : trimToNull(node.asText());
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
        DoAnythingRunner.CommandOutcome outcome =
                DoAnythingRunner.runWorkspaceShellCommand(workspacePath, command, timeoutSeconds);
        return new CommandOutcome(outcome.exitCode, outcome.output, outcome.timedOut);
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
        DoAnythingRunOptions baseOptions = DoAnythingRunOptions.fromMetadata(meta);
        DoAnythingImpactRouting routing = DoAnythingImpactRouting.isRequested(meta)
                ? DoAnythingImpactRouting.resolve(workspacePath, meta, baseOptions)
                : null;
        if (routing != null && routing.getRejection() != null) {
            String err = "RPA schedule `" + scheduleName + "` refused impact-routed da run: " + routing.getRejection();
            return finishOutcome(manageDutyLifecycle, scheduleId, scheduleName, effectiveNow,
                    new RunOutcome(false, -1, "RPA impact routing rejected", err, "[RPA Failed] " + err, null, notifyMode));
        }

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

        String bin = DoAnythingRunner.resolveBinary(binaryOverride);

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

        DoAnythingScheduleExecution execution = new DoAnythingScheduleExecution(workspacePath, executor);
        List<String> runTargets = Collections.singletonList(target);
        DoAnythingImpactRouting.Coverage coverage = null;
        DoAnythingScheduleExecution.Selection selection = null;
        if (routing != null) {
            selection = execution.resolveSelection(bin, routing, target, resolvedSecrets);
            if (selection.getFailure() != null) {
                String err = "RPA schedule `" + scheduleName + "` " + selection.getFailure();
                return finishOutcome(manageDutyLifecycle, scheduleId, scheduleName, effectiveNow,
                        new RunOutcome(false, selection.getFailureExitCode(), "RPA impact selection failed",
                                err, "[RPA Failed] " + err, null, notifyMode));
            }
            coverage = routing.getCoverage()
                    .withSelection(selection.getCaseFiles(), selection.getSelectorsWithoutCase());
            if (!routing.isFullCoverage()) {
                // The selection is already resolved; running the selected files keeps it exact.
                runTargets = selection.getCaseFiles();
                if (!selection.getModulesWithoutCase().isEmpty()) {
                    // No selected case can verify these impacted modules, so a PARTIAL verdict
                    // is impossible: refuse before any case executes instead of reporting
                    // coverage the run could never produce.
                    coverage = coverage.withMeasuredModules(Collections.<String>emptyList());
                    String err = "RPA schedule `" + scheduleName
                            + "` refused impact-routed da run: no da case covers "
                            + routing.getCoverage().getChangedPaths() + " for impacted module(s) "
                            + selection.getModulesWithoutCase() + " (planned selectors "
                            + routing.getCoverage().getSelectors() + "); PARTIAL coverage requires every impacted module to be verified"
                            + " · " + coverage.describe();
                    return finishOutcome(manageDutyLifecycle, scheduleId, scheduleName, effectiveNow,
                            new RunOutcome(false, -1, "RPA impact selection incomplete", err, "[RPA Failed] " + err,
                                    null, notifyMode, runPerm != null && runPerm.isWriteCapable(),
                                    runPerm != null && runPerm.isOverrideConsumed(),
                                    runPerm == null ? null : runPerm.getConsumedOverrideId(),
                                    0L, 0.0d, coverage, null));
                }
            }
        }

        DoAnythingScheduleExecution.RunResult result = execution.run(bin, baseOptions, runTargets, varsFile,
                generateReport, scheduleId, extraEnv, resolvedSecrets, timeoutSeconds);
        boolean passed = result.passed;
        boolean timedOut = result.timedOut;
        int exitCode = result.exitCode;
        String reportRelPath = result.reportRelPath;
        StringBuilder reportNotes = new StringBuilder(result.reportNote);
        String scrubbedRunOutput = result.output;

        DoAnythingRunner.RunStats stats = result.stats;

        String routingNote = "";
        HarnessAcceptanceResult acceptance = null;
        if (routing != null) {
            if (passed && stats != null && stats.hasCounts) {
                int accounted = stats.passed + stats.failed + stats.errored;
                if (stats.totalCases <= 0) {
                    passed = false;
                    routingNote = " · empty_selection";
                } else if (accounted < stats.totalCases) {
                    // A routed run may never claim coverage for cases that did not execute.
                    passed = false;
                    routingNote = " · unaccounted_cases=" + (stats.totalCases - accounted);
                }
            }
            if (!routing.isFullCoverage() && selection != null) {
                // Coverage is measured, never copied from the plan: a module only counts as
                // covered when one of its selected cases actually executed and passed.
                DoAnythingScheduleExecution.ExecutedCases executed =
                        DoAnythingScheduleExecution.ExecutedCases.read(scrubbedRunOutput, result.recordDir);
                coverage = coverage.withMeasuredModules(verifiedModules(selection, executed));
                if (!coverage.getUnverifiedModules().isEmpty()) {
                    passed = false;
                    routingNote = routingNote + " · unverified_modules=" + coverage.getUnverifiedModules()
                            + (executed.hasEvidence() ? "" : " · no_executed_case_evidence");
                }
            }
            acceptance = execution.evaluateAcceptance(result);
            if (passed && acceptance.getStatus() != HarnessAcceptanceStatus.PASS) {
                passed = false;
            }
            routingNote = routingNote + " · acceptance=" + acceptance.getStatus().name();
        }

        String statusWord = passed ? "PASS" : (timedOut ? "TIMEOUT" : "FAIL");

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
            summary.append(" (exit=").append(exitCode).append(")");
        }
        summary.append(reportNotes);
        summary.append(routingNote);
        if (coverage != null) {
            summary.append(" · ").append(coverage.describe());
        }

        String summaryStr = DoAnythingRunner.scrubSecrets(summary.toString(), resolvedSecrets);
        StringBuilder fact = new StringBuilder();
        fact.append("Schedule `").append(scheduleName).append("` ").append(summaryStr);
        if (!passed && !scrubbedRunOutput.isEmpty()) {
            fact.append(":\n").append(truncate(scrubbedRunOutput, 1000));
        }
        if (acceptance != null) {
            fact.append("\n").append(DoAnythingScheduleExecution.describeFindings(acceptance));
        }

        String alertPrefix = passed ? "[RPA OK] " : "[RPA Alert] ";
        StringBuilder alert = new StringBuilder();
        alert.append(alertPrefix).append(scheduleName).append(" · ").append(summaryStr);
        if (!passed && !scrubbedRunOutput.isEmpty()) {
            alert.append("\n").append(truncate(scrubbedRunOutput, 320));
        }

        return finishOutcome(manageDutyLifecycle, scheduleId, scheduleName, effectiveNow, new RunOutcome(
                passed, exitCode, summaryStr,
                DoAnythingRunner.scrubSecrets(fact.toString(), resolvedSecrets),
                DoAnythingRunner.scrubSecrets(alert.toString(), resolvedSecrets),
                reportRelPath, notifyMode, runPerm != null && runPerm.isWriteCapable(),
                runPerm != null && runPerm.isOverrideConsumed(), runPerm == null ? null : runPerm.getConsumedOverrideId(),
                stats == null ? 0L : stats.tokensUsed, stats == null ? 0.0d : stats.costUsd,
                coverage, acceptance));
    }

    private RunOutcome finishOutcome(boolean manageDutyLifecycle, String scheduleId, String scheduleName, Instant now, RunOutcome outcome) {
        if (manageDutyLifecycle && this.dutyCircuitBreaker != null && outcome != null) {
            if (outcome.isSuccess()) { this.dutyCircuitBreaker.recordRunSuccess(scheduleId, scheduleName, outcome.getTokensUsed(), outcome.getCostUsd(), now); }
            else { this.dutyCircuitBreaker.recordRunFailure(scheduleId, scheduleName, outcome.getSummary(), outcome.getTokensUsed(), outcome.getCostUsd(), now); }
        }
        return outcome;
    }

    /** Impacted modules with at least one selected case that actually executed and passed. */
    private static List<String> verifiedModules(DoAnythingScheduleExecution.Selection selection,
                                               DoAnythingScheduleExecution.ExecutedCases executed) {
        List<String> verified = new ArrayList<String>();
        for (Map.Entry<String, List<String>> entry : selection.getCasesByModule().entrySet()) {
            for (String caseFile : entry.getValue()) {
                if (executed.hasPassed(caseFile)) {
                    verified.add(entry.getKey());
                    break;
                }
            }
        }
        return verified;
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
        return DoAnythingRunner.scrubSecrets(text, secrets);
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
        return DoAnythingRunner.trimToNull(value);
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



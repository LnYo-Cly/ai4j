package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Shared implementation of {@link HarnessCommandGateway#witnessRerunFrozenGates}
 * overloads: resolves effective witness gates and derives the explicit coverage
 * scope, covered modules, and opaque parameters for each witness rerun.
 *
 * <p>Coverage follows the fail-closed rules of {@link WitnessGatePolicy}: when
 * the contract requires full coverage or the task's affected modules hit a
 * global coverage trigger, the effective scope is forced to
 * {@link CoverageScope#FULL} regardless of the requested scope.</p>
 */
final class WitnessFrozenGateRerunSupport {

    private WitnessFrozenGateRerunSupport() {
    }

    static List<GateRunRecord> rerun(HarnessCommandGateway gateway,
                                     String taskId,
                                     String executionId,
                                     String submissionId,
                                     CoverageScope requestedScope,
                                     List<String> requestedCoveredModules,
                                     Map<String, Object> parameters,
                                     VerificationImpactPlan impactPlan,
                                     WitnessRunner runner,
                                     HarnessActor actor) {
        TaskRecord task = gateway.getTask(taskId);
        if (task == null) {
            throw new HarnessValidationException("task not found: " + taskId);
        }
        SubmissionRecord submission = submissionId == null ? null : gateway.getSubmission(submissionId);
        HarnessContract contract = gateway.getContract();
        Set<String> gates = FrozenTaskContract.effectiveRequiredWitnessGates(contract, task, submission);
        CoverageScope effectiveScope = resolveCoverageScope(contract, task, submission, requestedScope, impactPlan);
        List<String> coveredModules = resolveCoveredModules(requestedCoveredModules, impactPlan);
        Map<String, Object> effectiveParameters = resolveParameters(parameters, impactPlan, effectiveScope);
        List<GateRunRecord> runs = new ArrayList<GateRunRecord>(gates.size());
        for (String gateName : gates) {
            runs.add(gateway.witnessRerun(WitnessRunSpec.builder()
                    .gateName(gateName)
                    .taskId(task.getTaskId())
                    .executionId(executionId)
                    .submissionId(submissionId)
                    .coverageScope(effectiveScope)
                    .coveredModules(new ArrayList<String>(coveredModules))
                    .parameters(new LinkedHashMap<String, Object>(effectiveParameters))
                    .build(), runner, actor));
        }
        return runs;
    }

    static CoverageScope resolveCoverageScope(HarnessContract contract,
                                              TaskRecord task,
                                              SubmissionRecord submission,
                                              CoverageScope requestedScope,
                                              VerificationImpactPlan impactPlan) {
        boolean fullRequired = contract != null && contract.requireFullCoverage(task, submission);
        Set<String> triggered = triggeredModules(contract, task, submission);
        if (fullRequired || !triggered.isEmpty()) {
            return CoverageScope.FULL;
        }
        if (requestedScope != null) {
            return requestedScope;
        }
        return impactPlan == null ? null : impactPlan.getCoverageScope();
    }

    private static Set<String> triggeredModules(HarnessContract contract,
                                                TaskRecord task,
                                                SubmissionRecord submission) {
        Set<String> triggered = new LinkedHashSet<String>();
        if (contract == null) {
            return triggered;
        }
        Set<String> affected = contract.affectedModules(task, submission);
        Set<String> globalTriggers = contract.globalCoverageTriggers(task, submission);
        if (affected == null || globalTriggers == null) {
            return triggered;
        }
        for (String module : affected) {
            String trimmed = module == null ? null : module.trim();
            if (trimmed != null && globalTriggers.contains(trimmed)) {
                triggered.add(trimmed);
            }
        }
        return triggered;
    }

    private static List<String> resolveCoveredModules(List<String> requestedCoveredModules,
                                                      VerificationImpactPlan impactPlan) {
        List<String> merged = new ArrayList<String>();
        if (impactPlan != null) {
            merged.addAll(impactPlan.allCoveredModules());
        }
        if (requestedCoveredModules != null) {
            merged.addAll(requestedCoveredModules);
        }
        return WitnessGatePolicy.normalizeModules(merged);
    }

    private static Map<String, Object> resolveParameters(Map<String, Object> parameters,
                                                         VerificationImpactPlan impactPlan,
                                                         CoverageScope effectiveScope) {
        Map<String, Object> effective = new LinkedHashMap<String, Object>();
        if (impactPlan != null) {
            effective.putAll(impactPlan.toWitnessParameters());
        }
        if (effectiveScope != null) {
            effective.put("coverageScope", effectiveScope.name());
        }
        if (parameters != null) {
            effective.putAll(parameters);
        }
        return effective;
    }
}

package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessRule;
import io.github.lnyocly.ai4j.harness.HarnessRuleSpec;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.RuleKind;
import io.github.lnyocly.ai4j.harness.decisions.ProposalGateEvaluation;
import io.github.lnyocly.ai4j.harness.decisions.ProposalGateMode;
import io.github.lnyocly.ai4j.harness.decisions.ProposalGateOutcome;
import io.github.lnyocly.ai4j.harness.decisions.ProposalGatePolicy;
import io.github.lnyocly.ai4j.harness.decisions.ProposalGateRequest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Modular Dream proposal promotion and {@link io.github.lnyocly.ai4j.harness.decisions.ProposalGateEvaluator}
 * integration helper keeping {@link HarnessDreamEngine} strictly within its code-health budget.
 */
final class HarnessDreamProposalSupport {

    static final String GATE_ACTOR_ID = "decisions-gate";

    private HarnessDreamProposalSupport() {
    }

    static GateBatchStats evaluateNewProposals(List<Map<String, Object>> snapshots,
                                               Map<String, Map<String, Object>> liveById,
                                               Object lock,
                                               HarnessControlPlaneService controlPlane,
                                               Path workspacePath,
                                               Path memoryDir) {
        GateBatchStats stats = new GateBatchStats();
        if (snapshots == null || snapshots.isEmpty() || controlPlane == null) {
            return stats;
        }
        HarnessDecisionsRuntimeService runtime = controlPlane.getDecisionsRuntime();
        if (runtime == null) {
            return stats;
        }
        ProposalGatePolicy policy = runtime.currentProposalGatePolicy();
        if (policy == null || policy.getMode() == ProposalGateMode.OFF) {
            return stats;
        }

        HarnessActor gateActor = HarnessActor.system(GATE_ACTOR_ID);
        for (Map<String, Object> snapshot : snapshots) {
            if (snapshot == null) {
                continue;
            }
            String proposalId = HarnessSupport.trimToNull(stringOrNull(snapshot.get("proposalId")));
            if (proposalId == null) {
                continue;
            }
            ProposalGateRequest req = buildGateRequest(snapshot, false);
            ProposalGateEvaluation eval = runtime.evaluateProposalGate(req, gateActor);
            Map<String, Object> gateMeta = toAuditMap(eval);

            Map<String, Object> liveTarget;
            synchronized (lock) {
                liveTarget = liveById.get(proposalId);
                if (liveTarget == null || !"PROPOSED".equals(liveTarget.get("status"))) {
                    continue;
                }
                liveTarget.put("gateEvaluation", gateMeta);
                if (eval.isBlocked()) {
                    liveTarget.put("gateBlocked", Boolean.TRUE);
                    liveTarget.put("gateBlockReason", eval.getRationale());
                    stats.blockedCount++;
                    continue;
                }
                liveTarget.put("gateBlocked", Boolean.FALSE);
                liveTarget.remove("gateBlockReason");
            }

            if (eval.isAutoPromote() && policy.getMode() == ProposalGateMode.AUTO_PROMOTE) {
                try {
                    Map<String, Object> promotionFields = executePromotion(
                            snapshot, controlPlane, workspacePath, memoryDir, gateActor);
                    synchronized (lock) {
                        if ("PROPOSED".equals(liveTarget.get("status"))) {
                            liveTarget.putAll(promotionFields);
                            liveTarget.put("status", "PROMOTED");
                            liveTarget.put("autoPromoted", Boolean.TRUE);
                            liveTarget.put("promotedBy", "system:" + GATE_ACTOR_ID);
                            liveTarget.put("resolvedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
                            stats.autoPromotedCount++;
                        }
                    }
                } catch (RuntimeException ex) {
                    synchronized (lock) {
                        Map<String, Object> degraded = new LinkedHashMap<String, Object>(gateMeta);
                        degraded.put("outcome", ProposalGateOutcome.DEGRADED_MANUAL.name());
                        degraded.put("rationale", "Auto-promote execution failed (" + ex.getMessage()
                                + "); degraded safely to manual approval");
                        liveTarget.put("gateEvaluation", degraded);
                        liveTarget.put("autoPromoted", Boolean.FALSE);
                    }
                    stats.degradedManualCount++;
                }
            } else if (eval.getOutcome() == ProposalGateOutcome.DEGRADED_MANUAL) {
                stats.degradedManualCount++;
            }
        }
        return stats;
    }

    static Map<String, Object> adoptProposal(String proposalId,
                                             HarnessActor actor,
                                             boolean bypassGate,
                                             List<Map<String, Object>> proposals,
                                             Object lock,
                                             HarnessControlPlaneService controlPlane,
                                             Path workspacePath,
                                             Path memoryDir,
                                             Runnable persistLockedCallback,
                                             Runnable projectMemoryCallback) {
        String id = HarnessSupport.trimToNull(proposalId);
        if (id == null) {
            throw new IllegalArgumentException("proposalId is required");
        }
        HarnessActor effectiveActor = actor == null ? HarnessActor.human("owner") : actor;
        if (effectiveActor.isAgent()) {
            throw new IllegalArgumentException("Adopting a Dream proposal requires a non-Agent owner.");
        }
        Map<String, Object> target = null;
        Map<String, Object> snapshot = null;
        synchronized (lock) {
            for (Map<String, Object> p : proposals) {
                if (id.equals(p.get("proposalId"))) {
                    target = p;
                    snapshot = new LinkedHashMap<String, Object>(p);
                    break;
                }
            }
        }
        if (target == null) {
            throw new IllegalArgumentException("Dream proposal not found: " + id);
        }
        if ("PROMOTED".equals(snapshot.get("status"))) {
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("blocked", Boolean.FALSE);
            res.put("alreadyPromoted", Boolean.TRUE);
            res.put("proposal", snapshot);
            res.put("gateEvaluation", snapshot.get("gateEvaluation"));
            return res;
        }
        ProposalGateEvaluation gateEval = evaluateForManualAdopt(snapshot, bypassGate, controlPlane, effectiveActor);
        Map<String, Object> gateMeta = toAuditMap(gateEval);
        if (gateEval.isBlocked()) {
            Map<String, Object> copy;
            synchronized (lock) {
                target.put("gateEvaluation", gateMeta);
                target.put("gateBlocked", Boolean.TRUE);
                target.put("gateBlockReason", gateEval.getRationale());
                if (persistLockedCallback != null) {
                    persistLockedCallback.run();
                }
                copy = new LinkedHashMap<String, Object>(target);
            }
            controlPlane.notifyExternalStateChanged();
            Map<String, Object> blockedRes = new LinkedHashMap<String, Object>();
            blockedRes.put("ok", Boolean.FALSE);
            blockedRes.put("blocked", Boolean.TRUE);
            blockedRes.put("reason", gateEval.getRationale());
            blockedRes.put("gateEvaluation", gateMeta);
            blockedRes.put("proposal", copy);
            return blockedRes;
        }

        Map<String, Object> promotedFields = executePromotion(
                snapshot, controlPlane, workspacePath, memoryDir, effectiveActor);
        Map<String, Object> copy;
        synchronized (lock) {
            target.putAll(promotedFields);
            target.put("status", "PROMOTED");
            target.put("gateBlocked", Boolean.FALSE);
            target.remove("gateBlockReason");
            target.put("gateEvaluation", gateMeta);
            target.put("resolvedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
            if (persistLockedCallback != null) {
                persistLockedCallback.run();
            }
            copy = new LinkedHashMap<String, Object>(target);
        }
        if (projectMemoryCallback != null) {
            projectMemoryCallback.run();
        }
        controlPlane.notifyExternalStateChanged();
        Map<String, Object> okRes = new LinkedHashMap<String, Object>();
        okRes.put("ok", Boolean.TRUE);
        okRes.put("blocked", Boolean.FALSE);
        okRes.put("gateEvaluation", gateMeta);
        okRes.put("proposal", copy);
        return okRes;
    }

    static ProposalGateEvaluation evaluateForManualAdopt(Map<String, Object> snapshot,
                                                         boolean bypassGate,
                                                         HarnessControlPlaneService controlPlane,
                                                         HarnessActor actor) {
        if (controlPlane == null || controlPlane.getDecisionsRuntime() == null) {
            return ProposalGateEvaluation.builder()
                    .outcome(ProposalGateOutcome.ALLOW_MANUAL)
                    .mode(ProposalGateMode.OFF)
                    .rationale("Decisions runtime unavailable; using manual approval")
                    .latencyMs(0L)
                    .build();
        }
        ProposalGateRequest req = buildGateRequest(snapshot, bypassGate);
        return controlPlane.getDecisionsRuntime().evaluateProposalGate(req, actor);
    }

    static Map<String, Object> executePromotion(Map<String, Object> target,
                                                HarnessControlPlaneService controlPlane,
                                                Path workspacePath,
                                                Path memoryDir,
                                                HarnessActor actor) {
        String id = stringOrNull(target.get("proposalId"));
        String tier = String.valueOf(target.get("tier"));
        Map<String, Object> fields = new LinkedHashMap<String, Object>();
        if ("L1_HARNESS_RULE".equals(tier)) {
            HarnessCommandGateway gw = controlPlane.getGateway();
            DecisionRecord dec = gw.proposeDecision(HarnessDecisionSpec.builder()
                    .scopeKey(controlPlane.getScopeKey())
                    .question("Adopt Dream L1 Rule: " + target.get("title"))
                    .chosenOption("Promote learned rule")
                    .rationale(String.valueOf(target.get("rationale")))
                    .build(), actor);
            gw.resolveDecision(dec.getDecisionId(), DecisionStatus.ACCEPTED,
                    "Adopted from Dream proposal " + id, actor);
            RuleKind rk = RuleKind.valueOf(String.valueOf(target.get("ruleKind")));
            HarnessRule rule = gw.promoteLesson(dec.getDecisionId(), HarnessRuleSpec.builder()
                    .kind(rk)
                    .payload(String.valueOf(target.get("rulePayload")))
                    .preset(target.get("preset") == null ? null : String.valueOf(target.get("preset")))
                    .build(), actor);
            fields.put("promotedRuleId", rule.getRuleId());
            fields.put("decisionId", dec.getDecisionId());
        } else {
            String skillName = HarnessSupport.trimToNull(stringOrNull(target.get("skillName")));
            if (skillName == null) {
                skillName = id == null ? "skill-patch" : id;
            }
            String safeName = skillName.replaceAll("[^a-zA-Z0-9._-]+", "-");
            Path patchFile = memoryDir.resolve("skill-patch-" + safeName + ".md");
            try {
                Files.createDirectories(memoryDir);
                Files.write(patchFile,
                        String.valueOf(target.get("markdownContent")).getBytes(StandardCharsets.UTF_8));
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to write skill patch file: " + ex.getMessage(), ex);
            }
            fields.put("patchPath", workspacePath.relativize(patchFile).toString().replace('\\', '/'));
        }
        return fields;
    }

    static ProposalGateRequest buildGateRequest(Map<String, Object> proposal, boolean bypass) {
        Map<String, Object> ctx = new LinkedHashMap<String, Object>();
        putIfPresent(ctx, "tier", proposal.get("tier"));
        putIfPresent(ctx, "digest", proposal.get("digest"));
        putIfPresent(ctx, "ruleKind", proposal.get("ruleKind"));
        putIfPresent(ctx, "rulePayload", proposal.get("rulePayload"));
        putIfPresent(ctx, "preset", proposal.get("preset"));
        putIfPresent(ctx, "skillName", proposal.get("skillName"));
        if (proposal.get("markdownContent") != null) {
            String md = String.valueOf(proposal.get("markdownContent"));
            ctx.put("markdownPreview", md.length() <= 400 ? md : md.substring(0, 400) + "...");
        }
        return ProposalGateRequest.builder()
                .proposalId(stringOrNull(proposal.get("proposalId")))
                .kind(stringOrNull(proposal.get("tier")))
                .title(stringOrNull(proposal.get("title")))
                .summary(stringOrNull(proposal.get("rationale")))
                .context(ctx)
                .bypass(bypass)
                .build();
    }

    static Map<String, Object> toAuditMap(ProposalGateEvaluation eval) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        if (eval == null) {
            return map;
        }
        map.put("outcome", eval.getOutcome() == null ? null : eval.getOutcome().name());
        map.put("mode", eval.getMode() == null ? null : eval.getMode().getCode());
        map.put("confidence", eval.getConfidence());
        map.put("riskProbability", eval.getRiskProbability());
        map.put("providerId", eval.getProviderId());
        map.put("model", eval.getModel());
        map.put("latencyMs", Long.valueOf(eval.getLatencyMs()));
        map.put("rationale", eval.getRationale());
        map.put("evaluatedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
        return map;
    }

    private static void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private static String stringOrNull(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    static final class GateBatchStats {
        int autoPromotedCount;
        int blockedCount;
        int degradedManualCount;
    }
}

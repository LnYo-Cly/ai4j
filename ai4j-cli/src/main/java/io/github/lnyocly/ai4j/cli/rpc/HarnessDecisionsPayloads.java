package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.decisions.AdvisoryDecisionPointDeclaration;
import io.github.lnyocly.ai4j.harness.decisions.AdvisoryDecisionPointEngine;
import io.github.lnyocly.ai4j.harness.decisions.DecisionPointBinding;
import io.github.lnyocly.ai4j.harness.decisions.DecisionPointTriggerHook;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsProviderRecord;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsProviderRegistryService;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsSettingsRecord;
import io.github.lnyocly.ai4j.harness.decisions.ProposalGateMode;
import io.github.lnyocly.ai4j.harness.decisions.ProposalGatePolicy;
import io.github.lnyocly.ai4j.systemone.DecisionsVendor;
import io.github.lnyocly.ai4j.systemone.entity.ChoiceQuestion;
import io.github.lnyocly.ai4j.systemone.entity.NoulCriteria;
import io.github.lnyocly.ai4j.systemone.entity.NoulQuestion;
import io.github.lnyocly.ai4j.systemone.entity.ScoreQuestion;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneQuestion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Redacted payload projection, strict request parsing, and built-in Advisory Decision
 * Point catalog helpers for {@link HarnessDecisionsRuntimeService}.
 */
final class HarnessDecisionsPayloads {

    static final int MAX_RECENT_POINT_EVALUATIONS = 20;

    private HarnessDecisionsPayloads() {
    }

    static void registerBuiltinAdvisoryPoints(AdvisoryDecisionPointEngine engine) {
        Map<String, Object> riskOptions = new LinkedHashMap<String, Object>();
        riskOptions.put("low", "Changes are well-scoped, verified, and low regression risk");
        riskOptions.put("medium", "Moderate complexity or edge cases warrant targeted human verification");
        riskOptions.put("high", "Significant risk, missing verification, or cross-module regression potential");

        Map<String, SystemOneQuestion> submissionQuestions = new LinkedHashMap<String, SystemOneQuestion>();
        submissionQuestions.put("risk_level", ChoiceQuestion.of(
                "Assess overall submission risk level for independent review triage.", riskOptions));
        submissionQuestions.put("review_needed", NoulQuestion.of(
                "Does this submission warrant deep manual inspection before acceptance?",
                new NoulCriteria("High complexity, residual risk, or incomplete verification",
                        "Routine, well-tested change with clear evidence")));

        engine.registerDeclaration(AdvisoryDecisionPointDeclaration.builder()
                .pointId(HarnessDecisionsRuntimeService.POINT_POST_SUBMISSION_RISK)
                .triggerHook(DecisionPointTriggerHook.POST_SUBMISSION)
                .description("Post-submission read-only risk triage and review focus advisory.")
                .questions(submissionQuestions)
                .build());

        Map<String, Object> followupOptions = new LinkedHashMap<String, Object>();
        followupOptions.put("none", "No immediate follow-up action needed");
        followupOptions.put("document_lesson", "Capture architectural or operational lesson for future tasks");
        followupOptions.put("add_regression", "Add follow-up regression coverage for sensitive paths");

        Map<String, SystemOneQuestion> completionQuestions = new LinkedHashMap<String, SystemOneQuestion>();
        completionQuestions.put("followup_action", ChoiceQuestion.of(
                "Recommend the highest-leverage post-completion follow-up action.", followupOptions));
        completionQuestions.put("stability_risk", NoulQuestion.of(
                "Is there notable residual stability risk after task settlement?",
                new NoulCriteria("High-impact subsystem change or residual gaps",
                        "Low-risk isolated settlement")));

        engine.registerDeclaration(AdvisoryDecisionPointDeclaration.builder()
                .pointId(HarnessDecisionsRuntimeService.POINT_POST_COMPLETION_RETRO)
                .triggerHook(DecisionPointTriggerHook.POST_COMPLETION)
                .description("Post-completion read-only retrospective and regression follow-up advisory.")
                .questions(completionQuestions)
                .build());
    }

    static List<DecisionPointBinding> parseEnabledPoints(JsonNode node, AdvisoryDecisionPointEngine advisoryEngine) {
        if (node == null || node.isNull()) {
            return new ArrayList<DecisionPointBinding>();
        }
        if (!node.isArray()) {
            throw new HarnessValidationException("enabledPoints must be an array");
        }
        List<DecisionPointBinding> bindings = new ArrayList<DecisionPointBinding>();
        for (JsonNode item : node) {
            if (item == null || item.isNull()) {
                continue;
            }
            if (item.isTextual()) {
                String pointId = HarnessSupport.trimToNull(item.asText(null));
                if (pointId == null) {
                    continue;
                }
                AdvisoryDecisionPointDeclaration decl = advisoryEngine.getDeclaration(pointId);
                String digest = decl == null ? "" : decl.computeDeclarationDigest();
                bindings.add(DecisionPointBinding.builder()
                        .pointId(pointId)
                        .bindingDigestPrefix(digest)
                        .build());
                continue;
            }
            if (!item.isObject()) {
                throw new HarnessValidationException("enabledPoints entries must be objects or pointId strings");
            }
            String pointId = HarnessSupport.trimToNull(CliJson.getString(item, "pointId"));
            if (pointId == null) {
                throw new HarnessValidationException("enabledPoints[].pointId is required");
            }
            String digestPrefix;
            if (item.has("bindingDigestPrefix")) {
                digestPrefix = HarnessSupport.trimToNull(CliJson.getString(item, "bindingDigestPrefix"));
            } else {
                AdvisoryDecisionPointDeclaration decl = advisoryEngine.getDeclaration(pointId);
                digestPrefix = decl == null ? null : decl.computeDeclarationDigest();
            }
            String providerId = item.has("providerId")
                    ? HarnessSupport.trimToNull(CliJson.getString(item, "providerId")) : null;
            bindings.add(DecisionPointBinding.builder()
                    .pointId(pointId)
                    .bindingDigestPrefix(digestPrefix)
                    .providerId(providerId)
                    .build());
        }
        return bindings;
    }

    static ProposalGatePolicy parseGatePolicyPatch(ObjectNode params, ProposalGatePolicy current) {
        ProposalGatePolicy base = current == null ? ProposalGatePolicy.builder().build() : current.normalized();
        ProposalGateMode mode = base.getMode();
        String providerId = base.getProviderId();
        double minConfidence = base.getMinConfidence();

        JsonNode nested = params.get("proposalGatePolicy");
        if (nested != null && !nested.isNull()) {
            if (!nested.isObject()) {
                throw new HarnessValidationException("proposalGatePolicy must be an object");
            }
            if (nested.has("mode") && !nested.get("mode").isNull()) {
                mode = parseGateModeStrict(nested.get("mode").asText(null));
            }
            if (nested.has("providerId")) {
                providerId = HarnessSupport.trimToNull(CliJson.getString(nested, "providerId"));
            }
            if (nested.has("minConfidence") && !nested.get("minConfidence").isNull()) {
                minConfidence = parseMinConfidenceStrict(nested.get("minConfidence"));
            }
        }

        if (params.has("gateMode") && !params.get("gateMode").isNull()) {
            mode = parseGateModeStrict(params.get("gateMode").asText(null));
        }
        if (params.has("gateProviderId")) {
            providerId = HarnessSupport.trimToNull(CliJson.getString(params, "gateProviderId"));
        }
        if (params.has("gateMinConfidence") && !params.get("gateMinConfidence").isNull()) {
            minConfidence = parseMinConfidenceStrict(params.get("gateMinConfidence"));
        }

        return ProposalGatePolicy.builder()
                .mode(mode)
                .providerId(providerId)
                .minConfidence(minConfidence)
                .build()
                .normalized();
    }

    static ProposalGateMode parseGateModeStrict(String raw) {
        try {
            return ProposalGateMode.fromCode(raw);
        } catch (IllegalArgumentException ex) {
            throw new HarnessValidationException(ex.getMessage());
        }
    }

    static double parseMinConfidenceStrict(JsonNode node) {
        if (node == null || !node.isNumber()) {
            throw new HarnessValidationException("gateMinConfidence must be a number in [0.0, 1.0]");
        }
        double value = node.asDouble();
        if (Double.isNaN(value) || Double.isInfinite(value) || value < 0.0 || value > 1.0) {
            throw new HarnessValidationException("gateMinConfidence must be within [0.0, 1.0]");
        }
        return value;
    }

    static List<Map<String, Object>> buildProviderList(List<DecisionsProviderRecord> records,
                                                       DecisionsSettingsRecord settings) {
        List<DecisionsProviderRecord> sorted = new ArrayList<DecisionsProviderRecord>(records);
        Collections.sort(sorted, new Comparator<DecisionsProviderRecord>() {
            @Override
            public int compare(DecisionsProviderRecord a, DecisionsProviderRecord b) {
                int cmp = Long.compare(a.getCreatedAtEpochMs(), b.getCreatedAtEpochMs());
                if (cmp != 0) {
                    return cmp;
                }
                return nullSafe(a.getProviderId()).compareTo(nullSafe(b.getProviderId()));
            }
        });
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(sorted.size());
        for (DecisionsProviderRecord record : sorted) {
            list.add(safeProviderMap(record, settings));
        }
        return list;
    }

    static Map<String, Object> safeProviderMap(DecisionsProviderRecord record, DecisionsSettingsRecord settings) {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("providerId", record.getProviderId());
        row.put("name", record.getName());
        row.put("vendor", record.getVendor() == null ? null : record.getVendor().getCode());
        row.put("model", record.getModel());
        row.put("baseUrl", record.getBaseUrl());
        row.put("requestTimeoutMs", record.getRequestTimeoutMs());
        row.put("maxRetries", record.getMaxRetries());
        row.put("credentialRef", record.getCredentialRef());
        row.put("hasSecret", Boolean.valueOf(record.isHasSecret()));
        row.put("apiKeyMasked", record.getApiKeyMasked());
        row.put("enabled", Boolean.valueOf(record.isEnabled()));
        row.put("isDefault", Boolean.valueOf(settings != null
                && record.getProviderId() != null
                && record.getProviderId().equals(settings.getDefaultProviderId())));
        row.put("createdAtEpochMs", Long.valueOf(record.getCreatedAtEpochMs()));
        row.put("updatedAtEpochMs", Long.valueOf(record.getUpdatedAtEpochMs()));
        row.put("lastProbeAtEpochMs", record.getLastProbeAtEpochMs());
        row.put("lastProbeOk", record.getLastProbeOk());
        row.put("lastProbeMessage", record.getLastProbeMessage());
        row.put("headers", record.getHeaders() == null
                ? Collections.<String, String>emptyMap()
                : new LinkedHashMap<String, String>(record.getHeaders()));
        return row;
    }

    static Map<String, Object> safeSettingsMap(DecisionsSettingsRecord settings) {
        DecisionsSettingsRecord effective = settings == null ? DecisionsSettingsRecord.defaults() : settings;
        ProposalGatePolicy gate = effective.getProposalGatePolicy() == null
                ? ProposalGatePolicy.builder().build()
                : effective.getProposalGatePolicy().normalized();

        List<Map<String, Object>> points = new ArrayList<Map<String, Object>>();
        if (effective.getEnabledPoints() != null) {
            for (DecisionPointBinding binding : effective.getEnabledPoints()) {
                if (binding == null) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("pointId", binding.getPointId());
                item.put("bindingDigestPrefix", binding.getBindingDigestPrefix());
                item.put("providerId", binding.getProviderId());
                points.add(item);
            }
        }

        Map<String, Object> gateMap = new LinkedHashMap<String, Object>();
        gateMap.put("mode", gate.getMode().getCode());
        gateMap.put("providerId", gate.getProviderId());
        gateMap.put("minConfidence", Double.valueOf(gate.getMinConfidence()));

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("defaultProviderId", effective.getDefaultProviderId());
        out.put("enabledPoints", points);
        out.put("gateMode", gate.getMode().getCode());
        out.put("gateProviderId", gate.getProviderId());
        out.put("gateMinConfidence", Double.valueOf(gate.getMinConfidence()));
        out.put("proposalGatePolicy", gateMap);
        out.put("updatedAtEpochMs", Long.valueOf(effective.getUpdatedAtEpochMs()));
        return out;
    }

    static List<Map<String, Object>> buildPointCatalog(DecisionsSettingsRecord settings,
                                                       AdvisoryDecisionPointEngine advisoryEngine,
                                                       DecisionsProviderRegistryService registryService) {
        Map<String, DecisionPointBinding> bindingsByPoint = new LinkedHashMap<String, DecisionPointBinding>();
        if (settings != null && settings.getEnabledPoints() != null) {
            for (DecisionPointBinding binding : settings.getEnabledPoints()) {
                if (binding != null && HarnessSupport.trimToNull(binding.getPointId()) != null) {
                    bindingsByPoint.put(binding.getPointId().trim(), binding);
                }
            }
        }
        List<AdvisoryDecisionPointDeclaration> declarations = advisoryEngine.listDeclarations();
        Collections.sort(declarations, new Comparator<AdvisoryDecisionPointDeclaration>() {
            @Override
            public int compare(AdvisoryDecisionPointDeclaration a, AdvisoryDecisionPointDeclaration b) {
                return nullSafe(a.getPointId()).compareTo(nullSafe(b.getPointId()));
            }
        });

        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Set<String> seen = new LinkedHashSet<String>();
        for (AdvisoryDecisionPointDeclaration decl : declarations) {
            String pointId = decl.getPointId();
            seen.add(pointId);
            String digest = decl.computeDeclarationDigest();
            DecisionPointBinding binding = bindingsByPoint.get(pointId);
            boolean enabled = binding != null;
            String prefix = binding == null ? null : HarnessSupport.trimToNull(binding.getBindingDigestPrefix());
            boolean digestMatches = enabled && decl.matchesBindingDigestPrefix(prefix);
            DecisionsProviderRecord activeProvider = registryService.resolveActiveProvider(
                    binding == null ? null : binding.getProviderId());

            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("pointId", pointId);
            row.put("registered", Boolean.TRUE);
            row.put("triggerHook", decl.getTriggerHook() == null ? null : decl.getTriggerHook().name());
            row.put("description", decl.getDescription());
            row.put("declarationDigest", digest);
            row.put("enabled", Boolean.valueOf(enabled));
            row.put("bindingDigestPrefix", prefix);
            row.put("digestMatches", Boolean.valueOf(digestMatches));
            row.put("bindingProviderId", binding == null ? null : binding.getProviderId());
            row.put("effectiveProviderId", activeProvider == null ? null : activeProvider.getProviderId());
            row.put("questions", describeQuestions(decl.getQuestions()));
            out.add(row);
        }
        for (Map.Entry<String, DecisionPointBinding> entry : bindingsByPoint.entrySet()) {
            if (seen.contains(entry.getKey())) {
                continue;
            }
            DecisionPointBinding orphan = entry.getValue();
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("pointId", orphan.getPointId());
            row.put("registered", Boolean.FALSE);
            row.put("triggerHook", null);
            row.put("description", "Unregistered decision point binding");
            row.put("declarationDigest", null);
            row.put("enabled", Boolean.TRUE);
            row.put("bindingDigestPrefix", orphan.getBindingDigestPrefix());
            row.put("digestMatches", Boolean.FALSE);
            row.put("bindingProviderId", orphan.getProviderId());
            row.put("effectiveProviderId", null);
            row.put("questions", Collections.emptyList());
            out.add(row);
        }
        return out;
    }

    static List<Map<String, Object>> projectRecentDecisionPointEvaluations(List<HarnessEventRecord> rawEvents) {
        if (rawEvents == null || rawEvents.isEmpty()) {
            return Collections.emptyList();
        }
        List<HarnessEventRecord> matched = new ArrayList<HarnessEventRecord>();
        for (HarnessEventRecord event : rawEvents) {
            if (event != null && AdvisoryDecisionPointEngine.EVENT_DECISION_POINT_EVALUATED.equals(event.getType())) {
                matched.add(event);
            }
        }
        Collections.sort(matched, new Comparator<HarnessEventRecord>() {
            @Override
            public int compare(HarnessEventRecord a, HarnessEventRecord b) {
                int cmp = Long.compare(b.getTimestampEpochMs(), a.getTimestampEpochMs());
                if (cmp != 0) {
                    return cmp;
                }
                return Long.compare(b.getSequence(), a.getSequence());
            }
        });
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < matched.size() && out.size() < MAX_RECENT_POINT_EVALUATIONS; i++) {
            HarnessEventRecord ev = matched.get(i);
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("eventId", ev.getEventId());
            row.put("sequence", Long.valueOf(ev.getSequence()));
            row.put("entityId", ev.getEntityId());
            row.put("occurredAtEpochMs", Long.valueOf(ev.getTimestampEpochMs()));
            if (ev.getPayload() != null) {
                row.putAll(ev.getPayload());
            }
            out.add(row);
        }
        return out;
    }

    static List<Map<String, Object>> buildVendorCatalog() {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        for (DecisionsVendor vendor : DecisionsVendor.values()) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("code", vendor.getCode());
            row.put("defaultBaseUrl", vendor.getDefaultBaseUrl());
            row.put("defaultModel", vendor.getDefaultModel());
            row.put("chatBacked", Boolean.valueOf(vendor.isChatBacked()));
            list.add(row);
        }
        return list;
    }

    static String extractWriteOnlyApiKey(ObjectNode params, DecisionsProviderRecord existing) {
        if (!params.has("apiKey") || params.get("apiKey").isNull()) {
            return null;
        }
        String candidate = HarnessSupport.trimToNull(params.get("apiKey").asText(null));
        if (candidate == null || "***".equals(candidate) || "****".equals(candidate)) {
            return null;
        }
        if (existing != null && existing.getApiKeyMasked() != null && existing.getApiKeyMasked().equals(candidate)) {
            return null;
        }
        return candidate;
    }

    static String extractProviderId(ObjectNode params) {
        String id = params == null ? null : HarnessSupport.trimToNull(CliJson.getString(params, "providerId"));
        if (id == null && params != null) {
            id = HarnessSupport.trimToNull(CliJson.getString(params, "id"));
        }
        if (id == null) {
            throw new HarnessValidationException("providerId is required");
        }
        return id;
    }

    static Integer parseOptionalInt(ObjectNode params, String field) {
        if (!params.has(field) || params.get(field).isNull()) {
            return null;
        }
        JsonNode node = params.get(field);
        if (!node.isNumber()) {
            throw new HarnessValidationException(field + " must be an integer");
        }
        return Integer.valueOf(node.asInt());
    }

    static Map<String, String> parseOptionalHeaders(ObjectNode params) {
        if (!params.has("headers") || params.get("headers").isNull()) {
            return null;
        }
        JsonNode node = params.get("headers");
        if (!node.isObject()) {
            throw new HarnessValidationException("headers must be a JSON object");
        }
        Map<String, String> map = new LinkedHashMap<String, String>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String key = HarnessSupport.trimToNull(entry.getKey());
            String value = entry.getValue() == null || entry.getValue().isNull()
                    ? null : HarnessSupport.trimToNull(entry.getValue().asText(null));
            if (key != null && value != null) {
                map.put(key, value);
            }
        }
        return map;
    }

    private static List<Map<String, Object>> describeQuestions(Map<String, SystemOneQuestion> questions) {
        if (questions == null || questions.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(questions.size());
        for (Map.Entry<String, SystemOneQuestion> entry : questions.entrySet()) {
            SystemOneQuestion q = entry.getValue();
            if (q == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("key", entry.getKey());
            item.put("type", q instanceof ChoiceQuestion ? "choice"
                    : (q instanceof ScoreQuestion ? "score"
                    : (q instanceof NoulQuestion ? "noul" : q.getType())));
            item.put("instructions", q.getInstructions());
            list.add(item);
        }
        return list;
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }
}

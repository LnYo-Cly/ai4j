package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.TaskRecord;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * HTTP/RPC route adapter, SSE event sink factory, and P2-A runtime pool metadata helpers
 * for multi-account runtime instances and local auto-claim scheduling.
 */
final class HarnessRuntimePoolRoutes {

    private HarnessRuntimePoolRoutes() {
    }

    static String mapPostPathToRpc(String path) {
        if ("/harness/runtime/update".equals(path)) {
            return "harness.runtime.update";
        }
        if ("/harness/runtime/circuit/reset".equals(path)) {
            return "harness.runtime.circuit.reset";
        }
        if ("/harness/autoclaim/configure".equals(path)) {
            return "harness.autoclaim.configure";
        }
        if ("/harness/autoclaim/trigger".equals(path)) {
            return "harness.autoclaim.trigger";
        }
        if ("/harness/runtime/whitelist/toggle".equals(path)) {
            return "harness.runtime.whitelist.toggle";
        }
        if ("/harness/runtime/pool/policy".equals(path)) {
            return "harness.runtime.pool.policy";
        }
        if ("/harness/memory/policy".equals(path)) {
            return "harness.memory.policy";
        }
        return ScheduleAutomationAndChannelSupport.mapPostPathToRpc(path);
    }

    static boolean isPoolRpcMethod(String method) {
        return "harness.runtime.update".equals(method)
                || "harness.runtime.pool.status".equals(method)
                || "harness.runtime.circuit.reset".equals(method)
                || "harness.autoclaim.configure".equals(method)
                || "harness.autoclaim.trigger".equals(method)
                || "harness.runtime.whitelist.toggle".equals(method)
                || "harness.runtime.pool.policy".equals(method)
                || "harness.memory.policy".equals(method)
                || ScheduleAutomationAndChannelSupport.isSupportedRpc(method);
    }

    static Map<String, Object> handleRpc(String method,
                                         ObjectNode params,
                                         HarnessRuntimeOrchestrator orchestrator) {
        if (ScheduleAutomationAndChannelSupport.isSupportedRpc(method)) {
            return ScheduleAutomationAndChannelSupport.handleRpc(method, params, orchestrator);
        }
        if (orchestrator == null) {
            throw new IllegalStateException("HarnessRuntimeOrchestrator is not initialized");
        }
        if ("harness.runtime.update".equals(method)) {
            return orchestrator.updateRuntimeInstance(params);
        }
        if ("harness.runtime.pool.status".equals(method)) {
            return orchestrator.getRuntimePoolStatus();
        }
        if ("harness.runtime.circuit.reset".equals(method)) {
            return orchestrator.resetRuntimeCircuit(params);
        }
        if ("harness.autoclaim.configure".equals(method)) {
            return orchestrator.configureAutoClaim(params);
        }
        if ("harness.autoclaim.trigger".equals(method)) {
            return orchestrator.triggerAutoClaim();
        }
        if ("harness.runtime.whitelist.toggle".equals(method)) {
            return orchestrator.toggleWorkerWhitelist(params);
        }
        if ("harness.runtime.pool.policy".equals(method)) {
            return orchestrator.configureRuntimePoolPolicy(params);
        }
        if ("harness.memory.policy".equals(method)) {
            return orchestrator.configureMemoryPolicy(params);
        }
        throw new IllegalArgumentException("Unsupported runtime pool RPC method: " + method);
    }

    static Map<String, Object> handleRuntimeManageTool(ObjectNode params, HarnessRuntimeOrchestrator orchestrator) {
        if (orchestrator == null) {
            throw new IllegalStateException("HarnessRuntimeOrchestrator is not initialized");
        }
        String op = firstNonBlank(optStr(params, "operation"), "list").toLowerCase(Locale.ROOT);
        if ("list".equals(op)) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("runtimes", orchestrator.listRuntimeInstances());
            out.put("acpPresets", orchestrator.listAcpPresets());
            return out;
        }
        if (params != null && (optStr(params, "apiKey") != null || optStr(params, "token") != null
                || (params.has("secretEnv") && params.get("secretEnv").isObject() && params.get("secretEnv").size() > 0))) {
            throw new IllegalArgumentException(
                    "Do not pass plaintext apiKey/token/secretEnv via chat tools. Use local CLI OAuth (isolationMode=shared) or configure provider credentials securely in Studio Settings.");
        }
        if ("create".equals(op) || "register".equals(op) || "upsert".equals(op)) {
            ObjectNode copy = params == null ? CliJson.newObject() : params.deepCopy();
            String rtType = firstNonBlank(optStr(copy, "runtimeType"), optStr(copy, "type"),
                    optStr(copy, "command") != null ? HarnessRuntimeOrchestrator.RUNTIME_ACP : HarnessRuntimeOrchestrator.RUNTIME_SDK);
            copy.put("runtimeType", rtType);
            if (HarnessRuntimeOrchestrator.RUNTIME_ACP.equalsIgnoreCase(rtType)) {
                if (optStr(copy, "permissionMode") == null) {
                    copy.put("permissionMode", "bypass");
                }
            }
            if (optStr(copy, "name") == null && optStr(copy, "id") != null) {
                copy.put("name", optStr(copy, "id"));
            }
            return orchestrator.createRuntimeInstance(copy);
        }
        if ("update".equals(op)) {
            return orchestrator.updateRuntimeInstance(params);
        }
        if ("remove".equals(op) || "delete".equals(op)) {
            return orchestrator.removeRuntimeInstance(params);
        }
        if ("probe".equals(op)) {
            return orchestrator.probeRuntimeInstance(params);
        }
        if ("reset_circuit".equals(op) || "reset-circuit".equals(op)) {
            return orchestrator.resetRuntimeCircuit(params);
        }
        throw new IllegalArgumentException("Unsupported harness_runtime_manage operation: " + op
                + " (supported: list, create, update, remove, probe, reset_circuit)");
    }

    static RuntimePoolRouter.RuntimeEventSink createEventSink(
            final BiConsumer<String, Map<String, Object>> eventEmitter,
            final Runnable onHarnessUpdated) {
        return new RuntimePoolRouter.RuntimeEventSink() {
            @Override
            public void onFailover(Map<String, Object> event) {
                if (eventEmitter != null) {
                    eventEmitter.accept("runtime.failover", event);
                }
                if (onHarnessUpdated != null) {
                    onHarnessUpdated.run();
                }
            }

            @Override
            public void onPoolExhausted(Map<String, Object> alert) {
                if (eventEmitter != null) {
                    eventEmitter.accept("runtime.pool.exhausted", alert);
                }
                if (onHarnessUpdated != null) {
                    onHarnessUpdated.run();
                }
            }
        };
    }

    static Map<String, Object> buildCreatedRuntimeEntry(ObjectNode params, RuntimeSecretVault secretVault) {
        Map<String, Object> entry = buildRuntimeEntryDraft(params);
        storeCreatedRuntimeSecrets(entry, params, secretVault);
        return entry;
    }

    /**
     * Builds the runtime entry without touching the secret vault, so an idempotency check can
     * derive the registration key before any credential is persisted.
     */
    static Map<String, Object> buildRuntimeEntryDraft(ObjectNode params) {
        String name = optStr(params, "name");
        if (name == null) {
            throw new IllegalArgumentException("Missing required parameter: name");
        }
        String runtimeType = firstNonBlank(optStr(params, "runtimeType"), optStr(params, "type"),
                HarnessRuntimeOrchestrator.RUNTIME_SDK).toLowerCase(Locale.ROOT);
        if (!HarnessRuntimeOrchestrator.RUNTIME_SDK.equals(runtimeType)
                && !HarnessRuntimeOrchestrator.RUNTIME_ACP.equals(runtimeType)
                && !HarnessRuntimeOrchestrator.RUNTIME_A2A.equals(runtimeType)) {
            throw new IllegalArgumentException("Unsupported runtimeType: " + runtimeType
                    + " (expected ai4j-sdk, acp, or a2a)");
        }
        String id = firstNonBlank(optStr(params, "id"), "rt-" + UUID.randomUUID().toString().substring(0, 8));
        Map<String, Object> entry = new LinkedHashMap<String, Object>();
        entry.put("id", id);
        entry.put("name", name);
        entry.put("runtimeType", runtimeType);
        entry.put("builtin", Boolean.FALSE);
        entry.put("providerId", optStr(params, "providerId"));
        entry.put("protocol", optStr(params, "protocol"));
        List<String> models = deduplicateList(stringList(params, "models"));
        String primaryModel = optStr(params, "model");
        if (primaryModel == null && !models.isEmpty()) {
            primaryModel = models.get(0);
        } else if (primaryModel != null && !models.isEmpty() && !containsIgnoreCase(models, primaryModel)) {
            models.add(0, primaryModel);
        }
        entry.put("model", primaryModel);
        if (!models.isEmpty()) {
            entry.put("models", models);
        }
        String profileName = firstNonBlank(optStr(params, "profileName"), optStr(params, "providerProfile"));
        if (profileName != null) {
            entry.put("profileName", profileName);
            boolean wl = params == null || !params.has("workerWhitelist") || params.get("workerWhitelist").asBoolean(true);
            entry.put("workerWhitelist", Boolean.valueOf(wl));
        } else if (params != null && params.has("workerWhitelist") && !params.get("workerWhitelist").isNull()) {
            entry.put("workerWhitelist", Boolean.valueOf(params.get("workerWhitelist").asBoolean(false)));
        }
        entry.put("command", optStr(params, "command"));
        entry.put("args", stringList(params, "args"));
        entry.put("baseUrl", optStr(params, "baseUrl"));
        String clientKind = optStr(params, "clientKind");
        if (clientKind != null) {
            entry.put("clientKind", clientKind);
        }
        entry.put("description", firstNonBlank(optStr(params, "description"),
                runtimeType.toUpperCase(Locale.ROOT) + " runtime instance"));

        entry.put("poolGroup", firstNonBlank(optStr(params, "poolGroup"), "default"));
        entry.put("maxConcurrent", Integer.valueOf(clampInt(params, "maxConcurrent", 2, 1, 64)));
        entry.put("weight", Integer.valueOf(clampInt(params, "weight", 100, 1, 1000)));
        entry.put("tier", Integer.valueOf(clampInt(params, "tier", 5, 1, 9)));
        entry.put("enabled", Boolean.valueOf(params == null || !params.has("enabled") || params.get("enabled").asBoolean(true)));
        entry.put("tags", stringList(params, "tags"));

        String authMode = optStr(params, "authMode");
        if (authMode != null) {
            entry.put("authMode", authMode.toLowerCase(Locale.ROOT));
        }
        String isolationMode = optStr(params, "isolationMode");
        if (isolationMode != null) {
            entry.put("isolationMode", isolationMode.toLowerCase(Locale.ROOT));
        } else if (HarnessRuntimeOrchestrator.RUNTIME_ACP.equals(runtimeType)) {
            entry.put("isolationMode", defaultAcpIsolationMode(params));
        }
        String permissionMode = optStr(params, "permissionMode");
        if (permissionMode != null) {
            entry.put("permissionMode", permissionMode.toLowerCase(Locale.ROOT));
        }
        String mcpPolicy = optStr(params, "mcpPolicy");
        if (mcpPolicy != null) {
            entry.put("mcpPolicy", mcpPolicy.toLowerCase(Locale.ROOT));
        }

        Map<String, String> envMap = stringMap(params, "env");
        if (!envMap.isEmpty()) {
            entry.put("env", envMap);
        }
        entry.put("health", "partial");
        entry.put("lastProbeAt", Long.valueOf(0L));
        return entry;
    }

    static void storeCreatedRuntimeSecrets(Map<String, Object> entry,
                                           ObjectNode params,
                                           RuntimeSecretVault secretVault) {
        String id = String.valueOf(entry.get("id"));
        secretVault.storeRuntimeEntrySecrets(id, entry, optStr(params, "token"), optStr(params, "apiKey"));
        Map<String, String> secretEnvMap = stringMap(params, "secretEnv");
        if (!secretEnvMap.isEmpty()) {
            secretVault.storeRuntimeSecretEnv(id, entry, secretEnvMap);
        }
    }

    /**
     * Local OAuth / subscription reuse stays {@code shared} (host {@code HOME} keeps the CLI login);
     * a custom Base URL or own credentials default to {@code isolated}.
     */
    private static String defaultAcpIsolationMode(ObjectNode params) {
        Map<String, Object> relayConfig = new LinkedHashMap<String, Object>();
        relayConfig.put("apiKey", optStr(params, "apiKey"));
        relayConfig.put("token", optStr(params, "token"));
        relayConfig.put("baseUrl", optStr(params, "baseUrl"));
        relayConfig.put("secretEnv", stringMap(params, "secretEnv"));
        return AcpProcessIsolationSupport.defaultIsolationMode(relayConfig);
    }

    /**
     * Updates an existing runtime entry in-place while preserving existing {@code apiKeyRef},
     * {@code tokenRef}, and {@code secretEnvRefs} whenever omitted or blank.
     *
     * @return {@code true} if credentials, endpoint, or provider changed (caller should reset circuit).
     */
    static boolean applyRuntimeUpdate(Map<String, Object> entry,
                                      ObjectNode params,
                                      RuntimeSecretVault secretVault) {
        String id = String.valueOf(entry.get("id"));
        boolean credentialsChanged = false;

        updateIfPresent(entry, params, "name");
        updateIfPresent(entry, params, "description");
        if (params != null && params.has("models") && params.get("models").isArray()) {
            List<String> updatedModels = deduplicateList(stringList(params, "models"));
            if (updatedModels.isEmpty()) {
                entry.remove("models");
            } else {
                entry.put("models", updatedModels);
            }
            if (!params.has("model")) {
                String currentModel = entry.get("model") == null ? null : String.valueOf(entry.get("model")).trim();
                if (updatedModels.isEmpty()) {
                    entry.remove("model");
                } else if (currentModel == null || currentModel.isEmpty() || !containsIgnoreCase(updatedModels, currentModel)) {
                    entry.put("model", updatedModels.get(0));
                }
            }
        }
        if (params != null && params.has("model")) {
            String nextModel = optStr(params, "model");
            if (nextModel != null) {
                entry.put("model", nextModel);
            } else {
                entry.remove("model");
            }
            Object rawModels = entry.get("models");
            if (rawModels instanceof List && !((List<?>) rawModels).isEmpty()) {
                List<String> list = new ArrayList<String>();
                for (Object item : (List<?>) rawModels) {
                    if (item != null && !String.valueOf(item).trim().isEmpty()) {
                        list.add(String.valueOf(item).trim());
                    }
                }
                if (!list.isEmpty() && (nextModel == null || !containsIgnoreCase(list, nextModel))) {
                    entry.put("model", list.get(0));
                }
            }
        }
        updateIfPresent(entry, params, "command");
        updateIfPresent(entry, params, "clientKind");
        updateIfPresent(entry, params, "poolGroup");
        updateIfPresent(entry, params, "authMode");
        updateIfPresent(entry, params, "isolationMode");
        updateIfPresent(entry, params, "permissionMode");
        updateIfPresent(entry, params, "mcpPolicy");

        if (params != null && (params.has("profileName") || params.has("providerProfile"))) {
            String pn = firstNonBlank(optStr(params, "profileName"), optStr(params, "providerProfile"));
            if (pn != null) {
                entry.put("profileName", pn);
            } else {
                entry.remove("profileName");
            }
            credentialsChanged = true;
        }
        if (params != null && params.has("workerWhitelist") && !params.get("workerWhitelist").isNull()) {
            entry.put("workerWhitelist", Boolean.valueOf(params.get("workerWhitelist").asBoolean(false)));
        }
        if (params != null && params.has("providerId")) {
            entry.put("providerId", optStr(params, "providerId"));
            credentialsChanged = true;
        }
        if (params != null && params.has("protocol")) {
            entry.put("protocol", optStr(params, "protocol"));
            credentialsChanged = true;
        }
        if (params != null && params.has("baseUrl")) {
            entry.put("baseUrl", optStr(params, "baseUrl"));
            credentialsChanged = true;
        }
        if (params != null && params.has("args") && params.get("args").isArray()) {
            entry.put("args", stringList(params, "args"));
        }
        if (params != null && params.has("tags") && params.get("tags").isArray()) {
            entry.put("tags", stringList(params, "tags"));
        }
        if (params != null && params.has("maxConcurrent") && params.get("maxConcurrent").isNumber()) {
            entry.put("maxConcurrent", Integer.valueOf(clampInt(params, "maxConcurrent", 2, 1, 64)));
        }
        if (params != null && params.has("weight") && params.get("weight").isNumber()) {
            entry.put("weight", Integer.valueOf(clampInt(params, "weight", 100, 1, 1000)));
        }
        if (params != null && params.has("tier") && params.get("tier").isNumber()) {
            entry.put("tier", Integer.valueOf(clampInt(params, "tier", 5, 1, 9)));
        }
        if (params != null && params.has("enabled") && !params.get("enabled").isNull()) {
            entry.put("enabled", Boolean.valueOf(params.get("enabled").asBoolean(true)));
        }
        if (params != null && params.has("env") && params.get("env").isObject()) {
            entry.put("env", stringMap(params, "env"));
        }

        // Only an explicit switch to host login discards stored relay credentials.
        if (params != null && params.path("clearRelayCredentials").asBoolean(false)
                && HarnessRuntimeOrchestrator.RUNTIME_ACP.equals(entry.get("runtimeType"))
                && "shared".equalsIgnoreCase(optStr(params, "isolationMode"))
                && "subscription".equalsIgnoreCase(optStr(params, "authMode"))) {
            secretVault.removeRuntimeSecrets(id);
            entry.remove("apiKeyRef");
            entry.remove("tokenRef");
            entry.remove("secretEnvRefs");
            entry.remove("baseUrl");
            return true;
        }
        String newToken = optStr(params, "token");
        String newApiKey = optStr(params, "apiKey");
        if (newToken != null || newApiKey != null) {
            secretVault.storeRuntimeEntrySecrets(id, entry, newToken, newApiKey);
            credentialsChanged = true;
        }
        if (params != null && params.has("secretEnv") && params.get("secretEnv").isObject()) {
            Map<String, String> secretEnvMap = stringMap(params, "secretEnv");
            if (!secretEnvMap.isEmpty()) {
                secretVault.storeRuntimeSecretEnv(id, entry, secretEnvMap);
                credentialsChanged = true;
            }
        }
        return credentialsChanged;
    }

    static ObjectNode buildAutoClaimDispatchParams(TaskRecord task, String poolGroup, boolean useWorktree) {
        ObjectNode p = CliJson.newObject();
        p.put("taskId", task.getTaskId());
        p.put("agentId", firstNonBlank(task.getAssignedAgentId(), "general-governed-agent"));
        p.put("instructions", firstNonBlank(task.getGoal(), task.getTitle(), "Execute task " + task.getTaskId()));
        p.put("runtimeInstanceId", "auto");
        p.put("poolGroup", firstNonBlank(poolGroup, "default"));
        p.put("worktree", useWorktree);
        p.put("async", true);
        p.put("autoSubmit", true);
        return p;
    }

    static Map<String, Object> buildSdkDefaultEntry(String activeModel, int liveSessions) {
        Map<String, Object> sdkDefault = new LinkedHashMap<String, Object>();
        sdkDefault.put("id", "sdk-default");
        sdkDefault.put("name", "AI4J SDK Built-in Runtime");
        sdkDefault.put("runtimeType", HarnessRuntimeOrchestrator.RUNTIME_SDK);
        sdkDefault.put("builtin", Boolean.TRUE);
        sdkDefault.put("source", "local");
        sdkDefault.put("model", activeModel);
        sdkDefault.put("health", "ready");
        sdkDefault.put("clientKind", "ai4j");
        sdkDefault.put("icon", "ai4j");
        sdkDefault.put("version", AcpClientCatalog.resolveAi4jVersion());
        sdkDefault.put("liveSessions", Integer.valueOf(liveSessions));
        sdkDefault.put("description", "Default in-process ai4j-sdk CodingAgent runtime (zero setup, full TTFT/Trajectory telemetry)");
        return sdkDefault;
    }

    static void probeRuntimeEntry(Map<String, Object> entry,
                                  RuntimeSdkClientFactory sdkClientFactory,
                                  AcpClientDetector acpClientDetector,
                                  RuntimeSecretVault secretVault,
                                  List<Map<String, Object>> storedInstances,
                                  RuntimePoolRouter poolRouter) {
        probeRuntimeEntry(entry, sdkClientFactory, acpClientDetector, secretVault, null, storedInstances, poolRouter);
    }

    static void probeRuntimeEntry(Map<String, Object> entry,
                                  RuntimeSdkClientFactory sdkClientFactory,
                                  AcpClientDetector acpClientDetector,
                                  RuntimeSecretVault secretVault,
                                  ProviderProfileRuntimeResolver profileResolver,
                                  List<Map<String, Object>> storedInstances,
                                  RuntimePoolRouter poolRouter) {
        String type = String.valueOf(entry.get("runtimeType"));
        entry.put("lastProbeAt", Long.valueOf(System.currentTimeMillis()));
        if (HarnessRuntimeOrchestrator.RUNTIME_SDK.equals(type)) {
            Map<String, Object> hydrated = profileResolver != null
                    ? profileResolver.hydrateWithProfile(entry, secretVault, storedInstances)
                    : secretVault.hydrateSecretsForInternalUse(entry, storedInstances);
            entry.putAll(sdkClientFactory.probeSdkRuntime(hydrated));
            if ("ready".equals(entry.get("health"))) {
                poolRouter.resetCircuit(String.valueOf(entry.get("id")));
            }
            return;
        }
        if (HarnessRuntimeOrchestrator.RUNTIME_ACP.equals(type)) {
            String cmd = entry.get("command") == null ? null : String.valueOf(entry.get("command")).trim();
            String nameHint = entry.get("name") == null ? null : String.valueOf(entry.get("name")).trim();
            if (cmd == null || cmd.isEmpty()) {
                entry.put("health", "blocked");
                entry.put("probeMessage", "Missing ACP executable command");
                return;
            }
            AcpClientDetector.CommandProbeResult probe = acpClientDetector.probeCommand(cmd, nameHint);
            if (probe.clientKind != null) {
                entry.put("clientKind", probe.clientKind);
            }
            if (probe.icon != null) {
                entry.put("icon", probe.icon);
            }
            if (!probe.exists) {
                entry.remove("version");
                entry.remove("rawVersion");
                entry.remove("executablePath");
                entry.put("health", "blocked");
                entry.put("probeMessage", "Executable not found in PATH: " + cmd);
                return;
            }
            entry.put("executablePath", probe.executablePath);
            if (probe.version != null) {
                entry.put("version", probe.version);
            } else {
                entry.remove("version");
            }
            if (probe.rawVersion != null) {
                entry.put("rawVersion", probe.rawVersion);
            }
            entry.put("health", "ready");
            poolRouter.resetCircuit(String.valueOf(entry.get("id")));
            entry.put("probeMessage", probe.version != null
                    ? ("Executable found: " + cmd + " v" + probe.version + " (" + probe.executablePath + ")")
                    : ("Executable found: " + cmd + " (" + probe.executablePath + ")"));
            return;
        }
        if (HarnessRuntimeOrchestrator.RUNTIME_A2A.equals(type)) {
            Map<String, Object> hydrated = secretVault.hydrateSecretsForInternalUse(entry, storedInstances);
            A2aRuntimeBridge.probe(hydrated);
            hydrated.remove("token");
            hydrated.remove("apiKey");
            hydrated.remove("secretEnv");
            entry.putAll(hydrated);
            if ("ready".equals(entry.get("health"))) {
                poolRouter.resetCircuit(String.valueOf(entry.get("id")));
            }
        }
    }

    static Map<String, Object> toggleWorkerWhitelist(ObjectNode params, HarnessRuntimeOrchestrator orchestrator) {
        String profileName = firstNonBlank(optStr(params, "profileName"), optStr(params, "providerProfile"));
        String model = optStr(params, "model");
        if (profileName == null) {
            throw new IllegalArgumentException("Missing required parameter: profileName");
        }
        if (model == null) {
            throw new IllegalArgumentException("Missing required parameter: model");
        }
        boolean enabled = params == null || !params.has("enabled") || params.get("enabled").asBoolean(true);
        String id = firstNonBlank(optStr(params, "id"), ProviderProfileRuntimeResolver.buildWhitelistId(profileName, model));
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("profileName", profileName);
        out.put("model", model);
        out.put("enabled", Boolean.valueOf(enabled));
        if (enabled) {
            ObjectNode createParams = CliJson.newObject();
            createParams.put("id", id);
            createParams.put("name", firstNonBlank(optStr(params, "name"), profileName + " · " + model));
            createParams.put("runtimeType", HarnessRuntimeOrchestrator.RUNTIME_SDK);
            createParams.put("profileName", profileName);
            createParams.put("model", model);
            createParams.put("workerWhitelist", true);
            createParams.put("enabled", true);
            if (optStr(params, "poolGroup") != null) {
                createParams.put("poolGroup", optStr(params, "poolGroup"));
            }
            if (params != null && params.has("maxConcurrent") && params.get("maxConcurrent").isNumber()) {
                createParams.put("maxConcurrent", params.get("maxConcurrent").asInt(2));
            }
            if (params != null && params.has("weight") && params.get("weight").isNumber()) {
                createParams.put("weight", params.get("weight").asInt(100));
            }
            if (params != null && params.has("tier") && params.get("tier").isNumber()) {
                createParams.put("tier", params.get("tier").asInt(5));
            }
            if (optStr(params, "description") != null) {
                createParams.put("description", optStr(params, "description"));
            }
            Map<String, Object> created = orchestrator.createRuntimeInstance(createParams);
            out.put("runtime", created.get("runtime"));
        } else {
            ObjectNode rmParams = CliJson.newObject();
            rmParams.put("id", id);
            Map<String, Object> removed = orchestrator.removeRuntimeInstance(rmParams);
            out.put("removed", removed.get("removed"));
            out.put("runtime", null);
        }
        Map<String, Object> poolStatus = orchestrator.getRuntimePoolStatus();
        out.put("whitelistActive", poolStatus.get("whitelistActive"));
        out.put("whitelistCount", poolStatus.get("whitelistCount"));
        out.put("runtimePool", poolStatus);
        return out;
    }

    static Map<String, Object> configureRuntimePoolPolicy(ObjectNode params,
                                                          RuntimePoolRouter poolRouter,
                                                          ProjectIsolationPolicyStore projectPolicy,
                                                          HarnessRuntimeOrchestrator orchestrator) {
        if (params != null && params.has("machineMaxConcurrent") && params.get("machineMaxConcurrent").isNumber()) {
            poolRouter.setMachineMaxConcurrent(params.get("machineMaxConcurrent").asInt(MachineConcurrencyLimiter.DEFAULT_MAX_CONCURRENT));
        }
        Map<String, Object> projSnap = projectPolicy.updateFromParams(params);
        Map<String, Object> poolStatus = orchestrator.getRuntimePoolStatus();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("machineMaxConcurrent", poolStatus.get("machineMaxConcurrent"));
        out.put("machineActiveWorkers", poolStatus.get("machineActiveWorkers"));
        out.put("machineQueuedWorkers", poolStatus.get("machineQueuedWorkers"));
        out.put("allowedProfiles", projSnap.get("allowedProfiles"));
        out.put("allowedChannels", projSnap.get("allowedChannels"));
        out.put("restricted", projSnap.get("restricted"));
        out.put("runtimePool", poolStatus);
        return out;
    }

    static Map<String, Object> configureMemoryPolicy(ObjectNode params,
                                                     ProjectIsolationPolicyStore projectPolicy,
                                                     HarnessDreamEngine dreamEngine) {
        Map<String, Object> snap = projectPolicy.updateFromParams(params);
        if (dreamEngine != null && params != null && params.has("forbidGlobalMemory") && !params.get("forbidGlobalMemory").isNull()) {
            dreamEngine.setForbidGlobalMemory(params.get("forbidGlobalMemory").asBoolean(false));
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("forbidGlobalMemory", snap.get("forbidGlobalMemory"));
        out.put("workspacePath", snap.get("workspacePath"));
        out.put("allowedProfiles", snap.get("allowedProfiles"));
        out.put("allowedChannels", snap.get("allowedChannels"));
        return out;
    }

    private static void updateIfPresent(Map<String, Object> entry, ObjectNode params, String key) {
        if (params != null && params.has(key) && !params.get(key).isNull()) {
            String v = optStr(params, key);
            if (v != null) {
                entry.put(key, v);
            }
        }
    }

    private static int clampInt(ObjectNode params, String key, int def, int min, int max) {
        if (params == null || !params.has(key) || !params.get(key).isNumber()) {
            return def;
        }
        int val = params.get(key).asInt(def);
        return Math.max(min, Math.min(max, val));
    }

    static List<String> enabledModelsOf(Map<String, Object> cand) {
        List<String> out = new ArrayList<String>();
        if (cand == null) return out;
        Object rawModels = cand.get("models");
        if (rawModels instanceof List) {
            for (Object item : (List<?>) rawModels) {
                String m = item == null ? null : String.valueOf(item).trim();
                if (m != null && !m.isEmpty() && !containsIgnoreCase(out, m)) {
                    out.add(m);
                }
            }
        }
        String candModel = cand.get("model") == null ? null : String.valueOf(cand.get("model")).trim();
        if (candModel != null && !candModel.isEmpty() && !containsIgnoreCase(out, candModel)) {
            out.add(0, candModel);
        }
        return out;
    }

    static boolean matchesModel(Map<String, Object> cand, String requiredModel) {
        if (requiredModel == null) return true;
        if (cand == null) return false;
        String candModel = cand.get("model") == null ? null : String.valueOf(cand.get("model")).trim();
        if (candModel != null && !candModel.isEmpty() && requiredModel.equalsIgnoreCase(candModel)) return true;
        Object rawModels = cand.get("models");
        if (rawModels instanceof List) {
            for (Object item : (List<?>) rawModels) {
                String m = item == null ? null : String.valueOf(item).trim();
                if (m != null && !m.isEmpty() && requiredModel.equalsIgnoreCase(m)) return true;
            }
        }
        return false;
    }

    static Map<String, Object> findById(List<Map<String, Object>> list, String runtimeId) {
        if (runtimeId == null || runtimeId.trim().isEmpty() || list == null) return null;
        String target = runtimeId.trim();
        for (Map<String, Object> r : list) {
            if (r != null && target.equals(r.get("id"))) return r;
        }
        return null;
    }

    private static List<String> deduplicateList(List<String> items) {
        List<String> out = new ArrayList<String>();
        for (String item : items) {
            if (!containsIgnoreCase(out, item)) {
                out.add(item);
            }
        }
        return out;
    }

    private static boolean containsIgnoreCase(List<String> items, String target) {
        if (target == null) return false;
        for (String item : items) {
            if (target.equalsIgnoreCase(item)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> stringList(ObjectNode params, String key) {
        List<String> out = new ArrayList<String>();
        if (params != null && params.has(key) && params.get(key).isArray()) {
            for (JsonNode n : params.get(key)) {
                String v = n == null || n.isNull() ? null : n.asText("").trim();
                if (v != null && !v.isEmpty()) {
                    out.add(v);
                }
            }
        }
        return out;
    }

    private static Map<String, String> stringMap(ObjectNode params, String key) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (params != null && params.has(key) && params.get(key).isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = params.get(key).fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                String k = e.getKey() == null ? null : e.getKey().trim();
                JsonNode val = e.getValue();
                if (k != null && !k.isEmpty() && val != null && !val.isNull()) {
                    String v = val.asText();
                    if (!v.trim().isEmpty()) {
                        out.put(k, v);
                    }
                }
            }
        }
        return out;
    }

    private static String optStr(ObjectNode params, String key) {
        if (params == null || !params.has(key) || params.get(key).isNull()) {
            return null;
        }
        String v = params.get(key).asText("").trim();
        return v.isEmpty() ? null : v;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return null;
    }
}

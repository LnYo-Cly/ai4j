package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.command.CodeCommandOptions;
import io.github.lnyocly.ai4j.cli.provider.CliProviderConfigManager;
import io.github.lnyocly.ai4j.cli.provider.CliProviderProfile;
import io.github.lnyocly.ai4j.cli.provider.CliProvidersConfig;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates 0-token ACP model discovery and real selected-model connectivity probes
 * for ACP runtimes, SDK runtimes, and configured API provider profiles.
 */
final class RuntimeConnectivityProbeSupport {

    static final long DEFAULT_DISCOVERY_TIMEOUT_MS = 20000L;
    static final long DEFAULT_CONNECTIVITY_TIMEOUT_MS = 30000L;

    static final class AcpDiscoveryResult {
        final String currentModelId;
        final List<String> availableModels;
        final String agentVersion;
        final long latencyMs;

        AcpDiscoveryResult(String currentModelId,
                           List<String> availableModels,
                           String agentVersion,
                           long latencyMs) {
            this.currentModelId = currentModelId;
            this.availableModels = availableModels == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(availableModels));
            this.agentVersion = agentVersion;
            this.latencyMs = Math.max(0L, latencyMs);
        }
    }

    static final class AcpConnectivityProbeResult {
        final boolean ok;
        final String testedModel;
        final String currentModelId;
        final List<String> availableModels;
        final String reply;
        final long latencyMs;
        final String error;

        AcpConnectivityProbeResult(boolean ok,
                                   String testedModel,
                                   String currentModelId,
                                   List<String> availableModels,
                                   String reply,
                                   long latencyMs,
                                   String error) {
            this.ok = ok;
            this.testedModel = testedModel;
            this.currentModelId = currentModelId;
            this.availableModels = availableModels == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(availableModels));
            this.reply = reply == null ? "" : reply;
            this.latencyMs = Math.max(0L, latencyMs);
            this.error = error;
        }
    }

    static final class SessionModelMetadata {
        final String currentModelId;
        final String modelConfigOptionId;
        final List<String> availableModels;

        SessionModelMetadata(String currentModelId, String modelConfigOptionId, List<String> availableModels) {
            this.currentModelId = currentModelId;
            this.modelConfigOptionId = modelConfigOptionId;
            this.availableModels = availableModels == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(availableModels));
        }
    }

    static int applySessionModelSelection(java.io.BufferedWriter stdin,
                                          java.io.BufferedReader stdout,
                                          String sessionId,
                                          JsonNode sessResult,
                                          String desiredModel,
                                          int nextRpcId) {
        String cleanModel = trimToNull(desiredModel);
        if (cleanModel == null || sessionId == null || stdin == null || stdout == null) {
            return nextRpcId;
        }
        SessionModelMetadata meta = extractSessionModelsMetadata(sessResult);
        if (cleanModel.equals(meta.currentModelId)) {
            return nextRpcId;
        }
        Map<String, Object> setParams = new LinkedHashMap<String, Object>();
        setParams.put("sessionId", sessionId);
        setParams.put("modelId", cleanModel);
        setParams.put("model", cleanModel);
        if (trySingleRpc(stdin, stdout, nextRpcId++, "session/set_model", setParams)) {
            return nextRpcId;
        }
        Map<String, Object> cfgParams = new LinkedHashMap<String, Object>();
        cfgParams.put("sessionId", sessionId);
        cfgParams.put("configId", meta.modelConfigOptionId != null ? meta.modelConfigOptionId : "model");
        cfgParams.put("value", cleanModel);
        trySingleRpc(stdin, stdout, nextRpcId++, "session/set_config_option", cfgParams);
        return nextRpcId;
    }

    static int applySessionModeSelection(java.io.BufferedWriter stdin,
                                         java.io.BufferedReader stdout,
                                         String sessionId,
                                         JsonNode sessResult,
                                         String permissionMode,
                                         int nextRpcId) {
        if (sessionId == null || stdin == null || stdout == null || sessResult == null || !sessResult.isObject()) {
            return nextRpcId;
        }
        String target = resolveAdvertisedModeId(sessResult.path("modes"), permissionMode);
        String current = trimToNull(sessResult.path("modes").path("currentModeId").asText(null));
        if (target == null || target.equals(current)) {
            return nextRpcId;
        }
        Map<String, Object> params = new LinkedHashMap<String, Object>();
        params.put("sessionId", sessionId);
        params.put("modeId", target);
        trySingleRpc(stdin, stdout, nextRpcId++, "session/set_mode", params);
        return nextRpcId;
    }

    static String resolveAdvertisedModeId(JsonNode modesNode, String permissionMode) {
        if (modesNode == null || !modesNode.isObject()) {
            return null;
        }
        String[] candidates = modeCandidatesForPermission(permissionMode);
        if (candidates.length == 0) {
            return null;
        }
        JsonNode available = modesNode.path("availableModes");
        if (!available.isArray() || available.size() == 0) {
            return null;
        }
        for (String candidate : candidates) {
            for (JsonNode item : available) {
                String id = trimToNull(item.isTextual() ? item.asText(null) : item.path("id").asText(null));
                if (id != null && id.equalsIgnoreCase(candidate)) {
                    return id;
                }
            }
        }
        return null;
    }

    private static String[] modeCandidatesForPermission(String permissionMode) {
        if ("bypass".equalsIgnoreCase(permissionMode)) {
            return new String[]{"bypassPermissions", "bypass"};
        }
        if ("auto".equalsIgnoreCase(permissionMode)) {
            return new String[]{"auto", "acceptEdits"};
        }
        if ("read-only".equalsIgnoreCase(permissionMode)) {
            return new String[]{"plan", "read-only", "readonly"};
        }
        return new String[0];
    }

    static Map<String, Object> buildPermissionOutcome(JsonNode reqParams, String permissionMode) {
        Map<String, Object> outcome = new LinkedHashMap<String, Object>();
        if ("bypass".equalsIgnoreCase(permissionMode) && reqParams != null) {
            JsonNode options = reqParams.path("options");
            String chosen = pickAllowOptionId(options, "allow_once");
            if (chosen == null) {
                chosen = pickAllowOptionId(options, "allow_always");
            }
            if (chosen == null) {
                chosen = pickAllowOptionId(options, "allow");
            }
            if (chosen != null) {
                outcome.put("outcome", "selected");
                outcome.put("optionId", chosen);
                return outcome;
            }
        }
        outcome.put("outcome", "cancelled");
        return outcome;
    }

    private static String pickAllowOptionId(JsonNode options, String kindNeedle) {
        if (options == null || !options.isArray()) {
            return null;
        }
        for (JsonNode opt : options) {
            String optId = trimToNull(opt.path("optionId").asText(null));
            String kind = opt.path("kind").asText("").toLowerCase(Locale.ROOT);
            if (optId != null && kind.contains(kindNeedle)) {
                return optId;
            }
        }
        return null;
    }

    private static boolean trySingleRpc(java.io.BufferedWriter stdin,
                                        java.io.BufferedReader stdout,
                                        int reqId,
                                        String method,
                                        Map<String, Object> params) {
        try {
            Map<String, Object> frame = new LinkedHashMap<String, Object>();
            frame.put("jsonrpc", "2.0");
            frame.put("id", Integer.valueOf(reqId));
            frame.put("method", method);
            frame.put("params", params);
            stdin.write(CliJson.toJson(frame));
            stdin.write("\n");
            stdin.flush();
            String line;
            while ((line = stdout.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue;
                ObjectNode msg = CliJson.parseObjectOrNull(trimmed);
                if (msg != null && msg.has("id") && msg.get("id").asInt(-1) == reqId) {
                    return !msg.has("error") || msg.get("error").isNull();
                }
            }
        } catch (IOException ignored) {
            return false;
        }
        return false;
    }

    private RuntimeConnectivityProbeSupport() {
    }

    static SessionModelMetadata extractSessionModelsMetadata(JsonNode sessResult) {
        if (sessResult == null || !sessResult.isObject()) {
            return new SessionModelMetadata(null, null, Collections.<String>emptyList());
        }
        Set<String> found = new LinkedHashSet<String>();
        String current = null;
        String configOptId = null;

        JsonNode modelsNode = sessResult.path("models");
        if (modelsNode.isObject()) {
            current = firstNonBlank(
                    trimToNull(modelsNode.path("currentModelId").asText(null)),
                    trimToNull(modelsNode.path("current").asText(null))
            );
            if (current != null) {
                found.add(current);
            }
            JsonNode avail = modelsNode.path("availableModels");
            if (avail.isArray()) {
                for (JsonNode item : avail) {
                    String mId = extractModelIdFromNode(item);
                    if (mId != null) {
                        found.add(mId);
                    }
                }
            }
        } else if (modelsNode.isArray()) {
            for (JsonNode item : modelsNode) {
                String mId = extractModelIdFromNode(item);
                if (mId != null) {
                    found.add(mId);
                }
            }
        }

        JsonNode configOptions = sessResult.path("configOptions");
        if (configOptions.isArray()) {
            for (JsonNode opt : configOptions) {
                if (opt == null || !opt.isObject()) {
                    continue;
                }
                String cat = opt.path("category").asText("").toLowerCase(Locale.ROOT);
                String id = opt.path("id").asText("").toLowerCase(Locale.ROOT);
                if (!"model".equals(cat) && !"model".equals(id)) {
                    continue;
                }
                configOptId = trimToNull(opt.path("id").asText(null));
                String curVal = trimToNull(opt.path("currentValue").asText(null));
                if (current == null && curVal != null) {
                    current = curVal;
                }
                if (curVal != null) {
                    found.add(curVal);
                }
                JsonNode choices = opt.path("options");
                if (choices.isArray()) {
                    for (JsonNode choice : choices) {
                        if (choice != null && choice.isObject() && choice.has("options") && choice.get("options").isArray()) {
                            for (JsonNode nested : choice.get("options")) {
                                String val = extractModelIdFromNode(nested);
                                if (val != null) {
                                    found.add(val);
                                }
                            }
                        } else {
                            String val = extractModelIdFromNode(choice);
                            if (val != null) {
                                found.add(val);
                            }
                        }
                    }
                }
            }
        }

        return new SessionModelMetadata(current, configOptId, new ArrayList<String>(found));
    }

    static AcpDiscoveryResult discoverAcpModels(Map<String, Object> hydratedRuntime,
                                                Path workspaceDir,
                                                Path configDir,
                                                long timeoutMs) throws IOException {
        long effectiveTimeout = timeoutMs > 0L ? timeoutMs : DEFAULT_DISCOVERY_TIMEOUT_MS;
        long startMs = System.currentTimeMillis();
        final AtomicBoolean timedOut = new AtomicBoolean(false);
        final AtomicBoolean finished = new AtomicBoolean(false);
        try (final AcpChatSessionBridge bridge = new AcpChatSessionBridge()) {
            Thread watchdog = startWatchdog(bridge, effectiveTimeout, finished, timedOut);
            try {
                bridge.initializeSessionOnly(hydratedRuntime, workspaceDir, configDir);
                long elapsed = Math.max(0L, System.currentTimeMillis() - startMs);
                return new AcpDiscoveryResult(
                        bridge.getLastCurrentModelId(),
                        bridge.getLastAvailableModels(),
                        bridge.getLastAgentVersion(),
                        elapsed
                );
            } catch (IOException ex) {
                if (timedOut.get()) {
                    throw new IOException("ACP handshake timed out after " + (effectiveTimeout / 1000L) + "s", ex);
                }
                throw ex;
            } finally {
                finished.set(true);
                watchdog.interrupt();
            }
        }
    }

    static AcpConnectivityProbeResult probeAcpModelConnectivity(Map<String, Object> hydratedRuntime,
                                                                Path workspaceDir,
                                                                Path configDir,
                                                                String requestedModel,
                                                                long timeoutMs) {
        long effectiveTimeout = timeoutMs > 0L ? timeoutMs : DEFAULT_CONNECTIVITY_TIMEOUT_MS;
        long startMs = System.currentTimeMillis();
        final AtomicBoolean timedOut = new AtomicBoolean(false);
        final AtomicBoolean finished = new AtomicBoolean(false);
        String targetModel = trimToNull(requestedModel);
        if (targetModel == null && hydratedRuntime != null && hydratedRuntime.get("model") != null) {
            targetModel = trimToNull(String.valueOf(hydratedRuntime.get("model")));
        }
        try (final AcpChatSessionBridge bridge = new AcpChatSessionBridge()) {
            Thread watchdog = startWatchdog(bridge, effectiveTimeout, finished, timedOut);
            try {
                AcpChatSessionBridge.PromptTurnResult res = bridge.executePrompt(
                        hydratedRuntime,
                        workspaceDir,
                        configDir,
                        "Reply with OK only.",
                        targetModel,
                        null
                );
                long elapsed = Math.max(0L, System.currentTimeMillis() - startMs);
                String reply = res.output.trim();
                if (reply.length() > 80) {
                    reply = reply.substring(0, 80);
                }
                String resolvedModel = targetModel != null ? targetModel : bridge.getLastCurrentModelId();
                return new AcpConnectivityProbeResult(
                        true,
                        resolvedModel,
                        bridge.getLastCurrentModelId(),
                        bridge.getLastAvailableModels(),
                        reply,
                        elapsed,
                        null
                );
            } catch (Exception ex) {
                long elapsed = Math.max(0L, System.currentTimeMillis() - startMs);
                String msg = timedOut.get()
                        ? ("ACP model probe timed out after " + (effectiveTimeout / 1000L) + "s")
                        : (ex.getMessage() == null || ex.getMessage().trim().isEmpty() ? ex.getClass().getSimpleName() : ex.getMessage().trim());
                String resolvedModel = targetModel != null ? targetModel : bridge.getLastCurrentModelId();
                return new AcpConnectivityProbeResult(
                        false,
                        resolvedModel,
                        bridge.getLastCurrentModelId(),
                        bridge.getLastAvailableModels(),
                        "",
                        elapsed,
                        msg
                );
            } finally {
                finished.set(true);
                watchdog.interrupt();
            }
        }
    }

    static Map<String, Object> executeRuntimeProbeAction(Map<String, Object> entry,
                                                         String mode,
                                                         String requestedModel,
                                                         RuntimeSdkClientFactory sdkClientFactory,
                                                         AcpClientDetector acpClientDetector,
                                                         RuntimeSecretVault secretVault,
                                                         ProviderProfileRuntimeResolver profileResolver,
                                                         List<Map<String, Object>> storedInstances,
                                                         Path workspacePath,
                                                         Path configDir,
                                                         RuntimePoolRouter poolRouter) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if ("discover".equalsIgnoreCase(mode) || "models".equalsIgnoreCase(mode)) {
            out.putAll(discoverAcpRuntimeModels(
                    entry, acpClientDetector, secretVault, profileResolver, storedInstances, workspacePath, configDir, poolRouter));
        } else if ("test".equalsIgnoreCase(mode)) {
            out.putAll(testRuntimeConnectivity(
                    entry, requestedModel, sdkClientFactory, acpClientDetector, secretVault, profileResolver, storedInstances, workspacePath, configDir, poolRouter));
        } else {
            HarnessRuntimePoolRoutes.probeRuntimeEntry(
                    entry, sdkClientFactory, acpClientDetector, secretVault, profileResolver, storedInstances, poolRouter);
        }
        return out;
    }

    static Map<String, Object> discoverAcpRuntimeModels(Map<String, Object> entry,
                                                        AcpClientDetector acpClientDetector,
                                                        RuntimeSecretVault secretVault,
                                                        ProviderProfileRuntimeResolver profileResolver,
                                                        List<Map<String, Object>> storedInstances,
                                                        Path workspacePath,
                                                        Path configDir,
                                                        RuntimePoolRouter poolRouter) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        entry.put("lastProbeAt", Long.valueOf(System.currentTimeMillis()));
        String cmd = entry.get("command") == null ? null : String.valueOf(entry.get("command")).trim();
        String nameHint = entry.get("name") == null ? null : String.valueOf(entry.get("name")).trim();
        if (cmd == null || cmd.isEmpty()) {
            entry.put("health", "blocked");
            entry.put("probeMessage", "Missing ACP executable command");
            out.put("ok", Boolean.FALSE);
            out.put("error", "Missing ACP executable command");
            return out;
        }
        AcpClientDetector.CommandProbeResult cmdProbe = acpClientDetector.probeCommand(cmd, nameHint);
        if (!cmdProbe.exists) {
            entry.put("health", "blocked");
            entry.put("probeMessage", "Executable not found in PATH: " + cmd);
            out.put("ok", Boolean.FALSE);
            out.put("error", "Executable not found in PATH: " + cmd);
            return out;
        }
        entry.put("executablePath", cmdProbe.executablePath);
        if (cmdProbe.version != null) {
            entry.put("version", cmdProbe.version);
        }
        Map<String, Object> hydrated = profileResolver != null
                ? profileResolver.hydrateWithProfile(entry, secretVault, storedInstances)
                : secretVault.hydrateSecretsForInternalUse(entry, storedInstances);
        try {
            AcpDiscoveryResult disc = discoverAcpModels(hydrated, workspacePath, configDir, DEFAULT_DISCOVERY_TIMEOUT_MS);
            if (!disc.availableModels.isEmpty()) {
                entry.put("availableModels", new ArrayList<String>(disc.availableModels));
            }
            if (disc.currentModelId != null) {
                entry.put("currentModelId", disc.currentModelId);
                if (entry.get("model") == null || String.valueOf(entry.get("model")).trim().isEmpty()) {
                    entry.put("model", disc.currentModelId);
                }
                Object rawEnabled = entry.get("models");
                if (!(rawEnabled instanceof List) || ((List<?>) rawEnabled).isEmpty()) {
                    String seedModel = entry.get("model") == null ? disc.currentModelId : String.valueOf(entry.get("model")).trim();
                    if (seedModel != null && !seedModel.isEmpty()) {
                        entry.put("models", new ArrayList<String>(Collections.singletonList(seedModel)));
                    }
                }
            }
            if (disc.agentVersion != null && (entry.get("version") == null || String.valueOf(entry.get("version")).trim().isEmpty())) {
                entry.put("version", disc.agentVersion);
            }
            entry.put("health", "ready");
            entry.put("probeLatencyMs", Long.valueOf(disc.latencyMs));
            entry.put("probeMessage", !disc.availableModels.isEmpty()
                    ? ("Discovered " + disc.availableModels.size() + " model(s) (" + disc.latencyMs + "ms)")
                    : ("ACP handshake OK (" + disc.latencyMs + "ms)"));
            poolRouter.resetCircuit(String.valueOf(entry.get("id")));
            out.put("ok", Boolean.TRUE);
            out.put("availableModels", new ArrayList<String>(disc.availableModels));
            if (disc.currentModelId != null) {
                out.put("currentModelId", disc.currentModelId);
            }
            out.put("latencyMs", Long.valueOf(disc.latencyMs));
            return out;
        } catch (Exception ex) {
            String err = ex.getMessage() == null || ex.getMessage().trim().isEmpty()
                    ? ex.getClass().getSimpleName()
                    : ex.getMessage().trim();
            entry.put("health", "blocked");
            entry.put("probeMessage", err);
            out.put("ok", Boolean.FALSE);
            out.put("error", err);
            return out;
        }
    }

    static Map<String, Object> testRuntimeConnectivity(Map<String, Object> entry,
                                                       String requestedModel,
                                                       RuntimeSdkClientFactory sdkClientFactory,
                                                       AcpClientDetector acpClientDetector,
                                                       RuntimeSecretVault secretVault,
                                                       ProviderProfileRuntimeResolver profileResolver,
                                                       List<Map<String, Object>> storedInstances,
                                                       Path workspacePath,
                                                       Path configDir,
                                                       RuntimePoolRouter poolRouter) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        String type = String.valueOf(entry.get("runtimeType"));
        entry.put("lastProbeAt", Long.valueOf(System.currentTimeMillis()));
        Map<String, Object> hydrated = profileResolver != null
                ? profileResolver.hydrateWithProfile(entry, secretVault, storedInstances)
                : secretVault.hydrateSecretsForInternalUse(entry, storedInstances);

        if (HarnessRuntimeOrchestrator.RUNTIME_ACP.equals(type)) {
            String cmd = entry.get("command") == null ? null : String.valueOf(entry.get("command")).trim();
            String nameHint = entry.get("name") == null ? null : String.valueOf(entry.get("name")).trim();
            if (cmd == null || cmd.isEmpty()) {
                entry.put("health", "blocked");
                entry.put("probeMessage", "Missing ACP executable command");
                out.put("ok", Boolean.FALSE);
                out.put("error", "Missing ACP executable command");
                return out;
            }
            AcpClientDetector.CommandProbeResult cmdProbe = acpClientDetector.probeCommand(cmd, nameHint);
            if (!cmdProbe.exists) {
                entry.put("health", "blocked");
                entry.put("probeMessage", "Executable not found in PATH: " + cmd);
                out.put("ok", Boolean.FALSE);
                out.put("error", "Executable not found in PATH: " + cmd);
                return out;
            }
            entry.put("executablePath", cmdProbe.executablePath);
            if (cmdProbe.version != null) {
                entry.put("version", cmdProbe.version);
            }
            AcpConnectivityProbeResult res = probeAcpModelConnectivity(
                    hydrated, workspacePath, configDir, requestedModel, DEFAULT_CONNECTIVITY_TIMEOUT_MS);
            if (!res.availableModels.isEmpty()) {
                entry.put("availableModels", new ArrayList<String>(res.availableModels));
            }
            if (res.currentModelId != null) {
                entry.put("currentModelId", res.currentModelId);
            }
            entry.put("probeLatencyMs", Long.valueOf(res.latencyMs));
            if (res.testedModel != null) {
                entry.put("testedModel", res.testedModel);
            }
            if (res.ok) {
                entry.put("health", "ready");
                String label = res.testedModel != null ? res.testedModel : "default";
                entry.put("probeMessage", "Verified " + label + " (" + res.latencyMs + "ms)");
                poolRouter.resetCircuit(String.valueOf(entry.get("id")));
            } else {
                entry.put("health", "blocked");
                entry.put("probeMessage", res.error != null ? res.error : "ACP connectivity test failed");
            }
            out.put("ok", Boolean.valueOf(res.ok));
            if (res.testedModel != null) {
                out.put("testedModel", res.testedModel);
            }
            if (res.currentModelId != null) {
                out.put("currentModelId", res.currentModelId);
            }
            out.put("availableModels", new ArrayList<String>(res.availableModels));
            out.put("latencyMs", Long.valueOf(res.latencyMs));
            out.put("reply", res.reply);
            if (res.error != null) {
                out.put("error", res.error);
            }
            return out;
        }

        if (HarnessRuntimeOrchestrator.RUNTIME_SDK.equals(type)) {
            Map<String, Object> res = sdkClientFactory.testModelConnectivity(hydrated, requestedModel);
            entry.put("health", res.get("health"));
            entry.put("probeMessage", res.get("probeMessage"));
            if (res.get("latencyMs") != null) {
                entry.put("probeLatencyMs", res.get("latencyMs"));
            }
            if (res.get("testedModel") != null) {
                entry.put("testedModel", res.get("testedModel"));
            }
            if (Boolean.TRUE.equals(res.get("ok"))) {
                poolRouter.resetCircuit(String.valueOf(entry.get("id")));
            }
            return res;
        }

        long t0 = System.currentTimeMillis();
        HarnessRuntimePoolRoutes.probeRuntimeEntry(
                entry, sdkClientFactory, acpClientDetector, secretVault, profileResolver, storedInstances, poolRouter);
        long ms = Math.max(0L, System.currentTimeMillis() - t0);
        boolean ok = "ready".equals(entry.get("health"));
        entry.put("probeLatencyMs", Long.valueOf(ms));
        out.put("ok", Boolean.valueOf(ok));
        out.put("latencyMs", Long.valueOf(ms));
        if (!ok && entry.get("probeMessage") != null) {
            out.put("error", String.valueOf(entry.get("probeMessage")));
        }
        return out;
    }

    static String[] resolveProviderCredentialsForFetch(ObjectNode params,
                                                       HarnessRuntimeOrchestrator orchestrator,
                                                       CodeCommandOptions currentOptions) {
        return resolveProviderCredentialsForFetch(params, null, orchestrator, currentOptions);
    }

    static String[] resolveProviderCredentialsForFetch(ObjectNode params,
                                                       CliProviderConfigManager configManager,
                                                       HarnessRuntimeOrchestrator orchestrator,
                                                       CodeCommandOptions currentOptions) {
        String profileName = params == null ? null : trimToNull(CliJson.getString(params, "profileName"));
        String providerRaw = params == null ? null : trimToNull(CliJson.getString(params, "provider"));
        String rawBaseUrl = params == null ? null : trimToNull(CliJson.getString(params, "baseUrl"));
        String apiKey = params == null ? null : trimToNull(CliJson.getString(params, "apiKey"));
        boolean explicitBaseUrl = rawBaseUrl != null;
        boolean profileMatched = false;
        if (profileName != null) {
            CliProviderProfile prof = lookupProfile(profileName, configManager, orchestrator);
            if (prof != null) {
                profileMatched = true;
                if (providerRaw == null) providerRaw = trimToNull(prof.getProvider());
                if (rawBaseUrl == null) rawBaseUrl = trimToNull(prof.getBaseUrl());
                if (apiKey == null) apiKey = trimToNull(prof.getApiKey());
            }
        }
        if (currentOptions != null) {
            String currentBase = trimToNull(currentOptions.getBaseUrl());
            if (rawBaseUrl == null) rawBaseUrl = currentBase;
            boolean sameEndpoint = !explicitBaseUrl
                    || (currentBase != null && currentBase.equalsIgnoreCase(rawBaseUrl));
            if (apiKey == null && !profileMatched && sameEndpoint) {
                apiKey = trimToNull(currentOptions.getApiKey());
            }
            if (providerRaw == null && currentOptions.getProvider() != null) {
                providerRaw = trimToNull(currentOptions.getProvider().getPlatform());
            }
        }
        return new String[]{providerRaw, rawBaseUrl, apiKey};
    }

    static Map<String, Object> probeConfiguredProviderModel(ObjectNode params,
                                                            HarnessRuntimeOrchestrator orchestrator,
                                                            CodeCommandOptions currentOptions) {
        return probeConfiguredProviderModel(params, null, orchestrator, currentOptions);
    }

    static Map<String, Object> probeConfiguredProviderModel(ObjectNode params,
                                                            CliProviderConfigManager configManager,
                                                            HarnessRuntimeOrchestrator orchestrator,
                                                            CodeCommandOptions currentOptions) {
        String profileName = params == null ? null : trimToNull(CliJson.getString(params, "profileName"));
        String providerRaw = params == null ? null : trimToNull(CliJson.getString(params, "provider"));
        String protocolRaw = params == null ? null : trimToNull(CliJson.getString(params, "protocol"));
        String rawBaseUrl = params == null ? null : trimToNull(CliJson.getString(params, "baseUrl"));
        String apiKey = params == null ? null : trimToNull(CliJson.getString(params, "apiKey"));
        String model = params == null ? null : trimToNull(CliJson.getString(params, "model"));
        boolean explicitBaseUrl = rawBaseUrl != null;
        boolean profileMatched = false;
        if (profileName != null) {
            CliProviderProfile prof = lookupProfile(profileName, configManager, orchestrator);
            if (prof != null) {
                profileMatched = true;
                if (providerRaw == null) providerRaw = trimToNull(prof.getProvider());
                if (protocolRaw == null) protocolRaw = trimToNull(prof.getProtocol());
                if (rawBaseUrl == null) rawBaseUrl = trimToNull(prof.getBaseUrl());
                if (apiKey == null) apiKey = trimToNull(prof.getApiKey());
                if (model == null) model = trimToNull(prof.getModel());
            }
        }
        if (currentOptions != null) {
            String currentBase = trimToNull(currentOptions.getBaseUrl());
            if (rawBaseUrl == null) rawBaseUrl = currentBase;
            boolean sameEndpoint = !explicitBaseUrl
                    || (currentBase != null && currentBase.equalsIgnoreCase(rawBaseUrl));
            if (apiKey == null && !profileMatched && sameEndpoint) {
                apiKey = trimToNull(currentOptions.getApiKey());
            }
            if (providerRaw == null && currentOptions.getProvider() != null) {
                providerRaw = trimToNull(currentOptions.getProvider().getPlatform());
            }
            if (protocolRaw == null && currentOptions.getProtocol() != null) {
                protocolRaw = trimToNull(currentOptions.getProtocol().getValue());
            }
            if (model == null) model = trimToNull(currentOptions.getModel());
        }
        Map<String, Object> hydrated = new LinkedHashMap<String, Object>();
        if (providerRaw != null) hydrated.put("providerId", providerRaw);
        if (protocolRaw != null) hydrated.put("protocol", protocolRaw);
        if (rawBaseUrl != null) hydrated.put("baseUrl", rawBaseUrl);
        if (apiKey != null) hydrated.put("apiKey", apiKey);
        if (model != null) hydrated.put("model", model);
        RuntimeSdkClientFactory factory = orchestrator != null
                ? orchestrator.getSdkClientFactory()
                : new RuntimeSdkClientFactory();
        return factory.testModelConnectivity(hydrated, model);
    }

    private static CliProviderProfile lookupProfile(String profileName,
                                                    CliProviderConfigManager configManager,
                                                    HarnessRuntimeOrchestrator orchestrator) {
        if (configManager != null) {
            CliProvidersConfig cfg = configManager.loadProvidersConfig();
            String key = PromptAttachmentSupport.resolveExistingProfileKey(cfg, profileName);
            if (key != null && cfg.getProfiles() != null) {
                return cfg.getProfiles().get(key);
            }
        }
        return orchestrator != null ? orchestrator.getProfileResolver().findProfile(profileName) : null;
    }

    private static Thread startWatchdog(final AcpChatSessionBridge bridge,
                                        final long timeoutMs,
                                        final AtomicBoolean finished,
                                        final AtomicBoolean timedOut) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(timeoutMs);
                    if (!finished.get()) {
                        timedOut.set(true);
                        bridge.close();
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }, "ai4j-acp-probe-watchdog");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static String extractModelIdFromNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isTextual()) {
            return trimToNull(node.asText(null));
        }
        if (node.isObject()) {
            return firstNonBlank(
                    trimToNull(node.path("modelId").asText(null)),
                    firstNonBlank(
                            trimToNull(node.path("value").asText(null)),
                            trimToNull(node.path("id").asText(null))
                    )
            );
        }
        return null;
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null ? a : b;
    }
}

package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.peer.A2aPayloadIntegrityGuard;
import io.github.lnyocly.ai4j.plugin.easytier.EasyTierConfig;
import io.github.lnyocly.ai4j.plugin.easytier.EasyTierInstaller;
import io.github.lnyocly.ai4j.plugin.easytier.EasyTierMeshService;
import io.github.lnyocly.ai4j.plugin.easytier.EasyTierPeerInfo;
import io.github.lnyocly.ai4j.plugin.easytier.EasyTierStatus;

import java.io.Closeable;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Authorized HTTP route handler for {@code /api/mesh/*} (routed after {@code /api} prefix stripping
 * and Bearer token authorization in {@link Ai4jHttpDaemonServer}).
 */
final class HarnessMeshRoutes implements Closeable {

    static final String PATH_STATUS = "/mesh/status";
    static final String PATH_TOGGLE = "/mesh/toggle";
    static final String PATH_INSTALL = "/mesh/install";
    static final String PATH_PEERS = "/mesh/peers";
    static final String PATH_A2A_ROUTE_POLICY = "/mesh/a2a/route-policy";
    static final String ERROR_DIRECT_A2A_EXPOSURE_FORBIDDEN = "DIRECT_A2A_EXPOSURE_FORBIDDEN";

    static final class Response {
        final int status;
        final String statusText;
        final Map<String, Object> payload;

        Response(int status, String statusText, Map<String, Object> payload) {
            this.status = status;
            this.statusText = statusText;
            this.payload = payload;
        }
    }

    private final EasyTierMeshService meshService;

    HarnessMeshRoutes(Map<String, String> env) {
        final Map<String, String> effectiveEnv = env == null
                ? Collections.<String, String>emptyMap()
                : new LinkedHashMap<String, String>(env);
        EasyTierConfig initialConfig = EasyTierConfig.fromEnv(effectiveEnv);
        this.meshService = new EasyTierMeshService(
                null,
                new Function<String, String>() {
                    @Override
                    public String apply(String key) {
                        if (key == null) {
                            return null;
                        }
                        if (effectiveEnv.containsKey(key)) {
                            return effectiveEnv.get(key);
                        }
                        return System.getenv(key);
                    }
                },
                initialConfig);
    }

    HarnessMeshRoutes(EasyTierMeshService meshService) {
        if (meshService == null) {
            throw new IllegalArgumentException("meshService must not be null");
        }
        this.meshService = meshService;
    }

    EasyTierMeshService getMeshService() {
        return meshService;
    }

    Response handleHttp(String method, String path, ObjectNode body) {
        String normalizedMethod = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
        if (PATH_STATUS.equals(path)) {
            if (!"GET".equals(normalizedMethod)) {
                return error(405, "Method Not Allowed", "Method " + normalizedMethod + " not allowed for " + path);
            }
            EasyTierStatus status = meshService.status();
            return new Response(200, "OK", buildStatusResponse(status));
        }
        if (PATH_PEERS.equals(path)) {
            if (!"GET".equals(normalizedMethod)) {
                return error(405, "Method Not Allowed", "Method " + normalizedMethod + " not allowed for " + path);
            }
            EasyTierStatus status = meshService.status();
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("ok", Boolean.TRUE);
            payload.put("state", status.getState().name());
            payload.put("installed", Boolean.valueOf(status.isInstalled()));
            payload.put("enabled", Boolean.valueOf(status.isEnabled()));
            List<Map<String, Object>> peers = new ArrayList<Map<String, Object>>(status.getPeers().size());
            for (EasyTierPeerInfo peer : status.getPeers()) {
                peers.add(peer.toMap());
            }
            payload.put("peers", peers);
            return new Response(200, "OK", payload);
        }
        if (PATH_TOGGLE.equals(path)) {
            if (!"POST".equals(normalizedMethod)) {
                return error(405, "Method Not Allowed", "Method " + normalizedMethod + " not allowed for " + path);
            }
            return handleToggle(body);
        }
        if (PATH_INSTALL.equals(path)) {
            if (!"POST".equals(normalizedMethod)) {
                return error(405, "Method Not Allowed", "Method " + normalizedMethod + " not allowed for " + path);
            }
            return handleInstall(body);
        }
        if (PATH_A2A_ROUTE_POLICY.equals(path)) {
            if (!"GET".equals(normalizedMethod) && !"POST".equals(normalizedMethod)) {
                return error(405, "Method Not Allowed", "Method " + normalizedMethod + " not allowed for " + path);
            }
            return handleA2aRoutePolicy(body);
        }
        return error(404, "Not Found", "Unknown mesh route: " + normalizedMethod + " " + path);
    }

    private Response handleA2aRoutePolicy(ObjectNode body) {
        EasyTierStatus status = meshService.status();
        String targetUrl = body == null ? null : CliJson.getString(body, "targetUrl");
        boolean meshRunning = status.isEnabled() && "RUNNING".equalsIgnoreCase(status.getState().name());
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("localBindHost", "127.0.0.1");
        out.put("loopbackOnly", Boolean.TRUE);
        out.put("crossMachineTransports", java.util.Arrays.asList("hub:/peers/a2a/*", "mesh:easytier"));
        out.put("meshActive", Boolean.valueOf(meshRunning));
        if (targetUrl != null && !targetUrl.trim().isEmpty()) {
            boolean allowed = validateCrossMachineA2aTarget(targetUrl.trim(), status);
            if (!allowed) {
                Map<String, Object> denied = new LinkedHashMap<String, Object>();
                denied.put("ok", Boolean.FALSE);
                denied.put("errorCode", ERROR_DIRECT_A2A_EXPOSURE_FORBIDDEN);
                denied.put("error", "Cross-machine A2A target must use 127.0.0.1, Hub /peers/a2a/*, or an active EasyTier mesh peer");
                return new Response(403, "Forbidden", denied);
            }
            out.put("targetAllowed", Boolean.TRUE);
        }
        return new Response(200, "OK", out);
    }

    static boolean validateCrossMachineA2aTarget(String rawUrl, EasyTierStatus status) {
        try {
            URI uri = new URI(rawUrl);
            String host = uri.getHost();
            String path = uri.getPath() == null ? "" : uri.getPath();
            if (A2aPayloadIntegrityGuard.isLoopbackHost(host)) {
                return true;
            }
            if (path.contains("/peers/a2a/") || path.contains("/api/harness/a2a/")) {
                return true;
            }
            if (status != null && status.isEnabled() && host != null) {
                for (EasyTierPeerInfo peer : status.getPeers()) {
                    if (peer != null && host.equals(peer.getIpv4())) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception ex) {
            return false;
        }
    }

    private Response handleToggle(ObjectNode body) {
        if (containsPlaintextSecretField(body)) {
            return error(400, "Bad Request",
                    "Plaintext networkSecret is rejected; specify networkSecretEnvRef instead.");
        }
        Boolean requestedEnabled = readOptionalBoolean(body, "enabled");
        boolean targetEnabled;
        if (requestedEnabled != null) {
            targetEnabled = requestedEnabled.booleanValue();
        } else {
            EasyTierStatus current = meshService.status();
            targetEnabled = !current.isEnabled();
        }

        if (!targetEnabled) {
            EasyTierStatus stopped = meshService.stop();
            return new Response(200, "OK", buildStatusResponse(stopped));
        }

        EasyTierConfig nextConfig;
        try {
            nextConfig = buildConfigFromRequest(meshService.currentConfig(), body);
            nextConfig.validate();
        } catch (IllegalArgumentException ex) {
            return error(400, "Bad Request", ex.getMessage());
        }

        EasyTierStatus started = meshService.start(nextConfig);
        return new Response(200, "OK", buildStatusResponse(started));
    }

    private Response handleInstall(ObjectNode body) {
        String downloadUrl = body == null ? null : CliJson.getString(body, "downloadUrl");
        String mirrorPrefix = body == null ? null : CliJson.getString(body, "mirrorPrefix");
        if ((downloadUrl == null || downloadUrl.trim().isEmpty()) && System.getenv("AI4J_EASYTIER_DOWNLOAD_URL") != null) {
            downloadUrl = System.getenv("AI4J_EASYTIER_DOWNLOAD_URL");
        }
        try {
            EasyTierInstaller.InstallResult installed = EasyTierInstaller.installLatest(
                    EasyTierInstaller.defaultInstallDir(), downloadUrl, mirrorPrefix);
            EasyTierStatus status = meshService.status();
            Map<String, Object> payload = buildStatusResponse(status);
            payload.put("installedVersion", installed.getVersion());
            payload.put("installDir", installed.getInstallDir().toString());
            return new Response(200, "OK", payload);
        } catch (Exception ex) {
            String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            return error(502, "Bad Gateway", "Failed to install EasyTier: " + msg);
        }
    }

    private Map<String, Object> buildStatusResponse(EasyTierStatus status) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("ok", Boolean.TRUE);
        payload.putAll(status.toMap());
        payload.put("config", meshService.currentConfig().toRedactedMap(status.isSecretConfigured()));
        return payload;
    }

    private static EasyTierConfig buildConfigFromRequest(EasyTierConfig base, ObjectNode body) {
        EasyTierConfig.Builder builder = base == null ? EasyTierConfig.builder() : base.toBuilder();
        ObjectNode cfgNode = extractConfigNode(body);
        if (cfgNode == null) {
            return builder.build();
        }
        if (hasKey(cfgNode, "coreBinaryPath")) {
            builder.coreBinaryPath(CliJson.getString(cfgNode, "coreBinaryPath"));
        }
        if (hasKey(cfgNode, "cliBinaryPath")) {
            builder.cliBinaryPath(CliJson.getString(cfgNode, "cliBinaryPath"));
        }
        if (hasKey(cfgNode, "networkName")) {
            builder.networkName(CliJson.getString(cfgNode, "networkName"));
        }
        if (hasKey(cfgNode, "networkSecretEnvRef")) {
            builder.networkSecretEnvRef(CliJson.getString(cfgNode, "networkSecretEnvRef"));
        }
        if (hasKey(cfgNode, "virtualIpv4")) {
            builder.virtualIpv4(CliJson.getString(cfgNode, "virtualIpv4"));
        }
        if (hasKey(cfgNode, "hostname")) {
            builder.hostname(CliJson.getString(cfgNode, "hostname"));
        }
        if (hasKey(cfgNode, "rpcPortal")) {
            builder.rpcPortal(CliJson.getString(cfgNode, "rpcPortal"));
        }
        if (hasKey(cfgNode, "peers")) {
            builder.peers(readStringList(cfgNode.get("peers")));
        }
        if (hasKey(cfgNode, "extraArgs")) {
            builder.extraArgs(readStringList(cfgNode.get("extraArgs")));
        }
        Long probeTimeout = readOptionalLong(cfgNode, "healthProbeTimeoutMs");
        if (probeTimeout != null) {
            builder.healthProbeTimeoutMs(probeTimeout.longValue());
        }
        Long stopTimeout = readOptionalLong(cfgNode, "stopTimeoutMs");
        if (stopTimeout != null) {
            builder.stopTimeoutMs(stopTimeout.longValue());
        }
        Integer maxRestarts = readOptionalInt(cfgNode, "maxRestartAttempts");
        if (maxRestarts != null) {
            builder.maxRestartAttempts(maxRestarts.intValue());
        }
        return builder.build();
    }

    private static ObjectNode extractConfigNode(ObjectNode body) {
        if (body == null) {
            return null;
        }
        JsonNode nested = body.get("config");
        if (nested != null && nested.isObject()) {
            return (ObjectNode) nested;
        }
        return body;
    }

    private static boolean containsPlaintextSecretField(ObjectNode body) {
        if (body == null) {
            return false;
        }
        if (hasNonNullField(body, "networkSecret") || hasNonNullField(body, "secret")) {
            return true;
        }
        JsonNode nested = body.get("config");
        if (nested != null && nested.isObject()) {
            ObjectNode cfg = (ObjectNode) nested;
            return hasNonNullField(cfg, "networkSecret") || hasNonNullField(cfg, "secret");
        }
        return false;
    }

    private static boolean hasNonNullField(ObjectNode node, String field) {
        return node.has(field) && !node.get(field).isNull() && !node.get(field).asText("").trim().isEmpty();
    }

    private static boolean hasKey(ObjectNode node, String key) {
        return node != null && node.has(key);
    }

    private static Boolean readOptionalBoolean(ObjectNode node, String key) {
        if (node == null || !node.has(key) || node.get(key).isNull()) {
            return null;
        }
        JsonNode child = node.get(key);
        if (child.isBoolean()) {
            return Boolean.valueOf(child.asBoolean());
        }
        if (child.isTextual()) {
            String text = child.asText().trim().toLowerCase(Locale.ROOT);
            if ("true".equals(text) || "on".equals(text) || "1".equals(text)) {
                return Boolean.TRUE;
            }
            if ("false".equals(text) || "off".equals(text) || "0".equals(text)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    private static Long readOptionalLong(ObjectNode node, String key) {
        if (node == null || !node.has(key) || node.get(key).isNull()) {
            return null;
        }
        JsonNode child = node.get(key);
        if (child.isNumber()) {
            return Long.valueOf(child.asLong());
        }
        return null;
    }

    private static Integer readOptionalInt(ObjectNode node, String key) {
        if (node == null || !node.has(key) || node.get(key).isNull()) {
            return null;
        }
        JsonNode child = node.get(key);
        if (child.isNumber()) {
            return Integer.valueOf(child.asInt());
        }
        return null;
    }

    private static List<String> readStringList(JsonNode node) {
        if (node == null || node.isNull()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                if (item != null && !item.isNull()) {
                    String value = item.asText().trim();
                    if (!value.isEmpty()) {
                        out.add(value);
                    }
                }
            }
        } else if (node.isTextual()) {
            String[] split = node.asText().split(",");
            for (String item : split) {
                String value = item.trim();
                if (!value.isEmpty()) {
                    out.add(value);
                }
            }
        }
        return out;
    }

    private static Response error(int status, String statusText, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.FALSE);
        out.put("error", message == null ? statusText : message);
        return new Response(status, statusText, out);
    }

    @Override
    public void close() {
        meshService.close();
    }
}

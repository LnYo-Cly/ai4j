package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.cli.CliProtocol;
import io.github.lnyocly.ai4j.cli.CliUiMode;
import io.github.lnyocly.ai4j.cli.command.CodeCommandOptions;
import io.github.lnyocly.ai4j.cli.factory.DefaultCodingCliAgentFactory;
import io.github.lnyocly.ai4j.service.PlatformType;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Per-instance {@link AgentModelClient} resolver and cache for multi-account {@code ai4j-sdk}
 * runtime instances (DEF-POOL-01).
 *
 * <p>Guarantees strict credential and endpoint isolation: custom {@code ai4j-sdk} runtimes build
 * their own {@link AgentModelClient} backed by their own {@code providerId}, {@code protocol},
 * {@code baseUrl}, {@code model}, and decrypted {@code apiKey}/{@code token}, instead of sharing
 * the host session's global {@code modelClientSupplier}.</p>
 */
public final class RuntimeSdkClientFactory {

    private static final int PROBE_CONNECT_TIMEOUT_MS = 1500;
    private static final int DEFAULT_MAX_STEPS = 24;

    private static final class ExposedCliAgentFactory extends DefaultCodingCliAgentFactory {
        protected AgentModelClient buildClient(CodeCommandOptions options, CliProtocol protocol) {
            return super.createModelClient(options, protocol);
        }
    }

    private final ExposedCliAgentFactory innerFactory = new ExposedCliAgentFactory();
    private final ConcurrentHashMap<String, AgentModelClient> clientCache =
            new ConcurrentHashMap<String, AgentModelClient>();
    private final ConcurrentHashMap<String, String> activeKeyByRuntimeId =
            new ConcurrentHashMap<String, String>();

    public AgentModelClient resolveModelClient(Map<String, Object> hydratedRuntime,
                                               Supplier<AgentModelClient> fallbackSupplier) {
        if (hydratedRuntime == null) {
            return fallbackSupplier == null ? null : fallbackSupplier.get();
        }
        String id = safeTrim(hydratedRuntime.get("id"));
        String profileName = firstNonBlank(safeTrim(hydratedRuntime.get("profileName")), safeTrim(hydratedRuntime.get("providerProfile")));
        if (profileName != null && Boolean.TRUE.equals(hydratedRuntime.get("profileMissing"))) {
            throw new IllegalStateException("Referenced ProviderProfile '" + profileName + "' not found in providers.json");
        }
        String apiKey = firstNonBlank(safeTrim(hydratedRuntime.get("apiKey")), safeTrim(hydratedRuntime.get("token")));
        String baseUrl = safeTrim(hydratedRuntime.get("baseUrl"));
        String providerId = safeTrim(hydratedRuntime.get("providerId"));
        if ("sdk-default".equals(id) || (profileName == null && apiKey == null && baseUrl == null && providerId == null)) {
            return fallbackSupplier == null ? null : fallbackSupplier.get();
        }

        PlatformType provider = resolveProvider(providerId);
        String protocolStr = safeTrim(hydratedRuntime.get("protocol"));
        CliProtocol protocol = resolveProtocol(protocolStr, provider, baseUrl);
        String model = firstNonBlank(safeTrim(hydratedRuntime.get("model")), "gpt-4o-mini");

        String runtimeKeyId = id != null ? id : "anonymous";
        String cacheKey = runtimeKeyId
                + "|" + provider.getPlatform()
                + "|" + protocol.getValue()
                + "|" + nullToEmpty(baseUrl)
                + "|" + model
                + "|" + sha256Hex(apiKey);

        AgentModelClient cached = clientCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        CodeCommandOptions options = new CodeCommandOptions(
                false,
                CliUiMode.CLI,
                provider,
                protocol,
                model,
                apiKey,
                baseUrl,
                ".",
                null,
                null,
                null,
                null,
                DEFAULT_MAX_STEPS,
                null,
                null,
                null,
                null,
                false,
                false
        );
        AgentModelClient built = innerFactory.buildClient(options, protocol);
        String previousKey = activeKeyByRuntimeId.put(runtimeKeyId, cacheKey);
        if (previousKey != null && !previousKey.equals(cacheKey)) {
            clientCache.remove(previousKey);
        }
        AgentModelClient existing = clientCache.putIfAbsent(cacheKey, built);
        return existing != null ? existing : built;
    }

    public void invalidate(String runtimeId) {
        String id = safeTrim(runtimeId);
        if (id == null) {
            return;
        }
        String prev = activeKeyByRuntimeId.remove(id);
        if (prev != null) {
            clientCache.remove(prev);
        }
        String prefix = id + "|";
        Iterator<String> it = clientCache.keySet().iterator();
        while (it.hasNext()) {
            if (it.next().startsWith(prefix)) {
                it.remove();
            }
        }
    }

    public void clear() {
        activeKeyByRuntimeId.clear();
        clientCache.clear();
    }

    public Map<String, Object> probeSdkRuntime(Map<String, Object> hydratedRuntime) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (hydratedRuntime == null) {
            out.put("health", "ready");
            out.put("probeMessage", "Built-in ai4j-sdk runtime ready");
            return out;
        }
        String id = safeTrim(hydratedRuntime.get("id"));
        if ("sdk-default".equals(id)) {
            out.put("health", "ready");
            out.put("probeMessage", "Built-in ai4j-sdk runtime ready");
            return out;
        }
        String profileName = firstNonBlank(safeTrim(hydratedRuntime.get("profileName")), safeTrim(hydratedRuntime.get("providerProfile")));
        if (profileName != null && Boolean.TRUE.equals(hydratedRuntime.get("profileMissing"))) {
            out.put("health", "blocked");
            out.put("probeMessage", "Referenced ProviderProfile '" + profileName + "' not found in providers.json");
            return out;
        }

        String apiKey = firstNonBlank(safeTrim(hydratedRuntime.get("apiKey")), safeTrim(hydratedRuntime.get("token")));
        boolean hasConfiguredSecret = apiKey != null
                || Boolean.TRUE.equals(hydratedRuntime.get("apiKeyConfigured"))
                || safeTrim(hydratedRuntime.get("apiKeyRef")) != null
                || safeTrim(hydratedRuntime.get("tokenRef")) != null;
        String baseUrl = safeTrim(hydratedRuntime.get("baseUrl"));
        String providerId = safeTrim(hydratedRuntime.get("providerId"));
        String protocolStr = safeTrim(hydratedRuntime.get("protocol"));
        PlatformType provider = resolveProvider(providerId);
        CliProtocol protocol = resolveProtocol(protocolStr, provider, baseUrl);

        if (baseUrl != null) {
            URI uri;
            try {
                uri = URI.create(baseUrl);
            } catch (IllegalArgumentException ex) {
                out.put("health", "blocked");
                out.put("probeMessage", redactSecrets("Invalid baseUrl syntax", apiKey));
                return out;
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            if ((!"http".equals(scheme) && !"https".equals(scheme)) || host == null || host.trim().isEmpty()) {
                out.put("health", "blocked");
                out.put("probeMessage", "baseUrl must be a valid http:// or https:// URL");
                return out;
            }
            if (isLoopbackHost(host)) {
                int port = uri.getPort() > 0 ? uri.getPort() : ("https".equals(scheme) ? 443 : 80);
                if (!isTcpReachable(host, port, PROBE_CONNECT_TIMEOUT_MS)) {
                    out.put("health", "partial");
                    out.put("probeMessage", "Local endpoint " + host + ":" + port + " is not reachable yet");
                    return out;
                }
                if (!hasConfiguredSecret && provider != PlatformType.OLLAMA) {
                    out.put("health", "partial");
                    out.put("probeMessage", "Local endpoint " + host + ":" + port + " reachable, but apiKey is not configured");
                    return out;
                }
                out.put("health", "ready");
                out.put("probeMessage", "ai4j-sdk runtime ready (" + provider.getPlatform()
                        + "/" + protocol.getValue() + " via " + host + ":" + port + ")");
                return out;
            }
            if (!hasConfiguredSecret && provider != PlatformType.OLLAMA) {
                out.put("health", "partial");
                out.put("probeMessage", "Endpoint configured (" + provider.getPlatform() + "), awaiting apiKey");
                return out;
            }
            out.put("health", "ready");
            out.put("probeMessage", "ai4j-sdk runtime configured (" + provider.getPlatform()
                    + "/" + protocol.getValue() + " via " + host + ")");
            return out;
        }

        if (hasConfiguredSecret || provider == PlatformType.OLLAMA) {
            out.put("health", "ready");
            out.put("probeMessage", "ai4j-sdk runtime configured (" + provider.getPlatform()
                    + "/" + protocol.getValue() + ")");
            return out;
        }

        if (providerId != null) {
            out.put("health", "partial");
            out.put("probeMessage", "Provider " + provider.getPlatform() + " configured without apiKey");
            return out;
        }

        out.put("health", "ready");
        out.put("probeMessage", "ai4j-sdk runtime ready (inherits active session client)");
        return out;
    }

    public Map<String, Object> testModelConnectivity(Map<String, Object> hydratedRuntime, String requestedModel) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        long startMs = System.currentTimeMillis();
        String apiKey = hydratedRuntime == null ? null
                : firstNonBlank(safeTrim(hydratedRuntime.get("apiKey")), safeTrim(hydratedRuntime.get("token")));
        String baseUrl = hydratedRuntime == null ? null : safeTrim(hydratedRuntime.get("baseUrl"));
        String providerId = hydratedRuntime == null ? null : safeTrim(hydratedRuntime.get("providerId"));
        String protocolStr = hydratedRuntime == null ? null : safeTrim(hydratedRuntime.get("protocol"));
        String model = firstNonBlank(safeTrim(requestedModel), hydratedRuntime == null ? null : safeTrim(hydratedRuntime.get("model")));

        if (model == null) {
            out.put("ok", Boolean.FALSE);
            out.put("health", "blocked");
            out.put("latencyMs", Long.valueOf(0L));
            out.put("error", "Model ID is required for connectivity test");
            out.put("probeMessage", "Model ID is required for connectivity test");
            return out;
        }
        PlatformType provider = resolveProvider(providerId);
        CliProtocol protocol = resolveProtocol(protocolStr, provider, baseUrl);
        if (apiKey == null && provider != PlatformType.OLLAMA) {
            out.put("ok", Boolean.FALSE);
            out.put("health", "partial");
            out.put("testedModel", model);
            out.put("latencyMs", Long.valueOf(0L));
            out.put("error", "API key is not configured for " + provider.getPlatform());
            out.put("probeMessage", "API key is not configured for " + provider.getPlatform());
            return out;
        }

        try {
            CodeCommandOptions options = new CodeCommandOptions(
                    false,
                    CliUiMode.CLI,
                    provider,
                    protocol,
                    model,
                    apiKey,
                    baseUrl,
                    ".",
                    null,
                    null,
                    null,
                    null,
                    1,
                    null,
                    null,
                    null,
                    null,
                    false,
                    false
            );
            AgentModelClient client = innerFactory.buildClient(options, protocol);
            Map<String, Object> userMsg = new LinkedHashMap<String, Object>();
            userMsg.put("type", "message");
            userMsg.put("role", "user");
            userMsg.put("content", "Reply with OK only.");
            AgentPrompt prompt = AgentPrompt.builder()
                    .model(model)
                    .items(Collections.<Object>singletonList(userMsg))
                    .tools(Collections.emptyList())
                    .maxOutputTokens(Integer.valueOf(16))
                    .stream(Boolean.FALSE)
                    .build();
            AgentModelResult res = client.create(prompt);
            long latencyMs = Math.max(0L, System.currentTimeMillis() - startMs);
            String reply = res == null || res.getOutputText() == null ? "" : res.getOutputText().trim();
            if (reply.length() > 80) {
                reply = reply.substring(0, 80);
            }
            out.put("ok", Boolean.TRUE);
            out.put("health", "ready");
            out.put("testedModel", model);
            out.put("model", model);
            out.put("latencyMs", Long.valueOf(latencyMs));
            out.put("reply", reply);
            out.put("probeMessage", "Verified " + model + " (" + latencyMs + "ms)");
            return out;
        } catch (Exception ex) {
            long latencyMs = Math.max(0L, System.currentTimeMillis() - startMs);
            String rawMsg = ex.getMessage() == null || ex.getMessage().trim().isEmpty()
                    ? ex.getClass().getSimpleName()
                    : ex.getMessage().trim();
            String safeErr = redactSecrets(rawMsg, apiKey);
            out.put("ok", Boolean.FALSE);
            out.put("health", "blocked");
            out.put("testedModel", model);
            out.put("model", model);
            out.put("latencyMs", Long.valueOf(latencyMs));
            out.put("error", safeErr);
            out.put("probeMessage", safeErr);
            return out;
        }
    }

    private static PlatformType resolveProvider(String providerId) {
        if (providerId == null) {
            return PlatformType.OPENAI;
        }
        try {
            return PlatformType.fromPlatform(providerId);
        } catch (IllegalArgumentException ignored) {
            return PlatformType.OPENAI;
        }
    }

    static CliProtocol resolveProtocol(String protocolStr, PlatformType provider, String baseUrl) {
        CliProtocol fallback = CliProtocol.defaultProtocol(provider, baseUrl);
        if (protocolStr == null) {
            return fallback;
        }
        String normalized = protocolStr.trim().toLowerCase(Locale.ROOT);
        if ("chat_completions".equals(normalized) || "chat-completions".equals(normalized) || "openai_chat".equals(normalized)) {
            normalized = "chat";
        }
        try {
            CliProtocol configured = CliProtocol.resolveConfigured(normalized, provider, baseUrl);
            return configured != null && configured.isSupportedBy(provider) ? configured : fallback;
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    private static boolean isLoopbackHost(String host) {
        String lower = host.trim().toLowerCase(Locale.ROOT);
        return "localhost".equals(lower)
                || "127.0.0.1".equals(lower)
                || "::1".equals(lower)
                || "[::1]".equals(lower);
    }

    private static boolean isTcpReachable(String host, int port, int timeoutMs) {
        Socket socket = null;
        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (IOException | RuntimeException ignored) {
            return false;
        } finally {
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static String redactSecrets(String message, String secret) {
        String text = message == null ? "" : message;
        if (secret != null && !secret.isEmpty() && text.contains(secret)) {
            text = text.replace(secret, "[REDACTED]");
        }
        return text;
    }

    private static String sha256Hex(String value) {
        if (value == null || value.isEmpty()) {
            return "none";
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (int i = 0; i < digest.length; i++) {
                int b = digest[i] & 0xFF;
                if (b < 16) {
                    sb.append('0');
                }
                sb.append(Integer.toHexString(b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            return Integer.toHexString(value.hashCode());
        }
    }

    private static String safeTrim(Object raw) {
        if (raw == null) {
            return null;
        }
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null ? a : b;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}

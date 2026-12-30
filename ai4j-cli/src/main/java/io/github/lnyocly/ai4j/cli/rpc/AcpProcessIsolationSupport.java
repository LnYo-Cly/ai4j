package io.github.lnyocly.ai4j.cli.rpc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Per-account environment and configuration directory isolation for external ACP subprocesses
 * (DEF-POOL-02).
 *
 * <p>Prevents multi-account ACP CLIs ({@code claude}, {@code codex}, {@code gemini}, etc.) from
 * cross-contaminating host {@code HOME} credentials, inherited provider API keys, or MCP server
 * attachments.</p>
 */
public final class AcpProcessIsolationSupport {

    static final String MODE_ISOLATED = "isolated";
    static final String MODE_SHARED = "shared";

    private static final List<String> PROFILE_SUBDIRS = Collections.unmodifiableList(Arrays.asList(
            "home", "claude", "codex", "gemini", "xdg-config", "xdg-cache"
    ));

    private static final List<String> CONFLICTING_PROVIDER_ENV_KEYS = Collections.unmodifiableList(Arrays.asList(
            "ANTHROPIC_API_KEY",
            "ANTHROPIC_AUTH_TOKEN",
            "OPENAI_API_KEY",
            "GEMINI_API_KEY",
            "GOOGLE_API_KEY",
            "ANTHROPIC_BASE_URL",
            "ANTHROPIC_MODEL",
            "OPENAI_BASE_URL",
            "KIMI_API_KEY",
            "KIMI_BASE_URL",
            "DEEPSEEK_API_KEY",
            "DEEPSEEK_BASE_URL"
    ));

    private AcpProcessIsolationSupport() {
    }

    public static final class AcpIsolationPlan {
        private final Map<String, String> injectedEnv;
        private final Set<String> clearedEnvKeys;
        private final Path profileRoot;
        private final String isolationMode;
        private final String authMode;
        private final String permissionMode;
        private final String mcpPolicy;
        private final boolean injectMcpServers;

        public AcpIsolationPlan(Map<String, String> injectedEnv,
                                Set<String> clearedEnvKeys,
                                Path profileRoot,
                                String isolationMode,
                                String authMode,
                                String permissionMode,
                                String mcpPolicy,
                                boolean injectMcpServers) {
            this.injectedEnv = Collections.unmodifiableMap(new LinkedHashMap<String, String>(injectedEnv));
            this.clearedEnvKeys = Collections.unmodifiableSet(new LinkedHashSet<String>(clearedEnvKeys));
            this.profileRoot = profileRoot;
            this.isolationMode = isolationMode;
            this.authMode = authMode;
            this.permissionMode = permissionMode;
            this.mcpPolicy = mcpPolicy;
            this.injectMcpServers = injectMcpServers;
        }

        public Map<String, String> getInjectedEnv() {
            return injectedEnv;
        }

        public Set<String> getClearedEnvKeys() {
            return clearedEnvKeys;
        }

        public Path getProfileRoot() {
            return profileRoot;
        }

        public String getIsolationMode() {
            return isolationMode;
        }

        public String getAuthMode() {
            return authMode;
        }

        public String getPermissionMode() {
            return permissionMode;
        }

        public String getMcpPolicy() {
            return mcpPolicy;
        }

        public boolean isInjectMcpServers() {
            return injectMcpServers;
        }
    }

    public static AcpIsolationPlan buildPlan(Map<String, Object> hydratedRuntime, Path configDir) {
        Map<String, Object> rt = hydratedRuntime == null
                ? Collections.<String, Object>emptyMap()
                : hydratedRuntime;

        String runtimeId = firstNonBlank(safeTrim(rt.get("id")), "acp-runtime");

        String rawIsolation = safeTrim(rt.get("isolationMode"));
        String isolationMode;
        if (MODE_SHARED.equalsIgnoreCase(rawIsolation)) {
            isolationMode = MODE_SHARED;
        } else if (MODE_ISOLATED.equalsIgnoreCase(rawIsolation)) {
            isolationMode = MODE_ISOLATED;
        } else {
            isolationMode = defaultIsolationMode(rt);
        }

        String secretKey = firstNonBlank(safeTrim(rt.get("apiKey")), safeTrim(rt.get("token")));
        String baseUrl = safeTrim(rt.get("baseUrl"));
        String model = safeTrim(rt.get("model"));

        String rawAuthMode = safeTrim(rt.get("authMode"));
        String authMode = rawAuthMode != null
                ? rawAuthMode.toLowerCase(Locale.ROOT)
                : (secretKey != null ? "api-key" : "subscription");

        String permissionMode = normalizePermissionMode(safeTrim(rt.get("permissionMode")));
        String mcpPolicy = normalizeMcpPolicy(safeTrim(rt.get("mcpPolicy")));
        boolean injectMcpServers = !"none".equalsIgnoreCase(mcpPolicy);

        Map<String, String> injectedEnv = new LinkedHashMap<String, String>();
        Set<String> clearedEnvKeys = new LinkedHashSet<String>();
        Path profileRoot = null;

        if (MODE_ISOLATED.equals(isolationMode)) {
            Path effectiveConfigDir = configDir == null
                    ? Paths.get(System.getProperty("user.home", "."), ".ai4j").toAbsolutePath().normalize()
                    : configDir.toAbsolutePath().normalize();
            profileRoot = effectiveConfigDir.resolve("acp-profiles").resolve(sanitizeId(runtimeId));
            Path homeDir = profileRoot.resolve("home");
            injectedEnv.put("HOME", homeDir.toString());
            injectedEnv.put("USERPROFILE", homeDir.toString());
            injectedEnv.put("XDG_CONFIG_HOME", profileRoot.resolve("xdg-config").toString());
            injectedEnv.put("XDG_CACHE_HOME", profileRoot.resolve("xdg-cache").toString());
            injectedEnv.put("CLAUDE_CONFIG_DIR", profileRoot.resolve("claude").toString());
            injectedEnv.put("CODEX_HOME", profileRoot.resolve("codex").toString());
            injectedEnv.put("GEMINI_CLI_HOME", profileRoot.resolve("gemini").toString());
            clearedEnvKeys.addAll(CONFLICTING_PROVIDER_ENV_KEYS);
        }

        injectedEnv.put("AI4J_RUNTIME_INSTANCE_ID", runtimeId);
        injectedEnv.put("AI4J_RUNTIME_AUTH_MODE", authMode);
        injectedEnv.put("AI4J_PERMISSION_MODE", permissionMode);
        injectedEnv.put("AI4J_MCP_POLICY", mcpPolicy);

        mapProviderCredentials(rt, secretKey, baseUrl, model, injectedEnv);
        mergeEnvMap(rt.get("env"), injectedEnv);
        mergeEnvMap(rt.get("secretEnv"), injectedEnv);

        removeSuppliedKeysFromCleared(clearedEnvKeys, injectedEnv.keySet());

        return new AcpIsolationPlan(
                injectedEnv,
                clearedEnvKeys,
                profileRoot,
                isolationMode,
                authMode,
                permissionMode,
                mcpPolicy,
                injectMcpServers
        );
    }

    public static AcpIsolationPlan applyToProcessBuilder(ProcessBuilder pb,
                                                         Map<String, Object> hydratedRuntime,
                                                         Path configDir) throws IOException {
        AcpIsolationPlan plan = buildPlan(hydratedRuntime, configDir);
        Path profileRoot = plan.getProfileRoot();
        if (profileRoot != null) {
            Files.createDirectories(profileRoot);
            for (String sub : PROFILE_SUBDIRS) {
                Files.createDirectories(profileRoot.resolve(sub));
            }
        }
        if (pb != null) {
            PosixPathSupport.enrichProcessBuilderPath(pb, null);
            Map<String, String> env = pb.environment();
            for (String keyToClear : plan.getClearedEnvKeys()) {
                removeEnvKey(env, keyToClear);
            }
            for (Map.Entry<String, String> entry : plan.getInjectedEnv().entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    env.put(entry.getKey(), entry.getValue());
                }
            }
            for (Map.Entry<String, String> entry : EdgeExecutionEnvironment.current().entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    env.put(entry.getKey(), entry.getValue());
                }
            }
        }
        return plan;
    }

    static String sanitizeId(String runtimeId) {
        String raw = runtimeId == null ? "acp-runtime" : runtimeId.trim();
        if (raw.isEmpty()) {
            return "acp-runtime";
        }
        String sanitized = raw.replaceAll("[^a-zA-Z0-9._-]+", "_");
        while (sanitized.startsWith(".") || sanitized.startsWith("_") || sanitized.startsWith("-")) {
            sanitized = sanitized.substring(1);
        }
        if (sanitized.isEmpty()) {
            return "acp-runtime";
        }
        return sanitized.length() > 80 ? sanitized.substring(0, 80) : sanitized;
    }

    /**
     * True when the instance carries its own provider endpoint or credentials instead of reusing
     * the host CLI login. Such instances default to {@link #MODE_ISOLATED} so host {@code HOME}
     * credentials are never handed to a custom endpoint.
     */
    static boolean hasRelayConfiguration(Map<String, Object> runtime) {
        return hasText(runtime.get("apiKey")) || hasText(runtime.get("token"))
                || hasText(runtime.get("apiKeyRef")) || hasText(runtime.get("tokenRef"))
                || hasText(runtime.get("baseUrl"))
                || isNonEmptyMap(runtime.get("secretEnv")) || isNonEmptyMap(runtime.get("secretEnvRefs"));
    }

    static String defaultIsolationMode(Map<String, Object> runtime) {
        return hasRelayConfiguration(runtime) ? MODE_ISOLATED : MODE_SHARED;
    }

    private static void mapProviderCredentials(Map<String, Object> rt,
                                               String secretKey,
                                               String baseUrl,
                                               String model,
                                               Map<String, String> injectedEnv) {
        if (secretKey == null && baseUrl == null && model == null) {
            return;
        }
        String kind = resolveClientKind(rt);
        if ("claude".equals(kind)) {
            putIfPresent(injectedEnv, "ANTHROPIC_API_KEY", secretKey);
            putIfPresent(injectedEnv, "ANTHROPIC_BASE_URL", baseUrl);
            putIfPresent(injectedEnv, "ANTHROPIC_MODEL", model);
            return;
        }
        if ("codex".equals(kind) || "opencode".equals(kind)) {
            putIfPresent(injectedEnv, "OPENAI_API_KEY", secretKey);
            putIfPresent(injectedEnv, "OPENAI_BASE_URL", baseUrl);
            return;
        }
        if ("gemini".equals(kind)) {
            putIfPresent(injectedEnv, "GEMINI_API_KEY", secretKey);
            putIfPresent(injectedEnv, "AI4J_RUNTIME_BASE_URL", baseUrl);
            return;
        }
        if ("kimi".equals(kind)) {
            putIfPresent(injectedEnv, "KIMI_API_KEY", secretKey);
            putIfPresent(injectedEnv, "KIMI_BASE_URL", baseUrl);
            return;
        }
        if ("deepseek-harness".equals(kind)) {
            putIfPresent(injectedEnv, "DEEPSEEK_API_KEY", secretKey);
            putIfPresent(injectedEnv, "DEEPSEEK_BASE_URL", baseUrl);
            return;
        }
        putIfPresent(injectedEnv, "AI4J_RUNTIME_API_KEY", secretKey);
        putIfPresent(injectedEnv, "AI4J_RUNTIME_BASE_URL", baseUrl);
    }

    private static String resolveClientKind(Map<String, Object> rt) {
        String explicit = AcpClientCatalog.normalizeKind(AcpClientCatalog.str(rt.get("clientKind")));
        if (explicit != null) {
            return explicit;
        }
        return AcpClientCatalog.inferClientKind(AcpClientCatalog.str(rt.get("command")),
                AcpClientCatalog.str(rt.get("runtimeType")),
                AcpClientCatalog.str(rt.get("providerId")),
                AcpClientCatalog.str(rt.get("id")),
                AcpClientCatalog.str(rt.get("name")));
    }

    private static void putIfPresent(Map<String, String> target, String key, String value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private static boolean hasText(Object value) {
        return safeTrim(value) != null;
    }

    private static boolean isNonEmptyMap(Object value) {
        return value instanceof Map && !((Map<?, ?>) value).isEmpty();
    }

    private static void mergeEnvMap(Object rawMap, Map<String, String> target) {
        if (!(rawMap instanceof Map)) {
            return;
        }
        for (Map.Entry<?, ?> e : ((Map<?, ?>) rawMap).entrySet()) {
            if (e.getKey() == null || e.getValue() == null) {
                continue;
            }
            String k = String.valueOf(e.getKey()).trim();
            if (!k.isEmpty()) {
                target.put(k, String.valueOf(e.getValue()));
            }
        }
    }

    private static void removeSuppliedKeysFromCleared(Set<String> cleared, Set<String> supplied) {
        if (cleared.isEmpty() || supplied.isEmpty()) {
            return;
        }
        Iterator<String> it = cleared.iterator();
        while (it.hasNext()) {
            String key = it.next();
            for (String s : supplied) {
                if (key.equalsIgnoreCase(s)) {
                    it.remove();
                    break;
                }
            }
        }
    }

    private static void removeEnvKey(Map<String, String> env, String targetKey) {
        env.remove(targetKey);
        Iterator<String> it = env.keySet().iterator();
        while (it.hasNext()) {
            String existing = it.next();
            if (existing != null && existing.equalsIgnoreCase(targetKey)) {
                it.remove();
            }
        }
    }

    private static String normalizePermissionMode(String raw) {
        if ("bypass".equalsIgnoreCase(raw) || "bypasspermissions".equalsIgnoreCase(raw)) {
            return "bypass";
        }
        if ("auto".equalsIgnoreCase(raw)) {
            return "auto";
        }
        if ("read-only".equalsIgnoreCase(raw) || "readonly".equalsIgnoreCase(raw) || "read_only".equalsIgnoreCase(raw)) {
            return "read-only";
        }
        return "safe";
    }

    /**
     * Resolves the effective ACP {@code permissionMode} for an unattended runtime attempt:
     * read-only executions always stay {@code "read-only"}; explicit runtime instance settings
     * are preserved (unless narrowed to read-only by the caller); legacy ACP coding workers
     * ({@code enableTools && !readOnly}) without an explicit {@code permissionMode} default to
     * {@code "bypass"} so isolated-worktree file edits and test commands are not auto-cancelled.
     */
    public static void applyEffectiveWorkerPermissionMode(Map<String, Object> hydratedRuntime,
                                                          Map<String, Object> requestedRuntime,
                                                          boolean enableTools,
                                                          boolean readOnly) {
        if (hydratedRuntime == null || !"acp".equalsIgnoreCase(safeTrim(hydratedRuntime.get("runtimeType")))) {
            return;
        }
        if (readOnly) {
            hydratedRuntime.put("permissionMode", "read-only");
            return;
        }
        String requested = requestedRuntime == null ? null : safeTrim(requestedRuntime.get("permissionMode"));
        if (requested != null && "read-only".equals(normalizePermissionMode(requested))) {
            hydratedRuntime.put("permissionMode", "read-only");
            return;
        }
        String existing = safeTrim(hydratedRuntime.get("permissionMode"));
        if (existing != null) {
            return;
        }
        if (requested != null) {
            hydratedRuntime.put("permissionMode", normalizePermissionMode(requested));
        } else if (enableTools) {
            hydratedRuntime.put("permissionMode", "bypass");
        }
    }

    private static String normalizeMcpPolicy(String raw) {
        if ("none".equalsIgnoreCase(raw)) {
            return "none";
        }
        return "inherit";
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
}

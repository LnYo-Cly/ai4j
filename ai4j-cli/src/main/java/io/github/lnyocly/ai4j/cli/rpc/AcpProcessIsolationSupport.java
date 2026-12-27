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
            "OPENAI_BASE_URL"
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
        boolean builtin = Boolean.TRUE.equals(rt.get("builtin")) || "sdk-default".equals(runtimeId);

        String rawIsolation = safeTrim(rt.get("isolationMode"));
        String isolationMode;
        if (MODE_SHARED.equalsIgnoreCase(rawIsolation)) {
            isolationMode = MODE_SHARED;
        } else if (MODE_ISOLATED.equalsIgnoreCase(rawIsolation)) {
            isolationMode = MODE_ISOLATED;
        } else {
            isolationMode = builtin ? MODE_SHARED : MODE_ISOLATED;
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

    private static void mapProviderCredentials(Map<String, Object> rt,
                                               String secretKey,
                                               String baseUrl,
                                               String model,
                                               Map<String, String> injectedEnv) {
        if (secretKey == null && baseUrl == null && model == null) {
            return;
        }
        String hint = buildKindHint(rt);
        if (hint.contains("claude") || hint.contains("anthropic")) {
            if (secretKey != null) {
                injectedEnv.put("ANTHROPIC_API_KEY", secretKey);
            }
            if (baseUrl != null) {
                injectedEnv.put("ANTHROPIC_BASE_URL", baseUrl);
            }
            if (model != null) {
                injectedEnv.put("ANTHROPIC_MODEL", model);
            }
            return;
        }
        if (hint.contains("codex") || hint.contains("openai")) {
            if (secretKey != null) {
                injectedEnv.put("OPENAI_API_KEY", secretKey);
            }
            if (baseUrl != null) {
                injectedEnv.put("OPENAI_BASE_URL", baseUrl);
            }
            return;
        }
        if (hint.contains("gemini") || hint.contains("google")) {
            if (secretKey != null) {
                injectedEnv.put("GEMINI_API_KEY", secretKey);
            }
            if (baseUrl != null) {
                injectedEnv.put("AI4J_RUNTIME_BASE_URL", baseUrl);
            }
            return;
        }
        if (secretKey != null) {
            injectedEnv.put("AI4J_RUNTIME_API_KEY", secretKey);
        }
        if (baseUrl != null) {
            injectedEnv.put("AI4J_RUNTIME_BASE_URL", baseUrl);
        }
    }

    private static String buildKindHint(Map<String, Object> rt) {
        StringBuilder sb = new StringBuilder();
        appendLower(sb, rt.get("clientKind"));
        appendLower(sb, rt.get("command"));
        appendLower(sb, rt.get("providerId"));
        appendLower(sb, rt.get("name"));
        return sb.toString();
    }

    private static void appendLower(StringBuilder sb, Object value) {
        String s = safeTrim(value);
        if (s != null) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(s.toLowerCase(Locale.ROOT));
        }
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

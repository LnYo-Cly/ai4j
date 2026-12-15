package io.github.lnyocly.ai4j.cli.rpc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Canonical catalog, identity/icon inference, version extraction, and installation
 * merge helpers for local ACP &amp; Agent CLIs.
 */
final class AcpClientCatalog {

    private static final String FALLBACK_AI4J_VERSION = "2.8.2-SNAPSHOT";
    private static final Pattern ANSI_PATTERN = Pattern.compile("\\u001B\\[[;?\\d]*[ -/]*[@-~]");
    private static final Pattern VERSION_PATTERN = Pattern.compile(
            "(?:^|[^0-9A-Za-z._-])v?(\\d+\\.\\d+(?:\\.\\d+)?(?:-[0-9A-Za-z.-]+)?(?:\\+[0-9A-Za-z.-]+)?)(?:$|[^0-9A-Za-z._-])"
    );

    private AcpClientCatalog() {
    }

    static final class PresetSpec {
        final String id;
        final String label;
        final String clientKind;
        final String icon;
        final String acpCommand;
        final List<String> alternateAcpCommands;
        final List<String> acpArgs;
        final String cliCommand;
        final List<String> versionArgs;
        final boolean builtin;
        final boolean alwaysInclude;
        final String description;
        final String bridgeInstallHint;

        PresetSpec(String id,
                   String label,
                   String clientKind,
                   String icon,
                   String acpCommand,
                   List<String> acpArgs,
                   String cliCommand,
                   List<String> versionArgs,
                   boolean builtin,
                   boolean alwaysInclude,
                   String description) {
            this(id, label, clientKind, icon, acpCommand, Collections.<String>emptyList(),
                    acpArgs, cliCommand, versionArgs, builtin, alwaysInclude, description, null);
        }

        PresetSpec(String id,
                   String label,
                   String clientKind,
                   String icon,
                   String acpCommand,
                   List<String> alternateAcpCommands,
                   List<String> acpArgs,
                   String cliCommand,
                   List<String> versionArgs,
                   boolean builtin,
                   boolean alwaysInclude,
                   String description,
                   String bridgeInstallHint) {
            this.id = id;
            this.label = label;
            this.clientKind = clientKind;
            this.icon = icon;
            this.acpCommand = acpCommand;
            this.alternateAcpCommands = alternateAcpCommands == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(alternateAcpCommands));
            this.acpArgs = acpArgs == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(acpArgs));
            this.cliCommand = cliCommand;
            this.versionArgs = versionArgs == null || versionArgs.isEmpty()
                    ? Collections.singletonList("--version")
                    : Collections.unmodifiableList(new ArrayList<String>(versionArgs));
            this.builtin = builtin;
            this.alwaysInclude = alwaysInclude;
            this.description = description;
            this.bridgeInstallHint = safeTrim(bridgeInstallHint);
        }
    }

    static List<PresetSpec> defaultSpecs() {
        List<PresetSpec> list = new ArrayList<PresetSpec>();
        // 6 Core ACP Clients (always listed so users see installed + available presets)
        list.add(new PresetSpec(
                "ai4j-acp", "AI4J Agent", "ai4j", "ai4j",
                "java", Arrays.asList("-jar", "ai4j-cli/target/ai4j-cli-" + resolveAi4jVersion() + "-jar-with-dependencies.jar", "acp"),
                null, Collections.singletonList("--version"),
                true, true, "AI4J 自研 Agent 客户端 (ACP STDIO)"
        ));
        list.add(new PresetSpec(
                "codex-acp", "Codex CLI", "codex", "codex",
                "codex-acp", Collections.<String>emptyList(), Collections.<String>emptyList(),
                "codex", Collections.singletonList("--version"),
                false, true, "OpenAI Codex CLI ACP 桥接",
                "npm i -g @zed-industries/codex-acp"
        ));
        list.add(new PresetSpec(
                "claude-acp", "Claude Code", "claude", "claude",
                "claude-agent-acp", Collections.singletonList("claude-code-acp"), Collections.<String>emptyList(),
                "claude", Collections.singletonList("--version"),
                false, true, "Anthropic Claude Code ACP 桥接",
                "npm i -g @agentclientprotocol/claude-agent-acp"
        ));
        list.add(new PresetSpec(
                "opencode-acp", "OpenCode", "opencode", "opencode",
                "opencode", Collections.singletonList("acp"),
                null, Collections.singletonList("--version"),
                false, true, "OpenCode ACP 原生模式"
        ));
        list.add(new PresetSpec(
                "gemini-acp", "Gemini CLI", "gemini", "gemini",
                "gemini", Collections.singletonList("--experimental-acp"),
                null, Collections.singletonList("--version"),
                false, true, "Google Gemini CLI ACP 模式"
        ));
        list.add(new PresetSpec(
                "dsh-acp", "DeepSeek Harness", "deepseek-harness", "deepseek",
                "dsh", Collections.singletonList("acp"),
                null, Collections.singletonList("--version"),
                false, true, "DeepSeek Harness CLI (dsh acp)"
        ));

        list.add(new PresetSpec(
                "agy-acp", "Antigravity", "agy", "agy",
                "agy", Collections.singletonList("acp"),
                "agy", Collections.singletonList("--version"),
                false, true, "Google Antigravity Agent CLI"
        ));
        list.add(new PresetSpec(
                "qwen-acp", "Qwen Code", "qwen", "qwen",
                "qwen", Collections.singletonList("--experimental-acp"),
                "qwen", Collections.singletonList("--version"),
                false, true, "Qwen Code CLI ACP 模式"
        ));
        list.add(new PresetSpec(
                "pi-acp", "Pi", "pi", "pi",
                "pi", Collections.singletonList("acp"),
                "pi", Collections.singletonList("--version"),
                false, true, "Pi Coding Agent ACP"
        ));

        // Additional well-known Agent CLIs (surfaced automatically when installed locally)
        list.add(new PresetSpec(
                "devin-acp", "Devin CLI", "devin", "devin",
                "devin", Collections.<String>emptyList(),
                "devin", Collections.singletonList("--version"),
                false, false, "Cognition Devin CLI"
        ));
        list.add(new PresetSpec(
                "kimi-acp", "Kimi CLI", "kimi", "kimi",
                "kimi", Collections.singletonList("acp"),
                "kimi", Collections.singletonList("--version"),
                false, false, "Moonshot Kimi CLI (kimi acp)"
        ));
        list.add(new PresetSpec(
                "copilot-acp", "GitHub Copilot", "copilot", "copilot",
                "copilot", Collections.singletonList("--acp"),
                "copilot", Collections.singletonList("--version"),
                false, false, "GitHub Copilot CLI ACP 模式"
        ));
        list.add(new PresetSpec(
                "cursor-acp", "Cursor CLI", "cursor", "cursor",
                "cursor-agent", Collections.singletonList("acp"),
                "cursor-agent", Collections.singletonList("--version"),
                false, false, "Cursor Agent CLI"
        ));
        list.add(new PresetSpec(
                "goose-acp", "Goose CLI", "goose", "goose",
                "goose", Collections.singletonList("acp"),
                "goose", Collections.singletonList("--version"),
                false, false, "Block Codename Goose ACP 模式"
        ));
        list.add(new PresetSpec(
                "kiro-acp", "Kiro CLI", "kiro", "kiro",
                "kiro-cli", Collections.singletonList("acp"),
                "kiro-cli", Collections.singletonList("--version"),
                false, false, "Kiro CLI ACP 模式"
        ));
        list.add(new PresetSpec(
                "cline-acp", "Cline CLI", "cline", "cline",
                "cline", Collections.<String>emptyList(),
                "cline", Collections.singletonList("--version"),
                false, false, "Cline Agent CLI"
        ));
        return list;
    }

    static String extractVersion(String rawOutput) {
        if (rawOutput == null || rawOutput.trim().isEmpty()) {
            return null;
        }
        String cleaned = ANSI_PATTERN.matcher(rawOutput).replaceAll("");
        for (String line : cleaned.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            Matcher m = VERSION_PATTERN.matcher(trimmed);
            if (m.find()) {
                return m.group(1);
            }
        }
        return null;
    }

    static String firstNonBlankLine(String text) {
        if (text == null) return null;
        String cleaned = ANSI_PATTERN.matcher(text).replaceAll("");
        for (String line : cleaned.split("\\r?\\n")) {
            String t = line.trim();
            if (!t.isEmpty()) {
                return t.length() > 160 ? t.substring(0, 160) : t;
            }
        }
        return null;
    }

    static String inferClientKind(String command,
                                  String runtimeType,
                                  String providerId,
                                  String id,
                                  String name) {
        String[] candidates = new String[]{
                extractCommandBaseName(command),
                stripHaPrefix(runtimeType),
                id,
                name,
                providerId
        };
        for (String raw : candidates) {
            String kind = matchKnownKind(raw);
            if (kind != null) {
                return kind;
            }
        }
        if ("ai4j-sdk".equalsIgnoreCase(safeTrim(runtimeType)) || "sdk-default".equalsIgnoreCase(safeTrim(id))) {
            return "ai4j";
        }
        return null;
    }

    static String iconKeyForKind(String clientKind) {
        String k = normalizeKind(clientKind);
        if (k == null) return "acp";
        if ("deepseek-harness".equals(k) || "dsh".equals(k)) return "deepseek";
        return k;
    }

    static String iconKeyForRuntimeType(String runtimeType) {
        String t = safeTrim(runtimeType);
        if (t == null) return "acp";
        String lower = t.toLowerCase(Locale.ROOT);
        if ("ai4j-sdk".equals(lower)) return "ai4j";
        if ("a2a".equals(lower)) return "a2a";
        return "acp";
    }

    static String normalizeKind(String raw) {
        String s = safeTrim(raw);
        if (s == null) return null;
        String lower = s.toLowerCase(Locale.ROOT);
        if ("dsh".equals(lower) || "deepseek".equals(lower)) return "deepseek-harness";
        return lower;
    }

    static boolean isJavaExecutable(String cmd) {
        String base = extractCommandBaseName(cmd);
        return base != null && ("java".equalsIgnoreCase(base) || "javaw".equalsIgnoreCase(base));
    }

    static String resolveAi4jVersion() {
        Package pkg = AcpClientCatalog.class.getPackage();
        if (pkg != null) {
            String impl = safeTrim(pkg.getImplementationVersion());
            if (impl != null) {
                return impl;
            }
        }
        return FALLBACK_AI4J_VERSION;
    }

    /**
     * Merges locally detected CLI installations with HA-reported installations without
     * losing version, icon, or executable metadata from either source.
     */
    static List<Map<String, Object>> mergeDetectedInstallations(List<Map<String, Object>> localInstalls,
                                                                List<Map<String, Object>> haInstalls) {
        Map<String, Map<String, Object>> merged = new LinkedHashMap<String, Map<String, Object>>();
        if (localInstalls != null) {
            for (Map<String, Object> item : localInstalls) {
                if (item == null) continue;
                String kind = normalizeKind(str(item.get("kindId")));
                if (kind == null) continue;
                Map<String, Object> copy = new LinkedHashMap<String, Object>(item);
                copy.put("kindId", kind);
                if (copy.get("icon") == null) {
                    copy.put("icon", iconKeyForKind(kind));
                }
                merged.put(kind, copy);
            }
        }
        if (haInstalls != null) {
            for (Map<String, Object> item : haInstalls) {
                if (item == null) continue;
                String kind = normalizeKind(str(item.get("kindId")));
                if (kind == null) continue;
                Map<String, Object> existing = merged.get(kind);
                if (existing == null) {
                    Map<String, Object> copy = new LinkedHashMap<String, Object>(item);
                    copy.put("kindId", kind);
                    if (copy.get("icon") == null) {
                        copy.put("icon", iconKeyForKind(kind));
                    }
                    String rawVer = str(copy.get("version"));
                    String parsed = extractVersion(rawVer);
                    if (parsed != null && copy.get("rawVersion") == null) {
                        copy.put("rawVersion", rawVer);
                        copy.put("version", parsed);
                    }
                    merged.put(kind, copy);
                } else {
                    if (existing.get("defaultModel") == null && item.get("defaultModel") != null) {
                        existing.put("defaultModel", item.get("defaultModel"));
                    }
                    String curVer = str(existing.get("version"));
                    if (curVer == null || "installed".equalsIgnoreCase(curVer)) {
                        String haVer = str(item.get("version"));
                        String parsed = extractVersion(haVer);
                        if (parsed != null) {
                            existing.put("version", parsed);
                            if (existing.get("rawVersion") == null) {
                                existing.put("rawVersion", haVer);
                            }
                        } else if (haVer != null) {
                            existing.put("version", haVer);
                        }
                    }
                }
            }
        }
        return new ArrayList<Map<String, Object>>(merged.values());
    }

    private static String matchKnownKind(String raw) {
        String s = safeTrim(raw);
        if (s == null) return null;
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.contains("codex")) return "codex";
        if (lower.contains("claude")) return "claude";
        if (lower.contains("opencode")) return "opencode";
        if (lower.contains("gemini")) return "gemini";
        if (lower.contains("deepseek") || "dsh".equals(lower) || lower.startsWith("dsh-") || lower.startsWith("dsh_")) {
            return "deepseek-harness";
        }
        if ("agy".equals(lower) || lower.startsWith("agy-") || lower.startsWith("agy:") || lower.contains("antigravity")) {
            return "agy";
        }
        if (lower.contains("devin")) return "devin";
        if (lower.contains("kimi")) return "kimi";
        if (lower.contains("qwen")) return "qwen";
        if ("pi".equals(lower) || lower.startsWith("pi-") || lower.startsWith("pi_")) return "pi";
        if (lower.contains("copilot")) return "copilot";
        if (lower.contains("cursor")) return "cursor";
        if (lower.contains("goose")) return "goose";
        if (lower.contains("kiro")) return "kiro";
        if (lower.contains("cline")) return "cline";
        if (lower.contains("ai4j") || "sdk-default".equals(lower)) return "ai4j";
        return null;
    }

    private static String stripHaPrefix(String runtimeType) {
        String s = safeTrim(runtimeType);
        if (s == null) return null;
        return s.toLowerCase(Locale.ROOT).startsWith("ha:") ? s.substring(3) : s;
    }

    private static String extractCommandBaseName(String command) {
        String s = safeTrim(command);
        if (s == null) return null;
        int sep = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        String base = sep >= 0 ? s.substring(sep + 1) : s;
        String lower = base.toLowerCase(Locale.ROOT);
        for (String ext : new String[]{".exe", ".cmd", ".bat", ".ps1", ".com"}) {
            if (lower.endsWith(ext)) {
                return base.substring(0, base.length() - ext.length());
            }
        }
        return base;
    }

    static String safeTrim(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    static String str(Object o) {
        return o == null ? null : safeTrim(String.valueOf(o));
    }
}

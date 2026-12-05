package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.RagModelsConfig;
import io.github.lnyocly.ai4j.coding.shell.DefaultShellProfileProvider;
import io.github.lnyocly.ai4j.coding.shell.ShellProfile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Host-backed unified settings store ({@code ~/.ai4j/settings.json}) inspired by
 * DeepSeek Harness's {@code settings.describe} mirror:
 * <ul>
 *   <li>Persists core sections ({@code general}, {@code agent}, {@code harness}, {@code web}) plus
 *       per-plugin namespaces ({@code plugins.<pluginId>}).</li>
 *   <li>Provides structured UI schema descriptors so GUI Settings Center, TUI Settings modal,
 *       and Plugin Hub render every section dynamically without hardcoded forms.</li>
 *   <li>Tracks monotonic {@code revision} for conflict-free updates.</li>
 * </ul>
 */
final class RuntimeSettingsStore {

    private static volatile List<String> cachedAvailableShells;

    private final Path settingsFile;
    private final Object lock = new Object();
    private final Map<String, Map<String, Object>> values = new LinkedHashMap<String, Map<String, Object>>();
    private long revision = 1L;

    RuntimeSettingsStore() {
        this(Paths.get(System.getProperty("user.home", "."), ".ai4j", "settings.json"));
    }

    RuntimeSettingsStore(Path settingsFile) {
        this.settingsFile = settingsFile.toAbsolutePath().normalize();
        initDefaultsLocked();
        loadFromDisk();
    }

    private void initDefaultsLocked() {
        Map<String, Object> general = new LinkedHashMap<String, Object>();
        general.put("theme", AppearanceSettingsSupport.DEFAULT_GUI_MODE); // light | dark | system
        general.put("chatProcessMode", "concise"); // concise | standard | detailed | expanded
        general.put("transcriptWidthPercent", Integer.valueOf(64));
        general.put("autoOpenRightbar", Boolean.FALSE);
        values.put("general", general);

        values.put("appearance", AppearanceSettingsSupport.createDefaultAppearance());

        Map<String, Object> agent = new LinkedHashMap<String, Object>();
        agent.put("defaultPreset", "standard"); // standard | harness | ptc | minimal | creator
        agent.put("approvalMode", "safe"); // safe | auto | full
        agent.put("toolPruneMaxChars", Integer.valueOf(ToolResultPruner.DEFAULT_MAX_CHARS));
        agent.put("toolPruneHeadChars", Integer.valueOf(ToolResultPruner.DEFAULT_HEAD_CHARS));
        agent.put("toolPruneTailChars", Integer.valueOf(ToolResultPruner.DEFAULT_TAIL_CHARS));
        agent.put("autoCompactEnabled", Boolean.TRUE);
        agent.put("autoCompactPercent", Integer.valueOf(85));
        agent.put("autoCompactThresholdPercent", Integer.valueOf(85));
        agent.put("contextWindowOverride", Integer.valueOf(0));
        agent.put("retryEnabled", Boolean.TRUE);
        agent.put("maxRetries", Integer.valueOf(4));
        agent.put("retryInitialDelayMs", Integer.valueOf(1000));
        agent.put("retryMaxDelayMs", Integer.valueOf(15000));
        agent.put("retryMidStream", Boolean.TRUE);
        agent.put("teamCollaborationEnabled", Boolean.FALSE);
        agent.put("a2uiEnabled", Boolean.TRUE);
        agent.put("outputStyle", "auto"); // auto | concise | explanatory
        values.put("agent", agent);

        Map<String, Object> shell = new LinkedHashMap<String, Object>();
        shell.put("profile", "auto"); // auto | git-bash | pwsh | powershell | cmd | wsl:...
        shell.put("availableShells", detectAvailableShells());
        values.put("shell", shell);

        Map<String, Object> web = new LinkedHashMap<String, Object>();
        web.put("searchEnabled", Boolean.TRUE);
        web.put("searchMode", "auto"); // auto (prefer native LLM built-in) | native | client | off
        web.put("searchProvider", "auto"); // auto | tavily | searxng | brave | duckduckgo | custom
        web.put("fetchProvider", "builtin"); // builtin | jina | tavily
        web.put("tavilyApiKey", "");
        web.put("searxngUrl", "");
        web.put("braveApiKey", "");
        web.put("customSearchUrl", "");
        web.put("customSearchApiKey", "");
        web.put("fetchTimeoutMs", Integer.valueOf(15000));
        web.put("maxFetchChars", Integer.valueOf(24000));
        values.put("web", web);
        values.put("webSearch", new LinkedHashMap<String, Object>(web));

        Map<String, Object> docParser = new LinkedHashMap<String, Object>();
        docParser.put("mineruEnabled", Boolean.FALSE);
        docParser.put("mineruEndpoint", "");
        docParser.put("mineruApiKey", "");
        values.put("docParser", docParser);

        Map<String, Object> security = new LinkedHashMap<String, Object>();
        security.put("secretMaskEnabled", Boolean.TRUE);
        security.put("piiMaskEnabled", Boolean.FALSE);
        values.put("security", security);

        Map<String, Object> models = new LinkedHashMap<String, Object>();
        models.put("modelsDevSyncEnabled", Boolean.TRUE);
        models.put("modelsDevMirrorUrl", ModelsDevRegistry.DEFAULT_MIRROR_URL);
        models.put("lastProvider", "");
        models.put("lastModel", "");
        models.put("lastReasoningEffort", "");
        models.put("effortByModel", new LinkedHashMap<String, Object>());
        values.put("models", models);

        values.put("ragModels", RagModelsConfig.createDefaultSectionMap());

        Map<String, Object> plugins = new LinkedHashMap<String, Object>();
        values.put("plugins", plugins);
    }

    private void loadFromDisk() {
        synchronized (lock) {
            if (!Files.isRegularFile(settingsFile)) {
                return;
            }
            try {
                byte[] raw = Files.readAllBytes(settingsFile);
                ObjectNode root = CliJson.parseObject(raw);
                if (root == null) {
                    return;
                }
                if (root.has("revision") && root.get("revision").isNumber()) {
                    revision = Math.max(1L, root.get("revision").asLong(1L));
                }
                ObjectNode data = root.has("values") && root.get("values").isObject()
                        ? (ObjectNode) root.get("values")
                        : root;
                boolean diskHasAppearanceGuiMode = data.has("appearance")
                        && data.get("appearance").isObject()
                        && data.get("appearance").has("gui")
                        && data.get("appearance").get("gui").isObject()
                        && data.get("appearance").get("gui").has("mode");
                Iterator<Map.Entry<String, JsonNode>> it = data.fields();
                while (it.hasNext()) {
                    Map.Entry<String, JsonNode> e = it.next();
                    if ("revision".equals(e.getKey()) || !e.getValue().isObject()) {
                        continue;
                    }
                    Map<String, Object> parsed = CliJson.toPlainMap(e.getValue());
                    if (parsed != null) {
                        Map<String, Object> existing = values.get(e.getKey());
                        if ("appearance".equals(e.getKey()) && existing != null) {
                            AppearanceSettingsSupport.mergePatch(existing, parsed);
                        } else if ("ragModels".equals(e.getKey()) && existing != null) {
                            RagModelsConfig.mergePatch(existing, parsed);
                        } else if (existing != null) {
                            existing.putAll(parsed);
                        } else {
                            values.put(e.getKey(), new LinkedHashMap<String, Object>(parsed));
                        }
                    }
                }
                syncAppearanceAndGeneralThemeLocked(!diskHasAppearanceGuiMode);
                normalizeAgentSectionLocked(values.get("agent"), null);
                syncWebAliasesLocked(data.has("webSearch") ? "webSearch" : "web");
                Map<String, Object> shellSec = values.get("shell");
                if (shellSec != null) {
                    shellSec.put("availableShells", detectAvailableShells());
                }
                sanitizeModelsSectionLocked(values.get("models"));
                RagModelsConfig.ensureStructure(values.get("ragModels"));
            } catch (IOException | RuntimeException ignored) {
            }
        }
    }

    private void saveToDiskLocked() {
        try {
            Path parent = settingsFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> wrapper = new LinkedHashMap<String, Object>();
            wrapper.put("revision", Long.valueOf(revision));
            wrapper.put("values", deepCopyValuesLocked());
            Files.write(settingsFile, CliJson.toPrettyJsonBytes(wrapper));
        } catch (IOException ignored) {
        }
    }

    Map<String, Object> getSnapshot(Map<String, Object> harnessCloseoutSettings,
                                    List<Map<String, Object>> pluginSections) {
        synchronized (lock) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("revision", Long.valueOf(revision));
            Map<String, Object> allVals = deepCopyValuesLocked();
            if (harnessCloseoutSettings != null) {
                allVals.put("harness", new LinkedHashMap<String, Object>(harnessCloseoutSettings));
            }
            out.put("values", allVals);
            out.put("sections", buildSectionDescriptors(pluginSections));
            return out;
        }
    }

    Map<String, Object> updateSection(String namespace, Map<String, Object> patch) {
        if (namespace == null || namespace.trim().isEmpty()) {
            throw new IllegalArgumentException("namespace is required");
        }
        String ns = namespace.trim();
        synchronized (lock) {
            Map<String, Object> section = values.get(ns);
            if (section == null) {
                section = new LinkedHashMap<String, Object>();
                values.put(ns, section);
            }
            if (patch != null) {
                if ("appearance".equals(ns)) {
                    AppearanceSettingsSupport.mergePatch(section, patch);
                } else if ("ragModels".equals(ns)) {
                    RagModelsConfig.mergePatch(section, patch);
                } else {
                    for (Map.Entry<String, Object> e : patch.entrySet()) {
                        if (e.getKey() != null) {
                            section.put(e.getKey(), AppearanceSettingsSupport.deepCopy(e.getValue()));
                        }
                    }
                }
            }
            if ("appearance".equals(ns)) {
                syncAppearanceAndGeneralThemeLocked(false);
            } else if ("general".equals(ns)) {
                boolean patchHasTheme = patch != null && patch.containsKey("theme");
                if (patchHasTheme) {
                    section.put("theme", AppearanceSettingsSupport.normalizeMode(
                            section.get("theme"), AppearanceSettingsSupport.DEFAULT_GUI_MODE));
                    syncAppearanceAndGeneralThemeLocked(true);
                }
            } else if ("agent".equals(ns)) {
                normalizeAgentSectionLocked(section, patch);
            } else if ("web".equals(ns) || "webSearch".equals(ns)) {
                syncWebAliasesLocked(ns);
            } else if ("shell".equals(ns)) {
                section.put("availableShells", detectAvailableShells());
            } else if ("models".equals(ns)) {
                sanitizeModelsSectionLocked(section);
            }
            revision++;
            saveToDiskLocked();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("namespace", ns);
            out.put("revision", Long.valueOf(revision));
            out.put("section", AppearanceSettingsSupport.deepCopy(section));
            return out;
        }
    }

    private void syncWebAliasesLocked(String sourceNamespace) {
        Map<String, Object> src = values.get(sourceNamespace);
        if (src == null) {
            return;
        }
        String target = "webSearch".equals(sourceNamespace) ? "web" : "webSearch";
        Map<String, Object> dst = values.get(target);
        if (dst == null) {
            dst = new LinkedHashMap<String, Object>();
            values.put(target, dst);
        }
        dst.putAll(src);
    }

    private static void sanitizeModelsSectionLocked(Map<String, Object> models) {
        if (models == null) {
            return;
        }
        Object rawLast = models.get("lastReasoningEffort");
        if (rawLast != null && "default".equalsIgnoreCase(String.valueOf(rawLast).trim())) {
            models.put("lastReasoningEffort", "");
        }
        Object rawMap = models.get("effortByModel");
        Map<String, Object> clean = new LinkedHashMap<String, Object>();
        if (rawMap instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) rawMap).entrySet()) {
                if (e.getKey() == null || e.getValue() == null) {
                    continue;
                }
                String k = String.valueOf(e.getKey()).trim();
                String v = String.valueOf(e.getValue()).trim().toLowerCase(Locale.ROOT);
                if (!k.isEmpty() && !v.isEmpty() && !"default".equals(v)) {
                    clean.put(k, v);
                }
            }
        }
        models.put("effortByModel", clean);
    }

    void saveStickyModelSelection(String provider, String model, String reasoningEffort) {
        synchronized (lock) {
            Map<String, Object> models = values.get("models");
            if (models == null) {
                models = new LinkedHashMap<String, Object>();
                values.put("models", models);
            }
            if (provider != null && !provider.trim().isEmpty()) {
                models.put("lastProvider", provider.trim());
            }
            String cleanModel = model == null ? null : model.trim();
            if (cleanModel != null && !cleanModel.isEmpty()) {
                models.put("lastModel", cleanModel);
            }
            String cleanEffort = sanitizeEffort(reasoningEffort);
            models.put("lastReasoningEffort", cleanEffort == null ? "" : cleanEffort);
            @SuppressWarnings("unchecked")
            Map<String, Object> byModel = models.get("effortByModel") instanceof Map
                    ? new LinkedHashMap<String, Object>((Map<String, Object>) models.get("effortByModel"))
                    : new LinkedHashMap<String, Object>();
            if (cleanModel != null && !cleanModel.isEmpty()) {
                if (cleanEffort != null) {
                    byModel.put(cleanModel, cleanEffort);
                } else {
                    byModel.remove(cleanModel);
                }
            }
            models.put("effortByModel", byModel);
            revision++;
            saveToDiskLocked();
        }
    }

    void saveStickyEffortForModel(String model, String reasoningEffort) {
        synchronized (lock) {
            Map<String, Object> models = values.get("models");
            if (models == null) {
                models = new LinkedHashMap<String, Object>();
                values.put("models", models);
            }
            String cleanEffort = sanitizeEffort(reasoningEffort);
            models.put("lastReasoningEffort", cleanEffort == null ? "" : cleanEffort);
            String cleanModel = model == null ? null : model.trim();
            if (cleanModel != null && !cleanModel.isEmpty()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> byModel = models.get("effortByModel") instanceof Map
                        ? new LinkedHashMap<String, Object>((Map<String, Object>) models.get("effortByModel"))
                        : new LinkedHashMap<String, Object>();
                if (cleanEffort != null) {
                    byModel.put(cleanModel, cleanEffort);
                } else {
                    byModel.remove(cleanModel);
                }
                models.put("effortByModel", byModel);
            }
            revision++;
            saveToDiskLocked();
        }
    }

    String getStickyEffortForModel(String model) {
        synchronized (lock) {
            Map<String, Object> models = values.get("models");
            if (models == null) {
                return null;
            }
            if (model != null && !model.trim().isEmpty() && models.get("effortByModel") instanceof Map) {
                Map<?, ?> byModel = (Map<?, ?>) models.get("effortByModel");
                Object direct = byModel.get(model.trim());
                if (direct != null) {
                    String s = sanitizeEffort(String.valueOf(direct));
                    if (s != null) {
                        return s;
                    }
                }
                for (Map.Entry<?, ?> e : byModel.entrySet()) {
                    if (e.getKey() != null && String.valueOf(e.getKey()).equalsIgnoreCase(model.trim()) && e.getValue() != null) {
                        String s = sanitizeEffort(String.valueOf(e.getValue()));
                        if (s != null) {
                            return s;
                        }
                    }
                }
            }
            return null;
        }
    }

    String getLastProvider() {
        String s = getString("models", "lastProvider", "");
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    String getLastModel() {
        String s = getString("models", "lastModel", "");
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    String getLastReasoningEffort() {
        return sanitizeEffort(getString("models", "lastReasoningEffort", ""));
    }

    static String sanitizeEffort(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty() || "off".equals(s) || "none".equals(s) || "default".equals(s)) {
            return null;
        }
        return s;
    }

    static List<String> detectAvailableShells() {
        List<String> cached = cachedAvailableShells;
        if (cached != null) {
            return new ArrayList<String>(cached);
        }
        List<String> found = new ArrayList<String>();
        found.add(DefaultShellProfileProvider.PROFILE_AUTO);
        try {
            DefaultShellProfileProvider provider = new DefaultShellProfileProvider();
            List<ShellProfile> profiles = provider.listProfiles();
            if (profiles != null) {
                for (ShellProfile profile : profiles) {
                    if (profile != null && profile.getId() != null && !profile.getId().trim().isEmpty()) {
                        String id = profile.getId().trim();
                        if (!found.contains(id)) {
                            found.add(id);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fallback to minimal auto-only list if probe unexpectedly fails
        }
        cachedAvailableShells = Collections.unmodifiableList(new ArrayList<String>(found));
        return found;
    }

    static List<Map<String, Object>> describeAvailableShellProfiles() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        try {
            DefaultShellProfileProvider provider = new DefaultShellProfileProvider();
            List<ShellProfile> profiles = provider.listProfiles();
            if (profiles != null) {
                for (ShellProfile profile : profiles) {
                    if (profile == null) {
                        continue;
                    }
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("id", profile.getId());
                    row.put("label", profile.getLabel());
                    row.put("kind", profile.getKind() == null ? null : profile.getKind().name());
                    row.put("executablePath", profile.getExecutablePath());
                    if (profile.getDistroName() != null) {
                        row.put("distroName", profile.getDistroName());
                    }
                    out.add(row);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private void normalizeAgentSectionLocked(Map<String, Object> agent, Map<String, Object> patch) {
        if (agent == null) {
            return;
        }
        boolean patchHasThreshold = patch != null && patch.containsKey("autoCompactThresholdPercent");
        boolean patchHasLegacyPercent = patch != null && patch.containsKey("autoCompactPercent");
        int pct;
        if (patchHasThreshold) {
            pct = clampInt(parseIntOrDefault(agent.get("autoCompactThresholdPercent"), 85), 50, 95);
        } else if (patchHasLegacyPercent) {
            pct = clampInt(parseIntOrDefault(agent.get("autoCompactPercent"), 85), 50, 95);
        } else if (agent.containsKey("autoCompactThresholdPercent")) {
            pct = clampInt(parseIntOrDefault(agent.get("autoCompactThresholdPercent"), 85), 50, 95);
        } else {
            pct = clampInt(parseIntOrDefault(agent.get("autoCompactPercent"), 85), 50, 95);
        }
        agent.put("autoCompactPercent", Integer.valueOf(pct));
        agent.put("autoCompactThresholdPercent", Integer.valueOf(pct));

        if (!agent.containsKey("autoCompactEnabled")) {
            agent.put("autoCompactEnabled", Boolean.TRUE);
        }

        boolean patchHasContextWindow = patch != null && (patch.containsKey("contextWindow") || patch.containsKey("contextWindowOverride"));
        if (patchHasContextWindow || agent.containsKey("contextWindow")) {
            Object rawCw = (patch != null && patch.containsKey("contextWindow"))
                    ? patch.get("contextWindow")
                    : (patch != null && patch.containsKey("contextWindowOverride")
                    ? patch.get("contextWindowOverride")
                    : agent.get("contextWindow"));
            int resolvedOverride = parseContextWindowOverride(rawCw);
            agent.put("contextWindowOverride", Integer.valueOf(resolvedOverride));
            agent.remove("contextWindow");
        } else if (!agent.containsKey("contextWindowOverride")) {
            agent.put("contextWindowOverride", Integer.valueOf(0));
        }
    }

    private static int parseContextWindowOverride(Object raw) {
        if (raw == null) {
            return 0;
        }
        if (raw instanceof Number) {
            int n = ((Number) raw).intValue();
            return n > 0 ? Math.max(1024, n) : 0;
        }
        String s = String.valueOf(raw).trim();
        if (s.isEmpty() || "auto".equalsIgnoreCase(s) || "default".equalsIgnoreCase(s) || "0".equals(s)) {
            return 0;
        }
        try {
            int n = Integer.parseInt(s);
            return n > 0 ? Math.max(1024, n) : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static int parseIntOrDefault(Object v, int def) {
        if (v instanceof Number) {
            return ((Number) v).intValue();
        }
        if (v instanceof String) {
            try {
                return Integer.parseInt(((String) v).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return def;
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    int getInt(String namespace, String key, int defaultValue) {
        synchronized (lock) {
            Map<String, Object> sec = values.get(namespace);
            if (sec == null) {
                return defaultValue;
            }
            Object v = sec.get(key);
            if (v instanceof Number) {
                return ((Number) v).intValue();
            }
            if (v instanceof String) {
                try {
                    return Integer.parseInt(((String) v).trim());
                } catch (NumberFormatException ignored) {
                }
            }
            return defaultValue;
        }
    }

    boolean getBoolean(String namespace, String key, boolean defaultValue) {
        synchronized (lock) {
            Map<String, Object> sec = values.get(namespace);
            if (sec == null) {
                return defaultValue;
            }
            Object v = sec.get(key);
            if (v instanceof Boolean) {
                return ((Boolean) v).booleanValue();
            }
            if (v instanceof String) {
                return Boolean.parseBoolean(((String) v).trim());
            }
            return defaultValue;
        }
    }

    String getString(String namespace, String key, String defaultValue) {
        synchronized (lock) {
            Map<String, Object> sec = values.get(namespace);
            if (sec == null) {
                return defaultValue;
            }
            Object v = sec.get(key);
            return v == null ? defaultValue : String.valueOf(v);
        }
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> getRagModelsSection() {
        synchronized (lock) {
            Map<String, Object> sec = values.get("ragModels");
            return sec == null
                    ? RagModelsConfig.createDefaultSectionMap()
                    : (Map<String, Object>) AppearanceSettingsSupport.deepCopy(sec);
        }
    }

    RagModelsConfig getRagModelsConfig() {
        return RagModelsConfig.fromSectionMap(getRagModelsSection());
    }

    private void syncAppearanceAndGeneralThemeLocked(boolean preferGeneralTheme) {
        Map<String, Object> general = values.get("general");
        if (general == null) {
            general = new LinkedHashMap<String, Object>();
            values.put("general", general);
        }
        Map<String, Object> appearance = values.get("appearance");
        if (appearance == null) {
            appearance = AppearanceSettingsSupport.createDefaultAppearance();
            values.put("appearance", appearance);
        }
        Object rawLegacyTheme = general.get("theme");
        String legacyTheme = rawLegacyTheme == null ? null : String.valueOf(rawLegacyTheme);
        AppearanceSettingsSupport.normalizeAppearanceSection(appearance, legacyTheme, preferGeneralTheme);
        general.put("theme", AppearanceSettingsSupport.extractGuiMode(appearance));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> deepCopyValuesLocked() {
        Map<String, Object> copy = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Map<String, Object>> e : values.entrySet()) {
            copy.put(e.getKey(), (Map<String, Object>) AppearanceSettingsSupport.deepCopy(e.getValue()));
        }
        return copy;
    }

    private List<Map<String, Object>> buildSectionDescriptors(List<Map<String, Object>> pluginSections) {
        List<Map<String, Object>> sections = new ArrayList<Map<String, Object>>();

        sections.add(section("general", "通用与界面", "外观、过程折叠密度与工作区布局", "sliders", 10, Arrays.asList(
                selectField("theme", "主题", "选择浅色、深色或跟随系统界面风格", Arrays.asList("light", "dark", "system")),
                selectField("chatProcessMode", "过程折叠模式", "控制对话流中工具调用与思考的展示密度",
                        Arrays.asList("concise", "standard", "detailed", "expanded")),
                numberField("transcriptWidthPercent", "对话栏宽度 (%)", "居中阅读区域宽度比例（50–90）", 50, 90),
                boolField("autoOpenRightbar", "默认展开右侧工作区", "打开会话时自动展开文件/预览/任务 Dock")
        )));

        sections.add(section("appearance", "外观与皮肤", "桌面端 GUI 与终端 TUI 独立外观、参数化皮肤与主题导入导出", "palette", 12,
                Collections.<Map<String, Object>>emptyList()));

        sections.add(section("agent", "Agent 与上下文", "默认预设、大输出自动裁剪、上下文压缩与自动重试重连", "bot", 20, Arrays.asList(
                selectField("defaultPreset", "默认预设", "新建会话时的默认 Agent 预设",
                        Arrays.asList("standard", "harness", "ptc", "minimal", "creator")),
                boolField("retryEnabled", "自动重试与断流重连", "遇到 429 限流、5xx 过载或网络抖动时自动指数退避重连"),
                numberField("maxRetries", "最大自动重试次数", "单次模型请求的最大自动重试次数（默认 4 次）", 0, 10),
                numberField("retryInitialDelayMs", "初始重试退避 (ms)", "首次重试等待时长，后续按指数退避 + 抖动递增", 200, 10000),
                numberField("retryMaxDelayMs", "最大重试退避 (ms)", "单次重试等待的上限毫秒数（默认 15000）", 1000, 60000),
                boolField("retryMidStream", "流式中断自动重连", "输出中途断流（尚未触发工具调用前）自动清空半截流并重连重发"),
                boolField("teamCollaborationEnabled", "启用智能体团队协作", "允许在会话中调度 SubAgent、Agent Team 与协作通信工具"),
                boolField("a2uiEnabled", "启用 A2UI 交互式界面", "允许模型在合适场景自动生成原生交互卡片、指标汇总与结构化表单（关闭后仅使用 Markdown，不注入额外提示词）"),
                selectField("outputStyle", "输出风格", "auto（默认务实均衡，0 额外提示词）/ concise（极致精简）/ explanatory（附关键设计取舍与原理解释）",
                        Arrays.asList("auto", "concise", "explanatory")),
                numberField("toolPruneMaxChars", "工具输出裁剪阈值 (字符)", "超过该长度自动保头尾并落盘到 .ai4j/spill/", 2048, 65536),
                numberField("toolPruneHeadChars", "裁剪保留头部 (字符)", "保头字符数（默认 4096）", 512, 16384),
                numberField("toolPruneTailChars", "裁剪保留尾部 (字符)", "保尾字符数（默认 1024）", 256, 8192),
                boolField("autoCompactEnabled", "自动压缩开关", "上下文占用达到阈值时自动压缩历史对话以释放窗口空间"),
                numberField("autoCompactPercent", "自动压缩阈值 (%)", "上下文占用达到此百分比时建议或触发压缩", 50, 95)
        )));

        sections.add(section("harness", "Harness 治理与关单", "标准/严格关单策略与独立评审配置", "shield", 30, Arrays.asList(
                selectField("profile", "关单模式", "standard（默认无强制人工签名）或 strict（强制签名确认）",
                        Arrays.asList("standard", "strict")),
                boolField("autoReviewer", "自动派发独立评审", "Worker 提交后自动调用 closeout-reviewer 独立审计")
        )));

        List<String> shells = detectAvailableShells();
        Map<String, Object> shellSection = section("shell", "终端与 Shell 配置", "选择 bash 工具使用的 Shell 环境（自动检测本地可用终端）", "terminal", 35, Arrays.asList(
                selectField("profile", "Shell 配置档", "auto 自动选择最佳 Shell，或显式指定 git-bash / pwsh / powershell / cmd / wsl", shells)
        ));
        shellSection.put("availableShells", shells);
        sections.add(shellSection);

        sections.add(section("webSearch", "联网与搜索源", "优先使用模型原生内置联网，并可配置 Tavily / SearXNG / Brave / Jina 等外部源", "globe", 40, Arrays.asList(
                boolField("searchEnabled", "启用联网检索", "总开关：允许原生或客户端 web_search"),
                selectField("searchMode", "搜索优先级策略", "auto（优先模型原生 web_search/google_search，无原生时自动回落客户端源）/ native / client / off",
                        Arrays.asList("auto", "native", "client", "off")),
                selectField("searchProvider", "客户端搜索源", "无原生搜索或选择 client 时使用的后端（auto 按 Tavily → SearXNG → Brave → DuckDuckGo 自动选择）",
                        Arrays.asList("auto", "tavily", "searxng", "brave", "duckduckgo", "custom")),
                selectField("fetchProvider", "网页抓取源 (web_fetch)", "builtin（直连 HTML 清洗）/ jina（r.jina.ai Markdown）/ tavily（/extract）",
                        Arrays.asList("builtin", "jina", "tavily")),
                textField("tavilyApiKey", "Tavily API Key", "可选，留空时读取环境变量 TAVILY_API_KEY", true),
                textField("searxngUrl", "SearXNG Base URL", "自建 SearXNG 地址（如 http://127.0.0.1:8080），留空读 SEARXNG_URL", false),
                textField("braveApiKey", "Brave Search API Key", "可选，留空时读取环境变量 BRAVE_API_KEY", true),
                textField("customSearchUrl", "自定义搜索 URL", "支持 {query} 占位符的 JSON 接口", false),
                numberField("fetchTimeoutMs", "抓取超时 (ms)", "单次 HTTP 抓取最大等待时间", 2000, 60000),
                numberField("maxFetchChars", "抓取正文上限 (字符)", "单页返回给模型的最大正文字符数", 2000, 120000)
        )));

        sections.add(section("docParser", "文档解析与 MinerU", "解析 PDF / Office 文档时优先使用 MinerU 高精度排版与 OCR，自动缓存并回落内置解析器", "file-text", 50, Arrays.asList(
                boolField("mineruEnabled", "启用 MinerU 解析引擎", "优先调用 MinerU HTTP 接口将 PDF/文档转为结构化 Markdown"),
                textField("mineruEndpoint", "MinerU 接口地址", "例如 http://127.0.0.1:8000/parse 或云端 MinerU API URL", false),
                textField("mineruApiKey", "MinerU API Key", "可选，传入 Authorization Bearer 鉴权", true)
        )));

        sections.add(section("security", "安全与隐私脱敏", "自动对工具输出与轨迹中的 API Key、Token 及可选个人隐私信息脱敏", "lock", 60, Arrays.asList(
                boolField("secretMaskEnabled", "启用技术密钥脱敏", "自动屏蔽 sk-*、ghp_*、AKIA*、Bearer JWT、私钥及密码字段（保留后 4 位便于排查）"),
                boolField("piiMaskEnabled", "启用个人隐私 (PII) 脱敏", "额外屏蔽手机号、身份证号、邮箱与银行卡号（默认关闭）")
        )));

        sections.add(section("models", "模型元数据与价格同步", "通过内置 models.dev 快照与 24h 异步镜像同步模型上下文、模态与定价信息", "cpu", 70, Arrays.asList(
                boolField("modelsDevSyncEnabled", "启用 models.dev 后台同步", "每 24 小时使用 ETag 异步刷新模型上下文、推理能力与价格表"),
                textField("modelsDevMirrorUrl", "models.dev 镜像地址", "默认 https://models.dev/api.json，可配置国内镜像地址", false)
        )));

        sections.add(section("ragModels", "知识库向量与重排模型", "可选配置 Embedding 与 Reranker；未配置 Embedding 时本地知识库自动以纯 BM25 词法索引运行", "database", 75,
                Collections.<Map<String, Object>>emptyList()));

        if (pluginSections != null && !pluginSections.isEmpty()) {
            sections.addAll(pluginSections);
        }
        return sections;
    }

    private static Map<String, Object> section(String id, String title, String description, String icon,
                                               int order, List<Map<String, Object>> fields) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", id);
        m.put("namespace", id);
        m.put("title", title);
        m.put("description", description);
        m.put("icon", icon);
        m.put("order", Integer.valueOf(order));
        m.put("source", "builtin");
        m.put("fields", fields);
        return m;
    }

    private static Map<String, Object> selectField(String key, String label, String description, List<String> options) {
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("key", key);
        f.put("label", label);
        f.put("description", description);
        f.put("type", "select");
        f.put("options", options);
        return f;
    }

    private static Map<String, Object> numberField(String key, String label, String description, int min, int max) {
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("key", key);
        f.put("label", label);
        f.put("description", description);
        f.put("type", "number");
        f.put("min", Integer.valueOf(min));
        f.put("max", Integer.valueOf(max));
        return f;
    }

    private static Map<String, Object> boolField(String key, String label, String description) {
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("key", key);
        f.put("label", label);
        f.put("description", description);
        f.put("type", "boolean");
        return f;
    }

    private static Map<String, Object> textField(String key, String label, String description, boolean secret) {
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("key", key);
        f.put("label", label);
        f.put("description", description);
        f.put("type", secret ? "password" : "string");
        return f;
    }
}

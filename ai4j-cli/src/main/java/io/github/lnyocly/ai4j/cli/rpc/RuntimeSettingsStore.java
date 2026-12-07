package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.RagModelsConfig;
import io.github.lnyocly.ai4j.coding.shell.DefaultShellProfileProvider;
import io.github.lnyocly.ai4j.coding.shell.ShellProfile;
import io.github.lnyocly.ai4j.document.mineru.MinerUConfig;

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

        Map<String, Object> knowledge = new LinkedHashMap<String, Object>();
        knowledge.put("enabled", Boolean.TRUE);
        knowledge.put("retrievalMode", "TOOL_AUTO");
        values.put("knowledge", knowledge);
        values.put("network", io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.createDefaultSectionMap());

        Map<String, Object> docParser = new LinkedHashMap<String, Object>();
        docParser.put("mineruEnabled", Boolean.FALSE);
        docParser.put("mineruMode", DocumentParserMinerUClient.MODE_AUTO);
        docParser.put("mineruBaseUrl", MinerUConfig.DEFAULT_BASE_URL);
        docParser.put("mineruLiteBaseUrl", MinerUConfig.DEFAULT_LITE_BASE_URL);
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

    void reloadFromDisk() {
        loadFromDisk();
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

    @SuppressWarnings("unchecked")
    Map<String, Object> getSectionMap(String namespace) {
        synchronized (lock) {
            Map<String, Object> sec = values.get(namespace);
            return sec == null ? Collections.<String, Object>emptyMap()
                    : (Map<String, Object>) AppearanceSettingsSupport.deepCopy(sec);
        }
    }

    private List<Map<String, Object>> buildSectionDescriptors(List<Map<String, Object>> pluginSections) {
        return RuntimeSettingsSections.build(detectAvailableShells(), pluginSections);
    }
}

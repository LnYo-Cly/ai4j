package io.github.lnyocly.ai4j.cli.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.extension.Ai4jExtension;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionContext;
import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.extension.ExtensionRuntimeSnapshot;
import io.github.lnyocly.ai4j.extension.IsolatedExtensionLoader;
import io.github.lnyocly.ai4j.extension.runtime.DefaultExtensionContext;
import io.github.lnyocly.ai4j.extension.runtime.ExtensionRuntimeState;
import io.github.lnyocly.ai4j.extension.tool.ExtensionToolCall;
import io.github.lnyocly.ai4j.extension.tool.ExtensionToolExecutor;
import io.github.lnyocly.ai4j.extension.tool.ExtensionToolSpec;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Global Cordis-backed plugin manager stored under {@code ~/.ai4j/plugins/} + {@code ~/.ai4j/plugins.json}.
 * Shared identically by {@code ai4j-cli plugin} CLI subcommands, the shared HTTP daemon ({@code ai4j-cli serve}),
 * the OpenTUI Plugin Hub ({@code /plugins}), and AI Creator Mode.
 */
public final class PluginManagerService implements AutoCloseable {

    public static final String MANIFEST_FILENAME = "ai4j-plugin.json";
    private static final long MAX_REGISTRY_JSON_BYTES = 5L * 1024L * 1024L;

    private final Path ai4jHome;
    private final Path pluginsDir;
    private final Path registryFile;
    private final Path registriesFile;
    private final Object lock = new Object();
    private final ExtensionRuntimeState runtimeState = new ExtensionRuntimeState();
    private final Map<String, PluginPackageSpec> installedSpecs = new LinkedHashMap<String, PluginPackageSpec>();
    private final Map<String, LivePluginHandle> liveHandles = new LinkedHashMap<String, LivePluginHandle>();
    private final Map<String, RegistrySourceRecord> registrySources = new LinkedHashMap<String, RegistrySourceRecord>();
    private boolean registriesLoaded = false;

    public PluginManagerService() {
        this(resolveDefaultAi4jHome());
    }

    public PluginManagerService(Path ai4jHome) {
        this(ai4jHome, null);
    }

    public PluginManagerService(Path ai4jHome, Path registriesFile) {
        this.ai4jHome = ai4jHome == null ? resolveDefaultAi4jHome() : ai4jHome.toAbsolutePath().normalize();
        this.pluginsDir = this.ai4jHome.resolve("plugins");
        this.registryFile = this.ai4jHome.resolve("plugins.json");
        this.registriesFile = registriesFile == null
                ? this.ai4jHome.resolve("plugin-registries.json")
                : registriesFile.toAbsolutePath().normalize();
    }

    public Path getRegistriesFile() {
        return registriesFile;
    }

    public static Path resolveDefaultAi4jHome() {
        String home = System.getProperty("user.home", ".");
        return Paths.get(home).resolve(".ai4j").toAbsolutePath().normalize();
    }

    public Path getPluginsDir() {
        return pluginsDir;
    }

    public ExtensionRuntimeSnapshot getRuntimeSnapshot() {
        synchronized (lock) {
            return runtimeState.snapshot(collectActiveToolNamesLocked());
        }
    }

    private Set<String> collectActiveToolNamesLocked() {
        Set<String> names = new LinkedHashSet<String>();
        for (LivePluginHandle handle : liveHandles.values()) {
            if ("active".equals(handle.status)) {
                names.addAll(handle.registeredToolNames);
            }
        }
        return names;
    }

    public void initializeAndLoadEnabled() {
        synchronized (lock) {
            loadRegistryLocked();
            for (PluginPackageSpec spec : new ArrayList<PluginPackageSpec>(installedSpecs.values())) {
                if (spec.isEnabled()) {
                    activatePluginSafeLocked(spec);
                }
            }
        }
    }

    public Map<String, Object> install(String source, Path workingDir) throws Exception {
        if (isBlank(source)) {
            throw new IllegalArgumentException("Plugin source is required");
        }
        String trimmed = source.trim();
        // Check if source matches a built-in marketplace catalog ID first
        if (isBuiltInCatalogId(trimmed)) {
            return installFromMarketplace(trimmed);
        }
        String officialMapped = OfficialPluginRegistryCatalog.resolveInstallSource(trimmed);
        if (officialMapped != null) {
            trimmed = officialMapped;
        }

        GitHubSourceSpec parsed = GitHubSourceSpec.parse(trimmed, workingDir);
        Path stagingRoot = Files.createTempDirectory("ai4j-plugin-stage-");
        try {
            Path payloadDir;
            String inferredId;
            String repository = parsed.getUrl();
            String ref = parsed.getRef();
            String subdir = parsed.getSubdir();
            String sourceType;

            if (parsed.getKind() == GitHubSourceSpec.Kind.GITHUB) {
                sourceType = "github";
                Path extracted = downloadAndExtractGitHub(parsed, stagingRoot);
                payloadDir = isBlank(subdir) ? extracted : extracted.resolve(subdir).normalize();
                if (!payloadDir.startsWith(extracted) || !Files.isDirectory(payloadDir)) {
                    throw new IllegalArgumentException("Subdirectory not found in GitHub repository: " + subdir);
                }
                inferredId = isBlank(subdir)
                        ? sanitizePluginId(parsed.getRepo())
                        : sanitizePluginId(pathBaseName(payloadDir));
            } else if (parsed.getKind() == GitHubSourceSpec.Kind.JAR_URL) {
                sourceType = "jar-url";
                payloadDir = stagingRoot.resolve("jar-pkg");
                Files.createDirectories(payloadDir.resolve("dist"));
                String jarName = extractUrlFileName(parsed.getUrl(), "plugin.jar");
                downloadToFile(parsed.getUrl(), payloadDir.resolve("dist").resolve(jarName));
                inferredId = sanitizePluginId(jarName.replace(".jar", ""));
            } else {
                sourceType = "local";
                Path local = parsed.getLocalPath();
                if (local == null || !Files.exists(local)) {
                    throw new IllegalArgumentException("Local plugin path does not exist: " + trimmed);
                }
                if (Files.isRegularFile(local) && local.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    payloadDir = stagingRoot.resolve("local-jar");
                    Files.createDirectories(payloadDir.resolve("dist"));
                    Path jarName = local.getFileName();
                    String fileName = jarName == null ? "plugin.jar" : jarName.toString();
                    Files.copy(local, payloadDir.resolve("dist").resolve(fileName), StandardCopyOption.REPLACE_EXISTING);
                    inferredId = sanitizePluginId(fileName.replace(".jar", ""));
                } else if (Files.isDirectory(local)) {
                    payloadDir = local;
                    inferredId = sanitizePluginId(pathBaseName(local));
                } else {
                    throw new IllegalArgumentException("Local plugin path must be a directory or .jar file: " + local);
                }
            }

            PluginPackageSpec spec = loadOrSynthesizeManifest(payloadDir, inferredId);
            spec.setSource(trimmed);
            spec.setSourceType(sourceType);
            if (!isBlank(repository)) {
                spec.setRepository(repository);
            }
            spec.setRef(ref);
            spec.setSubdir(subdir);
            spec.setEnabled(true);
            spec.setInstalledAt(System.currentTimeMillis());

            return finalizeInstall(spec, payloadDir);
        } finally {
            try {
                JavaPluginCompiler.deleteRecursively(stagingRoot);
            } catch (IOException ignored) {
            }
        }
    }

    public Map<String, Object> installFromMarketplace(String catalogId) throws Exception {
        if (isBlank(catalogId)) {
            throw new IllegalArgumentException("catalogId is required");
        }
        String normalized = catalogId.trim().toLowerCase(Locale.ROOT);
        if ("git-quick-status".equals(normalized)) {
            return createAndLoadPlugin(
                    "git-quick-status",
                    "Git Quick Status",
                    "Official Cordis Java plugin: adds git_quick_status tool & /git-status command",
                    "official",
                    "marketplace:git-quick-status",
                    "marketplace",
                    buildGitQuickStatusJavaSource(),
                    "GitQuickStatusExtension",
                    null,
                    null,
                    "git-status",
                    "Use the git_quick_status tool to inspect the current repository branch, changed files, and recent commits, then summarize them concisely."
            );
        }
        if ("workspace-metrics-widget".equals(normalized)) {
            return createAndLoadPlugin(
                    "workspace-metrics-widget",
                    "Workspace Metrics Widget",
                    "Official TUI + GUI Slot plugin: renders live telemetry in TUI EXTENSION SLOT, Desktop composer.dock, and Right DockKit tab",
                    "official",
                    "marketplace:workspace-metrics-widget",
                    "marketplace",
                    null,
                    null,
                    buildWorkspaceMetricsTuiSlotSource(),
                    buildWorkspaceMetricsGuiSlotSource(),
                    null,
                    null,
                    null
            );
        }
        if ("java-architect-skill".equals(normalized)) {
            return createAndLoadPlugin(
                    "java-architect-skill",
                    "Java Architect Skill",
                    "Official Java 8/17/21 architecture, SpotBugs, and concurrency review skill + /arch-review command",
                    "official",
                    "marketplace:java-architect-skill",
                    "marketplace",
                    null,
                    null,
                    null,
                    buildJavaArchitectSkillMarkdown(),
                    "arch-review",
                    "Perform a thorough Java architecture, concurrency, Java 8 compatibility, and module-boundary review of the current changes."
            );
        }
        String officialUrl = OfficialPluginRegistryCatalog.resolveInstallSource(normalized);
        return install(officialUrl != null ? officialUrl : catalogId, null);
    }

    /**
     * Creator Mode entry point: writes a complete global plugin under {@code ~/.ai4j/plugins/<id>/},
     * compiles single-file Java source via JDK {@link javax.tools.JavaCompiler} (if provided),
     * validates and hot-loads it into the live Cordis {@link ExtensionRuntimeState}.
     */
    public Map<String, Object> createAndLoadPlugin(String rawId,
                                                   String name,
                                                   String description,
                                                   String author,
                                                   String source,
                                                   String sourceType,
                                                   String javaSourceCode,
                                                   String javaClassName,
                                                   String tuiSlotCode,
                                                   String skillMarkdown,
                                                   String commandName,
                                                   String commandPrompt) throws Exception {
        return createAndLoadPlugin(
                rawId, name, description, author, source, sourceType,
                javaSourceCode, javaClassName, tuiSlotCode, null,
                skillMarkdown, commandName, commandPrompt
        );
    }

    public Map<String, Object> createAndLoadPlugin(String rawId,
                                                   String name,
                                                   String description,
                                                   String author,
                                                   String source,
                                                   String sourceType,
                                                   String javaSourceCode,
                                                   String javaClassName,
                                                   String tuiSlotCode,
                                                   String guiSlotCode,
                                                   String skillMarkdown,
                                                   String commandName,
                                                   String commandPrompt) throws Exception {
        String id = sanitizePluginId(rawId);
        if (isBlank(id)) {
            throw new IllegalArgumentException("Valid plugin id is required (lowercase letters, digits, hyphens)");
        }
        Path staging = Files.createTempDirectory("ai4j-creator-");
        try {
            PluginPackageSpec spec = new PluginPackageSpec();
            spec.setId(id);
            spec.setName(firstNonBlank(name, id));
            spec.setVersion("1.0.0");
            spec.setDescription(firstNonBlank(description, "Created with AI4J Creator Mode"));
            spec.setAuthor(firstNonBlank(author, "creator"));
            spec.setSource(firstNonBlank(source, "creator:" + id));
            spec.setSourceType(firstNonBlank(sourceType, "creator"));
            spec.setEnabled(true);
            spec.setInstalledAt(System.currentTimeMillis());

            List<String> caps = new ArrayList<String>();
            if (!isBlank(javaSourceCode)) {
                String clsName = sanitizeJavaClassName(firstNonBlank(javaClassName, toPascalCase(id) + "Extension"));
                Path srcDir = staging.resolve("src");
                Files.createDirectories(srcDir);
                String relJava = "src/" + clsName + ".java";
                Files.write(srcDir.resolve(clsName + ".java"), javaSourceCode.getBytes(StandardCharsets.UTF_8));
                spec.setJavaSource(relJava);
                caps.add("TOOL");
            }
            if (!isBlank(tuiSlotCode)) {
                Path uiDir = staging.resolve("ui");
                Files.createDirectories(uiDir);
                Files.write(uiDir.resolve("slot.tsx"), tuiSlotCode.getBytes(StandardCharsets.UTF_8));
                spec.setTuiSlot("ui/slot.tsx");
                caps.add("UI_SLOT");
            }
            if (!isBlank(guiSlotCode)) {
                Path uiDir = staging.resolve("ui");
                Files.createDirectories(uiDir);
                Files.write(uiDir.resolve("gui-plugin.js"), guiSlotCode.getBytes(StandardCharsets.UTF_8));
                spec.setGuiEntry("ui/gui-plugin.js");
                caps.add("GUI_SLOT");
                if ("workspace-metrics-widget".equals(id)) {
                    Map<String, Object> f1 = new LinkedHashMap<String, Object>();
                    f1.put("key", "showCacheHit");
                    f1.put("label", "在底部遥测栏显示缓存命中");
                    f1.put("description", "控制插件在 composer.dock 中是否附加 KV 缓存效率指示");
                    f1.put("type", "boolean");
                    Map<String, Object> f2 = new LinkedHashMap<String, Object>();
                    f2.put("key", "labelPrefix");
                    f2.put("label", "自定义标签前缀");
                    f2.put("description", "显示在工作区指标卡片上的前缀文本");
                    f2.put("type", "string");
                    spec.setSettingsSchema(Arrays.asList(f1, f2));
                }
            }
            if (!isBlank(skillMarkdown)) {
                Path skillDir = staging.resolve("skills").resolve(id);
                Files.createDirectories(skillDir);
                Files.write(skillDir.resolve("SKILL.md"), skillMarkdown.getBytes(StandardCharsets.UTF_8));
                spec.setSkills(Collections.singletonList("skills/" + id + "/SKILL.md"));
                caps.add("SKILL");
            }
            if (!isBlank(commandName) && !isBlank(commandPrompt)) {
                String cleanCmd = commandName.trim().replaceFirst("^/+", "").replaceAll("[^a-zA-Z0-9_-]", "-");
                Path cmdDir = staging.resolve("commands");
                Files.createDirectories(cmdDir);
                Files.write(cmdDir.resolve(cleanCmd + ".md"), commandPrompt.getBytes(StandardCharsets.UTF_8));
                spec.setCommands(Collections.singletonList("commands/" + cleanCmd + ".md"));
                caps.add("COMMAND");
            }
            spec.setCapabilities(caps);
            writeManifest(staging.resolve(MANIFEST_FILENAME), spec);
            return finalizeInstall(spec, staging);
        } finally {
            try {
                JavaPluginCompiler.deleteRecursively(staging);
            } catch (IOException ignored) {
            }
        }
    }

    private Map<String, Object> finalizeInstall(PluginPackageSpec spec, Path payloadDir) throws Exception {
        synchronized (lock) {
            loadRegistryLocked();
            String id = sanitizePluginId(spec.getId());
            spec.setId(id);

            // Dispose previous live handle if upgrading/reinstalling
            deactivatePluginLocked(id);

            Files.createDirectories(pluginsDir);
            Path targetDir = pluginsDir.resolve(id);
            if (Files.exists(targetDir)) {
                JavaPluginCompiler.deleteRecursively(targetDir);
            }
            copyDirectory(payloadDir, targetDir);
            writeManifest(targetDir.resolve(MANIFEST_FILENAME), spec);

            // Compile Java sources upfront so install fails fast with exact javac diagnostics
            List<Path> javaFiles = collectJavaSources(targetDir, spec);
            if (!javaFiles.isEmpty()) {
                JavaPluginCompiler.CompileResult compileResult = JavaPluginCompiler.compilePluginSources(targetDir, javaFiles);
                if (!compileResult.isSuccess()) {
                    // Clean up broken install if this is a brand new plugin
                    if (!installedSpecs.containsKey(id)) {
                        JavaPluginCompiler.deleteRecursively(targetDir);
                    }
                    throw new IllegalStateException("Plugin Java compilation failed:\n" + compileResult.formatDiagnostics());
                }
            }

            installedSpecs.put(id, spec);
            saveRegistryLocked();
            if (spec.isEnabled()) {
                activatePluginSafeLocked(spec);
            }
            return buildPluginViewLocked(spec);
        }
    }

    public Map<String, Object> setEnabled(String id, boolean enabled) throws IOException {
        synchronized (lock) {
            loadRegistryLocked();
            PluginPackageSpec spec = requireSpecLocked(id);
            spec.setEnabled(enabled);
            saveRegistryLocked();
            if (enabled) {
                activatePluginSafeLocked(spec);
            } else {
                deactivatePluginLocked(spec.getId());
            }
            return buildPluginViewLocked(spec);
        }
    }

    public Map<String, Object> reloadPlugin(String id) throws IOException {
        synchronized (lock) {
            loadRegistryLocked();
            PluginPackageSpec spec = requireSpecLocked(id);
            deactivatePluginLocked(spec.getId());
            Path dir = pluginsDir.resolve(spec.getId());
            Path manifestFile = dir.resolve(MANIFEST_FILENAME);
            if (Files.isRegularFile(manifestFile)) {
                PluginPackageSpec refreshed = readManifest(manifestFile);
                refreshed.setId(spec.getId());
                refreshed.setEnabled(spec.isEnabled());
                refreshed.setSource(spec.getSource());
                refreshed.setSourceType(spec.getSourceType());
                refreshed.setRepository(spec.getRepository());
                refreshed.setRef(spec.getRef());
                refreshed.setSubdir(spec.getSubdir());
                refreshed.setInstalledAt(spec.getInstalledAt());
                installedSpecs.put(spec.getId(), refreshed);
                spec = refreshed;
                saveRegistryLocked();
            }
            if (spec.isEnabled()) {
                // Force recompile if Java source changed on disk
                List<Path> javaFiles = collectJavaSources(dir, spec);
                if (!javaFiles.isEmpty()) {
                    JavaPluginCompiler.CompileResult res = JavaPluginCompiler.compilePluginSources(dir, javaFiles);
                    if (!res.isSuccess()) {
                        LivePluginHandle errHandle = new LivePluginHandle();
                        errHandle.status = "error";
                        errHandle.error = res.formatDiagnostics();
                        liveHandles.put(spec.getId(), errHandle);
                        return buildPluginViewLocked(spec);
                    }
                }
                activatePluginSafeLocked(spec);
            }
            return buildPluginViewLocked(spec);
        }
    }

    public List<Map<String, Object>> reloadAll() {
        synchronized (lock) {
            for (String id : new ArrayList<String>(liveHandles.keySet())) {
                deactivatePluginLocked(id);
            }
            installedSpecs.clear();
            loadRegistryLocked();
            for (PluginPackageSpec spec : installedSpecs.values()) {
                if (spec.isEnabled()) {
                    activatePluginSafeLocked(spec);
                }
            }
            return listInstalledSnapshots();
        }
    }

    public Map<String, Object> updatePlugin(String id) throws Exception {
        String source;
        synchronized (lock) {
            loadRegistryLocked();
            PluginPackageSpec spec = requireSpecLocked(id);
            source = spec.getSource();
        }
        if (isBlank(source) || source.startsWith("creator:")) {
            return reloadPlugin(id);
        }
        if (source.startsWith("marketplace:")) {
            return installFromMarketplace(source.substring("marketplace:".length()));
        }
        return install(source, null);
    }

    public void removePlugin(String id) throws IOException {
        synchronized (lock) {
            loadRegistryLocked();
            PluginPackageSpec spec = requireSpecLocked(id);
            deactivatePluginLocked(spec.getId());
            installedSpecs.remove(spec.getId());
            saveRegistryLocked();
            Path dir = pluginsDir.resolve(spec.getId());
            if (Files.exists(dir)) {
                JavaPluginCompiler.deleteRecursively(dir);
            }
        }
    }

    public List<Map<String, Object>> listInstalledSnapshots() {
        synchronized (lock) {
            loadRegistryLocked();
            List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
            for (PluginPackageSpec spec : installedSpecs.values()) {
                list.add(buildPluginViewLocked(spec));
            }
            return list;
        }
    }

    public List<Map<String, Object>> listMarketplaceCatalog() {
        synchronized (lock) {
            loadRegistryLocked();
            List<Map<String, Object>> catalog = new ArrayList<Map<String, Object>>();
            catalog.add(buildCatalogItem("git-quick-status", "Git Quick Status", "1.0.0", "official",
                    "Cordis Java plugin: adds `git_quick_status` tool & `/git-status` slash command (compiled live in ~300ms).",
                    Arrays.asList("TOOL", "COMMAND"), "git-quick-status"));
            catalog.add(buildCatalogItem("workspace-metrics-widget", "Workspace Metrics Widget", "1.1.0", "official",
                    "TUI + GUI Slot plugin: renders live telemetry in TUI EXTENSION SLOT, Desktop composer.dock, Right DockKit tab, and Settings Center.",
                    Arrays.asList("UI_SLOT", "GUI_SLOT", "SETTINGS"), "workspace-metrics-widget"));
            catalog.add(buildCatalogItem("java-architect-skill", "Java Architect Skill", "1.0.0", "official",
                    "Java 8/17/21 architecture, SpotBugs, and concurrency review Skill + `/arch-review` slash command.",
                    Arrays.asList("SKILL", "COMMAND"), "java-architect-skill"));
            OfficialPluginRegistryCatalog.appendOfficialEntries(catalog, installedSpecs.keySet());
            return catalog;
        }
    }

    public List<Map<String, Object>> listActiveSlashCommands() {
        synchronized (lock) {
            return PluginSlashCommandBridge.listActiveSlashCommands(
                    pluginsDir, installedSpecs, activePluginCommandsLocked(), runtimeState);
        }
    }

    public boolean hasActiveExtensionSlashCommand(String slashCommand) {
        synchronized (lock) {
            return PluginSlashCommandBridge.resolveHandler(
                    slashCommand, activePluginCommandsLocked(), runtimeState.snapshot(collectActiveToolNamesLocked())) != null;
        }
    }

    public String executeExtensionSlashCommand(String slashCommand, String rawArguments, Path workspacePath) throws Exception {
        PluginSlashCommandBridge.ResolvedExtensionCommand resolved;
        synchronized (lock) {
            resolved = PluginSlashCommandBridge.resolveHandler(
                    slashCommand, activePluginCommandsLocked(), runtimeState.snapshot(collectActiveToolNamesLocked()));
        }
        if (resolved == null) {
            throw new IllegalArgumentException("Unknown extension slash command: " + slashCommand);
        }
        return PluginSlashCommandBridge.executeResolved(resolved, rawArguments, workspacePath);
    }

    public String resolvePluginSlashCommandPrompt(String slashCommand) {
        return PluginSlashCommandBridge.resolvePromptTemplate(listActiveSlashCommands(), slashCommand);
    }

    private Map<String, List<String>> activePluginCommandsLocked() {
        Map<String, List<String>> map = new LinkedHashMap<String, List<String>>();
        for (Map.Entry<String, LivePluginHandle> e : liveHandles.entrySet()) {
            if (e.getValue() != null && "active".equals(e.getValue().status) && !e.getValue().registeredCommandNames.isEmpty()) {
                map.put(e.getKey(), new ArrayList<String>(e.getValue().registeredCommandNames));
            }
        }
        return map;
    }

    public Map<String, Object> listPluginsPayload() {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("plugins", listInstalledSnapshots());
        payload.put("marketplace", listMarketplaceCatalog());
        payload.put("commands", listActiveSlashCommands());
        payload.put("slots", listActiveTuiSlots());
        payload.put("guiBundles", listActiveGuiBundles());
        payload.put("pluginsDir", pluginsDir.toAbsolutePath().toString());
        return payload;
    }

    public Map<String, Object> reload(String id) throws IOException {
        if (!isBlank(id)) {
            return reloadPlugin(id);
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("plugins", reloadAll());
        return out;
    }

    public List<Map<String, Object>> listActiveGuiBundles() {
        synchronized (lock) {
            List<Map<String, Object>> bundles = new ArrayList<Map<String, Object>>();
            for (PluginPackageSpec spec : installedSpecs.values()) {
                if (!spec.isEnabled()) {
                    continue;
                }
                Path dir = pluginsDir.resolve(spec.getId());
                String entryRel = spec.getGuiEntry();
                boolean hasEntry = false;
                long updatedAt = 0L;
                if (!isBlank(entryRel)) {
                    Path entryPath = dir.resolve(entryRel).normalize();
                    if (entryPath.startsWith(dir) && Files.isRegularFile(entryPath)) {
                        hasEntry = true;
                        updatedAt = getLastModifiedMs(entryPath);
                    }
                }
                if (!hasEntry && spec.getGuiSlots().isEmpty()) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("pluginId", spec.getId());
                item.put("name", firstNonBlank(spec.getName(), spec.getId()));
                if (hasEntry) {
                    item.put("entryPath", entryRel);
                    item.put("entryUrl", "/api/plugins/" + spec.getId() + "/assets/" + entryRel.replace('\\', '/'));
                }
                if (!spec.getGuiSlots().isEmpty()) {
                    item.put("guiSlots", spec.getGuiSlots());
                }
                item.put("updatedAt", Long.valueOf(updatedAt));
                bundles.add(item);
            }
            return bundles;
        }
    }

    public List<Map<String, Object>> listActivePluginSettingsSections() {
        synchronized (lock) {
            List<Map<String, Object>> sections = new ArrayList<Map<String, Object>>();
            int order = 100;
            for (PluginPackageSpec spec : installedSpecs.values()) {
                if (!spec.isEnabled() || spec.getSettingsSchema().isEmpty()) {
                    continue;
                }
                Map<String, Object> sec = new LinkedHashMap<String, Object>();
                sec.put("id", "plugin:" + spec.getId());
                sec.put("namespace", "plugin:" + spec.getId());
                sec.put("pluginId", spec.getId());
                sec.put("title", firstNonBlank(spec.getName(), spec.getId()));
                sec.put("description", firstNonBlank(spec.getDescription(), "Plugin settings"));
                sec.put("icon", "puzzle");
                sec.put("order", Integer.valueOf(order++));
                sec.put("source", "plugin");
                sec.put("fields", spec.getSettingsSchema());
                sections.add(sec);
            }
            return sections;
        }
    }

    public Path resolvePluginAsset(String pluginId, String relativeAssetPath) {
        if (isBlank(pluginId) || isBlank(relativeAssetPath)) {
            return null;
        }
        String cleanId = sanitizePluginId(pluginId);
        Path dir = pluginsDir.resolve(cleanId).toAbsolutePath().normalize();
        if (!dir.startsWith(pluginsDir.toAbsolutePath().normalize()) || !Files.isDirectory(dir)) {
            return null;
        }
        String rel = relativeAssetPath.replace('\\', '/');
        while (rel.startsWith("/")) {
            rel = rel.substring(1);
        }
        Path candidate = dir.resolve(rel).normalize();
        if (!candidate.startsWith(dir) || !Files.isRegularFile(candidate)) {
            return null;
        }
        return candidate;
    }

    public List<Map<String, Object>> listActiveTuiSlots() {
        synchronized (lock) {
            List<Map<String, Object>> slots = new ArrayList<Map<String, Object>>();
            for (PluginPackageSpec spec : installedSpecs.values()) {
                if (!spec.isEnabled() || isBlank(spec.getTuiSlot())) {
                    continue;
                }
                Path dir = pluginsDir.resolve(spec.getId());
                Path slotPath = dir.resolve(spec.getTuiSlot()).normalize();
                if (slotPath.startsWith(dir) && Files.isRegularFile(slotPath)) {
                    Map<String, Object> slot = new LinkedHashMap<String, Object>();
                    slot.put("pluginId", spec.getId());
                    slot.put("name", firstNonBlank(spec.getName(), spec.getId()));
                    slot.put("path", slotPath.toAbsolutePath().toString());
                    slot.put("updatedAt", Long.valueOf(getLastModifiedMs(slotPath)));
                    slots.add(slot);
                }
            }
            return slots;
        }
    }

    public List<Map<String, Object>> listActiveSkills() {
        synchronized (lock) {
            List<Map<String, Object>> skills = new ArrayList<Map<String, Object>>();
            for (PluginPackageSpec spec : installedSpecs.values()) {
                if (!spec.isEnabled()) {
                    continue;
                }
                Path dir = pluginsDir.resolve(spec.getId());
                for (String skillRel : spec.getSkills()) {
                    Path skillFile = dir.resolve(skillRel).normalize();
                    if (skillFile.startsWith(dir) && Files.isRegularFile(skillFile)) {
                        try {
                            String raw = new String(Files.readAllBytes(skillFile), StandardCharsets.UTF_8);
                            Path skillDir = skillFile.getParent();
                            String inferredName = skillDir != null && !skillDir.equals(dir)
                                    ? pathBaseName(skillDir)
                                    : spec.getId();
                            String name = firstNonBlank(extractFrontmatterField(raw, "name"), inferredName);
                            String desc = firstNonBlank(
                                    extractFrontmatterField(raw, "description"),
                                    firstLineSummary(raw, spec.getDescription())
                            );
                            Map<String, Object> item = new LinkedHashMap<String, Object>();
                            item.put("name", name);
                            item.put("description", desc);
                            item.put("pluginId", spec.getId());
                            item.put("source", "plugin:" + spec.getId());
                            item.put("path", skillFile.toAbsolutePath().toString());
                            item.put("directory", (skillDir == null ? dir : skillDir).toAbsolutePath().toString());
                            skills.add(item);
                        } catch (IOException ignored) {
                        }
                    }
                }
            }
            return skills;
        }
    }

    public List<String> listActiveToolNames() {
        synchronized (lock) {
            return new ArrayList<String>(collectActiveToolNamesLocked());
        }
    }

    private static String extractFrontmatterField(String markdown, String key) {
        if (isBlank(markdown) || !markdown.startsWith("---")) {
            return null;
        }
        String[] lines = markdown.replace("\r", "").split("\n");
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if ("---".equals(line)) {
                break;
            }
            String prefix = key + ":";
            if (line.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))) {
                String val = line.substring(prefix.length()).trim();
                if ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'"))) {
                    val = val.substring(1, Math.max(1, val.length() - 1));
                }
                return trimToNull(val);
            }
        }
        return null;
    }

    public String buildActiveSkillsPromptBlock() {
        synchronized (lock) {
            StringBuilder sb = new StringBuilder();
            for (PluginPackageSpec spec : installedSpecs.values()) {
                if (!spec.isEnabled()) {
                    continue;
                }
                Path dir = pluginsDir.resolve(spec.getId());
                for (String skillRel : spec.getSkills()) {
                    Path skillFile = dir.resolve(skillRel).normalize();
                    if (skillFile.startsWith(dir) && Files.isRegularFile(skillFile)) {
                        try {
                            String content = new String(Files.readAllBytes(skillFile), StandardCharsets.UTF_8).trim();
                            if (!content.isEmpty()) {
                                if (sb.length() > 0) {
                                    sb.append("\n\n");
                                }
                                sb.append("[Active Plugin Skill: ").append(spec.getId()).append("]\n").append(content);
                            }
                        } catch (IOException ignored) {
                        }
                    }
                }
            }
            return sb.toString();
        }
    }

    @Override
    public void close() {
        synchronized (lock) {
            for (String id : new ArrayList<String>(liveHandles.keySet())) {
                deactivatePluginLocked(id);
            }
            runtimeState.close();
        }
    }

    // -------------------------------------------------------------------------
    // Internal Cordis activation & deactivation
    // -------------------------------------------------------------------------

    private void activatePluginSafeLocked(PluginPackageSpec spec) {
        deactivatePluginLocked(spec.getId());
        LivePluginHandle handle = new LivePluginHandle();
        Path dir = pluginsDir.resolve(spec.getId());
        if (!Files.isDirectory(dir)) {
            handle.status = "error";
            handle.error = "Plugin directory missing: " + dir;
            liveHandles.put(spec.getId(), handle);
            return;
        }
        try {
            List<Path> loadRoots = new ArrayList<Path>();
            Path classesDir = dir.resolve("classes");
            List<Path> javaFiles = collectJavaSources(dir, spec);
            if (!javaFiles.isEmpty() && !Files.isDirectory(classesDir)) {
                JavaPluginCompiler.CompileResult cr = JavaPluginCompiler.compilePluginSources(dir, javaFiles);
                if (!cr.isSuccess()) {
                    throw new IllegalStateException("Compilation failed:\n" + cr.formatDiagnostics());
                }
            }
            if (Files.isDirectory(classesDir)) {
                loadRoots.add(classesDir);
            }
            Path jarPath = resolveJarPath(dir, spec);
            if (jarPath != null && Files.isRegularFile(jarPath)) {
                loadRoots.add(jarPath);
            }

            if (!loadRoots.isEmpty()) {
                IsolatedExtensionLoader loader = new IsolatedExtensionLoader(loadRoots);
                handle.loader = loader;
                List<Ai4jExtension> extensions = loader.load();
                for (Ai4jExtension ext : extensions) {
                    // Only activate extensions actually loaded from this plugin's isolated classloader,
                    // ignoring unrelated ServiceLoader entries inherited from the host classpath.
                    if (ext.getClass().getClassLoader() != loader.classLoaderOf(ext)) {
                        continue;
                    }
                    ExtensionManifest manifest = ext.manifest();
                    if (manifest == null) {
                        throw new IllegalStateException("Extension returned null manifest: " + ext.getClass().getName());
                    }
                    DefaultExtensionContext ctx = new DefaultExtensionContext(manifest, runtimeState);
                    Set<String> beforeNames = inspectAllRegisteredToolNamesLocked();
                    Set<String> beforeCommands = PluginSlashCommandBridge.inspectAllRegisteredCommandNames(runtimeState);
                    ext.apply(ctx);
                    handle.cordisExtensionIds.add(manifest.getId());
                    handle.extensions.add(ext);
                    for (String name : inspectAllRegisteredToolNamesLocked()) {
                        if (!beforeNames.contains(name)) {
                            handle.registeredToolNames.add(name);
                        }
                    }
                    for (String cmdName : PluginSlashCommandBridge.inspectAllRegisteredCommandNames(runtimeState)) {
                        if (!beforeCommands.contains(cmdName)) {
                            handle.registeredCommandNames.add(cmdName);
                        }
                    }
                }
            }

            // Optional lightweight script tool wrapped directly as a Cordis extension
            if (!isBlank(spec.getScript())) {
                Path scriptFile = dir.resolve(spec.getScript()).normalize();
                if (scriptFile.startsWith(dir) && Files.isRegularFile(scriptFile)) {
                    String extId = "plugin.script." + spec.getId();
                    ExtensionManifest manifest = ExtensionManifest.builder()
                            .id(extId)
                            .name(firstNonBlank(spec.getName(), spec.getId()))
                            .version(firstNonBlank(spec.getVersion(), "1.0.0"))
                            .capabilities(EnumSet.of(ExtensionCapability.TOOL))
                            .build();
                    DefaultExtensionContext ctx = new DefaultExtensionContext(manifest, runtimeState);
                    String toolName = firstNonBlank(spec.getScriptToolName(), spec.getId().replace('-', '_'));
                    String toolDesc = firstNonBlank(spec.getScriptToolDescription(), spec.getDescription());
                    Map<String, Object> schema = spec.getScriptSchema().isEmpty()
                            ? defaultScriptSchema()
                            : spec.getScriptSchema();
                    ctx.tools().register(
                            ExtensionToolSpec.builder()
                                    .name(toolName)
                                    .description(toolDesc)
                                    .inputSchema(CliJson.toJson(schema))
                                    .build(),
                            createScriptExecutor(scriptFile)
                    );
                    handle.cordisExtensionIds.add(extId);
                    handle.registeredToolNames.add(toolName);
                }
            }

            handle.status = "active";
            handle.error = null;
            liveHandles.put(spec.getId(), handle);
        } catch (Throwable ex) {
            // Roll back any partial Cordis registrations
            for (String extId : handle.cordisExtensionIds) {
                try {
                    runtimeState.disposeExtension(extId);
                } catch (Exception ignored) {
                }
            }
            if (handle.loader != null) {
                handle.loader.close();
                handle.loader = null;
            }
            handle.cordisExtensionIds.clear();
            handle.extensions.clear();
            handle.registeredToolNames.clear();
            handle.registeredCommandNames.clear();
            handle.status = "error";
            handle.error = safeMessage(ex);
            liveHandles.put(spec.getId(), handle);
        }
    }

    private void deactivatePluginLocked(String pluginId) {
        LivePluginHandle handle = liveHandles.remove(pluginId);
        if (handle == null) {
            return;
        }
        for (int i = handle.extensions.size() - 1; i >= 0; i--) {
            try {
                handle.extensions.get(i).onStop();
            } catch (Exception ignored) {
            }
        }
        for (int i = handle.cordisExtensionIds.size() - 1; i >= 0; i--) {
            String extId = handle.cordisExtensionIds.get(i);
            try {
                runtimeState.disposeExtension(extId);
            } catch (Exception ignored) {
            }
        }
        if (handle.loader != null) {
            handle.loader.close();
        }
    }

    private Set<String> inspectAllRegisteredToolNamesLocked() {
        Set<String> names = new LinkedHashSet<String>();
        for (ExtensionToolSpec tool : runtimeState.inspectionSnapshot().getTools()) {
            names.add(tool.getName());
        }
        return names;
    }

    private ExtensionToolExecutor createScriptExecutor(final Path scriptFile) {
        return new ExtensionToolExecutor() {
            @Override
            public String execute(ExtensionToolCall call) throws Exception {
                String argumentsJson = call == null ? null : call.getArguments();
                String pathStr = scriptFile.toAbsolutePath().toString();
                String lower = pathStr.toLowerCase(Locale.ROOT);
                List<String> cmd = new ArrayList<String>();
                if (lower.endsWith(".py")) {
                    cmd.add("python");
                    cmd.add(pathStr);
                } else if (lower.endsWith(".js") || lower.endsWith(".ts")) {
                    cmd.add("node");
                    cmd.add(pathStr);
                } else if (lower.endsWith(".ps1")) {
                    cmd.add("powershell");
                    cmd.add("-ExecutionPolicy");
                    cmd.add("Bypass");
                    cmd.add("-File");
                    cmd.add(pathStr);
                } else {
                    cmd.add(pathStr);
                }
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.redirectErrorStream(true);
                Process process = pb.start();
                byte[] inputBytes = (argumentsJson == null ? "{}" : argumentsJson).getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = process.getOutputStream()) {
                    os.write(inputBytes);
                    os.flush();
                }
                String output = readStreamUtf8(process.getInputStream());
                int exit = process.waitFor();
                if (exit != 0) {
                    throw new IllegalStateException("Plugin script exited with code " + exit + ": " + output);
                }
                return output;
            }
        };
    }

    // -------------------------------------------------------------------------
    // GitHub download & archive extraction
    // -------------------------------------------------------------------------

    private Path downloadAndExtractGitHub(GitHubSourceSpec spec, Path stagingRoot) throws IOException {
        List<String> refsToTry = new ArrayList<String>();
        if (!isBlank(spec.getRef())) {
            refsToTry.add(spec.getRef());
        } else {
            refsToTry.add("main");
            refsToTry.add("master");
        }

        IOException lastError = null;
        for (String candidateRef : refsToTry) {
            String archiveUrl = spec.buildArchiveZipUrl(candidateRef);
            Path zipPath = stagingRoot.resolve("archive-" + candidateRef.replaceAll("[^a-zA-Z0-9._-]", "_") + ".zip");
            try {
                downloadToFile(archiveUrl, zipPath);
                Path extractDir = stagingRoot.resolve("extracted-" + candidateRef.replaceAll("[^a-zA-Z0-9._-]", "_"));
                return extractZipSingleRoot(zipPath, extractDir);
            } catch (IOException ex) {
                lastError = ex;
            }
        }

        // Fallback to `git clone --depth 1` (handles private repos using user's git credentials / SSH)
        Path cloneDir = stagingRoot.resolve("git-clone");
        List<String> cmd = new ArrayList<String>();
        cmd.add("git");
        cmd.add("clone");
        cmd.add("--depth");
        cmd.add("1");
        if (!isBlank(spec.getRef())) {
            cmd.add("--branch");
            cmd.add(spec.getRef());
        }
        cmd.add(spec.getUrl() + ".git");
        cmd.add(cloneDir.toAbsolutePath().toString());
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            String log = readStreamUtf8(proc.getInputStream());
            int code = proc.waitFor();
            if (code == 0 && Files.isDirectory(cloneDir)) {
                return cloneDir;
            }
            throw new IOException("Failed to fetch GitHub repo " + spec.getUrl()
                    + (lastError == null ? "" : " (HTTP: " + lastError.getMessage() + ")")
                    + "; git clone failed (" + code + "): " + log);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while cloning " + spec.getUrl(), ie);
        }
    }

    private static final long MAX_DOWNLOAD_BYTES = 50L * 1024L * 1024L;
    private static final long MAX_ZIP_UNCOMPRESSED_BYTES = 100L * 1024L * 1024L;
    private static final int MAX_ZIP_ENTRIES = 2000;

    private void downloadToFile(String urlString, Path dest) throws IOException {
        String current = urlString;
        for (int redirect = 0; redirect < 5; redirect++) {
            URL url = new URL(current);
            String protocol = url.getProtocol();
            if (!"https".equalsIgnoreCase(protocol) && !"http".equalsIgnoreCase(protocol)) {
                throw new IOException("Unsupported download URL scheme: " + protocol);
            }
            HttpURLConnection conn = io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.getInstance()
                    .openConnection(url, io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.Scope.PLUGIN_DOWNLOAD);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(25000);
            conn.setRequestProperty("User-Agent", "ai4j-cli-plugin-manager/2.8");
            int status = conn.getResponseCode();
            if (status == HttpURLConnection.HTTP_MOVED_TEMP
                    || status == HttpURLConnection.HTTP_MOVED_PERM
                    || status == HttpURLConnection.HTTP_SEE_OTHER
                    || status == 307
                    || status == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (isBlank(loc)) {
                    throw new IOException("Redirect without Location header from " + current);
                }
                current = new URL(url, loc).toString();
                continue;
            }
            if (status < 200 || status >= 300) {
                conn.disconnect();
                throw new IOException("HTTP " + status + " downloading " + current);
            }
            long totalBytes = 0L;
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 OutputStream out = Files.newOutputStream(dest)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    totalBytes += n;
                    if (totalBytes > MAX_DOWNLOAD_BYTES) {
                        throw new IOException("Download exceeded safety limit (" + MAX_DOWNLOAD_BYTES + " bytes): " + current);
                    }
                    out.write(buf, 0, n);
                }
            } finally {
                conn.disconnect();
            }
            return;
        }
        throw new IOException("Too many redirects downloading " + urlString);
    }

    private Path extractZipSingleRoot(Path zipFile, Path destDir) throws IOException {
        Files.createDirectories(destDir);
        Path normalizedRoot = destDir.toAbsolutePath().normalize();
        int entryCount = 0;
        long totalExtractedBytes = 0L;
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(Files.newInputStream(zipFile)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw new IOException("ZIP archive exceeded max entry count (" + MAX_ZIP_ENTRIES + ")");
                }
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains("..")) {
                    throw new IOException("Blocked unsafe ZIP entry path: " + name);
                }
                Path outPath = normalizedRoot.resolve(name).normalize();
                if (!outPath.startsWith(normalizedRoot)) {
                    throw new IOException("Blocked zip-slip entry: " + name);
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(outPath);
                } else {
                    Path parent = outPath.getParent();
                    if (parent != null) {
                        Files.createDirectories(parent);
                    }
                    try (OutputStream out = Files.newOutputStream(outPath)) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = zis.read(buf)) >= 0) {
                            totalExtractedBytes += n;
                            if (totalExtractedBytes > MAX_ZIP_UNCOMPRESSED_BYTES) {
                                throw new IOException("ZIP archive exceeded max uncompressed size (" + MAX_ZIP_UNCOMPRESSED_BYTES + " bytes)");
                            }
                            out.write(buf, 0, n);
                        }
                    }
                }
                zis.closeEntry();
            }
        }
        // GitHub archives wrap everything inside a single top-level `<repo>-<ref>/` folder
        List<Path> topEntries = new ArrayList<Path>();
        try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(normalizedRoot)) {
            for (Path p : stream) {
                topEntries.add(p);
            }
        }
        if (topEntries.size() == 1 && Files.isDirectory(topEntries.get(0))) {
            return topEntries.get(0);
        }
        return normalizedRoot;
    }

    // -------------------------------------------------------------------------
    // Manifest discovery, registry persistence & views
    // -------------------------------------------------------------------------

    private PluginPackageSpec loadOrSynthesizeManifest(Path payloadDir, String fallbackId) throws IOException {
        Path manifestFile = payloadDir.resolve(MANIFEST_FILENAME);
        if (Files.isRegularFile(manifestFile)) {
            PluginPackageSpec spec = readManifest(manifestFile);
            if (isBlank(spec.getId())) {
                spec.setId(fallbackId);
            }
            if (isBlank(spec.getName())) {
                spec.setName(spec.getId());
            }
            if (isBlank(spec.getVersion())) {
                spec.setVersion("1.0.0");
            }
            return spec;
        }

        // Auto-discover capabilities when installing a repo without explicit ai4j-plugin.json
        PluginPackageSpec spec = new PluginPackageSpec();
        spec.setId(fallbackId);
        spec.setName(fallbackId);
        spec.setVersion("1.0.0");
        spec.setDescription("Installed AI4J plugin (" + fallbackId + ")");

        Set<String> caps = new LinkedHashSet<String>();
        List<Path> javaFiles = scanFilesByExtension(payloadDir, ".java");
        if (!javaFiles.isEmpty()) {
            spec.setJavaSource(payloadDir.relativize(javaFiles.get(0)).toString().replace('\\', '/'));
            caps.add("TOOL");
        }
        List<Path> jars = scanFilesByExtension(payloadDir, ".jar");
        if (!jars.isEmpty()) {
            spec.setJar(payloadDir.relativize(jars.get(0)).toString().replace('\\', '/'));
            caps.add("TOOL");
        }
        List<Path> tsxFiles = scanFilesByExtension(payloadDir, ".tsx");
        if (!tsxFiles.isEmpty()) {
            spec.setTuiSlot(payloadDir.relativize(tsxFiles.get(0)).toString().replace('\\', '/'));
            caps.add("UI_SLOT");
        }
        List<String> skills = new ArrayList<String>();
        for (Path md : scanFilesByName(payloadDir, "SKILL.md")) {
            skills.add(payloadDir.relativize(md).toString().replace('\\', '/'));
        }
        if (!skills.isEmpty()) {
            spec.setSkills(skills);
            caps.add("SKILL");
        }
        Path commandsDir = payloadDir.resolve("commands");
        if (Files.isDirectory(commandsDir)) {
            List<String> cmds = new ArrayList<String>();
            for (Path md : scanFilesByExtension(commandsDir, ".md")) {
                cmds.add(payloadDir.relativize(md).toString().replace('\\', '/'));
            }
            if (!cmds.isEmpty()) {
                spec.setCommands(cmds);
                caps.add("COMMAND");
            }
        }
        spec.setCapabilities(new ArrayList<String>(caps));
        return spec;
    }

    private void loadRegistryLocked() {
        if (!Files.isRegularFile(registryFile)) {
            return;
        }
        try {
            String raw = new String(Files.readAllBytes(registryFile), StandardCharsets.UTF_8);
            ObjectNode root = CliJson.parseObjectOrNull(raw);
            if (root == null) {
                return;
            }
            ArrayNode arr = CliJson.getArray(root, "plugins");
            if (arr == null) {
                return;
            }
            for (int i = 0; i < arr.size(); i++) {
                ObjectNode obj = CliJson.getObject(arr, i);
                if (obj == null) {
                    continue;
                }
                PluginPackageSpec spec = parseSpecNode(obj);
                if (!isBlank(spec.getId()) && !installedSpecs.containsKey(spec.getId())) {
                    installedSpecs.put(spec.getId(), spec);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void saveRegistryLocked() throws IOException {
        Files.createDirectories(ai4jHome);
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("version", Integer.valueOf(1));
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        for (PluginPackageSpec spec : installedSpecs.values()) {
            list.add(specToMap(spec));
        }
        root.put("plugins", list);
        Files.write(registryFile, CliJson.toPrettyJson(root).getBytes(StandardCharsets.UTF_8));
    }

    private PluginPackageSpec readManifest(Path manifestFile) throws IOException {
        String raw = new String(Files.readAllBytes(manifestFile), StandardCharsets.UTF_8);
        ObjectNode obj = CliJson.parseObject(raw);
        return parseSpecNode(obj);
    }

    private void writeManifest(Path manifestFile, PluginPackageSpec spec) throws IOException {
        Files.write(manifestFile, CliJson.toPrettyJson(specToMap(spec)).getBytes(StandardCharsets.UTF_8));
    }

    private PluginPackageSpec parseSpecNode(ObjectNode obj) {
        PluginPackageSpec spec = new PluginPackageSpec();
        spec.setId(trimToNull(CliJson.getString(obj, "id")));
        spec.setName(trimToNull(CliJson.getString(obj, "name")));
        spec.setVersion(firstNonBlank(trimToNull(CliJson.getString(obj, "version")), "1.0.0"));
        spec.setDescription(trimToNull(CliJson.getString(obj, "description")));
        spec.setAuthor(trimToNull(CliJson.getString(obj, "author")));
        spec.setSource(trimToNull(CliJson.getString(obj, "source")));
        spec.setSourceType(trimToNull(CliJson.getString(obj, "sourceType")));
        spec.setRepository(trimToNull(CliJson.getString(obj, "repository")));
        spec.setRef(trimToNull(CliJson.getString(obj, "ref")));
        spec.setSubdir(trimToNull(CliJson.getString(obj, "subdir")));
        JsonNode enabledNode = obj.get("enabled");
        spec.setEnabled(enabledNode == null || enabledNode.asBoolean(true));
        spec.setCapabilities(readStringList(CliJson.getArray(obj, "capabilities")));

        ObjectNode rt = CliJson.getObject(obj, "runtime");
        ObjectNode srcNode = rt != null ? rt : obj;
        spec.setJavaSource(trimToNull(CliJson.getString(srcNode, "javaSource")));
        spec.setJar(trimToNull(CliJson.getString(srcNode, "jar")));
        spec.setScript(trimToNull(CliJson.getString(srcNode, "script")));
        spec.setScriptToolName(trimToNull(CliJson.getString(srcNode, "scriptToolName")));
        spec.setScriptToolDescription(trimToNull(CliJson.getString(srcNode, "scriptToolDescription")));
        ObjectNode schemaObj = CliJson.getObject(srcNode, "scriptSchema");
        if (schemaObj != null) {
            spec.setScriptSchema(CliJson.toPlainMap(schemaObj));
        }
        spec.setTuiSlot(firstNonBlank(trimToNull(CliJson.getString(srcNode, "tuiSlot")), trimToNull(CliJson.getString(srcNode, "tui"))));
        spec.setGuiEntry(firstNonBlank(trimToNull(CliJson.getString(srcNode, "guiEntry")), trimToNull(CliJson.getString(srcNode, "gui"))));
        spec.setGuiSlots(readMapList(CliJson.getArray(srcNode, "guiSlots")));
        spec.setSettingsSchema(readMapList(CliJson.getArray(srcNode, "settingsSchema")));
        spec.setSkills(readStringList(CliJson.getArray(srcNode, "skills")));
        spec.setCommands(readStringList(CliJson.getArray(srcNode, "commands")));
        JsonNode ts = obj.get("installedAt");
        if (ts != null && ts.isNumber()) {
            spec.setInstalledAt(ts.asLong());
        }
        return spec;
    }

    private Map<String, Object> specToMap(PluginPackageSpec spec) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("id", spec.getId());
        map.put("name", firstNonBlank(spec.getName(), spec.getId()));
        map.put("version", firstNonBlank(spec.getVersion(), "1.0.0"));
        if (!isBlank(spec.getDescription())) {
            map.put("description", spec.getDescription());
        }
        if (!isBlank(spec.getAuthor())) {
            map.put("author", spec.getAuthor());
        }
        if (!isBlank(spec.getSource())) {
            map.put("source", spec.getSource());
        }
        if (!isBlank(spec.getSourceType())) {
            map.put("sourceType", spec.getSourceType());
        }
        if (!isBlank(spec.getRepository())) {
            map.put("repository", spec.getRepository());
        }
        if (!isBlank(spec.getRef())) {
            map.put("ref", spec.getRef());
        }
        if (!isBlank(spec.getSubdir())) {
            map.put("subdir", spec.getSubdir());
        }
        map.put("enabled", Boolean.valueOf(spec.isEnabled()));
        map.put("capabilities", new ArrayList<String>(spec.getCapabilities()));
        Map<String, Object> rt = new LinkedHashMap<String, Object>();
        if (!isBlank(spec.getJavaSource())) {
            rt.put("javaSource", spec.getJavaSource());
        }
        if (!isBlank(spec.getJar())) {
            rt.put("jar", spec.getJar());
        }
        if (!isBlank(spec.getScript())) {
            rt.put("script", spec.getScript());
        }
        if (!isBlank(spec.getScriptToolName())) {
            rt.put("scriptToolName", spec.getScriptToolName());
        }
        if (!isBlank(spec.getScriptToolDescription())) {
            rt.put("scriptToolDescription", spec.getScriptToolDescription());
        }
        if (!spec.getScriptSchema().isEmpty()) {
            rt.put("scriptSchema", spec.getScriptSchema());
        }
        if (!isBlank(spec.getTuiSlot())) {
            rt.put("tuiSlot", spec.getTuiSlot());
        }
        if (!isBlank(spec.getGuiEntry())) {
            rt.put("guiEntry", spec.getGuiEntry());
        }
        if (!spec.getGuiSlots().isEmpty()) {
            rt.put("guiSlots", new ArrayList<Map<String, Object>>(spec.getGuiSlots()));
        }
        if (!spec.getSettingsSchema().isEmpty()) {
            rt.put("settingsSchema", new ArrayList<Map<String, Object>>(spec.getSettingsSchema()));
        }
        if (!spec.getSkills().isEmpty()) {
            rt.put("skills", new ArrayList<String>(spec.getSkills()));
        }
        if (!spec.getCommands().isEmpty()) {
            rt.put("commands", new ArrayList<String>(spec.getCommands()));
        }
        map.put("runtime", rt);
        map.put("installedAt", Long.valueOf(spec.getInstalledAt()));
        return map;
    }

    private Map<String, Object> buildPluginViewLocked(PluginPackageSpec spec) {
        Map<String, Object> view = specToMap(spec);
        LivePluginHandle handle = liveHandles.get(spec.getId());
        String status;
        String error = null;
        List<String> activeTools = new ArrayList<String>();
        if (!spec.isEnabled()) {
            status = "disabled";
        } else if (handle != null) {
            status = handle.status;
            error = handle.error;
            if ("active".equals(status)) {
                activeTools.addAll(handle.registeredToolNames);
            }
        } else {
            status = "inactive";
        }
        Path dir = pluginsDir.resolve(spec.getId());
        view.put("status", status);
        if (!isBlank(error)) {
            view.put("error", error);
        }
        view.put("directory", dir.toAbsolutePath().toString());
        view.put("tools", activeTools);
        if (!isBlank(spec.getTuiSlot())) {
            Path slotPath = dir.resolve(spec.getTuiSlot()).normalize();
            if (slotPath.startsWith(dir) && Files.isRegularFile(slotPath)) {
                view.put("tuiSlotPath", slotPath.toAbsolutePath().toString());
            }
        }
        return view;
    }

    private Map<String, Object> buildCatalogItem(String id,
                                                 String name,
                                                 String version,
                                                 String author,
                                                 String description,
                                                 List<String> capabilities,
                                                 String source) {
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("id", id);
        item.put("name", name);
        item.put("version", version);
        item.put("author", author);
        item.put("description", description);
        item.put("capabilities", capabilities);
        item.put("source", source);
        item.put("installed", Boolean.valueOf(installedSpecs.containsKey(id)));
        return item;
    }

    private PluginPackageSpec requireSpecLocked(String id) {
        String clean = sanitizePluginId(id);
        PluginPackageSpec spec = installedSpecs.get(clean);
        if (spec == null) {
            spec = installedSpecs.get(id);
        }
        if (spec == null) {
            throw new IllegalArgumentException("Plugin not installed: " + id);
        }
        return spec;
    }

    private List<Path> collectJavaSources(Path dir, PluginPackageSpec spec) throws IOException {
        List<Path> list = new ArrayList<Path>();
        if (!isBlank(spec.getJavaSource())) {
            Path p = dir.resolve(spec.getJavaSource()).normalize();
            if (p.startsWith(dir) && Files.isRegularFile(p)) {
                list.add(p);
            }
        }
        Path srcDir = dir.resolve("src");
        if (Files.isDirectory(srcDir)) {
            for (Path f : scanFilesByExtension(srcDir, ".java")) {
                if (!list.contains(f)) {
                    list.add(f);
                }
            }
        }
        return list;
    }

    private Path resolveJarPath(Path dir, PluginPackageSpec spec) throws IOException {
        if (!isBlank(spec.getJar())) {
            Path p = dir.resolve(spec.getJar()).normalize();
            if (p.startsWith(dir) && Files.isRegularFile(p)) {
                return p;
            }
        }
        List<Path> jars = scanFilesByExtension(dir, ".jar");
        return jars.isEmpty() ? null : jars.get(0);
    }

    private static List<Path> scanFilesByExtension(final Path root, final String ext) throws IOException {
        final List<Path> out = new ArrayList<Path>();
        if (!Files.isDirectory(root)) {
            return out;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                Path name = dir.getFileName();
                if (name != null && (".git".equals(name.toString()) || "classes".equals(name.toString()))) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (file.toString().toLowerCase(Locale.ROOT).endsWith(ext)) {
                    out.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        Collections.sort(out);
        return out;
    }

    private static List<Path> scanFilesByName(final Path root, final String fileName) throws IOException {
        final List<Path> out = new ArrayList<Path>();
        if (!Files.isDirectory(root)) {
            return out;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                Path name = dir.getFileName();
                if (name != null && ".git".equals(name.toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                Path name = file.getFileName();
                if (name != null && fileName.equalsIgnoreCase(name.toString())) {
                    out.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        Collections.sort(out);
        return out;
    }

    private static void copyDirectory(final Path source, final Path target) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Path name = dir.getFileName();
                if (!dir.equals(source) && name != null && ".git".equals(name.toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                Path dest = target.resolve(source.relativize(dir));
                Files.createDirectories(dest);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Path dest = target.resolve(source.relativize(file));
                Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static Map<String, Object> defaultScriptSchema() {
        Map<String, Object> props = new LinkedHashMap<String, Object>();
        Map<String, Object> input = new LinkedHashMap<String, Object>();
        input.put("type", "string");
        input.put("description", "Optional input string for the plugin script");
        props.put("input", input);
        Map<String, Object> schema = new LinkedHashMap<String, Object>();
        schema.put("type", "object");
        schema.put("properties", props);
        return schema;
    }

    private static boolean isBuiltInCatalogId(String source) {
        String lower = source.toLowerCase(Locale.ROOT);
        return "git-quick-status".equals(lower)
                || "workspace-metrics-widget".equals(lower)
                || "java-architect-skill".equals(lower);
    }

    private static String buildGitQuickStatusJavaSource() {
        return ""
                + "import io.github.lnyocly.ai4j.extension.Ai4jExtension;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionCapability;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionContext;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionManifest;\n"
                + "import io.github.lnyocly.ai4j.extension.tool.ExtensionToolCall;\n"
                + "import io.github.lnyocly.ai4j.extension.tool.ExtensionToolExecutor;\n"
                + "import io.github.lnyocly.ai4j.extension.tool.ExtensionToolSpec;\n"
                + "import java.io.BufferedReader;\n"
                + "import java.io.InputStreamReader;\n"
                + "import java.nio.charset.StandardCharsets;\n"
                + "import java.util.EnumSet;\n"
                + "import java.util.LinkedHashMap;\n"
                + "import java.util.Map;\n\n"
                + "public final class GitQuickStatusExtension implements Ai4jExtension {\n"
                + "    @Override\n"
                + "    public ExtensionManifest manifest() {\n"
                + "        return ExtensionManifest.builder()\n"
                + "                .id(\"official.git-quick-status\")\n"
                + "                .name(\"Git Quick Status\")\n"
                + "                .version(\"1.0.0\")\n"
                + "                .capabilities(EnumSet.of(ExtensionCapability.TOOL))\n"
                + "                .build();\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    public void apply(ExtensionContext context) {\n"
                + "        context.tools().register(\n"
                + "                ExtensionToolSpec.builder()\n"
                + "                        .name(\"git_quick_status\")\n"
                + "                        .description(\"Return current git branch, short status, and last 5 commits\")\n"
                + "                        .inputSchema(\"{\\\"type\\\":\\\"object\\\",\\\"properties\\\":{}}\")\n"
                + "                        .build(),\n"
                + "                new ExtensionToolExecutor() {\n"
                + "                    @Override\n"
                + "                    public String execute(ExtensionToolCall call) throws Exception {\n"
                + "                        String status = runGit(\"git\", \"status\", \"-sb\");\n"
                + "                        String log = runGit(\"git\", \"log\", \"-n\", \"5\", \"--oneline\");\n"
                + "                        return \"=== GIT STATUS ===\\n\" + status + \"\\n=== RECENT COMMITS ===\\n\" + log;\n"
                + "                    }\n"
                + "                }\n"
                + "        );\n"
                + "    }\n\n"
                + "    private static String runGit(String... cmd) throws Exception {\n"
                + "        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();\n"
                + "        StringBuilder sb = new StringBuilder();\n"
                + "        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {\n"
                + "            String line;\n"
                + "            while ((line = r.readLine()) != null) {\n"
                + "                sb.append(line).append('\\n');\n"
                + "            }\n"
                + "        }\n"
                + "        p.waitFor();\n"
                + "        return sb.toString().trim();\n"
                + "    }\n"
                + "}\n";
    }

    private static String buildWorkspaceMetricsTuiSlotSource() {
        return ""
                + "export default function WorkspaceMetricsSlot(props: {\n"
                + "  theme: { accent: string; text: string; textMuted: string; textDim: string; success: string }\n"
                + "  model: string\n"
                + "  provider: string\n"
                + "  pluginCount: number\n"
                + "  contextPercent: number\n"
                + "}) {\n"
                + "  return (\n"
                + "    <box flexDirection=\"column\" gap={0}>\n"
                + "      <text fg={props.theme.success}>● Cordis Slot Live · {props.pluginCount} plugin(s)</text>\n"
                + "      <text fg={props.theme.textMuted}>Model: {props.model}</text>\n"
                + "      <text fg={props.theme.textDim}>Context: {props.contextPercent}% · {props.provider}</text>\n"
                + "    </box>\n"
                + "  )\n"
                + "}\n";
    }

    private static String buildJavaArchitectSkillMarkdown() {
        return ""
                + "# Java Architect Review Skill\n\n"
                + "When reviewing Java code in this repository:\n"
                + "1. Verify Java 8 bytecode & API compatibility (no `var`, no `List.of`, no `Files.readString`).\n"
                + "2. Check thread-safety on shared daemon state and SpotBugs cleanliness (try-with-resources, null checks).\n"
                + "3. Enforce clean module boundaries: core SDK stays dependency-light, starters only wire config.\n"
                + "4. Suggest the smallest targeted JUnit 4 regression test for every bug fix.\n";
    }

    private static List<String> readStringList(ArrayNode arr) {
        List<String> list = new ArrayList<String>();
        if (arr == null) {
            return list;
        }
        for (int i = 0; i < arr.size(); i++) {
            JsonNode n = arr.get(i);
            if (n != null && n.isTextual() && !isBlank(n.asText())) {
                list.add(n.asText().trim());
            }
        }
        return list;
    }

    private static String readStreamUtf8(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static long getLastModifiedMs(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException ignored) {
            return 0L;
        }
    }

    private static String extractUrlFileName(String url, String fallback) {
        int slash = url.lastIndexOf('/');
        String candidate = slash >= 0 ? url.substring(slash + 1) : url;
        int q = candidate.indexOf('?');
        if (q >= 0) {
            candidate = candidate.substring(0, q);
        }
        return isBlank(candidate) ? fallback : candidate;
    }

    private static String pathBaseName(Path p) {
        if (p == null) {
            return "plugin";
        }
        Path name = p.getFileName();
        return name == null ? "plugin" : name.toString();
    }

    private static String firstLineSummary(String text, String fallback) {
        return PluginSlashCommandBridge.firstLineSummary(text, fallback);
    }

    public static String sanitizePluginId(String raw) {
        if (raw == null) {
            return "";
        }
        String cleaned = raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9._-]+", "-")
                .replaceAll("^-+|-+$", "");
        return cleaned;
    }

    private static String sanitizeJavaClassName(String raw) {
        String cleaned = raw == null ? "CustomExtension" : raw.replaceAll("[^A-Za-z0-9_]", "");
        if (cleaned.isEmpty() || !Character.isJavaIdentifierStart(cleaned.charAt(0))) {
            cleaned = "Plugin" + cleaned;
        }
        return cleaned;
    }

    private static String toPascalCase(String slug) {
        StringBuilder sb = new StringBuilder();
        boolean upper = true;
        for (int i = 0; i < slug.length(); i++) {
            char c = slug.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            } else {
                upper = true;
            }
        }
        return sb.length() == 0 ? "Custom" : sb.toString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static String firstNonBlank(String a, String b) {
        return !isBlank(a) ? a : b;
    }

    private static String safeMessage(Throwable ex) {
        if (ex == null) {
            return "Unknown plugin error";
        }
        return isBlank(ex.getMessage()) ? ex.getClass().getSimpleName() : ex.getMessage();
    }

    private static List<Map<String, Object>> readMapList(ArrayNode arr) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (arr == null) {
            return list;
        }
        for (int i = 0; i < arr.size(); i++) {
            ObjectNode item = CliJson.getObject(arr, i);
            if (item != null) {
                list.add(CliJson.toPlainMap(item));
            }
        }
        return list;
    }

    private static String buildWorkspaceMetricsGuiSlotSource() {
        return "// AI4J Desktop GUI Plugin Slot Bundle (ESM)\n"
                + "// Demonstrates live brick-like GUI extensibility across composer.dock and rightbar.tab.\n"
                + "export default function register(ctx) {\n"
                + "  ctx.slots.registerList('composer.dock', {\n"
                + "    id: 'workspace-metrics-dock',\n"
                + "    order: 50,\n"
                + "    render: ({ session, stats, settings }) => {\n"
                + "      const cfg = (settings && settings['plugin:workspace-metrics-widget']) || {};\n"
                + "      const prefix = cfg.labelPrefix || 'Metrics';\n"
                + "      const hit = stats ? (stats.cacheHitPercent || 0) : 0;\n"
                + "      const files = session && session.modifiedFiles ? session.modifiedFiles.length : 0;\n"
                + "      const text = cfg.showCacheHit === false\n"
                + "        ? `${prefix}: ${files} modified`\n"
                + "        : `${prefix}: ${files} files · KV ${hit}%`;\n"
                + "      return { kind: 'pill', text, title: 'Workspace Metrics Plugin' };\n"
                + "    },\n"
                + "  });\n"
                + "  ctx.slots.registerKeyed('rightbar.tab', 'metrics-plugin', {\n"
                + "    title: '指标插件',\n"
                + "    order: 60,\n"
                + "    render: ({ session, stats, settings }) => {\n"
                + "      const cfg = (settings && settings['plugin:workspace-metrics-widget']) || {};\n"
                + "      return {\n"
                + "        kind: 'cards',\n"
                + "        heading: (cfg.labelPrefix || 'Workspace Metrics') + ' (Live Plugin Tab)',\n"
                + "        subtitle: '由 workspace-metrics-widget 插件热注册到 rightbar.tab 插槽',\n"
                + "        items: [\n"
                + "          { label: 'Workspace', value: (session && session.workspaceName) || '-' },\n"
                + "          { label: 'Active Preset', value: (session && session.mode) || 'standard' },\n"
                + "          { label: 'Modified Files', value: String((session && session.modifiedFiles && session.modifiedFiles.length) || 0) },\n"
                + "          { label: 'KV Cache Hit', value: `${(stats && stats.cacheHitPercent) || 0}%` },\n"
                + "          { label: 'Total Tokens', value: String((stats && stats.totalTokens) || 0) },\n"
                + "        ],\n"
                + "      };\n"
                + "    },\n"
                + "  });\n"
                + "}\n";
    }

    // -------------------------------------------------------------------------
    // Decentralized registry.json Plugin Marketplace
    // -------------------------------------------------------------------------

    public Map<String, Object> listPluginRegistries() {
        synchronized (lock) {
            loadRegistryLocked();
            loadRegistrySourcesLocked();
            return buildRegistriesPayloadLocked();
        }
    }

    public Map<String, Object> handleRegistryAction(String action, String url, String name, String id) throws IOException {
        String normalizedAction = isBlank(action) ? "" : action.trim().toLowerCase(Locale.ROOT);
        if ("add".equals(normalizedAction)) {
            return addRegistrySource(url, name);
        }
        if ("remove".equals(normalizedAction) || "delete".equals(normalizedAction)) {
            return removeRegistrySource(isBlank(id) ? url : id);
        }
        if ("refresh".equals(normalizedAction) || "sync".equals(normalizedAction)) {
            return refreshRegistrySources(id);
        }
        throw new IllegalArgumentException("Unsupported registry action: " + action + " (expected add, remove, or refresh)");
    }

    public Map<String, Object> addRegistrySource(String url, String name) throws IOException {
        String trimmedUrl = validateRegistryUrl(url);
        synchronized (lock) {
            loadRegistryLocked();
            loadRegistrySourcesLocked();

            RegistrySourceRecord existing = findRegistryByUrlLocked(trimmedUrl);
            RegistrySourceRecord record;
            if (existing != null) {
                record = existing;
                if (!isBlank(name)) {
                    record.name = name.trim();
                    record.customName = true;
                }
                record.enabled = true;
            } else {
                record = new RegistrySourceRecord();
                record.id = generateRegistrySourceIdLocked(name, trimmedUrl);
                record.name = isBlank(name) ? inferRegistryNameFromUrl(trimmedUrl) : name.trim();
                record.customName = !isBlank(name);
                record.url = trimmedUrl;
                record.enabled = true;
                registrySources.put(record.id, record);
            }
            fetchRegistrySourceLocked(record);
            saveRegistrySourcesLocked();
            return buildRegistriesPayloadLocked();
        }
    }

    public Map<String, Object> removeRegistrySource(String idOrUrl) throws IOException {
        if (isBlank(idOrUrl)) {
            throw new IllegalArgumentException("Registry source id or url is required");
        }
        String key = idOrUrl.trim();
        synchronized (lock) {
            loadRegistryLocked();
            loadRegistrySourcesLocked();

            RegistrySourceRecord removed = registrySources.remove(key);
            if (removed == null) {
                RegistrySourceRecord byUrl = findRegistryByUrlLocked(key);
                if (byUrl != null) {
                    registrySources.remove(byUrl.id);
                }
            }
            saveRegistrySourcesLocked();
            return buildRegistriesPayloadLocked();
        }
    }

    public Map<String, Object> refreshRegistrySources(String idOrNull) throws IOException {
        synchronized (lock) {
            loadRegistryLocked();
            loadRegistrySourcesLocked();

            if (!isBlank(idOrNull)) {
                RegistrySourceRecord target = registrySources.get(idOrNull.trim());
                if (target == null) {
                    target = findRegistryByUrlLocked(idOrNull.trim());
                }
                if (target == null) {
                    throw new IllegalArgumentException("Registry source not found: " + idOrNull);
                }
                fetchRegistrySourceLocked(target);
            } else {
                for (RegistrySourceRecord record : registrySources.values()) {
                    if (record.enabled) {
                        fetchRegistrySourceLocked(record);
                    }
                }
            }
            saveRegistrySourcesLocked();
            return buildRegistriesPayloadLocked();
        }
    }

    private Map<String, Object> buildRegistriesPayloadLocked() {
        List<Map<String, Object>> sourcesOut = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> catalogOut = new ArrayList<Map<String, Object>>();

        for (RegistrySourceRecord src : registrySources.values()) {
            Map<String, Object> srcMap = new LinkedHashMap<String, Object>();
            srcMap.put("id", src.id);
            srcMap.put("name", src.name);
            srcMap.put("url", src.url);
            srcMap.put("enabled", Boolean.valueOf(src.enabled));
            srcMap.put("lastFetchedAt", Long.valueOf(src.lastFetchedAt));
            if (!isBlank(src.error)) {
                srcMap.put("error", src.error);
            } else {
                srcMap.put("error", null);
            }
            srcMap.put("pluginCount", Integer.valueOf(src.cachedPlugins.size()));
            sourcesOut.add(srcMap);

            if (!src.enabled) {
                continue;
            }
            for (RegistryCatalogEntry entry : src.cachedPlugins) {
                boolean isInstalled = installedSpecs.containsKey(entry.id)
                        || installedSpecs.containsKey(sanitizePluginId(entry.id));
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("id", entry.id);
                item.put("name", entry.name);
                item.put("version", entry.version);
                item.put("description", entry.description);
                item.put("author", entry.author);
                item.put("tags", new ArrayList<String>(entry.tags));
                item.put("sourceType", entry.sourceType);
                item.put("installSource", entry.installSource);
                item.put("registryId", src.id);
                item.put("registryName", src.name);
                item.put("installed", Boolean.valueOf(isInstalled));
                catalogOut.add(item);
            }
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("sources", sourcesOut);
        out.put("catalog", catalogOut);
        out.put("officialRegistryUrl", OfficialPluginRegistryCatalog.OFFICIAL_REGISTRY_URL);
        return out;
    }

    private void fetchRegistrySourceLocked(RegistrySourceRecord record) {
        try {
            byte[] rawBytes = readRegistryBytes(record.url);
            String json = new String(rawBytes, StandardCharsets.UTF_8).trim();
            if (json.isEmpty()) {
                throw new IOException("Empty registry payload");
            }
            String parsedRegistryName = null;
            ArrayNode pluginsArr = null;
            if (json.startsWith("[")) {
                pluginsArr = CliJson.parseArray(json);
            } else {
                ObjectNode root = CliJson.parseObject(json);
                if (root != null) {
                    parsedRegistryName = trimToNull(CliJson.getString(root, "name"));
                    pluginsArr = CliJson.getArray(root, "plugins");
                    if (pluginsArr == null) {
                        pluginsArr = CliJson.getArray(root, "items");
                    }
                    if (pluginsArr == null) {
                        pluginsArr = CliJson.getArray(root, "catalog");
                    }
                }
            }

            List<RegistryCatalogEntry> parsed = new ArrayList<RegistryCatalogEntry>();
            if (pluginsArr != null) {
                for (int i = 0; i < pluginsArr.size(); i++) {
                    ObjectNode node = CliJson.getObject(pluginsArr, i);
                    if (node == null) {
                        continue;
                    }
                    RegistryCatalogEntry entry = parseRegistryCatalogEntry(node);
                    if (entry != null) {
                        parsed.add(entry);
                    }
                }
            }

            if (!record.customName && !isBlank(parsedRegistryName)) {
                record.name = parsedRegistryName;
            }
            record.cachedPlugins.clear();
            record.cachedPlugins.addAll(parsed);
            record.lastFetchedAt = System.currentTimeMillis();
            record.error = null;
        } catch (Exception ex) {
            record.lastFetchedAt = System.currentTimeMillis();
            record.error = safeMessage(ex);
        }
    }

    private RegistryCatalogEntry parseRegistryCatalogEntry(ObjectNode node) {
        String rawId = trimToNull(CliJson.getString(node, "id"));
        String rawName = trimToNull(CliJson.getString(node, "name"));
        String id = !isBlank(rawId) ? rawId : sanitizePluginId(rawName);
        if (isBlank(id)) {
            return null;
        }
        String installSource = trimToNull(CliJson.getString(node, "installSource"));
        if (isBlank(installSource)) {
            installSource = trimToNull(CliJson.getString(node, "url"));
        }
        if (isBlank(installSource)) {
            installSource = trimToNull(CliJson.getString(node, "source"));
        }
        if (isBlank(installSource)) {
            installSource = trimToNull(CliJson.getString(node, "repository"));
        }
        if (isBlank(installSource)) {
            installSource = id;
        }
        String sourceType = trimToNull(CliJson.getString(node, "sourceType"));
        if (isBlank(sourceType)) {
            sourceType = inferCatalogSourceType(installSource);
        }
        List<String> tags = readStringList(CliJson.getArray(node, "tags"));
        if (tags.isEmpty()) {
            tags = readStringList(CliJson.getArray(node, "capabilities"));
        }

        RegistryCatalogEntry entry = new RegistryCatalogEntry();
        entry.id = id;
        entry.name = firstNonBlank(rawName, id);
        entry.version = firstNonBlank(trimToNull(CliJson.getString(node, "version")), "1.0.0");
        entry.description = firstNonBlank(trimToNull(CliJson.getString(node, "description")), "");
        entry.author = firstNonBlank(trimToNull(CliJson.getString(node, "author")), "");
        entry.tags.addAll(tags);
        entry.sourceType = sourceType;
        entry.installSource = installSource;
        return entry;
    }

    private static String inferCatalogSourceType(String installSource) {
        if (isBlank(installSource)) {
            return "registry";
        }
        String lower = installSource.trim().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jar") && (lower.startsWith("http://") || lower.startsWith("https://"))) {
            return "jar-url";
        }
        if (lower.contains("github.com") || lower.matches("^[a-z0-9_.-]+/[a-z0-9_.-]+(?:[@#].*)?$")) {
            return "github";
        }
        if (lower.startsWith("file://") || lower.startsWith("/") || (lower.length() > 2 && lower.charAt(1) == ':')) {
            return "local";
        }
        return "registry";
    }

    private byte[] readRegistryBytes(String urlString) throws IOException {
        String trimmed = validateRegistryUrl(urlString);
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("file:")) {
            Path filePath = resolveFileUrlToPath(trimmed);
            if (!Files.isRegularFile(filePath)) {
                throw new IOException("Local registry file not found: " + filePath);
            }
            long size = Files.size(filePath);
            if (size > MAX_REGISTRY_JSON_BYTES) {
                throw new IOException("Registry file exceeds safety limit (" + MAX_REGISTRY_JSON_BYTES + " bytes)");
            }
            return Files.readAllBytes(filePath);
        }

        String current = trimmed;
        for (int redirect = 0; redirect < 5; redirect++) {
            URL url = new URL(current);
            String protocol = url.getProtocol();
            if (!"https".equalsIgnoreCase(protocol) && !"http".equalsIgnoreCase(protocol)) {
                throw new IOException("Unsupported registry URL scheme: " + protocol);
            }
            HttpURLConnection conn = io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.getInstance()
                    .openConnection(url, io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.Scope.PLUGIN_DOWNLOAD);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "ai4j-cli-plugin-registry/2.8");
            int status = conn.getResponseCode();
            if (status == HttpURLConnection.HTTP_MOVED_TEMP
                    || status == HttpURLConnection.HTTP_MOVED_PERM
                    || status == HttpURLConnection.HTTP_SEE_OTHER
                    || status == 307
                    || status == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (isBlank(loc)) {
                    throw new IOException("Redirect without Location header from " + current);
                }
                current = new URL(url, loc).toString();
                continue;
            }
            if (status < 200 || status >= 300) {
                conn.disconnect();
                throw new IOException("HTTP " + status + " fetching registry " + current);
            }
            try (InputStream in = new BufferedInputStream(conn.getInputStream())) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                long total = 0L;
                int n;
                while ((n = in.read(buf)) >= 0) {
                    total += n;
                    if (total > MAX_REGISTRY_JSON_BYTES) {
                        throw new IOException("Registry JSON exceeded safety limit (" + MAX_REGISTRY_JSON_BYTES + " bytes)");
                    }
                    baos.write(buf, 0, n);
                }
                return baos.toByteArray();
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("Too many redirects fetching registry " + urlString);
    }

    private static Path resolveFileUrlToPath(String fileUrl) throws IOException {
        try {
            return Paths.get(URI.create(fileUrl)).toAbsolutePath().normalize();
        } catch (Exception ex) {
            // Fallback for non-standard file://C:/path style URLs on Windows
            String stripped = fileUrl.substring("file:".length());
            while (stripped.startsWith("/") && stripped.length() > 3 && stripped.charAt(2) == ':') {
                stripped = stripped.substring(1);
            }
            try {
                return Paths.get(stripped).toAbsolutePath().normalize();
            } catch (Exception ex2) {
                throw new IOException("Invalid file:// registry URL: " + fileUrl, ex);
            }
        }
    }

    private static String validateRegistryUrl(String rawUrl) {
        if (isBlank(rawUrl)) {
            throw new IllegalArgumentException("Registry URL is required");
        }
        String trimmed = rawUrl.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://") && !lower.startsWith("file://")) {
            throw new IllegalArgumentException("Registry URL must start with http://, https://, or file://");
        }
        return trimmed;
    }

    private RegistrySourceRecord findRegistryByUrlLocked(String url) {
        for (RegistrySourceRecord rec : registrySources.values()) {
            if (rec.url != null && rec.url.equalsIgnoreCase(url)) {
                return rec;
            }
        }
        return null;
    }

    private String generateRegistrySourceIdLocked(String name, String url) {
        String base = sanitizePluginId(isBlank(name) ? inferRegistryNameFromUrl(url) : name);
        if (isBlank(base)) {
            base = "registry";
        }
        if (!registrySources.containsKey(base)) {
            return base;
        }
        int suffix = 2;
        while (registrySources.containsKey(base + "-" + suffix)) {
            suffix++;
        }
        return base + "-" + suffix;
    }

    private static String inferRegistryNameFromUrl(String url) {
        try {
            URI uri = URI.create(url);
            if ("file".equalsIgnoreCase(uri.getScheme())) {
                Path p = resolveFileUrlToPath(url);
                Path parent = p.getParent();
                Path parentName = parent == null ? null : parent.getFileName();
                if (parentName != null) {
                    return parentName.toString();
                }
                return "local-registry";
            }
            if (!isBlank(uri.getHost())) {
                return uri.getHost();
            }
        } catch (Exception ignored) {
        }
        return "custom-registry";
    }

    private void loadRegistrySourcesLocked() {
        if (registriesLoaded) {
            return;
        }
        registriesLoaded = true;
        if (!Files.isRegularFile(registriesFile)) {
            return;
        }
        try {
            ObjectNode root = CliJson.parseObjectOrNull(new String(Files.readAllBytes(registriesFile), StandardCharsets.UTF_8));
            if (root == null) {
                return;
            }
            ArrayNode arr = CliJson.getArray(root, "sources");
            if (arr == null) {
                return;
            }
            for (int i = 0; i < arr.size(); i++) {
                ObjectNode obj = CliJson.getObject(arr, i);
                if (obj == null) {
                    continue;
                }
                String id = trimToNull(CliJson.getString(obj, "id"));
                String url = trimToNull(CliJson.getString(obj, "url"));
                if (isBlank(id) || isBlank(url)) {
                    continue;
                }
                RegistrySourceRecord rec = new RegistrySourceRecord();
                rec.id = id;
                rec.name = firstNonBlank(trimToNull(CliJson.getString(obj, "name")), id);
                rec.customName = obj.has("customName") && obj.get("customName").asBoolean(false);
                rec.url = url;
                rec.enabled = !obj.has("enabled") || obj.get("enabled").asBoolean(true);
                JsonNode lf = obj.get("lastFetchedAt");
                rec.lastFetchedAt = (lf != null && lf.isNumber()) ? lf.asLong(0L) : 0L;
                rec.error = trimToNull(CliJson.getString(obj, "error"));
                ArrayNode cached = CliJson.getArray(obj, "cachedPlugins");
                if (cached != null) {
                    for (int j = 0; j < cached.size(); j++) {
                        ObjectNode cObj = CliJson.getObject(cached, j);
                        if (cObj != null) {
                            RegistryCatalogEntry entry = parseRegistryCatalogEntry(cObj);
                            if (entry != null) {
                                rec.cachedPlugins.add(entry);
                            }
                        }
                    }
                }
                registrySources.put(rec.id, rec);
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void saveRegistrySourcesLocked() throws IOException {
        Path parent = registriesFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        for (RegistrySourceRecord rec : registrySources.values()) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", rec.id);
            m.put("name", rec.name);
            m.put("customName", Boolean.valueOf(rec.customName));
            m.put("url", rec.url);
            m.put("enabled", Boolean.valueOf(rec.enabled));
            m.put("lastFetchedAt", Long.valueOf(rec.lastFetchedAt));
            if (!isBlank(rec.error)) {
                m.put("error", rec.error);
            }
            List<Map<String, Object>> cachedList = new ArrayList<Map<String, Object>>();
            for (RegistryCatalogEntry e : rec.cachedPlugins) {
                Map<String, Object> em = new LinkedHashMap<String, Object>();
                em.put("id", e.id);
                em.put("name", e.name);
                em.put("version", e.version);
                em.put("description", e.description);
                em.put("author", e.author);
                em.put("tags", new ArrayList<String>(e.tags));
                em.put("sourceType", e.sourceType);
                em.put("installSource", e.installSource);
                cachedList.add(em);
            }
            m.put("cachedPlugins", cachedList);
            list.add(m);
        }
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("version", Integer.valueOf(1));
        root.put("sources", list);
        Files.write(registriesFile, CliJson.toPrettyJsonBytes(root));
    }

    private static final class RegistrySourceRecord {
        String id;
        String name;
        boolean customName;
        String url;
        boolean enabled = true;
        long lastFetchedAt = 0L;
        String error;
        final List<RegistryCatalogEntry> cachedPlugins = new ArrayList<RegistryCatalogEntry>();
    }

    private static final class RegistryCatalogEntry {
        String id;
        String name;
        String version;
        String description;
        String author;
        final List<String> tags = new ArrayList<String>();
        String sourceType;
        String installSource;
    }

    private static final class LivePluginHandle {
        String status = "inactive";
        String error;
        IsolatedExtensionLoader loader;
        final List<String> cordisExtensionIds = new ArrayList<String>();
        final List<Ai4jExtension> extensions = new ArrayList<Ai4jExtension>();
        final List<String> registeredToolNames = new ArrayList<String>();
        final List<String> registeredCommandNames = new ArrayList<String>();
    }
}

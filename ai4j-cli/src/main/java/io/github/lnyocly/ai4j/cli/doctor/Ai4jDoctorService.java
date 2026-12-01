package io.github.lnyocly.ai4j.cli.doctor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.config.CliWorkspaceConfig;
import io.github.lnyocly.ai4j.cli.mcp.CliMcpConfig;
import io.github.lnyocly.ai4j.cli.mcp.CliMcpConfigManager;
import io.github.lnyocly.ai4j.cli.mcp.CliMcpServerDefinition;
import io.github.lnyocly.ai4j.cli.provider.CliProviderConfigManager;
import io.github.lnyocly.ai4j.cli.provider.CliProviderProfile;
import io.github.lnyocly.ai4j.cli.provider.CliProvidersConfig;
import io.github.lnyocly.ai4j.cli.provider.CliResolvedProviderConfig;
import io.github.lnyocly.ai4j.cli.rpc.DualScopeMemoryService;
import io.github.lnyocly.ai4j.cli.rpc.MobileRemoteAccessService;
import io.github.lnyocly.ai4j.cli.rpc.ModelsDevRegistry;
import io.github.lnyocly.ai4j.cli.rpc.SecretMaskingService;
import io.github.lnyocly.ai4j.coding.shell.DefaultShellProfileProvider;
import io.github.lnyocly.ai4j.coding.shell.ShellProfile;
import io.github.lnyocly.ai4j.plugin.channel.ChannelLongConnectionManager;
import io.github.lnyocly.ai4j.service.PlatformType;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Structured local diagnostic & redacted bundle export service powering {@code ai4j doctor},
 * {@code GET /doctor}, and {@code POST /doctor/export}.
 *
 * <p>All checks execute locally with zero external network calls, and every exported diagnostic
 * entry passes through {@link SecretMaskingService#mask(String, boolean)} so API keys, bearer
 * tokens, paired device tokens, and sensitive credentials are guaranteed redacted.</p>
 */
public final class Ai4jDoctorService {

    public static final String STATUS_OK = "OK";
    public static final String STATUS_WARN = "WARN";
    public static final String STATUS_FAIL = "FAIL";

    private static final int MAX_LOG_TAIL_LINES = 200;
    private static final int MAX_LOG_TAIL_BYTES = 64 * 1024;
    private static final DateTimeFormatter FILE_TS_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private static final List<String> SAFE_SYSTEM_PROPERTIES = Arrays.asList(
            "java.version",
            "java.vendor",
            "java.vm.name",
            "java.vm.version",
            "java.runtime.version",
            "os.name",
            "os.arch",
            "os.version",
            "file.encoding",
            "sun.jnu.encoding",
            "user.language",
            "user.country",
            "user.timezone"
    );

    private final Path ai4jHome;
    private final MobileRemoteAccessService remoteAccessService;
    private final ChannelLongConnectionManager channelManager;

    public Ai4jDoctorService() {
        this(resolveDefaultAi4jHome(), null, null);
    }

    public Ai4jDoctorService(Path ai4jHome) {
        this(ai4jHome, null, null);
    }

    public Ai4jDoctorService(Path ai4jHome,
                             MobileRemoteAccessService remoteAccessService,
                             ChannelLongConnectionManager channelManager) {
        this.ai4jHome = ai4jHome == null ? resolveDefaultAi4jHome() : ai4jHome.toAbsolutePath().normalize();
        this.remoteAccessService = remoteAccessService != null
                ? remoteAccessService
                : new MobileRemoteAccessService(this.ai4jHome);
        this.channelManager = channelManager;
    }

    public static Path resolveDefaultAi4jHome() {
        String home = System.getProperty("user.home", ".");
        return Paths.get(home).resolve(".ai4j").toAbsolutePath().normalize();
    }

    public Map<String, Object> runChecks(Path workspace) {
        return runChecks(workspace, System.getenv(), System.getProperties(), null, 0);
    }

    public Map<String, Object> runChecks(Path workspace,
                                         Map<String, String> env,
                                         Properties properties) {
        return runChecks(workspace, env, properties, null, 0);
    }

    public Map<String, Object> runChecks(Path workspace,
                                         Map<String, String> env,
                                         Properties properties,
                                         String bindHost,
                                         int serverPort) {
        Path normalizedWs = workspace == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : workspace.toAbsolutePath().normalize();
        Map<String, String> safeEnv = env == null ? Collections.<String, String>emptyMap() : env;
        Properties safeProps = properties == null ? new Properties() : properties;

        List<Map<String, Object>> checks = new ArrayList<Map<String, Object>>();
        checks.add(checkJvm(safeProps));
        checks.add(checkWorkspace(normalizedWs));
        checks.add(checkShell());
        checks.add(checkProvider(normalizedWs, safeEnv, safeProps));
        checks.add(checkMemory(normalizedWs));
        checks.add(checkMcp(normalizedWs));
        checks.add(checkRemote(bindHost, serverPort));
        checks.add(checkModelsRegistry());

        int okCount = 0;
        int warnCount = 0;
        int failCount = 0;
        for (Map<String, Object> c : checks) {
            String st = String.valueOf(c.get("status"));
            if (STATUS_FAIL.equals(st)) {
                failCount++;
            } else if (STATUS_WARN.equals(st)) {
                warnCount++;
            } else {
                okCount++;
            }
        }
        String overallStatus = failCount > 0 ? STATUS_FAIL : (warnCount > 0 ? STATUS_WARN : STATUS_OK);
        long nowMs = System.currentTimeMillis();

        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("generatedAtEpochMs", Long.valueOf(nowMs));
        report.put("generatedAt", Instant.ofEpochMilli(nowMs).toString());
        report.put("overallStatus", overallStatus);
        report.put("okCount", Integer.valueOf(okCount));
        report.put("warnCount", Integer.valueOf(warnCount));
        report.put("failCount", Integer.valueOf(failCount));
        report.put("workspace", normalizedWs.toString());
        report.put("ai4jHome", ai4jHome.toString());
        report.put("checks", checks);
        return report;
    }

    public Map<String, Object> exportRedactedBundle(Path outputZipOrJson, Path workspace) throws IOException {
        return exportRedactedBundle(outputZipOrJson, workspace, System.getenv(), System.getProperties(), null, 0);
    }

    public Map<String, Object> exportRedactedBundle(Path outputZipOrJson,
                                                    Path workspace,
                                                    Map<String, String> env,
                                                    Properties properties) throws IOException {
        return exportRedactedBundle(outputZipOrJson, workspace, env, properties, null, 0);
    }

    public Map<String, Object> exportRedactedBundle(Path outputZipOrJson,
                                                    Path workspace,
                                                    Map<String, String> env,
                                                    Properties properties,
                                                    String bindHost,
                                                    int serverPort) throws IOException {
        Path normalizedWs = workspace == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : workspace.toAbsolutePath().normalize();
        Path target = outputZipOrJson;
        if (target == null) {
            String ts = FILE_TS_FORMAT.format(Instant.now());
            target = ai4jHome.resolve("diagnostics").resolve("ai4j-doctor-" + ts + ".zip");
        }
        target = target.toAbsolutePath().normalize();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Map<String, Object> report = runChecks(normalizedWs, env, properties, bindHost, serverPort);
        String maskedReportJson = SecretMaskingService.mask(CliJson.toPrettyJson(report), true);

        Path targetFileName = target.getFileName();
        String fileName = targetFileName == null ? "ai4j-doctor.zip" : targetFileName.toString();
        List<String> writtenEntries = new ArrayList<String>();

        if (fileName.toLowerCase(Locale.ROOT).endsWith(".json")) {
            Files.write(target, maskedReportJson.getBytes(StandardCharsets.UTF_8));
            writtenEntries.add(fileName);
        } else {
            String maskedEnvJson = SecretMaskingService.mask(
                    CliJson.toPrettyJson(buildRedactedEnvironmentSnapshot(env, properties)), true);
            String maskedSettingsJson = SecretMaskingService.mask(
                    CliJson.toPrettyJson(buildRedactedSettingsSnapshot(normalizedWs)), true);
            String rawLogTail = collectRecentLogTail(normalizedWs);
            String maskedLogTail = rawLogTail == null ? null : SecretMaskingService.mask(rawLogTail, true);

            try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(target)),
                    StandardCharsets.UTF_8)) {
                writeZipTextEntry(zos, "doctor-report.json", maskedReportJson);
                writtenEntries.add("doctor-report.json");

                writeZipTextEntry(zos, "environment.json", maskedEnvJson);
                writtenEntries.add("environment.json");

                writeZipTextEntry(zos, "settings-redacted.json", maskedSettingsJson);
                writtenEntries.add("settings-redacted.json");

                if (maskedLogTail != null) {
                    writeZipTextEntry(zos, "recent-log-tail.txt", maskedLogTail);
                    writtenEntries.add("recent-log-tail.txt");
                }
            }
        }

        long sizeBytes = Files.size(target);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("path", target.toString());
        out.put("fileName", fileName);
        out.put("sizeBytes", Long.valueOf(sizeBytes));
        out.put("redacted", Boolean.TRUE);
        out.put("entries", writtenEntries);
        out.put("report", report);
        return out;
    }

    public static String formatHumanReport(Map<String, Object> report) {
        if (report == null) {
            return "No doctor report available.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("AI4J Doctor Diagnostic Summary\n");
        sb.append("============================================================\n");
        sb.append("Overall:   [").append(report.get("overallStatus")).append("]")
                .append("  (OK=").append(report.get("okCount"))
                .append(", WARN=").append(report.get("warnCount"))
                .append(", FAIL=").append(report.get("failCount")).append(")\n");
        sb.append("Workspace: ").append(report.get("workspace")).append("\n");
        sb.append("AI4J Home: ").append(report.get("ai4jHome")).append("\n");
        sb.append("------------------------------------------------------------\n");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> checks = (List<Map<String, Object>>) report.get("checks");
        if (checks != null) {
            for (Map<String, Object> c : checks) {
                String status = String.valueOf(c.get("status"));
                String id = String.valueOf(c.get("id"));
                String summary = String.valueOf(c.get("summary"));
                sb.append(String.format(Locale.ROOT, "[%-4s] %-16s %s%n", status, id, summary));
            }
        }
        sb.append("============================================================\n");
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Individual Checks
    // -------------------------------------------------------------------------

    private Map<String, Object> checkJvm(Properties properties) {
        String version = getProp(properties, "java.version", System.getProperty("java.version", "unknown"));
        String vendor = getProp(properties, "java.vendor", System.getProperty("java.vendor", "unknown"));
        String encoding = getProp(properties, "file.encoding", System.getProperty("file.encoding", "unknown"));
        String osName = getProp(properties, "os.name", System.getProperty("os.name", "unknown"));
        String osArch = getProp(properties, "os.arch", System.getProperty("os.arch", "unknown"));

        Runtime rt = Runtime.getRuntime();
        long maxMb = rt.maxMemory() / (1024L * 1024L);
        long totalMb = rt.totalMemory() / (1024L * 1024L);
        long freeMb = rt.freeMemory() / (1024L * 1024L);
        int cpus = rt.availableProcessors();

        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("javaVersion", version);
        details.put("javaVendor", vendor);
        details.put("fileEncoding", encoding);
        details.put("osName", osName);
        details.put("osArch", osArch);
        details.put("availableProcessors", Integer.valueOf(cpus));
        details.put("maxMemoryMb", Long.valueOf(maxMb));
        details.put("totalMemoryMb", Long.valueOf(totalMb));
        details.put("freeMemoryMb", Long.valueOf(freeMb));

        String status = (maxMb > 0L && maxMb < 256L) ? STATUS_WARN : STATUS_OK;
        String summary = "Java " + version + " (" + vendor + "), encoding=" + encoding
                + ", maxHeap=" + maxMb + "MB, cpus=" + cpus;
        return buildCheck("jvm", "JVM Runtime", status, summary, details);
    }

    private Map<String, Object> checkWorkspace(Path workspace) {
        boolean exists = Files.exists(workspace);
        boolean isDir = Files.isDirectory(workspace);
        boolean readable = exists && Files.isReadable(workspace);
        boolean writable = exists && Files.isWritable(workspace);
        boolean gitRepo = isDir && findGitRoot(workspace) != null;

        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("path", workspace.toString());
        details.put("exists", Boolean.valueOf(exists));
        details.put("isDirectory", Boolean.valueOf(isDir));
        details.put("readable", Boolean.valueOf(readable));
        details.put("writable", Boolean.valueOf(writable));
        details.put("gitRepository", Boolean.valueOf(gitRepo));

        String status;
        String summary;
        if (!exists || !isDir || !readable) {
            status = STATUS_FAIL;
            summary = "Workspace is missing or unreadable: " + workspace;
        } else if (!writable) {
            status = STATUS_WARN;
            summary = "Workspace is read-only (" + (gitRepo ? "git repo" : "non-git") + ")";
        } else {
            status = STATUS_OK;
            summary = "Readable & writable" + (gitRepo ? " (git repository)" : " (non-git directory)");
        }
        return buildCheck("workspace", "Workspace", status, summary, details);
    }

    private Map<String, Object> checkShell() {
        String configuredProfile = readConfiguredShellProfile();
        List<Map<String, Object>> detected = new ArrayList<Map<String, Object>>();
        String activeId = configuredProfile;
        try {
            DefaultShellProfileProvider provider = new DefaultShellProfileProvider();
            List<ShellProfile> profiles = provider.listProfiles();
            if (profiles != null) {
                for (ShellProfile p : profiles) {
                    if (p == null) {
                        continue;
                    }
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("id", p.getId());
                    row.put("label", p.getLabel());
                    row.put("kind", p.getKind() == null ? null : p.getKind().name());
                    row.put("executablePath", p.getExecutablePath());
                    detected.add(row);
                }
                if (DefaultShellProfileProvider.PROFILE_AUTO.equalsIgnoreCase(configuredProfile) && !profiles.isEmpty()) {
                    activeId = profiles.get(0).getId();
                }
            }
        } catch (Throwable ignored) {
        }

        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("configuredProfile", configuredProfile);
        details.put("activeProfile", activeId);
        details.put("detectedCount", Integer.valueOf(detected.size()));
        details.put("profiles", detected);

        String status = detected.isEmpty() ? STATUS_WARN : STATUS_OK;
        String summary = detected.isEmpty()
                ? "No shell profiles detected (configured=" + configuredProfile + ")"
                : "Active=" + activeId + " (" + detected.size() + " detected shell profile(s))";
        return buildCheck("shell", "Shell Environment", status, summary, details);
    }

    private Map<String, Object> checkProvider(Path workspace, Map<String, String> env, Properties properties) {
        String providerName = null;
        String protocolName = null;
        String modelName = null;
        String baseUrl = null;
        boolean apiKeyPresent = false;
        String apiKeySource = "none";

        try {
            Path providersFile = ai4jHome.resolve("providers.json");
            CliProvidersConfig providersConfig = Files.isRegularFile(providersFile)
                    ? CliJson.fromJson(Files.readAllBytes(providersFile), CliProvidersConfig.class)
                    : null;
            CliWorkspaceConfig wsConfig = null;
            Path wsConfigPath = workspace.resolve(".ai4j").resolve("workspace.json");
            if (Files.isRegularFile(wsConfigPath)) {
                wsConfig = CliJson.fromJson(Files.readAllBytes(wsConfigPath), CliWorkspaceConfig.class);
            }

            CliProviderProfile activeProfile = null;
            if (providersConfig != null && providersConfig.getProfiles() != null) {
                String activeName = wsConfig == null ? null : wsConfig.getActiveProfile();
                if (!isBlank(activeName)) {
                    activeProfile = providersConfig.getProfiles().get(activeName.trim());
                }
                if (activeProfile == null && !isBlank(providersConfig.getDefaultProfile())) {
                    activeProfile = providersConfig.getProfiles().get(providersConfig.getDefaultProfile().trim());
                }
            }

            if (activeProfile != null) {
                providerName = activeProfile.getProvider();
                protocolName = activeProfile.getProtocol();
                modelName = firstNonBlank(wsConfig == null ? null : wsConfig.getModelOverride(), activeProfile.getModel());
                baseUrl = activeProfile.getBaseUrl();
                if (!isBlank(activeProfile.getApiKey())) {
                    apiKeyPresent = true;
                    apiKeySource = "providers.json";
                }
            }

            if (isBlank(providerName)) {
                providerName = firstNonBlank(env.get("AI4J_PROVIDER"), properties.getProperty("ai4j.provider"));
            }
            if (isBlank(protocolName)) {
                protocolName = firstNonBlank(env.get("AI4J_PROTOCOL"), properties.getProperty("ai4j.protocol"));
            }
            if (isBlank(modelName)) {
                modelName = firstNonBlank(
                        wsConfig == null ? null : wsConfig.getModelOverride(),
                        env.get("AI4J_MODEL"),
                        properties.getProperty("ai4j.model")
                );
            }
            if (isBlank(baseUrl)) {
                baseUrl = firstNonBlank(env.get("AI4J_BASE_URL"), properties.getProperty("ai4j.base-url"));
            }

            if (!apiKeyPresent) {
                if (!isBlank(env.get("AI4J_API_KEY"))) {
                    apiKeyPresent = true;
                    apiKeySource = "env:AI4J_API_KEY";
                } else if (!isBlank(properties.getProperty("ai4j.api.key"))) {
                    apiKeyPresent = true;
                    apiKeySource = "property:ai4j.api.key";
                } else {
                    PlatformType resolvedPlatform = tryResolvePlatform(providerName);
                    if (resolvedPlatform != null) {
                        String envKey = resolvedPlatform.name().toUpperCase(Locale.ROOT) + "_API_KEY";
                        if (!isBlank(env.get(envKey))) {
                            apiKeyPresent = true;
                            apiKeySource = "env:" + envKey;
                        }
                    } else if (!isBlank(env.get("OPENAI_API_KEY"))) {
                        apiKeyPresent = true;
                        apiKeySource = "env:OPENAI_API_KEY";
                    }
                }
            }

            // Fallback to CliProviderConfigManager when default home matches
            if (isBlank(providerName) && ai4jHome.equals(resolveDefaultAi4jHome())) {
                CliResolvedProviderConfig resolved = new CliProviderConfigManager(workspace)
                        .resolve(null, null, null, null, null, env, properties);
                if (resolved != null) {
                    if (resolved.getProvider() != null) {
                        providerName = resolved.getProvider().getPlatform();
                    }
                    if (resolved.getProtocol() != null) {
                        protocolName = resolved.getProtocol().getValue();
                    }
                    modelName = firstNonBlank(modelName, resolved.getModel());
                    baseUrl = firstNonBlank(baseUrl, resolved.getBaseUrl());
                    if (!apiKeyPresent && !isBlank(resolved.getApiKey())) {
                        apiKeyPresent = true;
                        apiKeySource = "resolved";
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }

        boolean isLocalProvider = "ollama".equalsIgnoreCase(providerName);
        boolean configured = !isBlank(providerName) && !isBlank(modelName) && (apiKeyPresent || isLocalProvider);

        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("provider", isBlank(providerName) ? "unconfigured" : providerName);
        details.put("protocol", isBlank(protocolName) ? "auto" : protocolName);
        details.put("model", isBlank(modelName) ? "" : modelName);
        details.put("baseUrl", isBlank(baseUrl) ? "" : baseUrl);
        details.put("apiKeyConfigured", Boolean.valueOf(apiKeyPresent));
        details.put("apiKeySource", apiKeySource);
        details.put("configured", Boolean.valueOf(configured));

        String status = configured ? STATUS_OK : STATUS_WARN;
        String summary;
        if (configured) {
            summary = providerName + " / " + modelName + " (key=" + (apiKeyPresent ? apiKeySource : "local") + ")";
        } else {
            summary = "Provider or API key incomplete (provider=" + details.get("provider")
                    + ", apiKeyConfigured=" + apiKeyPresent + ")";
        }
        return buildCheck("provider", "Model Provider", status, summary, details);
    }

    private Map<String, Object> checkMemory(Path workspace) {
        Path globalDir = ai4jHome.resolve("memory");
        String wsHash = DualScopeMemoryService.computeWorkspaceHash12(workspace);
        Path projectDir = ai4jHome.resolve("projects").resolve(wsHash).resolve("memory");

        boolean globalAccessible = isDirAccessibleOrCreatable(globalDir);
        boolean projectAccessible = isDirAccessibleOrCreatable(projectDir);
        int globalEntries = countMemoryEntries(globalDir);
        int projectEntries = countMemoryEntries(projectDir);
        boolean globalIndexExists = Files.isRegularFile(globalDir.resolve("MEMORY.md"));
        boolean projectIndexExists = Files.isRegularFile(projectDir.resolve("MEMORY.md"));

        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("globalDir", globalDir.toString());
        details.put("globalAccessible", Boolean.valueOf(globalAccessible));
        details.put("globalEntryCount", Integer.valueOf(globalEntries));
        details.put("globalIndexExists", Boolean.valueOf(globalIndexExists));
        details.put("projectDir", projectDir.toString());
        details.put("projectAccessible", Boolean.valueOf(projectAccessible));
        details.put("projectEntryCount", Integer.valueOf(projectEntries));
        details.put("projectIndexExists", Boolean.valueOf(projectIndexExists));

        String status = (globalAccessible && projectAccessible) ? STATUS_OK : STATUS_WARN;
        String summary = "Global=" + globalEntries + " entries, Project=" + projectEntries + " entries";
        return buildCheck("memory", "Dual-Scope Memory", status, summary, details);
    }

    private Map<String, Object> checkMcp(Path workspace) {
        Path globalMcpFile = ai4jHome.resolve("mcp.json");
        int configuredCount = 0;
        int enabledInWorkspaceCount = 0;
        List<String> serverNames = new ArrayList<String>();

        try {
            CliMcpConfig globalCfg = null;
            if (Files.isRegularFile(globalMcpFile)) {
                globalCfg = CliJson.fromJson(Files.readAllBytes(globalMcpFile), CliMcpConfig.class);
            } else if (ai4jHome.equals(resolveDefaultAi4jHome())) {
                globalCfg = new CliMcpConfigManager(workspace).loadGlobalConfig();
            }
            if (globalCfg != null && globalCfg.getMcpServers() != null) {
                for (Map.Entry<String, CliMcpServerDefinition> e : globalCfg.getMcpServers().entrySet()) {
                    if (!isBlank(e.getKey())) {
                        serverNames.add(e.getKey());
                        configuredCount++;
                    }
                }
            }
            Path wsCfgPath = workspace.resolve(".ai4j").resolve("workspace.json");
            if (Files.isRegularFile(wsCfgPath)) {
                CliWorkspaceConfig wsCfg = CliJson.fromJson(Files.readAllBytes(wsCfgPath), CliWorkspaceConfig.class);
                if (wsCfg != null && wsCfg.getEnabledMcpServers() != null) {
                    enabledInWorkspaceCount = wsCfg.getEnabledMcpServers().size();
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }

        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("configPath", globalMcpFile.toString());
        details.put("configuredCount", Integer.valueOf(configuredCount));
        details.put("workspaceEnabledCount", Integer.valueOf(enabledInWorkspaceCount));
        details.put("servers", serverNames);

        String summary = configuredCount + " configured MCP server(s), " + enabledInWorkspaceCount + " enabled in workspace";
        return buildCheck("mcp", "MCP Servers", STATUS_OK, summary, details);
    }

    private Map<String, Object> checkRemote(String bindHost, int serverPort) {
        Map<String, Object> remoteStatus = remoteAccessService.getStatus(bindHost, serverPort);
        List<Map<String, Object>> channels = MobileRemoteAccessService.formatChannelsHealth(channelManager);

        boolean remoteEnabled = Boolean.TRUE.equals(remoteStatus.get("enabled"));
        int pairedCount = remoteStatus.get("pairedDeviceCount") instanceof Number
                ? ((Number) remoteStatus.get("pairedDeviceCount")).intValue()
                : 0;
        int configuredChannels = 0;
        for (Map<String, Object> ch : channels) {
            if (Boolean.TRUE.equals(ch.get("configured"))) {
                configuredChannels++;
            }
        }

        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("enabled", Boolean.valueOf(remoteEnabled));
        details.put("posture", remoteEnabled ? "remote-enabled" : "loopback-only");
        details.put("bindHost", remoteStatus.get("bindHost"));
        details.put("pairedDeviceCount", Integer.valueOf(pairedCount));
        details.put("publicUrlConfigured", Boolean.valueOf(!isBlank(remoteAccessService.getPublicUrl())));
        details.put("allowedHostsCount", Integer.valueOf(remoteAccessService.getAllowedHosts().size()));
        details.put("configuredImChannels", Integer.valueOf(configuredChannels));
        details.put("channels", channels);

        String summary = (remoteEnabled ? "Remote enabled" : "Loopback-only (127.0.0.1)")
                + ", pairedDevices=" + pairedCount + ", imChannels=" + configuredChannels + " active";
        return buildCheck("remote", "Remote Access & IM Channels", STATUS_OK, summary, details);
    }

    private Map<String, Object> checkModelsRegistry() {
        Path cacheFile = ai4jHome.resolve("cache").resolve("models-dev.json");
        ModelsDevRegistry registry = new ModelsDevRegistry(cacheFile);
        boolean bundledAvailable = false;
        try (InputStream is = ModelsDevRegistry.class.getResourceAsStream("/models-dev-snapshot.json")) {
            bundledAvailable = is != null;
        } catch (IOException ignored) {
        }
        int modelCount = registry.size();
        boolean diskCacheExists = Files.isRegularFile(cacheFile);

        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("bundledSnapshotAvailable", Boolean.valueOf(bundledAvailable));
        details.put("diskCachePath", cacheFile.toString());
        details.put("diskCacheExists", Boolean.valueOf(diskCacheExists));
        details.put("modelCount", Integer.valueOf(modelCount));
        details.put("lastSyncAtMs", Long.valueOf(registry.getLastSyncAtMs()));
        details.put("etagPresent", Boolean.valueOf(registry.hasCachedEtag()));

        String status = modelCount > 0 ? STATUS_OK : STATUS_WARN;
        String summary = modelCount + " models indexed (bundled=" + bundledAvailable
                + ", diskCache=" + diskCacheExists + ")";
        return buildCheck("models_registry", "Models Registry", status, summary, details);
    }

    // -------------------------------------------------------------------------
    // Redacted Bundle Helpers
    // -------------------------------------------------------------------------

    private Map<String, Object> buildRedactedEnvironmentSnapshot(Map<String, String> env, Properties properties) {
        Map<String, Object> sysProps = new TreeMap<String, Object>();
        Properties effectiveProps = properties == null ? System.getProperties() : properties;
        for (String key : SAFE_SYSTEM_PROPERTIES) {
            String val = effectiveProps.getProperty(key);
            if (val != null) {
                sysProps.put(key, val);
            }
        }

        Map<String, Object> redactedEnv = new TreeMap<String, Object>();
        Map<String, String> effectiveEnv = env == null ? Collections.<String, String>emptyMap() : env;
        for (Map.Entry<String, String> entry : effectiveEnv.entrySet()) {
            String key = entry.getKey();
            if (isBlank(key)) {
                continue;
            }
            String val = entry.getValue();
            if (isSensitiveKeyName(key)) {
                redactedEnv.put(key, maskDirectValue(val));
            } else {
                redactedEnv.put(key, val == null ? "" : SecretMaskingService.mask(val, true));
            }
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("capturedAt", Instant.now().toString());
        out.put("systemProperties", sysProps);
        out.put("environment", redactedEnv);
        return out;
    }

    private Map<String, Object> buildRedactedSettingsSnapshot(Path workspace) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        putRedactedJsonFile(out, "settings", ai4jHome.resolve("settings.json"));
        putRedactedJsonFile(out, "providers", ai4jHome.resolve("providers.json"));
        putRedactedJsonFile(out, "remoteAccess", ai4jHome.resolve("remote-access.json"));
        putRedactedJsonFile(out, "pairedDevices", ai4jHome.resolve("paired-devices.json"));
        putRedactedJsonFile(out, "mcp", ai4jHome.resolve("mcp.json"));
        putRedactedJsonFile(out, "pluginRegistries", ai4jHome.resolve("plugin-registries.json"));
        putRedactedJsonFile(out, "workspaceConfig", workspace.resolve(".ai4j").resolve("workspace.json"));
        return out;
    }

    private void putRedactedJsonFile(Map<String, Object> target, String key, Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            ObjectNode obj = CliJson.parseObjectOrNull(raw);
            if (obj != null) {
                Map<String, Object> plain = CliJson.toPlainMap(obj);
                target.put(key, sanitizeMapRecursively(plain));
            } else {
                target.put(key, SecretMaskingService.mask(raw, true));
            }
        } catch (IOException ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private Object sanitizeValueRecursively(String keyName, Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map) {
            return sanitizeMapRecursively((Map<String, Object>) value);
        }
        if (value instanceof List) {
            List<?> list = (List<?>) value;
            List<Object> clean = new ArrayList<Object>(list.size());
            for (Object item : list) {
                clean.add(sanitizeValueRecursively(keyName, item));
            }
            return clean;
        }
        if (value instanceof String) {
            String str = (String) value;
            if (isSensitiveKeyName(keyName)) {
                return maskDirectValue(str);
            }
            return SecretMaskingService.mask(str, true);
        }
        return value;
    }

    private Map<String, Object> sanitizeMapRecursively(Map<String, Object> map) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (map == null) {
            return out;
        }
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            String k = entry.getKey();
            if (k == null) {
                continue;
            }
            if ("tokenHash".equalsIgnoreCase(k)) {
                out.put(k, "****REDACTED****");
            } else {
                out.put(k, sanitizeValueRecursively(k, entry.getValue()));
            }
        }
        return out;
    }

    private String collectRecentLogTail(Path workspace) {
        List<Path> candidates = new ArrayList<Path>();
        collectLogFilesInDir(ai4jHome.resolve("logs"), candidates);
        if (Files.isRegularFile(ai4jHome.resolve("daemon.log"))) {
            candidates.add(ai4jHome.resolve("daemon.log"));
        }
        if (Files.isRegularFile(ai4jHome.resolve("ai4j.log"))) {
            candidates.add(ai4jHome.resolve("ai4j.log"));
        }
        collectLogFilesInDir(workspace.resolve(".ai4j").resolve("logs"), candidates);
        if (candidates.isEmpty()) {
            return null;
        }
        Collections.sort(candidates, new Comparator<Path>() {
            @Override
            public int compare(Path a, Path b) {
                return Long.compare(lastModifiedSafe(b), lastModifiedSafe(a));
            }
        });
        Path newest = candidates.get(0);
        try {
            byte[] bytes = Files.readAllBytes(newest);
            int offset = bytes.length > MAX_LOG_TAIL_BYTES ? (bytes.length - MAX_LOG_TAIL_BYTES) : 0;
            String text = new String(bytes, offset, bytes.length - offset, StandardCharsets.UTF_8);
            String[] lines = text.replace("\r\n", "\n").split("\n", -1);
            int start = Math.max(0, lines.length - MAX_LOG_TAIL_LINES);
            StringBuilder sb = new StringBuilder();
            sb.append("# Source log: ").append(newest.getFileName()).append('\n');
            for (int i = start; i < lines.length; i++) {
                sb.append(lines[i]).append('\n');
            }
            return sb.toString();
        } catch (IOException ignored) {
            return null;
        }
    }

    private static void collectLogFilesInDir(Path dir, List<Path> out) {
        if (dir == null || !Files.isDirectory(dir)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path p : stream) {
                Path fn = p.getFileName();
                if (!Files.isRegularFile(p) || fn == null) {
                    continue;
                }
                String lower = fn.toString().toLowerCase(Locale.ROOT);
                if (lower.endsWith(".log") || lower.endsWith(".txt")) {
                    out.add(p);
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void writeZipTextEntry(ZipOutputStream zos, String name, String content) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        zos.putNextEntry(entry);
        byte[] bytes = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
        zos.write(bytes);
        zos.closeEntry();
    }

    private String readConfiguredShellProfile() {
        Path settingsFile = ai4jHome.resolve("settings.json");
        if (!Files.isRegularFile(settingsFile)) {
            return DefaultShellProfileProvider.PROFILE_AUTO;
        }
        try {
            ObjectNode root = CliJson.parseObjectOrNull(new String(Files.readAllBytes(settingsFile), StandardCharsets.UTF_8));
            if (root == null) {
                return DefaultShellProfileProvider.PROFILE_AUTO;
            }
            ObjectNode vals = CliJson.getObject(root, "values");
            ObjectNode shellNode = CliJson.getObject(vals != null ? vals : root, "shell");
            String profile = shellNode == null ? null : CliJson.getString(shellNode, "profile");
            return isBlank(profile) ? DefaultShellProfileProvider.PROFILE_AUTO : profile.trim();
        } catch (IOException ignored) {
            return DefaultShellProfileProvider.PROFILE_AUTO;
        }
    }

    private static Path findGitRoot(Path start) {
        Path cur = start;
        for (int depth = 0; depth < 32 && cur != null; depth++) {
            if (Files.exists(cur.resolve(".git"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        return null;
    }

    private static boolean isDirAccessibleOrCreatable(Path dir) {
        if (Files.isDirectory(dir)) {
            return Files.isReadable(dir);
        }
        Path parent = dir.getParent();
        while (parent != null && !Files.exists(parent)) {
            parent = parent.getParent();
        }
        return parent != null && Files.isWritable(parent);
    }

    private static int countMemoryEntries(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return 0;
        }
        int count = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.md")) {
            for (Path p : stream) {
                Path fn = p.getFileName();
                if (Files.isRegularFile(p) && fn != null
                        && !"MEMORY.md".equalsIgnoreCase(fn.toString())) {
                    count++;
                }
            }
        } catch (IOException ignored) {
        }
        return count;
    }

    private static PlatformType tryResolvePlatform(String raw) {
        if (isBlank(raw)) {
            return null;
        }
        for (PlatformType pt : PlatformType.values()) {
            if (pt.getPlatform().equalsIgnoreCase(raw.trim())) {
                return pt;
            }
        }
        return null;
    }

    private static boolean isSensitiveKeyName(String key) {
        if (isBlank(key)) {
            return false;
        }
        String upper = key.toUpperCase(Locale.ROOT);
        return upper.contains("API_KEY")
                || upper.contains("APIKEY")
                || upper.contains("TOKEN")
                || upper.contains("SECRET")
                || upper.contains("PASSWORD")
                || upper.contains("PASSWD")
                || upper.contains("CREDENTIAL")
                || upper.contains("AUTHORIZATION")
                || upper.contains("PRIVATE_KEY")
                || upper.contains("COOKIE");
    }

    private static String maskDirectValue(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        if (value.contains("****")) {
            return value;
        }
        return "****REDACTED****";
    }

    private static Map<String, Object> buildCheck(String id,
                                                  String name,
                                                  String status,
                                                  String summary,
                                                  Map<String, Object> details) {
        Map<String, Object> check = new LinkedHashMap<String, Object>();
        check.put("id", id);
        check.put("name", name);
        check.put("status", status);
        check.put("summary", summary);
        check.put("details", details);
        return check;
    }

    private static long lastModifiedSafe(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException ignored) {
            return 0L;
        }
    }

    private static String getProp(Properties props, String key, String fallback) {
        if (props != null) {
            String v = props.getProperty(key);
            if (!isBlank(v)) {
                return v.trim();
            }
        }
        return fallback;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (!isBlank(v)) {
                return v.trim();
            }
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}

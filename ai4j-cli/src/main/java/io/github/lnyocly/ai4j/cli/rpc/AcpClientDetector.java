package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.rpc.AcpClientCatalog.PresetSpec;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Local ACP &amp; Agent CLI detector for Harness 2.0 Control Plane (GUI &amp; OpenTUI).
 *
 * <p>Performs a strict two-phase probe per agent CLI:</p>
 * <ol>
 *   <li>Phase 1 (fast, non-blocking): verify executable existence on PATH / explicit path,
 *       preferring native Windows {@code .exe}/{@code .cmd}/{@code .bat} shims over
 *       extensionless POSIX wrappers.</li>
 *   <li>Phase 2 (parallel, bounded): only for binaries confirmed to exist locally, probe
 *       local version with a strict timeout and extract a normalized version token.</li>
 * </ol>
 *
 * <p>Passive overview reads ({@code forceRefresh=false}) never block HTTP/RPC threads on
 * slow external CLIs: they immediately return the Phase 1 existence snapshot (or warm cache)
 * and complete Phase 2 asynchronously, triggering {@code onDetectionUpdated} when ready.
 * Explicit refreshes ({@code forceRefresh=true}) wait up to one shared bounded deadline.</p>
 */
final class AcpClientDetector {

    private static final long CACHE_TTL_MS = 60_000L;
    private static final long VERSION_PROBE_TIMEOUT_MS = 3_500L;
    private static final long BATCH_WAIT_BUDGET_MS = 4_500L;
    private static final int MAX_OUTPUT_BYTES = 4096;

    interface ExecutableResolver {
        Path resolve(String command);
    }

    interface VersionProber {
        String probeRawVersion(Path executable, List<String> args);
    }

    static final class CommandProbeResult {
        final boolean exists;
        final String executablePath;
        final String version;
        final String rawVersion;
        final String clientKind;
        final String icon;

        CommandProbeResult(boolean exists,
                           String executablePath,
                           String version,
                           String rawVersion,
                           String clientKind,
                           String icon) {
            this.exists = exists;
            this.executablePath = executablePath;
            this.version = version;
            this.rawVersion = rawVersion;
            this.clientKind = clientKind;
            this.icon = icon;
        }
    }

    private final List<PresetSpec> specs;
    private final ExecutableResolver executableResolver;
    private final VersionProber versionProber;
    private final Runnable onDetectionUpdated;
    private final ExecutorService probePool;
    private final Object cacheLock = new Object();
    private final AtomicBoolean bgProbing = new AtomicBoolean(false);

    private List<Map<String, Object>> cachedPresets;
    private List<Map<String, Object>> cachedInstallations;
    private long cachedAtMs;
    private boolean versionsPopulated;

    AcpClientDetector() {
        this(AcpClientCatalog.defaultSpecs(), new SystemPathResolver(), new ProcessVersionProber(), null);
    }

    AcpClientDetector(Runnable onDetectionUpdated) {
        this(AcpClientCatalog.defaultSpecs(), new SystemPathResolver(), new ProcessVersionProber(), onDetectionUpdated);
    }

    AcpClientDetector(List<PresetSpec> specs,
                      ExecutableResolver executableResolver,
                      VersionProber versionProber) {
        this(specs, executableResolver, versionProber, null);
    }

    AcpClientDetector(List<PresetSpec> specs,
                      ExecutableResolver executableResolver,
                      VersionProber versionProber,
                      Runnable onDetectionUpdated) {
        this.specs = Collections.unmodifiableList(new ArrayList<PresetSpec>(specs));
        this.executableResolver = executableResolver;
        this.versionProber = versionProber;
        this.onDetectionUpdated = onDetectionUpdated;
        this.probePool = DaemonRuntimeExecutors.newBoundedFallbackIoExecutor(8, "ai4j-acp-detect");
    }

    void shutdown() {
        probePool.shutdownNow();
    }

    void invalidateCache() {
        synchronized (cacheLock) {
            cachedPresets = null;
            cachedInstallations = null;
            cachedAtMs = 0L;
            versionsPopulated = false;
        }
    }

    List<Map<String, Object>> listAcpPresets(boolean forceRefresh) {
        if (forceRefresh) {
            runFullDetectionSync();
        } else {
            ensureFastSnapshotAndWarmAsync();
        }
        synchronized (cacheLock) {
            return copyMapList(cachedPresets);
        }
    }

    List<Map<String, Object>> listDetectedInstallations(boolean forceRefresh) {
        if (forceRefresh) {
            runFullDetectionSync();
        } else {
            ensureFastSnapshotAndWarmAsync();
        }
        synchronized (cacheLock) {
            return copyMapList(cachedInstallations);
        }
    }

    /**
     * Checks existence first, then probes local version for an explicit ACP runtime command.
     */
    CommandProbeResult probeCommand(String command, String nameHint) {
        String cmd = AcpClientCatalog.safeTrim(command);
        String kind = AcpClientCatalog.inferClientKind(cmd, "acp", null, null, nameHint);
        String icon = AcpClientCatalog.iconKeyForKind(kind);
        if (cmd == null) {
            return new CommandProbeResult(false, null, null, null, kind, icon);
        }
        Path resolved = executableResolver.resolve(cmd);
        if (resolved == null) {
            return new CommandProbeResult(false, null, null, null, kind, icon);
        }
        String raw = null;
        String ver = null;
        if ("ai4j".equals(kind)) {
            ver = AcpClientCatalog.resolveAi4jVersion();
            raw = "ai4j-cli " + ver;
        } else if (!AcpClientCatalog.isJavaExecutable(cmd)) {
            raw = probeVersionWithFallback(resolved, Collections.singletonList("--version"));
            ver = AcpClientCatalog.extractVersion(raw);
        }
        return new CommandProbeResult(true, resolved.toString(), ver, raw, kind, icon);
    }

    /**
     * Enriches a runtime instance snapshot with inferred {@code clientKind}, {@code icon},
     * and cached local {@code version} when available (non-blocking).
     */
    void enrichRuntimeEntry(Map<String, Object> entry) {
        if (entry == null) return;
        String id = AcpClientCatalog.str(entry.get("id"));
        String name = AcpClientCatalog.str(entry.get("name"));
        String runtimeType = AcpClientCatalog.str(entry.get("runtimeType"));
        String command = AcpClientCatalog.str(entry.get("command"));
        String providerId = AcpClientCatalog.str(entry.get("providerId"));
        String existingKind = AcpClientCatalog.str(entry.get("clientKind"));

        String kind = existingKind != null
                ? AcpClientCatalog.normalizeKind(existingKind)
                : AcpClientCatalog.inferClientKind(command, runtimeType, providerId, id, name);
        if (kind != null) {
            entry.put("clientKind", kind);
            entry.put("icon", AcpClientCatalog.iconKeyForKind(kind));
        } else if (entry.get("icon") == null) {
            entry.put("icon", AcpClientCatalog.iconKeyForRuntimeType(runtimeType));
        }

        if ("ai4j".equals(kind) && AcpClientCatalog.str(entry.get("version")) == null) {
            entry.put("version", AcpClientCatalog.resolveAi4jVersion());
            return;
        }

        if (kind != null && AcpClientCatalog.str(entry.get("version")) == null) {
            synchronized (cacheLock) {
                if (cachedInstallations != null) {
                    for (Map<String, Object> inst : cachedInstallations) {
                        if (kind.equals(inst.get("kindId"))) {
                            if (inst.get("version") != null && !"installed".equals(inst.get("version"))) {
                                entry.put("version", inst.get("version"));
                            }
                            if (inst.get("rawVersion") != null && entry.get("rawVersion") == null) {
                                entry.put("rawVersion", inst.get("rawVersion"));
                            }
                            if (inst.get("executablePath") != null && entry.get("executablePath") == null) {
                                entry.put("executablePath", inst.get("executablePath"));
                            }
                            break;
                        }
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    void enrichOverview(Map<String, Object> overview, List<Map<String, Object>> localInstalls) {
        if (overview == null) return;
        List<Map<String, Object>> haInstalls = overview.get("detectedInstallations") instanceof List
                ? (List<Map<String, Object>>) overview.get("detectedInstallations")
                : Collections.<Map<String, Object>>emptyList();
        List<Map<String, Object>> merged = AcpClientCatalog.mergeDetectedInstallations(localInstalls, haInstalls);
        overview.put("detectedInstallations", merged);
        if (overview.get("runtimes") instanceof List) {
            for (Object item : (List<?>) overview.get("runtimes")) {
                if (item instanceof Map) {
                    enrichRuntimeEntry((Map<String, Object>) item);
                }
            }
        }
    }

    private void ensureFastSnapshotAndWarmAsync() {
        long now = System.currentTimeMillis();
        boolean needsWarm = false;
        synchronized (cacheLock) {
            if (cachedPresets != null && versionsPopulated && (now - cachedAtMs) < CACHE_TTL_MS) {
                return;
            }
            if (cachedPresets == null) {
                // Phase 1 fast existence-only snapshot (< 5ms, zero subprocesses)
                List<Map<String, Object>> fastPresets = new ArrayList<Map<String, Object>>();
                List<Map<String, Object>> fastInstalls = new ArrayList<Map<String, Object>>();
                for (PresetSpec spec : specs) {
                    Map<String, Object> item = detectExistenceOnly(spec);
                    collectItem(spec, item, fastPresets, fastInstalls);
                }
                cachedPresets = fastPresets;
                cachedInstallations = fastInstalls;
                cachedAtMs = now;
                versionsPopulated = false;
            }
            needsWarm = !versionsPopulated || (now - cachedAtMs) >= CACHE_TTL_MS;
        }
        if (needsWarm) {
            scheduleBackgroundVersionProbe();
        }
    }

    private void scheduleBackgroundVersionProbe() {
        if (!bgProbing.compareAndSet(false, true)) {
            return;
        }
        try {
            probePool.submit(new Runnable() {
                @Override
                public void run() {
                    try {
                        runFullDetectionSync();
                        if (onDetectionUpdated != null) {
                            onDetectionUpdated.run();
                        }
                    } catch (RuntimeException ignored) {
                    } finally {
                        bgProbing.set(false);
                    }
                }
            });
        } catch (RuntimeException ignored) {
            bgProbing.set(false);
        }
    }

    private void runFullDetectionSync() {
        // Phase 1: fast existence check for all specs
        final List<Map<String, Object>> baseResults = new ArrayList<Map<String, Object>>(specs.size());
        List<Future<Map<String, Object>>> probeFutures = new ArrayList<Future<Map<String, Object>>>(specs.size());

        for (final PresetSpec spec : specs) {
            final Map<String, Object> existence = detectExistenceOnly(spec);
            baseResults.add(existence);
            boolean installed = Boolean.TRUE.equals(existence.get("installed"));
            if (installed && !spec.builtin) {
                probeFutures.add(probePool.submit(new Callable<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> call() {
                        return enrichWithLocalVersion(spec, existence);
                    }
                }));
            } else {
                probeFutures.add(null);
            }
        }

        // Phase 2: await version probes under ONE shared wall-clock budget
        long deadline = System.currentTimeMillis() + BATCH_WAIT_BUDGET_MS;
        List<Map<String, Object>> detectedPresets = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> detectedInstalls = new ArrayList<Map<String, Object>>();

        for (int i = 0; i < specs.size(); i++) {
            PresetSpec spec = specs.get(i);
            Map<String, Object> item = baseResults.get(i);
            Future<Map<String, Object>> fut = probeFutures.get(i);
            if (fut != null) {
                long remaining = Math.max(50L, deadline - System.currentTimeMillis());
                try {
                    item = fut.get(remaining, TimeUnit.MILLISECONDS);
                } catch (Exception ignored) {
                    // Keep the confirmed Phase 1 existence snapshot even if a slow CLI timed out
                }
            }
            collectItem(spec, item, detectedPresets, detectedInstalls);
        }

        synchronized (cacheLock) {
            cachedPresets = detectedPresets;
            cachedInstallations = detectedInstalls;
            cachedAtMs = System.currentTimeMillis();
            versionsPopulated = true;
        }
    }

    private static void collectItem(PresetSpec spec,
                                    Map<String, Object> item,
                                    List<Map<String, Object>> presetsOut,
                                    List<Map<String, Object>> installsOut) {
        boolean installed = Boolean.TRUE.equals(item.get("installed"));
        if (spec.alwaysInclude || installed) {
            presetsOut.add(item);
        }
        if (installed && !spec.builtin) {
            Map<String, Object> inst = new LinkedHashMap<String, Object>();
            inst.put("kindId", spec.clientKind);
            inst.put("icon", spec.icon);
            inst.put("command", item.get("detectedCommand"));
            inst.put("version", item.get("version") != null ? item.get("version") : "installed");
            if (item.get("rawVersion") != null) {
                inst.put("rawVersion", item.get("rawVersion"));
            }
            if (item.get("executablePath") != null) {
                inst.put("executablePath", item.get("executablePath"));
            }
            inst.put("source", "local-scan");
            installsOut.add(inst);
        }
    }

    private Map<String, Object> detectExistenceOnly(PresetSpec spec) {
        Map<String, Object> m = basePresetMap(spec);
        if (spec.builtin) {
            String ver = AcpClientCatalog.resolveAi4jVersion();
            Path javaPath = resolveJavaExecutable();
            m.put("installed", Boolean.TRUE);
            m.put("acpAvailable", Boolean.TRUE);
            m.put("cliInstalled", Boolean.TRUE);
            m.put("detectionStatus", "ready");
            m.put("detectedCommand", "ai4j");
            if (javaPath != null) {
                m.put("executablePath", javaPath.toString());
            }
            m.put("version", ver);
            m.put("rawVersion", "ai4j-cli " + ver);
            return m;
        }

        String matchedAcpCommand = spec.acpCommand;
        Path acpPath = executableResolver.resolve(spec.acpCommand);
        if (acpPath == null && spec.alternateAcpCommands != null) {
            for (String alt : spec.alternateAcpCommands) {
                Path altPath = executableResolver.resolve(alt);
                if (altPath != null) {
                    acpPath = altPath;
                    matchedAcpCommand = alt;
                    break;
                }
            }
        }
        Path cliPath = spec.cliCommand != null ? executableResolver.resolve(spec.cliCommand) : acpPath;
        boolean acpAvailable = acpPath != null;
        boolean cliInstalled = cliPath != null;
        boolean installed = acpAvailable || cliInstalled;

        m.put("installed", Boolean.valueOf(installed));
        m.put("acpAvailable", Boolean.valueOf(acpAvailable));
        m.put("cliInstalled", Boolean.valueOf(cliInstalled));
        if (!installed) {
            m.put("detectionStatus", "missing");
            return m;
        }

        if (acpAvailable && matchedAcpCommand != null) {
            m.put("command", matchedAcpCommand);
        }
        m.put("detectedCommand", acpAvailable ? matchedAcpCommand : spec.cliCommand);
        m.put("executablePath", (acpAvailable ? acpPath : cliPath).toString());
        m.put("detectionStatus", acpAvailable ? "ready" : "cli-only");
        return m;
    }

    private Map<String, Object> enrichWithLocalVersion(PresetSpec spec, Map<String, Object> existence) {
        Map<String, Object> m = new LinkedHashMap<String, Object>(existence);
        String resolvedAcpCmd = AcpClientCatalog.str(existence.get("detectedCommand"));
        Path acpPath = Boolean.TRUE.equals(existence.get("acpAvailable"))
                ? executableResolver.resolve(resolvedAcpCmd != null ? resolvedAcpCmd : spec.acpCommand)
                : null;
        Path cliPath = spec.cliCommand != null && Boolean.TRUE.equals(existence.get("cliInstalled"))
                ? executableResolver.resolve(spec.cliCommand)
                : acpPath;

        Path primaryTarget = cliPath != null ? cliPath : acpPath;
        Path fallbackTarget = (acpPath != null && !acpPath.equals(primaryTarget)) ? acpPath : null;

        String rawVersion = probeVersionWithFallback(primaryTarget, spec.versionArgs);
        String version = AcpClientCatalog.extractVersion(rawVersion);
        if (version == null && fallbackTarget != null) {
            String altRaw = probeVersionWithFallback(fallbackTarget, spec.versionArgs);
            String altVer = AcpClientCatalog.extractVersion(altRaw);
            if (altVer != null) {
                rawVersion = altRaw;
                version = altVer;
            }
        }
        if (version != null) {
            m.put("version", version);
        }
        if (rawVersion != null) {
            m.put("rawVersion", rawVersion);
        }
        return m;
    }

    private String probeVersionWithFallback(Path executable, List<String> args) {
        if (executable == null) return null;
        long started = System.currentTimeMillis();
        String out = AcpClientCatalog.firstNonBlankLine(versionProber.probeRawVersion(executable, args));
        if (AcpClientCatalog.extractVersion(out) != null) {
            return out;
        }
        long elapsed = System.currentTimeMillis() - started;
        if (elapsed < 1_500L && !Collections.singletonList("-V").equals(args)) {
            String alt = AcpClientCatalog.firstNonBlankLine(
                    versionProber.probeRawVersion(executable, Collections.singletonList("-V")));
            if (AcpClientCatalog.extractVersion(alt) != null) {
                return alt;
            }
        }
        return out;
    }

    private static Map<String, Object> basePresetMap(PresetSpec spec) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", spec.id);
        m.put("name", spec.label);
        m.put("label", spec.label);
        m.put("clientKind", spec.clientKind);
        m.put("icon", spec.icon);
        m.put("command", spec.acpCommand);
        m.put("args", new ArrayList<String>(spec.acpArgs));
        if (spec.cliCommand != null) {
            m.put("cliCommand", spec.cliCommand);
        }
        m.put("builtin", Boolean.valueOf(spec.builtin));
        m.put("description", spec.description);
        if (spec.bridgeInstallHint != null) {
            m.put("bridgeInstallHint", spec.bridgeInstallHint);
        }
        return m;
    }

    private Path resolveJavaExecutable() {
        String javaHome = AcpClientCatalog.safeTrim(System.getProperty("java.home"));
        if (javaHome != null) {
            Path p = Paths.get(javaHome, "bin", isWindows() ? "java.exe" : "java");
            if (Files.isRegularFile(p)) {
                return p.toAbsolutePath().normalize();
            }
        }
        return executableResolver.resolve("java");
    }

    private static List<Map<String, Object>> copyMapList(List<Map<String, Object>> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> copy = new ArrayList<Map<String, Object>>(source.size());
        for (Map<String, Object> item : source) {
            copy.add(new LinkedHashMap<String, Object>(item));
        }
        return copy;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /**
     * Resolves an executable command on explicit path or PATH, preferring native Windows
     * extensions ({@code .exe}, {@code .cmd}, {@code .bat}, {@code .com}, {@code .ps1}) before
     * extensionless shims so Windows {@code ProcessBuilder} never matches a POSIX npm wrapper.
     */
    static final class SystemPathResolver implements ExecutableResolver {
        private final String explicitPathEnv;
        private final boolean windows;

        SystemPathResolver() {
            this(null, isWindows());
        }

        SystemPathResolver(String explicitPathEnv, boolean windows) {
            this.explicitPathEnv = explicitPathEnv;
            this.windows = windows;
        }

        @Override
        public Path resolve(String command) {
            String cmd = AcpClientCatalog.safeTrim(command);
            if (cmd == null) return null;
            if (cmd.indexOf('/') >= 0 || cmd.indexOf('\\') >= 0) {
                return resolveCandidateFile(Paths.get(cmd));
            }
            String pathEnv = explicitPathEnv != null
                    ? explicitPathEnv
                    : (windows ? System.getenv("PATH") : PosixPathSupport.resolveEffectivePath());
            if (pathEnv == null || pathEnv.trim().isEmpty()) {
                return null;
            }
            String[] exts = resolveExtensions(cmd);
            for (String rawDir : pathEnv.split(Pattern.quote(File.pathSeparator))) {
                String dir = AcpClientCatalog.safeTrim(rawDir);
                if (dir == null) continue;
                if (dir.length() >= 2 && dir.startsWith("\"") && dir.endsWith("\"")) {
                    dir = dir.substring(1, dir.length() - 1).trim();
                }
                if (dir.isEmpty()) continue;
                for (String ext : exts) {
                    try {
                        Path valid = resolveCandidateFile(Paths.get(dir, cmd + ext));
                        if (valid != null) return valid;
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            return null;
        }

        private String[] resolveExtensions(String cmd) {
            if (!windows) return new String[]{""};
            String lower = cmd.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".exe") || lower.endsWith(".cmd") || lower.endsWith(".bat")
                    || lower.endsWith(".com") || lower.endsWith(".ps1")) {
                return new String[]{""};
            }
            return new String[]{".exe", ".cmd", ".bat", ".com", ".ps1", ""};
        }

        private Path resolveCandidateFile(Path candidate) {
            if (candidate == null || !Files.isRegularFile(candidate)) return null;
            if (!windows && !Files.isExecutable(candidate)) return null;
            return candidate.toAbsolutePath().normalize();
        }
    }

    /**
     * Executes a confirmed local binary with {@code --version} (or fallback flags) under
     * a strict timeout and bounded output capture.
     */
    static final class ProcessVersionProber implements VersionProber {
        private final boolean windows;
        private final long timeoutMs;

        ProcessVersionProber() {
            this(isWindows(), VERSION_PROBE_TIMEOUT_MS);
        }

        ProcessVersionProber(boolean windows, long timeoutMs) {
            this.windows = windows;
            this.timeoutMs = timeoutMs;
        }

        @Override
        public String probeRawVersion(Path executable, List<String> args) {
            if (executable == null || !Files.isRegularFile(executable)) return null;
            ProcessBuilder pb = new ProcessBuilder(buildCommandLine(executable, args));
            if (!windows) {
                PosixPathSupport.enrichProcessBuilderPath(pb, executable);
            }
            pb.redirectErrorStream(true);
            Process proc = null;
            try {
                proc = pb.start();
                try {
                    proc.getOutputStream().close();
                } catch (IOException ignored) {
                }
                final InputStream in = proc.getInputStream();
                final ByteArrayOutputStream baos = new ByteArrayOutputStream();
                Thread reader = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        byte[] buf = new byte[512];
                        try {
                            int n;
                            while ((n = in.read(buf)) >= 0) {
                                int remaining = MAX_OUTPUT_BYTES - baos.size();
                                if (remaining > 0 && n > 0) {
                                    baos.write(buf, 0, Math.min(n, remaining));
                                }
                            }
                        } catch (IOException ignored) {
                        } finally {
                            try {
                                in.close();
                            } catch (IOException ignored) {
                            }
                        }
                    }
                }, "ai4j-acp-ver-read");
                reader.setDaemon(true);
                reader.start();

                boolean finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
                if (!finished) {
                    proc.destroyForcibly();
                    reader.join(200L);
                    return null;
                }
                reader.join(500L);
                return AcpClientCatalog.safeTrim(new String(baos.toByteArray(), StandardCharsets.UTF_8));
            } catch (IOException ex) {
                return null;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                if (proc != null) proc.destroyForcibly();
                return null;
            } finally {
                if (proc != null && proc.isAlive()) {
                    proc.destroyForcibly();
                }
            }
        }

        private List<String> buildCommandLine(Path executable, List<String> args) {
            String absPath = executable.toAbsolutePath().normalize().toString();
            String lower = absPath.toLowerCase(Locale.ROOT);
            List<String> cmd = new ArrayList<String>();
            if (windows && (lower.endsWith(".cmd") || lower.endsWith(".bat"))) {
                cmd.add("cmd.exe");
                cmd.add("/d");
                cmd.add("/c");
                cmd.add("call");
                cmd.add(absPath);
            } else if (windows && lower.endsWith(".ps1")) {
                cmd.add("powershell.exe");
                cmd.add("-NoProfile");
                cmd.add("-NonInteractive");
                cmd.add("-ExecutionPolicy");
                cmd.add("Bypass");
                cmd.add("-File");
                cmd.add(absPath);
            } else {
                cmd.add(absPath);
            }
            if (args != null) cmd.addAll(args);
            return cmd;
        }
    }
}

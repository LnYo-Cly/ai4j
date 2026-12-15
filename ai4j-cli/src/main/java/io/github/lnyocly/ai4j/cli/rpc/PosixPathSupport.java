package io.github.lnyocly.ai4j.cli.rpc;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Resolves the full POSIX user {@code PATH} on macOS and Linux when the daemon is
 * launched from a GUI app bundle ({@code launchd}) whose inherited {@code PATH} is
 * restricted to {@code /usr/bin:/bin:/usr/sbin:/sbin}.
 *
 * <p>Combines a short, bounded login-shell probe with common developer CLI paths
 * (Homebrew, Claude native installer, nvm, fnm, volta, bun, pnpm, cargo, mise,
 * asdf) so both executable discovery and {@code #!/usr/bin/env node} subprocesses
 * work consistently.</p>
 */
final class PosixPathSupport {

    static final String PATH_MARKER_START = "__AI4J_PATH_BEGIN__";
    static final String PATH_MARKER_END = "__AI4J_PATH_END__";

    private static final long INTERACTIVE_SHELL_TIMEOUT_MS = 1_800L;
    private static final long LOGIN_SHELL_TIMEOUT_MS = 1_200L;
    private static final int MAX_PROBE_OUTPUT_BYTES = 16_384;

    private static final List<String> STANDARD_SYSTEM_DIRS = Collections.unmodifiableList(Arrays.asList(
            "/opt/homebrew/bin",
            "/opt/homebrew/sbin",
            "/usr/local/bin",
            "/usr/local/sbin"
    ));

    private static final List<String> HOME_RELATIVE_BIN_DIRS = Collections.unmodifiableList(Arrays.asList(
            ".local/bin",
            ".claude/local",
            ".claude/local/node_modules/.bin",
            ".opencode/bin",
            ".bun/bin",
            ".volta/bin",
            ".cargo/bin",
            ".npm-global/bin",
            ".pnpm-global/bin",
            "Library/pnpm",
            ".local/share/pnpm",
            ".local/share/mise/shims",
            ".asdf/shims",
            ".nodenv/shims",
            ".fnm/current/bin",
            "Library/Application Support/fnm/aliases/default/bin",
            ".nvm/current/bin"
    ));

    private static final List<String> FALLBACK_SYSTEM_DIRS = Collections.unmodifiableList(Arrays.asList(
            "/usr/bin",
            "/bin",
            "/usr/sbin",
            "/sbin"
    ));

    private static volatile String cachedEffectivePath;

    private PosixPathSupport() {
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    static boolean isMac() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("mac") || os.contains("darwin");
    }

    /**
     * Returns the cached enriched {@code PATH} on macOS/Linux, or raw {@code PATH} on Windows.
     */
    static String resolveEffectivePath() {
        if (isWindows()) {
            return System.getenv("PATH");
        }
        String existing = cachedEffectivePath;
        if (existing != null) {
            return existing;
        }
        synchronized (PosixPathSupport.class) {
            if (cachedEffectivePath != null) {
                return cachedEffectivePath;
            }
            String currentPath = System.getenv("PATH");
            String shellPath = probeLoginShellPath();
            String homeStr = AcpClientCatalog.safeTrim(System.getProperty("user.home"));
            if (homeStr == null) {
                homeStr = AcpClientCatalog.safeTrim(System.getenv().get("HOME"));
            }
            Path homeDir = homeStr != null ? Paths.get(homeStr) : null;
            List<Path> sysDirs = new ArrayList<Path>(STANDARD_SYSTEM_DIRS.size());
            for (String s : STANDARD_SYSTEM_DIRS) {
                sysDirs.add(Paths.get(s));
            }
            cachedEffectivePath = buildEffectivePath(currentPath, shellPath, homeDir, sysDirs, true);
            return cachedEffectivePath;
        }
    }

    /**
     * Enriches {@code PATH} on a {@link ProcessBuilder} for non-Windows hosts so
     * scripts using {@code #!/usr/bin/env node} or invoking sibling CLI binaries
     * succeed even when launched from a GUI app bundle.
     */
    static void enrichProcessBuilderPath(ProcessBuilder pb, Path executableHint) {
        if (pb == null || isWindows()) {
            return;
        }
        Map<String, String> env = pb.environment();
        String existing = env.get("PATH");
        String effective = resolveEffectivePath();
        List<String> sources = new ArrayList<String>(3);
        Path parentDir = executableHint != null ? executableHint.getParent() : null;
        if (parentDir != null) {
            sources.add(parentDir.toAbsolutePath().normalize().toString());
        }
        if (existing != null && !existing.trim().isEmpty()) {
            sources.add(existing);
        }
        if (effective != null && !effective.trim().isEmpty()) {
            sources.add(effective);
        }
        String merged = mergePathSources(sources, File.pathSeparator);
        if (!merged.isEmpty()) {
            env.put("PATH", merged);
        }
    }

    static String buildEffectivePath(String currentPath,
                                     String shellPath,
                                     Path homeDir,
                                     List<Path> systemPrefixDirs,
                                     boolean existingOnly) {
        List<String> sources = new ArrayList<String>();
        if (shellPath != null && !shellPath.trim().isEmpty()) {
            sources.add(shellPath);
        }
        if (currentPath != null && !currentPath.trim().isEmpty()) {
            sources.add(currentPath);
        }
        List<Path> discovered = discoverCommonBinDirs(homeDir, systemPrefixDirs, existingOnly);
        for (Path dir : discovered) {
            sources.add(dir.toString());
        }
        return mergePathSources(sources, File.pathSeparator);
    }

    static List<Path> discoverCommonBinDirs(Path homeDir,
                                            List<Path> systemPrefixDirs,
                                            boolean existingOnly) {
        List<Path> candidates = new ArrayList<Path>();
        if (systemPrefixDirs != null) {
            candidates.addAll(systemPrefixDirs);
        }
        if (homeDir != null) {
            for (String rel : HOME_RELATIVE_BIN_DIRS) {
                candidates.add(homeDir.resolve(rel));
            }
            candidates.addAll(collectNvmBinDirs(homeDir, existingOnly));
            candidates.addAll(collectFnmBinDirs(homeDir.resolve("Library/Application Support/fnm"), existingOnly));
            candidates.addAll(collectFnmBinDirs(homeDir.resolve(".fnm"), existingOnly));
        }
        for (String tail : FALLBACK_SYSTEM_DIRS) {
            candidates.add(Paths.get(tail));
        }

        List<Path> out = new ArrayList<Path>(candidates.size());
        for (Path p : candidates) {
            if (!existingOnly || Files.isDirectory(p)) {
                out.add(p);
            }
        }
        return out;
    }

    static String extractMarkedPath(String stdout) {
        if (stdout == null || stdout.isEmpty()) {
            return null;
        }
        int startIdx = stdout.indexOf(PATH_MARKER_START);
        if (startIdx < 0) {
            return null;
        }
        int contentStart = startIdx + PATH_MARKER_START.length();
        int endIdx = stdout.indexOf(PATH_MARKER_END, contentStart);
        if (endIdx < 0) {
            return null;
        }
        return AcpClientCatalog.safeTrim(stdout.substring(contentStart, endIdx));
    }

    static String mergePathSources(List<String> sources, String sep) {
        Set<String> seen = new LinkedHashSet<String>();
        String splitRegex = Pattern.quote(sep);
        if (sources != null) {
            for (String source : sources) {
                if (source == null || source.trim().isEmpty()) {
                    continue;
                }
                for (String raw : source.split(splitRegex)) {
                    String dir = AcpClientCatalog.safeTrim(raw);
                    if (dir == null) {
                        continue;
                    }
                    if (dir.length() >= 2 && dir.startsWith("\"") && dir.endsWith("\"")) {
                        dir = dir.substring(1, dir.length() - 1).trim();
                    }
                    if (!dir.isEmpty()) {
                        seen.add(dir);
                    }
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String item : seen) {
            if (sb.length() > 0) {
                sb.append(sep);
            }
            sb.append(item);
        }
        return sb.toString();
    }

    private static List<Path> collectNvmBinDirs(Path homeDir, boolean existingOnly) {
        List<Path> out = new ArrayList<Path>();
        Path nvmRoot = homeDir.resolve(".nvm");
        Path versionsDir = nvmRoot.resolve("versions").resolve("node");
        if (!Files.isDirectory(versionsDir)) {
            return out;
        }

        final List<VersionDir> versionDirs = new ArrayList<VersionDir>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(versionsDir)) {
            for (Path entry : stream) {
                Path bin = entry.resolve("bin");
                Path fileName = entry.getFileName();
                if (fileName != null && (!existingOnly || Files.isDirectory(bin))) {
                    versionDirs.add(new VersionDir(fileName.toString(), bin));
                }
            }
        } catch (IOException ignored) {
            return out;
        }

        Collections.sort(versionDirs, VERSION_DESC);

        Path defaultAlias = nvmRoot.resolve("alias").resolve("default");
        if (Files.isRegularFile(defaultAlias)) {
            try {
                String alias = AcpClientCatalog.safeTrim(
                        new String(Files.readAllBytes(defaultAlias), StandardCharsets.UTF_8));
                if (alias != null) {
                    String normalized = alias.startsWith("v") ? alias : ("v" + alias);
                    for (VersionDir vd : versionDirs) {
                        if (vd.name.equals(alias) || vd.name.equals(normalized) || vd.name.startsWith(normalized)) {
                            out.add(vd.binDir);
                            break;
                        }
                    }
                }
            } catch (IOException ignored) {
            }
        }

        for (VersionDir vd : versionDirs) {
            if (!out.contains(vd.binDir)) {
                out.add(vd.binDir);
            }
        }
        return out;
    }

    private static List<Path> collectFnmBinDirs(Path fnmBase, boolean existingOnly) {
        List<Path> out = new ArrayList<Path>();
        Path versionsDir = fnmBase.resolve("node-versions");
        if (!Files.isDirectory(versionsDir)) {
            return out;
        }
        List<VersionDir> versionDirs = new ArrayList<VersionDir>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(versionsDir)) {
            for (Path entry : stream) {
                Path bin = entry.resolve("installation").resolve("bin");
                Path fileName = entry.getFileName();
                if (fileName != null && (!existingOnly || Files.isDirectory(bin))) {
                    versionDirs.add(new VersionDir(fileName.toString(), bin));
                }
            }
        } catch (IOException ignored) {
            return out;
        }
        Collections.sort(versionDirs, VERSION_DESC);
        for (VersionDir vd : versionDirs) {
            out.add(vd.binDir);
        }
        return out;
    }

    private static String probeLoginShellPath() {
        String defaultShell = isMac() ? "/bin/zsh" : "/bin/sh";
        String envShell = AcpClientCatalog.safeTrim(System.getenv("SHELL"));
        String shell = (envShell != null && Files.isRegularFile(Paths.get(envShell))) ? envShell : defaultShell;
        if (!Files.isRegularFile(Paths.get(shell))) {
            return null;
        }
        if (shell.endsWith("/fish") || "fish".equals(shell)) {
            String script = "printf '" + PATH_MARKER_START + "%s" + PATH_MARKER_END + "' (string join ':' $PATH)";
            return runShellProbe(Arrays.asList(shell, "-l", "-c", script), INTERACTIVE_SHELL_TIMEOUT_MS);
        }
        String script = "printf '" + PATH_MARKER_START + "%s" + PATH_MARKER_END + "' \"$PATH\"";
        String interactive = runShellProbe(Arrays.asList(shell, "-l", "-i", "-c", script), INTERACTIVE_SHELL_TIMEOUT_MS);
        if (interactive != null) {
            return interactive;
        }
        return runShellProbe(Arrays.asList(shell, "-l", "-c", script), LOGIN_SHELL_TIMEOUT_MS);
    }

    private static String runShellProbe(List<String> command, long timeoutMs) {
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(false);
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
                            int remaining = MAX_PROBE_OUTPUT_BYTES - baos.size();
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
            }, "ai4j-posix-path-read");
            reader.setDaemon(true);
            reader.start();

            boolean finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                reader.join(200L);
                return null;
            }
            reader.join(300L);
            return extractMarkedPath(new String(baos.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            return null;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            if (proc != null) {
                proc.destroyForcibly();
            }
            return null;
        } finally {
            if (proc != null && proc.isAlive()) {
                proc.destroyForcibly();
            }
        }
    }

    private static final class VersionDir {
        final String name;
        final Path binDir;
        final long major;
        final long minor;
        final long patch;

        VersionDir(String name, Path binDir) {
            this.name = name;
            this.binDir = binDir;
            long[] parsed = parseSemver(name);
            this.major = parsed[0];
            this.minor = parsed[1];
            this.patch = parsed[2];
        }

        private static long[] parseSemver(String raw) {
            long[] out = new long[]{0L, 0L, 0L};
            if (raw == null) {
                return out;
            }
            String s = raw.trim();
            if (s.startsWith("v") || s.startsWith("V")) {
                s = s.substring(1);
            }
            int dash = s.indexOf('-');
            if (dash >= 0) {
                s = s.substring(0, dash);
            }
            String[] parts = s.split("\\.");
            for (int i = 0; i < Math.min(3, parts.length); i++) {
                try {
                    out[i] = Long.parseLong(parts[i]);
                } catch (NumberFormatException ignored) {
                }
            }
            return out;
        }
    }

    private static final Comparator<VersionDir> VERSION_DESC = new Comparator<VersionDir>() {
        @Override
        public int compare(VersionDir a, VersionDir b) {
            int cmp = Long.compare(b.major, a.major);
            if (cmp != 0) return cmp;
            cmp = Long.compare(b.minor, a.minor);
            if (cmp != 0) return cmp;
            cmp = Long.compare(b.patch, a.patch);
            if (cmp != 0) return cmp;
            return b.name.compareTo(a.name);
        }
    };
}

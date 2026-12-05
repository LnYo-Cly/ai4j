package io.github.lnyocly.ai4j.tool;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

/**
 * Resolves the native {@code rg} (ripgrep) binary in deterministic priority order:
 * <ol>
 *   <li>Explicit path override passed by caller</li>
 *   <li>System property {@code ai4j.rg.path}</li>
 *   <li>Environment variable {@code AI4J_RG_PATH}</li>
 *   <li>Bundled/cached binary under {@code ~/.ai4j/bin/rg(.exe)} (respecting {@code ai4j.home} / {@code AI4J_HOME})</li>
 *   <li>System {@code PATH} lookup</li>
 * </ol>
 */
public final class RipgrepBinaryResolver {

    public static final String ENV_RG_PATH = "AI4J_RG_PATH";
    public static final String PROP_RG_PATH = "ai4j.rg.path";
    public static final String ENV_AI4J_HOME = "AI4J_HOME";
    public static final String PROP_AI4J_HOME = "ai4j.home";

    private RipgrepBinaryResolver() {
    }

    public static final class Resolution {
        private final Path binaryPath;
        private final String source;

        public Resolution(Path binaryPath, String source) {
            this.binaryPath = binaryPath;
            this.source = source == null ? "none" : source;
        }

        public Path getBinaryPath() {
            return binaryPath;
        }

        public String getSource() {
            return source;
        }

        public boolean isAvailable() {
            return binaryPath != null;
        }
    }

    public static Resolution resolve() {
        return resolve(null, System.getenv(), System.getProperties(), null);
    }

    public static Resolution resolve(Path explicitOverride) {
        return resolve(explicitOverride, System.getenv(), System.getProperties(), null);
    }

    public static Resolution resolve(Path explicitOverride,
                                     Map<String, String> env,
                                     Properties properties,
                                     Path ai4jHomeOverride) {
        boolean windows = isWindows();
        if (explicitOverride != null && isUsableExecutable(explicitOverride, windows)) {
            return new Resolution(explicitOverride.toAbsolutePath().normalize(), "override");
        }

        String propPath = properties == null ? null : trimToNull(properties.getProperty(PROP_RG_PATH));
        if (propPath != null) {
            Path candidate = safePath(propPath);
            if (candidate != null && isUsableExecutable(candidate, windows)) {
                return new Resolution(candidate.toAbsolutePath().normalize(), "property");
            }
        }

        String envPath = env == null ? null : trimToNull(env.get(ENV_RG_PATH));
        if (envPath != null) {
            Path candidate = safePath(envPath);
            if (candidate != null && isUsableExecutable(candidate, windows)) {
                return new Resolution(candidate.toAbsolutePath().normalize(), "env");
            }
        }

        Path ai4jHome = resolveAi4jHome(ai4jHomeOverride, env, properties);
        if (ai4jHome != null) {
            Path bundled = ai4jHome.resolve("bin").resolve(binaryFileName(windows));
            if (isUsableExecutable(bundled, windows)) {
                return new Resolution(bundled.toAbsolutePath().normalize(), "bundled");
            }
        }

        Path fromSystemPath = findOnSystemPath(env, windows);
        if (fromSystemPath != null) {
            return new Resolution(fromSystemPath.toAbsolutePath().normalize(), "path");
        }

        return new Resolution(null, "none");
    }

    public static String probeVersion(Path binary, long timeoutMs) {
        if (binary == null) {
            return null;
        }
        long effectiveTimeout = timeoutMs <= 0L ? 3000L : timeoutMs;
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(binary.toString(), "--version");
            pb.redirectErrorStream(true);
            process = pb.start();
            final StringBuilder firstLine = new StringBuilder();
            final Process procRef = process;
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(procRef.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            if (firstLine.length() == 0) {
                                firstLine.append(line.trim());
                            }
                        }
                    } catch (IOException ignored) {
                    }
                }
            }, "ai4j-rg-version-probe");
            reader.setDaemon(true);
            reader.start();

            boolean finished = process.waitFor(effectiveTimeout, TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                return null;
            }
            reader.join(1000L);
            if (process.exitValue() != 0) {
                return null;
            }
            String out = firstLine.toString().trim();
            return out.isEmpty() ? null : out;
        } catch (IOException ignored) {
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            return null;
        }
    }

    static String binaryFileName(boolean windows) {
        return windows ? "rg.exe" : "rg";
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static Path resolveAi4jHome(Path override, Map<String, String> env, Properties properties) {
        if (override != null) {
            return override.toAbsolutePath().normalize();
        }
        String propHome = properties == null ? null : trimToNull(properties.getProperty(PROP_AI4J_HOME));
        if (propHome != null) {
            Path p = safePath(propHome);
            if (p != null) {
                return p.toAbsolutePath().normalize();
            }
        }
        String envHome = env == null ? null : trimToNull(env.get(ENV_AI4J_HOME));
        if (envHome != null) {
            Path p = safePath(envHome);
            if (p != null) {
                return p.toAbsolutePath().normalize();
            }
        }
        String userHome = properties == null ? System.getProperty("user.home", ".") : properties.getProperty("user.home", ".");
        if (trimToNull(userHome) == null) {
            return null;
        }
        return Paths.get(userHome).resolve(".ai4j").toAbsolutePath().normalize();
    }

    private static Path findOnSystemPath(Map<String, String> env, boolean windows) {
        if (env == null || env.isEmpty()) {
            return null;
        }
        String rawPath = env.get("PATH");
        if (rawPath == null && windows) {
            for (Map.Entry<String, String> entry : env.entrySet()) {
                if (entry.getKey() != null && "path".equalsIgnoreCase(entry.getKey())) {
                    rawPath = entry.getValue();
                    break;
                }
            }
        }
        if (rawPath == null || rawPath.trim().isEmpty()) {
            return null;
        }
        String[] dirs = rawPath.split(java.util.regex.Pattern.quote(File.pathSeparator));
        String[] candidates = windows ? new String[]{"rg.exe", "rg.cmd", "rg.bat", "rg"} : new String[]{"rg"};
        for (String dir : dirs) {
            String trimmedDir = trimToNull(dir);
            if (trimmedDir == null) {
                continue;
            }
            if (trimmedDir.length() >= 2 && trimmedDir.startsWith("\"") && trimmedDir.endsWith("\"")) {
                trimmedDir = trimmedDir.substring(1, trimmedDir.length() - 1);
            }
            Path base = safePath(trimmedDir);
            if (base == null || !Files.isDirectory(base)) {
                continue;
            }
            for (String name : candidates) {
                Path candidate = base.resolve(name);
                if (isUsableExecutable(candidate, windows)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static boolean isUsableExecutable(Path path, boolean windows) {
        if (path == null) {
            return false;
        }
        try {
            if (!Files.isRegularFile(path)) {
                return false;
            }
            return windows || Files.isExecutable(path);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static Path safePath(String raw) {
        try {
            return Paths.get(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

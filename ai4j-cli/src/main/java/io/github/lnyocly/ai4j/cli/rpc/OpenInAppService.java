package io.github.lnyocly.ai4j.cli.rpc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Safely resolves workspace or skill paths and launches external editors / file managers
 * asynchronously ({@code POST /files/open-in-app}).
 */
final class OpenInAppService {

    interface ProcessLauncher {
        void launch(List<String> command, Path workingDir) throws IOException;
    }

    private static final ProcessLauncher DEFAULT_LAUNCHER = new ProcessLauncher() {
        @Override
        public void launch(List<String> command, Path workingDir) throws IOException {
            ProcessBuilder pb = new ProcessBuilder(command);
            if (workingDir != null && Files.isDirectory(workingDir)) {
                pb.directory(workingDir.toFile());
            }
            pb.redirectErrorStream(true);
            pb.start();
        }
    };

    private final ProcessLauncher launcher;
    private final String osName;

    OpenInAppService() {
        this(DEFAULT_LAUNCHER, System.getProperty("os.name", ""));
    }

    OpenInAppService(ProcessLauncher launcher, String osName) {
        this.launcher = launcher == null ? DEFAULT_LAUNCHER : launcher;
        this.osName = osName == null ? "" : osName;
    }

    Map<String, Object> openInApp(Path workspacePath,
                                  Collection<Path> extraAllowedRoots,
                                  String rawPath,
                                  String rawApp,
                                  Integer line) {
        String app = normalizeApp(rawApp);
        if (rawPath == null || rawPath.trim().isEmpty()) {
            return result(false, app, "", "path is required");
        }
        Path resolved = resolveAllowedPath(workspacePath, extraAllowedRoots, rawPath.trim());
        if (resolved == null) {
            return result(false, app, rawPath.trim(), "Path is outside allowed workspace or skill roots");
        }
        if (!Files.exists(resolved)) {
            return result(false, app, resolved.toString(), "File or directory does not exist");
        }
        int lineNum = line != null && line.intValue() > 0 ? line.intValue() : 0;
        List<String> cmd = buildCommand(osName, app, resolved, lineNum);
        if (cmd.isEmpty()) {
            return result(false, app, resolved.toString(), "Unsupported app: " + rawApp);
        }
        try {
            launcher.launch(cmd, workspacePath);
            return result(true, app, resolved.toString(), null);
        } catch (IOException ex) {
            return result(false, app, resolved.toString(),
                    ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        }
    }

    static String normalizeApp(String rawApp) {
        if (rawApp == null || rawApp.trim().isEmpty()) {
            return "explorer";
        }
        String lower = rawApp.trim().toLowerCase(Locale.ROOT);
        if ("idea".equals(lower) || "intellij".equals(lower) || "idea64".equals(lower)) {
            return "idea";
        }
        if ("vscode".equals(lower) || "code".equals(lower) || "vs-code".equals(lower)) {
            return "vscode";
        }
        if ("cursor".equals(lower)) {
            return "cursor";
        }
        if ("explorer".equals(lower) || "finder".equals(lower) || "reveal".equals(lower) || "folder".equals(lower)) {
            return "explorer";
        }
        return lower;
    }

    static Path resolveAllowedPath(Path workspacePath, Collection<Path> extraAllowedRoots, String rawPath) {
        try {
            Path normWs = workspacePath == null ? null : workspacePath.toAbsolutePath().normalize();
            Path candidate = Paths.get(rawPath);
            Path resolved = candidate.isAbsolute()
                    ? candidate.toAbsolutePath().normalize()
                    : (normWs == null ? candidate.toAbsolutePath().normalize() : normWs.resolve(candidate).normalize());
            if (normWs != null && resolved.startsWith(normWs)) {
                return resolved;
            }
            Path home = Paths.get(System.getProperty("user.home", ".")).toAbsolutePath().normalize();
            Path ai4jHome = home.resolve(".ai4j").normalize();
            Path agentsSkills = home.resolve(".agents").resolve("skills").normalize();
            Path claudeSkills = home.resolve(".claude").resolve("skills").normalize();
            if (resolved.startsWith(ai4jHome)
                    || resolved.startsWith(agentsSkills)
                    || resolved.startsWith(claudeSkills)) {
                return resolved;
            }
            if (extraAllowedRoots != null) {
                for (Path root : extraAllowedRoots) {
                    if (root != null && resolved.startsWith(root.toAbsolutePath().normalize())) {
                        return resolved;
                    }
                }
            }
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    static List<String> buildCommand(String osName, String app, Path resolved, int line) {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        boolean isWindows = os.contains("win");
        boolean isMac = os.contains("mac");
        String abs = resolved.toAbsolutePath().normalize().toString();
        List<String> cmd = new ArrayList<String>();

        if ("idea".equals(app)) {
            cmd.add(isWindows ? "idea64.exe" : "idea");
            if (line > 0) {
                cmd.add("--line");
                cmd.add(String.valueOf(line));
            }
            cmd.add(abs);
            return cmd;
        }
        if ("vscode".equals(app)) {
            if (isWindows) {
                cmd.add("cmd.exe");
                cmd.add("/c");
                cmd.add("code");
            } else {
                cmd.add("code");
            }
            cmd.add("-g");
            cmd.add(line > 0 ? (abs + ":" + line) : abs);
            return cmd;
        }
        if ("cursor".equals(app)) {
            if (isWindows) {
                cmd.add("cmd.exe");
                cmd.add("/c");
                cmd.add("cursor");
            } else {
                cmd.add("cursor");
            }
            cmd.add("-g");
            cmd.add(line > 0 ? (abs + ":" + line) : abs);
            return cmd;
        }
        if ("explorer".equals(app)) {
            if (isWindows) {
                cmd.add("explorer.exe");
                if (Files.isDirectory(resolved)) {
                    cmd.add(abs);
                } else {
                    cmd.add("/select," + abs);
                }
            } else if (isMac) {
                cmd.add("open");
                if (!Files.isDirectory(resolved)) {
                    cmd.add("-R");
                }
                cmd.add(abs);
            } else {
                cmd.add("xdg-open");
                Path target = Files.isDirectory(resolved) ? resolved : resolved.getParent();
                cmd.add(target == null ? abs : target.toString());
            }
            return cmd;
        }
        return cmd;
    }

    private static Map<String, Object> result(boolean opened, String app, String path, String error) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("opened", Boolean.valueOf(opened));
        out.put("app", app);
        out.put("path", path);
        if (error != null && !error.isEmpty()) {
            out.put("error", error);
        }
        return out;
    }
}

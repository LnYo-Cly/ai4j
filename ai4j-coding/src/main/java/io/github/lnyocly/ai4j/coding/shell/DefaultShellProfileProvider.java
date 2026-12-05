package io.github.lnyocly.ai4j.coding.shell;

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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Default multi-platform {@link ShellProfileProvider}.
 *
 * <p>Windows auto-detection priority:
 * <ol>
 *   <li>Git Bash ({@code Git\bin\bash.exe -lc}, never {@code git-bash.exe})</li>
 *   <li>PowerShell 7 ({@code pwsh -NoLogo -NoProfile -NonInteractive -Command})</li>
 *   <li>Windows PowerShell ({@code powershell.exe -NoLogo -NoProfile -NonInteractive -Command})</li>
 *   <li>Command Prompt ({@code cmd.exe /d /s /c})</li>
 * </ol>
 * Installed WSL distributions ({@code wsl.exe -l -q}) are also enumerated and selectable via
 * {@code wsl:<distro>}. On macOS and Linux, {@code $SHELL} ({@code zsh}/{@code bash}/{@code sh})
 * is preferred with {@code -lc}.
 */
public class DefaultShellProfileProvider implements ShellProfileProvider {

    public static final String PROFILE_AUTO = "auto";
    public static final String PROFILE_GIT_BASH = "git-bash";
    public static final String PROFILE_PWSH = "pwsh";
    public static final String PROFILE_POWERSHELL = "powershell";
    public static final String PROFILE_CMD = "cmd";
    public static final String PROFILE_WSL_PREFIX = "wsl:";
    public static final String PROFILE_POSIX = "posix";

    private static final String SHELL_PROFILE_PROPERTY = "ai4j.shell.profile";
    private static final String SHELL_PROFILE_ENV = "AI4J_SHELL_PROFILE";
    private static final String GIT_BASH_PATH_ENV = "AI4J_GIT_BASH_PATH";

    /**
     * Abstraction over host OS queries so detection logic is cleanly unit-testable across OSes.
     */
    public interface EnvironmentProbe {
        String osName();

        String env(String name);

        String property(String name);

        boolean isRegularFile(String path);

        String findExecutableOnPath(String executableName);

        List<String> detectWslDistros(String wslExecutable);
    }

    private static final long SYSTEM_CACHE_TTL_MS = 60_000L;
    private static volatile List<ShellProfile> cachedSystemProfiles;
    private static volatile long cachedSystemProfilesAtMs;

    private final EnvironmentProbe probe;
    private final boolean useSystemCache;

    public DefaultShellProfileProvider() {
        this(new SystemEnvironmentProbe(), true);
    }

    public DefaultShellProfileProvider(EnvironmentProbe probe) {
        this(probe == null ? new SystemEnvironmentProbe() : probe, probe == null);
    }

    private DefaultShellProfileProvider(EnvironmentProbe probe, boolean useSystemCache) {
        this.probe = probe;
        this.useSystemCache = useSystemCache;
    }

    @Override
    public List<ShellProfile> listProfiles() {
        if (useSystemCache) {
            long now = System.currentTimeMillis();
            List<ShellProfile> cached = cachedSystemProfiles;
            if (cached != null && (now - cachedSystemProfilesAtMs) < SYSTEM_CACHE_TTL_MS) {
                return cached;
            }
            List<ShellProfile> detected = isWindows(probe.osName())
                    ? detectWindowsProfiles()
                    : detectPosixProfiles();
            List<ShellProfile> unmodifiable = Collections.unmodifiableList(detected);
            updateSystemProfileCache(unmodifiable, now);
            return unmodifiable;
        }
        if (isWindows(probe.osName())) {
            return detectWindowsProfiles();
        }
        return detectPosixProfiles();
    }

    private static void updateSystemProfileCache(List<ShellProfile> profiles, long timestampMs) {
        cachedSystemProfiles = profiles;
        cachedSystemProfilesAtMs = timestampMs;
    }

    @Override
    public Optional<ShellProfile> findProfile(String profileId) {
        if (isBlank(profileId)) {
            return Optional.empty();
        }
        String trimmed = profileId.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);

        // Fast-path non-WSL profiles on Windows without spawning wsl.exe -l -q
        if (isWindows(probe.osName())) {
            if (PROFILE_GIT_BASH.equals(lower) || "gitbash".equals(lower) || "bash".equals(lower)) {
                String path = detectGitBashExecutable();
                return isBlank(path) ? Optional.<ShellProfile>empty() : Optional.of(createGitBashProfile(path));
            }
            if (PROFILE_PWSH.equals(lower) || "pwsh7".equals(lower) || "powershell7".equals(lower) || "pwsh.exe".equals(lower)) {
                String path = detectPwshExecutable();
                return isBlank(path) ? Optional.<ShellProfile>empty() : Optional.of(createPwshProfile(path));
            }
            if (PROFILE_POWERSHELL.equals(lower) || "winps".equals(lower) || "powershell.exe".equals(lower) || "windows-powershell".equals(lower)) {
                String path = detectWindowsPowerShellExecutable();
                return isBlank(path) ? Optional.<ShellProfile>empty() : Optional.of(createWindowsPowerShellProfile(path));
            }
            if (PROFILE_CMD.equals(lower) || "cmd.exe".equals(lower)) {
                return Optional.of(createCmdProfile(detectCmdExecutable()));
            }
        }

        List<ShellProfile> available = listProfiles();

        // Exact id match (case-insensitive)
        for (ShellProfile profile : available) {
            if (profile.getId() != null && profile.getId().equalsIgnoreCase(trimmed)) {
                return Optional.of(profile);
            }
        }

        if ("wsl".equals(lower)) {
            return findByKind(available, ShellProfile.Kind.WSL);
        }
        if (lower.startsWith(PROFILE_WSL_PREFIX)) {
            String distro = trimmed.substring(PROFILE_WSL_PREFIX.length()).trim();
            if (!distro.isEmpty()) {
                for (ShellProfile profile : available) {
                    if (profile.getKind() == ShellProfile.Kind.WSL
                            && profile.getDistroName() != null
                            && profile.getDistroName().equalsIgnoreCase(distro)) {
                        return Optional.of(profile);
                    }
                }
                if (isWindows(probe.osName())) {
                    String wslPath = detectWslExecutable();
                    if (!isBlank(wslPath)) {
                        return Optional.of(createWslProfile(wslPath, distro));
                    }
                }
            }
            return Optional.empty();
        }
        if (PROFILE_POSIX.equals(lower)) {
            return findByKind(available, ShellProfile.Kind.POSIX);
        }

        // POSIX shell basename match (zsh / bash / sh)
        if (!isWindows(probe.osName())) {
            for (ShellProfile profile : available) {
                if (profile.getKind() == ShellProfile.Kind.POSIX
                        && baseName(profile.getExecutablePath()).equalsIgnoreCase(lower)) {
                    return Optional.of(profile);
                }
            }
        }
        return Optional.empty();
    }

    @Override
    public ShellProfile resolveProfile(String preferredProfileId) {
        String requested = preferredProfileId;
        if (isBlank(requested)) {
            requested = firstNonBlank(probe.property(SHELL_PROFILE_PROPERTY), probe.env(SHELL_PROFILE_ENV));
        }
        if (!isBlank(requested) && !PROFILE_AUTO.equalsIgnoreCase(requested.trim())) {
            Optional<ShellProfile> explicit = findProfile(requested.trim());
            if (explicit.isPresent()) {
                return explicit.get();
            }
        }
        if (isWindows(probe.osName())) {
            return resolveAutoWindowsProfile();
        }
        List<ShellProfile> available = detectPosixProfiles();
        if (!available.isEmpty()) {
            return available.get(0);
        }
        return createPosixProfile("sh", "sh");
    }

    private ShellProfile resolveAutoWindowsProfile() {
        String gitBashPath = detectGitBashExecutable();
        if (!isBlank(gitBashPath)) {
            return createGitBashProfile(gitBashPath);
        }
        String pwshPath = detectPwshExecutable();
        if (!isBlank(pwshPath)) {
            return createPwshProfile(pwshPath);
        }
        String windowsPowerShellPath = detectWindowsPowerShellExecutable();
        if (!isBlank(windowsPowerShellPath)) {
            return createWindowsPowerShellProfile(windowsPowerShellPath);
        }
        return createCmdProfile(detectCmdExecutable());
    }

    private List<ShellProfile> detectWindowsProfiles() {
        List<ShellProfile> profiles = new ArrayList<ShellProfile>();

        // 1. Git Bash (Git\bin\bash.exe -lc, NEVER git-bash.exe)
        String gitBashPath = detectGitBashExecutable();
        if (!isBlank(gitBashPath)) {
            profiles.add(createGitBashProfile(gitBashPath));
        }

        // 2. PowerShell 7 (pwsh)
        String pwshPath = detectPwshExecutable();
        if (!isBlank(pwshPath)) {
            profiles.add(createPwshProfile(pwshPath));
        }

        // 3. Windows PowerShell (powershell.exe)
        String windowsPowerShellPath = detectWindowsPowerShellExecutable();
        if (!isBlank(windowsPowerShellPath)) {
            profiles.add(createWindowsPowerShellProfile(windowsPowerShellPath));
        }

        // 4. cmd.exe (always available fallback on Windows)
        String cmdPath = detectCmdExecutable();
        profiles.add(createCmdProfile(cmdPath));

        // 5. WSL distributions (wsl.exe -l -q)
        String wslPath = detectWslExecutable();
        if (!isBlank(wslPath)) {
            List<String> distros = probe.detectWslDistros(wslPath);
            if (distros != null) {
                Set<String> seen = new LinkedHashSet<String>();
                for (String distro : distros) {
                    String cleaned = cleanDistroName(distro);
                    if (!isBlank(cleaned) && seen.add(cleaned.toLowerCase(Locale.ROOT))) {
                        profiles.add(createWslProfile(wslPath, cleaned));
                    }
                }
            }
        }

        return Collections.unmodifiableList(profiles);
    }

    private List<ShellProfile> detectPosixProfiles() {
        Map<String, ShellProfile> byId = new LinkedHashMap<String, ShellProfile>();

        String envShell = probe.env("SHELL");
        if (!isBlank(envShell)) {
            String trimmed = envShell.trim();
            String name = baseName(trimmed).toLowerCase(Locale.ROOT);
            if (isSupportedPosixShellName(name) && probe.isRegularFile(trimmed)) {
                byId.put(name, createPosixProfile(name, trimmed));
            }
        }

        String[] defaultShells = new String[]{"zsh", "bash", "sh"};
        String[][] standardPaths = new String[][]{
                {"/bin/zsh", "/usr/bin/zsh", "/usr/local/bin/zsh"},
                {"/bin/bash", "/usr/bin/bash", "/usr/local/bin/bash"},
                {"/bin/sh", "/usr/bin/sh"}
        };
        for (int i = 0; i < defaultShells.length; i++) {
            String name = defaultShells[i];
            if (byId.containsKey(name)) {
                continue;
            }
            String found = null;
            for (String candidate : standardPaths[i]) {
                if (probe.isRegularFile(candidate)) {
                    found = candidate;
                    break;
                }
            }
            if (found == null) {
                found = probe.findExecutableOnPath(name);
            }
            if (!isBlank(found)) {
                byId.put(name, createPosixProfile(name, found));
            }
        }

        if (byId.isEmpty()) {
            byId.put("sh", createPosixProfile("sh", "sh"));
        }

        return Collections.unmodifiableList(new ArrayList<ShellProfile>(byId.values()));
    }

    private String detectGitBashExecutable() {
        List<String> candidates = new ArrayList<String>();

        String explicit = probe.env(GIT_BASH_PATH_ENV);
        if (!isBlank(explicit)) {
            candidates.add(explicit.trim());
        }

        String programFiles = probe.env("ProgramFiles");
        if (!isBlank(programFiles)) {
            candidates.add(joinWindowsPath(programFiles, "Git\\bin\\bash.exe"));
            candidates.add(joinWindowsPath(programFiles, "Git\\usr\\bin\\bash.exe"));
        }
        String programFilesX86 = probe.env("ProgramFiles(x86)");
        if (!isBlank(programFilesX86)) {
            candidates.add(joinWindowsPath(programFilesX86, "Git\\bin\\bash.exe"));
            candidates.add(joinWindowsPath(programFilesX86, "Git\\usr\\bin\\bash.exe"));
        }
        String localAppData = probe.env("LOCALAPPDATA");
        if (!isBlank(localAppData)) {
            candidates.add(joinWindowsPath(localAppData, "Programs\\Git\\bin\\bash.exe"));
            candidates.add(joinWindowsPath(localAppData, "Programs\\Git\\usr\\bin\\bash.exe"));
        }

        // Standard default Windows path even if env var is omitted
        candidates.add("C:\\Program Files\\Git\\bin\\bash.exe");
        candidates.add("C:\\Program Files (x86)\\Git\\bin\\bash.exe");

        // Derive from git.exe on PATH (e.g. D:\Tools\Git\cmd\git.exe -> D:\Tools\Git\bin\bash.exe)
        String gitOnPath = probe.findExecutableOnPath("git.exe");
        if (!isBlank(gitOnPath)) {
            String gitHome = deriveGitHome(gitOnPath);
            if (!isBlank(gitHome)) {
                candidates.add(joinWindowsPath(gitHome, "bin\\bash.exe"));
                candidates.add(joinWindowsPath(gitHome, "usr\\bin\\bash.exe"));
            }
        }

        // Check bash.exe on PATH if it belongs to Git (avoid System32\bash.exe legacy WSL shim)
        String bashOnPath = probe.findExecutableOnPath("bash.exe");
        if (!isBlank(bashOnPath) && isGitBashCandidatePath(bashOnPath)) {
            candidates.add(bashOnPath);
        }

        for (String candidate : candidates) {
            if (isValidGitBashExecutable(candidate) && probe.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private String detectPwshExecutable() {
        String onPath = probe.findExecutableOnPath("pwsh.exe");
        if (!isBlank(onPath)) {
            return onPath;
        }
        String onPathNoExt = probe.findExecutableOnPath("pwsh");
        if (!isBlank(onPathNoExt)) {
            return onPathNoExt;
        }
        String programFiles = probe.env("ProgramFiles");
        List<String> candidates = new ArrayList<String>();
        if (!isBlank(programFiles)) {
            candidates.add(joinWindowsPath(programFiles, "PowerShell\\7\\pwsh.exe"));
            candidates.add(joinWindowsPath(programFiles, "PowerShell\\7-preview\\pwsh.exe"));
        }
        candidates.add("C:\\Program Files\\PowerShell\\7\\pwsh.exe");
        for (String candidate : candidates) {
            if (probe.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private String detectWindowsPowerShellExecutable() {
        String onPath = probe.findExecutableOnPath("powershell.exe");
        if (!isBlank(onPath)) {
            return onPath;
        }
        String systemRoot = firstNonBlank(probe.env("SystemRoot"), probe.env("WINDIR"), "C:\\Windows");
        String standard = joinWindowsPath(systemRoot, "System32\\WindowsPowerShell\\v1.0\\powershell.exe");
        if (probe.isRegularFile(standard)) {
            return standard;
        }
        return null;
    }

    private String detectCmdExecutable() {
        String comSpec = probe.env("ComSpec");
        if (!isBlank(comSpec)
                && baseName(comSpec).equalsIgnoreCase("cmd.exe")
                && probe.isRegularFile(comSpec.trim())) {
            return comSpec.trim();
        }
        String systemRoot = firstNonBlank(probe.env("SystemRoot"), probe.env("WINDIR"), "C:\\Windows");
        String standard = joinWindowsPath(systemRoot, "System32\\cmd.exe");
        if (probe.isRegularFile(standard)) {
            return standard;
        }
        String onPath = probe.findExecutableOnPath("cmd.exe");
        if (!isBlank(onPath)) {
            return onPath;
        }
        return "cmd.exe";
    }

    private String detectWslExecutable() {
        String onPath = probe.findExecutableOnPath("wsl.exe");
        if (!isBlank(onPath)) {
            return onPath;
        }
        String systemRoot = firstNonBlank(probe.env("SystemRoot"), probe.env("WINDIR"), "C:\\Windows");
        String standard = joinWindowsPath(systemRoot, "System32\\wsl.exe");
        if (probe.isRegularFile(standard)) {
            return standard;
        }
        return null;
    }

    private static ShellProfile createGitBashProfile(String executablePath) {
        ShellProfile profile = ShellProfile.builder()
                .id(PROFILE_GIT_BASH)
                .label("Git Bash")
                .executablePath(executablePath)
                .kind(ShellProfile.Kind.GIT_BASH)
                .build();
        profile.setUsageGuidance(ShellCommandSupport.buildShellUsageGuidance(profile));
        return profile;
    }

    private static ShellProfile createPwshProfile(String executablePath) {
        ShellProfile profile = ShellProfile.builder()
                .id(PROFILE_PWSH)
                .label("PowerShell 7 (pwsh)")
                .executablePath(executablePath)
                .kind(ShellProfile.Kind.PWSH)
                .build();
        profile.setUsageGuidance(ShellCommandSupport.buildShellUsageGuidance(profile));
        return profile;
    }

    private static ShellProfile createWindowsPowerShellProfile(String executablePath) {
        ShellProfile profile = ShellProfile.builder()
                .id(PROFILE_POWERSHELL)
                .label("Windows PowerShell")
                .executablePath(executablePath)
                .kind(ShellProfile.Kind.POWERSHELL)
                .build();
        profile.setUsageGuidance(ShellCommandSupport.buildShellUsageGuidance(profile));
        return profile;
    }

    private static ShellProfile createCmdProfile(String executablePath) {
        ShellProfile profile = ShellProfile.builder()
                .id(PROFILE_CMD)
                .label("Command Prompt (cmd.exe)")
                .executablePath(executablePath)
                .kind(ShellProfile.Kind.CMD)
                .build();
        profile.setUsageGuidance(ShellCommandSupport.buildShellUsageGuidance(profile));
        return profile;
    }

    private static ShellProfile createWslProfile(String wslExecutable, String distroName) {
        ShellProfile profile = ShellProfile.builder()
                .id(PROFILE_WSL_PREFIX + distroName)
                .label("WSL (" + distroName + ")")
                .executablePath(wslExecutable)
                .kind(ShellProfile.Kind.WSL)
                .distroName(distroName)
                .build();
        profile.setUsageGuidance(ShellCommandSupport.buildShellUsageGuidance(profile));
        return profile;
    }

    private static ShellProfile createPosixProfile(String id, String executablePath) {
        ShellProfile profile = ShellProfile.builder()
                .id(id)
                .label("POSIX Shell (" + executablePath + ")")
                .executablePath(executablePath)
                .kind(ShellProfile.Kind.POSIX)
                .build();
        profile.setUsageGuidance(ShellCommandSupport.buildShellUsageGuidance(profile));
        return profile;
    }

    private static Optional<ShellProfile> findByKind(List<ShellProfile> profiles, ShellProfile.Kind kind) {
        for (ShellProfile profile : profiles) {
            if (profile.getKind() == kind) {
                return Optional.of(profile);
            }
        }
        return Optional.empty();
    }

    static boolean isValidGitBashExecutable(String path) {
        if (isBlank(path)) {
            return false;
        }
        String name = baseName(path).toLowerCase(Locale.ROOT);
        // Never use git-bash.exe (it spawns a mintty GUI window rather than headless stdio).
        if ("git-bash.exe".equals(name)) {
            return false;
        }
        return "bash.exe".equals(name) || "bash".equals(name);
    }

    private static boolean isGitBashCandidatePath(String path) {
        if (!isValidGitBashExecutable(path)) {
            return false;
        }
        String lower = path.replace('/', '\\').toLowerCase(Locale.ROOT);
        if (lower.contains("\\system32\\bash.exe")) {
            return false;
        }
        return lower.contains("\\git\\") || lower.contains("\\mingw");
    }

    private static String deriveGitHome(String gitExecutable) {
        String normalized = gitExecutable.replace('/', '\\').trim();
        String lower = normalized.toLowerCase(Locale.ROOT);
        if (lower.endsWith("\\cmd\\git.exe")) {
            return normalized.substring(0, normalized.length() - "\\cmd\\git.exe".length());
        }
        if (lower.endsWith("\\bin\\git.exe")) {
            return normalized.substring(0, normalized.length() - "\\bin\\git.exe".length());
        }
        if (lower.endsWith("\\mingw64\\bin\\git.exe")) {
            return normalized.substring(0, normalized.length() - "\\mingw64\\bin\\git.exe".length());
        }
        return null;
    }

    private static boolean isSupportedPosixShellName(String name) {
        return "zsh".equals(name) || "bash".equals(name) || "sh".equals(name);
    }

    private static String baseName(String path) {
        if (isBlank(path)) {
            return "";
        }
        String normalized = path.replace('\\', '/').trim();
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        int slash = normalized.lastIndexOf('/');
        return slash >= 0 ? normalized.substring(slash + 1) : normalized;
    }

    private static String joinWindowsPath(String base, String relative) {
        String cleanBase = base.trim();
        while (cleanBase.endsWith("\\") || cleanBase.endsWith("/")) {
            cleanBase = cleanBase.substring(0, cleanBase.length() - 1);
        }
        return cleanBase + "\\" + relative;
    }

    static List<String> parseWslDistroOutput(byte[] rawBytes) {
        if (rawBytes == null || rawBytes.length == 0) {
            return Collections.emptyList();
        }
        boolean looksUtf16Le = hasUtf16LeSignature(rawBytes);
        String decoded = new String(rawBytes, looksUtf16Le ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_8);
        List<String> distros = new ArrayList<String>();
        for (String line : decoded.split("\\r?\\n")) {
            String cleaned = cleanDistroName(line);
            if (!isBlank(cleaned)) {
                distros.add(cleaned);
            }
        }
        return distros;
    }

    private static boolean hasUtf16LeSignature(byte[] bytes) {
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            return true;
        }
        int nulCount = 0;
        int limit = Math.min(bytes.length, 64);
        for (int i = 0; i < limit; i++) {
            if (bytes[i] == 0) {
                nulCount++;
            }
        }
        return nulCount > 0;
    }

    private static String cleanDistroName(String value) {
        if (value == null) {
            return null;
        }
        String cleaned = value.replace("\uFEFF", "").replace("\u0000", "").trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    private static boolean isWindows(String osName) {
        return osName != null && osName.toLowerCase(Locale.ROOT).contains("win");
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (!isBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class SystemEnvironmentProbe implements EnvironmentProbe {

        @Override
        public String osName() {
            return System.getProperty("os.name", "");
        }

        @Override
        public String env(String name) {
            return name == null ? null : System.getenv(name);
        }

        @Override
        public String property(String name) {
            return name == null ? null : System.getProperty(name);
        }

        @Override
        public boolean isRegularFile(String path) {
            if (isBlank(path)) {
                return false;
            }
            try {
                Path candidate = Paths.get(path);
                return Files.isRegularFile(candidate);
            } catch (Exception ignored) {
                return false;
            }
        }

        @Override
        public String findExecutableOnPath(String executableName) {
            if (isBlank(executableName)) {
                return null;
            }
            String pathEnv = System.getenv("PATH");
            if (isBlank(pathEnv)) {
                pathEnv = System.getenv("Path");
            }
            if (isBlank(pathEnv)) {
                return null;
            }
            String[] dirs = pathEnv.split(java.util.regex.Pattern.quote(File.pathSeparator));
            for (String dir : dirs) {
                if (isBlank(dir)) {
                    continue;
                }
                String cleanedDir = dir.trim();
                if (cleanedDir.startsWith("\"") && cleanedDir.endsWith("\"") && cleanedDir.length() >= 2) {
                    cleanedDir = cleanedDir.substring(1, cleanedDir.length() - 1);
                }
                try {
                    Path candidate = Paths.get(cleanedDir, executableName);
                    if (Files.isRegularFile(candidate)) {
                        return candidate.toAbsolutePath().normalize().toString();
                    }
                } catch (Exception ignored) {
                }
            }
            return null;
        }

        @Override
        public List<String> detectWslDistros(String wslExecutable) {
            if (isBlank(wslExecutable)) {
                return Collections.emptyList();
            }
            Process process = null;
            try {
                ProcessBuilder builder = new ProcessBuilder(wslExecutable, "-l", "-q");
                builder.redirectErrorStream(false);
                process = builder.start();
                byte[] output = readStreamQuietly(process.getInputStream());
                boolean finished = process.waitFor(3L, TimeUnit.SECONDS);
                if (!finished) {
                    process.destroyForcibly();
                    return Collections.emptyList();
                }
                if (process.exitValue() != 0) {
                    return Collections.emptyList();
                }
                return parseWslDistroOutput(output);
            } catch (Throwable ignored) {
                if (process != null) {
                    process.destroyForcibly();
                }
                return Collections.emptyList();
            }
        }

        private static byte[] readStreamQuietly(InputStream inputStream) {
            if (inputStream == null) {
                return new byte[0];
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            try {
                int read;
                while ((read = inputStream.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
            } catch (IOException ignored) {
            } finally {
                try {
                    inputStream.close();
                } catch (IOException ignored) {
                }
            }
            return out.toByteArray();
        }
    }
}

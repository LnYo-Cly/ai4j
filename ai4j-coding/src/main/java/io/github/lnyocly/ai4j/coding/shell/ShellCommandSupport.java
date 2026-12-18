package io.github.lnyocly.ai4j.coding.shell;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

public final class ShellCommandSupport {

    public static final String POWERSHELL_UTF8_PREAMBLE =
            "[Console]::OutputEncoding=[System.Text.Encoding]::UTF8; $OutputEncoding=[System.Text.Encoding]::UTF8; ";

    private static final String SHELL_ENCODING_PROPERTY = "ai4j.shell.encoding";
    private static final String SHELL_ENCODING_ENV = "AI4J_SHELL_ENCODING";
    private static final ShellProfileProvider DEFAULT_PROFILE_PROVIDER = new DefaultShellProfileProvider();

    private ShellCommandSupport() {
    }

    public static ShellProfileProvider defaultProfileProvider() {
        return DEFAULT_PROFILE_PROVIDER;
    }

    public static ShellProfile resolveActiveProfile() {
        return DEFAULT_PROFILE_PROVIDER.resolveProfile(null);
    }

    public static ShellProfile resolveProfile(String preferredProfileId) {
        return DEFAULT_PROFILE_PROVIDER.resolveProfile(preferredProfileId);
    }

    public static List<String> buildShellCommand(String command) {
        return buildShellCommand(command, resolveActiveProfile());
    }

    public static List<String> buildShellCommand(String command, ShellProfile profile) {
        String safeCommand = command == null ? "" : command;
        ShellProfile active = profile == null ? resolveActiveProfile() : profile;
        ShellProfile.Kind kind = active == null || active.getKind() == null
                ? (isWindows(System.getProperty("os.name", "")) ? ShellProfile.Kind.CMD : ShellProfile.Kind.POSIX)
                : active.getKind();
        String executable = active == null ? null : active.getExecutablePath();

        switch (kind) {
            case GIT_BASH:
                return Arrays.asList(nonBlankOr(executable, "bash.exe"), "-lc", safeCommand);
            case PWSH:
                return Arrays.asList(
                        nonBlankOr(executable, "pwsh"),
                        "-NoLogo", "-NoProfile", "-NonInteractive", "-Command",
                        POWERSHELL_UTF8_PREAMBLE + safeCommand
                );
            case POWERSHELL:
                return Arrays.asList(
                        nonBlankOr(executable, "powershell.exe"),
                        "-NoLogo", "-NoProfile", "-NonInteractive", "-Command",
                        POWERSHELL_UTF8_PREAMBLE + safeCommand
                );
            case CMD:
                return Arrays.asList(nonBlankOr(executable, "cmd.exe"), "/d", "/s", "/c", safeCommand);
            case WSL:
                String wslExec = nonBlankOr(executable, "wsl.exe");
                if (active != null && !isBlank(active.getDistroName())) {
                    return Arrays.asList(wslExec, "-d", active.getDistroName().trim(), "--", "sh", "-lc", safeCommand);
                }
                return Arrays.asList(wslExec, "--", "sh", "-lc", safeCommand);
            case POSIX:
            default:
                return Arrays.asList(nonBlankOr(executable, "sh"), "-lc", safeCommand);
        }
    }

    static List<String> buildShellCommand(String command, String osName) {
        if (isWindows(osName)) {
            return Arrays.asList("cmd.exe", "/c", command);
        }
        return Arrays.asList("sh", "-lc", command);
    }

    public static Map<String, String> buildHardenedEnvironment(ShellProfile profile) {
        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put("CI", "true");
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("PAGER", "cat");
        env.put("GIT_PAGER", "cat");
        env.put("TERM", "dumb");
        if (profile != null && profile.getKind() == ShellProfile.Kind.GIT_BASH) {
            env.put("MSYS_NO_PATHCONV", "1");
            env.put("LANG", "C.UTF-8");
        }
        return Collections.unmodifiableMap(env);
    }

    public static void applyHardenedEnvironment(ProcessBuilder processBuilder, ShellProfile profile) {
        if (processBuilder == null) {
            return;
        }
        Map<String, String> target = processBuilder.environment();
        if (target == null) {
            return;
        }
        target.putAll(buildHardenedEnvironment(profile));
        io.github.lnyocly.ai4j.coding.process.CodingProcessEnvironment.apply(processBuilder);
    }

    public static String buildShellUsageGuidance() {
        return buildShellUsageGuidance(resolveActiveProfile());
    }

    public static String buildShellUsageGuidance(ShellProfile profile) {
        if (profile == null || profile.getKind() == null) {
            return buildShellUsageGuidance(System.getProperty("os.name", ""));
        }
        String exec = nonBlankOr(profile.getExecutablePath(), profile.getId());
        switch (profile.getKind()) {
            case GIT_BASH:
                return "The bash tool runs through Git Bash (" + exec + " -lc) on this Windows machine with MSYS_NO_PATHCONV=1 and UTF-8 locale. Use POSIX shell syntax and Unix utilities; avoid cmd.exe or PowerShell-only commands such as type nul > file or Get-Content. Use action=exec only for commands that finish on their own. For interactive or long-running commands, use action=start and then action=logs/status/write/stop.";
            case PWSH:
                return "The bash tool runs through PowerShell 7 (" + exec + " -NoLogo -NoProfile -NonInteractive -Command) with UTF-8 output encoding. Use PowerShell command syntax; avoid POSIX-only shell features such as cat <<EOF heredocs or cmd.exe-only syntax. Use action=exec only for commands that finish on their own. For interactive or long-running commands, use action=start and then action=logs/status/write/stop.";
            case POWERSHELL:
                return "The bash tool runs through Windows PowerShell (" + exec + " -NoLogo -NoProfile -NonInteractive -Command) with UTF-8 output encoding. Use PowerShell command syntax; avoid POSIX-only shell features such as cat <<EOF heredocs or cmd.exe-only syntax. Use action=exec only for commands that finish on their own. For interactive or long-running commands, use action=start and then action=logs/status/write/stop.";
            case CMD:
                return "The bash tool runs through cmd.exe /d /s /c on this machine. Use Windows command syntax and redirection; avoid Unix-only shell features such as cat <<EOF or other POSIX heredocs. Use action=exec only for commands that finish on their own. For interactive or long-running commands, use action=start and then action=logs/status/write/stop.";
            case WSL:
                String distro = isBlank(profile.getDistroName()) ? "default" : profile.getDistroName().trim();
                return "The bash tool runs inside WSL distro '" + distro + "' (" + exec + " -d " + distro + " -- sh -lc). Use Linux POSIX shell syntax; avoid Windows cmd.exe or PowerShell-only commands. Use action=exec only for commands that finish on their own. For interactive or long-running commands, use action=start and then action=logs/status/write/stop.";
            case POSIX:
            default:
                return "The bash tool runs through " + nonBlankOr(exec, "sh") + " -lc on this machine. Use POSIX shell syntax; avoid cmd.exe or PowerShell-only commands such as type nul > file or Get-Content. Use action=exec only for commands that finish on their own. For interactive or long-running commands, use action=start and then action=logs/status/write/stop.";
        }
    }

    static String buildShellUsageGuidance(String osName) {
        if (isWindows(osName)) {
            return "The bash tool runs through cmd.exe /c on this machine. Use Windows command syntax and redirection; avoid Unix-only shell features such as cat <<EOF or other POSIX heredocs. Use action=exec only for commands that finish on their own. For interactive or long-running commands, use action=start and then action=logs/status/write/stop.";
        }
        return "The bash tool runs through sh -lc on this machine. Use POSIX shell syntax; avoid cmd.exe or PowerShell-only commands such as type nul > file or Get-Content. Use action=exec only for commands that finish on their own. For interactive or long-running commands, use action=start and then action=logs/status/write/stop.";
    }

    public static Charset resolveShellCharset() {
        return resolveShellCharset(
                System.getProperty("os.name", ""),
                new String[]{
                        System.getProperty(SHELL_ENCODING_PROPERTY),
                        System.getenv(SHELL_ENCODING_ENV)
                },
                new String[]{
                        System.getProperty("native.encoding"),
                        System.getProperty("sun.jnu.encoding"),
                        System.getProperty("file.encoding"),
                        Charset.defaultCharset().name()
                }
        );
    }

    public static Charset resolveShellCharset(ShellProfile profile) {
        Charset explicit = firstSupportedCharset(new String[]{
                System.getProperty(SHELL_ENCODING_PROPERTY),
                System.getenv(SHELL_ENCODING_ENV)
        });
        if (explicit != null) {
            return explicit;
        }
        if (profile != null && profile.getKind() != null && profile.getKind() != ShellProfile.Kind.CMD) {
            return StandardCharsets.UTF_8;
        }
        return resolveShellCharset();
    }

    static Charset resolveShellCharset(String osName, String[] explicitCandidates, String[] systemCandidates) {
        Charset explicit = firstSupportedCharset(explicitCandidates);
        if (explicit != null) {
            return explicit;
        }
        if (!isWindows(osName)) {
            return StandardCharsets.UTF_8;
        }
        Charset platform = firstSupportedCharset(systemCandidates);
        return platform == null ? Charset.defaultCharset() : platform;
    }

    /**
     * Java 8-safe PID extraction. Uses {@code Process.pid()} reflectively on JDK 9+,
     * falling back to platform-private fields on JDK 8. Returns {@code null} when unavailable.
     */
    public static Long resolveProcessId(Process process) {
        if (process == null) {
            return null;
        }
        try {
            Method pidMethod = Process.class.getMethod("pid");
            Object result = pidMethod.invoke(process);
            if (result instanceof Number) {
                return Long.valueOf(((Number) result).longValue());
            }
        } catch (Throwable ignored) {
        }

        // Java 8 UNIXProcess fallback
        try {
            Field pidField = process.getClass().getDeclaredField("pid");
            pidField.setAccessible(true);
            Object value = pidField.get(process);
            if (value instanceof Number) {
                return Long.valueOf(((Number) value).longValue());
            }
        } catch (Throwable ignored) {
        }

        // Java 8 Win32Process fallback via handle (resolved through JNA Kernel32 if present on classpath)
        try {
            Field handleField = process.getClass().getDeclaredField("handle");
            handleField.setAccessible(true);
            Object handleValue = handleField.get(process);
            if (handleValue instanceof Number) {
                long rawHandle = ((Number) handleValue).longValue();
                if (rawHandle > 0L) {
                    Class<?> pointerClass = Class.forName("com.sun.jna.Pointer");
                    Object pointer = pointerClass.getMethod("createConstant", long.class).invoke(null, Long.valueOf(rawHandle));
                    Class<?> handleClass = Class.forName("com.sun.jna.platform.win32.WinNT$HANDLE");
                    Object winHandle = handleClass.getConstructor(pointerClass).newInstance(pointer);
                    Class<?> kernel32Class = Class.forName("com.sun.jna.platform.win32.Kernel32");
                    Object kernel32 = kernel32Class.getField("INSTANCE").get(null);
                    Object pidObj = kernel32Class.getMethod("GetProcessId", handleClass).invoke(kernel32, winHandle);
                    if (pidObj instanceof Number && ((Number) pidObj).longValue() > 0L) {
                        return Long.valueOf(((Number) pidObj).longValue());
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        return null;
    }

    /**
     * Terminates the process and its entire descendant process tree safely across Java 8+ runtimes.
     * On Windows, invokes {@code taskkill /F /T /PID <pid>} when a PID is available, followed by
     * reflective {@code Process.descendants()} cleanup and {@link Process#destroyForcibly()}.
     */
    public static void terminateProcessTree(Process process) {
        if (process == null) {
            return;
        }
        if (isWindows(System.getProperty("os.name", ""))) {
            Long pid = resolveProcessId(process);
            if (pid != null && pid.longValue() > 0L) {
                runWindowsTaskkill(pid.longValue());
            }
        }
        killDescendantsReflectively(process, true);
        try {
            process.destroyForcibly();
        } catch (Throwable ignored) {
        }
    }

    static void runWindowsTaskkill(long pid) {
        Process killer = null;
        try {
            ProcessBuilder builder = new ProcessBuilder("taskkill", "/F", "/T", "/PID", String.valueOf(pid));
            builder.redirectErrorStream(true);
            killer = builder.start();
            killer.waitFor(3L, TimeUnit.SECONDS);
        } catch (Throwable ignored) {
            if (killer != null) {
                killer.destroyForcibly();
            }
        }
    }

    static void killDescendantsReflectively(Process process, boolean forcibly) {
        if (process == null) {
            return;
        }
        try {
            Class<?> processHandle = Class.forName("java.lang.ProcessHandle");
            String killMethod = forcibly ? "destroyForcibly" : "destroy";
            Object stream = Process.class.getMethod("descendants").invoke(process);
            Consumer<Object> killer = new Consumer<Object>() {
                @Override
                public void accept(Object handle) {
                    try {
                        processHandle.getMethod(killMethod).invoke(handle);
                    } catch (Throwable ignored) {
                    }
                }
            };
            ((Stream<?>) stream).forEach(killer);
        } catch (Throwable ignored) {
        }
    }

    private static boolean isWindows(String osName) {
        return osName != null && osName.toLowerCase(Locale.ROOT).contains("win");
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String nonBlankOr(String value, String fallback) {
        return isBlank(value) ? fallback : value.trim();
    }

    private static Charset firstSupportedCharset(String[] candidates) {
        if (candidates == null) {
            return null;
        }
        for (String candidate : candidates) {
            if (candidate == null || candidate.trim().isEmpty()) {
                continue;
            }
            try {
                return Charset.forName(candidate.trim());
            } catch (Exception ignored) {
            }
        }
        return null;
    }
}

package io.github.lnyocly.ai4j.coding.shell;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ShellProfileProviderTest {

    @Test
    public void shouldPreferGitBashOverPwshPowershellCmdAndEnumerateWslOnWindows() {
        StubProbe probe = StubProbe.windows()
                .withEnv("ProgramFiles", "C:\\Program Files")
                .withEnv("SystemRoot", "C:\\Windows")
                .withFile("C:\\Program Files\\Git\\bin\\bash.exe")
                .withFile("C:\\Program Files\\PowerShell\\7\\pwsh.exe")
                .withFile("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe")
                .withFile("C:\\Windows\\System32\\cmd.exe")
                .withFile("C:\\Windows\\System32\\wsl.exe")
                .withWslDistros("Ubuntu", "Debian");

        DefaultShellProfileProvider provider = new DefaultShellProfileProvider(probe);
        List<ShellProfile> profiles = provider.listProfiles();

        assertEquals(6, profiles.size());
        assertEquals("git-bash", profiles.get(0).getId());
        assertEquals(ShellProfile.Kind.GIT_BASH, profiles.get(0).getKind());
        assertEquals("C:\\Program Files\\Git\\bin\\bash.exe", profiles.get(0).getExecutablePath());

        assertEquals("pwsh", profiles.get(1).getId());
        assertEquals("powershell", profiles.get(2).getId());
        assertEquals("cmd", profiles.get(3).getId());
        assertEquals("wsl:Ubuntu", profiles.get(4).getId());
        assertEquals("Ubuntu", profiles.get(4).getDistroName());
        assertEquals("wsl:Debian", profiles.get(5).getId());

        // Auto selects Git Bash
        assertEquals("git-bash", provider.resolveProfile("auto").getId());
        assertEquals("git-bash", provider.defaultProfile().getId());

        // Explicit profile selection works for every shell
        assertEquals(ShellProfile.Kind.PWSH, provider.resolveProfile("pwsh").getKind());
        assertEquals(ShellProfile.Kind.POWERSHELL, provider.resolveProfile("powershell").getKind());
        assertEquals(ShellProfile.Kind.CMD, provider.resolveProfile("cmd").getKind());
        ShellProfile wsl = provider.resolveProfile("wsl:ubuntu");
        assertEquals(ShellProfile.Kind.WSL, wsl.getKind());
        assertEquals("Ubuntu", wsl.getDistroName());
    }

    @Test
    public void shouldNeverSelectGitBashGuiExecutableAndFollowFallbackChainOnWindows() {
        // Only git-bash.exe (GUI wrapper) present -> MUST be rejected, falling back to pwsh
        StubProbe pwshProbe = StubProbe.windows()
                .withEnv("AI4J_GIT_BASH_PATH", "C:\\Program Files\\Git\\git-bash.exe")
                .withFile("C:\\Program Files\\Git\\git-bash.exe")
                .withPathExecutable("pwsh.exe", "C:\\Program Files\\PowerShell\\7\\pwsh.exe")
                .withFile("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe")
                .withFile("C:\\Windows\\System32\\cmd.exe");

        DefaultShellProfileProvider pwshProvider = new DefaultShellProfileProvider(pwshProbe);
        assertFalse(pwshProvider.findProfile("git-bash").isPresent());
        assertEquals(ShellProfile.Kind.PWSH, pwshProvider.resolveProfile("auto").getKind());

        // No Git Bash or pwsh -> falls back to Windows PowerShell
        StubProbe psProbe = StubProbe.windows()
                .withFile("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe")
                .withFile("C:\\Windows\\System32\\cmd.exe");
        assertEquals(ShellProfile.Kind.POWERSHELL,
                new DefaultShellProfileProvider(psProbe).resolveProfile("auto").getKind());

        // No Git Bash, pwsh, or Windows PowerShell -> falls back to cmd.exe
        StubProbe cmdProbe = StubProbe.windows()
                .withFile("C:\\Windows\\System32\\cmd.exe");
        assertEquals(ShellProfile.Kind.CMD,
                new DefaultShellProfileProvider(cmdProbe).resolveProfile("auto").getKind());
    }

    @Test
    public void shouldDetectPosixShellFromEnvOnMacAndLinux() {
        StubProbe macProbe = StubProbe.posix("Mac OS X")
                .withEnv("SHELL", "/bin/zsh")
                .withFile("/bin/zsh")
                .withFile("/bin/bash")
                .withFile("/bin/sh");

        DefaultShellProfileProvider provider = new DefaultShellProfileProvider(macProbe);
        ShellProfile active = provider.resolveProfile("auto");
        assertEquals(ShellProfile.Kind.POSIX, active.getKind());
        assertEquals("/bin/zsh", active.getExecutablePath());
        assertEquals("zsh", active.getId());

        assertEquals("/bin/bash", provider.resolveProfile("bash").getExecutablePath());
        assertEquals("/bin/sh", provider.resolveProfile("sh").getExecutablePath());
    }

    @Test
    public void shouldParseUtf16LeAndUtf8WslDistroOutput() {
        byte[] utf16 = ("\uFEFFUbuntu-22.04\r\nDebian\r\n\r\n").getBytes(StandardCharsets.UTF_16LE);
        assertEquals(Arrays.asList("Ubuntu-22.04", "Debian"),
                DefaultShellProfileProvider.parseWslDistroOutput(utf16));

        byte[] utf8 = ("Ubuntu\nAlpine\n").getBytes(StandardCharsets.UTF_8);
        assertEquals(Arrays.asList("Ubuntu", "Alpine"),
                DefaultShellProfileProvider.parseWslDistroOutput(utf8));
    }

    @Test
    public void shouldBuildCommandsHardenedEnvCharsetAndGuidancePerProfile() {
        ShellProfile gitBash = ShellProfile.builder()
                .id("git-bash")
                .executablePath("C:\\Program Files\\Git\\bin\\bash.exe")
                .kind(ShellProfile.Kind.GIT_BASH)
                .build();
        assertEquals(Arrays.asList("C:\\Program Files\\Git\\bin\\bash.exe", "-lc", "echo hi"),
                ShellCommandSupport.buildShellCommand("echo hi", gitBash));
        Map<String, String> gitBashEnv = ShellCommandSupport.buildHardenedEnvironment(gitBash);
        assertEquals("true", gitBashEnv.get("CI"));
        assertEquals("0", gitBashEnv.get("GIT_TERMINAL_PROMPT"));
        assertEquals("cat", gitBashEnv.get("PAGER"));
        assertEquals("cat", gitBashEnv.get("GIT_PAGER"));
        assertEquals("dumb", gitBashEnv.get("TERM"));
        assertEquals("1", gitBashEnv.get("MSYS_NO_PATHCONV"));
        assertEquals("C.UTF-8", gitBashEnv.get("LANG"));
        assertEquals(StandardCharsets.UTF_8, ShellCommandSupport.resolveShellCharset(gitBash));
        assertTrue(ShellCommandSupport.buildShellUsageGuidance(gitBash).contains("Git Bash"));
        assertTrue(ShellCommandSupport.buildShellUsageGuidance(gitBash).contains("MSYS_NO_PATHCONV=1"));

        ShellProfile pwsh = ShellProfile.builder()
                .id("pwsh")
                .executablePath("pwsh")
                .kind(ShellProfile.Kind.PWSH)
                .build();
        List<String> pwshCmd = ShellCommandSupport.buildShellCommand("Write-Output ok", pwsh);
        assertEquals("pwsh", pwshCmd.get(0));
        assertEquals("-NoLogo", pwshCmd.get(1));
        assertEquals("-NoProfile", pwshCmd.get(2));
        assertEquals("-NonInteractive", pwshCmd.get(3));
        assertEquals("-Command", pwshCmd.get(4));
        assertTrue(pwshCmd.get(5).startsWith(ShellCommandSupport.POWERSHELL_UTF8_PREAMBLE));
        assertTrue(pwshCmd.get(5).endsWith("Write-Output ok"));
        assertFalse(ShellCommandSupport.buildHardenedEnvironment(pwsh).containsKey("MSYS_NO_PATHCONV"));
        assertEquals(StandardCharsets.UTF_8, ShellCommandSupport.resolveShellCharset(pwsh));
        assertTrue(ShellCommandSupport.buildShellUsageGuidance(pwsh).contains("PowerShell 7"));

        ShellProfile winPs = ShellProfile.builder()
                .id("powershell")
                .executablePath("powershell.exe")
                .kind(ShellProfile.Kind.POWERSHELL)
                .build();
        List<String> winPsCmd = ShellCommandSupport.buildShellCommand("Get-Date", winPs);
        assertEquals("powershell.exe", winPsCmd.get(0));
        assertTrue(winPsCmd.get(5).startsWith(ShellCommandSupport.POWERSHELL_UTF8_PREAMBLE));
        assertTrue(ShellCommandSupport.buildShellUsageGuidance(winPs).contains("Windows PowerShell"));

        ShellProfile cmd = ShellProfile.builder()
                .id("cmd")
                .executablePath("cmd.exe")
                .kind(ShellProfile.Kind.CMD)
                .build();
        assertEquals(Arrays.asList("cmd.exe", "/d", "/s", "/c", "dir"),
                ShellCommandSupport.buildShellCommand("dir", cmd));
        assertTrue(ShellCommandSupport.buildShellUsageGuidance(cmd).contains("cmd.exe /d /s /c"));

        ShellProfile wsl = ShellProfile.builder()
                .id("wsl:Ubuntu")
                .executablePath("wsl.exe")
                .kind(ShellProfile.Kind.WSL)
                .distroName("Ubuntu")
                .build();
        assertEquals(Arrays.asList("wsl.exe", "-d", "Ubuntu", "--", "sh", "-lc", "uname -a"),
                ShellCommandSupport.buildShellCommand("uname -a", wsl));
        assertTrue(ShellCommandSupport.buildShellUsageGuidance(wsl).contains("Ubuntu"));

        ShellProfile posix = ShellProfile.builder()
                .id("zsh")
                .executablePath("/bin/zsh")
                .kind(ShellProfile.Kind.POSIX)
                .build();
        assertEquals(Arrays.asList("/bin/zsh", "-lc", "pwd"),
                ShellCommandSupport.buildShellCommand("pwd", posix));
        assertTrue(ShellCommandSupport.buildShellUsageGuidance(posix).contains("/bin/zsh -lc"));
    }

    private static final class StubProbe implements DefaultShellProfileProvider.EnvironmentProbe {
        private final String os;
        private final Map<String, String> env = new HashMap<String, String>();
        private final Map<String, String> props = new HashMap<String, String>();
        private final Set<String> files = new HashSet<String>();
        private final Map<String, String> pathExecutables = new HashMap<String, String>();
        private List<String> wslDistros = Collections.emptyList();

        private StubProbe(String os) {
            this.os = os;
        }

        private static StubProbe windows() {
            return new StubProbe("Windows 11");
        }

        private static StubProbe posix(String osName) {
            return new StubProbe(osName);
        }

        private StubProbe withEnv(String key, String value) {
            env.put(key, value);
            return this;
        }

        private StubProbe withFile(String path) {
            files.add(normalize(path));
            return this;
        }

        private StubProbe withPathExecutable(String name, String resolvedPath) {
            pathExecutables.put(name.toLowerCase(Locale.ROOT), resolvedPath);
            files.add(normalize(resolvedPath));
            return this;
        }

        private StubProbe withWslDistros(String... distros) {
            this.wslDistros = Arrays.asList(distros);
            return this;
        }

        @Override
        public String osName() {
            return os;
        }

        @Override
        public String env(String name) {
            return env.get(name);
        }

        @Override
        public String property(String name) {
            return props.get(name);
        }

        @Override
        public boolean isRegularFile(String path) {
            return path != null && files.contains(normalize(path));
        }

        @Override
        public String findExecutableOnPath(String executableName) {
            return executableName == null ? null : pathExecutables.get(executableName.toLowerCase(Locale.ROOT));
        }

        @Override
        public List<String> detectWslDistros(String wslExecutable) {
            return wslDistros;
        }

        private static String normalize(String path) {
            return path.replace('/', '\\').toLowerCase(Locale.ROOT);
        }
    }
}

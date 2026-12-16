package io.github.lnyocly.ai4j.plugin.easytier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Pure Java 8 {@link EasyTierProcessRunner} implementation backed by {@link ProcessBuilder}.
 *
 * <p>Resolves binaries from an explicit configured path or the host {@code PATH}, drains subprocess
 * pipes on daemon threads to avoid deadlocks, and scrubs secret values before logging.</p>
 */
public final class DefaultEasyTierProcessRunner implements EasyTierProcessRunner {

    private static final Logger LOG = LoggerFactory.getLogger(DefaultEasyTierProcessRunner.class);
    private static final int MAX_CLI_OUTPUT_BYTES = 1024 * 1024;
    private static final boolean WINDOWS = isWindowsOs();

    private final String pathEnvOverride;

    public DefaultEasyTierProcessRunner() {
        this(null);
    }

    DefaultEasyTierProcessRunner(String pathEnvOverride) {
        this.pathEnvOverride = pathEnvOverride;
    }

    @Override
    public BinaryProbeResult probeBinary(String configuredPath, String defaultExecutableName, long timeoutMs) {
        String resolved = resolveExecutablePath(configuredPath, defaultExecutableName);
        if (resolved == null) {
            return BinaryProbeResult.notFound("Executable not found: " + (configuredPath != null ? configuredPath : defaultExecutableName));
        }
        CommandOutput out = executeShortCommand(resolved, Collections.singletonList("--version"), Math.max(500L, timeoutMs));
        if (out.isSuccess()) {
            String ver = extractFirstLine(out.getStdout());
            if (ver == null) {
                ver = extractFirstLine(out.getStderr());
            }
            return BinaryProbeResult.found(resolved, ver);
        }
        if (out.isTimedOut()) {
            return BinaryProbeResult.notFound("Timed out probing binary: " + resolved);
        }
        String err = extractFirstLine(out.getStderr());
        if (err == null) {
            err = extractFirstLine(out.getStdout());
        }
        return BinaryProbeResult.found(resolved, err);
    }

    @Override
    public ManagedProcess startCore(String coreBinaryPath,
                                    List<String> commandArgs,
                                    Map<String, String> extraEnv) throws IOException {
        List<String> command = new ArrayList<String>();
        command.add(coreBinaryPath);
        if (commandArgs != null) {
            command.addAll(commandArgs);
        }
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);
        final List<String> secretsToScrub = new ArrayList<String>();
        if (extraEnv != null && !extraEnv.isEmpty()) {
            Map<String, String> env = pb.environment();
            for (Map.Entry<String, String> entry : extraEnv.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    env.put(entry.getKey(), entry.getValue());
                    if (entry.getKey().toUpperCase(Locale.ROOT).contains("SECRET")
                            && !entry.getValue().isEmpty()) {
                        secretsToScrub.add(entry.getValue());
                    }
                }
            }
        }
        final Process process = pb.start();
        startLogDrainThread(process.getInputStream(), secretsToScrub);
        return new JvmManagedProcess(process);
    }

    @Override
    public CommandOutput runCli(String cliBinaryPath, List<String> args, long timeoutMs) {
        if (cliBinaryPath == null || cliBinaryPath.trim().isEmpty()) {
            return new CommandOutput(-1, "", "easytier-cli binary path is not configured", false);
        }
        return executeShortCommand(cliBinaryPath, args == null ? Collections.<String>emptyList() : args, timeoutMs);
    }

    String resolveExecutablePath(String configuredPath, String defaultExecutableName) {
        if (configuredPath != null && !configuredPath.trim().isEmpty()) {
            Path direct = toExecutablePath(configuredPath.trim());
            if (direct != null) {
                return direct.toString();
            }
            return null;
        }
        if (defaultExecutableName == null || defaultExecutableName.trim().isEmpty()) {
            return null;
        }
        List<String> candidates = candidateNames(defaultExecutableName.trim());
        if (pathEnvOverride == null) {
            Path managedDir = EasyTierInstaller.defaultInstallDir();
            for (String candidate : candidates) {
                try {
                    Path p = managedDir.resolve(candidate);
                    if (isExecutableFile(p)) {
                        return p.toAbsolutePath().normalize().toString();
                    }
                } catch (InvalidPathException ignored) {
                    // ignore invalid path
                }
            }
        }
        String pathEnv = pathEnvOverride != null ? pathEnvOverride : System.getenv("PATH");
        if (pathEnv == null || pathEnv.trim().isEmpty()) {
            return null;
        }
        String[] dirs = pathEnv.split(File.pathSeparator);
        for (String dir : dirs) {
            if (dir == null || dir.trim().isEmpty()) {
                continue;
            }
            String cleanedDir = stripSurroundingQuotes(dir.trim());
            for (String candidate : candidates) {
                try {
                    Path p = Paths.get(cleanedDir, candidate);
                    if (isExecutableFile(p)) {
                        return p.toAbsolutePath().normalize().toString();
                    }
                } catch (InvalidPathException ignored) {
                    // Skip malformed PATH entries gracefully.
                }
            }
        }
        return null;
    }

    private static Path toExecutablePath(String rawPath) {
        try {
            Path p = Paths.get(rawPath);
            if (isExecutableFile(p)) {
                return p.toAbsolutePath().normalize();
            }
            if (WINDOWS && !rawPath.toLowerCase(Locale.ROOT).endsWith(".exe")) {
                Path withExe = Paths.get(rawPath + ".exe");
                if (isExecutableFile(withExe)) {
                    return withExe.toAbsolutePath().normalize();
                }
            }
        } catch (InvalidPathException ignored) {
            return null;
        }
        return null;
    }

    private static boolean isExecutableFile(Path path) {
        return path != null && Files.isRegularFile(path) && Files.isExecutable(path);
    }

    private static List<String> candidateNames(String baseName) {
        List<String> names = new ArrayList<String>(2);
        names.add(baseName);
        if (WINDOWS && !baseName.toLowerCase(Locale.ROOT).endsWith(".exe")) {
            names.add(baseName + ".exe");
        }
        return names;
    }

    private static CommandOutput executeShortCommand(String binaryPath, List<String> args, long timeoutMs) {
        List<String> command = new ArrayList<String>(1 + args.size());
        command.add(binaryPath);
        command.addAll(args);
        ProcessBuilder pb = new ProcessBuilder(command);
        Process process;
        try {
            process = pb.start();
        } catch (IOException ex) {
            return new CommandOutput(-1, "", ex.getMessage() == null ? "Failed to execute process" : ex.getMessage(), false);
        }

        StreamCollector stdoutCollector = new StreamCollector(process.getInputStream());
        StreamCollector stderrCollector = new StreamCollector(process.getErrorStream());
        Thread outThread = new Thread(stdoutCollector, "ai4j-easytier-cli-out");
        Thread errThread = new Thread(stderrCollector, "ai4j-easytier-cli-err");
        outThread.setDaemon(true);
        errThread.setDaemon(true);
        outThread.start();
        errThread.start();

        long effectiveTimeout = Math.max(200L, timeoutMs);
        boolean finished;
        try {
            finished = process.waitFor(effectiveTimeout, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            return new CommandOutput(-1, stdoutCollector.asUtf8(), "Interrupted while waiting for command", true);
        }

        if (!finished) {
            process.destroy();
            try {
                if (!process.waitFor(300L, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
            joinQuietly(outThread, 200L);
            joinQuietly(errThread, 200L);
            return new CommandOutput(-1, stdoutCollector.asUtf8(), stderrCollector.asUtf8(), true);
        }

        joinQuietly(outThread, 500L);
        joinQuietly(errThread, 500L);
        return new CommandOutput(process.exitValue(), stdoutCollector.asUtf8(), stderrCollector.asUtf8(), false);
    }

    private static void startLogDrainThread(final InputStream inputStream, final List<String> secretsToScrub) {
        Thread drain = new Thread(new Runnable() {
            @Override
            public void run() {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (LOG.isDebugEnabled()) {
                            LOG.debug("[easytier-core] {}", scrub(line, secretsToScrub));
                        }
                    }
                } catch (IOException ignored) {
                    // Process output closed on shutdown.
                }
            }
        }, "ai4j-easytier-core-log");
        drain.setDaemon(true);
        drain.start();
    }

    static String scrub(String text, List<String> secrets) {
        if (text == null || secrets == null || secrets.isEmpty()) {
            return text;
        }
        String sanitized = text;
        for (String secret : secrets) {
            if (secret != null && !secret.isEmpty() && sanitized.contains(secret)) {
                sanitized = sanitized.replace(secret, "[REDACTED]");
            }
        }
        return sanitized;
    }

    private static void joinQuietly(Thread t, long timeoutMs) {
        try {
            t.join(timeoutMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static String extractFirstLine(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        int idx = trimmed.indexOf('\n');
        return (idx >= 0 ? trimmed.substring(0, idx) : trimmed).trim();
    }

    private static String stripSurroundingQuotes(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static boolean isWindowsOs() {
        String os = System.getProperty("os.name", "");
        return os.toLowerCase(Locale.ROOT).contains("win");
    }

    private static Long tryReadPid(Process process) {
        try {
            Method pidMethod = Process.class.getMethod("pid");
            Object result = pidMethod.invoke(process);
            return result instanceof Long ? (Long) result : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        } catch (SecurityException ignored) {
            return null;
        }
    }

    private static final class StreamCollector implements Runnable {
        private final InputStream in;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        private StreamCollector(InputStream in) {
            this.in = in;
        }

        @Override
        public void run() {
            byte[] chunk = new byte[4096];
            int total = 0;
            try (InputStream stream = in) {
                int read;
                while ((read = stream.read(chunk)) != -1) {
                    int remaining = MAX_CLI_OUTPUT_BYTES - total;
                    if (remaining > 0) {
                        int toWrite = Math.min(read, remaining);
                        synchronized (buffer) {
                            buffer.write(chunk, 0, toWrite);
                        }
                        total += toWrite;
                    }
                }
            } catch (IOException ignored) {
                // Stream closed when command finished or was terminated.
            }
        }

        private String asUtf8() {
            synchronized (buffer) {
                return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
            }
        }
    }

    private static final class JvmManagedProcess implements ManagedProcess {
        private final Process process;

        private JvmManagedProcess(Process process) {
            this.process = process;
        }

        @Override
        public boolean isAlive() {
            return process.isAlive();
        }

        @Override
        public Long pid() {
            return tryReadPid(process);
        }

        @Override
        public Integer exitCode() {
            if (process.isAlive()) {
                return null;
            }
            return Integer.valueOf(process.exitValue());
        }

        @Override
        public void stopGracefully(long timeoutMs) {
            if (!process.isAlive()) {
                return;
            }
            process.destroy();
            try {
                if (!process.waitFor(Math.max(200L, timeoutMs), TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(1000L, TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
        }
    }
}

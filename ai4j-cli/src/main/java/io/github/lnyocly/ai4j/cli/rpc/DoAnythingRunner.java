package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Shared {@code do-anything} ({@code da}) subprocess runner used by both the
 * unattended schedule runner and the witness gate runner: bounded process
 * execution with environment-only credentials, secret scrubbing, JSON run
 * statistics parsing, and run-directory allocation.
 */
final class DoAnythingRunner {

    static final int MAX_CAPTURE_BYTES = 64 * 1024;
    private static final DateTimeFormatter RUN_TS_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT).withZone(ZoneId.systemDefault());

    interface CommandExecutor {
        CommandOutcome execute(List<String> command,
                               Path workDir,
                               Map<String, String> extraEnv,
                               int timeoutSeconds);
    }

    static class CommandOutcome {
        final int exitCode;
        final String output;
        final boolean timedOut;

        CommandOutcome(int exitCode, String output, boolean timedOut) {
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
            this.timedOut = timedOut;
        }
    }

    static final class RunStats {
        final boolean ok;
        final boolean hasCounts;
        final int totalCases;
        final int passed;
        final int failed;
        final int errored;
        final int steps;
        final long durationMs;
        final long tokensUsed;
        final double costUsd;

        RunStats(boolean ok, boolean hasCounts, int totalCases, int passed, int failed, int errored,
                 int steps, long durationMs, long tokensUsed, double costUsd) {
            this.ok = ok;
            this.hasCounts = hasCounts;
            this.totalCases = totalCases;
            this.passed = passed;
            this.failed = failed;
            this.errored = errored;
            this.steps = steps;
            this.durationMs = durationMs;
            this.tokensUsed = tokensUsed;
            this.costUsd = costUsd;
        }
    }

    private DoAnythingRunner() {
    }

    static String resolveBinary(String binaryOverride) {
        String override = trimToNull(binaryOverride);
        if (override != null) {
            return override;
        }
        String envBin = trimToNull(System.getenv("DA_BIN"));
        return envBin != null ? envBin : "da";
    }

    static String scrubSecrets(String text, List<String> secrets) {
        if (text == null || text.isEmpty() || secrets == null || secrets.isEmpty()) {
            return text == null ? "" : text;
        }
        String scrubbed = text;
        for (String secret : secrets) {
            if (secret != null && secret.length() >= 3) {
                scrubbed = scrubbed.replace(secret, "[REDACTED]");
            }
        }
        return scrubbed;
    }

    static String relativizeIfInsideWorkspace(Path workspacePath, Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        if (normalized.startsWith(workspacePath)) {
            return workspacePath.relativize(normalized).toString().replace('\\', '/');
        }
        return normalized.toString();
    }

    static Path allocateRunDirectory(Path workspacePath, String safePrefix, String area) {
        String safeId = safePrefix == null ? "run" : safePrefix.replaceAll("[^A-Za-z0-9._-]", "_");
        if (safeId.length() > 36) {
            safeId = safeId.substring(0, 36);
        }
        String stamp = RUN_TS_FMT.format(Instant.now());
        String suffix = UUID.randomUUID().toString().substring(0, 4);
        Path base = workspacePath.resolve(".da").resolve(area);
        try {
            Files.createDirectories(base);
        } catch (IOException ignored) {
        }
        return base.resolve(safeId + "-" + stamp + "-" + suffix);
    }

    static CommandOutcome runWorkspaceShellCommand(Path workspacePath, String command, int timeoutSeconds) {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> cmd = isWindows
                ? Arrays.asList("cmd.exe", "/c", command)
                : Arrays.asList("sh", "-c", command);
        return defaultProcessExecutor().execute(cmd, workspacePath, Collections.<String, String>emptyMap(), timeoutSeconds);
    }

    static RunStats parseRunJson(String rawOutput) {
        if (rawOutput == null || rawOutput.trim().isEmpty()) {
            return null;
        }
        int start = rawOutput.indexOf('{');
        int end = rawOutput.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            JsonNode root = CliJson.parseObject(rawOutput.substring(start, end + 1));
            if (root == null || !root.isObject()) {
                return null;
            }
            JsonNode summary = root.has("summary") && root.get("summary").isObject() ? root.get("summary") : root;
            int passed = intField(summary, "cases_passed", intField(summary, "passed", 0));
            int failed = intField(summary, "cases_failed", intField(summary, "failed", 0));
            int errored = intField(summary, "cases_errored", intField(summary, "errored", 0));
            int totalCases = intField(summary, "cases",
                    intField(summary, "total_cases", passed + failed + errored));
            int steps = intField(summary, "steps", intField(summary, "total_steps", 0));
            long durationMs = longField(summary, "duration_ms", longField(summary, "durationMs", 0L));
            boolean hasCounts = summary.has("cases_passed") || summary.has("cases_failed")
                    || summary.has("cases_errored") || summary.has("passed")
                    || summary.has("failed") || summary.has("cases") || summary.has("total_cases");
            boolean ok = root.has("ok")
                    ? root.get("ok").asBoolean(failed == 0 && errored == 0)
                    : (failed == 0 && errored == 0);
            JsonNode usage = root.has("usage") && root.get("usage").isObject() ? root.get("usage")
                    : (summary.has("usage") && summary.get("usage").isObject() ? summary.get("usage") : null);
            long tokensUsed = firstPositiveLong(
                    longField(usage, "total_tokens", 0L), longField(usage, "totalTokens", 0L),
                    longField(usage, "tokens_used", 0L), longField(usage, "tokensUsed", 0L),
                    longField(summary, "total_tokens", 0L), longField(summary, "totalTokens", 0L),
                    longField(summary, "tokens_used", 0L), longField(summary, "tokensUsed", 0L),
                    longField(root, "total_tokens", 0L), longField(root, "tokensUsed", 0L));
            double costUsd = firstPositiveDouble(
                    doubleField(usage, "cost_usd", 0.0d), doubleField(usage, "costUsd", 0.0d),
                    doubleField(usage, "estimated_cost_usd", 0.0d), doubleField(usage, "estimatedCostUsd", 0.0d),
                    doubleField(summary, "cost_usd", 0.0d), doubleField(summary, "costUsd", 0.0d),
                    doubleField(summary, "estimated_cost_usd", 0.0d), doubleField(summary, "estimatedCostUsd", 0.0d),
                    doubleField(root, "cost_usd", 0.0d), doubleField(root, "costUsd", 0.0d));
            return new RunStats(ok, hasCounts, totalCases, passed, failed, errored,
                    steps, durationMs, tokensUsed, costUsd);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static int intField(JsonNode node, String field, int fallback) {
        return node != null && node.has(field) && node.get(field).isNumber() ? node.get(field).asInt(fallback) : fallback;
    }

    private static long longField(JsonNode node, String field, long fallback) {
        return node != null && node.has(field) && node.get(field).isNumber() ? node.get(field).asLong(fallback) : fallback;
    }

    private static double doubleField(JsonNode node, String field, double fallback) {
        return node != null && node.has(field) && node.get(field).isNumber() ? node.get(field).asDouble(fallback) : fallback;
    }

    private static long firstPositiveLong(long... values) {
        for (long v : values) { if (v > 0L) return v; }
        return 0L;
    }

    private static double firstPositiveDouble(double... values) {
        for (double v : values) { if (v > 0.0d && !Double.isNaN(v) && !Double.isInfinite(v)) return v; }
        return 0.0d;
    }

    static CommandExecutor defaultProcessExecutor() {
        return new CommandExecutor() {
            @Override
            public CommandOutcome execute(List<String> command,
                                          Path workDir,
                                          Map<String, String> extraEnv,
                                          int timeoutSeconds) {
                try {
                    ProcessBuilder pb = new ProcessBuilder(command);
                    pb.directory(workDir.toFile());
                    pb.redirectErrorStream(true);
                    if (extraEnv != null && !extraEnv.isEmpty()) {
                        pb.environment().putAll(extraEnv);
                    }
                    final Process proc = pb.start();
                    final ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    Thread reader = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try (InputStream in = proc.getInputStream()) {
                                byte[] buf = new byte[4096];
                                int n;
                                while ((n = in.read(buf)) >= 0) {
                                    if (baos.size() < MAX_CAPTURE_BYTES) {
                                        int allowed = Math.min(n, MAX_CAPTURE_BYTES - baos.size());
                                        baos.write(buf, 0, allowed);
                                    }
                                }
                            } catch (IOException ignored) {
                            }
                        }
                    }, "ai4j-da-reader");
                    reader.setDaemon(true);
                    reader.start();

                    boolean finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);
                    if (!finished) {
                        proc.destroyForcibly();
                        reader.join(1000L);
                        return new CommandOutcome(-1, "Command timed out after " + timeoutSeconds + "s", true);
                    }
                    reader.join(2000L);
                    return new CommandOutcome(
                            proc.exitValue(),
                            new String(baos.toByteArray(), StandardCharsets.UTF_8).trim(),
                            false
                    );
                } catch (Exception ex) {
                    String msg = ex.getMessage() == null ? ex.toString() : ex.getMessage();
                    return new CommandOutcome(-1, msg, false);
                }
            }
        };
    }

    static String trimToNull(Object value) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }
}

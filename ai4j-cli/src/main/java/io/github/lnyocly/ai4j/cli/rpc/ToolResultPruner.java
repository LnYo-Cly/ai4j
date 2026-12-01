package io.github.lnyocly.ai4j.cli.rpc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Automatic tool-result pruner modelled after DeepSeek Harness's {@code tool-result-pruner}:
 * when a tool produces an oversized payload (default {@code > 8192} chars), keeps the head
 * (default {@code 4096} chars) and tail (default {@code 1024} chars), spills the complete
 * output to {@code <workspace>/.ai4j/spill/<callId>.txt}, and injects a concise pointer so
 * the context window stays lean while preserving full inspectability via {@code read_file}.
 */
final class ToolResultPruner {

    static final int DEFAULT_MAX_CHARS = 8192;
    static final int DEFAULT_HEAD_CHARS = 4096;
    static final int DEFAULT_TAIL_CHARS = 1024;

    private final Path spillDir;
    private volatile int maxChars;
    private volatile int headChars;
    private volatile int tailChars;

    ToolResultPruner(Path workspacePath) {
        this(workspacePath, DEFAULT_MAX_CHARS, DEFAULT_HEAD_CHARS, DEFAULT_TAIL_CHARS);
    }

    ToolResultPruner(Path workspacePath, int maxChars, int headChars, int tailChars) {
        this.spillDir = workspacePath == null
                ? null
                : workspacePath.toAbsolutePath().normalize().resolve(".ai4j").resolve("spill");
        configure(maxChars, headChars, tailChars);
    }

    void configure(int maxChars, int headChars, int tailChars) {
        int safeMax = Math.max(1024, maxChars);
        int safeHead = Math.max(512, Math.min(headChars, safeMax - 256));
        int safeTail = Math.max(256, Math.min(tailChars, safeMax - safeHead));
        this.maxChars = safeMax;
        this.headChars = safeHead;
        this.tailChars = safeTail;
    }

    int getMaxChars() {
        return maxChars;
    }

    int getHeadChars() {
        return headChars;
    }

    int getTailChars() {
        return tailChars;
    }

    String pruneIfNeeded(String toolName, String callId, String rawOutput) {
        if (rawOutput == null || rawOutput.length() <= maxChars) {
            return rawOutput;
        }
        // Never corrupt skill content or explicit read_file outputs unless truly enormous (> 3x max)
        int effectiveMax = ("read_file".equals(toolName) || "skill".equals(toolName))
                ? Math.max(maxChars * 3, 24576)
                : maxChars;
        if (rawOutput.length() <= effectiveMax) {
            return rawOutput;
        }
        int keepHead = Math.min(headChars, effectiveMax / 2);
        int keepTail = Math.min(tailChars, effectiveMax / 4);
        int omitted = rawOutput.length() - keepHead - keepTail;

        String spillPathNote = "";
        if (spillDir != null) {
            try {
                Files.createDirectories(spillDir);
                String safeName = sanitizeName(toolName, callId) + ".txt";
                Path spillFile = spillDir.resolve(safeName);
                Files.write(spillFile, rawOutput.getBytes(StandardCharsets.UTF_8));
                spillPathNote = " Full output saved to: " + spillFile.toString() + " (use read_file to inspect).";
            } catch (IOException ignored) {
            }
        }

        return rawOutput.substring(0, keepHead)
                + "\n\n[... pruned " + omitted + " chars of " + rawOutput.length()
                + " total chars to protect context window." + spillPathNote + " ...]\n\n"
                + rawOutput.substring(rawOutput.length() - keepTail);
    }

    private static String sanitizeName(String toolName, String callId) {
        String base = (toolName == null ? "tool" : toolName) + "-"
                + (callId == null || callId.trim().isEmpty() ? String.valueOf(System.currentTimeMillis()) : callId);
        return base.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}

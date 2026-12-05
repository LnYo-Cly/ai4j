package io.github.lnyocly.ai4j.tool;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Native {@code rg --json} and {@code rg --files} runner backed by direct {@link ProcessBuilder}
 * argument arrays (no shell interpolation).
 */
final class RipgrepNativeRunner {

    private RipgrepNativeRunner() {
    }

    static RipgrepSearchEngine.GrepResult grep(RipgrepSearchEngine.GrepRequest request, Path rgBinary) throws IOException {
        Path workspaceRoot = RipgrepSearchSupport.normalizeOrFallback(request.getWorkspaceRoot(), request.getSearchBase());
        Path searchBase = request.getSearchBase().toAbsolutePath().normalize();
        Path workDir = Files.isDirectory(searchBase) ? searchBase : searchBase.getParent();

        List<String> cmd = buildGrepCommand(request, rgBinary, searchBase);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        if (workDir != null && Files.isDirectory(workDir)) {
            pb.directory(workDir.toFile());
        }

        final Process process = pb.start();
        final StringBuilder stderrBuf = new StringBuilder();
        Thread stderrThread = startStderrReader(process, stderrBuf, "ai4j-rg-grep-stderr");

        List<Map<String, Object>> contentMatches = new ArrayList<Map<String, Object>>();
        LinkedHashSet<String> matchedFilesSet = new LinkedHashSet<String>();
        LinkedHashMap<String, Integer> countByFile = new LinkedHashMap<String, Integer>();
        int filesSearched = 0;
        int totalMatches = 0;
        boolean truncated = false;

        String currentContextFile = null;
        List<String> pendingBefore = new ArrayList<String>();
        Map<String, Object> lastMatchForAfter = null;
        int remainingAfter = 0;

        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(request.getTimeoutMs());
        boolean timedOut = false;
        boolean stoppedEarly = false;

        try (BufferedReader stdout = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String rawLine;
            while ((rawLine = stdout.readLine()) != null) {
                if (System.nanoTime() > deadlineNanos) {
                    timedOut = true;
                    truncated = true;
                    process.destroyForcibly();
                    break;
                }
                if (rawLine.isEmpty()) {
                    continue;
                }
                JsonNode event;
                try {
                    event = JsonCodec.readTree(rawLine);
                } catch (RuntimeException ignored) {
                    continue;
                }
                if (event == null || !event.isObject()) {
                    continue;
                }
                String type = event.path("type").asText("");
                if ("begin".equals(type)) {
                    currentContextFile = null;
                    pendingBefore.clear();
                    lastMatchForAfter = null;
                    remainingAfter = 0;
                    continue;
                }
                if ("end".equals(type)) {
                    pendingBefore.clear();
                    lastMatchForAfter = null;
                    remainingAfter = 0;
                    continue;
                }
                if ("summary".equals(type)) {
                    JsonNode stats = event.path("data").path("stats");
                    if (stats.has("searches")) {
                        filesSearched = stats.path("searches").asInt(filesSearched);
                    }
                    continue;
                }
                if ("context".equals(type)) {
                    if (!RipgrepSearchEngine.OUTPUT_CONTENT.equals(request.getOutputMode())) {
                        continue;
                    }
                    JsonNode data = event.path("data");
                    Path resolvedFile = RipgrepSearchSupport.resolveRgPath(
                            workDir, searchBase, RipgrepSearchSupport.extractRgText(data.path("path")));
                    if (RipgrepSearchSupport.isCustomExcluded(resolvedFile, request.getCustomExcludePredicate())) {
                        continue;
                    }
                    String displayFile = RipgrepSearchSupport.toRelativeForwardSlash(resolvedFile, workspaceRoot);
                    String lineText = RipgrepSearchSupport.truncateLine(
                            RipgrepSearchSupport.stripLineEnding(RipgrepSearchSupport.extractRgText(data.path("lines"))),
                            request.getMaxLineLength());
                    if (lastMatchForAfter != null && remainingAfter > 0 && displayFile.equals(currentContextFile)) {
                        RipgrepSearchSupport.appendContextLine(lastMatchForAfter, "after", lineText);
                        remainingAfter--;
                    }
                    if (request.getBeforeContext() > 0) {
                        if (!displayFile.equals(currentContextFile)) {
                            pendingBefore.clear();
                            currentContextFile = displayFile;
                        }
                        pendingBefore.add(lineText);
                        while (pendingBefore.size() > request.getBeforeContext()) {
                            pendingBefore.remove(0);
                        }
                    }
                    continue;
                }
                if ("match".equals(type)) {
                    JsonNode data = event.path("data");
                    Path resolvedFile = RipgrepSearchSupport.resolveRgPath(
                            workDir, searchBase, RipgrepSearchSupport.extractRgText(data.path("path")));
                    if (RipgrepSearchSupport.isCustomExcluded(resolvedFile, request.getCustomExcludePredicate())) {
                        continue;
                    }
                    String displayFile = RipgrepSearchSupport.toRelativeForwardSlash(resolvedFile, workspaceRoot);

                    if (RipgrepSearchEngine.OUTPUT_FILES_WITH_MATCHES.equals(request.getOutputMode())) {
                        totalMatches++;
                        if (!matchedFilesSet.contains(displayFile)) {
                            if (matchedFilesSet.size() >= request.getMaxResults()) {
                                truncated = true;
                                stoppedEarly = true;
                                process.destroyForcibly();
                                break;
                            }
                            matchedFilesSet.add(displayFile);
                        }
                        continue;
                    }

                    if (RipgrepSearchEngine.OUTPUT_COUNT.equals(request.getOutputMode())) {
                        totalMatches++;
                        Integer existing = countByFile.get(displayFile);
                        if (existing == null) {
                            if (countByFile.size() >= request.getMaxResults()) {
                                truncated = true;
                                stoppedEarly = true;
                                process.destroyForcibly();
                                break;
                            }
                            countByFile.put(displayFile, Integer.valueOf(1));
                        } else {
                            countByFile.put(displayFile, Integer.valueOf(existing.intValue() + 1));
                        }
                        matchedFilesSet.add(displayFile);
                        continue;
                    }

                    if (contentMatches.size() >= request.getMaxResults()) {
                        truncated = true;
                        stoppedEarly = true;
                        process.destroyForcibly();
                        break;
                    }

                    int lineNumber = data.path("line_number").asInt(0);
                    String lineText = RipgrepSearchSupport.truncateLine(
                            RipgrepSearchSupport.stripLineEnding(RipgrepSearchSupport.extractRgText(data.path("lines"))),
                            request.getMaxLineLength());
                    Map<String, Object> match = new LinkedHashMap<String, Object>();
                    match.put("file", displayFile);
                    match.put("line", Integer.valueOf(lineNumber));
                    match.put("content", lineText);
                    if (request.getBeforeContext() > 0 && displayFile.equals(currentContextFile) && !pendingBefore.isEmpty()) {
                        match.put("before", new ArrayList<String>(pendingBefore));
                    }
                    pendingBefore.clear();
                    currentContextFile = displayFile;
                    contentMatches.add(match);
                    matchedFilesSet.add(displayFile);
                    totalMatches++;

                    if (request.getAfterContext() > 0) {
                        lastMatchForAfter = match;
                        remainingAfter = request.getAfterContext();
                    } else {
                        lastMatchForAfter = null;
                        remainingAfter = 0;
                    }
                }
            }
        }

        int exitCode = awaitProcess(process, stderrThread, stoppedEarly, timedOut, deadlineNanos);
        if (exitCode == Integer.MIN_VALUE) {
            timedOut = true;
            truncated = true;
            exitCode = 0;
        }

        if (!stoppedEarly && !timedOut && exitCode == 2 && totalMatches == 0) {
            String errText = stderrBuf.toString().trim();
            if (!errText.isEmpty()) {
                throw new IllegalArgumentException("ripgrep failed: " + errText);
            }
        }

        int effectiveSearched = filesSearched > 0 ? filesSearched : matchedFilesSet.size();
        return assembleGrepResult(RipgrepSearchEngine.ENGINE_RIPGREP, request.getOutputMode(),
                contentMatches, matchedFilesSet, countByFile, effectiveSearched, totalMatches, truncated);
    }

    static RipgrepSearchEngine.GlobResult glob(RipgrepSearchEngine.GlobRequest request, Path rgBinary) throws IOException {
        Path workspaceRoot = RipgrepSearchSupport.normalizeOrFallback(request.getWorkspaceRoot(), request.getSearchBase());
        Path searchBase = request.getSearchBase().toAbsolutePath().normalize();

        List<String> cmd = new ArrayList<String>();
        cmd.add(rgBinary.toString());
        cmd.add("--files");
        cmd.add("--no-config");
        cmd.add("--color=never");
        cmd.add("--hidden");
        cmd.add(request.isRespectGitIgnore() ? "--no-require-git" : "--no-ignore");
        RipgrepSearchSupport.appendExcludeGlobs(cmd, request.getExcludedPatterns());
        cmd.add("--");
        cmd.add(".");

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(searchBase.toFile());
        final Process process = pb.start();
        Thread stderrDrain = startStderrReader(process, null, "ai4j-rg-glob-stderr");

        List<String> matched = new ArrayList<String>();
        boolean truncated = false;
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(request.getTimeoutMs());

        try (BufferedReader stdout = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = stdout.readLine()) != null) {
                if (System.nanoTime() > deadlineNanos) {
                    truncated = true;
                    process.destroyForcibly();
                    break;
                }
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                Path candidate = searchBase.resolve(trimmed).toAbsolutePath().normalize();
                if (RipgrepSearchSupport.isExcludedPath(candidate, workspaceRoot,
                        request.getExcludedPatterns(), request.getCustomExcludePredicate())) {
                    continue;
                }
                if (!RipgrepSearchSupport.matchesGlobCandidate(candidate, searchBase, workspaceRoot, request)) {
                    continue;
                }
                if (matched.size() >= request.getMaxResults()) {
                    truncated = true;
                    process.destroyForcibly();
                    break;
                }
                matched.add(RipgrepSearchSupport.toRelativeForwardSlash(candidate, workspaceRoot));
            }
        }

        try {
            process.waitFor(2L, TimeUnit.SECONDS);
            stderrDrain.join(1000L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }

        Collections.sort(matched);
        return new RipgrepSearchEngine.GlobResult(RipgrepSearchEngine.ENGINE_RIPGREP, matched, truncated);
    }

    static RipgrepSearchEngine.GrepResult assembleGrepResult(String engine,
                                                             String outputMode,
                                                             List<Map<String, Object>> contentMatches,
                                                             LinkedHashSet<String> matchedFilesSet,
                                                             LinkedHashMap<String, Integer> countByFile,
                                                             int filesSearched,
                                                             int totalMatches,
                                                             boolean truncated) {
        if (RipgrepSearchEngine.OUTPUT_FILES_WITH_MATCHES.equals(outputMode)) {
            List<String> files = new ArrayList<String>(matchedFilesSet);
            return new RipgrepSearchEngine.GrepResult(engine, outputMode,
                    Collections.<Map<String, Object>>emptyList(), files,
                    filesSearched, files.size(), totalMatches, truncated);
        }
        if (RipgrepSearchEngine.OUTPUT_COUNT.equals(outputMode)) {
            List<Map<String, Object>> counts = new ArrayList<Map<String, Object>>();
            for (Map.Entry<String, Integer> entry : countByFile.entrySet()) {
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("file", entry.getKey());
                row.put("count", entry.getValue());
                counts.add(row);
            }
            return new RipgrepSearchEngine.GrepResult(engine, outputMode,
                    counts, new ArrayList<String>(countByFile.keySet()),
                    filesSearched, countByFile.size(), totalMatches, truncated);
        }
        return new RipgrepSearchEngine.GrepResult(engine, outputMode,
                contentMatches, new ArrayList<String>(matchedFilesSet),
                filesSearched, matchedFilesSet.size(), totalMatches, truncated);
    }

    private static List<String> buildGrepCommand(RipgrepSearchEngine.GrepRequest request, Path rgBinary, Path searchBase) {
        List<String> cmd = new ArrayList<String>();
        cmd.add(rgBinary.toString());
        cmd.add("--json");
        cmd.add("--no-config");
        cmd.add("--color=never");
        cmd.add("--hidden");
        cmd.add(request.isRespectGitIgnore() ? "--no-require-git" : "--no-ignore");
        if (request.isCaseInsensitive()) {
            cmd.add("-i");
        }
        if (request.isFixedStrings()) {
            cmd.add("-F");
        }
        if (request.isMultiline()) {
            cmd.add("-U");
        }
        if (RipgrepSearchEngine.OUTPUT_CONTENT.equals(request.getOutputMode())) {
            if (request.getBeforeContext() > 0) {
                cmd.add("-B");
                cmd.add(String.valueOf(request.getBeforeContext()));
            }
            if (request.getAfterContext() > 0) {
                cmd.add("-A");
                cmd.add(String.valueOf(request.getAfterContext()));
            }
        }
        if (!RipgrepSearchSupport.isBlank(request.getType())) {
            cmd.add("-t");
            cmd.add(request.getType().trim());
        }
        if (!RipgrepSearchSupport.isBlank(request.getGlob())) {
            for (String g : RipgrepSearchSupport.splitGlobs(request.getGlob())) {
                cmd.add("-g");
                cmd.add(g);
            }
        }
        RipgrepSearchSupport.appendExcludeGlobs(cmd, request.getExcludedPatterns());
        cmd.add("--");
        cmd.add(request.getPattern());
        cmd.add(Files.isRegularFile(searchBase) ? searchBase.toString() : ".");
        return cmd;
    }

    private static Thread startStderrReader(final Process process, final StringBuilder target, String threadName) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try (BufferedReader err = new BufferedReader(
                        new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = err.readLine()) != null) {
                        if (target != null && target.length() < 8192) {
                            if (target.length() > 0) {
                                target.append('\n');
                            }
                            target.append(line);
                        }
                    }
                } catch (IOException ignored) {
                }
            }
        }, threadName);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static int awaitProcess(Process process,
                                    Thread stderrThread,
                                    boolean stoppedEarly,
                                    boolean timedOut,
                                    long deadlineNanos) {
        int exitCode = 0;
        try {
            if (!stoppedEarly && !timedOut) {
                long remainingMs = Math.max(100L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
                if (!process.waitFor(remainingMs, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(2L, TimeUnit.SECONDS);
                    stderrThread.join(1000L);
                    return Integer.MIN_VALUE;
                }
                exitCode = process.exitValue();
            } else {
                process.waitFor(2L, TimeUnit.SECONDS);
            }
            stderrThread.join(1000L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        return exitCode;
    }
}

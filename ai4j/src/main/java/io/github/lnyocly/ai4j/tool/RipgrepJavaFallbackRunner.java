package io.github.lnyocly.ai4j.tool;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Streaming pure-Java fallback engine for {@link RipgrepSearchEngine} when native {@code rg}
 * is unavailable or explicitly bypassed.
 */
final class RipgrepJavaFallbackRunner {

    private static final long MAX_MULTILINE_FILE_BYTES = 10L * 1024L * 1024L;
    private static final long MAX_STREAM_FILE_BYTES = 50L * 1024L * 1024L;

    private RipgrepJavaFallbackRunner() {
    }

    static RipgrepSearchEngine.GrepResult grep(final RipgrepSearchEngine.GrepRequest request) throws IOException {
        final Path workspaceRoot = RipgrepSearchSupport.normalizeOrFallback(request.getWorkspaceRoot(), request.getSearchBase());
        final Path searchBase = request.getSearchBase().toAbsolutePath().normalize();
        final Pattern regex = RipgrepSearchSupport.compilePattern(
                request.getPattern(), request.isCaseInsensitive(), request.isFixedStrings(), request.isMultiline());
        final List<PathMatcher> includeMatchers = RipgrepSearchSupport.buildGlobMatchers(request.getGlob(), false);
        final List<PathMatcher> excludeGlobMatchers = RipgrepSearchSupport.buildGlobMatchers(request.getGlob(), true);
        final Set<String> allowedExtensions = RipgrepSearchSupport.resolveTypeExtensions(request.getType());
        final GitIgnoreMatcher gitIgnore = request.isRespectGitIgnore() ? new GitIgnoreMatcher(workspaceRoot) : null;

        final List<Map<String, Object>> contentMatches = new ArrayList<Map<String, Object>>();
        final LinkedHashSet<String> matchedFilesSet = new LinkedHashSet<String>();
        final LinkedHashMap<String, Integer> countByFile = new LinkedHashMap<String, Integer>();
        final int[] filesSearched = {0};
        final int[] totalMatches = {0};
        final boolean[] truncated = {false};

        if (Files.isRegularFile(searchBase)) {
            if (!RipgrepSearchSupport.isExcludedPath(searchBase, workspaceRoot,
                    request.getExcludedPatterns(), request.getCustomExcludePredicate())
                    && RipgrepSearchSupport.matchesFilters(searchBase, searchBase,
                    includeMatchers, excludeGlobMatchers, allowedExtensions)) {
                searchFileJava(searchBase, workspaceRoot, regex, request,
                        contentMatches, matchedFilesSet, countByFile, filesSearched, totalMatches, truncated);
            }
        } else {
            Files.walkFileTree(searchBase, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(searchBase)) {
                        if (RipgrepSearchSupport.isExcludedPath(dir, workspaceRoot,
                                request.getExcludedPatterns(), request.getCustomExcludePredicate())) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        if (gitIgnore != null && gitIgnore.isIgnored(dir, true)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (truncated[0]) {
                        return FileVisitResult.TERMINATE;
                    }
                    if (RipgrepSearchSupport.isExcludedPath(file, workspaceRoot,
                            request.getExcludedPatterns(), request.getCustomExcludePredicate())) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (gitIgnore != null && gitIgnore.isIgnored(file, false)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (!RipgrepSearchSupport.matchesFilters(file, searchBase,
                            includeMatchers, excludeGlobMatchers, allowedExtensions)) {
                        return FileVisitResult.CONTINUE;
                    }
                    try {
                        searchFileJava(file, workspaceRoot, regex, request,
                                contentMatches, matchedFilesSet, countByFile, filesSearched, totalMatches, truncated);
                    } catch (IOException ignored) {
                        // Skip unreadable files
                    }
                    return truncated[0] ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        }

        return RipgrepNativeRunner.assembleGrepResult(RipgrepSearchEngine.ENGINE_JAVA_FALLBACK,
                request.getOutputMode(), contentMatches, matchedFilesSet, countByFile,
                filesSearched[0], totalMatches[0], truncated[0]);
    }

    static RipgrepSearchEngine.GlobResult globSingleFile(RipgrepSearchEngine.GlobRequest request) {
        Path workspaceRoot = RipgrepSearchSupport.normalizeOrFallback(request.getWorkspaceRoot(), request.getSearchBase());
        Path file = request.getSearchBase().toAbsolutePath().normalize();
        Path fileName = file.getFileName();
        List<String> results = new ArrayList<String>();
        if (fileName != null && RipgrepSearchSupport.matchesGlobCandidate(file, file, workspaceRoot, request)) {
            results.add(RipgrepSearchSupport.toForwardSlash(fileName.toString()));
        }
        return new RipgrepSearchEngine.GlobResult(RipgrepSearchEngine.ENGINE_JAVA_FALLBACK, results, false);
    }

    static RipgrepSearchEngine.GlobResult glob(final RipgrepSearchEngine.GlobRequest request) throws IOException {
        final Path workspaceRoot = RipgrepSearchSupport.normalizeOrFallback(request.getWorkspaceRoot(), request.getSearchBase());
        final Path searchBase = request.getSearchBase().toAbsolutePath().normalize();
        final GitIgnoreMatcher gitIgnore = request.isRespectGitIgnore() ? new GitIgnoreMatcher(workspaceRoot) : null;
        final List<String> results = new ArrayList<String>();
        final boolean[] truncated = {false};

        Files.walkFileTree(searchBase, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (!dir.equals(searchBase)) {
                    if (RipgrepSearchSupport.isExcludedPath(dir, workspaceRoot,
                            request.getExcludedPatterns(), request.getCustomExcludePredicate())) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (gitIgnore != null && gitIgnore.isIgnored(dir, true)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (RipgrepSearchSupport.isExcludedPath(file, workspaceRoot,
                        request.getExcludedPatterns(), request.getCustomExcludePredicate())) {
                    return FileVisitResult.CONTINUE;
                }
                if (gitIgnore != null && gitIgnore.isIgnored(file, false)) {
                    return FileVisitResult.CONTINUE;
                }
                if (RipgrepSearchSupport.matchesGlobCandidate(file, searchBase, workspaceRoot, request)) {
                    if (results.size() >= request.getMaxResults()) {
                        truncated[0] = true;
                        return FileVisitResult.TERMINATE;
                    }
                    results.add(RipgrepSearchSupport.toRelativeForwardSlash(file, workspaceRoot));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });

        Collections.sort(results);
        return new RipgrepSearchEngine.GlobResult(RipgrepSearchEngine.ENGINE_JAVA_FALLBACK, results, truncated[0]);
    }

    private static void searchFileJava(Path file,
                                       Path workspaceRoot,
                                       Pattern regex,
                                       RipgrepSearchEngine.GrepRequest request,
                                       List<Map<String, Object>> contentMatches,
                                       LinkedHashSet<String> matchedFilesSet,
                                       LinkedHashMap<String, Integer> countByFile,
                                       int[] filesSearched,
                                       int[] totalMatches,
                                       boolean[] truncated) throws IOException {
        long size = Files.size(file);
        long limit = request.isMultiline() ? MAX_MULTILINE_FILE_BYTES : MAX_STREAM_FILE_BYTES;
        if (size > limit || RipgrepSearchSupport.isBinaryFile(file)) {
            return;
        }
        filesSearched[0]++;
        String displayFile = RipgrepSearchSupport.toRelativeForwardSlash(file, workspaceRoot);

        if (request.isMultiline()) {
            searchFileMultilineJava(file, displayFile, regex, request,
                    contentMatches, matchedFilesSet, countByFile, totalMatches, truncated);
            return;
        }

        Deque<String> beforeWindow = request.getBeforeContext() > 0 ? new ArrayDeque<String>(request.getBeforeContext()) : null;
        List<PendingAfter> pendingAfters = request.getAfterContext() > 0 ? new ArrayList<PendingAfter>() : null;

        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                String clipped = RipgrepSearchSupport.truncateLine(line, request.getMaxLineLength());

                if (pendingAfters != null && !pendingAfters.isEmpty()) {
                    for (int i = pendingAfters.size() - 1; i >= 0; i--) {
                        PendingAfter pa = pendingAfters.get(i);
                        RipgrepSearchSupport.appendContextLine(pa.match, "after", clipped);
                        pa.remaining--;
                        if (pa.remaining <= 0) {
                            pendingAfters.remove(i);
                        }
                    }
                }

                Matcher m = regex.matcher(line);
                if (m.find()) {
                    if (RipgrepSearchEngine.OUTPUT_FILES_WITH_MATCHES.equals(request.getOutputMode())) {
                        totalMatches[0]++;
                        if (!matchedFilesSet.contains(displayFile)) {
                            if (matchedFilesSet.size() >= request.getMaxResults()) {
                                truncated[0] = true;
                                return;
                            }
                            matchedFilesSet.add(displayFile);
                        }
                        return;
                    }
                    if (RipgrepSearchEngine.OUTPUT_COUNT.equals(request.getOutputMode())) {
                        totalMatches[0]++;
                        Integer existing = countByFile.get(displayFile);
                        if (existing == null) {
                            if (countByFile.size() >= request.getMaxResults()) {
                                truncated[0] = true;
                                return;
                            }
                            countByFile.put(displayFile, Integer.valueOf(1));
                        } else {
                            countByFile.put(displayFile, Integer.valueOf(existing.intValue() + 1));
                        }
                        matchedFilesSet.add(displayFile);
                    } else {
                        if (contentMatches.size() >= request.getMaxResults()) {
                            truncated[0] = true;
                            return;
                        }
                        Map<String, Object> match = new LinkedHashMap<String, Object>();
                        match.put("file", displayFile);
                        match.put("line", Integer.valueOf(lineNumber));
                        match.put("content", clipped);
                        if (beforeWindow != null && !beforeWindow.isEmpty()) {
                            match.put("before", new ArrayList<String>(beforeWindow));
                        }
                        contentMatches.add(match);
                        matchedFilesSet.add(displayFile);
                        totalMatches[0]++;
                        if (pendingAfters != null) {
                            pendingAfters.add(new PendingAfter(match, request.getAfterContext()));
                        }
                    }
                }

                if (beforeWindow != null) {
                    if (beforeWindow.size() >= request.getBeforeContext()) {
                        beforeWindow.removeFirst();
                    }
                    beforeWindow.addLast(clipped);
                }
            }
        }
    }

    private static void searchFileMultilineJava(Path file,
                                                String displayFile,
                                                Pattern regex,
                                                RipgrepSearchEngine.GrepRequest request,
                                                List<Map<String, Object>> contentMatches,
                                                LinkedHashSet<String> matchedFilesSet,
                                                LinkedHashMap<String, Integer> countByFile,
                                                int[] totalMatches,
                                                boolean[] truncated) throws IOException {
        String content = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        Matcher m = regex.matcher(content);
        if (!m.find()) {
            return;
        }
        String[] allLines = content.replace("\r\n", "\n").split("\n", -1);
        int[] lineStartOffsets = RipgrepSearchSupport.computeLineStarts(content);

        do {
            int startLine = RipgrepSearchSupport.offsetToLineNumber(lineStartOffsets, m.start());
            int endLine = RipgrepSearchSupport.offsetToLineNumber(lineStartOffsets, Math.max(m.start(), m.end() - 1));
            if (RipgrepSearchEngine.OUTPUT_FILES_WITH_MATCHES.equals(request.getOutputMode())) {
                totalMatches[0]++;
                if (!matchedFilesSet.contains(displayFile)) {
                    if (matchedFilesSet.size() >= request.getMaxResults()) {
                        truncated[0] = true;
                        return;
                    }
                    matchedFilesSet.add(displayFile);
                }
                return;
            }
            if (RipgrepSearchEngine.OUTPUT_COUNT.equals(request.getOutputMode())) {
                totalMatches[0]++;
                Integer existing = countByFile.get(displayFile);
                if (existing == null) {
                    if (countByFile.size() >= request.getMaxResults()) {
                        truncated[0] = true;
                        return;
                    }
                    countByFile.put(displayFile, Integer.valueOf(1));
                } else {
                    countByFile.put(displayFile, Integer.valueOf(existing.intValue() + 1));
                }
                matchedFilesSet.add(displayFile);
            } else {
                if (contentMatches.size() >= request.getMaxResults()) {
                    truncated[0] = true;
                    return;
                }
                String matchedText = RipgrepSearchSupport.truncateLine(
                        RipgrepSearchSupport.stripLineEnding(m.group()), request.getMaxLineLength());
                Map<String, Object> match = new LinkedHashMap<String, Object>();
                match.put("file", displayFile);
                match.put("line", Integer.valueOf(startLine));
                match.put("content", matchedText);
                if (request.getBeforeContext() > 0 && startLine > 1) {
                    List<String> before = new ArrayList<String>();
                    for (int ln = Math.max(1, startLine - request.getBeforeContext()); ln < startLine; ln++) {
                        before.add(RipgrepSearchSupport.truncateLine(allLines[ln - 1], request.getMaxLineLength()));
                    }
                    if (!before.isEmpty()) {
                        match.put("before", before);
                    }
                }
                if (request.getAfterContext() > 0 && endLine < allLines.length) {
                    List<String> after = new ArrayList<String>();
                    for (int ln = endLine + 1; ln <= Math.min(allLines.length, endLine + request.getAfterContext()); ln++) {
                        after.add(RipgrepSearchSupport.truncateLine(allLines[ln - 1], request.getMaxLineLength()));
                    }
                    if (!after.isEmpty()) {
                        match.put("after", after);
                    }
                }
                contentMatches.add(match);
                matchedFilesSet.add(displayFile);
                totalMatches[0]++;
            }
        } while (m.find());
    }

    private static final class PendingAfter {
        final Map<String, Object> match;
        int remaining;

        PendingAfter(Map<String, Object> match, int remaining) {
            this.match = match;
            this.remaining = remaining;
        }
    }
}

package io.github.lnyocly.ai4j.tool;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Shared path, glob, exclude, type, binary-probe, and formatting utilities for
 * {@link RipgrepSearchEngine}, {@link RipgrepNativeRunner}, and {@link RipgrepJavaFallbackRunner}.
 */
final class RipgrepSearchSupport {

    private static final int BINARY_PROBE_BYTES = 8192;
    private static final Map<String, List<String>> TYPE_EXTENSIONS = buildTypeExtensions();

    private RipgrepSearchSupport() {
    }

    static boolean isBinaryFile(Path file) throws IOException {
        byte[] buffer = new byte[BINARY_PROBE_BYTES];
        try (InputStream in = Files.newInputStream(file)) {
            int read = in.read(buffer);
            for (int i = 0; i < read; i++) {
                if (buffer[i] == 0) {
                    return true;
                }
            }
        }
        return false;
    }

    static String normalizeOutputMode(String raw) {
        if (isBlank(raw)) {
            return RipgrepSearchEngine.OUTPUT_CONTENT;
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (RipgrepSearchEngine.OUTPUT_CONTENT.equals(lower)
                || RipgrepSearchEngine.OUTPUT_FILES_WITH_MATCHES.equals(lower)
                || RipgrepSearchEngine.OUTPUT_COUNT.equals(lower)) {
            return lower;
        }
        throw new IllegalArgumentException(
                "Unsupported outputMode: " + raw + " (expected content, files_with_matches, or count)");
    }

    static Pattern compilePattern(String pattern, boolean caseInsensitive, boolean fixedStrings, boolean multiline) {
        String effective = fixedStrings ? Pattern.quote(pattern) : pattern;
        int flags = 0;
        if (caseInsensitive) {
            flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        }
        if (multiline) {
            flags |= Pattern.MULTILINE | Pattern.DOTALL;
        }
        try {
            return Pattern.compile(effective, flags);
        } catch (PatternSyntaxException ex) {
            throw new IllegalArgumentException("Invalid regular expression pattern: " + ex.getMessage(), ex);
        }
    }

    static void appendExcludeGlobs(List<String> cmd, List<String> excludedPatterns) {
        if (excludedPatterns == null || excludedPatterns.isEmpty()) {
            return;
        }
        Set<String> seen = new LinkedHashSet<String>();
        for (String raw : excludedPatterns) {
            if (isBlank(raw)) {
                continue;
            }
            String p = raw.trim().replace('\\', '/');
            while (p.startsWith("/")) {
                p = p.substring(1);
            }
            while (p.endsWith("/")) {
                p = p.substring(0, p.length() - 1);
            }
            if (p.isEmpty() || !seen.add(p)) {
                continue;
            }
            cmd.add("-g");
            cmd.add("!" + p);
            if (!p.contains("*") && !p.contains("?")) {
                cmd.add("-g");
                cmd.add("!" + p + "/**");
            }
        }
    }

    static List<String> splitGlobs(String raw) {
        List<String> globs = new ArrayList<String>();
        if (isBlank(raw)) {
            return globs;
        }
        // Keep brace expressions like *.{java,kt} intact when splitting on top-level commas
        int depth = 0;
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '{') {
                depth++;
                current.append(c);
            } else if (c == '}') {
                if (depth > 0) {
                    depth--;
                }
                current.append(c);
            } else if (c == ',' && depth == 0) {
                String token = current.toString().trim();
                if (!token.isEmpty()) {
                    globs.add(token);
                }
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        String last = current.toString().trim();
        if (!last.isEmpty()) {
            globs.add(last);
        }
        return globs;
    }

    static List<PathMatcher> buildGlobMatchers(String globStr, boolean negated) {
        List<String> globs = splitGlobs(globStr);
        if (globs.isEmpty()) {
            return Collections.emptyList();
        }
        List<PathMatcher> matchers = new ArrayList<PathMatcher>();
        for (String g : globs) {
            boolean isNeg = g.startsWith("!");
            if (isNeg != negated) {
                continue;
            }
            String effective = isNeg ? g.substring(1).trim() : g;
            if (effective.isEmpty()) {
                continue;
            }
            matchers.add(FileSystems.getDefault().getPathMatcher("glob:" + effective));
            if (effective.startsWith("**/") && effective.length() > 3) {
                matchers.add(FileSystems.getDefault().getPathMatcher("glob:" + effective.substring(3)));
            }
        }
        return matchers;
    }

    static boolean matchesFilters(Path file,
                                  Path searchBase,
                                  List<PathMatcher> includeMatchers,
                                  List<PathMatcher> excludeGlobMatchers,
                                  Set<String> allowedExtensions) {
        Path fileName = file.getFileName();
        if (fileName == null) {
            return false;
        }
        String nameStr = fileName.toString();
        if (allowedExtensions != null) {
            String lower = nameStr.toLowerCase(Locale.ROOT);
            int dot = lower.lastIndexOf('.');
            String ext = dot >= 0 ? lower.substring(dot + 1) : "";
            if (!allowedExtensions.contains(ext)) {
                return false;
            }
        }
        Path rel = file.startsWith(searchBase) && !file.equals(searchBase)
                ? searchBase.relativize(file)
                : fileName;
        if (excludeGlobMatchers != null && !excludeGlobMatchers.isEmpty()) {
            for (PathMatcher matcher : excludeGlobMatchers) {
                if (matcher.matches(fileName) || matcher.matches(rel)) {
                    return false;
                }
            }
        }
        if (includeMatchers != null && !includeMatchers.isEmpty()) {
            boolean matched = false;
            for (PathMatcher matcher : includeMatchers) {
                if (matcher.matches(fileName) || matcher.matches(rel)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                return false;
            }
        }
        return true;
    }

    static boolean matchesGlobCandidate(Path candidate,
                                        Path searchBase,
                                        Path workspaceRoot,
                                        RipgrepSearchEngine.GlobRequest request) {
        if (request.getCustomPathMatcher() != null) {
            return request.getCustomPathMatcher().test(candidate);
        }
        String rawPattern = request.getPattern();
        String matcherSyntax = rawPattern.startsWith("glob:") || rawPattern.startsWith("regex:")
                ? rawPattern
                : "glob:" + rawPattern;
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher(matcherSyntax);
        PathMatcher zeroDirMatcher = null;
        if (matcherSyntax.startsWith("glob:**/")) {
            String withoutLeadingDoubleStar = matcherSyntax.substring("glob:**/".length());
            if (!withoutLeadingDoubleStar.isEmpty()) {
                zeroDirMatcher = FileSystems.getDefault().getPathMatcher("glob:" + withoutLeadingDoubleStar);
            }
        }
        if (candidate.startsWith(searchBase)) {
            Path rel = searchBase.relativize(candidate);
            if (matchesEither(matcher, zeroDirMatcher, rel)) {
                return true;
            }
        }
        if (workspaceRoot != null && candidate.startsWith(workspaceRoot)) {
            Path rel = workspaceRoot.relativize(candidate);
            if (matchesEither(matcher, zeroDirMatcher, rel)) {
                return true;
            }
        }
        Path fileName = candidate.getFileName();
        return fileName != null && candidate.equals(searchBase) && matchesEither(matcher, zeroDirMatcher, fileName);
    }

    private static boolean matchesEither(PathMatcher primary, PathMatcher secondary, Path candidate) {
        return primary.matches(candidate) || (secondary != null && secondary.matches(candidate));
    }

    static boolean isExcludedPath(Path candidate,
                                  Path workspaceRoot,
                                  List<String> excludedPatterns,
                                  RipgrepSearchEngine.PathPredicate customExcludePredicate) {
        if (customExcludePredicate != null && customExcludePredicate.test(candidate)) {
            return true;
        }
        if (excludedPatterns == null || excludedPatterns.isEmpty() || candidate == null) {
            return false;
        }
        Path normalized = candidate.toAbsolutePath().normalize();
        Path rel = (workspaceRoot != null && normalized.startsWith(workspaceRoot) && !normalized.equals(workspaceRoot))
                ? workspaceRoot.relativize(normalized)
                : normalized.getFileName();
        if (rel == null) {
            return false;
        }
        String relForward = toForwardSlash(rel.toString());
        for (Path segment : rel) {
            if (excludedPatterns.contains(segment.toString())) {
                return true;
            }
        }
        for (String pattern : excludedPatterns) {
            if (!isBlank(pattern) && (pattern.contains("*") || pattern.contains("?"))) {
                PathMatcher m = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
                if (m.matches(rel) || m.matches(FileSystems.getDefault().getPath(relForward))) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean isCustomExcluded(Path resolvedFile, RipgrepSearchEngine.PathPredicate predicate) {
        return resolvedFile != null && predicate != null && predicate.test(resolvedFile);
    }

    static Path resolveRgPath(Path workDir, Path searchBase, String rawFile) {
        if (isBlank(rawFile)) {
            return searchBase;
        }
        Path p = FileSystems.getDefault().getPath(rawFile);
        if (p.isAbsolute()) {
            return p.toAbsolutePath().normalize();
        }
        if (workDir != null) {
            return workDir.resolve(p).toAbsolutePath().normalize();
        }
        return searchBase.resolve(p).toAbsolutePath().normalize();
    }

    static String extractRgText(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return "";
        }
        if (node.has("text")) {
            return node.path("text").asText("");
        }
        if (node.has("bytes")) {
            return "[binary]";
        }
        return node.asText("");
    }

    @SuppressWarnings("unchecked")
    static void appendContextLine(Map<String, Object> match, String key, String line) {
        Object existing = match.get(key);
        List<String> list;
        if (existing instanceof List) {
            list = (List<String>) existing;
        } else {
            list = new ArrayList<String>();
            match.put(key, list);
        }
        list.add(line);
    }

    static String stripLineEnding(String s) {
        if (s == null) {
            return "";
        }
        int end = s.length();
        while (end > 0 && (s.charAt(end - 1) == '\n' || s.charAt(end - 1) == '\r')) {
            end--;
        }
        return end == s.length() ? s : s.substring(0, end);
    }

    static String truncateLine(String line, int maxLineLength) {
        if (line == null) {
            return "";
        }
        if (maxLineLength > 0 && line.length() > maxLineLength) {
            return line.substring(0, maxLineLength) + "...";
        }
        return line;
    }

    static int[] computeLineStarts(String content) {
        List<Integer> starts = new ArrayList<Integer>();
        starts.add(Integer.valueOf(0));
        for (int i = 0; i < content.length(); i++) {
            if (content.charAt(i) == '\n') {
                starts.add(Integer.valueOf(i + 1));
            }
        }
        int[] arr = new int[starts.size()];
        for (int i = 0; i < starts.size(); i++) {
            arr[i] = starts.get(i).intValue();
        }
        return arr;
    }

    static int offsetToLineNumber(int[] lineStarts, int offset) {
        int lo = 0;
        int hi = lineStarts.length - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lineStarts[mid] <= offset) {
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return Math.max(1, hi + 1);
    }

    static Path normalizeOrFallback(Path workspaceRoot, Path searchBase) {
        if (workspaceRoot != null) {
            return workspaceRoot.toAbsolutePath().normalize();
        }
        Path base = searchBase.toAbsolutePath().normalize();
        return Files.isDirectory(base) ? base : base.getParent();
    }

    static String toRelativeForwardSlash(Path path, Path workspaceRoot) {
        if (path == null) {
            return "";
        }
        Path normalized = path.toAbsolutePath().normalize();
        if (workspaceRoot != null && normalized.startsWith(workspaceRoot)) {
            if (normalized.equals(workspaceRoot)) {
                return ".";
            }
            return toForwardSlash(workspaceRoot.relativize(normalized).toString());
        }
        return toForwardSlash(normalized.toString());
    }

    static String toForwardSlash(String s) {
        return s == null ? "" : s.replace('\\', '/');
    }

    static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    static Set<String> resolveTypeExtensions(String type) {
        if (isBlank(type)) {
            return null;
        }
        String key = type.trim().toLowerCase(Locale.ROOT);
        List<String> exts = TYPE_EXTENSIONS.get(key);
        if (exts != null) {
            return new HashSet<String>(exts);
        }
        return Collections.singleton(key);
    }

    private static Map<String, List<String>> buildTypeExtensions() {
        Map<String, List<String>> m = new HashMap<String, List<String>>();
        m.put("java", Collections.singletonList("java"));
        m.put("kt", Arrays.asList("kt", "kts"));
        m.put("kotlin", Arrays.asList("kt", "kts"));
        m.put("scala", Arrays.asList("scala", "sc"));
        m.put("ts", Arrays.asList("ts", "tsx", "mts", "cts"));
        m.put("typescript", Arrays.asList("ts", "tsx", "mts", "cts"));
        m.put("js", Arrays.asList("js", "jsx", "mjs", "cjs"));
        m.put("javascript", Arrays.asList("js", "jsx", "mjs", "cjs"));
        m.put("py", Arrays.asList("py", "pyi"));
        m.put("python", Arrays.asList("py", "pyi"));
        m.put("rust", Collections.singletonList("rs"));
        m.put("rs", Collections.singletonList("rs"));
        m.put("go", Collections.singletonList("go"));
        m.put("c", Arrays.asList("c", "h"));
        m.put("cpp", Arrays.asList("cpp", "cc", "cxx", "hpp", "hh", "hxx", "c++", "h++"));
        m.put("cs", Collections.singletonList("cs"));
        m.put("csharp", Collections.singletonList("cs"));
        m.put("rb", Arrays.asList("rb", "rake", "gemspec"));
        m.put("ruby", Arrays.asList("rb", "rake", "gemspec"));
        m.put("php", Collections.singletonList("php"));
        m.put("swift", Collections.singletonList("swift"));
        m.put("md", Arrays.asList("md", "markdown", "mdx"));
        m.put("markdown", Arrays.asList("md", "markdown", "mdx"));
        m.put("json", Arrays.asList("json", "jsonc", "jsonl"));
        m.put("yaml", Arrays.asList("yaml", "yml"));
        m.put("yml", Arrays.asList("yaml", "yml"));
        m.put("xml", Arrays.asList("xml", "xsd", "xsl", "pom", "svg"));
        m.put("html", Arrays.asList("html", "htm"));
        m.put("css", Arrays.asList("css", "scss", "sass", "less"));
        m.put("sh", Arrays.asList("sh", "bash", "zsh"));
        m.put("sql", Collections.singletonList("sql"));
        m.put("toml", Collections.singletonList("toml"));
        m.put("txt", Collections.singletonList("txt"));
        return Collections.unmodifiableMap(m);
    }
}

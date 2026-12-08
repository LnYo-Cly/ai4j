package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TaskRecord;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts normalized POSIX write-surface path scopes from {@link TaskRecord} metadata
 * and prose fields ({@code plan}, {@code goal}, {@code title}) and detects overlapping
 * write surfaces across concurrent tasks.
 */
public final class WriteSurfaceConflictDetector {

    private static final List<String> METADATA_SCOPE_KEYS = Collections.unmodifiableList(Arrays.asList(
            "writeScopes",
            "writeSurfaces",
            "surfaces",
            "files"
    ));

    private static final Pattern URL_PATTERN = Pattern.compile(
            "(?i)(?:https?|file|ftp|ftps|ssh|ws|wss)://[A-Za-z0-9._~:/?#\\[\\]@!$&*+=%-]+|mailto:[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+");

    private static final Pattern BACKTICK_PATTERN = Pattern.compile("`([^`\\r\\n]+)`");

    private static final String SEG = "(?:[A-Za-z0-9_-][A-Za-z0-9_.-]*|\\.[A-Za-z0-9_-][A-Za-z0-9_.-]*)";

    private static final Pattern RELATIVE_PATH_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_./\\\\-])((?:\\./)?" + SEG + "(?:[/\\\\]" + SEG + ")+[/\\\\]?|(?:\\./)?" + SEG + "[/\\\\])(?![A-Za-z0-9_/-])");

    private static final Pattern NUMERIC_OR_VERSION_PATTERN = Pattern.compile("^\\d+(?:\\.\\d+)*$");

    private static final Set<String> KNOWN_FILE_EXTENSIONS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "java", "kt", "kts", "scala", "groovy", "gradle",
            "ts", "tsx", "js", "jsx", "mjs", "cjs", "vue", "svelte",
            "json", "xml", "yml", "yaml", "toml", "properties", "ini", "cfg", "conf",
            "md", "markdown", "txt", "adoc", "rst",
            "sql", "proto", "graphql", "gql",
            "css", "scss", "sass", "less", "html", "htm", "svg",
            "sh", "bash", "zsh", "bat", "cmd", "ps1",
            "py", "go", "rs", "c", "cc", "cpp", "h", "hpp", "cs", "rb", "php", "swift",
            "lock", "env"
    )));

    private static final Set<String> NON_PATH_PAIRS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "and/or", "or/and", "yes/no", "true/false", "on/off", "n/a",
            "ci/cd", "ui/ux", "i/o", "a/b", "tcp/ip", "http/https",
            "read/write", "in/out", "input/output", "get/set", "pass/fail",
            "zh-cn/en", "en/zh-cn", "client/server", "request/response",
            "start/stop", "open/close", "push/pull", "min/max", "old/new",
            "left/right", "ok/error", "success/failure", "add/remove",
            "create/update", "sync/async", "dark/light", "light/dark",
            "hub/edge", "cpu/gpu", "linux/windows", "macos/windows",
            "java/ts", "ts/tsx"
    )));

    private WriteSurfaceConflictDetector() {
    }

    /**
     * Extracts normalized POSIX write-surface paths from {@code task.getMetadata()}
     * and backticked / explicit slash-containing relative paths in {@code plan}, {@code goal}, and {@code title}.
     */
    public static Set<String> extractWriteScopes(TaskRecord task) {
        if (task == null) {
            return Collections.<String>emptySet();
        }
        Set<String> scopes = new LinkedHashSet<String>();
        extractFromMetadata(task.getMetadata(), scopes);
        extractFromText(task.getPlan(), scopes);
        extractFromText(task.getGoal(), scopes);
        extractFromText(task.getTitle(), scopes);
        return scopes;
    }

    /**
     * Returns {@code true} if {@code scopeA} and {@code scopeB} refer to the same path
     * or one is a directory prefix of the other.
     */
    public static boolean scopesOverlap(String scopeA, String scopeB) {
        String a = normalizePath(scopeA);
        String b = normalizePath(scopeB);
        if (a == null || b == null) {
            return false;
        }
        String la = a.toLowerCase(Locale.ROOT);
        String lb = b.toLowerCase(Locale.ROOT);
        return la.equals(lb) || la.startsWith(lb + "/") || lb.startsWith(la + "/");
    }

    /**
     * Returns {@code true} if two distinct tasks have at least one overlapping write scope.
     * Tasks with the same non-empty {@code taskId} are ignored.
     */
    public static boolean tasksOverlap(TaskRecord a, TaskRecord b) {
        if (a == null || b == null || a == b) {
            return false;
        }
        String idA = HarnessSupport.trimToNull(a.getTaskId());
        String idB = HarnessSupport.trimToNull(b.getTaskId());
        if (idA != null && idA.equals(idB)) {
            return false;
        }
        Set<String> scopesA = extractWriteScopes(a);
        if (scopesA.isEmpty()) {
            return false;
        }
        Set<String> scopesB = extractWriteScopes(b);
        return scopesSetOverlap(scopesA, scopesB);
    }

    /**
     * Returns a sorted list of distinct {@code taskId}s in {@code inFlightTasks} whose write scopes
     * overlap with {@code candidate} (excluding {@code candidate.getTaskId()}).
     */
    public static List<String> findOverlappingTaskIds(TaskRecord candidate, Collection<TaskRecord> inFlightTasks) {
        if (candidate == null || inFlightTasks == null || inFlightTasks.isEmpty()) {
            return Collections.<String>emptyList();
        }
        Set<String> candidateScopes = extractWriteScopes(candidate);
        if (candidateScopes.isEmpty()) {
            return Collections.<String>emptyList();
        }
        String candidateId = HarnessSupport.trimToNull(candidate.getTaskId());
        Set<String> overlapping = new TreeSet<String>();
        for (TaskRecord inFlight : inFlightTasks) {
            if (inFlight == null || inFlight == candidate) {
                continue;
            }
            String otherId = HarnessSupport.trimToNull(inFlight.getTaskId());
            if (candidateId != null && candidateId.equals(otherId)) {
                continue;
            }
            if (scopesSetOverlap(candidateScopes, extractWriteScopes(inFlight)) && otherId != null) {
                overlapping.add(otherId);
            }
        }
        return new ArrayList<String>(overlapping);
    }

    /**
     * Returns {@code true} if {@code candidate} overlaps on any write scope with any distinct task in {@code inFlightTasks}.
     */
    public static boolean hasWriteSurfaceConflict(TaskRecord candidate, Collection<TaskRecord> inFlightTasks) {
        if (candidate == null || inFlightTasks == null || inFlightTasks.isEmpty()) {
            return false;
        }
        Set<String> candidateScopes = extractWriteScopes(candidate);
        if (candidateScopes.isEmpty()) {
            return false;
        }
        String candidateId = HarnessSupport.trimToNull(candidate.getTaskId());
        for (TaskRecord inFlight : inFlightTasks) {
            if (inFlight == null || inFlight == candidate) {
                continue;
            }
            String otherId = HarnessSupport.trimToNull(inFlight.getTaskId());
            if (candidateId != null && candidateId.equals(otherId)) {
                continue;
            }
            if (scopesSetOverlap(candidateScopes, extractWriteScopes(inFlight))) {
                return true;
            }
        }
        return false;
    }

    private static boolean scopesSetOverlap(Set<String> left, Set<String> right) {
        if (left == null || left.isEmpty() || right == null || right.isEmpty()) {
            return false;
        }
        for (String a : left) {
            for (String b : right) {
                if (scopesOverlap(a, b)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void extractFromMetadata(Map<String, Object> metadata, Set<String> out) {
        if (metadata == null || metadata.isEmpty()) {
            return;
        }
        for (String key : METADATA_SCOPE_KEYS) {
            Object raw = metadata.get(key);
            if (raw == null) {
                continue;
            }
            if (raw instanceof Collection) {
                for (Object item : (Collection<?>) raw) {
                    if (item != null) {
                        addNormalized(String.valueOf(item), out);
                    }
                }
            } else if (raw instanceof Object[]) {
                for (Object item : (Object[]) raw) {
                    if (item != null) {
                        addNormalized(String.valueOf(item), out);
                    }
                }
            } else if (raw instanceof String) {
                String[] parts = ((String) raw).split("[,;\\r\\n]+");
                for (String part : parts) {
                    addNormalized(part, out);
                }
            }
        }
    }

    private static void extractFromText(String text, Set<String> out) {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        String sanitized = URL_PATTERN.matcher(text).replaceAll(" ");

        Matcher backtickMatcher = BACKTICK_PATTERN.matcher(sanitized);
        while (backtickMatcher.find()) {
            String token = backtickMatcher.group(1);
            if (isBacktickPathCandidate(token)) {
                addNormalized(stripTrailingSentenceDot(token.trim()), out);
            }
        }

        Matcher relPathMatcher = RELATIVE_PATH_PATTERN.matcher(sanitized);
        while (relPathMatcher.find()) {
            String token = relPathMatcher.group(1);
            if (isRelativePathCandidate(token)) {
                addNormalized(stripTrailingSentenceDot(token.trim()), out);
            }
        }
    }

    private static boolean isBacktickPathCandidate(String raw) {
        if (raw == null) {
            return false;
        }
        String token = raw.trim();
        if (token.isEmpty() || containsDisallowedPathChars(token)) {
            return false;
        }
        if (token.startsWith("/") || token.startsWith("\\")) {
            return false;
        }
        String cleaned = stripTrailingSentenceDot(token);
        if (cleaned.isEmpty()) {
            return false;
        }
        boolean hasSep = cleaned.indexOf('/') >= 0 || cleaned.indexOf('\\') >= 0;
        if (hasSep) {
            return isRelativePathCandidate(cleaned);
        }
        return hasKnownFileExtension(cleaned);
    }

    private static boolean isRelativePathCandidate(String raw) {
        if (raw == null) {
            return false;
        }
        String token = stripTrailingSentenceDot(raw.trim());
        if (token.isEmpty() || containsDisallowedPathChars(token)) {
            return false;
        }
        if (token.startsWith("/") || token.startsWith("\\")) {
            return false;
        }
        String posix = token.replace('\\', '/');
        while (posix.startsWith("./")) {
            posix = posix.substring(2);
        }
        boolean hadTrailingSlash = posix.endsWith("/");
        while (posix.endsWith("/") && posix.length() > 1) {
            posix = posix.substring(0, posix.length() - 1);
        }
        if (posix.isEmpty() || ".".equals(posix) || "..".equals(posix)) {
            return false;
        }
        String lower = posix.toLowerCase(Locale.ROOT);
        if (NON_PATH_PAIRS.contains(lower)) {
            return false;
        }
        String[] segments = posix.split("/");
        if (segments.length == 1) {
            return hadTrailingSlash && !NUMERIC_OR_VERSION_PATTERN.matcher(segments[0]).matches()
                    && segments[0].length() >= 2;
        }
        boolean allNumeric = true;
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                return false;
            }
            if (!NUMERIC_OR_VERSION_PATTERN.matcher(seg).matches()) {
                allNumeric = false;
            }
        }
        if (allNumeric) {
            return false;
        }
        String last = segments[segments.length - 1];
        if (segments.length == 2 && !hadTrailingSlash) {
            if (NUMERIC_OR_VERSION_PATTERN.matcher(last).matches()) {
                return false;
            }
            if (!hasKnownFileExtension(last) && segments[0].length() == 1 && last.length() == 1) {
                return false;
            }
        }
        return true;
    }

    private static boolean containsDisallowedPathChars(String token) {
        if (token.contains("://")) {
            return true;
        }
        for (int i = 0; i < token.length(); i++) {
            char ch = token.charAt(i);
            if (Character.isWhitespace(ch) || ch == '(' || ch == ')' || ch == '{' || ch == '}'
                    || ch == '<' || ch == '>' || ch == '*' || ch == '?' || ch == '=' || ch == '$' || ch == '|') {
                return true;
            }
        }
        return false;
    }

    private static boolean hasKnownFileExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot <= 0 || dot >= filename.length() - 1) {
            return false;
        }
        String ext = filename.substring(dot + 1);
        return KNOWN_FILE_EXTENSIONS.contains(ext.toLowerCase(Locale.ROOT));
    }

    private static String stripTrailingSentenceDot(String token) {
        String s = token;
        while (s.endsWith(".") && !s.endsWith("/.") && !s.endsWith("\\.") && !s.endsWith("..")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static void addNormalized(String raw, Set<String> out) {
        String normalized = normalizePath(raw);
        if (normalized != null) {
            out.add(normalized);
        }
    }

    static String normalizePath(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://")
                || lower.startsWith("https://")
                || lower.startsWith("file://")
                || lower.startsWith("ftp://")
                || lower.startsWith("ftps://")
                || lower.startsWith("ssh://")
                || lower.startsWith("ws://")
                || lower.startsWith("wss://")
                || lower.startsWith("mailto:")
                || value.contains("://")) {
            return null;
        }
        value = value.replace('\\', '/');
        while (value.contains("//")) {
            value = value.replace("//", "/");
        }
        while (value.startsWith("./")) {
            value = value.substring(2);
        }
        while (value.endsWith("/") && value.length() > 1) {
            value = value.substring(0, value.length() - 1);
        }
        value = value.trim();
        if (value.isEmpty() || ".".equals(value) || "..".equals(value) || "/".equals(value)) {
            return null;
        }
        return value;
    }
}

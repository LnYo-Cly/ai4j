package io.github.lnyocly.ai4j.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared Ripgrep-powered search engine for {@code grep} and {@code glob} tools across
 * {@code ai4j}, {@code ai4j-agent}, {@code ai4j-coding}, and {@code ai4j-cli}.
 *
 * <p>Uses native {@code rg --json} / {@code rg --files} via direct {@link ProcessBuilder}
 * argument arrays (no shell interpolation) whenever an {@code rg} binary is resolved by
 * {@link RipgrepBinaryResolver}, and falls back transparently to {@link RipgrepJavaFallbackRunner}.</p>
 */
public final class RipgrepSearchEngine {

    public static final String ENGINE_RIPGREP = "ripgrep";
    public static final String ENGINE_JAVA_FALLBACK = "java-fallback";

    public static final String OUTPUT_CONTENT = "content";
    public static final String OUTPUT_FILES_WITH_MATCHES = "files_with_matches";
    public static final String OUTPUT_COUNT = "count";

    public static final int DEFAULT_GREP_MAX_RESULTS = 100;
    public static final int DEFAULT_GLOB_MAX_RESULTS = 1000;
    public static final int DEFAULT_MAX_LINE_LENGTH = 500;
    public static final long DEFAULT_TIMEOUT_MS = 30000L;

    public static final List<String> DEFAULT_EXCLUDED_PATTERNS = Collections.unmodifiableList(Arrays.asList(
            ".git", ".ai4j", ".harness", ".worktrees",
            "target", "node_modules", ".idea", ".tmp", "dist", "build"
    ));

    private RipgrepSearchEngine() {
    }

    public interface PathPredicate {
        boolean test(Path path);
    }

    public static final class GrepRequest {
        private final Path workspaceRoot;
        private final Path searchBase;
        private final String pattern;
        private final String glob;
        private final String type;
        private final String outputMode;
        private final int beforeContext;
        private final int afterContext;
        private final boolean caseInsensitive;
        private final boolean fixedStrings;
        private final boolean multiline;
        private final int maxResults;
        private final int maxLineLength;
        private final long timeoutMs;
        private final boolean respectGitIgnore;
        private final List<String> excludedPatterns;
        private final PathPredicate customExcludePredicate;
        private final Path rgBinaryOverride;
        private final boolean forceJavaFallback;

        private GrepRequest(Builder b) {
            this.workspaceRoot = b.workspaceRoot;
            this.searchBase = b.searchBase;
            this.pattern = b.pattern;
            this.glob = b.glob;
            this.type = b.type;
            this.outputMode = RipgrepSearchSupport.normalizeOutputMode(b.outputMode);
            this.beforeContext = Math.max(0, b.beforeContext);
            this.afterContext = Math.max(0, b.afterContext);
            this.caseInsensitive = b.caseInsensitive;
            this.fixedStrings = b.fixedStrings;
            this.multiline = b.multiline;
            this.maxResults = b.maxResults <= 0 ? DEFAULT_GREP_MAX_RESULTS : b.maxResults;
            this.maxLineLength = b.maxLineLength <= 0 ? DEFAULT_MAX_LINE_LENGTH : b.maxLineLength;
            this.timeoutMs = b.timeoutMs <= 0L ? DEFAULT_TIMEOUT_MS : b.timeoutMs;
            this.respectGitIgnore = b.respectGitIgnore;
            this.excludedPatterns = b.excludedPatterns == null
                    ? DEFAULT_EXCLUDED_PATTERNS
                    : Collections.unmodifiableList(new ArrayList<String>(b.excludedPatterns));
            this.customExcludePredicate = b.customExcludePredicate;
            this.rgBinaryOverride = b.rgBinaryOverride;
            this.forceJavaFallback = b.forceJavaFallback;
        }

        public static Builder builder() {
            return new Builder();
        }

        Path getWorkspaceRoot() {
            return workspaceRoot;
        }

        Path getSearchBase() {
            return searchBase;
        }

        String getPattern() {
            return pattern;
        }

        String getGlob() {
            return glob;
        }

        String getType() {
            return type;
        }

        String getOutputMode() {
            return outputMode;
        }

        int getBeforeContext() {
            return beforeContext;
        }

        int getAfterContext() {
            return afterContext;
        }

        boolean isCaseInsensitive() {
            return caseInsensitive;
        }

        boolean isFixedStrings() {
            return fixedStrings;
        }

        boolean isMultiline() {
            return multiline;
        }

        int getMaxResults() {
            return maxResults;
        }

        int getMaxLineLength() {
            return maxLineLength;
        }

        long getTimeoutMs() {
            return timeoutMs;
        }

        boolean isRespectGitIgnore() {
            return respectGitIgnore;
        }

        List<String> getExcludedPatterns() {
            return excludedPatterns;
        }

        PathPredicate getCustomExcludePredicate() {
            return customExcludePredicate;
        }

        Path getRgBinaryOverride() {
            return rgBinaryOverride;
        }

        boolean isForceJavaFallback() {
            return forceJavaFallback;
        }

        public static final class Builder {
            private Path workspaceRoot;
            private Path searchBase;
            private String pattern;
            private String glob;
            private String type;
            private String outputMode = OUTPUT_CONTENT;
            private int beforeContext;
            private int afterContext;
            private boolean caseInsensitive;
            private boolean fixedStrings;
            private boolean multiline;
            private int maxResults = DEFAULT_GREP_MAX_RESULTS;
            private int maxLineLength = DEFAULT_MAX_LINE_LENGTH;
            private long timeoutMs = DEFAULT_TIMEOUT_MS;
            private boolean respectGitIgnore = true;
            private List<String> excludedPatterns;
            private PathPredicate customExcludePredicate;
            private Path rgBinaryOverride;
            private boolean forceJavaFallback;

            public Builder workspaceRoot(Path workspaceRoot) {
                this.workspaceRoot = workspaceRoot;
                return this;
            }

            public Builder searchBase(Path searchBase) {
                this.searchBase = searchBase;
                return this;
            }

            public Builder pattern(String pattern) {
                this.pattern = pattern;
                return this;
            }

            public Builder glob(String glob) {
                this.glob = glob;
                return this;
            }

            public Builder type(String type) {
                this.type = type;
                return this;
            }

            public Builder outputMode(String outputMode) {
                this.outputMode = outputMode;
                return this;
            }

            public Builder context(int context) {
                if (context > 0) {
                    this.beforeContext = context;
                    this.afterContext = context;
                }
                return this;
            }

            public Builder beforeContext(int beforeContext) {
                this.beforeContext = beforeContext;
                return this;
            }

            public Builder afterContext(int afterContext) {
                this.afterContext = afterContext;
                return this;
            }

            public Builder caseInsensitive(boolean caseInsensitive) {
                this.caseInsensitive = caseInsensitive;
                return this;
            }

            public Builder fixedStrings(boolean fixedStrings) {
                this.fixedStrings = fixedStrings;
                return this;
            }

            public Builder multiline(boolean multiline) {
                this.multiline = multiline;
                return this;
            }

            public Builder maxResults(int maxResults) {
                this.maxResults = maxResults;
                return this;
            }

            public Builder maxLineLength(int maxLineLength) {
                this.maxLineLength = maxLineLength;
                return this;
            }

            public Builder timeoutMs(long timeoutMs) {
                this.timeoutMs = timeoutMs;
                return this;
            }

            public Builder respectGitIgnore(boolean respectGitIgnore) {
                this.respectGitIgnore = respectGitIgnore;
                return this;
            }

            public Builder excludedPatterns(List<String> excludedPatterns) {
                this.excludedPatterns = excludedPatterns;
                return this;
            }

            public Builder customExcludePredicate(PathPredicate customExcludePredicate) {
                this.customExcludePredicate = customExcludePredicate;
                return this;
            }

            public Builder rgBinaryOverride(Path rgBinaryOverride) {
                this.rgBinaryOverride = rgBinaryOverride;
                return this;
            }

            public Builder forceJavaFallback(boolean forceJavaFallback) {
                this.forceJavaFallback = forceJavaFallback;
                return this;
            }

            public GrepRequest build() {
                return new GrepRequest(this);
            }
        }
    }

    public static final class GrepResult {
        private final String engine;
        private final String outputMode;
        private final List<Map<String, Object>> matches;
        private final List<String> files;
        private final int filesSearched;
        private final int filesMatched;
        private final int totalMatches;
        private final boolean truncated;

        public GrepResult(String engine,
                          String outputMode,
                          List<Map<String, Object>> matches,
                          List<String> files,
                          int filesSearched,
                          int filesMatched,
                          int totalMatches,
                          boolean truncated) {
            this.engine = engine;
            this.outputMode = outputMode;
            this.matches = matches == null ? Collections.<Map<String, Object>>emptyList() : matches;
            this.files = files == null ? Collections.<String>emptyList() : files;
            this.filesSearched = filesSearched;
            this.filesMatched = filesMatched;
            this.totalMatches = totalMatches;
            this.truncated = truncated;
        }

        public String getEngine() {
            return engine;
        }

        public String getOutputMode() {
            return outputMode;
        }

        public List<Map<String, Object>> getMatches() {
            return matches;
        }

        public List<String> getFiles() {
            return files;
        }

        public int getFilesSearched() {
            return filesSearched;
        }

        public int getFilesMatched() {
            return filesMatched;
        }

        public int getTotalMatches() {
            return totalMatches;
        }

        public boolean isTruncated() {
            return truncated;
        }

        public Map<String, Object> toResponseMap(String pattern, String pathArg) {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("pattern", pattern);
            map.put("path", pathArg);
            map.put("engine", engine);
            map.put("outputMode", outputMode);
            if (OUTPUT_FILES_WITH_MATCHES.equals(outputMode)) {
                map.put("files", files);
            } else {
                map.put("matches", matches);
            }
            map.put("filesSearched", Integer.valueOf(filesSearched));
            map.put("filesMatched", Integer.valueOf(filesMatched));
            map.put("totalMatches", Integer.valueOf(totalMatches));
            map.put("truncated", Boolean.valueOf(truncated));
            return map;
        }
    }

    public static final class GlobRequest {
        private final Path workspaceRoot;
        private final Path searchBase;
        private final String pattern;
        private final int maxResults;
        private final long timeoutMs;
        private final boolean respectGitIgnore;
        private final List<String> excludedPatterns;
        private final PathPredicate customExcludePredicate;
        private final PathPredicate customPathMatcher;
        private final Path rgBinaryOverride;
        private final boolean forceJavaFallback;

        private GlobRequest(Builder b) {
            this.workspaceRoot = b.workspaceRoot;
            this.searchBase = b.searchBase;
            this.pattern = b.pattern;
            this.maxResults = b.maxResults <= 0 ? DEFAULT_GLOB_MAX_RESULTS : b.maxResults;
            this.timeoutMs = b.timeoutMs <= 0L ? DEFAULT_TIMEOUT_MS : b.timeoutMs;
            this.respectGitIgnore = b.respectGitIgnore;
            this.excludedPatterns = b.excludedPatterns == null
                    ? DEFAULT_EXCLUDED_PATTERNS
                    : Collections.unmodifiableList(new ArrayList<String>(b.excludedPatterns));
            this.customExcludePredicate = b.customExcludePredicate;
            this.customPathMatcher = b.customPathMatcher;
            this.rgBinaryOverride = b.rgBinaryOverride;
            this.forceJavaFallback = b.forceJavaFallback;
        }

        public static Builder builder() {
            return new Builder();
        }

        Path getWorkspaceRoot() {
            return workspaceRoot;
        }

        Path getSearchBase() {
            return searchBase;
        }

        String getPattern() {
            return pattern;
        }

        int getMaxResults() {
            return maxResults;
        }

        long getTimeoutMs() {
            return timeoutMs;
        }

        boolean isRespectGitIgnore() {
            return respectGitIgnore;
        }

        List<String> getExcludedPatterns() {
            return excludedPatterns;
        }

        PathPredicate getCustomExcludePredicate() {
            return customExcludePredicate;
        }

        PathPredicate getCustomPathMatcher() {
            return customPathMatcher;
        }

        Path getRgBinaryOverride() {
            return rgBinaryOverride;
        }

        boolean isForceJavaFallback() {
            return forceJavaFallback;
        }

        public static final class Builder {
            private Path workspaceRoot;
            private Path searchBase;
            private String pattern;
            private int maxResults = DEFAULT_GLOB_MAX_RESULTS;
            private long timeoutMs = DEFAULT_TIMEOUT_MS;
            private boolean respectGitIgnore = true;
            private List<String> excludedPatterns;
            private PathPredicate customExcludePredicate;
            private PathPredicate customPathMatcher;
            private Path rgBinaryOverride;
            private boolean forceJavaFallback;

            public Builder workspaceRoot(Path workspaceRoot) {
                this.workspaceRoot = workspaceRoot;
                return this;
            }

            public Builder searchBase(Path searchBase) {
                this.searchBase = searchBase;
                return this;
            }

            public Builder pattern(String pattern) {
                this.pattern = pattern;
                return this;
            }

            public Builder maxResults(int maxResults) {
                this.maxResults = maxResults;
                return this;
            }

            public Builder timeoutMs(long timeoutMs) {
                this.timeoutMs = timeoutMs;
                return this;
            }

            public Builder respectGitIgnore(boolean respectGitIgnore) {
                this.respectGitIgnore = respectGitIgnore;
                return this;
            }

            public Builder excludedPatterns(List<String> excludedPatterns) {
                this.excludedPatterns = excludedPatterns;
                return this;
            }

            public Builder customExcludePredicate(PathPredicate customExcludePredicate) {
                this.customExcludePredicate = customExcludePredicate;
                return this;
            }

            public Builder customPathMatcher(PathPredicate customPathMatcher) {
                this.customPathMatcher = customPathMatcher;
                return this;
            }

            public Builder rgBinaryOverride(Path rgBinaryOverride) {
                this.rgBinaryOverride = rgBinaryOverride;
                return this;
            }

            public Builder forceJavaFallback(boolean forceJavaFallback) {
                this.forceJavaFallback = forceJavaFallback;
                return this;
            }

            public GlobRequest build() {
                return new GlobRequest(this);
            }
        }
    }

    public static final class GlobResult {
        private final String engine;
        private final List<String> matches;
        private final boolean truncated;

        public GlobResult(String engine, List<String> matches, boolean truncated) {
            this.engine = engine;
            this.matches = matches == null ? Collections.<String>emptyList() : matches;
            this.truncated = truncated;
        }

        public String getEngine() {
            return engine;
        }

        public List<String> getMatches() {
            return matches;
        }

        public boolean isTruncated() {
            return truncated;
        }

        public Map<String, Object> toResponseMap(String pattern, String pathArg) {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("pattern", pattern);
            map.put("path", pathArg);
            map.put("engine", engine);
            map.put("matches", matches);
            map.put("count", Integer.valueOf(matches.size()));
            map.put("truncated", Boolean.valueOf(truncated));
            return map;
        }
    }

    public static GrepResult grep(GrepRequest request) throws IOException {
        if (request == null || RipgrepSearchSupport.isBlank(request.pattern)) {
            throw new IllegalArgumentException("pattern is required");
        }
        if (request.searchBase == null || !Files.exists(request.searchBase)) {
            throw new IllegalArgumentException("Path does not exist: " + request.searchBase);
        }
        if (!request.forceJavaFallback) {
            RipgrepBinaryResolver.Resolution resolution = RipgrepBinaryResolver.resolve(request.rgBinaryOverride);
            if (resolution.isAvailable()) {
                return RipgrepNativeRunner.grep(request, resolution.getBinaryPath());
            }
        }
        return RipgrepJavaFallbackRunner.grep(request);
    }

    public static GlobResult glob(GlobRequest request) throws IOException {
        if (request == null || RipgrepSearchSupport.isBlank(request.pattern)) {
            throw new IllegalArgumentException("pattern is required");
        }
        if (request.searchBase == null || !Files.exists(request.searchBase)) {
            throw new IllegalArgumentException("Path does not exist: " + request.searchBase);
        }
        if (Files.isRegularFile(request.searchBase)) {
            return RipgrepJavaFallbackRunner.globSingleFile(request);
        }
        if (!request.forceJavaFallback) {
            RipgrepBinaryResolver.Resolution resolution = RipgrepBinaryResolver.resolve(request.rgBinaryOverride);
            if (resolution.isAvailable()) {
                return RipgrepNativeRunner.glob(request, resolution.getBinaryPath());
            }
        }
        return RipgrepJavaFallbackRunner.glob(request);
    }

    static boolean isBinaryFile(Path file) throws IOException {
        return RipgrepSearchSupport.isBinaryFile(file);
    }

    static String normalizeOutputMode(String raw) {
        return RipgrepSearchSupport.normalizeOutputMode(raw);
    }

    static String truncateLine(String line, int maxLineLength) {
        return RipgrepSearchSupport.truncateLine(line, maxLineLength);
    }
}

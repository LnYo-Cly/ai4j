package io.github.lnyocly.ai4j.harness;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Section-aware, polyglot declared write-surface extractor implementing RFC #4998
 * and its three production guardrails:
 * <ol>
 *   <li>Prioritize {@code ## Execution Surface} (and {@code ## Implementation Plan}),
 *       explicitly skipping {@code ## Required Reading}, {@code ## Constraints}, and
 *       {@code ## Evidence Protocol} to prevent read-only false positives.</li>
 *   <li>Strip/skip deny-list and forbidden clauses ({@code 禁区}, {@code 严禁修改},
 *       {@code Forbidden}, {@code Do not modify}, {@code Prohibited}, etc.) even inside
 *       {@code ## Execution Surface}.</li>
 *   <li>Normalize directory/glob scopes ({@code foo/bar/**}, {@code foo/bar/*}, {@code foo/bar/})
 *       into canonical directory prefixes ranked as {@code confidence="medium"}, while
 *       deprioritizing hotspot aggregator manifests ({@code pom.xml}, {@code package.json}, etc.)
 *       as {@code confidence="low"}.</li>
 * </ol>
 */
public final class DeclaredWriteSurfaceExtractor {

    public static final int MAX_DECLARED_WRITE_PATHS = 20;
    private static final int CACHE_MAX_ENTRIES = 512;
    private static final String EXTRACTOR_VERSION = "v1";

    private static final Pattern HEADING_PATTERN = Pattern.compile("^#{2,3}\\s+(.+?)\\s*$");
    private static final Pattern CODE_FILE_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_./:-])([A-Za-z0-9_.@-]+(?:/[A-Za-z0-9_.@-]+)+\\.(?:java|kt|kts|scala|groovy|xml|gradle|ts|tsx|js|mjs|cjs|jsx|vue|svelte|json|py|rs|go|c|cc|cpp|h|hpp|cs|rb|php|swift|sql|sh|ps1|css|scss|html|md|yaml|yml|toml|proto|graphql))(?![A-Za-z0-9_.-])");
    private static final Pattern ROOT_MANIFEST_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_./:-])(pom\\.xml|package\\.json|package-lock\\.json|pnpm-lock\\.yaml|bun\\.lock|build\\.gradle(?:\\.kts)?|Cargo\\.(?:toml|lock)|go\\.(?:mod|sum)|AGENTS\\.md|CLAUDE\\.md)(?![A-Za-z0-9_.-])");
    private static final Pattern DIR_GLOB_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_./:-])([A-Za-z0-9_.@-]+(?:/[A-Za-z0-9_.@-]+)+(?:/\\*\\*|/\\*|/))(?![A-Za-z0-9_.-])");
    private static final Pattern LATIN_TOKEN_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_-]{2,}");

    private static final Set<String> NON_CODE_PREFIXES = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "http://", "https://", "harness/", ".harness/", "tasks/", "decisions/", "facts/", "artifacts/"
    )));

    private static final Set<String> HOTSPOT_BASENAMES = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "package.json", "package-lock.json", "pnpm-lock.yaml", "bun.lock",
            "pom.xml", "build.gradle", "build.gradle.kts",
            "cargo.toml", "cargo.lock", "go.mod", "go.sum",
            "agents.md", "claude.md", "index.ts", "index.js", "mod.rs"
    )));

    private static final List<String> FORBIDDEN_MARKERS = Collections.unmodifiableList(Arrays.asList(
            "禁区", "严禁修改", "禁止修改", "不可修改", "不得修改", "请勿修改", "不要修改",
            "forbidden", "prohibited", "do not modify", "do not edit", "must not touch",
            "out of scope", "read-only", "readonly", "never modify"
    ));

    private static final Set<String> STOP_WORDS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "fix", "add", "update", "change", "remove", "delete", "create", "make", "task", "work",
            "test", "tests", "impl", "implement", "refactor", "docs", "doc", "chore", "feat",
            "the", "and", "for", "with", "from", "into", "that", "this", "when", "only", "all",
            "new", "old", "support", "check", "verify", "run", "build", "use", "using"
    )));

    private static final Map<String, ExtractedSurface> CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, ExtractedSurface>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, ExtractedSurface> eldest) {
                    return size() > CACHE_MAX_ENTRIES;
                }
            });

    private DeclaredWriteSurfaceExtractor() {
    }

    public static final class ExtractedSurface {
        private final List<String> businessFiles;
        private final List<String> directoryPrefixes;
        private final List<String> hotspotFiles;

        public ExtractedSurface(List<String> businessFiles,
                                List<String> directoryPrefixes,
                                List<String> hotspotFiles) {
            this.businessFiles = Collections.unmodifiableList(new ArrayList<String>(businessFiles));
            this.directoryPrefixes = Collections.unmodifiableList(new ArrayList<String>(directoryPrefixes));
            this.hotspotFiles = Collections.unmodifiableList(new ArrayList<String>(hotspotFiles));
        }

        public List<String> getBusinessFiles() {
            return businessFiles;
        }

        public List<String> getDirectoryPrefixes() {
            return directoryPrefixes;
        }

        public List<String> getHotspotFiles() {
            return hotspotFiles;
        }

        public List<String> allDeclaredOrdered() {
            List<String> all = new ArrayList<String>(
                    businessFiles.size() + directoryPrefixes.size() + hotspotFiles.size());
            all.addAll(businessFiles);
            all.addAll(directoryPrefixes);
            all.addAll(hotspotFiles);
            return all;
        }

        public boolean isEmpty() {
            return businessFiles.isEmpty() && directoryPrefixes.isEmpty() && hotspotFiles.isEmpty();
        }
    }

    public static ExtractedSurface extractCached(String markdown) {
        return extractCached(markdown, MAX_DECLARED_WRITE_PATHS);
    }

    public static ExtractedSurface extractCached(String markdown, int maxFiles) {
        if (markdown == null || markdown.trim().isEmpty()) {
            return new ExtractedSurface(
                    Collections.<String>emptyList(),
                    Collections.<String>emptyList(),
                    Collections.<String>emptyList());
        }
        int cap = maxFiles <= 0 ? MAX_DECLARED_WRITE_PATHS : maxFiles;
        String key = sha256Hex(markdown) + ":" + EXTRACTOR_VERSION + ":" + cap;
        ExtractedSurface cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        ExtractedSurface computed = extract(markdown, cap);
        CACHE.put(key, computed);
        return computed;
    }

    public static ExtractedSurface extract(String markdown, int maxFiles) {
        if (markdown == null || markdown.trim().isEmpty()) {
            return new ExtractedSurface(
                    Collections.<String>emptyList(),
                    Collections.<String>emptyList(),
                    Collections.<String>emptyList());
        }
        int cap = maxFiles <= 0 ? MAX_DECLARED_WRITE_PATHS : maxFiles;

        Map<String, StringBuilder> sections = splitSections(markdown);
        StringBuilder primary = new StringBuilder();
        StringBuilder fallback = new StringBuilder();
        StringBuilder bare = sections.get("__root__");
        boolean hasHeadings = sections.size() > (bare == null ? 0 : 1);

        for (Map.Entry<String, StringBuilder> entry : sections.entrySet()) {
            String heading = entry.getKey();
            if ("__root__".equals(heading)) {
                continue;
            }
            if (isPrimaryWriteSection(heading)) {
                primary.append(entry.getValue()).append('\n');
            } else if (isFallbackSection(heading)) {
                fallback.append(entry.getValue()).append('\n');
            }
        }

        if (primary.length() > 0) {
            ExtractedSurface primaryResult = extractFromBody(primary.toString(), cap);
            if (!primaryResult.isEmpty()) {
                return primaryResult;
            }
        }
        if (fallback.length() > 0) {
            ExtractedSurface fallbackResult = extractFromBody(fallback.toString(), cap);
            if (!fallbackResult.isEmpty()) {
                return fallbackResult;
            }
        }
        if (!hasHeadings && bare != null && bare.length() > 0) {
            return extractFromBody(bare.toString(), cap);
        }
        if (bare != null && bare.length() > 0) {
            return extractFromBody(bare.toString(), cap);
        }
        return new ExtractedSurface(
                Collections.<String>emptyList(),
                Collections.<String>emptyList(),
                Collections.<String>emptyList());
    }

    public static boolean isHotspotManifestPath(String repoPath) {
        String normalized = normalizeRepoPath(repoPath);
        if (normalized == null) {
            return false;
        }
        int slash = normalized.lastIndexOf('/');
        String base = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        return HOTSPOT_BASENAMES.contains(base.toLowerCase(Locale.ROOT));
    }

    public static String normalizeRepoPath(String raw) {
        if (raw == null) {
            return null;
        }
        String p = raw.trim().replace('\\', '/');
        while (p.startsWith("`") || p.startsWith("\"") || p.startsWith("'")) {
            p = p.substring(1);
        }
        while (p.endsWith("`") || p.endsWith("\"") || p.endsWith("'") || p.endsWith(",") || p.endsWith(";")) {
            p = p.substring(0, p.length() - 1);
        }
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        if (p.isEmpty() || p.contains("..") || p.contains("://")) {
            return null;
        }
        String lower = p.toLowerCase(Locale.ROOT);
        for (String prefix : NON_CODE_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return null;
            }
        }
        return p;
    }

    public static String normalizeDirectoryPrefix(String raw) {
        if (raw == null) {
            return null;
        }
        String p = normalizeRepoPath(raw);
        if (p == null) {
            return null;
        }
        if (p.endsWith("/**")) {
            p = p.substring(0, p.length() - 2);
        } else if (p.endsWith("/*")) {
            p = p.substring(0, p.length() - 1);
        }
        if (!p.endsWith("/")) {
            p = p + "/";
        }
        if (p.equals("/") || p.indexOf('*') >= 0) {
            return null;
        }
        int firstSlash = p.indexOf('/');
        if (firstSlash <= 0 || firstSlash == p.length() - 1) {
            // Require at least two segments (e.g. "ai4j-desktop/src/") to avoid overly broad root matches
            return null;
        }
        return p;
    }

    /** Zero-LLM token extractor (Latin tokens >= 3 chars + CJK bigrams) for pre-create overlap hints. */
    public static Set<String> extractOverlapTokens(String... texts) {
        Set<String> tokens = new LinkedHashSet<String>();
        if (texts == null) {
            return tokens;
        }
        for (String text : texts) {
            if (text == null || text.trim().isEmpty()) {
                continue;
            }
            String lower = text.toLowerCase(Locale.ROOT);
            Matcher m = LATIN_TOKEN_PATTERN.matcher(lower);
            while (m.find()) {
                String tok = m.group();
                if (!STOP_WORDS.contains(tok)) {
                    tokens.add(tok);
                }
            }
            StringBuilder cjkRun = new StringBuilder();
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (isCjk(c)) {
                    cjkRun.append(c);
                } else {
                    flushCjkBigrams(cjkRun, tokens);
                }
            }
            flushCjkBigrams(cjkRun, tokens);
        }
        return tokens;
    }

    private static void flushCjkBigrams(StringBuilder run, Set<String> out) {
        if (run.length() >= 2) {
            for (int i = 0; i < run.length() - 1; i++) {
                out.add(run.substring(i, i + 2));
            }
        }
        run.setLength(0);
    }

    private static boolean isCjk(char c) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(c);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS;
    }

    private static Map<String, StringBuilder> splitSections(String markdown) {
        Map<String, StringBuilder> map = new LinkedHashMap<String, StringBuilder>();
        String current = "__root__";
        map.put(current, new StringBuilder());
        String[] lines = markdown.split("\\r?\\n");
        for (String line : lines) {
            Matcher hm = HEADING_PATTERN.matcher(line);
            if (hm.matches()) {
                current = hm.group(1).trim().toLowerCase(Locale.ROOT);
                if (!map.containsKey(current)) {
                    map.put(current, new StringBuilder());
                }
            } else {
                map.get(current).append(line).append('\n');
            }
        }
        return map;
    }

    private static boolean isPrimaryWriteSection(String lowerHeading) {
        return lowerHeading.contains("execution surface")
                || lowerHeading.contains("implementation plan")
                || lowerHeading.contains("write scope")
                || lowerHeading.contains("write surface")
                || lowerHeading.contains("执行面")
                || lowerHeading.contains("修改范围")
                || lowerHeading.contains("改动范围")
                || lowerHeading.contains("实施计划");
    }

    private static boolean isFallbackSection(String lowerHeading) {
        if (lowerHeading.contains("required reading")
                || lowerHeading.contains("constraint")
                || lowerHeading.contains("evidence protocol")
                || lowerHeading.contains("verification")
                || lowerHeading.contains("prohibited")
                || lowerHeading.contains("必读")
                || lowerHeading.contains("约束")
                || lowerHeading.contains("禁区")
                || lowerHeading.contains("验证")) {
            return false;
        }
        return lowerHeading.contains("brief")
                || lowerHeading.contains("context")
                || lowerHeading.contains("goal")
                || lowerHeading.contains("摘要")
                || lowerHeading.contains("背景")
                || lowerHeading.contains("目标");
    }

    private static ExtractedSurface extractFromBody(String body, int cap) {
        Set<String> business = new LinkedHashSet<String>();
        Set<String> dirs = new LinkedHashSet<String>();
        Set<String> hotspots = new LinkedHashSet<String>();

        String[] lines = body.split("\\r?\\n");
        boolean inForbiddenBlock = false;
        for (String rawLine : lines) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty()) {
                inForbiddenBlock = false;
                continue;
            }
            if (isForbiddenBlockHeader(trimmed)) {
                inForbiddenBlock = true;
                continue;
            }
            if (inForbiddenBlock && (trimmed.startsWith("-") || trimmed.startsWith("*") || rawLine.startsWith("  "))) {
                continue;
            }
            if (inForbiddenBlock && !trimmed.startsWith("-") && !trimmed.startsWith("*")) {
                inForbiddenBlock = false;
            }

            String safeLine = stripInlineForbiddenClause(trimmed);
            if (safeLine.isEmpty()) {
                continue;
            }

            Matcher fm = CODE_FILE_PATTERN.matcher(safeLine);
            while (fm.find()) {
                String norm = normalizeRepoPath(fm.group(1));
                if (norm == null) {
                    continue;
                }
                if (isHotspotManifestPath(norm)) {
                    hotspots.add(norm);
                } else {
                    business.add(norm);
                }
            }

            Matcher rm = ROOT_MANIFEST_PATTERN.matcher(safeLine);
            while (rm.find()) {
                String norm = normalizeRepoPath(rm.group(1));
                if (norm != null) {
                    hotspots.add(norm);
                }
            }

            Matcher dm = DIR_GLOB_PATTERN.matcher(safeLine);
            while (dm.find()) {
                String dir = normalizeDirectoryPrefix(dm.group(1));
                if (dir != null) {
                    dirs.add(dir);
                }
            }
        }

        // Enforce cap with priority: business files -> directory prefixes -> hotspot manifests
        List<String> finalBusiness = new ArrayList<String>();
        List<String> finalDirs = new ArrayList<String>();
        List<String> finalHotspots = new ArrayList<String>();
        int remaining = cap;
        for (String p : business) {
            if (remaining <= 0) break;
            finalBusiness.add(p);
            remaining--;
        }
        for (String d : dirs) {
            if (remaining <= 0) break;
            finalDirs.add(d);
            remaining--;
        }
        for (String h : hotspots) {
            if (remaining <= 0) break;
            finalHotspots.add(h);
            remaining--;
        }
        return new ExtractedSurface(finalBusiness, finalDirs, finalHotspots);
    }

    private static boolean isForbiddenBlockHeader(String trimmed) {
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String marker : FORBIDDEN_MARKERS) {
            if (lower.startsWith(marker)
                    || lower.startsWith("- " + marker)
                    || lower.startsWith("* " + marker)
                    || lower.startsWith("**" + marker)
                    || lower.startsWith("- **" + marker)) {
                return true;
            }
        }
        return false;
    }

    private static String stripInlineForbiddenClause(String trimmed) {
        String lower = trimmed.toLowerCase(Locale.ROOT);
        int earliest = -1;
        for (String marker : FORBIDDEN_MARKERS) {
            int idx = lower.indexOf(marker);
            if (idx >= 0 && (earliest < 0 || idx < earliest)) {
                earliest = idx;
            }
        }
        if (earliest == 0) {
            return "";
        }
        if (earliest > 0) {
            return trimmed.substring(0, earliest).trim();
        }
        return trimmed;
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}

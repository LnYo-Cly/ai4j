package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves workspace GitHub remote metadata and fetches cached, read-only PR/Issue
 * previews for AI4J Studio Desktop inline hover cards.
 *
 * <p>Uses pure Java 8 {@link HttpURLConnection} and direct {@code .git/config} inspection
 * (supporting both regular repositories and Git worktrees via {@code gitdir}/{@code commondir}).
 */
public class GitHubPreviewService {

    static final String DEFAULT_API_BASE_URL = "https://api.github.com";
    private static final String USER_AGENT = "AI4J-Studio/1.0 (+https://github.com/LnYo-Cly/ai4j)";
    private static final int CONNECT_TIMEOUT_MS = 4500;
    private static final int READ_TIMEOUT_MS = 5500;
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_CACHE_ENTRIES = 256;
    private static final long SUCCESS_TTL_MS = 5L * 60L * 1000L;
    private static final long FAILURE_TTL_MS = 60L * 1000L;
    private static final long GH_TOKEN_TTL_MS = 15L * 60L * 1000L;
    private static final int DEFAULT_BODY_PREVIEW_MAX = 220;

    private static final Pattern SAFE_SEGMENT = Pattern.compile("^[A-Za-z0-9_.-]{1,100}$");
    private static final Pattern REMOTE_SECTION = Pattern.compile("^\\[remote\\s+\"([^\"]+)\"\\]\\s*$");
    private static final Pattern GITHUB_REMOTE_HTTPS = Pattern.compile(
            "^(?:https?|git)://(?:[^/@\\s]+@)?github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?/?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern GITHUB_REMOTE_SSH_SCP = Pattern.compile(
            "^(?:[^/@:\\s]+@)?github\\.com:([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?/?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern GITHUB_REMOTE_SSH_URL = Pattern.compile(
            "^ssh://(?:[^/@\\s]+@)?github\\.com(?::\\d+)?/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?/?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern HTML_COMMENT_RE = Pattern.compile("<!--([\\s\\S]*?)-->");
    private static final Pattern FENCED_CODE_RE = Pattern.compile("```[\\s\\S]*?```");
    private static final Pattern IMAGE_MD_RE = Pattern.compile("!\\[[^\\]]*\\]\\([^)]*\\)");
    private static final Pattern LINK_MD_RE = Pattern.compile("\\[([^\\]]+)\\]\\([^)]*\\)");
    private static final Pattern HEADING_LINE_RE = Pattern.compile("(?m)^\\s{0,3}#{1,6}\\s+");
    private static final Pattern QUOTE_OR_LIST_RE = Pattern.compile("(?m)^\\s*(?:>\\s*|[-*+]\\s+|\\d+\\.\\s+)");
    private static final Pattern HTML_TAG_RE = Pattern.compile("<[^>]+>");
    private static final Pattern INLINE_EMPHASIS_RE = Pattern.compile("(?:\\*\\*|__|~~)");
    private static final Pattern WHITESPACE_RE = Pattern.compile("\\s+");

    private final Map<String, String> env;
    private final String apiBaseUrl;
    private final Supplier<String> tokenSupplier;
    private final long successTtlMs;
    private final long failureTtlMs;

    private final ConcurrentMap<String, CacheEntry> previewCache = new ConcurrentHashMap<String, CacheEntry>();
    private final ConcurrentMap<String, Object> inFlightLocks = new ConcurrentHashMap<String, Object>();

    private volatile String cachedGhCliToken;
    private volatile long cachedGhCliTokenAt;
    private final Object ghTokenLock = new Object();

    public GitHubPreviewService(Map<String, String> env) {
        this(env, DEFAULT_API_BASE_URL, null, SUCCESS_TTL_MS, FAILURE_TTL_MS);
    }

    GitHubPreviewService(Map<String, String> env,
                         String apiBaseUrl,
                         Supplier<String> tokenSupplier,
                         long successTtlMs,
                         long failureTtlMs) {
        this.env = env == null ? Collections.<String, String>emptyMap() : new LinkedHashMap<String, String>(env);
        this.apiBaseUrl = stripTrailingSlash(isBlank(apiBaseUrl) ? DEFAULT_API_BASE_URL : apiBaseUrl.trim());
        this.tokenSupplier = tokenSupplier;
        this.successTtlMs = Math.max(0L, successTtlMs);
        this.failureTtlMs = Math.max(0L, failureTtlMs);
    }

    /**
     * Resolves the GitHub {@code owner/repo} for a local workspace directory (including Git worktrees).
     */
    public Map<String, Object> resolveWorkspaceContext(Path workspaceDir) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        RepoRef repo = detectWorkspaceGitHubRepo(workspaceDir);
        if (repo == null) {
            result.put("found", Boolean.FALSE);
            result.put("owner", null);
            result.put("repo", null);
            result.put("fullName", null);
            result.put("host", null);
            return result;
        }
        result.put("found", Boolean.TRUE);
        result.put("owner", repo.owner);
        result.put("repo", repo.repo);
        result.put("fullName", repo.owner + "/" + repo.repo);
        result.put("host", "github.com");
        return result;
    }

    /**
     * Fetches (or returns cached) GitHub PR or Issue preview metadata.
     */
    public Map<String, Object> fetchPreview(String rawOwner, String rawRepo, int number, String rawKind) {
        String owner = validateSegment(rawOwner, "owner");
        String repo = validateSegment(rawRepo, "repo");
        if (number <= 0) {
            throw new IllegalArgumentException("number must be a positive integer");
        }
        String kind = normalizeKind(rawKind);
        String cacheKey = (owner + "/" + repo + "#" + number).toLowerCase(Locale.ROOT);

        long now = System.currentTimeMillis();
        CacheEntry hit = previewCache.get(cacheKey);
        if (hit != null && hit.expiresAt > now) {
            return copyMap(hit.payload);
        }

        Object lock = inFlightLocks.computeIfAbsent(cacheKey, k -> new Object());
        try {
            synchronized (lock) {
                long checkNow = System.currentTimeMillis();
                CacheEntry secondHit = previewCache.get(cacheKey);
                if (secondHit != null && secondHit.expiresAt > checkNow) {
                    return copyMap(secondHit.payload);
                }

                Map<String, Object> fresh = loadPreviewUncached(owner, repo, number, kind);
                boolean ok = Boolean.TRUE.equals(fresh.get("found"));
                long ttl = ok ? successTtlMs : failureTtlMs;
                if (ttl > 0L) {
                    evictIfNeeded(checkNow);
                    previewCache.put(cacheKey, new CacheEntry(fresh, checkNow + ttl));
                }
                return copyMap(fresh);
            }
        } finally {
            inFlightLocks.remove(cacheKey, lock);
        }
    }

    private Map<String, Object> loadPreviewUncached(String owner, String repo, int number, String kind) {
        String token = resolveAuthToken();
        try {
            if ("pull".equals(kind)) {
                HttpResult prRes = getGitHubJson("/repos/" + owner + "/" + repo + "/pulls/" + number, token);
                if (prRes.status == 200 && prRes.json != null) {
                    return buildPullPayload(owner, repo, number, prRes.json);
                }
                if (prRes.status == 404) {
                    HttpResult issueRes = getGitHubJson("/repos/" + owner + "/" + repo + "/issues/" + number, token);
                    if (issueRes.status == 200 && issueRes.json != null) {
                        return buildIssuePayload(owner, repo, number, issueRes.json);
                    }
                    return buildFailurePayload(owner, repo, number, kind, issueRes.status);
                }
                return buildFailurePayload(owner, repo, number, kind, prRes.status);
            }

            HttpResult issueRes = getGitHubJson("/repos/" + owner + "/" + repo + "/issues/" + number, token);
            if (issueRes.status == 200 && issueRes.json != null) {
                boolean isPr = issueRes.json.hasNonNull("pull_request");
                if (isPr) {
                    HttpResult prRes = getGitHubJson("/repos/" + owner + "/" + repo + "/pulls/" + number, token);
                    if (prRes.status == 200 && prRes.json != null) {
                        return buildPullPayload(owner, repo, number, prRes.json);
                    }
                    return buildPullFallbackFromIssue(owner, repo, number, issueRes.json);
                }
                return buildIssuePayload(owner, repo, number, issueRes.json);
            }
            return buildFailurePayload(owner, repo, number, kind, issueRes.status);
        } catch (IOException ex) {
            return buildFailurePayload(owner, repo, number, kind, 0);
        }
    }

    private HttpResult getGitHubJson(String apiPath, String token) throws IOException {
        HttpResult first = executeHttpGet(apiBaseUrl + apiPath, token);
        if (first.status == 401 && !isBlank(token)) {
            return executeHttpGet(apiBaseUrl + apiPath, null);
        }
        return first;
    }

    private HttpResult executeHttpGet(String targetUrl, String token) throws IOException {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(targetUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            if (!isBlank(token)) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
            int status = conn.getResponseCode();
            InputStream stream = status >= 200 && status < 300 ? conn.getInputStream() : conn.getErrorStream();
            if (status != 200 || stream == null) {
                drainQuietly(stream);
                return new HttpResult(status, null);
            }
            byte[] bytes = readBounded(stream, MAX_RESPONSE_BYTES);
            String body = new String(bytes, StandardCharsets.UTF_8);
            JsonNode parsed = CliJson.parseObjectOrNull(body);
            return new HttpResult(status, parsed);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private Map<String, Object> buildPullPayload(String owner, String repo, int number, JsonNode node) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        String rawState = textOrEmpty(node.get("state")).toLowerCase(Locale.ROOT);
        boolean merged = (node.has("merged") && node.get("merged").asBoolean(false))
                || !isBlank(textOrEmpty(node.get("merged_at")));
        boolean draft = node.has("draft") && node.get("draft").asBoolean(false);
        String state = merged ? "merged" : ("open".equals(rawState) && draft ? "draft" : ("closed".equals(rawState) ? "closed" : "open"));

        String htmlUrl = textOrEmpty(node.get("html_url"));
        if (isBlank(htmlUrl)) {
            htmlUrl = "https://github.com/" + owner + "/" + repo + "/pull/" + number;
        }
        String headRef = nestedText(node, "head", "ref");
        String baseRef = nestedText(node, "base", "ref");
        String author = nestedText(node, "user", "login");

        out.put("found", Boolean.TRUE);
        out.put("kind", "pull");
        out.put("owner", owner);
        out.put("repo", repo);
        out.put("fullName", owner + "/" + repo);
        out.put("number", Integer.valueOf(number));
        out.put("url", htmlUrl);
        out.put("state", state);
        out.put("title", textOrEmpty(node.get("title")));
        out.put("headRef", isBlank(headRef) ? null : headRef);
        out.put("baseRef", isBlank(baseRef) ? null : baseRef);
        out.put("author", isBlank(author) ? null : author);
        out.put("bodyPreview", summarizeMarkdownBody(textOrEmpty(node.get("body")), DEFAULT_BODY_PREVIEW_MAX));
        out.put("labels", extractLabels(node.get("labels")));
        out.put("updatedAt", trimToNull(textOrEmpty(node.get("updated_at"))));
        return out;
    }

    private Map<String, Object> buildPullFallbackFromIssue(String owner, String repo, int number, JsonNode node) {
        Map<String, Object> out = buildIssuePayload(owner, repo, number, node);
        out.put("kind", "pull");
        JsonNode prObj = node.get("pull_request");
        if (prObj != null && !isBlank(textOrEmpty(prObj.get("merged_at")))) {
            out.put("state", "merged");
        } else if (node.has("draft") && node.get("draft").asBoolean(false) && "open".equals(out.get("state"))) {
            out.put("state", "draft");
        }
        String htmlUrl = textOrEmpty(node.get("html_url"));
        if (isBlank(htmlUrl)) {
            out.put("url", "https://github.com/" + owner + "/" + repo + "/pull/" + number);
        }
        return out;
    }

    private Map<String, Object> buildIssuePayload(String owner, String repo, int number, JsonNode node) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        String rawState = textOrEmpty(node.get("state")).toLowerCase(Locale.ROOT);
        String state = "closed".equals(rawState) ? "closed" : "open";
        String htmlUrl = textOrEmpty(node.get("html_url"));
        if (isBlank(htmlUrl)) {
            htmlUrl = "https://github.com/" + owner + "/" + repo + "/issues/" + number;
        }
        String author = nestedText(node, "user", "login");

        out.put("found", Boolean.TRUE);
        out.put("kind", "issue");
        out.put("owner", owner);
        out.put("repo", repo);
        out.put("fullName", owner + "/" + repo);
        out.put("number", Integer.valueOf(number));
        out.put("url", htmlUrl);
        out.put("state", state);
        out.put("title", textOrEmpty(node.get("title")));
        out.put("headRef", null);
        out.put("baseRef", null);
        out.put("author", isBlank(author) ? null : author);
        out.put("bodyPreview", summarizeMarkdownBody(textOrEmpty(node.get("body")), DEFAULT_BODY_PREVIEW_MAX));
        out.put("labels", extractLabels(node.get("labels")));
        out.put("updatedAt", trimToNull(textOrEmpty(node.get("updated_at"))));
        return out;
    }

    private Map<String, Object> buildFailurePayload(String owner, String repo, int number, String kind, int status) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        String effectiveKind = "issue".equals(kind) ? "issue" : "pull";
        String segment = "issue".equals(effectiveKind) ? "issues" : "pull";
        String errorCode = status == 404
                ? "not_found"
                : (status == 403 || status == 429 ? "rate_limited" : "unavailable");

        out.put("found", Boolean.FALSE);
        out.put("status", Integer.valueOf(status));
        out.put("error", errorCode);
        out.put("kind", effectiveKind);
        out.put("owner", owner);
        out.put("repo", repo);
        out.put("fullName", owner + "/" + repo);
        out.put("number", Integer.valueOf(number));
        out.put("url", "https://github.com/" + owner + "/" + repo + "/" + segment + "/" + number);
        return out;
    }

    private String resolveAuthToken() {
        if (tokenSupplier != null) {
            return trimToNull(tokenSupplier.get());
        }
        String fromEnv = firstNonBlank(
                env.get("GITHUB_TOKEN"),
                env.get("GH_TOKEN"),
                System.getenv("GITHUB_TOKEN"),
                System.getenv("GH_TOKEN"));
        if (!isBlank(fromEnv)) {
            return fromEnv.trim();
        }
        long now = System.currentTimeMillis();
        if (cachedGhCliTokenAt > 0L && now - cachedGhCliTokenAt < GH_TOKEN_TTL_MS) {
            return cachedGhCliToken;
        }
        synchronized (ghTokenLock) {
            long checkNow = System.currentTimeMillis();
            if (cachedGhCliTokenAt > 0L && checkNow - cachedGhCliTokenAt < GH_TOKEN_TTL_MS) {
                return cachedGhCliToken;
            }
            cachedGhCliToken = readGhCliAuthToken();
            cachedGhCliTokenAt = checkNow;
            return cachedGhCliToken;
        }
    }

    private static String readGhCliAuthToken() {
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("gh", "auth", "token");
            pb.redirectErrorStream(false);
            process = pb.start();
            boolean exited = process.waitFor(2000L, TimeUnit.MILLISECONDS);
            if (!exited || process.exitValue() != 0) {
                if (!exited) {
                    process.destroyForcibly();
                }
                return null;
            }
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                return trimToNull(line);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException | RuntimeException ignored) {
            return null;
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
    }

    /**
     * Locates `.git/config` (including linked worktree `commondir`) and extracts the primary GitHub remote.
     */
    static RepoRef detectWorkspaceGitHubRepo(Path startDir) {
        if (startDir == null) {
            return null;
        }
        Path current = startDir.toAbsolutePath().normalize();
        for (int depth = 0; depth < 12 && current != null; depth++) {
            Path dotGit = current.resolve(".git");
            if (Files.exists(dotGit)) {
                Path configPath = resolveGitConfigPath(dotGit);
                if (configPath != null && Files.isRegularFile(configPath)) {
                    RepoRef found = parseGitConfigForGitHubRepo(configPath);
                    if (found != null) {
                        return found;
                    }
                }
                return null;
            }
            current = current.getParent();
        }
        return null;
    }

    private static Path resolveGitConfigPath(Path dotGit) {
        try {
            if (Files.isDirectory(dotGit)) {
                return dotGit.resolve("config");
            }
            if (!Files.isRegularFile(dotGit)) {
                return null;
            }
            String content = new String(Files.readAllBytes(dotGit), StandardCharsets.UTF_8).trim();
            if (!content.toLowerCase(Locale.ROOT).startsWith("gitdir:")) {
                return null;
            }
            String rawGitDir = content.substring("gitdir:".length()).trim();
            if (isBlank(rawGitDir)) {
                return null;
            }
            Path dotGitParent = dotGit.getParent();
            if (dotGitParent == null) {
                return null;
            }
            Path gitDir = dotGitParent.resolve(rawGitDir).normalize();
            Path directConfig = gitDir.resolve("config");
            Path commonDirFile = gitDir.resolve("commondir");
            if (Files.isRegularFile(commonDirFile)) {
                String commonRel = new String(Files.readAllBytes(commonDirFile), StandardCharsets.UTF_8).trim();
                if (!isBlank(commonRel)) {
                    Path commonConfig = gitDir.resolve(commonRel).normalize().resolve("config");
                    if (Files.isRegularFile(commonConfig)) {
                        return commonConfig;
                    }
                }
            }
            return directConfig;
        } catch (IOException ignored) {
            return null;
        }
    }

    static RepoRef parseGitConfigForGitHubRepo(Path configPath) {
        try {
            List<String> lines = Files.readAllLines(configPath, StandardCharsets.UTF_8);
            Map<String, RepoRef> remotes = new LinkedHashMap<String, RepoRef>();
            String activeRemote = null;
            for (String rawLine : lines) {
                String line = rawLine == null ? "" : rawLine.trim();
                if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) {
                    continue;
                }
                if (line.startsWith("[")) {
                    Matcher m = REMOTE_SECTION.matcher(line);
                    activeRemote = m.matches() ? m.group(1) : null;
                    continue;
                }
                if (activeRemote != null && line.toLowerCase(Locale.ROOT).startsWith("url")) {
                    int eq = line.indexOf('=');
                    if (eq > 0) {
                        String key = line.substring(0, eq).trim();
                        if ("url".equalsIgnoreCase(key)) {
                            String urlVal = line.substring(eq + 1).trim();
                            RepoRef parsed = parseGitHubRemoteUrl(urlVal);
                            if (parsed != null && !remotes.containsKey(activeRemote)) {
                                remotes.put(activeRemote, parsed);
                            }
                        }
                    }
                }
            }
            if (remotes.containsKey("origin")) {
                return remotes.get("origin");
            }
            if (remotes.containsKey("upstream")) {
                return remotes.get("upstream");
            }
            return remotes.isEmpty() ? null : remotes.values().iterator().next();
        } catch (IOException ignored) {
            return null;
        }
    }

    static RepoRef parseGitHubRemoteUrl(String rawUrl) {
        String trimmed = trimToNull(rawUrl);
        if (trimmed == null) {
            return null;
        }
        Matcher m = GITHUB_REMOTE_HTTPS.matcher(trimmed);
        if (!m.matches()) {
            m = GITHUB_REMOTE_SSH_SCP.matcher(trimmed);
        }
        if (!m.matches()) {
            m = GITHUB_REMOTE_SSH_URL.matcher(trimmed);
        }
        if (!m.matches()) {
            return null;
        }
        String owner = m.group(1);
        String repo = m.group(2);
        if (!SAFE_SEGMENT.matcher(owner).matches() || !SAFE_SEGMENT.matcher(repo).matches()) {
            return null;
        }
        return new RepoRef(owner, repo);
    }

    /**
     * Converts raw GitHub Markdown description into a clean single-paragraph plain-text excerpt.
     */
    static String summarizeMarkdownBody(String rawBody, int maxChars) {
        if (isBlank(rawBody)) {
            return "";
        }
        String s = HTML_COMMENT_RE.matcher(rawBody).replaceAll(" ");
        s = FENCED_CODE_RE.matcher(s).replaceAll(" ");
        s = IMAGE_MD_RE.matcher(s).replaceAll(" ");
        s = LINK_MD_RE.matcher(s).replaceAll("$1");
        s = HEADING_LINE_RE.matcher(s).replaceAll("");
        s = QUOTE_OR_LIST_RE.matcher(s).replaceAll("");
        s = HTML_TAG_RE.matcher(s).replaceAll(" ");
        s = INLINE_EMPHASIS_RE.matcher(s).replaceAll("");
        s = s.replace('`', '\'');
        s = WHITESPACE_RE.matcher(s).replaceAll(" ").trim();
        if (s.length() <= maxChars || maxChars <= 4) {
            return s;
        }
        int cut = s.lastIndexOf(' ', maxChars - 3);
        if (cut < maxChars / 2) {
            cut = maxChars - 3;
        }
        return s.substring(0, cut).trim() + " ...";
    }

    private static List<String> extractLabels(JsonNode labelsNode) {
        if (labelsNode == null || !labelsNode.isArray()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        for (JsonNode item : labelsNode) {
            String name = trimToNull(textOrEmpty(item == null ? null : item.get("name")));
            if (name != null) {
                out.add(name);
            }
            if (out.size() >= 6) {
                break;
            }
        }
        return out;
    }

    private void evictIfNeeded(long now) {
        if (previewCache.size() < MAX_CACHE_ENTRIES) {
            return;
        }
        Iterator<Map.Entry<String, CacheEntry>> it = previewCache.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, CacheEntry> entry = it.next();
            if (entry.getValue().expiresAt <= now) {
                it.remove();
            }
        }
        if (previewCache.size() >= MAX_CACHE_ENTRIES) {
            previewCache.clear();
        }
    }

    private static String validateSegment(String value, String name) {
        String trimmed = trimToNull(value);
        if (trimmed == null || !SAFE_SEGMENT.matcher(trimmed).matches() || ".".equals(trimmed) || "..".equals(trimmed)) {
            throw new IllegalArgumentException("Invalid GitHub " + name);
        }
        return trimmed;
    }

    private static String normalizeKind(String rawKind) {
        String k = trimToNull(rawKind);
        if (k == null) {
            return "auto";
        }
        String lower = k.toLowerCase(Locale.ROOT);
        if ("pull".equals(lower) || "pr".equals(lower)) {
            return "pull";
        }
        if ("issue".equals(lower) || "issues".equals(lower)) {
            return "issue";
        }
        return "auto";
    }

    private static Map<String, Object> copyMap(Map<String, Object> source) {
        return new LinkedHashMap<String, Object>(source);
    }

    private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int read;
        int total = 0;
        while ((read = in.read(buf)) != -1) {
            int remaining = maxBytes - total;
            if (remaining <= 0) {
                break;
            }
            int toWrite = Math.min(read, remaining);
            out.write(buf, 0, toWrite);
            total += toWrite;
        }
        return out.toByteArray();
    }

    private static void drainQuietly(InputStream in) {
        if (in == null) {
            return;
        }
        try {
            byte[] buf = new byte[1024];
            while (in.read(buf) != -1) {
                // drain
            }
            in.close();
        } catch (IOException ignored) {
        }
    }

    private static String nestedText(JsonNode root, String parent, String child) {
        if (root == null) {
            return "";
        }
        JsonNode p = root.get(parent);
        if (p == null || p.isNull()) {
            return "";
        }
        return textOrEmpty(p.get(child));
    }

    private static String textOrEmpty(JsonNode node) {
        if (node == null || node.isNull()) {
            return "";
        }
        return node.asText("");
    }

    private static String stripTrailingSlash(String url) {
        String s = url;
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (!isBlank(v)) {
                return v;
            }
        }
        return null;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    static final class RepoRef {
        final String owner;
        final String repo;

        RepoRef(String owner, String repo) {
            this.owner = owner;
            this.repo = repo;
        }
    }

    private static final class HttpResult {
        final int status;
        final JsonNode json;

        HttpResult(int status, JsonNode json) {
            this.status = status;
            this.json = json;
        }
    }

    private static final class CacheEntry {
        final Map<String, Object> payload;
        final long expiresAt;

        CacheEntry(Map<String, Object> payload, long expiresAt) {
            this.payload = payload;
            this.expiresAt = expiresAt;
        }
    }
}

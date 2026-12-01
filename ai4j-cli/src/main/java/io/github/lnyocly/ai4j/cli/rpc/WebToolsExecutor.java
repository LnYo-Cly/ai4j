package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Java 8 {@code web_fetch} and {@code web_search} implementations supporting:
 * <ul>
 *   <li>Native-first LLM web search negotiation ({@code searchMode: auto | native | client | off})</li>
 *   <li>Pluggable client search backends: {@code tavily}, {@code searxng}, {@code brave},
 *       {@code duckduckgo}, and {@code custom} JSON endpoints</li>
 *   <li>Pluggable fetch backends: {@code builtin} (direct HTTP + HTML readability),
 *       {@code jina} ({@code r.jina.ai} Markdown reader), and {@code tavily} ({@code /extract})</li>
 * </ul>
 */
final class WebToolsExecutor {

    private static final String USER_AGENT = "AI4J-Agent/2.8 (+https://github.com/LnYo-Cly/ai4j)";
    private static final Pattern SCRIPT_STYLE = Pattern.compile(
            "(?is)<(script|style|noscript|svg|head)[^>]*>.*?</\\1>");
    private static final Pattern BLOCK_TAGS = Pattern.compile(
            "(?i)</?(p|div|br|li|tr|h[1-6]|section|article|header|footer|pre|blockquote)[^>]*>");
    private static final Pattern ANY_TAG = Pattern.compile("(?s)<[^>]+>");
    private static final Pattern TITLE_PATTERN = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");
    private static final Pattern DDG_RESULT_PATTERN = Pattern.compile(
            "(?is)<a[^>]*class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>");
    private static final Pattern DDG_SNIPPET_PATTERN = Pattern.compile(
            "(?is)<a[^>]*class=\"result__snippet\"[^>]*>(.*?)</a>|<div[^>]*class=\"result__snippet\"[^>]*>(.*?)</div>");

    private volatile boolean searchEnabled = true;
    private volatile String searchMode = "auto"; // auto | native | client | off
    private volatile String searchProvider = "auto"; // auto | tavily | searxng | brave | duckduckgo | custom
    private volatile String fetchProvider = "builtin"; // builtin | jina | tavily
    private volatile String tavilyApiKey;
    private volatile String searxngUrl;
    private volatile String braveApiKey;
    private volatile String customSearchUrl;
    private volatile String customSearchApiKey;
    private volatile int timeoutMs = 15000;
    private volatile int maxChars = 24000;

    void configure(boolean searchEnabled,
                   String searchMode,
                   String searchProvider,
                   String fetchProvider,
                   String tavilyApiKey,
                   String searxngUrl,
                   String braveApiKey,
                   String customSearchUrl,
                   String customSearchApiKey,
                   int timeoutMs,
                   int maxChars) {
        this.searchEnabled = searchEnabled;
        this.searchMode = normalizeChoice(searchMode, "auto", "auto", "native", "client", "off");
        this.searchProvider = normalizeChoice(searchProvider, "auto", "auto", "tavily", "searxng", "brave", "duckduckgo", "custom");
        this.fetchProvider = normalizeChoice(fetchProvider, "builtin", "builtin", "jina", "tavily");
        this.tavilyApiKey = trimToNull(tavilyApiKey);
        this.searxngUrl = trimToNull(searxngUrl);
        this.braveApiKey = trimToNull(braveApiKey);
        this.customSearchUrl = trimToNull(customSearchUrl);
        this.customSearchApiKey = trimToNull(customSearchApiKey);
        this.timeoutMs = Math.max(2000, Math.min(60000, timeoutMs));
        this.maxChars = Math.max(2000, Math.min(120000, maxChars));
    }

    boolean isSearchEnabled() {
        return searchEnabled && !"off".equals(searchMode);
    }

    String getSearchMode() {
        return searchMode;
    }

    String resolveEffectiveSearchProvider() {
        if (!"auto".equals(searchProvider)) {
            return searchProvider;
        }
        if (resolveTavilyKey() != null) return "tavily";
        if (resolveSearxngUrl() != null) return "searxng";
        if (resolveBraveKey() != null) return "brave";
        if (customSearchUrl != null) return "custom";
        return "duckduckgo";
    }

    Map<String, Object> describeConfig() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("searchEnabled", Boolean.valueOf(isSearchEnabled()));
        m.put("searchMode", searchMode);
        m.put("searchProvider", searchProvider);
        m.put("effectiveClientSearchProvider", resolveEffectiveSearchProvider());
        m.put("fetchProvider", fetchProvider);
        m.put("tavilyConfigured", Boolean.valueOf(resolveTavilyKey() != null));
        m.put("searxngConfigured", Boolean.valueOf(resolveSearxngUrl() != null));
        m.put("braveConfigured", Boolean.valueOf(resolveBraveKey() != null));
        m.put("customSearchConfigured", Boolean.valueOf(customSearchUrl != null));
        return m;
    }

    Map<String, Object> fetch(String rawUrl, Integer maxCharsOverride) throws IOException {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("url is required");
        }
        String trimmed = rawUrl.trim();
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            trimmed = "https://" + trimmed;
        }
        int cap = maxCharsOverride != null && maxCharsOverride.intValue() > 0
                ? Math.min(maxCharsOverride.intValue(), 120000)
                : maxChars;

        if ("tavily".equals(fetchProvider) && resolveTavilyKey() != null) {
            return fetchViaTavily(trimmed, cap);
        }
        if ("jina".equals(fetchProvider)) {
            return fetchViaJina(trimmed, cap);
        }
        return fetchDirect(trimmed, cap);
    }

    Map<String, Object> search(String query, int limit) throws IOException {
        if (!isSearchEnabled()) {
            throw new IllegalStateException("web_search is disabled in settings");
        }
        if (query == null || query.trim().isEmpty()) {
            throw new IllegalArgumentException("query is required");
        }
        int maxResults = Math.max(1, Math.min(10, limit <= 0 ? 5 : limit));
        String effective = resolveEffectiveSearchProvider();
        if ("tavily".equals(effective)) {
            return searchTavily(query.trim(), maxResults);
        }
        if ("searxng".equals(effective)) {
            return searchSearxng(query.trim(), maxResults);
        }
        if ("brave".equals(effective)) {
            return searchBrave(query.trim(), maxResults);
        }
        if ("custom".equals(effective)) {
            return searchCustom(query.trim(), maxResults);
        }
        return searchDuckDuckGo(query.trim(), maxResults);
    }

    // ---- Fetch Backends ----

    private Map<String, Object> fetchDirect(String targetUrl, int cap) throws IOException {
        HttpURLConnection conn = openConnection(targetUrl, "GET");
        try {
            int status = conn.getResponseCode();
            String contentType = conn.getContentType();
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = stream == null ? "" : readBounded(stream, cap * 4);
            String title = extractTitle(body);
            String text = isHtml(contentType, body) ? htmlToReadableText(body) : body.trim();
            boolean truncated = text.length() > cap;
            if (truncated) {
                text = text.substring(0, cap) + "\n[... truncated at " + cap + " chars ...]";
            }
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("url", conn.getURL().toString());
            result.put("provider", "builtin");
            result.put("status", Integer.valueOf(status));
            result.put("contentType", contentType == null ? "unknown" : contentType);
            if (!title.isEmpty()) {
                result.put("title", title);
            }
            result.put("truncated", Boolean.valueOf(truncated));
            result.put("length", Integer.valueOf(text.length()));
            result.put("content", text);
            return result;
        } finally {
            conn.disconnect();
        }
    }

    private Map<String, Object> fetchViaJina(String targetUrl, int cap) throws IOException {
        String jinaUrl = "https://r.jina.ai/" + targetUrl;
        HttpURLConnection conn = openConnection(jinaUrl, "GET");
        conn.setRequestProperty("Accept", "text/markdown,text/plain,*/*");
        try {
            int status = conn.getResponseCode();
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = stream == null ? "" : readBounded(stream, cap * 2);
            boolean truncated = body.length() > cap;
            String text = truncated ? body.substring(0, cap) + "\n[... truncated at " + cap + " chars ...]" : body;
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("url", targetUrl);
            result.put("provider", "jina");
            result.put("status", Integer.valueOf(status));
            result.put("truncated", Boolean.valueOf(truncated));
            result.put("length", Integer.valueOf(text.length()));
            result.put("content", text);
            return result;
        } finally {
            conn.disconnect();
        }
    }

    private Map<String, Object> fetchViaTavily(String targetUrl, int cap) throws IOException {
        String apiKey = resolveTavilyKey();
        if (apiKey == null) {
            return fetchDirect(targetUrl, cap);
        }
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("api_key", apiKey);
        payload.put("urls", Collections.singletonList(targetUrl));
        String resp = postJson("https://api.tavily.com/extract", payload, null);
        ObjectNode root = CliJson.parseObjectOrNull(resp);
        String extracted = "";
        if (root != null && root.has("results") && root.get("results").isArray() && root.get("results").size() > 0) {
            JsonNode first = root.get("results").get(0);
            extracted = first.path("raw_content").asText("");
        }
        boolean truncated = extracted.length() > cap;
        String text = truncated ? extracted.substring(0, cap) + "\n[... truncated at " + cap + " chars ...]" : extracted;
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("url", targetUrl);
        result.put("provider", "tavily");
        result.put("status", Integer.valueOf(200));
        result.put("truncated", Boolean.valueOf(truncated));
        result.put("length", Integer.valueOf(text.length()));
        result.put("content", text);
        return result;
    }

    // ---- Search Backends ----

    private Map<String, Object> searchTavily(String query, int maxResults) throws IOException {
        String apiKey = resolveTavilyKey();
        if (apiKey == null) {
            throw new IllegalStateException("Tavily API key not configured (set in Settings -> Web or TAVILY_API_KEY env)");
        }
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("api_key", apiKey);
        payload.put("query", query);
        payload.put("max_results", Integer.valueOf(maxResults));
        payload.put("search_depth", "basic");
        payload.put("include_answer", Boolean.TRUE);

        String resp = postJson("https://api.tavily.com/search", payload, null);
        ObjectNode root = CliJson.parseObjectOrNull(resp);
        List<Map<String, Object>> results = new ArrayList<Map<String, Object>>();
        if (root != null && root.has("results") && root.get("results").isArray()) {
            for (JsonNode n : root.get("results")) {
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("title", n.path("title").asText(""));
                item.put("url", n.path("url").asText(""));
                item.put("snippet", n.path("content").asText(""));
                if (n.has("score")) {
                    item.put("score", Double.valueOf(n.path("score").asDouble()));
                }
                results.add(item);
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("query", query);
        out.put("engine", "tavily");
        if (root != null && root.has("answer") && !root.get("answer").isNull()) {
            out.put("answer", root.get("answer").asText());
        }
        out.put("count", Integer.valueOf(results.size()));
        out.put("results", results);
        return out;
    }

    private Map<String, Object> searchSearxng(String query, int maxResults) throws IOException {
        String base = resolveSearxngUrl();
        if (base == null) {
            throw new IllegalStateException("SearXNG URL not configured (set in Settings -> Web or SEARXNG_URL env)");
        }
        String trimmedBase = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        String endpoint = trimmedBase.endsWith("/search")
                ? trimmedBase + "?q=" + URLEncoder.encode(query, "UTF-8") + "&format=json"
                : trimmedBase + "/search?q=" + URLEncoder.encode(query, "UTF-8") + "&format=json";
        HttpURLConnection conn = openConnection(endpoint, "GET");
        conn.setRequestProperty("Accept", "application/json");
        try {
            int status = conn.getResponseCode();
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = stream == null ? "" : readBounded(stream, 256 * 1024);
            ObjectNode root = CliJson.parseObjectOrNull(body);
            List<Map<String, Object>> results = new ArrayList<Map<String, Object>>();
            if (root != null && root.has("results") && root.get("results").isArray()) {
                for (JsonNode n : root.get("results")) {
                    if (results.size() >= maxResults) break;
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    item.put("title", n.path("title").asText(""));
                    item.put("url", n.path("url").asText(""));
                    item.put("snippet", n.path("content").asText(""));
                    results.add(item);
                }
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("query", query);
            out.put("engine", "searxng");
            out.put("status", Integer.valueOf(status));
            out.put("count", Integer.valueOf(results.size()));
            out.put("results", results);
            return out;
        } finally {
            conn.disconnect();
        }
    }

    private Map<String, Object> searchBrave(String query, int maxResults) throws IOException {
        String apiKey = resolveBraveKey();
        if (apiKey == null) {
            throw new IllegalStateException("Brave Search API key not configured (set in Settings -> Web or BRAVE_API_KEY env)");
        }
        String endpoint = "https://api.search.brave.com/res/v1/web/search?q="
                + URLEncoder.encode(query, "UTF-8") + "&count=" + maxResults;
        HttpURLConnection conn = openConnection(endpoint, "GET");
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("X-Subscription-Token", apiKey);
        try {
            int status = conn.getResponseCode();
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = stream == null ? "" : readBounded(stream, 256 * 1024);
            ObjectNode root = CliJson.parseObjectOrNull(body);
            List<Map<String, Object>> results = new ArrayList<Map<String, Object>>();
            JsonNode arr = root == null ? null : root.path("web").path("results");
            if (arr != null && arr.isArray()) {
                for (JsonNode n : arr) {
                    if (results.size() >= maxResults) break;
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    item.put("title", n.path("title").asText(""));
                    item.put("url", n.path("url").asText(""));
                    item.put("snippet", n.path("description").asText(""));
                    results.add(item);
                }
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("query", query);
            out.put("engine", "brave");
            out.put("status", Integer.valueOf(status));
            out.put("count", Integer.valueOf(results.size()));
            out.put("results", results);
            return out;
        } finally {
            conn.disconnect();
        }
    }

    private Map<String, Object> searchCustom(String query, int maxResults) throws IOException {
        if (customSearchUrl == null) {
            throw new IllegalStateException("Custom search URL not configured (set customSearchUrl in Settings -> Web)");
        }
        String encoded = URLEncoder.encode(query, "UTF-8");
        String endpoint = customSearchUrl.contains("{query}")
                ? customSearchUrl.replace("{query}", encoded)
                : (customSearchUrl + (customSearchUrl.contains("?") ? "&q=" : "?q=") + encoded);
        HttpURLConnection conn = openConnection(endpoint, "GET");
        conn.setRequestProperty("Accept", "application/json");
        if (customSearchApiKey != null) {
            conn.setRequestProperty("Authorization", "Bearer " + customSearchApiKey);
        }
        try {
            int status = conn.getResponseCode();
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = stream == null ? "" : readBounded(stream, 256 * 1024);
            ObjectNode root = CliJson.parseObjectOrNull(body);
            List<Map<String, Object>> results = new ArrayList<Map<String, Object>>();
            ArrayNode arr = root == null ? null : CliJson.getArray(root, "results");
            if (arr == null && root != null) {
                arr = CliJson.getArray(root, "items");
            }
            if (arr != null) {
                for (JsonNode n : arr) {
                    if (results.size() >= maxResults) break;
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    item.put("title", n.path("title").asText(""));
                    item.put("url", n.has("url") ? n.path("url").asText("") : n.path("link").asText(""));
                    item.put("snippet", n.has("snippet") ? n.path("snippet").asText("") : n.path("content").asText(""));
                    results.add(item);
                }
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("query", query);
            out.put("engine", "custom");
            out.put("status", Integer.valueOf(status));
            out.put("count", Integer.valueOf(results.size()));
            out.put("results", results);
            return out;
        } finally {
            conn.disconnect();
        }
    }

    private Map<String, Object> searchDuckDuckGo(String query, int maxResults) throws IOException {
        String encoded = URLEncoder.encode(query, "UTF-8");
        String endpoint = "https://html.duckduckgo.com/html/?q=" + encoded;
        HttpURLConnection conn = openConnection(endpoint, "GET");
        try {
            int status = conn.getResponseCode();
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String html = stream == null ? "" : readBounded(stream, 256 * 1024);
            List<Map<String, Object>> results = parseDuckDuckGoHtml(html, maxResults);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("query", query);
            out.put("engine", "duckduckgo");
            out.put("status", Integer.valueOf(status));
            out.put("count", Integer.valueOf(results.size()));
            out.put("results", results);
            return out;
        } finally {
            conn.disconnect();
        }
    }

    static List<Map<String, Object>> parseDuckDuckGoHtml(String html, int maxResults) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (html == null || html.isEmpty()) {
            return list;
        }
        List<String> snippets = new ArrayList<String>();
        Matcher sm = DDG_SNIPPET_PATTERN.matcher(html);
        while (sm.find()) {
            String raw = sm.group(1) != null ? sm.group(1) : sm.group(2);
            snippets.add(decodeEntities(ANY_TAG.matcher(raw == null ? "" : raw).replaceAll("")).trim());
        }
        Matcher m = DDG_RESULT_PATTERN.matcher(html);
        int idx = 0;
        while (m.find() && list.size() < maxResults) {
            String href = decodeEntities(m.group(1));
            String title = decodeEntities(ANY_TAG.matcher(m.group(2)).replaceAll("")).trim();
            if (title.isEmpty()) {
                idx++;
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("title", title);
            item.put("url", cleanDuckDuckGoUrl(href));
            item.put("snippet", idx < snippets.size() ? snippets.get(idx) : "");
            list.add(item);
            idx++;
        }
        return list;
    }

    private String resolveTavilyKey() {
        return tavilyApiKey != null ? tavilyApiKey : trimToNull(System.getenv("TAVILY_API_KEY"));
    }

    private String resolveSearxngUrl() {
        return searxngUrl != null ? searxngUrl : trimToNull(System.getenv("SEARXNG_URL"));
    }

    private String resolveBraveKey() {
        return braveApiKey != null ? braveApiKey : trimToNull(System.getenv("BRAVE_API_KEY"));
    }

    private String postJson(String endpoint, Object payload, String bearerToken) throws IOException {
        HttpURLConnection conn = openConnection(endpoint, "POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Accept", "application/json");
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        byte[] bytes = CliJson.toJson(payload).getBytes(StandardCharsets.UTF_8);
        try (OutputStream out = conn.getOutputStream()) {
            out.write(bytes);
        }
        try {
            int status = conn.getResponseCode();
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = stream == null ? "" : readBounded(stream, 256 * 1024);
            if (status >= 400) {
                throw new IOException("HTTP " + status + " from " + endpoint + ": " + body);
            }
            return body;
        } finally {
            conn.disconnect();
        }
    }

    private static String cleanDuckDuckGoUrl(String href) {
        if (href == null) return "";
        int uddg = href.indexOf("uddg=");
        if (uddg >= 0) {
            String rest = href.substring(uddg + 5);
            int amp = rest.indexOf('&');
            if (amp >= 0) rest = rest.substring(0, amp);
            try {
                return java.net.URLDecoder.decode(rest, "UTF-8");
            } catch (Exception ignored) {
                return rest;
            }
        }
        return href.startsWith("//") ? "https:" + href : href;
    }

    private HttpURLConnection openConnection(String targetUrl, String method) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(targetUrl).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestMethod(method);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept", "text/html,application/json,text/plain,*/*;q=0.8");
        return conn;
    }

    private static String readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        int read;
        while ((read = in.read(buf)) != -1) {
            int take = Math.min(read, maxBytes - total);
            if (take > 0) {
                out.write(buf, 0, take);
                total += take;
            }
            if (total >= maxBytes) break;
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static boolean isHtml(String contentType, String body) {
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("html")) return true;
        String sample = body == null ? "" : body.substring(0, Math.min(body.length(), 256)).toLowerCase(Locale.ROOT);
        return sample.contains("<html") || sample.contains("<!doctype html");
    }

    private static String extractTitle(String html) {
        if (html == null) return "";
        Matcher m = TITLE_PATTERN.matcher(html);
        if (!m.find()) return "";
        return decodeEntities(ANY_TAG.matcher(m.group(1)).replaceAll("")).replaceAll("\\s+", " ").trim();
    }

    static String htmlToReadableText(String html) {
        if (html == null || html.isEmpty()) return "";
        String stripped = SCRIPT_STYLE.matcher(html).replaceAll(" ");
        stripped = BLOCK_TAGS.matcher(stripped).replaceAll("\n");
        stripped = ANY_TAG.matcher(stripped).replaceAll(" ");
        stripped = decodeEntities(stripped);
        String[] lines = stripped.split("\n");
        StringBuilder sb = new StringBuilder();
        for (String rawLine : lines) {
            String clean = rawLine.replaceAll("[ \\t\\r]+", " ").trim();
            if (!clean.isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(clean);
            }
        }
        return sb.toString();
    }

    private static String decodeEntities(String text) {
        if (text == null) return "";
        return text.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ");
    }

    private static String normalizeChoice(String raw, String fallback, String... allowed) {
        if (raw == null || raw.trim().isEmpty()) return fallback;
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        for (String a : allowed) {
            if (a.equals(lower)) return a;
        }
        return fallback;
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}

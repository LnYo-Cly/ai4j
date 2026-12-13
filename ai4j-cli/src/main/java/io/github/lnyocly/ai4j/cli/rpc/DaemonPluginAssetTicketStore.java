package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.plugin.PluginManagerService;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Short-lived, plugin-scoped, read-only asset ticket store backing
 * {@code POST /plugins/<pluginId>/asset-ticket} and {@code GET /plugins/<pluginId>/assets/*}.
 *
 * <p>Solves opaque-origin {@code <iframe sandbox="allow-scripts">} asset loading in both Tauri
 * Desktop mode and Web-hosted HttpOnly Cookie mode without ever putting long-lived bearer tokens
 * in URLs. Tickets are stored strictly by SHA-256 hash, bound to one canonical {@code pluginId},
 * valid only for read-only {@code GET /plugins/<pluginId>/assets/*} during a short TTL window,
 * and NEVER accepted on {@code /api/*}, {@code /rpc}, {@code /harness/*}, {@code /event}, or any
 * other plugin's assets.</p>
 */
public final class DaemonPluginAssetTicketStore {

    public static final long DEFAULT_TTL_MS = 60_000L;
    public static final long MIN_TTL_MS = 1_000L;
    public static final long MAX_TTL_MS = 120_000L;
    public static final String TICKET_PREFIX = "ai4j_pat_";
    public static final String QUERY_PARAM = "assetTicket";
    private static final int MAX_ACTIVE_TICKETS = 512;

    private static final Pattern HTML_ASSET_ATTR_PATTERN = Pattern.compile(
            "(?i)(\\b(?:src|href)\\s*=\\s*)([\"'])([^\"'<>\\r\\n]+)([\"'])"
    );

    public enum VerifyStatus {
        VALID,
        WRONG_PLUGIN,
        INVALID_OR_EXPIRED
    }

    public static final class IssuedAssetTicket {
        private final String pluginId;
        private final String ticket;
        private final long expiresAtEpochMs;
        private final long ttlMillis;

        IssuedAssetTicket(String pluginId, String ticket, long expiresAtEpochMs, long ttlMillis) {
            this.pluginId = pluginId;
            this.ticket = ticket;
            this.expiresAtEpochMs = expiresAtEpochMs;
            this.ttlMillis = ttlMillis;
        }

        public String getPluginId() {
            return pluginId;
        }

        public String getTicket() {
            return ticket;
        }

        public long getExpiresAtEpochMs() {
            return expiresAtEpochMs;
        }

        public long getTtlMillis() {
            return ttlMillis;
        }

        public Map<String, Object> toResponseMap() {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("pluginId", pluginId);
            out.put("assetTicket", ticket);
            out.put("ticket", ticket);
            out.put("expiresAtEpochMs", Long.valueOf(expiresAtEpochMs));
            out.put("ttlSeconds", Long.valueOf(Math.max(1L, ttlMillis / 1000L)));
            return out;
        }
    }

    private static final class TicketRecord {
        final String pluginId;
        final long expiresAtEpochMs;

        TicketRecord(String pluginId, long expiresAtEpochMs) {
            this.pluginId = pluginId;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }
    }

    private final ConcurrentMap<String, TicketRecord> tickets = new ConcurrentHashMap<String, TicketRecord>();
    private final LongSupplier clockEpochMs;

    public DaemonPluginAssetTicketStore() {
        this(new LongSupplier() {
            @Override
            public long getAsLong() {
                return System.currentTimeMillis();
            }
        });
    }

    public DaemonPluginAssetTicketStore(LongSupplier clockEpochMs) {
        this.clockEpochMs = clockEpochMs == null ? new LongSupplier() {
            @Override
            public long getAsLong() {
                return System.currentTimeMillis();
            }
        } : clockEpochMs;
    }

    public IssuedAssetTicket issue(String pluginId, long requestedTtlMs) {
        String cleanPluginId = normalizePluginId(pluginId);
        if (cleanPluginId == null) {
            throw new IllegalArgumentException("Valid pluginId is required to issue an asset ticket");
        }
        long now = clockEpochMs.getAsLong();
        pruneExpired(now);
        if (tickets.size() >= MAX_ACTIVE_TICKETS) {
            evictOldest();
        }
        long ttl = requestedTtlMs <= 0L
                ? DEFAULT_TTL_MS
                : Math.max(MIN_TTL_MS, Math.min(MAX_TTL_MS, requestedTtlMs));
        long expiresAt = now + ttl;
        String plaintext = TICKET_PREFIX + StandaloneDaemonAuthSupport.generateSecureToken();
        String hash = MobileRemoteAccessService.sha256Hex(plaintext);
        tickets.put(hash, new TicketRecord(cleanPluginId, expiresAt));
        return new IssuedAssetTicket(cleanPluginId, plaintext, expiresAt, ttl);
    }

    public VerifyStatus verify(String rawTicket, String expectedPluginId) {
        String trimmed = trimToNull(rawTicket);
        String cleanPluginId = normalizePluginId(expectedPluginId);
        if (trimmed == null || cleanPluginId == null) {
            return VerifyStatus.INVALID_OR_EXPIRED;
        }
        long now = clockEpochMs.getAsLong();
        String hash = MobileRemoteAccessService.sha256Hex(trimmed);
        TicketRecord record = tickets.get(hash);
        if (record == null) {
            return VerifyStatus.INVALID_OR_EXPIRED;
        }
        if (now >= record.expiresAtEpochMs) {
            tickets.remove(hash, record);
            return VerifyStatus.INVALID_OR_EXPIRED;
        }
        if (!record.pluginId.equals(cleanPluginId)) {
            return VerifyStatus.WRONG_PLUGIN;
        }
        return VerifyStatus.VALID;
    }

    public int activeCount() {
        pruneExpired(clockEpochMs.getAsLong());
        return tickets.size();
    }

    /**
     * Parses {@code /plugins/<pluginId>/asset-ticket} and returns the canonical plugin ID, or {@code null}.
     */
    static String extractAssetTicketIssuePluginId(String path) {
        if (path == null || !path.startsWith("/plugins/") || !path.endsWith("/asset-ticket")) {
            return null;
        }
        String middle = path.substring("/plugins/".length(), path.length() - "/asset-ticket".length());
        if (middle.isEmpty() || middle.indexOf('/') >= 0) {
            return null;
        }
        return normalizePluginId(urlDecodeSafe(middle));
    }

    /**
     * Parses {@code /plugins/<pluginId>/assets/<relAsset>} and returns the canonical plugin ID, or {@code null}.
     */
    static String extractPluginAssetPluginId(String path) {
        if (path == null || !path.startsWith("/plugins/")) {
            return null;
        }
        String rest = path.substring("/plugins/".length());
        int marker = rest.indexOf("/assets/");
        if (marker <= 0) {
            return null;
        }
        String rawPluginId = rest.substring(0, marker);
        if (rawPluginId.indexOf('/') >= 0) {
            return null;
        }
        return normalizePluginId(urlDecodeSafe(rawPluginId));
    }

    /**
     * Extracts {@code assetTicket} from a {@code Referer} header pointing to the same plugin's
     * {@code /plugins/<pluginId>/assets/...} (or {@code /api/plugins/<pluginId>/assets/...}) URL.
     */
    static String extractTicketFromSamePluginReferer(String refererHeader, String expectedPluginId) {
        String cleanRef = trimToNull(refererHeader);
        String cleanExpected = normalizePluginId(expectedPluginId);
        if (cleanRef == null || cleanExpected == null) {
            return null;
        }
        try {
            URI uri = URI.create(cleanRef);
            String refPath = uri.getRawPath();
            if (refPath == null) {
                return null;
            }
            if (refPath.startsWith("/api/")) {
                refPath = refPath.substring("/api".length());
            }
            String refPluginId = extractPluginAssetPluginId(refPath);
            if (!cleanExpected.equals(refPluginId)) {
                return null;
            }
            String rawQuery = uri.getRawQuery();
            if (rawQuery == null || rawQuery.isEmpty()) {
                return null;
            }
            for (String pair : rawQuery.split("&")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = urlDecodeSafe(pair.substring(0, eq));
                if (QUERY_PARAM.equals(key)) {
                    return trimToNull(urlDecodeSafe(pair.substring(eq + 1)));
                }
            }
            return null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    /**
     * Propagates a validated plugin-scoped {@code assetTicket} onto relative or same-plugin HTML
     * {@code src}/{@code href} sub-resource references so opaque-origin sandboxed iframes can load
     * their own scripts, styles, and images without cookies or long-lived bearer tokens.
     */
    static byte[] rewriteHtmlAssetTicketRefs(byte[] rawBytes, String pluginId, String assetTicket) {
        String cleanTicket = trimToNull(assetTicket);
        String cleanPluginId = normalizePluginId(pluginId);
        if (rawBytes == null || rawBytes.length == 0 || cleanTicket == null || cleanPluginId == null) {
            return rawBytes;
        }
        String html = new String(rawBytes, StandardCharsets.UTF_8);
        String encodedTicket;
        try {
            encodedTicket = URLEncoder.encode(cleanTicket, "UTF-8");
        } catch (Exception ignored) {
            return rawBytes;
        }
        Matcher matcher = HTML_ASSET_ATTR_PATTERN.matcher(html);
        StringBuffer sb = new StringBuffer(html.length() + 128);
        boolean changed = false;
        while (matcher.find()) {
            String prefix = matcher.group(1);
            String quote = matcher.group(2);
            String target = matcher.group(3);
            String endQuote = matcher.group(4);
            String rewritten = appendAssetTicketIfSamePlugin(target, cleanPluginId, encodedTicket);
            if (!target.equals(rewritten)) {
                changed = true;
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement(prefix + quote + rewritten + endQuote));
        }
        if (!changed) {
            return rawBytes;
        }
        matcher.appendTail(sb);
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String appendAssetTicketIfSamePlugin(String rawTarget, String pluginId, String encodedTicket) {
        String target = rawTarget == null ? "" : rawTarget.trim();
        if (target.isEmpty() || target.startsWith("#") || target.startsWith("//")) {
            return rawTarget;
        }
        String lower = target.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http:") || lower.startsWith("https:") || lower.startsWith("data:")
                || lower.startsWith("blob:") || lower.startsWith("javascript:")
                || lower.startsWith("mailto:") || lower.startsWith("tel:") || lower.startsWith("about:")) {
            return rawTarget;
        }
        int hashIdx = target.indexOf('#');
        String beforeHash = hashIdx >= 0 ? target.substring(0, hashIdx) : target;
        String hashPart = hashIdx >= 0 ? target.substring(hashIdx) : "";
        int qIdx = beforeHash.indexOf('?');
        String pathPart = qIdx >= 0 ? beforeHash.substring(0, qIdx) : beforeHash;
        String queryPart = qIdx >= 0 ? beforeHash.substring(qIdx + 1) : "";

        if (pathPart.contains("..")) {
            return rawTarget;
        }
        if (pathPart.startsWith("/")) {
            String normalizedPath = pathPart.startsWith("/api/") ? pathPart.substring("/api".length()) : pathPart;
            String targetPluginId = extractPluginAssetPluginId(normalizedPath);
            if (!pluginId.equals(targetPluginId)) {
                return rawTarget;
            }
        }
        if (!queryPart.isEmpty()) {
            for (String pair : queryPart.split("&")) {
                int eq = pair.indexOf('=');
                String k = eq >= 0 ? pair.substring(0, eq) : pair;
                if (QUERY_PARAM.equals(k)) {
                    return rawTarget;
                }
            }
            return pathPart + "?" + queryPart + "&" + QUERY_PARAM + "=" + encodedTicket + hashPart;
        }
        return pathPart + "?" + QUERY_PARAM + "=" + encodedTicket + hashPart;
    }

    static String normalizePluginId(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            return null;
        }
        if (trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains("..")) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c <= 0x1F || c == 0x7F || Character.isWhitespace(c)) {
                return null;
            }
        }
        String sanitized = PluginManagerService.sanitizePluginId(trimmed);
        return sanitized == null || sanitized.isEmpty() ? null : sanitized;
    }

    private static String urlDecodeSafe(String value) {
        if (value == null) {
            return null;
        }
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (Exception ignored) {
            return null;
        }
    }

    private void pruneExpired(long now) {
        Iterator<Map.Entry<String, TicketRecord>> it = tickets.entrySet().iterator();
        while (it.hasNext()) {
            TicketRecord rec = it.next().getValue();
            if (rec == null || now >= rec.expiresAtEpochMs) {
                it.remove();
            }
        }
    }

    private void evictOldest() {
        String oldestKey = null;
        long oldestExpiry = Long.MAX_VALUE;
        for (Map.Entry<String, TicketRecord> entry : tickets.entrySet()) {
            TicketRecord rec = entry.getValue();
            if (rec != null && rec.expiresAtEpochMs < oldestExpiry) {
                oldestExpiry = rec.expiresAtEpochMs;
                oldestKey = entry.getKey();
            }
        }
        if (oldestKey != null) {
            tickets.remove(oldestKey);
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

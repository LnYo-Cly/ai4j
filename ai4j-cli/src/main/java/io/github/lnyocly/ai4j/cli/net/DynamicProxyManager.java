package io.github.lnyocly.ai4j.cli.net;

import okhttp3.Authenticator;
import okhttp3.Credentials;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.Route;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dynamic, OS-aware network proxy manager for AI4J CLI & Desktop daemon.
 *
 * <p>Solves stale-proxy failures when a user toggles their system proxy (e.g. Clash/Surge/V2Ray)
 * off or on while the daemon is running:
 * <ul>
 *   <li>Live-probes OS proxy state (macOS {@code scutil --proxy}, Windows Internet Settings registry,
 *       Linux environment variables) with a short TTL cache.</li>
 *   <li>Exposes per-scope {@link ProxySelector}s ({@link Scope#MODEL}, {@link Scope#PLUGIN_DOWNLOAD},
 *       {@link Scope#APP_UPDATE}) matching Magpie-style global + per-scope overrides.</li>
 *   <li>Tracks registered {@link OkHttpClient} pools so {@link #refreshNetworkEnvironment()}
 *       immediately invalidates the OS probe cache and evicts stale pooled connections before retry.</li>
 * </ul>
 */
public final class DynamicProxyManager {

    public enum Scope {
        MODEL,
        PLUGIN_DOWNLOAD,
        APP_UPDATE
    }

    private static final long DEFAULT_PROBE_TTL_MS = 3000L;
    private static final DynamicProxyManager INSTANCE = new DynamicProxyManager();
    private static final AtomicBoolean JVM_DEFAULT_INSTALLED = new AtomicBoolean(false);

    private final Object configLock = new Object();
    private final Object probeLock = new Object();
    private final List<WeakReference<OkHttpClient>> trackedClients = new ArrayList<WeakReference<OkHttpClient>>();

    private volatile NetworkProxyConfig config = NetworkProxyConfig.defaultConfig();
    private volatile SystemProxyProbe systemProxyProbe = SystemProxyProbe.DEFAULT;
    private volatile SystemProxySnapshot cachedSystemProxy;
    private volatile long cachedSystemProxyAtMs;
    private volatile long probeTtlMs = DEFAULT_PROBE_TTL_MS;

    public DynamicProxyManager() {
    }

    public static DynamicProxyManager getInstance() {
        return INSTANCE;
    }

    public void configureFromSection(Map<String, Object> sectionValues) {
        NetworkProxyConfig next = NetworkProxyConfig.fromMap(sectionValues);
        synchronized (configLock) {
            this.config = next;
        }
        refreshNetworkEnvironment();
    }

    public NetworkProxyConfig getConfig() {
        return config;
    }

    public static Map<String, Object> createDefaultSectionMap() {
        return NetworkProxyConfig.defaultConfig().toMap();
    }

    void setSystemProxyProbeForTests(SystemProxyProbe probe, long ttlMs) {
        this.systemProxyProbe = probe == null ? SystemProxyProbe.DEFAULT : probe;
        this.probeTtlMs = Math.max(0L, ttlMs);
        invalidateSystemProxyCache();
    }

    public void registerClient(OkHttpClient client) {
        if (client == null) {
            return;
        }
        synchronized (trackedClients) {
            Iterator<WeakReference<OkHttpClient>> it = trackedClients.iterator();
            while (it.hasNext()) {
                OkHttpClient existing = it.next().get();
                if (existing == null) {
                    it.remove();
                } else if (existing == client) {
                    return;
                }
            }
            trackedClients.add(new WeakReference<OkHttpClient>(client));
        }
    }

    public OkHttpClient.Builder applyTo(OkHttpClient.Builder builder, final Scope scope) {
        final Scope effectiveScope = scope == null ? Scope.MODEL : scope;
        builder.proxySelector(selectorForScope(effectiveScope));
        builder.proxyAuthenticator(new Authenticator() {
            @Override
            public Request authenticate(Route route, Response response) {
                if (response != null && response.request().header("Proxy-Authorization") != null) {
                    return null;
                }
                URI target = response == null ? null : response.request().url().uri();
                ParsedProxyEndpoint ep = resolveEndpoint(effectiveScope, target);
                if (ep == null || isBlank(ep.username)) {
                    return null;
                }
                String credential = Credentials.basic(ep.username, ep.password == null ? "" : ep.password);
                return response.request().newBuilder().header("Proxy-Authorization", credential).build();
            }
        });
        return builder;
    }

    public ProxySelector selectorForScope(final Scope scope) {
        final Scope effectiveScope = scope == null ? Scope.MODEL : scope;
        return new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                Proxy p = resolveJavaProxy(effectiveScope, uri);
                return Collections.singletonList(p == null ? Proxy.NO_PROXY : p);
            }

            @Override
            public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
                invalidateSystemProxyCache();
            }
        };
    }

    public Proxy resolveJavaProxy(Scope scope, URI uri) {
        ParsedProxyEndpoint ep = resolveEndpoint(scope, uri);
        return ep == null ? Proxy.NO_PROXY : ep.toJavaProxy();
    }

    public HttpURLConnection openConnection(URL url, Scope scope) throws IOException {
        URI uri = null;
        try {
            uri = url.toURI();
        } catch (Exception ignored) {
        }
        Proxy proxy = resolveJavaProxy(scope, uri);
        return (HttpURLConnection) url.openConnection(proxy == null ? Proxy.NO_PROXY : proxy);
    }

    public void installJvmDefaultProxySelector() {
        if (JVM_DEFAULT_INSTALLED.compareAndSet(false, true)) {
            ProxySelector.setDefault(selectorForScope(Scope.MODEL));
        }
    }

    /**
     * Forces an immediate OS proxy re-probe and evicts all tracked OkHttp idle connections
     * so retries after toggling system proxy off/on immediately switch network environments.
     */
    public void refreshNetworkEnvironment() {
        invalidateSystemProxyCache();
        List<OkHttpClient> snapshot = new ArrayList<OkHttpClient>();
        synchronized (trackedClients) {
            Iterator<WeakReference<OkHttpClient>> it = trackedClients.iterator();
            while (it.hasNext()) {
                OkHttpClient c = it.next().get();
                if (c == null) {
                    it.remove();
                } else {
                    snapshot.add(c);
                }
            }
        }
        for (OkHttpClient client : snapshot) {
            try {
                client.connectionPool().evictAll();
            } catch (RuntimeException ignored) {
            }
        }
    }

    public void invalidateSystemProxyCache() {
        synchronized (probeLock) {
            cachedSystemProxy = null;
            cachedSystemProxyAtMs = 0L;
        }
    }

    public Map<String, Object> handleHttpRoute(String method, String path, com.fasterxml.jackson.databind.JsonNode body) {
        if ("GET".equals(method) && "/network/proxy/status".equals(path)) {
            return buildStatusSnapshot();
        }
        if ("POST".equals(method) && "/network/proxy/test".equals(path)) {
            String mode = body != null && body.hasNonNull("mode") ? body.get("mode").asText() : null;
            String proxyUrl = body != null && body.hasNonNull("proxyUrl") ? body.get("proxyUrl").asText() : null;
            String targetUrl = body != null && body.hasNonNull("targetUrl") ? body.get("targetUrl").asText() : null;
            return testConnectivity(mode, proxyUrl, targetUrl);
        }
        return null;
    }

    public Map<String, Object> buildStatusSnapshot() {
        SystemProxySnapshot sys = detectSystemProxy(true);
        URI probeUri = URI.create("https://api.openai.com");
        ParsedProxyEndpoint modelEp = resolveEndpoint(Scope.MODEL, probeUri);
        ParsedProxyEndpoint pluginEp = resolveEndpoint(Scope.PLUGIN_DOWNLOAD, URI.create("https://github.com"));
        ParsedProxyEndpoint updateEp = resolveEndpoint(Scope.APP_UPDATE, URI.create("https://github.com"));

        Map<String, Object> status = new LinkedHashMap<String, Object>();
        status.put("detectedSystemProxy", sys.displayUrl());
        status.put("detectedSource", sys.source);
        status.put("systemProxyActive", Boolean.valueOf(sys.hasProxy()));
        status.put("effectiveModelProxy", modelEp == null ? null : modelEp.redactedUrl());
        status.put("effectivePluginProxy", pluginEp == null ? null : pluginEp.redactedUrl());
        status.put("effectiveUpdateProxy", updateEp == null ? null : updateEp.redactedUrl());
        status.put("config", config.toMap());
        return status;
    }

    public Map<String, Object> testConnectivity(String overrideMode, String overrideProxyUrl, String targetUrl) {
        String url = isBlank(targetUrl) ? "https://www.gstatic.com/generate_204" : targetUrl.trim();
        URI targetUri;
        try {
            targetUri = URI.create(url);
        } catch (IllegalArgumentException ex) {
            Map<String, Object> bad = new LinkedHashMap<String, Object>();
            bad.put("ok", Boolean.FALSE);
            bad.put("message", "Invalid test target URL: " + url);
            return bad;
        }

        ParsedProxyEndpoint endpoint;
        if (!isBlank(overrideProxyUrl)) {
            endpoint = ParsedProxyEndpoint.parse(overrideProxyUrl);
            if (endpoint == null) {
                Map<String, Object> bad = new LinkedHashMap<String, Object>();
                bad.put("ok", Boolean.FALSE);
                bad.put("message", "Invalid proxy URL format: " + overrideProxyUrl);
                return bad;
            }
        } else {
            String mode = isBlank(overrideMode) ? config.mode : overrideMode.trim().toLowerCase(Locale.ROOT);
            if ("off".equals(mode) || "direct".equals(mode)) {
                endpoint = null;
            } else if ("custom".equals(mode)) {
                endpoint = resolveCustomEndpoint(config.customProxyId, config.customProxyUrl);
            } else {
                SystemProxySnapshot sys = detectSystemProxy(true);
                endpoint = sys.resolveForUri(targetUri);
            }
        }

        OkHttpClient.Builder b = new OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS)
                .writeTimeout(6, TimeUnit.SECONDS)
                .proxy(endpoint == null ? Proxy.NO_PROXY : endpoint.toJavaProxy());
        if (endpoint != null && !isBlank(endpoint.username)) {
            final String cred = Credentials.basic(endpoint.username, endpoint.password == null ? "" : endpoint.password);
            b.proxyAuthenticator(new Authenticator() {
                @Override
                public Request authenticate(Route route, Response response) {
                    if (response != null && response.request().header("Proxy-Authorization") != null) {
                        return null;
                    }
                    return response.request().newBuilder().header("Proxy-Authorization", cred).build();
                }
            });
        }
        OkHttpClient testClient = b.build();
        long start = System.currentTimeMillis();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("targetUrl", url);
        out.put("effectiveProxy", endpoint == null ? "direct" : endpoint.redactedUrl());
        try {
            Request req = new Request.Builder().url(url).head().build();
            Response resp = testClient.newCall(req).execute();
            try {
                long elapsed = System.currentTimeMillis() - start;
                int code = resp.code();
                out.put("ok", Boolean.valueOf(code >= 200 && code < 500));
                out.put("statusCode", Integer.valueOf(code));
                out.put("latencyMs", Long.valueOf(elapsed));
                out.put("message", "HTTP " + code + " (" + elapsed + "ms)");
            } finally {
                resp.close();
            }
        } catch (Exception ex) {
            long elapsed = System.currentTimeMillis() - start;
            out.put("ok", Boolean.FALSE);
            out.put("latencyMs", Long.valueOf(elapsed));
            out.put("message", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        } finally {
            testClient.connectionPool().evictAll();
            testClient.dispatcher().executorService().shutdown();
        }
        return out;
    }

    ParsedProxyEndpoint resolveEndpoint(Scope scope, URI uri) {
        if (uri != null && shouldBypassHost(uri.getHost(), config.noProxy)) {
            return null;
        }
        NetworkProxyConfig cfg = this.config;
        String scopeMode = "inherit";
        String scopeProxyId = "";
        if (scope == Scope.PLUGIN_DOWNLOAD) {
            scopeMode = cfg.pluginDownloadMode;
            scopeProxyId = cfg.pluginDownloadProxyId;
        } else if (scope == Scope.APP_UPDATE) {
            scopeMode = cfg.appUpdateMode;
            scopeProxyId = cfg.appUpdateProxyId;
        }

        if ("direct".equals(scopeMode) || "off".equals(scopeMode)) {
            return null;
        }
        if ("custom".equals(scopeMode)) {
            return resolveCustomEndpoint(scopeProxyId, cfg.customProxyUrl);
        }

        // Inherit global policy
        if ("off".equals(cfg.mode) || "direct".equals(cfg.mode)) {
            return null;
        }
        if ("custom".equals(cfg.mode)) {
            return resolveCustomEndpoint(cfg.customProxyId, cfg.customProxyUrl);
        }
        SystemProxySnapshot sys = detectSystemProxy(false);
        return sys.resolveForUri(uri);
    }

    private ParsedProxyEndpoint resolveCustomEndpoint(String proxyId, String fallbackUrl) {
        NetworkProxyConfig cfg = this.config;
        if (!isBlank(proxyId)) {
            for (SavedProxyEntry entry : cfg.savedProxies) {
                if (proxyId.equals(entry.id) && !isBlank(entry.url)) {
                    ParsedProxyEndpoint parsed = ParsedProxyEndpoint.parse(entry.url);
                    if (parsed != null) {
                        return parsed;
                    }
                }
            }
        }
        if (!isBlank(fallbackUrl)) {
            return ParsedProxyEndpoint.parse(fallbackUrl);
        }
        if (!cfg.savedProxies.isEmpty()) {
            return ParsedProxyEndpoint.parse(cfg.savedProxies.get(0).url);
        }
        return null;
    }

    private SystemProxySnapshot detectSystemProxy(boolean forceRefresh) {
        long now = System.currentTimeMillis();
        SystemProxySnapshot cached = this.cachedSystemProxy;
        if (!forceRefresh && cached != null && (now - cachedSystemProxyAtMs) < probeTtlMs) {
            return cached;
        }
        synchronized (probeLock) {
            now = System.currentTimeMillis();
            if (!forceRefresh && cachedSystemProxy != null && (now - cachedSystemProxyAtMs) < probeTtlMs) {
                return cachedSystemProxy;
            }
            SystemProxySnapshot fresh = systemProxyProbe.probe();
            if (fresh == null) {
                fresh = SystemProxySnapshot.EMPTY;
            }
            cachedSystemProxy = fresh;
            cachedSystemProxyAtMs = now;
            return fresh;
        }
    }

    static boolean shouldBypassHost(String host, String noProxyCsv) {
        if (isBlank(host)) {
            return false;
        }
        String lower = host.trim().toLowerCase(Locale.ROOT);
        if ("localhost".equals(lower) || "127.0.0.1".equals(lower) || "::1".equals(lower)
                || "[::1]".equals(lower) || "0.0.0.0".equals(lower) || lower.endsWith(".local")) {
            return true;
        }
        if (isBlank(noProxyCsv)) {
            return false;
        }
        String[] parts = noProxyCsv.split("[,;\\s]+");
        for (String raw : parts) {
            String token = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            if (token.isEmpty()) {
                continue;
            }
            if ("*".equals(token) || lower.equals(token)) {
                return true;
            }
            if (token.startsWith("*.")) {
                String suffix = token.substring(1);
                if (lower.endsWith(suffix) || lower.equals(token.substring(2))) {
                    return true;
                }
            } else if (token.startsWith(".") && lower.endsWith(token)) {
                return true;
            }
        }
        return false;
    }

    static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    interface SystemProxyProbe {
        SystemProxySnapshot probe();

        SystemProxyProbe DEFAULT = new SystemProxyProbe() {
            @Override
            public SystemProxySnapshot probe() {
                return SystemProxyProber.probeLiveOs();
            }
        };
    }

    static SystemProxySnapshot parseMacScutilOutput(List<String> lines) {
        return SystemProxyProber.parseMacScutilOutput(lines);
    }

    static SystemProxySnapshot parseWindowsRegistryOutput(List<String> lines) {
        return SystemProxyProber.parseWindowsRegistryOutput(lines);
    }

    public static final class SavedProxyEntry {
        public final String id;
        public final String name;
        public final String url;

        public SavedProxyEntry(String id, String name, String url) {
            this.id = id;
            this.name = name;
            this.url = url;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", id);
            m.put("name", name);
            m.put("url", url);
            return m;
        }
    }

    public static final class NetworkProxyConfig {
        public final String mode;
        public final String customProxyId;
        public final String customProxyUrl;
        public final String pluginDownloadMode;
        public final String pluginDownloadProxyId;
        public final String appUpdateMode;
        public final String appUpdateProxyId;
        public final String noProxy;
        public final List<SavedProxyEntry> savedProxies;

        public NetworkProxyConfig(String mode,
                                  String customProxyId,
                                  String customProxyUrl,
                                  String pluginDownloadMode,
                                  String pluginDownloadProxyId,
                                  String appUpdateMode,
                                  String appUpdateProxyId,
                                  String noProxy,
                                  List<SavedProxyEntry> savedProxies) {
            this.mode = normalizeGlobalMode(mode);
            this.customProxyId = customProxyId == null ? "" : customProxyId.trim();
            this.customProxyUrl = customProxyUrl == null ? "" : customProxyUrl.trim();
            this.pluginDownloadMode = normalizeScopeMode(pluginDownloadMode);
            this.pluginDownloadProxyId = pluginDownloadProxyId == null ? "" : pluginDownloadProxyId.trim();
            this.appUpdateMode = normalizeScopeMode(appUpdateMode);
            this.appUpdateProxyId = appUpdateProxyId == null ? "" : appUpdateProxyId.trim();
            this.noProxy = noProxy == null ? "127.0.0.1,localhost,::1" : noProxy.trim();
            this.savedProxies = savedProxies == null
                    ? Collections.<SavedProxyEntry>emptyList()
                    : Collections.unmodifiableList(new ArrayList<SavedProxyEntry>(savedProxies));
        }

        public static NetworkProxyConfig defaultConfig() {
            return new NetworkProxyConfig("auto", "", "", "inherit", "", "inherit", "",
                    "127.0.0.1,localhost,::1", Collections.<SavedProxyEntry>emptyList());
        }

        @SuppressWarnings("unchecked")
        public static NetworkProxyConfig fromMap(Map<String, Object> raw) {
            if (raw == null) {
                return defaultConfig();
            }
            List<SavedProxyEntry> entries = new ArrayList<SavedProxyEntry>();
            Object rawList = raw.get("savedProxies");
            if (rawList instanceof List) {
                int idx = 1;
                for (Object item : (List<Object>) rawList) {
                    if (!(item instanceof Map)) {
                        continue;
                    }
                    Map<String, Object> m = (Map<String, Object>) item;
                    String url = str(m.get("url"), "");
                    if (isBlank(url)) {
                        continue;
                    }
                    String id = str(m.get("id"), "proxy-" + idx);
                    String name = str(m.get("name"), url);
                    entries.add(new SavedProxyEntry(id, name, url));
                    idx++;
                }
            }
            return new NetworkProxyConfig(
                    str(raw.get("mode"), "auto"),
                    str(raw.get("customProxyId"), ""),
                    str(raw.get("customProxyUrl"), ""),
                    str(raw.get("pluginDownloadMode"), "inherit"),
                    str(raw.get("pluginDownloadProxyId"), ""),
                    str(raw.get("appUpdateMode"), "inherit"),
                    str(raw.get("appUpdateProxyId"), ""),
                    str(raw.get("noProxy"), "127.0.0.1,localhost,::1"),
                    entries
            );
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("mode", mode);
            m.put("customProxyId", customProxyId);
            m.put("customProxyUrl", customProxyUrl);
            m.put("pluginDownloadMode", pluginDownloadMode);
            m.put("pluginDownloadProxyId", pluginDownloadProxyId);
            m.put("appUpdateMode", appUpdateMode);
            m.put("appUpdateProxyId", appUpdateProxyId);
            m.put("noProxy", noProxy);
            List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
            for (SavedProxyEntry e : savedProxies) {
                list.add(e.toMap());
            }
            m.put("savedProxies", list);
            return m;
        }

        private static String normalizeGlobalMode(String raw) {
            String s = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            if ("off".equals(s) || "direct".equals(s)) {
                return "off";
            }
            if ("custom".equals(s)) {
                return "custom";
            }
            return "auto";
        }

        private static String normalizeScopeMode(String raw) {
            String s = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            if ("direct".equals(s) || "off".equals(s)) {
                return "direct";
            }
            if ("custom".equals(s)) {
                return "custom";
            }
            return "inherit";
        }

        private static String str(Object o, String fallback) {
            if (o == null) {
                return fallback;
            }
            String s = String.valueOf(o).trim();
            return s.isEmpty() ? fallback : s;
        }
    }

    static final class SystemProxySnapshot {
        static final SystemProxySnapshot EMPTY = new SystemProxySnapshot("none", null, null, null, "");

        final String source;
        final ParsedProxyEndpoint http;
        final ParsedProxyEndpoint https;
        final ParsedProxyEndpoint socks;
        final String bypassCsv;

        SystemProxySnapshot(String source,
                            ParsedProxyEndpoint http,
                            ParsedProxyEndpoint https,
                            ParsedProxyEndpoint socks,
                            String bypassCsv) {
            this.source = source == null ? "none" : source;
            this.http = http;
            this.https = https;
            this.socks = socks;
            this.bypassCsv = bypassCsv == null ? "" : bypassCsv;
        }

        boolean hasProxy() {
            return http != null || https != null || socks != null;
        }

        String displayUrl() {
            if (https != null) return https.redactedUrl();
            if (http != null) return http.redactedUrl();
            if (socks != null) return socks.redactedUrl();
            return null;
        }

        ParsedProxyEndpoint resolveForUri(URI uri) {
            if (!hasProxy()) {
                return null;
            }
            if (uri != null && shouldBypassHost(uri.getHost(), bypassCsv)) {
                return null;
            }
            String scheme = uri == null || uri.getScheme() == null ? "https" : uri.getScheme().toLowerCase(Locale.ROOT);
            if ("https".equals(scheme)) {
                if (https != null) return https;
                if (http != null) return http;
                return socks;
            }
            if (http != null) return http;
            if (https != null) return https;
            return socks;
        }
    }

    static final class ParsedProxyEndpoint {
        final String scheme;
        final String host;
        final int port;
        final String username;
        final String password;

        private ParsedProxyEndpoint(String scheme, String host, int port, String username, String password) {
            this.scheme = scheme;
            this.host = host;
            this.port = port;
            this.username = username;
            this.password = password;
        }

        static ParsedProxyEndpoint of(String scheme, String host, int port) {
            if (isBlank(host) || port <= 0 || port > 65535) {
                return null;
            }
            return new ParsedProxyEndpoint(scheme == null ? "http" : scheme.toLowerCase(Locale.ROOT), host.trim(), port, null, null);
        }

        static ParsedProxyEndpoint parse(String rawUrl) {
            if (isBlank(rawUrl)) {
                return null;
            }
            String trimmed = rawUrl.trim();
            if (!trimmed.contains("://")) {
                trimmed = "http://" + trimmed;
            }
            try {
                URI uri = URI.create(trimmed);
                String scheme = uri.getScheme() == null ? "http" : uri.getScheme().toLowerCase(Locale.ROOT);
                String host = uri.getHost();
                int port = uri.getPort();
                if (isBlank(host)) {
                    return null;
                }
                if (port <= 0) {
                    port = scheme.startsWith("socks") ? 1080 : ("https".equals(scheme) ? 443 : 80);
                }
                String user = null;
                String pass = null;
                String userInfo = uri.getUserInfo();
                if (!isBlank(userInfo)) {
                    int colon = userInfo.indexOf(':');
                    if (colon >= 0) {
                        user = userInfo.substring(0, colon);
                        pass = userInfo.substring(colon + 1);
                    } else {
                        user = userInfo;
                    }
                }
                return new ParsedProxyEndpoint(scheme, host, port, user, pass);
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }

        Proxy toJavaProxy() {
            Proxy.Type type = scheme.startsWith("socks") ? Proxy.Type.SOCKS : Proxy.Type.HTTP;
            return new Proxy(type, InetSocketAddress.createUnresolved(host, port));
        }

        String redactedUrl() {
            String normalizedScheme = scheme.startsWith("socks") ? "socks5" : "http";
            return normalizedScheme + "://" + host + ":" + port;
        }
    }
}

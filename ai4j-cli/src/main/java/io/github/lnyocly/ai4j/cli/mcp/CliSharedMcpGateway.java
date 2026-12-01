package io.github.lnyocly.ai4j.cli.mcp;

import io.github.lnyocly.ai4j.mcp.entity.McpToolDefinition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Daemon-level shared MCP Gateway pool with connection reuse and failure circuit-breaker.
 *
 * <p>Avoids spawning duplicate global MCP subprocesses/connections across multiple workspaces
 * (Local, GitHub, Cloud, Upload, SSH) and prevents offline/broken MCP servers from repeatedly
 * stalling first-turn preparation on every workspace switch.
 */
public final class CliSharedMcpGateway {

    private static final long CIRCUIT_BREAKER_COOLDOWN_MS = 60_000L;
    private static final CliSharedMcpGateway GLOBAL = new CliSharedMcpGateway();

    private final ConcurrentMap<String, PooledEntry> entries = new ConcurrentHashMap<String, PooledEntry>();
    private final AtomicInteger reuseHits = new AtomicInteger(0);

    private CliSharedMcpGateway() {
    }

    public static CliSharedMcpGateway getGlobal() {
        return GLOBAL;
    }

    static CliSharedMcpGateway createIsolatedForTest() {
        return new CliSharedMcpGateway();
    }

    static String buildServerSignature(CliResolvedMcpServer server) {
        if (server == null || server.getDefinition() == null) {
            return server == null ? "" : String.valueOf(server.getName());
        }
        CliMcpServerDefinition d = server.getDefinition();
        StringBuilder sb = new StringBuilder();
        sb.append(safe(server.getName())).append('|')
                .append(safe(d.getType())).append('|')
                .append(safe(d.getUrl())).append('|')
                .append(safe(d.getCommand())).append('|');
        if (d.getArgs() != null) {
            for (String a : d.getArgs()) {
                sb.append(safe(a)).append('\u001f');
            }
        }
        sb.append('|');
        if (d.getEnv() != null && !d.getEnv().isEmpty()) {
            List<String> keys = new ArrayList<String>(d.getEnv().keySet());
            Collections.sort(keys);
            for (String k : keys) {
                sb.append(k).append('=').append(safe(d.getEnv().get(k))).append('\u001f');
            }
        }
        sb.append('|');
        if (d.getHeaders() != null && !d.getHeaders().isEmpty()) {
            List<String> keys = new ArrayList<String>(d.getHeaders().keySet());
            Collections.sort(keys);
            for (String k : keys) {
                sb.append(k).append('=').append(safe(d.getHeaders().get(k))).append('\u001f');
            }
        }
        return sb.toString();
    }

    /**
     * Checks whether a healthy pooled session already exists or an active circuit-breaker
     * cooldown applies for the given server.
     */
    LookupResult lookup(CliResolvedMcpServer server) {
        String sig = buildServerSignature(server);
        PooledEntry entry = entries.get(sig);
        if (entry == null) {
            return LookupResult.miss(sig);
        }
        long now = System.currentTimeMillis();
        synchronized (entry) {
            if (entry.connected && entry.session != null) {
                reuseHits.incrementAndGet();
                return LookupResult.hit(sig, new NonOwningSessionProxy(entry.session), entry.tools);
            }
            if (entry.retryAfterMs > now) {
                long remainSec = Math.max(1L, (entry.retryAfterMs - now + 999L) / 1000L);
                return LookupResult.circuitOpen(sig,
                        "MCP circuit open (retry in " + remainSec + "s): " + entry.lastError);
            }
        }
        return LookupResult.miss(sig);
    }

    /**
     * Stores a freshly connected MCP session and its discovered tool list in the shared pool.
     */
    CliMcpRuntimeManager.ClientSession registerConnected(String sig,
                                                         String serverName,
                                                         String transportType,
                                                         CliMcpRuntimeManager.ClientSession rawSession,
                                                         List<McpToolDefinition> tools) {
        PooledEntry entry = entries.computeIfAbsent(sig, new java.util.function.Function<String, PooledEntry>() {
            @Override
            public PooledEntry apply(String k) {
                return new PooledEntry(serverName, transportType);
            }
        });
        synchronized (entry) {
            if (entry.session != null && entry.session != rawSession) {
                closeQuietly(entry.session);
            }
            entry.session = rawSession;
            entry.tools = tools == null
                    ? Collections.<McpToolDefinition>emptyList()
                    : Collections.unmodifiableList(new ArrayList<McpToolDefinition>(tools));
            entry.connected = true;
            entry.lastError = null;
            entry.retryAfterMs = 0L;
            entry.updatedAtMs = System.currentTimeMillis();
        }
        return new NonOwningSessionProxy(rawSession);
    }

    /**
     * Opens the failure circuit-breaker for this server for {@link #CIRCUIT_BREAKER_COOLDOWN_MS}.
     */
    void recordFailure(String sig, String serverName, String transportType, String errorMessage) {
        PooledEntry entry = entries.computeIfAbsent(sig, new java.util.function.Function<String, PooledEntry>() {
            @Override
            public PooledEntry apply(String k) {
                return new PooledEntry(serverName, transportType);
            }
        });
        synchronized (entry) {
            if (entry.session != null) {
                closeQuietly(entry.session);
                entry.session = null;
            }
            entry.tools = Collections.emptyList();
            entry.connected = false;
            entry.lastError = errorMessage == null || errorMessage.trim().isEmpty() ? "connection failed" : errorMessage.trim();
            entry.retryAfterMs = System.currentTimeMillis() + CIRCUIT_BREAKER_COOLDOWN_MS;
            entry.updatedAtMs = System.currentTimeMillis();
        }
    }

    /**
     * Clears circuit breakers (optionally only failed entries, or all connections on full reset).
     */
    public void resetCircuitBreakers() {
        for (PooledEntry entry : entries.values()) {
            synchronized (entry) {
                if (!entry.connected) {
                    entry.retryAfterMs = 0L;
                }
            }
        }
    }

    public void invalidateServer(String serverName) {
        if (serverName == null || serverName.trim().isEmpty()) {
            return;
        }
        String target = serverName.trim();
        for (Map.Entry<String, PooledEntry> e : new ArrayList<Map.Entry<String, PooledEntry>>(entries.entrySet())) {
            PooledEntry entry = e.getValue();
            if (entry != null && target.equals(entry.serverName)) {
                synchronized (entry) {
                    if (entry.session != null) {
                        closeQuietly(entry.session);
                        entry.session = null;
                    }
                    entry.connected = false;
                    entry.tools = Collections.emptyList();
                }
                entries.remove(e.getKey(), entry);
            }
        }
    }

    void invalidateSignature(String sig) {
        if (sig == null) {
            return;
        }
        PooledEntry entry = entries.remove(sig);
        if (entry != null) {
            synchronized (entry) {
                if (entry.session != null) {
                    closeQuietly(entry.session);
                    entry.session = null;
                }
                entry.connected = false;
                entry.tools = Collections.emptyList();
            }
        }
    }

    public void closeAll() {
        for (PooledEntry entry : entries.values()) {
            synchronized (entry) {
                if (entry.session != null) {
                    closeQuietly(entry.session);
                    entry.session = null;
                }
                entry.connected = false;
                entry.tools = Collections.emptyList();
            }
        }
        entries.clear();
    }

    public Map<String, Object> snapshot() {
        long now = System.currentTimeMillis();
        List<Map<String, Object>> servers = new ArrayList<Map<String, Object>>();
        int connectedCount = 0;
        int circuitOpenCount = 0;
        for (PooledEntry entry : entries.values()) {
            synchronized (entry) {
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("name", entry.serverName);
                row.put("transport", entry.transportType);
                row.put("connected", Boolean.valueOf(entry.connected));
                row.put("toolCount", Integer.valueOf(entry.tools.size()));
                boolean open = !entry.connected && entry.retryAfterMs > now;
                row.put("circuitOpen", Boolean.valueOf(open));
                if (open) {
                    circuitOpenCount++;
                    row.put("retryAfterMs", Long.valueOf(Math.max(0L, entry.retryAfterMs - now)));
                }
                if (entry.connected) {
                    connectedCount++;
                }
                if (entry.lastError != null) {
                    row.put("lastError", entry.lastError);
                }
                row.put("updatedAtMs", Long.valueOf(entry.updatedAtMs));
                servers.add(row);
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("pooledServers", Integer.valueOf(servers.size()));
        out.put("connectedCount", Integer.valueOf(connectedCount));
        out.put("circuitOpenCount", Integer.valueOf(circuitOpenCount));
        out.put("reuseHits", Integer.valueOf(reuseHits.get()));
        out.put("servers", servers);
        return out;
    }

    private static void closeQuietly(CliMcpRuntimeManager.ClientSession session) {
        try {
            session.close();
        } catch (Exception ignored) {
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static final class PooledEntry {
        final String serverName;
        final String transportType;
        CliMcpRuntimeManager.ClientSession session;
        List<McpToolDefinition> tools = Collections.emptyList();
        boolean connected;
        String lastError;
        long retryAfterMs;
        long updatedAtMs;

        PooledEntry(String serverName, String transportType) {
            this.serverName = serverName;
            this.transportType = transportType;
        }
    }

    static final class LookupResult {
        final String signature;
        final boolean hit;
        final boolean circuitOpen;
        final CliMcpRuntimeManager.ClientSession session;
        final List<McpToolDefinition> tools;
        final String errorMessage;

        private LookupResult(String signature,
                             boolean hit,
                             boolean circuitOpen,
                             CliMcpRuntimeManager.ClientSession session,
                             List<McpToolDefinition> tools,
                             String errorMessage) {
            this.signature = signature;
            this.hit = hit;
            this.circuitOpen = circuitOpen;
            this.session = session;
            this.tools = tools;
            this.errorMessage = errorMessage;
        }

        static LookupResult miss(String sig) {
            return new LookupResult(sig, false, false, null, null, null);
        }

        static LookupResult hit(String sig,
                                CliMcpRuntimeManager.ClientSession session,
                                List<McpToolDefinition> tools) {
            return new LookupResult(sig, true, false, session, tools, null);
        }

        static LookupResult circuitOpen(String sig, String error) {
            return new LookupResult(sig, false, true, null, null, error);
        }
    }

    private static final class NonOwningSessionProxy implements CliMcpRuntimeManager.ClientSession {
        private final CliMcpRuntimeManager.ClientSession delegate;

        NonOwningSessionProxy(CliMcpRuntimeManager.ClientSession delegate) {
            this.delegate = delegate;
        }

        @Override
        public void connect() {
            // Already connected in shared gateway pool
        }

        @Override
        public List<McpToolDefinition> listTools() throws Exception {
            return delegate.listTools();
        }

        @Override
        public String callTool(String toolName, Object arguments) throws Exception {
            return delegate.callTool(toolName, arguments);
        }

        @Override
        public void close() {
            // Non-owning lease: lifecycle managed by CliSharedMcpGateway
        }
    }
}

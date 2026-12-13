package io.github.lnyocly.ai4j.cli.rpc;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.LongSupplier;

/**
 * Short-lived, single-use SSE ticket store backing {@code POST /events/ticket} and
 * {@code GET /event?ticket=...}.
 *
 * <p>Eliminates long-lived daemon bearer tokens from SSE / {@code EventSource} query strings.
 * Tickets are stored strictly by SHA-256 hash, bound to the issuing {@link DaemonAuthContext}
 * (and optional workspace), expire within 15-30 seconds, and are atomically consumed on first use.</p>
 */
public final class DaemonSseTicketStore {

    public static final long DEFAULT_TTL_MS = 20_000L;
    public static final long MIN_TTL_MS = 1_000L;
    public static final long MAX_TTL_MS = 30_000L;
    public static final String TICKET_PREFIX = "ai4j_sse_";
    private static final int MAX_ACTIVE_TICKETS = 512;

    public static final class IssuedSseTicket {
        private final String ticket;
        private final long expiresAtEpochMs;
        private final long ttlMillis;

        IssuedSseTicket(String ticket, long expiresAtEpochMs, long ttlMillis) {
            this.ticket = ticket;
            this.expiresAtEpochMs = expiresAtEpochMs;
            this.ttlMillis = ttlMillis;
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
            out.put("ticket", ticket);
            out.put("expiresAtEpochMs", Long.valueOf(expiresAtEpochMs));
            out.put("ttlSeconds", Long.valueOf(Math.max(1L, ttlMillis / 1000L)));
            return out;
        }
    }

    public static final class ConsumedTicket {
        private final DaemonAuthContext authContext;
        private final String workspace;

        ConsumedTicket(DaemonAuthContext authContext, String workspace) {
            this.authContext = authContext;
            this.workspace = workspace;
        }

        public DaemonAuthContext getAuthContext() {
            return authContext;
        }

        public String getWorkspace() {
            return workspace;
        }
    }

    private static final class TicketRecord {
        final DaemonAuthContext authContext;
        final String workspace;
        final long expiresAtEpochMs;

        TicketRecord(DaemonAuthContext authContext, String workspace, long expiresAtEpochMs) {
            this.authContext = authContext;
            this.workspace = workspace;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }
    }

    private final ConcurrentMap<String, TicketRecord> tickets = new ConcurrentHashMap<String, TicketRecord>();
    private final LongSupplier clockEpochMs;

    public DaemonSseTicketStore() {
        this(new LongSupplier() {
            @Override
            public long getAsLong() {
                return System.currentTimeMillis();
            }
        });
    }

    public DaemonSseTicketStore(LongSupplier clockEpochMs) {
        this.clockEpochMs = clockEpochMs == null ? new LongSupplier() {
            @Override
            public long getAsLong() {
                return System.currentTimeMillis();
            }
        } : clockEpochMs;
    }

    public IssuedSseTicket issue(DaemonAuthContext authContext, String workspace) {
        return issue(authContext, workspace, DEFAULT_TTL_MS);
    }

    public IssuedSseTicket issue(DaemonAuthContext authContext, String workspace, long requestedTtlMs) {
        if (authContext == null) {
            throw new IllegalArgumentException("Authenticated DaemonAuthContext is required to issue SSE ticket");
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
        DaemonAuthContext ticketContext = authContext.withAuthMechanism("sse_ticket");
        tickets.put(hash, new TicketRecord(ticketContext, trimToNull(workspace), expiresAt));
        return new IssuedSseTicket(plaintext, expiresAt, ttl);
    }

    /**
     * Atomically consumes a single-use SSE ticket. Returns {@code null} if unknown,
     * already redeemed, or expired.
     */
    public ConsumedTicket consume(String rawTicket) {
        String trimmed = trimToNull(rawTicket);
        if (trimmed == null) {
            return null;
        }
        long now = clockEpochMs.getAsLong();
        String hash = MobileRemoteAccessService.sha256Hex(trimmed);
        TicketRecord record = tickets.remove(hash);
        if (record == null) {
            return null;
        }
        if (now >= record.expiresAtEpochMs) {
            return null;
        }
        return new ConsumedTicket(record.authContext, record.workspace);
    }

    public int activeCount() {
        pruneExpired(clockEpochMs.getAsLong());
        return tickets.size();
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

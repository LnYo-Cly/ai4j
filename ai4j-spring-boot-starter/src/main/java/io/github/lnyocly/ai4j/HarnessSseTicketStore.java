package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Short-lived, single-use SSE stream ticket store avoiding long-lived Bearer tokens in URL query strings.
 */
final class HarnessSseTicketStore {

    static final long DEFAULT_TTL_MILLIS = 30_000L;
    private static final int MAX_ACTIVE_TICKETS = 4096;

    private final SecureRandom secureRandom = new SecureRandom();
    private final ConcurrentHashMap<String, IssuedTicket> tickets = new ConcurrentHashMap<String, IssuedTicket>();
    private final long ttlMillis;

    HarnessSseTicketStore() {
        this(DEFAULT_TTL_MILLIS);
    }

    HarnessSseTicketStore(long ttlMillis) {
        this.ttlMillis = ttlMillis > 0L ? ttlMillis : DEFAULT_TTL_MILLIS;
    }

    IssuedTicket issue(AuthPrincipal principal, String tenantId) {
        return issue(principal, tenantId, null);
    }

    IssuedTicket issue(AuthPrincipal principal, String tenantId, String projectId) {
        if (principal == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "authenticated principal is required to issue SSE ticket");
        }
        long now = System.currentTimeMillis();
        pruneExpired(now);
        if (tickets.size() >= MAX_ACTIVE_TICKETS) {
            // Evict oldest/first entry to bound memory safely.
            Iterator<String> it = tickets.keySet().iterator();
            if (it.hasNext()) {
                tickets.remove(it.next());
            }
        }
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        String token = "sse_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long expiresAt = now + ttlMillis;
        String normProject = HarnessProjectScopeGuard.normalizeProjectId(projectId);
        IssuedTicket issued = new IssuedTicket(
                token, principal, tenantId, normProject, expiresAt, Math.max(1L, ttlMillis / 1000L));
        tickets.put(token, issued);
        return issued;
    }

    IssuedTicket consume(String ticket) {
        String trimmed = ticket == null ? null : ticket.trim();
        if (trimmed == null || trimmed.isEmpty()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "SSE ticket is required");
        }
        IssuedTicket entry = tickets.remove(trimmed);
        long now = System.currentTimeMillis();
        if (entry == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "SSE ticket is invalid or already consumed");
        }
        if (entry.expiresAtEpochMs <= now) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_TOKEN_EXPIRED,
                    "SSE ticket has expired");
        }
        return entry;
    }

    private void pruneExpired(long now) {
        for (Map.Entry<String, IssuedTicket> e : tickets.entrySet()) {
            if (e.getValue() == null || e.getValue().expiresAtEpochMs <= now) {
                tickets.remove(e.getKey(), e.getValue());
            }
        }
    }

    static final class IssuedTicket {
        final String ticket;
        final AuthPrincipal principal;
        final String tenantId;
        final String projectId;
        final long expiresAtEpochMs;
        final long ttlSeconds;

        IssuedTicket(String ticket,
                     AuthPrincipal principal,
                     String tenantId,
                     String projectId,
                     long expiresAtEpochMs,
                     long ttlSeconds) {
            this.ticket = ticket;
            this.principal = principal;
            this.tenantId = tenantId;
            this.projectId = projectId;
            this.expiresAtEpochMs = expiresAtEpochMs;
            this.ttlSeconds = ttlSeconds;
        }
    }
}

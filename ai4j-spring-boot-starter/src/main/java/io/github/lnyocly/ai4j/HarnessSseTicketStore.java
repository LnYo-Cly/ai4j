package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Short-lived, single-use, stateless multi-replica SSE stream ticket store avoiding long-lived
 * Bearer tokens in URL query strings.
 *
 * <p>When backed by a durable {@link HarnessIncrementalStore} (PostgreSQL FORCE RLS / H2), tickets
 * are encoded with a tenant prefix ({@code sse_<b64url(tenantId)>.<secret>}) and persisted in
 * {@code ai4j_harness_entities} under {@code entity_type = 'SSE_TICKET'} so {@code POST /events/ticket}
 * on Replica A can be atomically consumed once by {@code GET /events/stream?ticket=...} on Replica B
 * with zero sticky sessions.</p>
 */
final class HarnessSseTicketStore {

    static final long DEFAULT_TTL_MILLIS = 30_000L;
    static final String ENTITY_TYPE_SSE_TICKET = "SSE_TICKET";
    private static final String TICKET_PREFIX = "sse_";
    private static final int MAX_ACTIVE_TICKETS = 4096;

    private final SecureRandom secureRandom = new SecureRandom();
    private final ConcurrentHashMap<String, IssuedTicket> memoryTickets = new ConcurrentHashMap<String, IssuedTicket>();
    private final HarnessStore store;
    private final long ttlMillis;

    HarnessSseTicketStore() {
        this(null, DEFAULT_TTL_MILLIS);
    }

    HarnessSseTicketStore(long ttlMillis) {
        this(null, ttlMillis);
    }

    HarnessSseTicketStore(HarnessStore store) {
        this(store, DEFAULT_TTL_MILLIS);
    }

    HarnessSseTicketStore(HarnessStore store, long ttlMillis) {
        this.store = store;
        this.ttlMillis = ttlMillis > 0L ? ttlMillis : DEFAULT_TTL_MILLIS;
    }

    private boolean supportsDurableTickets() {
        return store instanceof HarnessIncrementalStore
                && ((HarnessIncrementalStore) store).getDialect() != null;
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
        final String normTenant = TenantContext.normalizeTenantId(tenantId != null ? tenantId : principal.getTenantId());
        final long now = System.currentTimeMillis();
        final long expiresAt = now + ttlMillis;
        final String normProject = HarnessProjectScopeGuard.normalizeProjectId(projectId);
        final String token = encodeTicket(normTenant);
        final IssuedTicket issued = new IssuedTicket(
                token, principal, normTenant, normProject, expiresAt, Math.max(1L, ttlMillis / 1000L));

        if (supportsDurableTickets()) {
            final HarnessIncrementalStore inc = (HarnessIncrementalStore) store;
            final String entityId = ticketEntityId(token);
            final StoredTicketPayload payload = StoredTicketPayload.from(issued);
            try (TenantContext.Scope ignored = TenantContext.open(normTenant)) {
                inc.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                    @Override
                    public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord entity = HarnessEntityRecord.builder()
                                .tenantId(ctx.getTenantId())
                                .harnessId(ctx.getHarnessId())
                                .entityType(ENTITY_TYPE_SSE_TICKET)
                                .entityId(entityId)
                                .entityVersion(1L)
                                .refId(principal.getPrincipalId())
                                .status("ACTIVE")
                                .updatedAtEpochMs(now)
                                .payloadJson(HarnessJson.toJson(payload))
                                .build();
                        ctx.upsertEntity(entity);
                        return null;
                    }
                });
            }
            return issued;
        }

        pruneExpired(now);
        if (memoryTickets.size() >= MAX_ACTIVE_TICKETS) {
            Iterator<String> it = memoryTickets.keySet().iterator();
            if (it.hasNext()) {
                memoryTickets.remove(it.next());
            }
        }
        memoryTickets.put(token, issued);
        return issued;
    }

    IssuedTicket consume(String ticket) {
        final String trimmed = ticket == null ? null : ticket.trim();
        if (trimmed == null || trimmed.isEmpty()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "SSE ticket is required");
        }
        final long now = System.currentTimeMillis();
        if (supportsDurableTickets()) {
            final String tenantId = extractTenantFromTicket(trimmed);
            if (tenantId == null) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                        "SSE ticket is invalid or already consumed");
            }
            final HarnessIncrementalStore inc = (HarnessIncrementalStore) store;
            final String entityId = ticketEntityId(trimmed);
            try (TenantContext.Scope ignored = TenantContext.open(tenantId)) {
                return inc.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<IssuedTicket>() {
                    @Override
                    public IssuedTicket execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord entity = ctx.getEntity(ENTITY_TYPE_SSE_TICKET, entityId);
                        if (entity == null || !"ACTIVE".equals(entity.getStatus()) || entity.getPayloadJson() == null) {
                            throw new HarnessAuthorizationException(
                                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                                    "SSE ticket is invalid or already consumed");
                        }
                        StoredTicketPayload payload = HarnessJson.fromJson(entity.getPayloadJson(), StoredTicketPayload.class);
                        if (payload == null) {
                            throw new HarnessAuthorizationException(
                                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                                    "SSE ticket payload invalid");
                        }
                        // Atomically CAS ACTIVE -> CONSUMED via optimistic entityVersion lock so concurrent
                        // cross-replica replays under PostgreSQL READ COMMITTED strictly allow at most 1 consumer.
                        HarnessEntityRecord consumed = entity.toBuilder()
                                .entityVersion(entity.getEntityVersion() + 1L)
                                .status("CONSUMED")
                                .updatedAtEpochMs(now)
                                .build();
                        try {
                            ctx.updateEntityOptimistic(consumed, entity.getEntityVersion());
                        } catch (HarnessConflictException conflict) {
                            throw new HarnessAuthorizationException(
                                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                                    "SSE ticket is invalid or already consumed");
                        }
                        if (payload.expiresAtEpochMs <= now) {
                            throw new HarnessAuthorizationException(
                                    HarnessAuthorizationException.ERROR_TOKEN_EXPIRED,
                                    "SSE ticket has expired");
                        }
                        return payload.toIssuedTicket(trimmed);
                    }
                });
            }
        }

        IssuedTicket entry = memoryTickets.remove(trimmed);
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

    private String encodeTicket(String tenantId) {
        String encodedTenant = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(tenantId.getBytes(StandardCharsets.UTF_8));
        byte[] bytes = new byte[24];
        secureRandom.nextBytes(bytes);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return TICKET_PREFIX + encodedTenant + "." + secret;
    }

    static String extractTenantFromTicket(String ticket) {
        if (ticket == null || !ticket.startsWith(TICKET_PREFIX)) {
            return null;
        }
        int dot = ticket.indexOf('.', TICKET_PREFIX.length());
        if (dot <= TICKET_PREFIX.length() || dot >= ticket.length() - 1) {
            return null;
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(ticket.substring(TICKET_PREFIX.length(), dot));
            String raw = new String(decoded, StandardCharsets.UTF_8).trim();
            return raw.isEmpty() ? null : TenantContext.normalizeTenantId(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String ticketEntityId(String ticket) {
        return "sset:" + HarnessDigests.sha256Hex(ticket);
    }

    private void pruneExpired(long now) {
        for (Map.Entry<String, IssuedTicket> e : memoryTickets.entrySet()) {
            if (e.getValue() == null || e.getValue().expiresAtEpochMs <= now) {
                memoryTickets.remove(e.getKey(), e.getValue());
            }
        }
    }

    static final class StoredTicketPayload {
        public String tenantId;
        public String projectId;
        public String principalId;
        public String displayName;
        public String email;
        public String departmentId;
        public String departmentPath;
        public String nodeId;
        public String authProvider;
        public List<String> roles;
        public long authenticatedAtEpochMs;
        public long principalExpiresAtEpochMs;
        public long expiresAtEpochMs;
        public long ttlSeconds;

        public StoredTicketPayload() {
        }

        static StoredTicketPayload from(IssuedTicket issued) {
            StoredTicketPayload p = new StoredTicketPayload();
            AuthPrincipal pr = issued.principal;
            p.tenantId = issued.tenantId;
            p.projectId = issued.projectId;
            p.principalId = pr.getPrincipalId();
            p.displayName = pr.getDisplayName();
            p.email = pr.getEmail();
            p.departmentId = pr.getDepartmentId();
            p.departmentPath = pr.getDepartmentPath();
            p.nodeId = pr.getNodeId();
            p.authProvider = pr.getAuthProvider();
            p.roles = new ArrayList<String>();
            if (pr.getRoles() != null) {
                for (TenantRole r : pr.getRoles()) {
                    if (r != null) {
                        p.roles.add(r.name());
                    }
                }
            }
            p.authenticatedAtEpochMs = pr.getAuthenticatedAtEpochMs();
            p.principalExpiresAtEpochMs = pr.getExpiresAtEpochMs();
            p.expiresAtEpochMs = issued.expiresAtEpochMs;
            p.ttlSeconds = issued.ttlSeconds;
            return p;
        }

        IssuedTicket toIssuedTicket(String rawTicket) {
            Set<TenantRole> parsedRoles = new LinkedHashSet<TenantRole>();
            if (roles != null) {
                for (String r : roles) {
                    TenantRole tr = TenantRole.fromName(r);
                    if (tr != null) {
                        parsedRoles.add(tr);
                    }
                }
            }
            AuthPrincipal principal = AuthPrincipal.builder()
                    .principalId(principalId)
                    .tenantId(tenantId)
                    .displayName(displayName == null ? principalId : displayName)
                    .email(email)
                    .departmentId(departmentId)
                    .departmentPath(departmentPath)
                    .nodeId(nodeId)
                    .authProvider(authProvider)
                    .roles(parsedRoles)
                    .authenticatedAtEpochMs(authenticatedAtEpochMs)
                    .expiresAtEpochMs(principalExpiresAtEpochMs)
                    .build();
            return new IssuedTicket(rawTicket, principal, tenantId, projectId, expiresAtEpochMs, ttlSeconds);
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

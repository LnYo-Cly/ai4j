package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessEventJournal;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.VersionedGovernanceSupport;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Kernel service managing closed-set, session-bound, time-bounded
 * {@link DelegatedExecutionTokenRecord} delegations.
 *
 * <p>Security invariants (fail-closed):</p>
 * <ul>
 *   <li>Only a verified {@code HUMAN} or {@code OWNER} actor may issue a token
 *       ({@code AGENT}, {@code WORKER}, {@code SYSTEM}, {@code UNKNOWN}, and {@code null} are rejected).</li>
 *   <li>{@code allowedActions} must be a non-empty closed set; wildcards ({@code *}) are rejected.</li>
 *   <li>Each token is strictly bound to one {@code runtimeSessionId} and one finite expiry timestamp.</li>
 *   <li>Authorization fails closed on missing, revoked, expired, wrong-session, or out-of-set actions.</li>
 *   <li>Revocation requires a human, owner, or system principal and takes effect immediately.</li>
 * </ul>
 */
public final class DelegatedExecutionTokenService {

    public static final String EVENT_TOKEN_ISSUED = "delegation.token.issued";
    public static final String EVENT_TOKEN_REVOKED = "delegation.token.revoked";

    public static final String ERROR_ISSUER_FORBIDDEN = "DELEGATION_ISSUER_FORBIDDEN";
    public static final String ERROR_REVOKER_FORBIDDEN = "DELEGATION_REVOKER_FORBIDDEN";
    public static final String ERROR_TOKEN_NOT_FOUND = "DELEGATION_TOKEN_NOT_FOUND";
    public static final String ERROR_TOKEN_REVOKED = "DELEGATION_TOKEN_REVOKED";
    public static final String ERROR_TOKEN_EXPIRED = "DELEGATION_TOKEN_EXPIRED";
    public static final String ERROR_SESSION_MISMATCH = "DELEGATION_SESSION_MISMATCH";
    public static final String ERROR_ACTION_DENIED = "DELEGATION_ACTION_DENIED";

    private static final String IDEMPOTENCY_NAMESPACE = "delegation_token:";

    private final HarnessStore store;
    private final HarnessEventJournal eventJournal;

    public DelegatedExecutionTokenService(HarnessStore store) {
        this(store, null);
    }

    public DelegatedExecutionTokenService(HarnessStore store, HarnessEventJournal eventJournal) {
        if (store == null) {
            throw new IllegalArgumentException("HarnessStore is required");
        }
        this.store = store;
        this.eventJournal = eventJournal == null
                ? new HarnessEventJournal(store, HarnessActor.system("delegation-kernel"))
                : eventJournal;
    }

    public DelegatedExecutionTokenRecord issue(DelegatedExecutionTokenSpec spec, HarnessActor issuedBy) {
        return issue(spec, issuedBy, HarnessSupport.now());
    }

    public DelegatedExecutionTokenRecord issue(final DelegatedExecutionTokenSpec spec,
                                               final HarnessActor issuedBy,
                                               final long nowEpochMs) {
        if (spec == null) {
            throw new HarnessValidationException("delegated execution token specification is required");
        }
        requireVerifiedHumanIssuer(issuedBy);
        final String runtimeSessionId = HarnessSupport.requireText(spec.getRuntimeSessionId(), "runtimeSessionId");
        final Set<String> normalizedActions = normalizeClosedActions(spec.getAllowedActions());
        final long effectiveNow = nowEpochMs > 0L ? nowEpochMs : HarnessSupport.now();
        final long expiresAt = resolveExpiry(spec, effectiveNow);
        final String scopeKey = HarnessSupport.normalizeScope(spec.getScopeKey());
        final String taskId = HarnessSupport.trimToNull(spec.getTaskId());
        final String executionId = HarnessSupport.trimToNull(spec.getExecutionId());
        final String idempotencyKey = HarnessSupport.trimToNull(spec.getIdempotencyKey());
        final String idemStorageKey = idempotencyKey == null ? null : IDEMPOTENCY_NAMESPACE + idempotencyKey;
        final String rationale = HarnessSupport.trimToNull(spec.getRationale());
        final String requestedTokenId = HarnessSupport.trimToNull(spec.getTokenId());
        final HarnessActor cleanIssuer = HarnessSupport.copyActor(issuedBy);

        if (store instanceof HarnessIncrementalStore) {
            return ((HarnessIncrementalStore) store).inWriteTransaction(
                    new HarnessIncrementalStore.WriteTransactionAction<DelegatedExecutionTokenRecord>() {
                        @Override
                        public DelegatedExecutionTokenRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                            if (idemStorageKey != null) {
                                String existingId = ctx.getIdempotencyTarget(idemStorageKey);
                                if (existingId != null) {
                                    DelegatedExecutionTokenRecord existing = ctx.getEntityAs(
                                            HarnessEntityIndex.TYPE_DELEGATED_TOKEN,
                                            existingId,
                                            DelegatedExecutionTokenRecord.class);
                                    if (existing != null) {
                                        assertIdempotentSpecMatch(existing, runtimeSessionId, normalizedActions,
                                                scopeKey, taskId, executionId, spec.getExpiresAtEpochMs(), cleanIssuer);
                                        return existing.copy();
                                    }
                                }
                            }
                            String tokenId = HarnessSupport.valueOrGenerated(requestedTokenId, "dtok_");
                            if (ctx.entityExists(HarnessEntityIndex.TYPE_DELEGATED_TOKEN, tokenId)) {
                                throw new HarnessConflictException("delegated execution token already exists: " + tokenId);
                            }
                            DelegatedExecutionTokenRecord record = buildIssuedRecord(
                                    tokenId, scopeKey, taskId, executionId, runtimeSessionId,
                                    normalizedActions, cleanIssuer, effectiveNow, expiresAt, idempotencyKey, rationale);
                            HarnessEntityRecord row = HarnessEntityIndex.fromDelegatedToken(
                                    ctx.getTenantId(), ctx.getHarnessId(), record);
                            ctx.insertEntity(row);
                            if (idemStorageKey != null) {
                                ctx.putIdempotency(idemStorageKey, tokenId);
                            }
                            ctx.appendEvent(EVENT_TOKEN_ISSUED, HarnessEntityIndex.TYPE_DELEGATED_TOKEN, tokenId, 1L,
                                    HarnessSupport.actorKey(cleanIssuer, null),
                                    issuedEventPayload(record), row.getPayloadJson(), idemStorageKey);
                            return record.copy();
                        }
                    });
        }

        return HarnessSupport.write(store, new HarnessSupport.StateCommand<DelegatedExecutionTokenRecord>() {
            @Override
            public DelegatedExecutionTokenRecord apply(HarnessState state) {
                state.ensureCollections();
                if (idemStorageKey != null) {
                    String existingId = state.getIdempotency().get(idemStorageKey);
                    if (existingId != null) {
                        DelegatedExecutionTokenRecord existing = state.getDelegatedTokens().get(existingId);
                        if (existing != null) {
                            assertIdempotentSpecMatch(existing, runtimeSessionId, normalizedActions,
                                    scopeKey, taskId, executionId, spec.getExpiresAtEpochMs(), cleanIssuer);
                            return existing.copy();
                        }
                    }
                }
                String tokenId = HarnessSupport.valueOrGenerated(requestedTokenId, "dtok_");
                if (state.getDelegatedTokens().containsKey(tokenId)) {
                    throw new HarnessConflictException("delegated execution token already exists: " + tokenId);
                }
                DelegatedExecutionTokenRecord record = buildIssuedRecord(
                        tokenId, scopeKey, taskId, executionId, runtimeSessionId,
                        normalizedActions, cleanIssuer, effectiveNow, expiresAt, idempotencyKey, rationale);
                state.getDelegatedTokens().put(tokenId, record);
                if (idemStorageKey != null) {
                    state.getIdempotency().put(idemStorageKey, tokenId);
                }
                eventJournal.addEvent(state, EVENT_TOKEN_ISSUED, tokenId, cleanIssuer, issuedEventPayload(record));
                return record.copy();
            }
        });
    }

    public AuthorizationDecision authorize(String tokenId, String runtimeSessionId, String action) {
        return authorize(tokenId, runtimeSessionId, action, HarnessSupport.now());
    }

    public AuthorizationDecision authorize(String tokenId,
                                           String runtimeSessionId,
                                           String action,
                                           long nowEpochMs) {
        String id = HarnessSupport.trimToNull(tokenId);
        if (id == null) {
            return AuthorizationDecision.denyByKernelGuard(
                    ERROR_TOKEN_NOT_FOUND, "delegated execution token id is required");
        }
        String sessionId = HarnessSupport.trimToNull(runtimeSessionId);
        if (sessionId == null) {
            return AuthorizationDecision.denyByKernelGuard(
                    ERROR_SESSION_MISMATCH, "runtimeSessionId is required for delegated authorization");
        }
        String normalizedAction = HarnessSupport.trimToNull(action);
        if (normalizedAction == null) {
            return AuthorizationDecision.denyByKernelGuard(
                    ERROR_ACTION_DENIED, "action is required for delegated authorization");
        }
        DelegatedExecutionTokenRecord record = getToken(id);
        if (record == null) {
            return AuthorizationDecision.denyByKernelGuard(
                    ERROR_TOKEN_NOT_FOUND, "delegated execution token not found: " + id);
        }
        if (record.getIssuedBy() == null || !record.getIssuedBy().isHumanOrOwner()) {
            return AuthorizationDecision.denyByKernelGuard(
                    ERROR_ISSUER_FORBIDDEN, "delegated execution token issuer is not a verified human/owner");
        }
        if (record.isRevoked()) {
            return AuthorizationDecision.denyByKernelGuard(
                    ERROR_TOKEN_REVOKED, "delegated execution token has been revoked: " + id);
        }
        long effectiveNow = nowEpochMs > 0L ? nowEpochMs : HarnessSupport.now();
        if (record.isExpired(effectiveNow)) {
            return AuthorizationDecision.denyByKernelGuard(
                    ERROR_TOKEN_EXPIRED, "delegated execution token has expired: " + id);
        }
        if (!sessionId.equals(HarnessSupport.trimToNull(record.getRuntimeSessionId()))) {
            return AuthorizationDecision.denyByKernelGuard(
                    ERROR_SESSION_MISMATCH,
                    "delegated execution token " + id + " is not bound to runtime session " + sessionId);
        }
        if (!record.allowsAction(normalizedAction)) {
            return AuthorizationDecision.denyByKernelGuard(
                    ERROR_ACTION_DENIED,
                    "action '" + normalizedAction + "' is outside delegated token closed allowedActions set");
        }
        return AuthorizationDecision.allow(
                "authorized by delegated token " + id + " for session " + sessionId + " action " + normalizedAction);
    }

    public void assertAuthorized(String tokenId,
                                 String runtimeSessionId,
                                 String action,
                                 long nowEpochMs) {
        AuthorizationDecision decision = authorize(tokenId, runtimeSessionId, action, nowEpochMs);
        if (!decision.isAllowed()) {
            throw new HarnessAuthorizationException(decision.getErrorCode(), decision.getReason());
        }
    }

    public DelegatedExecutionTokenRecord revoke(String tokenId, HarnessActor revoker, String reason) {
        return revoke(tokenId, revoker, reason, HarnessSupport.now());
    }

    public DelegatedExecutionTokenRecord revoke(String tokenId,
                                                final HarnessActor revoker,
                                                final String reason,
                                                final long nowEpochMs) {
        final String id = HarnessSupport.requireText(tokenId, "tokenId");
        requirePrivilegedRevoker(revoker);
        final long effectiveNow = nowEpochMs > 0L ? nowEpochMs : HarnessSupport.now();
        final String cleanReason = HarnessSupport.trimToNull(reason);
        final HarnessActor cleanRevoker = HarnessSupport.copyActor(revoker);

        if (store instanceof HarnessIncrementalStore) {
            return ((HarnessIncrementalStore) store).inWriteTransaction(
                    new HarnessIncrementalStore.WriteTransactionAction<DelegatedExecutionTokenRecord>() {
                        @Override
                        public DelegatedExecutionTokenRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                            HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_DELEGATED_TOKEN, id);
                            DelegatedExecutionTokenRecord current = row == null
                                    ? null : row.decode(DelegatedExecutionTokenRecord.class);
                            if (current == null) {
                                throw new HarnessValidationException(ERROR_TOKEN_NOT_FOUND,
                                        "delegated execution token not found: " + id);
                            }
                            if (current.isRevoked()) {
                                return current.copy();
                            }
                            current.setRevoked(true);
                            current.setRevokedAtEpochMs(effectiveNow);
                            current.setRevokedBy(cleanRevoker);
                            current.setRevokeReason(cleanReason);
                            current.setVersion(Math.max(1L, current.getVersion()) + 1L);
                            HarnessEntityRecord updated = HarnessEntityIndex.fromDelegatedToken(
                                    ctx.getTenantId(), ctx.getHarnessId(), current);
                            updated.setEntityVersion(Math.max(current.getVersion(), row.getEntityVersion() + 1L));
                            ctx.updateEntityOptimistic(updated, row.getEntityVersion());
                            ctx.appendEvent(EVENT_TOKEN_REVOKED, HarnessEntityIndex.TYPE_DELEGATED_TOKEN, id,
                                    updated.getEntityVersion(),
                                    HarnessSupport.actorKey(cleanRevoker, null),
                                    revokedEventPayload(current), updated.getPayloadJson(), null);
                            return current.copy();
                        }
                    });
        }

        return HarnessSupport.write(store, new HarnessSupport.StateCommand<DelegatedExecutionTokenRecord>() {
            @Override
            public DelegatedExecutionTokenRecord apply(HarnessState state) {
                state.ensureCollections();
                DelegatedExecutionTokenRecord current = state.getDelegatedTokens().get(id);
                if (current == null) {
                    throw new HarnessValidationException(ERROR_TOKEN_NOT_FOUND,
                            "delegated execution token not found: " + id);
                }
                if (current.isRevoked()) {
                    return current.copy();
                }
                current.setRevoked(true);
                current.setRevokedAtEpochMs(effectiveNow);
                current.setRevokedBy(cleanRevoker);
                current.setRevokeReason(cleanReason);
                current.setVersion(Math.max(1L, current.getVersion()) + 1L);
                eventJournal.addEvent(state, EVENT_TOKEN_REVOKED, id, cleanRevoker, revokedEventPayload(current));
                return current.copy();
            }
        });
    }

    public DelegatedExecutionTokenRecord getToken(String tokenId) {
        String id = HarnessSupport.trimToNull(tokenId);
        if (id == null) {
            return null;
        }
        if (store instanceof HarnessIncrementalStore) {
            HarnessEntityRecord row = ((HarnessIncrementalStore) store)
                    .getEntity(HarnessEntityIndex.TYPE_DELEGATED_TOKEN, id);
            DelegatedExecutionTokenRecord record = row == null ? null : row.decode(DelegatedExecutionTokenRecord.class);
            return record == null ? null : record.copy();
        }
        HarnessState state = store.load();
        if (state == null || state.getDelegatedTokens() == null) {
            return null;
        }
        DelegatedExecutionTokenRecord record = state.getDelegatedTokens().get(id);
        return record == null ? null : record.copy();
    }

    public List<DelegatedExecutionTokenRecord> listActiveDelegations() {
        return listActiveDelegations(HarnessSupport.now());
    }

    public List<DelegatedExecutionTokenRecord> listActiveDelegations(long nowEpochMs) {
        return listActiveDelegationsForSession(null, nowEpochMs);
    }

    public List<DelegatedExecutionTokenRecord> listActiveDelegationsForSession(String runtimeSessionId,
                                                                               long nowEpochMs) {
        long effectiveNow = nowEpochMs > 0L ? nowEpochMs : HarnessSupport.now();
        String sessionFilter = HarnessSupport.trimToNull(runtimeSessionId);
        List<DelegatedExecutionTokenRecord> candidates = loadDelegations(sessionFilter, true);
        List<DelegatedExecutionTokenRecord> active = new ArrayList<DelegatedExecutionTokenRecord>();
        for (DelegatedExecutionTokenRecord record : candidates) {
            if (record == null || !record.isActive(effectiveNow)) {
                continue;
            }
            if (sessionFilter != null && !sessionFilter.equals(HarnessSupport.trimToNull(record.getRuntimeSessionId()))) {
                continue;
            }
            active.add(record.copy());
        }
        sortByIssuedAt(active);
        return active;
    }

    public List<DelegatedExecutionTokenRecord> listAllDelegations(String runtimeSessionId) {
        String sessionFilter = HarnessSupport.trimToNull(runtimeSessionId);
        List<DelegatedExecutionTokenRecord> all = loadDelegations(sessionFilter, false);
        List<DelegatedExecutionTokenRecord> result = new ArrayList<DelegatedExecutionTokenRecord>();
        for (DelegatedExecutionTokenRecord record : all) {
            if (record == null) {
                continue;
            }
            if (sessionFilter != null && !sessionFilter.equals(HarnessSupport.trimToNull(record.getRuntimeSessionId()))) {
                continue;
            }
            result.add(record.copy());
        }
        sortByIssuedAt(result);
        return result;
    }

    private List<DelegatedExecutionTokenRecord> loadDelegations(String sessionFilter, boolean activeOnlyStatus) {
        List<DelegatedExecutionTokenRecord> result = new ArrayList<DelegatedExecutionTokenRecord>();
        if (store instanceof HarnessIncrementalStore) {
            HarnessIncrementalStore incremental = (HarnessIncrementalStore) store;
            List<HarnessEntityRecord> rows = sessionFilter != null
                    ? incremental.listEntitiesByRef(HarnessEntityIndex.TYPE_DELEGATED_TOKEN, sessionFilter)
                    : incremental.listEntitiesByType(HarnessEntityIndex.TYPE_DELEGATED_TOKEN, null,
                            activeOnlyStatus ? "ACTIVE" : null);
            for (HarnessEntityRecord row : rows) {
                DelegatedExecutionTokenRecord decoded = row == null
                        ? null : row.decode(DelegatedExecutionTokenRecord.class);
                if (decoded != null) {
                    result.add(decoded);
                }
            }
            return result;
        }
        HarnessState state = store.load();
        if (state != null && state.getDelegatedTokens() != null) {
            result.addAll(state.getDelegatedTokens().values());
        }
        return result;
    }

    private static void requireVerifiedHumanIssuer(HarnessActor issuedBy) {
        if (issuedBy == null
                || !issuedBy.isHumanOrOwner()
                || HarnessSupport.trimToNull(issuedBy.getId()) == null) {
            String kindLabel = issuedBy == null ? "null" : issuedBy.resolveKind().wireValue();
            throw new HarnessValidationException(ERROR_ISSUER_FORBIDDEN,
                    "only a verified human or owner actor may issue a DelegatedExecutionToken, rejected actor kind: "
                            + kindLabel);
        }
    }

    private static void requirePrivilegedRevoker(HarnessActor revoker) {
        if (revoker == null
                || !revoker.isPrivilegedSupervisor(true)
                || HarnessSupport.trimToNull(revoker.getId()) == null) {
            String kindLabel = revoker == null ? "null" : revoker.resolveKind().wireValue();
            throw new HarnessValidationException(ERROR_REVOKER_FORBIDDEN,
                    "only a human, owner, or system principal may revoke a DelegatedExecutionToken, rejected actor kind: "
                            + kindLabel);
        }
    }

    private static Set<String> normalizeClosedActions(Set<String> rawActions) {
        if (rawActions == null || rawActions.isEmpty()) {
            throw new HarnessValidationException("allowedActions must be a non-empty closed set");
        }
        Set<String> normalized = new LinkedHashSet<String>();
        for (String action : rawActions) {
            String trimmed = HarnessSupport.trimToNull(action);
            if (trimmed == null) {
                throw new HarnessValidationException("allowedActions must not contain blank entries");
            }
            if (trimmed.indexOf('*') >= 0) {
                throw new HarnessValidationException(
                        "wildcard action '" + trimmed + "' is forbidden in DelegatedExecutionToken allowedActions");
            }
            normalized.add(trimmed);
        }
        if (normalized.isEmpty()) {
            throw new HarnessValidationException("allowedActions must be a non-empty closed set");
        }
        return normalized;
    }

    private static long resolveExpiry(DelegatedExecutionTokenSpec spec, long nowEpochMs) {
        long expiresAt;
        if (spec.getExpiresAtEpochMs() > 0L) {
            expiresAt = spec.getExpiresAtEpochMs();
        } else if (spec.getTtlMillis() > 0L) {
            expiresAt = nowEpochMs + spec.getTtlMillis();
        } else {
            throw new HarnessValidationException("expiresAtEpochMs or positive ttlMillis is required");
        }
        if (expiresAt <= nowEpochMs) {
            throw new HarnessValidationException(
                    "expiresAtEpochMs (" + expiresAt + ") must be strictly after issuance time (" + nowEpochMs + ")");
        }
        return expiresAt;
    }

    private static DelegatedExecutionTokenRecord buildIssuedRecord(String tokenId,
                                                                   String scopeKey,
                                                                   String taskId,
                                                                   String executionId,
                                                                   String runtimeSessionId,
                                                                   Set<String> allowedActions,
                                                                   HarnessActor issuedBy,
                                                                   long issuedAtEpochMs,
                                                                   long expiresAtEpochMs,
                                                                   String idempotencyKey,
                                                                   String rationale) {
        return DelegatedExecutionTokenRecord.builder()
                .tokenId(tokenId)
                .scopeKey(scopeKey)
                .taskId(taskId)
                .executionId(executionId)
                .runtimeSessionId(runtimeSessionId)
                .allowedActions(new LinkedHashSet<String>(allowedActions))
                .issuedBy(issuedBy)
                .issuedAtEpochMs(issuedAtEpochMs)
                .expiresAtEpochMs(expiresAtEpochMs)
                .idempotencyKey(idempotencyKey)
                .rationale(rationale)
                .revoked(false)
                .version(1L)
                .build();
    }

    private static void assertIdempotentSpecMatch(DelegatedExecutionTokenRecord existing,
                                                  String runtimeSessionId,
                                                  Set<String> allowedActions,
                                                  String scopeKey,
                                                  String taskId,
                                                  String executionId,
                                                  long explicitExpiresAt,
                                                  HarnessActor issuer) {
        Set<String> existingActions = existing.getAllowedActions() == null
                ? Collections.<String>emptySet() : existing.getAllowedActions();
        boolean issuerMatches = existing.getIssuedBy() != null
                && existing.getIssuedBy().resolveKind() == issuer.resolveKind()
                && VersionedGovernanceSupport.isSameActorIdentity(existing.getIssuedBy().getId(), issuer.getId());
        boolean expiryMatches = explicitExpiresAt <= 0L || existing.getExpiresAtEpochMs() == explicitExpiresAt;
        if (!HarnessSupport.safeEquals(runtimeSessionId, existing.getRuntimeSessionId())
                || !existingActions.equals(allowedActions)
                || !HarnessSupport.safeEquals(scopeKey, existing.getScopeKey())
                || !HarnessSupport.safeEquals(taskId, existing.getTaskId())
                || !HarnessSupport.safeEquals(executionId, existing.getExecutionId())
                || !expiryMatches
                || !issuerMatches) {
            throw new HarnessConflictException(
                    "idempotencyKey belongs to a different DelegatedExecutionToken specification");
        }
    }

    private static Map<String, Object> issuedEventPayload(DelegatedExecutionTokenRecord record) {
        return HarnessSupport.mapOf(
                "tokenId", record.getTokenId(),
                "runtimeSessionId", record.getRuntimeSessionId(),
                "allowedActions", new ArrayList<String>(record.getAllowedActions()),
                "expiresAtEpochMs", record.getExpiresAtEpochMs(),
                "taskId", record.getTaskId(),
                "executionId", record.getExecutionId());
    }

    private static Map<String, Object> revokedEventPayload(DelegatedExecutionTokenRecord record) {
        return HarnessSupport.mapOf(
                "tokenId", record.getTokenId(),
                "runtimeSessionId", record.getRuntimeSessionId(),
                "revokedAtEpochMs", record.getRevokedAtEpochMs(),
                "reason", record.getRevokeReason());
    }

    private static void sortByIssuedAt(List<DelegatedExecutionTokenRecord> list) {
        Collections.sort(list, new Comparator<DelegatedExecutionTokenRecord>() {
            @Override
            public int compare(DelegatedExecutionTokenRecord left, DelegatedExecutionTokenRecord right) {
                int cmp = Long.compare(left.getIssuedAtEpochMs(), right.getIssuedAtEpochMs());
                if (cmp != 0) {
                    return cmp;
                }
                return String.valueOf(left.getTokenId()).compareTo(String.valueOf(right.getTokenId()));
            }
        });
    }
}

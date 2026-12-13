package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.ActorKind;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;

/**
 * Immutable server-derived authentication and principal context for a single local daemon request.
 *
 * <p>All mutating and privileged Harness routes MUST derive {@link HarnessActor} strictly from
 * this authenticated context (never from caller-supplied {@code params.actor} payloads).</p>
 */
public final class DaemonAuthContext {

    public static final String HEADER_DELEGATION_TOKEN = "x-ai4j-delegation-token";
    public static final String HEADER_SESSION_ID = "x-ai4j-session-id";
    public static final String HEADER_RUNTIME_SESSION_ID = "x-ai4j-runtime-session-id";
    public static final String SESSION_COOKIE_NAME = "ai4j_session";

    public enum CredentialTier {
        OWNER,
        AGENT,
        WORKER,
        MOBILE_DEVICE
    }

    public static final class Scope implements AutoCloseable {
        private final DaemonAuthContext previous;
        private boolean closed;

        Scope(DaemonAuthContext previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    private static final ThreadLocal<DaemonAuthContext> CURRENT = new ThreadLocal<DaemonAuthContext>();

    private final CredentialTier tier;
    private final HarnessActor actor;
    private final String credentialId;
    private final String deviceId;
    private final String boundRuntimeSessionId;
    private final String requestRuntimeSessionId;
    private final String delegationTokenId;
    private final String authMechanism;
    private final boolean hubBoundPrincipal;

    private DaemonAuthContext(CredentialTier tier,
                              HarnessActor actor,
                              String credentialId,
                              String deviceId,
                              String boundRuntimeSessionId,
                              String requestRuntimeSessionId,
                              String delegationTokenId,
                              String authMechanism,
                              boolean hubBoundPrincipal) {
        if (tier == null) {
            throw new IllegalArgumentException("tier is required");
        }
        if (actor == null) {
            throw new IllegalArgumentException("actor is required");
        }
        this.tier = tier;
        this.actor = actor;
        this.credentialId = trimToNull(credentialId);
        this.deviceId = trimToNull(deviceId);
        this.boundRuntimeSessionId = trimToNull(boundRuntimeSessionId);
        this.requestRuntimeSessionId = trimToNull(requestRuntimeSessionId);
        this.delegationTokenId = trimToNull(delegationTokenId);
        this.authMechanism = trimToNull(authMechanism) == null ? "bearer" : authMechanism.trim();
        this.hubBoundPrincipal = hubBoundPrincipal;
    }

    public static DaemonAuthContext owner(String principalId, String authMechanism) {
        String id = trimToNull(principalId);
        if (id == null) {
            id = "owner";
        }
        return new DaemonAuthContext(
                CredentialTier.OWNER,
                HarnessActor.owner(id),
                "owner:" + id,
                null,
                null,
                null,
                null,
                authMechanism,
                false
        );
    }

    public static DaemonAuthContext owner() {
        return owner("owner", "internal");
    }

    public static DaemonAuthContext hubOwner(String principalId, String authMechanism) {
        String id = trimToNull(principalId);
        if (id == null) {
            id = "owner";
        }
        return new DaemonAuthContext(
                CredentialTier.OWNER,
                HarnessActor.owner(id),
                "hub-owner:" + id,
                null,
                null,
                null,
                null,
                authMechanism,
                true
        );
    }

    public static DaemonAuthContext agent(String agentId) {
        return agent(agentId, null, null, "internal");
    }

    public static DaemonAuthContext agent(String agentId,
                                          String credentialId,
                                          String boundRuntimeSessionId,
                                          String authMechanism) {
        String id = trimToNull(agentId);
        if (id == null) {
            id = "ai4j-agent";
        }
        return new DaemonAuthContext(
                CredentialTier.AGENT,
                HarnessActor.agent(id),
                credentialId == null ? ("agent:" + id) : credentialId,
                null,
                boundRuntimeSessionId,
                null,
                null,
                authMechanism,
                false
        );
    }

    public static DaemonAuthContext worker(String workerId) {
        return worker(workerId, null, null, "internal");
    }

    public static DaemonAuthContext worker(String workerId,
                                           String credentialId,
                                           String boundRuntimeSessionId,
                                           String authMechanism) {
        String id = trimToNull(workerId);
        if (id == null) {
            id = "ai4j-worker";
        }
        return new DaemonAuthContext(
                CredentialTier.WORKER,
                HarnessActor.worker(id),
                credentialId == null ? ("worker:" + id) : credentialId,
                null,
                boundRuntimeSessionId,
                null,
                null,
                authMechanism,
                false
        );
    }

    public static DaemonAuthContext mobileDevice(String deviceId, String authMechanism) {
        String cleanId = trimToNull(deviceId);
        if (cleanId == null) {
            throw new IllegalArgumentException("deviceId is required for mobile device credentials");
        }
        return new DaemonAuthContext(
                CredentialTier.MOBILE_DEVICE,
                HarnessActor.human("mobile:" + cleanId),
                "mobile:" + cleanId,
                cleanId,
                null,
                null,
                null,
                authMechanism,
                false
        );
    }

    public static DaemonAuthContext fromScopedKind(ActorKind kind,
                                                   String principalId,
                                                   String credentialId,
                                                   String boundRuntimeSessionId,
                                                   String authMechanism) {
        if (kind == ActorKind.AGENT) {
            return agent(principalId, credentialId, boundRuntimeSessionId, authMechanism);
        }
        if (kind == ActorKind.WORKER) {
            return worker(principalId, credentialId, boundRuntimeSessionId, authMechanism);
        }
        throw new HarnessAuthorizationException(
                HarnessAuthorizationException.ERROR_FORBIDDEN,
                "Scoped execution credentials may only represent AGENT or WORKER, rejected: " + kind
        );
    }

    public DaemonAuthContext withRequestMetadata(String delegationTokenId, String requestRuntimeSessionId) {
        return new DaemonAuthContext(
                this.tier,
                this.actor,
                this.credentialId,
                this.deviceId,
                this.boundRuntimeSessionId,
                requestRuntimeSessionId,
                delegationTokenId,
                this.authMechanism,
                this.hubBoundPrincipal
        );
    }

    public DaemonAuthContext withAuthMechanism(String nextMechanism) {
        return new DaemonAuthContext(
                this.tier,
                this.actor,
                this.credentialId,
                this.deviceId,
                this.boundRuntimeSessionId,
                this.requestRuntimeSessionId,
                this.delegationTokenId,
                nextMechanism,
                this.hubBoundPrincipal
        );
    }

    public static DaemonAuthContext current() {
        return CURRENT.get();
    }

    public static Scope enter(DaemonAuthContext context) {
        DaemonAuthContext prev = CURRENT.get();
        if (context == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(context);
        }
        return new Scope(prev);
    }

    public CredentialTier getTier() {
        return tier;
    }

    public HarnessActor getActor() {
        return actor == null ? null : actor.toBuilder().build();
    }

    public String getCredentialId() {
        return credentialId;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public String getBoundRuntimeSessionId() {
        return boundRuntimeSessionId;
    }

    public String getRequestRuntimeSessionId() {
        return requestRuntimeSessionId;
    }

    public String getDelegationTokenId() {
        return delegationTokenId;
    }

    public String getAuthMechanism() {
        return authMechanism;
    }

    public boolean isHubBoundPrincipal() {
        return hubBoundPrincipal;
    }

    public boolean isOwner() {
        return tier == CredentialTier.OWNER && actor != null && actor.isOwner();
    }

    public boolean isMobileDevice() {
        return tier == CredentialTier.MOBILE_DEVICE && deviceId != null && actor != null && actor.isHuman();
    }

    public boolean isHumanOrOwner() {
        return (isOwner() || isMobileDevice()) && actor != null && actor.isHumanOrOwner();
    }

    public boolean isAgentOrWorker() {
        return tier == CredentialTier.AGENT || tier == CredentialTier.WORKER;
    }

    public boolean hasDelegationToken() {
        return delegationTokenId != null;
    }

    /**
     * Resolves the effective runtime session ID for delegated authorization.
     * Fails closed if a credential-bound session conflicts with a caller-supplied session header/body.
     */
    public String resolveRuntimeSessionId(String bodySessionId) {
        String cleanBody = trimToNull(bodySessionId);
        String callerSession = requestRuntimeSessionId != null ? requestRuntimeSessionId : cleanBody;
        if (boundRuntimeSessionId != null && callerSession != null && !boundRuntimeSessionId.equals(callerSession)) {
            return null;
        }
        return boundRuntimeSessionId != null ? boundRuntimeSessionId : callerSession;
    }

    /**
     * Enforces that the active request (if any) is authenticated as a verified human or owner principal.
     */
    public static void assertHumanOrOwnerIfAuthenticated(String actionLabel) {
        DaemonAuthContext ctx = CURRENT.get();
        if (ctx != null && !ctx.isHumanOrOwner()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                    "Forbidden: " + actionLabel + " requires a human or owner credential (authenticated as "
                            + ctx.actor.resolveKind().wireValue() + ":" + ctx.actor.getId() + ")"
            );
        }
    }

    /**
     * Derives the effective {@link HarnessActor} strictly from {@link #current()} when present,
     * completely ignoring any caller-supplied {@code params.actor} payload.
     */
    public static HarnessActor resolveCurrentActor(HarnessActor internalFallback) {
        DaemonAuthContext ctx = CURRENT.get();
        if (ctx != null) {
            return ctx.getActor();
        }
        return internalFallback;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

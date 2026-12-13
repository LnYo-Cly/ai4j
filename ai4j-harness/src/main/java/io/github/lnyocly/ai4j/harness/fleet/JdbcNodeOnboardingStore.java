package io.github.lnyocly.ai4j.harness.fleet;

import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessStoreException;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationDecision;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Multi-tenant JDBC node onboarding and credential lifecycle store operating directly on
 * {@code ai4j_harness_nodes} inside {@link TenantContext#executeInTransaction}.
 *
 * <p>Implements the one-time short-lived invite &amp; admin approval flow:</p>
 * <ol>
 *   <li>Administrator issues a one-time invite code (only SHA-256 hash + expiration stored).</li>
 *   <li>Edge device submits {@link NodeEnrollmentRequest} consuming the invite atomically
 *       and entering {@link FleetNodeStatus#PENDING_APPROVAL}.</li>
 *   <li>Administrator approves the node into {@link FleetNodeStatus#ACTIVE} and receives a
 *       one-time node token (only SHA-256 hash stored).</li>
 *   <li>Administrator may transition the node to {@link FleetNodeStatus#DRAINING} (blocks new claims)
 *       or {@link FleetNodeStatus#REVOKED} (clears credential hash; token immediately rejected).</li>
 * </ol>
 */
public final class JdbcNodeOnboardingStore {

    public static final String ERROR_INVITE_INVALID = "INVITE_INVALID";
    public static final String ERROR_INVITE_EXPIRED = "INVITE_EXPIRED";
    public static final String ERROR_INVITE_ALREADY_USED = "INVITE_ALREADY_USED";
    public static final String ERROR_INVITE_NODE_MISMATCH = "INVITE_NODE_MISMATCH";
    public static final String ERROR_NODE_NOT_FOUND = "NODE_NOT_FOUND";
    public static final String ERROR_NODE_ALREADY_EXISTS = "NODE_ALREADY_EXISTS";
    public static final String ERROR_NODE_STATE_INVALID = "NODE_STATE_INVALID";
    public static final String ERROR_NODE_PENDING_APPROVAL = "NODE_PENDING_APPROVAL";
    public static final String ERROR_NODE_DRAINING = "NODE_DRAINING";

    public static final long DEFAULT_INVITE_TTL_MILLIS = 15L * 60L * 1000L;

    private static final String SQL_FIND_BY_INVITE =
            "SELECT node_id, status, invite_expires_at, payload_json FROM ai4j_harness_nodes "
                    + "WHERE tenant_id = ? AND harness_id = ? AND invite_code_hash = ?";
    private static final String SQL_FIND_BY_INVITE_FOR_UPDATE = SQL_FIND_BY_INVITE + " FOR UPDATE";

    private static final String SQL_FIND_BY_NODE_FOR_UPDATE =
            "SELECT status, credential_token_hash, invite_code_hash, invite_expires_at, payload_json "
                    + "FROM ai4j_harness_nodes "
                    + "WHERE tenant_id = ? AND harness_id = ? AND node_id = ? FOR UPDATE";

    private static final String SQL_FIND_BY_NODE =
            "SELECT status, credential_token_hash, invite_code_hash, invite_expires_at, payload_json "
                    + "FROM ai4j_harness_nodes "
                    + "WHERE tenant_id = ? AND harness_id = ? AND node_id = ?";

    private static final String SQL_LIST_ALL =
            "SELECT payload_json FROM ai4j_harness_nodes "
                    + "WHERE tenant_id = ? AND harness_id = ? ORDER BY node_id";

    private static final String SQL_LIST_BY_STATUS =
            "SELECT payload_json FROM ai4j_harness_nodes "
                    + "WHERE tenant_id = ? AND harness_id = ? AND status = ? ORDER BY node_id";

    private static final String SQL_DELETE_NODE =
            "DELETE FROM ai4j_harness_nodes WHERE tenant_id = ? AND harness_id = ? AND node_id = ?";

    private static final String PG_UPSERT_NODE =
            "INSERT INTO ai4j_harness_nodes "
                    + "(tenant_id, harness_id, node_id, topology, display_name, status, credential_token_hash, "
                    + "invite_code_hash, invite_expires_at, protocol_version, writer_epoch_at_join, last_sync_seq, "
                    + "max_concurrent_executions, active_executions, tags_json, allowed_agents_json, "
                    + "allowed_scopes_json, joined_at, last_heartbeat_at, unregistered_at, unregister_reason, "
                    + "node_version, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), "
                    + "CAST(? AS jsonb), ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, harness_id, node_id) DO UPDATE SET "
                    + "topology = EXCLUDED.topology, "
                    + "display_name = EXCLUDED.display_name, "
                    + "status = EXCLUDED.status, "
                    + "credential_token_hash = EXCLUDED.credential_token_hash, "
                    + "invite_code_hash = EXCLUDED.invite_code_hash, "
                    + "invite_expires_at = EXCLUDED.invite_expires_at, "
                    + "protocol_version = EXCLUDED.protocol_version, "
                    + "writer_epoch_at_join = EXCLUDED.writer_epoch_at_join, "
                    + "last_sync_seq = EXCLUDED.last_sync_seq, "
                    + "max_concurrent_executions = EXCLUDED.max_concurrent_executions, "
                    + "active_executions = EXCLUDED.active_executions, "
                    + "tags_json = EXCLUDED.tags_json, "
                    + "allowed_agents_json = EXCLUDED.allowed_agents_json, "
                    + "allowed_scopes_json = EXCLUDED.allowed_scopes_json, "
                    + "joined_at = EXCLUDED.joined_at, "
                    + "last_heartbeat_at = EXCLUDED.last_heartbeat_at, "
                    + "unregistered_at = EXCLUDED.unregistered_at, "
                    + "unregister_reason = EXCLUDED.unregister_reason, "
                    + "node_version = EXCLUDED.node_version, "
                    + "updated_at = EXCLUDED.updated_at, "
                    + "payload_json = EXCLUDED.payload_json";

    private static final String H2_UPDATE_NODE =
            "UPDATE ai4j_harness_nodes SET topology = ?, display_name = ?, status = ?, credential_token_hash = ?, "
                    + "invite_code_hash = ?, invite_expires_at = ?, protocol_version = ?, writer_epoch_at_join = ?, "
                    + "last_sync_seq = ?, max_concurrent_executions = ?, active_executions = ?, tags_json = ?, "
                    + "allowed_agents_json = ?, allowed_scopes_json = ?, joined_at = ?, last_heartbeat_at = ?, "
                    + "unregistered_at = ?, unregister_reason = ?, node_version = ?, updated_at = ?, payload_json = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND node_id = ?";

    private static final String H2_INSERT_NODE =
            "INSERT INTO ai4j_harness_nodes "
                    + "(tenant_id, harness_id, node_id, topology, display_name, status, credential_token_hash, "
                    + "invite_code_hash, invite_expires_at, protocol_version, writer_epoch_at_join, last_sync_seq, "
                    + "max_concurrent_executions, active_executions, tags_json, allowed_agents_json, "
                    + "allowed_scopes_json, joined_at, last_heartbeat_at, unregistered_at, unregister_reason, "
                    + "node_version, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final DataSource dataSource;
    private final HarnessSqlDialect dialect;
    private final String harnessId;
    private final HarnessAuthorizer authorizer;
    private final LongSupplier clock;

    public JdbcNodeOnboardingStore(DataSource dataSource, String harnessId) {
        this(dataSource, HarnessSqlDialect.detect(dataSource), harnessId, null, System::currentTimeMillis);
    }

    public JdbcNodeOnboardingStore(DataSource dataSource,
                                   HarnessSqlDialect dialect,
                                   String harnessId,
                                   HarnessAuthorizer authorizer) {
        this(dataSource, dialect, harnessId, authorizer, System::currentTimeMillis);
    }

    public JdbcNodeOnboardingStore(DataSource dataSource,
                                   HarnessSqlDialect dialect,
                                   String harnessId,
                                   HarnessAuthorizer authorizer,
                                   LongSupplier clock) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        if (dialect == null) {
            throw new IllegalArgumentException("sql dialect is required");
        }
        this.dataSource = dataSource;
        this.dialect = dialect;
        this.harnessId = HarnessSupport.requireText(harnessId, "harnessId");
        this.authorizer = authorizer == null ? null : KernelGovernanceGuard.wrap(authorizer);
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    public String getHarnessId() {
        return harnessId;
    }

    public HarnessSqlDialect getDialect() {
        return dialect;
    }

    /** Issues a one-time invite code with default 15-minute TTL. */
    public NodeInviteIssueResult issueInvite(String tenantId, String preboundNodeId, AuthPrincipal operator) {
        return issueInvite(tenantId, preboundNodeId, DEFAULT_INVITE_TTL_MILLIS, operator);
    }

    /**
     * Issues a one-time short-lived invitation code for a tenant.
     * Only the SHA-256 hash and expiration epoch are persisted in {@code ai4j_harness_nodes}.
     */
    public NodeInviteIssueResult issueInvite(String tenantId,
                                             String preboundNodeId,
                                             long ttlMillis,
                                             AuthPrincipal operator) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        if (ttlMillis <= 0L) {
            throw new HarnessValidationException("invite ttlMillis must be positive");
        }
        final String boundNodeId = HarnessSupport.trimToNull(preboundNodeId);
        authorizeOperator(operator, normTenant, AuthAction.ISSUE_NODE_INVITE, boundNodeId);

        final long now = clock.getAsLong();
        final long expiresAt = now + ttlMillis;
        final String rawInviteCode = generateSecret("inv_", 24);
        final String inviteCodeHash = HarnessDigests.sha256Hex(rawInviteCode);
        final String slotNodeId = boundNodeId != null
                ? boundNodeId
                : "invite-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        final String issuerId = operator == null ? "system" : operator.getPrincipalId();

        FleetNodeRecord persisted = TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to issue node invite", new TenantContext.TenantConnectionAction<FleetNodeRecord>() {
                    @Override
                    public FleetNodeRecord run(Connection connection, String activeTenant) throws SQLException {
                        NodeRow existing = findNodeForUpdate(connection, activeTenant, slotNodeId);
                        if (existing != null
                                && (existing.record.getStatus() == FleetNodeStatus.ACTIVE
                                    || existing.record.getStatus() == FleetNodeStatus.DRAINING)) {
                            throw new HarnessConflictException(ERROR_NODE_ALREADY_EXISTS,
                                    "cannot issue invite for already " + existing.record.getStatus()
                                            + " node: " + slotNodeId);
                        }
                        long nextVersion = existing == null ? 1L : Math.max(1L, existing.record.getVersion()) + 1L;
                        FleetNodeRecord record = FleetNodeRecord.builder()
                                .nodeId(slotNodeId)
                                .topology(FleetTopology.FLEET_EDGE)
                                .displayName(slotNodeId)
                                .status(FleetNodeStatus.PENDING_APPROVAL)
                                .credentialToken(null)
                                .credentialTokenHash(null)
                                .inviteCodeHash(inviteCodeHash)
                                .inviteExpiresAtEpochMs(expiresAt)
                                .inviteConsumedAtEpochMs(0L)
                                .inviteIssuedBy(issuerId)
                                .inviteBoundNodeId(boundNodeId)
                                .maxConcurrentExecutions(4)
                                .version(nextVersion)
                                .build();
                        upsertNodeRow(connection, activeTenant, record, now);
                        return record.copy();
                    }
                });

        return new NodeInviteIssueResult(slotNodeId, rawInviteCode, inviteCodeHash, expiresAt, issuerId, persisted);
    }

    /**
     * Atomically consumes a one-time invitation code and registers the device in
     * {@link FleetNodeStatus#PENDING_APPROVAL}. Rejects invalid, expired, or already-consumed codes.
     */
    public FleetNodeRecord applyWithInvite(String tenantId, final NodeEnrollmentRequest request) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        if (request == null) {
            throw new HarnessValidationException("node enrollment request is required");
        }
        final String rawCode = HarnessSupport.trimToNull(request.getInviteCode());
        if (rawCode == null) {
            throw new HarnessValidationException(ERROR_INVITE_INVALID, "inviteCode is required");
        }
        final String inviteHash = HarnessDigests.sha256Hex(rawCode);
        final long now = clock.getAsLong();

        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to apply node enrollment with invite", new TenantContext.TenantConnectionAction<FleetNodeRecord>() {
                    @Override
                    public FleetNodeRecord run(Connection connection, String activeTenant) throws SQLException {
                        InviteRow slot = findByInviteForUpdate(connection, activeTenant, inviteHash);
                        if (slot == null) {
                            throw new HarnessValidationException(ERROR_INVITE_INVALID,
                                    "invite code is invalid for tenant: " + activeTenant);
                        }
                        FleetNodeRecord existing = slot.record;
                        if (existing.getInviteConsumedAtEpochMs() > 0L) {
                            throw new HarnessConflictException(ERROR_INVITE_ALREADY_USED,
                                    "invite code has already been consumed");
                        }
                        if (existing.getStatus() == FleetNodeStatus.REVOKED
                                || existing.getStatus() == FleetNodeStatus.UNREGISTERED) {
                            throw new HarnessConflictException(ERROR_INVITE_INVALID,
                                    "invite has been revoked");
                        }
                        long expiresAt = slot.inviteExpiresAt > 0L
                                ? slot.inviteExpiresAt : existing.getInviteExpiresAtEpochMs();
                        if (expiresAt > 0L && now > expiresAt) {
                            throw new HarnessValidationException(ERROR_INVITE_EXPIRED,
                                    "invite code expired at " + expiresAt);
                        }

                        String requestedNodeId = HarnessSupport.trimToNull(request.getNodeId());
                        String boundNodeId = HarnessSupport.trimToNull(existing.getInviteBoundNodeId());
                        String finalNodeId;
                        if (boundNodeId != null) {
                            if (requestedNodeId != null && !boundNodeId.equals(requestedNodeId)) {
                                throw new HarnessValidationException(ERROR_INVITE_NODE_MISMATCH,
                                        "invite is bound to node '" + boundNodeId + "', got '" + requestedNodeId + "'");
                            }
                            finalNodeId = boundNodeId;
                        } else {
                            finalNodeId = HarnessSupport.requireText(requestedNodeId, "nodeId");
                        }

                        if (!finalNodeId.equals(slot.nodeId)) {
                            NodeRow conflicting = findNodeForUpdate(connection, activeTenant, finalNodeId);
                            if (conflicting != null
                                    && conflicting.record.getStatus() != FleetNodeStatus.REVOKED
                                    && conflicting.record.getStatus() != FleetNodeStatus.UNREGISTERED) {
                                throw new HarnessConflictException(ERROR_NODE_ALREADY_EXISTS,
                                        "node already exists with status " + conflicting.record.getStatus() + ": " + finalNodeId);
                            }
                        }

                        FleetNodeRecord enrolled = existing.toBuilder()
                                .nodeId(finalNodeId)
                                .topology(request.getTopology() == null ? FleetTopology.FLEET_EDGE : request.getTopology())
                                .displayName(HarnessSupport.trimToNull(request.getDisplayName()) == null
                                        ? finalNodeId : request.getDisplayName().trim())
                                .status(FleetNodeStatus.PENDING_APPROVAL)
                                .credentialToken(null)
                                .credentialTokenHash(null)
                                .inviteCodeHash(inviteHash)
                                .inviteExpiresAtEpochMs(expiresAt)
                                .inviteConsumedAtEpochMs(now)
                                .protocolVersion(HarnessSupport.trimToNull(request.getProtocolVersion()))
                                .maxConcurrentExecutions(request.getMaxConcurrentExecutions() > 0
                                        ? request.getMaxConcurrentExecutions() : 4)
                                .tags(HarnessSupport.copyList(request.getTags()))
                                .allowedAgents(HarnessSupport.copyList(request.getAllowedAgents()))
                                .allowedScopeKeys(HarnessSupport.copyList(request.getAllowedScopeKeys()))
                                .version(Math.max(1L, existing.getVersion()) + 1L)
                                .build();

                        upsertNodeRow(connection, activeTenant, enrolled, now);
                        if (!finalNodeId.equals(slot.nodeId)) {
                            deleteNodeRow(connection, activeTenant, slot.nodeId);
                        }
                        return enrolled.copy();
                    }
                });
    }

    /**
     * Approves a {@link FleetNodeStatus#PENDING_APPROVAL} node into {@link FleetNodeStatus#ACTIVE},
     * issuing a one-time node token whose SHA-256 hash is persisted in {@code credential_token_hash}.
     */
    public NodeApprovalResult approveNode(String tenantId, String nodeId, AuthPrincipal operator) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normNodeId = HarnessSupport.requireText(nodeId, "nodeId");
        authorizeOperator(operator, normTenant, AuthAction.APPROVE_NODE, normNodeId);

        final long now = clock.getAsLong();
        final String rawToken = generateSecret("ntok_", 32);
        final String tokenHash = HarnessDigests.sha256Hex(rawToken);
        final String approverId = operator == null ? "system" : operator.getPrincipalId();

        FleetNodeRecord activated = TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to approve fleet node", new TenantContext.TenantConnectionAction<FleetNodeRecord>() {
                    @Override
                    public FleetNodeRecord run(Connection connection, String activeTenant) throws SQLException {
                        NodeRow row = findNodeForUpdate(connection, activeTenant, normNodeId);
                        if (row == null) {
                            throw new HarnessValidationException(ERROR_NODE_NOT_FOUND,
                                    "fleet node not found: " + normNodeId);
                        }
                        FleetNodeRecord existing = row.record;
                        if (existing.getStatus() != FleetNodeStatus.PENDING_APPROVAL) {
                            throw new HarnessConflictException(ERROR_NODE_STATE_INVALID,
                                    "node must be PENDING_APPROVAL to approve, current status: " + existing.getStatus());
                        }
                        if (existing.getInviteConsumedAtEpochMs() <= 0L) {
                            throw new HarnessConflictException(ERROR_NODE_STATE_INVALID,
                                    "device has not submitted enrollment for invite slot: " + normNodeId);
                        }
                        FleetNodeRecord updated = existing.toBuilder()
                                .status(FleetNodeStatus.ACTIVE)
                                .credentialToken(null)
                                .credentialTokenHash(tokenHash)
                                .approvedBy(approverId)
                                .approvedAtEpochMs(now)
                                .joinedAtEpochMs(now)
                                .lastHeartbeatEpochMs(now)
                                .unregisteredAtEpochMs(0L)
                                .unregisterReason(null)
                                .revokedAtEpochMs(0L)
                                .revokedBy(null)
                                .version(Math.max(1L, existing.getVersion()) + 1L)
                                .build();
                        upsertNodeRow(connection, activeTenant, updated, now);
                        return updated.copy();
                    }
                });

        return new NodeApprovalResult(activated, rawToken, tokenHash, approverId, now);
    }

    /**
     * Transitions an {@link FleetNodeStatus#ACTIVE} node to {@link FleetNodeStatus#DRAINING}
     * so it stops claiming new executions while draining in-flight work.
     */
    public FleetNodeRecord drainNode(String tenantId, String nodeId, String reason, AuthPrincipal operator) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normNodeId = HarnessSupport.requireText(nodeId, "nodeId");
        authorizeOperator(operator, normTenant, AuthAction.DRAIN_NODE, normNodeId);

        final long now = clock.getAsLong();
        final String drainReason = HarnessSupport.trimToNull(reason) == null ? "draining" : reason.trim();

        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to drain fleet node", new TenantContext.TenantConnectionAction<FleetNodeRecord>() {
                    @Override
                    public FleetNodeRecord run(Connection connection, String activeTenant) throws SQLException {
                        NodeRow row = findNodeForUpdate(connection, activeTenant, normNodeId);
                        if (row == null) {
                            throw new HarnessValidationException(ERROR_NODE_NOT_FOUND,
                                    "fleet node not found: " + normNodeId);
                        }
                        FleetNodeRecord existing = row.record;
                        if (existing.getStatus() != FleetNodeStatus.ACTIVE
                                && existing.getStatus() != FleetNodeStatus.DRAINING) {
                            throw new HarnessConflictException(ERROR_NODE_STATE_INVALID,
                                    "only ACTIVE node can enter DRAINING, current status: " + existing.getStatus());
                        }
                        FleetNodeRecord updated = existing.toBuilder()
                                .status(FleetNodeStatus.DRAINING)
                                .drainingAtEpochMs(now)
                                .unregisterReason(drainReason)
                                .version(Math.max(1L, existing.getVersion()) + 1L)
                                .build();
                        upsertNodeRow(connection, activeTenant, updated, now);
                        return updated.copy();
                    }
                });
    }

    /**
     * Immediately revokes a node, clears its credential hash, and rejects all future token requests.
     */
    public FleetNodeRecord revokeNode(String tenantId, String nodeId, String reason, AuthPrincipal operator) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normNodeId = HarnessSupport.requireText(nodeId, "nodeId");
        authorizeOperator(operator, normTenant, AuthAction.REVOKE_NODE, normNodeId);

        final long now = clock.getAsLong();
        final String revokeReason = HarnessSupport.trimToNull(reason) == null ? "revoked" : reason.trim();
        final String revokerId = operator == null ? "system" : operator.getPrincipalId();

        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to revoke fleet node", new TenantContext.TenantConnectionAction<FleetNodeRecord>() {
                    @Override
                    public FleetNodeRecord run(Connection connection, String activeTenant) throws SQLException {
                        NodeRow row = findNodeForUpdate(connection, activeTenant, normNodeId);
                        if (row == null) {
                            throw new HarnessValidationException(ERROR_NODE_NOT_FOUND,
                                    "fleet node not found: " + normNodeId);
                        }
                        FleetNodeRecord existing = row.record;
                        FleetNodeRecord updated = existing.toBuilder()
                                .status(FleetNodeStatus.REVOKED)
                                .credentialToken(null)
                                .credentialTokenHash(null)
                                .revokedAtEpochMs(now)
                                .revokedBy(revokerId)
                                .unregisteredAtEpochMs(now)
                                .unregisterReason(revokeReason)
                                .activeExecutions(0)
                                .version(Math.max(1L, existing.getVersion()) + 1L)
                                .build();
                        upsertNodeRow(connection, activeTenant, updated, now);
                        return updated.copy();
                    }
                });
    }

    /** Authenticates an active node token (disallowing {@code DRAINING} for new execution claims). */
    public AuthPrincipal authenticateNodeToken(String tenantId, String nodeId, String rawToken) {
        return authenticateNodeToken(tenantId, nodeId, rawToken, false);
    }

    /**
     * Authenticates a node credential token against the SHA-256 hash stored in {@code ai4j_harness_nodes}.
     * Rejects revoked, pending, unknown, or mismatched tokens immediately.
     */
    public AuthPrincipal authenticateNodeToken(String tenantId,
                                               String nodeId,
                                               String rawToken,
                                               final boolean allowDraining) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normNodeId = HarnessSupport.requireText(nodeId, "nodeId");
        final String token = HarnessSupport.trimToNull(rawToken);
        if (token == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "node credential token is required");
        }
        final String presentedHash = HarnessDigests.sha256Hex(token);
        final long now = clock.getAsLong();

        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to authenticate fleet node token", new TenantContext.TenantConnectionAction<AuthPrincipal>() {
                    @Override
                    public AuthPrincipal run(Connection connection, String activeTenant) throws SQLException {
                        NodeRow row = findNode(connection, activeTenant, normNodeId);
                        if (row == null) {
                            throw new HarnessAuthorizationException(
                                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                                    "fleet node not found in tenant '" + activeTenant + "': " + normNodeId);
                        }
                        FleetNodeStatus status = row.record.getStatus();
                        if (status == FleetNodeStatus.REVOKED || status == FleetNodeStatus.UNREGISTERED) {
                            throw new HarnessAuthorizationException(
                                    HarnessAuthorizationException.ERROR_TOKEN_REVOKED,
                                    "fleet node token has been revoked (" + status + "): " + normNodeId);
                        }
                        if (status == FleetNodeStatus.PENDING_APPROVAL) {
                            throw new HarnessAuthorizationException(
                                    ERROR_NODE_PENDING_APPROVAL,
                                    "fleet node is pending admin approval: " + normNodeId);
                        }
                        if (status == FleetNodeStatus.DRAINING && !allowDraining) {
                            throw new HarnessAuthorizationException(
                                    ERROR_NODE_DRAINING,
                                    "fleet node is draining and cannot accept new claims: " + normNodeId);
                        }
                        if (status != FleetNodeStatus.ACTIVE && !(allowDraining && status == FleetNodeStatus.DRAINING)) {
                            throw new HarnessAuthorizationException(
                                    HarnessAuthorizationException.ERROR_FORBIDDEN,
                                    "fleet node is not active (" + status + "): " + normNodeId);
                        }
                        String storedHash = HarnessSupport.trimToNull(row.credentialTokenHash);
                        if (storedHash == null) {
                            storedHash = HarnessSupport.trimToNull(row.record.getCredentialTokenHash());
                        }
                        if (storedHash == null || !constantTimeEquals(storedHash, presentedHash)) {
                            throw new HarnessAuthorizationException(
                                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                                    "invalid credential token for node: " + normNodeId);
                        }
                        return AuthPrincipal.builder()
                                .principalId("node:" + normNodeId)
                                .tenantId(activeTenant)
                                .displayName(row.record.getDisplayName())
                                .nodeId(normNodeId)
                                .authProvider("node-token")
                                .role(TenantRole.WORKER_NODE)
                                .authenticatedAtEpochMs(now)
                                .build();
                    }
                });
    }

    public FleetNodeRecord getNode(String tenantId, String nodeId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normNodeId = HarnessSupport.requireText(nodeId, "nodeId");
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to get fleet node", new TenantContext.TenantConnectionAction<FleetNodeRecord>() {
                    @Override
                    public FleetNodeRecord run(Connection connection, String activeTenant) throws SQLException {
                        NodeRow row = findNode(connection, activeTenant, normNodeId);
                        return row == null ? null : row.record.copy();
                    }
                });
    }

    public List<FleetNodeRecord> listNodes(String tenantId, final FleetNodeStatus statusFilter) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to list fleet nodes", new TenantContext.TenantConnectionAction<List<FleetNodeRecord>>() {
                    @Override
                    public List<FleetNodeRecord> run(Connection connection, String activeTenant) throws SQLException {
                        List<FleetNodeRecord> result = new ArrayList<FleetNodeRecord>();
                        String sql = statusFilter == null ? SQL_LIST_ALL : SQL_LIST_BY_STATUS;
                        try (PreparedStatement st = connection.prepareStatement(sql)) {
                            st.setString(1, activeTenant);
                            st.setString(2, harnessId);
                            if (statusFilter != null) {
                                st.setString(3, statusFilter.name());
                            }
                            try (ResultSet rs = st.executeQuery()) {
                                while (rs.next()) {
                                    FleetNodeRecord rec = decodeNode(rs.getString(1));
                                    if (rec != null) {
                                        result.add(rec);
                                    }
                                }
                            }
                        }
                        return Collections.unmodifiableList(result);
                    }
                });
    }

    private void authorizeOperator(AuthPrincipal operator,
                                   String targetTenantId,
                                   AuthAction action,
                                   String targetNodeId) {
        AuthorizationRequest authReq = AuthorizationRequest.builder()
                .principal(operator)
                .targetTenantId(targetTenantId)
                .action(action)
                .resourceType("fleet_node")
                .resourceId(targetNodeId)
                .targetNodeId(targetNodeId)
                .build();
        if (authorizer != null) {
            authorizer.check(authReq);
            return;
        }
        if (operator != null) {
            AuthorizationDecision kernelDenial = KernelGovernanceGuard.checkInvariants(authReq);
            if (kernelDenial != null) {
                throw new HarnessAuthorizationException(kernelDenial.getErrorCode(), kernelDenial.getReason());
            }
        }
    }

    private InviteRow findByInviteForUpdate(Connection connection,
                                            String tenantId,
                                            String inviteHash) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(dialect.supportsForUpdate() ? SQL_FIND_BY_INVITE_FOR_UPDATE : SQL_FIND_BY_INVITE)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, inviteHash);
            try (ResultSet rs = st.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                String nodeId = rs.getString(1);
                long expiresAt = rs.getLong(3);
                if (rs.wasNull()) {
                    expiresAt = 0L;
                }
                FleetNodeRecord record = decodeNode(rs.getString(4));
                return new InviteRow(nodeId, expiresAt, record);
            }
        }
    }

    private NodeRow findNodeForUpdate(Connection connection, String tenantId, String nodeId) throws SQLException {
        return readNodeRow(connection, dialect.supportsForUpdate() ? SQL_FIND_BY_NODE_FOR_UPDATE : SQL_FIND_BY_NODE, tenantId, nodeId);
    }

    private NodeRow findNode(Connection connection, String tenantId, String nodeId) throws SQLException {
        return readNodeRow(connection, SQL_FIND_BY_NODE, tenantId, nodeId);
    }

    private NodeRow readNodeRow(Connection connection, String sql, String tenantId, String nodeId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, nodeId);
            try (ResultSet rs = st.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                String tokenHash = rs.getString(2);
                FleetNodeRecord record = decodeNode(rs.getString(5));
                return new NodeRow(tokenHash, record);
            }
        }
    }

    private void upsertNodeRow(Connection connection,
                               String tenantId,
                               FleetNodeRecord node,
                               long updatedAt) throws SQLException {
        // Ensure plaintext credentialToken is never persisted to ai4j_harness_nodes by onboarding store.
        FleetNodeRecord sanitized = node.toBuilder().credentialToken(null).build();
        String topology = sanitized.getTopology() == null
                ? FleetTopology.FLEET_EDGE.name() : sanitized.getTopology().name();
        String status = sanitized.getStatus() == null
                ? FleetNodeStatus.PENDING_APPROVAL.name() : sanitized.getStatus().name();
        String tagsJson = HarnessJson.toJson(sanitized.getTags() == null
                ? Collections.<String>emptyList() : sanitized.getTags());
        String agentsJson = HarnessJson.toJson(sanitized.getAllowedAgents() == null
                ? Collections.<String>emptyList() : sanitized.getAllowedAgents());
        String scopesJson = HarnessJson.toJson(sanitized.getAllowedScopeKeys() == null
                ? Collections.<String>emptyList() : sanitized.getAllowedScopeKeys());
        String payloadJson = HarnessJson.toJson(sanitized);

        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement st = connection.prepareStatement(PG_UPSERT_NODE)) {
                bindNodeInsert(st, tenantId, sanitized, topology, status, tagsJson, agentsJson, scopesJson,
                        updatedAt, payloadJson);
                st.executeUpdate();
            }
            return;
        }
        int updated;
        try (PreparedStatement st = connection.prepareStatement(H2_UPDATE_NODE)) {
            st.setString(1, topology);
            setNullableString(st, 2, sanitized.getDisplayName());
            st.setString(3, status);
            setNullableString(st, 4, sanitized.getCredentialTokenHash());
            setNullableString(st, 5, sanitized.getInviteCodeHash());
            setNullableLong(st, 6, sanitized.getInviteExpiresAtEpochMs());
            setNullableString(st, 7, sanitized.getProtocolVersion());
            st.setLong(8, sanitized.getWriterEpochAtJoin());
            st.setLong(9, sanitized.getLastSyncSeq());
            st.setInt(10, sanitized.getMaxConcurrentExecutions());
            st.setInt(11, sanitized.getActiveExecutions());
            st.setString(12, tagsJson);
            st.setString(13, agentsJson);
            st.setString(14, scopesJson);
            st.setLong(15, sanitized.getJoinedAtEpochMs());
            st.setLong(16, sanitized.getLastHeartbeatEpochMs());
            st.setLong(17, sanitized.getUnregisteredAtEpochMs());
            setNullableString(st, 18, sanitized.getUnregisterReason());
            st.setLong(19, Math.max(1L, sanitized.getVersion()));
            st.setLong(20, updatedAt);
            st.setString(21, payloadJson);
            st.setString(22, tenantId);
            st.setString(23, harnessId);
            st.setString(24, sanitized.getNodeId());
            updated = st.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement st = connection.prepareStatement(H2_INSERT_NODE)) {
                bindNodeInsert(st, tenantId, sanitized, topology, status, tagsJson, agentsJson, scopesJson,
                        updatedAt, payloadJson);
                st.executeUpdate();
            }
        }
    }

    private void bindNodeInsert(PreparedStatement st,
                                String tenantId,
                                FleetNodeRecord node,
                                String topology,
                                String status,
                                String tagsJson,
                                String agentsJson,
                                String scopesJson,
                                long updatedAt,
                                String payloadJson) throws SQLException {
        st.setString(1, tenantId);
        st.setString(2, harnessId);
        st.setString(3, node.getNodeId());
        st.setString(4, topology);
        setNullableString(st, 5, node.getDisplayName());
        st.setString(6, status);
        setNullableString(st, 7, node.getCredentialTokenHash());
        setNullableString(st, 8, node.getInviteCodeHash());
        setNullableLong(st, 9, node.getInviteExpiresAtEpochMs());
        setNullableString(st, 10, node.getProtocolVersion());
        st.setLong(11, node.getWriterEpochAtJoin());
        st.setLong(12, node.getLastSyncSeq());
        st.setInt(13, node.getMaxConcurrentExecutions());
        st.setInt(14, node.getActiveExecutions());
        st.setString(15, tagsJson);
        st.setString(16, agentsJson);
        st.setString(17, scopesJson);
        st.setLong(18, node.getJoinedAtEpochMs());
        st.setLong(19, node.getLastHeartbeatEpochMs());
        st.setLong(20, node.getUnregisteredAtEpochMs());
        setNullableString(st, 21, node.getUnregisterReason());
        st.setLong(22, Math.max(1L, node.getVersion()));
        st.setLong(23, updatedAt);
        st.setString(24, payloadJson);
    }

    private void deleteNodeRow(Connection connection, String tenantId, String nodeId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_DELETE_NODE)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, nodeId);
            st.executeUpdate();
        }
    }

    private static FleetNodeRecord decodeNode(String json) {
        FleetNodeRecord record = HarnessJson.fromJson(json, FleetNodeRecord.class);
        if (record == null) {
            throw new HarnessStoreException("corrupt FleetNodeRecord payload in ai4j_harness_nodes");
        }
        return record;
    }

    private static String generateSecret(String prefix, int byteLength) {
        byte[] bytes = new byte[byteLength];
        SECURE_RANDOM.nextBytes(bytes);
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    private static void setNullableString(PreparedStatement st, int index, String value) throws SQLException {
        if (value == null) {
            st.setNull(index, Types.VARCHAR);
        } else {
            st.setString(index, value);
        }
    }

    private static void setNullableLong(PreparedStatement st, int index, long value) throws SQLException {
        if (value <= 0L) {
            st.setNull(index, Types.BIGINT);
        } else {
            st.setLong(index, value);
        }
    }

    private static final class InviteRow {
        private final String nodeId;
        private final long inviteExpiresAt;
        private final FleetNodeRecord record;

        private InviteRow(String nodeId, long inviteExpiresAt, FleetNodeRecord record) {
            this.nodeId = nodeId;
            this.inviteExpiresAt = inviteExpiresAt;
            this.record = record;
        }
    }

    private static final class NodeRow {
        private final String credentialTokenHash;
        private final FleetNodeRecord record;

        private NodeRow(String credentialTokenHash, FleetNodeRecord record) {
            this.credentialTokenHash = credentialTokenHash;
            this.record = record;
        }
    }
}

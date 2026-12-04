package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;
import io.github.lnyocly.ai4j.harness.fleet.FleetTopology;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.fleet.NodeApprovalResult;
import io.github.lnyocly.ai4j.harness.fleet.NodeEnrollmentRequest;
import io.github.lnyocly.ai4j.harness.fleet.NodeInviteIssueResult;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Handles Auth discovery/login/logout/directory and Fleet node onboarding/lifecycle operations
 * on behalf of {@link HarnessCenterController}.
 */
final class HarnessCenterNodeAndAuthHandler {

    private final HarnessCenterSupport support;

    HarnessCenterNodeAndAuthHandler(HarnessCenterSupport support) {
        this.support = support;
    }

    Map<String, Object> authMethods() {
        List<IdentityProvider> providers = support.resolveIdentityProviders();
        List<AuthCapabilityManifest> manifests = new ArrayList<AuthCapabilityManifest>(providers.size());
        for (IdentityProvider provider : providers) {
            if (provider != null && provider.capabilityManifest() != null) {
                manifests.add(provider.capabilityManifest());
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("methods", manifests);
        out.put("multiTenant", Boolean.valueOf(support.properties.isMultiTenant()));
        out.put("minEdgeProtocolVersion", Integer.valueOf(support.effectiveMinEdgeProtocolVersion()));
        out.put("currentEdgeProtocolVersion", Integer.valueOf(HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION));
        return out;
    }

    AuthSession login(Map<String, Object> body) {
        Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validateLoginPayload(payload);

        String requestedProviderId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("providerId")));
        IdentityProvider provider = support.selectIdentityProvider(requestedProviderId);
        if (provider == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    requestedProviderId == null
                            ? "no IdentityProvider configured"
                            : "unknown IdentityProvider: " + requestedProviderId);
        }

        AuthCredentials.Type credType = HarnessCenterSupport.parseCredentialsType(
                HarnessCenterSupport.asString(payload.get("type")), payload);
        String tenantId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("tenantId")));
        if (tenantId == null && !support.properties.isMultiTenant()) {
            tenantId = support.properties.getDefaultTenantId();
        }
        AuthCredentials credentials = AuthCredentials.builder()
                .type(credType)
                .tenantId(tenantId)
                .username(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("username"))))
                .password(HarnessCenterSupport.asString(payload.get("password")))
                .token(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("token"))))
                .deviceId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("deviceId"))))
                .attributes(HarnessCenterSupport.asObjectMap(payload.get("attributes")))
                .build();
        return provider.authenticate(credentials);
    }

    Map<String, Object> logout(String authorization, Map<String, Object> body) {
        if (body != null) {
            ZeroCredentialGuard.validatePayload(body);
        }
        final String bearerToken = HarnessCenterSupport.requireBearerToken(authorization);
        final HarnessCenterSupport.VerifiedAuth verified = support.authenticateBearer(bearerToken);
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            boolean allDevices = body != null && HarnessCenterSupport.asBoolean(body.get("allDevices"), false);
            String deviceId = body == null ? null : HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("deviceId")));
            if (allDevices || deviceId != null) {
                verified.provider.revokeSubjectSessions(
                        verified.principal.getTenantId(),
                        verified.principal.getPrincipalId(),
                        allDevices ? null : deviceId);
            } else {
                verified.provider.revokeToken(bearerToken);
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("loggedOut", Boolean.TRUE);
            out.put("principalId", verified.principal.getPrincipalId());
            out.put("tenantId", verified.principal.getTenantId());
            return out;
        }
    }

    AuthPrincipal me(String authorization) {
        final HarnessCenterSupport.VerifiedAuth verified =
                support.authenticateBearer(HarnessCenterSupport.requireBearerToken(authorization));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            return verified.principal;
        }
    }

    Map<String, Object> listDepartments(String authorization, String tenantHeader, String tenantParam) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        return support.executeAsUser(authorization, requestedTenant, AuthAction.READ_DIRECTORY,
                "directory", null, null, null, new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        List<DepartmentInfo> merged = new ArrayList<DepartmentInfo>();
                        Set<String> seenIds = new LinkedHashSet<String>();
                        for (DirectoryResolver resolver : support.resolveDirectoryResolvers()) {
                            List<DepartmentInfo> depts = resolver.listDepartments(principal.getTenantId());
                            if (depts == null) {
                                continue;
                            }
                            for (DepartmentInfo dept : depts) {
                                if (dept != null && seenIds.add(dept.getDepartmentId())) {
                                    merged.add(dept);
                                }
                            }
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("tenantId", principal.getTenantId());
                        out.put("departments", merged);
                        return out;
                    }
                });
    }

    List<FleetNodeRecord> listNodes(String authorization, String tenantHeader, String tenantParam, String status) {
        final FleetNodeStatus parsedStatus = HarnessCenterSupport.parseEnum(
                FleetNodeStatus.class, status, "fleet node status");
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_NODES, "fleet_node", null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<List<FleetNodeRecord>>() {
                    @Override
                    public List<FleetNodeRecord> execute(AuthPrincipal principal) {
                        List<FleetNodeRecord> raw;
                        if (support.nodeOnboardingStore != null) {
                            raw = support.nodeOnboardingStore.listNodes(principal.getTenantId(), parsedStatus);
                        } else if (support.gateway.getStore() instanceof HarnessIncrementalStore) {
                            raw = ((HarnessIncrementalStore) support.gateway.getStore())
                                    .listNodes(parsedStatus == null ? null : parsedStatus.name());
                        } else {
                            raw = support.fleetCenter.listNodes();
                        }
                        List<FleetNodeRecord> sanitized = new ArrayList<FleetNodeRecord>(raw.size());
                        for (FleetNodeRecord node : raw) {
                            if (node == null) {
                                continue;
                            }
                            if (parsedStatus != null && node.getStatus() != parsedStatus) {
                                continue;
                            }
                            sanitized.add(ZeroCredentialGuard.sanitizeNode(node));
                        }
                        return sanitized;
                    }
                });
    }

    ResponseEntity<Map<String, Object>> issueNodeInvite(String authorization,
                                                        String idemHeader,
                                                        String tenantHeader,
                                                        Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(payload.get("idempotencyKey")));
        final String preboundNodeId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("preboundNodeId")));
        final long ttlMillis = HarnessCenterSupport.asLong(
                payload.get("ttlMillis"), JdbcNodeOnboardingStore.DEFAULT_INVITE_TTL_MILLIS);

        return support.executeAsUser(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader),
                AuthAction.ISSUE_NODE_INVITE, "fleet_node", preboundNodeId, preboundNodeId, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        if (support.nodeOnboardingStore == null) {
                            throw new HarnessValidationException("NODE_ONBOARDING_UNAVAILABLE",
                                    "JdbcNodeOnboardingStore requires a configured DataSource");
                        }
                        HarnessCenterIdempotencyStore.StoredReceipt cached =
                                support.idempotencyStore.find(principal.getTenantId(), "nodes:invite", idempotencyKey);
                        if (cached != null) {
                            Map<String, Object> replay = HarnessCenterIdempotencyStore.decodeMapResponse(cached);
                            replay.put("idempotentReplay", Boolean.TRUE);
                            return ResponseEntity.status(cached.getStatusCode()).body(replay);
                        }
                        NodeInviteIssueResult issued = support.nodeOnboardingStore.issueInvite(
                                principal.getTenantId(), preboundNodeId, ttlMillis, principal);

                        Map<String, Object> persistentView = new LinkedHashMap<String, Object>();
                        persistentView.put("nodeId", issued.getNodeId());
                        persistentView.put("inviteCodeHash", issued.getInviteCodeHash());
                        persistentView.put("expiresAtEpochMs", Long.valueOf(issued.getExpiresAtEpochMs()));
                        persistentView.put("issuedBy", issued.getIssuedBy());
                        persistentView.put("node", ZeroCredentialGuard.sanitizeNode(issued.getNode()));
                        // Persist ONLY hash/metadata in idempotency store — never persist plaintext inviteCode.
                        support.idempotencyStore.save(principal.getTenantId(), "nodes:invite", idempotencyKey,
                                issued.getNodeId(), 200, persistentView);

                        Map<String, Object> response = new LinkedHashMap<String, Object>(persistentView);
                        response.put("inviteCode", issued.getInviteCode());
                        return ResponseEntity.ok(response);
                    }
                });
    }

    FleetNodeRecord enrollNode(String protocolVersionHeader, String tenantHeader, Map<String, Object> body) {
        int clientProtocol = support.requireEdgeProtocolVersion(protocolVersionHeader);
        if (body == null) {
            throw new HarnessValidationException("node enrollment body is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        if (support.nodeOnboardingStore == null) {
            throw new HarnessValidationException("NODE_ONBOARDING_UNAVAILABLE",
                    "JdbcNodeOnboardingStore requires a configured DataSource");
        }
        String tenantId = support.resolveUnauthenticatedTenantId(
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader));
        NodeEnrollmentRequest req = NodeEnrollmentRequest.builder()
                .inviteCode(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("inviteCode"))))
                .nodeId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("nodeId"))))
                .displayName(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("displayName"))))
                .topology(HarnessCenterSupport.parseEnum(
                        FleetTopology.class, HarnessCenterSupport.asString(body.get("topology")), "fleet topology"))
                .protocolVersion(HarnessCenterSupport.firstNonBlank(
                        HarnessCenterSupport.asString(body.get("protocolVersion")), String.valueOf(clientProtocol)))
                .maxConcurrentExecutions(HarnessCenterSupport.asInt(body.get("maxConcurrentExecutions"), 4))
                .tags(HarnessCenterSupport.asStringList(body.get("tags")))
                .allowedAgents(HarnessCenterSupport.asStringList(body.get("allowedAgents")))
                .allowedScopeKeys(HarnessCenterSupport.asStringList(body.get("allowedScopeKeys")))
                .build();

        try (TenantContext.Scope ignored = TenantContext.open(tenantId)) {
            FleetNodeRecord enrolled = ZeroCredentialGuard.sanitizeNode(
                    support.nodeOnboardingStore.applyWithInvite(tenantId, req));
            Map<String, Object> evt = new LinkedHashMap<String, Object>();
            evt.put("nodeId", enrolled.getNodeId());
            evt.put("status", enrolled.getStatus() == null ? null : enrolled.getStatus().name());
            support.sseHub.publishEvent(tenantId, "fleet.node_enrolled", "FLEET_NODE", enrolled.getNodeId(), 0L, evt);
            return enrolled;
        }
    }

    ResponseEntity<Map<String, Object>> approveNode(String authorization,
                                                    String idemHeader,
                                                    String tenantHeader,
                                                    final String nodeId,
                                                    Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(payload.get("idempotencyKey")));

        return support.executeAsUser(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader),
                AuthAction.APPROVE_NODE, "fleet_node", nodeId, nodeId, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        if (support.nodeOnboardingStore == null) {
                            throw new HarnessValidationException("NODE_ONBOARDING_UNAVAILABLE",
                                    "JdbcNodeOnboardingStore requires a configured DataSource");
                        }
                        HarnessCenterIdempotencyStore.StoredReceipt cached =
                                support.idempotencyStore.find(principal.getTenantId(), "nodes:approve:" + nodeId, idempotencyKey);
                        if (cached != null) {
                            Map<String, Object> replay = HarnessCenterIdempotencyStore.decodeMapResponse(cached);
                            replay.put("idempotentReplay", Boolean.TRUE);
                            return ResponseEntity.status(cached.getStatusCode()).body(replay);
                        }
                        NodeApprovalResult approved = support.nodeOnboardingStore.approveNode(
                                principal.getTenantId(), nodeId, principal);

                        Map<String, Object> persistentView = new LinkedHashMap<String, Object>();
                        persistentView.put("node", ZeroCredentialGuard.sanitizeNode(approved.getNode()));
                        persistentView.put("credentialTokenHash", approved.getCredentialTokenHash());
                        persistentView.put("approvedBy", approved.getApprovedBy());
                        persistentView.put("approvedAtEpochMs", Long.valueOf(approved.getApprovedAtEpochMs()));
                        // Persist ONLY hash/metadata — never persist plaintext node credential token.
                        support.idempotencyStore.save(principal.getTenantId(), "nodes:approve:" + nodeId,
                                idempotencyKey, nodeId, 200, persistentView);

                        Map<String, Object> evt = new LinkedHashMap<String, Object>();
                        evt.put("nodeId", nodeId);
                        evt.put("status", FleetNodeStatus.ACTIVE.name());
                        evt.put("approvedBy", approved.getApprovedBy());
                        support.sseHub.publishEvent(principal.getTenantId(), "fleet.node_approved", "FLEET_NODE", nodeId, 0L, evt);

                        Map<String, Object> response = new LinkedHashMap<String, Object>(persistentView);
                        response.put("credentialToken", approved.getCredentialToken());
                        return ResponseEntity.ok(response);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> drainNode(String authorization,
                                                  String idemHeader,
                                                  String tenantHeader,
                                                  final String nodeId,
                                                  Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(payload.get("idempotencyKey")));
        final String reason = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("reason")));

        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader),
                AuthAction.DRAIN_NODE, "fleet_node", nodeId, nodeId, null, "nodes:drain:" + nodeId, idempotencyKey,
                new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        FleetNodeRecord node = support.nodeOnboardingStore != null
                                ? support.nodeOnboardingStore.drainNode(principal.getTenantId(), nodeId, reason, principal)
                                : support.fleetCenter.drainNode(nodeId, reason, principal.toHarnessActor());
                        FleetNodeRecord sanitized = ZeroCredentialGuard.sanitizeNode(node);
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("node", sanitized);
                        Map<String, Object> evt = new LinkedHashMap<String, Object>();
                        evt.put("nodeId", nodeId);
                        evt.put("status", FleetNodeStatus.DRAINING.name());
                        support.sseHub.publishEvent(principal.getTenantId(), "fleet.node_draining", "FLEET_NODE", nodeId, 0L, evt);
                        return new HarnessCenterSupport.MutationResult(nodeId, out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> revokeNode(String authorization,
                                                   String idemHeader,
                                                   String tenantHeader,
                                                   final String nodeId,
                                                   Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(payload.get("idempotencyKey")));
        final String reason = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("reason")));

        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader),
                AuthAction.REVOKE_NODE, "fleet_node", nodeId, nodeId, null, "nodes:revoke:" + nodeId, idempotencyKey,
                new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        FleetNodeRecord node = support.nodeOnboardingStore != null
                                ? support.nodeOnboardingStore.revokeNode(principal.getTenantId(), nodeId, reason, principal)
                                : support.fleetCenter.revokeNode(nodeId, reason, principal.toHarnessActor());
                        FleetNodeRecord sanitized = ZeroCredentialGuard.sanitizeNode(node);
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("node", sanitized);
                        Map<String, Object> evt = new LinkedHashMap<String, Object>();
                        evt.put("nodeId", nodeId);
                        evt.put("status", FleetNodeStatus.REVOKED.name());
                        support.sseHub.publishEvent(principal.getTenantId(), "fleet.node_revoked", "FLEET_NODE", nodeId, 0L, evt);
                        return new HarnessCenterSupport.MutationResult(nodeId, out);
                    }
                });
    }
}

package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationDecision;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.peer.PeerMessageRoutingGuard;
import io.github.lnyocly.ai4j.harness.peer.PeerRequestDraft;
import io.github.lnyocly.ai4j.harness.peer.PeerRequestKind;
import io.github.lnyocly.ai4j.harness.peer.PeerRequestPromotionResult;
import io.github.lnyocly.ai4j.harness.peer.PeerRequestRecord;
import io.github.lnyocly.ai4j.harness.peer.PeerRequestService;
import io.github.lnyocly.ai4j.harness.peer.PeerRequestStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Boot 2/3/4-compatible REST controller exposing structured Resident CEO to Resident CEO
 * {@code PeerRequest} endpoints ({@code /peers/requests/**}) on Harness Center.
 *
 * <p>Enforces anti-spoofing against the authenticated {@link AuthPrincipal}, blocks
 * worker-to-worker requests via {@link PeerMessageRoutingGuard}, applies writer-epoch fenced
 * atomic claim, and promotes {@code DELEGATE} requests into formal Harness tasks under the
 * hybrid write-surface overlap guardrail (auto-{@code DEPENDS_ON} or {@code PENDING_APPROVAL}).</p>
 */
@RestController
public class HarnessCenterPeerRequestHandler {

    static final String EVENT_CREATED = "peer.request_created";
    static final String EVENT_CLAIMED = "peer.request_claimed";
    static final String EVENT_UPDATED = "peer.request_updated";
    static final String EVENT_PROMOTED = "peer.request_promoted";
    static final String ENTITY_TYPE = "peer_request";

    private final HarnessCenterSupport support;
    private final PeerRequestService requestService;

    public HarnessCenterPeerRequestHandler(HarnessCommandGateway gateway,
                                           FleetCenterService fleetCenter,
                                           AiHarnessProperties properties,
                                           HarnessCenterSseHub sseHub,
                                           JdbcNodeOnboardingStore nodeOnboardingStore,
                                           HarnessAuthorizer authorizer,
                                           List<IdentityProvider> identityProviders,
                                           List<DirectoryResolver> directoryResolvers,
                                           ExtensionRegistry extensionRegistry,
                                           HarnessTenantWakePublisher wakePublisher) {
        this.support = new HarnessCenterSupport(
                gateway, fleetCenter, properties, sseHub, nodeOnboardingStore,
                authorizer, identityProviders, directoryResolvers, extensionRegistry, wakePublisher);
        this.requestService = new PeerRequestService(gateway);
    }

    // ---- Create ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/peers/requests")
    public ResponseEntity<Map<String, Object>> createPeerRequest(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("peer request payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        final String requestedSender = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("senderActorId")),
                HarnessCenterSupport.asString(body.get("sender")));
        final String recipientActorId = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("recipientActorId")),
                HarnessCenterSupport.asString(body.get("recipient")));
        if (recipientActorId == null) {
            throw new HarnessValidationException(PeerRequestService.ERROR_INVALID_INPUT + ": recipientActorId is required");
        }
        final PeerRequestKind kind = parseKind(HarnessCenterSupport.asString(body.get("kind")));
        final String requestedAction = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("requestedAction")),
                defaultRequestedAction(kind));
        final String scopeKey = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("scopeKey")));

        return support.executeAsUser(authorization, requestedTenant, AuthAction.SEND_PEER_MESSAGE,
                ENTITY_TYPE, recipientActorId, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        String effectiveSender = requestedSender != null
                                ? requestedSender : defaultActorId(principal);
                        requireActorAccess(principal, effectiveSender, "create peer request as");
                        if (principal.isWorkerNode() || PeerMessageRoutingGuard.isWorkerActor(effectiveSender)) {
                            throw new HarnessValidationException(
                                    PeerMessageRoutingGuard.ERROR_WORKER_PEER_FORBIDDEN,
                                    "worker actor '" + effectiveSender
                                            + "' cannot open structured PeerRequests; workers report/escalate upward");
                        }
                        PeerRequestRecord created = requestService.open(PeerRequestDraft.builder()
                                .scopeKey(scopeKey)
                                .kind(kind)
                                .senderActorId(effectiveSender)
                                .senderProjectId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("senderProjectId"))))
                                .senderPersonId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("senderPersonId"))))
                                .recipientActorId(recipientActorId)
                                .recipientProjectId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("recipientProjectId"))))
                                .recipientPersonId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("recipientPersonId"))))
                                .title(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("title"))))
                                .body(HarnessCenterSupport.asString(body.get("body")))
                                .requestedAction(requestedAction)
                                .idempotencyKey(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("idempotencyKey"))))
                                .metadata(HarnessCenterSupport.asObjectMap(body.get("metadata")))
                                .build(), effectiveSender);
                        publish(principal.getTenantId(), EVENT_CREATED, created);
                        return ResponseEntity.ok(recordResponse(created));
                    }
                });
    }

    // ---- List ----

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/peers/requests")
    public Map<String, Object> listPeerRequests(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "status", required = false) final String status,
            @RequestParam(value = "recipientActorId", required = false) final String recipientActorId,
            @RequestParam(value = "scopeKey", required = false) final String scopeKey) {
        final PeerRequestStatus parsedStatus = HarnessCenterSupport.parseEnum(
                PeerRequestStatus.class, status, "peer request status");
        final String normalizedRecipient = HarnessCenterSupport.trimToNull(recipientActorId);
        final String normalizedScope = HarnessCenterSupport.trimToNull(scopeKey);
        return support.executeAsUser(authorization,
                HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_PEER_INBOX, ENTITY_TYPE, normalizedRecipient, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        List<PeerRequestRecord> matched = new ArrayList<PeerRequestRecord>();
                        for (PeerRequestRecord record : requestService.list()) {
                            if (parsedStatus != null && record.getStatus() != parsedStatus) {
                                continue;
                            }
                            if (normalizedRecipient != null && !normalizedRecipient.equals(record.getRecipientActorId())) {
                                continue;
                            }
                            if (normalizedScope != null && !normalizedScope.equals(record.getScopeKey())) {
                                continue;
                            }
                            matched.add(record);
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("requests", matched);
                        out.put("count", Integer.valueOf(matched.size()));
                        return out;
                    }
                });
    }

    // ---- Claim ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/peers/requests/{requestId}/claim")
    public ResponseEntity<Map<String, Object>> claimPeerRequest(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("requestId") final String requestId,
            @RequestBody(required = false) final Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? new LinkedHashMap<String, Object>() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        final String requestedClaimer = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("claimerActorId")));
        final long writerEpoch = parseWriterEpoch(payload.get("writerEpoch"));

        return support.executeAsUser(authorization, requestedTenant, AuthAction.SEND_PEER_MESSAGE,
                ENTITY_TYPE, requestId, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        String claimer = requestedClaimer != null ? requestedClaimer : defaultActorId(principal);
                        requireActorAccess(principal, claimer, "claim peer request as");
                        PeerRequestRecord claimed = requestService.claim(requestId, claimer, writerEpoch);
                        publish(principal.getTenantId(), EVENT_CLAIMED, claimed);
                        return ResponseEntity.ok(recordResponse(claimed));
                    }
                });
    }

    // ---- Reply ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/peers/requests/{requestId}/reply")
    public ResponseEntity<Map<String, Object>> replyPeerRequest(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("requestId") final String requestId,
            @RequestBody(required = false) final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("peer request reply payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        final String requestedActor = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("actorId")));
        final String answer = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("answer")),
                HarnessCenterSupport.asString(body.get("body")));
        final String resultSummary = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("resultSummary")));
        final String outcome = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("outcome")),
                HarnessCenterSupport.asString(body.get("status")));
        final boolean done = "DONE".equalsIgnoreCase(outcome);
        if (!done && HarnessCenterSupport.trimToNull(answer) == null) {
            throw new HarnessValidationException(PeerRequestService.ERROR_INVALID_INPUT + ": answer is required");
        }

        return support.executeAsUser(authorization, requestedTenant, AuthAction.SEND_PEER_MESSAGE,
                ENTITY_TYPE, requestId, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        String actor = requestedActor != null ? requestedActor : defaultActorId(principal);
                        requireActorAccess(principal, actor, "reply to peer request as");
                        PeerRequestRecord updated = done
                                ? requestService.complete(requestId, actor,
                                        resultSummary != null ? resultSummary : answer)
                                : requestService.answer(requestId, actor, answer);
                        publish(principal.getTenantId(), EVENT_UPDATED, updated);
                        return ResponseEntity.ok(recordResponse(updated));
                    }
                });
    }

    // ---- Reject ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/peers/requests/{requestId}/reject")
    public ResponseEntity<Map<String, Object>> rejectPeerRequest(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("requestId") final String requestId,
            @RequestBody(required = false) final Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? new LinkedHashMap<String, Object>() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        final String reason = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("reason")),
                HarnessCenterSupport.asString(payload.get("rejectedReason")));
        if (reason == null) {
            throw new HarnessValidationException(
                    PeerRequestService.ERROR_INVALID_INPUT + ": a non-empty reason is required to reject a peer request");
        }
        final String requestedActor = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("actorId")));

        return support.executeAsUser(authorization, requestedTenant, AuthAction.SEND_PEER_MESSAGE,
                ENTITY_TYPE, requestId, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        String actor = requestedActor != null ? requestedActor : defaultActorId(principal);
                        requireActorAccess(principal, actor, "reject peer request as");
                        PeerRequestRecord rejected = requestService.reject(requestId, actor, reason);
                        publish(principal.getTenantId(), EVENT_UPDATED, rejected);
                        return ResponseEntity.ok(recordResponse(rejected));
                    }
                });
    }

    // ---- Promote / Approve ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/peers/requests/{requestId}/promote")
    public ResponseEntity<Map<String, Object>> promotePeerRequest(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("requestId") final String requestId,
            @RequestBody(required = false) final Map<String, Object> body) {
        return promote(authorization, tenantHeader, requestId, body, false);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/peers/requests/{requestId}/approve")
    public ResponseEntity<Map<String, Object>> approvePeerRequest(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("requestId") final String requestId,
            @RequestBody(required = false) final Map<String, Object> body) {
        return promote(authorization, tenantHeader, requestId, body, true);
    }

    private ResponseEntity<Map<String, Object>> promote(String authorization,
                                                        String tenantHeader,
                                                        final String requestId,
                                                        final Map<String, Object> body,
                                                        final boolean approvalOverride) {
        if (body == null) {
            throw new HarnessValidationException("peer request promotion payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        final String requestedActor = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("actorId")));
        final boolean autoSequence = approvalOverride || parseStrictBoolean(
                body.get("autoSequenceOnOverlap"), "autoSequenceOnOverlap", false);

        return support.executeAsUser(authorization, requestedTenant, AuthAction.CREATE_TASK,
                ENTITY_TYPE, requestId, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        PeerRequestRecord existing = requestService.get(requestId);
                        if (existing == null) {
                            throw new HarnessValidationException(PeerRequestService.ERROR_NOT_FOUND,
                                    "peer request '" + requestId + "' was not found");
                        }
                        String actor = requestedActor != null
                                ? requestedActor
                                : HarnessCenterSupport.firstNonBlank(existing.getClaimerActorId(), defaultActorId(principal));
                        requireActorAccess(principal, actor, "promote peer request as");
                        HarnessTaskSpec spec = buildTaskSpec(body, existing);
                        PeerRequestPromotionResult result = requestService.promoteToTask(
                                requestId, actor, spec, autoSequence);
                        PeerRequestRecord updated = requestService.get(requestId);
                        PeerRequestRecord effective = updated != null ? updated : existing;
                        publish(principal.getTenantId(),
                                result.isPromoted() ? EVENT_PROMOTED : EVENT_UPDATED, effective);
                        Map<String, Object> out = recordResponse(effective);
                        out.put("promotion", result);
                        out.put("outcome", result.getOutcome());
                        out.put("promotedTaskId", result.getPromotedTaskId());
                        out.put("dependsOnTaskIds", result.getDependsOnTaskIds());
                        out.put("highConfidenceOverlaps", result.getHighConfidenceOverlaps());
                        return ResponseEntity.ok(out);
                    }
                });
    }

    private static Map<String, Object> recordResponse(PeerRequestRecord record) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("request", record);
        out.put("requestId", record.getRequestId());
        out.put("status", record.getStatus().name());
        out.put("promotedTaskId", record.getPromotedTaskId());
        return out;
    }

    private HarnessTaskSpec buildTaskSpec(Map<String, Object> body, PeerRequestRecord request) {
        String scopeKey = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("scopeKey")), request.getScopeKey());
        String title = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("title")), request.getTitle());
        if (HarnessCenterSupport.trimToNull(title) == null) {
            throw new HarnessValidationException(PeerRequestService.ERROR_INVALID_INPUT + ": title is required");
        }
        String goal = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("goal")), request.getBody());
        return HarnessTaskSpec.builder()
                .taskId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("taskId"))))
                .scopeKey(HarnessCenterSupport.trimToNull(scopeKey))
                .title(title)
                .goal(goal)
                .plan(HarnessCenterSupport.asString(body.get("plan")))
                .parentTaskId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("parentTaskId"))))
                .workId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("workId"))))
                .verticalKind(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("verticalKind"))))
                .targetNodeId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("targetNodeId"))))
                .requiredTags(HarnessCenterSupport.asStringList(body.get("requiredTags")))
                .assignedAgentId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("assignedAgentId"))))
                .priority(HarnessCenterSupport.asInt(body.get("priority"), 0))
                .idempotencyKey(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("idempotencyKey"))))
                .tags(HarnessCenterSupport.asStringList(body.get("tags")))
                .metadata(HarnessCenterSupport.asObjectMap(body.get("metadata")))
                .build();
    }

    private void publish(String tenantId, String eventType, PeerRequestRecord record) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("requestId", record.getRequestId());
        payload.put("status", record.getStatus().name());
        payload.put("kind", record.getKind() == null ? null : record.getKind().name());
        payload.put("senderActorId", record.getSenderActorId());
        payload.put("recipientActorId", record.getRecipientActorId());
        payload.put("claimerActorId", record.getClaimerActorId());
        payload.put("promotedTaskId", record.getPromotedTaskId());
        payload.put("scopeKey", record.getScopeKey());
        support.sseHub.publishEvent(tenantId, eventType, ENTITY_TYPE,
                record.getRequestId(), 0L, payload);
    }

    private static PeerRequestKind parseKind(String raw) {
        String trimmed = HarnessCenterSupport.trimToNull(raw);
        if (trimmed == null) {
            throw new HarnessValidationException(PeerRequestService.ERROR_INVALID_INPUT + ": kind is required");
        }
        String normalized = trimmed.toUpperCase(Locale.ROOT).replace('-', '_');
        try {
            return PeerRequestKind.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw new HarnessValidationException(
                    PeerRequestService.ERROR_INVALID_INPUT + ": invalid peer request kind: " + raw);
        }
    }

    private static String defaultRequestedAction(PeerRequestKind kind) {
        if (kind == null) {
            return null;
        }
        switch (kind) {
            case DELEGATE:
                return "delegate";
            case MERGE_REQUEST:
                return "merge-request";
            case HANDOFF:
                return "handoff";
            default:
                return "question";
        }
    }

    private static long parseWriterEpoch(Object raw) {
        if (raw == null) {
            return 0L;
        }
        if (raw instanceof Number) {
            return ((Number) raw).longValue();
        }
        String trimmed = String.valueOf(raw).trim();
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException ex) {
            throw new HarnessValidationException(PeerRequestService.ERROR_INVALID_EPOCH,
                    "writerEpoch must be a positive integer");
        }
    }

    private static boolean parseStrictBoolean(Object raw, String fieldName, boolean defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        if (raw instanceof Boolean) {
            return ((Boolean) raw).booleanValue();
        }
        String trimmed = HarnessCenterSupport.trimToNull(String.valueOf(raw));
        if (trimmed == null) {
            return defaultValue;
        }
        if ("true".equalsIgnoreCase(trimmed)) {
            return true;
        }
        if ("false".equalsIgnoreCase(trimmed)) {
            return false;
        }
        throw new HarnessValidationException(fieldName + " must be 'true' or 'false': " + raw);
    }

    private void requireActorAccess(AuthPrincipal principal, String targetActorId, String verb) {
        if (isOwnActor(principal, targetActorId) || isSameTenantAdmin(principal, targetActorId)) {
            return;
        }
        throw new HarnessAuthorizationException(
                HarnessAuthorizationException.ERROR_FORBIDDEN,
                "principal '" + principal.getPrincipalId() + "' is not authorized to " + verb
                        + " '" + targetActorId + "'");
    }

    private boolean isSameTenantAdmin(AuthPrincipal principal, String targetActorId) {
        if (principal == null || principal.isWorkerNode() || support == null || support.authorizer == null) {
            return false;
        }
        AuthorizationDecision decision = support.authorizer.evaluate(AuthorizationRequest.builder()
                .principal(principal)
                .targetTenantId(principal.getTenantId())
                .action(AuthAction.MANAGE_TENANT_ROLES)
                .resourceType(ENTITY_TYPE)
                .resourceId(targetActorId)
                .build());
        return decision != null && decision.isAllowed();
    }

    private static boolean isOwnActor(AuthPrincipal principal, String actorId) {
        if (principal == null || actorId == null) {
            return false;
        }
        String candidate = actorId.trim();
        if (candidate.isEmpty()) {
            return false;
        }
        if (candidate.equals(principal.getPrincipalId()) || candidate.equals(defaultActorId(principal))) {
            return true;
        }
        String nodeId = principal.getNodeId();
        return nodeId != null && (candidate.equals(nodeId) || candidate.equals("fleet-node:" + nodeId));
    }

    private static String defaultActorId(AuthPrincipal principal) {
        return principal.toHarnessActor().getId();
    }

    // ---- Uniform HTTP Exception Translation ----

    @ExceptionHandler(HarnessAuthorizationException.class)
    public ResponseEntity<Map<String, Object>> handleAuthorizationException(HarnessAuthorizationException ex) {
        String code = ex.getErrorCode() == null ? HarnessAuthorizationException.ERROR_FORBIDDEN : ex.getErrorCode();
        int status = HarnessCenterSupport.isUnauthenticatedCode(code) ? 401 : 403;
        return ResponseEntity.status(status).body(HarnessCenterSupport.errorBody(code, ex.getMessage()));
    }

    @ExceptionHandler(HarnessConflictException.class)
    public ResponseEntity<Map<String, Object>> handleConflictException(HarnessConflictException ex) {
        String code = ex.getErrorCode() == null ? "CONFLICT" : ex.getErrorCode();
        return ResponseEntity.status(409).body(HarnessCenterSupport.errorBody(code, ex.getMessage()));
    }

    @ExceptionHandler(HarnessValidationException.class)
    public ResponseEntity<Map<String, Object>> handleValidationException(HarnessValidationException ex) {
        String code = ex.getErrorCode() == null ? "VALIDATION_ERROR" : ex.getErrorCode();
        int status = isNotFoundCode(code) ? 404 : 400;
        return ResponseEntity.status(status).body(HarnessCenterSupport.errorBody(code, ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(HarnessCenterSupport.errorBody("INVALID_ARGUMENT", ex.getMessage()));
    }

    private static boolean isNotFoundCode(String code) {
        return HarnessCenterProtocolSupport.isNotFoundCode(code)
                || PeerRequestService.ERROR_NOT_FOUND.equals(code);
    }
}

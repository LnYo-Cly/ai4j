package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.ActorKind;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessStoreException;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.ReworkConvergenceService;
import io.github.lnyocly.ai4j.harness.ReworkDispatchDecision;
import io.github.lnyocly.ai4j.harness.ReworkDispatchRequest;
import io.github.lnyocly.ai4j.harness.ReviewFinding;
import io.github.lnyocly.ai4j.harness.audit.AuditManifest;
import io.github.lnyocly.ai4j.harness.audit.DeliveryCertificateRecord;
import io.github.lnyocly.ai4j.harness.audit.HarnessAuditExporter;
import io.github.lnyocly.ai4j.harness.audit.HarnessOfflineAuditVerifier;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.peer.ContinuationPacketRecord;
import io.github.lnyocly.ai4j.harness.peer.PeerContinuationService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Boot 2/3/4-compatible Hub REST controller exposing cross-machine peer continuation
 * ({@code /peers/{packets,checkpoint,handoff,accept,takeover}}), pure-offline audit
 * certificate export/verify ({@code /audit/{certificates,certificate,export,verify}}),
 * and same-branch/same-PR rework dispatch ({@code /tasks/{taskId}/rework}).
 */
@RestController
public class HarnessCenterContinuationAndAuditController {

    private final HarnessCenterSupport support;
    private final PeerContinuationService peerContinuationService;
    private final ReworkConvergenceService reworkConvergenceService;

    public HarnessCenterContinuationAndAuditController(HarnessCommandGateway gateway,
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
        this.peerContinuationService = new PeerContinuationService(gateway);
        this.reworkConvergenceService = new ReworkConvergenceService(gateway);
    }

    // ---- Peer Continuation (WIP handoff / offline 15-minute L1 takeover) ----

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/peers/packets")
    public Map<String, Object> listPackets(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "executionId", required = false) final String executionId,
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "scopeKey", required = false) String scopeKey) {
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        final String effectiveScope = HarnessCenterSupport.firstNonBlank(scope, scopeKey);
        return support.executeAsUser(authorization, requestedTenant, AuthAction.READ_LEDGER,
                "continuation_packet", HarnessCenterSupport.trimToNull(executionId), null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        List<ContinuationPacketRecord> packets = loadPackets(executionId, effectiveScope);
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("packets", packets);
                        out.put("count", Integer.valueOf(packets.size()));
                        return out;
                    }
                });
    }

    @PostMapping(value = "${ai4j.harness.web.base-path:/api/harness}/peers/checkpoint",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> checkpoint(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("JSON body is required for peer checkpoint");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        return support.executeAsUser(authorization, requestedTenant, AuthAction.CLAIM_EXECUTION,
                "continuation_packet", HarnessCenterSupport.trimToNull(
                        HarnessCenterSupport.asString(body.get("packetId"))), null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        ContinuationPacketRecord packet = peerContinuationService.checkpoint(
                                parseCheckpointRequest(body), principal.toHarnessActor());
                        publishContinuationEvent(principal.getTenantId(), "continuation.checkpointed", packet);
                        return ResponseEntity.ok(packetResponse(packet));
                    }
                });
    }

    @PostMapping(value = "${ai4j.harness.web.base-path:/api/harness}/peers/handoff",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> handoff(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("JSON body is required for peer handoff");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        return support.executeAsUser(authorization, requestedTenant, AuthAction.CLAIM_EXECUTION,
                "continuation_packet", HarnessCenterSupport.trimToNull(
                        HarnessCenterSupport.asString(body.get("packetId"))), null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        ContinuationPacketRecord packet = peerContinuationService.handoff(
                                parseHandoffRequest(body), principal.toHarnessActor());
                        publishContinuationEvent(principal.getTenantId(), "continuation.handoff_created", packet);
                        return ResponseEntity.ok(packetResponse(packet));
                    }
                });
    }
    @PostMapping(value = "${ai4j.harness.web.base-path:/api/harness}/peers/accept",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> acceptHandoff(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("JSON body is required to accept a peer handoff");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        return support.executeAsUser(authorization, requestedTenant, AuthAction.CLAIM_EXECUTION,
                "continuation_packet", HarnessCenterSupport.trimToNull(
                        HarnessCenterSupport.asString(body.get("packetId"))), null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        ContinuationPacketRecord packet = peerContinuationService.acceptHandoff(
                                parseAcceptRequest(body), principal.toHarnessActor());
                        publishContinuationEvent(principal.getTenantId(), "continuation.handoff_accepted", packet);
                        return ResponseEntity.ok(packetResponse(packet));
                    }
                });
    }

    @PostMapping(value = "${ai4j.harness.web.base-path:/api/harness}/peers/takeover",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> forceTakeover(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("JSON body is required for force takeover");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        return support.executeAsUser(authorization, requestedTenant, AuthAction.STEER_EXECUTION,
                "continuation_packet", HarnessCenterSupport.trimToNull(
                        HarnessCenterSupport.asString(body.get("executionId"))), null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        ContinuationPacketRecord packet = peerContinuationService.forceTakeover(
                                parseTakeoverRequest(body), principal.toHarnessActor());
                        publishContinuationEvent(principal.getTenantId(), "continuation.force_takeover", packet);
                        return ResponseEntity.ok(packetResponse(packet));
                    }
                });
    }

    // ---- Offline Audit Certificates & Exports ----

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/audit/certificates")
    public Map<String, Object> listCertificates(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "scopeKey", required = false) String scopeKey) {
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        final String effectiveScope = HarnessCenterSupport.firstNonBlank(scope, scopeKey);
        return support.executeAsUser(authorization, requestedTenant, AuthAction.READ_LEDGER,
                "delivery_certificate", null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        List<DeliveryCertificateRecord> certs =
                                new HarnessAuditExporter(support.gateway).listCertificates(effectiveScope);
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("certificates", certs);
                        out.put("count", Integer.valueOf(certs.size()));
                        return out;
                    }
                });
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/audit/certificate")
    public Map<String, Object> getCertificate(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "certificateId", required = false) final String certificateId,
            @RequestParam(value = "taskId", required = false) final String taskId) {
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        return support.executeAsUser(authorization, requestedTenant, AuthAction.READ_LEDGER,
                "delivery_certificate",
                HarnessCenterSupport.firstNonBlank(certificateId, taskId), null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        DeliveryCertificateRecord cert = findCertificate(certificateId, taskId);
                        if (cert == null) {
                            throw new HarnessValidationException("CERTIFICATE_NOT_FOUND",
                                    "delivery certificate not found for certificateId=" + certificateId
                                            + " taskId=" + taskId);
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("certificate", cert);
                        out.put("certificateId", cert.getCertificateId());
                        out.put("taskId", cert.getTaskId());
                        out.put("completionDigest", cert.getCompletionDigest());
                        return out;
                    }
                });
    }

    @PostMapping(value = "${ai4j.harness.web.base-path:/api/harness}/audit/certificate",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> issueCertificate(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("JSON body with taskId is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        String rawTaskId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("taskId")));
        if (rawTaskId == null) {
            throw new HarnessValidationException("taskId is required");
        }
        final String taskId = rawTaskId;
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        return support.executeAsUser(authorization, requestedTenant, AuthAction.COMPLETE_TASK,
                "delivery_certificate", taskId, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        AuditManifest manifest = parseManifest(body.get("manifest"));
                        DeliveryCertificateRecord cert = new HarnessAuditExporter(support.gateway)
                                .issueDeliveryCertificate(taskId, manifest, null, principal.toHarnessActor());
                        HarnessOfflineAuditVerifier.AuditVerificationResult verification =
                                new HarnessOfflineAuditVerifier().verifyDeliveryCertificate(cert, manifest);
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("certificate", cert);
                        out.put("verification", verification);
                        return ResponseEntity.ok(out);
                    }
                });
    }
    @PostMapping(value = "${ai4j.harness.web.base-path:/api/harness}/audit/export",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> exportAuditSlice(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestBody(required = false) final Map<String, Object> body) {
        final Map<String, Object> payload = body == null
                ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);
        return support.executeAsUser(authorization, requestedTenant, AuthAction.READ_LEDGER,
                "audit_export", null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        Long afterSeqRaw = parseOptionalLong(payload.get("afterSeq"), "afterSeq");
                        long afterSeq = afterSeqRaw == null ? 0L : afterSeqRaw.longValue();
                        if (afterSeq < 0L) {
                            throw new HarnessValidationException("afterSeq must be >= 0");
                        }
                        Long limitRaw = parseOptionalLong(payload.get("limit"), "limit");
                        int limit = limitRaw == null ? 1000 : limitRaw.intValue();
                        if (limit <= 0) {
                            throw new HarnessValidationException("limit must be > 0");
                        }
                        AuditManifest previous = parseManifest(payload.get("previousManifest"));
                        Path outputDir;
                        try {
                            outputDir = Files.createTempDirectory("ai4j-hub-audit-export-");
                        } catch (IOException error) {
                            throw new HarnessStoreException("failed to create audit export directory", error);
                        }
                        HarnessAuditExporter.AuditExportResult exported = new HarnessAuditExporter(support.gateway)
                                .exportSlice(outputDir, afterSeq, limit, previous, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("manifest", exported.getManifest());
                        out.put("manifestFile", exported.getManifestPath().toAbsolutePath().normalize().toString());
                        out.put("entriesFile", exported.getEntriesPath().toAbsolutePath().normalize().toString());
                        out.put("entryCount", Integer.valueOf(exported.getManifest().getEntryCount()));
                        return ResponseEntity.ok(out);
                    }
                });
    }

    /**
     * Pure-offline certificate verification: strictly ZERO database, gateway, tenant,
     * or authorization access. Accepts an inline delivery certificate (and optional bound
     * audit manifest) and verifies its completion digest and manifest binding via
     * {@link HarnessOfflineAuditVerifier}.
     */
    @PostMapping(value = "${ai4j.harness.web.base-path:/api/harness}/audit/verify",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> verifyAuditOffline(@RequestBody(required = false) Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException(
                    "JSON body with certificate and optional manifest is required for offline verification");
        }
        DeliveryCertificateRecord certificate = parseCertificate(body.get("certificate"));
        if (certificate == null) {
            throw new HarnessValidationException("certificate object is required for offline verification");
        }
        AuditManifest manifest = parseManifest(body.get("manifest"));
        HarnessOfflineAuditVerifier.AuditVerificationResult verification =
                new HarnessOfflineAuditVerifier().verifyDeliveryCertificate(certificate, manifest);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("verification", verification);
        out.put("valid", Boolean.valueOf(verification.isValid()));
        out.put("certificateVerified", Boolean.valueOf(verification.isCertificateVerified()));
        out.put("failures", verification.getFailures());
        return out;
    }

    // ---- Same-Branch/Same-PR Rework Dispatch & Convergence Circuit Breaker ----

    @PostMapping(value = "${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/rework",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> dispatchRework(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @PathVariable("taskId") final String taskId,
            @RequestBody(required = false) final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("JSON body with findings is required for rework dispatch");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        return support.executeAsUser(authorization, requestedTenant, AuthAction.UPDATE_TASK,
                "task", taskId, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        ReworkDispatchRequest request = buildReworkRequest(taskId, body);
                        ReworkDispatchDecision decision = reworkConvergenceService.dispatch(
                                request, principal.toHarnessActor());
                        Map<String, Object> out = reworkDecisionView(decision);
                        if (decision.isCircuitOpen()) {
                            out.put("message", decision.getErrorCode());
                            return ResponseEntity.status(409).body(out);
                        }
                        return ResponseEntity.ok(out);
                    }
                });
    }

    // ---- Uniform Boot 2/3/4 HTTP Exception Translation ----

    @ExceptionHandler(HarnessAuthorizationException.class)
    public ResponseEntity<Map<String, Object>> handleAuthorizationException(HarnessAuthorizationException ex) {
        String code = ex.getErrorCode() == null ? HarnessAuthorizationException.ERROR_FORBIDDEN : ex.getErrorCode();
        int status = HarnessCenterSupport.isUnauthenticatedCode(code) ? 401 : 403;
        return ResponseEntity.status(status).body(errorWithEnvelope(code, ex.getMessage()));
    }

    @ExceptionHandler(HarnessConflictException.class)
    public ResponseEntity<Map<String, Object>> handleConflictException(HarnessConflictException ex) {
        String code = ex.getErrorCode() == null ? "CONFLICT" : ex.getErrorCode();
        return ResponseEntity.status(409).body(errorWithEnvelope(code, ex.getMessage()));
    }

    @ExceptionHandler(HarnessValidationException.class)
    public ResponseEntity<Map<String, Object>> handleValidationException(HarnessValidationException ex) {
        String code = ex.getErrorCode() == null ? "VALIDATION_ERROR" : ex.getErrorCode();
        int status = isNotFoundCode(code) ? 404 : 400;
        return ResponseEntity.status(status).body(errorWithEnvelope(code, ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.status(400).body(errorWithEnvelope("INVALID_ARGUMENT", ex.getMessage()));
    }
    // ---- Internal Helpers ----

    private List<ContinuationPacketRecord> loadPackets(String executionId, String scope) {
        String execKey = HarnessCenterSupport.trimToNull(executionId);
        if (execKey != null) {
            List<ContinuationPacketRecord> list = peerContinuationService.listPacketsForExecution(execKey);
            if (scope == null) {
                return list;
            }
            List<ContinuationPacketRecord> filtered = new ArrayList<ContinuationPacketRecord>(list.size());
            for (ContinuationPacketRecord pkt : list) {
                if (pkt != null && HarnessSupport.visibleScope(pkt.getScopeKey(), scope)) {
                    filtered.add(pkt);
                }
            }
            return filtered;
        }
        List<HarnessEntityRecord> rows = support.gateway.incrementalStore().listEntitiesByType(
                HarnessEntityIndex.TYPE_CONTINUATION_PACKET, scope, null);
        List<ContinuationPacketRecord> out = new ArrayList<ContinuationPacketRecord>(rows.size());
        for (HarnessEntityRecord row : rows) {
            ContinuationPacketRecord pkt = row == null ? null : row.decode(ContinuationPacketRecord.class);
            if (pkt != null && HarnessSupport.visibleScope(pkt.getScopeKey(), scope)) {
                out.add(pkt.copy());
            }
        }
        Collections.sort(out, new Comparator<ContinuationPacketRecord>() {
            @Override
            public int compare(ContinuationPacketRecord left, ContinuationPacketRecord right) {
                int tm = Long.compare(left.getUpdatedAtEpochMs(), right.getUpdatedAtEpochMs());
                if (tm != 0) {
                    return tm;
                }
                int ep = Long.compare(left.getStewardshipEpoch(), right.getStewardshipEpoch());
                return ep != 0 ? ep
                        : String.valueOf(left.getPacketId()).compareTo(String.valueOf(right.getPacketId()));
            }
        });
        return out;
    }

    private void publishContinuationEvent(String tenantId, String eventType, ContinuationPacketRecord packet) {
        if (packet == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("packetId", packet.getPacketId());
        payload.put("executionId", packet.getExecutionId());
        payload.put("status", packet.getStatus() == null ? null : packet.getStatus().name());
        payload.put("stewardshipEpoch", Long.valueOf(packet.getStewardshipEpoch()));
        payload.put("branchName", packet.getBranchName());
        payload.put("wipCommitSha", packet.getWipCommitSha());
        support.sseHub.publishEvent(tenantId, eventType, HarnessEntityIndex.TYPE_CONTINUATION_PACKET,
                packet.getPacketId(), Math.max(1L, packet.getVersion()), payload);
    }

    private static Map<String, Object> packetResponse(ContinuationPacketRecord packet) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("packet", packet);
        out.put("packetId", packet.getPacketId());
        out.put("executionId", packet.getExecutionId());
        out.put("status", packet.getStatus() == null ? null : packet.getStatus().name());
        out.put("stewardshipEpoch", Long.valueOf(packet.getStewardshipEpoch()));
        out.put("stewardActor", packet.getStewardActor());
        out.put("confirmedByHuman", packet.getConfirmedByHuman());
        out.put("leaseId", packet.getLeaseId());
        out.put("fencingToken", Long.valueOf(packet.getFencingToken()));
        out.put("branchName", packet.getBranchName());
        out.put("wipCommitSha", packet.getWipCommitSha());
        return out;
    }

    private static PeerContinuationService.CheckpointRequest parseCheckpointRequest(Map<String, Object> body) {
        return PeerContinuationService.CheckpointRequest.builder()
                .packetId(text(body, "packetId"))
                .executionId(text(body, "executionId"))
                .checkpointId(text(body, "checkpointId"))
                .expectedStewardshipEpoch(parseOptionalLong(body.get("expectedStewardshipEpoch"),
                        "expectedStewardshipEpoch"))
                .nodeId(text(body, "nodeId"))
                .branchName(text(body, "branchName"))
                .baseCommitSha(text(body, "baseCommitSha"))
                .wipCommitSha(text(body, "wipCommitSha"))
                .bundlePath(text(body, "bundlePath"))
                .summary(text(body, "summary"))
                .receiptRefs(HarnessCenterSupport.asStringList(body.get("receiptRefs")))
                .evidenceIds(HarnessCenterSupport.asStringList(body.get("evidenceIds")))
                .artifactIds(HarnessCenterSupport.asStringList(body.get("artifactIds")))
                .metadata(HarnessCenterSupport.asObjectMap(body.get("metadata")))
                .build();
    }

    private static PeerContinuationService.HandoffRequest parseHandoffRequest(Map<String, Object> body) {
        return PeerContinuationService.HandoffRequest.builder()
                .packetId(text(body, "packetId"))
                .executionId(text(body, "executionId"))
                .checkpointId(text(body, "checkpointId"))
                .expectedStewardshipEpoch(parseOptionalLong(body.get("expectedStewardshipEpoch"),
                        "expectedStewardshipEpoch"))
                .toActor(parseActor(body.get("toActor")))
                .fromNodeId(text(body, "fromNodeId"))
                .toNodeId(text(body, "toNodeId"))
                .branchName(text(body, "branchName"))
                .baseCommitSha(text(body, "baseCommitSha"))
                .wipCommitSha(text(body, "wipCommitSha"))
                .bundlePath(text(body, "bundlePath"))
                .materializeWorktree(parseWorktreeSpec(body.get("materializeWorktree")))
                .summary(text(body, "summary"))
                .reason(text(body, "reason"))
                .receiptRefs(HarnessCenterSupport.asStringList(body.get("receiptRefs")))
                .evidenceIds(HarnessCenterSupport.asStringList(body.get("evidenceIds")))
                .artifactIds(HarnessCenterSupport.asStringList(body.get("artifactIds")))
                .metadata(HarnessCenterSupport.asObjectMap(body.get("metadata")))
                .build();
    }

    private static PeerContinuationService.AcceptHandoffRequest parseAcceptRequest(Map<String, Object> body) {
        Long leaseDuration = parseOptionalLong(body.get("leaseDurationMillis"), "leaseDurationMillis");
        return PeerContinuationService.AcceptHandoffRequest.builder()
                .packetId(text(body, "packetId"))
                .expectedStewardshipEpoch(parseOptionalLong(body.get("expectedStewardshipEpoch"),
                        "expectedStewardshipEpoch"))
                .workerId(text(body, "workerId"))
                .targetNodeId(text(body, "targetNodeId"))
                .leaseDurationMillis(leaseDuration == null ? 0L : leaseDuration.longValue())
                .materializeWorktree(parseWorktreeSpec(body.get("materializeWorktree")))
                .build();
    }

    private static PeerContinuationService.ForceTakeoverRequest parseTakeoverRequest(Map<String, Object> body) {
        Long leaseDuration = parseOptionalLong(body.get("leaseDurationMillis"), "leaseDurationMillis");
        return PeerContinuationService.ForceTakeoverRequest.builder()
                .packetId(text(body, "packetId"))
                .executionId(text(body, "executionId"))
                .expectedStewardshipEpoch(parseOptionalLong(body.get("expectedStewardshipEpoch"),
                        "expectedStewardshipEpoch"))
                .humanConfirmed(HarnessCenterSupport.asBoolean(body.get("humanConfirmed"), false))
                .enforceOfflineThreshold(true)
                .reason(text(body, "reason"))
                .newStewardActor(parseActor(body.get("newStewardActor")))
                .newWorkerId(text(body, "newWorkerId"))
                .targetNodeId(text(body, "targetNodeId"))
                .leaseDurationMillis(leaseDuration == null ? 0L : leaseDuration.longValue())
                .branchName(text(body, "branchName"))
                .wipCommitSha(text(body, "wipCommitSha"))
                .bundlePath(text(body, "bundlePath"))
                .materializeWorktree(parseWorktreeSpec(body.get("materializeWorktree")))
                .receiptRefs(HarnessCenterSupport.asStringList(body.get("receiptRefs")))
                .build();
    }
    private static ReworkDispatchRequest buildReworkRequest(String taskId, Map<String, Object> body) {
        Map<String, Object> review = body.get("review") instanceof Map
                ? HarnessCenterSupport.asObjectMap(body.get("review")) : null;
        String verdict = text(body, "verdict");
        if (verdict == null && review != null) {
            verdict = text(review, "verdict");
        }
        if (verdict != null && !"CHANGES_REQUESTED".equalsIgnoreCase(verdict.trim())) {
            throw new HarnessConflictException("REWORK_NOT_REQUIRED",
                    "rework dispatch requires a CHANGES_REQUESTED review verdict (got " + verdict + ")");
        }
        Object findingsRaw = body.containsKey("findings")
                ? body.get("findings") : (review == null ? null : review.get("findings"));
        String branchName = text(body, "branchName");
        String prUrl = text(body, "prUrl");
        String headCommitSha = text(body, "headCommitSha");
        String baseCommitSha = text(body, "baseCommitSha");
        String originMainHeadSha = text(body, "originMainHeadSha");
        boolean rebaseRequired = HarnessCenterSupport.asBoolean(body.get("rebaseRequired"), false);
        if (review != null) {
            if (branchName == null) branchName = text(review, "branchName");
            if (prUrl == null) prUrl = text(review, "prUrl");
            if (headCommitSha == null) headCommitSha = text(review, "headCommitSha");
            if (baseCommitSha == null) baseCommitSha = text(review, "baseCommitSha");
            if (originMainHeadSha == null) originMainHeadSha = text(review, "originMainHeadSha");
            if (review.containsKey("rebaseRequired")) {
                rebaseRequired = HarnessCenterSupport.asBoolean(review.get("rebaseRequired"), rebaseRequired);
            }
        }
        return ReworkDispatchRequest.builder()
                .taskId(taskId)
                .executionId(firstNonBlank(text(body, "executionId"),
                        review == null ? null : text(review, "executionId")))
                .reviewId(firstNonBlank(text(body, "reviewId"),
                        review == null ? null : text(review, "reviewId")))
                .submissionId(firstNonBlank(text(body, "submissionId"),
                        review == null ? null : text(review, "submissionId")))
                .branchName(branchName)
                .prUrl(prUrl)
                .headCommitSha(headCommitSha)
                .baseCommitSha(baseCommitSha)
                .originMainHeadSha(originMainHeadSha)
                .rebaseRequired(rebaseRequired)
                .findings(normalizeFindingPayloads(findingsRaw))
                .escalationTargetActorId(text(body, "escalationTargetActorId"))
                .build();
    }

    private static List<ReviewFinding> normalizeFindingPayloads(Object raw) {
        List<ReviewFinding> findings = new ArrayList<ReviewFinding>();
        if (!(raw instanceof Iterable)) {
            return findings;
        }
        for (Object item : (Iterable<?>) raw) {
            if (!(item instanceof Map)) {
                continue;
            }
            ReviewFinding finding = HarnessJson.convert(item, ReviewFinding.class);
            if (finding != null) {
                findings.add(finding);
            }
        }
        return findings;
    }

    private static Map<String, Object> reworkDecisionView(ReworkDispatchDecision decision) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("decision", decision);
        out.put("taskId", decision.getTaskId());
        out.put("status", decision.getStatus());
        out.put("dispatchAllowed", Boolean.valueOf(decision.isDispatchAllowed()));
        out.put("circuitOpen", Boolean.valueOf(decision.isCircuitOpen()));
        out.put("errorCode", decision.getErrorCode());
        out.put("humanEscalationRequired", Boolean.valueOf(decision.isHumanEscalationRequired()));
        out.put("escalationId", decision.getEscalationId());
        out.put("round", Integer.valueOf(decision.getRound()));
        out.put("returnBudget", Integer.valueOf(decision.getReturnBudget()));
        out.put("consecutiveNonConvergentRounds",
                Integer.valueOf(decision.getConsecutiveNonConvergentRounds()));
        out.put("branchName", decision.getBranchName());
        out.put("prUrl", decision.getPrUrl());
        out.put("reusesSameBranch", Boolean.valueOf(decision.isReusesSameBranch()));
        out.put("reusesSamePr", Boolean.valueOf(decision.isReusesSamePr()));
        out.put("rebaseRequired", Boolean.valueOf(decision.isRebaseRequired()));
        out.put("headCommitSha", decision.getHeadCommitSha());
        out.put("workerPrompt", decision.getWorkerPrompt());
        out.put("injectedFindings", decision.getInjectedFindings());
        return out;
    }

    private DeliveryCertificateRecord findCertificate(String certificateId, String taskId) {
        String certKey = HarnessCenterSupport.trimToNull(certificateId);
        if (certKey != null) {
            HarnessEntityRecord row = support.gateway.incrementalStore().getEntity(
                    HarnessEntityIndex.TYPE_DELIVERY_CERTIFICATE, certKey);
            return row == null ? null : row.decode(DeliveryCertificateRecord.class);
        }
        String taskKey = HarnessCenterSupport.trimToNull(taskId);
        if (taskKey == null) {
            throw new HarnessValidationException("certificateId or taskId query parameter is required");
        }
        DeliveryCertificateRecord latest = null;
        for (HarnessEntityRecord row : support.gateway.incrementalStore().listEntitiesByTask(
                HarnessEntityIndex.TYPE_DELIVERY_CERTIFICATE, taskKey)) {
            DeliveryCertificateRecord cert = row == null ? null : row.decode(DeliveryCertificateRecord.class);
            if (cert != null && taskKey.equals(cert.getTaskId())
                    && (latest == null || cert.getIssuedAtEpochMs() >= latest.getIssuedAtEpochMs())) {
                latest = cert;
            }
        }
        return latest;
    }

    private static AuditManifest parseManifest(Object raw) {
        if (raw == null || raw instanceof AuditManifest) {
            return (AuditManifest) raw;
        }
        if (!(raw instanceof Map)) {
            throw new HarnessValidationException("manifest must be a JSON object");
        }
        return HarnessJson.convert(raw, AuditManifest.class);
    }

    private static DeliveryCertificateRecord parseCertificate(Object raw) {
        if (raw == null || raw instanceof DeliveryCertificateRecord) {
            return (DeliveryCertificateRecord) raw;
        }
        if (!(raw instanceof Map)) {
            throw new HarnessValidationException("certificate must be a JSON object");
        }
        return HarnessJson.convert(raw, DeliveryCertificateRecord.class);
    }

    private static HarnessActor parseActor(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof String) {
            String actorText = HarnessCenterSupport.trimToNull((String) raw);
            if (actorText == null) {
                return null;
            }
            int colon = actorText.indexOf(':');
            if (colon > 0 && colon < actorText.length() - 1) {
                ActorKind kind = ActorKind.fromString(actorText.substring(0, colon).trim());
                String id = HarnessCenterSupport.trimToNull(actorText.substring(colon + 1));
                return id == null ? null : HarnessActor.of(kind, id);
            }
            return HarnessActor.agent(actorText);
        }
        if (!(raw instanceof Map)) {
            throw new HarnessValidationException("Invalid actor specification");
        }
        Map<?, ?> map = (Map<?, ?>) raw;
        String id = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(map.get("id")));
        if (id == null) {
            return null;
        }
        String kindRaw = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(map.get("kind")));
        String displayName = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(map.get("displayName")));
        ActorKind kind = kindRaw == null ? ActorKind.AGENT : ActorKind.fromString(kindRaw);
        return HarnessActor.of(kind, id, displayName == null ? id : displayName);
    }

    private static ContinuationPacketRecord.WorktreeMaterializationSpec parseWorktreeSpec(Object raw) {
        if (!(raw instanceof Map)) {
            return null;
        }
        return HarnessJson.convert(raw, ContinuationPacketRecord.WorktreeMaterializationSpec.class);
    }

    private static String text(Map<String, Object> map, String key) {
        return map == null ? null : HarnessCenterSupport.trimToNull(
                HarnessCenterSupport.asString(map.get(key)));
    }

    private static Long parseOptionalLong(Object raw, String fieldName) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number) {
            return Long.valueOf(((Number) raw).longValue());
        }
        String numericText = HarnessCenterSupport.trimToNull(String.valueOf(raw));
        if (numericText == null) {
            return null;
        }
        try {
            return Long.valueOf(Long.parseLong(numericText));
        } catch (NumberFormatException ex) {
            throw new HarnessValidationException(fieldName + " must be a numeric value: " + raw);
        }
    }

    private static String firstNonBlank(String first, String second) {
        return HarnessCenterSupport.firstNonBlank(first, second);
    }

    private static boolean isNotFoundCode(String code) {
        String upper = code == null ? "" : code.toUpperCase(Locale.ROOT);
        return "CERTIFICATE_NOT_FOUND".equals(upper) || "TASK_NOT_FOUND".equals(upper)
                || "EXECUTION_NOT_FOUND".equals(upper);
    }

    private static Map<String, Object> errorWithEnvelope(String code, String message) {
        Map<String, Object> err = new LinkedHashMap<String, Object>();
        err.put("code", code);
        err.put("message", message == null ? code : message);
        Map<String, Object> out = HarnessCenterSupport.errorBody(code, message);
        out.put("error", err);
        return out;
    }
}
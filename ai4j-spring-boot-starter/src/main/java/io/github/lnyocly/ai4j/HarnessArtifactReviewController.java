package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.ArtifactAvailabilityScope;
import io.github.lnyocly.ai4j.harness.ArtifactStoreService;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.TypedArtifactRecord;
import io.github.lnyocly.ai4j.harness.VersionedGovernanceSupport;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Boot 2/3/4-compatible sibling REST controller exposing cross-machine Hub artifact
 * upload/meta/content endpoints and versioned submission read/artifacts/diff endpoints
 * (zero {@code javax.servlet}/{@code jakarta.servlet} references).
 */
@RestController
public class HarnessArtifactReviewController {

    private final HarnessCenterSupport support;
    private final HarnessArtifactReviewService service;

    public HarnessArtifactReviewController(HarnessCommandGateway gateway,
                                           FleetCenterService fleetCenter,
                                           AiHarnessProperties properties,
                                           HarnessCenterSseHub sseHub,
                                           JdbcNodeOnboardingStore nodeOnboardingStore,
                                           HarnessAuthorizer authorizer,
                                           List<IdentityProvider> identityProviders,
                                           List<DirectoryResolver> directoryResolvers,
                                           ExtensionRegistry extensionRegistry,
                                           HarnessTenantWakePublisher wakePublisher,
                                           ArtifactStoreService artifactStoreService) {
        this.support = new HarnessCenterSupport(
                gateway, fleetCenter, properties, sseHub, nodeOnboardingStore,
                authorizer, identityProviders, directoryResolvers, extensionRegistry, wakePublisher);
        this.service = new HarnessArtifactReviewService(this.support, artifactStoreService);
    }

    // ---- Cross-Machine Artifact Store Exposure (T11) ----

    @PostMapping(value = "${ai4j.harness.web.base-path:/api/harness}/artifacts/upload",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> uploadArtifactJson(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestBody Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("artifact upload payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        final String projectId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("projectId")));
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeRequest(caller, requestedTenant, AuthAction.SUBMIT_TASK, "artifact",
                    HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("artifactId"))), projectId);
            ArtifactStoreService.PublishArtifactRequest req = ArtifactStoreService.PublishArtifactRequest.builder()
                    .artifactId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("artifactId"))))
                    .scopeKey(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("scopeKey"))))
                    .taskId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("taskId"))))
                    .executionId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("executionId"))))
                    .submissionId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("submissionId"))))
                    .submissionVersion(HarnessCenterSupport.asInt(body.get("submissionVersion"), 0))
                    .name(HarnessCenterSupport.asString(body.get("name")))
                    .kind(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("kind"))))
                    .contentType(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("contentType"))))
                    .content(HarnessArtifactReviewService.decodeArtifactBytes(body))
                    .sizeBytes(HarnessCenterSupport.asLong(body.get("sizeBytes"), 0L))
                    .sha256(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("sha256"))))
                    .blobUri(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("blobUri"))))
                    .availabilityScope(ArtifactAvailabilityScope.fromName(
                            HarnessCenterSupport.asString(body.get("availabilityScope"))))
                    .repoRef(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("repoRef"))))
                    .remediationHint(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("remediationHint"))))
                    .metadata(HarnessCenterSupport.asObjectMap(body.get("metadata")))
                    .build();
            return publishAndBuildResponse(caller, req);
        }
    }

    @PostMapping(value = "${ai4j.harness.web.base-path:/api/harness}/artifacts/upload",
            consumes = "!application/json")
    public ResponseEntity<Map<String, Object>> uploadArtifactRaw(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestHeader(value = HttpHeaders.CONTENT_TYPE, required = false) String contentTypeHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "artifactId", required = false) String artifactId,
            @RequestParam(value = "taskId", required = false) String taskId,
            @RequestParam(value = "executionId", required = false) String executionId,
            @RequestParam(value = "submissionId", required = false) String submissionId,
            @RequestParam(value = "submissionVersion", required = false) Integer submissionVersion,
            @RequestParam(value = "name") String name,
            @RequestParam(value = "kind", required = false) String kind,
            @RequestParam(value = "scopeKey", required = false) String scopeKey,
            @RequestParam(value = "availabilityScope", required = false) String availabilityScope,
            @RequestBody(required = false) byte[] rawBytes) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeRequest(caller, requestedTenant, AuthAction.SUBMIT_TASK, "artifact", artifactId, projectId);
            ArtifactStoreService.PublishArtifactRequest req = ArtifactStoreService.PublishArtifactRequest.builder()
                    .artifactId(HarnessCenterSupport.trimToNull(artifactId))
                    .scopeKey(HarnessCenterSupport.trimToNull(scopeKey))
                    .taskId(HarnessCenterSupport.trimToNull(taskId))
                    .executionId(HarnessCenterSupport.trimToNull(executionId))
                    .submissionId(HarnessCenterSupport.trimToNull(submissionId))
                    .submissionVersion(submissionVersion == null ? 0 : submissionVersion.intValue())
                    .name(name)
                    .kind(HarnessCenterSupport.trimToNull(kind))
                    .contentType(HarnessCenterSupport.trimToNull(contentTypeHeader))
                    .content(rawBytes)
                    .availabilityScope(ArtifactAvailabilityScope.fromName(availabilityScope))
                    .build();
            return publishAndBuildResponse(caller, req);
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/artifacts/{artifactId}/meta")
    public Map<String, Object> getArtifactMeta(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "projectId", required = false) String projectId,
            @PathVariable("artifactId") String artifactId) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeRequest(caller, requestedTenant, AuthAction.READ_LEDGER, "artifact", artifactId, projectId);
            TypedArtifactRecord record = service.getArtifactStoreService().getArtifact(artifactId);
            if (record == null) {
                throw new HarnessValidationException(
                        VersionedGovernanceSupport.ERROR_ARTIFACT_NOT_FOUND,
                        "artifact not found: " + artifactId);
            }
            return service.buildArtifactMetaView(record);
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/artifacts/{artifactId}/content")
    public ResponseEntity<?> getArtifactContent(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "projectId", required = false) String projectId,
            @PathVariable("artifactId") String artifactId) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeRequest(caller, requestedTenant, AuthAction.READ_LEDGER, "artifact", artifactId, projectId);
            TypedArtifactRecord meta = service.getArtifactStoreService().getArtifact(artifactId);
            if (meta == null) {
                throw new HarnessValidationException(
                        VersionedGovernanceSupport.ERROR_ARTIFACT_NOT_FOUND,
                        "artifact not found: " + artifactId);
            }
            if (meta.effectiveAvailabilityScope() == ArtifactAvailabilityScope.LOCAL_ONLY) {
                return HarnessArtifactReviewService.localOnlyArtifactResponse(
                        artifactId,
                        meta.getRemediationHint(),
                        "artifact '" + artifactId + "' is LOCAL_ONLY and cannot be downloaded from Hub");
            }
            ArtifactStoreService.ArtifactContentResult content =
                    service.getArtifactStoreService().readArtifactContent(artifactId);
            MediaType mediaType = parseMediaTypeSafely(content.getContentType());
            String safeFilename = sanitizeFilename(content.getArtifact().getName());
            return ResponseEntity.status(200)
                    .contentType(mediaType)
                    .header(HttpHeaders.ETAG, content.getEtag())
                    .header("X-Ai4j-Artifact-Sha256", content.getSha256())
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + safeFilename + "\"")
                    .body(content.getBytes());
        }
    }

    // ---- Versioned Submissions, Artifacts, Diff & Authoritative Task Readback (T16, T17) ----

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/submissions/{submissionId}")
    public Map<String, Object> getSubmission(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "projectId", required = false) String projectId,
            @PathVariable("submissionId") String submissionId) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeRequest(caller, requestedTenant, AuthAction.READ_LEDGER, "submission", submissionId, projectId);
            return service.buildSubmissionDetail(submissionId);
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/submissions/{submissionId}/artifacts")
    public Map<String, Object> listSubmissionArtifacts(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "projectId", required = false) String projectId,
            @PathVariable("submissionId") String submissionId) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeRequest(caller, requestedTenant, AuthAction.READ_LEDGER, "submission", submissionId, projectId);
            SubmissionRecord submission = support.gateway.getSubmission(submissionId);
            if (submission == null) {
                throw new HarnessValidationException(
                        VersionedGovernanceSupport.ERROR_SUBMISSION_NOT_FOUND,
                        "submission not found: " + submissionId);
            }
            TaskRecord task = support.gateway.getTask(submission.getTaskId());
            List<TypedArtifactRecord> artifacts = service.getArtifactStoreService().listArtifactsForSubmission(submissionId);
            List<Map<String, Object>> views = new ArrayList<Map<String, Object>>(artifacts.size());
            for (TypedArtifactRecord art : artifacts) {
                views.add(service.buildArtifactMetaView(art));
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("submissionId", submissionId);
            out.put("taskId", submission.getTaskId());
            out.put("submissionVersion", Integer.valueOf(submission.effectiveSubmissionVersion()));
            out.put("isCurrentSubmission", Boolean.valueOf(task != null && submissionId.equals(task.getSubmissionId())));
            out.put("count", Integer.valueOf(views.size()));
            out.put("artifacts", views);
            return out;
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/submissions/{submissionId}/diff")
    public Map<String, Object> getSubmissionDiff(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "projectId", required = false) String projectId,
            @PathVariable("submissionId") String submissionId) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeRequest(caller, requestedTenant, AuthAction.READ_LEDGER, "submission", submissionId, projectId);
            return HarnessSubmissionDiffSupport.build(support, service.getArtifactStoreService(), submissionId);
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/submissions")
    public Map<String, Object> listTaskSubmissions(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "projectId", required = false) String projectId,
            @PathVariable("taskId") String taskId) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeRequest(caller, requestedTenant, AuthAction.READ_LEDGER, "task", taskId, projectId);
            Map<String, Object> readback = service.buildTaskReadback(taskId);
            List<SubmissionRecord> list = support.gateway.listSubmissionsForTask(taskId);
            String currentSubId = (String) readback.get("currentSubmissionId");
            List<Map<String, Object>> items = new ArrayList<Map<String, Object>>(list.size());
            for (SubmissionRecord sub : list) {
                if (sub == null) continue;
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("submissionId", sub.getSubmissionId());
                row.put("submissionVersion", Integer.valueOf(sub.effectiveSubmissionVersion()));
                row.put("submissionDigest", sub.getSubmissionDigest());
                row.put("isCurrentSubmission", Boolean.valueOf(sub.getSubmissionId().equals(currentSubId)));
                row.put("supersededBySubmissionId", sub.getSupersededBySubmissionId());
                row.put("submitter", sub.getSubmitter());
                row.put("completionClaim", sub.getCompletionClaim());
                row.put("createdAtEpochMs", Long.valueOf(sub.getCreatedAtEpochMs()));
                row.putAll(HarnessSubmissionGitMetadataSupport.read(support, sub));
                items.add(row);
            }
            readback.put("count", Integer.valueOf(items.size()));
            readback.put("submissions", items);
            return readback;
        }
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}")
    public Map<String, Object> getTaskReadback(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_TENANT_ID, required = false) String tenantHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_ID, required = false) String nodeIdHeader,
            @RequestHeader(value = HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, required = false) String nodeTokenHeader,
            @RequestParam(value = "tenantId", required = false) String tenantParam,
            @RequestParam(value = "projectId", required = false) String projectId,
            @PathVariable("taskId") String taskId) {
        String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        AuthPrincipal caller = authenticateCaller(authorization, nodeIdHeader, nodeTokenHeader, requestedTenant);
        try (AuthContext.Scope ignored = AuthContext.open(caller)) {
            authorizeRequest(caller, requestedTenant, AuthAction.READ_LEDGER, "task", taskId, projectId);
            return service.buildTaskReadback(taskId);
        }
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
        if (VersionedGovernanceSupport.ERROR_ARTIFACT_LOCAL_ONLY.equals(code)) {
            return HarnessArtifactReviewService.localOnlyArtifactResponse(null, null, ex.getMessage());
        }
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

    private ResponseEntity<Map<String, Object>> publishAndBuildResponse(AuthPrincipal caller,
                                                                        ArtifactStoreService.PublishArtifactRequest req) {
        TypedArtifactRecord saved = service.getArtifactStoreService().publishArtifact(req, caller.toHarnessActor());
        Map<String, Object> view = service.buildArtifactMetaView(saved);
        Map<String, Object> out = new LinkedHashMap<String, Object>(view);
        out.put("artifact", view);
        Map<String, Object> evt = new LinkedHashMap<String, Object>();
        evt.put("artifactId", saved.getArtifactId());
        evt.put("taskId", saved.getTaskId());
        evt.put("submissionId", saved.getSubmissionId());
        evt.put("availabilityScope", saved.effectiveAvailabilityScope().name());
        support.sseHub.publishEvent(caller.getTenantId(), "artifact.published",
                "TYPED_ARTIFACT", saved.getArtifactId(), 1L, evt);
        return ResponseEntity.status(200).body(out);
    }

    private AuthPrincipal authenticateCaller(String authorization,
                                             String nodeIdHeader,
                                             String nodeTokenHeader,
                                             String requestedTenant) {
        String trimmedNodeId = HarnessCenterSupport.trimToNull(nodeIdHeader);
        String trimmedNodeToken = HarnessCenterSupport.trimToNull(nodeTokenHeader);
        if (trimmedNodeId != null || trimmedNodeToken != null) {
            return support.authenticateEdgePrincipal(
                    authorization, trimmedNodeId, trimmedNodeToken, requestedTenant, false);
        }
        String bearer = HarnessCenterSupport.requireBearerToken(authorization);
        return support.authenticateBearer(bearer).principal;
    }

    private void authorizeRequest(AuthPrincipal caller,
                                  String requestedTenant,
                                  AuthAction action,
                                  String resourceType,
                                  String resourceId,
                                  String projectId) {
        String targetTenant = HarnessCenterSupport.resolveTargetTenant(requestedTenant, caller);
        String normalizedExplicit = HarnessCenterSupport.trimToNull(requestedTenant);
        if (normalizedExplicit != null
                && !TenantContext.normalizeTenantId(normalizedExplicit).equals(caller.getTenantId())) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                    "cross-tenant access denied: principal tenant '" + caller.getTenantId()
                            + "' cannot access target tenant '" + normalizedExplicit + "'");
        }
        AuthorizationRequest.Builder reqBuilder = AuthorizationRequest.builder()
                .principal(caller)
                .targetTenantId(targetTenant)
                .action(action)
                .resourceType(resourceType)
                .resourceId(resourceId);
        if (HarnessCenterSupport.trimToNull(projectId) != null) {
            reqBuilder.attributes(Collections.<String, Object>singletonMap("projectId", projectId.trim()));
        }
        support.authorizer.check(reqBuilder.build());
    }

    private static boolean isNotFoundCode(String code) {
        return VersionedGovernanceSupport.ERROR_ARTIFACT_NOT_FOUND.equals(code)
                || VersionedGovernanceSupport.ERROR_SUBMISSION_NOT_FOUND.equals(code)
                || "TASK_NOT_FOUND".equals(code);
    }

    private static Map<String, Object> errorWithEnvelope(String code, String message) {
        Map<String, Object> err = new LinkedHashMap<String, Object>();
        err.put("code", code);
        err.put("message", message == null ? code : message);
        Map<String, Object> out = HarnessCenterSupport.errorBody(code, message);
        out.put("error", err);
        return out;
    }

    private static MediaType parseMediaTypeSafely(String raw) {
        try {
            return MediaType.parseMediaType(raw);
        } catch (RuntimeException ex) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    private static String sanitizeFilename(String raw) {
        String trimmed = HarnessCenterSupport.trimToNull(raw);
        if (trimmed == null) {
            return "artifact.bin";
        }
        return trimmed.replaceAll("[^A-Za-z0-9._-]", "_");
    }
}

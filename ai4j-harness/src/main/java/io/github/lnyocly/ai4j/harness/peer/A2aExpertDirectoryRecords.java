package io.github.lnyocly.ai4j.harness.peer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable wire-aligned records for the Hub Single-Expert A2A Service Directory,
 * non-monetary grants, idempotent invocations, and instant revocation cancel outcomes
 * ({@code T20}, {@code T21}, {@code T22}).
 */
public final class A2aExpertDirectoryRecords {

    private A2aExpertDirectoryRecords() {
    }

    public static final class ServiceRecord {
        private final String serviceId;
        private final String tenantId;
        private final String ownerPrincipalId;
        private final String name;
        private final String description;
        private final A2aExpertShareMode shareMode;
        private final A2aExpertServiceStatus status;
        private final String executionHost;
        private final String endpointUrl;
        private final List<String> allowedTools;
        private final boolean sharedRuntimeInstanceEnabled;
        private final long createdAtEpochMs;
        private final long updatedAtEpochMs;
        private final long lastHeartbeatAtEpochMs;

        public ServiceRecord(String serviceId,
                             String tenantId,
                             String ownerPrincipalId,
                             String name,
                             String description,
                             A2aExpertShareMode shareMode,
                             A2aExpertServiceStatus status,
                             String executionHost,
                             String endpointUrl,
                             List<String> allowedTools,
                             boolean sharedRuntimeInstanceEnabled,
                             long createdAtEpochMs,
                             long updatedAtEpochMs,
                             long lastHeartbeatAtEpochMs) {
            this.serviceId = serviceId;
            this.tenantId = tenantId;
            this.ownerPrincipalId = ownerPrincipalId;
            this.name = name;
            this.description = description;
            this.shareMode = shareMode;
            this.status = status;
            this.executionHost = executionHost;
            this.endpointUrl = endpointUrl;
            this.allowedTools = allowedTools == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(allowedTools));
            this.sharedRuntimeInstanceEnabled = sharedRuntimeInstanceEnabled;
            this.createdAtEpochMs = createdAtEpochMs;
            this.updatedAtEpochMs = updatedAtEpochMs;
            this.lastHeartbeatAtEpochMs = lastHeartbeatAtEpochMs;
        }

        public String getServiceId() { return serviceId; }
        public String getTenantId() { return tenantId; }
        public String getOwnerPrincipalId() { return ownerPrincipalId; }
        public String getName() { return name; }
        public String getDescription() { return description; }
        public A2aExpertShareMode getShareMode() { return shareMode; }
        public A2aExpertServiceStatus getStatus() { return status; }
        public String getExecutionHost() { return executionHost; }
        public String getEndpointUrl() { return endpointUrl; }
        public List<String> getAllowedTools() { return allowedTools; }
        public boolean isSharedRuntimeInstanceEnabled() { return sharedRuntimeInstanceEnabled; }
        public long getCreatedAtEpochMs() { return createdAtEpochMs; }
        public long getUpdatedAtEpochMs() { return updatedAtEpochMs; }
        public long getLastHeartbeatAtEpochMs() { return lastHeartbeatAtEpochMs; }

        public ServiceRecord withStatus(A2aExpertServiceStatus nextStatus, long nowMs) {
            return new ServiceRecord(serviceId, tenantId, ownerPrincipalId, name, description, shareMode,
                    nextStatus, executionHost, endpointUrl, allowedTools, sharedRuntimeInstanceEnabled,
                    createdAtEpochMs, nowMs, lastHeartbeatAtEpochMs);
        }

        public ServiceRecord withHeartbeat(A2aExpertServiceStatus nextStatus, long nowMs) {
            return new ServiceRecord(serviceId, tenantId, ownerPrincipalId, name, description, shareMode,
                    nextStatus, executionHost, endpointUrl, allowedTools, sharedRuntimeInstanceEnabled,
                    createdAtEpochMs, nowMs, nowMs);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("serviceId", serviceId);
            map.put("tenantId", tenantId);
            map.put("ownerPrincipalId", ownerPrincipalId);
            map.put("name", name);
            map.put("description", description == null ? "" : description);
            map.put("shareMode", shareMode.name());
            map.put("status", status.name());
            map.put("executionHost", executionHost);
            if (endpointUrl != null) {
                map.put("endpointUrl", endpointUrl);
            }
            map.put("allowedTools", new ArrayList<String>(allowedTools));
            map.put("sharedRuntimeInstanceEnabled", Boolean.valueOf(sharedRuntimeInstanceEnabled));
            map.put("createdAtEpochMs", Long.valueOf(createdAtEpochMs));
            map.put("updatedAtEpochMs", Long.valueOf(updatedAtEpochMs));
            map.put("lastHeartbeatAtEpochMs", Long.valueOf(lastHeartbeatAtEpochMs));
            return map;
        }
    }

    public static final class GrantRecord {
        private final String grantId;
        private final String serviceId;
        private final String tenantId;
        private final String issuerPrincipalId;
        private final String granteePrincipalId;
        private final String projectId;
        private final long expiresAtEpochMs;
        private final int dailyCallLimit;
        private final int maxConcurrency;
        private final int maxDurationSeconds;
        private final String quotaGroupLabel;
        private final boolean allowSharedRuntimeInstance;
        private final boolean revoked;
        private final Long revokedAtEpochMs;
        private final String revokeReason;
        private final long createdAtEpochMs;

        public GrantRecord(String grantId,
                           String serviceId,
                           String tenantId,
                           String issuerPrincipalId,
                           String granteePrincipalId,
                           String projectId,
                           long expiresAtEpochMs,
                           int dailyCallLimit,
                           int maxConcurrency,
                           int maxDurationSeconds,
                           String quotaGroupLabel,
                           boolean allowSharedRuntimeInstance,
                           boolean revoked,
                           Long revokedAtEpochMs,
                           String revokeReason,
                           long createdAtEpochMs) {
            this.grantId = grantId;
            this.serviceId = serviceId;
            this.tenantId = tenantId;
            this.issuerPrincipalId = issuerPrincipalId;
            this.granteePrincipalId = granteePrincipalId;
            this.projectId = projectId;
            this.expiresAtEpochMs = expiresAtEpochMs;
            this.dailyCallLimit = dailyCallLimit;
            this.maxConcurrency = maxConcurrency;
            this.maxDurationSeconds = maxDurationSeconds;
            this.quotaGroupLabel = quotaGroupLabel;
            this.allowSharedRuntimeInstance = allowSharedRuntimeInstance;
            this.revoked = revoked;
            this.revokedAtEpochMs = revokedAtEpochMs;
            this.revokeReason = revokeReason;
            this.createdAtEpochMs = createdAtEpochMs;
        }

        public String getGrantId() { return grantId; }
        public String getServiceId() { return serviceId; }
        public String getTenantId() { return tenantId; }
        public String getIssuerPrincipalId() { return issuerPrincipalId; }
        public String getGranteePrincipalId() { return granteePrincipalId; }
        public String getProjectId() { return projectId; }
        public long getExpiresAtEpochMs() { return expiresAtEpochMs; }
        public int getDailyCallLimit() { return dailyCallLimit; }
        public int getMaxConcurrency() { return maxConcurrency; }
        public int getMaxDurationSeconds() { return maxDurationSeconds; }
        public String getQuotaGroupLabel() { return quotaGroupLabel; }
        public boolean isAllowSharedRuntimeInstance() { return allowSharedRuntimeInstance; }
        public boolean isRevoked() { return revoked; }
        public Long getRevokedAtEpochMs() { return revokedAtEpochMs; }
        public String getRevokeReason() { return revokeReason; }
        public long getCreatedAtEpochMs() { return createdAtEpochMs; }

        public GrantRecord withRevoked(long nowMs, String reason) {
            return new GrantRecord(grantId, serviceId, tenantId, issuerPrincipalId, granteePrincipalId,
                    projectId, expiresAtEpochMs, dailyCallLimit, maxConcurrency, maxDurationSeconds,
                    quotaGroupLabel, allowSharedRuntimeInstance, true, Long.valueOf(nowMs), reason,
                    createdAtEpochMs);
        }

        public Map<String, Object> toMap(int dailyCallsUsed, int activeConcurrency) {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("grantId", grantId);
            map.put("serviceId", serviceId);
            map.put("tenantId", tenantId);
            map.put("issuerPrincipalId", issuerPrincipalId);
            if (granteePrincipalId != null) {
                map.put("granteePrincipalId", granteePrincipalId);
            }
            if (projectId != null) {
                map.put("projectId", projectId);
            }
            map.put("expiresAtEpochMs", Long.valueOf(expiresAtEpochMs));
            map.put("dailyCallLimit", Integer.valueOf(dailyCallLimit));
            map.put("dailyCallsUsed", Integer.valueOf(dailyCallsUsed));
            map.put("remainingDailyCalls", Integer.valueOf(Math.max(0, dailyCallLimit - dailyCallsUsed)));
            map.put("maxConcurrency", Integer.valueOf(maxConcurrency));
            map.put("activeConcurrency", Integer.valueOf(activeConcurrency));
            map.put("maxDurationSeconds", Integer.valueOf(maxDurationSeconds));
            map.put("quotaGroupLabel", quotaGroupLabel);
            map.put("allowSharedRuntimeInstance", Boolean.valueOf(allowSharedRuntimeInstance));
            map.put("revoked", Boolean.valueOf(revoked));
            if (revokedAtEpochMs != null) {
                map.put("revokedAtEpochMs", revokedAtEpochMs);
            }
            if (revokeReason != null) {
                map.put("revokeReason", revokeReason);
            }
            map.put("createdAtEpochMs", Long.valueOf(createdAtEpochMs));
            return map;
        }
    }

    public static final class InvocationRecord {
        private final String invocationId;
        private final String serviceId;
        private final String grantId;
        private final String tenantId;
        private final String callerPrincipalId;
        private final String projectId;
        private final String taskId;
        private final String executionId;
        private final String remoteTaskId;
        private final String idempotencyKey;
        private final String status;
        private final String executionHost;
        private final String payloadDigest;
        private final String frozenPayload;
        private final List<String> requestedTools;
        private final boolean scheduleOnProviderRuntimeInstance;
        private final boolean parentTaskAutoCompleted;
        private final String resultSummary;
        private final String errorCode;
        private final String errorMessage;
        private final long createdAtEpochMs;
        private final long updatedAtEpochMs;
        private final Long completedAtEpochMs;

        public InvocationRecord(String invocationId,
                                String serviceId,
                                String grantId,
                                String tenantId,
                                String callerPrincipalId,
                                String projectId,
                                String taskId,
                                String executionId,
                                String remoteTaskId,
                                String idempotencyKey,
                                String status,
                                String executionHost,
                                String payloadDigest,
                                String frozenPayload,
                                List<String> requestedTools,
                                boolean scheduleOnProviderRuntimeInstance,
                                String resultSummary,
                                String errorCode,
                                String errorMessage,
                                long createdAtEpochMs,
                                long updatedAtEpochMs,
                                Long completedAtEpochMs) {
            this.invocationId = invocationId;
            this.serviceId = serviceId;
            this.grantId = grantId;
            this.tenantId = tenantId;
            this.callerPrincipalId = callerPrincipalId;
            this.projectId = projectId;
            this.taskId = taskId;
            this.executionId = executionId;
            this.remoteTaskId = remoteTaskId;
            this.idempotencyKey = idempotencyKey;
            this.status = status;
            this.executionHost = executionHost;
            this.payloadDigest = payloadDigest;
            this.frozenPayload = frozenPayload;
            this.requestedTools = requestedTools == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(requestedTools));
            this.scheduleOnProviderRuntimeInstance = scheduleOnProviderRuntimeInstance;
            // External expert return NEVER auto-completes the caller's parent task (T21).
            this.parentTaskAutoCompleted = false;
            this.resultSummary = resultSummary;
            this.errorCode = errorCode;
            this.errorMessage = errorMessage;
            this.createdAtEpochMs = createdAtEpochMs;
            this.updatedAtEpochMs = updatedAtEpochMs;
            this.completedAtEpochMs = completedAtEpochMs;
        }

        public String getInvocationId() { return invocationId; }
        public String getServiceId() { return serviceId; }
        public String getGrantId() { return grantId; }
        public String getTenantId() { return tenantId; }
        public String getCallerPrincipalId() { return callerPrincipalId; }
        public String getProjectId() { return projectId; }
        public String getTaskId() { return taskId; }
        public String getExecutionId() { return executionId; }
        public String getRemoteTaskId() { return remoteTaskId; }
        public String getIdempotencyKey() { return idempotencyKey; }
        public String getStatus() { return status; }
        public String getExecutionHost() { return executionHost; }
        public String getPayloadDigest() { return payloadDigest; }
        public String getFrozenPayload() { return frozenPayload; }
        public List<String> getRequestedTools() { return requestedTools; }
        public boolean isScheduleOnProviderRuntimeInstance() { return scheduleOnProviderRuntimeInstance; }
        public boolean isParentTaskAutoCompleted() { return parentTaskAutoCompleted; }
        public String getResultSummary() { return resultSummary; }
        public String getErrorCode() { return errorCode; }
        public String getErrorMessage() { return errorMessage; }
        public long getCreatedAtEpochMs() { return createdAtEpochMs; }
        public long getUpdatedAtEpochMs() { return updatedAtEpochMs; }
        public Long getCompletedAtEpochMs() { return completedAtEpochMs; }

        public boolean isActive() {
            return "QUEUED".equals(status) || "RUNNING".equals(status);
        }

        public InvocationRecord withStatus(String nextStatus,
                                           String nextSummary,
                                           String nextErrorCode,
                                           String nextErrorMessage,
                                           long nowMs,
                                           Long completedMs) {
            return new InvocationRecord(invocationId, serviceId, grantId, tenantId, callerPrincipalId,
                    projectId, taskId, executionId, remoteTaskId, idempotencyKey, nextStatus,
                    executionHost, payloadDigest, frozenPayload, requestedTools,
                    scheduleOnProviderRuntimeInstance, nextSummary, nextErrorCode, nextErrorMessage,
                    createdAtEpochMs, nowMs, completedMs);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("invocationId", invocationId);
            map.put("serviceId", serviceId);
            map.put("grantId", grantId);
            map.put("tenantId", tenantId);
            map.put("callerPrincipalId", callerPrincipalId);
            if (projectId != null) {
                map.put("projectId", projectId);
            }
            map.put("taskId", taskId);
            map.put("executionId", executionId);
            map.put("remoteTaskId", remoteTaskId);
            map.put("idempotencyKey", idempotencyKey);
            map.put("status", status);
            map.put("executionHost", executionHost);
            map.put("payloadDigest", payloadDigest);
            map.put("requestedTools", new ArrayList<String>(requestedTools));
            map.put("scheduleOnProviderRuntimeInstance", Boolean.valueOf(scheduleOnProviderRuntimeInstance));
            map.put("parentTaskAutoCompleted", Boolean.FALSE);
            if (resultSummary != null) {
                map.put("resultSummary", resultSummary);
            }
            if (errorCode != null) {
                map.put("errorCode", errorCode);
            }
            if (errorMessage != null) {
                map.put("errorMessage", errorMessage);
            }
            map.put("createdAtEpochMs", Long.valueOf(createdAtEpochMs));
            map.put("updatedAtEpochMs", Long.valueOf(updatedAtEpochMs));
            if (completedAtEpochMs != null) {
                map.put("completedAtEpochMs", completedAtEpochMs);
            }
            return map;
        }
    }

    public static final class CancelOutcome {
        private final String invocationId;
        private final String remoteTaskId;
        private final String outcome;
        private final String previousStatus;
        private final String currentStatus;

        public CancelOutcome(String invocationId,
                             String remoteTaskId,
                             String outcome,
                             String previousStatus,
                             String currentStatus) {
            this.invocationId = invocationId;
            this.remoteTaskId = remoteTaskId;
            this.outcome = outcome;
            this.previousStatus = previousStatus;
            this.currentStatus = currentStatus;
        }

        public String getInvocationId() { return invocationId; }
        public String getRemoteTaskId() { return remoteTaskId; }
        public String getOutcome() { return outcome; }
        public String getPreviousStatus() { return previousStatus; }
        public String getCurrentStatus() { return currentStatus; }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("invocationId", invocationId);
            map.put("remoteTaskId", remoteTaskId);
            map.put("outcome", outcome);
            map.put("previousStatus", previousStatus);
            map.put("currentStatus", currentStatus);
            return map;
        }
    }
}

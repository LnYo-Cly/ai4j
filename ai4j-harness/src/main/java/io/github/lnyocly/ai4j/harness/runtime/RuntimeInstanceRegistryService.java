package io.github.lnyocly.ai4j.harness.runtime;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Persistence and lifecycle registry for first-class typed {@link RuntimeInstanceRecord}s
 * backed directly by {@link HarnessIncrementalStore} (SQLite / JDBC / File parity).
 */
public class RuntimeInstanceRegistryService {

    private final HarnessIncrementalStore incrementalStore;

    public RuntimeInstanceRegistryService(HarnessCommandGateway gateway) {
        if (gateway == null) {
            throw new IllegalArgumentException("gateway must not be null");
        }
        this.incrementalStore = gateway.incrementalStore();
    }

    public RuntimeInstanceRegistryService(HarnessIncrementalStore incrementalStore) {
        if (incrementalStore == null) {
            throw new IllegalArgumentException("incrementalStore must not be null");
        }
        this.incrementalStore = incrementalStore;
    }

    public RuntimeInstanceRecord registerInstance(RuntimeInstanceRecord request, HarnessActor actor) {
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        final HarnessActor effectiveActor = requireActor(actor);
        final RuntimeInstanceRecord normalized = normalizeForCreate(request, HarnessSupport.now());
        validateCredentialRef(normalized.getHostingCredential());

        return incrementalStore.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<RuntimeInstanceRecord>() {
            @Override
            public RuntimeInstanceRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord existing = ctx.getEntity(
                        HarnessEntityIndex.TYPE_RUNTIME_INSTANCE, normalized.getInstanceId());
                if (existing != null) {
                    throw new HarnessConflictException("INSTANCE_ALREADY_EXISTS",
                            "Runtime instance already registered: " + normalized.getInstanceId());
                }
                ctx.insertEntity(toEntity(ctx, normalized));
                appendEvent(ctx, "runtime.instance.registered", normalized, effectiveActor);
                return normalized.copy();
            }
        });
    }

    public RuntimeInstanceRecord updateInstance(final RuntimeInstanceRecord request,
                                                final long expectedVersion,
                                                final HarnessActor actor) {
        if (request == null || HarnessSupport.trimToNull(request.getInstanceId()) == null) {
            throw new IllegalArgumentException("request.instanceId must not be null or blank");
        }
        final HarnessActor effectiveActor = requireActor(actor);
        validateCredentialRef(request.getHostingCredential());

        return incrementalStore.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<RuntimeInstanceRecord>() {
            @Override
            public RuntimeInstanceRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(
                        HarnessEntityIndex.TYPE_RUNTIME_INSTANCE, request.getInstanceId().trim());
                if (row == null) {
                    throw new IllegalArgumentException("Runtime instance not found: " + request.getInstanceId());
                }
                RuntimeInstanceRecord current = fromEntity(row);
                long expected = expectedVersion > 0L ? expectedVersion : current.getVersion();
                if (current.getVersion() != expected) {
                    throw new HarnessConflictException("VERSION_CONFLICT",
                            "Runtime instance version mismatch for " + current.getInstanceId()
                                    + ": expected " + expected + ", actual " + current.getVersion());
                }
                long now = HarnessSupport.now();
                RuntimeInstanceRecord updated = current.toBuilder()
                        .scopeKey(request.getScopeKey() != null
                                ? HarnessSupport.normalizeScope(request.getScopeKey())
                                : current.getScopeKey())
                        .nodeId(request.getNodeId() != null ? HarnessSupport.trimToNull(request.getNodeId()) : current.getNodeId())
                        .displayName(request.getDisplayName() != null
                                ? HarnessSupport.trimToNull(request.getDisplayName())
                                : current.getDisplayName())
                        .runtimeKind(request.getRuntimeKind() != null
                                ? HarnessSupport.trimToNull(request.getRuntimeKind())
                                : current.getRuntimeKind())
                        .model(request.getModel() != null ? HarnessSupport.trimToNull(request.getModel()) : current.getModel())
                        .endpointUrl(request.getEndpointUrl() != null
                                ? HarnessSupport.trimToNull(request.getEndpointUrl())
                                : current.getEndpointUrl())
                        .status(request.getStatus() != null ? request.getStatus() : current.getStatus())
                        .permissionMode(request.getPermissionMode() != null
                                ? request.getPermissionMode()
                                : current.getPermissionMode())
                        .isolationMode(request.getIsolationMode() != null
                                ? request.getIsolationMode()
                                : current.getIsolationMode())
                        .hostingCredential(request.getHostingCredential() != null
                                ? request.getHostingCredential().copy()
                                : current.getHostingCredential())
                        .maxConcurrentExecutions(request.getMaxConcurrentExecutions() > 0
                                ? request.getMaxConcurrentExecutions()
                                : current.getMaxConcurrentExecutions())
                        .activeExecutions(Math.max(0, request.getActiveExecutions()))
                        .tags(request.getTags() != null ? new ArrayList<String>(request.getTags()) : current.getTags())
                        .allowedAgents(request.getAllowedAgents() != null
                                ? new ArrayList<String>(request.getAllowedAgents())
                                : current.getAllowedAgents())
                        .metadata(request.getMetadata() != null
                                ? new LinkedHashMap<String, Object>(request.getMetadata())
                                : current.getMetadata())
                        .updatedAtEpochMs(now)
                        .version(current.getVersion() + 1L)
                        .build();
                ctx.updateEntityOptimistic(toEntity(ctx, updated), expected);
                appendEvent(ctx, "runtime.instance.updated", updated, effectiveActor);
                return updated.copy();
            }
        });
    }

    public RuntimeInstanceRecord heartbeat(final String instanceId,
                                           final int activeExecutions,
                                           final RuntimeInstanceRecord.Status statusOverride,
                                           final HarnessActor actor) {
        final String id = HarnessSupport.requireText(instanceId, "instanceId");
        requireActor(actor);
        return incrementalStore.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<RuntimeInstanceRecord>() {
            @Override
            public RuntimeInstanceRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_RUNTIME_INSTANCE, id);
                if (row == null) {
                    throw new IllegalArgumentException("Runtime instance not found: " + id);
                }
                RuntimeInstanceRecord current = fromEntity(row);
                if (current.getStatus() == RuntimeInstanceRecord.Status.DEREGISTERED) {
                    throw new IllegalStateException("Cannot heartbeat deregistered runtime instance: " + id);
                }
                long now = HarnessSupport.now();
                RuntimeInstanceRecord.Status nextStatus = statusOverride != null
                        ? statusOverride
                        : (activeExecutions >= current.getMaxConcurrentExecutions() && current.getMaxConcurrentExecutions() > 0
                        ? RuntimeInstanceRecord.Status.BUSY
                        : RuntimeInstanceRecord.Status.READY);
                RuntimeInstanceRecord updated = current.toBuilder()
                        .activeExecutions(Math.max(0, activeExecutions))
                        .status(nextStatus)
                        .lastHeartbeatEpochMs(now)
                        .updatedAtEpochMs(now)
                        .version(current.getVersion() + 1L)
                        .build();
                ctx.updateEntityOptimistic(toEntity(ctx, updated), current.getVersion());
                return updated.copy();
            }
        });
    }

    public RuntimeInstanceRecord deregisterInstance(final String instanceId,
                                                    final String reason,
                                                    final HarnessActor actor) {
        final String id = HarnessSupport.requireText(instanceId, "instanceId");
        final HarnessActor effectiveActor = requireActor(actor);
        return incrementalStore.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<RuntimeInstanceRecord>() {
            @Override
            public RuntimeInstanceRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_RUNTIME_INSTANCE, id);
                if (row == null) {
                    throw new IllegalArgumentException("Runtime instance not found: " + id);
                }
                RuntimeInstanceRecord current = fromEntity(row);
                long now = HarnessSupport.now();
                Map<String, Object> metadata = current.getMetadata() == null
                        ? new LinkedHashMap<String, Object>()
                        : new LinkedHashMap<String, Object>(current.getMetadata());
                if (HarnessSupport.trimToNull(reason) != null) {
                    metadata.put("deregisterReason", reason.trim());
                }
                RuntimeInstanceRecord updated = current.toBuilder()
                        .status(RuntimeInstanceRecord.Status.DEREGISTERED)
                        .activeExecutions(0)
                        .metadata(metadata)
                        .updatedAtEpochMs(now)
                        .version(current.getVersion() + 1L)
                        .build();
                ctx.updateEntityOptimistic(toEntity(ctx, updated), current.getVersion());
                appendEvent(ctx, "runtime.instance.deregistered", updated, effectiveActor);
                return updated.copy();
            }
        });
    }

    public RuntimeInstanceRecord getInstance(final String instanceId) {
        final String id = HarnessSupport.trimToNull(instanceId);
        if (id == null) {
            return null;
        }
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<RuntimeInstanceRecord>() {
            @Override
            public RuntimeInstanceRecord execute(HarnessIncrementalStore.ReadContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_RUNTIME_INSTANCE, id);
                return row == null ? null : fromEntity(row);
            }
        });
    }

    public List<RuntimeInstanceRecord> listInstances(final String scopeKey,
                                                     final RuntimeInstanceRecord.Status statusFilter) {
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<List<RuntimeInstanceRecord>>() {
            @Override
            public List<RuntimeInstanceRecord> execute(HarnessIncrementalStore.ReadContext ctx) {
                List<HarnessEntityRecord> rows = ctx.listEntitiesByType(
                        HarnessEntityIndex.TYPE_RUNTIME_INSTANCE,
                        normalizedScope,
                        statusFilter == null ? null : statusFilter.name());
                List<RuntimeInstanceRecord> result = new ArrayList<RuntimeInstanceRecord>(rows.size());
                for (HarnessEntityRecord row : rows) {
                    RuntimeInstanceRecord record = fromEntity(row);
                    if (record != null) {
                        result.add(record);
                    }
                }
                Collections.sort(result, new Comparator<RuntimeInstanceRecord>() {
                    @Override
                    public int compare(RuntimeInstanceRecord a, RuntimeInstanceRecord b) {
                        int cmp = Long.compare(a.getCreatedAtEpochMs(), b.getCreatedAtEpochMs());
                        return cmp != 0 ? cmp : String.valueOf(a.getInstanceId()).compareTo(String.valueOf(b.getInstanceId()));
                    }
                });
                return result;
            }
        });
    }

    private RuntimeInstanceRecord normalizeForCreate(RuntimeInstanceRecord request, long now) {
        String instanceId = HarnessSupport.valueOrGenerated(request.getInstanceId(), "rti_");
        String runtimeKind = HarnessSupport.requireText(request.getRuntimeKind(), "runtimeKind");
        RuntimePermissionMode permissionMode = request.getPermissionMode() == null
                ? RuntimePermissionMode.WORKSPACE_WRITE
                : request.getPermissionMode();
        RuntimeIsolationMode isolationMode = request.getIsolationMode() == null
                ? RuntimeIsolationMode.OPERATOR_ENVIRONMENT
                : request.getIsolationMode();
        RuntimeInstanceRecord.Status status = request.getStatus() == null
                ? RuntimeInstanceRecord.Status.READY
                : request.getStatus();
        int maxConcurrent = request.getMaxConcurrentExecutions() > 0 ? request.getMaxConcurrentExecutions() : 1;
        return RuntimeInstanceRecord.builder()
                .instanceId(instanceId)
                .scopeKey(HarnessSupport.normalizeScope(request.getScopeKey()))
                .nodeId(HarnessSupport.trimToNull(request.getNodeId()))
                .displayName(HarnessSupport.trimToNull(request.getDisplayName()) != null
                        ? request.getDisplayName().trim()
                        : instanceId)
                .runtimeKind(runtimeKind)
                .model(HarnessSupport.trimToNull(request.getModel()))
                .endpointUrl(HarnessSupport.trimToNull(request.getEndpointUrl()))
                .status(status)
                .permissionMode(permissionMode)
                .isolationMode(isolationMode)
                .hostingCredential(request.getHostingCredential() == null ? null : request.getHostingCredential().copy())
                .maxConcurrentExecutions(maxConcurrent)
                .activeExecutions(Math.max(0, request.getActiveExecutions()))
                .lastHeartbeatEpochMs(request.getLastHeartbeatEpochMs() > 0L ? request.getLastHeartbeatEpochMs() : now)
                .createdAtEpochMs(now)
                .updatedAtEpochMs(now)
                .version(1L)
                .tags(request.getTags() == null ? new ArrayList<String>() : new ArrayList<String>(request.getTags()))
                .allowedAgents(request.getAllowedAgents() == null
                        ? new ArrayList<String>()
                        : new ArrayList<String>(request.getAllowedAgents()))
                .metadata(request.getMetadata() == null
                        ? new LinkedHashMap<String, Object>()
                        : new LinkedHashMap<String, Object>(request.getMetadata()))
                .build();
    }

    private void validateCredentialRef(HostingCredentialRef ref) {
        if (ref == null) {
            return;
        }
        rejectRawSecret(ref.getCredentialRefId(), "credentialRefId");
        rejectRawSecret(ref.getAlias(), "alias");
        rejectRawSecret(ref.getEnvVarName(), "envVarName");
        rejectRawSecret(ref.getSecretStoreKey(), "secretStoreKey");
        rejectRawSecret(ref.getProvider(), "provider");
        if (ref.getEnvVarName() != null && !ref.getEnvVarName().trim().isEmpty()) {
            String env = ref.getEnvVarName().trim();
            if (!env.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IllegalArgumentException(
                        "hostingCredential.envVarName must be a valid environment variable identifier");
            }
        }
    }

    private void rejectRawSecret(String value, String fieldName) {
        if (value == null || value.trim().isEmpty()) {
            return;
        }
        String trimmed = value.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("sk-")
                || trimmed.startsWith("ghp_")
                || trimmed.startsWith("github_pat_")
                || trimmed.startsWith("AIza")
                || trimmed.startsWith("xoxb-")
                || trimmed.startsWith("xoxp-")
                || lower.startsWith("bearer ")
                || lower.contains("-----begin ")
                || (trimmed.length() >= 48 && trimmed.indexOf(' ') < 0
                && trimmed.indexOf('/') < 0 && trimmed.indexOf(':') < 0)) {
            throw new IllegalArgumentException(
                    "hostingCredential." + fieldName + " must store a reference/alias, never a raw plaintext secret");
        }
    }

    private HarnessEntityRecord toEntity(HarnessIncrementalStore.ReadContext ctx, RuntimeInstanceRecord record) {
        return HarnessEntityIndex.fromExtension(
                ctx.getTenantId(),
                ctx.getHarnessId(),
                HarnessEntityIndex.TYPE_RUNTIME_INSTANCE,
                record.getInstanceId(),
                record.getVersion(),
                record.getScopeKey(),
                null,
                null,
                record.getNodeId(),
                record.getStatus() == null ? null : record.getStatus().name(),
                record.getUpdatedAtEpochMs(),
                record);
    }

    private RuntimeInstanceRecord fromEntity(HarnessEntityRecord row) {
        return row == null || row.getPayloadJson() == null
                ? null
                : HarnessJson.fromJson(row.getPayloadJson(), RuntimeInstanceRecord.class);
    }

    private void appendEvent(HarnessIncrementalStore.WriteContext ctx,
                             String eventType,
                             RuntimeInstanceRecord record,
                             HarnessActor actor) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("instanceId", record.getInstanceId());
        payload.put("nodeId", record.getNodeId());
        payload.put("runtimeKind", record.getRuntimeKind());
        payload.put("permissionMode", record.getPermissionMode() == null ? null : record.getPermissionMode().name());
        payload.put("isolationMode", record.getIsolationMode() == null ? null : record.getIsolationMode().name());
        payload.put("status", record.getStatus() == null ? null : record.getStatus().name());
        ctx.appendEvent(
                eventType,
                HarnessEntityIndex.TYPE_RUNTIME_INSTANCE,
                record.getInstanceId(),
                record.getVersion(),
                HarnessSupport.actorKey(actor, HarnessActor.system("runtime-registry")),
                payload,
                HarnessJson.toJson(record),
                null);
    }

    private HarnessActor requireActor(HarnessActor actor) {
        if (actor == null || HarnessSupport.trimToNull(actor.getId()) == null) {
            throw new IllegalArgumentException("actor with non-blank id is required");
        }
        return actor;
    }
}

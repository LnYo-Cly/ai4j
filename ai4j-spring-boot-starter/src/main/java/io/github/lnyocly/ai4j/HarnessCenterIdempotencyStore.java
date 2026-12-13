package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.TenantContext;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Durable, tenant-isolated idempotency receipt store for Control Plane mutating endpoints.
 *
 * <p>On {@link HarnessIncrementalStore} (PostgreSQL with FORCE RLS / H2), persists receipts in
 * {@code ai4j_harness_entities} under {@code entity_type = 'IDEMPOTENCY'} so replays survive
 * center restarts without duplicating ledger events or triggering false {@code EPOCH_FENCED}
 * errors on already-delivered outcomes. On non-incremental stores, falls back to a tenant-keyed
 * in-memory map.</p>
 */
final class HarnessCenterIdempotencyStore {

    private static final int MAX_RAW_KEY_LENGTH = 180;

    private final HarnessStore store;
    private final Map<String, StoredReceipt> fallbackReceipts = new ConcurrentHashMap<String, StoredReceipt>();

    HarnessCenterIdempotencyStore(HarnessStore store) {
        if (store == null) {
            throw new IllegalArgumentException("HarnessStore must not be null");
        }
        this.store = store;
    }

    private boolean supportsDurableEntityReceipts() {
        return store instanceof HarnessIncrementalStore
                && ((HarnessIncrementalStore) store).getDialect() != null;
    }

    StoredReceipt find(String tenantId, String operation, String idempotencyKey) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String storageKey = storageKey(operation, idempotencyKey);
        if (supportsDurableEntityReceipts()) {
            HarnessIncrementalStore inc = (HarnessIncrementalStore) store;
            HarnessEntityRecord entity = inc.getEntity(
                    HarnessControlPlaneProtocol.ENTITY_TYPE_IDEMPOTENCY, storageKey);
            if (entity == null || entity.getPayloadJson() == null) {
                return null;
            }
            StoredReceipt receipt = HarnessJson.fromJson(entity.getPayloadJson(), StoredReceipt.class);
            if (receipt == null) {
                return null;
            }
            if (receipt.getTenantId() != null && !normTenant.equals(receipt.getTenantId())) {
                return null;
            }
            return receipt;
        }
        return fallbackReceipts.get(fallbackKey(normTenant, storageKey));
    }

    void save(final String tenantId,
              final String operation,
              final String idempotencyKey,
              final String targetId,
              final int statusCode,
              final Object responsePayload) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String storageKey = storageKey(operation, idempotencyKey);
        final String responseJson = HarnessJson.toJson(responsePayload);
        final StoredReceipt receipt = StoredReceipt.builder()
                .tenantId(normTenant)
                .operation(operation)
                .idempotencyKey(idempotencyKey)
                .targetId(targetId)
                .statusCode(statusCode)
                .responseJson(responseJson)
                .recordedAtEpochMs(System.currentTimeMillis())
                .build();

        if (supportsDurableEntityReceipts()) {
            final HarnessIncrementalStore inc = (HarnessIncrementalStore) store;
            inc.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                @Override
                public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                    HarnessEntityRecord entity = HarnessEntityRecord.builder()
                            .tenantId(ctx.getTenantId())
                            .harnessId(ctx.getHarnessId())
                            .entityType(HarnessControlPlaneProtocol.ENTITY_TYPE_IDEMPOTENCY)
                            .entityId(storageKey)
                            .entityVersion(1L)
                            .refId(targetId)
                            .status("RECORDED")
                            .updatedAtEpochMs(receipt.getRecordedAtEpochMs())
                            .payloadJson(HarnessJson.toJson(receipt))
                            .build();
                    ctx.upsertEntity(entity);
                    return null;
                }
            });
            return;
        }
        fallbackReceipts.put(fallbackKey(normTenant, storageKey), receipt);
    }

    static Map<String, Object> decodeMapResponse(StoredReceipt receipt) {
        if (receipt == null || receipt.getResponseJson() == null) {
            return new LinkedHashMap<String, Object>();
        }
        Map<String, Object> parsed = HarnessJson.parseMap(receipt.getResponseJson());
        return parsed == null ? new LinkedHashMap<String, Object>() : parsed;
    }

    static String storageKey(String operation, String idempotencyKey) {
        String op = operation == null ? "op" : operation.trim();
        String key = idempotencyKey == null ? "" : idempotencyKey.trim();
        String combined = "cp:" + op + ":" + key;
        if (combined.length() <= MAX_RAW_KEY_LENGTH) {
            return combined;
        }
        return "cp:" + op + ":sha256:" + HarnessDigests.sha256Hex(key);
    }

    private static String fallbackKey(String tenantId, String storageKey) {
        return tenantId + "\0" + storageKey;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    static class StoredReceipt {
        private String tenantId;
        private String operation;
        private String idempotencyKey;
        private String targetId;
        private int statusCode;
        private String responseJson;
        private long recordedAtEpochMs;
    }
}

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
    private static final int MAX_RECEIPT_CACHE_ENTRIES = 8_192;

    private final HarnessStore store;
    private final ConcurrentHashMap<String, StoredReceipt> receiptCache = new ConcurrentHashMap<String, StoredReceipt>();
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
        return findWithHeadSeq(tenantId, operation, idempotencyKey, false).receipt;
    }

    /**
     * Checks the immutable L1 receipt cache first, then in a single read transaction looks up any
     * durable idempotency receipt and (only when absent and {@code needHeadSeq} is true) fetches
     * {@code currentHeadSeq()} to save a full DB roundtrip on every mutating write hot path.
     */
    FindWithHeadSeqResult findWithHeadSeq(String tenantId,
                                          String operation,
                                          String idempotencyKey,
                                          final boolean needHeadSeq) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String storageKey = storageKey(operation, idempotencyKey);
        final String cacheKey = fallbackKey(normTenant, storageKey);
        StoredReceipt l1 = receiptCache.get(cacheKey);
        if (l1 != null) {
            return new FindWithHeadSeqResult(l1, -1L);
        }
        if (supportsDurableEntityReceipts()) {
            final HarnessIncrementalStore inc = (HarnessIncrementalStore) store;
            FindWithHeadSeqResult result = inc.inReadTransaction(
                    new HarnessIncrementalStore.ReadTransactionAction<FindWithHeadSeqResult>() {
                        @Override
                        public FindWithHeadSeqResult execute(HarnessIncrementalStore.ReadContext ctx) {
                            HarnessEntityRecord entity = ctx.getEntity(
                                    HarnessControlPlaneProtocol.ENTITY_TYPE_IDEMPOTENCY, storageKey);
                            StoredReceipt receipt = decodeStoredReceipt(entity, normTenant);
                            if (receipt != null) {
                                return new FindWithHeadSeqResult(receipt, -1L);
                            }
                            long headSeq = needHeadSeq ? ctx.currentHeadSeq() : -1L;
                            return new FindWithHeadSeqResult(null, headSeq);
                        }
                    });
            if (result.receipt != null) {
                cacheReceipt(cacheKey, result.receipt);
            }
            return result;
        }
        StoredReceipt fallback = fallbackReceipts.get(cacheKey);
        if (fallback != null) {
            return new FindWithHeadSeqResult(fallback, -1L);
        }
        long headSeq = -1L;
        if (needHeadSeq && store instanceof HarnessIncrementalStore) {
            headSeq = ((HarnessIncrementalStore) store).inReadTransaction(
                    new HarnessIncrementalStore.ReadTransactionAction<Long>() {
                        @Override
                        public Long execute(HarnessIncrementalStore.ReadContext ctx) {
                            return Long.valueOf(ctx.currentHeadSeq());
                        }
                    }).longValue();
        }
        return new FindWithHeadSeqResult(null, headSeq);
    }

    private static StoredReceipt decodeStoredReceipt(HarnessEntityRecord entity, String normTenant) {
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

    private void cacheReceipt(String cacheKey, StoredReceipt receipt) {
        if (receiptCache.size() >= MAX_RECEIPT_CACHE_ENTRIES) {
            receiptCache.clear();
        }
        receiptCache.put(cacheKey, receipt);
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
            cacheReceipt(fallbackKey(normTenant, storageKey), receipt);
            return;
        }
        String key = fallbackKey(normTenant, storageKey);
        fallbackReceipts.put(key, receipt);
        cacheReceipt(key, receipt);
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

    static final class FindWithHeadSeqResult {
        final StoredReceipt receipt;
        final long headSeq;

        FindWithHeadSeqResult(StoredReceipt receipt, long headSeq) {
            this.receipt = receipt;
            this.headSeq = headSeq;
        }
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

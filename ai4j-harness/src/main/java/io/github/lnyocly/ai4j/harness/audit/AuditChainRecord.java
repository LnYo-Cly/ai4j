package io.github.lnyocly.ai4j.harness.audit;

import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Single hash-chained audit ledger entry serialized as one line in an
 * exported JSONL slice. Every entry links deterministically from
 * {@code prevChainHash} to {@code chainHash} with mandatory actor attribution.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AuditChainRecord {

    public static final String GENESIS_HASH =
            "0000000000000000000000000000000000000000000000000000000000000000";

    private long seq;
    private String eventId;
    private String harnessId;
    private String entityType;
    private String entityId;
    private String eventType;
    private long entityVersion;
    private long writerEpoch;
    private String actor;
    private String idempotencyKey;
    private long timestampEpochMs;
    private String payloadDigest;
    private String payloadJson;
    private String prevChainHash;
    private String chainHash;

    public AuditChainRecord copy() {
        return HarnessJson.copy(this, AuditChainRecord.class);
    }

    public static String computePayloadDigest(String payloadJson) {
        return HarnessDigests.sha256Hex(payloadJson == null ? "{}" : payloadJson);
    }

    public static String computeChainHash(AuditChainRecord record) {
        if (record == null) {
            return HarnessDigests.sha256Hex("");
        }
        Map<String, Object> canonical = new LinkedHashMap<String, Object>();
        canonical.put("seq", Long.valueOf(record.getSeq()));
        canonical.put("eventId", record.getEventId());
        canonical.put("harnessId", record.getHarnessId());
        canonical.put("entityType", record.getEntityType());
        canonical.put("entityId", record.getEntityId());
        canonical.put("eventType", record.getEventType());
        canonical.put("entityVersion", Long.valueOf(record.getEntityVersion()));
        canonical.put("writerEpoch", Long.valueOf(record.getWriterEpoch()));
        canonical.put("actor", record.getActor());
        canonical.put("idempotencyKey", record.getIdempotencyKey());
        canonical.put("timestampEpochMs", Long.valueOf(record.getTimestampEpochMs()));
        canonical.put("payloadDigest", record.getPayloadDigest());
        canonical.put("payloadJson", record.getPayloadJson());
        canonical.put("prevChainHash", record.getPrevChainHash());
        return HarnessDigests.sha256Hex(HarnessJson.toJson(canonical));
    }
}

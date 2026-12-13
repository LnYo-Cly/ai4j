package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Watermarked dossier synthesis slot persisted in the ledger so incremental
 * summarizers/synthesizers can read bounded source pages and atomically advance
 * a slot using optimistic {@code expectedWatermark -> watermark} CAS.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DossierSlotRecord {

    private String slotId;
    private String scopeKey;
    private String workId;
    private String taskId;
    private String slotKey;
    private String title;
    private long watermark;
    private String contentMarkdown;
    private String contentSha256;
    private HarnessActor updatedBy;
    private long createdAtEpochMs;
    private long updatedAtEpochMs;

    @Builder.Default
    private long version = 1L;

    @Builder.Default
    private List<String> sourceRefs = new ArrayList<String>();

    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();

    public DossierSlotRecord copy() {
        return HarnessJson.copy(this, DossierSlotRecord.class);
    }
}

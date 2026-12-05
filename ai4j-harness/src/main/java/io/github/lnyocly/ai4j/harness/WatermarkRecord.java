package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.Map;

/**
 * Per-tenant, per-harness pipeline watermark persisted in
 * {@code ai4j_harness_watermarks} under PostgreSQL {@code FORCE ROW LEVEL SECURITY}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class WatermarkRecord {

    private String tenantId;
    private String harnessId;
    private String pipelineName;
    private long lastEventSeq;
    private long lastArchivedBeforeMs;
    private long lastRunAtEpochMs;
    private String metadataJson;

    /** Parses {@link #metadataJson} as a map, returning an empty map when absent or blank. */
    public Map<String, Object> parsedMetadata() {
        if (metadataJson == null || metadataJson.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Object> parsed = HarnessJson.parseMap(metadataJson);
        return parsed == null ? Collections.<String, Object>emptyMap() : parsed;
    }

    public WatermarkRecord copy() {
        return HarnessJson.copy(this, WatermarkRecord.class);
    }
}

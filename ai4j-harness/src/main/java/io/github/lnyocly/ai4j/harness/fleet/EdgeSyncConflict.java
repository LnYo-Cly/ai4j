package io.github.lnyocly.ai4j.harness.fleet;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class EdgeSyncConflict {

    private String entityType;
    private String entityId;
    private String fieldPath;
    private String field;
    private Object baseValue;
    private Object localValue;
    private Object centerValue;
    private Object remoteValue;
    private long baseVersion;
    private long localVersion;
    private long centerVersion;
    private String localAuthor;
    private String remoteAuthor;
    private String diffSummary;
    @Builder.Default
    private List<String> diffLines = new ArrayList<String>();
    private boolean editableField;
    private String reason;
    private String resolution;

    public String getField() {
        return field != null ? field : fieldPath;
    }

    public Object getRemoteValue() {
        return remoteValue != null ? remoteValue : centerValue;
    }
}

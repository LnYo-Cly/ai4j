package io.github.lnyocly.ai4j.rag.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.Map;

/**
 * Immutable-style metadata snapshot identifying an experiment run, dataset version, and pipeline configuration.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ExperimentSnapshot {

    private String experimentId;

    private String label;

    private String datasetName;

    private String datasetVersion;

    @Builder.Default
    private Map<String, Object> configSummary = Collections.emptyMap();

    private long timestampEpochMs;
}

package io.github.lnyocly.ai4j.harness.dispatch;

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
 * Versioned declarative Squad identity package persisted inside {@code ai4j_harness_entities}
 * under {@code entity_type = SQUAD_PACKAGE} (inheriting PostgreSQL FORCE RLS and H2-to-PG migration
 * with zero additional DDL tables).
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class SquadPackageRecord {

    private String squadPackageId;
    private String scopeKey;
    private String name;
    private long version;
    private String schema;
    private String displayName;
    private String description;
    private String leaderAgentId;
    private int defaultLeaderTurnBudget;
    private String reviewPolicy;
    private String packageDigest;
    private boolean active;
    private HarnessActor createdBy;
    private long createdAtEpochMs;

    @Builder.Default
    private List<String> memberAgentIds = new ArrayList<String>();

    @Builder.Default
    private List<String> requiredTags = new ArrayList<String>();

    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();

    public SquadPackageRecord copy() {
        return HarnessJson.copy(this, SquadPackageRecord.class);
    }
}

package io.github.lnyocly.ai4j.harness.dispatch;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Detailed view of a versioned Squad identity package including its active record and version history.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class SquadPackageDetail {

    private String name;
    private SquadPackageRecord active;

    @Builder.Default
    private List<SquadPackageRecord> versions = new ArrayList<SquadPackageRecord>();
}

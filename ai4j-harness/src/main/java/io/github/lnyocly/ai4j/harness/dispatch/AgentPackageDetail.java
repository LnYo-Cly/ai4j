package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.AgentBlueprintRecord;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Detailed view of a versioned Agent identity package including its active record and version history.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AgentPackageDetail {

    private String name;
    private AgentBlueprintRecord active;

    @Builder.Default
    private List<AgentBlueprintRecord> versions = new ArrayList<AgentBlueprintRecord>();
}

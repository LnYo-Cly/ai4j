package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.GateRunRecord;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessSupport;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Binds persisted gate-run details to projected evidence views by exact evidenceId.
 *
 * <p>A gate run is only bound to the evidence whose {@code evidenceId} it references; evidence
 * without such a run keeps the exit code and every coverage field absent. A run that carries no
 * coverage scope contributes its exit code only, so an absent scope is never reported as full
 * coverage.</p>
 */
final class EvidenceProjectionSupport {

    private EvidenceProjectionSupport() {
    }

    static void bindGateRunDetails(HarnessIncrementalStore.ReadContext ctx,
                                   List<EvidenceViewModel> views,
                                   String taskId) {
        List<HarnessEntityRecord> rows = taskId != null
                ? ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_GATE_RUN, taskId)
                : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_GATE_RUN, null, null);
        Map<String, GateRunRecord> byEvidenceId = new LinkedHashMap<String, GateRunRecord>();
        for (HarnessEntityRecord row : rows) {
            GateRunRecord run = row == null ? null : row.decode(GateRunRecord.class);
            if (run != null && run.getEvidenceId() != null) {
                byEvidenceId.put(run.getEvidenceId(), run);
            }
        }
        for (EvidenceViewModel view : views) {
            GateRunRecord run = view.getEvidenceId() == null ? null : byEvidenceId.get(view.getEvidenceId());
            if (run == null) {
                continue;
            }
            view.setGateExitCode(Integer.valueOf(run.getExitCode()));
            if (run.getCoverageScope() != null) {
                view.setCoverageScope(run.getCoverageScope());
                view.setCoveredModules(new ArrayList<String>(HarnessSupport.copyList(run.getCoveredModules())));
            }
        }
    }
}

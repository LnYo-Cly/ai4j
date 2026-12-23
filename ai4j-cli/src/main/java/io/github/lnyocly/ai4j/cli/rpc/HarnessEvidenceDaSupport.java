package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.projection.EvidenceViewModel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Maps the domain-agnostic gate-run details an evidence projection carries onto the optional
 * structured {@code da} verification details Desktop consumes.
 *
 * <p>Coverage is copied from the gate run the harness projection already bound to the evidence by
 * exact evidenceId; nothing here is derived from the evidence summary text, and evidence without a
 * bound gate run keeps {@code da} absent.</p>
 */
final class HarnessEvidenceDaSupport {

    private HarnessEvidenceDaSupport() {
    }

    /** Evidence wire objects for the projection route, each carrying {@code da} when a gate run is bound. */
    static List<Map<String, Object>> toWire(List<EvidenceViewModel> views) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(views == null ? 0 : views.size());
        if (views == null) {
            return out;
        }
        for (EvidenceViewModel view : views) {
            Map<String, Object> item = HarnessJson.toMap(view);
            if (item == null) {
                continue;
            }
            Map<String, Object> da = daDetails(view);
            if (da != null) {
                item.put("da", da);
            }
            out.add(item);
        }
        return out;
    }

    /** Adds {@code da} to already-projected evidence wire objects by exact evidenceId. */
    static void attach(List<Map<String, Object>> evidenceWire, Map<String, EvidenceViewModel> viewsByEvidenceId) {
        if (evidenceWire == null || viewsByEvidenceId == null || viewsByEvidenceId.isEmpty()) {
            return;
        }
        for (Map<String, Object> item : evidenceWire) {
            if (item == null) {
                continue;
            }
            Object evidenceId = item.get("evidenceId");
            EvidenceViewModel view = evidenceId instanceof String
                    ? viewsByEvidenceId.get((String) evidenceId) : null;
            Map<String, Object> da = daDetails(view);
            if (da != null) {
                item.put("da", da);
            }
        }
    }

    static Map<String, EvidenceViewModel> indexByEvidenceId(List<EvidenceViewModel> views) {
        Map<String, EvidenceViewModel> map = new LinkedHashMap<String, EvidenceViewModel>();
        if (views == null) {
            return map;
        }
        for (EvidenceViewModel view : views) {
            if (view != null && view.getEvidenceId() != null) {
                map.put(view.getEvidenceId(), view);
            }
        }
        return map;
    }

    private static Map<String, Object> daDetails(EvidenceViewModel view) {
        if (view == null || view.getGateExitCode() == null) {
            return null;
        }
        Map<String, Object> da = new LinkedHashMap<String, Object>();
        da.put("exitCode", view.getGateExitCode());
        if (view.getCoverageScope() != null) {
            da.put("coverageScope", view.getCoverageScope().name());
            da.put("coveredModules", view.getCoveredModules() == null
                    ? new ArrayList<String>() : new ArrayList<String>(view.getCoveredModules()));
        }
        return da;
    }
}

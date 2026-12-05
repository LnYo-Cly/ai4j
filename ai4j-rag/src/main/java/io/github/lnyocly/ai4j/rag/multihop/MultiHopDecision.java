package io.github.lnyocly.ai4j.rag.multihop;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * CRAG gate and bridge-planning decision returned after inspecting the evidence
 * accumulated up to the current hop.
 */
public final class MultiHopDecision {

    private final boolean sufficient;
    private final List<String> followUpQueries;
    private final List<String> bridgeEntities;
    private final String rationale;

    private MultiHopDecision(boolean sufficient,
                             List<String> followUpQueries,
                             List<String> bridgeEntities,
                             String rationale) {
        this.sufficient = sufficient;
        this.followUpQueries = followUpQueries == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(followUpQueries));
        this.bridgeEntities = bridgeEntities == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(bridgeEntities));
        this.rationale = rationale;
    }

    public static MultiHopDecision sufficient(String rationale) {
        return new MultiHopDecision(true, Collections.<String>emptyList(), Collections.<String>emptyList(), rationale);
    }

    public static MultiHopDecision continueWith(List<String> followUpQueries,
                                                List<String> bridgeEntities,
                                                String rationale) {
        if (followUpQueries == null || followUpQueries.isEmpty()) {
            return sufficient(rationale == null ? "no_follow_up_queries" : rationale);
        }
        return new MultiHopDecision(false, followUpQueries, bridgeEntities, rationale);
    }

    public boolean isSufficient() {
        return sufficient;
    }

    public List<String> getFollowUpQueries() {
        return followUpQueries;
    }

    public List<String> getBridgeEntities() {
        return bridgeEntities;
    }

    public String getRationale() {
        return rationale;
    }
}

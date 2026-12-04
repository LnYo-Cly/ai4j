package io.github.lnyocly.ai4j.rag;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts citation markers such as {@code [S1]}, {@code [S2]} from generated answers so frontends
 * can highlight only the sources actually cited by the model and link inline markers to PDF boxes.
 */
public final class CitationResolver {

    private static final Pattern CITATION_MARKER = Pattern.compile("\\[(S\\d+)]");

    private CitationResolver() {
    }

    public static List<String> extractUsedCitationIds(String answerText) {
        if (answerText == null || answerText.trim().isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> ids = new LinkedHashSet<String>();
        Matcher matcher = CITATION_MARKER.matcher(answerText);
        while (matcher.find()) {
            ids.add(matcher.group(1));
        }
        return new ArrayList<String>(ids);
    }

    public static List<RagCitation> filterUsedCitations(List<RagCitation> allCitations, String answerText) {
        if (allCitations == null || allCitations.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> used = new LinkedHashSet<String>(extractUsedCitationIds(answerText));
        if (used.isEmpty()) {
            return Collections.emptyList();
        }
        List<RagCitation> filtered = new ArrayList<RagCitation>();
        for (RagCitation citation : allCitations) {
            if (citation != null && citation.getCitationId() != null && used.contains(citation.getCitationId())) {
                filtered.add(citation);
            }
        }
        return filtered;
    }

    public static List<RagMediaRef> collectMediaRefs(List<RagCitation> citations) {
        if (citations == null || citations.isEmpty()) {
            return Collections.emptyList();
        }
        List<RagMediaRef> result = new ArrayList<RagMediaRef>();
        Set<String> seen = new LinkedHashSet<String>();
        for (RagCitation citation : citations) {
            if (citation == null || citation.getMediaRefs() == null) {
                continue;
            }
            for (RagMediaRef ref : citation.getMediaRefs()) {
                if (ref == null) {
                    continue;
                }
                String key = ref.getAssetId() != null ? ref.getAssetId() : ref.getUrl();
                if (key == null || seen.add(key)) {
                    result.add(ref);
                }
            }
        }
        return result;
    }
}

package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Domain-neutral test-selection dimensions declared by a {@code verification-map.yaml}
 * module. Callers translate these opaque selector dimensions into their own runner
 * arguments; the kernel never interprets them.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class VerificationSelector {

    private String project;
    private String suite;
    private String layer;

    @Builder.Default
    private List<String> tags = new ArrayList<String>();

    @Builder.Default
    private List<String> skipTags = new ArrayList<String>();

    public boolean isEmpty() {
        return trim(project) == null && trim(suite) == null && trim(layer) == null
                && (tags == null || tags.isEmpty())
                && (skipTags == null || skipTags.isEmpty());
    }

    public String describe() {
        List<String> parts = new ArrayList<String>();
        if (trim(project) != null) parts.add("project=" + trim(project));
        if (trim(suite) != null) parts.add("suite=" + trim(suite));
        if (trim(layer) != null) parts.add("layer=" + trim(layer));
        if (tags != null) {
            for (String tag : tags) {
                if (trim(tag) != null) parts.add("tag=" + trim(tag));
            }
        }
        if (skipTags != null) {
            for (String tag : skipTags) {
                if (trim(tag) != null) parts.add("skip-tag=" + trim(tag));
            }
        }
        return parts.isEmpty() ? "(empty selector)" : join(parts, ",");
    }

    private static String trim(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String join(List<String> parts, String separator) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(separator);
            sb.append(parts.get(i));
        }
        return sb.toString();
    }
}

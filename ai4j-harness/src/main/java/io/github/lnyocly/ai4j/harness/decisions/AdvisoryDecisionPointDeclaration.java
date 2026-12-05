package io.github.lnyocly.ai4j.harness.decisions;

import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneQuestion;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Declarative specification of a read-only Advisory Decision Point.
 *
 * <p>Its canonical SHA-256 {@link #computeDeclarationDigest()} binds the point
 * definition (id, description, trigger hook, and typed questions) so runtime
 * bindings can verify no silent drift occurred before invoking a model.</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdvisoryDecisionPointDeclaration {

    private String pointId;

    private String description;

    @Builder.Default
    private DecisionPointTriggerHook triggerHook = DecisionPointTriggerHook.POST_SETTLEMENT;

    @Builder.Default
    private Map<String, SystemOneQuestion> questions = new LinkedHashMap<String, SystemOneQuestion>();

    /**
     * Computes the deterministic SHA-256 hex digest of this declaration via {@link HarnessDigests}.
     */
    public String computeDeclarationDigest() {
        Map<String, Object> canonical = new LinkedHashMap<String, Object>();
        canonical.put("pointId", HarnessSupport.trimToNull(pointId));
        canonical.put("description", HarnessSupport.trimToNull(description));
        canonical.put("triggerHook", (triggerHook == null ? DecisionPointTriggerHook.POST_SETTLEMENT : triggerHook).name());
        canonical.put("questions", questions == null
                ? new LinkedHashMap<String, SystemOneQuestion>()
                : new LinkedHashMap<String, SystemOneQuestion>(questions));
        return HarnessDigests.sha256Hex(HarnessJson.toJson(canonical));
    }

    /**
     * Returns {@code true} only when {@code bindingDigestPrefix} is non-blank and matches
     * the leading hex prefix of {@link #computeDeclarationDigest()}.
     */
    public boolean matchesBindingDigestPrefix(String bindingDigestPrefix) {
        String normalized = HarnessSupport.trimToNull(bindingDigestPrefix);
        if (normalized == null) {
            return false;
        }
        String lowerPrefix = normalized.toLowerCase(Locale.ROOT);
        if (lowerPrefix.startsWith("sha256:")) {
            lowerPrefix = lowerPrefix.substring("sha256:".length());
        }
        if (lowerPrefix.isEmpty()) {
            return false;
        }
        return computeDeclarationDigest().startsWith(lowerPrefix);
    }
}

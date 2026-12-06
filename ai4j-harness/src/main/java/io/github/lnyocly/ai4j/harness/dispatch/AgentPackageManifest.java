package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Declarative Agent identity package manifest ({@code agent.json}, schema {@code agent-package/v1}).
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AgentPackageManifest {

    public static final String SCHEMA_V1 = "agent-package/v1";

    @Builder.Default
    private String schema = SCHEMA_V1;
    private String name;
    /** Optional alias for {@link #name} accepted from {@code agent.json}. */
    private String id;
    private String displayName;
    private String role;
    private String model;
    private String systemPrompt;
    private String description;
    private String scopeKey;
    private boolean reviewEligible;

    @Builder.Default
    private List<String> capabilities = new ArrayList<String>();

    @Builder.Default
    private List<String> requiredTags = new ArrayList<String>();

    @Builder.Default
    private List<String> allowedTools = new ArrayList<String>();

    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();

    /** Resolves canonical package name from {@code name} or fallback {@code id}. */
    public String effectiveName() {
        String n = HarnessSupport.trimToNull(name);
        return n != null ? n : HarnessSupport.trimToNull(id);
    }
}

package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Declarative verification impact manifest: modules with their owned paths,
 * shared contract paths, dependency edges, fast checks, and opaque runner
 * selectors, plus global trigger patterns that force full verification.
 *
 * <p>The kernel treats ids, paths, commands, and selectors as opaque data; it
 * never interprets module names or runs any command itself.</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class VerificationMapSpec {

    @Builder.Default
    private List<Module> modules = new ArrayList<Module>();

    @Builder.Default
    private List<String> globalTriggers = new ArrayList<String>();

    public Module findModule(String moduleId) {
        String key = moduleId == null ? null : moduleId.trim();
        if (key == null || key.isEmpty()) {
            return null;
        }
        for (Module module : modules) {
            if (module != null && key.equals(module.getId())) {
                return module;
            }
        }
        return null;
    }

    public List<String> moduleIds() {
        List<String> ids = new ArrayList<String>();
        for (Module module : modules) {
            if (module != null && module.getId() != null && !ids.contains(module.getId())) {
                ids.add(module.getId());
            }
        }
        return ids;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Module {

        private String id;

        /** Implementation-owned path patterns; a change here affects only this module. */
        @Builder.Default
        private List<String> paths = new ArrayList<String>();

        /** Shared contract path patterns; a change here propagates to transitive consumers. */
        @Builder.Default
        private List<String> contractPaths = new ArrayList<String>();

        /** Module ids this module depends on. */
        @Builder.Default
        private List<String> dependsOn = new ArrayList<String>();

        /** Fast L0 checks for this module (opaque command strings). */
        @Builder.Default
        private List<String> fastChecks = new ArrayList<String>();

        /** Opaque selector dimensions for this module's scoped verification runs. */
        @Builder.Default
        private List<VerificationSelector> selectors = new ArrayList<VerificationSelector>();
    }
}

package io.github.lnyocly.ai4j.harness;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure, deterministic verification impact resolver.
 *
 * <p>Given normalized changed repository paths and a declarative
 * {@link VerificationMapSpec}, computes which modules are impacted, which
 * downstream consumers must be verified transitively, whether coverage can be
 * {@code PARTIAL} or must fail safe to {@code FULL}, and an explanation for
 * every decision. The resolver never reads files, spawns processes, calls
 * {@code git}, or interprets module names, checks, or selectors.</p>
 *
 * <p>Routing rules:</p>
 * <ol>
 *   <li>A changed path matching {@code globalTriggers}, a hotspot manifest
 *       ({@link DeclaredWriteSurfaceExtractor#isHotspotManifestPath(String)})
 *       not claimed as a module contract path, an unmapped path, or an empty
 *       change set forces {@code FULL} coverage (fail safe).</li>
 *   <li>A path matching a module's {@code paths} affects only that module;
 *       if the path matches more than one module the match is treated as
 *       ambiguous and escalated to a contract change.</li>
 *   <li>A path matching a module's {@code contractPaths} propagates to every
 *       module that directly or transitively {@code dependsOn} it; dependency
 *       cycles terminate because traversal tracks visited modules.</li>
 * </ol>
 */
public final class VerificationImpactResolver {

    private VerificationImpactResolver() {
    }

    public static VerificationImpactPlan resolve(VerificationMapSpec spec, Collection<String> changedPaths) {
        VerificationMapSpec map = spec == null ? new VerificationMapSpec() : spec;
        List<VerificationMapSpec.Module> modules = normalizedModules(map);
        Map<String, VerificationMapSpec.Module> moduleById = new LinkedHashMap<String, VerificationMapSpec.Module>();
        for (VerificationMapSpec.Module module : modules) {
            moduleById.put(module.getId(), module);
        }

        List<String> explanations = new ArrayList<String>();
        Set<String> normalizedPaths = normalizeChangedPaths(changedPaths, explanations);

        List<String> globalTriggerHits = new ArrayList<String>();
        List<String> unmappedPaths = new ArrayList<String>();
        Set<String> impacted = new LinkedHashSet<String>();
        Set<String> contractSeeds = new LinkedHashSet<String>();

        for (String path : normalizedPaths) {
            String trigger = matchGlobalTrigger(path, map.getGlobalTriggers());
            if (trigger != null) {
                addUnique(globalTriggerHits, trigger + " <- " + path);
                explanations.add("global trigger '" + trigger + "' matched '" + path
                        + "' -> fail-safe FULL coverage");
                continue;
            }

            List<String> pathHits = new ArrayList<String>();
            List<String> contractHits = new ArrayList<String>();
            for (VerificationMapSpec.Module module : modules) {
                String pathPattern = matchAny(path, module.getPaths());
                if (pathPattern != null) {
                    pathHits.add(module.getId());
                    explanations.add("module " + module.getId() + ": implementation path '" + path
                            + "' matched '" + pathPattern + "'");
                }
                String contractPattern = matchAny(path, module.getContractPaths());
                if (contractPattern != null) {
                    contractHits.add(module.getId());
                    explanations.add("module " + module.getId() + ": contract path '" + path
                            + "' matched '" + contractPattern + "'");
                }
            }

            if (!contractHits.isEmpty()) {
                for (String moduleId : contractHits) {
                    impacted.add(moduleId);
                    contractSeeds.add(moduleId);
                }
                continue;
            }
            if (pathHits.size() > 1) {
                for (String moduleId : pathHits) {
                    impacted.add(moduleId);
                    contractSeeds.add(moduleId);
                }
                explanations.add("path '" + path + "' matched multiple modules " + pathHits
                        + " -> ambiguous, escalated to contract propagation");
                continue;
            }
            if (pathHits.size() == 1) {
                impacted.add(pathHits.get(0));
                continue;
            }
            if (DeclaredWriteSurfaceExtractor.isHotspotManifestPath(path)) {
                addUnique(globalTriggerHits, "hotspot:" + path);
                explanations.add("hotspot manifest '" + path
                        + "' is not claimed by any module -> fail-safe FULL coverage");
                continue;
            }
            addUnique(unmappedPaths, path);
            explanations.add("unmapped path '" + path + "' -> fail-safe FULL coverage");
        }

        Set<String> consumers = transitiveConsumers(moduleById, contractSeeds, explanations);

        List<String> impactedModules = orderedIds(modules, impacted);
        List<String> transitiveConsumers = orderedIds(modules, consumers);

        boolean full = normalizedPaths.isEmpty() || !globalTriggerHits.isEmpty() || !unmappedPaths.isEmpty();
        CoverageScope scope = full ? CoverageScope.FULL : CoverageScope.PARTIAL;
        if (normalizedPaths.isEmpty()) {
            explanations.add("no changed paths supplied -> fail-safe FULL coverage");
        }
        if (full) {
            explanations.add("coverageScope=FULL: " + globalTriggerHits.size() + " global trigger hit(s), "
                    + unmappedPaths.size() + " unmapped path(s)");
        } else {
            explanations.add("coverageScope=PARTIAL: " + impactedModules.size() + " impacted module(s), "
                    + transitiveConsumers.size() + " transitive consumer(s)");
        }

        Set<String> covered = new LinkedHashSet<String>();
        covered.addAll(impactedModules);
        covered.addAll(transitiveConsumers);

        List<String> selectedChecks = new ArrayList<String>();
        List<VerificationSelector> selectedSelectors = new ArrayList<VerificationSelector>();
        List<String> skippedModules = new ArrayList<String>();
        Set<String> selectorKeys = new LinkedHashSet<String>();
        for (VerificationMapSpec.Module module : modules) {
            boolean include = full || covered.contains(module.getId());
            if (!include) {
                skippedModules.add(module.getId());
                explanations.add("skipped module " + module.getId()
                        + ": no changed path or dependency path reached it");
                continue;
            }
            if (module.getFastChecks() != null) {
                for (String check : module.getFastChecks()) {
                    String trimmed = trimToNull(check);
                    if (trimmed != null && !selectedChecks.contains(trimmed)) {
                        selectedChecks.add(trimmed);
                    }
                }
            }
            if (module.getSelectors() != null) {
                for (VerificationSelector selector : module.getSelectors()) {
                    if (selector == null || selector.isEmpty()) {
                        continue;
                    }
                    String key = selector.describe();
                    if (selectorKeys.add(key)) {
                        selectedSelectors.add(selector);
                    }
                }
            }
        }
        if (full) {
            skippedModules.clear();
        }

        return VerificationImpactPlan.builder()
                .changedPaths(new ArrayList<String>(normalizedPaths))
                .impactedModules(impactedModules)
                .transitiveConsumers(transitiveConsumers)
                .coverageScope(scope)
                .globalTriggerHits(globalTriggerHits)
                .unmappedPaths(unmappedPaths)
                .selectedChecks(selectedChecks)
                .selectedSelectors(selectedSelectors)
                .skippedModules(skippedModules)
                .explanations(explanations)
                .build();
    }

    /** Matches a normalized repo path against one path pattern (exact, {@code *}, {@code **}, or trailing {@code /}). */
    public static boolean matchesPath(String repoPath, String pattern) {
        String path = DeclaredWriteSurfaceExtractor.normalizeRepoPath(repoPath);
        String normalizedPattern = normalizePattern(pattern);
        if (path == null || normalizedPattern == null) {
            return false;
        }
        return globToRegex(normalizedPattern).matcher(path).matches();
    }

    private static List<VerificationMapSpec.Module> normalizedModules(VerificationMapSpec map) {
        List<VerificationMapSpec.Module> modules = new ArrayList<VerificationMapSpec.Module>();
        if (map.getModules() == null) {
            return modules;
        }
        Set<String> seen = new LinkedHashSet<String>();
        for (VerificationMapSpec.Module module : map.getModules()) {
            if (module == null) {
                continue;
            }
            String id = trimToNull(module.getId());
            if (id == null || !seen.add(id)) {
                continue;
            }
            modules.add(module);
        }
        return modules;
    }

    private static Set<String> normalizeChangedPaths(Collection<String> changedPaths, List<String> explanations) {
        Set<String> normalized = new LinkedHashSet<String>();
        if (changedPaths == null) {
            return normalized;
        }
        for (String raw : changedPaths) {
            String trimmed = trimToNull(raw);
            if (trimmed == null) {
                continue;
            }
            String path = DeclaredWriteSurfaceExtractor.normalizeRepoPath(trimmed);
            if (path == null) {
                explanations.add("ignored non-repository path '" + trimmed + "'");
                continue;
            }
            normalized.add(path);
        }
        return normalized;
    }

    private static String matchGlobalTrigger(String path, List<String> globalTriggers) {
        return matchAny(path, globalTriggers);
    }

    private static String matchAny(String path, List<String> patterns) {
        if (patterns == null) {
            return null;
        }
        for (String pattern : patterns) {
            if (matchesPath(path, pattern)) {
                return normalizePattern(pattern);
            }
        }
        return null;
    }

    private static Set<String> transitiveConsumers(Map<String, VerificationMapSpec.Module> moduleById,
                                                   Set<String> contractSeeds,
                                                   List<String> explanations) {
        Map<String, List<String>> consumersOf = new LinkedHashMap<String, List<String>>();
        for (VerificationMapSpec.Module module : moduleById.values()) {
            if (module.getDependsOn() == null) {
                continue;
            }
            for (String rawDep : module.getDependsOn()) {
                String dep = trimToNull(rawDep);
                if (dep == null) {
                    continue;
                }
                if (!moduleById.containsKey(dep)) {
                    explanations.add("module " + module.getId() + " dependsOn unknown module '" + dep + "' (ignored)");
                    continue;
                }
                List<String> consumers = consumersOf.get(dep);
                if (consumers == null) {
                    consumers = new ArrayList<String>();
                    consumersOf.put(dep, consumers);
                }
                if (!consumers.contains(module.getId())) {
                    consumers.add(module.getId());
                }
            }
        }

        Set<String> visited = new LinkedHashSet<String>();
        Deque<String> queue = new ArrayDeque<String>();
        for (String seed : contractSeeds) {
            if (visited.add(seed)) {
                queue.add(seed);
            }
        }
        Set<String> consumers = new LinkedHashSet<String>();
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            List<String> direct = consumersOf.get(current);
            if (direct == null) {
                continue;
            }
            for (String consumer : direct) {
                if (!visited.add(consumer)) {
                    continue;
                }
                consumers.add(consumer);
                queue.add(consumer);
            }
        }
        consumers.removeAll(contractSeeds);
        if (!consumers.isEmpty()) {
            explanations.add("contract propagation from " + contractSeeds + " reached transitive consumers "
                    + consumers);
        }
        return consumers;
    }

    private static List<String> orderedIds(List<VerificationMapSpec.Module> modules, Set<String> ids) {
        List<String> ordered = new ArrayList<String>();
        for (VerificationMapSpec.Module module : modules) {
            if (ids.contains(module.getId())) {
                ordered.add(module.getId());
            }
        }
        return ordered;
    }

    private static String normalizePattern(String raw) {
        String pattern = trimToNull(raw);
        if (pattern == null) {
            return null;
        }
        pattern = pattern.replace('\\', '/');
        while (pattern.startsWith("./")) {
            pattern = pattern.substring(2);
        }
        while (pattern.startsWith("/")) {
            pattern = pattern.substring(1);
        }
        if (pattern.isEmpty()) {
            return null;
        }
        if (pattern.endsWith("/") && !pattern.endsWith("**")) {
            pattern = pattern + "**";
        }
        return pattern;
    }

    private static Pattern globToRegex(String pattern) {
        StringBuilder regex = new StringBuilder("^");
        int i = 0;
        while (i < pattern.length()) {
            char c = pattern.charAt(i);
            if (c == '*') {
                boolean doubleStar = i + 1 < pattern.length() && pattern.charAt(i + 1) == '*';
                if (doubleStar) {
                    if (i + 2 < pattern.length() && pattern.charAt(i + 2) == '/') {
                        regex.append("(?:.*/)?");
                        i += 3;
                    } else {
                        regex.append(".*");
                        i += 2;
                    }
                    continue;
                }
                regex.append("[^/]*");
                i++;
                continue;
            }
            if (c == '?') {
                regex.append("[^/]");
                i++;
                continue;
            }
            if ("\\.[]{}()+-^$|".indexOf(c) >= 0) {
                regex.append('\\');
            }
            regex.append(c);
            i++;
        }
        regex.append('$');
        return Pattern.compile(regex.toString());
    }

    private static void addUnique(List<String> list, String value) {
        if (!list.contains(value)) {
            list.add(value);
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}


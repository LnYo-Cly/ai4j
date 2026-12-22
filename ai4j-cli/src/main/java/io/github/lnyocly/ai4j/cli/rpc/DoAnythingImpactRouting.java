package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.CoverageScope;
import io.github.lnyocly.ai4j.harness.VerificationImpactPlan;
import io.github.lnyocly.ai4j.harness.VerificationImpactResolver;
import io.github.lnyocly.ai4j.harness.VerificationMapLoader;
import io.github.lnyocly.ai4j.harness.VerificationMapSpec;
import io.github.lnyocly.ai4j.harness.VerificationSelector;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Production wiring between the declarative verification map and the scheduled
 * {@code da} run: changed repository paths become a {@link VerificationImpactPlan},
 * the plan becomes {@code da list} selection probes, and the coverage that was
 * actually executed is carried back for the ledger.
 *
 * <p>Routing is opt-in and only applies when the schedule metadata declares
 * {@code daChangedPaths}:</p>
 * <ul>
 *   <li>{@code PARTIAL} probes every selected selector with {@code --changed-file}
 *       for each changed path, so the real {@code da} binary applies both the
 *       module dimension and the case-level {@code covers} globs; the union of the
 *       selected case files is what later gets executed;</li>
 *   <li>{@code FULL} (global trigger, unmapped path, or empty change set) selects
 *       the whole target with no filter at all, so a global escalation can never
 *       be mistaken for a partial selection;</li>
 *   <li>anything that cannot produce an executable plan (explicit selectors mixed
 *       with routing, unreadable map, {@code PARTIAL} without an impacted module)
 *       fails closed before {@code da} is started.</li>
 * </ul>
 *
 * <p>A {@code PARTIAL} plan states which modules <em>must</em> be verified; it never
 * states which modules <em>were</em> verified. {@link Coverage#getCoveredModules()}
 * therefore starts empty for {@code PARTIAL} and is only narrowed from the executed
 * cases, so a module whose selector matched no case can never be reported as covered.</p>
 *
 * <p>The class never spawns a process; it only builds {@link DoAnythingRunOptions}.</p>
 */
final class DoAnythingImpactRouting {

    static final String META_CHANGED_PATHS = "daChangedPaths";
    static final String META_VERIFICATION_MAP = "daVerificationMap";
    static final String DEFAULT_MAP_PATH = "verification-map.yaml";

    private final VerificationImpactPlan plan;
    private final Coverage coverage;
    private final List<Probe> selectionProbes;
    private final boolean fullCoverage;
    private final String rejection;

    private DoAnythingImpactRouting(VerificationImpactPlan plan,
                                    Coverage coverage,
                                    List<Probe> selectionProbes,
                                    boolean fullCoverage,
                                    String rejection) {
        this.plan = plan;
        this.coverage = coverage;
        this.selectionProbes = selectionProbes == null
                ? Collections.<Probe>emptyList()
                : Collections.unmodifiableList(new ArrayList<Probe>(selectionProbes));
        this.fullCoverage = fullCoverage;
        this.rejection = rejection;
    }

    /** One planned {@code da list} probe plus the impacted modules whose selectors declare it. */
    static final class Probe {

        private final DoAnythingRunOptions options;
        private final List<String> modules;

        Probe(DoAnythingRunOptions options, List<String> modules) {
            this.options = options;
            this.modules = modules == null ? new ArrayList<String>() : new ArrayList<String>(modules);
        }

        DoAnythingRunOptions getOptions() {
            return options;
        }

        /**
         * Impacted modules this probe can verify. Empty when the probe cannot be
         * attributed to any module, in which case it can never prove module coverage.
         */
        List<String> getModules() {
            return Collections.unmodifiableList(modules);
        }

        void addModule(String moduleId) {
            if (moduleId != null && !modules.contains(moduleId)) {
                modules.add(moduleId);
            }
        }

        String describeSelection() {
            return options.describeSelection();
        }
    }

    /** Immutable record of what the routed run actually covered. */
    static final class Coverage {

        private final String scope;
        private final List<String> changedPaths;
        private final List<String> requiredModules;
        private final List<String> coveredModules;
        private final List<String> unverifiedModules;
        private final List<String> selectors;
        private final List<String> globalTriggerHits;
        private final List<String> unmappedPaths;
        private final List<String> selectedCases;
        private final List<String> skippedSelectors;

        private Coverage(String scope,
                         List<String> changedPaths,
                         List<String> requiredModules,
                         List<String> coveredModules,
                         List<String> unverifiedModules,
                         List<String> selectors,
                         List<String> globalTriggerHits,
                         List<String> unmappedPaths,
                         List<String> selectedCases,
                         List<String> skippedSelectors) {
            this.scope = scope;
            this.changedPaths = copy(changedPaths);
            this.requiredModules = copy(requiredModules);
            this.coveredModules = copy(coveredModules);
            this.unverifiedModules = copy(unverifiedModules);
            this.selectors = copy(selectors);
            this.globalTriggerHits = copy(globalTriggerHits);
            this.unmappedPaths = copy(unmappedPaths);
            this.selectedCases = copy(selectedCases);
            this.skippedSelectors = copy(skippedSelectors);
        }

        Coverage withSelection(List<String> selected, List<String> skipped) {
            return new Coverage(scope, changedPaths, requiredModules, coveredModules, unverifiedModules,
                    selectors, globalTriggerHits, unmappedPaths, selected, skipped);
        }

        /**
         * Replaces the coverage with the modules whose selected cases actually
         * executed and passed. Modules the plan required but no executed case
         * verified stay in {@link #getUnverifiedModules()} and can never be
         * reported as covered.
         */
        Coverage withMeasuredModules(List<String> measured) {
            List<String> covered = new ArrayList<String>();
            List<String> unverified = new ArrayList<String>();
            for (String module : requiredModules) {
                if (measured != null && measured.contains(module)) {
                    covered.add(module);
                } else {
                    unverified.add(module);
                }
            }
            return new Coverage(scope, changedPaths, requiredModules, covered, unverified,
                    selectors, globalTriggerHits, unmappedPaths, selectedCases, skippedSelectors);
        }

        String getScope() {
            return scope;
        }

        List<String> getChangedPaths() {
            return Collections.unmodifiableList(changedPaths);
        }

        /** Modules the plan requires to be verified before a PARTIAL run may pass. */
        List<String> getRequiredModules() {
            return Collections.unmodifiableList(requiredModules);
        }

        /** Modules that actually executed and passed at least one selected case. */
        List<String> getCoveredModules() {
            return Collections.unmodifiableList(coveredModules);
        }

        /** Required modules no executed case verified. */
        List<String> getUnverifiedModules() {
            return Collections.unmodifiableList(unverifiedModules);
        }

        List<String> getSelectors() {
            return Collections.unmodifiableList(selectors);
        }

        List<String> getGlobalTriggerHits() {
            return Collections.unmodifiableList(globalTriggerHits);
        }

        List<String> getUnmappedPaths() {
            return Collections.unmodifiableList(unmappedPaths);
        }

        List<String> getSelectedCases() {
            return Collections.unmodifiableList(selectedCases);
        }

        List<String> getSkippedSelectors() {
            return Collections.unmodifiableList(skippedSelectors);
        }

        boolean isPartial() {
            return CoverageScope.PARTIAL.name().equals(scope);
        }

        /** Single-line, secret-free coverage statement for summaries and ledger facts. */
        String describe() {
            StringBuilder text = new StringBuilder();
            text.append("coverageScope=").append(scope);
            text.append(" coveredModules=").append(coveredModules);
            if (!unverifiedModules.isEmpty()) {
                text.append(" unverifiedModules=").append(unverifiedModules);
            }
            text.append(" selectors=").append(selectors.isEmpty() ? "[none]" : selectors.toString());
            text.append(" changedPaths=").append(changedPaths);
            if (!globalTriggerHits.isEmpty()) {
                text.append(" globalTriggers=").append(globalTriggerHits);
            }
            if (!unmappedPaths.isEmpty()) {
                text.append(" unmappedPaths=").append(unmappedPaths);
            }
            text.append(" selectedCases=").append(selectedCases);
            if (!skippedSelectors.isEmpty()) {
                text.append(" selectorsWithoutCoveringCase=").append(skippedSelectors);
            }
            return text.toString();
        }

        private static List<String> copy(List<String> values) {
            return values == null
                    ? new ArrayList<String>()
                    : new ArrayList<String>(values);
        }
    }

    /** True when the schedule metadata asks for impact routing. */
    static boolean isRequested(Map<String, Object> metadata) {
        return metadata != null && metadata.containsKey(META_CHANGED_PATHS);
    }

    static DoAnythingImpactRouting resolve(Path workspacePath,
                                           Map<String, Object> metadata,
                                           DoAnythingRunOptions base) {
        Map<String, Object> meta = metadata == null ? Collections.<String, Object>emptyMap() : metadata;
        DoAnythingRunOptions baseOptions = base == null ? new DoAnythingRunOptions() : base;
        if (baseOptions.hasExplicitSelection()) {
            return rejected("impact routing cannot be combined with explicit da selectors ("
                    + "daConfig/daProject/daSuite/daLayer/daTags/daSkipTags); declare one selection source");
        }

        Path mapPath = resolveMapPath(workspacePath, meta.get(META_VERIFICATION_MAP));
        if (!Files.isRegularFile(mapPath)) {
            return rejected("verification map not found: " + mapPath);
        }
        VerificationMapSpec spec;
        try {
            spec = VerificationMapLoader.load(mapPath);
        } catch (RuntimeException ex) {
            return rejected("verification map cannot be loaded: " + mapPath + " (" + ex.getMessage() + ")");
        }

        List<String> changedPaths = readChangedPaths(meta.get(META_CHANGED_PATHS));
        VerificationImpactPlan plan = VerificationImpactResolver.resolve(spec, changedPaths);
        boolean full = plan.isFullCoverage();

        List<String> requiredModules = full
                ? spec.moduleIds()
                : plan.allCoveredModules();
        if (!full && requiredModules.isEmpty()) {
            return rejected("impact plan resolved to PARTIAL without any impacted module; refusing to run");
        }

        List<Probe> probes = new ArrayList<Probe>();
        List<String> plannedSelectors = new ArrayList<String>();
        if (full) {
            // No dimension and no changed-file filter: the whole target is the selection.
            probes.add(new Probe(new DoAnythingRunOptions(), Collections.<String>emptyList()));
        } else {
            Map<String, Probe> probeBySelector = new LinkedHashMap<String, Probe>();
            Set<String> required = new LinkedHashSet<String>(requiredModules);
            for (VerificationMapSpec.Module module : spec.getModules()) {
                if (module == null || module.getId() == null || !required.contains(module.getId())
                        || module.getSelectors() == null) {
                    continue;
                }
                for (VerificationSelector selector : module.getSelectors()) {
                    if (selector == null || selector.isEmpty()) {
                        continue;
                    }
                    String key = selector.describe();
                    Probe probe = probeBySelector.get(key);
                    if (probe == null) {
                        DoAnythingRunOptions options = new DoAnythingRunOptions();
                        options.project = DoAnythingRunOptions.stringValue(selector.getProject());
                        options.suite = DoAnythingRunOptions.stringValue(selector.getSuite());
                        options.layer = DoAnythingRunOptions.stringValue(selector.getLayer());
                        addAll(options.tags, selector.getTags());
                        addAll(options.skipTags, selector.getSkipTags());
                        options.changedFiles.addAll(plan.getChangedPaths());
                        probe = new Probe(options, new ArrayList<String>());
                        probeBySelector.put(key, probe);
                        probes.add(probe);
                        plannedSelectors.add(key);
                    }
                    probe.addModule(module.getId());
                }
            }
            if (probes.isEmpty()) {
                // No impacted module declares a selector: probe the changed paths alone.
                // Such a probe cannot be attributed to any module, so it can never prove
                // module coverage and the caller must fail closed when it selects anything.
                DoAnythingRunOptions options = new DoAnythingRunOptions();
                options.changedFiles.addAll(plan.getChangedPaths());
                probes.add(new Probe(options, Collections.<String>emptyList()));
            }
        }

        Coverage coverage = new Coverage(
                full ? CoverageScope.FULL.name() : CoverageScope.PARTIAL.name(),
                plan.getChangedPaths(),
                requiredModules,
                // FULL runs the whole target unfiltered and keeps the declared module set;
                // PARTIAL coverage is only ever measured from the executed cases.
                full ? requiredModules : Collections.<String>emptyList(),
                Collections.<String>emptyList(),
                plannedSelectors,
                plan.getGlobalTriggerHits(),
                plan.getUnmappedPaths(),
                new ArrayList<String>(),
                new ArrayList<String>());
        return new DoAnythingImpactRouting(plan, coverage, probes, full, null);
    }

    VerificationImpactPlan getPlan() {
        return plan;
    }

    Coverage getCoverage() {
        return coverage;
    }

    /** One {@code da list} probe per planned selector (a single unfiltered probe for {@code FULL}). */
    List<Probe> getSelectionProbes() {
        return selectionProbes;
    }

    /** Modules the plan requires to be verified; only meaningful for {@code PARTIAL}. */
    List<String> getRequiredModules() {
        return coverage == null ? Collections.<String>emptyList() : coverage.getRequiredModules();
    }

    boolean isFullCoverage() {
        return fullCoverage;
    }

    /** Non-null when the routed run must not start; the message is safe for summaries and ledger facts. */
    String getRejection() {
        return rejection;
    }

    private static DoAnythingImpactRouting rejected(String reason) {
        return new DoAnythingImpactRouting(null, null, null, false, reason);
    }

    private static Path resolveMapPath(Path workspacePath, Object rawPath) {
        String configured = DoAnythingRunOptions.stringValue(rawPath);
        String path = configured == null ? DEFAULT_MAP_PATH : configured;
        Path candidate = Paths.get(path);
        if (candidate.isAbsolute() || workspacePath == null) {
            return candidate.normalize();
        }
        return workspacePath.resolve(candidate).normalize();
    }

    private static List<String> readChangedPaths(Object raw) {
        List<String> paths = new ArrayList<String>();
        if (raw == null) {
            return paths;
        }
        if (raw instanceof Collection) {
            for (Object item : (Collection<?>) raw) {
                addSplit(paths, item);
            }
            return paths;
        }
        addSplit(paths, raw);
        return paths;
    }

    private static void addSplit(List<String> paths, Object value) {
        String text = DoAnythingRunOptions.stringValue(value);
        if (text == null) {
            return;
        }
        for (String part : text.split("[\\r\\n,]+")) {
            String trimmed = DoAnythingRunOptions.stringValue(part);
            if (trimmed != null && !paths.contains(trimmed)) {
                paths.add(trimmed);
            }
        }
    }

    private static void addAll(List<String> target, List<String> values) {
        if (values == null) {
            return;
        }
        for (String value : values) {
            String trimmed = DoAnythingRunOptions.stringValue(value);
            if (trimmed != null && !target.contains(trimmed)) {
                target.add(trimmed);
            }
        }
    }
}

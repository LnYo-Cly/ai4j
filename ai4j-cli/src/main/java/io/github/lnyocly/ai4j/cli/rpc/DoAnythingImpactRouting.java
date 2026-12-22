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
import java.util.List;
import java.util.Map;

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
 * <p>The class never spawns a process; it only builds {@link DoAnythingRunOptions}.</p>
 */
final class DoAnythingImpactRouting {

    static final String META_CHANGED_PATHS = "daChangedPaths";
    static final String META_VERIFICATION_MAP = "daVerificationMap";
    static final String DEFAULT_MAP_PATH = "verification-map.yaml";

    private final VerificationImpactPlan plan;
    private final Coverage coverage;
    private final List<DoAnythingRunOptions> selectionProbes;
    private final boolean fullCoverage;
    private final String rejection;

    private DoAnythingImpactRouting(VerificationImpactPlan plan,
                                    Coverage coverage,
                                    List<DoAnythingRunOptions> selectionProbes,
                                    boolean fullCoverage,
                                    String rejection) {
        this.plan = plan;
        this.coverage = coverage;
        this.selectionProbes = selectionProbes == null
                ? Collections.<DoAnythingRunOptions>emptyList()
                : Collections.unmodifiableList(new ArrayList<DoAnythingRunOptions>(selectionProbes));
        this.fullCoverage = fullCoverage;
        this.rejection = rejection;
    }

    /** Immutable record of what the routed run actually covered. */
    static final class Coverage {

        private final String scope;
        private final List<String> changedPaths;
        private final List<String> coveredModules;
        private final List<String> selectors;
        private final List<String> globalTriggerHits;
        private final List<String> unmappedPaths;
        private final List<String> selectedCases;
        private final List<String> skippedSelectors;

        Coverage(String scope,
                 List<String> changedPaths,
                 List<String> coveredModules,
                 List<String> selectors,
                 List<String> globalTriggerHits,
                 List<String> unmappedPaths) {
            this(scope, changedPaths, coveredModules, selectors, globalTriggerHits, unmappedPaths,
                    new ArrayList<String>(), new ArrayList<String>());
        }

        private Coverage(String scope,
                         List<String> changedPaths,
                         List<String> coveredModules,
                         List<String> selectors,
                         List<String> globalTriggerHits,
                         List<String> unmappedPaths,
                         List<String> selectedCases,
                         List<String> skippedSelectors) {
            this.scope = scope;
            this.changedPaths = copy(changedPaths);
            this.coveredModules = copy(coveredModules);
            this.selectors = copy(selectors);
            this.globalTriggerHits = copy(globalTriggerHits);
            this.unmappedPaths = copy(unmappedPaths);
            this.selectedCases = copy(selectedCases);
            this.skippedSelectors = copy(skippedSelectors);
        }

        Coverage withSelection(List<String> selected, List<String> skipped) {
            return new Coverage(scope, changedPaths, coveredModules, selectors,
                    globalTriggerHits, unmappedPaths, selected, skipped);
        }

        String getScope() {
            return scope;
        }

        List<String> getChangedPaths() {
            return Collections.unmodifiableList(changedPaths);
        }

        List<String> getCoveredModules() {
            return Collections.unmodifiableList(coveredModules);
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

        List<String> coveredModules = full
                ? spec.moduleIds()
                : plan.allCoveredModules();
        if (!full && coveredModules.isEmpty()) {
            return rejected("impact plan resolved to PARTIAL without any impacted module; refusing to run");
        }

        List<DoAnythingRunOptions> probes = new ArrayList<DoAnythingRunOptions>();
        List<String> plannedSelectors = new ArrayList<String>();
        if (full) {
            // No dimension and no changed-file filter: the whole target is the selection.
            probes.add(new DoAnythingRunOptions());
        } else {
            List<VerificationSelector> selectors = plan.getSelectedSelectors();
            if (selectors == null || selectors.isEmpty()) {
                DoAnythingRunOptions probe = new DoAnythingRunOptions();
                probe.changedFiles.addAll(plan.getChangedPaths());
                probes.add(probe);
            } else {
                for (VerificationSelector selector : selectors) {
                    if (selector == null || selector.isEmpty()) {
                        continue;
                    }
                    DoAnythingRunOptions probe = new DoAnythingRunOptions();
                    probe.project = DoAnythingRunOptions.stringValue(selector.getProject());
                    probe.suite = DoAnythingRunOptions.stringValue(selector.getSuite());
                    probe.layer = DoAnythingRunOptions.stringValue(selector.getLayer());
                    addAll(probe.tags, selector.getTags());
                    addAll(probe.skipTags, selector.getSkipTags());
                    probe.changedFiles.addAll(plan.getChangedPaths());
                    probes.add(probe);
                    plannedSelectors.add(selector.describe());
                }
            }
            if (probes.isEmpty()) {
                return rejected("impact plan selected no usable da selector; refusing to run");
            }
        }

        Coverage coverage = new Coverage(
                full ? CoverageScope.FULL.name() : CoverageScope.PARTIAL.name(),
                plan.getChangedPaths(),
                coveredModules,
                plannedSelectors,
                plan.getGlobalTriggerHits(),
                plan.getUnmappedPaths());
        return new DoAnythingImpactRouting(plan, coverage, probes, full, null);
    }

    VerificationImpactPlan getPlan() {
        return plan;
    }

    Coverage getCoverage() {
        return coverage;
    }

    /** One {@code da list} probe per planned selector (a single unfiltered probe for {@code FULL}). */
    List<DoAnythingRunOptions> getSelectionProbes() {
        return selectionProbes;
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

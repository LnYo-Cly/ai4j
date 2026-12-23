package io.github.lnyocly.ai4j.harness;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Deterministic coverage for the pure {@link VerificationImpactResolver},
 * the declarative map loader, and the coverage-aware
 * {@link HarnessCommandGateway#witnessRerunFrozenGates} overloads.
 */
public class VerificationImpactResolverTest {

    private Path directory;

    @Before
    public void setUp() throws Exception {
        directory = Files.createTempDirectory("ai4j-impact-resolver-");
    }

    @After
    public void tearDown() throws Exception {
        if (directory != null && Files.exists(directory)) {
            Files.walk(directory)
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (Exception ignored) {
                            // Best effort cleanup
                        }
                    });
        }
    }

    private static VerificationMapSpec sampleMap() {
        VerificationMapSpec.Module core = VerificationMapSpec.Module.builder()
                .id("core")
                .paths(Collections.singletonList("core/src/**"))
                .contractPaths(Collections.singletonList("core/api/**"))
                .fastChecks(Collections.singletonList("mvn -pl core test"))
                .selectors(Collections.singletonList(VerificationSelector.builder()
                        .project("core").suite("unit").layer("unit").tags(Collections.singletonList("fast")).build()))
                .build();
        VerificationMapSpec.Module service = VerificationMapSpec.Module.builder()
                .id("service")
                .paths(Arrays.asList("service/src/**"))
                .contractPaths(Collections.singletonList("service/api/**"))
                .dependsOn(Collections.singletonList("core"))
                .fastChecks(Collections.singletonList("mvn -pl service test"))
                .selectors(Collections.singletonList(VerificationSelector.builder()
                        .project("service").layer("unit").build()))
                .build();
        VerificationMapSpec.Module web = VerificationMapSpec.Module.builder()
                .id("web")
                .paths(Collections.singletonList("web/src/**"))
                .dependsOn(Collections.singletonList("service"))
                .fastChecks(Collections.singletonList("cd web && bun test"))
                .selectors(Collections.singletonList(VerificationSelector.builder()
                        .project("web").layer("e2e").build()))
                .build();
        VerificationMapSpec.Module docsOnly = VerificationMapSpec.Module.builder()
                .id("isolated")
                .paths(Collections.singletonList("isolated/**"))
                .fastChecks(Collections.singletonList("mvn -pl isolated test"))
                .build();
        return VerificationMapSpec.builder()
                .modules(Arrays.asList(core, service, web, docsOnly))
                .globalTriggers(Arrays.asList("pom.xml", "package.json", ".github/**"))
                .build();
    }

    @Test
    public void leafModuleInternalChangeSelectsOnlyThatModuleAndExplainsSkips() {
        VerificationImpactPlan plan = VerificationImpactResolver.resolve(
                sampleMap(), Collections.singletonList("isolated/src/main/Leaf.java"));

        Assert.assertEquals(CoverageScope.PARTIAL, plan.getCoverageScope());
        Assert.assertEquals(Collections.singletonList("isolated"), plan.getImpactedModules());
        Assert.assertTrue(plan.getTransitiveConsumers().isEmpty());
        Assert.assertEquals(Collections.singletonList("mvn -pl isolated test"), plan.getSelectedChecks());
        Assert.assertTrue(plan.getSelectedSelectors().isEmpty());
        Assert.assertEquals(Arrays.asList("core", "service", "web"), plan.getSkippedModules());
        Assert.assertTrue(plan.getGlobalTriggerHits().isEmpty());
        Assert.assertTrue(plan.getUnmappedPaths().isEmpty());
        boolean skippedReason = false;
        for (String explanation : plan.getExplanations()) {
            if (explanation.contains("skipped module core") && explanation.contains("no changed path")) {
                skippedReason = true;
            }
        }
        Assert.assertTrue("expected skip explanations: " + plan.getExplanations(), skippedReason);
    }

    @Test
    public void contractPathChangePropagatesToDirectAndTransitiveConsumers() {
        VerificationImpactPlan plan = VerificationImpactResolver.resolve(
                sampleMap(), Collections.singletonList("core/api/Contract.java"));

        Assert.assertEquals(CoverageScope.PARTIAL, plan.getCoverageScope());
        Assert.assertEquals(Collections.singletonList("core"), plan.getImpactedModules());
        Assert.assertEquals(Arrays.asList("service", "web"), plan.getTransitiveConsumers());
        Assert.assertEquals(Arrays.asList("core", "service", "web"), plan.allCoveredModules());
        Assert.assertEquals(Collections.singletonList("isolated"), plan.getSkippedModules());
        Assert.assertEquals(Arrays.asList(
                "mvn -pl core test", "mvn -pl service test", "cd web && bun test"), plan.getSelectedChecks());
        Assert.assertEquals(3, plan.getSelectedSelectors().size());
    }

    @Test
    public void dependencyCycleTerminatesWithoutLooping() {
        VerificationMapSpec.Module alpha = VerificationMapSpec.Module.builder()
                .id("alpha")
                .paths(Collections.singletonList("alpha/**"))
                .contractPaths(Collections.singletonList("alpha/contract/**"))
                .dependsOn(Collections.singletonList("beta"))
                .fastChecks(Collections.singletonList("check-alpha"))
                .build();
        VerificationMapSpec.Module beta = VerificationMapSpec.Module.builder()
                .id("beta")
                .paths(Collections.singletonList("beta/**"))
                .dependsOn(Collections.singletonList("alpha"))
                .fastChecks(Collections.singletonList("check-beta"))
                .build();
        VerificationMapSpec.Module gamma = VerificationMapSpec.Module.builder()
                .id("gamma")
                .paths(Collections.singletonList("gamma/**"))
                .dependsOn(Collections.singletonList("beta"))
                .fastChecks(Collections.singletonList("check-gamma"))
                .build();
        VerificationMapSpec map = VerificationMapSpec.builder()
                .modules(Arrays.asList(alpha, beta, gamma))
                .build();

        VerificationImpactPlan plan = VerificationImpactResolver.resolve(
                map, Collections.singletonList("alpha/contract/api.yaml"));

        Assert.assertEquals(CoverageScope.PARTIAL, plan.getCoverageScope());
        Assert.assertEquals(Collections.singletonList("alpha"), plan.getImpactedModules());
        Assert.assertEquals(Arrays.asList("beta", "gamma"), plan.getTransitiveConsumers());
        Assert.assertTrue(plan.getSkippedModules().isEmpty());
    }

    @Test
    public void globalTriggerHotspotAndUnmappedPathsFailSafeToFull() {
        VerificationImpactPlan pomPlan = VerificationImpactResolver.resolve(
                sampleMap(), Collections.singletonList("pom.xml"));
        Assert.assertEquals(CoverageScope.FULL, pomPlan.getCoverageScope());
        Assert.assertTrue(pomPlan.isFullCoverage());
        Assert.assertFalse(pomPlan.getGlobalTriggerHits().isEmpty());
        Assert.assertTrue(pomPlan.getSkippedModules().isEmpty());
        Assert.assertEquals(4, pomPlan.getSelectedChecks().size());

        VerificationImpactPlan hotspotPlan = VerificationImpactResolver.resolve(
                sampleMap(), Collections.singletonList("unclaimed/module/pom.xml"));
        Assert.assertEquals(CoverageScope.FULL, hotspotPlan.getCoverageScope());
        Assert.assertTrue(hotspotPlan.getGlobalTriggerHits().contains("hotspot:unclaimed/module/pom.xml"));

        VerificationImpactPlan unmappedPlan = VerificationImpactResolver.resolve(
                sampleMap(), Collections.singletonList("scripts/unknown-tool.mjs"));
        Assert.assertEquals(CoverageScope.FULL, unmappedPlan.getCoverageScope());
        Assert.assertEquals(Collections.singletonList("scripts/unknown-tool.mjs"), unmappedPlan.getUnmappedPaths());
        Assert.assertTrue(unmappedPlan.getSkippedModules().isEmpty());

        VerificationImpactPlan emptyPlan = VerificationImpactResolver.resolve(
                sampleMap(), Collections.<String>emptyList());
        Assert.assertEquals(CoverageScope.FULL, emptyPlan.getCoverageScope());
        Assert.assertEquals(4, emptyPlan.getSelectedChecks().size());

        VerificationImpactPlan nullMapPlan = VerificationImpactResolver.resolve(
                null, Collections.singletonList("anything/file.txt"));
        Assert.assertEquals(CoverageScope.FULL, nullMapPlan.getCoverageScope());
    }

    @Test
    public void ambiguousPathEscalatesToContractPropagationAndUnknownDependencyIsIgnored() {
        VerificationMapSpec.Module left = VerificationMapSpec.Module.builder()
                .id("left")
                .paths(Collections.singletonList("shared/**"))
                .build();
        VerificationMapSpec.Module right = VerificationMapSpec.Module.builder()
                .id("right")
                .paths(Collections.singletonList("shared/**"))
                .build();
        VerificationMapSpec.Module consumer = VerificationMapSpec.Module.builder()
                .id("consumer")
                .paths(Collections.singletonList("consumer/**"))
                .dependsOn(Arrays.asList("left", "ghost"))
                .build();
        VerificationMapSpec map = VerificationMapSpec.builder()
                .modules(Arrays.asList(left, right, consumer))
                .build();

        VerificationImpactPlan plan = VerificationImpactResolver.resolve(
                map, Collections.singletonList("shared/util.txt"));

        Assert.assertEquals(CoverageScope.PARTIAL, plan.getCoverageScope());
        Assert.assertEquals(Arrays.asList("left", "right"), plan.getImpactedModules());
        Assert.assertEquals(Collections.singletonList("consumer"), plan.getTransitiveConsumers());
        boolean ambiguous = false;
        boolean ghost = false;
        for (String explanation : plan.getExplanations()) {
            if (explanation.contains("matched multiple modules")) {
                ambiguous = true;
            }
            if (explanation.contains("unknown module 'ghost'")) {
                ghost = true;
            }
        }
        Assert.assertTrue(ambiguous);
        Assert.assertTrue(ghost);
    }

    @Test
    public void pathMatchingSupportsExactGlobAndDirectoryPatterns() {
        Assert.assertTrue(VerificationImpactResolver.matchesPath("pom.xml", "pom.xml"));
        Assert.assertTrue(VerificationImpactResolver.matchesPath("ai4j-harness/src/main/A.java", "ai4j-harness/**"));
        Assert.assertTrue(VerificationImpactResolver.matchesPath("ai4j-harness/src/main/A.java", "ai4j-harness/"));
        Assert.assertTrue(VerificationImpactResolver.matchesPath("a/b/c/pom.xml", "**/pom.xml"));
        Assert.assertFalse(VerificationImpactResolver.matchesPath("ai4j-cli/src/main/A.java", "ai4j-harness/**"));
        Assert.assertFalse(VerificationImpactResolver.matchesPath("pom.xml", "ai4j-harness/**"));
        Assert.assertFalse(VerificationImpactResolver.matchesPath("x/foo.txt", "x/*.md"));
    }

    @Test
    public void loaderParsesYamlAndRepositorySampleMapRoutesCoreModules() throws Exception {
        VerificationMapSpec inline = VerificationMapLoader.loadText(
                "globalTriggers:\n"
                        + "  - pom.xml\n"
                        + "modules:\n"
                        + "  - id: alpha\n"
                        + "    paths: [\"alpha/src/**\"]\n"
                        + "    contractPaths: [\"alpha/api/**\"]\n"
                        + "    dependsOn: [beta]\n"
                        + "    fastChecks: [\"check-alpha\"]\n"
                        + "    selectors:\n"
                        + "      - project: alpha\n"
                        + "        layer: unit\n"
                        + "        tags: [fast]\n"
                        + "        skipTags: [slow]\n"
                        + "  - id: beta\n"
                        + "    paths: [\"beta/src/**\"]\n"
                        + "    fastChecks: [\"check-beta\"]\n");
        Assert.assertEquals(Collections.singletonList("pom.xml"), inline.getGlobalTriggers());
        Assert.assertEquals(2, inline.getModules().size());
        VerificationSelector selector = inline.findModule("alpha").getSelectors().get(0);
        Assert.assertEquals("alpha", selector.getProject());
        Assert.assertEquals("unit", selector.getLayer());
        Assert.assertEquals(Collections.singletonList("fast"), selector.getTags());
        Assert.assertEquals(Collections.singletonList("slow"), selector.getSkipTags());

        VerificationImpactPlan betaPlan = VerificationImpactResolver.resolve(
                inline, Collections.singletonList("beta/src/Impl.java"));
        Assert.assertEquals(CoverageScope.PARTIAL, betaPlan.getCoverageScope());
        Assert.assertEquals(Collections.singletonList("beta"), betaPlan.getImpactedModules());
        Assert.assertTrue(betaPlan.getTransitiveConsumers().isEmpty());

        Path sample = Paths.get("..", "verification-map.yaml").normalize();
        Assert.assertTrue("expected repository sample map at " + sample.toAbsolutePath(),
                Files.isRegularFile(sample));
        VerificationMapSpec repoMap = VerificationMapLoader.load(sample);
        Assert.assertFalse("sample map must declare global triggers", repoMap.getGlobalTriggers().isEmpty());
        Assert.assertTrue(repoMap.findModule("ai4j-harness") != null);
        Assert.assertTrue(repoMap.findModule("ai4j-cli") != null);
        Assert.assertTrue(repoMap.findModule("ai4j-desktop") != null);

        VerificationImpactPlan rootPom = VerificationImpactResolver.resolve(
                repoMap, Collections.singletonList("pom.xml"));
        Assert.assertEquals(CoverageScope.FULL, rootPom.getCoverageScope());

        VerificationImpactPlan harnessLeaf = VerificationImpactResolver.resolve(
                repoMap, Collections.singletonList(
                        "ai4j-harness/src/main/java/io/github/lnyocly/ai4j/harness/HarnessCommandGateway.java"));
        Assert.assertEquals(CoverageScope.PARTIAL, harnessLeaf.getCoverageScope());
        Assert.assertEquals(Collections.singletonList("ai4j-harness"), harnessLeaf.getImpactedModules());
        Assert.assertTrue("implementation-only change must not propagate: " + harnessLeaf.getTransitiveConsumers(),
                harnessLeaf.getTransitiveConsumers().isEmpty());
        Assert.assertTrue(harnessLeaf.getSkippedModules().contains("ai4j-cli"));
        Assert.assertFalse(harnessLeaf.getSelectedChecks().isEmpty());
        Assert.assertFalse(harnessLeaf.getSelectedSelectors().isEmpty());

        VerificationImpactPlan harnessContract = VerificationImpactResolver.resolve(
                repoMap, Collections.singletonList(
                        "ai4j-harness/src/main/java/io/github/lnyocly/ai4j/harness/HarnessContract.java"));
        Assert.assertEquals(CoverageScope.PARTIAL, harnessContract.getCoverageScope());
        Assert.assertEquals(Collections.singletonList("ai4j-harness"), harnessContract.getImpactedModules());
        Assert.assertTrue(harnessContract.getTransitiveConsumers().contains("ai4j-cli"));
        Assert.assertTrue(harnessContract.getTransitiveConsumers().contains("ai4j-spring-boot-starter"));
        Assert.assertTrue(harnessContract.getTransitiveConsumers().contains("ai4j-harness-hub"));

        VerificationImpactPlan extensionApiContract = VerificationImpactResolver.resolve(
                repoMap, Collections.singletonList(
                        "ai4j-extension-api/src/main/java/io/github/lnyocly/ai4j/extension/ExtensionManifest.java"));
        Assert.assertEquals(CoverageScope.PARTIAL, extensionApiContract.getCoverageScope());
        Assert.assertTrue(extensionApiContract.getImpactedModules().contains("ai4j-extension-api"));
        Assert.assertTrue(extensionApiContract.getTransitiveConsumers().contains("ai4j-harness"));
        Assert.assertTrue(extensionApiContract.getTransitiveConsumers().contains("ai4j-cli"));
    }

    @Test
    public void repositoryMapKeepsModulesWithoutDaCasesSelectorFreeAndRoutesDaCasePaths() {
        Path sample = Paths.get("..", "verification-map.yaml").normalize();
        VerificationMapSpec repoMap = VerificationMapLoader.load(sample);

        VerificationImpactPlan extensionLeaf = VerificationImpactResolver.resolve(
                repoMap, Collections.singletonList(
                        "ai4j-extension-api/src/test/java/io/github/lnyocly/ai4j/extension/ExtensionManifestTest.java"));
        Assert.assertEquals(CoverageScope.PARTIAL, extensionLeaf.getCoverageScope());
        Assert.assertEquals(Collections.singletonList("ai4j-extension-api"), extensionLeaf.getImpactedModules());
        Assert.assertTrue(extensionLeaf.getTransitiveConsumers().isEmpty());
        Assert.assertTrue("a module without da cases must not declare a phantom selector: "
                + extensionLeaf.getSelectedSelectors(), extensionLeaf.getSelectedSelectors().isEmpty());

        VerificationImpactPlan daCase = VerificationImpactResolver.resolve(
                repoMap, Collections.singletonList("e2e/da/cases/01-center-auth-and-ledger.yaml"));
        Assert.assertEquals(CoverageScope.PARTIAL, daCase.getCoverageScope());
        Assert.assertEquals(Collections.singletonList("da-e2e"), daCase.getImpactedModules());
        Assert.assertFalse("the da-e2e module must declare real da dimensions", daCase.getSelectedSelectors().isEmpty());
        for (VerificationSelector selector : daCase.getSelectedSelectors()) {
            Assert.assertNotNull("every repository selector must name a project", selector.getProject());
            Assert.assertNotNull("every repository selector must name a suite", selector.getSuite());
            Assert.assertNotNull("every repository selector must name a layer", selector.getLayer());
        }
    }

    private static HarnessContract.Builder witnessContract() {
        return HarnessContract.builder()
                .requiredWitnessGate("verify")
                .requiresApprovedReview(false)
                .requiresIndependentReview(false)
                .requiresCompletionEvidence(false);
    }

    private static SubmissionRecord submitSimple(HarnessCommandGateway gw,
                                                 HarnessActor agent,
                                                 String taskId,
                                                 String executionId) {
        gw.createTask(HarnessTaskSpec.builder()
                .taskId(taskId)
                .scopeKey("scope-impact")
                .title("Impact witness task")
                .build(), agent);
        gw.createExecution(HarnessExecutionSpec.builder()
                .executionId(executionId)
                .taskId(taskId)
                .scopeKey("scope-impact")
                .build(), agent);
        ExecutionRecord claimed = gw.claimExecution(executionId, "worker-impact", 60_000L);
        gw.recordEvidence(HarnessEvidenceSpec.builder()
                .evidenceId("ev-" + taskId)
                .scopeKey("scope-impact")
                .taskId(taskId)
                .executionId(executionId)
                .kind("log")
                .location("ci")
                .summary("build log")
                .build(), agent);
        gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(claimed.getExecutionId())
                .leaseId(claimed.getLeaseId())
                .fencingToken(claimed.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("done")
                .build());
        return gw.submitTask(taskId, executionId, HarnessSubmissionSpec.builder()
                .completionClaim("done")
                .evidenceIds(Collections.singletonList("ev-" + taskId))
                .build(), agent);
    }

    private static WitnessRunner recordingRunner(final AtomicReference<WitnessRequest> captured) {
        return new WitnessRunner() {
            @Override
            public WitnessResult run(WitnessRequest request) {
                if (captured != null) {
                    captured.set(request);
                }
                return WitnessResult.builder()
                        .exitCode(0)
                        .passed(true)
                        .output("ok")
                        .summary("verify passed")
                        .build();
            }
        };
    }

    @Test
    public void frozenGatesOverloadCarriesImpactPlanAndKeepsPartialWhenAllowed() {
        HarnessCommandGateway gw = new HarnessCommandGateway(
                new FileHarnessStore(FileHarnessConfig.builder()
                        .directory(directory.resolve("gw-partial"))
                        .harnessId("gw-partial")
                        .build()),
                witnessContract().affectedModule("isolated").build(),
                HarnessActor.agent("coder-agent"));
        try {
            HarnessActor agent = HarnessActor.agent("coder-agent");
            SubmissionRecord submission = submitSimple(gw, agent, "task-partial", "exec-partial");
            VerificationImpactPlan plan = VerificationImpactResolver.resolve(
                    sampleMap(), Collections.singletonList("isolated/src/main/Leaf.java"));
            Map<String, Object> extra = new LinkedHashMap<String, Object>();
            extra.put("runner", "unit-test");
            AtomicReference<WitnessRequest> captured = new AtomicReference<WitnessRequest>();

            List<GateRunRecord> runs = gw.witnessRerunFrozenGates(
                    "task-partial", "exec-partial", submission.getSubmissionId(),
                    plan, extra, recordingRunner(captured), HarnessActor.system("ci-witness"));

            Assert.assertEquals(1, runs.size());
            GateRunRecord run = runs.get(0);
            Assert.assertEquals(CoverageScope.PARTIAL, run.getCoverageScope());
            Assert.assertEquals(Collections.singletonList("isolated"), run.getCoveredModules());
            Assert.assertNotNull(captured.get());
            Assert.assertEquals(CoverageScope.PARTIAL, captured.get().getCoverageScope());
            Assert.assertEquals("unit-test", captured.get().getParameters().get("runner"));
            Assert.assertEquals("PARTIAL", captured.get().getParameters().get("coverageScope"));
            Assert.assertEquals(Collections.singletonList("mvn -pl isolated test"),
                    captured.get().getParameters().get("selectedChecks"));
        } finally {
            gw.close();
        }
    }

    @Test
    public void frozenGatesOverloadForcesFullWhenContractRequiresOrTriggerHits() {
        HarnessCommandGateway fullRequired = new HarnessCommandGateway(
                new FileHarnessStore(FileHarnessConfig.builder()
                        .directory(directory.resolve("gw-full-required"))
                        .harnessId("gw-full-required")
                        .build()),
                witnessContract().affectedModule("isolated").requireFullCoverage(true).build(),
                HarnessActor.agent("coder-agent"));
        try {
            HarnessActor agent = HarnessActor.agent("coder-agent");
            SubmissionRecord submission = submitSimple(fullRequired, agent, "task-full", "exec-full");
            VerificationImpactPlan plan = VerificationImpactResolver.resolve(
                    sampleMap(), Collections.singletonList("isolated/src/main/Leaf.java"));
            AtomicReference<WitnessRequest> captured = new AtomicReference<WitnessRequest>();

            List<GateRunRecord> runs = fullRequired.witnessRerunFrozenGates(
                    "task-full", "exec-full", submission.getSubmissionId(),
                    plan, null, recordingRunner(captured), HarnessActor.system("ci-witness"));

            Assert.assertEquals(CoverageScope.FULL, runs.get(0).getCoverageScope());
            Assert.assertEquals(CoverageScope.FULL, captured.get().getCoverageScope());
            Assert.assertEquals("FULL", captured.get().getParameters().get("coverageScope"));
        } finally {
            fullRequired.close();
        }

        HarnessCommandGateway triggered = new HarnessCommandGateway(
                new FileHarnessStore(FileHarnessConfig.builder()
                        .directory(directory.resolve("gw-triggered"))
                        .harnessId("gw-triggered")
                        .build()),
                witnessContract()
                        .affectedModule("isolated")
                        .affectedModule("shared-contract")
                        .globalCoverageTrigger("shared-contract")
                        .build(),
                HarnessActor.agent("coder-agent"));
        try {
            HarnessActor agent = HarnessActor.agent("coder-agent");
            SubmissionRecord submission = submitSimple(triggered, agent, "task-trigger", "exec-trigger");
            AtomicReference<WitnessRequest> captured = new AtomicReference<WitnessRequest>();

            List<GateRunRecord> runs = triggered.witnessRerunFrozenGates(
                    "task-trigger", "exec-trigger", submission.getSubmissionId(),
                    CoverageScope.PARTIAL, Collections.singletonList("isolated"),
                    Collections.<String, Object>singletonMap("note", "explicit-partial"),
                    recordingRunner(captured), HarnessActor.system("ci-witness"));

            Assert.assertEquals(CoverageScope.FULL, runs.get(0).getCoverageScope());
            Assert.assertEquals(CoverageScope.FULL, captured.get().getCoverageScope());
            Assert.assertEquals("explicit-partial", captured.get().getParameters().get("note"));
        } finally {
            triggered.close();
        }
    }

    @Test
    public void explicitOverloadWithoutImpactPlanPreservesRequestedScopeAndModules() {
        HarnessCommandGateway gw = new HarnessCommandGateway(
                new FileHarnessStore(FileHarnessConfig.builder()
                        .directory(directory.resolve("gw-explicit"))
                        .harnessId("gw-explicit")
                        .build()),
                witnessContract().affectedModule("alpha").affectedModule("beta").build(),
                HarnessActor.agent("coder-agent"));
        try {
            HarnessActor agent = HarnessActor.agent("coder-agent");
            SubmissionRecord submission = submitSimple(gw, agent, "task-explicit", "exec-explicit");
            List<String> modules = new ArrayList<String>(Arrays.asList("beta", "alpha", "beta"));
            AtomicReference<WitnessRequest> captured = new AtomicReference<WitnessRequest>();

            List<GateRunRecord> runs = gw.witnessRerunFrozenGates(
                    "task-explicit", "exec-explicit", submission.getSubmissionId(),
                    CoverageScope.PARTIAL, modules, null,
                    recordingRunner(captured), HarnessActor.system("ci-witness"));

            Assert.assertEquals(CoverageScope.PARTIAL, runs.get(0).getCoverageScope());
            Assert.assertEquals(Arrays.asList("beta", "alpha"), runs.get(0).getCoveredModules());
            Assert.assertEquals(Arrays.asList("beta", "alpha"), captured.get().getCoveredModules());
        } finally {
            gw.close();
        }
    }
}

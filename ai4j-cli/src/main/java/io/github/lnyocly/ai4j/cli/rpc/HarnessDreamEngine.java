package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.ambient.evolve.HarnessRuleProposal;
import io.github.lnyocly.ai4j.ambient.evolve.SkillPatchCandidate;
import io.github.lnyocly.ai4j.ambient.evolve.TrajectoryContrastiveMiner;
import io.github.lnyocly.ai4j.ambient.evolve.TrajectoryRecord;
import io.github.lnyocly.ai4j.ambient.memory.DreamingConsolidator;
import io.github.lnyocly.ai4j.ambient.memory.MemoryProvenanceGate;
import io.github.lnyocly.ai4j.ambient.memory.TrustLevel;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessRule;
import io.github.lnyocly.ai4j.harness.HarnessRuleSpec;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.RuleKind;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Automated Episodic Memory, Nighttime Dream Consolidation ({@link DreamingConsolidator} +
 * {@link MemoryProvenanceGate} + {@link TrajectoryContrastiveMiner}), repository Reality Check,
 * cache-friendly {@code .ai4j/memory/MEMORY.md} projection, and Morning Brief builder.
 */
final class HarnessDreamEngine {

    private static final int MAX_MEMORY_INDEX_LINES = 120;
    private static final Pattern PATH_REF_PATTERN = Pattern.compile(
            "(?:\\.worktrees/[a-zA-Z0-9._\\-/]+|[a-zA-Z0-9._\\-]+(?:/[a-zA-Z0-9._\\-]+)+\\.[a-zA-Z0-9]{1,8})");
    private static final DateTimeFormatter ISO_DAY = DateTimeFormatter.ISO_LOCAL_DATE;

    private final Path workspacePath;
    private final Path memoryDir;
    private final Path episodesFile;
    private final Path trajectoriesFile;
    private final Path dreamStateFile;
    private final Path quarantineFile;
    private final Path memoryIndexFile;

    private final HarnessControlPlaneService controlPlane;
    private final Supplier<AgentModelClient> modelClientSupplier;
    private final MemoryProvenanceGate provenanceGate = new MemoryProvenanceGate();
    private final TrajectoryContrastiveMiner trajectoryMiner = new TrajectoryContrastiveMiner();
    private volatile DualScopeMemoryService dualScopeMemoryService;

    private final Object lock = new Object();
    private long lastDreamAtEpochMs = 0L;
    private int processedEpisodeCount = 0;
    private int processedTrajectoryCount = 0;
    private Map<String, Object> lastConsolidationSummary = null;
    private Map<String, Object> latestMorningBrief = null;
    private final List<Map<String, Object>> proposals = new ArrayList<Map<String, Object>>();
    private final List<Map<String, Object>> quarantinedRecords = new ArrayList<Map<String, Object>>();

    HarnessDreamEngine(Path workspacePath,
                       HarnessControlPlaneService controlPlane,
                       Supplier<AgentModelClient> modelClientSupplier) {
        this.workspacePath = workspacePath.toAbsolutePath().normalize();
        this.memoryDir = this.workspacePath.resolve(".ai4j").resolve("memory");
        this.episodesFile = this.memoryDir.resolve("episodes.jsonl");
        this.trajectoriesFile = this.memoryDir.resolve("trajectories.jsonl");
        this.dreamStateFile = this.memoryDir.resolve("dream-state.json");
        this.quarantineFile = this.memoryDir.resolve("quarantine.json");
        this.memoryIndexFile = this.memoryDir.resolve("MEMORY.md");
        this.controlPlane = controlPlane;
        this.modelClientSupplier = modelClientSupplier;
        loadState();
    }

    Path getMemoryIndexFile() {
        return memoryIndexFile;
    }

    void setDualScopeMemoryService(DualScopeMemoryService dualScopeMemoryService) {
        this.dualScopeMemoryService = dualScopeMemoryService;
    }

    void captureConversationTurn(String role,
                                 String content,
                                 String sessionId,
                                 String taskId,
                                 boolean explicitCorrection) {
        String text = trimToNull(content);
        if (text == null || text.length() < 12) {
            return;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        boolean hasSignal = explicitCorrection
                || "user".equalsIgnoreCase(role) && (
                lower.contains("记住") || lower.contains("以后") || lower.contains("不要")
                        || lower.contains("必须") || lower.contains("偏好") || lower.contains("prefer")
                        || lower.contains("always") || lower.contains("never") || lower.contains("remember")
                        || lower.startsWith("fact:") || lower.startsWith("preference:") || lower.startsWith("config:"));
        if (!hasSignal && text.length() > 1600) {
            text = text.substring(0, 1600);
        }
        TrustLevel trust = "user".equalsIgnoreCase(role) && hasSignal
                ? TrustLevel.OWNER_DIRECT
                : TrustLevel.VERIFIED_TOOL;

        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        if (sessionId != null) {
            meta.put("sessionId", sessionId);
        }
        if ("user".equalsIgnoreCase(role) && hasSignal) {
            meta.put("factKey", "owner-pref-" + shortDigest(text));
        }

        appendEpisode(DreamingConsolidator.EpisodicRecord.builder()
                .episodeId("ep_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12))
                .scopeKey(controlPlane.getScopeKey())
                .taskId(taskId)
                .content(text)
                .sourceKind("chat:" + (role == null ? "turn" : role))
                .sourceId(sessionId)
                .trustLevel(trust)
                .noiseHint(!hasSignal && "assistant".equalsIgnoreCase(role))
                .timestampEpochMs(System.currentTimeMillis())
                .metadata(meta)
                .build());
    }

    void captureExplicitNote(String statement, String subjectKey, String taskId, HarnessActor actor) {
        String text = trimToNull(statement);
        if (text == null) {
            throw new IllegalArgumentException("statement is required");
        }
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        if (trimToNull(subjectKey) != null) {
            meta.put(DreamingConsolidator.META_SUBJECT_KEY, subjectKey.trim());
        }
        TrustLevel trust = actor != null && !actor.isAgent()
                ? TrustLevel.OWNER_DIRECT
                : TrustLevel.VERIFIED_TOOL;
        appendEpisode(DreamingConsolidator.EpisodicRecord.builder()
                .episodeId("ep_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12))
                .scopeKey(controlPlane.getScopeKey())
                .taskId(trimToNull(taskId))
                .content(subjectKey != null && !subjectKey.trim().isEmpty()
                        ? (subjectKey.trim() + ": " + text)
                        : text)
                .sourceKind("memory-note")
                .sourceId(actor == null ? "owner" : actor.getId())
                .trustLevel(trust)
                .timestampEpochMs(System.currentTimeMillis())
                .metadata(meta)
                .build());
    }

    void captureExternalChannelMessage(String endpointId, String senderId, String text, TrustLevel trust) {
        String body = trimToNull(text);
        if (body == null) {
            return;
        }
        TrustLevel effective = trust == null ? TrustLevel.EXTERNAL_UNTRUSTED : trust;
        appendEpisode(DreamingConsolidator.EpisodicRecord.builder()
                .episodeId("ep_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12))
                .scopeKey(controlPlane.getScopeKey())
                .content(body)
                .sourceKind("channel:" + endpointId)
                .sourceId(senderId)
                .trustLevel(effective)
                .timestampEpochMs(System.currentTimeMillis())
                .build());
    }

    void appendEpisode(DreamingConsolidator.EpisodicRecord record) {
        if (record == null || trimToNull(record.getContent()) == null) {
            return;
        }
        try {
            Files.createDirectories(memoryDir);
            String line = CliJson.toJson(record) + "\n";
            synchronized (lock) {
                Files.write(episodesFile, line.getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (IOException ignored) {
        }
    }

    void captureTrajectory(TrajectoryRecord record) {
        if (record == null) {
            return;
        }
        try {
            Files.createDirectories(memoryDir);
            String line = CliJson.toJson(record) + "\n";
            synchronized (lock) {
                Files.write(trajectoriesFile, line.getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (IOException ignored) {
        }
    }

    boolean shouldAutoRunNightDream(Instant now, int minPendingEpisodes, long minIntervalMs) {
        long nowMs = now == null ? System.currentTimeMillis() : now.toEpochMilli();
        synchronized (lock) {
            if (lastDreamAtEpochMs > 0L && (nowMs - lastDreamAtEpochMs) < minIntervalMs) {
                return false;
            }
            int totalEp = countLinesLocked(episodesFile);
            int totalTr = countLinesLocked(trajectoriesFile);
            int pendingEp = Math.max(0, totalEp - processedEpisodeCount);
            int pendingTr = Math.max(0, totalTr - processedTrajectoryCount);
            return pendingEp >= minPendingEpisodes || pendingTr >= 2;
        }
    }

    Map<String, Object> runDreamCycle(boolean manual,
                                      Instant now,
                                      ProactiveSentinelBridge sentinelBridge) {
        Instant effectiveNow = now == null ? Instant.now() : now;
        long nowMs = effectiveNow.toEpochMilli();

        List<DreamingConsolidator.EpisodicRecord> allEpisodes;
        List<DreamingConsolidator.EpisodicRecord> pendingEpisodes;
        List<TrajectoryRecord> allTrajectories;
        List<TrajectoryRecord> pendingTrajectories;

        synchronized (lock) {
            allEpisodes = readJsonLinesLocked(episodesFile, DreamingConsolidator.EpisodicRecord.class);
            int epStart = Math.min(processedEpisodeCount, allEpisodes.size());
            pendingEpisodes = new ArrayList<DreamingConsolidator.EpisodicRecord>(
                    allEpisodes.subList(epStart, allEpisodes.size()));

            allTrajectories = readJsonLinesLocked(trajectoriesFile, TrajectoryRecord.class);
            int trStart = Math.min(processedTrajectoryCount, allTrajectories.size());
            pendingTrajectories = new ArrayList<TrajectoryRecord>(
                    allTrajectories.subList(trStart, allTrajectories.size()));
        }

        // 1. Repository Reality Check: invalidate existing facts referencing deleted paths/worktrees
        int realityInvalidated = runRealityCheck();

        // 2. Build hybrid FactExtractor (LLM when available + deterministic heuristic fallback)
        final AgentModelClient liveClient = safeModelClient();
        DreamingConsolidator.FactExtractor heuristic = new DreamingConsolidator.HeuristicFactExtractor();
        DreamingConsolidator.FactExtractor extractor = new DreamingConsolidator.FactExtractor() {
            @Override
            public List<DreamingConsolidator.FactCandidate> extract(
                    String scopeKey,
                    List<DreamingConsolidator.EpisodicRecord> retainedEpisodes) {
                List<DreamingConsolidator.FactCandidate> base = heuristic.extract(scopeKey, retainedEpisodes);
                if (liveClient == null || retainedEpisodes == null || retainedEpisodes.isEmpty()) {
                    return base;
                }
                List<DreamingConsolidator.FactCandidate> llmExtracted =
                        extractFactsWithLlm(liveClient, effectiveNow, retainedEpisodes);
                if (llmExtracted.isEmpty()) {
                    return base;
                }
                Map<String, DreamingConsolidator.FactCandidate> merged =
                        new LinkedHashMap<String, DreamingConsolidator.FactCandidate>();
                for (DreamingConsolidator.FactCandidate c : base) {
                    if (c != null && c.getStatement() != null) {
                        merged.put(c.getStatement(), c);
                    }
                }
                for (DreamingConsolidator.FactCandidate c : llmExtracted) {
                    if (c != null && c.getStatement() != null) {
                        merged.put(c.getStatement(), c);
                    }
                }
                return new ArrayList<DreamingConsolidator.FactCandidate>(merged.values());
            }
        };

        DreamingConsolidator consolidator = new DreamingConsolidator(
                provenanceGate,
                extractor,
                new DreamingConsolidator.DefaultConflictDetector());
        DreamingConsolidator.ConsolidationReport report = consolidator.consolidate(
                controlPlane.getScopeKey(),
                pendingEpisodes,
                controlPlane.getGateway(),
                HarnessActor.system("night-dream"));

        // 3. Collect newly quarantined items from ProvenanceGate for audit visibility
        List<Map<String, Object>> newQuarantined = new ArrayList<Map<String, Object>>();
        for (MemoryProvenanceGate.QuarantinedReference qr : provenanceGate.listQuarantinedReferences(controlPlane.getScopeKey())) {
            Map<String, Object> qMap = new LinkedHashMap<String, Object>();
            qMap.put("quarantineId", qr.getQuarantineId());
            qMap.put("reason", qr.getReason());
            if (qr.getObservation() != null) {
                qMap.put("sourceKind", qr.getObservation().getSourceKind());
                qMap.put("sourceId", qr.getObservation().getSourceId());
                qMap.put("statement", truncate(qr.getObservation().getStatement(), 240));
                qMap.put("observedAtEpochMs", Long.valueOf(qr.getObservation().getObservedAtEpochMs()));
            }
            newQuarantined.add(qMap);
        }

        // 4. Mine trajectories with TrajectoryContrastiveMiner -> L1/L2 Proposals
        TrajectoryContrastiveMiner.MiningReport mining = trajectoryMiner.mine(
                controlPlane.getScopeKey(),
                allTrajectories,
                "dream-v1");

        List<Map<String, Object>> addedProposals = new ArrayList<Map<String, Object>>();
        synchronized (lock) {
            Set<String> existingDigests = new LinkedHashSet<String>();
            for (Map<String, Object> p : proposals) {
                if (p.get("digest") != null) {
                    existingDigests.add(String.valueOf(p.get("digest")));
                }
            }
            if (mining != null && mining.getRuleProposals() != null) {
                for (HarnessRuleProposal rp : mining.getRuleProposals()) {
                    if (rp == null || !existingDigests.add(rp.getDigest())) {
                        continue;
                    }
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("proposalId", rp.getCandidateId());
                    row.put("tier", "L1_HARNESS_RULE");
                    row.put("digest", rp.getDigest());
                    row.put("status", "PROPOSED");
                    row.put("title", rp.getRuleSpec() != null && rp.getRuleSpec().getKind() != null
                            ? rp.getRuleSpec().getKind().name() + ": " + rp.getRuleSpec().getPayload()
                            : "Learned Rule Proposal");
                    row.put("rationale", rp.getRationale());
                    if (rp.getRuleSpec() != null) {
                        row.put("ruleKind", rp.getRuleSpec().getKind() == null ? null : rp.getRuleSpec().getKind().name());
                        row.put("rulePayload", rp.getRuleSpec().getPayload());
                        row.put("preset", rp.getRuleSpec().getPreset());
                    }
                    row.put("createdAtEpochMs", Long.valueOf(nowMs));
                    proposals.add(0, row);
                    addedProposals.add(row);
                }
            }
            if (mining != null && mining.getSkillPatches() != null) {
                for (SkillPatchCandidate sp : mining.getSkillPatches()) {
                    if (sp == null || !existingDigests.add(sp.getDigest())) {
                        continue;
                    }
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("proposalId", sp.getCandidateId());
                    row.put("tier", "L2_SKILL_PATCH");
                    row.put("digest", sp.getDigest());
                    row.put("status", "PROPOSED");
                    row.put("title", "Skill Patch: " + sp.getSkillName());
                    row.put("rationale", sp.getPatchSummary());
                    row.put("skillName", sp.getSkillName());
                    row.put("markdownContent", sp.getMarkdownContent());
                    row.put("createdAtEpochMs", Long.valueOf(nowMs));
                    proposals.add(0, row);
                    addedProposals.add(row);
                }
            }
            while (proposals.size() > 30) {
                proposals.remove(proposals.size() - 1);
            }

            quarantinedRecords.clear();
            quarantinedRecords.addAll(newQuarantined);

            processedEpisodeCount = allEpisodes.size();
            processedTrajectoryCount = allTrajectories.size();
            lastDreamAtEpochMs = nowMs;

            Map<String, Object> summary = new LinkedHashMap<String, Object>();
            summary.put("atEpochMs", Long.valueOf(nowMs));
            summary.put("manual", Boolean.valueOf(manual));
            summary.put("totalEpisodesProcessed", Integer.valueOf(pendingEpisodes.size()));
            summary.put("prunedNoiseCount", Integer.valueOf(report.getPrunedNoiseCount()));
            summary.put("recordedFactCount", Integer.valueOf(report.getRecordedFactIds().size()));
            summary.put("invalidatedFactCount", Integer.valueOf(report.getInvalidatedFactIds().size() + realityInvalidated));
            summary.put("realityInvalidatedCount", Integer.valueOf(realityInvalidated));
            summary.put("quarantinedCount", Integer.valueOf(report.getQuarantinedIds().size()));
            summary.put("trajectoriesMined", Integer.valueOf(pendingTrajectories.size()));
            summary.put("newProposalsCount", Integer.valueOf(addedProposals.size()));
            summary.put("usedLlmExtractor", Boolean.valueOf(liveClient != null));
            this.lastConsolidationSummary = summary;
        }

        // 5. Project MEMORY.md index, consolidate dual-scope categorized memories & generate Morning Brief
        projectMemoryMarkdown(effectiveNow);
        Map<String, Object> dualScopeConsolidation = null;
        DualScopeMemoryService dualScope = this.dualScopeMemoryService;
        if (dualScope != null) {
            dualScopeConsolidation = dualScope.consolidateAndRebuild();
            synchronized (lock) {
                if (this.lastConsolidationSummary != null) {
                    this.lastConsolidationSummary.put("dualScopeMemory", dualScopeConsolidation);
                }
            }
        }
        Map<String, Object> brief = generateMorningBrief(effectiveNow, sentinelBridge, false);

        saveStateLocked();
        controlPlane.notifyExternalStateChanged();

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("consolidation", lastConsolidationSummary);
        if (dualScopeConsolidation != null) {
            out.put("dualScopeMemory", dualScopeConsolidation);
        }
        out.put("morningBrief", brief);
        out.put("memoryIndexPath", workspacePath.relativize(memoryIndexFile).toString().replace('\\', '/'));
        return out;
    }

    Map<String, Object> adoptProposal(String proposalId, HarnessActor actor) {
        String id = trimToNull(proposalId);
        if (id == null) {
            throw new IllegalArgumentException("proposalId is required");
        }
        HarnessActor effectiveActor = actor == null ? HarnessActor.human("owner") : actor;
        if (effectiveActor.isAgent()) {
            throw new IllegalArgumentException("Adopting a Dream proposal requires a non-Agent owner.");
        }
        Map<String, Object> target = null;
        synchronized (lock) {
            for (Map<String, Object> p : proposals) {
                if (id.equals(p.get("proposalId"))) {
                    target = p;
                    break;
                }
            }
        }
        if (target == null) {
            throw new IllegalArgumentException("Dream proposal not found: " + id);
        }
        String tier = String.valueOf(target.get("tier"));
        if ("L1_HARNESS_RULE".equals(tier)) {
            HarnessCommandGateway gw = controlPlane.getGateway();
            DecisionRecord dec = gw.proposeDecision(HarnessDecisionSpec.builder()
                    .scopeKey(controlPlane.getScopeKey())
                    .question("Adopt Dream L1 Rule: " + target.get("title"))
                    .chosenOption("Promote learned rule")
                    .rationale(String.valueOf(target.get("rationale")))
                    .build(), effectiveActor);
            gw.resolveDecision(dec.getDecisionId(), DecisionStatus.ACCEPTED,
                    "Adopted from Dream proposal " + id, effectiveActor);
            RuleKind rk = RuleKind.valueOf(String.valueOf(target.get("ruleKind")));
            HarnessRule rule = gw.promoteLesson(dec.getDecisionId(), HarnessRuleSpec.builder()
                    .kind(rk)
                    .payload(String.valueOf(target.get("rulePayload")))
                    .preset(target.get("preset") == null ? null : String.valueOf(target.get("preset")))
                    .build(), effectiveActor);
            synchronized (lock) {
                target.put("status", "PROMOTED");
                target.put("promotedRuleId", rule.getRuleId());
                target.put("decisionId", dec.getDecisionId());
                target.put("resolvedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
            }
        } else {
            // L2 Skill patch -> persist under .ai4j/memory/skill-patch-<name>.md
            String skillName = trimToNull(String.valueOf(target.get("skillName")));
            if (skillName == null) skillName = id;
            String safeName = skillName.replaceAll("[^a-zA-Z0-9._-]+", "-");
            Path patchFile = memoryDir.resolve("skill-patch-" + safeName + ".md");
            try {
                Files.createDirectories(memoryDir);
                Files.write(patchFile, String.valueOf(target.get("markdownContent")).getBytes(StandardCharsets.UTF_8));
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to write skill patch file: " + ex.getMessage(), ex);
            }
            synchronized (lock) {
                target.put("status", "PROMOTED");
                target.put("patchPath", workspacePath.relativize(patchFile).toString().replace('\\', '/'));
                target.put("resolvedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
            }
        }
        projectMemoryMarkdown(Instant.now());
        synchronized (lock) {
            if (latestMorningBrief != null) {
                refreshBriefProposalsLocked();
            }
            saveStateLocked();
        }
        controlPlane.notifyExternalStateChanged();
        return Collections.<String, Object>singletonMap("proposal", new LinkedHashMap<String, Object>(target));
    }

    Map<String, Object> dismissProposal(String proposalId) {
        String id = trimToNull(proposalId);
        if (id == null) {
            throw new IllegalArgumentException("proposalId is required");
        }
        synchronized (lock) {
            for (Map<String, Object> p : proposals) {
                if (id.equals(p.get("proposalId"))) {
                    p.put("status", "DISMISSED");
                    p.put("resolvedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
                    if (latestMorningBrief != null) {
                        refreshBriefProposalsLocked();
                    }
                    saveStateLocked();
                    controlPlane.notifyExternalStateChanged();
                    return Collections.<String, Object>singletonMap("proposal", new LinkedHashMap<String, Object>(p));
                }
            }
        }
        throw new IllegalArgumentException("Dream proposal not found: " + id);
    }

    Map<String, Object> generateMorningBrief(Instant now,
                                             ProactiveSentinelBridge sentinelBridge,
                                             boolean markDelivered) {
        Instant effectiveNow = now == null ? Instant.now() : now;
        long nowMs = effectiveNow.toEpochMilli();
        HarnessState state = controlPlane.getGateway().getState();
        String today = LocalDate.now(ZoneId.systemDefault()).format(ISO_DAY);

        List<String> validFacts = new ArrayList<String>();
        int invalidatedCount = 0;
        if (state != null && state.getFacts() != null) {
            for (FactRecord f : state.getFacts().values()) {
                if (f == null) continue;
                if (f.isValid()) {
                    validFacts.add(truncate(f.getStatement(), 120));
                } else {
                    invalidatedCount++;
                }
            }
        }
        int inReviewTasks = 0;
        int blockedTasks = 0;
        if (state != null && state.getTasks() != null) {
            for (TaskRecord t : state.getTasks().values()) {
                if (t == null) continue;
                if (t.getStatus() == TaskStatus.IN_REVIEW) inReviewTasks++;
                if (t.getStatus() == TaskStatus.BLOCKED) blockedTasks++;
            }
        }
        List<String> readyWorktrees = sentinelBridge == null
                ? Collections.<String>emptyList()
                : sentinelBridge.listActiveWorktreeBranches();
        Map<String, Object> sentinelSnap = sentinelBridge == null
                ? Collections.<String, Object>emptyMap()
                : sentinelBridge.statusSnapshot();
        List<Map<String, Object>> pendingDigests = sentinelBridge == null
                ? Collections.<Map<String, Object>>emptyList()
                : sentinelBridge.peekPendingDigests();

        Map<String, Object> brief = new LinkedHashMap<String, Object>();
        brief.put("briefId", "brief_" + today + "_" + (nowMs % 100000L));
        brief.put("date", today);
        brief.put("generatedAtEpochMs", Long.valueOf(nowMs));
        brief.put("delivered", Boolean.valueOf(markDelivered));
        brief.put("activeFactsCount", Integer.valueOf(validFacts.size()));
        brief.put("invalidatedFactsCount", Integer.valueOf(invalidatedCount));
        brief.put("inReviewTasks", Integer.valueOf(inReviewTasks));
        brief.put("blockedTasks", Integer.valueOf(blockedTasks));
        brief.put("readyWorktrees", readyWorktrees);
        brief.put("sentinelBackend", sentinelSnap.get("backendUsed"));
        brief.put("sentinelTotalTicks", sentinelSnap.get("totalTicks"));
        brief.put("sentinelFilterRatio", sentinelSnap.get("filterRatio"));
        brief.put("digestSignals", pendingDigests);
        if (lastConsolidationSummary != null) {
            brief.put("consolidation", new LinkedHashMap<String, Object>(lastConsolidationSummary));
        }
        synchronized (lock) {
            refreshBriefProposalsInto(brief);
            this.latestMorningBrief = brief;
            saveStateLocked();
        }
        return brief;
    }

    String buildMorningBriefText(Map<String, Object> brief) {
        if (brief == null) {
            return "[AI4J Morning Brief] No data yet.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("[AI4J 7x24 Morning Brief · ").append(brief.get("date")).append("]\n");
        Object totalTicks = brief.get("sentinelTotalTicks");
        Object ratioObj = brief.get("sentinelFilterRatio");
        if (totalTicks instanceof Number && ((Number) totalTicks).longValue() > 0L) {
            int pct = ratioObj instanceof Number ? (int) Math.round(((Number) ratioObj).doubleValue() * 100.0d) : 0;
            sb.append("- Sentinel: ").append(totalTicks).append(" polls evaluated (")
                    .append(pct).append("% zero/noise filtered via ")
                    .append(brief.get("sentinelBackend")).append(")\n");
        }
        sb.append("- Auto-Memory: ").append(brief.get("activeFactsCount")).append(" verified facts in MEMORY.md");
        Object inv = brief.get("invalidatedFactsCount");
        if (inv instanceof Number && ((Number) inv).intValue() > 0) {
            sb.append(" (").append(inv).append(" superseded/stale invalidated)");
        }
        sb.append("\n");
        @SuppressWarnings("unchecked")
        List<String> wts = brief.get("readyWorktrees") instanceof List
                ? (List<String>) brief.get("readyWorktrees")
                : Collections.<String>emptyList();
        if (!wts.isEmpty()) {
            sb.append("- Isolated Worktrees awaiting merge: ").append(String.join(", ", wts)).append("\n");
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> props = brief.get("pendingProposals") instanceof List
                ? (List<Map<String, Object>>) brief.get("pendingProposals")
                : Collections.<Map<String, Object>>emptyList();
        if (!props.isEmpty()) {
            sb.append("- Dream Proposals pending review (").append(props.size()).append("):\n");
            for (int i = 0; i < Math.min(3, props.size()); i++) {
                sb.append("  * [").append(props.get(i).get("tier")).append("] ")
                        .append(props.get(i).get("title")).append("\n");
            }
        }
        sb.append("- Queue: blocked=").append(brief.get("blockedTasks"))
                .append(", inReview=").append(brief.get("inReviewTasks"));
        return sb.toString().trim();
    }

    Map<String, Object> statusSnapshot() {
        synchronized (lock) {
            int totalEp = countLinesLocked(episodesFile);
            int totalTr = countLinesLocked(trajectoriesFile);
            int pendingProp = 0;
            for (Map<String, Object> p : proposals) {
                if ("PROPOSED".equals(p.get("status"))) {
                    pendingProp++;
                }
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("lastDreamAtEpochMs", Long.valueOf(lastDreamAtEpochMs));
            out.put("totalEpisodes", Integer.valueOf(totalEp));
            out.put("pendingEpisodes", Integer.valueOf(Math.max(0, totalEp - processedEpisodeCount)));
            out.put("totalTrajectories", Integer.valueOf(totalTr));
            out.put("quarantinedCount", Integer.valueOf(quarantinedRecords.size()));
            out.put("pendingProposalCount", Integer.valueOf(pendingProp));
            out.put("proposals", new ArrayList<Map<String, Object>>(proposals));
            out.put("lastConsolidation", lastConsolidationSummary);
            out.put("morningBrief", latestMorningBrief);
            out.put("memoryIndexExists", Boolean.valueOf(Files.isRegularFile(memoryIndexFile)));
            out.put("memoryIndexPath", workspacePath.relativize(memoryIndexFile).toString().replace('\\', '/'));
            return out;
        }
    }

    String buildWarmupMemoryExcerpt(int maxChars) {
        StringBuilder combined = new StringBuilder();
        if (Files.isRegularFile(memoryIndexFile)) {
            try {
                String raw = new String(Files.readAllBytes(memoryIndexFile), StandardCharsets.UTF_8).trim();
                if (!raw.isEmpty()) {
                    combined.append(raw);
                }
            } catch (IOException ignored) {
            }
        }
        DualScopeMemoryService dualScope = this.dualScopeMemoryService;
        if (dualScope != null) {
            String dualExcerpt = dualScope.buildSessionContextExcerpt(maxChars);
            if (dualExcerpt != null && !dualExcerpt.trim().isEmpty()) {
                if (combined.length() > 0) {
                    combined.append("\n\n");
                }
                combined.append(dualExcerpt.trim());
            }
        }
        String result = combined.toString().trim();
        if (result.isEmpty()) {
            return null;
        }
        return result.length() <= maxChars ? result : result.substring(0, maxChars) + "\n...";
    }

    private void projectMemoryMarkdown(Instant now) {
        HarnessState state = controlPlane.getGateway().getState();
        String today = now.atZone(ZoneId.systemDefault()).toLocalDate().format(ISO_DAY);
        List<String> lines = new ArrayList<String>();
        lines.add("# AI4J Workspace Auto-Memory Index");
        lines.add("");
        lines.add("- Updated: " + today);
        lines.add("- Scope: `" + controlPlane.getScopeKey() + "`");

        List<FactRecord> validFacts = new ArrayList<FactRecord>();
        if (state != null && state.getFacts() != null) {
            for (FactRecord f : state.getFacts().values()) {
                if (f != null && f.isValid() && trimToNull(f.getStatement()) != null) {
                    validFacts.add(f);
                }
            }
        }
        if (!validFacts.isEmpty()) {
            lines.add("");
            lines.add("## Verified Durable Facts (" + validFacts.size() + ")");
            int start = Math.max(0, validFacts.size() - 40);
            for (int i = validFacts.size() - 1; i >= start && lines.size() < MAX_MEMORY_INDEX_LINES - 25; i--) {
                FactRecord f = validFacts.get(i);
                String day = f.getCreatedAtEpochMs() > 0L
                        ? Instant.ofEpochMilli(f.getCreatedAtEpochMs()).atZone(ZoneId.systemDefault()).toLocalDate().format(ISO_DAY)
                        : today;
                lines.add("- [" + day + "] " + truncate(f.getStatement().replace('\n', ' '), 180));
            }
        }

        List<HarnessRule> activeRules = new ArrayList<HarnessRule>();
        if (state != null && state.getLearnedRules() != null) {
            for (HarnessRule r : state.getLearnedRules().values()) {
                if (r != null && r.isEnabled()) {
                    activeRules.add(r);
                }
            }
        }
        if (!activeRules.isEmpty() && lines.size() < MAX_MEMORY_INDEX_LINES - 10) {
            lines.add("");
            lines.add("## Promoted Learned Rules (" + activeRules.size() + ")");
            for (HarnessRule r : activeRules) {
                if (lines.size() >= MAX_MEMORY_INDEX_LINES - 2) break;
                lines.add("- `" + r.getKind() + "`: " + r.getPayload());
            }
        }

        try {
            Files.createDirectories(memoryDir);
            Files.write(memoryIndexFile, String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private int runRealityCheck() {
        HarnessCommandGateway gw = controlPlane.getGateway();
        List<FactRecord> facts = gw.listFactsInScope(controlPlane.getScopeKey());
        int invalidated = 0;
        for (FactRecord f : facts) {
            if (f == null || !f.isValid() || f.getStatement() == null) {
                continue;
            }
            Matcher m = PATH_REF_PATTERN.matcher(f.getStatement());
            while (m.find()) {
                String rel = m.group();
                // Verify workspace-relative file/worktree refs only if parent root exists
                if (rel.startsWith(".worktrees/") || rel.startsWith("ai4j-") || rel.startsWith("src/")) {
                    Path candidate = workspacePath.resolve(rel).normalize();
                    if (candidate.startsWith(workspacePath) && !Files.exists(candidate)) {
                        try {
                            gw.invalidateFact(
                                    f.getFactId(),
                                    "Nighttime Dream Reality Check: referenced path no longer exists (" + rel + ")",
                                    HarnessActor.system("night-dream"));
                            invalidated++;
                        } catch (RuntimeException ignored) {
                        }
                        break;
                    }
                }
            }
        }
        return invalidated;
    }

    private List<DreamingConsolidator.FactCandidate> extractFactsWithLlm(
            AgentModelClient client,
            Instant now,
            List<DreamingConsolidator.EpisodicRecord> episodes) {
        StringBuilder corpus = new StringBuilder();
        for (int i = 0; i < Math.min(20, episodes.size()); i++) {
            DreamingConsolidator.EpisodicRecord ep = episodes.get(i);
            if (ep == null || ep.getTrustLevel() == TrustLevel.EXTERNAL_UNTRUSTED) {
                continue;
            }
            corpus.append("- [").append(ep.getTrustLevel()).append("][ep=").append(ep.getEpisodeId()).append("] ")
                    .append(truncate(ep.getContent(), 260)).append('\n');
        }
        if (corpus.length() == 0) {
            return Collections.emptyList();
        }
        String today = now.atZone(ZoneId.systemDefault()).toLocalDate().format(ISO_DAY);
        try {
            Map<String, Object> msg = new LinkedHashMap<String, Object>();
            msg.put("role", "user");
            msg.put("content", "Current date is " + today + ". Extract ONLY durable technical facts, architectural "
                    + "decisions, or explicit owner preferences from these episodes. Convert relative dates into absolute "
                    + "YYYY-MM-DD dates. Return strict JSON array `[{\"subjectKey\":\"...\",\"statement\":\"...\",\"episodeId\":\"...\"}]` "
                    + "or `[]` if nothing durable:\n" + corpus);
            AgentModelResult res = client.create(AgentPrompt.builder()
                    .instructions("Extract durable engineering/user facts as strict JSON array only.")
                    .items(Collections.<Object>singletonList(msg))
                    .temperature(Double.valueOf(0.0d))
                    .maxOutputTokens(Integer.valueOf(500))
                    .stream(Boolean.FALSE)
                    .build());
            String text = res == null ? null : trimToNull(res.getOutputText());
            if (text == null) {
                return Collections.emptyList();
            }
            int start = text.indexOf('[');
            int end = text.lastIndexOf(']');
            if (start < 0 || end <= start) {
                return Collections.emptyList();
            }
            JsonNode arr = HarnessJson.fromJson(text.substring(start, end + 1), JsonNode.class);
            if (arr == null || !arr.isArray()) {
                return Collections.emptyList();
            }
            Map<String, DreamingConsolidator.EpisodicRecord> byId =
                    new LinkedHashMap<String, DreamingConsolidator.EpisodicRecord>();
            for (DreamingConsolidator.EpisodicRecord ep : episodes) {
                if (ep != null && ep.getEpisodeId() != null) {
                    byId.put(ep.getEpisodeId(), ep);
                }
            }
            List<DreamingConsolidator.FactCandidate> out = new ArrayList<DreamingConsolidator.FactCandidate>();
            for (JsonNode n : arr) {
                if (n == null || !n.isObject()) continue;
                String stmt = trimToNull(n.path("statement").asText(null));
                if (stmt == null) continue;
                String epId = trimToNull(n.path("episodeId").asText(null));
                DreamingConsolidator.EpisodicRecord src = epId == null ? null : byId.get(epId);
                out.add(DreamingConsolidator.FactCandidate.builder()
                        .candidateId("llm_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10))
                        .sourceEpisodeId(epId)
                        .taskId(src == null ? null : src.getTaskId())
                        .subjectKey(trimToNull(n.path("subjectKey").asText(null)))
                        .statement(stmt)
                        .trustLevel(src != null && src.getTrustLevel() != null
                                ? src.getTrustLevel() : TrustLevel.VERIFIED_TOOL)
                        .sourceKind("dream-llm")
                        .confidence("high")
                        .observedAtEpochMs(now.toEpochMilli())
                        .build());
            }
            return out;
        } catch (Exception ex) {
            return Collections.emptyList();
        }
    }

    private void refreshBriefProposalsLocked() {
        if (latestMorningBrief != null) {
            refreshBriefProposalsInto(latestMorningBrief);
        }
    }

    private void refreshBriefProposalsInto(Map<String, Object> brief) {
        List<Map<String, Object>> pending = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> p : proposals) {
            if ("PROPOSED".equals(p.get("status"))) {
                pending.add(new LinkedHashMap<String, Object>(p));
            }
        }
        brief.put("pendingProposals", pending);
    }

    private AgentModelClient safeModelClient() {
        try {
            return modelClientSupplier == null ? null : modelClientSupplier.get();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private void loadState() {
        if (!Files.isRegularFile(dreamStateFile)) {
            return;
        }
        try {
            String raw = new String(Files.readAllBytes(dreamStateFile), StandardCharsets.UTF_8);
            ObjectNode root = CliJson.parseObject(raw);
            if (root == null) return;
            this.lastDreamAtEpochMs = root.path("lastDreamAtEpochMs").asLong(0L);
            this.processedEpisodeCount = root.path("processedEpisodeCount").asInt(0);
            this.processedTrajectoryCount = root.path("processedTrajectoryCount").asInt(0);
            if (root.has("lastConsolidation") && root.get("lastConsolidation").isObject()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> m = HarnessJson.convert(root.get("lastConsolidation"), LinkedHashMap.class);
                this.lastConsolidationSummary = m;
            }
            if (root.has("morningBrief") && root.get("morningBrief").isObject()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> b = HarnessJson.convert(root.get("morningBrief"), LinkedHashMap.class);
                this.latestMorningBrief = b;
            }
            if (root.has("proposals") && root.get("proposals").isArray()) {
                proposals.clear();
                for (JsonNode n : root.get("proposals")) {
                    if (n != null && n.isObject()) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> p = HarnessJson.convert(n, LinkedHashMap.class);
                        if (p != null) proposals.add(p);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void saveStateLocked() {
        try {
            Files.createDirectories(memoryDir);
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("lastDreamAtEpochMs", Long.valueOf(lastDreamAtEpochMs));
            root.put("processedEpisodeCount", Integer.valueOf(processedEpisodeCount));
            root.put("processedTrajectoryCount", Integer.valueOf(processedTrajectoryCount));
            root.put("lastConsolidation", lastConsolidationSummary);
            root.put("morningBrief", latestMorningBrief);
            root.put("proposals", proposals);
            Files.write(dreamStateFile, CliJson.toPrettyJson(root).getBytes(StandardCharsets.UTF_8));
            Files.write(quarantineFile, CliJson.toPrettyJson(quarantinedRecords).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private static int countLinesLocked(Path file) {
        if (!Files.isRegularFile(file)) return 0;
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8).size();
        } catch (IOException ex) {
            return 0;
        }
    }

    private static <T> List<T> readJsonLinesLocked(Path file, Class<T> clazz) {
        if (!Files.isRegularFile(file)) {
            return Collections.emptyList();
        }
        List<T> list = new ArrayList<T>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String trimmed = trimToNull(line);
                if (trimmed == null) continue;
                try {
                    T item = HarnessJson.fromJson(trimmed, clazz);
                    if (item != null) {
                        list.add(item);
                    }
                } catch (RuntimeException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
        return list;
    }

    private static String shortDigest(String s) {
        int h = s == null ? 0 : s.hashCode();
        return Integer.toHexString(h & 0x7fffffff);
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}

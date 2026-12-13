package io.github.lnyocly.ai4j.harness.docsync;

import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessRule;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.RuleKind;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.WorkStatus;
import io.github.lnyocly.ai4j.harness.audit.DeliveryCertificateRecord;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Open-source public-safe per-ID Git ledger synchronizer (D12).
 * <p>
 * Exports ONLY strictly whitelisted per-ID files:
 * {@code decisions/dec_<id>.md}, {@code rules/rule_<id>.md},
 * {@code facts/fact_<id>.md}, {@code works/work_<id>/summary.md},
 * {@code certificates/cert_<id>.json}.
 * Never exports leases, sessions, heartbeats, waits, escalations, fleet nodes,
 * delegated tokens, or runtime credentials.
 */
public class PublicLedgerSyncService {

    public enum PublicSyncMode {
        PRIVATE_LOCAL_ONLY,
        PUBLIC_EXPORT_REDACT,
        PUBLIC_EXPORT_STRICT_REJECT
    }

    private final HarnessIncrementalStore incrementalStore;
    private final DocSyncGuard guard;

    public PublicLedgerSyncService(HarnessCommandGateway gateway) {
        this(gateway == null ? null : gateway.incrementalStore(), new DocSyncGuard());
    }

    public PublicLedgerSyncService(HarnessCommandGateway gateway, DocSyncGuard guard) {
        this(gateway == null ? null : gateway.incrementalStore(), guard);
    }

    public PublicLedgerSyncService(HarnessIncrementalStore incrementalStore, DocSyncGuard guard) {
        if (incrementalStore == null) {
            throw new IllegalArgumentException("incrementalStore must not be null");
        }
        this.incrementalStore = incrementalStore;
        this.guard = guard == null ? new DocSyncGuard() : guard;
    }

    public DocSyncGuard getGuard() {
        return guard;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PublicExportResult {
        private PublicSyncMode mode;
        private String scopeKey;
        private boolean pausedByGitLock;
        private int exportedCount;
        private int redactedCount;

        @Builder.Default
        private List<String> exportedFiles = new ArrayList<String>();

        @Builder.Default
        private List<String> redactionFindings = new ArrayList<String>();
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PublicImportResult {
        private boolean pausedByGitLock;
        private int importedCount;
        private int updatedCount;
        private int unchangedCount;
        private int skippedNonWhitelistedCount;

        @Builder.Default
        private List<String> importedEntityRefs = new ArrayList<String>();
    }

    public PublicExportResult exportToPublicDir(Path publicDir, String scopeKey) throws IOException {
        return exportToPublicDir(publicDir, scopeKey, PublicSyncMode.PUBLIC_EXPORT_REDACT);
    }

    public PublicExportResult exportToPublicDir(final Path publicDir,
                                                final String scopeKey,
                                                final PublicSyncMode mode) throws IOException {
        if (publicDir == null) {
            throw new IllegalArgumentException("publicDir must not be null");
        }
        final PublicSyncMode effectiveMode = mode == null ? PublicSyncMode.PUBLIC_EXPORT_REDACT : mode;
        final String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        if (effectiveMode == PublicSyncMode.PRIVATE_LOCAL_ONLY) {
            return PublicExportResult.builder()
                    .mode(effectiveMode)
                    .scopeKey(normalizedScope)
                    .pausedByGitLock(false)
                    .exportedCount(0)
                    .build();
        }
        if (guard.isGitLocked(publicDir)) {
            return PublicExportResult.builder()
                    .mode(effectiveMode)
                    .scopeKey(normalizedScope)
                    .pausedByGitLock(true)
                    .exportedCount(0)
                    .build();
        }
        final boolean strictReject = effectiveMode == PublicSyncMode.PUBLIC_EXPORT_STRICT_REJECT;
        final Map<String, String> renderedFiles = collectWhitelistedExports(normalizedScope);

        List<String> exportedFiles = new ArrayList<String>();
        List<String> allFindings = new ArrayList<String>();
        int redactedCount = 0;

        List<String> sortedPaths = new ArrayList<String>(renderedFiles.keySet());
        Collections.sort(sortedPaths);
        for (String relPath : sortedPaths) {
            if (!PublicLedgerSanitizer.isWhitelistedPublicPath(relPath)) {
                throw new IllegalStateException("Refusing to export non-whitelisted path: " + relPath);
            }
            String raw = renderedFiles.get(relPath);
            PublicLedgerSanitizer.SanitizeResult sanitized = PublicLedgerSanitizer.sanitize(raw, strictReject);
            if (sanitized.isModified()) {
                redactedCount++;
            }
            if (sanitized.getFindings() != null && !sanitized.getFindings().isEmpty()) {
                allFindings.addAll(sanitized.getFindings());
            }
            Path outFile = resolveSafe(publicDir, relPath);
            writeUtf8(outFile, sanitized.getSanitizedText());
            guard.recordMaterializedWrite(outFile, sanitized.getSanitizedText());
            exportedFiles.add(relPath);
        }

        return PublicExportResult.builder()
                .mode(effectiveMode)
                .scopeKey(normalizedScope)
                .pausedByGitLock(false)
                .exportedCount(exportedFiles.size())
                .redactedCount(redactedCount)
                .exportedFiles(exportedFiles)
                .redactionFindings(allFindings)
                .build();
    }

    /** Idempotently imports whitelisted per-ID public ledger files into the local store. */
    public PublicImportResult importIntoStore(final Path publicDir, final HarnessActor actor) throws IOException {
        return importIntoStore(publicDir, actor, null);
    }

    /**
     * Idempotently imports whitelisted per-ID public ledger files into the local store,
     * mapping omitted or redacted scopes on fresh inserts to {@code targetScopeKey} (or {@code null}
     * for workspace-global visibility when {@code targetScopeKey} is blank).
     */
    public PublicImportResult importIntoStore(final Path publicDir,
                                              final HarnessActor actor,
                                              final String targetScopeKey) throws IOException {
        if (publicDir == null) {
            throw new IllegalArgumentException("publicDir must not be null");
        }
        if (guard.isGitLocked(publicDir)) {
            return PublicImportResult.builder().pausedByGitLock(true).build();
        }
        if (!Files.isDirectory(publicDir)) {
            return PublicImportResult.builder().pausedByGitLock(false).build();
        }
        final Path root = publicDir.toAbsolutePath().normalize();
        final String fallbackScopeKey = HarnessSupport.normalizeScope(targetScopeKey);
        final List<Path> candidateFiles = new ArrayList<Path>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                Path name = dir.getFileName();
                if (!dir.equals(root) && name != null && ".git".equals(name.toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                candidateFiles.add(file);
                return FileVisitResult.CONTINUE;
            }
        });
        Collections.sort(candidateFiles);

        final HarnessActor effectiveActor = actor == null
                ? HarnessActor.system("public-sync")
                : HarnessSupport.copyActor(actor);
        final int[] counters = new int[4];
        final List<String> importedRefs = new ArrayList<String>();

        incrementalStore.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
            @Override
            public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                for (Path file : candidateFiles) {
                    String rel = root.relativize(file).toString().replace('\\', '/');
                    if (!PublicLedgerSanitizer.isWhitelistedPublicPath(rel)) {
                        counters[3]++;
                        continue;
                    }
                    String content;
                    try {
                        content = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                    } catch (IOException error) {
                        throw new IllegalStateException("Cannot read public ledger file: " + rel, error);
                    }
                    List<String> violations = PublicLedgerSanitizer.detectViolations(content);
                    if (!violations.isEmpty()) {
                        throw new IllegalArgumentException(
                                "Fail-closed import rejected sensitive content in " + rel + ": " + violations);
                    }
                    ImportOutcome outcome = importSingleFile(ctx, rel, content, effectiveActor, fallbackScopeKey);
                    if (outcome.status == ImportStatus.INSERTED) {
                        counters[0]++;
                        importedRefs.add(outcome.entityRef);
                    } else if (outcome.status == ImportStatus.UPDATED) {
                        counters[1]++;
                        importedRefs.add(outcome.entityRef);
                    } else {
                        counters[2]++;
                    }
                }
                return null;
            }
        });

        return PublicImportResult.builder()
                .pausedByGitLock(false)
                .importedCount(counters[0])
                .updatedCount(counters[1])
                .unchangedCount(counters[2])
                .skippedNonWhitelistedCount(counters[3])
                .importedEntityRefs(importedRefs)
                .build();
    }

    private Map<String, String> collectWhitelistedExports(final String scopeKey) {
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<Map<String, String>>() {
            @Override
            public Map<String, String> execute(HarnessIncrementalStore.ReadContext ctx) {
                Map<String, String> files = new LinkedHashMap<String, String>();
                for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_DECISION, scopeKey, null)) {
                    DecisionRecord rec = row.decode(DecisionRecord.class);
                    if (rec != null && rec.getDecisionId() != null) {
                        String rel = "decisions/" + PublicLedgerSanitizer.prefixedFileStem("dec_", rec.getDecisionId()) + ".md";
                        files.put(rel, renderPublicDecision(rec));
                    }
                }
                for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_RULE, scopeKey, null)) {
                    HarnessRule rec = row.decode(HarnessRule.class);
                    if (rec != null && rec.getRuleId() != null) {
                        String rel = "rules/" + PublicLedgerSanitizer.prefixedFileStem("rule_", rec.getRuleId()) + ".md";
                        files.put(rel, renderPublicRule(rec));
                    }
                }
                for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_FACT, scopeKey, null)) {
                    FactRecord rec = row.decode(FactRecord.class);
                    if (rec != null && rec.getFactId() != null) {
                        String rel = "facts/" + PublicLedgerSanitizer.prefixedFileStem("fact_", rec.getFactId()) + ".md";
                        files.put(rel, renderPublicFact(rec));
                    }
                }
                for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_WORK, scopeKey, null)) {
                    WorkRecord rec = row.decode(WorkRecord.class);
                    if (rec != null && rec.getWorkId() != null) {
                        String rel = "works/" + PublicLedgerSanitizer.prefixedFileStem("work_", rec.getWorkId()) + "/summary.md";
                        files.put(rel, renderPublicWork(rec));
                    }
                }
                for (HarnessEntityRecord row : ctx.listEntitiesByType(
                        HarnessEntityIndex.TYPE_DELIVERY_CERTIFICATE, scopeKey, null)) {
                    DeliveryCertificateRecord cert = row.decode(DeliveryCertificateRecord.class);
                    if (cert != null && cert.getCertificateId() != null) {
                        DeliveryCertificateRecord exportCert = cert;
                        String portableScope = portableExportScopeKey(cert.getScopeKey());
                        if (!HarnessSupport.safeEquals(portableScope, cert.getScopeKey())) {
                            exportCert = cert.toBuilder().scopeKey(portableScope).build();
                        }
                        String rel = "certificates/"
                                + PublicLedgerSanitizer.prefixedFileStem("cert_", cert.getCertificateId()) + ".json";
                        files.put(rel, HarnessJson.toPrettyJson(exportCert) + "\n");
                    }
                }
                return files;
            }
        });
    }

    private ImportOutcome importSingleFile(HarnessIncrementalStore.WriteContext ctx,
                                           String rel,
                                           String content,
                                           HarnessActor actor,
                                           String fallbackScopeKey) {
        String tenant = ctx.getTenantId();
        String harnessId = ctx.getHarnessId();
        if (rel.startsWith("decisions/")) {
            DocSyncModels.ParsedDocument parsed = DocSyncModels.RefreshRegionPolicy.parseDocument(content);
            Map<String, String> fm = parsed.getFrontmatter();
            String id = requireFm(fm, "entity_id", rel);
            String rawIncomingScope = sanitizeImportedScopeKey(fm.get("scope_key"));
            DecisionRecord incoming = DecisionRecord.builder()
                    .decisionId(id)
                    .scopeKey(rawIncomingScope != null ? rawIncomingScope : fallbackScopeKey)
                    .question(safe(fm.get("question")))
                    .chosenOption(HarnessSupport.trimToNull(fm.get("chosen_option")))
                    .status(parseEnum(DecisionStatus.class, fm.get("status"), DecisionStatus.PROPOSED))
                    .rationale(parsed.getBody())
                    .proposer(HarnessSupport.copyActor(actor))
                    .createdAtEpochMs(parseLong(fm.get("created_at_epoch_ms"), HarnessSupport.now()))
                    .version(parseLong(fm.get("version"), 1L))
                    .build();
            HarnessEntityRecord existing = ctx.getEntity(HarnessEntityIndex.TYPE_DECISION, id);
            if (existing != null) {
                DecisionRecord cur = existing.decode(DecisionRecord.class);
                if (cur != null) {
                    String resolvedScopeKey = resolveImportedScopeKey(cur.getScopeKey(), rawIncomingScope, fallbackScopeKey);
                    if (safe(cur.getScopeKey()).equals(safe(resolvedScopeKey))
                            && safe(cur.getQuestion()).equals(safe(incoming.getQuestion()))
                            && safe(cur.getChosenOption()).equals(safe(incoming.getChosenOption()))
                            && safe(cur.getRationale()).equals(safe(incoming.getRationale()))
                            && cur.getStatus() == incoming.getStatus()) {
                        return new ImportOutcome(ImportStatus.UNCHANGED, "DECISION:" + id);
                    }
                    DecisionRecord merged = cur.copy();
                    merged.setScopeKey(resolvedScopeKey);
                    merged.setQuestion(incoming.getQuestion());
                    merged.setChosenOption(incoming.getChosenOption());
                    merged.setStatus(incoming.getStatus());
                    merged.setRationale(incoming.getRationale());
                    if (merged.getCreatedAtEpochMs() <= 0L) {
                        merged.setCreatedAtEpochMs(incoming.getCreatedAtEpochMs());
                    }
                    merged.setAmendedBy(HarnessSupport.copyActor(actor));
                    merged.setAmendedAtEpochMs(HarnessSupport.now());
                    merged.setVersion(Math.max(cur.getVersion() + 1L, incoming.getVersion()));
                    ctx.upsertEntity(HarnessEntityIndex.fromDecision(tenant, harnessId, merged));
                    return new ImportOutcome(ImportStatus.UPDATED, "DECISION:" + id);
                }
                incoming.setVersion(Math.max(1L, incoming.getVersion()));
                ctx.upsertEntity(HarnessEntityIndex.fromDecision(tenant, harnessId, incoming));
                return new ImportOutcome(ImportStatus.UPDATED, "DECISION:" + id);
            }
            ctx.insertEntity(HarnessEntityIndex.fromDecision(tenant, harnessId, incoming));
            return new ImportOutcome(ImportStatus.INSERTED, "DECISION:" + id);
        }

        if (rel.startsWith("rules/")) {
            DocSyncModels.ParsedDocument parsed = DocSyncModels.RefreshRegionPolicy.parseDocument(content);
            Map<String, String> fm = parsed.getFrontmatter();
            String id = requireFm(fm, "entity_id", rel);
            String rawIncomingScope = sanitizeImportedScopeKey(fm.get("scope_key"));
            HarnessRule incoming = HarnessRule.builder()
                    .ruleId(id)
                    .scopeKey(rawIncomingScope != null ? rawIncomingScope : fallbackScopeKey)
                    .decisionId(HarnessSupport.trimToNull(fm.get("decision_id")))
                    .kind(parseEnum(RuleKind.class, fm.get("kind"), RuleKind.REQUIRE_ACCEPTANCE_CHECK))
                    .preset(HarnessSupport.trimToNull(fm.get("preset")))
                    .enabled(!"false".equalsIgnoreCase(fm.get("enabled")))
                    .payload(parsed.getBody())
                    .promotedBy(HarnessSupport.copyActor(actor))
                    .promotedAtEpochMs(parseLong(fm.get("promoted_at_epoch_ms"), HarnessSupport.now()))
                    .build();
            HarnessEntityRecord existing = ctx.getEntity(HarnessEntityIndex.TYPE_RULE, id);
            if (existing != null) {
                HarnessRule cur = existing.decode(HarnessRule.class);
                if (cur != null) {
                    String resolvedScopeKey = resolveImportedScopeKey(cur.getScopeKey(), rawIncomingScope, fallbackScopeKey);
                    if (safe(cur.getScopeKey()).equals(safe(resolvedScopeKey))
                            && safe(cur.getDecisionId()).equals(safe(incoming.getDecisionId()))
                            && safe(cur.getPreset()).equals(safe(incoming.getPreset()))
                            && safe(cur.getPayload()).equals(safe(incoming.getPayload()))
                            && cur.isEnabled() == incoming.isEnabled()
                            && cur.getKind() == incoming.getKind()) {
                        return new ImportOutcome(ImportStatus.UNCHANGED, "RULE:" + id);
                    }
                    HarnessRule merged = cur.copy();
                    merged.setScopeKey(resolvedScopeKey);
                    merged.setDecisionId(incoming.getDecisionId());
                    merged.setKind(incoming.getKind());
                    merged.setPreset(incoming.getPreset());
                    merged.setEnabled(incoming.isEnabled());
                    merged.setPayload(incoming.getPayload());
                    if (merged.getPromotedAtEpochMs() <= 0L) {
                        merged.setPromotedAtEpochMs(incoming.getPromotedAtEpochMs());
                    }
                    ctx.upsertEntity(HarnessEntityIndex.fromRule(tenant, harnessId, merged));
                    return new ImportOutcome(ImportStatus.UPDATED, "RULE:" + id);
                }
                ctx.upsertEntity(HarnessEntityIndex.fromRule(tenant, harnessId, incoming));
                return new ImportOutcome(ImportStatus.UPDATED, "RULE:" + id);
            }
            ctx.insertEntity(HarnessEntityIndex.fromRule(tenant, harnessId, incoming));
            return new ImportOutcome(ImportStatus.INSERTED, "RULE:" + id);
        }

        if (rel.startsWith("facts/")) {
            DocSyncModels.ParsedDocument parsed = DocSyncModels.RefreshRegionPolicy.parseDocument(content);
            Map<String, String> fm = parsed.getFrontmatter();
            String id = requireFm(fm, "entity_id", rel);
            String rawIncomingScope = sanitizeImportedScopeKey(fm.get("scope_key"));
            FactRecord incoming = FactRecord.builder()
                    .factId(id)
                    .scopeKey(rawIncomingScope != null ? rawIncomingScope : fallbackScopeKey)
                    .source(HarnessSupport.trimToNull(fm.get("source")))
                    .confidence(HarnessSupport.trimToNull(fm.get("confidence")))
                    .valid(!"false".equalsIgnoreCase(fm.get("valid")))
                    .statement(parsed.getBody())
                    .createdAtEpochMs(parseLong(fm.get("created_at_epoch_ms"), HarnessSupport.now()))
                    .version(parseLong(fm.get("version"), 1L))
                    .build();
            HarnessEntityRecord existing = ctx.getEntity(HarnessEntityIndex.TYPE_FACT, id);
            if (existing != null) {
                FactRecord cur = existing.decode(FactRecord.class);
                if (cur != null) {
                    String resolvedScopeKey = resolveImportedScopeKey(cur.getScopeKey(), rawIncomingScope, fallbackScopeKey);
                    if (safe(cur.getScopeKey()).equals(safe(resolvedScopeKey))
                            && safe(cur.getStatement()).equals(safe(incoming.getStatement()))
                            && cur.isValid() == incoming.isValid()
                            && safe(cur.getSource()).equals(safe(incoming.getSource()))
                            && safe(cur.getConfidence()).equals(safe(incoming.getConfidence()))) {
                        return new ImportOutcome(ImportStatus.UNCHANGED, "FACT:" + id);
                    }
                    FactRecord merged = cur.copy();
                    merged.setScopeKey(resolvedScopeKey);
                    merged.setSource(incoming.getSource());
                    merged.setConfidence(incoming.getConfidence());
                    merged.setValid(incoming.isValid());
                    merged.setStatement(incoming.getStatement());
                    if (merged.getCreatedAtEpochMs() <= 0L) {
                        merged.setCreatedAtEpochMs(incoming.getCreatedAtEpochMs());
                    }
                    merged.setVersion(Math.max(cur.getVersion() + 1L, incoming.getVersion()));
                    ctx.upsertEntity(HarnessEntityIndex.fromFact(tenant, harnessId, merged));
                    return new ImportOutcome(ImportStatus.UPDATED, "FACT:" + id);
                }
                incoming.setVersion(Math.max(1L, incoming.getVersion()));
                ctx.upsertEntity(HarnessEntityIndex.fromFact(tenant, harnessId, incoming));
                return new ImportOutcome(ImportStatus.UPDATED, "FACT:" + id);
            }
            ctx.insertEntity(HarnessEntityIndex.fromFact(tenant, harnessId, incoming));
            return new ImportOutcome(ImportStatus.INSERTED, "FACT:" + id);
        }

        if (rel.startsWith("works/")) {
            DocSyncModels.ParsedDocument parsed = DocSyncModels.RefreshRegionPolicy.parseDocument(content);
            Map<String, String> fm = parsed.getFrontmatter();
            String id = requireFm(fm, "entity_id", rel);
            String rawIncomingScope = sanitizeImportedScopeKey(fm.get("scope_key"));
            long now = HarnessSupport.now();
            WorkRecord incoming = WorkRecord.builder()
                    .workId(id)
                    .scopeKey(rawIncomingScope != null ? rawIncomingScope : fallbackScopeKey)
                    .title(safe(fm.get("title")))
                    .status(parseEnum(WorkStatus.class, fm.get("status"), WorkStatus.OPEN))
                    .goal(parsed.getBody())
                    .createdBy(HarnessSupport.copyActor(actor))
                    .createdAtEpochMs(parseLong(fm.get("created_at_epoch_ms"), now))
                    .updatedAtEpochMs(parseLong(fm.get("updated_at_epoch_ms"), now))
                    .version(parseLong(fm.get("version"), 1L))
                    .build();
            HarnessEntityRecord existing = ctx.getEntity(HarnessEntityIndex.TYPE_WORK, id);
            if (existing != null) {
                WorkRecord cur = existing.decode(WorkRecord.class);
                if (cur != null) {
                    String resolvedScopeKey = resolveImportedScopeKey(cur.getScopeKey(), rawIncomingScope, fallbackScopeKey);
                    if (safe(cur.getScopeKey()).equals(safe(resolvedScopeKey))
                            && safe(cur.getTitle()).equals(safe(incoming.getTitle()))
                            && safe(cur.getGoal()).equals(safe(incoming.getGoal()))
                            && cur.getStatus() == incoming.getStatus()) {
                        return new ImportOutcome(ImportStatus.UNCHANGED, "WORK:" + id);
                    }
                    WorkRecord merged = cur.copy();
                    merged.setScopeKey(resolvedScopeKey);
                    merged.setTitle(incoming.getTitle());
                    merged.setStatus(incoming.getStatus());
                    merged.setGoal(incoming.getGoal());
                    if (merged.getCreatedAtEpochMs() <= 0L) {
                        merged.setCreatedAtEpochMs(incoming.getCreatedAtEpochMs());
                    }
                    merged.setUpdatedAtEpochMs(Math.max(now, incoming.getUpdatedAtEpochMs()));
                    merged.setVersion(Math.max(cur.getVersion() + 1L, incoming.getVersion()));
                    ctx.upsertEntity(HarnessEntityIndex.fromWork(tenant, harnessId, merged));
                    return new ImportOutcome(ImportStatus.UPDATED, "WORK:" + id);
                }
                incoming.setVersion(Math.max(1L, incoming.getVersion()));
                ctx.upsertEntity(HarnessEntityIndex.fromWork(tenant, harnessId, incoming));
                return new ImportOutcome(ImportStatus.UPDATED, "WORK:" + id);
            }
            ctx.insertEntity(HarnessEntityIndex.fromWork(tenant, harnessId, incoming));
            return new ImportOutcome(ImportStatus.INSERTED, "WORK:" + id);
        }

        DeliveryCertificateRecord cert = HarnessJson.fromJson(content, DeliveryCertificateRecord.class);
        if (cert == null || HarnessSupport.trimToNull(cert.getCertificateId()) == null) {
            throw new IllegalArgumentException("Invalid delivery certificate JSON in " + rel);
        }
        String certId = cert.getCertificateId().trim();
        String rawCertScope = sanitizeImportedScopeKey(cert.getScopeKey());
        HarnessEntityRecord existing = ctx.getEntity(HarnessEntityIndex.TYPE_DELIVERY_CERTIFICATE, certId);
        if (existing != null) {
            DeliveryCertificateRecord cur = existing.decode(DeliveryCertificateRecord.class);
            String resolvedScopeKey = cur != null
                    ? resolveImportedScopeKey(cur.getScopeKey(), rawCertScope, fallbackScopeKey)
                    : (rawCertScope != null ? rawCertScope : fallbackScopeKey);
            cert.setScopeKey(resolvedScopeKey);
            if (cur != null && safe(cur.getCompletionDigest()).equals(safe(cert.getCompletionDigest()))
                    && safe(cur.getScopeKey()).equals(safe(resolvedScopeKey))) {
                return new ImportOutcome(ImportStatus.UNCHANGED, "CERTIFICATE:" + certId);
            }
            ctx.upsertEntity(HarnessEntityIndex.fromExtension(
                    tenant, harnessId, HarnessEntityIndex.TYPE_DELIVERY_CERTIFICATE, certId,
                    existing.getEntityVersion() + 1L, resolvedScopeKey, cert.getTaskId(),
                    cert.getExecutionId(), cert.getSubmissionId(), "ISSUED",
                    cert.getIssuedAtEpochMs(), cert));
            return new ImportOutcome(ImportStatus.UPDATED, "CERTIFICATE:" + certId);
        }
        String insertScope = rawCertScope != null ? rawCertScope : fallbackScopeKey;
        cert.setScopeKey(insertScope);
        ctx.insertEntity(HarnessEntityIndex.fromExtension(
                tenant, harnessId, HarnessEntityIndex.TYPE_DELIVERY_CERTIFICATE, certId,
                1L, insertScope, cert.getTaskId(), cert.getExecutionId(),
                cert.getSubmissionId(), "ISSUED", cert.getIssuedAtEpochMs(), cert));
        return new ImportOutcome(ImportStatus.INSERTED, "CERTIFICATE:" + certId);
    }

    private static String renderPublicDecision(DecisionRecord r) {
        Map<String, String> fm = new LinkedHashMap<String, String>();
        fm.put("schema", "ai4j.public.decision.v1");
        fm.put("entity_id", r.getDecisionId());
        putPortableScope(fm, r.getScopeKey());
        fm.put("question", safe(r.getQuestion()));
        fm.put("chosen_option", safe(r.getChosenOption()));
        fm.put("status", r.getStatus() == null ? "" : r.getStatus().name());
        fm.put("created_at_epoch_ms", String.valueOf(r.getCreatedAtEpochMs()));
        fm.put("version", String.valueOf(r.getVersion()));
        return DocSyncModels.RefreshRegionPolicy.renderDocument(fm, safe(r.getRationale()));
    }

    private static String renderPublicRule(HarnessRule r) {
        Map<String, String> fm = new LinkedHashMap<String, String>();
        fm.put("schema", "ai4j.public.rule.v1");
        fm.put("entity_id", r.getRuleId());
        putPortableScope(fm, r.getScopeKey());
        fm.put("decision_id", safe(r.getDecisionId()));
        fm.put("kind", r.getKind() == null ? "" : r.getKind().name());
        fm.put("preset", safe(r.getPreset()));
        fm.put("enabled", String.valueOf(r.isEnabled()));
        fm.put("promoted_at_epoch_ms", String.valueOf(r.getPromotedAtEpochMs()));
        return DocSyncModels.RefreshRegionPolicy.renderDocument(fm, safe(r.getPayload()));
    }

    private static String renderPublicFact(FactRecord r) {
        Map<String, String> fm = new LinkedHashMap<String, String>();
        fm.put("schema", "ai4j.public.fact.v1");
        fm.put("entity_id", r.getFactId());
        putPortableScope(fm, r.getScopeKey());
        fm.put("source", safe(r.getSource()));
        fm.put("confidence", safe(r.getConfidence()));
        fm.put("valid", String.valueOf(r.isValid()));
        fm.put("created_at_epoch_ms", String.valueOf(r.getCreatedAtEpochMs()));
        fm.put("version", String.valueOf(r.getVersion()));
        return DocSyncModels.RefreshRegionPolicy.renderDocument(fm, safe(r.getStatement()));
    }

    private static String renderPublicWork(WorkRecord r) {
        Map<String, String> fm = new LinkedHashMap<String, String>();
        fm.put("schema", "ai4j.public.work.v1");
        fm.put("entity_id", r.getWorkId());
        putPortableScope(fm, r.getScopeKey());
        fm.put("title", safe(r.getTitle()));
        fm.put("status", r.getStatus() == null ? "" : r.getStatus().name());
        fm.put("created_at_epoch_ms", String.valueOf(r.getCreatedAtEpochMs()));
        fm.put("updated_at_epoch_ms", String.valueOf(r.getUpdatedAtEpochMs()));
        fm.put("version", String.valueOf(r.getVersion()));
        return DocSyncModels.RefreshRegionPolicy.renderDocument(fm, safe(r.getGoal()));
    }

    private static Path resolveSafe(Path root, String relativePath) {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path resolved = normalizedRoot.resolve(relativePath).normalize();
        if (!resolved.startsWith(normalizedRoot)) {
            throw new IllegalArgumentException("Path escapes publicDir: " + relativePath);
        }
        return resolved;
    }

    private static void writeUtf8(Path path, String content) throws IOException {
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    private static String requireFm(Map<String, String> fm, String key, String rel) {
        String val = fm == null ? null : HarnessSupport.trimToNull(fm.get(key));
        if (val == null) {
            throw new IllegalArgumentException("Missing required frontmatter key '" + key + "' in " + rel);
        }
        return val;
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value, E fallback) {
        String trimmed = HarnessSupport.trimToNull(value);
        if (trimmed == null) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, trimmed);
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    private static long parseLong(String value, long fallback) {
        String trimmed = HarnessSupport.trimToNull(value);
        if (trimmed == null) {
            return fallback;
        }
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static void putPortableScope(Map<String, String> fm, String rawScopeKey) {
        String portable = portableExportScopeKey(rawScopeKey);
        if (portable != null) {
            fm.put("scope_key", portable);
        }
    }

    static String portableExportScopeKey(String rawScopeKey) {
        String normalized = HarnessSupport.normalizeScope(rawScopeKey);
        if (normalized == null || isMachineLocalScope(normalized)) {
            return null;
        }
        return normalized;
    }

    private static String sanitizeImportedScopeKey(String rawScopeKey) {
        String normalized = HarnessSupport.normalizeScope(rawScopeKey);
        if (normalized == null || normalized.contains(PublicLedgerSanitizer.REDACTED_PATH)) {
            return null;
        }
        return normalized;
    }

    private static boolean isMachineLocalScope(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        if (value.contains(PublicLedgerSanitizer.REDACTED_PATH)) {
            return true;
        }
        if (value.startsWith("/") || value.startsWith("\\\\")) {
            return true;
        }
        if (value.length() >= 3 && Character.isLetter(value.charAt(0)) && value.charAt(1) == ':'
                && (value.charAt(2) == '/' || value.charAt(2) == '\\')) {
            return true;
        }
        return !PublicLedgerSanitizer.detectViolations(value).isEmpty();
    }

    private static String resolveImportedScopeKey(String existingScopeKey,
                                                  String sanitizedIncomingScopeKey,
                                                  String fallbackScopeKey) {
        if (sanitizedIncomingScopeKey != null) {
            return sanitizedIncomingScopeKey;
        }
        String existingNormalized = HarnessSupport.normalizeScope(existingScopeKey);
        if (existingNormalized != null) {
            return existingNormalized;
        }
        return fallbackScopeKey;
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private enum ImportStatus {
        INSERTED,
        UPDATED,
        UNCHANGED
    }

    private static final class ImportOutcome {
        private final ImportStatus status;
        private final String entityRef;

        private ImportOutcome(ImportStatus status, String entityRef) {
            this.status = status;
            this.entityRef = entityRef;
        }
    }
}

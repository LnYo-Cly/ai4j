package io.github.lnyocly.ai4j.harness.docsync;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessSupport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bidirectional Markdown derived-document engine implementing:
 * <ul>
 *   <li>Refresh-region-policy protecting machine-managed YAML frontmatter while keeping authored prose freely editable.</li>
 *   <li>3-way conflict detection and resolution ({@code docConflictResolve}, {@code docConflictDiscardLocal},
 *       {@code docConflictOverwriteCenter}).</li>
 *   <li>Guardrail #6 echo-loop suppression, debounce, and {@code .git/index.lock} pause safety via {@link DocSyncGuard}.</li>
 * </ul>
 */
public class DocSyncService {

    private final HarnessIncrementalStore incrementalStore;
    private final DocSyncGuard guard;

    public DocSyncService(HarnessCommandGateway gateway) {
        this(gateway == null ? null : gateway.incrementalStore(), new DocSyncGuard());
    }

    public DocSyncService(HarnessCommandGateway gateway, DocSyncGuard guard) {
        this(gateway == null ? null : gateway.incrementalStore(), guard);
    }

    public DocSyncService(HarnessIncrementalStore incrementalStore, DocSyncGuard guard) {
        if (incrementalStore == null) {
            throw new IllegalArgumentException("incrementalStore must not be null");
        }
        this.incrementalStore = incrementalStore;
        this.guard = guard == null ? new DocSyncGuard() : guard;
    }

    public DocSyncGuard getGuard() {
        return guard;
    }

    /** Materializes canonical ledger entities into derived Markdown files and records sync baselines. */
    public DocSyncModels.DocMaterializeResult docMaterialize(final Path docsRoot,
                                                             final String scopeKey,
                                                             final HarnessActor actor) throws IOException {
        requireDocsRoot(docsRoot);
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        if (guard.isGitLocked(docsRoot)) {
            return DocSyncModels.DocMaterializeResult.builder()
                    .scopeKey(normalizedScope)
                    .pausedByGitLock(true)
                    .build();
        }
        final List<DocSyncEntityCodec.CanonicalDoc> docs =
                DocSyncEntityCodec.loadCanonicalDocs(incrementalStore, normalizedScope);
        final List<String> written = new ArrayList<String>();
        int unchanged = 0;

        for (final DocSyncEntityCodec.CanonicalDoc doc : docs) {
            final String rendered = DocSyncModels.RefreshRegionPolicy.renderDocument(doc.frontmatter, doc.body);
            final DocSyncModels.ParsedDocument parsed = DocSyncModels.RefreshRegionPolicy.parseDocument(rendered);
            final Path target = resolveSafe(docsRoot, doc.relativePath);
            boolean needsWrite = true;
            if (Files.isRegularFile(target)) {
                String existing = readUtf8(target);
                String existingSha = HarnessDigests.sha256Hex(
                        DocSyncModels.RefreshRegionPolicy.normalizeLineEndings(existing));
                if (existingSha.equals(parsed.getFullSha256())) {
                    needsWrite = false;
                }
            }
            if (needsWrite) {
                writeUtf8(target, rendered);
                guard.recordMaterializedWrite(target, rendered);
                written.add(doc.relativePath);
            } else {
                unchanged++;
            }
            upsertSyncRecord(doc, parsed, DocSyncRecord.Status.CLEAN, null, null, null, null);
        }

        return DocSyncModels.DocMaterializeResult.builder()
                .scopeKey(normalizedScope)
                .pausedByGitLock(false)
                .materializedCount(written.size())
                .unchangedCount(unchanged)
                .writtenPaths(written)
                .build();
    }

    /** Inspects sync status of every canonical derived document without modifying store or disk. */
    public DocSyncModels.DocStatusReport docStatus(final Path docsRoot, final String scopeKey) throws IOException {
        requireDocsRoot(docsRoot);
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        boolean gitLocked = guard.isGitLocked(docsRoot);
        List<DocSyncEntityCodec.CanonicalDoc> docs =
                DocSyncEntityCodec.loadCanonicalDocs(incrementalStore, normalizedScope);
        Map<String, DocSyncRecord> records = loadSyncRecordsMap(normalizedScope);

        int clean = 0;
        int localMod = 0;
        int centerMod = 0;
        int conflicts = 0;
        int fmViolations = 0;
        int missing = 0;
        List<DocSyncModels.DocStatusEntry> entries = new ArrayList<DocSyncModels.DocStatusEntry>();

        for (DocSyncEntityCodec.CanonicalDoc doc : docs) {
            DocEvaluation eval = evaluateDoc(docsRoot, doc, records.get(doc.docId));
            entries.add(DocSyncModels.DocStatusEntry.builder()
                    .docId(doc.docId)
                    .entityType(doc.entityType)
                    .entityId(doc.entityId)
                    .relativePath(doc.relativePath)
                    .status(eval.status)
                    .detail(eval.detail)
                    .build());
            if (eval.status == DocSyncRecord.Status.CLEAN) {
                clean++;
            } else if (eval.status == DocSyncRecord.Status.LOCAL_MODIFIED) {
                localMod++;
            } else if (eval.status == DocSyncRecord.Status.CENTER_MODIFIED) {
                centerMod++;
            } else if (eval.status == DocSyncRecord.Status.CONFLICT) {
                conflicts++;
            } else if (eval.status == DocSyncRecord.Status.FRONTMATTER_VIOLATION) {
                fmViolations++;
            } else if (eval.status == DocSyncRecord.Status.MISSING_LOCAL) {
                missing++;
            }
        }

        return DocSyncModels.DocStatusReport.builder()
                .scopeKey(normalizedScope)
                .gitLocked(gitLocked)
                .cleanCount(clean)
                .localModifiedCount(localMod)
                .centerModifiedCount(centerMod)
                .conflictCount(conflicts)
                .frontmatterViolationCount(fmViolations)
                .missingLocalCount(missing)
                .entries(entries)
                .build();
    }

    /** Computes a non-mutating bidirectional sync plan for preview in GUI/TUI/CLI. */
    public DocSyncModels.DocSyncPlan docSyncDryRun(final Path docsRoot, final String scopeKey) throws IOException {
        requireDocsRoot(docsRoot);
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        boolean gitLocked = guard.isGitLocked(docsRoot);
        List<DocSyncEntityCodec.CanonicalDoc> docs =
                DocSyncEntityCodec.loadCanonicalDocs(incrementalStore, normalizedScope);
        Map<String, DocSyncRecord> records = loadSyncRecordsMap(normalizedScope);

        int pushes = 0;
        int pulls = 0;
        int conflicts = 0;
        int fmViolations = 0;
        List<DocSyncModels.DocSyncChange> changes = new ArrayList<DocSyncModels.DocSyncChange>();

        for (DocSyncEntityCodec.CanonicalDoc doc : docs) {
            DocEvaluation eval = evaluateDoc(docsRoot, doc, records.get(doc.docId));
            DocSyncModels.DocSyncChange.Action action = mapStatusToAction(eval);
            if (action == DocSyncModels.DocSyncChange.Action.PUSH_LOCAL_TO_CENTER) {
                pushes++;
            } else if (action == DocSyncModels.DocSyncChange.Action.PULL_CENTER_TO_LOCAL) {
                pulls++;
            } else if (action == DocSyncModels.DocSyncChange.Action.CONFLICT) {
                conflicts++;
            } else if (action == DocSyncModels.DocSyncChange.Action.REJECT_FRONTMATTER_EDIT) {
                fmViolations++;
            }
            changes.add(DocSyncModels.DocSyncChange.builder()
                    .docId(doc.docId)
                    .entityType(doc.entityType)
                    .entityId(doc.entityId)
                    .relativePath(doc.relativePath)
                    .action(action)
                    .detail(eval.detail)
                    .build());
        }

        return DocSyncModels.DocSyncPlan.builder()
                .scopeKey(normalizedScope)
                .pausedByGitLock(gitLocked)
                .pushCount(pushes)
                .pullCount(pulls)
                .conflictCount(conflicts)
                .frontmatterViolationCount(fmViolations)
                .changes(changes)
                .build();
    }

    /**
     * Submits local authored prose edits into the canonical ledger, pulls center updates,
     * blocks edits to machine-managed YAML frontmatter, and persists 3-way conflicts.
     */
    public DocSyncModels.DocSyncResult docSyncSubmit(final Path docsRoot,
                                                     final String scopeKey,
                                                     final HarnessActor actor) throws IOException {
        requireDocsRoot(docsRoot);
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        if (guard.isGitLocked(docsRoot)) {
            return DocSyncModels.DocSyncResult.builder()
                    .scopeKey(normalizedScope)
                    .pausedByGitLock(true)
                    .clean(false)
                    .build();
        }
        final HarnessActor effectiveActor = normalizeActor(actor);
        List<DocSyncEntityCodec.CanonicalDoc> docs =
                DocSyncEntityCodec.loadCanonicalDocs(incrementalStore, normalizedScope);
        Map<String, DocSyncRecord> records = loadSyncRecordsMap(normalizedScope);

        int pushed = 0;
        int pulled = 0;
        int conflicts = 0;
        int fmViolations = 0;
        int echoSuppressed = 0;
        List<DocSyncModels.DocSyncChange> changes = new ArrayList<DocSyncModels.DocSyncChange>();

        for (DocSyncEntityCodec.CanonicalDoc doc : docs) {
            DocSyncRecord tracked = records.get(doc.docId);
            DocEvaluation eval = evaluateDoc(docsRoot, doc, tracked);
            DocSyncModels.DocSyncChange.Action action = mapStatusToAction(eval);

            if (action == DocSyncModels.DocSyncChange.Action.SKIP_ECHO_SUPPRESSED) {
                echoSuppressed++;
            } else if (action == DocSyncModels.DocSyncChange.Action.PUSH_LOCAL_TO_CENTER) {
                DocSyncEntityCodec.CanonicalDoc updated =
                        DocSyncEntityCodec.applyProseToCenter(incrementalStore, doc, eval.localParsed.getBody(), effectiveActor);
                String rendered = DocSyncModels.RefreshRegionPolicy.renderDocument(updated.frontmatter, updated.body);
                Path target = resolveSafe(docsRoot, updated.relativePath);
                writeUtf8(target, rendered);
                guard.recordMaterializedWrite(target, rendered);
                DocSyncModels.ParsedDocument parsed = DocSyncModels.RefreshRegionPolicy.parseDocument(rendered);
                upsertSyncRecord(updated, parsed, DocSyncRecord.Status.CLEAN, null, null, null, null);
                pushed++;
            } else if (action == DocSyncModels.DocSyncChange.Action.PULL_CENTER_TO_LOCAL) {
                String rendered = DocSyncModels.RefreshRegionPolicy.renderDocument(doc.frontmatter, doc.body);
                Path target = resolveSafe(docsRoot, doc.relativePath);
                writeUtf8(target, rendered);
                guard.recordMaterializedWrite(target, rendered);
                DocSyncModels.ParsedDocument parsed = DocSyncModels.RefreshRegionPolicy.parseDocument(rendered);
                upsertSyncRecord(doc, parsed, DocSyncRecord.Status.CLEAN, null, null, null, null);
                pulled++;
            } else if (action == DocSyncModels.DocSyncChange.Action.CONFLICT) {
                DocSyncModels.ParsedDocument centerParsed = DocSyncModels.RefreshRegionPolicy.parseDocument(
                        DocSyncModels.RefreshRegionPolicy.renderDocument(doc.frontmatter, doc.body));
                upsertConflictState(doc, tracked, centerParsed, eval.localParsed,
                        DocSyncRecord.Status.CONFLICT, eval.detail);
                conflicts++;
            } else if (action == DocSyncModels.DocSyncChange.Action.REJECT_FRONTMATTER_EDIT) {
                DocSyncModels.ParsedDocument centerParsed = DocSyncModels.RefreshRegionPolicy.parseDocument(
                        DocSyncModels.RefreshRegionPolicy.renderDocument(doc.frontmatter, doc.body));
                upsertConflictState(doc, tracked, centerParsed, eval.localParsed,
                        DocSyncRecord.Status.FRONTMATTER_VIOLATION, eval.detail);
                fmViolations++;
            }

            changes.add(DocSyncModels.DocSyncChange.builder()
                    .docId(doc.docId)
                    .entityType(doc.entityType)
                    .entityId(doc.entityId)
                    .relativePath(doc.relativePath)
                    .action(action)
                    .detail(eval.detail)
                    .build());
        }

        return DocSyncModels.DocSyncResult.builder()
                .scopeKey(normalizedScope)
                .pausedByGitLock(false)
                .clean(conflicts == 0 && fmViolations == 0)
                .pushedToCenterCount(pushed)
                .pulledToLocalCount(pulled)
                .conflictCount(conflicts)
                .frontmatterViolationCount(fmViolations)
                .echoSuppressedCount(echoSuppressed)
                .changes(changes)
                .build();
    }

    /** Resolves a 3-way conflict with an explicitly merged prose body while keeping canonical frontmatter. */
    public DocSyncModels.DocConflictResolutionResult docConflictResolve(final Path docsRoot,
                                                                        final String docId,
                                                                        final String resolvedBodyMarkdown,
                                                                        final HarnessActor actor) throws IOException {
        requireDocsRoot(docsRoot);
        guard.assertNotGitLocked(docsRoot);
        HarnessActor effectiveActor = normalizeActor(actor);
        DocSyncRecord record = requireDocSyncRecord(docId);
        DocSyncEntityCodec.CanonicalDoc current =
                DocSyncEntityCodec.requireCanonicalDoc(incrementalStore, record.getEntityType(), record.getEntityId());
        DocSyncEntityCodec.CanonicalDoc updated = DocSyncEntityCodec.applyProseToCenter(
                incrementalStore, current,
                DocSyncModels.RefreshRegionPolicy.normalizeBody(resolvedBodyMarkdown), effectiveActor);
        return finalizeConflictResolution(docsRoot, updated, "RESOLVE_MERGED");
    }

    /** Discards local edits or frontmatter violations by restoring the authoritative center document. */
    public DocSyncModels.DocConflictResolutionResult docConflictDiscardLocal(final Path docsRoot,
                                                                             final String docId,
                                                                             final HarnessActor actor) throws IOException {
        requireDocsRoot(docsRoot);
        guard.assertNotGitLocked(docsRoot);
        DocSyncRecord record = requireDocSyncRecord(docId);
        DocSyncEntityCodec.CanonicalDoc current =
                DocSyncEntityCodec.requireCanonicalDoc(incrementalStore, record.getEntityType(), record.getEntityId());
        return finalizeConflictResolution(docsRoot, current, "DISCARD_LOCAL");
    }

    /** Overwrites center prose with local authored prose while strictly preserving machine-managed center frontmatter. */
    public DocSyncModels.DocConflictResolutionResult docConflictOverwriteCenter(final Path docsRoot,
                                                                                final String docId,
                                                                                final HarnessActor actor) throws IOException {
        requireDocsRoot(docsRoot);
        guard.assertNotGitLocked(docsRoot);
        HarnessActor effectiveActor = normalizeActor(actor);
        DocSyncRecord record = requireDocSyncRecord(docId);
        DocSyncEntityCodec.CanonicalDoc current =
                DocSyncEntityCodec.requireCanonicalDoc(incrementalStore, record.getEntityType(), record.getEntityId());
        Path target = resolveSafe(docsRoot, current.relativePath);
        if (!Files.isRegularFile(target)) {
            throw new IllegalStateException("Local Markdown file not found for overwrite: " + target);
        }
        DocSyncModels.ParsedDocument localParsed = DocSyncModels.RefreshRegionPolicy.parseDocument(readUtf8(target));
        DocSyncEntityCodec.CanonicalDoc updated = DocSyncEntityCodec.applyProseToCenter(
                incrementalStore, current, localParsed.getBody(), effectiveActor);
        return finalizeConflictResolution(docsRoot, updated, "OVERWRITE_CENTER");
    }

    public DocSyncRecord getDocSyncRecord(final String docId) {
        final String id = HarnessSupport.trimToNull(docId);
        if (id == null) {
            return null;
        }
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<DocSyncRecord>() {
            @Override
            public DocSyncRecord execute(HarnessIncrementalStore.ReadContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_DOC_SYNC_RECORD, id);
                return row == null ? null : row.decode(DocSyncRecord.class);
            }
        });
    }

    public List<DocSyncRecord> listDocSyncRecords(final String scopeKey) {
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<List<DocSyncRecord>>() {
            @Override
            public List<DocSyncRecord> execute(HarnessIncrementalStore.ReadContext ctx) {
                List<HarnessEntityRecord> rows = ctx.listEntitiesByType(
                        HarnessEntityIndex.TYPE_DOC_SYNC_RECORD, normalizedScope, null);
                List<DocSyncRecord> list = new ArrayList<DocSyncRecord>(rows.size());
                for (HarnessEntityRecord row : rows) {
                    DocSyncRecord rec = row.decode(DocSyncRecord.class);
                    if (rec != null) {
                        list.add(rec);
                    }
                }
                return list;
            }
        });
    }

    private DocSyncModels.DocConflictResolutionResult finalizeConflictResolution(Path docsRoot,
                                                                                 DocSyncEntityCodec.CanonicalDoc doc,
                                                                                 String strategy) throws IOException {
        String rendered = DocSyncModels.RefreshRegionPolicy.renderDocument(doc.frontmatter, doc.body);
        Path target = resolveSafe(docsRoot, doc.relativePath);
        writeUtf8(target, rendered);
        String sha = guard.recordMaterializedWrite(target, rendered);
        DocSyncModels.ParsedDocument parsed = DocSyncModels.RefreshRegionPolicy.parseDocument(rendered);
        upsertSyncRecord(doc, parsed, DocSyncRecord.Status.CLEAN, null, null, null, null);
        return DocSyncModels.DocConflictResolutionResult.builder()
                .docId(doc.docId)
                .entityType(doc.entityType)
                .entityId(doc.entityId)
                .relativePath(doc.relativePath)
                .strategy(strategy)
                .resultingStatus(DocSyncRecord.Status.CLEAN)
                .contentSha256(sha)
                .build();
    }

    private DocEvaluation evaluateDoc(Path docsRoot,
                                      DocSyncEntityCodec.CanonicalDoc doc,
                                      DocSyncRecord tracked) throws IOException {
        Path file = resolveSafe(docsRoot, doc.relativePath);
        String centerRendered = DocSyncModels.RefreshRegionPolicy.renderDocument(doc.frontmatter, doc.body);
        DocSyncModels.ParsedDocument centerParsed = DocSyncModels.RefreshRegionPolicy.parseDocument(centerRendered);

        if (!Files.isRegularFile(file)) {
            return new DocEvaluation(DocSyncRecord.Status.MISSING_LOCAL,
                    "Local file does not exist yet; materialization will create it.", null, false);
        }
        String localRaw = readUtf8(file);
        DocSyncModels.ParsedDocument localParsed = DocSyncModels.RefreshRegionPolicy.parseDocument(localRaw);

        String expectedFmSha = tracked != null && tracked.getBaseFrontmatterSha256() != null
                ? tracked.getBaseFrontmatterSha256()
                : centerParsed.getFrontmatterSha256();
        if (!localParsed.isHasFrontmatter() || !localParsed.getFrontmatterSha256().equals(expectedFmSha)) {
            if (!localParsed.isHasFrontmatter()
                    || !localParsed.getFrontmatterSha256().equals(centerParsed.getFrontmatterSha256())) {
                return new DocEvaluation(DocSyncRecord.Status.FRONTMATTER_VIOLATION,
                        "Machine-managed YAML frontmatter was altered locally; frontmatter is protected by refresh-region-policy.",
                        localParsed, false);
            }
        }

        String baseBodySha = tracked != null && tracked.getBaseBodySha256() != null
                ? tracked.getBaseBodySha256()
                : centerParsed.getBodySha256();
        boolean localBodyChanged = !localParsed.getBodySha256().equals(baseBodySha);
        boolean centerBodyChanged = !centerParsed.getBodySha256().equals(baseBodySha);
        boolean centerFrontmatterChanged = !centerParsed.getFrontmatterSha256().equals(expectedFmSha)
                && !localParsed.getFrontmatterSha256().equals(centerParsed.getFrontmatterSha256());

        if (!localBodyChanged && !centerBodyChanged && !centerFrontmatterChanged) {
            boolean echo = guard.shouldSuppressEcho(file, localRaw);
            return new DocEvaluation(DocSyncRecord.Status.CLEAN,
                    echo ? "Echo-suppressed materialized document." : "In sync.", localParsed, echo);
        }
        if (localBodyChanged && !centerBodyChanged) {
            String detail = centerFrontmatterChanged
                    ? "Local authored prose changed and canonical frontmatter updated; ready to push prose and refresh frontmatter."
                    : "Local authored prose changed; ready to push to canonical ledger.";
            return new DocEvaluation(DocSyncRecord.Status.LOCAL_MODIFIED, detail, localParsed, false);
        }
        if (!localBodyChanged && (centerBodyChanged || centerFrontmatterChanged)) {
            String detail = centerBodyChanged
                    ? "Canonical ledger changed; ready to pull to local Markdown."
                    : "Canonical ledger frontmatter changed; ready to refresh local Markdown frontmatter.";
            return new DocEvaluation(DocSyncRecord.Status.CENTER_MODIFIED, detail, localParsed, false);
        }
        if (localParsed.getBodySha256().equals(centerParsed.getBodySha256())) {
            if (centerFrontmatterChanged) {
                return new DocEvaluation(DocSyncRecord.Status.CENTER_MODIFIED,
                        "Local and center converged on identical prose; refreshing canonical frontmatter.",
                        localParsed, false);
            }
            return new DocEvaluation(DocSyncRecord.Status.CLEAN,
                    "Local and center converged on identical prose.", localParsed, false);
        }
        return new DocEvaluation(DocSyncRecord.Status.CONFLICT,
                "3-way conflict: both local prose and canonical ledger changed since last sync.",
                localParsed, false);
    }

    private DocSyncModels.DocSyncChange.Action mapStatusToAction(DocEvaluation eval) {
        if (eval.echoSuppressed) {
            return DocSyncModels.DocSyncChange.Action.SKIP_ECHO_SUPPRESSED;
        }
        if (eval.status == DocSyncRecord.Status.LOCAL_MODIFIED) {
            return DocSyncModels.DocSyncChange.Action.PUSH_LOCAL_TO_CENTER;
        }
        if (eval.status == DocSyncRecord.Status.CENTER_MODIFIED
                || eval.status == DocSyncRecord.Status.MISSING_LOCAL) {
            return DocSyncModels.DocSyncChange.Action.PULL_CENTER_TO_LOCAL;
        }
        if (eval.status == DocSyncRecord.Status.CONFLICT) {
            return DocSyncModels.DocSyncChange.Action.CONFLICT;
        }
        if (eval.status == DocSyncRecord.Status.FRONTMATTER_VIOLATION) {
            return DocSyncModels.DocSyncChange.Action.REJECT_FRONTMATTER_EDIT;
        }
        return DocSyncModels.DocSyncChange.Action.NO_OP;
    }

    private Map<String, DocSyncRecord> loadSyncRecordsMap(String scopeKey) {
        Map<String, DocSyncRecord> map = new LinkedHashMap<String, DocSyncRecord>();
        for (DocSyncRecord rec : listDocSyncRecords(scopeKey)) {
            map.put(rec.getDocId(), rec);
        }
        return map;
    }

    private DocSyncRecord requireDocSyncRecord(String docId) {
        DocSyncRecord rec = getDocSyncRecord(docId);
        if (rec == null) {
            throw new IllegalArgumentException("DocSyncRecord not found: " + docId);
        }
        return rec;
    }

    private void upsertSyncRecord(final DocSyncEntityCodec.CanonicalDoc doc,
                                  final DocSyncModels.ParsedDocument parsed,
                                  final DocSyncRecord.Status status,
                                  final String conflictSummary,
                                  final String conflictBase,
                                  final String conflictLocal,
                                  final String conflictCenter) {
        incrementalStore.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
            @Override
            public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                long now = HarnessSupport.now();
                HarnessEntityRecord existing = ctx.getEntity(HarnessEntityIndex.TYPE_DOC_SYNC_RECORD, doc.docId);
                long nextVer = existing == null ? 1L : existing.getEntityVersion() + 1L;
                DocSyncRecord rec = DocSyncRecord.builder()
                        .docId(doc.docId)
                        .entityType(doc.entityType)
                        .entityId(doc.entityId)
                        .scopeKey(doc.scopeKey)
                        .relativePath(doc.relativePath)
                        .status(status)
                        .baseFrontmatterSha256(parsed.getFrontmatterSha256())
                        .baseBodySha256(parsed.getBodySha256())
                        .centerBodySha256(parsed.getBodySha256())
                        .localBodySha256(parsed.getBodySha256())
                        .lastMaterializedSha256(parsed.getFullSha256())
                        .baseEntityVersion(doc.entityVersion)
                        .lastMaterializedAtEpochMs(now)
                        .lastSyncedAtEpochMs(now)
                        .conflictSummary(conflictSummary)
                        .conflictBaseBody(conflictBase)
                        .conflictLocalBody(conflictLocal)
                        .conflictCenterBody(conflictCenter)
                        .updatedAtEpochMs(now)
                        .version(nextVer)
                        .build();
                ctx.upsertEntity(toEntity(ctx, rec));
                return null;
            }
        });
    }

    private void upsertConflictState(final DocSyncEntityCodec.CanonicalDoc doc,
                                     final DocSyncRecord prior,
                                     final DocSyncModels.ParsedDocument centerParsed,
                                     final DocSyncModels.ParsedDocument localParsed,
                                     final DocSyncRecord.Status status,
                                     final String summary) {
        incrementalStore.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
            @Override
            public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                long now = HarnessSupport.now();
                long nextVer = prior == null ? 1L : prior.getVersion() + 1L;
                DocSyncRecord rec = DocSyncRecord.builder()
                        .docId(doc.docId)
                        .entityType(doc.entityType)
                        .entityId(doc.entityId)
                        .scopeKey(doc.scopeKey)
                        .relativePath(doc.relativePath)
                        .status(status)
                        .baseFrontmatterSha256(prior != null ? prior.getBaseFrontmatterSha256() : centerParsed.getFrontmatterSha256())
                        .baseBodySha256(prior != null ? prior.getBaseBodySha256() : centerParsed.getBodySha256())
                        .centerBodySha256(centerParsed.getBodySha256())
                        .localBodySha256(localParsed == null ? null : localParsed.getBodySha256())
                        .lastMaterializedSha256(prior == null ? centerParsed.getFullSha256() : prior.getLastMaterializedSha256())
                        .baseEntityVersion(prior == null ? doc.entityVersion : prior.getBaseEntityVersion())
                        .lastMaterializedAtEpochMs(prior == null ? now : prior.getLastMaterializedAtEpochMs())
                        .lastSyncedAtEpochMs(prior == null ? 0L : prior.getLastSyncedAtEpochMs())
                        .conflictSummary(summary)
                        .conflictBaseBody(prior == null ? null : prior.getConflictBaseBody())
                        .conflictLocalBody(localParsed == null ? null : localParsed.getBody())
                        .conflictCenterBody(centerParsed.getBody())
                        .updatedAtEpochMs(now)
                        .version(nextVer)
                        .build();
                ctx.upsertEntity(toEntity(ctx, rec));
                return null;
            }
        });
    }

    private HarnessEntityRecord toEntity(HarnessIncrementalStore.ReadContext ctx, DocSyncRecord rec) {
        return HarnessEntityIndex.fromExtension(
                ctx.getTenantId(),
                ctx.getHarnessId(),
                HarnessEntityIndex.TYPE_DOC_SYNC_RECORD,
                rec.getDocId(),
                rec.getVersion(),
                rec.getScopeKey(),
                HarnessEntityIndex.TYPE_TASK.equals(rec.getEntityType()) ? rec.getEntityId() : null,
                null,
                rec.getEntityId(),
                rec.getStatus() == null ? null : rec.getStatus().name(),
                rec.getUpdatedAtEpochMs(),
                rec);
    }

    private static void requireDocsRoot(Path docsRoot) {
        if (docsRoot == null) {
            throw new IllegalArgumentException("docsRoot must not be null");
        }
    }

    private static Path resolveSafe(Path root, String relativePath) {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path resolved = normalizedRoot.resolve(relativePath).normalize();
        if (!resolved.startsWith(normalizedRoot)) {
            throw new HarnessConflictException("PATH_TRAVERSAL_REJECTED",
                    "Derived document path escapes docsRoot: " + relativePath);
        }
        return resolved;
    }

    private static String readUtf8(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static void writeUtf8(Path path, String content) throws IOException {
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    private static HarnessActor normalizeActor(HarnessActor actor) {
        return actor == null ? HarnessActor.system("doc-sync") : HarnessSupport.copyActor(actor);
    }

    private static final class DocEvaluation {
        private final DocSyncRecord.Status status;
        private final String detail;
        private final DocSyncModels.ParsedDocument localParsed;
        private final boolean echoSuppressed;

        private DocEvaluation(DocSyncRecord.Status status, String detail,
                              DocSyncModels.ParsedDocument localParsed, boolean echoSuppressed) {
            this.status = status;
            this.detail = detail;
            this.localParsed = localParsed;
            this.echoSuppressed = echoSuppressed;
        }
    }
}

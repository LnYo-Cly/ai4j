package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.eval.AnnotationCase;
import io.github.lnyocly.ai4j.rag.eval.EvalCase;
import io.github.lnyocly.ai4j.rag.eval.EvalDataset;
import io.github.lnyocly.ai4j.rag.eval.SyntheticQaGenerator;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import lombok.Getter;
import lombok.Setter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Thread-safe, atomic local persistence store for per-dataset Golden Evaluation Datasets
 * ({@code ~/.ai4j/knowledge/eval/<datasetId>.json}) and last Auto-Tune reports
 * ({@code ~/.ai4j/knowledge/eval/<datasetId>-last-tune.json}), plus seed QA generation via
 * {@code ai4j-rag}'s {@link SyntheticQaGenerator}.
 */
public final class KnowledgeEvalDatasetStore {

    public static final int MIN_GENERATED_CASES = 4;
    public static final int DEFAULT_GENERATED_CASES = 6;
    public static final int MAX_GENERATED_CASES = 12;

    private final KnowledgeBaseService knowledgeService;
    private final Path evalRootDir;
    private final Object lock = new Object();

    public KnowledgeEvalDatasetStore(KnowledgeBaseService knowledgeService) {
        if (knowledgeService == null) {
            throw new IllegalArgumentException("knowledgeService is required");
        }
        this.knowledgeService = knowledgeService;
        this.evalRootDir = knowledgeService.getStorage().getKnowledgeRoot().resolve("eval").normalize();
    }

    public Path getEvalRootDir() {
        return evalRootDir;
    }

    public Path resolveEvalFile(String datasetId) {
        return resolveEvalFile(resolveScope(datasetId), datasetId);
    }

    public Path resolveEvalFile(KnowledgeDatasetModels.DatasetScope scope, String datasetId) {
        SharedPersonalKnowledgeContext.validateDatasetId(datasetId);
        String safe = KnowledgeStorageContext.safeSegment(datasetId);
        Path scopeDir = resolveScopeEvalDir(scope);
        Path target = scopeDir.resolve(safe + ".json").normalize();
        if (!target.startsWith(scopeDir)) {
            throw new IllegalArgumentException("Invalid datasetId for eval dataset storage: " + datasetId);
        }
        return target;
    }

    public Path resolveLastTuneFile(String datasetId) {
        return resolveLastTuneFile(resolveScope(datasetId), datasetId);
    }

    public Path resolveLastTuneFile(KnowledgeDatasetModels.DatasetScope scope, String datasetId) {
        SharedPersonalKnowledgeContext.validateDatasetId(datasetId);
        String safe = KnowledgeStorageContext.safeSegment(datasetId);
        Path scopeDir = resolveScopeEvalDir(scope);
        Path target = scopeDir.resolve(safe + "-last-tune.json").normalize();
        if (!target.startsWith(scopeDir)) {
            throw new IllegalArgumentException("Invalid datasetId for tune report storage: " + datasetId);
        }
        return target;
    }

    private Path resolveScopeEvalDir(KnowledgeDatasetModels.DatasetScope scope) {
        if (scope == KnowledgeDatasetModels.DatasetScope.PERSONAL) {
            return evalRootDir.resolve("personal").normalize();
        }
        String repoHash = knowledgeService.getStorage().getRepoHash();
        return evalRootDir.resolve("workspaces").resolve(KnowledgeStorageContext.safeSegment(repoHash)).normalize();
    }

    private Path resolveLegacyFlatEvalFile(String datasetId) {
        String safe = KnowledgeStorageContext.safeSegment(datasetId);
        Path target = evalRootDir.resolve(safe + ".json").normalize();
        return target.startsWith(evalRootDir) ? target : null;
    }

    private Path resolveLegacyFlatLastTuneFile(String datasetId) {
        String safe = KnowledgeStorageContext.safeSegment(datasetId);
        Path target = evalRootDir.resolve(safe + "-last-tune.json").normalize();
        return target.startsWith(evalRootDir) ? target : null;
    }

    private KnowledgeDatasetModels.DatasetScope resolveScope(String datasetId) {
        KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(datasetId);
        return rec == null || rec.scope == null ? KnowledgeDatasetModels.DatasetScope.PERSONAL : rec.scope;
    }

    public EvalDatasetRecord getEvalDataset(String datasetId) throws IOException {
        KnowledgeDatasetModels.DatasetRecord ds = knowledgeService.getRegistry().require(datasetId);
        synchronized (lock) {
            Path file = resolveEvalFile(ds.scope, ds.id);
            EvalDatasetRecord loaded = readJsonOrNull(file, EvalDatasetRecord.class);
            if (loaded == null) {
                loaded = readJsonOrNull(resolveLegacyFlatEvalFile(ds.id), EvalDatasetRecord.class);
            }
            if (loaded == null) {
                EvalDatasetRecord empty = new EvalDatasetRecord();
                empty.datasetId = ds.id;
                empty.name = ds.name + " Golden Eval";
                empty.version = "1.0";
                empty.cases = new ArrayList<EvalCase>();
                empty.updatedAt = 0L;
                return empty;
            }
            loaded.datasetId = ds.id;
            if (isBlank(loaded.name)) {
                loaded.name = ds.name + " Golden Eval";
            }
            if (isBlank(loaded.version)) {
                loaded.version = "1.0";
            }
            if (loaded.cases == null) {
                loaded.cases = new ArrayList<EvalCase>();
            }
            return loaded.copy();
        }
    }

    public EvalDatasetRecord saveEvalDataset(String datasetId, EvalDatasetSaveRequest req) throws IOException {
        KnowledgeDatasetModels.DatasetRecord ds = requireLocalDataset(datasetId);
        if (req == null) {
            throw new IllegalArgumentException("Eval dataset payload is required");
        }
        List<EvalCase> normalized = normalizeCases(ds.id, req.cases);
        synchronized (lock) {
            EvalDatasetRecord record = new EvalDatasetRecord();
            record.datasetId = ds.id;
            record.name = isBlank(req.name) ? (ds.name + " Golden Eval") : req.name.trim();
            record.version = isBlank(req.version) ? "1.0" : req.version.trim();
            record.description = trimToNull(req.description);
            record.cases = normalized;
            record.updatedAt = System.currentTimeMillis();
            writeJsonAtomically(resolveEvalFile(ds.scope, ds.id), record);
            return record.copy();
        }
    }

    public GenerateEvalResult generateEvalDataset(String datasetId, Integer requestedMaxCases, boolean overwrite) throws Exception {
        KnowledgeDatasetModels.DatasetRecord ds = requireLocalDataset(datasetId);
        int targetCases = clampMaxCases(requestedMaxCases);

        KnowledgeModelClientAdapter.ResolvedLlm llm = knowledgeService.resolveLiveLlm();
        if (llm == null || !llm.isAvailable()) {
            throw new IllegalStateException(
                    "No chat model is configured for synthetic QA generation. "
                    + "Please configure an active LLM model first or add eval cases manually.");
        }

        List<RagChunk> sampledChunks = sampleRepresentativeChunks(ds, targetCases);
        if (sampledChunks.isEmpty()) {
            throw new IllegalArgumentException(
                    "Dataset '" + ds.id + "' has no indexed document chunks to generate evaluation QA cases from.");
        }

        int casesPerChunk = sampledChunks.size() >= targetCases ? 1 : 2;
        SyntheticQaGenerator generator = SyntheticQaGenerator.builder()
                .chatService(llm.chatService)
                .model(llm.modelName)
                .maxCasesPerChunk(casesPerChunk)
                .maxComparisonPairs(Math.min(2, Math.max(0, targetCases - sampledChunks.size())))
                .generateComparisonCases(sampledChunks.size() >= 2)
                .build();

        List<AnnotationCase> generatedAnnotations = generator.generate(sampledChunks, ds.id);
        List<EvalCase> generatedCases = new ArrayList<EvalCase>();
        if (generatedAnnotations != null) {
            for (AnnotationCase ann : generatedAnnotations) {
                if (ann == null || ann.getEvalCase() == null || isBlank(ann.getEvalCase().getQuery())) {
                    continue;
                }
                generatedCases.add(ann.getEvalCase());
                if (generatedCases.size() >= targetCases) {
                    break;
                }
            }
        }
        if (generatedCases.isEmpty()) {
            throw new IllegalStateException(
                    "Synthetic QA generator returned no valid QA pairs from model '" + llm.modelName + "'.");
        }

        EvalDatasetRecord saved;
        synchronized (lock) {
            EvalDatasetRecord existing = readJsonOrNull(resolveEvalFile(ds.scope, ds.id), EvalDatasetRecord.class);
            if (existing == null) {
                existing = readJsonOrNull(resolveLegacyFlatEvalFile(ds.id), EvalDatasetRecord.class);
            }
            List<EvalCase> merged = new ArrayList<EvalCase>();
            Set<String> seenQueries = new LinkedHashSet<String>();
            if (!overwrite && existing != null && existing.cases != null) {
                for (EvalCase ec : existing.cases) {
                    if (ec != null && !isBlank(ec.getQuery())) {
                        merged.add(ec);
                        seenQueries.add(ec.getQuery().trim().toLowerCase(Locale.ROOT));
                    }
                }
            }
            int added = 0;
            for (EvalCase ec : generatedCases) {
                String qKey = ec.getQuery().trim().toLowerCase(Locale.ROOT);
                if (seenQueries.add(qKey)) {
                    merged.add(ec);
                    added++;
                }
            }

            EvalDatasetRecord next = new EvalDatasetRecord();
            next.datasetId = ds.id;
            next.name = existing != null && !isBlank(existing.name) ? existing.name : (ds.name + " Golden Eval");
            next.version = existing != null && !isBlank(existing.version) ? existing.version : "1.0";
            next.description = existing != null ? existing.description : "Golden evaluation QA dataset";
            next.cases = normalizeCases(ds.id, merged);
            next.updatedAt = System.currentTimeMillis();
            writeJsonAtomically(resolveEvalFile(ds.scope, ds.id), next);
            saved = next.copy();

            GenerateEvalResult result = new GenerateEvalResult();
            result.datasetId = ds.id;
            result.generatedCount = overwrite ? saved.cases.size() : added;
            result.totalCases = saved.cases.size();
            result.overwritten = overwrite;
            result.sampledChunkCount = sampledChunks.size();
            result.modelUsed = llm.modelName;
            result.evalDataset = saved;
            return result;
        }
    }

    public KnowledgeAutoTuneModels.AutoTuneReport getLastTuneReport(String datasetId) throws IOException {
        KnowledgeDatasetModels.DatasetRecord ds = knowledgeService.getRegistry().require(datasetId);
        synchronized (lock) {
            KnowledgeAutoTuneModels.AutoTuneReport report =
                    readJsonOrNull(resolveLastTuneFile(ds.scope, ds.id), KnowledgeAutoTuneModels.AutoTuneReport.class);
            if (report == null) {
                report = readJsonOrNull(resolveLegacyFlatLastTuneFile(ds.id), KnowledgeAutoTuneModels.AutoTuneReport.class);
            }
            return report;
        }
    }

    public void saveLastTuneReport(String datasetId, KnowledgeAutoTuneModels.AutoTuneReport report) throws IOException {
        if (isBlank(datasetId) || report == null) {
            return;
        }
        KnowledgeDatasetModels.DatasetScope scope = resolveScope(datasetId);
        synchronized (lock) {
            writeJsonAtomically(resolveLastTuneFile(scope, datasetId), report);
        }
    }

    public void deleteDatasetArtifacts(String datasetId) {
        deleteDatasetArtifacts(resolveScope(datasetId), datasetId);
    }

    public void deleteDatasetArtifacts(KnowledgeDatasetModels.DatasetScope scope, String datasetId) {
        if (isBlank(datasetId)) {
            return;
        }
        synchronized (lock) {
            try {
                deleteQuietly(resolveEvalFile(scope, datasetId));
                deleteQuietly(resolveLastTuneFile(scope, datasetId));
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    public EvalDataset toRagEvalDataset(EvalDatasetRecord record) {
        if (record == null) {
            return EvalDataset.builder().name("empty").version("1.0").cases(Collections.<EvalCase>emptyList()).build();
        }
        return EvalDataset.builder()
                .name(isBlank(record.name) ? record.datasetId : record.name)
                .version(isBlank(record.version) ? "1.0" : record.version)
                .description(record.description)
                .cases(record.cases == null ? Collections.<EvalCase>emptyList() : new ArrayList<EvalCase>(record.cases))
                .build();
    }

    private KnowledgeDatasetModels.DatasetRecord requireLocalDataset(String datasetId) {
        KnowledgeDatasetModels.DatasetRecord ds = knowledgeService.getRegistry().require(datasetId);
        if (ds.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            throw new IllegalArgumentException(
                    "Eval datasets and auto-tuning are not supported for REMOTE read-only datasets: " + ds.id);
        }
        return ds;
    }

    private List<RagChunk> sampleRepresentativeChunks(KnowledgeDatasetModels.DatasetRecord ds, int maxSamples) throws IOException {
        LocalFileDocumentChunkStore chunkStore = knowledgeService.getStorage().storesFor(ds.scope).chunkStore;
        List<LocalFileDocumentChunkStore.DocumentSummary> summaries = chunkStore.listDocuments(ds.id);
        if (summaries == null || summaries.isEmpty()) {
            return Collections.emptyList();
        }
        List<List<RagChunk>> perDocBuckets = new ArrayList<List<RagChunk>>();
        for (LocalFileDocumentChunkStore.DocumentSummary summary : summaries) {
            LocalFileDocumentChunkStore.StoredDocument doc = chunkStore.getDocument(ds.id, summary.getDocumentId());
            if (doc == null || doc.getChunks() == null || doc.getChunks().isEmpty()) {
                continue;
            }
            List<RagChunk> eligible = new ArrayList<RagChunk>();
            for (RagChunk chunk : doc.getChunks()) {
                if (chunk == null || isBlank(chunk.getContent())) {
                    continue;
                }
                if (chunk.getChunkRole() == ChunkRole.PARENT) {
                    continue;
                }
                if (chunk.getContent().trim().length() >= 20) {
                    eligible.add(chunk);
                }
            }
            if (eligible.isEmpty()) {
                for (RagChunk chunk : doc.getChunks()) {
                    if (chunk != null && !isBlank(chunk.getContent())) {
                        eligible.add(chunk);
                    }
                }
            }
            if (!eligible.isEmpty()) {
                perDocBuckets.add(eligible);
            }
        }
        List<RagChunk> sampled = new ArrayList<RagChunk>();
        int round = 0;
        boolean addedAny = true;
        while (sampled.size() < maxSamples && addedAny) {
            addedAny = false;
            for (List<RagChunk> bucket : perDocBuckets) {
                if (round < bucket.size() && sampled.size() < maxSamples) {
                    sampled.add(bucket.get(round));
                    addedAny = true;
                }
            }
            round++;
        }
        return sampled;
    }

    private static List<EvalCase> normalizeCases(String datasetId, List<EvalCase> rawCases) {
        if (rawCases == null || rawCases.isEmpty()) {
            return new ArrayList<EvalCase>();
        }
        List<EvalCase> out = new ArrayList<EvalCase>(rawCases.size());
        Set<String> usedIds = new LinkedHashSet<String>();
        for (int i = 0; i < rawCases.size(); i++) {
            EvalCase item = rawCases.get(i);
            if (item == null || isBlank(item.getQuery())) {
                continue;
            }
            String caseId = trimToNull(item.getCaseId());
            if (caseId == null || !usedIds.add(caseId)) {
                caseId = "case-" + UUID.randomUUID().toString().substring(0, 8);
                usedIds.add(caseId);
            }
            out.add(EvalCase.builder()
                    .caseId(caseId)
                    .query(item.getQuery().trim())
                    .dataset(datasetId)
                    .expectedDocIds(KnowledgeDatasetModels.normalizeStringList(item.getExpectedDocIds()))
                    .expectedChunkIds(KnowledgeDatasetModels.normalizeStringList(item.getExpectedChunkIds()))
                    .targetEntities(KnowledgeDatasetModels.normalizeStringList(item.getTargetEntities()))
                    .referenceAnswer(trimToNull(item.getReferenceAnswer()))
                    .mustContain(KnowledgeDatasetModels.normalizeStringList(item.getMustContain()))
                    .mustNotContain(KnowledgeDatasetModels.normalizeStringList(item.getMustNotContain()))
                    .tags(KnowledgeDatasetModels.normalizeStringList(item.getTags()))
                    .difficulty(isBlank(item.getDifficulty()) ? "medium" : item.getDifficulty().trim())
                    .metadata(item.getMetadata() == null ? Collections.<String, Object>emptyMap() : item.getMetadata())
                    .build());
        }
        return out;
    }

    private static int clampMaxCases(Integer requested) {
        if (requested == null || requested.intValue() <= 0) {
            return DEFAULT_GENERATED_CASES;
        }
        return Math.max(MIN_GENERATED_CASES, Math.min(MAX_GENERATED_CASES, requested.intValue()));
    }

    private static <T> T readJsonOrNull(Path file, Class<T> type) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        if (raw.trim().isEmpty()) {
            return null;
        }
        return JsonCodec.fromJson(raw, type);
    }

    private static void writeJsonAtomically(Path file, Object payload) throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path fileNamePath = file.getFileName();
        String baseName = fileNamePath == null ? "eval" : fileNamePath.toString();
        Path tmp = file.resolveSibling(baseName + ".tmp-" + UUID.randomUUID().toString().substring(0, 8));
        byte[] bytes = CliJson.toPrettyJsonBytes(payload);
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
            }
        }
    }

    private static String trimToNull(String value) {
        return isBlank(value) ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class EvalDatasetRecord {
        public String datasetId;
        public String name;
        public String version;
        public String description;
        public List<EvalCase> cases = new ArrayList<EvalCase>();
        public long updatedAt;

        public EvalDatasetRecord copy() {
            EvalDatasetRecord c = new EvalDatasetRecord();
            c.datasetId = this.datasetId;
            c.name = this.name;
            c.version = this.version;
            c.description = this.description;
            c.cases = this.cases == null ? new ArrayList<EvalCase>() : new ArrayList<EvalCase>(this.cases);
            c.updatedAt = this.updatedAt;
            return c;
        }
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class EvalDatasetSaveRequest {
        public String name;
        public String version;
        public String description;
        public List<EvalCase> cases = new ArrayList<EvalCase>();
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class GenerateEvalResult {
        public String datasetId;
        public int generatedCount;
        public int totalCases;
        public boolean overwritten;
        public int sampledChunkCount;
        public String modelUsed;
        public EvalDatasetRecord evalDataset;
    }
}

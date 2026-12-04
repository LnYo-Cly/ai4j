package io.github.lnyocly.ai4j.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe, multi-tenant in-memory {@link LexicalIndexStore} with dynamic BM25 scoring,
 * full {@link FilterEvaluator} support, and optional JSONL file persistence.
 */
public class InMemoryLexicalIndexStore implements LexicalIndexStore {

    private final ConcurrentHashMap<String, ConcurrentHashMap<String, IndexedChunk>> datasets =
            new ConcurrentHashMap<String, ConcurrentHashMap<String, IndexedChunk>>();
    private final TextTokenizer tokenizer;
    private final double k1;
    private final double b;

    public InMemoryLexicalIndexStore() {
        this(new DefaultTextTokenizer(), 1.5d, 0.75d);
    }

    public InMemoryLexicalIndexStore(TextTokenizer tokenizer) {
        this(tokenizer, 1.5d, 0.75d);
    }

    public InMemoryLexicalIndexStore(TextTokenizer tokenizer, double k1, double b) {
        this.tokenizer = tokenizer == null ? new DefaultTextTokenizer() : tokenizer;
        this.k1 = k1;
        this.b = b;
    }

    @Override
    public int upsert(String dataset, List<RagChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return 0;
        }
        String datasetKey = normalizeDataset(dataset);
        ConcurrentHashMap<String, IndexedChunk> store = datasetMap(datasetKey);
        int count = 0;
        for (RagChunk chunk : chunks) {
            if (chunk == null || isBlank(chunk.getContent())) {
                continue;
            }
            String chunkId = resolveChunkId(chunk);
            RagChunk normalized = copyChunkWithDataset(chunk, chunkId, datasetKey);
            List<String> tokens = tokenizer.tokenize(normalized.getContent());
            Map<String, Integer> tf = new HashMap<String, Integer>();
            for (String token : tokens) {
                Integer current = tf.get(token);
                tf.put(token, current == null ? 1 : current + 1);
            }
            store.put(chunkId, new IndexedChunk(normalized, tf, tokens.size()));
            count++;
        }
        return count;
    }

    @Override
    public boolean deleteByDocument(String dataset, String documentId) {
        if (isBlank(documentId)) {
            return false;
        }
        ConcurrentHashMap<String, IndexedChunk> store = datasets.get(normalizeDataset(dataset));
        if (store == null || store.isEmpty()) {
            return false;
        }
        String target = documentId.trim();
        boolean removed = false;
        for (Map.Entry<String, IndexedChunk> entry : store.entrySet()) {
            IndexedChunk indexed = entry.getValue();
            if (indexed == null || indexed.chunk == null) {
                continue;
            }
            String chunkDocId = RagHitSupport.firstNonBlank(
                    indexed.chunk.getDocumentId(),
                    RagHitSupport.metadataString(indexed.chunk.getMetadata(), RagMetadataKeys.DOCUMENT_ID));
            if (target.equals(chunkDocId)) {
                if (store.remove(entry.getKey()) != null) {
                    removed = true;
                }
            }
        }
        return removed;
    }

    @Override
    public boolean deleteByIds(String dataset, List<String> chunkIds) {
        if (chunkIds == null || chunkIds.isEmpty()) {
            return false;
        }
        ConcurrentHashMap<String, IndexedChunk> store = datasets.get(normalizeDataset(dataset));
        if (store == null || store.isEmpty()) {
            return false;
        }
        boolean removed = false;
        for (String chunkId : chunkIds) {
            if (!isBlank(chunkId) && store.remove(chunkId.trim()) != null) {
                removed = true;
            }
        }
        return removed;
    }

    @Override
    public boolean deleteDataset(String dataset) {
        ConcurrentHashMap<String, IndexedChunk> removed = datasets.remove(normalizeDataset(dataset));
        return removed != null && !removed.isEmpty();
    }

    @Override
    public List<RagHit> search(RagQuery query) {
        if (query == null || isBlank(query.getQuery())) {
            return Collections.emptyList();
        }
        ConcurrentHashMap<String, IndexedChunk> store = datasets.get(normalizeDataset(query.getDataset()));
        if (store == null || store.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> queryTerms = tokenizer.tokenize(query.getQuery());
        if (queryTerms.isEmpty()) {
            return Collections.emptyList();
        }

        List<IndexedChunk> snapshot = new ArrayList<IndexedChunk>(store.values());
        if (snapshot.isEmpty()) {
            return Collections.emptyList();
        }
        int corpusSize = snapshot.size();
        Map<String, Integer> documentFrequencies = new HashMap<String, Integer>();
        long totalTokens = 0L;
        for (IndexedChunk indexed : snapshot) {
            if (indexed == null) {
                continue;
            }
            totalTokens += indexed.tokenCount;
            for (String term : indexed.termFrequencies.keySet()) {
                Integer df = documentFrequencies.get(term);
                documentFrequencies.put(term, df == null ? 1 : df + 1);
            }
        }
        double averageDocLength = totalTokens == 0L ? 0.0d : (double) totalTokens / (double) corpusSize;
        Float minScore = query.getMinScore();
        String datasetKey = normalizeDataset(query.getDataset());

        List<RagHit> hits = new ArrayList<RagHit>();
        for (IndexedChunk indexed : snapshot) {
            if (indexed == null || indexed.chunk == null) {
                continue;
            }
            Map<String, Object> metadata = RagHitSupport.effectiveMetadata(indexed.chunk, datasetKey);
            if (!FilterEvaluator.matches(metadata, query.getFilterExpression(), query.getFilter())) {
                continue;
            }
            double score = scoreDocument(indexed, queryTerms, documentFrequencies, corpusSize, averageDocLength);
            if (score <= 0.0d) {
                continue;
            }
            float floatScore = (float) score;
            if (minScore != null && floatScore < minScore.floatValue()) {
                continue;
            }
            hits.add(RagHitSupport.fromChunk(indexed.chunk, Float.valueOf(floatScore)));
        }

        Collections.sort(hits, new Comparator<RagHit>() {
            @Override
            public int compare(RagHit left, RagHit right) {
                float l = left == null || left.getScore() == null ? 0.0f : left.getScore();
                float r = right == null || right.getScore() == null ? 0.0f : right.getScore();
                int cmp = Float.compare(r, l);
                if (cmp != 0) {
                    return cmp;
                }
                String lId = left == null || left.getId() == null ? "" : left.getId();
                String rId = right == null || right.getId() == null ? "" : right.getId();
                return lId.compareTo(rId);
            }
        });

        int limit = query.getTopK() == null || query.getTopK() <= 0
                ? hits.size()
                : Math.min(query.getTopK().intValue(), hits.size());
        return RagHitSupport.prepareRetrievedHits(new ArrayList<RagHit>(hits.subList(0, limit)), "bm25");
    }

    public int size(String dataset) {
        ConcurrentHashMap<String, IndexedChunk> store = datasets.get(normalizeDataset(dataset));
        return store == null ? 0 : store.size();
    }

    /**
     * Persists all datasets and indexed chunks to {@code path} in JSONL format (one JSON record per line),
     * writing to a sibling temp file first and moving atomically where supported.
     */
    public void saveToFile(Path path) throws IOException {
        if (path == null) {
            throw new IllegalArgumentException("path is required");
        }
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path fileName = path.getFileName();
        Path temp = path.resolveSibling((fileName == null ? "lexical-index" : fileName.toString()) + ".tmp");
        try (BufferedWriter writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, ConcurrentHashMap<String, IndexedChunk>> dsEntry : datasets.entrySet()) {
                String dataset = dsEntry.getKey();
                ConcurrentHashMap<String, IndexedChunk> chunks = dsEntry.getValue();
                if (chunks == null) {
                    continue;
                }
                for (IndexedChunk indexed : chunks.values()) {
                    if (indexed == null || indexed.chunk == null) {
                        continue;
                    }
                    ObjectNode line = JsonCodec.createObjectNode();
                    line.put("dataset", dataset);
                    line.set("chunk", JsonCodec.valueToTree(indexed.chunk));
                    writer.write(JsonCodec.toJson(line));
                    writer.newLine();
                }
            }
        }
        try {
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static InMemoryLexicalIndexStore loadFromFile(Path path) throws IOException {
        return loadFromFile(path, new DefaultTextTokenizer());
    }

    public static InMemoryLexicalIndexStore loadFromFile(Path path, TextTokenizer tokenizer) throws IOException {
        InMemoryLexicalIndexStore store = new InMemoryLexicalIndexStore(tokenizer);
        if (path == null || !Files.exists(path)) {
            return store;
        }
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                JsonNode node = JsonCodec.readTree(trimmed);
                if (node == null || !node.isObject()) {
                    continue;
                }
                JsonNode datasetNode = node.get("dataset");
                JsonNode chunkNode = node.get("chunk");
                if (chunkNode == null || chunkNode.isNull()) {
                    continue;
                }
                String dataset = datasetNode == null || datasetNode.isNull() ? "" : datasetNode.asText();
                RagChunk chunk = JsonCodec.treeToValue(chunkNode, RagChunk.class);
                if (chunk != null) {
                    store.upsert(dataset, Collections.singletonList(chunk));
                }
            }
        }
        return store;
    }

    private double scoreDocument(IndexedChunk indexed,
                                 List<String> queryTerms,
                                 Map<String, Integer> documentFrequencies,
                                 int corpusSize,
                                 double averageDocLength) {
        if (indexed.termFrequencies.isEmpty()) {
            return 0.0d;
        }
        double score = 0.0d;
        for (String term : queryTerms) {
            Integer tf = indexed.termFrequencies.get(term);
            Integer df = documentFrequencies.get(term);
            if (tf == null || tf <= 0 || df == null || df <= 0) {
                continue;
            }
            double idf = Math.log(1.0d + (corpusSize - df + 0.5d) / (df + 0.5d));
            double numerator = tf * (k1 + 1.0d);
            double denominator = tf + k1 * (1.0d - b + b * indexed.tokenCount / Math.max(1.0d, averageDocLength));
            score += idf * (numerator / denominator);
        }
        return score;
    }

    private ConcurrentHashMap<String, IndexedChunk> datasetMap(String datasetKey) {
        ConcurrentHashMap<String, IndexedChunk> map = datasets.get(datasetKey);
        if (map == null) {
            map = new ConcurrentHashMap<String, IndexedChunk>();
            ConcurrentHashMap<String, IndexedChunk> existing = datasets.putIfAbsent(datasetKey, map);
            if (existing != null) {
                map = existing;
            }
        }
        return map;
    }

    private RagChunk copyChunkWithDataset(RagChunk chunk, String chunkId, String datasetKey) {
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (chunk.getMetadata() != null) {
            metadata.putAll(chunk.getMetadata());
        }
        if (!datasetKey.isEmpty()) {
            metadata.put(RagMetadataKeys.DATASET, datasetKey);
        }
        return chunk.toBuilder()
                .chunkId(chunkId)
                .metadata(metadata)
                .build();
    }

    private String resolveChunkId(RagChunk chunk) {
        if (!isBlank(chunk.getChunkId())) {
            return chunk.getChunkId().trim();
        }
        if (!isBlank(chunk.getDocumentId()) && chunk.getChunkIndex() != null) {
            return chunk.getDocumentId().trim() + "#" + chunk.getChunkIndex();
        }
        return UUID.randomUUID().toString();
    }

    private String normalizeDataset(String dataset) {
        return dataset == null ? "" : dataset.trim();
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class IndexedChunk {
        private final RagChunk chunk;
        private final Map<String, Integer> termFrequencies;
        private final int tokenCount;

        private IndexedChunk(RagChunk chunk, Map<String, Integer> termFrequencies, int tokenCount) {
            this.chunk = chunk;
            this.termFrequencies = termFrequencies;
            this.tokenCount = tokenCount;
        }
    }
}

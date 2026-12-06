package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public class Bm25Retriever implements Retriever {

    private final LexicalIndexStore lexicalIndexStore;
    private final List<RagHit> corpus;
    private final TextTokenizer tokenizer;
    private final double k1;
    private final double b;
    private final List<Bm25FieldSupport.FieldDocument> fieldDocuments;
    private final Bm25FieldSupport.CorpusStats corpusStats;

    public Bm25Retriever(List<RagHit> corpus) {
        this(corpus, new DefaultTextTokenizer(), 1.5d, 0.75d);
    }

    /**
     * Constructs a {@link Bm25Retriever} backed by a persistent or multi-tenant {@link LexicalIndexStore}.
     */
    public Bm25Retriever(LexicalIndexStore lexicalIndexStore) {
        if (lexicalIndexStore == null) {
            throw new IllegalArgumentException("lexicalIndexStore is required");
        }
        this.lexicalIndexStore = lexicalIndexStore;
        this.corpus = Collections.emptyList();
        this.tokenizer = new DefaultTextTokenizer();
        this.k1 = 1.5d;
        this.b = 0.75d;
        this.fieldDocuments = Collections.emptyList();
        this.corpusStats = Bm25FieldSupport.CorpusStats.EMPTY;
    }

    /**
     * Build a BM25 retriever over {@link RagChunk}s produced by a {@code Chunker}
     * or {@code IngestionPipeline}. Lets lexical and dense retrieval share the
     * same chunk list instead of maintaining a separate corpus:
     * <pre>{@code
     * IngestionResult result = pipeline.ingest(request);
     * Retriever bm25 = Bm25Retriever.fromChunks(result.getChunks());
     * }</pre>
     */
    public static Bm25Retriever fromChunks(List<RagChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return new Bm25Retriever(Collections.<RagHit>emptyList());
        }
        List<RagHit> hits = new ArrayList<RagHit>(chunks.size());
        for (RagChunk chunk : chunks) {
            if (chunk == null || chunk.getContent() == null || chunk.getContent().trim().isEmpty()) {
                continue;
            }
            hits.add(RagHitSupport.fromChunk(chunk, null));
        }
        return new Bm25Retriever(hits);
    }

    public static Bm25Retriever fromStore(LexicalIndexStore lexicalIndexStore) {
        return new Bm25Retriever(lexicalIndexStore);
    }

    public Bm25Retriever(List<RagHit> corpus, TextTokenizer tokenizer, double k1, double b) {
        this.lexicalIndexStore = null;
        this.corpus = corpus == null ? Collections.<RagHit>emptyList() : new ArrayList<RagHit>(corpus);
        this.tokenizer = tokenizer == null ? new DefaultTextTokenizer() : tokenizer;
        this.k1 = k1;
        this.b = b;
        this.fieldDocuments = buildIndex();
        this.corpusStats = Bm25FieldSupport.buildCorpusStats(this.fieldDocuments);
    }

    @Override
    public List<RagHit> retrieve(RagQuery query) throws Exception {
        if (query == null || query.getQuery() == null || query.getQuery().trim().isEmpty()) {
            return Collections.emptyList();
        }
        if (lexicalIndexStore != null) {
            List<RagHit> delegated = lexicalIndexStore.search(query);
            return RagHitSupport.prepareRetrievedHits(delegated, retrieverSource());
        }
        if (corpus.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> terms = tokenizer.tokenize(query.getQuery());
        if (terms.isEmpty()) {
            return Collections.emptyList();
        }
        String requestedDataset = trimToNull(query.getDataset());
        Float minLexicalScore = query.getMinLexicalScore();

        List<RagHit> hits = new ArrayList<RagHit>();
        for (int i = 0; i < corpus.size(); i++) {
            RagHit hit = corpus.get(i);
            if (hit == null) {
                continue;
            }
            Map<String, Object> metadata = RagHitSupport.effectiveMetadata(hit);
            if (requestedDataset != null) {
                String hitDataset = RagHitSupport.metadataString(metadata, RagMetadataKeys.DATASET);
                if (!requestedDataset.equals(hitDataset)) {
                    continue;
                }
            }
            if (!FilterEvaluator.matches(metadata, query.getFilterExpression(), query.getFilter())) {
                continue;
            }
            double score = scoreDocument(i, terms);
            if (score <= 0.0d) {
                continue;
            }
            float floatScore = (float) score;
            if (minLexicalScore != null && floatScore < minLexicalScore.floatValue()) {
                continue;
            }
            hits.add(copyWithScore(hit, floatScore));
        }
        Collections.sort(hits, new Comparator<RagHit>() {
            @Override
            public int compare(RagHit left, RagHit right) {
                float l = left == null || left.getScore() == null ? 0.0f : left.getScore();
                float r = right == null || right.getScore() == null ? 0.0f : right.getScore();
                return Float.compare(r, l);
            }
        });
        int topK = query.getTopK() == null ? 5 : query.getTopK().intValue();
        int limit = topK <= 0 ? hits.size() : Math.min(topK, hits.size());
        return RagHitSupport.prepareRetrievedHits(new ArrayList<RagHit>(hits.subList(0, limit)), retrieverSource());
    }

    @Override
    public String retrieverSource() {
        return "bm25";
    }

    private List<Bm25FieldSupport.FieldDocument> buildIndex() {
        if (corpus.isEmpty()) {
            return Collections.emptyList();
        }
        List<Bm25FieldSupport.FieldDocument> docs = new ArrayList<Bm25FieldSupport.FieldDocument>(corpus.size());
        for (int i = 0; i < corpus.size(); i++) {
            docs.add(Bm25FieldSupport.indexHit(corpus.get(i), tokenizer));
        }
        return docs;
    }

    private double scoreDocument(int index, List<String> terms) {
        if (index < 0 || index >= fieldDocuments.size()) {
            return 0.0d;
        }
        return Bm25FieldSupport.score(fieldDocuments.get(index), terms, corpusStats, k1, b);
    }

    private RagHit copyWithScore(RagHit hit, float score) {
        RagHit hydrated = hydrateMissingFields(hit);
        if (hydrated == null) {
            return null;
        }
        hydrated.setScore(score);
        hydrated.setRetrievalScore(score);
        return hydrated;
    }

    private RagHit hydrateMissingFields(RagHit hit) {
        if (hit == null) {
            return null;
        }
        RagHit copy = RagHitSupport.copy(hit);
        Map<String, Object> metadata = copy.getMetadata();
        if (metadata == null || metadata.isEmpty()) {
            return copy;
        }
        if (isBlank(copy.getDocumentId())) {
            copy.setDocumentId(RagHitSupport.metadataString(metadata, RagMetadataKeys.DOCUMENT_ID));
        }
        if (isBlank(copy.getParentChunkId())) {
            copy.setParentChunkId(RagHitSupport.metadataString(metadata, RagMetadataKeys.PARENT_CHUNK_ID));
        }
        if (copy.getChunkRole() == null) {
            copy.setChunkRole(RagHitSupport.parseChunkRole(metadata.get(RagMetadataKeys.CHUNK_ROLE)));
        }
        if (isBlank(copy.getDisplayContent())) {
            copy.setDisplayContent(RagHitSupport.metadataString(metadata, RagMetadataKeys.DISPLAY_CONTENT));
        }
        if (isBlank(copy.getSourceName())) {
            copy.setSourceName(RagHitSupport.firstNonBlank(
                    RagHitSupport.metadataString(metadata, RagMetadataKeys.SOURCE_NAME),
                    RagHitSupport.metadataString(metadata, "source"),
                    RagHitSupport.metadataString(metadata, "fileName")));
        }
        if (isBlank(copy.getSourcePath())) {
            copy.setSourcePath(RagHitSupport.metadataString(metadata, RagMetadataKeys.SOURCE_PATH));
        }
        if (isBlank(copy.getSourceUri())) {
            copy.setSourceUri(RagHitSupport.metadataString(metadata, RagMetadataKeys.SOURCE_URI));
        }
        if (copy.getPageNumber() == null) {
            copy.setPageNumber(RagHitSupport.parseInteger(metadata.get(RagMetadataKeys.PAGE_NUMBER)));
        }
        if (copy.getPageEnd() == null) {
            copy.setPageEnd(RagHitSupport.parseInteger(metadata.get(RagMetadataKeys.PAGE_END)));
        }
        if (isBlank(copy.getSectionTitle())) {
            copy.setSectionTitle(RagHitSupport.metadataString(metadata, RagMetadataKeys.SECTION_TITLE));
        }
        if (copy.getSectionPath() == null || copy.getSectionPath().isEmpty()) {
            copy.setSectionPath(RagHitSupport.parseStringList(metadata.get(RagMetadataKeys.SECTION_PATH)));
        }
        if (copy.getCharStart() == null) {
            copy.setCharStart(RagHitSupport.parseInteger(metadata.get(RagMetadataKeys.CHAR_START)));
        }
        if (copy.getCharEnd() == null) {
            copy.setCharEnd(RagHitSupport.parseInteger(metadata.get(RagMetadataKeys.CHAR_END)));
        }
        if (copy.getChunkIndex() == null) {
            copy.setChunkIndex(RagHitSupport.parseInteger(metadata.get(RagMetadataKeys.CHUNK_INDEX)));
        }
        if (copy.getBboxes() == null || copy.getBboxes().isEmpty()) {
            copy.setBboxes(RagHitSupport.parseBoundingBoxes(metadata.get(RagMetadataKeys.BBOXES)));
        }
        if (copy.getMediaRefs() == null || copy.getMediaRefs().isEmpty()) {
            copy.setMediaRefs(RagHitSupport.parseMediaRefs(metadata.get(RagMetadataKeys.MEDIA_REFS)));
        }
        if (copy.getEntityKeys() == null || copy.getEntityKeys().isEmpty()) {
            copy.setEntityKeys(RagHitSupport.parseStringList(metadata.get(RagMetadataKeys.ENTITY_KEYS)));
        }
        if (isBlank(copy.getEntityLabel())) {
            copy.setEntityLabel(RagHitSupport.metadataString(metadata, RagMetadataKeys.ENTITY_LABEL));
        }
        if (isBlank(copy.getVersion())) {
            copy.setVersion(RagHitSupport.metadataString(metadata, RagMetadataKeys.VERSION));
        }
        if (isBlank(copy.getKnowledgeLayer())) {
            copy.setKnowledgeLayer(RagHitSupport.metadataString(metadata, RagMetadataKeys.KNOWLEDGE_LAYER));
        }
        return copy;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}

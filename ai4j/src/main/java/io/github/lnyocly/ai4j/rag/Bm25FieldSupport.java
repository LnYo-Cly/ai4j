package io.github.lnyocly.ai4j.rag;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure Java 8 BM25F multi-field indexing and scoring support shared by
 * {@link LocalFileLexicalIndexStore}, {@link InMemoryLexicalIndexStore}, and {@link Bm25Retriever}.
 *
 * <p>Field weights:</p>
 * <ul>
 *     <li>{@code title} ({@code title}, {@code docTitle}, {@code documentTitle}): 3.0x</li>
 *     <li>{@code sectionPath} ({@code sectionPath}, {@code sectionTitle}): 2.5x</li>
 *     <li>{@code meta} ({@code aliases}, {@code tags}, {@code fileName}, {@code sourceName}): 2.0x</li>
 *     <li>{@code content}: 1.0x</li>
 * </ul>
 *
 * <p>When a legacy record contains only {@code content} (no metadata fields), the BM25F equation
 * reduces algebraically to classic single-field BM25.</p>
 */
public final class Bm25FieldSupport {

    public static final double TITLE_WEIGHT = 3.0d;
    public static final double SECTION_WEIGHT = 2.5d;
    public static final double META_WEIGHT = 2.0d;
    public static final double CONTENT_WEIGHT = 1.0d;

    private Bm25FieldSupport() {
    }

    public static FieldDocument indexChunk(RagChunk chunk, TextTokenizer tokenizer) {
        TextTokenizer effective = tokenizer == null ? LexicalTextAnalyzer.DEFAULT : tokenizer;
        if (chunk == null) {
            return FieldDocument.EMPTY;
        }
        Map<String, Object> metadata = chunk.getMetadata();
        String titleText = extractTitleText(metadata);
        String sectionText = extractSectionText(chunk.getSectionPath(), chunk.getSectionTitle(), metadata);
        String metaText = extractMetaText(null, metadata);
        return buildFieldDocument(titleText, sectionText, metaText, chunk.getContent(), effective);
    }

    public static FieldDocument indexHit(RagHit hit, TextTokenizer tokenizer) {
        TextTokenizer effective = tokenizer == null ? LexicalTextAnalyzer.DEFAULT : tokenizer;
        if (hit == null) {
            return FieldDocument.EMPTY;
        }
        Map<String, Object> metadata = hit.getMetadata();
        String titleText = extractTitleText(metadata);
        String sectionText = extractSectionText(hit.getSectionPath(), hit.getSectionTitle(), metadata);
        String metaText = extractMetaText(hit.getSourceName(), metadata);
        return buildFieldDocument(titleText, sectionText, metaText, hit.getContent(), effective);
    }

    public static CorpusStats buildCorpusStats(Collection<FieldDocument> documents) {
        if (documents == null || documents.isEmpty()) {
            return CorpusStats.EMPTY;
        }
        int corpusSize = 0;
        Map<String, Integer> documentFrequencies = new HashMap<String, Integer>();
        long totalTitle = 0L;
        int titleDocs = 0;
        long totalSection = 0L;
        int sectionDocs = 0;
        long totalMeta = 0L;
        int metaDocs = 0;
        long totalContent = 0L;
        int contentDocs = 0;

        for (FieldDocument doc : documents) {
            if (doc == null) {
                continue;
            }
            corpusSize++;
            if (doc.titleLength > 0) {
                totalTitle += doc.titleLength;
                titleDocs++;
            }
            if (doc.sectionLength > 0) {
                totalSection += doc.sectionLength;
                sectionDocs++;
            }
            if (doc.metaLength > 0) {
                totalMeta += doc.metaLength;
                metaDocs++;
            }
            if (doc.contentLength > 0) {
                totalContent += doc.contentLength;
                contentDocs++;
            }
            for (String term : doc.uniqueTerms) {
                Integer df = documentFrequencies.get(term);
                documentFrequencies.put(term, df == null ? Integer.valueOf(1) : Integer.valueOf(df.intValue() + 1));
            }
        }
        if (corpusSize == 0) {
            return CorpusStats.EMPTY;
        }
        double avgTitle = titleDocs == 0 ? 1.0d : Math.max(1.0d, (double) totalTitle / (double) titleDocs);
        double avgSection = sectionDocs == 0 ? 1.0d : Math.max(1.0d, (double) totalSection / (double) sectionDocs);
        double avgMeta = metaDocs == 0 ? 1.0d : Math.max(1.0d, (double) totalMeta / (double) metaDocs);
        double avgContent = contentDocs == 0 ? 1.0d : Math.max(1.0d, (double) totalContent / (double) contentDocs);
        return new CorpusStats(corpusSize, documentFrequencies, avgTitle, avgSection, avgMeta, avgContent);
    }

    public static double score(FieldDocument doc,
                               List<String> queryTerms,
                               CorpusStats stats,
                               double k1,
                               double b) {
        if (doc == null || doc.uniqueTerms.isEmpty() || queryTerms == null || queryTerms.isEmpty()
                || stats == null || stats.corpusSize <= 0) {
            return 0.0d;
        }
        double metaB = b * 0.5d;
        double titleNorm = doc.titleLength > 0
                ? (1.0d - metaB + metaB * ((double) doc.titleLength / stats.avgTitleLength))
                : 1.0d;
        double sectionNorm = doc.sectionLength > 0
                ? (1.0d - metaB + metaB * ((double) doc.sectionLength / stats.avgSectionLength))
                : 1.0d;
        double metaNorm = doc.metaLength > 0
                ? (1.0d - metaB + metaB * ((double) doc.metaLength / stats.avgMetaLength))
                : 1.0d;
        double contentNorm = doc.contentLength > 0
                ? (1.0d - b + b * ((double) doc.contentLength / stats.avgContentLength))
                : 1.0d;

        double score = 0.0d;
        for (String term : queryTerms) {
            if (term == null || !doc.uniqueTerms.contains(term)) {
                continue;
            }
            Integer df = stats.documentFrequencies.get(term);
            if (df == null || df.intValue() <= 0) {
                continue;
            }
            double pseudoTf = 0.0d;
            int titleTf = freq(doc.titleTf, term);
            if (titleTf > 0) {
                pseudoTf += TITLE_WEIGHT * ((double) titleTf / titleNorm);
            }
            int sectionTf = freq(doc.sectionTf, term);
            if (sectionTf > 0) {
                pseudoTf += SECTION_WEIGHT * ((double) sectionTf / sectionNorm);
            }
            int metaTf = freq(doc.metaTf, term);
            if (metaTf > 0) {
                pseudoTf += META_WEIGHT * ((double) metaTf / metaNorm);
            }
            int contentTf = freq(doc.contentTf, term);
            if (contentTf > 0) {
                pseudoTf += CONTENT_WEIGHT * ((double) contentTf / contentNorm);
            }
            if (pseudoTf <= 0.0d) {
                continue;
            }
            double idf = Math.log(1.0d + ((double) stats.corpusSize - df.intValue() + 0.5d) / (df.intValue() + 0.5d));
            score += idf * ((pseudoTf * (k1 + 1.0d)) / (pseudoTf + k1));
        }
        return score;
    }

    private static FieldDocument buildFieldDocument(String titleText,
                                                    String sectionText,
                                                    String metaText,
                                                    String contentText,
                                                    TextTokenizer tokenizer) {
        FieldTerms title = tokenizeField(titleText, tokenizer);
        FieldTerms section = tokenizeField(sectionText, tokenizer);
        FieldTerms meta = tokenizeField(metaText, tokenizer);
        FieldTerms content = tokenizeField(contentText, tokenizer);

        Set<String> uniqueTerms = new HashSet<String>();
        uniqueTerms.addAll(title.tf.keySet());
        uniqueTerms.addAll(section.tf.keySet());
        uniqueTerms.addAll(meta.tf.keySet());
        uniqueTerms.addAll(content.tf.keySet());
        return new FieldDocument(
                title.tf, title.length,
                section.tf, section.length,
                meta.tf, meta.length,
                content.tf, content.length,
                uniqueTerms);
    }

    private static FieldTerms tokenizeField(String text, TextTokenizer tokenizer) {
        if (text == null || text.trim().isEmpty()) {
            return FieldTerms.EMPTY;
        }
        List<String> tokens = tokenizer.tokenize(text);
        if (tokens == null || tokens.isEmpty()) {
            return FieldTerms.EMPTY;
        }
        Map<String, Integer> tf = new HashMap<String, Integer>();
        for (String token : tokens) {
            if (token == null || token.isEmpty()) {
                continue;
            }
            Integer count = tf.get(token);
            tf.put(token, count == null ? Integer.valueOf(1) : Integer.valueOf(count.intValue() + 1));
        }
        return new FieldTerms(tf, tokens.size());
    }

    private static String extractTitleText(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        appendValue(sb, metadata.get("title"));
        if (sb.length() == 0) {
            appendValue(sb, metadata.get("docTitle"));
        }
        if (sb.length() == 0) {
            appendValue(sb, metadata.get("documentTitle"));
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String extractSectionText(List<String> sectionPath,
                                             String sectionTitle,
                                             Map<String, Object> metadata) {
        StringBuilder sb = new StringBuilder();
        List<String> resolvedPath = sectionPath;
        if ((resolvedPath == null || resolvedPath.isEmpty()) && metadata != null) {
            resolvedPath = RagHitSupport.parseStringList(metadata.get(RagMetadataKeys.SECTION_PATH));
        }
        if (resolvedPath != null) {
            for (String segment : resolvedPath) {
                appendScalar(sb, segment);
            }
        }
        String resolvedTitle = sectionTitle;
        if (isBlank(resolvedTitle) && metadata != null) {
            resolvedTitle = RagHitSupport.metadataString(metadata, RagMetadataKeys.SECTION_TITLE);
        }
        if (!isBlank(resolvedTitle)) {
            boolean alreadyIncluded = resolvedPath != null && !resolvedPath.isEmpty()
                    && resolvedTitle.trim().equals(resolvedPath.get(resolvedPath.size() - 1));
            if (!alreadyIncluded) {
                appendScalar(sb, resolvedTitle);
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String extractMetaText(String explicitSourceName, Map<String, Object> metadata) {
        StringBuilder sb = new StringBuilder();
        if (metadata != null && !metadata.isEmpty()) {
            appendValue(sb, metadata.get("aliases"));
            appendValue(sb, metadata.get("tags"));
            appendValue(sb, metadata.get("fileName"));
            appendValue(sb, metadata.get("filename"));
            String sourceName = RagHitSupport.firstNonBlank(
                    explicitSourceName,
                    RagHitSupport.metadataString(metadata, RagMetadataKeys.SOURCE_NAME),
                    RagHitSupport.metadataString(metadata, "source"));
            appendScalar(sb, sourceName);
        } else {
            appendScalar(sb, explicitSourceName);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static void appendValue(StringBuilder sb, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof Collection) {
            for (Object item : (Collection<?>) value) {
                if (item != null) {
                    appendScalar(sb, String.valueOf(item));
                }
            }
            return;
        }
        if (value instanceof Object[]) {
            for (Object item : (Object[]) value) {
                if (item != null) {
                    appendScalar(sb, String.valueOf(item));
                }
            }
            return;
        }
        appendScalar(sb, String.valueOf(value));
    }

    private static void appendScalar(StringBuilder sb, String text) {
        if (isBlank(text)) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(' ');
        }
        sb.append(text.trim());
    }

    private static int freq(Map<String, Integer> tf, String term) {
        if (tf == null || tf.isEmpty()) {
            return 0;
        }
        Integer count = tf.get(term);
        return count == null ? 0 : count.intValue();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class FieldTerms {
        private static final FieldTerms EMPTY = new FieldTerms(Collections.<String, Integer>emptyMap(), 0);
        private final Map<String, Integer> tf;
        private final int length;

        private FieldTerms(Map<String, Integer> tf, int length) {
            this.tf = tf;
            this.length = length;
        }
    }

    public static final class FieldDocument {
        public static final FieldDocument EMPTY = new FieldDocument(
                Collections.<String, Integer>emptyMap(), 0,
                Collections.<String, Integer>emptyMap(), 0,
                Collections.<String, Integer>emptyMap(), 0,
                Collections.<String, Integer>emptyMap(), 0,
                Collections.<String>emptySet());

        private final Map<String, Integer> titleTf;
        private final int titleLength;
        private final Map<String, Integer> sectionTf;
        private final int sectionLength;
        private final Map<String, Integer> metaTf;
        private final int metaLength;
        private final Map<String, Integer> contentTf;
        private final int contentLength;
        private final Set<String> uniqueTerms;

        private FieldDocument(Map<String, Integer> titleTf,
                              int titleLength,
                              Map<String, Integer> sectionTf,
                              int sectionLength,
                              Map<String, Integer> metaTf,
                              int metaLength,
                              Map<String, Integer> contentTf,
                              int contentLength,
                              Set<String> uniqueTerms) {
            this.titleTf = titleTf;
            this.titleLength = titleLength;
            this.sectionTf = sectionTf;
            this.sectionLength = sectionLength;
            this.metaTf = metaTf;
            this.metaLength = metaLength;
            this.contentTf = contentTf;
            this.contentLength = contentLength;
            this.uniqueTerms = uniqueTerms;
        }

        public int getTotalTokenCount() {
            return titleLength + sectionLength + metaLength + contentLength;
        }

        public Set<String> getUniqueTerms() {
            return Collections.unmodifiableSet(uniqueTerms);
        }
    }

    public static final class CorpusStats {
        public static final CorpusStats EMPTY = new CorpusStats(
                0, Collections.<String, Integer>emptyMap(), 1.0d, 1.0d, 1.0d, 1.0d);

        private final int corpusSize;
        private final Map<String, Integer> documentFrequencies;
        private final double avgTitleLength;
        private final double avgSectionLength;
        private final double avgMetaLength;
        private final double avgContentLength;

        private CorpusStats(int corpusSize,
                            Map<String, Integer> documentFrequencies,
                            double avgTitleLength,
                            double avgSectionLength,
                            double avgMetaLength,
                            double avgContentLength) {
            this.corpusSize = corpusSize;
            this.documentFrequencies = documentFrequencies;
            this.avgTitleLength = avgTitleLength;
            this.avgSectionLength = avgSectionLength;
            this.avgMetaLength = avgMetaLength;
            this.avgContentLength = avgContentLength;
        }

        public int getCorpusSize() {
            return corpusSize;
        }
    }
}

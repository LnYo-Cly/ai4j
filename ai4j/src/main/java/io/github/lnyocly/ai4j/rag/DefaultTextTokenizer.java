package io.github.lnyocly.ai4j.rag;

import java.util.List;

/**
 * Default lexical tokenizer optimized for enterprise RAG, delegating to {@link LexicalTextAnalyzer}:
 * <ul>
 *     <li>Splits camelCase / PascalCase and snake_case / kebab-case / slash / dot compound identifiers
 *     while preserving full lowercase tokens for exact match.</li>
 *     <li>Emits CJK unigrams and overlapping CJK bigrams for Chinese/Japanese/Korean phrase recall.</li>
 *     <li>Filters lightweight EN/ZH stopwords only when at least one non-stopword token remains.</li>
 * </ul>
 */
public class DefaultTextTokenizer implements TextTokenizer {

    @Override
    public List<String> tokenize(String text) {
        return LexicalTextAnalyzer.DEFAULT.tokenize(text);
    }
}

package io.github.lnyocly.ai4j.rag;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Default lexical tokenizer optimized for enterprise RAG:
 * <ul>
 *     <li>Preserves compound alphanumeric / model / standard identifiers (e.g. {@code XR-3000-Pro},
 *     {@code STM32F407}, {@code GB/T-1234}) intact while also emitting connector-delimited sub-parts.</li>
 *     <li>Emits CJK unigrams and adjacent CJK bigrams for stronger Chinese/Japanese/Korean phrase recall.</li>
 *     <li>Filters minimal common stopwords only when at least one non-stopword token remains.</li>
 * </ul>
 */
public class DefaultTextTokenizer implements TextTokenizer {

    private static final Set<String> STOPWORDS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "a", "an", "the", "is", "are", "was", "were", "be", "been", "being",
            "of", "to", "in", "on", "for", "and", "or", "with", "at", "by", "from", "as",
            "this", "that", "it", "its",
            "的", "了", "和", "是", "在", "有", "与", "及", "也", "就", "都", "而", "之"
    )));

    @Override
    public List<String> tokenize(String text) {
        if (text == null || text.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> rawTokens = new ArrayList<String>();
        char[] chars = text.toLowerCase(Locale.ROOT).toCharArray();
        int len = chars.length;
        int i = 0;
        while (i < len) {
            char ch = chars[i];
            if (isNonCjkAlphaNum(ch)) {
                int j = i;
                StringBuilder compound = new StringBuilder();
                boolean hasConnector = false;
                while (j < len) {
                    char current = chars[j];
                    if (isNonCjkAlphaNum(current)) {
                        compound.append(current);
                        j++;
                    } else if (isCompoundConnector(current) && j + 1 < len && isNonCjkAlphaNum(chars[j + 1])) {
                        compound.append(current);
                        hasConnector = true;
                        j++;
                    } else {
                        break;
                    }
                }
                String fullToken = compound.toString();
                if (!fullToken.isEmpty()) {
                    rawTokens.add(fullToken);
                    if (hasConnector) {
                        emitSubParts(fullToken, rawTokens);
                    }
                }
                i = j;
                continue;
            }
            if (isCjk(ch)) {
                int start = i;
                int j = i;
                while (j < len && isCjk(chars[j])) {
                    j++;
                }
                for (int k = start; k < j; k++) {
                    rawTokens.add(String.valueOf(chars[k]));
                    if (k + 1 < j) {
                        rawTokens.add(new String(chars, k, 2));
                    }
                }
                i = j;
                continue;
            }
            i++;
        }
        if (rawTokens.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> filtered = new ArrayList<String>(rawTokens.size());
        for (String token : rawTokens) {
            if (!STOPWORDS.contains(token)) {
                filtered.add(token);
            }
        }
        return filtered.isEmpty() ? rawTokens : filtered;
    }

    private void emitSubParts(String compound, List<String> target) {
        StringBuilder part = new StringBuilder();
        for (int i = 0; i < compound.length(); i++) {
            char ch = compound.charAt(i);
            if (isCompoundConnector(ch)) {
                if (part.length() > 0) {
                    target.add(part.toString());
                    part.setLength(0);
                }
            } else {
                part.append(ch);
            }
        }
        if (part.length() > 0) {
            target.add(part.toString());
        }
    }

    private boolean isNonCjkAlphaNum(char ch) {
        return Character.isLetterOrDigit(ch) && !isCjk(ch);
    }

    private boolean isCompoundConnector(char ch) {
        return ch == '-' || ch == '/' || ch == '_' || ch == '.';
    }

    private boolean isCjk(char ch) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(ch);
        return Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS.equals(block)
                || Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A.equals(block)
                || Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B.equals(block)
                || Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS.equals(block)
                || Character.UnicodeBlock.HIRAGANA.equals(block)
                || Character.UnicodeBlock.KATAKANA.equals(block)
                || Character.UnicodeBlock.HANGUL_SYLLABLES.equals(block);
    }
}

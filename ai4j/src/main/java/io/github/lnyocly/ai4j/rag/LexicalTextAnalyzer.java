package io.github.lnyocly.ai4j.rag;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure Java 8 lexical text analyzer supporting:
 * <ul>
 *     <li>camelCase / PascalCase splitting (e.g. {@code RagPipelineProfile} -&gt; {@code ragpipelineprofile},
 *     {@code rag}, {@code pipeline}, {@code profile}; {@code HTTPServerConfig} -&gt; {@code httpserverconfig},
 *     {@code http}, {@code server}, {@code config}) while preserving all-caps model codes such as {@code STM32F407}.</li>
 *     <li>Compound connector splitting for snake_case, kebab-case, slash, and dotted identifiers
 *     (e.g. {@code XR-3000-Pro}, {@code GB/T-1234}, {@code user_profile_v2}).</li>
 *     <li>CJK unigram + overlapping bigram emission (e.g. {@code 熔断降级} -&gt; {@code 熔}, {@code 熔断},
 *     {@code 断}, {@code 断降}, {@code 降}, {@code 降级}, {@code 级}).</li>
 *     <li>Lightweight English and Chinese stopword filtering that preserves original tokens when a query
 *     consists solely of stopwords.</li>
 * </ul>
 */
public class LexicalTextAnalyzer implements TextTokenizer {

    private static final Set<String> DEFAULT_STOPWORDS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "a", "an", "the", "is", "are", "was", "were", "be", "been", "being",
            "of", "to", "in", "on", "for", "and", "or", "with", "at", "by", "from", "as",
            "this", "that", "it", "its", "into", "about",
            "的", "了", "和", "是", "在", "有", "与", "及", "也", "就", "都", "而", "之", "着", "过", "把", "被"
    )));

    public static final LexicalTextAnalyzer DEFAULT = new LexicalTextAnalyzer();

    private final Set<String> stopwords;

    public LexicalTextAnalyzer() {
        this(DEFAULT_STOPWORDS);
    }

    public LexicalTextAnalyzer(Set<String> stopwords) {
        if (stopwords == null || stopwords.isEmpty()) {
            this.stopwords = Collections.emptySet();
        } else {
            this.stopwords = Collections.unmodifiableSet(new HashSet<String>(stopwords));
        }
    }

    public static List<String> analyze(String text) {
        return DEFAULT.tokenize(text);
    }

    @Override
    public List<String> tokenize(String text) {
        if (text == null || text.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> rawTokens = new ArrayList<String>();
        int len = text.length();
        int i = 0;
        while (i < len) {
            char ch = text.charAt(i);
            if (isNonCjkAlphaNum(ch)) {
                int j = i;
                boolean hasConnector = false;
                while (j < len) {
                    char current = text.charAt(j);
                    if (isNonCjkAlphaNum(current)) {
                        j++;
                    } else if (isCompoundConnector(current) && j + 1 < len && isNonCjkAlphaNum(text.charAt(j + 1))) {
                        hasConnector = true;
                        j++;
                    } else {
                        break;
                    }
                }
                String rawCompound = text.substring(i, j);
                emitAlphaNumTokens(rawCompound, hasConnector, rawTokens);
                i = j;
                continue;
            }
            if (isCjk(ch)) {
                int start = i;
                int j = i;
                while (j < len && isCjk(text.charAt(j))) {
                    j++;
                }
                for (int k = start; k < j; k++) {
                    rawTokens.add(String.valueOf(text.charAt(k)));
                    if (k + 1 < j) {
                        rawTokens.add(text.substring(k, k + 2));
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
        if (stopwords.isEmpty()) {
            return rawTokens;
        }
        List<String> filtered = new ArrayList<String>(rawTokens.size());
        for (String token : rawTokens) {
            if (!stopwords.contains(token)) {
                filtered.add(token);
            }
        }
        return filtered.isEmpty() ? rawTokens : filtered;
    }

    private void emitAlphaNumTokens(String rawCompound, boolean hasConnector, List<String> target) {
        if (rawCompound == null || rawCompound.isEmpty()) {
            return;
        }
        String lowerFull = rawCompound.toLowerCase(Locale.ROOT);
        target.add(lowerFull);

        if (!hasConnector) {
            emitCamelParts(rawCompound, lowerFull, target);
            return;
        }

        int len = rawCompound.length();
        int segStart = 0;
        for (int idx = 0; idx <= len; idx++) {
            if (idx == len || isCompoundConnector(rawCompound.charAt(idx))) {
                if (idx > segStart) {
                    String segment = rawCompound.substring(segStart, idx);
                    String lowerSegment = segment.toLowerCase(Locale.ROOT);
                    target.add(lowerSegment);
                    emitCamelParts(segment, lowerSegment, target);
                }
                segStart = idx + 1;
            }
        }
    }

    private void emitCamelParts(String rawSegment, String lowerSegment, List<String> target) {
        int len = rawSegment.length();
        if (len < 2) {
            return;
        }
        List<String> parts = null;
        int start = 0;
        for (int i = 1; i < len; i++) {
            char prev = rawSegment.charAt(i - 1);
            char curr = rawSegment.charAt(i);
            boolean split = false;
            if (Character.isLowerCase(prev) && Character.isUpperCase(curr)) {
                split = true;
            } else if (Character.isUpperCase(prev) && Character.isUpperCase(curr)
                    && i + 1 < len && Character.isLowerCase(rawSegment.charAt(i + 1))) {
                split = true;
            } else if (Character.isDigit(prev) && Character.isUpperCase(curr)
                    && i + 1 < len && Character.isLowerCase(rawSegment.charAt(i + 1))) {
                split = true;
            }
            if (split) {
                if (parts == null) {
                    parts = new ArrayList<String>(4);
                }
                parts.add(rawSegment.substring(start, i).toLowerCase(Locale.ROOT));
                start = i;
            }
        }
        if (parts == null) {
            return;
        }
        if (start < len) {
            parts.add(rawSegment.substring(start).toLowerCase(Locale.ROOT));
        }
        if (parts.size() <= 1) {
            return;
        }
        for (String part : parts) {
            if (!part.isEmpty() && !part.equals(lowerSegment)) {
                target.add(part);
            }
        }
    }

    static boolean isNonCjkAlphaNum(char ch) {
        return Character.isLetterOrDigit(ch) && !isCjk(ch);
    }

    static boolean isCompoundConnector(char ch) {
        return ch == '-' || ch == '/' || ch == '_' || ch == '.';
    }

    static boolean isCjk(char ch) {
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

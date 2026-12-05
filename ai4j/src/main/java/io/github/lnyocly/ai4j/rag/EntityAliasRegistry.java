package io.github.lnyocly.ai4j.rag;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Thread-safe registry mapping colloquial aliases and abbreviations (case-insensitive, normalized)
 * to canonical entity/model keys (e.g. {@code "三千专业版" -> "XR-3000 Pro"}).
 *
 * <p>Provides longest-match-first extraction from query text with span tracking (preventing
 * shorter model prefixes like {@code XR-3000} from double-matching inside {@code XR-3000 Pro}),
 * combined with regex extraction for unregistered alphanumeric product/specification codes
 * such as {@code XR-3000 Pro}, {@code XR-3000S}, {@code STM32F407}, and {@code GB/T-1234}.</p>
 */
public class EntityAliasRegistry {

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern NON_ENTITY_REF = Pattern.compile("^(?:p\\.\\d+|s\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PRODUCT_CODE_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9])"
            + "(?=[A-Za-z0-9_./-]*[A-Za-z])"
            + "(?=[A-Za-z0-9_./-]*\\d)"
            + "[A-Za-z0-9]+(?:[-/_\\.][A-Za-z0-9]+)*"
            + "(?:\\s+(?:Pro|Max|Ultra|Plus|Mini|Lite|Air|SE|GT|Ti|Standard|Enterprise|Basic|Advanced|Edition|v\\d+(?:\\.\\d+)*))*"
            + "(?![A-Za-z0-9])",
            Pattern.CASE_INSENSITIVE
    );

    private final ConcurrentHashMap<String, String> aliasToCanonical = new ConcurrentHashMap<String, String>();

    public EntityAliasRegistry register(String canonicalKey, String... aliases) {
        String canonical = trimToNull(canonicalKey);
        if (canonical == null) {
            throw new IllegalArgumentException("canonicalKey is required");
        }
        aliasToCanonical.put(normalizeKey(canonical), canonical);
        if (aliases != null) {
            for (String alias : aliases) {
                String normalized = normalizeKey(alias);
                if (!normalized.isEmpty()) {
                    aliasToCanonical.put(normalized, canonical);
                }
            }
        }
        return this;
    }

    public EntityAliasRegistry registerAll(String canonicalKey, Collection<String> aliases) {
        String canonical = trimToNull(canonicalKey);
        if (canonical == null) {
            throw new IllegalArgumentException("canonicalKey is required");
        }
        aliasToCanonical.put(normalizeKey(canonical), canonical);
        if (aliases != null) {
            for (String alias : aliases) {
                String normalized = normalizeKey(alias);
                if (!normalized.isEmpty()) {
                    aliasToCanonical.put(normalized, canonical);
                }
            }
        }
        return this;
    }

    public String resolve(String aliasOrKey) {
        String trimmed = trimToNull(aliasOrKey);
        if (trimmed == null) {
            return null;
        }
        String canonical = aliasToCanonical.get(normalizeKey(trimmed));
        return canonical != null ? canonical : trimmed;
    }

    public boolean containsAlias(String alias) {
        String normalized = normalizeKey(alias);
        return !normalized.isEmpty() && aliasToCanonical.containsKey(normalized);
    }

    public Map<String, String> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<String, String>(aliasToCanonical));
    }

    /**
     * Extracts canonical entity/model keys from {@code text} using longest-match-first alias
     * matching followed by regex detection of product/specification codes.
     */
    public List<String> extractEntities(String text) {
        if (text == null || text.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String normalizedSpacing = WHITESPACE.matcher(text.trim()).replaceAll(" ");
        String lower = normalizedSpacing.toLowerCase(Locale.ROOT);
        boolean[] consumed = new boolean[lower.length()];
        List<MatchedEntity> matches = new ArrayList<MatchedEntity>();

        // Phase 1: longest-match-first over registered aliases & canonical names.
        if (!aliasToCanonical.isEmpty()) {
            List<Map.Entry<String, String>> sortedEntries =
                    new ArrayList<Map.Entry<String, String>>(aliasToCanonical.entrySet());
            Collections.sort(sortedEntries, new Comparator<Map.Entry<String, String>>() {
                @Override
                public int compare(Map.Entry<String, String> left, Map.Entry<String, String> right) {
                    int lenCmp = Integer.compare(right.getKey().length(), left.getKey().length());
                    if (lenCmp != 0) {
                        return lenCmp;
                    }
                    return left.getKey().compareTo(right.getKey());
                }
            });

            for (Map.Entry<String, String> entry : sortedEntries) {
                String alias = entry.getKey();
                if (alias.isEmpty()) {
                    continue;
                }
                int fromIndex = 0;
                while (fromIndex <= lower.length() - alias.length()) {
                    int found = lower.indexOf(alias, fromIndex);
                    if (found < 0) {
                        break;
                    }
                    int end = found + alias.length();
                    if (!isOverlapping(consumed, found, end) && hasValidBoundaries(lower, found, end)) {
                        markConsumed(consumed, found, end);
                        matches.add(new MatchedEntity(found, entry.getValue()));
                    }
                    fromIndex = found + 1;
                }
            }
        }

        // Phase 2: regex extraction for unregistered product/spec codes (e.g. XR-3000 Pro, XR-3000S, STM32F407).
        Matcher matcher = PRODUCT_CODE_PATTERN.matcher(normalizedSpacing);
        while (matcher.find()) {
            int start = matcher.start();
            int end = matcher.end();
            if (isOverlapping(consumed, start, end)) {
                continue;
            }
            String candidate = matcher.group().trim();
            if (candidate.length() < 3 || NON_ENTITY_REF.matcher(candidate).matches()) {
                continue;
            }
            markConsumed(consumed, start, end);
            String resolved = resolve(candidate);
            if (resolved != null) {
                matches.add(new MatchedEntity(start, resolved));
            }
        }

        if (matches.isEmpty()) {
            return Collections.emptyList();
        }
        Collections.sort(matches, new Comparator<MatchedEntity>() {
            @Override
            public int compare(MatchedEntity left, MatchedEntity right) {
                return Integer.compare(left.position, right.position);
            }
        });

        List<String> result = new ArrayList<String>(matches.size());
        Set<String> seenNormalized = new LinkedHashSet<String>();
        for (MatchedEntity match : matches) {
            String key = normalizeKey(match.canonical);
            if (!key.isEmpty() && seenNormalized.add(key)) {
                result.add(match.canonical);
            }
        }
        return result;
    }

    static String normalizeKey(String value) {
        if (value == null) {
            return "";
        }
        String collapsed = WHITESPACE.matcher(value.trim()).replaceAll(" ");
        return collapsed.toLowerCase(Locale.ROOT);
    }

    private boolean isOverlapping(boolean[] consumed, int start, int end) {
        for (int i = start; i < end; i++) {
            if (consumed[i]) {
                return true;
            }
        }
        return false;
    }

    private void markConsumed(boolean[] consumed, int start, int end) {
        for (int i = start; i < end; i++) {
            consumed[i] = true;
        }
    }

    private boolean hasValidBoundaries(String text, int start, int end) {
        if (start > 0 && isAsciiAlphaNum(text.charAt(start)) && isAsciiAlphaNum(text.charAt(start - 1))) {
            return false;
        }
        if (end < text.length() && isAsciiAlphaNum(text.charAt(end - 1)) && isAsciiAlphaNum(text.charAt(end))) {
            return false;
        }
        return true;
    }

    private boolean isAsciiAlphaNum(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9');
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static final class MatchedEntity {
        private final int position;
        private final String canonical;

        private MatchedEntity(int position, String canonical) {
            this.position = position;
            this.canonical = canonical;
        }
    }
}

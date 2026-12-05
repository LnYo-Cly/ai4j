package io.github.lnyocly.ai4j.rag.ingestion;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Zero-dependency, pure Java 8 parser for Obsidian-compatible Markdown documents.
 *
 * <p>Extracts optional leading YAML frontmatter ({@code title}, {@code tags}, {@code aliases},
 * {@code created}, {@code updated}, plus custom scalar properties), H1-H3 heading outlines with
 * character offsets, and {@code [[wikilinks]]} / {@code ![[embeds]]} while ignoring syntax inside
 * fenced code blocks and inline code spans.</p>
 */
public final class ObsidianMarkdownParser {

    private ObsidianMarkdownParser() {
    }

    public static ParsedDocument parse(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return ParsedDocument.builder()
                    .hasFrontmatter(false)
                    .tags(Collections.<String>emptyList())
                    .aliases(Collections.<String>emptyList())
                    .properties(Collections.<String, String>emptyMap())
                    .bodyWithoutFrontmatter("")
                    .headings(Collections.<Heading>emptyList())
                    .wikilinks(Collections.<WikiLink>emptyList())
                    .build();
        }

        String normalized = stripBom(markdown).replace("\r\n", "\n").replace('\r', '\n');
        FrontmatterResult fm = parseFrontmatter(normalized);
        String body = fm.bodyWithoutFrontmatter;

        List<Heading> headings = new ArrayList<Heading>();
        List<WikiLink> wikilinks = new ArrayList<WikiLink>();
        scanBody(body, headings, wikilinks);

        String resolvedTitle = fm.title;
        if (isBlank(resolvedTitle)) {
            for (Heading heading : headings) {
                if (heading.getLevel() == 1 && !isBlank(heading.getText())) {
                    resolvedTitle = heading.getText();
                    break;
                }
            }
        }

        return ParsedDocument.builder()
                .hasFrontmatter(fm.hasFrontmatter)
                .title(resolvedTitle)
                .tags(Collections.unmodifiableList(fm.tags))
                .aliases(Collections.unmodifiableList(fm.aliases))
                .created(fm.created)
                .updated(fm.updated)
                .properties(Collections.unmodifiableMap(fm.properties))
                .bodyWithoutFrontmatter(body)
                .headings(Collections.unmodifiableList(headings))
                .wikilinks(Collections.unmodifiableList(wikilinks))
                .build();
    }

    /**
     * Generates 2-3 zero-cost starter questions from document title and H1/H2 headings (zero LLM calls).
     */
    public static List<String> suggestStarterQuestions(String markdown, String fallbackTitle, String locale) {
        return suggestStarterQuestions(parse(markdown), fallbackTitle, locale);
    }

    /**
     * Generates 2-3 zero-cost starter questions from a parsed document (zero LLM calls).
     */
    public static List<String> suggestStarterQuestions(ParsedDocument doc, String fallbackTitle, String locale) {
        String title = doc != null && !isBlank(doc.getTitle())
                ? doc.getTitle().trim()
                : cleanFallbackTitle(fallbackTitle);
        List<String> topHeadings = new ArrayList<String>();
        if (doc != null && doc.getHeadings() != null) {
            for (Heading heading : doc.getHeadings()) {
                if (heading == null || heading.getLevel() > 2 || isBlank(heading.getText())) {
                    continue;
                }
                String text = heading.getText().trim();
                if (!text.equalsIgnoreCase(title) && !containsIgnoreCase(topHeadings, text)) {
                    topHeadings.add(text);
                }
                if (topHeadings.size() >= 3) {
                    break;
                }
            }
        }

        boolean zh = resolveChineseLocale(locale, title, topHeadings);
        String subject = isBlank(title) ? (zh ? "这份文档" : "this document") : title;
        Set<String> questions = new LinkedHashSet<String>();

        if (zh) {
            questions.add("「" + subject + "」的核心内容和关键结论是什么？");
            if (!topHeadings.isEmpty()) {
                questions.add("关于「" + topHeadings.get(0) + "」有哪些具体规则、配置或实现细节？");
            }
            if (topHeadings.size() >= 2) {
                questions.add("「" + topHeadings.get(1) + "」的关键步骤或注意事项是什么？");
            } else {
                questions.add("「" + subject + "」中有哪些关键约束、边界条件或最佳实践？");
            }
        } else {
            questions.add("What are the core concepts and key takeaways in \"" + subject + "\"?");
            if (!topHeadings.isEmpty()) {
                questions.add("What specific rules, configurations, or details are covered under \"" + topHeadings.get(0) + "\"?");
            }
            if (topHeadings.size() >= 2) {
                questions.add("How does \"" + topHeadings.get(1) + "\" work, and what are its key caveats?");
            } else {
                questions.add("What are the main constraints, edge cases, or best practices in \"" + subject + "\"?");
            }
        }
        return new ArrayList<String>(questions);
    }

    private static FrontmatterResult parseFrontmatter(String text) {
        FrontmatterResult result = new FrontmatterResult();
        result.bodyWithoutFrontmatter = text;

        int firstNewline = text.indexOf('\n');
        if (firstNewline < 0) {
            return result;
        }
        String firstLine = text.substring(0, firstNewline).trim();
        if (!"---".equals(firstLine)) {
            return result;
        }

        int pos = firstNewline + 1;
        int closingStart = -1;
        int bodyStart = -1;
        while (pos <= text.length()) {
            int nextNewline = text.indexOf('\n', pos);
            int lineEnd = nextNewline < 0 ? text.length() : nextNewline;
            String line = text.substring(pos, lineEnd).trim();
            if ("---".equals(line) || "...".equals(line)) {
                closingStart = pos;
                bodyStart = nextNewline < 0 ? text.length() : nextNewline + 1;
                break;
            }
            if (nextNewline < 0) {
                break;
            }
            pos = nextNewline + 1;
        }

        if (closingStart < 0) {
            return result;
        }

        result.hasFrontmatter = true;
        result.bodyWithoutFrontmatter = bodyStart >= text.length() ? "" : text.substring(bodyStart);
        String yamlBlock = text.substring(firstNewline + 1, closingStart);
        parseYamlLines(yamlBlock, result);
        return result;
    }

    private static void parseYamlLines(String yamlBlock, FrontmatterResult result) {
        String[] lines = yamlBlock.split("\n", -1);
        String activeListKey = null;
        for (int i = 0; i < lines.length; i++) {
            String rawLine = lines[i];
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (activeListKey != null && isBlockListItem(rawLine, trimmed)) {
                String item = unquote(trimmed.substring(1).trim());
                addListItem(activeListKey, item, result);
                continue;
            }

            int colon = trimmed.indexOf(':');
            if (colon <= 0) {
                activeListKey = null;
                continue;
            }
            String key = trimmed.substring(0, colon).trim();
            String valuePart = trimmed.substring(colon + 1).trim();
            String lowerKey = key.toLowerCase(Locale.ROOT);

            if (valuePart.isEmpty()) {
                activeListKey = lowerKey;
                continue;
            }
            activeListKey = null;

            if ("tags".equals(lowerKey) || "tag".equals(lowerKey)) {
                for (String item : parseInlineListOrScalar(valuePart)) {
                    addListItem("tags", item, result);
                }
            } else if ("aliases".equals(lowerKey) || "alias".equals(lowerKey)) {
                for (String item : parseInlineListOrScalar(valuePart)) {
                    addListItem("aliases", item, result);
                }
            } else {
                String scalar = unquote(valuePart);
                result.properties.put(key, scalar);
                if ("title".equals(lowerKey) && isBlank(result.title)) {
                    result.title = scalar;
                } else if (("created".equals(lowerKey) || "created_at".equals(lowerKey) || "date".equals(lowerKey))
                        && isBlank(result.created)) {
                    result.created = scalar;
                } else if (("updated".equals(lowerKey) || "updated_at".equals(lowerKey) || "modified".equals(lowerKey))
                        && isBlank(result.updated)) {
                    result.updated = scalar;
                }
            }
        }
    }

    private static boolean isBlockListItem(String rawLine, String trimmed) {
        if (!trimmed.startsWith("-")) {
            return false;
        }
        return trimmed.length() == 1 || Character.isWhitespace(trimmed.charAt(1))
                || rawLine.startsWith(" ") || rawLine.startsWith("\t");
    }

    private static void addListItem(String key, String rawItem, FrontmatterResult result) {
        if (isBlank(rawItem)) {
            return;
        }
        String item = rawItem.trim();
        if ("tags".equals(key) || "tag".equals(key)) {
            while (item.startsWith("#")) {
                item = item.substring(1).trim();
            }
            if (!item.isEmpty() && !result.tags.contains(item)) {
                result.tags.add(item);
            }
        } else if ("aliases".equals(key) || "alias".equals(key)) {
            if (!item.isEmpty() && !result.aliases.contains(item)) {
                result.aliases.add(item);
            }
        } else {
            String existing = result.properties.get(key);
            result.properties.put(key, existing == null ? item : existing + ", " + item);
        }
    }

    private static List<String> parseInlineListOrScalar(String valuePart) {
        String trimmed = valuePart.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            String inner = trimmed.substring(1, trimmed.length() - 1).trim();
            if (inner.isEmpty()) {
                return Collections.emptyList();
            }
            return splitCsvRespectingQuotes(inner);
        }
        if (trimmed.contains(",") && !isQuoted(trimmed)) {
            return splitCsvRespectingQuotes(trimmed);
        }
        String unquoted = unquote(trimmed);
        return isBlank(unquoted) ? Collections.<String>emptyList() : Collections.singletonList(unquoted);
    }

    private static List<String> splitCsvRespectingQuotes(String input) {
        List<String> items = new ArrayList<String>();
        StringBuilder current = new StringBuilder();
        char quoteChar = 0;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (quoteChar != 0) {
                if (ch == '\\' && i + 1 < input.length()) {
                    current.append(input.charAt(++i));
                } else if (ch == quoteChar) {
                    quoteChar = 0;
                } else {
                    current.append(ch);
                }
            } else if (ch == '"' || ch == '\'') {
                quoteChar = ch;
            } else if (ch == ',') {
                String value = unquote(current.toString().trim());
                if (!value.isEmpty()) {
                    items.add(value);
                }
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        String tail = unquote(current.toString().trim());
        if (!tail.isEmpty()) {
            items.add(tail);
        }
        return items;
    }

    private static void scanBody(String body, List<Heading> headings, List<WikiLink> wikilinks) {
        if (body == null || body.isEmpty()) {
            return;
        }
        boolean inFence = false;
        char fenceChar = 0;
        int fenceLength = 0;

        int pos = 0;
        int len = body.length();
        while (pos < len) {
            int nextNewline = body.indexOf('\n', pos);
            int lineEnd = nextNewline < 0 ? len : nextNewline;
            String line = body.substring(pos, lineEnd);
            String trimmed = line.trim();

            if (!inFence) {
                int detectedLen = detectFenceOpen(trimmed);
                if (detectedLen >= 3) {
                    inFence = true;
                    fenceChar = trimmed.charAt(0);
                    fenceLength = detectedLen;
                } else {
                    Heading heading = parseHeadingLine(line, pos);
                    if (heading != null) {
                        headings.add(heading);
                    }
                    extractWikiLinksFromLine(line, wikilinks);
                }
            } else if (isFenceClose(trimmed, fenceChar, fenceLength)) {
                inFence = false;
                fenceChar = 0;
                fenceLength = 0;
            }

            if (nextNewline < 0) {
                break;
            }
            pos = nextNewline + 1;
        }
    }

    private static int detectFenceOpen(String trimmed) {
        if (trimmed.length() < 3) {
            return 0;
        }
        char first = trimmed.charAt(0);
        if (first != '`' && first != '~') {
            return 0;
        }
        int count = 0;
        while (count < trimmed.length() && trimmed.charAt(count) == first) {
            count++;
        }
        if (count < 3) {
            return 0;
        }
        if (first == '`' && trimmed.indexOf('`', count) >= 0) {
            return 0;
        }
        return count;
    }

    private static boolean isFenceClose(String trimmed, char fenceChar, int minLength) {
        if (trimmed.length() < minLength || trimmed.charAt(0) != fenceChar) {
            return false;
        }
        int count = 0;
        while (count < trimmed.length() && trimmed.charAt(count) == fenceChar) {
            count++;
        }
        return count >= minLength && trimmed.substring(count).trim().isEmpty();
    }

    private static Heading parseHeadingLine(String line, int lineOffset) {
        int i = 0;
        int len = line.length();
        int leadingSpaces = 0;
        while (i < len && line.charAt(i) == ' ' && leadingSpaces < 3) {
            i++;
            leadingSpaces++;
        }
        int hashes = 0;
        while (i < len && line.charAt(i) == '#') {
            hashes++;
            i++;
        }
        if (hashes < 1 || hashes > 3 || i >= len || !Character.isWhitespace(line.charAt(i))) {
            return null;
        }
        String text = line.substring(i).trim();
        while (text.endsWith("#")) {
            int lastSpace = text.length() - 1;
            while (lastSpace >= 0 && text.charAt(lastSpace) == '#') {
                lastSpace--;
            }
            if (lastSpace < 0 || Character.isWhitespace(text.charAt(lastSpace))) {
                text = text.substring(0, Math.max(0, lastSpace)).trim();
            } else {
                break;
            }
        }
        if (text.isEmpty()) {
            return null;
        }
        return Heading.builder()
                .level(hashes)
                .text(text)
                .charOffset(lineOffset)
                .build();
    }

    private static void extractWikiLinksFromLine(String line, List<WikiLink> target) {
        int len = line.length();
        int i = 0;
        while (i < len) {
            char ch = line.charAt(i);
            if (ch == '`') {
                int tickCount = 0;
                while (i + tickCount < len && line.charAt(i + tickCount) == '`') {
                    tickCount++;
                }
                int close = findClosingBackticks(line, i + tickCount, tickCount);
                if (close >= 0) {
                    i = close + tickCount;
                    continue;
                }
                i += tickCount;
                continue;
            }
            boolean embed = ch == '!' && i + 2 < len && line.charAt(i + 1) == '[' && line.charAt(i + 2) == '[';
            boolean linkStart = embed || (ch == '[' && i + 1 < len && line.charAt(i + 1) == '[');
            if (!linkStart) {
                i++;
                continue;
            }
            if (i > 0 && line.charAt(i - 1) == '\\') {
                i++;
                continue;
            }
            int contentStart = embed ? i + 3 : i + 2;
            int closeIdx = line.indexOf("]]", contentStart);
            if (closeIdx < 0) {
                i = contentStart;
                continue;
            }
            String inner = line.substring(contentStart, closeIdx);
            String raw = line.substring(i, closeIdx + 2);
            WikiLink parsed = parseWikiLinkInner(inner, embed, raw);
            if (parsed != null) {
                target.add(parsed);
            }
            i = closeIdx + 2;
        }
    }

    private static int findClosingBackticks(String line, int fromIndex, int tickCount) {
        int len = line.length();
        int i = fromIndex;
        while (i < len) {
            if (line.charAt(i) == '`') {
                int count = 0;
                while (i + count < len && line.charAt(i + count) == '`') {
                    count++;
                }
                if (count == tickCount) {
                    return i;
                }
                i += count;
            } else {
                i++;
            }
        }
        return -1;
    }

    private static WikiLink parseWikiLinkInner(String inner, boolean embed, String raw) {
        if (isBlank(inner) || inner.indexOf('[') >= 0 || inner.indexOf(']') >= 0) {
            return null;
        }
        String beforeAlias = inner;
        String alias = null;
        int pipeIdx = inner.indexOf('|');
        if (pipeIdx >= 0) {
            beforeAlias = inner.substring(0, pipeIdx);
            alias = trimToNull(inner.substring(pipeIdx + 1));
        }

        String target = beforeAlias;
        String heading = null;
        int hashIdx = beforeAlias.indexOf('#');
        if (hashIdx >= 0) {
            target = beforeAlias.substring(0, hashIdx);
            heading = trimToNull(beforeAlias.substring(hashIdx + 1));
        }
        target = target == null ? "" : target.trim();
        if (target.isEmpty() && heading == null) {
            return null;
        }
        return WikiLink.builder()
                .target(target)
                .heading(heading)
                .alias(alias)
                .embed(embed)
                .raw(raw)
                .build();
    }

    private static boolean resolveChineseLocale(String locale, String title, List<String> headings) {
        if (!isBlank(locale)) {
            return locale.trim().toLowerCase(Locale.ROOT).startsWith("zh");
        }
        if (containsCjk(title)) {
            return true;
        }
        for (String h : headings) {
            if (containsCjk(h)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsCjk(String text) {
        if (text == null) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            Character.UnicodeBlock block = Character.UnicodeBlock.of(text.charAt(i));
            if (Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS.equals(block)
                    || Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A.equals(block)
                    || Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS.equals(block)) {
                return true;
            }
        }
        return false;
    }

    private static String cleanFallbackTitle(String fallbackTitle) {
        if (isBlank(fallbackTitle)) {
            return "";
        }
        String trimmed = fallbackTitle.trim();
        int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        if (slash >= 0 && slash + 1 < trimmed.length()) {
            trimmed = trimmed.substring(slash + 1);
        }
        if (trimmed.toLowerCase(Locale.ROOT).endsWith(".md")) {
            trimmed = trimmed.substring(0, trimmed.length() - 3);
        }
        return trimmed.trim();
    }

    private static boolean containsIgnoreCase(List<String> list, String value) {
        for (String item : list) {
            if (item != null && item.equalsIgnoreCase(value)) {
                return true;
            }
        }
        return false;
    }

    private static String stripBom(String text) {
        if (text != null && !text.isEmpty() && text.charAt(0) == '\uFEFF') {
            return text.substring(1);
        }
        return text;
    }

    private static boolean isQuoted(String text) {
        return text.length() >= 2
                && ((text.startsWith("\"") && text.endsWith("\""))
                || (text.startsWith("'") && text.endsWith("'")));
    }

    private static String unquote(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.substring(1, trimmed.length() - 1)
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\");
        }
        if (trimmed.length() >= 2 && trimmed.startsWith("'") && trimmed.endsWith("'")) {
            return trimmed.substring(1, trimmed.length() - 1).replace("''", "'");
        }
        return trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class FrontmatterResult {
        private boolean hasFrontmatter;
        private String title;
        private final List<String> tags = new ArrayList<String>();
        private final List<String> aliases = new ArrayList<String>();
        private String created;
        private String updated;
        private final Map<String, String> properties = new LinkedHashMap<String, String>();
        private String bodyWithoutFrontmatter = "";
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ParsedDocument {
        private boolean hasFrontmatter;
        private String title;
        @Builder.Default
        private List<String> tags = Collections.emptyList();
        @Builder.Default
        private List<String> aliases = Collections.emptyList();
        private String created;
        private String updated;
        @Builder.Default
        private Map<String, String> properties = Collections.emptyMap();
        private String bodyWithoutFrontmatter;
        @Builder.Default
        private List<Heading> headings = Collections.emptyList();
        @Builder.Default
        private List<WikiLink> wikilinks = Collections.emptyList();
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Heading {
        private int level;
        private String text;
        private int charOffset;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class WikiLink {
        private String target;
        private String heading;
        private String alias;
        private boolean embed;
        private String raw;
    }
}

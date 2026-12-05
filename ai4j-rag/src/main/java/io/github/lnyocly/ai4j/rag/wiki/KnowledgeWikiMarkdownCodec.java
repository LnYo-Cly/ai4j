package io.github.lnyocly.ai4j.rag.wiki;

import io.github.lnyocly.ai4j.rag.ingestion.ObsidianMarkdownParser;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiManifest;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPage;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiSourceCitation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic Obsidian-compatible Markdown serializer/parser, SHA-256 hashing utility,
 * and compact {@code INDEX.md} generator for AI4J Knowledge Wiki pages.
 */
public final class KnowledgeWikiMarkdownCodec {

    public static final String PROPOSED_UPDATE_START = "<!-- ai4j:wiki-proposed-update-start -->";
    public static final String PROPOSED_UPDATE_END = "<!-- ai4j:wiki-proposed-update-end -->";
    public static final String STRUCTURAL_SKELETON_MARKER = "<!-- ai4j:wiki-structural-skeleton -->";

    private static final Pattern SOURCE_LINE_PATTERN = Pattern.compile(
            "^-\\s*\\[(S\\d+)\\]\\s*`([^`]*)`\\s*\\(doc:\\s*`([^`]*)`(?:,\\s*offset:\\s*(\\d+)\\.\\.(\\d+))?\\)(?:\\s*[—-]\\s*(.*))?$");

    private KnowledgeWikiMarkdownCodec() {
    }

    public static String sha256Hex(String text) {
        String normalized = text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n');
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(normalized.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (int i = 0; i < bytes.length; i++) {
                int v = bytes[i] & 0xFF;
                if (v < 16) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(v));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable in JVM", e);
        }
    }

    public static String slugify(String raw) {
        String source = raw == null ? "" : raw.trim();
        if (source.toLowerCase(Locale.ROOT).endsWith(".md")) {
            source = source.substring(0, source.length() - 3);
        }
        StringBuilder sb = new StringBuilder();
        boolean prevDash = false;
        for (int i = 0; i < source.length(); i++) {
            char ch = source.charAt(i);
            if (isAsciiAlphaNum(ch)) {
                sb.append(Character.toLowerCase(ch));
                prevDash = false;
            } else if (isCjk(ch)) {
                sb.append(ch);
                prevDash = false;
            } else if (sb.length() > 0 && !prevDash) {
                sb.append('-');
                prevDash = true;
            }
            if (sb.length() >= 80) {
                break;
            }
        }
        String slug = sb.toString();
        while (slug.startsWith("-")) {
            slug = slug.substring(1);
        }
        while (slug.endsWith("-")) {
            slug = slug.substring(0, slug.length() - 1);
        }
        if (slug.isEmpty() || ".".equals(slug) || "..".equals(slug)) {
            return "page-" + sha256Hex(raw == null ? "" : raw).substring(0, 8);
        }
        return slug;
    }

    public static String renderPageMarkdown(WikiPage page) {
        if (page == null) {
            return "";
        }
        String title = isBlank(page.getTitle()) ? (isBlank(page.getSlug()) ? "Untitled" : page.getSlug()) : page.getTitle().trim();
        StringBuilder sb = new StringBuilder();
        sb.append("---\n");
        sb.append("title: ").append(yamlQuote(title)).append('\n');
        appendYamlList(sb, "aliases", page.getAliases());
        appendYamlList(sb, "tags", page.getTags());
        if (page.getWikiRevision() != null) {
            sb.append("wiki_revision: ").append(page.getWikiRevision().intValue()).append('\n');
        }
        sb.append("human_edited: ").append(page.isHumanEdited()).append('\n');
        if (page.getUpdatedAt() != null) {
            sb.append("updated_at: ").append(yamlQuote(Instant.ofEpochMilli(page.getUpdatedAt().longValue()).toString())).append('\n');
        }
        appendYamlList(sb, "sources", page.getSourceDocIds());
        sb.append("---\n\n");

        String body = page.getMarkdownBody() == null ? "" : page.getMarkdownBody().replace("\r\n", "\n").trim();
        List<WikiSourceCitation> citations = page.getCitations();
        boolean bodyHasSourcesHeading = hasSourcesHeading(body);
        if (citations != null && !citations.isEmpty() && bodyHasSourcesHeading) {
            body = appendMissingCitationsToSourcesSection(body, citations);
        }

        boolean hasLeadingH1 = startsWithH1(body);
        if (!hasLeadingH1) {
            sb.append("# ").append(title).append("\n\n");
            if (!isBlank(page.getSummary()) && !body.contains(page.getSummary().trim())) {
                sb.append("> ").append(page.getSummary().trim().replace('\n', ' ')).append("\n\n");
            }
        }
        if (!body.isEmpty()) {
            sb.append(body).append("\n");
        }

        List<String> conflicts = page.getConflicts();
        if (conflicts != null && !conflicts.isEmpty()) {
            List<String> missingConflicts = new ArrayList<String>();
            for (String conflict : conflicts) {
                if (!isBlank(conflict) && !body.contains(conflict.trim())) {
                    missingConflicts.add(conflict.trim());
                }
            }
            if (!missingConflicts.isEmpty()) {
                sb.append("\n");
                for (String conflict : missingConflicts) {
                    sb.append("> [!warning] Potential Conflict\n");
                    sb.append("> ").append(conflict.replace('\n', ' ')).append("\n\n");
                }
            }
        }

        if (citations != null && !citations.isEmpty() && !bodyHasSourcesHeading) {
            sb.append("\n## Sources\n\n");
            for (int i = 0; i < citations.size(); i++) {
                WikiSourceCitation citation = citations.get(i);
                if (citation == null) {
                    continue;
                }
                sb.append(formatCitationLine(citation, i)).append('\n');
            }
        }
        return sb.toString().trim() + "\n";
    }

    public static WikiPage parsePageMarkdown(String slug, String rawMarkdown, String expectedCompiledSha256) {
        String resolvedSlug = isBlank(slug) ? "untitled" : slug.trim();
        String safeRaw = rawMarkdown == null ? "" : rawMarkdown;
        String actualSha256 = sha256Hex(safeRaw);
        ObsidianMarkdownParser.ParsedDocument parsed = ObsidianMarkdownParser.parse(safeRaw);

        Map<String, String> props = parsed.getProperties();
        boolean frontmatterHumanEdited = props != null && "true".equalsIgnoreCase(props.get("human_edited"));
        boolean hashChanged = !isBlank(expectedCompiledSha256)
                && !expectedCompiledSha256.trim().equalsIgnoreCase(actualSha256);
        boolean humanEdited = frontmatterHumanEdited || hashChanged;

        Integer wikiRevision = parseIntOrNull(props == null ? null : props.get("wiki_revision"));
        List<String> sourceDocIds = parseCsvOrListProperty(props == null ? null : props.get("sources"));
        List<String> outboundLinks = extractOutboundLinks(parsed.getWikilinks(), resolvedSlug);
        List<String> conflicts = extractWarningCallouts(parsed.getBodyWithoutFrontmatter());
        List<WikiSourceCitation> citations = extractSourceCitations(parsed.getBodyWithoutFrontmatter());

        String title = isBlank(parsed.getTitle()) ? resolvedSlug : parsed.getTitle().trim();
        String summary = extractLeadSummary(parsed.getBodyWithoutFrontmatter());

        return WikiPage.builder()
                .slug(resolvedSlug)
                .title(title)
                .aliases(parsed.getAliases() == null ? Collections.<String>emptyList() : new ArrayList<String>(parsed.getAliases()))
                .tags(parsed.getTags() == null ? Collections.<String>emptyList() : new ArrayList<String>(parsed.getTags()))
                .summary(summary)
                .markdownBody(parsed.getBodyWithoutFrontmatter() == null ? "" : parsed.getBodyWithoutFrontmatter().trim())
                .outboundLinks(outboundLinks)
                .citations(citations)
                .sourceDocIds(sourceDocIds)
                .conflicts(conflicts)
                .humanEdited(humanEdited)
                .contentSha256(actualSha256)
                .wikiRevision(wikiRevision)
                .updatedAt(parseUpdatedAt(parsed.getUpdated(), props == null ? null : props.get("updated_at")))
                .build();
    }

    public static String renderIndexMarkdown(String datasetId,
                                             String datasetName,
                                             WikiManifest manifest,
                                             Collection<WikiPage> pages) {
        List<WikiPage> sorted = new ArrayList<WikiPage>();
        if (pages != null) {
            for (WikiPage page : pages) {
                if (page != null && !isBlank(page.getSlug())) {
                    sorted.add(page);
                }
            }
        }
        Collections.sort(sorted, new Comparator<WikiPage>() {
            @Override
            public int compare(WikiPage left, WikiPage right) {
                String l = left.getTitle() == null ? left.getSlug() : left.getTitle();
                String r = right.getTitle() == null ? right.getSlug() : right.getTitle();
                int cmp = l.compareToIgnoreCase(r);
                return cmp != 0 ? cmp : left.getSlug().compareTo(right.getSlug());
            }
        });

        String label = isBlank(datasetName) ? (isBlank(datasetId) ? "Knowledge Base" : datasetId.trim()) : datasetName.trim();
        int revision = manifest == null ? 1 : manifest.getWikiRevision();
        long compiledAt = manifest != null && manifest.getCompiledAt() != null
                ? manifest.getCompiledAt().longValue()
                : System.currentTimeMillis();

        StringBuilder sb = new StringBuilder();
        sb.append("---\n");
        sb.append("dataset: ").append(yamlQuote(isBlank(datasetId) ? label : datasetId.trim())).append('\n');
        sb.append("wiki_revision: ").append(revision).append('\n');
        sb.append("page_count: ").append(sorted.size()).append('\n');
        sb.append("compiled_at: ").append(yamlQuote(Instant.ofEpochMilli(compiledAt).toString())).append('\n');
        sb.append("---\n\n");
        sb.append("# ").append(label).append(" — Knowledge Wiki Index\n\n");
        if (sorted.isEmpty()) {
            sb.append("_No wiki pages compiled yet._\n");
            return sb.toString();
        }
        sb.append("Use `kb_get_wiki_page` with any page slug below to inspect full details, conflicts, and Layer 1 sources.\n\n");
        for (WikiPage page : sorted) {
            String title = isBlank(page.getTitle()) ? page.getSlug() : page.getTitle().trim();
            sb.append("- [[").append(page.getSlug()).append('|').append(title).append("]]");
            if (page.isHumanEdited()) {
                sb.append(" `[human-edited]`");
            }
            if (page.getConflicts() != null && !page.getConflicts().isEmpty()) {
                sb.append(" `[!warning: ").append(page.getConflicts().size()).append(" conflict(s)]`");
            }
            if (page.getAliases() != null && !page.getAliases().isEmpty()) {
                sb.append(" (aliases: ").append(joinCompact(page.getAliases(), 4)).append(')');
            }
            if (!isBlank(page.getSummary())) {
                sb.append(": ").append(singleLine(page.getSummary(), 140));
            }
            if (page.getOutboundLinks() != null && !page.getOutboundLinks().isEmpty()) {
                sb.append(" -> ");
                int limit = Math.min(4, page.getOutboundLinks().size());
                for (int i = 0; i < limit; i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append("[[").append(page.getOutboundLinks().get(i)).append("]]");
                }
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    /**
     * Appends (or refreshes in-place) a clearly demarcated non-destructive proposal block at the end
     * of a {@code humanEdited=true} page without ever altering human-authored prose above it.
     */
    public static String appendNonDestructiveProposal(String existingBody,
                                                      String proposedBody,
                                                      List<String> newConflicts,
                                                      int wikiRevision) {
        String base = existingBody == null ? "" : existingBody.replace("\r\n", "\n");
        int startIdx = base.indexOf(PROPOSED_UPDATE_START);
        int endIdx = base.indexOf(PROPOSED_UPDATE_END);
        String humanPart;
        if (startIdx >= 0 && endIdx > startIdx) {
            humanPart = (base.substring(0, startIdx) + base.substring(endIdx + PROPOSED_UPDATE_END.length())).trim();
        } else {
            humanPart = base.trim();
        }

        if (isBlank(proposedBody) && (newConflicts == null || newConflicts.isEmpty())) {
            return humanPart;
        }

        StringBuilder block = new StringBuilder();
        if (!humanPart.isEmpty()) {
            block.append(humanPart).append("\n\n");
        }
        block.append(PROPOSED_UPDATE_START).append('\n');
        block.append("> [!note] AI4J Proposed Update (Revision ").append(wikiRevision)
                .append(" — Human-edited page preserved)\n");
        if (!isBlank(proposedBody)) {
            String[] lines = proposedBody.replace("\r\n", "\n").trim().split("\n");
            for (String line : lines) {
                block.append("> ").append(line).append('\n');
            }
        }
        if (newConflicts != null && !newConflicts.isEmpty()) {
            for (String conflict : newConflicts) {
                if (!isBlank(conflict)) {
                    block.append("> [!warning] Conflict: ").append(singleLine(conflict, 200)).append('\n');
                }
            }
        }
        block.append(PROPOSED_UPDATE_END);
        return block.toString();
    }

    private static List<String> extractOutboundLinks(List<ObsidianMarkdownParser.WikiLink> links, String selfSlug) {
        if (links == null || links.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> targets = new LinkedHashSet<String>();
        for (ObsidianMarkdownParser.WikiLink link : links) {
            if (link == null || isBlank(link.getTarget())) {
                continue;
            }
            String slug = slugify(link.getTarget());
            if (!slug.equals(selfSlug)) {
                targets.add(slug);
            }
        }
        return new ArrayList<String>(targets);
    }

    private static List<String> extractWarningCallouts(String body) {
        if (isBlank(body)) {
            return Collections.emptyList();
        }
        List<String> conflicts = new ArrayList<String>();
        String[] lines = body.replace("\r\n", "\n").split("\n");
        StringBuilder current = null;
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("> [!warning]")) {
                if (current != null && current.length() > 0) {
                    conflicts.add(current.toString().trim());
                }
                current = new StringBuilder();
                String rest = trimmed.substring("> [!warning]".length()).trim();
                if (!rest.isEmpty() && !"Potential Conflict".equalsIgnoreCase(rest)) {
                    current.append(rest);
                }
            } else if (current != null && trimmed.startsWith(">")) {
                String content = trimmed.substring(1).trim();
                if (!content.isEmpty()) {
                    if (current.length() > 0) {
                        current.append(' ');
                    }
                    current.append(content);
                }
            } else if (current != null) {
                if (current.length() > 0) {
                    conflicts.add(current.toString().trim());
                }
                current = null;
            }
        }
        if (current != null && current.length() > 0) {
            conflicts.add(current.toString().trim());
        }
        return conflicts;
    }

    private static List<WikiSourceCitation> extractSourceCitations(String body) {
        if (isBlank(body)) {
            return Collections.emptyList();
        }
        List<WikiSourceCitation> citations = new ArrayList<WikiSourceCitation>();
        String[] lines = body.replace("\r\n", "\n").split("\n");
        for (String line : lines) {
            Matcher matcher = SOURCE_LINE_PATTERN.matcher(line.trim());
            if (matcher.matches()) {
                citations.add(WikiSourceCitation.builder()
                        .citationId(matcher.group(1))
                        .sourceName(matcher.group(2))
                        .documentId(matcher.group(3))
                        .startOffset(parseIntOrNull(matcher.group(4)))
                        .endOffset(parseIntOrNull(matcher.group(5)))
                        .excerpt(isBlank(matcher.group(6)) ? null : matcher.group(6).trim())
                        .build());
            }
        }
        return citations;
    }

    private static String extractLeadSummary(String body) {
        if (isBlank(body)) {
            return null;
        }
        String[] lines = body.replace("\r\n", "\n").split("\n");
        boolean inCallout = false;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                inCallout = false;
                continue;
            }
            if (trimmed.startsWith("#") || trimmed.startsWith("<!--")) {
                inCallout = false;
                continue;
            }
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("> [!")) {
                inCallout = true;
                continue;
            }
            if (inCallout) {
                if (trimmed.startsWith(">")) {
                    continue;
                }
                inCallout = false;
            }
            if (trimmed.startsWith(">")) {
                String text = trimmed.substring(1).trim();
                if (!text.isEmpty()) {
                    return singleLine(text, 200);
                }
                continue;
            }
            return singleLine(trimmed, 200);
        }
        return null;
    }

    private static boolean hasSourcesHeading(String body) {
        if (isBlank(body)) {
            return false;
        }
        String[] lines = body.split("\n", -1);
        for (String line : lines) {
            if ("## Sources".equalsIgnoreCase(line.trim())) {
                return true;
            }
        }
        return false;
    }

    private static String appendMissingCitationsToSourcesSection(String body, List<WikiSourceCitation> citations) {
        List<WikiSourceCitation> existing = extractSourceCitations(body);
        Set<String> existingDocIds = new LinkedHashSet<String>();
        Set<String> existingCitationIds = new LinkedHashSet<String>();
        for (WikiSourceCitation c : existing) {
            if (c != null) {
                if (!isBlank(c.getDocumentId())) {
                    existingDocIds.add(c.getDocumentId().trim());
                }
                if (!isBlank(c.getCitationId())) {
                    existingCitationIds.add(c.getCitationId().trim().toUpperCase(Locale.ROOT));
                }
            }
        }

        List<String> missingLines = new ArrayList<String>();
        for (int i = 0; i < citations.size(); i++) {
            WikiSourceCitation citation = citations.get(i);
            if (citation == null) {
                continue;
            }
            String docId = isBlank(citation.getDocumentId()) ? null : citation.getDocumentId().trim();
            String cid = isBlank(citation.getCitationId())
                    ? "S" + (i + 1)
                    : citation.getCitationId().trim().toUpperCase(Locale.ROOT);
            boolean alreadyPresent = (docId != null && existingDocIds.contains(docId))
                    || existingCitationIds.contains(cid);
            if (!alreadyPresent) {
                missingLines.add(formatCitationLine(citation, i));
                if (docId != null) {
                    existingDocIds.add(docId);
                }
                existingCitationIds.add(cid);
            }
        }

        if (missingLines.isEmpty()) {
            return body;
        }

        String[] lines = body.split("\n", -1);
        int sourcesHeadingIdx = -1;
        for (int i = 0; i < lines.length; i++) {
            if ("## Sources".equalsIgnoreCase(lines[i].trim())) {
                sourcesHeadingIdx = i;
                break;
            }
        }
        if (sourcesHeadingIdx < 0) {
            return body;
        }

        int sectionEnd = sourcesHeadingIdx;
        int cursor = sourcesHeadingIdx + 1;
        while (cursor < lines.length) {
            String trimmed = lines[cursor].trim();
            if (trimmed.startsWith("#") || trimmed.startsWith(PROPOSED_UPDATE_START)) {
                break;
            }
            if (!trimmed.isEmpty()) {
                sectionEnd = cursor;
            }
            cursor++;
        }

        StringBuilder rebuilt = new StringBuilder();
        for (int i = 0; i <= sectionEnd; i++) {
            if (i > 0) {
                rebuilt.append('\n');
            }
            rebuilt.append(lines[i]);
        }
        if (sectionEnd == sourcesHeadingIdx) {
            rebuilt.append('\n');
        }
        for (String missingLine : missingLines) {
            rebuilt.append('\n').append(missingLine);
        }
        for (int i = sectionEnd + 1; i < lines.length; i++) {
            rebuilt.append('\n').append(lines[i]);
        }
        return rebuilt.toString();
    }

    private static String formatCitationLine(WikiSourceCitation citation, int fallbackIndex) {
        String cid = isBlank(citation.getCitationId()) ? "S" + (fallbackIndex + 1) : citation.getCitationId().trim();
        String sourceName = isBlank(citation.getSourceName()) ? "unknown" : citation.getSourceName().trim();
        String docId = isBlank(citation.getDocumentId()) ? "unknown" : citation.getDocumentId().trim();
        StringBuilder sb = new StringBuilder();
        sb.append("- [").append(cid).append("] `").append(sourceName).append("` (doc: `").append(docId).append('`');
        if (citation.getStartOffset() != null && citation.getEndOffset() != null) {
            sb.append(", offset: ").append(citation.getStartOffset()).append("..").append(citation.getEndOffset());
        }
        sb.append(')');
        if (!isBlank(citation.getExcerpt())) {
            sb.append(" — ").append(singleLine(citation.getExcerpt(), 160));
        }
        return sb.toString();
    }

    private static void appendYamlList(StringBuilder sb, String key, List<String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        List<String> clean = new ArrayList<String>();
        for (String v : values) {
            if (!isBlank(v)) {
                clean.add(v.trim());
            }
        }
        if (clean.isEmpty()) {
            return;
        }
        sb.append(key).append(":\n");
        for (String v : clean) {
            sb.append("  - ").append(yamlQuote(v)).append('\n');
        }
    }

    private static String yamlQuote(String value) {
        String escaped = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
        return "\"" + escaped + "\"";
    }

    private static boolean startsWithH1(String body) {
        return body != null && (body.startsWith("# ") || body.startsWith("#\t"));
    }

    private static List<String> parseCsvOrListProperty(String raw) {
        if (isBlank(raw)) {
            return Collections.emptyList();
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length() >= 2) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        String[] parts = trimmed.split(",");
        List<String> result = new ArrayList<String>();
        for (String part : parts) {
            if (!isBlank(part)) {
                String cleaned = part.trim();
                if (cleaned.length() >= 2
                        && ((cleaned.startsWith("\"") && cleaned.endsWith("\""))
                        || (cleaned.startsWith("'") && cleaned.endsWith("'")))) {
                    cleaned = cleaned.substring(1, cleaned.length() - 1).trim();
                }
                if (!isBlank(cleaned)) {
                    result.add(cleaned);
                }
            }
        }
        return result;
    }

    private static Long parseUpdatedAt(String updated, String fallback) {
        String candidate = isBlank(updated) ? fallback : updated;
        if (isBlank(candidate)) {
            return null;
        }
        try {
            return Long.valueOf(Instant.parse(candidate.trim()).toEpochMilli());
        } catch (Exception ignored) {
            try {
                return Long.valueOf(Long.parseLong(candidate.trim()));
            } catch (NumberFormatException ignoredAgain) {
                return null;
            }
        }
    }

    private static Integer parseIntOrNull(String value) {
        if (isBlank(value)) {
            return null;
        }
        try {
            return Integer.valueOf(Integer.parseInt(value.trim()));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String joinCompact(List<String> values, int maxItems) {
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (String v : values) {
            if (isBlank(v)) {
                continue;
            }
            if (count > 0) {
                sb.append(", ");
            }
            sb.append(v.trim());
            count++;
            if (count >= maxItems) {
                break;
            }
        }
        return sb.toString();
    }

    private static String singleLine(String text, int maxChars) {
        String collapsed = text.replaceAll("\\s+", " ").trim();
        if (collapsed.length() <= maxChars) {
            return collapsed;
        }
        return collapsed.substring(0, Math.max(0, maxChars - 3)).trim() + "...";
    }

    private static boolean isAsciiAlphaNum(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9');
    }

    private static boolean isCjk(char ch) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(ch);
        return Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS.equals(block)
                || Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A.equals(block)
                || Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS.equals(block);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}

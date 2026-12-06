package io.github.lnyocly.ai4j.rag.wiki;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.codec.JsonCodecException;
import io.github.lnyocly.ai4j.model.Message;
import io.github.lnyocly.ai4j.model.MessageRole;
import io.github.lnyocly.ai4j.model.ModelItem;
import io.github.lnyocly.ai4j.model.ModelResult;
import io.github.lnyocly.ai4j.rag.ingestion.ObsidianMarkdownParser;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPage;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiSourceCitation;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiSourceDoc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prompts and lenient JSON response parser for LLM-assisted Knowledge Wiki compilation.
 */
public final class KnowledgeWikiPrompts {

    private static final Pattern CITATION_REF_PATTERN = Pattern.compile("\\[S(\\d+)\\]");
    private static final Pattern STRICT_CITATION_ID_PATTERN = Pattern.compile("^S\\d+$");

    private KnowledgeWikiPrompts() {
    }

    public static String buildSystemPrompt(String language) {
        String langInstruction = isBlank(language)
                ? "Write Wiki pages in the primary language of the source documents."
                : "Write Wiki pages in language: " + language.trim() + ".";
        return "You are an Anthropic-style Knowledge Wiki compiler. "
                + "Synthesize source documents into clean, cross-linked, Obsidian-compatible concept/topic pages. "
                + langInstruction + " "
                + "Rules:\n"
                + "1. Ground every factual claim in the provided Layer 1 sources using inline citations like [S1], [S2].\n"
                + "2. Cross-link related pages using Obsidian wikilinks [[slug|Title]].\n"
                + "3. When two sources disagree or contradict each other, NEVER silently pick one; record the contradiction in the page's \"conflicts\" array and include a > [!warning] callout.\n"
                + "4. Reuse existing page slugs when updating existing topics.\n"
                + "5. Return strict JSON only without markdown fences using schema:\n"
                + "{\"pages\":[{\"slug\":\"topic-slug\",\"title\":\"Topic Title\",\"aliases\":[\"Alias\"],\"tags\":[\"tag\"],"
                + "\"summary\":\"1-sentence overview\",\"markdownBody\":\"Markdown prose with [[slug|Title]] and [S1] citations\","
                + "\"outboundLinks\":[\"other-slug\"],\"sourceRefs\":[\"S1\",\"S2\"],\"conflicts\":[\"Conflict description if any\"]}]}";
    }

    public static String buildBatchUserPrompt(String datasetName,
                                              List<WikiSourceDoc> batch,
                                              Map<String, WikiPage> existingPages,
                                              int maxPages) {
        StringBuilder sb = new StringBuilder();
        sb.append("Knowledge Base: ").append(isBlank(datasetName) ? "Default" : datasetName.trim()).append('\n');
        sb.append("Max wiki pages budget: ").append(Math.max(1, maxPages)).append("\n\n");

        if (existingPages != null && !existingPages.isEmpty()) {
            sb.append("Existing Wiki catalog (reuse slugs where appropriate):\n");
            int listed = 0;
            for (WikiPage page : existingPages.values()) {
                if (page == null || isBlank(page.getSlug())) {
                    continue;
                }
                sb.append("- ").append(page.getSlug()).append(" | ").append(page.getTitle());
                if (page.isHumanEdited()) {
                    sb.append(" [HUMAN_EDITED]");
                }
                if (!isBlank(page.getSummary())) {
                    sb.append(": ").append(truncate(page.getSummary(), 100));
                }
                sb.append('\n');
                if (++listed >= 30) {
                    break;
                }
            }
            sb.append('\n');
        }

        sb.append("Source documents to compile:\n\n");
        if (batch != null) {
            for (int i = 0; i < batch.size(); i++) {
                WikiSourceDoc doc = batch.get(i);
                if (doc == null) {
                    continue;
                }
                String refId = "S" + (i + 1);
                String name = isBlank(doc.getSourceName()) ? doc.getDocumentId() : doc.getSourceName();
                sb.append('[').append(refId).append("] documentId=").append(doc.getDocumentId())
                        .append(" | sourceName=").append(name);
                if (!isBlank(doc.getTitle())) {
                    sb.append(" | title=").append(doc.getTitle().trim());
                }
                sb.append('\n');
                if (doc.getAliases() != null && !doc.getAliases().isEmpty()) {
                    sb.append("Aliases: ").append(doc.getAliases()).append('\n');
                }
                if (doc.getTags() != null && !doc.getTags().isEmpty()) {
                    sb.append("Tags: ").append(doc.getTags()).append('\n');
                }
                sb.append("Content:\n").append(doc.getContent() == null ? "" : doc.getContent().trim()).append("\n\n");
            }
        }
        sb.append("Return JSON only.");
        return sb.toString();
    }

    public static List<WikiPage> parseCompileResponse(String rawOutput, List<WikiSourceDoc> batch) {
        if (isBlank(rawOutput)) {
            return Collections.emptyList();
        }
        JsonNode root;
        try {
            root = JsonCodec.readTreeLenient(rawOutput);
        } catch (JsonCodecException ignored) {
            return Collections.emptyList();
        }
        if (root == null || !root.isObject()) {
            return Collections.emptyList();
        }
        JsonNode pagesNode = root.get("pages");
        if (pagesNode == null || !pagesNode.isArray()) {
            return Collections.emptyList();
        }

        Map<String, WikiSourceDoc> batchByRef = new LinkedHashMap<String, WikiSourceDoc>();
        Map<String, WikiSourceDoc> batchByDocId = new LinkedHashMap<String, WikiSourceDoc>();
        Map<String, String> batchRefByDocId = new LinkedHashMap<String, String>();
        if (batch != null) {
            for (int i = 0; i < batch.size(); i++) {
                WikiSourceDoc doc = batch.get(i);
                if (doc == null) {
                    continue;
                }
                String batchRef = "S" + (i + 1);
                batchByRef.put(batchRef, doc);
                if (!isBlank(doc.getDocumentId())) {
                    String trimmedDocId = doc.getDocumentId().trim();
                    batchByDocId.put(trimmedDocId, doc);
                    batchRefByDocId.put(trimmedDocId, batchRef);
                }
            }
        }

        List<WikiPage> result = new ArrayList<WikiPage>();
        for (JsonNode item : pagesNode) {
            if (item == null || !item.isObject()) {
                continue;
            }
            String title = textField(item, "title", "name");
            String rawSlug = textField(item, "slug", "id");
            String slug = KnowledgeWikiMarkdownCodec.slugify(isBlank(rawSlug) ? title : rawSlug);
            if (isBlank(title)) {
                title = slug;
            }
            String summary = textField(item, "summary", "description");
            String body = textField(item, "markdownBody", "markdown_body", "body", "content");
            if (body == null) {
                body = "";
            }
            List<String> aliases = stringArray(item, "aliases");
            List<String> tags = stringArray(item, "tags");
            List<String> conflicts = stringArray(item, "conflicts", "warnings");

            Set<String> links = new LinkedHashSet<String>();
            for (String explicit : stringArray(item, "outboundLinks", "outbound_links", "links")) {
                String normalizedLink = KnowledgeWikiMarkdownCodec.slugify(explicit);
                if (!normalizedLink.equals(slug)) {
                    links.add(normalizedLink);
                }
            }
            ObsidianMarkdownParser.ParsedDocument bodyParsed = ObsidianMarkdownParser.parse(body);
            for (ObsidianMarkdownParser.WikiLink wl : bodyParsed.getWikilinks()) {
                if (wl != null && !isBlank(wl.getTarget())) {
                    String normalizedLink = KnowledgeWikiMarkdownCodec.slugify(wl.getTarget());
                    if (!normalizedLink.equals(slug)) {
                        links.add(normalizedLink);
                    }
                }
            }

            Set<String> referencedIds = new LinkedHashSet<String>();
            for (String ref : stringArray(item, "sourceRefs", "source_refs", "sources", "sourceDocIds")) {
                referencedIds.add(ref.trim());
            }
            Matcher matcher = CITATION_REF_PATTERN.matcher(body);
            while (matcher.find()) {
                referencedIds.add("S" + matcher.group(1));
            }
            if (referencedIds.isEmpty() && !batchByRef.isEmpty()) {
                referencedIds.addAll(batchByRef.keySet());
            }

            List<WikiSourceCitation> citations = new ArrayList<WikiSourceCitation>();
            Set<String> sourceDocIds = new LinkedHashSet<String>();
            Set<String> usedCitationIds = new LinkedHashSet<String>();
            int citationSeq = 1;
            for (String ref : referencedIds) {
                String trimmedRef = trimToNull(ref);
                if (trimmedRef == null) {
                    continue;
                }
                String upperRef = trimmedRef.toUpperCase(Locale.ROOT);
                boolean isStrictCitationRef = STRICT_CITATION_ID_PATTERN.matcher(upperRef).matches();
                WikiSourceDoc doc = isStrictCitationRef ? batchByRef.get(upperRef) : null;
                if (doc == null) {
                    doc = batchByDocId.get(trimmedRef);
                }
                if (doc == null) {
                    continue;
                }
                String docId = isBlank(doc.getDocumentId()) ? "doc-" + citationSeq : doc.getDocumentId().trim();
                if (!sourceDocIds.add(docId)) {
                    continue;
                }
                String cid;
                if (isStrictCitationRef && batchByRef.containsKey(upperRef)) {
                    cid = upperRef;
                } else if (batchRefByDocId.containsKey(docId)) {
                    cid = batchRefByDocId.get(docId);
                } else {
                    cid = "S" + citationSeq;
                }
                while (usedCitationIds.contains(cid)) {
                    citationSeq++;
                    cid = "S" + citationSeq;
                }
                usedCitationIds.add(cid);
                String content = doc.getContent() == null ? "" : doc.getContent().trim();
                int endOffset = Math.min(content.length(), 200);
                citations.add(WikiSourceCitation.builder()
                        .citationId(cid)
                        .documentId(docId)
                        .sourceName(isBlank(doc.getSourceName()) ? docId : doc.getSourceName().trim())
                        .startOffset(Integer.valueOf(0))
                        .endOffset(Integer.valueOf(endOffset))
                        .excerpt(truncate(content, 160))
                        .build());
                citationSeq++;
            }

            result.add(WikiPage.builder()
                    .slug(slug)
                    .title(title.trim())
                    .aliases(aliases)
                    .tags(tags)
                    .summary(summary)
                    .markdownBody(body.trim())
                    .outboundLinks(new ArrayList<String>(links))
                    .citations(citations)
                    .sourceDocIds(new ArrayList<String>(sourceDocIds))
                    .conflicts(conflicts)
                    .humanEdited(false)
                    .build());
        }
        return result;
    }

    public static String extractAssistantText(ModelResult result) {
        if (result == null || result.getItems() == null) {
            return null;
        }
        String fallback = null;
        for (ModelItem item : result.getItems()) {
            if (!(item instanceof Message)) {
                continue;
            }
            Message message = (Message) item;
            String text = trimToNull(message.textContent());
            if (text == null) {
                continue;
            }
            if (message.getRole() == MessageRole.ASSISTANT) {
                return text;
            }
            if (fallback == null) {
                fallback = text;
            }
        }
        return fallback;
    }

    private static String textField(JsonNode node, String... names) {
        for (String name : names) {
            JsonNode child = node.get(name);
            if (child != null && child.isTextual()) {
                String value = trimToNull(child.asText());
                if (value != null) {
                    return value;
                }
            }
        }
        return null;
    }

    private static List<String> stringArray(JsonNode node, String... names) {
        for (String name : names) {
            JsonNode child = node.get(name);
            if (child != null && child.isArray()) {
                Set<String> items = new LinkedHashSet<String>();
                for (JsonNode elem : child) {
                    if (elem != null && elem.isTextual()) {
                        String val = trimToNull(elem.asText());
                        if (val != null) {
                            items.add(val);
                        }
                    }
                }
                return new ArrayList<String>(items);
            }
        }
        return Collections.emptyList();
    }

    private static String truncate(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        String single = text.replaceAll("\\s+", " ").trim();
        if (single.length() <= maxChars) {
            return single;
        }
        return single.substring(0, Math.max(0, maxChars - 3)).trim() + "...";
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
}

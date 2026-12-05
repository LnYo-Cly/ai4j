package io.github.lnyocly.ai4j.rag.wiki;

import io.github.lnyocly.ai4j.rag.ingestion.ObsidianMarkdownParser;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPage;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiSourceDoc;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiStrategy;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * Knowledge Wiki link-graph navigator and adaptive retrieval strategy router.
 *
 * <p>Builds outbound and backlink adjacency maps across {@link WikiPage}s and optional Obsidian
 * {@link WikiSourceDoc}s, supports multi-hop / 1-hop neighbor traversal, and recommends the optimal
 * retrieval strategy ({@link WikiStrategy#DIRECT_CONTEXT} for &lt;= 30,000 chars,
 * {@link WikiStrategy#WIKI_INDEX} when a compiled Wiki is present, else
 * {@link WikiStrategy#HYBRID_OR_BM25}).</p>
 */
public class WikiGraphNavigator {

    public static final long DIRECT_CONTEXT_CHAR_THRESHOLD = 30_000L;

    private final Map<String, WikiPage> pagesBySlug;
    private final Map<String, String> aliasIndex;
    private final Map<String, Set<String>> outboundBySlug;
    private final Map<String, Set<String>> backlinksBySlug;

    private WikiGraphNavigator(Map<String, WikiPage> pagesBySlug,
                               Map<String, String> aliasIndex,
                               Map<String, Set<String>> outboundBySlug,
                               Map<String, Set<String>> backlinksBySlug) {
        this.pagesBySlug = pagesBySlug;
        this.aliasIndex = aliasIndex;
        this.outboundBySlug = outboundBySlug;
        this.backlinksBySlug = backlinksBySlug;
    }

    /**
     * Recommends the adaptive retrieval strategy for a knowledge base.
     *
     * <ul>
     *     <li>{@code totalChars <= 30_000} -&gt; {@link WikiStrategy#DIRECT_CONTEXT}</li>
     *     <li>{@code hasCompiledWiki == true} -&gt; {@link WikiStrategy#WIKI_INDEX}</li>
     *     <li>Otherwise -&gt; {@link WikiStrategy#HYBRID_OR_BM25}</li>
     * </ul>
     */
    public static WikiStrategy recommendStrategy(long totalChars, boolean hasCompiledWiki, boolean hasEmbedding) {
        if (totalChars <= DIRECT_CONTEXT_CHAR_THRESHOLD) {
            return WikiStrategy.DIRECT_CONTEXT;
        }
        if (hasCompiledWiki) {
            return WikiStrategy.WIKI_INDEX;
        }
        return WikiStrategy.HYBRID_OR_BM25;
    }

    public static WikiGraphNavigator fromPages(Collection<WikiPage> pages) {
        return fromPagesAndSources(pages, Collections.<WikiSourceDoc>emptyList());
    }

    public static WikiGraphNavigator fromPagesAndSources(Collection<WikiPage> pages,
                                                         Collection<WikiSourceDoc> obsidianSources) {
        Map<String, WikiPage> pageMap = new LinkedHashMap<String, WikiPage>();
        Map<String, String> aliasMap = new LinkedHashMap<String, String>();
        Map<String, Set<String>> outbound = new LinkedHashMap<String, Set<String>>();
        Map<String, Set<String>> backlinks = new LinkedHashMap<String, Set<String>>();

        if (pages != null) {
            for (WikiPage page : pages) {
                if (page == null || isBlank(page.getSlug())) {
                    continue;
                }
                String slug = page.getSlug().trim();
                pageMap.put(slug, page);
                ensureNode(slug, outbound, backlinks);
                registerAlias(aliasMap, slug, slug);
                registerAlias(aliasMap, page.getTitle(), slug);
                if (page.getAliases() != null) {
                    for (String alias : page.getAliases()) {
                        registerAlias(aliasMap, alias, slug);
                    }
                }
            }
        }

        if (obsidianSources != null) {
            for (WikiSourceDoc source : obsidianSources) {
                if (source == null) {
                    continue;
                }
                ObsidianMarkdownParser.ParsedDocument parsed = ObsidianMarkdownParser.parse(source.getContent());
                String title = firstNonBlank(source.getTitle(), parsed.getTitle(), source.getSourceName(), source.getDocumentId());
                String slug = KnowledgeWikiMarkdownCodec.slugify(title);
                ensureNode(slug, outbound, backlinks);
                registerAlias(aliasMap, slug, slug);
                registerAlias(aliasMap, title, slug);
                registerAlias(aliasMap, source.getSourceName(), slug);
                if (source.getAliases() != null) {
                    for (String alias : source.getAliases()) {
                        registerAlias(aliasMap, alias, slug);
                    }
                }
                if (parsed.getAliases() != null) {
                    for (String alias : parsed.getAliases()) {
                        registerAlias(aliasMap, alias, slug);
                    }
                }
            }
        }

        if (pages != null) {
            for (WikiPage page : pages) {
                if (page == null || isBlank(page.getSlug())) {
                    continue;
                }
                String fromSlug = page.getSlug().trim();
                if (page.getOutboundLinks() != null) {
                    for (String rawTarget : page.getOutboundLinks()) {
                        addEdge(fromSlug, rawTarget, aliasMap, outbound, backlinks);
                    }
                }
                if (!isBlank(page.getMarkdownBody())) {
                    ObsidianMarkdownParser.ParsedDocument parsed = ObsidianMarkdownParser.parse(page.getMarkdownBody());
                    for (ObsidianMarkdownParser.WikiLink link : parsed.getWikilinks()) {
                        if (link != null && !isBlank(link.getTarget())) {
                            addEdge(fromSlug, link.getTarget(), aliasMap, outbound, backlinks);
                        }
                    }
                }
            }
        }

        if (obsidianSources != null) {
            for (WikiSourceDoc source : obsidianSources) {
                if (source == null) {
                    continue;
                }
                ObsidianMarkdownParser.ParsedDocument parsed = ObsidianMarkdownParser.parse(source.getContent());
                String title = firstNonBlank(source.getTitle(), parsed.getTitle(), source.getSourceName(), source.getDocumentId());
                String fromSlug = resolveSlug(title, aliasMap);
                for (ObsidianMarkdownParser.WikiLink link : parsed.getWikilinks()) {
                    if (link != null && !isBlank(link.getTarget())) {
                        addEdge(fromSlug, link.getTarget(), aliasMap, outbound, backlinks);
                    }
                }
            }
        }

        return new WikiGraphNavigator(pageMap, aliasMap, outbound, backlinks);
    }

    public String resolveNodeSlug(String slugOrTitleOrAlias) {
        if (isBlank(slugOrTitleOrAlias)) {
            return null;
        }
        String trimmed = slugOrTitleOrAlias.trim();
        if (outboundBySlug.containsKey(trimmed)) {
            return trimmed;
        }
        String byAlias = aliasIndex.get(normalizeKey(trimmed));
        if (byAlias != null) {
            return byAlias;
        }
        String slugified = KnowledgeWikiMarkdownCodec.slugify(trimmed);
        if (outboundBySlug.containsKey(slugified)) {
            return slugified;
        }
        return aliasIndex.get(normalizeKey(slugified));
    }

    public Set<String> outbound(String slug) {
        String resolved = resolveNodeSlug(slug);
        if (resolved == null) {
            return Collections.emptySet();
        }
        Set<String> links = outboundBySlug.get(resolved);
        return links == null ? Collections.<String>emptySet() : Collections.unmodifiableSet(links);
    }

    public Set<String> backlinks(String slug) {
        String resolved = resolveNodeSlug(slug);
        if (resolved == null) {
            return Collections.emptySet();
        }
        Set<String> links = backlinksBySlug.get(resolved);
        return links == null ? Collections.<String>emptySet() : Collections.unmodifiableSet(links);
    }

    public List<String> neighbors(String slug) {
        return neighbors(slug, 1);
    }

    /**
     * Traverses both outbound links and backlinks up to {@code maxDepth} hops (default 1-hop)
     * in deterministic BFS order, excluding the origin slug.
     */
    public List<String> neighbors(String slug, int maxDepth) {
        if (maxDepth <= 0) {
            return Collections.emptyList();
        }
        String origin = resolveNodeSlug(slug);
        if (origin == null) {
            return Collections.emptyList();
        }

        Set<String> visited = new LinkedHashSet<String>();
        visited.add(origin);
        List<String> discovered = new ArrayList<String>();
        Queue<String> queue = new ArrayDeque<String>();
        Queue<Integer> depths = new ArrayDeque<Integer>();
        queue.add(origin);
        depths.add(Integer.valueOf(0));

        while (!queue.isEmpty()) {
            String current = queue.poll();
            int depth = depths.poll().intValue();
            if (depth >= maxDepth) {
                continue;
            }
            Set<String> adjacent = new LinkedHashSet<String>();
            Set<String> out = outboundBySlug.get(current);
            if (out != null) {
                adjacent.addAll(out);
            }
            Set<String> in = backlinksBySlug.get(current);
            if (in != null) {
                adjacent.addAll(in);
            }
            for (String next : adjacent) {
                if (visited.add(next)) {
                    discovered.add(next);
                    queue.add(next);
                    depths.add(Integer.valueOf(depth + 1));
                }
            }
        }
        return discovered;
    }

    public List<WikiPage> relatedPages(String slug, int maxDepth) {
        List<String> slugs = neighbors(slug, maxDepth);
        if (slugs.isEmpty()) {
            return Collections.emptyList();
        }
        List<WikiPage> result = new ArrayList<WikiPage>();
        for (String neighborSlug : slugs) {
            WikiPage page = pagesBySlug.get(neighborSlug);
            if (page != null) {
                result.add(page);
            }
        }
        return result;
    }

    public Set<String> allNodes() {
        return Collections.unmodifiableSet(outboundBySlug.keySet());
    }

    private static void addEdge(String fromSlug,
                                String rawTarget,
                                Map<String, String> aliasMap,
                                Map<String, Set<String>> outbound,
                                Map<String, Set<String>> backlinks) {
        if (isBlank(fromSlug) || isBlank(rawTarget)) {
            return;
        }
        String targetSlug = resolveSlug(rawTarget, aliasMap);
        if (isBlank(targetSlug) || targetSlug.equals(fromSlug)) {
            return;
        }
        ensureNode(fromSlug, outbound, backlinks);
        ensureNode(targetSlug, outbound, backlinks);
        outbound.get(fromSlug).add(targetSlug);
        backlinks.get(targetSlug).add(fromSlug);
    }

    private static String resolveSlug(String raw, Map<String, String> aliasMap) {
        String key = normalizeKey(raw);
        String mapped = aliasMap.get(key);
        if (mapped != null) {
            return mapped;
        }
        String slugified = KnowledgeWikiMarkdownCodec.slugify(raw);
        String mappedSlug = aliasMap.get(normalizeKey(slugified));
        return mappedSlug != null ? mappedSlug : slugified;
    }

    private static void ensureNode(String slug,
                                   Map<String, Set<String>> outbound,
                                   Map<String, Set<String>> backlinks) {
        if (!outbound.containsKey(slug)) {
            outbound.put(slug, new LinkedHashSet<String>());
        }
        if (!backlinks.containsKey(slug)) {
            backlinks.put(slug, new LinkedHashSet<String>());
        }
    }

    private static void registerAlias(Map<String, String> aliasMap, String alias, String slug) {
        if (isBlank(alias) || isBlank(slug)) {
            return;
        }
        String normalized = normalizeKey(alias);
        if (!aliasMap.containsKey(normalized)) {
            aliasMap.put(normalized, slug);
        }
        String slugKey = normalizeKey(KnowledgeWikiMarkdownCodec.slugify(alias));
        if (!aliasMap.containsKey(slugKey)) {
            aliasMap.put(slugKey, slug);
        }
    }

    private static String normalizeKey(String value) {
        String trimmed = value.trim();
        if (trimmed.toLowerCase(Locale.ROOT).endsWith(".md")) {
            trimmed = trimmed.substring(0, trimmed.length() - 3).trim();
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (!isBlank(v)) {
                return v.trim();
            }
        }
        return "";
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}

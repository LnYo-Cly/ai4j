package io.github.lnyocly.ai4j.cli.plugin;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Curated official plugin catalog mirrored from {@code LnYo-Cly/ai4j-plugins/registry.json}.
 * Keeps AI4J Studio and {@code ai4j plugin search} useful even offline while aligning 1:1
 * with the live remote registry index.
 */
public final class OfficialPluginRegistryCatalog {

    public static final String OFFICIAL_REGISTRY_ID = "ai4j-official";
    public static final String OFFICIAL_REGISTRY_NAME = "AI4J Official Plugins";
    public static final String OFFICIAL_REGISTRY_URL =
            "https://raw.githubusercontent.com/LnYo-Cly/ai4j-plugins/main/registry.json";

    private OfficialPluginRegistryCatalog() {
    }

    static String resolveInstallSource(String id) {
        if (id == null) {
            return null;
        }
        String key = id.trim().toLowerCase(java.util.Locale.ROOT);
        if ("jina-reader".equals(key)) {
            return "https://github.com/LnYo-Cly/ai4j-plugins/tree/main/plugins/jina-reader";
        }
        if ("bocha-search".equals(key)) {
            return "https://github.com/LnYo-Cly/ai4j-plugins/tree/main/plugins/bocha-search";
        }
        if ("tavily-search".equals(key)) {
            return "https://github.com/LnYo-Cly/ai4j-plugins/tree/main/plugins/tavily-search";
        }
        if ("github-ops".equals(key)) {
            return "https://github.com/LnYo-Cly/ai4j-plugins/tree/main/plugins/github-ops";
        }
        if ("do-anything".equals(key)) {
            return "https://github.com/LnYo-Cly/ai4j-plugins/tree/main/plugins/do-anything";
        }
        if ("dynamic-workflow".equals(key)) {
            return "https://repo1.maven.org/maven2/io/github/lnyo-cly/community/ai4j-plugin-dynamic-workflow/1.0.0/ai4j-plugin-dynamic-workflow-1.0.0.jar";
        }
        if ("you-search".equals(key)) {
            return "https://repo1.maven.org/maven2/io/github/lnyo-cly/community/ai4j-plugin-you-search/1.0.0/ai4j-plugin-you-search-1.0.0.jar";
        }
        return null;
    }

    static void appendOfficialEntries(List<Map<String, Object>> catalog, Set<String> installedIds) {
        catalog.add(entry(
                "jina-reader",
                "Jina Reader",
                "1.0.0",
                "official",
                "Convert any public http/https web page to clean LLM-friendly Markdown via Jina Reader (works keyless out of the box).",
                Arrays.asList("TOOL", "COMMAND", "SKILL", "PROMPT"),
                "https://github.com/LnYo-Cly/ai4j-plugins/tree/main/plugins/jina-reader",
                installedIds
        ));
        catalog.add(entry(
                "bocha-search",
                "Bocha Search (博查搜索)",
                "1.0.0",
                "official",
                "Bocha AI Web Search optimized for Chinese and global web retrieval with clean summaries and URLs (BOCHA_API_KEY).",
                Arrays.asList("TOOL", "COMMAND", "SKILL", "PROMPT"),
                "https://github.com/LnYo-Cly/ai4j-plugins/tree/main/plugins/bocha-search",
                installedIds
        ));
        catalog.add(entry(
                "tavily-search",
                "Tavily Search",
                "1.0.0",
                "official",
                "Tavily AI Search for LLM-ready web and news grounding with direct answers and extracted content (TAVILY_API_KEY).",
                Arrays.asList("TOOL", "COMMAND", "SKILL", "PROMPT"),
                "https://github.com/LnYo-Cly/ai4j-plugins/tree/main/plugins/tavily-search",
                installedIds
        ));
        catalog.add(entry(
                "github-ops",
                "GitHub Ops",
                "1.0.0",
                "official",
                "Inspect GitHub repository metadata, open issues, pull requests, and releases (works keyless on public repos).",
                Arrays.asList("TOOL", "COMMAND", "SKILL", "PROMPT"),
                "https://github.com/LnYo-Cly/ai4j-plugins/tree/main/plugins/github-ops",
                installedIds
        ));
        catalog.add(entry(
                "do-anything",
                "do-anything (跨端测试与 RPA)",
                "1.0.0",
                "official",
                "Cross-layer E2E verification, hybrid 0-token/AI-heal RPA sessions (Web, Desktop, Android, HTTP, CLI, SQL, Redis), and offline HTML evidence reports powered by do-anything (da).",
                Arrays.asList("TOOL", "COMMAND", "SKILL", "PROMPT"),
                "https://github.com/LnYo-Cly/ai4j-plugins/tree/main/plugins/do-anything",
                installedIds
        ));
        catalog.add(entry(
                "dynamic-workflow",
                "Dynamic Workflow",
                "1.0.0",
                "official",
                "Host-mediated dynamic workflow orchestration plugin from LnYo-Cly/ai4j-plugins (Maven Central prebuilt JAR).",
                Arrays.asList("TOOL", "COMMAND", "SKILL", "PROMPT"),
                "https://repo1.maven.org/maven2/io/github/lnyo-cly/community/ai4j-plugin-dynamic-workflow/1.0.0/ai4j-plugin-dynamic-workflow-1.0.0.jar",
                installedIds
        ));
        catalog.add(entry(
                "you-search",
                "You.com Search",
                "1.0.0",
                "community",
                "You.com web search grounding plugin returning titled result snippets and URLs (YDC_API_KEY, Maven Central prebuilt JAR).",
                Arrays.asList("TOOL", "COMMAND", "SKILL", "PROMPT"),
                "https://repo1.maven.org/maven2/io/github/lnyo-cly/community/ai4j-plugin-you-search/1.0.0/ai4j-plugin-you-search-1.0.0.jar",
                installedIds
        ));
    }

    private static Map<String, Object> entry(String id,
                                             String name,
                                             String version,
                                             String tier,
                                             String description,
                                             List<String> capabilities,
                                             String installSource,
                                             Set<String> installedIds) {
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("id", id);
        item.put("name", name);
        item.put("version", version);
        item.put("tier", tier);
        item.put("description", description);
        item.put("capabilities", capabilities);
        item.put("installSource", installSource);
        item.put("registryUrl", OFFICIAL_REGISTRY_URL);
        item.put("installed", Boolean.valueOf(installedIds != null && installedIds.contains(id)));
        return item;
    }
}

package io.github.lnyocly.ai4j.a2ui.catalog;

import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Multi-catalog registry supporting A2UI v1.0 catalog negotiation and deterministic,
 * KV-cache-safe static Express prompt generation (D1).
 */
public class A2uiCatalogRegistry {

    private final Map<String, A2uiCatalog> catalogs = new ConcurrentHashMap<String, A2uiCatalog>();
    private final List<String> registrationOrder = new ArrayList<String>();
    private final Object orderLock = new Object();

    public A2uiCatalogRegistry() {
        register(A2uiBasicCatalog.instance());
    }

    public static A2uiCatalogRegistry withStudioDefaults() {
        A2uiCatalogRegistry registry = new A2uiCatalogRegistry();
        registry.register(A2uiStudioCatalog.instance());
        return registry;
    }

    public A2uiCatalogRegistry register(A2uiCatalog catalog) {
        if (catalog == null) {
            throw new IllegalArgumentException("catalog must not be null");
        }
        String id = catalog.getCatalogId();
        synchronized (orderLock) {
            if (!catalogs.containsKey(id)) {
                registrationOrder.add(id);
            }
            catalogs.put(id, catalog);
        }
        return this;
    }

    public A2uiCatalog get(String catalogId) {
        if (catalogId == null || catalogId.trim().isEmpty()) {
            return catalogs.get(A2uiVersion.BASIC_CATALOG_ID);
        }
        return catalogs.get(catalogId.trim());
    }

    public boolean contains(String catalogId) {
        return catalogId != null && catalogs.containsKey(catalogId.trim());
    }

    public List<String> registeredCatalogIds() {
        synchronized (orderLock) {
            return Collections.unmodifiableList(new ArrayList<String>(registrationOrder));
        }
    }

    /**
     * Resolves a component specification across explicit {@code componentCatalogId} or
     * surface default {@code surfaceCatalogId}. Returns {@code null} when unapproved.
     */
    public A2uiComponentSpec resolveComponent(String surfaceCatalogId,
                                              String componentCatalogId,
                                              String componentName) {
        if (componentName == null || componentName.trim().isEmpty()) {
            return null;
        }
        String effectiveCatalogId = (componentCatalogId != null && !componentCatalogId.trim().isEmpty())
                ? componentCatalogId.trim()
                : (surfaceCatalogId != null && !surfaceCatalogId.trim().isEmpty()
                        ? surfaceCatalogId.trim()
                        : A2uiVersion.BASIC_CATALOG_ID);
        A2uiCatalog catalog = catalogs.get(effectiveCatalogId);
        return catalog == null ? null : catalog.getComponent(componentName.trim());
    }

    /**
     * Intersects renderer-advertised catalog IDs with server-registered catalogs in deterministic order.
     */
    public List<String> negotiate(Collection<String> rendererCatalogIds) {
        if (rendererCatalogIds == null || rendererCatalogIds.isEmpty()) {
            return Collections.singletonList(A2uiVersion.BASIC_CATALOG_ID);
        }
        Set<String> negotiated = new LinkedHashSet<String>();
        for (String id : rendererCatalogIds) {
            if (id != null && catalogs.containsKey(id.trim())) {
                negotiated.add(id.trim());
            }
        }
        return Collections.unmodifiableList(new ArrayList<String>(negotiated));
    }

    /**
     * Builds a deterministic, static Express DSL prompt appendix for the given negotiated catalogs,
     * structured with XML sections, proactive visual guidance, explicit data schemas, and
     * parser-verified examples.
     *
     * <p>The output contains no timestamps, random IDs, or per-turn state so appending it once at
     * session startup preserves LLM Prompt KV-Cache hits (D1).</p>
     */
    public String buildStaticExpressPrompt(Collection<String> catalogIds) {
        List<String> targetIds = (catalogIds == null || catalogIds.isEmpty())
                ? registeredCatalogIds()
                : new ArrayList<String>(new LinkedHashSet<String>(catalogIds));

        Map<String, A2uiCatalog> ordered = new LinkedHashMap<String, A2uiCatalog>();
        for (String cid : targetIds) {
            A2uiCatalog cat = get(cid);
            if (cat != null) {
                ordered.put(cat.getCatalogId(), cat);
            }
        }
        boolean hasStudioCatalog = ordered.containsKey(A2uiVersion.STUDIO_CATALOG_ID);

        StringBuilder sb = new StringBuilder();
        sb.append("<a2ui_interface>\n");
        sb.append("<when_to_use>\n");
        sb.append("The host renders declarative A2UI 1.0 cards natively alongside your Markdown reply.\n");
        sb.append("Proactively emit an <a2ui title=\"...\">...</a2ui> block directly in the response (outside Markdown code fences, without waiting for the user to ask for A2UI) whenever structured visual presentation is clearer than plain prose:\n");
        sb.append("- Architecture overviews, multi-module or package breakdowns, API route matrices, environment comparisons, and test/gate tables: combine KeyValueMetric + DataTable.\n");
        sb.append("- Scan, build, coverage, or health dashboards: combine Row(KeyValueMetric, ...), ProgressBar, and StatusBadge.\n");
        sb.append("- Trends, latency/token/metric comparisons, or sparklines: use Chart (bar, line, area, sparkline).\n");
        sb.append("- Proposed code or config changes for review: use DiffView (unified patch or before/after) with @call actions.\n");
        sb.append("- Source evidence or read-only snippets: use RagCitationCard or CodePreviewCard.\n");
        sb.append("- Quick follow-up triggers or inline parameter picks: use Button / ChoicePicker (use ask_user with fields when you must block for user clarification).\n");
        sb.append("Keep brief direct answers, conversational replies, short lists, and routine code edits in normal Markdown.\n");
        sb.append("Prefer flat Column / Row / Divider layout rhythm over nesting Card inside Card.\n");
        sb.append("</when_to_use>\n");
        sb.append("<syntax>\n");
        sb.append("- Bind reactive state with `$/path = value` and reference it via `$/path`.\n");
        sb.append("- Build component trees with `root = Column(child1, child2, ...)` or `Row(a, b, ...)` (pass child components directly as positional arguments; no `children=[...]` wrapper needed).\n");
        if (hasStudioCatalog) {
            sb.append("- `DataTable(columns, rows, caption)`: prefer string headers with positional row arrays (`DataTable([\"Layer\", \"Package\", \"Role\"], [[\"API\", \"httpapi\", \"Routes\"]], \"Modules\")`), OR explicit `{key, label}` descriptors with matching row object keys (`[{key: \"layer\", label: \"层\"}]` + `[{layer: \"接入\"}]`); never mix localized string headers with mismatched English object keys.\n");
            sb.append("- `KeyValueMetric(label, value, hint, tone)` (tone: `neutral|info|success|warning|error`); `Chart(chartType, labels, series, title)` where `series` is `[{name: \"P95\", data: [120, 95]}]`.\n");
        }
        sb.append("- Bind button clicks via `@call(actionName, key=$/path)` (add `mode=\"rpc\"` for live read-only host checks).\n");
        sb.append("- Optional reactive rules: `visibleWhen`/`disabledWhen` (`{path: \"/env\", eq: \"prod\"}`), input `validateCall`, and DataTable `sortable`/`searchable`/`selectable`/`rowActions`.\n");
        sb.append("- Compose strictly from the components listed in `<catalogs>` below; omit raw HTML or scripts.\n");
        sb.append("</syntax>\n");
        sb.append("<catalogs>\n");

        for (A2uiCatalog cat : ordered.values()) {
            sb.append("- ").append(cat.getName()).append(" (").append(cat.getCatalogId()).append("): ");
            boolean first = true;
            for (A2uiComponentSpec spec : cat.getComponents().values()) {
                if (!first) {
                    sb.append(", ");
                }
                first = false;
                sb.append(spec.getName());
                if (!spec.getPositionalArgs().isEmpty()) {
                    sb.append('(');
                    for (int i = 0; i < spec.getPositionalArgs().size(); i++) {
                        if (i > 0) {
                            sb.append(", ");
                        }
                        sb.append(spec.getPositionalArgs().get(i));
                    }
                    sb.append(')');
                }
            }
            sb.append('\n');
        }
        sb.append("</catalogs>\n");
        sb.append("<example>\n");
        if (hasStudioCatalog) {
            sb.append("<a2ui title=\"Architecture Overview\">\n");
            sb.append("root = Column(\n");
            sb.append("  Row(\n");
            sb.append("    KeyValueMetric(\"Modules\", \"4\", \"core + cli + desktop\", \"info\"),\n");
            sb.append("    KeyValueMetric(\"Gates\", \"PASS\", \"unit + build\", \"success\")\n");
            sb.append("  ),\n");
            sb.append("  DataTable(\n");
            sb.append("    [\"Layer\", \"Package\", \"Responsibility\"],\n");
            sb.append("    [\n");
            sb.append("      [\"API\", \"httpapi\", \"HTTP routes and auth\"],\n");
            sb.append("      [\"Core\", \"runtime\", \"Execution loop and state\"]\n");
            sb.append("    ],\n");
            sb.append("    \"Core Modules\"\n");
            sb.append("  )\n");
            sb.append(")\n");
            sb.append("</a2ui>\n");
        }
        sb.append("<a2ui title=\"Target Selection\">\n");
        sb.append("$/choice = \"staging\"\n");
        sb.append("root = Column(\n");
        sb.append("  Text(\"Pick a deployment target\", \"h3\"),\n");
        sb.append("  ChoicePicker(\"Target\", [\"staging\", \"production\"], $/choice),\n");
        sb.append("  Button(\"Apply\", \"primary\", @call(applyTarget, target=$/choice))\n");
        sb.append(")\n");
        sb.append("</a2ui>\n");
        sb.append("</example>\n");
        sb.append("</a2ui_interface>\n");
        return sb.toString();
    }
}

package io.github.lnyocly.ai4j.a2ui.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Formats A2UI v1.0 {@link A2uiSurfaceSnapshot} instances into clean, human-readable
 * GitHub-Flavored Markdown for session export and archival text views.
 */
public final class A2uiMarkdownFormatter {

    private A2uiMarkdownFormatter() {
    }

    public static String toMarkdown(A2uiSurfaceSnapshot snapshot) {
        if (snapshot == null) {
            return "";
        }
        Map<String, A2uiComponent> byId = new LinkedHashMap<String, A2uiComponent>();
        List<A2uiComponent> components = snapshot.getComponents();
        for (A2uiComponent comp : components) {
            if (comp != null && comp.getId() != null) {
                byId.put(comp.getId(), comp);
            }
        }
        Map<String, Object> dataModel = snapshot.getDataModel();
        StringBuilder out = new StringBuilder();
        String title = safeTrim(snapshot.getTitle());
        if (!title.isEmpty()) {
            out.append("### ").append(title);
            A2uiSurfaceLifecycleState state = snapshot.getState();
            if (state != null && state != A2uiSurfaceLifecycleState.ACTIVE) {
                out.append(" (").append(state.getWireValue()).append(')');
            }
            out.append("\n\n");
        }

        Set<String> visited = new HashSet<String>();
        Set<String> renderedDataPaths = new HashSet<String>();
        String rootId = snapshot.getRootId();
        if (rootId == null || !byId.containsKey(rootId)) {
            rootId = components.isEmpty() ? null : components.get(0).getId();
        }
        if (rootId != null) {
            renderComponent(rootId, byId, dataModel, visited, renderedDataPaths, out);
        }

        appendRemainingDataModel(dataModel, renderedDataPaths, out);

        String formatted = out.toString().trim();
        if (formatted.isEmpty()) {
            return snapshot.toCompactSummary();
        }
        return formatted;
    }

    private static void renderComponent(String compId,
                                        Map<String, A2uiComponent> byId,
                                        Map<String, Object> dataModel,
                                        Set<String> visited,
                                        Set<String> renderedDataPaths,
                                        StringBuilder out) {
        if (compId == null || !visited.add(compId)) {
            return;
        }
        A2uiComponent comp = byId.get(compId);
        if (comp == null) {
            return;
        }
        String type = comp.getComponent();
        if ("DataTable".equals(type)) {
            renderDataTable(comp, dataModel, out);
            return;
        }
        if ("KeyValueMetric".equals(type)) {
            renderKeyValueMetric(comp, dataModel, out);
            return;
        }
        if ("ProgressBar".equals(type)) {
            renderProgressBar(comp, dataModel, out);
            return;
        }
        if ("StatusBadge".equals(type)) {
            renderStatusBadge(comp, dataModel, out);
            return;
        }
        if ("CodePreviewCard".equals(type)) {
            renderCodePreview(comp, dataModel, out);
            return;
        }
        if ("RagCitationCard".equals(type)) {
            renderRagCitation(comp, dataModel, out);
            return;
        }
        if ("FormStatusBanner".equals(type)) {
            String message = resolveText(comp.getProperty("message"), dataModel);
            String tone = resolveText(comp.getProperty("tone"), dataModel);
            if (!message.isEmpty()) {
                out.append("> ");
                if (!tone.isEmpty()) {
                    out.append("**").append(tone.toUpperCase(Locale.ROOT)).append("**: ");
                }
                out.append(message).append("\n\n");
            }
            return;
        }
        if ("Text".equals(type)) {
            String text = resolveText(comp.getProperty("text"), dataModel);
            if (!text.isEmpty()) {
                String variant = resolveText(firstNonNull(comp.getProperty("variant"), comp.getProperty("usageHint")), dataModel)
                        .toLowerCase(Locale.ROOT);
                if ("h1".equals(variant) || "h2".equals(variant) || "h3".equals(variant)) {
                    out.append("#### ").append(text).append("\n\n");
                } else {
                    out.append(text).append("\n\n");
                }
            }
            return;
        }
        if ("Divider".equals(type)) {
            out.append("---\n\n");
            return;
        }
        if ("Button".equals(type)) {
            String label = resolveText(comp.getProperty("label"), dataModel);
            if (!label.isEmpty()) {
                out.append("- Action: `").append(label).append("`\n");
            }
            return;
        }
        if ("TextField".equals(type) || "ChoicePicker".equals(type) || "CheckBox".equals(type)
                || "Slider".equals(type) || "DateTimeInput".equals(type)) {
            renderInputField(comp, dataModel, renderedDataPaths, out);
            return;
        }
        if ("Image".equals(type)) {
            String url = resolveText(comp.getProperty("url"), dataModel);
            String alt = resolveText(firstNonNull(comp.getProperty("alt"), comp.getProperty("caption")), dataModel);
            if (!url.isEmpty()) {
                out.append("![").append(alt).append("](").append(url).append(")\n\n");
            }
            return;
        }

        List<String> children = comp.referencedChildIds();
        if (!children.isEmpty()) {
            renderChildren(children, byId, dataModel, visited, renderedDataPaths, out);
            return;
        }
        String fallbackText = resolveText(firstNonNull(comp.getProperty("label"), comp.getProperty("text")), dataModel);
        if (!fallbackText.isEmpty()) {
            out.append(fallbackText).append("\n\n");
        }
    }

    private static void renderChildren(List<String> childIds,
                                       Map<String, A2uiComponent> byId,
                                       Map<String, Object> dataModel,
                                       Set<String> visited,
                                       Set<String> renderedDataPaths,
                                       StringBuilder out) {
        int i = 0;
        while (i < childIds.size()) {
            String cid = childIds.get(i);
            A2uiComponent child = byId.get(cid);
            if (child != null && "KeyValueMetric".equals(child.getComponent()) && !visited.contains(cid)) {
                List<A2uiComponent> metrics = new ArrayList<A2uiComponent>();
                while (i < childIds.size()) {
                    A2uiComponent next = byId.get(childIds.get(i));
                    if (next == null || !"KeyValueMetric".equals(next.getComponent()) || !visited.add(next.getId())) {
                        break;
                    }
                    metrics.add(next);
                    i++;
                }
                if (metrics.size() >= 2) {
                    renderMetricTable(metrics, dataModel, out);
                } else if (metrics.size() == 1) {
                    renderKeyValueMetric(metrics.get(0), dataModel, out);
                }
                continue;
            }
            renderComponent(cid, byId, dataModel, visited, renderedDataPaths, out);
            i++;
        }
    }

    private static void renderMetricTable(List<A2uiComponent> metrics,
                                          Map<String, Object> dataModel,
                                          StringBuilder out) {
        boolean anyHint = false;
        for (A2uiComponent m : metrics) {
            if (!resolveText(m.getProperty("hint"), dataModel).isEmpty()) {
                anyHint = true;
                break;
            }
        }
        if (anyHint) {
            out.append("| Metric | Value | Detail |\n");
            out.append("| --- | --- | --- |\n");
        } else {
            out.append("| Metric | Value |\n");
            out.append("| --- | --- |\n");
        }
        for (A2uiComponent m : metrics) {
            String label = escapeCell(resolveText(m.getProperty("label"), dataModel));
            String value = escapeCell(resolveText(m.getProperty("value"), dataModel));
            if (anyHint) {
                String hint = escapeCell(resolveText(m.getProperty("hint"), dataModel));
                out.append("| ").append(label).append(" | ").append(value).append(" | ").append(hint).append(" |\n");
            } else {
                out.append("| ").append(label).append(" | ").append(value).append(" |\n");
            }
        }
        out.append('\n');
    }

    private static void renderKeyValueMetric(A2uiComponent comp, Map<String, Object> dataModel, StringBuilder out) {
        String label = resolveText(comp.getProperty("label"), dataModel);
        String value = resolveText(comp.getProperty("value"), dataModel);
        String hint = resolveText(comp.getProperty("hint"), dataModel);
        if (label.isEmpty() && value.isEmpty()) {
            return;
        }
        out.append("- **").append(label).append("**: ").append(value);
        if (!hint.isEmpty()) {
            out.append(" (").append(hint).append(')');
        }
        out.append('\n');
    }

    private static void renderDataTable(A2uiComponent comp, Map<String, Object> dataModel, StringBuilder out) {
        Object rawCols = resolveValue(comp.getProperty("columns"), dataModel);
        Object rawRows = resolveValue(comp.getProperty("rows"), dataModel);
        String caption = resolveText(comp.getProperty("caption"), dataModel);
        List<ColumnSpec> columns = parseColumns(rawCols);
        if (columns.isEmpty()) {
            return;
        }
        if (!caption.isEmpty()) {
            out.append("**").append(caption).append("**\n\n");
        }
        out.append('|');
        for (ColumnSpec col : columns) {
            out.append(' ').append(escapeCell(col.label)).append(" |");
        }
        out.append('\n').append('|');
        for (ColumnSpec col : columns) {
            if ("right".equalsIgnoreCase(col.align)) {
                out.append(" ---: |");
            } else if ("center".equalsIgnoreCase(col.align)) {
                out.append(" :---: |");
            } else {
                out.append(" --- |");
            }
        }
        out.append('\n');
        if (rawRows instanceof List) {
            for (Object rowObj : (List<?>) rawRows) {
                out.append('|');
                if (rowObj instanceof List) {
                    List<?> cells = (List<?>) rowObj;
                    for (int i = 0; i < columns.size(); i++) {
                        Object cell = i < cells.size() ? resolveValue(cells.get(i), dataModel) : "";
                        out.append(' ').append(escapeCell(stringify(cell))).append(" |");
                    }
                } else if (rowObj instanceof Map) {
                    Map<?, ?> rowMap = (Map<?, ?>) rowObj;
                    for (ColumnSpec col : columns) {
                        Object cell = rowMap.containsKey(col.key) ? rowMap.get(col.key) : rowMap.get(col.label);
                        out.append(' ').append(escapeCell(stringify(resolveValue(cell, dataModel)))).append(" |");
                    }
                } else {
                    for (int i = 0; i < columns.size(); i++) {
                        out.append(' ').append(i == 0 ? escapeCell(stringify(rowObj)) : "").append(" |");
                    }
                }
                out.append('\n');
            }
        }
        out.append('\n');
    }

    private static void renderProgressBar(A2uiComponent comp, Map<String, Object> dataModel, StringBuilder out) {
        String label = resolveText(comp.getProperty("label"), dataModel);
        double value = parseDouble(resolveValue(comp.getProperty("value"), dataModel), 0.0);
        double max = parseDouble(resolveValue(comp.getProperty("max"), dataModel), 100.0);
        if (max <= 0.0) {
            max = 100.0;
        }
        double pct = Math.max(0.0, Math.min(100.0, (value / max) * 100.0));
        String hint = resolveText(comp.getProperty("hint"), dataModel);
        out.append("- ");
        if (!label.isEmpty()) {
            out.append("**").append(label).append("**: ");
        }
        out.append(Math.round(pct)).append('%');
        if (Math.abs(max - 100.0) > 0.0001) {
            out.append(" (").append(formatNumber(value)).append('/').append(formatNumber(max)).append(')');
        }
        if (!hint.isEmpty()) {
            out.append(" — ").append(hint);
        }
        out.append('\n');
    }

    private static void renderStatusBadge(A2uiComponent comp, Map<String, Object> dataModel, StringBuilder out) {
        String label = resolveText(comp.getProperty("label"), dataModel);
        String detail = resolveText(comp.getProperty("detail"), dataModel);
        if (label.isEmpty()) {
            return;
        }
        out.append("- `").append(label).append('`');
        if (!detail.isEmpty()) {
            out.append(" — ").append(detail);
        }
        out.append('\n');
    }

    private static void renderCodePreview(A2uiComponent comp, Map<String, Object> dataModel, StringBuilder out) {
        String title = resolveText(comp.getProperty("title"), dataModel);
        String path = resolveText(comp.getProperty("path"), dataModel);
        String language = resolveText(comp.getProperty("language"), dataModel);
        String code = resolveText(comp.getProperty("code"), dataModel);
        if (!title.isEmpty() || !path.isEmpty()) {
            out.append("**").append(!title.isEmpty() ? title : path).append("**");
            if (!title.isEmpty() && !path.isEmpty()) {
                out.append(" (`").append(path).append("`)");
            }
            out.append("\n\n");
        }
        out.append("```").append(language).append('\n');
        out.append(code);
        if (!code.endsWith("\n")) {
            out.append('\n');
        }
        out.append("```\n\n");
    }

    private static void renderRagCitation(A2uiComponent comp, Map<String, Object> dataModel, StringBuilder out) {
        String sourceTitle = resolveText(comp.getProperty("sourceTitle"), dataModel);
        String snippet = resolveText(comp.getProperty("snippet"), dataModel);
        String score = resolveText(comp.getProperty("score"), dataModel);
        if (!sourceTitle.isEmpty()) {
            out.append("> **").append(sourceTitle).append("**");
            if (!score.isEmpty()) {
                out.append(" (score: ").append(score).append(')');
            }
            out.append('\n');
        }
        if (!snippet.isEmpty()) {
            for (String line : snippet.split("\\r?\\n")) {
                out.append("> ").append(line).append('\n');
            }
        }
        out.append('\n');
    }

    private static void renderInputField(A2uiComponent comp,
                                         Map<String, Object> dataModel,
                                         Set<String> renderedDataPaths,
                                         StringBuilder out) {
        String label = resolveText(comp.getProperty("label"), dataModel);
        Object rawValue = comp.getProperty("value");
        if (A2uiDynamicValue.isPathBinding(rawValue)) {
            String ptr = A2uiDynamicValue.extractPath(rawValue);
            if (ptr != null) {
                renderedDataPaths.add(ptr);
            }
        }
        String value = resolveText(rawValue, dataModel);
        if (label.isEmpty() && value.isEmpty()) {
            return;
        }
        out.append("- **").append(label.isEmpty() ? comp.getComponent() : label).append("**: ");
        out.append(value.isEmpty() ? "(unset)" : value).append('\n');
    }

    private static void appendRemainingDataModel(Map<String, Object> dataModel,
                                                 Set<String> renderedDataPaths,
                                                 StringBuilder out) {
        if (dataModel == null || dataModel.isEmpty()) {
            return;
        }
        Map<String, String> remaining = new LinkedHashMap<String, String>();
        flattenDataModel("", dataModel, renderedDataPaths, remaining);
        if (remaining.isEmpty()) {
            return;
        }
        if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') {
            out.append('\n');
        }
        for (Map.Entry<String, String> entry : remaining.entrySet()) {
            out.append("- `").append(entry.getKey()).append("`: ").append(entry.getValue()).append('\n');
        }
    }

    private static void flattenDataModel(String prefix,
                                         Map<String, Object> map,
                                         Set<String> skipPaths,
                                         Map<String, String> out) {
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            String key = entry.getKey();
            if (key == null) {
                continue;
            }
            String ptr = prefix + "/" + key;
            if (skipPaths.contains(ptr)) {
                continue;
            }
            Object val = entry.getValue();
            if (val instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> nested = (Map<String, Object>) val;
                flattenDataModel(ptr, nested, skipPaths, out);
            } else if (val != null) {
                String label = ptr.startsWith("/") ? ptr.substring(1) : ptr;
                out.put(label, stringify(val));
            }
        }
    }

    private static List<ColumnSpec> parseColumns(Object rawCols) {
        if (!(rawCols instanceof List)) {
            return Collections.emptyList();
        }
        List<ColumnSpec> out = new ArrayList<ColumnSpec>();
        int idx = 0;
        for (Object item : (List<?>) rawCols) {
            if (item instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) item;
                String key = stringify(firstNonNull(m.get("key"), firstNonNull(m.get("id"), m.get("label"))));
                String label = stringify(firstNonNull(m.get("label"), firstNonNull(m.get("title"), key)));
                String align = stringify(m.get("align"));
                if (!label.isEmpty()) {
                    out.add(new ColumnSpec(key.isEmpty() ? label : key, label, align));
                }
            } else {
                String label = stringify(item);
                if (!label.isEmpty()) {
                    out.add(new ColumnSpec(label, label, ""));
                }
            }
            idx++;
        }
        return idx > 0 ? out : Collections.<ColumnSpec>emptyList();
    }

    private static Object resolveValue(Object raw, Map<String, Object> dataModel) {
        if (A2uiDynamicValue.isPathBinding(raw)) {
            return A2uiJson.resolvePointer(dataModel, A2uiDynamicValue.extractPath(raw));
        }
        return raw;
    }

    private static String resolveText(Object raw, Map<String, Object> dataModel) {
        return stringify(resolveValue(raw, dataModel));
    }

    private static String stringify(Object val) {
        if (val == null) {
            return "";
        }
        if (val instanceof List) {
            StringBuilder sb = new StringBuilder();
            for (Object item : (List<?>) val) {
                String s = stringify(item);
                if (!s.isEmpty()) {
                    if (sb.length() > 0) {
                        sb.append(", ");
                    }
                    sb.append(s);
                }
            }
            return sb.toString();
        }
        return String.valueOf(val).trim();
    }

    private static double parseDouble(Object value, double fallback) {
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        if (value instanceof String) {
            try {
                return Double.parseDouble(((String) value).trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static String formatNumber(double value) {
        if (Math.abs(value - Math.rint(value)) < 0.0001) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.valueOf(value);
    }

    private static String escapeCell(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return text.replace("|", "\\|").replace("\r\n", " ").replace("\n", " ").replace("\r", " ");
    }

    private static String safeTrim(String value) {
        return value == null ? "" : value.trim();
    }

    private static Object firstNonNull(Object a, Object b) {
        return a != null ? a : b;
    }

    private static final class ColumnSpec {
        private final String key;
        private final String label;
        private final String align;

        private ColumnSpec(String key, String label, String align) {
            this.key = key;
            this.label = label;
            this.align = align;
        }
    }
}

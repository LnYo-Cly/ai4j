package io.github.lnyocly.ai4j.a2ui.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Shared A2UI v1.0 {@code DataTable} column parsing, key normalization, row cell extraction,
 * and schema alignment helpers shared across Express parsing, validation, and Markdown export.
 */
public final class A2uiDataTableSupport {

    private A2uiDataTableSupport() {
    }

    public static final class ColumnSpec {
        private final String key;
        private final String label;
        private final String align;

        public ColumnSpec(String key, String label, String align) {
            this.key = key;
            this.label = label;
            this.align = align;
        }

        public String getKey() {
            return key;
        }

        public String getLabel() {
            return label;
        }

        public String getAlign() {
            return align;
        }
    }

    public static List<ColumnSpec> parseColumns(Object rawCols) {
        if (!(rawCols instanceof List)) {
            return Collections.emptyList();
        }
        List<ColumnSpec> out = new ArrayList<ColumnSpec>();
        for (Object item : (List<?>) rawCols) {
            if (item instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) item;
                String key = stringify(firstNonNull(m.get("key"), firstNonNull(m.get("id"), firstNonNull(m.get("label"), m.get("title")))));
                String label = stringify(firstNonNull(m.get("label"), firstNonNull(m.get("title"), firstNonNull(m.get("header"), key))));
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
        }
        return out;
    }

    public static boolean isValidColumnSpec(Object item) {
        if (item == null) {
            return false;
        }
        if (A2uiDynamicValue.isPathBinding(item)) {
            return true;
        }
        if (item instanceof String) {
            return !((String) item).trim().isEmpty();
        }
        if (item instanceof Number || item instanceof Boolean) {
            return true;
        }
        if (item instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) item;
            Object candidate = firstNonNull(
                    m.get("key"),
                    firstNonNull(m.get("id"), firstNonNull(m.get("label"), firstNonNull(m.get("title"), m.get("header")))));
            if (A2uiDynamicValue.isPathBinding(candidate)) {
                return true;
            }
            return !stringify(candidate).isEmpty();
        }
        return false;
    }

    public static String normalizeKey(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (!Character.isWhitespace(ch) && ch != '_' && ch != '-') {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    /**
     * Resolves display cell strings for a single {@code DataTable} row.
     * Supports positional array rows, exact key/label lookup, case-insensitive/normalized lookup,
     * and deterministic positional fallback over map values when an object row matches zero columns.
     */
    public static List<String> extractRowCells(Object rowObj,
                                               List<ColumnSpec> columns,
                                               Map<String, Object> dataModel) {
        if (columns == null || columns.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> cells = new ArrayList<String>(columns.size());
        Object resolvedRow = resolveValue(rowObj, dataModel);
        if (resolvedRow instanceof List) {
            List<?> list = (List<?>) resolvedRow;
            for (int i = 0; i < columns.size(); i++) {
                Object cell = i < list.size() ? resolveValue(list.get(i), dataModel) : "";
                cells.add(stringify(cell));
            }
            return cells;
        }
        if (resolvedRow instanceof Map) {
            Map<?, ?> rowMap = (Map<?, ?>) resolvedRow;
            Map<String, Object> lowerMap = new LinkedHashMap<String, Object>();
            Map<String, Object> normMap = new LinkedHashMap<String, Object>();
            for (Map.Entry<?, ?> entry : rowMap.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                String k = String.valueOf(entry.getKey());
                String lower = k.trim().toLowerCase(Locale.ROOT);
                if (!lower.isEmpty() && !lowerMap.containsKey(lower)) {
                    lowerMap.put(lower, entry.getValue());
                }
                String norm = normalizeKey(k);
                if (!norm.isEmpty() && !normMap.containsKey(norm)) {
                    normMap.put(norm, entry.getValue());
                }
            }
            int matched = 0;
            for (ColumnSpec col : columns) {
                Object val = null;
                boolean found = false;
                if (rowMap.containsKey(col.key)) {
                    val = rowMap.get(col.key);
                    found = true;
                } else if (rowMap.containsKey(col.label)) {
                    val = rowMap.get(col.label);
                    found = true;
                } else {
                    String lowerKey = col.key.trim().toLowerCase(Locale.ROOT);
                    String lowerLabel = col.label.trim().toLowerCase(Locale.ROOT);
                    if (lowerMap.containsKey(lowerKey)) {
                        val = lowerMap.get(lowerKey);
                        found = true;
                    } else if (lowerMap.containsKey(lowerLabel)) {
                        val = lowerMap.get(lowerLabel);
                        found = true;
                    } else {
                        String normKey = normalizeKey(col.key);
                        String normLabel = normalizeKey(col.label);
                        if (!normKey.isEmpty() && normMap.containsKey(normKey)) {
                            val = normMap.get(normKey);
                            found = true;
                        } else if (!normLabel.isEmpty() && normMap.containsKey(normLabel)) {
                            val = normMap.get(normLabel);
                            found = true;
                        }
                    }
                }
                if (found) {
                    matched++;
                    cells.add(stringify(resolveValue(val, dataModel)));
                } else {
                    cells.add("");
                }
            }
            if (matched == 0 && !rowMap.isEmpty()) {
                List<Object> positional = new ArrayList<Object>(rowMap.values());
                cells.clear();
                for (int i = 0; i < columns.size(); i++) {
                    Object cell = i < positional.size() ? resolveValue(positional.get(i), dataModel) : "";
                    cells.add(stringify(cell));
                }
            }
            return cells;
        }
        for (int i = 0; i < columns.size(); i++) {
            cells.add(i == 0 ? stringify(resolvedRow) : "");
        }
        return cells;
    }

    /**
     * Aligns plain string column headers (e.g. {@code ["层", "包", "职责"]}) with object row keys
     * (e.g. {@code [{layer: "...", pkg: "...", role: "..."}]}) into canonical {@code {key, label}}
     * column descriptors while preserving original row objects intact.
     */
    public static void normalizeComponent(A2uiComponent comp) {
        if (comp == null || !"DataTable".equals(comp.getComponent())) {
            return;
        }
        Object rawCols = comp.getProperty("columns");
        Object rawRows = comp.getProperty("rows");
        if (!(rawCols instanceof List) || !(rawRows instanceof List)) {
            return;
        }
        List<?> colList = (List<?>) rawCols;
        List<?> rowList = (List<?>) rawRows;
        if (colList.isEmpty() || rowList.isEmpty()) {
            return;
        }
        List<String> plainLabels = new ArrayList<String>(colList.size());
        for (Object item : colList) {
            if (!(item instanceof String) || ((String) item).trim().isEmpty()) {
                return;
            }
            plainLabels.add(((String) item).trim());
        }

        Set<String> orderedKeys = new LinkedHashSet<String>();
        for (Object rowObj : rowList) {
            if (!(rowObj instanceof Map) || A2uiDynamicValue.isPathBinding(rowObj)) {
                return;
            }
            for (Object key : ((Map<?, ?>) rowObj).keySet()) {
                if (key != null) {
                    String k = String.valueOf(key);
                    if (!k.trim().isEmpty()) {
                        orderedKeys.add(k);
                    }
                }
            }
        }
        if (orderedKeys.isEmpty()) {
            return;
        }

        Map<String, String> lowerKeyMap = new LinkedHashMap<String, String>();
        Map<String, String> normKeyMap = new LinkedHashMap<String, String>();
        for (String k : orderedKeys) {
            String lower = k.trim().toLowerCase(Locale.ROOT);
            if (!lowerKeyMap.containsKey(lower)) {
                lowerKeyMap.put(lower, k);
            }
            String norm = normalizeKey(k);
            if (!norm.isEmpty() && !normKeyMap.containsKey(norm)) {
                normKeyMap.put(norm, k);
            }
        }

        int exactMatches = 0;
        int fuzzyMatches = 0;
        List<String> resolvedKeys = new ArrayList<String>(plainLabels.size());
        for (String label : plainLabels) {
            if (orderedKeys.contains(label)) {
                exactMatches++;
                fuzzyMatches++;
                resolvedKeys.add(label);
            } else {
                String matched = lowerKeyMap.get(label.toLowerCase(Locale.ROOT));
                if (matched == null) {
                    String norm = normalizeKey(label);
                    if (!norm.isEmpty()) {
                        matched = normKeyMap.get(norm);
                    }
                }
                if (matched != null) {
                    fuzzyMatches++;
                    resolvedKeys.add(matched);
                } else {
                    resolvedKeys.add(null);
                }
            }
        }

        if (exactMatches == plainLabels.size()) {
            return;
        }

        List<String> keyList = new ArrayList<String>(orderedKeys);
        if (fuzzyMatches == 0) {
            if (keyList.size() > plainLabels.size()) {
                return;
            }
            List<Map<String, Object>> normalizedCols = new ArrayList<Map<String, Object>>(plainLabels.size());
            for (int i = 0; i < plainLabels.size(); i++) {
                String label = plainLabels.get(i);
                Map<String, Object> colDesc = new LinkedHashMap<String, Object>();
                colDesc.put("key", i < keyList.size() ? keyList.get(i) : label);
                colDesc.put("label", label);
                normalizedCols.add(colDesc);
            }
            comp.setProperty("columns", normalizedCols);
        } else if (fuzzyMatches > exactMatches) {
            List<Map<String, Object>> normalizedCols = new ArrayList<Map<String, Object>>(plainLabels.size());
            for (int i = 0; i < plainLabels.size(); i++) {
                String label = plainLabels.get(i);
                String key = resolvedKeys.get(i);
                Map<String, Object> colDesc = new LinkedHashMap<String, Object>();
                colDesc.put("key", key != null ? key : label);
                colDesc.put("label", label);
                normalizedCols.add(colDesc);
            }
            comp.setProperty("columns", normalizedCols);
        }
    }

    private static Object resolveValue(Object raw, Map<String, Object> dataModel) {
        if (A2uiDynamicValue.isPathBinding(raw)) {
            return A2uiJson.resolvePointer(dataModel, A2uiDynamicValue.extractPath(raw));
        }
        return raw;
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

    private static Object firstNonNull(Object a, Object b) {
        return a != null ? a : b;
    }
}

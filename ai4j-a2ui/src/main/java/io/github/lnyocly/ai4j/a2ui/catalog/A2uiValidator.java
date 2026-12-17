package io.github.lnyocly.ai4j.a2ui.catalog;

import io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiConditionEvaluator;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiDataTableSupport;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiDynamicValue;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Strict A2UI v1.0 anti-corruption validator (D2 & D5):
 * <ul>
 *   <li>Catalog and component whitelist enforcement (zero tolerance for unknown widgets)</li>
 *   <li>Component count and data-model nesting bounds</li>
 *   <li>Reference integrity and DFS cycle detection across component trees</li>
 *   <li>Safe URL allowlist ({@code https:}, {@code http:}, {@code /api/}, {@code data:image/*})</li>
 * </ul>
 */
public class A2uiValidator {

    public static final int DEFAULT_MAX_COMPONENTS = 200;
    public static final int DEFAULT_MAX_DATA_DEPTH = 12;
    public static final int MAX_CHART_POINTS = 500;

    private static final Set<String> URL_PROPERTY_NAMES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("url", "src", "href", "poster", "sourceUrl", "sourceUri")));
    private static final Set<String> ALLOWED_CHART_TYPES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("bar", "line", "area", "sparkline")));

    private final A2uiCatalogRegistry catalogRegistry;
    private final int maxComponents;
    private final int maxDataDepth;

    public A2uiValidator(A2uiCatalogRegistry catalogRegistry) {
        this(catalogRegistry, DEFAULT_MAX_COMPONENTS, DEFAULT_MAX_DATA_DEPTH);
    }

    public A2uiValidator(A2uiCatalogRegistry catalogRegistry, int maxComponents, int maxDataDepth) {
        if (catalogRegistry == null) {
            throw new IllegalArgumentException("catalogRegistry must not be null");
        }
        this.catalogRegistry = catalogRegistry;
        this.maxComponents = maxComponents > 0 ? maxComponents : DEFAULT_MAX_COMPONENTS;
        this.maxDataDepth = maxDataDepth > 0 ? maxDataDepth : DEFAULT_MAX_DATA_DEPTH;
    }

    public ValidationResult validate(A2uiEnvelope envelope) {
        return validate(envelope, null);
    }

    public ValidationResult validate(A2uiEnvelope envelope, Set<String> negotiatedCatalogIds) {
        List<A2uiOperations.A2uiErrorReport> errors = new ArrayList<A2uiOperations.A2uiErrorReport>();
        if (envelope == null) {
            errors.add(new A2uiOperations.A2uiErrorReport(null, null, "NULL_ENVELOPE", "Envelope must not be null"));
            return new ValidationResult(errors);
        }
        if (!A2uiVersion.isSupportedInboundVersion(envelope.getVersion())) {
            errors.add(new A2uiOperations.A2uiErrorReport(
                    envelope.resolvedSurfaceId(), null, "UNSUPPORTED_VERSION",
                    "Unsupported A2UI version: " + envelope.getVersion()));
            return new ValidationResult(errors);
        }
        if (envelope.payloadCount() != 1) {
            errors.add(new A2uiOperations.A2uiErrorReport(
                    envelope.resolvedSurfaceId(), null, "INVALID_ENVELOPE",
                    "Envelope must carry exactly one command payload"));
            return new ValidationResult(errors);
        }

        if (envelope.getCreateSurface() != null) {
            validateCreateSurface(envelope.getCreateSurface(), negotiatedCatalogIds, errors);
        } else if (envelope.getUpdateComponents() != null) {
            validateUpdateComponents(envelope.getUpdateComponents(), negotiatedCatalogIds, errors);
        } else if (envelope.getUpdateDataModel() != null) {
            validateUpdateDataModel(envelope.getUpdateDataModel(), errors);
        } else if (envelope.getDeleteSurface() != null) {
            if (isBlank(envelope.getDeleteSurface().getSurfaceId())) {
                errors.add(new A2uiOperations.A2uiErrorReport(null, null, "MISSING_SURFACE_ID", "deleteSurface requires surfaceId"));
            }
        }
        return new ValidationResult(errors);
    }

    private void validateCreateSurface(A2uiOperations.CreateSurfaceOp op,
                                       Set<String> negotiatedCatalogIds,
                                       List<A2uiOperations.A2uiErrorReport> errors) {
        String surfaceId = op.getSurfaceId();
        if (isBlank(surfaceId)) {
            errors.add(new A2uiOperations.A2uiErrorReport(null, null, "MISSING_SURFACE_ID", "createSurface requires surfaceId"));
        }
        String defaultCatalogId = isBlank(op.getCatalogId()) ? A2uiVersion.BASIC_CATALOG_ID : op.getCatalogId().trim();
        if (!isAllowedCatalog(defaultCatalogId, negotiatedCatalogIds)) {
            errors.add(new A2uiOperations.A2uiErrorReport(
                    surfaceId, null, "UNALLOWED_CATALOG",
                    "Surface catalog is not registered or negotiated: " + defaultCatalogId));
        }
        if (op.getDataModel() != null) {
            validateDataDepth(surfaceId, op.getDataModel(), 0, errors);
        }
        if (op.getComponents() != null) {
            validateComponentList(surfaceId, defaultCatalogId, op.getComponents(), true, negotiatedCatalogIds, errors);
        }
    }

    private void validateUpdateComponents(A2uiOperations.UpdateComponentsOp op,
                                          Set<String> negotiatedCatalogIds,
                                          List<A2uiOperations.A2uiErrorReport> errors) {
        String surfaceId = op.getSurfaceId();
        if (isBlank(surfaceId)) {
            errors.add(new A2uiOperations.A2uiErrorReport(null, null, "MISSING_SURFACE_ID", "updateComponents requires surfaceId"));
        }
        if (op.getComponents() == null || op.getComponents().isEmpty()) {
            errors.add(new A2uiOperations.A2uiErrorReport(surfaceId, null, "EMPTY_COMPONENTS", "updateComponents requires at least one component"));
            return;
        }
        validateComponentList(surfaceId, A2uiVersion.BASIC_CATALOG_ID, op.getComponents(), false, negotiatedCatalogIds, errors);
    }

    private void validateUpdateDataModel(A2uiOperations.UpdateDataModelOp op,
                                         List<A2uiOperations.A2uiErrorReport> errors) {
        String surfaceId = op.getSurfaceId();
        if (isBlank(surfaceId)) {
            errors.add(new A2uiOperations.A2uiErrorReport(null, null, "MISSING_SURFACE_ID", "updateDataModel requires surfaceId"));
        }
        if (!isBlank(op.getPath()) && !op.getPath().trim().startsWith("/")) {
            errors.add(new A2uiOperations.A2uiErrorReport(surfaceId, null, "INVALID_POINTER", "updateDataModel path must start with '/'"));
        }
        validateDataDepth(surfaceId, op.effectivePayload(), 0, errors);
    }

    private void validateComponentList(String surfaceId,
                                       String defaultCatalogId,
                                       List<A2uiComponent> components,
                                       boolean requireAllChildTargets,
                                       Set<String> negotiatedCatalogIds,
                                       List<A2uiOperations.A2uiErrorReport> errors) {
        if (components.size() > maxComponents) {
            errors.add(new A2uiOperations.A2uiErrorReport(
                    surfaceId, null, "MAX_COMPONENTS_EXCEEDED",
                    "Component count " + components.size() + " exceeds limit " + maxComponents));
            return;
        }

        Map<String, A2uiComponent> byId = new LinkedHashMap<String, A2uiComponent>();
        for (A2uiComponent comp : components) {
            if (comp == null) {
                errors.add(new A2uiOperations.A2uiErrorReport(surfaceId, null, "NULL_COMPONENT", "Component entry must not be null"));
                continue;
            }
            if (isBlank(comp.getId())) {
                errors.add(new A2uiOperations.A2uiErrorReport(surfaceId, null, "MISSING_COMPONENT_ID", "Component must declare a non-blank id"));
                continue;
            }
            if (byId.containsKey(comp.getId())) {
                errors.add(new A2uiOperations.A2uiErrorReport(surfaceId, comp.getId(), "DUPLICATE_COMPONENT_ID", "Duplicate component id: " + comp.getId()));
                continue;
            }
            byId.put(comp.getId(), comp);

            String effectiveCatalogId = isBlank(comp.getCatalogId()) ? defaultCatalogId : comp.getCatalogId().trim();
            if (!isAllowedCatalog(effectiveCatalogId, negotiatedCatalogIds)) {
                errors.add(new A2uiOperations.A2uiErrorReport(
                        surfaceId, comp.getId(), "UNALLOWED_CATALOG",
                        "Component catalog is not allowed: " + effectiveCatalogId));
                continue;
            }

            A2uiComponentSpec spec = catalogRegistry.resolveComponent(defaultCatalogId, comp.getCatalogId(), comp.getComponent());
            if (spec == null) {
                errors.add(new A2uiOperations.A2uiErrorReport(
                        surfaceId, comp.getId(), "UNKNOWN_COMPONENT",
                        "Component '" + comp.getComponent() + "' is not registered in catalog " + effectiveCatalogId));
                continue;
            }

            for (String required : spec.getRequiredProps()) {
                if (comp.getProperty(required) == null) {
                    errors.add(new A2uiOperations.A2uiErrorReport(
                            surfaceId, comp.getId(), "MISSING_REQUIRED_PROP",
                            "Component '" + comp.getComponent() + "' requires property '" + required + "'"));
                }
            }

            validateUrls(surfaceId, comp, errors);
            validateConditionsAndCalls(surfaceId, comp, errors);
            if ("Chart".equals(comp.getComponent())) {
                validateChartComponent(surfaceId, comp, errors);
            } else if ("DiffView".equals(comp.getComponent())) {
                validateDiffViewComponent(surfaceId, comp, errors);
            } else if ("DataTable".equals(comp.getComponent())) {
                validateDataTableComponent(surfaceId, comp, errors);
            }
        }

        // Reference integrity & cycle detection
        for (A2uiComponent comp : byId.values()) {
            for (String childId : comp.referencedChildIds()) {
                if (childId.equals(comp.getId())) {
                    errors.add(new A2uiOperations.A2uiErrorReport(
                            surfaceId, comp.getId(), "COMPONENT_CYCLE",
                            "Component '" + comp.getId() + "' references itself"));
                } else if (requireAllChildTargets && !byId.containsKey(childId)) {
                    errors.add(new A2uiOperations.A2uiErrorReport(
                            surfaceId, comp.getId(), "MISSING_CHILD_REFERENCE",
                            "Component '" + comp.getId() + "' references unknown child '" + childId + "'"));
                }
            }
        }
        detectCycles(surfaceId, byId, errors);
    }

    private void detectCycles(String surfaceId,
                              Map<String, A2uiComponent> byId,
                              List<A2uiOperations.A2uiErrorReport> errors) {
        // 0 = unvisited, 1 = visiting, 2 = visited
        Map<String, Integer> colors = new HashMap<String, Integer>();
        for (String id : byId.keySet()) {
            if (colors.get(id) == null) {
                dfsCycle(surfaceId, id, byId, colors, errors);
            }
        }
    }

    private void dfsCycle(String surfaceId,
                          String currentId,
                          Map<String, A2uiComponent> byId,
                          Map<String, Integer> colors,
                          List<A2uiOperations.A2uiErrorReport> errors) {
        colors.put(currentId, Integer.valueOf(1));
        A2uiComponent comp = byId.get(currentId);
        if (comp != null) {
            for (String childId : comp.referencedChildIds()) {
                if (!byId.containsKey(childId)) {
                    continue;
                }
                Integer state = colors.get(childId);
                if (state != null && state.intValue() == 1) {
                    errors.add(new A2uiOperations.A2uiErrorReport(
                            surfaceId, currentId, "COMPONENT_CYCLE",
                            "Cycle detected in component graph: " + currentId + " -> " + childId));
                } else if (state == null) {
                    dfsCycle(surfaceId, childId, byId, colors, errors);
                }
            }
        }
        colors.put(currentId, Integer.valueOf(2));
    }

    private void validateConditionsAndCalls(String surfaceId,
                                            A2uiComponent comp,
                                            List<A2uiOperations.A2uiErrorReport> errors) {
        Object visibleWhen = comp.getProperty("visibleWhen");
        if (visibleWhen != null && !A2uiConditionEvaluator.isValidPredicateShape(visibleWhen)) {
            errors.add(new A2uiOperations.A2uiErrorReport(
                    surfaceId, comp.getId(), "INVALID_CONDITION",
                    "Component '" + comp.getId() + "' has malformed visibleWhen predicate"));
        }
        Object disabledWhen = comp.getProperty("disabledWhen");
        if (disabledWhen != null && !A2uiConditionEvaluator.isValidPredicateShape(disabledWhen)) {
            errors.add(new A2uiOperations.A2uiErrorReport(
                    surfaceId, comp.getId(), "INVALID_CONDITION",
                    "Component '" + comp.getId() + "' has malformed disabledWhen predicate"));
        }
        Object validateCall = comp.getProperty("validateCall");
        if (validateCall != null && !hasValidCallName(validateCall)) {
            errors.add(new A2uiOperations.A2uiErrorReport(
                    surfaceId, comp.getId(), "INVALID_ACTION_CALL",
                    "Component '" + comp.getId() + "' validateCall requires a non-blank @call name"));
        }
        validateActionList(surfaceId, comp, "rowActions", errors);
        validateActionList(surfaceId, comp, "actions", errors);
    }

    private void validateActionList(String surfaceId,
                                    A2uiComponent comp,
                                    String propName,
                                    List<A2uiOperations.A2uiErrorReport> errors) {
        Object raw = comp.getProperty(propName);
        if (raw == null || A2uiDynamicValue.isPathBinding(raw)) {
            return;
        }
        if (!(raw instanceof List)) {
            errors.add(new A2uiOperations.A2uiErrorReport(
                    surfaceId, comp.getId(), "INVALID_ACTION_CALL",
                    "Property '" + propName + "' must be a list of action descriptors"));
            return;
        }
        for (Object item : (List<?>) raw) {
            if (!(item instanceof Map)) {
                errors.add(new A2uiOperations.A2uiErrorReport(
                        surfaceId, comp.getId(), "INVALID_ACTION_CALL",
                        "Each entry in '" + propName + "' must be an object"));
                continue;
            }
            Map<?, ?> rec = (Map<?, ?>) item;
            Object call = rec.containsKey("action") ? rec.get("action") : rec.get("onClick");
            if (call == null && rec.containsKey("@call")) {
                call = rec;
            }
            if (!hasValidCallName(call)) {
                errors.add(new A2uiOperations.A2uiErrorReport(
                        surfaceId, comp.getId(), "INVALID_ACTION_CALL",
                        "Entry in '" + propName + "' requires a valid @call action descriptor"));
            }
        }
    }

    private boolean hasValidCallName(Object raw) {
        if (!(raw instanceof Map)) {
            return false;
        }
        Object callVal = ((Map<?, ?>) raw).get("@call");
        if (callVal instanceof String) {
            return !isBlank((String) callVal);
        }
        if (callVal instanceof Map) {
            Object name = ((Map<?, ?>) callVal).get("name");
            return name instanceof String && !isBlank((String) name);
        }
        return false;
    }

    private void validateChartComponent(String surfaceId,
                                        A2uiComponent comp,
                                        List<A2uiOperations.A2uiErrorReport> errors) {
        Object rawType = comp.getProperty("chartType") != null
                ? comp.getProperty("chartType")
                : comp.getProperty("type");
        if (rawType instanceof String && !A2uiDynamicValue.isPathBinding(rawType)) {
            String normalized = ((String) rawType).trim().toLowerCase(Locale.ROOT);
            if (!normalized.isEmpty() && !ALLOWED_CHART_TYPES.contains(normalized)) {
                errors.add(new A2uiOperations.A2uiErrorReport(
                        surfaceId, comp.getId(), "INVALID_CHART_TYPE",
                        "Unsupported Chart type '" + rawType + "'; expected bar, line, area, or sparkline"));
            }
        }
        Object series = comp.getProperty("series");
        Object data = comp.getProperty("data");
        boolean dynamicData = A2uiDynamicValue.isPathBinding(series) || A2uiDynamicValue.isPathBinding(data);
        if (dynamicData) {
            return;
        }
        int totalPoints = 0;
        boolean hasData = false;
        if (series instanceof List && !((List<?>) series).isEmpty()) {
            hasData = true;
            for (Object item : (List<?>) series) {
                if (item instanceof Map) {
                    Object pts = ((Map<?, ?>) item).get("data");
                    if (pts == null) {
                        pts = ((Map<?, ?>) item).get("values");
                    }
                    if (pts instanceof List) {
                        totalPoints += ((List<?>) pts).size();
                    }
                } else if (item instanceof Number) {
                    totalPoints += 1;
                }
            }
        } else if (data instanceof List && !((List<?>) data).isEmpty()) {
            hasData = true;
            totalPoints = ((List<?>) data).size();
        }
        if (!hasData) {
            errors.add(new A2uiOperations.A2uiErrorReport(
                    surfaceId, comp.getId(), "MISSING_CHART_DATA",
                    "Chart requires non-empty 'series' or 'data'"));
        } else if (totalPoints > MAX_CHART_POINTS) {
            errors.add(new A2uiOperations.A2uiErrorReport(
                    surfaceId, comp.getId(), "CHART_DATA_TOO_LARGE",
                    "Chart data points (" + totalPoints + ") exceed limit " + MAX_CHART_POINTS));
        }
    }

    private void validateDiffViewComponent(String surfaceId,
                                           A2uiComponent comp,
                                           List<A2uiOperations.A2uiErrorReport> errors) {
        Object patch = comp.getProperty("patch");
        Object before = comp.getProperty("before");
        Object after = comp.getProperty("after");
        boolean hasPatch = (patch instanceof String && !isBlank((String) patch))
                || A2uiDynamicValue.isPathBinding(patch);
        boolean hasBeforeAfter = before != null || after != null;
        if (!hasPatch && !hasBeforeAfter) {
            errors.add(new A2uiOperations.A2uiErrorReport(
                    surfaceId, comp.getId(), "MISSING_DIFF_CONTENT",
                    "DiffView requires either 'patch' or 'before'/'after' content"));
        }
    }

    private void validateDataTableComponent(String surfaceId,
                                            A2uiComponent comp,
                                            List<A2uiOperations.A2uiErrorReport> errors) {
        Object columns = comp.getProperty("columns");
        int columnCount = -1;
        if (columns != null && !A2uiDynamicValue.isPathBinding(columns)) {
            if (!(columns instanceof List) || ((List<?>) columns).isEmpty()) {
                errors.add(new A2uiOperations.A2uiErrorReport(
                        surfaceId, comp.getId(), "INVALID_TABLE_COLUMNS",
                        "DataTable 'columns' must be a non-empty list of column labels or descriptors"));
            } else {
                List<?> colList = (List<?>) columns;
                columnCount = colList.size();
                for (Object colItem : colList) {
                    if (!A2uiDataTableSupport.isValidColumnSpec(colItem)) {
                        errors.add(new A2uiOperations.A2uiErrorReport(
                                surfaceId, comp.getId(), "INVALID_TABLE_COLUMNS",
                                "Each DataTable column must be a non-blank label string or {key, label} descriptor"));
                        break;
                    }
                }
            }
        }
        Object rows = comp.getProperty("rows");
        if (rows != null && !A2uiDynamicValue.isPathBinding(rows)) {
            if (!(rows instanceof List)) {
                errors.add(new A2uiOperations.A2uiErrorReport(
                        surfaceId, comp.getId(), "INVALID_TABLE_ROWS",
                        "DataTable 'rows' must be a list of row arrays or row objects"));
            } else {
                for (Object rowItem : (List<?>) rows) {
                    if (rowItem == null) {
                        errors.add(new A2uiOperations.A2uiErrorReport(
                                surfaceId, comp.getId(), "INVALID_TABLE_ROWS",
                                "DataTable row entries must not be null"));
                        break;
                    }
                    boolean isRowContainer = rowItem instanceof List
                            || rowItem instanceof Map
                            || A2uiDynamicValue.isPathBinding(rowItem);
                    boolean isSingleColumnScalar = columnCount == 1
                            && (rowItem instanceof String || rowItem instanceof Number || rowItem instanceof Boolean);
                    if (!isRowContainer && !isSingleColumnScalar) {
                        errors.add(new A2uiOperations.A2uiErrorReport(
                                surfaceId, comp.getId(), "INVALID_TABLE_ROWS",
                                "Each DataTable row must be an array of cells or an object keyed by column"));
                        break;
                    }
                }
            }
        }
    }

    private void validateUrls(String surfaceId,
                              A2uiComponent comp,
                              List<A2uiOperations.A2uiErrorReport> errors) {
        for (Map.Entry<String, Object> entry : comp.getProperties().entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if (URL_PROPERTY_NAMES.contains(key) && val instanceof String && !A2uiDynamicValue.isPathBinding(val)) {
                String url = ((String) val).trim();
                if (!isSafeUrl(url)) {
                    errors.add(new A2uiOperations.A2uiErrorReport(
                            surfaceId, comp.getId(), "UNSAFE_URL",
                            "Rejected unsafe URL in property '" + key + "': " + url));
                }
            }
        }
    }

    public static boolean isSafeUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            return false;
        }
        String trimmed = rawUrl.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("https://") || lower.startsWith("http://")) {
            return true;
        }
        if (trimmed.startsWith("/api/")) {
            return true;
        }
        if (lower.startsWith("data:image/")) {
            return !lower.startsWith("data:image/svg");
        }
        return false;
    }

    private void validateDataDepth(String surfaceId,
                                   Object value,
                                   int depth,
                                   List<A2uiOperations.A2uiErrorReport> errors) {
        if (value == null) {
            return;
        }
        if (depth > maxDataDepth) {
            errors.add(new A2uiOperations.A2uiErrorReport(
                    surfaceId, null, "MAX_DATA_DEPTH_EXCEEDED",
                    "Data model nesting depth exceeds limit " + maxDataDepth));
            return;
        }
        if (value instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) value;
            for (Object v : map.values()) {
                validateDataDepth(surfaceId, v, depth + 1, errors);
                if (!errors.isEmpty() && "MAX_DATA_DEPTH_EXCEEDED".equals(errors.get(errors.size() - 1).getCode())) {
                    return;
                }
            }
        } else if (value instanceof List) {
            List<?> list = (List<?>) value;
            for (Object item : list) {
                validateDataDepth(surfaceId, item, depth + 1, errors);
                if (!errors.isEmpty() && "MAX_DATA_DEPTH_EXCEEDED".equals(errors.get(errors.size() - 1).getCode())) {
                    return;
                }
            }
        }
    }

    private boolean isAllowedCatalog(String catalogId, Set<String> negotiatedCatalogIds) {
        if (!catalogRegistry.contains(catalogId)) {
            return false;
        }
        return negotiatedCatalogIds == null || negotiatedCatalogIds.isEmpty() || negotiatedCatalogIds.contains(catalogId);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public static final class ValidationResult {
        private final List<A2uiOperations.A2uiErrorReport> errors;

        public ValidationResult(List<A2uiOperations.A2uiErrorReport> errors) {
            this.errors = errors == null
                    ? Collections.<A2uiOperations.A2uiErrorReport>emptyList()
                    : Collections.unmodifiableList(new ArrayList<A2uiOperations.A2uiErrorReport>(errors));
        }

        public boolean isValid() {
            return errors.isEmpty();
        }

        public List<A2uiOperations.A2uiErrorReport> getErrors() {
            return errors;
        }
    }
}

package io.github.lnyocly.ai4j.a2ui.express;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiComponentSpec;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacro;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacroExpander;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacroRegistry;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiDataTableSupport;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiDynamicValue;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiJson;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Recursive-descent parser compiling compact A2UI Express DSL blocks into standard A2UI v1.0
 * {@link A2uiEnvelope} payloads.
 *
 * <p>Supported syntax inside {@code <a2ui>...</a2ui>}:</p>
 * <pre>
 * $/flight/gate = "B12"
 * root = Card(
 *   Text("Flight Status", "h2"),
 *   Text($/flight/gate, "caption"),
 *   Button("Refresh", "primary", @call(refreshFlight, gate=$/flight/gate))
 * )
 * </pre>
 */
public class A2uiExpressParser {

    private final A2uiCatalogRegistry catalogRegistry;
    private final A2uiMacroExpander macroExpander;

    public A2uiExpressParser(A2uiCatalogRegistry catalogRegistry) {
        this(catalogRegistry, A2uiMacroRegistry.withDefaults());
    }

    public A2uiExpressParser(A2uiCatalogRegistry catalogRegistry, A2uiMacroRegistry macroRegistry) {
        this.catalogRegistry = catalogRegistry == null ? new A2uiCatalogRegistry() : catalogRegistry;
        this.macroExpander = new A2uiMacroExpander(macroRegistry);
    }

    public ParseOutput parse(String surfaceId, String defaultCatalogId, String source) {
        if (source == null || source.trim().isEmpty()) {
            throw new ExpressSyntaxException("A2UI Express block is empty", 0);
        }
        String effectiveSurfaceId = (surfaceId == null || surfaceId.trim().isEmpty()) ? "surface-1" : surfaceId.trim();
        String effectiveCatalogId = (defaultCatalogId == null || defaultCatalogId.trim().isEmpty())
                ? A2uiVersion.BASIC_CATALOG_ID
                : defaultCatalogId.trim();

        State state = new State(source, effectiveCatalogId);
        while (true) {
            state.skipWhitespaceAndComments();
            if (state.eof()) {
                break;
            }
            if (state.peek() == '$') {
                parseDataAssignment(state);
            } else {
                parseComponentAssignment(state);
            }
            state.skipOptionalSemicolon();
        }

        if (state.components.isEmpty()) {
            throw new ExpressSyntaxException("A2UI Express block produced no components", state.pos);
        }

        A2uiOperations.CreateSurfaceOp op = new A2uiOperations.CreateSurfaceOp(effectiveSurfaceId, effectiveCatalogId);
        op.setRootId(state.componentsById.containsKey("root") ? "root" : state.components.get(0).getId());
        op.setComponents(state.components);
        if (!state.dataModel.isEmpty()) {
            op.setDataModel(state.dataModel);
        }
        return new ParseOutput(A2uiEnvelope.createSurface(op), state.components, state.dataModel);
    }

    private void parseDataAssignment(State state) {
        String pointer = readDataPointer(state);
        state.skipWhitespaceAndComments();
        state.expect('=');
        state.skipWhitespaceAndComments();
        Object value = parseValue(state, null);
        A2uiJson.setPointer(state.dataModel, pointer, value);
    }

    private void parseComponentAssignment(State state) {
        String id = readIdentifier(state);
        state.skipWhitespaceAndComments();
        state.expect('=');
        state.skipWhitespaceAndComments();
        String typeName = readIdentifier(state);
        state.skipWhitespaceAndComments();
        state.expect('(');
        buildComponentOrMacro(state, id, typeName);
    }

    private String buildComponentOrMacro(State state, String id, String typeName) {
        List<Object> positional = new ArrayList<Object>();
        Map<String, Object> named = new LinkedHashMap<String, Object>();

        state.skipWhitespaceAndComments();
        if (!state.eof() && state.peek() != ')') {
            while (true) {
                state.skipWhitespaceAndComments();
                if (looksLikeNamedArg(state)) {
                    String key = readNamedArgKey(state);
                    state.skipWhitespaceAndComments();
                    state.expect('=');
                    state.skipWhitespaceAndComments();
                    Object val = parseValue(state, id);
                    named.put(key, val);
                } else {
                    Object val = parseValue(state, id);
                    positional.add(val);
                }
                state.skipWhitespaceAndComments();
                if (state.eof()) {
                    throw new ExpressSyntaxException("Unclosed '(' in " + typeName, state.pos);
                }
                if (state.peek() == ',') {
                    state.pos++;
                    state.skipWhitespaceAndComments();
                    if (!state.eof() && state.peek() == ')') {
                        break;
                    }
                    continue;
                }
                break;
            }
        }
        state.expect(')');

        if (macroExpander.isMacro(typeName)) {
            A2uiMacro.ExpansionResult expanded = macroExpander.expand(typeName, id, positional, named);
            for (A2uiComponent comp : expanded.getComponents()) {
                state.registerComponent(comp);
            }
            for (Map.Entry<String, Object> patch : expanded.getDataPatches().entrySet()) {
                A2uiJson.setPointer(state.dataModel, patch.getKey(), patch.getValue());
            }
            return id;
        }

        String explicitCatalog = named.get("@catalogId") instanceof String
                ? (String) named.remove("@catalogId")
                : (named.get("catalogId") instanceof String ? (String) named.remove("catalogId") : null);

        A2uiComponentSpec spec = catalogRegistry.resolveComponent(state.defaultCatalogId, explicitCatalog, typeName);
        if (spec == null && explicitCatalog == null) {
            // Try studio or other registered catalogs automatically for convenience in Express DSL
            for (String cid : catalogRegistry.registeredCatalogIds()) {
                A2uiComponentSpec candidate = catalogRegistry.resolveComponent(cid, null, typeName);
                if (candidate != null) {
                    spec = candidate;
                    if (!cid.equals(state.defaultCatalogId)) {
                        explicitCatalog = cid;
                    }
                    break;
                }
            }
        }

        A2uiComponent comp = A2uiComponent.of(id, typeName);
        if (explicitCatalog != null && !explicitCatalog.trim().isEmpty()) {
            comp.setCatalogId(explicitCatalog.trim());
        }

        applyPositionalArgs(comp, spec, positional);
        applyNamedArgs(comp, named);
        A2uiDataTableSupport.normalizeComponent(comp);
        state.registerComponent(comp);
        return id;
    }

    @SuppressWarnings("unchecked")
    private void applyPositionalArgs(A2uiComponent comp, A2uiComponentSpec spec, List<Object> positional) {
        if (positional.isEmpty()) {
            return;
        }
        // Container shorthand: Card(child1, child2, ...) or Column(child1, child2, ...)
        if (spec != null && (spec.isSupportsChild() || spec.isSupportsChildren()) && allComponentRefs(positional)) {
            List<String> childIds = new ArrayList<String>();
            for (Object item : positional) {
                childIds.add(((ComponentRef) item).id);
            }
            if (childIds.size() == 1 && spec.isSupportsChild() && !spec.isSupportsChildren()) {
                comp.setChild(childIds.get(0));
            } else if (childIds.size() == 1 && spec.isSupportsChild()) {
                comp.setChild(childIds.get(0));
            } else {
                comp.setChildren(childIds);
            }
            return;
        }

        List<String> paramNames = spec != null ? spec.getPositionalArgs() : Collections.<String>emptyList();
        for (int i = 0; i < positional.size(); i++) {
            Object raw = positional.get(i);
            if (raw == OMITTED) {
                continue;
            }
            Object unwrapped = unwrapRef(raw);
            if (i < paramNames.size()) {
                String param = paramNames.get(i);
                assignField(comp, param, unwrapped);
            } else {
                comp.setProperty("arg" + i, unwrapped);
            }
        }
    }

    private void applyNamedArgs(A2uiComponent comp, Map<String, Object> named) {
        for (Map.Entry<String, Object> entry : named.entrySet()) {
            String key = entry.getKey();
            Object val = unwrapRef(entry.getValue());
            if (val == OMITTED) {
                continue;
            }
            assignField(comp, key, val);
        }
    }

    @SuppressWarnings("unchecked")
    private void assignField(A2uiComponent comp, String key, Object val) {
        if ("child".equals(key) && val instanceof String) {
            comp.setChild((String) val);
            return;
        }
        if ("children".equals(key)) {
            if (val instanceof List) {
                List<String> ids = new ArrayList<String>();
                for (Object item : (List<?>) val) {
                    if (item != null) {
                        ids.add(String.valueOf(item));
                    }
                }
                comp.setChildren(ids);
            } else if (val instanceof String) {
                comp.setChildren(Collections.singletonList((String) val));
            }
            return;
        }
        if ("@accessibility".equals(key) && val instanceof Map) {
            comp.setAccessibility((Map<String, Object>) val);
            return;
        }
        if ("@metadata".equals(key) && val instanceof Map) {
            comp.setMetadata((Map<String, Object>) val);
            return;
        }
        if ("@checks".equals(key) && val instanceof List) {
            List<Map<String, Object>> checks = new ArrayList<Map<String, Object>>();
            for (Object item : (List<?>) val) {
                if (item instanceof Map) {
                    checks.add((Map<String, Object>) item);
                }
            }
            comp.setChecks(checks);
            return;
        }
        comp.setProperty(key, val);
    }

    private Object parseValue(State state, String parentId) {
        state.skipWhitespaceAndComments();
        if (state.eof()) {
            throw new ExpressSyntaxException("Unexpected end of input while parsing value", state.pos);
        }
        char ch = state.peek();
        if (ch == '"' || ch == '\'') {
            return readString(state);
        }
        if (ch == '[') {
            return parseList(state, parentId);
        }
        if (ch == '{') {
            return parseObject(state, parentId);
        }
        if (ch == '$') {
            String pointer = readDataPointer(state);
            return A2uiDynamicValue.path(pointer);
        }
        if (ch == '@') {
            return parseAtDirective(state, parentId);
        }
        if (ch == '-' || (ch >= '0' && ch <= '9')) {
            return readNumber(state);
        }
        String ident = readIdentifier(state);
        if ("_".equals(ident)) {
            return OMITTED;
        }
        if ("null".equals(ident)) {
            return null;
        }
        if ("true".equals(ident)) {
            return Boolean.TRUE;
        }
        if ("false".equals(ident)) {
            return Boolean.FALSE;
        }
        state.skipWhitespaceAndComments();
        if (!state.eof() && state.peek() == '(') {
            state.pos++;
            String childId = state.nextInlineId(parentId);
            buildComponentOrMacro(state, childId, ident);
            return new ComponentRef(childId);
        }
        return new ComponentRef(ident);
    }

    private Map<String, Object> parseAtDirective(State state, String parentId) {
        state.expect('@');
        String directive = readIdentifier(state);
        if (!"call".equals(directive)) {
            throw new ExpressSyntaxException("Unsupported '@' directive in Express DSL: @" + directive, state.pos);
        }
        state.skipWhitespaceAndComments();
        state.expect('(');
        state.skipWhitespaceAndComments();
        if (state.eof()) {
            throw new ExpressSyntaxException("Unexpected end of input inside @call(...)", state.pos);
        }
        String fnName;
        if (state.peek() == '"' || state.peek() == '\'') {
            fnName = readString(state);
        } else {
            fnName = readQualifiedName(state);
        }
        Map<String, Object> args = new LinkedHashMap<String, Object>();
        String catalogId = null;
        state.skipWhitespaceAndComments();
        while (!state.eof() && state.peek() == ',') {
            state.pos++;
            state.skipWhitespaceAndComments();
            if (state.eof()) {
                throw new ExpressSyntaxException("Unexpected end of input after ',' in @call(...)", state.pos);
            }
            if (state.peek() == ')') {
                break;
            }
            if (looksLikeNamedArg(state)) {
                String k = readNamedArgKey(state);
                state.skipWhitespaceAndComments();
                state.expect('=');
                state.skipWhitespaceAndComments();
                Object v = unwrapRef(parseValue(state, parentId));
                if ("catalogId".equals(k) || "@catalogId".equals(k)) {
                    catalogId = v == null ? null : String.valueOf(v);
                } else {
                    args.put(k, v);
                }
            } else {
                Object v = unwrapRef(parseValue(state, parentId));
                args.put("arg" + args.size(), v);
            }
            state.skipWhitespaceAndComments();
        }
        state.expect(')');
        return A2uiDynamicValue.call(fnName, args.isEmpty() ? null : args, catalogId);
    }

    private List<Object> parseList(State state, String parentId) {
        state.expect('[');
        List<Object> items = new ArrayList<Object>();
        state.skipWhitespaceAndComments();
        if (!state.eof() && state.peek() != ']') {
            while (true) {
                items.add(unwrapRef(parseValue(state, parentId)));
                state.skipWhitespaceAndComments();
                if (!state.eof() && state.peek() == ',') {
                    state.pos++;
                    state.skipWhitespaceAndComments();
                    if (!state.eof() && state.peek() == ']') {
                        break;
                    }
                    continue;
                }
                break;
            }
        }
        state.expect(']');
        return items;
    }

    private Map<String, Object> parseObject(State state, String parentId) {
        state.expect('{');
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        state.skipWhitespaceAndComments();
        if (!state.eof() && state.peek() != '}') {
            while (true) {
                state.skipWhitespaceAndComments();
                if (state.eof()) {
                    throw new ExpressSyntaxException("Unexpected end of input inside object literal", state.pos);
                }
                String key = (state.peek() == '"' || state.peek() == '\'')
                        ? readString(state)
                        : readNamedArgKey(state);
                state.skipWhitespaceAndComments();
                state.expect(':');
                state.skipWhitespaceAndComments();
                Object val = unwrapRef(parseValue(state, parentId));
                map.put(key, val);
                state.skipWhitespaceAndComments();
                if (!state.eof() && state.peek() == ',') {
                    state.pos++;
                    state.skipWhitespaceAndComments();
                    if (!state.eof() && state.peek() == '}') {
                        break;
                    }
                    continue;
                }
                break;
            }
        }
        state.expect('}');
        return map;
    }

    private boolean looksLikeNamedArg(State state) {
        int saved = state.pos;
        try {
            if (!state.eof() && state.peek() == '@') {
                state.pos++;
            }
            if (state.eof() || !isIdentStart(state.peek())) {
                return false;
            }
            while (!state.eof() && isIdentPart(state.peek())) {
                state.pos++;
            }
            state.skipWhitespaceAndComments();
            return !state.eof() && state.peek() == '=';
        } finally {
            state.pos = saved;
        }
    }

    private String readNamedArgKey(State state) {
        StringBuilder sb = new StringBuilder();
        if (!state.eof() && state.peek() == '@') {
            sb.append(state.src.charAt(state.pos++));
        }
        sb.append(readIdentifier(state));
        return sb.toString();
    }

    private String readDataPointer(State state) {
        state.expect('$');
        int start = state.pos;
        while (!state.eof()) {
            char ch = state.peek();
            if (isIdentPart(ch) || ch == '/' || ch == '-' || ch == '.') {
                state.pos++;
            } else {
                break;
            }
        }
        String raw = state.src.substring(start, state.pos);
        if (raw.isEmpty()) {
            throw new ExpressSyntaxException("Empty data pointer after '$'", state.pos);
        }
        return A2uiDynamicValue.normalizePointer(raw);
    }

    private String readQualifiedName(State state) {
        int start = state.pos;
        if (state.eof() || !isIdentStart(state.peek())) {
            throw new ExpressSyntaxException("Expected function name", state.pos);
        }
        while (!state.eof()) {
            char ch = state.peek();
            if (isIdentPart(ch) || ch == '.' || ch == '-' || ch == ':') {
                state.pos++;
            } else {
                break;
            }
        }
        return state.src.substring(start, state.pos);
    }

    private String readIdentifier(State state) {
        int start = state.pos;
        if (state.eof() || !isIdentStart(state.peek())) {
            throw new ExpressSyntaxException("Expected identifier at position " + state.pos, state.pos);
        }
        while (!state.eof() && isIdentPart(state.peek())) {
            state.pos++;
        }
        return state.src.substring(start, state.pos);
    }

    private String readString(State state) {
        char quote = state.src.charAt(state.pos++);
        StringBuilder sb = new StringBuilder();
        while (!state.eof()) {
            char ch = state.src.charAt(state.pos++);
            if (ch == quote) {
                return sb.toString();
            }
            if (ch == '\\') {
                if (state.eof()) {
                    throw new ExpressSyntaxException("Unterminated escape sequence in string", state.pos);
                }
                char esc = state.src.charAt(state.pos++);
                switch (esc) {
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case '\\': sb.append('\\'); break;
                    case '"': sb.append('"'); break;
                    case '\'': sb.append('\''); break;
                    default: sb.append(esc); break;
                }
            } else {
                sb.append(ch);
            }
        }
        throw new ExpressSyntaxException("Unterminated string literal", state.pos);
    }

    private Number readNumber(State state) {
        int start = state.pos;
        if (state.peek() == '-') {
            state.pos++;
        }
        boolean hasDot = false;
        while (!state.eof()) {
            char ch = state.peek();
            if (ch >= '0' && ch <= '9') {
                state.pos++;
            } else if (ch == '.' && !hasDot) {
                hasDot = true;
                state.pos++;
            } else {
                break;
            }
        }
        String token = state.src.substring(start, state.pos);
        try {
            return hasDot ? Double.valueOf(Double.parseDouble(token)) : Long.valueOf(Long.parseLong(token));
        } catch (NumberFormatException ex) {
            throw new ExpressSyntaxException("Invalid number literal: " + token, start);
        }
    }

    private static boolean allComponentRefs(List<Object> values) {
        for (Object v : values) {
            if (!(v instanceof ComponentRef)) {
                return false;
            }
        }
        return true;
    }

    private static Object unwrapRef(Object val) {
        return val instanceof ComponentRef ? ((ComponentRef) val).id : val;
    }

    private static boolean isIdentStart(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || ch == '_';
    }

    private static boolean isIdentPart(char ch) {
        return isIdentStart(ch) || (ch >= '0' && ch <= '9');
    }

    private static final Object OMITTED = new Object();

    private static final class ComponentRef {
        private final String id;

        private ComponentRef(String id) {
            this.id = id;
        }
    }

    private static final class State {
        private final String src;
        private final String defaultCatalogId;
        private int pos;
        private int inlineCounter;
        private final List<A2uiComponent> components = new ArrayList<A2uiComponent>();
        private final Map<String, A2uiComponent> componentsById = new LinkedHashMap<String, A2uiComponent>();
        private final Map<String, Object> dataModel = new LinkedHashMap<String, Object>();

        private State(String src, String defaultCatalogId) {
            this.src = src;
            this.defaultCatalogId = defaultCatalogId;
        }

        private boolean eof() {
            return pos >= src.length();
        }

        private char peek() {
            return src.charAt(pos);
        }

        private void expect(char expected) {
            if (eof() || peek() != expected) {
                throw new ExpressSyntaxException("Expected '" + expected + "' at position " + pos, pos);
            }
            pos++;
        }

        private void skipWhitespaceAndComments() {
            while (!eof()) {
                char ch = peek();
                if (Character.isWhitespace(ch)) {
                    pos++;
                } else if (ch == '#') {
                    skipToEndOfLine();
                } else if (ch == '/' && pos + 1 < src.length() && src.charAt(pos + 1) == '/') {
                    skipToEndOfLine();
                } else {
                    break;
                }
            }
        }

        private void skipOptionalSemicolon() {
            skipWhitespaceAndComments();
            while (!eof() && peek() == ';') {
                pos++;
                skipWhitespaceAndComments();
            }
        }

        private void skipToEndOfLine() {
            while (!eof() && peek() != '\n') {
                pos++;
            }
        }

        private String nextInlineId(String parentId) {
            String prefix = (parentId == null || parentId.isEmpty()) ? "node" : parentId;
            return prefix + "__" + (++inlineCounter);
        }

        private void registerComponent(A2uiComponent comp) {
            if (componentsById.containsKey(comp.getId())) {
                for (int i = 0; i < components.size(); i++) {
                    if (comp.getId().equals(components.get(i).getId())) {
                        components.set(i, comp);
                        break;
                    }
                }
            } else {
                components.add(comp);
            }
            componentsById.put(comp.getId(), comp);
        }
    }

    public static final class ParseOutput {
        private final A2uiEnvelope createSurfaceEnvelope;
        private final List<A2uiComponent> components;
        private final Map<String, Object> dataModel;

        public ParseOutput(A2uiEnvelope createSurfaceEnvelope,
                           List<A2uiComponent> components,
                           Map<String, Object> dataModel) {
            this.createSurfaceEnvelope = createSurfaceEnvelope;
            this.components = Collections.unmodifiableList(new ArrayList<A2uiComponent>(components));
            this.dataModel = Collections.unmodifiableMap(new LinkedHashMap<String, Object>(dataModel));
        }

        public A2uiEnvelope getCreateSurfaceEnvelope() {
            return createSurfaceEnvelope;
        }

        public List<A2uiComponent> getComponents() {
            return components;
        }

        public Map<String, Object> getDataModel() {
            return dataModel;
        }
    }

    public static final class ExpressSyntaxException extends RuntimeException {
        private final int position;

        public ExpressSyntaxException(String message, int position) {
            super(message);
            this.position = position;
        }

        public int getPosition() {
            return position;
        }
    }
}

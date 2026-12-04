package io.github.lnyocly.ai4j.cli.rpc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Schema defaults, partial-patch merge, validation, and deep-copy helpers for the
 * shared {@code appearance} namespace in {@link RuntimeSettingsStore}.
 *
 * <p>Model (dec_EA97655AE834BFE23F9790F000):
 * <ul>
 *   <li>{@code appearance.gui}: desktop GUI binding ({@code mode}, {@code preset}, {@code density},
 *       {@code contrast}, {@code reduceMotion})</li>
 *   <li>{@code appearance.tui}: terminal TUI binding ({@code preset}, {@code followGui}) —
 *       independent from GUI by default ({@code followGui = false}, {@code preset = "opencode"})</li>
 *   <li>{@code appearance.customThemes}: shared parametric skin library usable by both GUI and TUI</li>
 * </ul>
 */
final class AppearanceSettingsSupport {

    static final String DEFAULT_GUI_MODE = "light";
    static final String DEFAULT_GUI_PRESET = "ai4j-neutral";
    static final String DEFAULT_GUI_DENSITY = "compact";
    static final int DEFAULT_GUI_CONTRAST = 50;
    static final int DEFAULT_GUI_ZOOM = 100;
    static final int MIN_GUI_ZOOM = 80;
    static final int MAX_GUI_ZOOM = 150;
    static final String DEFAULT_TUI_PRESET = "opencode";
    private static final int MAX_CUSTOM_THEMES = 64;
    private static final Pattern HEX_COLOR_PATTERN = Pattern.compile("^#[0-9a-fA-F]{6}$");
    private static final Set<String> RESERVED_BUILTIN_THEME_IDS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "ai4j-neutral",
                    "ai4j-neutral-light",
                    "ai4j-light",
                    "claude-warm",
                    "opencode",
                    "catppuccin",
                    "tokyo-night",
                    "midnight-rose"
            ))
    );

    private AppearanceSettingsSupport() {
    }

    static Map<String, Object> createDefaultAppearance() {
        Map<String, Object> gui = new LinkedHashMap<String, Object>();
        gui.put("mode", DEFAULT_GUI_MODE);
        gui.put("preset", DEFAULT_GUI_PRESET);
        gui.put("density", DEFAULT_GUI_DENSITY);
        gui.put("contrast", Integer.valueOf(DEFAULT_GUI_CONTRAST));
        gui.put("zoom", Integer.valueOf(DEFAULT_GUI_ZOOM));
        gui.put("reduceMotion", Boolean.FALSE);

        Map<String, Object> tui = new LinkedHashMap<String, Object>();
        tui.put("preset", DEFAULT_TUI_PRESET);
        tui.put("followGui", Boolean.FALSE);

        Map<String, Object> appearance = new LinkedHashMap<String, Object>();
        appearance.put("gui", gui);
        appearance.put("tui", tui);
        appearance.put("customThemes", new ArrayList<Map<String, Object>>());
        return appearance;
    }

    static void mergePatch(Map<String, Object> target, Map<String, Object> patch) {
        if (target == null || patch == null) {
            return;
        }
        if (patch.get("gui") instanceof Map) {
            Map<String, Object> currentGui = asStringObjectMap(target.get("gui"));
            if (currentGui == null) {
                currentGui = new LinkedHashMap<String, Object>();
            }
            Map<?, ?> patchGui = (Map<?, ?>) patch.get("gui");
            for (Map.Entry<?, ?> entry : patchGui.entrySet()) {
                if (entry.getKey() != null) {
                    currentGui.put(String.valueOf(entry.getKey()), deepCopy(entry.getValue()));
                }
            }
            target.put("gui", currentGui);
        }
        if (patch.get("tui") instanceof Map) {
            Map<String, Object> currentTui = asStringObjectMap(target.get("tui"));
            if (currentTui == null) {
                currentTui = new LinkedHashMap<String, Object>();
            }
            Map<?, ?> patchTui = (Map<?, ?>) patch.get("tui");
            for (Map.Entry<?, ?> entry : patchTui.entrySet()) {
                if (entry.getKey() != null) {
                    currentTui.put(String.valueOf(entry.getKey()), deepCopy(entry.getValue()));
                }
            }
            target.put("tui", currentTui);
        }
        if (patch.containsKey("customThemes")) {
            target.put("customThemes", deepCopy(patch.get("customThemes")));
        }
    }

    static void normalizeAppearanceSection(Map<String, Object> appearance,
                                           String fallbackGuiMode,
                                           boolean preferFallbackGuiMode) {
        if (appearance == null) {
            return;
        }
        Map<String, Object> rawGui = asStringObjectMap(appearance.get("gui"));
        Map<String, Object> rawTui = asStringObjectMap(appearance.get("tui"));

        String resolvedMode;
        if (preferFallbackGuiMode && isValidMode(fallbackGuiMode)) {
            resolvedMode = normalizeMode(fallbackGuiMode, DEFAULT_GUI_MODE);
        } else {
            Object modeObj = rawGui == null ? null : rawGui.get("mode");
            if (isValidMode(modeObj)) {
                resolvedMode = normalizeMode(modeObj, DEFAULT_GUI_MODE);
            } else if (isValidMode(fallbackGuiMode)) {
                resolvedMode = normalizeMode(fallbackGuiMode, DEFAULT_GUI_MODE);
            } else {
                resolvedMode = DEFAULT_GUI_MODE;
            }
        }

        Map<String, Object> cleanGui = new LinkedHashMap<String, Object>();
        cleanGui.put("mode", resolvedMode);
        cleanGui.put("preset", normalizeNonEmptyString(rawGui == null ? null : rawGui.get("preset"), DEFAULT_GUI_PRESET));
        cleanGui.put("density", normalizeDensity(rawGui == null ? null : rawGui.get("density")));
        cleanGui.put("contrast", Integer.valueOf(clampInt(parseIntOrDefault(
                rawGui == null ? null : rawGui.get("contrast"), DEFAULT_GUI_CONTRAST), 0, 100)));
        cleanGui.put("zoom", Integer.valueOf(clampInt(parseIntOrDefault(
                rawGui == null ? null : rawGui.get("zoom"), DEFAULT_GUI_ZOOM), MIN_GUI_ZOOM, MAX_GUI_ZOOM)));
        cleanGui.put("reduceMotion", Boolean.valueOf(parseBooleanOrDefault(
                rawGui == null ? null : rawGui.get("reduceMotion"), false)));

        Map<String, Object> cleanTui = new LinkedHashMap<String, Object>();
        cleanTui.put("preset", normalizeNonEmptyString(rawTui == null ? null : rawTui.get("preset"), DEFAULT_TUI_PRESET));
        cleanTui.put("followGui", Boolean.valueOf(parseBooleanOrDefault(
                rawTui == null ? null : rawTui.get("followGui"), false)));

        List<Map<String, Object>> cleanThemes = normalizeCustomThemes(appearance.get("customThemes"));

        appearance.clear();
        appearance.put("gui", cleanGui);
        appearance.put("tui", cleanTui);
        appearance.put("customThemes", cleanThemes);
    }

    static String extractGuiMode(Map<String, Object> appearance) {
        if (appearance == null) {
            return DEFAULT_GUI_MODE;
        }
        Map<String, Object> gui = asStringObjectMap(appearance.get("gui"));
        return normalizeMode(gui == null ? null : gui.get("mode"), DEFAULT_GUI_MODE);
    }

    static String normalizeMode(Object raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String s = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if ("light".equals(s) || "dark".equals(s) || "system".equals(s)) {
            return s;
        }
        return fallback;
    }

    static boolean isValidMode(Object raw) {
        if (raw == null) {
            return false;
        }
        String s = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        return "light".equals(s) || "dark".equals(s) || "system".equals(s);
    }

    static String normalizeDensity(Object raw) {
        if (raw == null) {
            return DEFAULT_GUI_DENSITY;
        }
        String s = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if ("comfortable".equals(s)) {
            return "comfortable";
        }
        return DEFAULT_GUI_DENSITY;
    }

    static List<Map<String, Object>> normalizeCustomThemes(Object raw) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        if (!(raw instanceof List)) {
            return result;
        }
        Map<String, Map<String, Object>> byId = new LinkedHashMap<String, Map<String, Object>>();
        List<?> items = (List<?>) raw;
        for (Object item : items) {
            if (byId.size() >= MAX_CUSTOM_THEMES) {
                break;
            }
            Map<String, Object> sanitized = sanitizeCustomTheme(item);
            if (sanitized != null) {
                String id = String.valueOf(sanitized.get("id"));
                byId.put(id, sanitized);
            }
        }
        result.addAll(byId.values());
        return result;
    }

    private static Map<String, Object> sanitizeCustomTheme(Object raw) {
        Map<String, Object> map = asStringObjectMap(raw);
        if (map == null) {
            return null;
        }
        String rawId = sanitizeThemeId(map.get("id"));
        String id = disambiguateCustomThemeId(rawId);
        String surface = normalizeHexColor(map.get("surface"));
        String ink = normalizeHexColor(map.get("ink"));
        String accent = normalizeHexColor(map.get("accent"));
        if (id == null || surface == null || ink == null || accent == null) {
            return null;
        }
        String label = normalizeNonEmptyString(map.get("label"), id);
        if (label.length() > 64) {
            label = label.substring(0, 64);
        }
        String variant = normalizeVariant(map.get("variant"));
        int contrast = clampInt(parseIntOrDefault(map.get("contrast"), DEFAULT_GUI_CONTRAST), 0, 100);

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("label", label);
        out.put("variant", variant);
        out.put("surface", surface);
        out.put("ink", ink);
        out.put("accent", accent);
        out.put("contrast", Integer.valueOf(contrast));

        Map<String, Object> rawSemantic = asStringObjectMap(map.get("semanticColors"));
        if (rawSemantic != null) {
            Map<String, Object> cleanSemantic = new LinkedHashMap<String, Object>();
            String diffAdded = normalizeHexColor(rawSemantic.get("diffAdded"));
            String diffRemoved = normalizeHexColor(rawSemantic.get("diffRemoved"));
            String skill = normalizeHexColor(rawSemantic.get("skill"));
            if (diffAdded != null) {
                cleanSemantic.put("diffAdded", diffAdded);
            }
            if (diffRemoved != null) {
                cleanSemantic.put("diffRemoved", diffRemoved);
            }
            if (skill != null) {
                cleanSemantic.put("skill", skill);
            }
            if (!cleanSemantic.isEmpty()) {
                out.put("semanticColors", cleanSemantic);
            }
        }

        Map<String, Object> rawFonts = asStringObjectMap(map.get("fonts"));
        if (rawFonts != null) {
            Map<String, Object> cleanFonts = new LinkedHashMap<String, Object>();
            String uiFont = normalizeOptionalFont(rawFonts.get("ui"));
            String codeFont = normalizeOptionalFont(rawFonts.get("code"));
            if (uiFont != null) {
                cleanFonts.put("ui", uiFont);
            }
            if (codeFont != null) {
                cleanFonts.put("code", codeFont);
            }
            if (!cleanFonts.isEmpty()) {
                out.put("fonts", cleanFonts);
            }
        }

        return out;
    }

    private static String sanitizeThemeId(Object raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < trimmed.length() && sb.length() < 64; i++) {
            char c = trimmed.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                sb.append(c);
            } else if (c == ' ' || c == '.') {
                sb.append('-');
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    static String disambiguateCustomThemeId(String sanitizedId) {
        if (sanitizedId == null || sanitizedId.isEmpty()) {
            return null;
        }
        if (!RESERVED_BUILTIN_THEME_IDS.contains(sanitizedId)) {
            return sanitizedId;
        }
        String suffix = "-custom";
        int maxPrefix = 64 - suffix.length();
        String prefix = sanitizedId.length() > maxPrefix ? sanitizedId.substring(0, maxPrefix) : sanitizedId;
        return prefix + suffix;
    }

    private static String normalizeVariant(Object raw) {
        if (raw == null) {
            return "dark";
        }
        String s = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        return "light".equals(s) ? "light" : "dark";
    }

    private static String normalizeHexColor(Object raw) {
        if (raw == null) {
            return null;
        }
        String s = String.valueOf(raw).trim();
        if (!HEX_COLOR_PATTERN.matcher(s).matches()) {
            return null;
        }
        return s.toLowerCase(Locale.ROOT);
    }

    private static String normalizeOptionalFont(Object raw) {
        if (raw == null) {
            return null;
        }
        String s = String.valueOf(raw).trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) {
            return null;
        }
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    private static String normalizeNonEmptyString(Object raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? fallback : s;
    }

    private static int parseIntOrDefault(Object raw, int fallback) {
        if (raw instanceof Number) {
            return ((Number) raw).intValue();
        }
        if (raw instanceof String) {
            try {
                return Integer.parseInt(((String) raw).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static boolean parseBooleanOrDefault(Object raw, boolean fallback) {
        if (raw instanceof Boolean) {
            return ((Boolean) raw).booleanValue();
        }
        if (raw instanceof String) {
            String s = ((String) raw).trim().toLowerCase(Locale.ROOT);
            if ("true".equals(s)) {
                return true;
            }
            if ("false".equals(s)) {
                return false;
            }
        }
        return fallback;
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static Map<String, Object> asStringObjectMap(Object raw) {
        if (!(raw instanceof Map)) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) raw).entrySet()) {
            if (entry.getKey() != null) {
                out.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return out;
    }

    static Object deepCopy(Object value) {
        if (value instanceof Map) {
            Map<String, Object> copy = new LinkedHashMap<String, Object>();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                if (entry.getKey() != null) {
                    copy.put(String.valueOf(entry.getKey()), deepCopy(entry.getValue()));
                }
            }
            return copy;
        }
        if (value instanceof List) {
            List<?> src = (List<?>) value;
            List<Object> copy = new ArrayList<Object>(src.size());
            for (Object item : src) {
                copy.add(deepCopy(item));
            }
            return copy;
        }
        return value;
    }
}

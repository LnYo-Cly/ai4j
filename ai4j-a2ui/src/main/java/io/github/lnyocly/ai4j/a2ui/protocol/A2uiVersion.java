package io.github.lnyocly.ai4j.a2ui.protocol;

import java.util.Locale;

/**
 * Canonical A2UI 1.0 protocol constants and narrow v1.0 inbound transition alias helpers.
 *
 * <p>Outbound wire envelopes always emit strict v1.0 canonical identifiers ({@code "1.0"},
 * {@code application/a2ui+json}, {@code a2uiRendererCapabilities}). Inbound decoding accepts
 * the three v1.0 transition aliases ({@code "v1.0"}, {@code application/json+a2ui},
 * {@code a2uiClientCapabilities}) without carrying deprecated v0.8 compatibility baggage.</p>
 */
public final class A2uiVersion {

    public static final String V1_0 = "1.0";
    public static final String V1_0_ALIAS = "v1.0";

    public static final String BASIC_CATALOG_ID =
            "https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json";
    public static final String STUDIO_CATALOG_ID =
            "https://ai4j.dev/a2ui/catalogs/studio/v1.0";

    public static final String A2A_EXTENSION_URI =
            "https://a2ui.org/a2a-extension/a2ui/v1.0";
    public static final String A2A_EXTENSIONS_HEADER = "X-A2A-Extensions";

    public static final String MIME_TYPE = "application/a2ui+json";
    public static final String LEGACY_MIME_TYPE = "application/json+a2ui";

    public static final String RENDERER_CAPABILITIES_KEY = "a2uiRendererCapabilities";
    public static final String LEGACY_CLIENT_CAPABILITIES_KEY = "a2uiClientCapabilities";

    public static final String AGUI_ACTIVITY_TYPE = "a2ui-surface";

    private A2uiVersion() {
    }

    public static boolean isSupportedInboundVersion(String version) {
        if (version == null) {
            return false;
        }
        String normalized = version.trim();
        return V1_0.equals(normalized) || V1_0_ALIAS.equalsIgnoreCase(normalized);
    }

    public static String normalizeVersion(String version) {
        if (isSupportedInboundVersion(version)) {
            return V1_0;
        }
        throw new IllegalArgumentException("Unsupported A2UI protocol version: " + version);
    }

    public static boolean isA2uiMimeType(String mimeType) {
        if (mimeType == null) {
            return false;
        }
        String normalized = mimeType.trim().toLowerCase(Locale.ROOT);
        int semi = normalized.indexOf(';');
        if (semi >= 0) {
            normalized = normalized.substring(0, semi).trim();
        }
        return MIME_TYPE.equals(normalized) || LEGACY_MIME_TYPE.equals(normalized);
    }
}

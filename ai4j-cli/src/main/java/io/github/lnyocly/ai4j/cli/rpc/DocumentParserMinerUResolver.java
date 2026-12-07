package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.document.mineru.MinerUConfig;
import io.github.lnyocly.ai4j.document.mineru.MinerUService;
import io.github.lnyocly.ai4j.rag.ingestion.SelfHostedMinerUDocumentLoader;

import java.net.URI;
import java.util.Locale;

/**
 * Pure mode/URL/API-key resolution logic for {@link DocumentParserMinerUClient} and
 * {@code ai4j-cli doctor} ({@code kb_mineru}), guaranteeing single-source-of-truth parity.
 */
final class DocumentParserMinerUResolver {

    private DocumentParserMinerUResolver() {
    }

    static String normalizeConfiguredMode(String rawMode) {
        String trimmed = trimToNull(rawMode);
        if (trimmed == null) {
            return DocumentParserMinerUClient.MODE_AUTO;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (DocumentParserMinerUClient.MODE_CLOUD.equals(lower)
                || "cloud-v4".equals(lower)
                || "cloud-lite".equals(lower)) {
            return lower;
        }
        if (DocumentParserMinerUClient.MODE_SELF_HOSTED.equals(lower)
                || "self_hosted".equals(lower)
                || "selfhosted".equals(lower)) {
            return DocumentParserMinerUClient.MODE_SELF_HOSTED;
        }
        if (DocumentParserMinerUClient.MODE_CUSTOM.equals(lower)) {
            return DocumentParserMinerUClient.MODE_CUSTOM;
        }
        return DocumentParserMinerUClient.MODE_AUTO;
    }

    static ResolvedKey resolveApiKey(DocumentParserMinerUClient.Config config) {
        if (config != null && config.getApiKey() != null) {
            return new ResolvedKey(config.getApiKey(), "settings");
        }
        if (config != null && config.getEnv() != null) {
            String envKey = trimToNull(config.getEnv().get("MINERU_API_KEY"));
            if (envKey != null) {
                return new ResolvedKey(envKey, "env:MINERU_API_KEY");
            }
            String envToken = trimToNull(config.getEnv().get("MINERU_TOKEN"));
            if (envToken != null) {
                return new ResolvedKey(envToken, "env:MINERU_TOKEN");
            }
        }
        return new ResolvedKey(null, "none");
    }

    static DocumentParserMinerUClient.EffectiveStatus resolveEffectiveStatus(DocumentParserMinerUClient.Config config) {
        DocumentParserMinerUClient.Config safe = config == null ? DocumentParserMinerUClient.Config.disabled() : config;
        ResolvedKey key = resolveApiKey(safe);
        String v4Base = MinerUService.normalizeBaseUrl(safe.getBaseUrl(), false);
        String liteBase = MinerUService.normalizeBaseUrl(safe.getLiteBaseUrl(), true);
        String configuredMode = safe.getMode();

        if (!safe.isEnabled()) {
            return new DocumentParserMinerUClient.EffectiveStatus(
                    false, configuredMode, DocumentParserMinerUClient.EFFECTIVE_DISABLED, "",
                    v4Base, liteBase, key.present(), key.source, true,
                    "Disabled (using built-in document parser fallback)", "builtin");
        }

        if ("cloud-v4".equals(configuredMode)) {
            String target = resolveCloudUrl(safe.getBaseUrl(), safe.getEndpoint(), false, v4Base);
            if (!isValidHttpUrl(target)) {
                return invalidStatus(configuredMode, target, v4Base, liteBase, key, "Invalid MinerU v4 base URL");
            }
            if (!key.present()) {
                return invalidStatus(configuredMode, target, v4Base, liteBase, key,
                        "cloud-v4 mode requires mineruApiKey or MINERU_API_KEY");
            }
            return new DocumentParserMinerUClient.EffectiveStatus(
                    true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_CLOUD_V4, target,
                    v4Base, liteBase, true, key.source, true, "OK", "mineru-v4");
        }

        if ("cloud-lite".equals(configuredMode)) {
            String target = resolveCloudUrl(safe.getLiteBaseUrl(), safe.getEndpoint(), true, liteBase);
            if (!isValidHttpUrl(target)) {
                return invalidStatus(configuredMode, target, v4Base, liteBase, key, "Invalid MinerU lite base URL");
            }
            return new DocumentParserMinerUClient.EffectiveStatus(
                    true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_CLOUD_LITE, target,
                    v4Base, liteBase, key.present(), key.source, true, "OK", "mineru-lite");
        }

        if (DocumentParserMinerUClient.MODE_CLOUD.equals(configuredMode)) {
            if (key.present()) {
                String target = resolveCloudUrl(safe.getBaseUrl(), safe.getEndpoint(), false, v4Base);
                if (!isValidHttpUrl(target)) {
                    return invalidStatus(configuredMode, target, v4Base, liteBase, key, "Invalid MinerU v4 base URL");
                }
                return new DocumentParserMinerUClient.EffectiveStatus(
                        true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_CLOUD_V4, target,
                        v4Base, liteBase, true, key.source, true, "OK", "mineru-v4");
            }
            String target = resolveCloudUrl(safe.getLiteBaseUrl(), safe.getEndpoint(), true, liteBase);
            if (!isValidHttpUrl(target)) {
                return invalidStatus(configuredMode, target, v4Base, liteBase, key, "Invalid MinerU lite base URL");
            }
            return new DocumentParserMinerUClient.EffectiveStatus(
                    true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_CLOUD_LITE, target,
                    v4Base, liteBase, false, key.source, true, "OK", "mineru-lite");
        }

        if (DocumentParserMinerUClient.MODE_SELF_HOSTED.equals(configuredMode)) {
            String ep = safe.getEndpoint();
            if (ep == null || !isValidHttpUrl(ep)) {
                return invalidStatus(configuredMode, ep, v4Base, liteBase, key,
                        "Self-hosted mode requires a valid HTTP(S) mineruEndpoint (e.g. http://127.0.0.1:8000/file_parse)");
            }
            return new DocumentParserMinerUClient.EffectiveStatus(
                    true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_SELF_HOSTED,
                    normalizeSelfHostedEffectiveUrl(ep),
                    v4Base, liteBase, key.present(), key.source, true, "OK", "mineru-self-hosted");
        }

        if (DocumentParserMinerUClient.MODE_CUSTOM.equals(configuredMode)) {
            String ep = safe.getEndpoint();
            if (ep == null || !isValidHttpUrl(ep)) {
                return invalidStatus(configuredMode, ep, v4Base, liteBase, key,
                        "Custom mode requires a valid HTTP(S) mineruEndpoint");
            }
            return new DocumentParserMinerUClient.EffectiveStatus(
                    true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_CUSTOM, ep,
                    v4Base, liteBase, key.present(), key.source, true, "OK", "mineru-custom");
        }

        // MODE_AUTO
        String ep = safe.getEndpoint();
        if (ep == null) {
            if (key.present()) {
                if (!isValidHttpUrl(v4Base)) {
                    return invalidStatus(configuredMode, v4Base, v4Base, liteBase, key, "Invalid MinerU v4 base URL");
                }
                return new DocumentParserMinerUClient.EffectiveStatus(
                        true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_CLOUD_V4, v4Base,
                        v4Base, liteBase, true, key.source, true, "OK", "mineru-v4");
            }
            if (!isValidHttpUrl(liteBase)) {
                return invalidStatus(configuredMode, liteBase, v4Base, liteBase, key, "Invalid MinerU lite base URL");
            }
            return new DocumentParserMinerUClient.EffectiveStatus(
                    true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_CLOUD_LITE, liteBase,
                    v4Base, liteBase, false, key.source, true, "OK", "mineru-lite");
        }

        if (!isValidHttpUrl(ep)) {
            return invalidStatus(configuredMode, ep, v4Base, liteBase, key, "Enabled but mineruEndpoint is invalid");
        }

        if (looksLikeCloudLiteUrl(ep)) {
            return new DocumentParserMinerUClient.EffectiveStatus(
                    true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_CLOUD_LITE,
                    MinerUService.normalizeBaseUrl(ep, true),
                    v4Base, liteBase, key.present(), key.source, true, "OK", "mineru-lite");
        }

        if (looksLikeCloudV4Url(ep)) {
            if (key.present()) {
                return new DocumentParserMinerUClient.EffectiveStatus(
                        true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_CLOUD_V4,
                        MinerUService.normalizeBaseUrl(ep, false),
                        v4Base, liteBase, true, key.source, true, "OK", "mineru-v4");
            }
            if (!isValidHttpUrl(liteBase)) {
                return invalidStatus(configuredMode, liteBase, v4Base, liteBase, key, "Invalid MinerU lite base URL");
            }
            return new DocumentParserMinerUClient.EffectiveStatus(
                    true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_CLOUD_LITE, liteBase,
                    v4Base, liteBase, false, key.source, true, "OK", "mineru-lite");
        }

        if (looksLikeMinerUCloudHost(ep)) {
            if (key.present()) {
                if (!isValidHttpUrl(v4Base)) {
                    return invalidStatus(configuredMode, v4Base, v4Base, liteBase, key, "Invalid MinerU v4 base URL");
                }
                return new DocumentParserMinerUClient.EffectiveStatus(
                        true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_CLOUD_V4,
                        MinerUService.normalizeBaseUrl(v4Base, false),
                        v4Base, liteBase, true, key.source, true, "OK", "mineru-v4");
            }
            if (!isValidHttpUrl(liteBase)) {
                return invalidStatus(configuredMode, liteBase, v4Base, liteBase, key, "Invalid MinerU lite base URL");
            }
            return new DocumentParserMinerUClient.EffectiveStatus(
                    true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_CLOUD_LITE, liteBase,
                    v4Base, liteBase, false, key.source, true, "OK", "mineru-lite");
        }

        if (looksLikeSelfHostedUrl(ep)) {
            return new DocumentParserMinerUClient.EffectiveStatus(
                    true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_SELF_HOSTED,
                    normalizeSelfHostedEffectiveUrl(ep),
                    v4Base, liteBase, key.present(), key.source, true, "OK", "mineru-self-hosted");
        }

        return new DocumentParserMinerUClient.EffectiveStatus(
                true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_CUSTOM, ep,
                v4Base, liteBase, key.present(), key.source, true, "OK", "mineru-custom");
    }

    static String normalizeSelfHostedEffectiveUrl(String rawEndpoint) {
        String trimmed = stripTrailingSlashes(rawEndpoint);
        if (trimmed.toLowerCase(Locale.ROOT).endsWith("/file_parse")) {
            return trimmed;
        }
        return trimmed + SelfHostedMinerUDocumentLoader.DEFAULT_PARSE_PATH;
    }

    static String stripTrailingFileParse(String effectiveUrl) {
        String trimmed = stripTrailingSlashes(effectiveUrl);
        if (trimmed.toLowerCase(Locale.ROOT).endsWith("/file_parse")) {
            return trimmed.substring(0, trimmed.length() - "/file_parse".length());
        }
        return trimmed;
    }

    static boolean isValidHttpUrl(String raw) {
        if (trimToNull(raw) == null) {
            return false;
        }
        try {
            URI uri = URI.create(raw.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            return scheme != null
                    && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && host != null && !host.trim().isEmpty();
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static DocumentParserMinerUClient.EffectiveStatus invalidStatus(String configuredMode,
                                                                            String effectiveUrl,
                                                                            String v4Base,
                                                                            String liteBase,
                                                                            ResolvedKey key,
                                                                            String reason) {
        return new DocumentParserMinerUClient.EffectiveStatus(
                true, configuredMode, DocumentParserMinerUClient.EFFECTIVE_INVALID, effectiveUrl,
                v4Base, liteBase, key.present(), key.source, false, reason, "invalid");
    }

    private static String resolveCloudUrl(String explicitBaseUrl,
                                          String endpointOverride,
                                          boolean lite,
                                          String normalizedDefault) {
        String defaultConst = lite ? MinerUConfig.DEFAULT_LITE_BASE_URL : MinerUConfig.DEFAULT_BASE_URL;
        if (explicitBaseUrl != null && !explicitBaseUrl.equalsIgnoreCase(defaultConst)) {
            return MinerUService.normalizeBaseUrl(explicitBaseUrl, lite);
        }
        if (endpointOverride != null) {
            if (lite && looksLikeCloudLiteUrl(endpointOverride)) {
                return MinerUService.normalizeBaseUrl(endpointOverride, true);
            }
            if (!lite && looksLikeCloudV4Url(endpointOverride)) {
                return MinerUService.normalizeBaseUrl(endpointOverride, false);
            }
        }
        return normalizedDefault;
    }

    private static boolean looksLikeCloudV4Url(String rawUrl) {
        return extractLowerPath(rawUrl).contains("/api/v4");
    }

    private static boolean looksLikeCloudLiteUrl(String rawUrl) {
        return extractLowerPath(rawUrl).contains("/api/v1/agent");
    }

    private static boolean looksLikeMinerUCloudHost(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl.trim());
            String host = uri.getHost();
            if (host == null) {
                return false;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            return "mineru.net".equals(lower) || lower.endsWith(".mineru.net");
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static boolean looksLikeSelfHostedUrl(String rawUrl) {
        String path = extractLowerPath(rawUrl);
        while (path.endsWith("/") && path.length() > 1) {
            path = path.substring(0, path.length() - 1);
        }
        return path.endsWith("/file_parse");
    }

    private static String stripTrailingSlashes(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        while (trimmed.endsWith("/") && trimmed.length() > 1) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String extractLowerPath(String rawUrl) {
        if (rawUrl == null) {
            return "";
        }
        try {
            String path = URI.create(rawUrl.trim()).getPath();
            return path == null ? "" : path.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException ignored) {
            return rawUrl.toLowerCase(Locale.ROOT);
        }
    }

    static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static final class ResolvedKey {
        final String value;
        final String source;

        ResolvedKey(String value, String source) {
            this.value = value;
            this.source = source;
        }

        boolean present() {
            return value != null && !value.isEmpty();
        }
    }
}

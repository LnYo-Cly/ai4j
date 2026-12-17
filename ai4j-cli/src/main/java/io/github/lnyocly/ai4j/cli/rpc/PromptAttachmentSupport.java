package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.config.CliWorkspaceConfig;
import io.github.lnyocly.ai4j.cli.provider.CliProviderConfigManager;
import io.github.lnyocly.ai4j.cli.provider.CliProviderProfile;
import io.github.lnyocly.ai4j.cli.provider.CliProvidersConfig;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Attachment parsing, local-file vision fallback encoding, attachment-only prompt defaults,
 * and unique provider profile naming helpers extracted from {@link TuiBridgeService}.
 */
final class PromptAttachmentSupport {

    private static final int MAX_MATERIALIZE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_VISION_FALLBACK_BYTES = 8 * 1024 * 1024;

    private PromptAttachmentSupport() {
    }

    static List<Map<String, Object>> parsePromptAttachments(ObjectNode params) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (params == null) {
            return list;
        }
        ArrayNode arr = CliJson.getArray(params, "attachments");
        if (arr == null) {
            return list;
        }
        for (int i = 0; i < arr.size(); i++) {
            ObjectNode obj = CliJson.getObject(arr, i);
            if (obj != null) {
                list.add(CliJson.toPlainMap(obj));
            }
        }
        return list;
    }

    static List<Map<String, Object>> extractVisionImageParts(Path workspacePath, List<Map<String, Object>> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> parts = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> att : attachments) {
            if (att == null) {
                continue;
            }
            String type = str(att.get("type")).toUpperCase(Locale.ROOT);
            String mime = str(att.get("mimeType")).toLowerCase(Locale.ROOT);
            if (!"IMAGE".equals(type) && !mime.startsWith("image/")) {
                continue;
            }
            String rawUrl = att.get("url") != null
                    ? String.valueOf(att.get("url")).trim()
                    : (att.get("dataUrl") != null ? String.valueOf(att.get("dataUrl")).trim() : "");
            if (rawUrl.startsWith("data:image/") || rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
                parts.add(imagePart(rawUrl));
                continue;
            }
            String fallbackDataUrl = readWorkspaceImageAsDataUrl(workspacePath, att, mime);
            if (fallbackDataUrl != null) {
                parts.add(imagePart(fallbackDataUrl));
            }
        }
        return parts;
    }

    static String materializeAndFormatAttachments(Path workspacePath, List<Map<String, Object>> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("<attachments>\n");
        for (int i = 0; i < attachments.size(); i++) {
            Map<String, Object> att = attachments.get(i);
            if (att == null) {
                continue;
            }
            String type = att.get("type") == null ? "DOCUMENT" : String.valueOf(att.get("type"));
            String name = att.get("name") == null ? ("attachment-" + (i + 1)) : String.valueOf(att.get("name"));
            String mime = att.get("mimeType") == null ? "" : String.valueOf(att.get("mimeType"));
            String rawUrl = att.get("url") != null
                    ? String.valueOf(att.get("url"))
                    : (att.get("dataUrl") != null ? String.valueOf(att.get("dataUrl")) : null);
            String savedPath = null;
            if (rawUrl != null && rawUrl.startsWith("data:") && rawUrl.contains(";base64,")) {
                int comma = rawUrl.indexOf(',');
                if (comma > 0 && comma + 1 < rawUrl.length()) {
                    String b64 = rawUrl.substring(comma + 1);
                    try {
                        byte[] decoded = Base64.getDecoder().decode(b64);
                        if (decoded.length > 0 && decoded.length <= MAX_MATERIALIZE_BYTES && workspacePath != null) {
                            Path attachDir = workspacePath.resolve(".ai4j").resolve("attachments");
                            Files.createDirectories(attachDir);
                            String safeName = name.replaceAll("[^a-zA-Z0-9._-]", "_");
                            if (safeName.isEmpty() || ".".equals(safeName) || "..".equals(safeName)) {
                                safeName = "attachment-" + (i + 1);
                            }
                            Path target = attachDir.resolve(System.currentTimeMillis() + "-" + safeName).normalize();
                            if (target.startsWith(attachDir)) {
                                Files.write(target, decoded);
                                savedPath = target.toAbsolutePath().toString();
                                att.put("savedPath", savedPath);
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            sb.append("- [").append(type).append("] name=").append(name);
            if (!mime.isEmpty()) {
                sb.append(" mimeType=").append(mime);
            }
            if (savedPath != null) {
                sb.append(" localPath=").append(savedPath);
            } else if (att.get("path") != null && !str(att.get("path")).isEmpty()) {
                sb.append(" localPath=").append(str(att.get("path")));
            } else if (rawUrl != null && !rawUrl.startsWith("data:")) {
                sb.append(" url=").append(rawUrl);
            }
            sb.append("\n");
        }
        sb.append("</attachments>");
        return sb.toString();
    }

    static String buildAttachmentOnlyModelPrompt(List<Map<String, Object>> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return "";
        }
        boolean hasImage = false;
        for (Map<String, Object> att : attachments) {
            if (att == null) {
                continue;
            }
            String type = str(att.get("type")).toUpperCase(Locale.ROOT);
            String mime = str(att.get("mimeType")).toLowerCase(Locale.ROOT);
            if ("IMAGE".equals(type) || mime.startsWith("image/")) {
                hasImage = true;
                break;
            }
        }
        return hasImage
                ? "Please inspect the attached image(s) and respond."
                : "Please inspect the attached file(s) and respond.";
    }

    static String resolveAttachmentTitleHint(List<Map<String, Object>> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return null;
        }
        for (Map<String, Object> att : attachments) {
            if (att == null) {
                continue;
            }
            String name = str(att.get("name"));
            if (!name.isEmpty()) {
                return name;
            }
        }
        return "Image attachment";
    }

    /**
     * Resolves a collision-free profile name when creating a new provider connection (including
     * multiple API keys against the same website/baseUrl). Existing profiles are never silently overwritten
     * when {@code createNew} is {@code true}.
     */
    static String resolveProfileName(String requestedName,
                                     String providerPlatform,
                                     String baseUrl,
                                     boolean createNew,
                                     Set<String> existingNames) {
        String cleanRequested = requestedName == null ? "" : requestedName.trim();
        String baseSlug;
        if (!cleanRequested.isEmpty()) {
            baseSlug = cleanRequested;
        } else if (createNew) {
            baseSlug = deriveSlugFromBaseUrl(baseUrl, providerPlatform);
        } else {
            String plat = (providerPlatform == null || providerPlatform.trim().isEmpty()) ? "openai" : providerPlatform.trim();
            return plat + "-default";
        }
        if (!createNew || existingNames == null || !containsIgnoreCase(existingNames, baseSlug)) {
            return baseSlug;
        }
        for (int idx = 2; idx < 1000; idx++) {
            String candidate = baseSlug + "-" + idx;
            if (!containsIgnoreCase(existingNames, candidate)) {
                return candidate;
            }
        }
        return baseSlug + "-" + System.currentTimeMillis();
    }

    static String deriveSlugFromBaseUrl(String baseUrl, String providerPlatform) {
        String plat = (providerPlatform == null || providerPlatform.trim().isEmpty()) ? "openai" : providerPlatform.trim();
        if (baseUrl != null && !baseUrl.trim().isEmpty()) {
            try {
                URI uri = URI.create(baseUrl.trim());
                String host = uri.getHost();
                if (host != null && !host.trim().isEmpty()) {
                    String h = host.trim().toLowerCase(Locale.ROOT);
                    if (h.startsWith("api.")) {
                        h = h.substring(4);
                    }
                    String[] labels = h.split("\\.");
                    String picked = labels.length >= 2 ? labels[0] : h;
                    picked = picked.replaceAll("[^a-z0-9_-]", "");
                    if (!picked.isEmpty() && !"www".equals(picked) && !"v1".equals(picked) && !"localhost".equals(picked)) {
                        return picked;
                    }
                    String fallbackHost = host.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "-");
                    if (!fallbackHost.isEmpty()) {
                        return fallbackHost;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return plat;
    }

    private static boolean containsIgnoreCase(Set<String> existingNames, String candidate) {
        for (String name : existingNames) {
            if (name != null && name.equalsIgnoreCase(candidate)) {
                return true;
            }
        }
        return false;
    }

    static List<String> parseCustomModelsParam(ObjectNode params) {
        return parseStringListParam(params, "customModels");
    }

    static List<String> parseEnabledModelsParam(ObjectNode params) {
        return parseStringListParam(params, "enabledModels");
    }

    private static List<String> parseStringListParam(ObjectNode params, String fieldName) {
        if (params == null || !params.has(fieldName) || params.get(fieldName).isNull()) {
            return null;
        }
        ArrayNode arr = CliJson.getArray(params, fieldName);
        List<String> list = new ArrayList<String>();
        if (arr == null) {
            return list;
        }
        Set<String> seen = new java.util.LinkedHashSet<String>();
        for (int i = 0; i < arr.size(); i++) {
            String raw = arr.get(i) == null || arr.get(i).isNull() ? "" : arr.get(i).asText("").trim();
            if (!raw.isEmpty() && seen.add(raw)) {
                list.add(raw);
            }
        }
        return list;
    }

    static String maskApiKey(String apiKey) {
        if (apiKey == null) {
            return "";
        }
        String trimmed = apiKey.trim();
        int len = trimmed.length();
        if (len == 0) {
            return "";
        }
        if (len <= 2) {
            return "**";
        }
        if (len <= 6) {
            return trimmed.substring(0, 1) + "***" + trimmed.substring(len - 1);
        }
        if (len <= 10) {
            return trimmed.substring(0, 2) + "***" + trimmed.substring(len - 2);
        }
        return trimmed.substring(0, 3) + "****" + trimmed.substring(len - 4);
    }

    static String resolveExistingProfileKey(CliProvidersConfig providersConfig, String requestedName) {
        String clean = str(requestedName);
        if (clean.isEmpty() || providersConfig == null || providersConfig.getProfiles() == null) {
            return null;
        }
        Map<String, CliProviderProfile> profiles = providersConfig.getProfiles();
        if (profiles.containsKey(clean)) {
            return clean;
        }
        for (String key : profiles.keySet()) {
            if (key != null && clean.equalsIgnoreCase(key.trim())) {
                return key;
            }
        }
        return null;
    }

    static boolean isProfileCurrentlyActive(CliProvidersConfig providersConfig,
                                            CliWorkspaceConfig workspaceConfig,
                                            String profileKey) {
        String clean = str(profileKey);
        if (clean.isEmpty()) {
            return false;
        }
        String wsActive = workspaceConfig == null ? "" : str(workspaceConfig.getActiveProfile());
        if (!wsActive.isEmpty()) {
            return wsActive.equalsIgnoreCase(clean);
        }
        String defProfile = providersConfig == null ? "" : str(providersConfig.getDefaultProfile());
        return !defProfile.isEmpty() && defProfile.equalsIgnoreCase(clean);
    }

    static boolean removeProfileAndReassignActive(CliProviderConfigManager configManager,
                                                  CliProvidersConfig providersConfig,
                                                  CliWorkspaceConfig workspaceConfig,
                                                  String profileKey) throws IOException {
        Map<String, CliProviderProfile> profiles = providersConfig.getProfiles();
        if (profiles != null) {
            profiles.remove(profileKey);
        }
        String fallbackKey = (profiles == null || profiles.isEmpty()) ? null : profiles.keySet().iterator().next();
        boolean defaultMatched = !str(providersConfig.getDefaultProfile()).isEmpty()
                && str(providersConfig.getDefaultProfile()).equalsIgnoreCase(profileKey);
        if (defaultMatched || fallbackKey == null) {
            providersConfig.setDefaultProfile(fallbackKey);
        }
        configManager.saveProvidersConfig(providersConfig);

        String wsActive = workspaceConfig == null ? "" : str(workspaceConfig.getActiveProfile());
        boolean wsProfileMatched = !wsActive.isEmpty() && wsActive.equalsIgnoreCase(profileKey);
        boolean activeChanged = wsProfileMatched
                || (defaultMatched && wsActive.isEmpty())
                || fallbackKey == null;
        if (workspaceConfig != null && activeChanged) {
            workspaceConfig.setActiveProfile(fallbackKey);
            workspaceConfig.setModelOverride(null);
            configManager.saveWorkspaceConfig(workspaceConfig);
        }
        return activeChanged;
    }

    private static Map<String, Object> imagePart(String url) {
        Map<String, Object> part = new LinkedHashMap<String, Object>();
        part.put("type", "input_image");
        part.put("image_url", url);
        return part;
    }

    private static String readWorkspaceImageAsDataUrl(Path workspacePath, Map<String, Object> att, String mime) {
        if (workspacePath == null) {
            return null;
        }
        String candidate = str(att.get("savedPath"));
        if (candidate.isEmpty()) {
            candidate = str(att.get("path"));
        }
        if (candidate.isEmpty()) {
            return null;
        }
        try {
            Path root = workspacePath.toAbsolutePath().normalize();
            Path raw = Paths.get(candidate);
            Path resolved = (raw.isAbsolute() ? raw : root.resolve(raw)).toAbsolutePath().normalize();
            if (!resolved.startsWith(root) || !Files.isRegularFile(resolved)) {
                return null;
            }
            long size = Files.size(resolved);
            if (size <= 0L || size > MAX_VISION_FALLBACK_BYTES) {
                return null;
            }
            byte[] bytes = Files.readAllBytes(resolved);
            String resolvedMime = (mime != null && mime.startsWith("image/")) ? mime : guessImageMime(resolved.getFileName().toString());
            return "data:" + resolvedMime + ";base64," + Base64.getEncoder().encodeToString(bytes);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String guessImageMime(String fileName) {
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".bmp")) return "image/bmp";
        return "image/png";
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}

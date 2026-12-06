package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Package-private security, ACL, and source-location validation helpers for {@link RagRestController}.
 */
final class RagRestSecuritySupport {

    private static final String CLOUD_METADATA_IP = "169.254.169.254";
    private static final Set<String> PLAIN_TEXT_EXTENSIONS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    ".txt", ".md", ".markdown", ".csv", ".tsv", ".json", ".yaml", ".yml", ".xml", ".log")));

    private RagRestSecuritySupport() {
    }

    static final class RagAccessDeniedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        RagAccessDeniedException(String message) {
            super(message);
        }
    }

    static void authorizeMutation(RagWebRequestAuthorizer authorizer,
                                  String operation,
                                  String dataset,
                                  String resourceId) {
        if (authorizer != null && !authorizer.canMutate(operation, trimToNull(dataset), trimToNull(resourceId))) {
            throw new RagAccessDeniedException("Access denied for operation: " + operation);
        }
    }

    /**
     * Fail-closed asset authorization against server-side {@link FilterExpression} using the
     * owning document's stored chunk metadata in {@link DocumentChunkStore}.
     */
    static boolean isAssetAuthorizedByFilter(MediaAsset asset,
                                             String assetId,
                                             RagPipeline ragPipeline,
                                             FilterExpression serverAcl) throws Exception {
        if (serverAcl == null) {
            return true;
        }
        if (asset == null || ragPipeline == null) {
            return false;
        }
        DocumentChunkStore chunkStore = ragPipeline.getDocumentChunkStore();
        String dataset = firstNonBlank(asset.getDataset(), ragPipeline.getDefaultDataset());
        String documentId = trimToNull(asset.getDocumentId());
        if (chunkStore == null || dataset == null || documentId == null) {
            return false;
        }
        List<RagChunk> chunks = chunkStore.listByDocument(dataset, documentId);
        if (chunks == null || chunks.isEmpty()) {
            return false;
        }
        String targetAssetId = firstNonBlank(asset.getAssetId(), assetId);
        boolean sawExplicitRef = false;
        boolean matchedExplicitRef = false;
        boolean matchedAny = false;
        for (RagChunk chunk : chunks) {
            if (chunk == null) {
                continue;
            }
            boolean refsAsset = targetAssetId != null && chunkReferencesAsset(chunk, targetAssetId);
            if (refsAsset) {
                sawExplicitRef = true;
            }
            if (FilterEvaluator.matches(chunk.getMetadata(), serverAcl)) {
                matchedAny = true;
                if (refsAsset) {
                    matchedExplicitRef = true;
                }
            }
        }
        return sawExplicitRef ? matchedExplicitRef : matchedAny;
    }

    static String validateSourceUri(String sourceUri, RagProperties ragProperties) {
        String trimmed = trimToNull(sourceUri);
        if (trimmed == null) {
            return null;
        }
        URI parsed;
        try {
            parsed = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid sourceUri: " + trimmed, ex);
        }
        String scheme = parsed.getScheme() == null ? null : parsed.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException(
                    "Unsupported sourceUri scheme '" + scheme + "'; only http and https are allowed");
        }
        if (parsed.getUserInfo() != null) {
            throw new IllegalArgumentException("sourceUri must not contain embedded user credentials");
        }
        String host = trimToNull(parsed.getHost());
        if (host == null) {
            throw new IllegalArgumentException("sourceUri must specify a valid host: " + trimmed);
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if (CLOUD_METADATA_IP.equals(lowerHost)) {
            throw new IllegalArgumentException("sourceUri host is not allowed: " + host);
        }
        List<String> allowedHosts = ragProperties != null && ragProperties.getWeb() != null
                ? ragProperties.getWeb().getAllowedSourceUriHosts()
                : null;
        if (allowedHosts != null && !allowedHosts.isEmpty() && !matchesAllowedHost(lowerHost, allowedHosts)) {
            throw new IllegalArgumentException(
                    "sourceUri host is outside configured ai.rag.web.allowed-source-uri-hosts: " + host);
        }
        return trimmed;
    }

    static File validateAndCanonicalizeSourcePath(String sourcePath, RagProperties ragProperties) {
        List<String> configuredRoots = ragProperties == null || ragProperties.getWeb() == null
                ? null
                : ragProperties.getWeb().getAllowedSourceRoots();
        List<Path> canonicalRoots = new ArrayList<Path>();
        if (configuredRoots != null) {
            for (String root : configuredRoots) {
                String trimmedRoot = trimToNull(root);
                if (trimmedRoot == null) {
                    continue;
                }
                try {
                    canonicalRoots.add(new File(trimmedRoot).getCanonicalFile().toPath());
                } catch (IOException ex) {
                    throw new IllegalArgumentException(
                            "Invalid configured ai.rag.web.allowed-source-roots entry: " + trimmedRoot, ex);
                }
            }
        }
        if (canonicalRoots.isEmpty()) {
            throw new IllegalArgumentException(
                    "Local sourcePath ingestion over HTTP is disabled unless ai.rag.web.allowed-source-roots is configured");
        }

        File canonicalTarget;
        try {
            canonicalTarget = new File(sourcePath).getCanonicalFile();
        } catch (IOException ex) {
            throw new IllegalArgumentException("Invalid sourcePath: " + sourcePath, ex);
        }
        Path targetPath = canonicalTarget.toPath();
        for (Path allowedRoot : canonicalRoots) {
            if (targetPath.startsWith(allowedRoot)) {
                return canonicalTarget;
            }
        }
        throw new IllegalArgumentException(
                "sourcePath is outside configured ai.rag.web.allowed-source-roots: " + sourcePath);
    }

    static String sanitizeFileName(String rawName) {
        String trimmed = trimToNull(rawName);
        if (trimmed == null) {
            return "upload.bin";
        }
        String normalized = trimmed.replace('\\', '/');
        int lastSlash = normalized.lastIndexOf('/');
        String base = lastSlash >= 0 ? normalized.substring(lastSlash + 1) : normalized;
        String clean = trimToNull(base);
        return clean == null ? "upload.bin" : clean;
    }

    static String extractSafeExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0 || dot >= fileName.length() - 1) {
            return ".bin";
        }
        String ext = fileName.substring(dot);
        if (ext.length() > 16) {
            return ".bin";
        }
        for (int i = 1; i < ext.length(); i++) {
            char c = ext.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '_' && c != '-') {
                return ".bin";
            }
        }
        return ext.toLowerCase(Locale.ROOT);
    }

    static boolean isPlainTextUpload(String fileName, String contentType) {
        if (contentType != null) {
            String lower = contentType.toLowerCase(Locale.ROOT);
            if (lower.startsWith("text/") || lower.startsWith("application/json")) {
                return true;
            }
        }
        return isPlainTextFileName(fileName);
    }

    static boolean isPlainTextFileName(String fileName) {
        if (fileName == null) {
            return false;
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0) {
            return false;
        }
        return PLAIN_TEXT_EXTENSIONS.contains(fileName.substring(dot).toLowerCase(Locale.ROOT));
    }

    private static boolean matchesAllowedHost(String lowerHost, List<String> allowedHosts) {
        for (String entry : allowedHosts) {
            String trimmed = trimToNull(entry);
            if (trimmed == null) {
                continue;
            }
            String lowerEntry = trimmed.toLowerCase(Locale.ROOT);
            if (lowerEntry.startsWith("*.")) {
                String suffix = lowerEntry.substring(1);
                if (lowerHost.endsWith(suffix) && lowerHost.length() > suffix.length()) {
                    return true;
                }
            } else if (lowerEntry.startsWith(".")) {
                if (lowerHost.endsWith(lowerEntry) && lowerHost.length() > lowerEntry.length()) {
                    return true;
                }
            } else if (lowerHost.equals(lowerEntry)) {
                return true;
            }
        }
        return false;
    }

    private static boolean chunkReferencesAsset(RagChunk chunk, String assetId) {
        if (chunk.getMediaRefs() == null || chunk.getMediaRefs().isEmpty()) {
            return false;
        }
        for (RagMediaRef ref : chunk.getMediaRefs()) {
            if (ref != null && trimToNull(ref.getAssetId()) != null && assetId.equals(ref.getAssetId().trim())) {
                return true;
            }
        }
        return false;
    }

    private static String firstNonBlank(String first, String second) {
        String trimmed = trimToNull(first);
        return trimmed != null ? trimmed : trimToNull(second);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.rag.version.KnowledgeIndexStatus;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Package-private security, ACL, and source-location validation helpers for {@link RagRestController}.
 */
final class RagRestSecuritySupport {

    static final String CODE_KNOWLEDGE_ACCESS_DENIED = "KNOWLEDGE_ACCESS_DENIED";
    static final String CODE_CONFIRMATION_REQUIRED = "CONFIRMATION_REQUIRED";

    private static final String CLOUD_METADATA_IP = "169.254.169.254";
    private static final Set<String> PLAIN_TEXT_EXTENSIONS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    ".txt", ".md", ".markdown", ".csv", ".tsv", ".json", ".yaml", ".yml", ".xml", ".log")));

    private RagRestSecuritySupport() {
    }

    static final class RagAccessDeniedException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String code;

        RagAccessDeniedException(String message) {
            this(CODE_KNOWLEDGE_ACCESS_DENIED, message);
        }

        RagAccessDeniedException(String code, String message) {
            super(message);
            this.code = trimToNull(code) == null ? CODE_KNOWLEDGE_ACCESS_DENIED : code.trim();
        }

        String getCode() {
            return code;
        }
    }

    static void authorizeMutation(RagWebRequestAuthorizer authorizer,
                                  String operation,
                                  String dataset,
                                  String resourceId) {
        if (authorizer != null && !authorizer.canMutate(operation, trimToNull(dataset), trimToNull(resourceId))) {
            throw new RagAccessDeniedException(CODE_KNOWLEDGE_ACCESS_DENIED, "Access denied for operation: " + operation);
        }
    }

    static void authorizeRead(RagWebRequestAuthorizer authorizer,
                              String operation,
                              String dataset,
                              String resourceId) {
        if (authorizer != null && !authorizer.canRead(operation, trimToNull(dataset), trimToNull(resourceId))) {
            throw new RagAccessDeniedException(CODE_KNOWLEDGE_ACCESS_DENIED, "Knowledge access denied");
        }
    }

    static boolean isReadAuthorized(RagWebRequestAuthorizer authorizer,
                                    RagHarnessRbacBridge rbacBridge,
                                    String operation,
                                    String dataset,
                                    String resourceId) {
        if (authorizer != null && !authorizer.canRead(operation, trimToNull(dataset), trimToNull(resourceId))) {
            return false;
        }
        return rbacBridge == null || rbacBridge.isAuthorized(operation, trimToNull(dataset), trimToNull(resourceId), false);
    }

    static void authorizeRead(RagWebRequestAuthorizer authorizer,
                              RagHarnessRbacBridge rbacBridge,
                              String operation,
                              String dataset,
                              String resourceId) {
        if (!isReadAuthorized(authorizer, rbacBridge, operation, dataset, resourceId)) {
            throw new RagAccessDeniedException(CODE_KNOWLEDGE_ACCESS_DENIED, "Knowledge access denied");
        }
    }

    static void authorizeWrite(RagWebRequestAuthorizer authorizer,
                               RagHarnessRbacBridge rbacBridge,
                               String operation,
                               String dataset,
                               String resourceId) {
        authorizeMutation(authorizer, operation, dataset, resourceId);
        if (rbacBridge != null) {
            rbacBridge.enforceAuthorized(operation, trimToNull(dataset), trimToNull(resourceId), true);
        }
    }

    static RagWebRequestAuthorizer composeAuthorizer(final RagWebRequestAuthorizer delegate,
                                                     final RagHarnessRbacBridge rbacBridge) {
        if (rbacBridge == null || !rbacBridge.isEnabled()) {
            return delegate;
        }
        return new RagWebRequestAuthorizer() {
            @Override
            public FilterExpression resolveFilter() {
                return delegate == null ? null : delegate.resolveFilter();
            }

            @Override
            public boolean canRead(String operation, String dataset, String resourceId) {
                if (delegate != null && !delegate.canRead(operation, dataset, resourceId)) {
                    return false;
                }
                return rbacBridge.isAuthorized(operation, dataset, resourceId, false);
            }

            @Override
            public boolean canMutate(String operation, String dataset, String resourceId) {
                if (delegate != null && !delegate.canMutate(operation, dataset, resourceId)) {
                    return false;
                }
                return rbacBridge.isAuthorized(operation, dataset, resourceId, true);
            }
        };
    }

    /**
     * Zero-leakage HTTP 403 response containing strictly code, status, and generic error message.
     * Guarantees no document titles, snippets, or cached excerpts are ever returned.
     */
    static ResponseEntity<Map<String, Object>> forbiddenResponse(RagAccessDeniedException ex) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("code", ex == null ? CODE_KNOWLEDGE_ACCESS_DENIED : ex.getCode());
        body.put("status", KnowledgeIndexStatus.ACCESS_DENIED.getWireValue());
        body.put("error", ex == null || trimToNull(ex.getMessage()) == null ? "Forbidden" : ex.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(body);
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
        if (allowedHosts != null && !allowedHosts.isEmpty()) {
            if (!matchesAllowedHost(lowerHost, allowedHosts)) {
                throw new IllegalArgumentException(
                        "sourceUri host is outside configured ai.rag.web.allowed-source-uri-hosts: " + host);
            }
        } else if (isDisallowedLocalOrPrivateHost(lowerHost)) {
            throw new IllegalArgumentException("sourceUri host is not allowed (local/private address): " + host);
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

    private static boolean isDisallowedLocalOrPrivateHost(String lowerHost) {
        String host = stripTrailingDots(lowerHost);
        if (host.isEmpty()) {
            return true;
        }
        if ("localhost".equals(host)
                || host.endsWith(".localhost")
                || "localhost.localdomain".equals(host)
                || "ip6-localhost".equals(host)
                || "ip6-loopback".equals(host)) {
            return true;
        }
        if (host.startsWith("[") || host.indexOf(':') >= 0) {
            byte[] ipv6 = parseLiteralIpv6(host);
            return ipv6 == null || isDisallowedIpv6(ipv6);
        }
        byte[] ipv4 = parseLiteralIpv4(host);
        if (ipv4 != null) {
            return isDisallowedIpv4(ipv4);
        }
        if (isNumericOrHexIpShorthand(host)) {
            return true;
        }
        return false;
    }

    private static String stripTrailingDots(String host) {
        int end = host.length();
        while (end > 0 && host.charAt(end - 1) == '.') {
            end--;
        }
        return host.substring(0, end);
    }

    private static boolean isNumericOrHexIpShorthand(String host) {
        String[] parts = host.split("\\.", -1);
        for (String part : parts) {
            if (part.isEmpty()) {
                return true;
            }
            boolean hex = part.startsWith("0x") && part.length() > 2;
            int start = hex ? 2 : 0;
            for (int i = start; i < part.length(); i++) {
                char c = part.charAt(i);
                boolean digit = c >= '0' && c <= '9';
                boolean hexChar = hex && ((c >= 'a' && c <= 'f'));
                if (!digit && !hexChar) {
                    return false;
                }
            }
        }
        return true;
    }

    private static byte[] parseLiteralIpv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3) {
                return null;
            }
            int value = 0;
            for (int j = 0; j < part.length(); j++) {
                char c = part.charAt(j);
                if (c < '0' || c > '9') {
                    return null;
                }
                value = value * 10 + (c - '0');
            }
            if (value > 255) {
                return null;
            }
            out[i] = (byte) value;
        }
        return out;
    }

    private static boolean isDisallowedIpv4(byte[] ip) {
        int b0 = ip[0] & 0xFF;
        int b1 = ip[1] & 0xFF;
        if (b0 == 0 || b0 == 10 || b0 == 127) {
            return true;
        }
        if (b0 == 169 && b1 == 254) {
            return true;
        }
        if (b0 == 172 && b1 >= 16 && b1 <= 31) {
            return true;
        }
        return b0 == 192 && b1 == 168;
    }

    private static byte[] parseLiteralIpv6(String raw) {
        String host = raw;
        if (host.startsWith("[")) {
            if (!host.endsWith("]")) {
                return null;
            }
            host = host.substring(1, host.length() - 1);
        }
        int zoneIdx = host.indexOf('%');
        if (zoneIdx >= 0) {
            host = host.substring(0, zoneIdx);
        }
        if (host.isEmpty()) {
            return null;
        }
        int doubleColon = host.indexOf("::");
        if (doubleColon >= 0 && host.indexOf("::", doubleColon + 2) >= 0) {
            return null;
        }
        String leftPart = doubleColon >= 0 ? host.substring(0, doubleColon) : host;
        String rightPart = doubleColon >= 0 ? host.substring(doubleColon + 2) : "";
        int[] leftGroups = parseIpv6SegmentList(leftPart, doubleColon < 0);
        int[] rightGroups = doubleColon >= 0 ? parseIpv6SegmentList(rightPart, true) : new int[0];
        if (leftGroups == null || rightGroups == null) {
            return null;
        }
        int totalGroups = leftGroups.length + rightGroups.length;
        if (doubleColon < 0 ? totalGroups != 8 : totalGroups >= 8) {
            return null;
        }
        byte[] bytes = new byte[16];
        int pos = 0;
        for (int g : leftGroups) {
            bytes[pos++] = (byte) ((g >>> 8) & 0xFF);
            bytes[pos++] = (byte) (g & 0xFF);
        }
        int missing = 8 - totalGroups;
        pos += missing * 2;
        for (int g : rightGroups) {
            bytes[pos++] = (byte) ((g >>> 8) & 0xFF);
            bytes[pos++] = (byte) (g & 0xFF);
        }
        return bytes;
    }

    private static int[] parseIpv6SegmentList(String part, boolean allowIpv4Tail) {
        if (part.isEmpty()) {
            return new int[0];
        }
        String[] tokens = part.split(":", -1);
        List<Integer> groups = new ArrayList<Integer>(8);
        for (int i = 0; i < tokens.length; i++) {
            String token = tokens[i];
            if (token.isEmpty()) {
                return null;
            }
            if (token.indexOf('.') >= 0) {
                if (!allowIpv4Tail || i != tokens.length - 1) {
                    return null;
                }
                byte[] v4 = parseLiteralIpv4(token);
                if (v4 == null) {
                    return null;
                }
                groups.add(Integer.valueOf(((v4[0] & 0xFF) << 8) | (v4[1] & 0xFF)));
                groups.add(Integer.valueOf(((v4[2] & 0xFF) << 8) | (v4[3] & 0xFF)));
            } else {
                if (token.length() > 4) {
                    return null;
                }
                int val = 0;
                for (int j = 0; j < token.length(); j++) {
                    int digit = Character.digit(token.charAt(j), 16);
                    if (digit < 0) {
                        return null;
                    }
                    val = (val << 4) | digit;
                }
                groups.add(Integer.valueOf(val));
            }
        }
        int[] result = new int[groups.size()];
        for (int i = 0; i < groups.size(); i++) {
            result[i] = groups.get(i).intValue();
        }
        return result;
    }

    private static boolean isDisallowedIpv6(byte[] ip) {
        boolean allZeroPrefix10 = true;
        for (int i = 0; i < 10; i++) {
            if (ip[i] != 0) {
                allZeroPrefix10 = false;
                break;
            }
        }
        if (allZeroPrefix10) {
            boolean bytes10to11Zero = ip[10] == 0 && ip[11] == 0;
            boolean bytes10to11Ff = (ip[10] & 0xFF) == 0xFF && (ip[11] & 0xFF) == 0xFF;
            if (bytes10to11Zero) {
                boolean bytes12to14Zero = ip[12] == 0 && ip[13] == 0 && ip[14] == 0;
                if (bytes12to14Zero && (ip[15] == 0 || ip[15] == 1)) {
                    return true; // :: or ::1
                }
                return isDisallowedIpv4(new byte[]{ip[12], ip[13], ip[14], ip[15]});
            }
            if (bytes10to11Ff) {
                return isDisallowedIpv4(new byte[]{ip[12], ip[13], ip[14], ip[15]});
            }
        }
        int b0 = ip[0] & 0xFF;
        int b1 = ip[1] & 0xFF;
        if ((b0 & 0xFE) == 0xFC) {
            return true; // fc00::/7 unique-local
        }
        return b0 == 0xFE && (b1 & 0xC0) == 0x80; // fe80::/10 link-local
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

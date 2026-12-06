package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import lombok.Getter;
import lombok.Setter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads, validates, and writes the optional repository-tracked manifest
 * {@code <workspace>/.ai4j/knowledge.json}.
 *
 * <p><strong>Privacy &amp; Security Hard Gate</strong>: strictly rejects any plaintext API key,
 * Bearer token, secret literal, or machine-local absolute path before writing or loading.
 * Only repository-relative paths, {@link RagPipelineProfile}, remote {@code endpointUrl}, and
 * {@code ${ENV_VAR}} placeholders are allowed in {@code .ai4j/knowledge.json}; actual remote
 * credentials are persisted exclusively under {@code ~/.ai4j/knowledge/credentials.json}.</p>
 */
public final class WorkspaceKnowledgeManifest {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    private static final Pattern ENV_PLACEHOLDER_PATTERN = Pattern.compile("^\\$\\{[A-Z_][A-Z0-9_]*\\}$");
    private static final Pattern WINDOWS_ABS_PATH_PATTERN = Pattern.compile("^[A-Za-z]:[\\\\/]");
    private static final Pattern UNC_ABS_PATH_PATTERN = Pattern.compile("^\\\\\\\\[^\\\\]+\\\\.*");
    private static final Pattern SECRET_TOKEN_PATTERN = Pattern.compile(
            "(?i)(?:^|[\\s\"'=:])(?:sk-[a-z0-9_-]{4,}|sk_[a-z0-9_-]{4,}|ghp_[a-z0-9]{6,}|gho_[a-z0-9]{6,}|"
                    + "github_pat_[a-z0-9_]{6,}|AKIA[0-9A-Z]{8,}|AIza[0-9A-Za-z_-]{10,}|xox[baprs]-[0-9A-Za-z-]{6,})"
    );
    private static final Pattern BEARER_LITERAL_PATTERN = Pattern.compile("(?i)\\bBearer\\s+(?!\\$\\{[A-Z_][A-Z0-9_]*\\})\\S+");

    private static final Set<String> FORBIDDEN_CREDENTIAL_FIELDS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "apikey", "api_key", "token", "bearertoken", "bearer_token",
                    "accesstoken", "access_token", "secret", "password", "authorization",
                    "authheader", "auth_header", "credentials"
            ))
    );

    private static final Set<String> PATH_FIELD_NAMES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "relativepath", "linkedfolderpath", "path", "folderpath", "dirpath", "sourcepath", "localpath"
            ))
    );

    private final Path manifestFile;

    public WorkspaceKnowledgeManifest(Path workspacePath) {
        if (workspacePath == null) {
            throw new IllegalArgumentException("workspacePath is required");
        }
        this.manifestFile = workspacePath.toAbsolutePath().normalize()
                .resolve(".ai4j").resolve("knowledge.json");
    }

    public Path getManifestFile() {
        return manifestFile;
    }

    public boolean exists() {
        return Files.isRegularFile(manifestFile);
    }

    public ManifestDocument load() throws IOException {
        if (!Files.isRegularFile(manifestFile)) {
            return new ManifestDocument();
        }
        byte[] raw = Files.readAllBytes(manifestFile);
        String text = new String(raw, StandardCharsets.UTF_8);
        if (text.trim().isEmpty()) {
            return new ManifestDocument();
        }
        validateRawManifestJson(text);
        ManifestDocument doc = JsonCodec.fromJson(text, ManifestDocument.class);
        if (doc == null) {
            return new ManifestDocument();
        }
        if (doc.datasets == null) {
            doc.datasets = new ArrayList<ManifestDatasetEntry>();
        }
        validateDocument(doc);
        return doc;
    }

    public void save(ManifestDocument document) throws IOException {
        if (document == null) {
            throw new IllegalArgumentException("manifest document is required");
        }
        validateDocument(document);
        String json = CliJson.toPrettyJson(document);
        validateRawManifestJson(json);
        Path parent = manifestFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(manifestFile, json.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Validates an arbitrary raw JSON payload intended for {@code .ai4j/knowledge.json} and
     * writes it only if it passes all secret and absolute-path checks.
     */
    public void validateAndWriteRawJson(String rawJson) throws IOException {
        validateRawManifestJson(rawJson);
        ManifestDocument parsed = JsonCodec.fromJson(rawJson, ManifestDocument.class);
        validateDocument(parsed);
        Path parent = manifestFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(manifestFile, rawJson.getBytes(StandardCharsets.UTF_8));
    }

    public static void validateDocument(ManifestDocument document) {
        if (document == null) {
            throw new IllegalArgumentException("Manifest document must not be null");
        }
        if (document.datasets == null) {
            return;
        }
        for (ManifestDatasetEntry entry : document.datasets) {
            validateEntry(entry);
        }
    }

    public static void validateEntry(ManifestDatasetEntry entry) {
        if (entry == null) {
            throw new IllegalArgumentException("Manifest dataset entry must not be null");
        }
        rejectSecretLiteral("id", entry.id);
        if (entry.id != null && !entry.id.trim().isEmpty()) {
            SharedPersonalKnowledgeContext.validateDatasetId(entry.id);
        }
        rejectSecretLiteral("name", entry.name);
        rejectSecretLiteral("description", entry.description);

        if (entry.relativePath != null && !entry.relativePath.trim().isEmpty()) {
            validateRelativeWorkspacePath("relativePath", entry.relativePath);
        }
        if (entry.linkedPaths != null) {
            for (String p : entry.linkedPaths) {
                if (p != null && !p.trim().isEmpty()) {
                    validateRelativeWorkspacePath("linkedPaths", p);
                }
            }
        }
        if (entry.remote != null) {
            rejectSecretLiteral("remote.endpointUrl", entry.remote.endpointUrl);
            if (entry.remote.endpointUrl != null && entry.remote.endpointUrl.contains("@")) {
                throw new IllegalArgumentException(
                        "Rejected .ai4j/knowledge.json: remote.endpointUrl must not embed credentials");
            }
            rejectSecretLiteral("remote.remoteDataset", entry.remote.remoteDataset);
            if (entry.remote.authEnvVar != null && !entry.remote.authEnvVar.trim().isEmpty()) {
                String ref = entry.remote.authEnvVar.trim();
                if (!ENV_PLACEHOLDER_PATTERN.matcher(ref).matches()) {
                    throw new IllegalArgumentException(
                            "Rejected .ai4j/knowledge.json: remote.authEnvVar must be an ${ENV_VAR} placeholder (never a plaintext token)");
                }
            }
        }
        if (entry.profile != null) {
            rejectSecretLiteral("profile.embeddingModel", entry.profile.getEmbeddingModel());
            rejectSecretLiteral("profile.rerankerModel", entry.profile.getRerankerModel());
        }
    }

    public static void validateRawManifestJson(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) {
            throw new IllegalArgumentException("Manifest JSON must not be blank");
        }
        JsonNode root;
        try {
            root = JsonCodec.readTree(rawJson);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Invalid JSON for .ai4j/knowledge.json: " + ex.getMessage(), ex);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Manifest root must be a JSON object");
        }
        scanJsonNode("$", root);
    }

    private static void scanJsonNode(String path, JsonNode node) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String key = entry.getKey();
                JsonNode val = entry.getValue();
                String fieldPath = path + "." + key;
                String lowerKey = key == null ? "" : key.trim().toLowerCase(Locale.ROOT);

                if (FORBIDDEN_CREDENTIAL_FIELDS.contains(lowerKey)) {
                    if (val != null && !val.isNull()) {
                        String textVal = val.isTextual() ? val.asText().trim() : val.toString();
                        if (!textVal.isEmpty() && !ENV_PLACEHOLDER_PATTERN.matcher(textVal).matches()) {
                            throw new IllegalArgumentException(
                                    "Rejected .ai4j/knowledge.json: plaintext credential field '" + fieldPath
                                            + "' is forbidden; store credentials in ~/.ai4j/knowledge/credentials.json or use ${ENV_VAR}");
                        }
                    }
                }
                if (PATH_FIELD_NAMES.contains(lowerKey) && val != null && val.isTextual()) {
                    String textVal = val.asText().trim();
                    if (!textVal.isEmpty()) {
                        validateRelativeWorkspacePath(fieldPath, textVal);
                    }
                }
                scanJsonNode(fieldPath, val);
            }
            return;
        }
        if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                scanJsonNode(path + "[" + i + "]", node.get(i));
            }
            return;
        }
        if (node.isTextual()) {
            String value = node.asText();
            rejectSecretLiteral(path, value);
            if (!path.endsWith("endpointUrl") && isAbsoluteLocalPath(value)) {
                throw new IllegalArgumentException(
                        "Rejected .ai4j/knowledge.json: local absolute path at '" + path
                                + "' is forbidden; use a workspace-relative path instead");
            }
        }
    }

    public static void validateRelativeWorkspacePath(String fieldName, String rawPath) {
        if (rawPath == null || rawPath.trim().isEmpty()) {
            return;
        }
        String trimmed = rawPath.trim();
        if (isAbsoluteLocalPath(trimmed)) {
            throw new IllegalArgumentException(
                    "Rejected .ai4j/knowledge.json: absolute local path in '" + fieldName
                            + "' is forbidden (" + trimmed + "); use a workspace-relative path");
        }
        String normalized = trimmed.replace('\\', '/');
        for (String seg : normalized.split("/")) {
            if ("..".equals(seg)) {
                throw new IllegalArgumentException(
                        "Rejected .ai4j/knowledge.json: path traversal '..' in '" + fieldName + "' is forbidden");
            }
        }
    }

    public static boolean isAbsoluteLocalPath(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return false;
        }
        if (WINDOWS_ABS_PATH_PATTERN.matcher(trimmed).find()) {
            return true;
        }
        if (UNC_ABS_PATH_PATTERN.matcher(trimmed).matches()) {
            return true;
        }
        if (trimmed.startsWith("/") || trimmed.startsWith("\\") || trimmed.startsWith("~/") || trimmed.startsWith("~\\")) {
            return true;
        }
        return false;
    }

    public static void rejectSecretLiteral(String fieldName, String value) {
        if (value == null || value.trim().isEmpty()) {
            return;
        }
        String trimmed = value.trim();
        if (ENV_PLACEHOLDER_PATTERN.matcher(trimmed).matches()) {
            return;
        }
        if (SECRET_TOKEN_PATTERN.matcher(trimmed).find() || BEARER_LITERAL_PATTERN.matcher(trimmed).find()) {
            throw new IllegalArgumentException(
                    "Rejected .ai4j/knowledge.json: plaintext API key/token detected in '" + fieldName
                            + "'; use ${ENV_VAR} placeholder or store locally in ~/.ai4j/knowledge/credentials.json");
        }
    }

    public static ManifestDatasetEntry fromDatasetRecord(KnowledgeDatasetModels.DatasetRecord rec, Path workspaceRoot) {
        ManifestDatasetEntry entry = new ManifestDatasetEntry();
        entry.id = rec.id;
        entry.name = rec.name;
        entry.description = rec.description;
        entry.scope = rec.scope;
        entry.sourceType = rec.sourceType;
        entry.autoSync = rec.autoSync;
        entry.readOnly = rec.readOnly;
        entry.profile = rec.profile;
        if (rec.manifestRelativePath != null && !rec.manifestRelativePath.trim().isEmpty()) {
            entry.relativePath = rec.manifestRelativePath.trim().replace('\\', '/');
        } else if (rec.linkedFolderPath != null && !rec.linkedFolderPath.trim().isEmpty() && workspaceRoot != null) {
            Path absWs = workspaceRoot.toAbsolutePath().normalize();
            Path absLinked = absWs.resolve(rec.linkedFolderPath).normalize();
            if (!absLinked.startsWith(absWs)) {
                throw new IllegalArgumentException(
                        "Cannot persist linked folder outside workspace to .ai4j/knowledge.json: " + rec.linkedFolderPath);
            }
            String rel = absWs.relativize(absLinked).toString().replace('\\', '/');
            entry.relativePath = rel.isEmpty() ? "." : rel;
        }
        if (rec.remote != null) {
            entry.remote = rec.remote.copy();
        }
        validateEntry(entry);
        return entry;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ManifestDocument {
        public int schemaVersion = CURRENT_SCHEMA_VERSION;
        public List<ManifestDatasetEntry> datasets = new ArrayList<ManifestDatasetEntry>();
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ManifestDatasetEntry {
        public String id;
        public String name;
        public String description;
        public KnowledgeDatasetModels.DatasetScope scope = KnowledgeDatasetModels.DatasetScope.WORKSPACE;
        public KnowledgeDatasetModels.DatasetSourceType sourceType = KnowledgeDatasetModels.DatasetSourceType.LINKED_FOLDER;
        public String relativePath;
        public List<String> linkedPaths;
        public boolean autoSync;
        public boolean readOnly;
        public RagPipelineProfile profile;
        public KnowledgeDatasetModels.RemoteConfig remote;
    }

    /**
     * Local-only credentials store under {@code ~/.ai4j/knowledge/credentials.json}.
     * Never written inside any workspace repository.
     */
    public static final class LocalCredentialsStore {
        private final Path credentialsFile;
        private final Object lock = new Object();

        public LocalCredentialsStore(Path credentialsFile) {
            this.credentialsFile = credentialsFile.toAbsolutePath().normalize();
        }

        public static String scopedKey(KnowledgeDatasetModels.DatasetScope scope, String repoHash, String datasetId) {
            String cleanId = SharedPersonalKnowledgeContext.validateDatasetId(datasetId);
            if (scope == KnowledgeDatasetModels.DatasetScope.PERSONAL) {
                return "personal/" + cleanId;
            }
            String cleanRepo = (repoHash == null || repoHash.trim().isEmpty())
                    ? "default"
                    : KnowledgeStorageContext.safeSegment(repoHash);
            return "workspaces/" + cleanRepo + "/" + cleanId;
        }

        public String getToken(KnowledgeDatasetModels.DatasetScope scope, String repoHash, String datasetId) {
            if (datasetId == null || datasetId.trim().isEmpty()) {
                return null;
            }
            String key = scopedKey(scope, repoHash, datasetId);
            synchronized (lock) {
                Map<String, String> all = loadAllLocked();
                String v = all.get(key);
                if (v == null || v.trim().isEmpty()) {
                    // Read-only backward-compatible fallback to legacy flat key
                    v = all.get(datasetId.trim());
                }
                return v == null || v.trim().isEmpty() ? null : v.trim();
            }
        }

        public boolean hasToken(KnowledgeDatasetModels.DatasetScope scope, String repoHash, String datasetId) {
            return getToken(scope, repoHash, datasetId) != null;
        }

        public void saveToken(KnowledgeDatasetModels.DatasetScope scope,
                              String repoHash,
                              String datasetId,
                              String token) throws IOException {
            String key = scopedKey(scope, repoHash, datasetId);
            synchronized (lock) {
                Map<String, String> all = loadAllLocked();
                if (token == null || token.trim().isEmpty()) {
                    all.remove(key);
                } else {
                    all.put(key, token.trim());
                }
                saveAllLocked(all);
            }
        }

        public void removeToken(KnowledgeDatasetModels.DatasetScope scope,
                                String repoHash,
                                String datasetId) throws IOException {
            if (datasetId == null || datasetId.trim().isEmpty()) {
                return;
            }
            String key;
            try {
                key = scopedKey(scope, repoHash, datasetId);
            } catch (IllegalArgumentException ignored) {
                return;
            }
            synchronized (lock) {
                Map<String, String> all = loadAllLocked();
                if (all.remove(key) != null) {
                    saveAllLocked(all);
                }
            }
        }

        public String getToken(String datasetId) {
            if (datasetId == null || datasetId.trim().isEmpty()) {
                return null;
            }
            synchronized (lock) {
                Map<String, String> all = loadAllLocked();
                String v = all.get(datasetId.trim());
                return v == null || v.trim().isEmpty() ? null : v.trim();
            }
        }

        public boolean hasToken(String datasetId) {
            return getToken(datasetId) != null;
        }

        public void saveToken(String datasetId, String token) throws IOException {
            if (datasetId == null || datasetId.trim().isEmpty()) {
                throw new IllegalArgumentException("datasetId is required");
            }
            synchronized (lock) {
                Map<String, String> all = loadAllLocked();
                if (token == null || token.trim().isEmpty()) {
                    all.remove(datasetId.trim());
                } else {
                    all.put(datasetId.trim(), token.trim());
                }
                saveAllLocked(all);
            }
        }

        public void removeToken(String datasetId) throws IOException {
            if (datasetId == null || datasetId.trim().isEmpty()) {
                return;
            }
            synchronized (lock) {
                Map<String, String> all = loadAllLocked();
                if (all.remove(datasetId.trim()) != null) {
                    saveAllLocked(all);
                }
            }
        }

        private Map<String, String> loadAllLocked() {
            Map<String, String> result = new LinkedHashMap<String, String>();
            if (!Files.isRegularFile(credentialsFile)) {
                return result;
            }
            try {
                JsonNode root = JsonCodec.readTree(new String(Files.readAllBytes(credentialsFile), StandardCharsets.UTF_8));
                JsonNode tokensNode = root != null && root.has("tokens") && root.get("tokens").isObject()
                        ? root.get("tokens")
                        : root;
                if (tokensNode != null && tokensNode.isObject()) {
                    Iterator<Map.Entry<String, JsonNode>> it = tokensNode.fields();
                    while (it.hasNext()) {
                        Map.Entry<String, JsonNode> e = it.next();
                        if (e.getValue() != null && e.getValue().isTextual()) {
                            result.put(e.getKey(), e.getValue().asText());
                        }
                    }
                }
            } catch (IOException | RuntimeException ignored) {
            }
            return result;
        }

        private void saveAllLocked(Map<String, String> all) throws IOException {
            Path parent = credentialsFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> wrapper = new LinkedHashMap<String, Object>();
            wrapper.put("schemaVersion", Integer.valueOf(1));
            wrapper.put("tokens", all);
            Files.write(credentialsFile, CliJson.toPrettyJsonBytes(wrapper));
        }
    }
}

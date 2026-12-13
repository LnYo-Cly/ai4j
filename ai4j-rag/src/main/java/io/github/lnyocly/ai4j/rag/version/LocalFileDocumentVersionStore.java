package io.github.lnyocly.ai4j.rag.version;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.vector.store.LocalFileStoreSupport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Atomic local-file backed {@link DocumentVersionStore} storing immutable per-document
 * version history JSON files under {@code <rootDir>/<datasetId>/<docId>.versions.json}.
 */
public class LocalFileDocumentVersionStore implements DocumentVersionStore {

    private static final TypeReference<List<DocumentVersionSnapshot>> SNAPSHOT_LIST_TYPE =
            new TypeReference<List<DocumentVersionSnapshot>>() {
            };

    private final Path rootDir;
    private final Object lock = new Object();

    public LocalFileDocumentVersionStore(Path rootDir) {
        if (rootDir == null) {
            throw new IllegalArgumentException("rootDir must not be null");
        }
        this.rootDir = rootDir.toAbsolutePath().normalize();
    }

    @Override
    public DocumentVersionSnapshot recordVersion(String datasetId,
                                                 String documentId,
                                                 String title,
                                                 String sourceName,
                                                 String content,
                                                 List<DocumentVersionPassage> passages,
                                                 KnowledgeIndexStatus indexStatus,
                                                 String errorMessage,
                                                 Map<String, Object> metadata) {
        String ds = requireText(datasetId, "datasetId");
        String doc = requireText(documentId, "documentId");
        long now = System.currentTimeMillis();
        String safeContent = content == null ? "" : content;
        String digest = InMemoryDocumentVersionStore.sha256Hex(safeContent);
        KnowledgeIndexStatus status = indexStatus == null ? KnowledgeIndexStatus.READY : indexStatus;

        synchronized (lock) {
            TreeMap<Integer, DocumentVersionSnapshot> versions = loadDocVersionsLocked(ds, doc);
            int nextVersion = 1;
            for (Integer key : versions.keySet()) {
                if (key != null && key.intValue() >= nextVersion) {
                    nextVersion = key.intValue() + 1;
                }
            }
            DocumentVersionSnapshot snapshot = DocumentVersionSnapshot.builder()
                    .datasetId(ds)
                    .documentId(doc)
                    .version(nextVersion)
                    .title(trimToNull(title))
                    .sourceName(trimToNull(sourceName))
                    .content(safeContent)
                    .passages(InMemoryDocumentVersionStore.copyPassages(passages))
                    .indexStatus(status)
                    .errorMessage(trimToNull(errorMessage))
                    .sha256(digest)
                    .updatedAtEpochMs(now)
                    .metadata(InMemoryDocumentVersionStore.copyMetadata(metadata))
                    .build();
            versions.put(Integer.valueOf(nextVersion), snapshot);
            saveDocVersionsLocked(ds, doc, versions);
            return InMemoryDocumentVersionStore.copySnapshot(snapshot);
        }
    }

    @Override
    public DocumentVersionSnapshot updateIndexStatus(String datasetId,
                                                     String documentId,
                                                     KnowledgeIndexStatus indexStatus,
                                                     String errorMessage) {
        String ds = requireText(datasetId, "datasetId");
        String doc = requireText(documentId, "documentId");
        KnowledgeIndexStatus status = indexStatus == null ? KnowledgeIndexStatus.PENDING : indexStatus;
        long now = System.currentTimeMillis();

        synchronized (lock) {
            TreeMap<Integer, DocumentVersionSnapshot> versions = loadDocVersionsLocked(ds, doc);
            if (versions.isEmpty()) {
                DocumentVersionSnapshot initial = DocumentVersionSnapshot.builder()
                        .datasetId(ds)
                        .documentId(doc)
                        .version(0)
                        .indexStatus(status)
                        .errorMessage(trimToNull(errorMessage))
                        .passages(Collections.<DocumentVersionPassage>emptyList())
                        .updatedAtEpochMs(now)
                        .build();
                versions.put(Integer.valueOf(0), initial);
                saveDocVersionsLocked(ds, doc, versions);
                return InMemoryDocumentVersionStore.copySnapshot(initial);
            }
            Integer latestKey = versions.lastKey();
            DocumentVersionSnapshot latest = versions.get(latestKey);
            DocumentVersionSnapshot updated = latest.toBuilder()
                    .indexStatus(status)
                    .errorMessage(trimToNull(errorMessage))
                    .updatedAtEpochMs(now)
                    .build();
            versions.put(latestKey, updated);
            saveDocVersionsLocked(ds, doc, versions);
            return InMemoryDocumentVersionStore.copySnapshot(updated);
        }
    }

    @Override
    public DocumentVersionSnapshot getVersion(String datasetId, String documentId, int version) {
        String ds = trimToNull(datasetId);
        String doc = trimToNull(documentId);
        if (ds == null || doc == null || version < 1) {
            return null;
        }
        synchronized (lock) {
            DocumentVersionSnapshot found = loadDocVersionsLocked(ds, doc).get(Integer.valueOf(version));
            return found == null ? null : InMemoryDocumentVersionStore.copySnapshot(found);
        }
    }

    @Override
    public DocumentVersionSnapshot getLatestVersion(String datasetId, String documentId) {
        String ds = trimToNull(datasetId);
        String doc = trimToNull(documentId);
        if (ds == null || doc == null) {
            return null;
        }
        synchronized (lock) {
            TreeMap<Integer, DocumentVersionSnapshot> versions = loadDocVersionsLocked(ds, doc);
            if (versions.isEmpty()) {
                return null;
            }
            return InMemoryDocumentVersionStore.copySnapshot(versions.lastEntry().getValue());
        }
    }

    @Override
    public List<DocumentVersionSnapshot> listVersions(String datasetId, String documentId) {
        String ds = trimToNull(datasetId);
        String doc = trimToNull(documentId);
        if (ds == null || doc == null) {
            return Collections.emptyList();
        }
        synchronized (lock) {
            TreeMap<Integer, DocumentVersionSnapshot> versions = loadDocVersionsLocked(ds, doc);
            if (versions.isEmpty()) {
                return Collections.emptyList();
            }
            List<DocumentVersionSnapshot> out = new ArrayList<DocumentVersionSnapshot>(versions.size());
            for (Map.Entry<Integer, DocumentVersionSnapshot> entry : versions.entrySet()) {
                if (entry.getKey().intValue() >= 1 && entry.getValue() != null) {
                    out.add(InMemoryDocumentVersionStore.copySnapshot(entry.getValue()));
                }
            }
            return Collections.unmodifiableList(out);
        }
    }

    @Override
    public List<DocumentVersionSnapshot> listLatestDocuments(String datasetId) {
        String ds = trimToNull(datasetId);
        if (ds == null) {
            return Collections.emptyList();
        }
        synchronized (lock) {
            Path dsDir = datasetDir(ds);
            if (!Files.isDirectory(dsDir)) {
                return Collections.emptyList();
            }
            List<DocumentVersionSnapshot> out = new ArrayList<DocumentVersionSnapshot>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dsDir, "*.versions.json")) {
                for (Path file : stream) {
                    TreeMap<Integer, DocumentVersionSnapshot> versions = readVersionFile(file);
                    if (!versions.isEmpty()) {
                        out.add(InMemoryDocumentVersionStore.copySnapshot(versions.lastEntry().getValue()));
                    }
                }
            } catch (IOException ignored) {
                return Collections.emptyList();
            }
            return Collections.unmodifiableList(out);
        }
    }

    @Override
    public boolean deleteDocument(String datasetId, String documentId) {
        String ds = trimToNull(datasetId);
        String doc = trimToNull(documentId);
        if (ds == null || doc == null) {
            return false;
        }
        synchronized (lock) {
            Path file = docFile(ds, doc);
            try {
                return Files.deleteIfExists(file);
            } catch (IOException ignored) {
                return false;
            }
        }
    }

    @Override
    public boolean deleteDataset(String datasetId) {
        String ds = trimToNull(datasetId);
        if (ds == null) {
            return false;
        }
        synchronized (lock) {
            Path dir = datasetDir(ds);
            if (!Files.exists(dir)) {
                return false;
            }
            LocalFileStoreSupport.deleteQuietly(dir);
            return true;
        }
    }

    private TreeMap<Integer, DocumentVersionSnapshot> loadDocVersionsLocked(String datasetId, String documentId) {
        return readVersionFile(docFile(datasetId, documentId));
    }

    private TreeMap<Integer, DocumentVersionSnapshot> readVersionFile(Path file) {
        TreeMap<Integer, DocumentVersionSnapshot> out = new TreeMap<Integer, DocumentVersionSnapshot>();
        if (file == null || !Files.isRegularFile(file)) {
            return out;
        }
        try {
            String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            if (raw.trim().isEmpty()) {
                return out;
            }
            List<DocumentVersionSnapshot> list = JsonCodec.mapper().readValue(raw, SNAPSHOT_LIST_TYPE);
            if (list != null) {
                for (DocumentVersionSnapshot snap : list) {
                    if (snap != null) {
                        out.put(Integer.valueOf(snap.getVersion()), snap);
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            return new TreeMap<Integer, DocumentVersionSnapshot>();
        }
        return out;
    }

    private void saveDocVersionsLocked(String datasetId,
                                       String documentId,
                                       TreeMap<Integer, DocumentVersionSnapshot> versions) {
        Path file = docFile(datasetId, documentId);
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            List<DocumentVersionSnapshot> payload = new ArrayList<DocumentVersionSnapshot>(versions.values());
            byte[] bytes = JsonCodec.toJsonBytes(payload);
            LocalFileStoreSupport.atomicWriteBytes(file, bytes);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to persist document versions for " + datasetId + "/" + documentId, ex);
        }
    }

    private Path datasetDir(String datasetId) {
        return rootDir.resolve(safeSegment(datasetId));
    }

    private Path docFile(String datasetId, String documentId) {
        return datasetDir(datasetId).resolve(safeSegment(documentId) + ".versions.json");
    }

    private static String safeSegment(String raw) {
        String safe = raw.replaceAll("[^A-Za-z0-9._-]", "_");
        if (safe.isEmpty() || ".".equals(safe) || "..".equals(safe)) {
            return "item_" + InMemoryDocumentVersionStore.sha256Hex(raw).substring(0, 12);
        }
        if (safe.length() > 80) {
            return safe.substring(0, 64) + "_" + InMemoryDocumentVersionStore.sha256Hex(raw).substring(0, 12);
        }
        return safe;
    }

    private static String requireText(String value, String field) {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

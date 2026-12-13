package io.github.lnyocly.ai4j.rag.version;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Thread-safe in-memory {@link DocumentVersionStore} preserving immutable historical document
 * snapshots and unified 5-state indexing status.
 */
public class InMemoryDocumentVersionStore implements DocumentVersionStore {

    private final Object lock = new Object();
    private final Map<String, Map<String, TreeMap<Integer, DocumentVersionSnapshot>>> datasets =
            new LinkedHashMap<String, Map<String, TreeMap<Integer, DocumentVersionSnapshot>>>();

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
        String digest = sha256Hex(safeContent);
        KnowledgeIndexStatus status = indexStatus == null ? KnowledgeIndexStatus.READY : indexStatus;

        synchronized (lock) {
            Map<String, TreeMap<Integer, DocumentVersionSnapshot>> docs = datasets.get(ds);
            if (docs == null) {
                docs = new LinkedHashMap<String, TreeMap<Integer, DocumentVersionSnapshot>>();
                datasets.put(ds, docs);
            }
            TreeMap<Integer, DocumentVersionSnapshot> versions = docs.get(doc);
            if (versions == null) {
                versions = new TreeMap<Integer, DocumentVersionSnapshot>();
                docs.put(doc, versions);
            }
            int nextVersion = versions.isEmpty() ? 1 : versions.lastKey().intValue() + 1;
            DocumentVersionSnapshot snapshot = DocumentVersionSnapshot.builder()
                    .datasetId(ds)
                    .documentId(doc)
                    .version(nextVersion)
                    .title(trimToNull(title))
                    .sourceName(trimToNull(sourceName))
                    .content(safeContent)
                    .passages(copyPassages(passages))
                    .indexStatus(status)
                    .errorMessage(trimToNull(errorMessage))
                    .sha256(digest)
                    .updatedAtEpochMs(now)
                    .metadata(copyMetadata(metadata))
                    .build();
            versions.put(Integer.valueOf(nextVersion), snapshot);
            return copySnapshot(snapshot);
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
            Map<String, TreeMap<Integer, DocumentVersionSnapshot>> docs = datasets.get(ds);
            if (docs == null) {
                docs = new LinkedHashMap<String, TreeMap<Integer, DocumentVersionSnapshot>>();
                datasets.put(ds, docs);
            }
            TreeMap<Integer, DocumentVersionSnapshot> versions = docs.get(doc);
            if (versions == null || versions.isEmpty()) {
                versions = new TreeMap<Integer, DocumentVersionSnapshot>();
                docs.put(doc, versions);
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
                return copySnapshot(initial);
            }
            Integer latestKey = versions.lastKey();
            DocumentVersionSnapshot latest = versions.get(latestKey);
            DocumentVersionSnapshot updated = latest.toBuilder()
                    .indexStatus(status)
                    .errorMessage(trimToNull(errorMessage))
                    .updatedAtEpochMs(now)
                    .build();
            versions.put(latestKey, updated);
            return copySnapshot(updated);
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
            Map<String, TreeMap<Integer, DocumentVersionSnapshot>> docs = datasets.get(ds);
            if (docs == null) {
                return null;
            }
            TreeMap<Integer, DocumentVersionSnapshot> versions = docs.get(doc);
            if (versions == null) {
                return null;
            }
            DocumentVersionSnapshot found = versions.get(Integer.valueOf(version));
            return found == null ? null : copySnapshot(found);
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
            Map<String, TreeMap<Integer, DocumentVersionSnapshot>> docs = datasets.get(ds);
            if (docs == null) {
                return null;
            }
            TreeMap<Integer, DocumentVersionSnapshot> versions = docs.get(doc);
            if (versions == null || versions.isEmpty()) {
                return null;
            }
            return copySnapshot(versions.lastEntry().getValue());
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
            Map<String, TreeMap<Integer, DocumentVersionSnapshot>> docs = datasets.get(ds);
            if (docs == null) {
                return Collections.emptyList();
            }
            TreeMap<Integer, DocumentVersionSnapshot> versions = docs.get(doc);
            if (versions == null || versions.isEmpty()) {
                return Collections.emptyList();
            }
            List<DocumentVersionSnapshot> out = new ArrayList<DocumentVersionSnapshot>(versions.size());
            for (Map.Entry<Integer, DocumentVersionSnapshot> entry : versions.entrySet()) {
                if (entry.getKey().intValue() >= 1 && entry.getValue() != null) {
                    out.add(copySnapshot(entry.getValue()));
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
            Map<String, TreeMap<Integer, DocumentVersionSnapshot>> docs = datasets.get(ds);
            if (docs == null || docs.isEmpty()) {
                return Collections.emptyList();
            }
            List<DocumentVersionSnapshot> out = new ArrayList<DocumentVersionSnapshot>(docs.size());
            for (TreeMap<Integer, DocumentVersionSnapshot> versions : docs.values()) {
                if (versions != null && !versions.isEmpty()) {
                    out.add(copySnapshot(versions.lastEntry().getValue()));
                }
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
            Map<String, TreeMap<Integer, DocumentVersionSnapshot>> docs = datasets.get(ds);
            if (docs == null) {
                return false;
            }
            return docs.remove(doc) != null;
        }
    }

    @Override
    public boolean deleteDataset(String datasetId) {
        String ds = trimToNull(datasetId);
        if (ds == null) {
            return false;
        }
        synchronized (lock) {
            return datasets.remove(ds) != null;
        }
    }

    static List<DocumentVersionPassage> copyPassages(List<DocumentVersionPassage> passages) {
        if (passages == null || passages.isEmpty()) {
            return Collections.emptyList();
        }
        List<DocumentVersionPassage> copy = new ArrayList<DocumentVersionPassage>(passages.size());
        for (DocumentVersionPassage passage : passages) {
            if (passage != null) {
                copy.add(passage.toBuilder()
                        .metadata(copyMetadata(passage.getMetadata()))
                        .build());
            }
        }
        return Collections.unmodifiableList(copy);
    }

    static DocumentVersionSnapshot copySnapshot(DocumentVersionSnapshot snapshot) {
        return snapshot.toBuilder()
                .passages(copyPassages(snapshot.getPassages()))
                .metadata(copyMetadata(snapshot.getMetadata()))
                .build();
    }

    static Map<String, Object> copyMetadata(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return null;
        }
        return Collections.unmodifiableMap(new LinkedHashMap<String, Object>(metadata));
    }

    public static String sha256Hex(String content) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                int v = b & 0xFF;
                if (v < 16) {
                    sb.append('0');
                }
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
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

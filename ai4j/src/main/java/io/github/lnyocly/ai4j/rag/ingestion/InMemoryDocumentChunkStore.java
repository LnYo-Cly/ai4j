package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagMediaRef;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe in-memory {@link DocumentChunkStore} for parent-child expansion,
 * ordered document page/section lookup, and local tests.
 */
public class InMemoryDocumentChunkStore implements DocumentChunkStore {

    private static final Comparator<RagChunk> CHUNK_ORDER = new Comparator<RagChunk>() {
        @Override
        public int compare(RagChunk a, RagChunk b) {
            Integer idxA = a == null ? null : a.getChunkIndex();
            Integer idxB = b == null ? null : b.getChunkIndex();
            if (idxA != null && idxB != null) {
                int cmp = Integer.compare(idxA.intValue(), idxB.intValue());
                if (cmp != 0) {
                    return cmp;
                }
            } else if (idxA != null) {
                return -1;
            } else if (idxB != null) {
                return 1;
            }
            String idA = a == null || a.getChunkId() == null ? "" : a.getChunkId();
            String idB = b == null || b.getChunkId() == null ? "" : b.getChunkId();
            return idA.compareTo(idB);
        }
    };

    private final ConcurrentHashMap<String, ConcurrentHashMap<String, RagChunk>> datasets =
            new ConcurrentHashMap<String, ConcurrentHashMap<String, RagChunk>>();

    @Override
    public void save(String dataset, List<RagChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        ConcurrentHashMap<String, RagChunk> store = datasetStore(dataset, true);
        for (RagChunk chunk : chunks) {
            if (chunk == null || isBlank(chunk.getChunkId())) {
                continue;
            }
            store.put(chunk.getChunkId().trim(), copyChunk(chunk));
        }
    }

    @Override
    public RagChunk getById(String dataset, String chunkId) {
        if (isBlank(chunkId)) {
            return null;
        }
        ConcurrentHashMap<String, RagChunk> store = datasetStore(dataset, false);
        if (store == null) {
            return null;
        }
        RagChunk found = store.get(chunkId.trim());
        return found == null ? null : copyChunk(found);
    }

    @Override
    public List<RagChunk> getByIds(String dataset, List<String> chunkIds) {
        if (chunkIds == null || chunkIds.isEmpty()) {
            return Collections.emptyList();
        }
        ConcurrentHashMap<String, RagChunk> store = datasetStore(dataset, false);
        if (store == null) {
            return Collections.emptyList();
        }
        List<RagChunk> results = new ArrayList<RagChunk>(chunkIds.size());
        Set<String> seen = new LinkedHashSet<String>();
        for (String chunkId : chunkIds) {
            if (isBlank(chunkId)) {
                continue;
            }
            String key = chunkId.trim();
            if (!seen.add(key)) {
                continue;
            }
            RagChunk found = store.get(key);
            if (found != null) {
                results.add(copyChunk(found));
            }
        }
        return results;
    }

    @Override
    public List<RagChunk> listByDocument(String dataset, String documentId) {
        if (isBlank(documentId)) {
            return Collections.emptyList();
        }
        ConcurrentHashMap<String, RagChunk> store = datasetStore(dataset, false);
        if (store == null || store.isEmpty()) {
            return Collections.emptyList();
        }
        String targetDocId = documentId.trim();
        List<RagChunk> matched = new ArrayList<RagChunk>();
        for (RagChunk chunk : store.values()) {
            if (chunk != null && targetDocId.equals(chunk.getDocumentId())) {
                matched.add(copyChunk(chunk));
            }
        }
        Collections.sort(matched, CHUNK_ORDER);
        return matched;
    }

    @Override
    public List<RagChunk> listByDocumentAndPage(String dataset, String documentId, int pageNumber) {
        List<RagChunk> docChunks = listByDocument(dataset, documentId);
        if (docChunks.isEmpty()) {
            return Collections.emptyList();
        }
        List<RagChunk> matched = new ArrayList<RagChunk>();
        for (RagChunk chunk : docChunks) {
            if (matchesPage(chunk, pageNumber)) {
                matched.add(chunk);
            }
        }
        return matched;
    }

    @Override
    public List<RagChunk> listByDocumentAndSection(String dataset, String documentId, String sectionTitle) {
        if (isBlank(sectionTitle)) {
            return Collections.emptyList();
        }
        List<RagChunk> docChunks = listByDocument(dataset, documentId);
        if (docChunks.isEmpty()) {
            return Collections.emptyList();
        }
        String target = sectionTitle.trim().toLowerCase(Locale.ROOT);
        List<RagChunk> matched = new ArrayList<RagChunk>();
        for (RagChunk chunk : docChunks) {
            if (matchesSection(chunk, target)) {
                matched.add(chunk);
            }
        }
        return matched;
    }

    @Override
    public boolean deleteByDocument(String dataset, String documentId) {
        if (isBlank(documentId)) {
            return false;
        }
        ConcurrentHashMap<String, RagChunk> store = datasetStore(dataset, false);
        if (store == null || store.isEmpty()) {
            return false;
        }
        String targetDocId = documentId.trim();
        boolean removed = false;
        for (Map.Entry<String, RagChunk> entry : store.entrySet()) {
            RagChunk chunk = entry.getValue();
            if (chunk != null && targetDocId.equals(chunk.getDocumentId())) {
                if (store.remove(entry.getKey(), chunk)) {
                    removed = true;
                }
            }
        }
        return removed;
    }

    static boolean matchesPage(RagChunk chunk, int pageNumber) {
        if (chunk == null) {
            return false;
        }
        Integer start = chunk.getPageNumber();
        Integer end = chunk.getPageEnd();
        if (start == null) {
            return false;
        }
        if (end == null) {
            return start.intValue() == pageNumber;
        }
        return pageNumber >= start.intValue() && pageNumber <= end.intValue();
    }

    static boolean matchesSection(RagChunk chunk, String lowerTarget) {
        if (chunk == null || lowerTarget == null || lowerTarget.isEmpty()) {
            return false;
        }
        if (!isBlank(chunk.getSectionTitle())
                && chunk.getSectionTitle().trim().toLowerCase(Locale.ROOT).equals(lowerTarget)) {
            return true;
        }
        List<String> path = chunk.getSectionPath();
        if (path != null && !path.isEmpty()) {
            StringBuilder joined = new StringBuilder();
            for (String segment : path) {
                if (isBlank(segment)) {
                    continue;
                }
                String trimmed = segment.trim().toLowerCase(Locale.ROOT);
                if (trimmed.equals(lowerTarget)) {
                    return true;
                }
                if (joined.length() > 0) {
                    joined.append(" > ");
                }
                joined.append(trimmed);
            }
            if (joined.toString().equals(lowerTarget)) {
                return true;
            }
        }
        return false;
    }

    static RagChunk copyChunk(RagChunk source) {
        if (source == null) {
            return null;
        }
        List<RagBoundingBox> bboxes = null;
        if (source.getBboxes() != null) {
            bboxes = new ArrayList<RagBoundingBox>(source.getBboxes().size());
            for (RagBoundingBox box : source.getBboxes()) {
                if (box != null) {
                    bboxes.add(RagBoundingBox.builder()
                            .page(box.getPage())
                            .x1(box.getX1())
                            .y1(box.getY1())
                            .x2(box.getX2())
                            .y2(box.getY2())
                            .coordSpace(box.getCoordSpace())
                            .build());
                }
            }
        }
        List<RagMediaRef> mediaRefs = null;
        if (source.getMediaRefs() != null) {
            mediaRefs = new ArrayList<RagMediaRef>(source.getMediaRefs().size());
            for (RagMediaRef ref : source.getMediaRefs()) {
                if (ref != null) {
                    mediaRefs.add(ref.toBuilder().build());
                }
            }
        }
        return RagChunk.builder()
                .chunkId(source.getChunkId())
                .documentId(source.getDocumentId())
                .parentChunkId(source.getParentChunkId())
                .chunkRole(source.getChunkRole())
                .chunkStrategy(source.getChunkStrategy())
                .content(source.getContent())
                .displayContent(source.getDisplayContent())
                .chunkIndex(source.getChunkIndex())
                .pageNumber(source.getPageNumber())
                .pageEnd(source.getPageEnd())
                .sectionTitle(source.getSectionTitle())
                .sectionPath(source.getSectionPath() == null ? null : new ArrayList<String>(source.getSectionPath()))
                .charStart(source.getCharStart())
                .charEnd(source.getCharEnd())
                .bboxes(bboxes)
                .mediaRefs(mediaRefs)
                .entityKeys(source.getEntityKeys() == null ? null : new ArrayList<String>(source.getEntityKeys()))
                .metadata(source.getMetadata() == null ? null : new LinkedHashMap<String, Object>(source.getMetadata()))
                .build();
    }

    static void sortChunks(List<RagChunk> chunks) {
        if (chunks != null && chunks.size() > 1) {
            Collections.sort(chunks, CHUNK_ORDER);
        }
    }

    private ConcurrentHashMap<String, RagChunk> datasetStore(String dataset, boolean createIfAbsent) {
        String key = dataset == null ? "" : dataset.trim();
        ConcurrentHashMap<String, RagChunk> existing = datasets.get(key);
        if (existing != null || !createIfAbsent) {
            return existing;
        }
        ConcurrentHashMap<String, RagChunk> created = new ConcurrentHashMap<String, RagChunk>();
        ConcurrentHashMap<String, RagChunk> raced = datasets.putIfAbsent(key, created);
        return raced != null ? raced : created;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}

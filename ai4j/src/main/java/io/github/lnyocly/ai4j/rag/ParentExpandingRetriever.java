package io.github.lnyocly.ai4j.rag;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Decorator {@link Retriever} implementing Parent-Child expansion:
 * when {@link RagQuery#isExpandParent()} is enabled and child hits reference a {@code parentChunkId},
 * loads parent chunks from {@link DocumentChunkStore}, deduplicates sibling children belonging to the
 * same parent (preserving the highest score), and merges {@code bboxes} and {@code mediaRefs} from
 * all matched children for precise frontend highlighting and media rendering.
 */
public class ParentExpandingRetriever implements Retriever {

    private final Retriever delegate;
    private final DocumentChunkStore chunkStore;

    public ParentExpandingRetriever(Retriever delegate, DocumentChunkStore chunkStore) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate retriever is required");
        }
        if (chunkStore == null) {
            throw new IllegalArgumentException("chunkStore is required");
        }
        this.delegate = delegate;
        this.chunkStore = chunkStore;
    }

    @Override
    public List<RagHit> retrieve(RagQuery query) throws Exception {
        List<RagHit> childHits = delegate.retrieve(query);
        if (childHits == null || childHits.isEmpty()) {
            return Collections.emptyList();
        }
        if (query == null || !query.isExpandParent()) {
            return childHits;
        }

        long startNs = System.nanoTime();
        Set<String> parentIds = new LinkedHashSet<String>();
        for (RagHit hit : childHits) {
            String parentId = resolveParentChunkId(hit);
            if (parentId != null) {
                parentIds.add(parentId);
            }
        }
        if (parentIds.isEmpty()) {
            recordExpandDuration(startNs);
            return childHits;
        }

        String dataset = query.getDataset();
        Map<String, RagChunk> parentsById = loadParents(dataset, new ArrayList<String>(parentIds));
        if (parentsById.isEmpty()) {
            recordExpandDuration(startNs);
            return childHits;
        }

        Map<String, ExpandedEntry> deduplicated = new LinkedHashMap<String, ExpandedEntry>();
        for (int i = 0; i < childHits.size(); i++) {
            RagHit child = childHits.get(i);
            if (child == null) {
                continue;
            }
            String parentId = resolveParentChunkId(child);
            RagChunk parentChunk = parentId == null ? null : parentsById.get(parentId);
            if (parentChunk == null) {
                String standaloneKey = "hit:" + RagHitSupport.stableKey(child, i);
                if (!deduplicated.containsKey(standaloneKey)) {
                    deduplicated.put(standaloneKey, new ExpandedEntry(RagHitSupport.copy(child), i));
                }
                continue;
            }

            String parentKey = "parent:" + parentId;
            ExpandedEntry existing = deduplicated.get(parentKey);
            if (existing == null) {
                RagHit expanded = buildExpandedHit(parentChunk, child);
                deduplicated.put(parentKey, new ExpandedEntry(expanded, i));
            } else {
                mergeChildIntoExpanded(existing.hit, child);
            }
        }

        List<ExpandedEntry> entries = new ArrayList<ExpandedEntry>(deduplicated.values());
        Collections.sort(entries, new Comparator<ExpandedEntry>() {
            @Override
            public int compare(ExpandedEntry left, ExpandedEntry right) {
                float l = effectiveScore(left.hit);
                float r = effectiveScore(right.hit);
                int cmp = Float.compare(r, l);
                if (cmp != 0) {
                    return cmp;
                }
                return Integer.compare(left.firstIndex, right.firstIndex);
            }
        });

        List<RagHit> expandedHits = new ArrayList<RagHit>(entries.size());
        for (ExpandedEntry entry : entries) {
            expandedHits.add(entry.hit);
        }
        RagHitSupport.assignRanks(expandedHits);
        recordExpandDuration(startNs);
        return expandedHits;
    }

    @Override
    public String retrieverSource() {
        return delegate.retrieverSource();
    }

    private Map<String, RagChunk> loadParents(String dataset, List<String> parentIds) throws Exception {
        Map<String, RagChunk> parents = new LinkedHashMap<String, RagChunk>();
        if (parentIds == null || parentIds.isEmpty()) {
            return parents;
        }
        Set<String> uniqueIds = new LinkedHashSet<String>();
        for (String parentId : parentIds) {
            if (!isBlank(parentId)) {
                uniqueIds.add(parentId.trim());
            }
        }
        if (uniqueIds.isEmpty()) {
            return parents;
        }
        List<RagChunk> batch = chunkStore.getByIds(dataset, new ArrayList<String>(uniqueIds));
        if (batch != null) {
            for (RagChunk chunk : batch) {
                if (chunk != null && !isBlank(chunk.getChunkId())) {
                    parents.put(chunk.getChunkId().trim(), chunk);
                }
            }
            return parents;
        }
        Set<String> missingIds = new LinkedHashSet<String>();
        for (String parentId : uniqueIds) {
            if (parents.containsKey(parentId) || missingIds.contains(parentId)) {
                continue;
            }
            RagChunk single = chunkStore.getById(dataset, parentId);
            if (single != null) {
                String key = isBlank(single.getChunkId()) ? parentId : single.getChunkId().trim();
                parents.put(key, single);
            } else {
                missingIds.add(parentId);
            }
        }
        return parents;
    }

    private RagHit buildExpandedHit(RagChunk parentChunk, RagHit firstChild) {
        RagHit parentHit = RagHitSupport.fromChunk(parentChunk, firstChild.getScore());
        Map<String, Object> mergedMetadata = new LinkedHashMap<String, Object>();
        if (firstChild.getMetadata() != null) {
            mergedMetadata.putAll(firstChild.getMetadata());
        }
        if (parentHit.getMetadata() != null) {
            mergedMetadata.putAll(parentHit.getMetadata());
        }

        List<RagBoundingBox> mergedBoxes = mergeBoundingBoxes(firstChild.getBboxes(), null);
        if (mergedBoxes.isEmpty() && parentHit.getBboxes() != null) {
            mergedBoxes = mergeBoundingBoxes(parentHit.getBboxes(), null);
        }
        List<RagMediaRef> mergedMedia = mergeMediaRefs(firstChild.getMediaRefs(), parentHit.getMediaRefs());

        return RagHit.builder()
                .id(RagHitSupport.firstNonBlank(parentHit.getId(), firstChild.getParentChunkId(), firstChild.getId()))
                .score(firstChild.getScore())
                .rank(firstChild.getRank())
                .retrieverSource(firstChild.getRetrieverSource())
                .retrievalScore(firstChild.getRetrievalScore())
                .fusionScore(firstChild.getFusionScore())
                .rerankScore(firstChild.getRerankScore())
                .content(RagHitSupport.firstNonBlank(parentHit.getContent(), firstChild.getContent()))
                .displayContent(RagHitSupport.firstNonBlank(parentHit.getDisplayContent(), parentHit.getContent(), firstChild.getDisplayContent()))
                .metadata(mergedMetadata.isEmpty() ? null : mergedMetadata)
                .documentId(RagHitSupport.firstNonBlank(parentHit.getDocumentId(), firstChild.getDocumentId()))
                .parentChunkId(parentHit.getParentChunkId())
                .chunkRole(parentHit.getChunkRole() != null ? parentHit.getChunkRole() : ChunkRole.PARENT)
                .sourceName(RagHitSupport.firstNonBlank(parentHit.getSourceName(), firstChild.getSourceName()))
                .sourcePath(RagHitSupport.firstNonBlank(parentHit.getSourcePath(), firstChild.getSourcePath()))
                .sourceUri(RagHitSupport.firstNonBlank(parentHit.getSourceUri(), firstChild.getSourceUri()))
                .pageNumber(parentHit.getPageNumber() != null ? parentHit.getPageNumber() : firstChild.getPageNumber())
                .pageEnd(parentHit.getPageEnd() != null ? parentHit.getPageEnd() : firstChild.getPageEnd())
                .sectionTitle(RagHitSupport.firstNonBlank(parentHit.getSectionTitle(), firstChild.getSectionTitle()))
                .sectionPath(parentHit.getSectionPath() != null && !parentHit.getSectionPath().isEmpty()
                        ? new ArrayList<String>(parentHit.getSectionPath())
                        : (firstChild.getSectionPath() == null ? null : new ArrayList<String>(firstChild.getSectionPath())))
                .charStart(parentHit.getCharStart() != null ? parentHit.getCharStart() : firstChild.getCharStart())
                .charEnd(parentHit.getCharEnd() != null ? parentHit.getCharEnd() : firstChild.getCharEnd())
                .chunkIndex(parentHit.getChunkIndex() != null ? parentHit.getChunkIndex() : firstChild.getChunkIndex())
                .bboxes(mergedBoxes.isEmpty() ? null : mergedBoxes)
                .mediaRefs(mergedMedia.isEmpty() ? null : mergedMedia)
                .entityKeys(parentHit.getEntityKeys() != null && !parentHit.getEntityKeys().isEmpty()
                        ? new ArrayList<String>(parentHit.getEntityKeys())
                        : (firstChild.getEntityKeys() == null ? null : new ArrayList<String>(firstChild.getEntityKeys())))
                .entityLabel(RagHitSupport.firstNonBlank(parentHit.getEntityLabel(), firstChild.getEntityLabel()))
                .version(RagHitSupport.firstNonBlank(parentHit.getVersion(), firstChild.getVersion()))
                .knowledgeLayer(RagHitSupport.firstNonBlank(parentHit.getKnowledgeLayer(), firstChild.getKnowledgeLayer()))
                .scoreDetails(firstChild.getScoreDetails() == null ? null : new ArrayList<RagScoreDetail>(firstChild.getScoreDetails()))
                .build();
    }

    private void mergeChildIntoExpanded(RagHit expanded, RagHit child) {
        if (effectiveScore(child) > effectiveScore(expanded)) {
            expanded.setScore(child.getScore());
            expanded.setRetrievalScore(child.getRetrievalScore());
            expanded.setFusionScore(child.getFusionScore());
            expanded.setRerankScore(child.getRerankScore());
            if (child.getScoreDetails() != null && !child.getScoreDetails().isEmpty()) {
                expanded.setScoreDetails(new ArrayList<RagScoreDetail>(child.getScoreDetails()));
            }
        }
        List<RagBoundingBox> mergedBoxes = mergeBoundingBoxes(expanded.getBboxes(), child.getBboxes());
        if (!mergedBoxes.isEmpty()) {
            expanded.setBboxes(mergedBoxes);
        }
        List<RagMediaRef> mergedMedia = mergeMediaRefs(expanded.getMediaRefs(), child.getMediaRefs());
        if (!mergedMedia.isEmpty()) {
            expanded.setMediaRefs(mergedMedia);
        }
        if (child.getPageNumber() != null) {
            if (expanded.getPageNumber() == null || child.getPageNumber().intValue() < expanded.getPageNumber().intValue()) {
                expanded.setPageNumber(child.getPageNumber());
            }
        }
        Integer childEnd = child.getPageEnd() != null ? child.getPageEnd() : child.getPageNumber();
        if (childEnd != null) {
            Integer currentEnd = expanded.getPageEnd() != null ? expanded.getPageEnd() : expanded.getPageNumber();
            if (currentEnd == null || childEnd.intValue() > currentEnd.intValue()) {
                expanded.setPageEnd(childEnd);
            }
        }
    }

    private List<RagBoundingBox> mergeBoundingBoxes(List<RagBoundingBox> first, List<RagBoundingBox> second) {
        List<RagBoundingBox> result = new ArrayList<RagBoundingBox>();
        Set<String> seen = new LinkedHashSet<String>();
        addBoundingBoxes(first, result, seen);
        addBoundingBoxes(second, result, seen);
        return result;
    }

    private void addBoundingBoxes(List<RagBoundingBox> source, List<RagBoundingBox> target, Set<String> seen) {
        if (source == null || source.isEmpty()) {
            return;
        }
        for (RagBoundingBox box : source) {
            if (box == null) {
                continue;
            }
            String key = box.getPage() + ":" + box.getX1() + ":" + box.getY1() + ":"
                    + box.getX2() + ":" + box.getY2() + ":" + box.getCoordSpace();
            if (seen.add(key)) {
                target.add(box);
            }
        }
    }

    private List<RagMediaRef> mergeMediaRefs(List<RagMediaRef> first, List<RagMediaRef> second) {
        List<RagMediaRef> result = new ArrayList<RagMediaRef>();
        Set<String> seen = new LinkedHashSet<String>();
        addMediaRefs(first, result, seen);
        addMediaRefs(second, result, seen);
        return result;
    }

    private void addMediaRefs(List<RagMediaRef> source, List<RagMediaRef> target, Set<String> seen) {
        if (source == null || source.isEmpty()) {
            return;
        }
        for (RagMediaRef ref : source) {
            if (ref == null) {
                continue;
            }
            String key = RagHitSupport.firstNonBlank(ref.getAssetId(), ref.getUrl());
            if (key == null || seen.add(key)) {
                target.add(ref);
            }
        }
    }

    private String resolveParentChunkId(RagHit hit) {
        if (hit == null) {
            return null;
        }
        return RagHitSupport.firstNonBlank(
                hit.getParentChunkId(),
                RagHitSupport.metadataString(hit.getMetadata(), RagMetadataKeys.PARENT_CHUNK_ID));
    }

    private float effectiveScore(RagHit hit) {
        if (hit == null) {
            return Float.NEGATIVE_INFINITY;
        }
        if (hit.getRerankScore() != null) {
            return hit.getRerankScore().floatValue();
        }
        if (hit.getScore() != null) {
            return hit.getScore().floatValue();
        }
        if (hit.getFusionScore() != null) {
            return hit.getFusionScore().floatValue();
        }
        if (hit.getRetrievalScore() != null) {
            return hit.getRetrievalScore().floatValue();
        }
        return Float.NEGATIVE_INFINITY;
    }

    private void recordExpandDuration(long startNs) {
        RetrievalDiagnostics diagnostics = RetrievalDiagnostics.current();
        if (diagnostics != null) {
            long durationMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            diagnostics.addExpandDurationMs(durationMs);
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class ExpandedEntry {
        private final RagHit hit;
        private final int firstIndex;

        private ExpandedEntry(RagHit hit, int firstIndex) {
            this.hit = hit;
            this.firstIndex = firstIndex;
        }
    }
}

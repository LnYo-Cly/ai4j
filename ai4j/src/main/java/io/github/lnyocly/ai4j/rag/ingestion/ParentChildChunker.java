package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagMediaRef;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Universal Parent-Child combinator implementing {@link Chunker}.
 *
 * <p>Wraps any {@code parentChunker} and any {@code childChunker} (for example
 * {@link MarkdownStructureChunker} + {@link RecursiveTextChunker}, or
 * {@link SemanticTextChunker} + {@link SentenceTextChunker}), emitting both
 * {@link ChunkRole#PARENT} chunks (with unique {@code chunkId}) and {@link ChunkRole#CHILD}
 * chunks (with {@code parentChunkId} linked to their parent and inheriting structural metadata:
 * {@code sectionTitle}, {@code sectionPath}, {@code pageNumber}, {@code pageEnd},
 * {@code bboxes}, {@code mediaRefs}, and {@code entityKeys}).</p>
 */
public class ParentChildChunker implements Chunker {

    public static final String STRATEGY = "parent-child";

    private final Chunker parentChunker;
    private final Chunker childChunker;

    public ParentChildChunker(Chunker parentChunker, Chunker childChunker) {
        if (parentChunker == null) {
            throw new IllegalArgumentException("parentChunker is required");
        }
        if (childChunker == null) {
            throw new IllegalArgumentException("childChunker is required");
        }
        this.parentChunker = parentChunker;
        this.childChunker = childChunker;
    }

    @Override
    public List<RagChunk> chunk(RagDocument document, String content) throws Exception {
        if (content == null || content.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<RagChunk> rawParents = parentChunker.chunk(document, content);
        if (rawParents == null || rawParents.isEmpty()) {
            return Collections.emptyList();
        }

        String docId = document != null && !isBlank(document.getDocumentId())
                ? document.getDocumentId().trim()
                : "doc";
        Set<String> usedIds = new LinkedHashSet<String>();
        List<RagChunk> combined = new ArrayList<RagChunk>();

        int parentOrdinal = 0;
        int childOrdinal = 0;
        int parentSearchCursor = 0;

        for (RagChunk rawParent : rawParents) {
            if (rawParent == null || isBlank(rawParent.getContent())) {
                continue;
            }
            String parentText = rawParent.getContent().trim();
            String parentId = ensureUniqueId(rawParent.getChunkId(), docId + "#parent-" + parentOrdinal, usedIds);

            Integer parentStart = rawParent.getCharStart();
            Integer parentEnd = rawParent.getCharEnd();
            if (parentStart == null || parentEnd == null) {
                int found = content.indexOf(parentText, parentSearchCursor);
                if (found < 0) {
                    found = content.indexOf(parentText);
                }
                if (found >= 0) {
                    parentStart = Integer.valueOf(found);
                    parentEnd = Integer.valueOf(found + parentText.length());
                    parentSearchCursor = found + 1;
                }
            } else {
                parentSearchCursor = Math.max(parentSearchCursor, parentStart.intValue() + 1);
            }

            RagChunk parentChunk = rawParent.toBuilder()
                    .chunkId(parentId)
                    .documentId(firstNonBlank(rawParent.getDocumentId(), docId))
                    .parentChunkId(null)
                    .chunkRole(ChunkRole.PARENT)
                    .chunkStrategy(STRATEGY)
                    .content(parentText)
                    .chunkIndex(Integer.valueOf(parentOrdinal))
                    .charStart(parentStart)
                    .charEnd(parentEnd)
                    .sectionPath(copyStrings(rawParent.getSectionPath()))
                    .bboxes(copyBboxes(rawParent.getBboxes()))
                    .mediaRefs(copyMediaRefs(rawParent.getMediaRefs()))
                    .entityKeys(copyStrings(rawParent.getEntityKeys()))
                    .metadata(copyMetadata(rawParent.getMetadata()))
                    .build();
            combined.add(parentChunk);

            List<RagChunk> rawChildren = childChunker.chunk(document, parentText);
            if (rawChildren == null || rawChildren.isEmpty()) {
                rawChildren = Collections.singletonList(RagChunk.builder()
                        .documentId(parentChunk.getDocumentId())
                        .content(parentText)
                        .charStart(Integer.valueOf(0))
                        .charEnd(Integer.valueOf(parentText.length()))
                        .build());
            }

            int localChildIndex = 0;
            int childSearchCursor = 0;
            for (RagChunk rawChild : rawChildren) {
                if (rawChild == null || isBlank(rawChild.getContent())) {
                    continue;
                }
                String childText = rawChild.getContent().trim();
                String childId = ensureUniqueId(rawChild.getChunkId(), parentId + "#child-" + localChildIndex, usedIds);

                Integer childStart = computeChildStart(parentStart, parentText, rawChild, childText, childSearchCursor);
                Integer childEnd = computeChildEnd(parentStart, parentEnd, rawChild, childStart, childText);
                if (parentStart != null && childStart != null) {
                    int relPos = childStart.intValue() - parentStart.intValue();
                    if (relPos >= 0) {
                        childSearchCursor = Math.max(childSearchCursor, relPos + 1);
                    }
                }

                Map<String, Object> mergedMeta = mergeMetadata(parentChunk.getMetadata(), rawChild.getMetadata());

                RagChunk childChunk = rawChild.toBuilder()
                        .chunkId(childId)
                        .documentId(firstNonBlank(rawChild.getDocumentId(), parentChunk.getDocumentId(), docId))
                        .parentChunkId(parentId)
                        .chunkRole(ChunkRole.CHILD)
                        .chunkStrategy(STRATEGY)
                        .content(childText)
                        .chunkIndex(Integer.valueOf(childOrdinal++))
                        .pageNumber(rawChild.getPageNumber() != null ? rawChild.getPageNumber() : parentChunk.getPageNumber())
                        .pageEnd(rawChild.getPageEnd() != null ? rawChild.getPageEnd() : parentChunk.getPageEnd())
                        .sectionTitle(firstNonBlank(rawChild.getSectionTitle(), parentChunk.getSectionTitle()))
                        .sectionPath(hasItems(rawChild.getSectionPath())
                                ? copyStrings(rawChild.getSectionPath())
                                : copyStrings(parentChunk.getSectionPath()))
                        .charStart(childStart)
                        .charEnd(childEnd)
                        .bboxes(hasItems(rawChild.getBboxes())
                                ? copyBboxes(rawChild.getBboxes())
                                : copyBboxes(parentChunk.getBboxes()))
                        .mediaRefs(hasItems(rawChild.getMediaRefs())
                                ? copyMediaRefs(rawChild.getMediaRefs())
                                : copyMediaRefs(parentChunk.getMediaRefs()))
                        .entityKeys(mergeEntityKeys(parentChunk.getEntityKeys(), rawChild.getEntityKeys()))
                        .metadata(mergedMeta)
                        .build();
                combined.add(childChunk);
                localChildIndex++;
            }
            parentOrdinal++;
        }

        return combined;
    }

    private static Integer computeChildStart(Integer parentStart,
                                             String parentText,
                                             RagChunk rawChild,
                                             String childText,
                                             int childSearchCursor) {
        if (parentStart == null) {
            return rawChild.getCharStart();
        }
        if (rawChild.getCharStart() != null) {
            return Integer.valueOf(parentStart.intValue() + Math.max(0, rawChild.getCharStart().intValue()));
        }
        int found = parentText.indexOf(childText, childSearchCursor);
        if (found < 0) {
            found = parentText.indexOf(childText);
        }
        return found >= 0 ? Integer.valueOf(parentStart.intValue() + found) : parentStart;
    }

    private static Integer computeChildEnd(Integer parentStart,
                                           Integer parentEnd,
                                           RagChunk rawChild,
                                           Integer computedStart,
                                           String childText) {
        if (parentStart != null && rawChild.getCharEnd() != null) {
            int candidate = parentStart.intValue() + Math.max(0, rawChild.getCharEnd().intValue());
            if (parentEnd != null) {
                candidate = Math.min(parentEnd.intValue(), candidate);
            }
            return Integer.valueOf(candidate);
        }
        if (computedStart != null) {
            int candidate = computedStart.intValue() + childText.length();
            if (parentEnd != null) {
                candidate = Math.min(parentEnd.intValue(), candidate);
            }
            return Integer.valueOf(candidate);
        }
        return parentEnd;
    }

    private static String ensureUniqueId(String candidate, String fallback, Set<String> usedIds) {
        String id = isBlank(candidate) ? fallback : candidate.trim();
        if (usedIds.add(id)) {
            return id;
        }
        String base = fallback;
        int suffix = 1;
        while (!usedIds.add(base)) {
            base = fallback + "-" + (suffix++);
        }
        return base;
    }

    private static List<String> mergeEntityKeys(List<String> parentKeys, List<String> childKeys) {
        Set<String> merged = new LinkedHashSet<String>();
        if (parentKeys != null) {
            for (String key : parentKeys) {
                if (!isBlank(key)) {
                    merged.add(key.trim());
                }
            }
        }
        if (childKeys != null) {
            for (String key : childKeys) {
                if (!isBlank(key)) {
                    merged.add(key.trim());
                }
            }
        }
        return merged.isEmpty() ? null : new ArrayList<String>(merged);
    }

    private static Map<String, Object> mergeMetadata(Map<String, Object> parentMeta, Map<String, Object> childMeta) {
        if ((parentMeta == null || parentMeta.isEmpty()) && (childMeta == null || childMeta.isEmpty())) {
            return null;
        }
        Map<String, Object> merged = new LinkedHashMap<String, Object>();
        if (parentMeta != null) {
            merged.putAll(parentMeta);
        }
        if (childMeta != null) {
            merged.putAll(childMeta);
        }
        return merged;
    }

    private static Map<String, Object> copyMetadata(Map<String, Object> metadata) {
        return metadata == null || metadata.isEmpty() ? null : new LinkedHashMap<String, Object>(metadata);
    }

    private static List<String> copyStrings(List<String> list) {
        return list == null || list.isEmpty() ? null : new ArrayList<String>(list);
    }

    private static List<RagBoundingBox> copyBboxes(List<RagBoundingBox> bboxes) {
        if (bboxes == null || bboxes.isEmpty()) {
            return null;
        }
        List<RagBoundingBox> copies = new ArrayList<RagBoundingBox>(bboxes.size());
        for (RagBoundingBox box : bboxes) {
            if (box != null) {
                copies.add(RagBoundingBox.builder()
                        .page(box.getPage())
                        .x1(box.getX1())
                        .y1(box.getY1())
                        .x2(box.getX2())
                        .y2(box.getY2())
                        .coordSpace(box.getCoordSpace())
                        .build());
            }
        }
        return copies.isEmpty() ? null : copies;
    }

    private static List<RagMediaRef> copyMediaRefs(List<RagMediaRef> refs) {
        if (refs == null || refs.isEmpty()) {
            return null;
        }
        List<RagMediaRef> copies = new ArrayList<RagMediaRef>(refs.size());
        for (RagMediaRef ref : refs) {
            if (ref != null) {
                copies.add(ref.toBuilder().build());
            }
        }
        return copies.isEmpty() ? null : copies;
    }

    private static boolean hasItems(List<?> list) {
        return list != null && !list.isEmpty();
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (!isBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}

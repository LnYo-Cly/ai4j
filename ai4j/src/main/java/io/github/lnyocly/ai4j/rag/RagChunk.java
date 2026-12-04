package io.github.lnyocly.ai4j.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class RagChunk {

    private String chunkId;

    private String documentId;

    private String parentChunkId;

    private ChunkRole chunkRole;

    private String chunkStrategy;

    private String content;

    /** Clean text without contextual embedding prefix, ideal for frontend citation display. */
    private String displayContent;

    private Integer chunkIndex;

    private Integer pageNumber;

    private Integer pageEnd;

    private String sectionTitle;

    private List<String> sectionPath;

    private Integer charStart;

    private Integer charEnd;

    private List<RagBoundingBox> bboxes;

    private List<RagMediaRef> mediaRefs;

    private List<String> entityKeys;

    private Map<String, Object> metadata;
}

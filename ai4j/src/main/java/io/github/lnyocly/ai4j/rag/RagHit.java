package io.github.lnyocly.ai4j.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RagHit {

    private String id;

    private Float score;

    private Integer rank;

    private String retrieverSource;

    private Float retrievalScore;

    private Float fusionScore;

    private Float rerankScore;

    private String content;

    private String displayContent;

    private Map<String, Object> metadata;

    private String documentId;

    private String parentChunkId;

    private ChunkRole chunkRole;

    private String sourceName;

    private String sourcePath;

    private String sourceUri;

    private Integer pageNumber;

    private Integer pageEnd;

    private String sectionTitle;

    private List<String> sectionPath;

    private Integer charStart;

    private Integer charEnd;

    private Integer chunkIndex;

    private List<RagBoundingBox> bboxes;

    private List<RagMediaRef> mediaRefs;

    private List<String> entityKeys;

    private String entityLabel;

    private String version;

    private String knowledgeLayer;

    private List<RagScoreDetail> scoreDetails;
}

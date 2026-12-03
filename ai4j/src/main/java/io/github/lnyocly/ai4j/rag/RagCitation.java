package io.github.lnyocly.ai4j.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class RagCitation {

    private String citationId;

    private String documentId;

    private String chunkId;

    private String sourceName;

    private String sourcePath;

    private String sourceUri;

    private String previewUrl;

    private Integer pageNumber;

    private Integer pageEnd;

    private String sectionTitle;

    private List<String> sectionPath;

    private Integer charStart;

    private Integer charEnd;

    private List<RagBoundingBox> bboxes;

    private List<RagMediaRef> mediaRefs;

    private Float score;

    private String entityLabel;

    private String version;

    private String knowledgeLayer;

    private String snippet;
}

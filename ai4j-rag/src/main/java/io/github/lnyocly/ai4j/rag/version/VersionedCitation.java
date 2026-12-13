package io.github.lnyocly.ai4j.rag.version;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Version-pinned citation locating an exact passage inside a specific historical document version.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class VersionedCitation {

    private String citationId;
    private String datasetId;
    private String documentId;
    private Integer documentVersion;
    private String passageId;
    private String snippet;
    private Integer startOffset;
    private Integer endOffset;
    private String heading;
}

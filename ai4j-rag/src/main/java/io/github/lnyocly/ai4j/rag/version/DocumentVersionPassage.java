package io.github.lnyocly.ai4j.rag.version;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * Immutable passage/chunk locator stored inside a {@link DocumentVersionSnapshot}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class DocumentVersionPassage {

    private String passageId;
    private Integer chunkIndex;
    private String heading;
    private String snippet;
    private Integer startOffset;
    private Integer endOffset;
    private Integer pageNumber;
    private Map<String, Object> metadata;
}

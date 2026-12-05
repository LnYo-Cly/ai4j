package io.github.lnyocly.ai4j.ambient.memory;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Structured, categorized markdown memory entry stored with canonical YAML frontmatter.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class StructuredMemoryEntry {

    private String id;
    private String name;
    private String description;
    private StructuredMemoryType type;
    private StructuredMemoryScope scope;
    private String originSessionId;
    private String modified;
    private String provenance;
    private String body;
    private String filePath;
}

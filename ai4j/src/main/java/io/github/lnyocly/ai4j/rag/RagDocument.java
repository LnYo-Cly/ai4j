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
public class RagDocument {

    private String documentId;

    private String sourceName;

    private String sourcePath;

    private String sourceUri;

    private String title;

    private String tenant;

    private String biz;

    private String version;

    /** Canonical entity/product-model identifiers (e.g. ["XR-3000 Pro"]) for anti-confusion routing. */
    private List<String> entityKeys;

    /** Primary human-readable entity badge shown on frontend citations. */
    private String entityLabel;

    /** Multi-role ACL visibility list (e.g. ["sales", "east-china"]). */
    private List<String> allowedRoles;

    /** Optional validity window start epoch milliseconds. */
    private Long effectiveFrom;

    /** Optional validity window end epoch milliseconds. */
    private Long expiresAt;

    /** Lifecycle status (e.g. PUBLISHED, DRAFT, DEPRECATED). */
    private String status;

    /** Authority layer (e.g. OFFICIAL_DOC, VERIFIED_QA, EXPERIENCE). */
    private String knowledgeLayer;

    private Map<String, Object> metadata;
}

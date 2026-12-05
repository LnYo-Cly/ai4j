package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.constant.Constants;

public final class RagMetadataKeys {

    public static final String CONTENT = Constants.METADATA_KEY;
    public static final String DOCUMENT_ID = "documentId";
    public static final String CHUNK_ID = "chunkId";
    public static final String SOURCE_NAME = "sourceName";
    public static final String SOURCE_PATH = "sourcePath";
    public static final String SOURCE_URI = "sourceUri";
    public static final String PAGE_NUMBER = "pageNumber";
    public static final String SECTION_TITLE = "sectionTitle";
    public static final String CHUNK_INDEX = "chunkIndex";
    public static final String TENANT = "tenant";
    public static final String BIZ = "biz";
    public static final String VERSION = "version";
    public static final String CONTENT_HASH = "contentHash";
    public static final String DATASET = "dataset";
    public static final String PARENT_CHUNK_ID = "parentChunkId";
    public static final String CHUNK_ROLE = "chunkRole";
    public static final String CHUNK_STRATEGY = "chunkStrategy";
    public static final String DISPLAY_CONTENT = "displayContent";
    public static final String PAGE_END = "pageEnd";
    public static final String SECTION_PATH = "sectionPath";
    public static final String CHAR_START = "charStart";
    public static final String CHAR_END = "charEnd";
    public static final String START_OFFSET = "startOffset";
    public static final String END_OFFSET = "endOffset";
    public static final String BBOXES = "bboxes";
    public static final String MEDIA_REFS = "mediaRefs";
    public static final String ENTITY_KEYS = "entityKeys";
    public static final String ENTITY_LABEL = "entityLabel";
    public static final String ALLOWED_ROLES = "allowedRoles";
    public static final String EFFECTIVE_FROM = "effectiveFrom";
    public static final String EXPIRES_AT = "expiresAt";
    public static final String DOC_STATUS = "docStatus";
    public static final String KNOWLEDGE_LAYER = "knowledgeLayer";
    public static final String APPROVED_BY = "approvedBy";
    public static final String SOURCE_SESSION_ID = "sourceSessionId";

    private RagMetadataKeys() {
    }
}

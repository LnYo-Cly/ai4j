package io.github.lnyocly.ai4j.rag;

/**
 * Structural role of a chunk so frontend inspection consoles and parent-expanding retrievers
 * can render trees, flat lists, tables, images, QA pairs, and tabular schemas accurately.
 */
public enum ChunkRole {
    STANDALONE,
    PARENT,
    CHILD,
    TABLE,
    IMAGE,
    QA,
    SCHEMA
}

package io.github.lnyocly.ai4j.rag.version;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/**
 * Unified 5-state knowledge document indexing lifecycle shared across
 * {@code ai4j-rag}, Spring Boot REST controllers, {@code ai4j-cli}, and Desktop UI.
 */
public enum KnowledgeIndexStatus {

    PENDING("pending"),
    INDEXING("indexing"),
    READY("ready"),
    FAILED("failed"),
    ACCESS_DENIED("access_denied");

    private final String wireValue;

    KnowledgeIndexStatus(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String getWireValue() {
        return wireValue;
    }

    @JsonCreator
    public static KnowledgeIndexStatus fromValue(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return PENDING;
        }
        String normalized = raw.trim().replace('-', '_').toLowerCase(Locale.ROOT);
        for (KnowledgeIndexStatus status : values()) {
            if (status.wireValue.equals(normalized) || status.name().equalsIgnoreCase(normalized)) {
                return status;
            }
        }
        throw new IllegalArgumentException("Unknown KnowledgeIndexStatus: " + raw);
    }
}

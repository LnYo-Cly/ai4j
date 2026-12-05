package io.github.lnyocly.ai4j.cli.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Strongly-typed UI/session event emitted by the CLI session runtime for rendering layers
 * (modern TUI, JLine REPL, headless JSON observers, or ACP bridges) without sentinel string prefixes.
 */
public final class CliUiEvent {

    public enum Type {
        TURN_STARTED,
        THINKING_DELTA,
        ASSISTANT_DELTA,
        TOOL_STARTED,
        TOOL_UPDATED,
        TOOL_FINISHED,
        PATCH_DIFF,
        APPROVAL_REQUESTED,
        APPROVAL_RESOLVED,
        TEAM_UPDATED,
        PROCESS_UPDATED,
        SESSION_STATUS,
        SYSTEM_NOTE,
        ERROR,
        TURN_COMPLETED
    }

    private final Type type;
    private final String sessionId;
    private final String turnId;
    private final Integer step;
    private final String title;
    private final String text;
    private final String detail;
    private final boolean error;
    private final long timestampEpochMs;
    private final Map<String, Object> payload;

    private CliUiEvent(Builder builder) {
        this.type = builder.type;
        this.sessionId = builder.sessionId;
        this.turnId = builder.turnId;
        this.step = builder.step;
        this.title = builder.title;
        this.text = builder.text;
        this.detail = builder.detail;
        this.error = builder.error;
        this.timestampEpochMs = builder.timestampEpochMs > 0L ? builder.timestampEpochMs : System.currentTimeMillis();
        this.payload = builder.payload == null || builder.payload.isEmpty()
                ? Collections.<String, Object>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(builder.payload));
    }

    public static Builder builder(Type type) {
        if (type == null) {
            throw new IllegalArgumentException("CliUiEvent type must not be null");
        }
        return new Builder(type);
    }

    public Type getType() {
        return type;
    }

    public String getSessionId() {
        return sessionId;
    }

    public String getTurnId() {
        return turnId;
    }

    public Integer getStep() {
        return step;
    }

    public String getTitle() {
        return title;
    }

    public String getText() {
        return text;
    }

    public String getDetail() {
        return detail;
    }

    public boolean isError() {
        return error;
    }

    public long getTimestampEpochMs() {
        return timestampEpochMs;
    }

    public Map<String, Object> getPayload() {
        return payload;
    }

    public static final class Builder {
        private final Type type;
        private String sessionId;
        private String turnId;
        private Integer step;
        private String title;
        private String text;
        private String detail;
        private boolean error;
        private long timestampEpochMs;
        private Map<String, Object> payload;

        private Builder(Type type) {
            this.type = type;
        }

        public Builder sessionId(String sessionId) {
            this.sessionId = sessionId;
            return this;
        }

        public Builder turnId(String turnId) {
            this.turnId = turnId;
            return this;
        }

        public Builder step(Integer step) {
            this.step = step;
            return this;
        }

        public Builder title(String title) {
            this.title = title;
            return this;
        }

        public Builder text(String text) {
            this.text = text;
            return this;
        }

        public Builder detail(String detail) {
            this.detail = detail;
            return this;
        }

        public Builder error(boolean error) {
            this.error = error;
            return this;
        }

        public Builder timestampEpochMs(long timestampEpochMs) {
            this.timestampEpochMs = timestampEpochMs;
            return this;
        }

        public Builder payload(Map<String, Object> payload) {
            this.payload = payload;
            return this;
        }

        public CliUiEvent build() {
            return new CliUiEvent(this);
        }
    }
}

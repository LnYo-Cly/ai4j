package io.github.lnyocly.ai4j.a2ui.express;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiValidator;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacroRegistry;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stateful streaming compiler intercepting {@code <a2ui>...</a2ui>} Express blocks from
 * arbitrary incremental LLM text chunks while passing surrounding Markdown through immediately.
 *
 * <p>Guarantees D1 &amp; D5 invariants:</p>
 * <ul>
 *   <li>Handles opening/closing tags split across arbitrary chunk boundaries (including 1-char deltas).</li>
 *   <li>Validates compiled v1.0 surfaces against {@link A2uiValidator} before emission.</li>
 *   <li>Gracefully falls back to readable Markdown on malformed syntax or unclosed stream truncation.</li>
 *   <li>Records compact semantic summaries for LLM history instead of raw wire JSON.</li>
 * </ul>
 */
public class A2uiExpressStreamCompiler {

    private static final String OPEN_TAG_PREFIX = "<a2ui";
    private static final String CLOSE_TAG = "</a2ui>";
    private static final Pattern ATTR_PATTERN = Pattern.compile("([a-zA-Z0-9_-]+)\\s*=\\s*[\"']([^\"']*)[\"']");

    public interface Sink {
        void onTextDelta(String text);

        default void onA2uiStreamingStart(String surfaceId, String title) {
        }

        void onA2uiEnvelope(A2uiEnvelope envelope, A2uiSurfaceSnapshot snapshot);

        default void onA2uiStreamingAbort(String surfaceId, String reason) {
        }

        void onValidationError(A2uiOperations.A2uiErrorReport error);

        void onFallbackText(String markdownFallback);
    }

    private final A2uiExpressParser parser;
    private final A2uiValidator validator;
    private final String defaultCatalogId;
    private final Set<String> negotiatedCatalogIds;
    private final Sink sink;

    private final StringBuilder pendingText = new StringBuilder();
    private final StringBuilder expressBuffer = new StringBuilder();
    private final StringBuilder compactHistoryBuilder = new StringBuilder();
    private final List<A2uiSurfaceSnapshot> emittedSnapshots = new ArrayList<A2uiSurfaceSnapshot>();

    private boolean insideA2ui;
    private int surfaceSequence;
    private String surfaceIdPrefix = "a2ui";
    private String activeSurfaceId;
    private String activeTitle;

    public A2uiExpressStreamCompiler(A2uiCatalogRegistry catalogRegistry, Sink sink) {
        this(catalogRegistry, A2uiMacroRegistry.withDefaults(), A2uiVersion.BASIC_CATALOG_ID, null, sink);
    }

    public A2uiExpressStreamCompiler(A2uiCatalogRegistry catalogRegistry,
                                     A2uiMacroRegistry macroRegistry,
                                     String defaultCatalogId,
                                     Set<String> negotiatedCatalogIds,
                                     Sink sink) {
        if (sink == null) {
            throw new IllegalArgumentException("sink must not be null");
        }
        A2uiCatalogRegistry resolvedCatalogs = catalogRegistry == null ? new A2uiCatalogRegistry() : catalogRegistry;
        this.parser = new A2uiExpressParser(resolvedCatalogs, macroRegistry);
        this.validator = new A2uiValidator(resolvedCatalogs);
        this.defaultCatalogId = (defaultCatalogId == null || defaultCatalogId.trim().isEmpty())
                ? A2uiVersion.BASIC_CATALOG_ID
                : defaultCatalogId.trim();
        this.negotiatedCatalogIds = negotiatedCatalogIds == null
                ? null
                : Collections.unmodifiableSet(new LinkedHashSet<String>(negotiatedCatalogIds));
        this.sink = sink;
    }

    public A2uiExpressStreamCompiler withSurfaceIdPrefix(String prefix) {
        if (prefix != null && !prefix.trim().isEmpty()) {
            this.surfaceIdPrefix = prefix.trim();
        }
        return this;
    }

    public void feed(String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        pendingText.append(delta);
        drainBuffer(false);
    }

    public void finish() {
        drainBuffer(true);
    }

    /**
     * Returns the D1 compact LLM conversation history string (plain Markdown text plus
     * concise {@code [A2UI surface=...]} summaries, never raw component JSON).
     */
    public String getCompactHistoryText() {
        return compactHistoryBuilder.toString();
    }

    public List<A2uiSurfaceSnapshot> getEmittedSnapshots() {
        return Collections.unmodifiableList(new ArrayList<A2uiSurfaceSnapshot>(emittedSnapshots));
    }

    private void drainBuffer(boolean endOfStream) {
        while (pendingText.length() > 0) {
            if (!insideA2ui) {
                int openIdx = indexOfIgnoreCase(pendingText, OPEN_TAG_PREFIX);
                if (openIdx < 0) {
                    if (endOfStream) {
                        emitPlainText(pendingText.toString());
                        pendingText.setLength(0);
                    } else {
                        int keep = suffixPrefixLength(pendingText, OPEN_TAG_PREFIX);
                        int flushLen = pendingText.length() - keep;
                        if (flushLen > 0) {
                            emitPlainText(pendingText.substring(0, flushLen));
                            pendingText.delete(0, flushLen);
                        }
                    }
                    return;
                }
                if (openIdx > 0) {
                    emitPlainText(pendingText.substring(0, openIdx));
                    pendingText.delete(0, openIdx);
                }
                int tagEnd = pendingText.indexOf(">");
                if (tagEnd < 0) {
                    if (endOfStream) {
                        emitPlainText(pendingText.toString());
                        pendingText.setLength(0);
                    }
                    return;
                }
                String openTag = pendingText.substring(0, tagEnd + 1);
                parseOpenTagAttributes(openTag);
                pendingText.delete(0, tagEnd + 1);
                expressBuffer.setLength(0);
                insideA2ui = true;
                sink.onA2uiStreamingStart(activeSurfaceId, activeTitle);
            } else {
                int closeIdx = indexOfIgnoreCase(pendingText, CLOSE_TAG);
                if (closeIdx < 0) {
                    if (endOfStream) {
                        expressBuffer.append(pendingText);
                        pendingText.setLength(0);
                        handleUnclosedBlock();
                        insideA2ui = false;
                    } else {
                        int keep = suffixPrefixLength(pendingText, CLOSE_TAG);
                        int moveLen = pendingText.length() - keep;
                        if (moveLen > 0) {
                            expressBuffer.append(pendingText, 0, moveLen);
                            pendingText.delete(0, moveLen);
                        }
                    }
                    return;
                }
                if (closeIdx > 0) {
                    expressBuffer.append(pendingText, 0, closeIdx);
                }
                pendingText.delete(0, closeIdx + CLOSE_TAG.length());
                compileAndEmit(expressBuffer.toString());
                expressBuffer.setLength(0);
                insideA2ui = false;
            }
        }
        if (endOfStream && insideA2ui) {
            handleUnclosedBlock();
            expressBuffer.setLength(0);
            insideA2ui = false;
        }
    }

    private void parseOpenTagAttributes(String openTag) {
        surfaceSequence++;
        activeSurfaceId = surfaceIdPrefix + "-s" + surfaceSequence;
        activeTitle = null;
        Matcher matcher = ATTR_PATTERN.matcher(openTag);
        while (matcher.find()) {
            String key = matcher.group(1).toLowerCase(Locale.ROOT);
            String val = matcher.group(2).trim();
            if (("surface".equals(key) || "id".equals(key) || "surfaceid".equals(key)) && !val.isEmpty()) {
                activeSurfaceId = val;
            } else if ("title".equals(key) && !val.isEmpty()) {
                activeTitle = val;
            }
        }
    }

    private void compileAndEmit(String body) {
        try {
            A2uiExpressParser.ParseOutput parsed = parser.parse(activeSurfaceId, defaultCatalogId, body);
            A2uiEnvelope envelope = parsed.getCreateSurfaceEnvelope();
            if (activeTitle != null && envelope.getCreateSurface() != null) {
                envelope.getCreateSurface().setTitle(activeTitle);
            }
            A2uiValidator.ValidationResult result = validator.validate(envelope, negotiatedCatalogIds);
            if (!result.isValid()) {
                for (A2uiOperations.A2uiErrorReport err : result.getErrors()) {
                    sink.onValidationError(err);
                }
                String reason = result.getErrors().get(0).getMessage();
                sink.onA2uiStreamingAbort(activeSurfaceId, reason);
                emitMarkdownFallback(body, reason);
                return;
            }
            A2uiSurfaceSnapshot snapshot = new A2uiSurfaceSnapshot(activeSurfaceId, defaultCatalogId);
            snapshot.apply(envelope);
            emittedSnapshots.add(snapshot);
            compactHistoryBuilder.append('\n').append(snapshot.toCompactSummary()).append('\n');
            sink.onA2uiEnvelope(envelope, snapshot);
        } catch (RuntimeException ex) {
            sink.onValidationError(new A2uiOperations.A2uiErrorReport(
                    activeSurfaceId, null, "EXPRESS_PARSE_ERROR", ex.getMessage()));
            sink.onA2uiStreamingAbort(activeSurfaceId, ex.getMessage());
            emitMarkdownFallback(body, ex.getMessage());
        }
    }

    private void handleUnclosedBlock() {
        String body = expressBuffer.toString();
        sink.onValidationError(new A2uiOperations.A2uiErrorReport(
                activeSurfaceId, null, "UNCLOSED_A2UI_TAG", "Stream ended before closing </a2ui> tag"));
        sink.onA2uiStreamingAbort(activeSurfaceId, "unclosed <a2ui> block");
        emitMarkdownFallback(body, "unclosed <a2ui> block");
    }

    private void emitMarkdownFallback(String rawBody, String reason) {
        String trimmed = rawBody == null ? "" : rawBody.trim();
        String fallback = trimmed.isEmpty()
                ? ""
                : "\n```text\n" + trimmed + "\n```\n";
        if (!fallback.isEmpty()) {
            compactHistoryBuilder.append(fallback);
            sink.onFallbackText(fallback);
        }
    }

    private void emitPlainText(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        compactHistoryBuilder.append(text);
        sink.onTextDelta(text);
    }

    private static int indexOfIgnoreCase(StringBuilder haystack, String needle) {
        String lowerHaystack = haystack.toString().toLowerCase(Locale.ROOT);
        String lowerNeedle = needle.toLowerCase(Locale.ROOT);
        return lowerHaystack.indexOf(lowerNeedle);
    }

    private static int suffixPrefixLength(StringBuilder haystack, String needle) {
        String lowerHaystack = haystack.toString().toLowerCase(Locale.ROOT);
        String lowerNeedle = needle.toLowerCase(Locale.ROOT);
        int max = Math.min(lowerHaystack.length(), lowerNeedle.length() - 1);
        for (int len = max; len > 0; len--) {
            if (lowerHaystack.endsWith(lowerNeedle.substring(0, len))) {
                return len;
            }
        }
        return 0;
    }
}

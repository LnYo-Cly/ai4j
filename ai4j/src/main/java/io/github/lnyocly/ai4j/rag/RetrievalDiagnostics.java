package io.github.lnyocly.ai4j.rag;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe per-search diagnostics collector propagated across parallel retrieval stages
 * so {@link DefaultRagService} can surface degraded sources, detected entities, warnings,
 * and parent-expansion timing in {@link RagTrace}.
 */
final class RetrievalDiagnostics {

    private static final ThreadLocal<RetrievalDiagnostics> CURRENT = new ThreadLocal<RetrievalDiagnostics>();

    private final Set<String> degradedSources = new LinkedHashSet<String>();
    private final Set<String> detectedEntities = new LinkedHashSet<String>();
    private final Set<String> warnings = new LinkedHashSet<String>();
    private final AtomicLong expandDurationMs = new AtomicLong(0L);

    static RetrievalDiagnostics current() {
        return CURRENT.get();
    }

    static RetrievalDiagnostics enter(RetrievalDiagnostics diagnostics) {
        RetrievalDiagnostics previous = CURRENT.get();
        if (diagnostics == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(diagnostics);
        }
        return previous;
    }

    static void restore(RetrievalDiagnostics previous) {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }

    void addDegradedSource(String source) {
        String trimmed = trimToNull(source);
        if (trimmed == null) {
            return;
        }
        synchronized (degradedSources) {
            degradedSources.add(trimmed);
        }
    }

    void addDetectedEntity(String entity) {
        String trimmed = trimToNull(entity);
        if (trimmed == null) {
            return;
        }
        synchronized (detectedEntities) {
            detectedEntities.add(trimmed);
        }
    }

    void addDetectedEntities(Collection<String> entities) {
        if (entities == null || entities.isEmpty()) {
            return;
        }
        synchronized (detectedEntities) {
            for (String entity : entities) {
                String trimmed = trimToNull(entity);
                if (trimmed != null) {
                    detectedEntities.add(trimmed);
                }
            }
        }
    }

    void addWarning(String warning) {
        String trimmed = trimToNull(warning);
        if (trimmed == null) {
            return;
        }
        synchronized (warnings) {
            warnings.add(trimmed);
        }
    }

    void addExpandDurationMs(long durationMs) {
        if (durationMs > 0L) {
            expandDurationMs.addAndGet(durationMs);
        }
    }

    List<String> degradedSources() {
        synchronized (degradedSources) {
            return degradedSources.isEmpty()
                    ? Collections.<String>emptyList()
                    : new ArrayList<String>(degradedSources);
        }
    }

    List<String> detectedEntities() {
        synchronized (detectedEntities) {
            return detectedEntities.isEmpty()
                    ? Collections.<String>emptyList()
                    : new ArrayList<String>(detectedEntities);
        }
    }

    List<String> warnings() {
        synchronized (warnings) {
            return warnings.isEmpty()
                    ? Collections.<String>emptyList()
                    : new ArrayList<String>(warnings);
        }
    }

    long expandDurationMs() {
        return expandDurationMs.get();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

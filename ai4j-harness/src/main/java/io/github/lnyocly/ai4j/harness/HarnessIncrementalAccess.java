package io.github.lnyocly.ai4j.harness;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Single persistence-boundary entry point adapting any {@link HarnessStore}
 * (including {@link FileHarnessStore} and custom in-memory stores) to the unified
 * {@link HarnessIncrementalStore} contract without scattered {@code instanceof}
 * branches across Harness services.
 */
public final class HarnessIncrementalAccess {

    private static final Map<HarnessStore, StateBackedIncrementalStore> ADAPTERS =
            new WeakHashMap<HarnessStore, StateBackedIncrementalStore>();

    private HarnessIncrementalAccess() {
    }

    /**
     * Returns {@code store} directly when it natively implements {@link HarnessIncrementalStore},
     * or a cached transactional {@link StateBackedIncrementalStore} adapter otherwise.
     */
    public static HarnessIncrementalStore of(HarnessStore store) {
        if (store == null) {
            throw new IllegalArgumentException("HarnessStore is required");
        }
        if (store instanceof HarnessIncrementalStore) {
            return (HarnessIncrementalStore) store;
        }
        synchronized (ADAPTERS) {
            StateBackedIncrementalStore cached = ADAPTERS.get(store);
            if (cached == null) {
                cached = new StateBackedIncrementalStore(store);
                ADAPTERS.put(store, cached);
            }
            return cached;
        }
    }

    static void evict(HarnessStore store) {
        if (store == null) {
            return;
        }
        synchronized (ADAPTERS) {
            ADAPTERS.remove(store);
        }
    }
}

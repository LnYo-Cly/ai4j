package io.github.lnyocly.ai4j.harness;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Single persistence-boundary entry point adapting any {@link HarnessStore}
 * (including {@link FileHarnessStore} and custom in-memory stores) to the unified
 * {@link HarnessIncrementalStore} contract without scattered {@code instanceof}
 * branches across Harness services.
 *
 * <p>The internal cache maps each non-incremental {@link HarnessStore} weakly to its
 * {@link StateBackedIncrementalStore.AdapterState}, which holds <em>zero</em> strong
 * references back to the store key (the adapter wrapper itself is held only via
 * {@link WeakReference}). This avoids the classic {@link WeakHashMap} value-to-key
 * retention cycle while keeping adapter side state alive for as long as the store is
 * reachable, and {@link #evict(HarnessStore)} releases entries immediately on close.</p>
 */
public final class HarnessIncrementalAccess {

    private static final Map<HarnessStore, StateBackedIncrementalStore.AdapterState> ADAPTERS =
            new WeakHashMap<HarnessStore, StateBackedIncrementalStore.AdapterState>();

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
            StateBackedIncrementalStore.AdapterState state = ADAPTERS.get(store);
            if (state == null) {
                state = new StateBackedIncrementalStore.AdapterState();
                ADAPTERS.put(store, state);
            }
            StateBackedIncrementalStore cached = state.wrapperRef == null ? null : state.wrapperRef.get();
            if (cached == null) {
                cached = new StateBackedIncrementalStore(store, state);
                state.wrapperRef = new WeakReference<StateBackedIncrementalStore>(cached);
            }
            return cached;
        }
    }

    /**
     * Immediately removes any cached adapter side state for {@code store}.
     * Called on store/gateway {@code close()} so entries do not wait for GC.
     */
    public static void evict(HarnessStore store) {
        if (store == null) {
            return;
        }
        synchronized (ADAPTERS) {
            ADAPTERS.remove(store);
        }
    }

    static boolean isCached(HarnessStore store) {
        if (store == null) {
            return false;
        }
        synchronized (ADAPTERS) {
            return ADAPTERS.containsKey(store);
        }
    }

    static int cachedAdapterCount() {
        synchronized (ADAPTERS) {
            return ADAPTERS.size();
        }
    }
}

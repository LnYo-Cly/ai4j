package io.github.lnyocly.ai4j.cli.core;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Lightweight thread-safe event bus decoupling coding session state transitions from UI renderers.
 */
public final class CliUiEventBus {

    private final List<Consumer<CliUiEvent>> listeners = new CopyOnWriteArrayList<Consumer<CliUiEvent>>();

    public AutoCloseable subscribe(final Consumer<CliUiEvent> listener) {
        if (listener == null) {
            throw new IllegalArgumentException("listener must not be null");
        }
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    public void publish(CliUiEvent event) {
        if (event == null || listeners.isEmpty()) {
            return;
        }
        for (Consumer<CliUiEvent> listener : listeners) {
            listener.accept(event);
        }
    }

    public int subscriberCount() {
        return listeners.size();
    }
}

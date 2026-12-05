package io.github.lnyocly.ai4j.plugin.channel;

import io.github.lnyocly.ai4j.ambient.channel.ChannelGateway;
import io.github.lnyocly.ai4j.extension.Disposable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Thread-safe registry managing concrete IM endpoint adapters and their active {@link ChannelGateway} bindings.
 */
public class ChannelAdapterRegistry implements Disposable {

    private final Map<String, ChannelEndpointAdapter> adapters = new LinkedHashMap<String, ChannelEndpointAdapter>();
    private final List<GatewayBinding> bindings = new ArrayList<GatewayBinding>();
    private boolean disposed;

    public synchronized Disposable register(ChannelEndpointAdapter adapter) {
        if (adapter == null) {
            throw new IllegalArgumentException("channel endpoint adapter must not be null");
        }
        String endpointId = ChannelHttpSupport.requireNonBlank(adapter.endpointId(), "endpointId");
        if (disposed) {
            return Disposable.noop();
        }
        adapters.put(endpointId, adapter);
        for (GatewayBinding binding : bindings) {
            binding.rebind(endpointId, adapter);
        }
        return () -> unregisterIfSame(endpointId, adapter);
    }

    public synchronized void unregister(String endpointId) {
        String key = ChannelHttpSupport.trimToNull(endpointId);
        if (key == null) {
            return;
        }
        adapters.remove(key);
        for (GatewayBinding binding : bindings) {
            binding.unbind(key);
        }
    }

    private synchronized void unregisterIfSame(String endpointId, ChannelEndpointAdapter expected) {
        ChannelEndpointAdapter current = adapters.get(endpointId);
        if (current == expected) {
            unregister(endpointId);
        }
    }

    public synchronized Optional<ChannelEndpointAdapter> adapter(String endpointId) {
        String key = ChannelHttpSupport.trimToNull(endpointId);
        return Optional.ofNullable(key == null ? null : adapters.get(key));
    }

    public synchronized List<ChannelEndpointAdapter> adapters() {
        return Collections.unmodifiableList(new ArrayList<ChannelEndpointAdapter>(adapters.values()));
    }

    public synchronized Disposable bindGateway(ChannelGateway gateway) {
        if (gateway == null) {
            throw new IllegalArgumentException("channelGateway must not be null");
        }
        if (disposed) {
            return Disposable.noop();
        }
        final GatewayBinding binding = new GatewayBinding(gateway);
        for (Map.Entry<String, ChannelEndpointAdapter> entry : adapters.entrySet()) {
            binding.rebind(entry.getKey(), entry.getValue());
        }
        bindings.add(binding);
        return () -> unbindGateway(binding);
    }

    private synchronized void unbindGateway(GatewayBinding binding) {
        if (bindings.remove(binding)) {
            binding.disposeAll();
        }
    }

    @Override
    public synchronized void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        for (GatewayBinding binding : bindings) {
            binding.disposeAll();
        }
        bindings.clear();
        adapters.clear();
    }

    public synchronized boolean isDisposed() {
        return disposed;
    }

    private static final class GatewayBinding {

        private final ChannelGateway gateway;
        private final Map<String, Disposable> handles = new LinkedHashMap<String, Disposable>();

        private GatewayBinding(ChannelGateway gateway) {
            this.gateway = gateway;
        }

        private void rebind(String endpointId, ChannelEndpointAdapter adapter) {
            unbind(endpointId);
            handles.put(endpointId, adapter.registerOn(gateway));
        }

        private void unbind(String endpointId) {
            Disposable previous = handles.remove(endpointId);
            if (previous != null) {
                previous.dispose();
            }
        }

        private void disposeAll() {
            for (Disposable handle : handles.values()) {
                if (handle != null) {
                    handle.dispose();
                }
            }
            handles.clear();
        }
    }
}

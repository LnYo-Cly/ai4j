package io.github.lnyocly.ai4j.plugin.easytier;

import io.github.lnyocly.ai4j.extension.Ai4jExtension;
import io.github.lnyocly.ai4j.extension.Disposable;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionContext;
import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.extension.ServiceKey;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Cordis {@link Ai4jExtension} registering the externally-managed EasyTier P2P mesh service
 * and ensuring clean child-process disposal on {@link Disposable#dispose()} and {@link #onStop()}.
 */
public final class EasyTierExtension implements Ai4jExtension {

    public static final String EXTENSION_ID = "easytier";

    public static final ServiceKey<EasyTierConfig> CONFIG_SERVICE_KEY =
            ServiceKey.of("easytier.config", EasyTierConfig.class);
    public static final ServiceKey<EasyTierProcessRunner> RUNNER_SERVICE_KEY =
            ServiceKey.of("easytier.runner", EasyTierProcessRunner.class);
    public static final ServiceKey<EasyTierMeshService> MESH_SERVICE_KEY =
            ServiceKey.of("easytier.mesh", EasyTierMeshService.class);

    private static final String VERSION = "2.8.2-SNAPSHOT";

    private final EasyTierConfig defaultConfig;
    private final EasyTierProcessRunner defaultRunner;
    private final Set<EasyTierMeshService> ownedServices =
            Collections.synchronizedSet(new LinkedHashSet<EasyTierMeshService>());
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    public EasyTierExtension() {
        this(null, null);
    }

    public EasyTierExtension(EasyTierConfig defaultConfig) {
        this(defaultConfig, null);
    }

    public EasyTierExtension(EasyTierConfig defaultConfig, EasyTierProcessRunner defaultRunner) {
        this.defaultConfig = defaultConfig;
        this.defaultRunner = defaultRunner;
    }

    @Override
    public ExtensionManifest manifest() {
        return ExtensionManifest.builder()
                .id(EXTENSION_ID)
                .name("EasyTier P2P Mesh")
                .version(VERSION)
                .vendor("ai4j")
                .capability(ExtensionCapability.TOOL)
                .permission("process:easytier")
                .configPrefix("ai4j.extensions.easytier")
                .build();
    }

    @Override
    public void apply(ExtensionContext context) {
        if (context == null) {
            throw new IllegalArgumentException("extension context must not be null");
        }
        stopped.set(false);

        Optional<EasyTierConfig> providedConfig = context.findService(CONFIG_SERVICE_KEY);
        EasyTierConfig config = providedConfig.isPresent()
                ? providedConfig.get()
                : (defaultConfig != null ? defaultConfig : EasyTierConfig.fromEnv(System.getenv()));

        Optional<EasyTierProcessRunner> providedRunner = context.findService(RUNNER_SERVICE_KEY);
        EasyTierProcessRunner runner = providedRunner.isPresent()
                ? providedRunner.get()
                : (defaultRunner != null ? defaultRunner : new DefaultEasyTierProcessRunner());

        Optional<EasyTierMeshService> providedMesh = context.findService(MESH_SERVICE_KEY);
        final boolean owned = !providedMesh.isPresent();
        final EasyTierMeshService meshService = providedMesh.isPresent()
                ? providedMesh.get()
                : new EasyTierMeshService(runner, null, config);

        if (owned) {
            ownedServices.add(meshService);
        }
        if (!providedConfig.isPresent()) {
            context.provide(CONFIG_SERVICE_KEY, config);
        }
        if (!providedRunner.isPresent()) {
            context.provide(RUNNER_SERVICE_KEY, runner);
        }
        if (owned) {
            context.provide(MESH_SERVICE_KEY, meshService);
        }

        context.effect(new Disposable() {
            @Override
            public void dispose() {
                if (owned) {
                    ownedServices.remove(meshService);
                    stopQuietly(meshService);
                }
            }
        });
    }

    @Override
    public void onStop() {
        stopped.set(true);
        EasyTierMeshService[] snapshot;
        synchronized (ownedServices) {
            snapshot = ownedServices.toArray(new EasyTierMeshService[0]);
            ownedServices.clear();
        }
        for (EasyTierMeshService service : snapshot) {
            stopQuietly(service);
        }
    }

    public boolean isStopped() {
        return stopped.get();
    }

    private static void stopQuietly(EasyTierMeshService service) {
        try {
            service.close();
        } catch (RuntimeException ignored) {
            // Never fail host shutdown on mesh cleanup errors.
        }
    }
}

package io.github.lnyocly.ai4j.plugin.auth.local;

import io.github.lnyocly.ai4j.extension.Ai4jExtension;
import io.github.lnyocly.ai4j.extension.Disposable;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionContext;
import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.extension.ServiceKey;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthServiceKeys;
import io.github.lnyocly.ai4j.harness.auth.SingleOwnerAuthorizer;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@link Ai4jExtension} registering the zero-config {@code auth-local} plugin
 * ({@link LocalIdentityProvider}, {@link LocalDirectoryResolver}, and {@link SingleOwnerAuthorizer}).
 */
public final class LocalAuthExtension implements Ai4jExtension {

    public static final String EXTENSION_ID = "auth-local";
    public static final ServiceKey<LocalAuthConfig> CONFIG_SERVICE_KEY =
            ServiceKey.of("auth.local.config", LocalAuthConfig.class);

    private static final String VERSION = "2.8.2-SNAPSHOT";

    private final LocalAuthConfig defaultConfig;
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    public LocalAuthExtension() {
        this(null);
    }

    public LocalAuthExtension(LocalAuthConfig defaultConfig) {
        this.defaultConfig = defaultConfig;
    }

    @Override
    public ExtensionManifest manifest() {
        return ExtensionManifest.builder()
                .id(EXTENSION_ID)
                .name("Local Single-Owner Auth")
                .version(VERSION)
                .vendor("ai4j")
                .capability(ExtensionCapability.AUTH)
                .capability(ExtensionCapability.DIRECTORY)
                .configPrefix("ai4j.extensions.auth.local")
                .build();
    }

    @Override
    public void apply(ExtensionContext context) {
        if (context == null) {
            throw new IllegalArgumentException("extension context must not be null");
        }
        stopped.set(false);
        LocalAuthConfig config = resolveConfig(context);
        final LocalIdentityProvider identityProvider = new LocalIdentityProvider(config);
        LocalDirectoryResolver directoryResolver = new LocalDirectoryResolver(config);
        SingleOwnerAuthorizer authorizer = new SingleOwnerAuthorizer(config.getTenantId());

        context.provide(CONFIG_SERVICE_KEY, config);
        context.provide(HarnessAuthServiceKeys.IDENTITY_PROVIDER, identityProvider);
        context.provide(HarnessAuthServiceKeys.DIRECTORY_RESOLVER, directoryResolver);
        context.provide(HarnessAuthServiceKeys.AUTHORIZER, authorizer);
        context.provide(HarnessAuthServiceKeys.CAPABILITY_MANIFEST, identityProvider.capabilityManifest());

        context.effect(new Disposable() {
            @Override
            public void dispose() {
                identityProvider.clearSessions();
            }
        });
    }

    @Override
    public void onStop() {
        stopped.set(true);
    }

    public boolean isStopped() {
        return stopped.get();
    }

    private LocalAuthConfig resolveConfig(ExtensionContext context) {
        Optional<LocalAuthConfig> provided = context.findService(CONFIG_SERVICE_KEY);
        if (provided.isPresent()) {
            return provided.get();
        }
        return defaultConfig != null ? defaultConfig : LocalAuthConfig.defaults();
    }
}

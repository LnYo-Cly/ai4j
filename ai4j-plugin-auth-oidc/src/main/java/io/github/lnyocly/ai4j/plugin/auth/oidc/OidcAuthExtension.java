package io.github.lnyocly.ai4j.plugin.auth.oidc;

import io.github.lnyocly.ai4j.extension.Ai4jExtension;
import io.github.lnyocly.ai4j.extension.Disposable;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionContext;
import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.extension.ServiceKey;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthServiceKeys;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@link Ai4jExtension} registering the enterprise {@code auth-oidc} JWT/SSO plugin.
 */
public final class OidcAuthExtension implements Ai4jExtension {

    public static final String EXTENSION_ID = "auth-oidc";
    public static final ServiceKey<OidcAuthConfig> CONFIG_SERVICE_KEY =
            ServiceKey.of("auth.oidc.config", OidcAuthConfig.class);

    private static final String VERSION = "2.8.2-SNAPSHOT";

    private final OidcAuthConfig defaultConfig;
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    public OidcAuthExtension() {
        this(null);
    }

    public OidcAuthExtension(OidcAuthConfig defaultConfig) {
        this.defaultConfig = defaultConfig;
    }

    @Override
    public ExtensionManifest manifest() {
        return ExtensionManifest.builder()
                .id(EXTENSION_ID)
                .name("Enterprise OIDC / OAuth2 Auth")
                .version(VERSION)
                .vendor("ai4j")
                .capability(ExtensionCapability.AUTH)
                .capability(ExtensionCapability.DIRECTORY)
                .permission("network:oidc")
                .configPrefix("ai4j.extensions.auth.oidc")
                .build();
    }

    @Override
    public void apply(ExtensionContext context) {
        if (context == null) {
            throw new IllegalArgumentException("extension context must not be null");
        }
        stopped.set(false);
        OidcAuthConfig config = resolveConfig(context);
        final OidcDirectoryResolver directoryResolver = new OidcDirectoryResolver();
        final OidcIdentityProvider identityProvider = new OidcIdentityProvider(config, directoryResolver);

        context.provide(CONFIG_SERVICE_KEY, config);
        context.provide(HarnessAuthServiceKeys.IDENTITY_PROVIDER, identityProvider);
        context.provide(HarnessAuthServiceKeys.DIRECTORY_RESOLVER, directoryResolver);
        context.provide(HarnessAuthServiceKeys.CAPABILITY_MANIFEST, identityProvider.capabilityManifest());

        context.effect(new Disposable() {
            @Override
            public void dispose() {
                identityProvider.clearRevocations();
                directoryResolver.clear();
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

    private OidcAuthConfig resolveConfig(ExtensionContext context) {
        Optional<OidcAuthConfig> provided = context.findService(CONFIG_SERVICE_KEY);
        if (provided.isPresent()) {
            return provided.get();
        }
        return defaultConfig != null ? defaultConfig : OidcAuthConfig.builder().build();
    }
}

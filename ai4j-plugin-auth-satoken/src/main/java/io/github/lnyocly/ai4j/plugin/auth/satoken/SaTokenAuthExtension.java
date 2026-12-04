package io.github.lnyocly.ai4j.plugin.auth.satoken;

import io.github.lnyocly.ai4j.extension.Ai4jExtension;
import io.github.lnyocly.ai4j.extension.Disposable;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionContext;
import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.extension.ServiceKey;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthServiceKeys;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@link Ai4jExtension} registering the Sa-Token multi-tenant authentication and directory plugin.
 */
public final class SaTokenAuthExtension implements Ai4jExtension {

    public static final String EXTENSION_ID = "auth-satoken";
    public static final ServiceKey<SaTokenAuthConfig> CONFIG_SERVICE_KEY =
            ServiceKey.of("auth.satoken.config", SaTokenAuthConfig.class);

    private static final String VERSION = "2.8.2-SNAPSHOT";

    private final SaTokenAuthConfig defaultConfig;
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    public SaTokenAuthExtension() {
        this(null);
    }

    public SaTokenAuthExtension(SaTokenAuthConfig defaultConfig) {
        this.defaultConfig = defaultConfig;
    }

    @Override
    public ExtensionManifest manifest() {
        return ExtensionManifest.builder()
                .id(EXTENSION_ID)
                .name("Sa-Token Multi-Tenant Auth")
                .version(VERSION)
                .vendor("ai4j")
                .capability(ExtensionCapability.AUTH)
                .capability(ExtensionCapability.DIRECTORY)
                .configPrefix("ai4j.extensions.auth.satoken")
                .build();
    }

    @Override
    public void apply(ExtensionContext context) {
        if (context == null) {
            throw new IllegalArgumentException("extension context must not be null");
        }
        stopped.set(false);
        SaTokenAuthConfig config = resolveConfig(context);
        final SaTokenIdentityProvider identityProvider = new SaTokenIdentityProvider(config);
        SaTokenDirectoryResolver directoryResolver = new SaTokenDirectoryResolver(config.getAccountStore());
        for (DepartmentInfo department : config.getDepartments()) {
            directoryResolver.registerDepartment(department);
        }

        context.provide(CONFIG_SERVICE_KEY, config);
        context.provide(HarnessAuthServiceKeys.IDENTITY_PROVIDER, identityProvider);
        context.provide(HarnessAuthServiceKeys.DIRECTORY_RESOLVER, directoryResolver);
        context.provide(HarnessAuthServiceKeys.CAPABILITY_MANIFEST, identityProvider.capabilityManifest());

        context.effect(new Disposable() {
            @Override
            public void dispose() {
                identityProvider.close();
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

    private SaTokenAuthConfig resolveConfig(ExtensionContext context) {
        Optional<SaTokenAuthConfig> provided = context.findService(CONFIG_SERVICE_KEY);
        if (provided.isPresent()) {
            return provided.get();
        }
        return defaultConfig != null ? defaultConfig : SaTokenAuthConfig.defaults();
    }
}

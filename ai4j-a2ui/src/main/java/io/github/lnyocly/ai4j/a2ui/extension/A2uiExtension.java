package io.github.lnyocly.ai4j.a2ui.extension;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacroRegistry;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionRegistry;
import io.github.lnyocly.ai4j.extension.Ai4jExtension;
import io.github.lnyocly.ai4j.extension.Disposable;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionContext;
import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.extension.ServiceKey;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Optional Cordis extension providing shared A2UI v1.0 catalog, macro, and allowlisted RPC
 * registries when {@code ai4j-extension-api} is on the classpath.
 */
public final class A2uiExtension implements Ai4jExtension {

    public static final String EXTENSION_ID = "a2ui";
    public static final ServiceKey<A2uiCatalogRegistry> CATALOG_REGISTRY_KEY =
            ServiceKey.of("ai4j.a2ui.catalogRegistry", A2uiCatalogRegistry.class);
    public static final ServiceKey<A2uiMacroRegistry> MACRO_REGISTRY_KEY =
            ServiceKey.of("ai4j.a2ui.macroRegistry", A2uiMacroRegistry.class);
    public static final ServiceKey<A2uiFunctionRegistry> FUNCTION_REGISTRY_KEY =
            ServiceKey.of("ai4j.a2ui.functionRegistry", A2uiFunctionRegistry.class);

    private static final String VERSION = "2.8.2";

    private final AtomicBoolean active = new AtomicBoolean(false);

    @Override
    public ExtensionManifest manifest() {
        return ExtensionManifest.builder()
                .id(EXTENSION_ID)
                .name("AI4J A2UI 1.0 Protocol")
                .version(VERSION)
                .vendor("ai4j")
                .capability(ExtensionCapability.PROMPT)
                .permission("ui.a2ui")
                .configPrefix("ai4j.extensions.a2ui")
                .build();
    }

    @Override
    public void apply(ExtensionContext context) {
        if (context == null) {
            throw new IllegalArgumentException("extension context must not be null");
        }
        A2uiCatalogRegistry catalogs = A2uiCatalogRegistry.withStudioDefaults();
        A2uiMacroRegistry macros = A2uiMacroRegistry.withDefaults();
        A2uiFunctionRegistry functions = new A2uiFunctionRegistry();

        context.provide(CATALOG_REGISTRY_KEY, catalogs);
        context.provide(MACRO_REGISTRY_KEY, macros);
        context.provide(FUNCTION_REGISTRY_KEY, functions);
        this.active.set(true);

        context.effect(new Disposable() {
            @Override
            public void dispose() {
                active.set(false);
            }
        });
    }

    @Override
    public void onStop() {
        this.active.set(false);
    }

    public boolean isActive() {
        return active.get();
    }
}

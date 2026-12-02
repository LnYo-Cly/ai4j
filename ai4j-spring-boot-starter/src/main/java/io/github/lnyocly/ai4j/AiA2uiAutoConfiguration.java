package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalog;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiValidator;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacro;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacroRegistry;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionRegistry;
import io.github.lnyocly.ai4j.web.a2ui.A2uiInboundHandler;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Boot 2/3/4-compatible auto-configuration for A2UI 1.0 catalogs, macros, allowlisted RPC
 * registry, transport-neutral inbound handler, and opt-in REST endpoint (zero javax/jakarta refs).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(A2uiCatalogRegistry.class)
@ConditionalOnProperty(prefix = "ai.a2ui", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(AiA2uiProperties.class)
public class AiA2uiAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public A2uiCatalogRegistry a2uiCatalogRegistry(AiA2uiProperties properties,
                                                   ObjectProvider<List<A2uiCatalog>> customCatalogsProvider) {
        A2uiCatalogRegistry registry = (properties == null || properties.isStudioCatalogEnabled())
                ? A2uiCatalogRegistry.withStudioDefaults()
                : new A2uiCatalogRegistry();
        List<A2uiCatalog> custom = customCatalogsProvider == null ? null : customCatalogsProvider.getIfAvailable();
        if (custom != null) {
            for (A2uiCatalog catalog : custom) {
                if (catalog != null) {
                    registry.register(catalog);
                }
            }
        }
        return registry;
    }

    @Bean
    @ConditionalOnMissingBean
    public A2uiMacroRegistry a2uiMacroRegistry(ObjectProvider<List<A2uiMacro>> customMacrosProvider) {
        A2uiMacroRegistry registry = A2uiMacroRegistry.withDefaults();
        List<A2uiMacro> custom = customMacrosProvider == null ? null : customMacrosProvider.getIfAvailable();
        if (custom != null) {
            for (A2uiMacro macro : custom) {
                if (macro != null) {
                    registry.register(macro);
                }
            }
        }
        return registry;
    }

    @Bean
    @ConditionalOnMissingBean
    public A2uiValidator a2uiValidator(A2uiCatalogRegistry catalogRegistry, AiA2uiProperties properties) {
        int maxComp = properties == null ? A2uiValidator.DEFAULT_MAX_COMPONENTS : properties.getMaxComponents();
        int maxDepth = properties == null ? A2uiValidator.DEFAULT_MAX_DATA_DEPTH : properties.getMaxDataDepth();
        return new A2uiValidator(catalogRegistry, maxComp, maxDepth);
    }

    @Bean
    @ConditionalOnMissingBean
    public A2uiFunctionRegistry a2uiFunctionRegistry() {
        return new A2uiFunctionRegistry();
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(A2uiInboundHandler.class)
    static class A2uiWebConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public A2uiInboundHandler a2uiInboundHandler(A2uiFunctionRegistry functionRegistry,
                                                     AiA2uiProperties properties) {
            int maxSessions = (properties == null || properties.getWeb() == null)
                    ? A2uiInboundHandler.DEFAULT_MAX_SESSIONS
                    : properties.getWeb().getMaxSessions();
            return new A2uiInboundHandler(functionRegistry, maxSessions);
        }

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(RestController.class)
        @ConditionalOnProperty(prefix = "ai.a2ui.web", name = "enabled", havingValue = "true")
        static class A2uiRestEndpointConfiguration {

            @Bean
            @ConditionalOnMissingBean
            public AiA2uiRestController aiA2uiRestController(A2uiInboundHandler inboundHandler) {
                return new AiA2uiRestController(inboundHandler);
            }
        }
    }
}

package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiValidator;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacroRegistry;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionRegistry;
import io.github.lnyocly.ai4j.web.a2ui.A2uiInboundHandler;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

public class AiA2uiAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AiA2uiAutoConfiguration.class));

    @Test
    public void shouldRegisterA2uiCoreAndInboundBeansWithoutOptInControllerByDefault() {
        contextRunner.run(context -> {
            Assert.assertTrue(context.containsBean("a2uiCatalogRegistry"));
            Assert.assertTrue(context.containsBean("a2uiMacroRegistry"));
            Assert.assertTrue(context.containsBean("a2uiValidator"));
            Assert.assertTrue(context.containsBean("a2uiFunctionRegistry"));
            Assert.assertTrue(context.containsBean("a2uiInboundHandler"));
            Assert.assertEquals(0, context.getBeansOfType(AiA2uiRestController.class).size());

            A2uiCatalogRegistry catalogs = context.getBean(A2uiCatalogRegistry.class);
            Assert.assertTrue(catalogs.contains(A2uiVersion.BASIC_CATALOG_ID));
            Assert.assertTrue(catalogs.contains(A2uiVersion.STUDIO_CATALOG_ID));
            Assert.assertNotNull(context.getBean(A2uiMacroRegistry.class));
            Assert.assertNotNull(context.getBean(A2uiValidator.class));
            Assert.assertNotNull(context.getBean(A2uiFunctionRegistry.class));
            Assert.assertNotNull(context.getBean(A2uiInboundHandler.class));
        });
    }

    @Test
    public void shouldEnableOptInRestControllerWhenConfigured() {
        contextRunner
                .withPropertyValues(
                        "ai.a2ui.studio-catalog-enabled=false",
                        "ai.a2ui.web.enabled=true"
                )
                .run(context -> {
                    Assert.assertEquals(1, context.getBeansOfType(AiA2uiRestController.class).size());
                    A2uiCatalogRegistry catalogs = context.getBean(A2uiCatalogRegistry.class);
                    Assert.assertTrue(catalogs.contains(A2uiVersion.BASIC_CATALOG_ID));
                    Assert.assertFalse(catalogs.contains(A2uiVersion.STUDIO_CATALOG_ID));
                });
    }

    @Test
    public void shouldBackOffCompletelyWhenDisabled() {
        contextRunner
                .withPropertyValues("ai.a2ui.enabled=false")
                .run(context -> {
                    Assert.assertEquals(0, context.getBeansOfType(A2uiCatalogRegistry.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(A2uiInboundHandler.class).size());
                });
    }
}

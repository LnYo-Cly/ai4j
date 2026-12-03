package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiValidator;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacroRegistry;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionHandler;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionRegistry;
import io.github.lnyocly.ai4j.web.a2ui.A2uiInboundHandler;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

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
    public void shouldKeepRestControllerOffEvenWhenExplicitlyScannedWithoutOptInProperty() {
        contextRunner
                .withUserConfiguration(AiA2uiRestController.class)
                .run(context -> Assert.assertEquals(
                        "AiA2uiRestController must not register when ai.a2ui.web.enabled is absent/false",
                        0, context.getBeansOfType(AiA2uiRestController.class).size()));
    }

    @Test
    public void shouldInstantiateScannedRestControllerWhenWebEnabled() {
        contextRunner
                .withUserConfiguration(AiA2uiRestController.class)
                .withPropertyValues("ai.a2ui.web.enabled=true")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertEquals(1, context.getBeansOfType(AiA2uiRestController.class).size());
                    AiA2uiRestController controller = context.getBean(AiA2uiRestController.class);
                    ResponseEntity<A2uiInboundHandler.InboundResponse> resp = controller.handleEvent(
                            "sess-scan",
                            "{\"version\":\"1.0\",\"callAgentFunction\":{\"callId\":\"c0\",\"name\":\"unregistered\"}}");
                    Assert.assertEquals(403, resp.getStatusCode().value());
                });
    }

    @Test
    public void shouldEnableOptInRestControllerWithServerBoundCallerAndCanonicalMimeTypes() throws Exception {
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

                    // D2: REST controller enforces server-side CALLER_RENDERER; studio-only RPC must be denied (403)
                    A2uiFunctionRegistry fnReg = context.getBean(A2uiFunctionRegistry.class);
                    fnReg.register("studioOnlyCheck", ctx -> A2uiFunctionHandler.ExecutionResult.of(
                            Collections.singletonMap("secret", true)), A2uiFunctionRegistry.CALLER_STUDIO);
                    fnReg.register("rendererAllowedCheck", ctx -> A2uiFunctionHandler.ExecutionResult.of(
                            Collections.singletonMap("ok", true)), A2uiFunctionRegistry.CALLER_RENDERER);

                    AiA2uiRestController controller = context.getBean(AiA2uiRestController.class);
                    ResponseEntity<A2uiInboundHandler.InboundResponse> denied = controller.handleEvent(
                            "sess-1",
                            "{\"version\":\"1.0\",\"callAgentFunction\":{\"callId\":\"c1\",\"name\":\"studioOnlyCheck\"}}");
                    Assert.assertEquals(403, denied.getStatusCode().value());

                    ResponseEntity<A2uiInboundHandler.InboundResponse> allowed = controller.handleEvent(
                            "sess-1",
                            "{\"version\":\"1.0\",\"callAgentFunction\":{\"callId\":\"c2\",\"name\":\"rendererAllowedCheck\"}}");
                    Assert.assertEquals(200, allowed.getStatusCode().value());
                });

        // D5: @PostMapping consumes canonical application/a2ui+json and transition alias application/json+a2ui
        Method m = AiA2uiRestController.class.getMethod("handleEvent", String.class, String.class);
        PostMapping mapping = m.getAnnotation(PostMapping.class);
        Assert.assertNotNull(mapping);
        List<String> consumes = Arrays.asList(mapping.consumes());
        Assert.assertTrue(consumes.contains("application/json"));
        Assert.assertTrue(consumes.contains(A2uiVersion.MIME_TYPE));
        Assert.assertTrue(consumes.contains(A2uiVersion.LEGACY_MIME_TYPE));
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

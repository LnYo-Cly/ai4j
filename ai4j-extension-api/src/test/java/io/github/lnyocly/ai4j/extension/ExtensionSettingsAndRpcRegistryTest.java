package io.github.lnyocly.ai4j.extension;

import io.github.lnyocly.ai4j.extension.command.CommandRegistry;
import io.github.lnyocly.ai4j.extension.guardrail.GuardrailRegistry;
import io.github.lnyocly.ai4j.extension.interceptor.InterceptorRegistry;
import io.github.lnyocly.ai4j.extension.lifecycle.LifecycleHookRegistry;
import io.github.lnyocly.ai4j.extension.prompt.PromptRegistry;
import io.github.lnyocly.ai4j.extension.rpc.ExtensionRpcEndpoint;
import io.github.lnyocly.ai4j.extension.rpc.ExtensionRpcHandler;
import io.github.lnyocly.ai4j.extension.runtime.DefaultExtensionContext;
import io.github.lnyocly.ai4j.extension.runtime.ExtensionRuntimeState;
import io.github.lnyocly.ai4j.extension.settings.ExtensionSettingsField;
import io.github.lnyocly.ai4j.extension.settings.ExtensionSettingsSection;
import io.github.lnyocly.ai4j.extension.skill.SkillRegistry;
import io.github.lnyocly.ai4j.extension.tool.ToolRegistry;
import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

public class ExtensionSettingsAndRpcRegistryTest {

    @Test
    public void settingsFieldPreservesTypesOptionsAndSecretMetadata() {
        ExtensionSettingsField passwordField = ExtensionSettingsField.builder()
                .key("apiKey")
                .label("API Key")
                .type(ExtensionSettingsField.TYPE_PASSWORD)
                .defaultValue("super-secret-value")
                .description("Provider credential")
                .build();

        Assert.assertEquals("apiKey", passwordField.getKey());
        Assert.assertEquals("API Key", passwordField.getLabel());
        Assert.assertEquals("password", passwordField.getType());
        Assert.assertTrue(passwordField.isSecret());
        Assert.assertEquals("super-secret-value", passwordField.getDefaultValue());
        Assert.assertFalse(passwordField.toString().contains("super-secret-value"));
        Assert.assertTrue(passwordField.toString().contains("[REDACTED]"));

        ExtensionSettingsField explicitSecretText = ExtensionSettingsField.builder()
                .key("webhookToken")
                .type(ExtensionSettingsField.TYPE_TEXT)
                .secret(true)
                .defaultValue("tok_123")
                .build();
        Assert.assertEquals("webhookToken", explicitSecretText.getLabel());
        Assert.assertTrue(explicitSecretText.isSecret());

        ExtensionSettingsField selectField = ExtensionSettingsField.builder()
                .key("mode")
                .label("Mode")
                .type(ExtensionSettingsField.TYPE_SELECT)
                .option("fast")
                .option("accurate")
                .defaultValue("fast")
                .build();
        Assert.assertFalse(selectField.isSecret());
        Assert.assertEquals(Arrays.asList("fast", "accurate"), selectField.getOptions());

        ExtensionSettingsField boolField = ExtensionSettingsField.builder()
                .key("enabled")
                .type(ExtensionSettingsField.TYPE_BOOLEAN)
                .defaultValue(Boolean.TRUE)
                .build();
        Assert.assertEquals("boolean", boolField.getType());
        Assert.assertEquals(Boolean.TRUE, boolField.getDefaultValue());

        ExtensionSettingsField numberField = ExtensionSettingsField.builder()
                .key("maxRetries")
                .type(ExtensionSettingsField.TYPE_NUMBER)
                .defaultValue(Integer.valueOf(3))
                .build();
        Assert.assertEquals("number", numberField.getType());
        Assert.assertEquals(Integer.valueOf(3), numberField.getDefaultValue());

        try {
            ExtensionSettingsField.builder().key("bad").type("color").build();
            Assert.fail("expected IllegalArgumentException for unsupported type");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("unsupported settings field type"));
        }
    }

    @Test
    public void registersLooksUpAndDisposesSettingsSectionsAndRpcEndpoints() throws Exception {
        final AtomicReference<Disposable> sectionHandle = new AtomicReference<Disposable>();
        final AtomicReference<Disposable> endpointHandle = new AtomicReference<Disposable>();

        Ai4jExtension extension = new Ai4jExtension() {
            @Override
            public ExtensionManifest manifest() {
                return ExtensionManifest.builder()
                        .id("studio-plugin")
                        .name("Studio Plugin")
                        .capability(ExtensionCapability.TOOL)
                        .build();
            }

            @Override
            public void apply(ExtensionContext context) {
                ExtensionSettingsSection section = ExtensionSettingsSection.builder()
                        .id("studio-plugin.auth")
                        .title("Studio Auth")
                        .description("Configure credentials and mode")
                        .field(ExtensionSettingsField.builder()
                                .key("token")
                                .label("Access Token")
                                .type(ExtensionSettingsField.TYPE_PASSWORD)
                                .secret(true)
                                .description("Stored securely in secret vault")
                                .build())
                        .field(ExtensionSettingsField.builder()
                                .key("region")
                                .label("Region")
                                .type(ExtensionSettingsField.TYPE_SELECT)
                                .options(Arrays.asList("us", "eu", "ap"))
                                .defaultValue("us")
                                .build())
                        .build();
                sectionHandle.set(context.settings().registerSection(section));

                endpointHandle.set(context.rpc().registerEndpoint("post", "studio/ping/", new ExtensionRpcHandler() {
                    @Override
                    public Map<String, Object> handle(String method,
                                                      String path,
                                                      Map<String, String> query,
                                                      Map<String, Object> body) {
                        Map<String, Object> response = new LinkedHashMap<String, Object>();
                        response.put("ok", Boolean.TRUE);
                        response.put("method", method);
                        response.put("path", path);
                        response.put("echo", body == null ? null : body.get("msg"));
                        return response;
                    }
                }));
            }
        };

        ExtensionRegistry registry = ExtensionRegistry.of(extension).enable("studio-plugin");

        List<ExtensionSettingsSection> sections = registry.getSettingsSections();
        Assert.assertEquals(1, sections.size());
        Assert.assertEquals("studio-plugin.auth", sections.get(0).getId());
        Assert.assertEquals(2, sections.get(0).getFields().size());
        Assert.assertTrue(sections.get(0).getFields().get(0).isSecret());
        Assert.assertEquals(1, registry.snapshot().getSettingsSections().size());

        List<ExtensionRpcEndpoint> endpoints = registry.getRpcEndpoints();
        Assert.assertEquals(1, endpoints.size());
        ExtensionRpcEndpoint endpoint = endpoints.get(0);
        Assert.assertEquals("POST", endpoint.getMethod());
        Assert.assertEquals("/studio/ping", endpoint.getPath());
        Assert.assertEquals("studio-plugin", endpoint.getExtensionId());
        Assert.assertEquals(1, registry.snapshot().getRpcEndpoints().size());

        Map<String, Object> result = endpoint.getHandler().handle(
                "POST",
                "/studio/ping",
                Collections.<String, String>emptyMap(),
                Collections.<String, Object>singletonMap("msg", "hello")
        );
        Assert.assertEquals(Boolean.TRUE, result.get("ok"));
        Assert.assertEquals("hello", result.get("echo"));

        // Manual Disposable unregistration must remove items idempotently.
        sectionHandle.get().dispose();
        sectionHandle.get().dispose();
        Assert.assertTrue(registry.getSettingsSections().isEmpty());
        Assert.assertEquals(1, registry.getRpcEndpoints().size());

        endpointHandle.get().dispose();
        endpointHandle.get().dispose();
        Assert.assertTrue(registry.getRpcEndpoints().isEmpty());

        registry.close();
    }

    @Test
    public void defaultExtensionContextDisposalCleansUpAllRegisteredSectionsAndEndpoints() {
        ExtensionRuntimeState runtimeState = new ExtensionRuntimeState();
        ExtensionManifest manifest = ExtensionManifest.builder()
                .id("disposable-ext")
                .name("Disposable Ext")
                .capability(ExtensionCapability.TOOL)
                .build();
        DefaultExtensionContext context = new DefaultExtensionContext(manifest, runtimeState);

        context.settings().registerSection(ExtensionSettingsSection.builder()
                .id("sec-1")
                .title("Section 1")
                .field(ExtensionSettingsField.builder().key("k1").type("text").build())
                .build());
        context.rpc().registerEndpoint("GET", "/ext/status", new ExtensionRpcHandler() {
            @Override
            public Map<String, Object> handle(String method, String path, Map<String, String> query, Map<String, Object> body) {
                return Collections.<String, Object>singletonMap("status", "up");
            }
        });

        Assert.assertEquals(1, context.settings().listSections().size());
        Assert.assertEquals(1, context.rpc().listEndpoints().size());

        // Disposing the context cleans up all tracked handles via CompositeDisposable.
        context.dispose();
        Assert.assertTrue(runtimeState.listSettingsSections().isEmpty());
        Assert.assertTrue(runtimeState.listRpcEndpoints().isEmpty());

        // Stale context must reject new registrations.
        try {
            context.settings().registerSection(ExtensionSettingsSection.builder().id("sec-2").build());
            Assert.fail("expected ExtensionException on disposed context");
        } catch (ExtensionException expected) {
            Assert.assertTrue(expected.getMessage().contains("not active"));
        }
    }

    @Test
    public void disableAndForkIsolateAndCleanUpSettingsAndRpcRegistrations() {
        Ai4jExtension parentExt = new Ai4jExtension() {
            @Override
            public ExtensionManifest manifest() {
                return ExtensionManifest.builder().id("parent-ext").capability(ExtensionCapability.TOOL).build();
            }

            @Override
            public void apply(ExtensionContext context) {
                context.settings().registerSection(ExtensionSettingsSection.builder().id("parent.sec").build());
                context.rpc().registerEndpoint("GET", "/parent/health", (m, p, q, b) -> Collections.<String, Object>emptyMap());
            }
        };
        Ai4jExtension childExt = new Ai4jExtension() {
            @Override
            public ExtensionManifest manifest() {
                return ExtensionManifest.builder().id("child-ext").capability(ExtensionCapability.TOOL).build();
            }

            @Override
            public void apply(ExtensionContext context) {
                context.settings().registerSection(ExtensionSettingsSection.builder().id("child.sec").build());
                context.rpc().registerEndpoint("POST", "/child/action", (m, p, q, b) -> Collections.<String, Object>emptyMap());
            }
        };

        ExtensionRegistry parent = ExtensionRegistry.of(parentExt, childExt).enable("parent-ext");
        ExtensionRegistry child = parent.fork().enable("child-ext");

        Assert.assertEquals(1, parent.getSettingsSections().size());
        Assert.assertEquals(1, parent.getRpcEndpoints().size());
        Assert.assertEquals(2, child.getSettingsSections().size());
        Assert.assertEquals(2, child.getRpcEndpoints().size());

        child.disable("child-ext");
        Assert.assertEquals(1, child.getSettingsSections().size());
        Assert.assertEquals("parent.sec", child.getSettingsSections().get(0).getId());
        Assert.assertEquals(1, child.getRpcEndpoints().size());
        Assert.assertEquals("/parent/health", child.getRpcEndpoints().get(0).getPath());

        child.close();
        parent.close();
        Assert.assertTrue(parent.getSettingsSections().isEmpty());
        Assert.assertTrue(parent.getRpcEndpoints().isEmpty());
    }

    @Test
    public void legacyExtensionContextDefaultMethodsThrowUnsupportedOperationException() {
        ExtensionContext legacy = new ExtensionContext() {
            @Override
            public ExtensionManifest manifest() {
                return ExtensionManifest.builder().id("legacy").capability(ExtensionCapability.TOOL).build();
            }

            @Override
            public ToolRegistry tools() {
                return null;
            }

            @Override
            public CommandRegistry commands() {
                return null;
            }

            @Override
            public SkillRegistry skills() {
                return null;
            }

            @Override
            public PromptRegistry prompts() {
                return null;
            }

            @Override
            public GuardrailRegistry guardrails() {
                return null;
            }

            @Override
            public LifecycleHookRegistry lifecycle() {
                return null;
            }

            @Override
            public InterceptorRegistry interceptors() {
                return null;
            }
        };

        try {
            legacy.settings();
            Assert.fail("expected UnsupportedOperationException");
        } catch (UnsupportedOperationException expected) {
            Assert.assertTrue(expected.getMessage().contains("settings"));
        }
        try {
            legacy.rpc();
            Assert.fail("expected UnsupportedOperationException");
        } catch (UnsupportedOperationException expected) {
            Assert.assertTrue(expected.getMessage().contains("rpc"));
        }
    }
}

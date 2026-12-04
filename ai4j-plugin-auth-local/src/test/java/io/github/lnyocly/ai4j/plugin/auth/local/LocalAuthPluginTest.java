package io.github.lnyocly.ai4j.plugin.auth.local;

import io.github.lnyocly.ai4j.extension.Ai4jExtension;
import io.github.lnyocly.ai4j.extension.DiscoveredExtension;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionContext;
import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthServiceKeys;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import org.junit.Assert;
import org.junit.Test;

import java.util.List;
import java.util.Optional;

public class LocalAuthPluginTest {

    @Test
    public void serviceLoaderDiscoversLocalPluginAndRespectsExplicitEnableGate() {
        ExtensionRegistry registry = ExtensionRegistry.discover();
        DiscoveredExtension found = null;
        for (DiscoveredExtension ext : registry.list()) {
            if (LocalAuthExtension.EXTENSION_ID.equals(ext.getManifest().getId())) {
                found = ext;
                break;
            }
        }
        Assert.assertNotNull("auth-local must be discovered via ServiceLoader", found);
        Assert.assertFalse("discovered plugin must not be enabled before explicit enable()", found.isEnabled());
        Assert.assertTrue(found.getManifest().hasCapability(ExtensionCapability.AUTH));
        Assert.assertTrue(found.getManifest().hasCapability(ExtensionCapability.DIRECTORY));

        // Before enabling, no services are provided
        Assert.assertFalse(registry.findService(HarnessAuthServiceKeys.IDENTITY_PROVIDER).isPresent());

        // Enable explicitly
        registry.enable(LocalAuthExtension.EXTENSION_ID);
        IdentityProvider provider = registry.service(HarnessAuthServiceKeys.IDENTITY_PROVIDER);
        DirectoryResolver directory = registry.service(HarnessAuthServiceKeys.DIRECTORY_RESOLVER);
        HarnessAuthorizer authorizer = registry.service(HarnessAuthServiceKeys.AUTHORIZER);
        AuthCapabilityManifest manifest = registry.service(HarnessAuthServiceKeys.CAPABILITY_MANIFEST);

        Assert.assertEquals(LocalIdentityProvider.PROVIDER_ID, provider.providerId());
        Assert.assertEquals(AuthCapabilityManifest.AuthMode.LOCAL_SINGLE_OWNER, manifest.getAuthMode());

        // Zero-config login + verification + authorization
        AuthSession session = provider.authenticate(AuthCredentials.local());
        AuthPrincipal verified = provider.verifyToken(session.getAccessToken());
        Assert.assertEquals(LocalAuthConfig.DEFAULT_OWNER_ID, verified.getPrincipalId());
        Assert.assertEquals("default", verified.getTenantId());
        Assert.assertTrue(verified.hasRole(TenantRole.TENANT_ADMIN));

        Assert.assertTrue(authorizer.evaluate(AuthorizationRequest.builder()
                .principal(verified)
                .targetTenantId("default")
                .action(AuthAction.CREATE_WORK)
                .build()).isAllowed());

        // Directory lookup works for local tenant and returns empty for other tenants
        Assert.assertTrue(directory.findPrincipal("default", LocalAuthConfig.DEFAULT_OWNER_ID).isPresent());
        Assert.assertFalse(directory.findPrincipal("other-tenant", LocalAuthConfig.DEFAULT_OWNER_ID).isPresent());
        Assert.assertEquals(1, directory.listDepartments("default").size());
        Assert.assertEquals(1, directory.listDepartmentMembers("default", LocalAuthConfig.DEFAULT_DEPARTMENT_ID).size());
        Assert.assertTrue(directory.listDepartments("other-tenant").isEmpty());

        // Disable disposes sessions and stops extension
        registry.disable(LocalAuthExtension.EXTENSION_ID);
        Assert.assertFalse(registry.findService(HarnessAuthServiceKeys.IDENTITY_PROVIDER).isPresent());
        try {
            provider.verifyToken(session.getAccessToken());
            Assert.fail("Expected invalid/disposed token after disable");
        } catch (HarnessAuthorizationException expected) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_INVALID_TOKEN, expected.getErrorCode());
        }
    }

    @Test
    public void staticTokenValidationRevocationAndCrossTenantRejection() {
        LocalAuthConfig config = LocalAuthConfig.builder()
                .tenantId("workspace-1")
                .ownerPrincipalId("solo-dev")
                .ownerDisplayName("Solo Dev")
                .staticToken("test-only-local-token-123")
                .build();
        LocalIdentityProvider provider = new LocalIdentityProvider(config);

        // Wrong static token rejected
        try {
            provider.authenticate(AuthCredentials.bearerToken("wrong-token"));
            Assert.fail("Expected AUTH_INVALID_CREDENTIALS");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS, ex.getErrorCode());
        }

        // Cross-tenant login rejected
        try {
            provider.authenticate(AuthCredentials.builder()
                    .type(AuthCredentials.Type.LOCAL)
                    .tenantId("other-workspace")
                    .token("test-only-local-token-123")
                    .build());
            Assert.fail("Expected AUTH_CROSS_TENANT_DENIED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED, ex.getErrorCode());
        }

        // Valid login and revocation
        AuthSession session = provider.authenticate(AuthCredentials.bearerToken("test-only-local-token-123"));
        Assert.assertEquals("solo-dev", provider.verifyToken(session.getAccessToken()).getPrincipalId());

        provider.revokeToken(session.getAccessToken());
        try {
            provider.verifyToken(session.getAccessToken());
            Assert.fail("Expected AUTH_TOKEN_REVOKED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_TOKEN_REVOKED, ex.getErrorCode());
        }
    }

    @Test
    public void subjectSessionRevocationSupportsDeviceFiltering() {
        LocalIdentityProvider provider = new LocalIdentityProvider();
        AuthSession desktop = provider.authenticate(AuthCredentials.builder()
                .type(AuthCredentials.Type.LOCAL).deviceId("desktop").build());
        AuthSession tui = provider.authenticate(AuthCredentials.builder()
                .type(AuthCredentials.Type.LOCAL).deviceId("tui").build());

        provider.revokeSubjectSessions("default", LocalAuthConfig.DEFAULT_OWNER_ID, "tui");
        Assert.assertEquals(LocalAuthConfig.DEFAULT_OWNER_ID,
                provider.verifyToken(desktop.getAccessToken()).getPrincipalId());
        try {
            provider.verifyToken(tui.getAccessToken());
            Assert.fail("Expected AUTH_TOKEN_REVOKED for tui");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_TOKEN_REVOKED, ex.getErrorCode());
        }
        Optional<AuthPrincipal> ownerOpt = new LocalDirectoryResolver().findPrincipal("default", LocalAuthConfig.DEFAULT_OWNER_ID);
        Assert.assertTrue(ownerOpt.isPresent());
        List<?> depts = new LocalDirectoryResolver().listDepartments("default");
        Assert.assertEquals(1, depts.size());
    }

    @Test
    public void extensionUsesHostProvidedConfigWithoutDuplicateServiceKeyError() {
        final LocalAuthConfig hostConfig = LocalAuthConfig.builder()
                .tenantId("host-local-tenant")
                .ownerPrincipalId("host-owner")
                .ownerDisplayName("Host Owner")
                .build();
        Ai4jExtension hostConfigExt = new Ai4jExtension() {
            @Override
            public ExtensionManifest manifest() {
                return ExtensionManifest.builder()
                        .id("host-local-config")
                        .name("Host Local Config")
                        .version("1.0.0")
                        .capability(ExtensionCapability.AUTH)
                        .build();
            }

            @Override
            public void apply(ExtensionContext context) {
                context.provide(LocalAuthExtension.CONFIG_SERVICE_KEY, hostConfig);
            }
        };

        ExtensionRegistry registry = ExtensionRegistry.of(hostConfigExt, new LocalAuthExtension());
        registry.enable("host-local-config");
        registry.enable(LocalAuthExtension.EXTENSION_ID);

        IdentityProvider provider = registry.service(HarnessAuthServiceKeys.IDENTITY_PROVIDER);
        AuthSession session = provider.authenticate(AuthCredentials.local());
        AuthPrincipal verified = provider.verifyToken(session.getAccessToken());
        Assert.assertEquals("host-local-tenant", verified.getTenantId());
        Assert.assertEquals("host-owner", verified.getPrincipalId());
        registry.disable(LocalAuthExtension.EXTENSION_ID);
    }
}

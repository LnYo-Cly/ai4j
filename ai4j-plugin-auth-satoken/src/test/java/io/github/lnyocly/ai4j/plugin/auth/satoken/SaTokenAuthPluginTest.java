package io.github.lnyocly.ai4j.plugin.auth.satoken;

import io.github.lnyocly.ai4j.extension.DiscoveredExtension;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationDecision;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthServiceKeys;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import org.junit.Assert;
import org.junit.Test;

import java.util.UUID;

public class SaTokenAuthPluginTest {

    @Test
    public void multiTenantLoginDeviceKickoutAndNodeTokenRevocation() {
        InMemorySaTokenAccountStore accounts = new InMemorySaTokenAccountStore();
        accounts.registerAccount("alice", "pass-alpha-1", AuthPrincipal.builder()
                .principalId("u-alice")
                .tenantId("tenant-a")
                .displayName("Alice A")
                .departmentId("dept-eng")
                .departmentPath("/dept-eng")
                .role(TenantRole.TENANT_ADMIN)
                .build());
        // Same username in another tenant must be isolated
        accounts.registerAccount("alice", "pass-beta-2", AuthPrincipal.builder()
                .principalId("u-alice")
                .tenantId("tenant-b")
                .displayName("Alice B")
                .departmentId("dept-sales")
                .departmentPath("/dept-sales")
                .role(TenantRole.MEMBER)
                .build());

        SaTokenAuthConfig config = SaTokenAuthConfig.builder()
                .loginType("ai4j-test-" + UUID.randomUUID().toString().substring(0, 8))
                .tokenTimeoutSeconds(3600L)
                .accountStore(accounts)
                .department(DepartmentInfo.builder().tenantId("tenant-a").departmentId("dept-eng").name("Engineering").build())
                .department(DepartmentInfo.builder().tenantId("tenant-b").departmentId("dept-sales").name("Sales").build())
                .build();

        try (SaTokenIdentityProvider provider = new SaTokenIdentityProvider(config)) {
            // Wrong password rejected
            try {
                provider.authenticate(AuthCredentials.password("tenant-a", "alice", "wrong-pass", "desktop"));
                Assert.fail("Expected AUTH_INVALID_CREDENTIALS");
            } catch (HarnessAuthorizationException ex) {
                Assert.assertEquals(HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS, ex.getErrorCode());
            }

            // Tenant A logs in on 2 devices; Tenant B logs in on desktop
            AuthSession aDesktop = provider.authenticate(AuthCredentials.password("tenant-a", "alice", "pass-alpha-1", "desktop"));
            AuthSession aTui = provider.authenticate(AuthCredentials.password("tenant-a", "alice", "pass-alpha-1", "tui"));
            AuthSession bDesktop = provider.authenticate(AuthCredentials.password("tenant-b", "alice", "pass-beta-2", "desktop"));

            Assert.assertNotEquals(aDesktop.getAccessToken(), aTui.getAccessToken());
            Assert.assertNotEquals(aDesktop.getAccessToken(), bDesktop.getAccessToken());

            AuthPrincipal verifiedA = provider.verifyToken(aDesktop.getAccessToken());
            AuthPrincipal verifiedB = provider.verifyToken(bDesktop.getAccessToken());
            Assert.assertEquals("tenant-a", verifiedA.getTenantId());
            Assert.assertEquals("Alice A", verifiedA.getDisplayName());
            Assert.assertEquals("tenant-b", verifiedB.getTenantId());
            Assert.assertEquals("Alice B", verifiedB.getDisplayName());

            // Kickout ONLY tui device in tenant-a -> aTui revoked, aDesktop & bDesktop unaffected!
            provider.revokeSubjectSessions("tenant-a", "u-alice", "tui");
            assertRevoked(provider, aTui.getAccessToken());
            Assert.assertEquals("tenant-a", provider.verifyToken(aDesktop.getAccessToken()).getTenantId());
            Assert.assertEquals("tenant-b", provider.verifyToken(bDesktop.getAccessToken()).getTenantId());

            // Kickout all devices for tenant-a u-alice -> aDesktop revoked, tenant-b unaffected!
            provider.revokeSubjectSessions("tenant-a", "u-alice", null);
            assertRevoked(provider, aDesktop.getAccessToken());
            Assert.assertEquals("tenant-b", provider.verifyToken(bDesktop.getAccessToken()).getTenantId());

            // Single-token logout for tenant-b
            provider.revokeToken(bDesktop.getAccessToken());
            assertRevoked(provider, bDesktop.getAccessToken());

            // Worker node token issuance + immediate revocation + kernel iron law verification
            AuthSession nodeSession = provider.issueNodeToken("tenant-a", "edge-1", 1800L);
            AuthPrincipal nodePrincipal = provider.verifyToken(nodeSession.getAccessToken());
            Assert.assertTrue(nodePrincipal.isWorkerNode());
            Assert.assertEquals("edge-1", nodePrincipal.getNodeId());
            Assert.assertEquals("tenant-a", nodePrincipal.getTenantId());

            AuthorizationDecision workerRevokeAttempt = KernelGovernanceGuard.checkInvariants(
                    AuthorizationRequest.builder()
                            .principal(nodePrincipal)
                            .targetTenantId("tenant-a")
                            .action(AuthAction.UNREGISTER_NODE)
                            .targetNodeId("edge-2")
                            .build());
            Assert.assertNotNull(workerRevokeAttempt);
            Assert.assertFalse(workerRevokeAttempt.isAllowed());
            Assert.assertEquals(HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                    workerRevokeAttempt.getErrorCode());

            provider.revokeNodeToken("tenant-a", "edge-1");
            assertRevoked(provider, nodeSession.getAccessToken());

            // Directory adapter enforces tenant isolation
            SaTokenDirectoryResolver directory = new SaTokenDirectoryResolver(accounts);
            for (DepartmentInfo dept : config.getDepartments()) {
                directory.registerDepartment(dept);
            }
            Assert.assertEquals(1, directory.listDepartments("tenant-a").size());
            Assert.assertEquals("dept-eng", directory.listDepartments("tenant-a").get(0).getDepartmentId());
            Assert.assertEquals(1, directory.listDepartmentMembers("tenant-a", "dept-eng").size());
            Assert.assertTrue(directory.listDepartmentMembers("tenant-a", "dept-sales").isEmpty());
        }
    }

    @Test
    public void serviceLoaderDiscoversSaTokenPluginAndRespectsExplicitEnableGate() {
        ExtensionRegistry registry = ExtensionRegistry.discover();
        DiscoveredExtension found = null;
        for (DiscoveredExtension ext : registry.list()) {
            if (SaTokenAuthExtension.EXTENSION_ID.equals(ext.getManifest().getId())) {
                found = ext;
                break;
            }
        }
        Assert.assertNotNull("auth-satoken must be discovered via ServiceLoader", found);
        Assert.assertFalse(found.isEnabled());
        Assert.assertTrue(found.getManifest().hasCapability(ExtensionCapability.AUTH));
        Assert.assertTrue(found.getManifest().hasCapability(ExtensionCapability.DIRECTORY));
        Assert.assertFalse(registry.findService(HarnessAuthServiceKeys.IDENTITY_PROVIDER).isPresent());

        registry.enable(SaTokenAuthExtension.EXTENSION_ID);
        IdentityProvider provider = registry.service(HarnessAuthServiceKeys.IDENTITY_PROVIDER);
        DirectoryResolver directory = registry.service(HarnessAuthServiceKeys.DIRECTORY_RESOLVER);
        AuthCapabilityManifest manifest = registry.service(HarnessAuthServiceKeys.CAPABILITY_MANIFEST);

        Assert.assertEquals(SaTokenIdentityProvider.PROVIDER_ID, provider.providerId());
        Assert.assertEquals(SaTokenDirectoryResolver.RESOLVER_ID, directory.resolverId());
        Assert.assertEquals(AuthCapabilityManifest.AuthMode.PASSWORD_TOKEN, manifest.getAuthMode());
        Assert.assertTrue(manifest.isMultiTenantSupported());

        registry.disable(SaTokenAuthExtension.EXTENSION_ID);
        Assert.assertFalse(registry.findService(HarnessAuthServiceKeys.IDENTITY_PROVIDER).isPresent());
    }

    private static void assertRevoked(IdentityProvider provider, String token) {
        try {
            provider.verifyToken(token);
            Assert.fail("Expected AUTH_TOKEN_REVOKED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_TOKEN_REVOKED, ex.getErrorCode());
        }
    }
}

package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.extension.ServiceKey;

/**
 * Shared {@link ServiceKey} definitions used by auth plugins to register and discover
 * {@link IdentityProvider}, {@link DirectoryResolver}, {@link HarnessAuthorizer}, and
 * {@link AuthCapabilityManifest} via {@code ai4j-extension-api}.
 */
public final class HarnessAuthServiceKeys {

    public static final ServiceKey<IdentityProvider> IDENTITY_PROVIDER =
            ServiceKey.of("harness.auth.identityProvider", IdentityProvider.class);

    public static final ServiceKey<DirectoryResolver> DIRECTORY_RESOLVER =
            ServiceKey.of("harness.auth.directoryResolver", DirectoryResolver.class);

    public static final ServiceKey<HarnessAuthorizer> AUTHORIZER =
            ServiceKey.of("harness.auth.authorizer", HarnessAuthorizer.class);

    public static final ServiceKey<AuthCapabilityManifest> CAPABILITY_MANIFEST =
            ServiceKey.of("harness.auth.capabilityManifest", AuthCapabilityManifest.class);

    private HarnessAuthServiceKeys() {
    }
}

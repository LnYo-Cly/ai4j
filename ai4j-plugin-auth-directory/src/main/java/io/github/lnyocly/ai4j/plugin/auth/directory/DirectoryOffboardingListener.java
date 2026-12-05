package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;

/**
 * Callback invoked whenever a directory sync detects that a previously active tenant member
 * has left the organization or exited the application's visible scope.
 */
public interface DirectoryOffboardingListener {

    /**
     * Called after {@code disabledMember} has been soft-marked {@link DirectoryMemberStatus#DISABLED}
     * in the local mirror cache.
     */
    void onMemberOffboarded(String tenantId, DirectoryMemberRecord disabledMember);

    /**
     * Bridges offboarding events directly to {@link IdentityProvider#revokeSubjectSessions(String, String, String)}
     * so all active sessions across all devices for the offboarded principal are immediately revoked.
     */
    static DirectoryOffboardingListener forIdentityProvider(final IdentityProvider identityProvider) {
        if (identityProvider == null) {
            throw new IllegalArgumentException("identityProvider is required");
        }
        return new DirectoryOffboardingListener() {
            @Override
            public void onMemberOffboarded(String tenantId, DirectoryMemberRecord disabledMember) {
                if (disabledMember != null) {
                    identityProvider.revokeSubjectSessions(tenantId, disabledMember.getPrincipalId(), null);
                }
            }
        };
    }
}

package io.github.lnyocly.ai4j.plugin.auth.satoken;

import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;

import java.util.List;
import java.util.Optional;

/**
 * Pluggable tenant-scoped account credential store used by {@link SaTokenIdentityProvider}
 * and {@link SaTokenDirectoryResolver}.
 */
public interface SaTokenAccountStore {

    /**
     * Verifies username and password within {@code tenantId} and returns the authenticated
     * {@link AuthPrincipal}, or {@link Optional#empty()} when credentials do not match.
     */
    Optional<AuthPrincipal> verifyPassword(String tenantId, String username, String password);

    /** Looks up a principal by id within {@code tenantId}. */
    Optional<AuthPrincipal> findPrincipal(String tenantId, String principalId);

    /** Lists principals belonging to {@code departmentId} within {@code tenantId}. */
    List<AuthPrincipal> listPrincipalsByDepartment(String tenantId, String departmentId);
}

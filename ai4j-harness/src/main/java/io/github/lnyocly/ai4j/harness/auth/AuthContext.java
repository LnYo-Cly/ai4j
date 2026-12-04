package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.TenantContext;

/**
 * Thread-scoped authenticated principal carrier synchronized with {@link TenantContext}.
 *
 * <p>Opening an {@link AuthContext} scope atomically binds both the {@link AuthPrincipal}
 * and its normalized {@code tenantId} in {@link TenantContext}, and restores both on close.</p>
 */
public final class AuthContext {

    private static final ThreadLocal<AuthPrincipal> CURRENT = new ThreadLocal<AuthPrincipal>();

    private AuthContext() {
    }

    /** Returns the currently bound {@link AuthPrincipal}, or {@code null} if unauthenticated. */
    public static AuthPrincipal currentPrincipal() {
        return CURRENT.get();
    }

    /**
     * Returns the currently bound {@link AuthPrincipal}, failing closed with
     * {@link HarnessAuthorizationException} ({@code AUTH_UNAUTHENTICATED}) when absent.
     */
    public static AuthPrincipal requirePrincipal() {
        AuthPrincipal principal = CURRENT.get();
        if (principal == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "authenticated principal is required in AuthContext");
        }
        return principal;
    }

    /**
     * Binds {@code principal} and its {@code tenantId} onto the current thread until closed.
     */
    public static Scope open(AuthPrincipal principal) {
        if (principal == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "principal must not be null when opening AuthContext");
        }
        AuthPrincipal previous = CURRENT.get();
        TenantContext.Scope tenantScope = TenantContext.open(principal.getTenantId());
        CURRENT.set(principal);
        return new Scope(previous, tenantScope);
    }

    /** Executes {@code action} with {@code principal} and its tenant bound on the current thread. */
    public static <T> T callAs(AuthPrincipal principal, AuthCallable<T> action) {
        if (action == null) {
            throw new IllegalArgumentException("action must not be null");
        }
        try (Scope ignored = open(principal)) {
            return action.run();
        }
    }

    /** Executes {@code action} with {@code principal} and its tenant bound on the current thread. */
    public static void runAs(AuthPrincipal principal, Runnable action) {
        if (action == null) {
            throw new IllegalArgumentException("action must not be null");
        }
        try (Scope ignored = open(principal)) {
            action.run();
        }
    }

    /** Clears only the principal thread-local binding. */
    public static void clear() {
        CURRENT.remove();
    }

    /** Auto-restoring handle for {@link AuthContext} and its paired {@link TenantContext}. */
    public static final class Scope implements AutoCloseable {

        private final AuthPrincipal previous;
        private final TenantContext.Scope tenantScope;
        private boolean closed;

        private Scope(AuthPrincipal previous, TenantContext.Scope tenantScope) {
            this.previous = previous;
            this.tenantScope = tenantScope;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                if (previous == null) {
                    CURRENT.remove();
                } else {
                    CURRENT.set(previous);
                }
            } finally {
                tenantScope.close();
            }
        }
    }

    /** Java 8 typed callback executed inside an {@link AuthContext}. */
    public interface AuthCallable<T> {
        T run();
    }
}

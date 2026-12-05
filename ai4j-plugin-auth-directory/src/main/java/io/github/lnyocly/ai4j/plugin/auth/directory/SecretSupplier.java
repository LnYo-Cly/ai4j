package io.github.lnyocly.ai4j.plugin.auth.directory;

/**
 * Lazy supplier of a tenant's enterprise directory application secret.
 *
 * <p>Implementations must never expose secret material via {@link Object#toString()}.</p>
 */
public interface SecretSupplier {

    /** Resolves the current secret value for a tenant directory application. */
    String resolveSecret();

    /** Creates a supplier backed by an environment variable lookup. */
    static SecretSupplier fromEnv(final String envVarName) {
        if (envVarName == null || envVarName.trim().isEmpty()) {
            throw new IllegalArgumentException("envVarName must not be blank");
        }
        final String key = envVarName.trim();
        return new SecretSupplier() {
            @Override
            public String resolveSecret() {
                return System.getenv(key);
            }

            @Override
            public String toString() {
                return "SecretSupplier{env='" + key + "'}";
            }
        };
    }

    /** Creates a supplier holding an in-memory value (primarily for tests or KMS-injected configs). */
    static SecretSupplier ofValue(final String secretValue) {
        if (secretValue == null || secretValue.trim().isEmpty()) {
            throw new IllegalArgumentException("secretValue must not be blank");
        }
        return new SecretSupplier() {
            @Override
            public String resolveSecret() {
                return secretValue;
            }

            @Override
            public String toString() {
                return "SecretSupplier{redacted}";
            }
        };
    }
}

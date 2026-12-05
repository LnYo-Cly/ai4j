package io.github.lnyocly.ai4j.harness.decisions;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Default thread-safe credential resolver & in-memory secret store supporting
 * {@code env:<VAR_NAME>} and {@code credential:v1:<id>} references.
 *
 * <p>Fail-closed: unrecognized or raw secret strings return {@code null} instead
 * of being treated as plaintext credentials.</p>
 */
public class InMemoryDecisionsCredentialStore implements DecisionsCredentialStore {

    public static final String ENV_PREFIX = "env:";
    public static final String CREDENTIAL_V1_PREFIX = "credential:v1:";

    private final ConcurrentMap<String, String> secrets = new ConcurrentHashMap<String, String>();
    private final EnvLookup envLookup;

    public InMemoryDecisionsCredentialStore() {
        this(new EnvLookup() {
            @Override
            public String get(String name) {
                return System.getenv(name);
            }
        });
    }

    public InMemoryDecisionsCredentialStore(final Map<String, String> envOverrides) {
        this(new EnvLookup() {
            @Override
            public String get(String name) {
                return envOverrides == null ? null : envOverrides.get(name);
            }
        });
    }

    public InMemoryDecisionsCredentialStore(EnvLookup envLookup) {
        this.envLookup = envLookup == null ? new EnvLookup() {
            @Override
            public String get(String name) {
                return System.getenv(name);
            }
        } : envLookup;
    }

    @Override
    public String resolve(String credentialRef) {
        String ref = HarnessSupport.trimToNull(credentialRef);
        if (ref == null) {
            return null;
        }
        if (ref.startsWith(ENV_PREFIX)) {
            String envName = HarnessSupport.trimToNull(ref.substring(ENV_PREFIX.length()));
            if (envName == null) {
                return null;
            }
            return HarnessSupport.trimToNull(envLookup.get(envName));
        }
        if (ref.startsWith(CREDENTIAL_V1_PREFIX)) {
            return HarnessSupport.trimToNull(secrets.get(ref));
        }
        return null;
    }

    @Override
    public void store(String credentialRef, String secret) {
        String ref = HarnessSupport.requireText(credentialRef, "credentialRef");
        if (!ref.startsWith(CREDENTIAL_V1_PREFIX) || ref.length() <= CREDENTIAL_V1_PREFIX.length()) {
            throw new HarnessValidationException(
                    "credentialRef for stored secrets must start with '" + CREDENTIAL_V1_PREFIX + "'");
        }
        String cleanSecret = HarnessSupport.requireText(secret, "apiKey");
        secrets.put(ref, cleanSecret);
    }

    @Override
    public void delete(String credentialRef) {
        String ref = HarnessSupport.trimToNull(credentialRef);
        if (ref != null && ref.startsWith(CREDENTIAL_V1_PREFIX)) {
            secrets.remove(ref);
        }
    }

    public interface EnvLookup {
        String get(String name);
    }
}

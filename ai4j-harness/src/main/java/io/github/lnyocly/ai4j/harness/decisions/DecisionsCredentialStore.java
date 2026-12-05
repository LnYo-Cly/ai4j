package io.github.lnyocly.ai4j.harness.decisions;

/**
 * Writable credential store backing {@code credential:v1:<id>} references outside
 * the authoritative {@code HarnessState} ledger.
 */
public interface DecisionsCredentialStore extends DecisionsCredentialResolver {

    /**
     * Stores or overwrites the secret associated with a {@code credential:v1:<id>} reference.
     */
    void store(String credentialRef, String secret);

    /**
     * Removes the secret associated with {@code credentialRef}, if present.
     */
    void delete(String credentialRef);
}

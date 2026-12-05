package io.github.lnyocly.ai4j.harness.decisions;

/**
 * Resolves externalized credential references (such as {@code env:VAR_NAME} or
 * {@code credential:v1:<id>}) to runtime API secrets without ever persisting
 * plaintext secrets in {@code HarnessState} snapshots or audit events.
 */
public interface DecisionsCredentialResolver {

    /**
     * Resolves a credential reference to its runtime secret value, or {@code null}
     * if the reference is blank, unsupported, or unavailable.
     */
    String resolve(String credentialRef);
}

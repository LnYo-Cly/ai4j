package io.github.lnyocly.ai4j.harness.runtime;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Non-secret reference to hosting/provider credentials bound to a runtime instance.
 * <p>
 * Raw plaintext API keys or bearer tokens are never stored here; only opaque
 * references (env var name, secret store key, key alias, or credential reference ID).
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class HostingCredentialRef {

    private String credentialRefId;
    private String provider;
    private String alias;
    private String envVarName;
    private String secretStoreKey;
    private long expiresAtEpochMs;

    @Builder.Default
    private List<String> scopes = new ArrayList<String>();

    public HostingCredentialRef copy() {
        return HarnessJson.copy(this, HostingCredentialRef.class);
    }
}

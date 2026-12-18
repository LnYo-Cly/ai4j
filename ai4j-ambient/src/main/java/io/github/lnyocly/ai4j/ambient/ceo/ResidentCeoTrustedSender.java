package io.github.lnyocly.ai4j.ambient.ceo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Trusted sender entry in a project-scoped Resident CEO profile. */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ResidentCeoTrustedSender {

    private String actorId;
    private String displayName;
    @Builder.Default
    private ResidentCeoSenderTrust trustLevel = ResidentCeoSenderTrust.MANUAL;
}

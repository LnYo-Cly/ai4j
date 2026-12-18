package io.github.lnyocly.ai4j.ambient.ceo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/** Context supplied when evaluating a Resident CEO action against the authorization matrix. */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ResidentCeoActionContext {

    private String callerActorId;
    private String senderActorId;
    /** Owner person of the target lease; used to fail-closed foreign-owner steer attempts. */
    private String leaseOwnerPersonId;
    private boolean highConfidenceSurfaceOverlap;
    private String targetRef;
    private String summary;
    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();
}

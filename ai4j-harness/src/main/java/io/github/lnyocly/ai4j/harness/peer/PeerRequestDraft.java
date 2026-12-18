package io.github.lnyocly.ai4j.harness.peer;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Input for opening a structured {@code PeerRequest}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PeerRequestDraft {

    private String scopeKey;
    private PeerRequestKind kind;
    private String senderActorId;
    private String senderProjectId;
    private String senderPersonId;
    private String recipientActorId;
    private String recipientProjectId;
    private String recipientPersonId;
    private String title;
    private String body;
    private String requestedAction;
    private String idempotencyKey;
    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();
}

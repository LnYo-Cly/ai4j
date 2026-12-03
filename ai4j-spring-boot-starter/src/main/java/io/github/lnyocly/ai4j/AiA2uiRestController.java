package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionRegistry;
import io.github.lnyocly.ai4j.web.a2ui.A2uiInboundHandler;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Opt-in Boot 2/3/4-compatible A2UI 1.0 inbound HTTP endpoint enabled strictly when
 * {@code ai.a2ui.web.enabled=true} (zero {@code javax.servlet}/{@code jakarta.servlet} refs).
 *
 * <p>Caller identity for {@code callAgentFunction} allowlist checks (D2) is bound server-side
 * (never trusted from an unauthenticated client HTTP header).</p>
 */
@RestController
@ConditionalOnProperty(prefix = "ai.a2ui.web", name = "enabled", havingValue = "true")
@RequestMapping("${ai.a2ui.web.base-path:/ai/a2ui}")
public class AiA2uiRestController {

    private final A2uiInboundHandler inboundHandler;
    private final String serverBoundCallerId;

    @Autowired
    public AiA2uiRestController(A2uiInboundHandler inboundHandler) {
        this(inboundHandler, A2uiFunctionRegistry.CALLER_RENDERER);
    }

    public AiA2uiRestController(A2uiInboundHandler inboundHandler, String serverBoundCallerId) {
        this.inboundHandler = inboundHandler;
        this.serverBoundCallerId = (serverBoundCallerId == null || serverBoundCallerId.trim().isEmpty())
                ? A2uiFunctionRegistry.CALLER_RENDERER
                : serverBoundCallerId.trim();
    }

    @PostMapping(
            value = "/events",
            consumes = {
                    MediaType.APPLICATION_JSON_VALUE,
                    A2uiVersion.MIME_TYPE,
                    A2uiVersion.LEGACY_MIME_TYPE
            },
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<A2uiInboundHandler.InboundResponse> handleEvent(
            @RequestHeader(value = "X-A2UI-Session-Id", required = false, defaultValue = "default") String sessionId,
            @RequestBody String body) {
        A2uiInboundHandler.InboundResponse response = inboundHandler.handleJson(sessionId, serverBoundCallerId, body);
        return ResponseEntity.status(response.getHttpStatus()).body(response);
    }
}

package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionRegistry;
import io.github.lnyocly.ai4j.web.a2ui.A2uiInboundHandler;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Opt-in Boot 2/3/4-compatible A2UI 1.0 inbound HTTP endpoint enabled when
 * {@code ai.a2ui.web.enabled=true} (zero {@code javax.servlet}/{@code jakarta.servlet} refs).
 */
@RestController
@RequestMapping("${ai.a2ui.web.base-path:/ai/a2ui}")
public class AiA2uiRestController {

    private final A2uiInboundHandler inboundHandler;

    public AiA2uiRestController(A2uiInboundHandler inboundHandler) {
        this.inboundHandler = inboundHandler;
    }

    @PostMapping(value = "/events", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<A2uiInboundHandler.InboundResponse> handleEvent(
            @RequestHeader(value = "X-A2UI-Session-Id", required = false, defaultValue = "default") String sessionId,
            @RequestHeader(value = "X-A2UI-Caller", required = false, defaultValue = A2uiFunctionRegistry.CALLER_RENDERER) String callerId,
            @RequestBody String body) {
        A2uiInboundHandler.InboundResponse response = inboundHandler.handleJson(sessionId, callerId, body);
        return ResponseEntity.status(response.getHttpStatus()).body(response);
    }
}

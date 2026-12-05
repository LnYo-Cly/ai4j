package io.github.lnyocly.ai4j.harness.hub;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Scenario 4 opt-in public read-only progress board controller ({@code GET /api/public/harness/board}).
 *
 * <p>Strictly read-only and disabled by default ({@code ai4j.harness.hub.public-board.enabled=false}),
 * returning HTTP 404 when disabled. Never accepts caller-supplied tenant overrides or writes.</p>
 */
@RestController
public class HarnessPublicBoardController {

    private final HarnessPublicBoardService boardService;

    public HarnessPublicBoardController(HarnessPublicBoardService boardService) {
        this.boardService = boardService;
    }

    @GetMapping("/api/public/harness/board")
    public ResponseEntity<Map<String, Object>> getPublicBoard() {
        if (!boardService.isEnabled()) {
            Map<String, Object> notFound = new LinkedHashMap<String, Object>();
            notFound.put("enabled", Boolean.FALSE);
            notFound.put("errorCode", "PUBLIC_BOARD_DISABLED");
            notFound.put("message", "Public read-only harness board is disabled");
            // Use status(int) for Spring 5/6/7 binary compatibility.
            return ResponseEntity.status(404)
                    .cacheControl(CacheControl.noStore())
                    .body(notFound);
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(boardService.buildBoardSnapshot());
    }
}

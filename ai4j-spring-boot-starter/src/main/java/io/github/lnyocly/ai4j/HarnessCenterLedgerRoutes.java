package io.github.lnyocly.ai4j;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.Map;

/** Shared ledger endpoints exposed by the existing Center controller. */
public abstract class HarnessCenterLedgerRoutes {
    final HarnessCenterSupport support;
    private final HarnessCenterLedgerHandler ledgerHandler;
    private final HarnessCenterEvidenceHandler evidenceHandler;

    HarnessCenterLedgerRoutes(HarnessCenterSupport support) {
        this.support = support;
        this.ledgerHandler = new HarnessCenterLedgerHandler(support);
        this.evidenceHandler = new HarnessCenterEvidenceHandler(support);
    }

    // ---- Shared Knowledge Ledger: Escalations, Facts, Decisions, Evidence & ReadSet ----

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/escalations")
    public ResponseEntity<Map<String, Object>> createEscalation(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.createEscalation(headers, body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/escalations")
    public Map<String, Object> listEscalations(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query) {
        return ledgerHandler.listEscalations(headers, query);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/escalations/{escalationId}")
    public Map<String, Object> getEscalation(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query, @PathVariable("escalationId") String escalationId) {
        return ledgerHandler.getEscalation(headers, query, escalationId);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/evidence")
    public ResponseEntity<Map<String, Object>> createEvidence(@RequestHeader HttpHeaders headers,
                                                               @RequestBody(required = false) Map<String, Object> body) {
        return evidenceHandler.create(headers, body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/evidence")
    public Map<String, Object> listEvidence(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query) {
        return evidenceHandler.list(headers, query, null);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/tasks/{taskId}/evidence")
    public Map<String, Object> listTaskEvidence(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query,
                                                @PathVariable("taskId") String taskId) {
        return evidenceHandler.list(headers, query, taskId);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/facts")
    public ResponseEntity<Map<String, Object>> createFact(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.createFact(headers, body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/facts")
    public Map<String, Object> listFacts(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query) {
        return ledgerHandler.listFacts(headers, query);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/facts/{factId}")
    public Map<String, Object> getFact(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query, @PathVariable("factId") String factId) {
        return ledgerHandler.getFact(headers, query, factId);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/facts/{factId}/invalidate")
    public ResponseEntity<Map<String, Object>> invalidateFact(@RequestHeader HttpHeaders headers, @PathVariable("factId") String factId, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.invalidateFact(headers, factId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/decisions")
    public ResponseEntity<Map<String, Object>> createDecision(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.createDecision(headers, body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/decisions")
    public Map<String, Object> listDecisions(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query) {
        return ledgerHandler.listDecisions(headers, query);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/decisions/{decisionId}")
    public Map<String, Object> getDecision(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query, @PathVariable("decisionId") String decisionId) {
        return ledgerHandler.getDecision(headers, query, decisionId);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/decisions/{decisionId}/resolve")
    public ResponseEntity<Map<String, Object>> resolveDecision(@RequestHeader HttpHeaders headers, @PathVariable("decisionId") String decisionId, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.resolveDecision(headers, decisionId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/executions/{executionId}/read-set")
    public ResponseEntity<Map<String, Object>> recordExecutionReadSet(@RequestHeader HttpHeaders headers, @PathVariable("executionId") String executionId, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.recordReadSet(headers, executionId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/read-set")
    public ResponseEntity<Map<String, Object>> recordReadSet(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.recordReadSet(headers, null, body);
    }

    @GetMapping("${ai4j.harness.web.base-path:/api/harness}/executions/{executionId}/read-set")
    public Map<String, Object> listReadSet(@RequestHeader HttpHeaders headers, @RequestParam Map<String, String> query, @PathVariable("executionId") String executionId) {
        return ledgerHandler.listReadSet(headers, query, executionId);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/executions/{executionId}/read-set/reconfirm")
    public ResponseEntity<Map<String, Object>> reconfirmExecutionReadSet(@RequestHeader HttpHeaders headers, @PathVariable("executionId") String executionId, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.reconfirmReadSet(headers, executionId, body);
    }

    @PostMapping("${ai4j.harness.web.base-path:/api/harness}/read-set/reconfirm")
    public ResponseEntity<Map<String, Object>> reconfirmReadSet(@RequestHeader HttpHeaders headers, @RequestBody(required = false) Map<String, Object> body) {
        return ledgerHandler.reconfirmReadSet(headers, null, body);
    }
}

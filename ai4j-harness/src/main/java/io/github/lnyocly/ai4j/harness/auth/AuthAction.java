package io.github.lnyocly.ai4j.harness.auth;

/**
 * Canonical authorization actions evaluated across Harness ledger, governance,
 * fleet node lifecycle, and tenant administration boundaries.
 */
public enum AuthAction {

    // Read-only visibility
    READ_LEDGER(false, false, false, false, true),
    READ_DIRECTORY(false, false, false, false, false),
    READ_NODES(false, false, false, false, true),

    // Task / work / execution operations
    CREATE_WORK(false, false, false, false, false),
    CREATE_TASK(false, false, false, false, false),
    UPDATE_TASK(false, false, false, false, false),
    SUBMIT_TASK(false, false, false, false, true),
    CLAIM_EXECUTION(false, false, false, false, true),
    REPORT_EXECUTION_OUTCOME(false, false, false, false, true),
    STEER_EXECUTION(false, false, false, false, false),

    // Knowledge and governance operations
    RECORD_FACT(false, false, false, false, true),
    PROPOSE_DECISION(false, false, false, false, true),
    RESOLVE_DECISION(true, false, false, false, false),
    RAISE_ESCALATION(false, false, false, false, true),
    RESOLVE_ESCALATION(true, false, false, false, false),
    REVIEW_SUBMISSION(false, true, false, false, true),
    GRANT_REVIEW_CONSENT(true, false, false, false, false),
    COMPLETE_TASK(true, false, false, false, false),

    // Fleet node lifecycle & onboarding operations
    ISSUE_NODE_INVITE(false, false, true, false, false),
    APPROVE_NODE(false, false, true, false, false),
    DRAIN_NODE(false, false, true, false, false),
    REVOKE_NODE(false, false, true, false, false),
    UNREGISTER_NODE(false, false, true, false, false),

    // Tenant administration
    MANAGE_TENANT_ROLES(false, false, false, true, false),
    MANAGE_AUTH_CONFIG(false, false, false, true, false),

    // Watermark knowledge distillation & cold archival (TENANT_ADMIN / WORK_OWNER only)
    DISTILL_KNOWLEDGE(true, false, false, false, false),
    ARCHIVE_LEDGER(true, false, false, false, false),
    RESTORE_ARCHIVE(true, false, false, false, false),
    READ_ARCHIVES(true, false, false, false, false),

    // Same-center PeerInbox collaboration (workers may only report/escalate; no direct Worker chat)
    READ_PEER_INBOX(false, false, false, false, true),
    SEND_PEER_MESSAGE(false, false, false, false, false),
    ACK_PEER_MESSAGE(false, false, false, false, true),

    // Cross-tenant allowlisted A2A bridge (TENANT_ADMIN / WORK_OWNER only)
    BRIDGE_CROSS_TENANT_A2A(true, false, false, false, false);

    private final boolean highRiskGovernance;
    private final boolean selfReviewSensitive;
    private final boolean nodeManagement;
    private final boolean tenantAdmin;
    private final boolean workerNodeAllowed;

    AuthAction(boolean highRiskGovernance,
               boolean selfReviewSensitive,
               boolean nodeManagement,
               boolean tenantAdmin,
               boolean workerNodeAllowed) {
        this.highRiskGovernance = highRiskGovernance;
        this.selfReviewSensitive = selfReviewSensitive;
        this.nodeManagement = nodeManagement;
        this.tenantAdmin = tenantAdmin;
        this.workerNodeAllowed = workerNodeAllowed;
    }

    /** True for decision resolution, escalation resolution, consent, or task completion. */
    public boolean isHighRiskGovernance() {
        return highRiskGovernance;
    }

    /** True for actions subject to the kernel no-self-review / no-self-approval invariant. */
    public boolean isSelfReviewSensitive() {
        return selfReviewSensitive;
    }

    /** True for fleet node invite/approval/drain/revoke/unregister management actions. */
    public boolean isNodeManagement() {
        return nodeManagement;
    }

    /** True for tenant role or auth configuration administration actions. */
    public boolean isTenantAdmin() {
        return tenantAdmin;
    }

    /** True when the action is inside the minimal execution subset permitted for a WORKER_NODE. */
    public boolean isWorkerNodeAllowed() {
        return workerNodeAllowed;
    }
}

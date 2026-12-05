package io.github.lnyocly.ai4j.harness.fleet;

/**
 * Result of approving a {@link FleetNodeStatus#PENDING_APPROVAL} node into {@link FleetNodeStatus#ACTIVE}.
 * Only {@code credentialTokenHash} is persisted; the raw {@code credentialToken} is returned once
 * and omitted from {@link #toString()}.
 */
public final class NodeApprovalResult {

    private final FleetNodeRecord node;
    private final String credentialToken;
    private final String credentialTokenHash;
    private final String approvedBy;
    private final long approvedAtEpochMs;

    public NodeApprovalResult(FleetNodeRecord node,
                              String credentialToken,
                              String credentialTokenHash,
                              String approvedBy,
                              long approvedAtEpochMs) {
        this.node = node == null ? null : node.copy();
        this.credentialToken = credentialToken;
        this.credentialTokenHash = credentialTokenHash;
        this.approvedBy = approvedBy;
        this.approvedAtEpochMs = approvedAtEpochMs;
    }

    public FleetNodeRecord getNode() {
        return node == null ? null : node.copy();
    }

    public String getCredentialToken() {
        return credentialToken;
    }

    public String getCredentialTokenHash() {
        return credentialTokenHash;
    }

    public String getApprovedBy() {
        return approvedBy;
    }

    public long getApprovedAtEpochMs() {
        return approvedAtEpochMs;
    }

    @Override
    public String toString() {
        return "NodeApprovalResult{nodeId='" + (node == null ? null : node.getNodeId())
                + "', approvedBy='" + approvedBy + "', approvedAtEpochMs=" + approvedAtEpochMs + "}";
    }
}

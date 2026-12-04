package io.github.lnyocly.ai4j.harness.fleet;

/**
 * One-time invitation issuance result. Only {@code inviteCodeHash} is persisted;
 * the raw {@code inviteCode} is returned once to the issuing administrator and omitted from {@link #toString()}.
 */
public final class NodeInviteIssueResult {

    private final String nodeId;
    private final String inviteCode;
    private final String inviteCodeHash;
    private final long expiresAtEpochMs;
    private final String issuedBy;
    private final FleetNodeRecord node;

    public NodeInviteIssueResult(String nodeId,
                                 String inviteCode,
                                 String inviteCodeHash,
                                 long expiresAtEpochMs,
                                 String issuedBy,
                                 FleetNodeRecord node) {
        this.nodeId = nodeId;
        this.inviteCode = inviteCode;
        this.inviteCodeHash = inviteCodeHash;
        this.expiresAtEpochMs = expiresAtEpochMs;
        this.issuedBy = issuedBy;
        this.node = node == null ? null : node.copy();
    }

    public String getNodeId() {
        return nodeId;
    }

    public String getInviteCode() {
        return inviteCode;
    }

    public String getInviteCodeHash() {
        return inviteCodeHash;
    }

    public long getExpiresAtEpochMs() {
        return expiresAtEpochMs;
    }

    public String getIssuedBy() {
        return issuedBy;
    }

    public FleetNodeRecord getNode() {
        return node == null ? null : node.copy();
    }

    @Override
    public String toString() {
        return "NodeInviteIssueResult{nodeId='" + nodeId + "', expiresAtEpochMs=" + expiresAtEpochMs
                + ", issuedBy='" + issuedBy + "'}";
    }
}

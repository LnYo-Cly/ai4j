package io.github.lnyocly.ai4j.harness.fleet;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Edge device enrollment request presenting a one-time invitation code to enter
 * {@link FleetNodeStatus#PENDING_APPROVAL}.
 */
public final class NodeEnrollmentRequest {

    private final String inviteCode;
    private final String nodeId;
    private final String displayName;
    private final FleetTopology topology;
    private final String protocolVersion;
    private final int maxConcurrentExecutions;
    private final List<String> tags;
    private final List<String> allowedAgents;
    private final List<String> allowedScopeKeys;

    private NodeEnrollmentRequest(Builder builder) {
        this.inviteCode = builder.inviteCode;
        this.nodeId = builder.nodeId;
        this.displayName = builder.displayName;
        this.topology = builder.topology == null ? FleetTopology.FLEET_EDGE : builder.topology;
        this.protocolVersion = builder.protocolVersion;
        this.maxConcurrentExecutions = builder.maxConcurrentExecutions > 0 ? builder.maxConcurrentExecutions : 4;
        this.tags = Collections.unmodifiableList(new ArrayList<String>(builder.tags));
        this.allowedAgents = Collections.unmodifiableList(new ArrayList<String>(builder.allowedAgents));
        this.allowedScopeKeys = Collections.unmodifiableList(new ArrayList<String>(builder.allowedScopeKeys));
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getInviteCode() {
        return inviteCode;
    }

    public String getNodeId() {
        return nodeId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public FleetTopology getTopology() {
        return topology;
    }

    public String getProtocolVersion() {
        return protocolVersion;
    }

    public int getMaxConcurrentExecutions() {
        return maxConcurrentExecutions;
    }

    public List<String> getTags() {
        return tags;
    }

    public List<String> getAllowedAgents() {
        return allowedAgents;
    }

    public List<String> getAllowedScopeKeys() {
        return allowedScopeKeys;
    }

    @Override
    public String toString() {
        return "NodeEnrollmentRequest{nodeId='" + nodeId + "', topology=" + topology
                + ", protocolVersion='" + protocolVersion + "', hasInviteCode="
                + (inviteCode != null && !inviteCode.trim().isEmpty()) + "}";
    }

    public static final class Builder {
        private String inviteCode;
        private String nodeId;
        private String displayName;
        private FleetTopology topology = FleetTopology.FLEET_EDGE;
        private String protocolVersion;
        private int maxConcurrentExecutions = 4;
        private final List<String> tags = new ArrayList<String>();
        private final List<String> allowedAgents = new ArrayList<String>();
        private final List<String> allowedScopeKeys = new ArrayList<String>();

        private Builder() {
        }

        public Builder inviteCode(String inviteCode) {
            this.inviteCode = inviteCode;
            return this;
        }

        public Builder nodeId(String nodeId) {
            this.nodeId = nodeId;
            return this;
        }

        public Builder displayName(String displayName) {
            this.displayName = displayName;
            return this;
        }

        public Builder topology(FleetTopology topology) {
            this.topology = topology;
            return this;
        }

        public Builder protocolVersion(String protocolVersion) {
            this.protocolVersion = protocolVersion;
            return this;
        }

        public Builder maxConcurrentExecutions(int maxConcurrentExecutions) {
            this.maxConcurrentExecutions = maxConcurrentExecutions;
            return this;
        }

        public Builder tags(Collection<String> tags) {
            this.tags.clear();
            if (tags != null) {
                this.tags.addAll(tags);
            }
            return this;
        }

        public Builder allowedAgents(Collection<String> allowedAgents) {
            this.allowedAgents.clear();
            if (allowedAgents != null) {
                this.allowedAgents.addAll(allowedAgents);
            }
            return this;
        }

        public Builder allowedScopeKeys(Collection<String> allowedScopeKeys) {
            this.allowedScopeKeys.clear();
            if (allowedScopeKeys != null) {
                this.allowedScopeKeys.addAll(allowedScopeKeys);
            }
            return this;
        }

        public NodeEnrollmentRequest build() {
            return new NodeEnrollmentRequest(this);
        }
    }
}

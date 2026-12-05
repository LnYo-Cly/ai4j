package io.github.lnyocly.ai4j.plugin.easytier;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Structured peer topology record parsed from {@code easytier-cli -o json peer}.
 */
public final class EasyTierPeerInfo {

    private final String peerId;
    private final String hostname;
    private final String ipv4;
    private final String cost;
    private final Double latencyMs;
    private final Double lossRate;
    private final Long rxBytes;
    private final Long txBytes;
    private final String tunnelProto;
    private final String natType;
    private final String version;
    private final boolean local;

    private EasyTierPeerInfo(Builder builder) {
        this.peerId = builder.peerId;
        this.hostname = builder.hostname;
        this.ipv4 = builder.ipv4;
        this.cost = builder.cost;
        this.latencyMs = builder.latencyMs;
        this.lossRate = builder.lossRate;
        this.rxBytes = builder.rxBytes;
        this.txBytes = builder.txBytes;
        this.tunnelProto = builder.tunnelProto;
        this.natType = builder.natType;
        this.version = builder.version;
        this.local = builder.local;
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getPeerId() {
        return peerId;
    }

    public String getHostname() {
        return hostname;
    }

    public String getIpv4() {
        return ipv4;
    }

    public String getCost() {
        return cost;
    }

    public Double getLatencyMs() {
        return latencyMs;
    }

    public Double getLossRate() {
        return lossRate;
    }

    public Long getRxBytes() {
        return rxBytes;
    }

    public Long getTxBytes() {
        return txBytes;
    }

    public String getTunnelProto() {
        return tunnelProto;
    }

    public String getNatType() {
        return natType;
    }

    public String getVersion() {
        return version;
    }

    public boolean isLocal() {
        return local;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("peerId", peerId);
        out.put("hostname", hostname);
        out.put("ipv4", ipv4);
        out.put("cost", cost);
        out.put("latencyMs", latencyMs);
        out.put("lossRate", lossRate);
        out.put("rxBytes", rxBytes);
        out.put("txBytes", txBytes);
        out.put("tunnelProto", tunnelProto);
        out.put("natType", natType);
        out.put("version", version);
        out.put("local", Boolean.valueOf(local));
        return out;
    }

    public static final class Builder {
        private String peerId;
        private String hostname;
        private String ipv4;
        private String cost;
        private Double latencyMs;
        private Double lossRate;
        private Long rxBytes;
        private Long txBytes;
        private String tunnelProto;
        private String natType;
        private String version;
        private boolean local;

        public Builder peerId(String peerId) {
            this.peerId = peerId;
            return this;
        }

        public Builder hostname(String hostname) {
            this.hostname = hostname;
            return this;
        }

        public Builder ipv4(String ipv4) {
            this.ipv4 = ipv4;
            return this;
        }

        public Builder cost(String cost) {
            this.cost = cost;
            return this;
        }

        public Builder latencyMs(Double latencyMs) {
            this.latencyMs = latencyMs;
            return this;
        }

        public Builder lossRate(Double lossRate) {
            this.lossRate = lossRate;
            return this;
        }

        public Builder rxBytes(Long rxBytes) {
            this.rxBytes = rxBytes;
            return this;
        }

        public Builder txBytes(Long txBytes) {
            this.txBytes = txBytes;
            return this;
        }

        public Builder tunnelProto(String tunnelProto) {
            this.tunnelProto = tunnelProto;
            return this;
        }

        public Builder natType(String natType) {
            this.natType = natType;
            return this;
        }

        public Builder version(String version) {
            this.version = version;
            return this;
        }

        public Builder local(boolean local) {
            this.local = local;
            return this;
        }

        public EasyTierPeerInfo build() {
            return new EasyTierPeerInfo(this);
        }
    }
}

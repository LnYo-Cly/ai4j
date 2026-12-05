package io.github.lnyocly.ai4j.plugin.easytier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Jackson parser for structured JSON outputs from {@code easytier-cli -o json peer} and {@code node}.
 */
final class EasyTierOutputParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private EasyTierOutputParser() {
    }

    static List<EasyTierPeerInfo> parsePeers(String json) {
        if (json == null || json.trim().isEmpty()) {
            return Collections.emptyList();
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (IOException ex) {
            return Collections.emptyList();
        }
        JsonNode arrayNode = root;
        if (root.isObject()) {
            if (root.has("peers") && root.get("peers").isArray()) {
                arrayNode = root.get("peers");
            } else if (root.has("peer_infos") && root.get("peer_infos").isArray()) {
                arrayNode = root.get("peer_infos");
            } else if (root.has("items") && root.get("items").isArray()) {
                arrayNode = root.get("items");
            }
        }
        if (arrayNode == null || !arrayNode.isArray()) {
            return Collections.emptyList();
        }
        List<EasyTierPeerInfo> peers = new ArrayList<EasyTierPeerInfo>(arrayNode.size());
        for (JsonNode item : arrayNode) {
            if (item == null || !item.isObject()) {
                continue;
            }
            String cost = firstText(item, "cost", "route_cost");
            boolean local = isLocalPeer(item, cost);
            peers.add(EasyTierPeerInfo.builder()
                    .peerId(firstText(item, "id", "peer_id", "peerId", "node_id"))
                    .hostname(firstText(item, "hostname", "host_name", "name"))
                    .ipv4(firstText(item, "ipv4", "ipv4_addr", "virtual_ipv4", "ip"))
                    .cost(cost)
                    .latencyMs(firstDouble(item, "lat_ms", "latency_ms", "latencyMs", "latency"))
                    .lossRate(firstDouble(item, "loss_rate", "lossRate", "packet_loss"))
                    .rxBytes(firstLong(item, "rx_bytes", "rxBytes"))
                    .txBytes(firstLong(item, "tx_bytes", "txBytes"))
                    .tunnelProto(firstText(item, "tunnel_proto", "tunnelProto", "proto"))
                    .natType(firstText(item, "nat_type", "natType"))
                    .version(firstText(item, "version"))
                    .local(local)
                    .build());
        }
        return Collections.unmodifiableList(peers);
    }

    static LocalNodeInfo parseNode(String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (IOException ex) {
            return null;
        }
        if (root == null || !root.isObject()) {
            return null;
        }
        JsonNode target = root.has("node_info") && root.get("node_info").isObject()
                ? root.get("node_info")
                : root;
        String ipv4 = firstText(target, "ipv4_addr", "ipv4", "virtual_ipv4", "virtualIpv4");
        String hostname = firstText(target, "hostname", "host_name", "name");
        String version = firstText(target, "version");
        if (ipv4 == null && hostname == null && version == null) {
            return null;
        }
        return new LocalNodeInfo(ipv4, hostname, version);
    }

    private static boolean isLocalPeer(JsonNode item, String cost) {
        if (item.has("is_local") && item.get("is_local").isBoolean()) {
            return item.get("is_local").asBoolean();
        }
        if (item.has("local") && item.get("local").isBoolean()) {
            return item.get("local").asBoolean();
        }
        return cost != null && "local".equals(cost.trim().toLowerCase(Locale.ROOT));
    }

    private static String firstText(JsonNode node, String... keys) {
        for (String key : keys) {
            JsonNode child = node.get(key);
            if (child != null && !child.isNull()) {
                String value = child.asText();
                if (value != null && !value.trim().isEmpty() && !"-".equals(value.trim())) {
                    return value.trim();
                }
            }
        }
        return null;
    }

    private static Double firstDouble(JsonNode node, String... keys) {
        for (String key : keys) {
            JsonNode child = node.get(key);
            if (child == null || child.isNull()) {
                continue;
            }
            if (child.isNumber()) {
                return Double.valueOf(child.asDouble());
            }
            if (child.isTextual()) {
                Double parsed = parseNumericString(child.asText());
                if (parsed != null) {
                    return parsed;
                }
            }
        }
        return null;
    }

    private static Long firstLong(JsonNode node, String... keys) {
        for (String key : keys) {
            JsonNode child = node.get(key);
            if (child == null || child.isNull()) {
                continue;
            }
            if (child.isIntegralNumber()) {
                return Long.valueOf(child.asLong());
            }
            if (child.isTextual()) {
                String raw = child.asText().trim();
                if (!raw.isEmpty()) {
                    try {
                        return Long.valueOf(Long.parseLong(raw));
                    } catch (NumberFormatException ignored) {
                        // Ignore non-integral formatted byte counters.
                    }
                }
            }
        }
        return null;
    }

    private static Double parseNumericString(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = raw.trim().toLowerCase(Locale.ROOT);
        if (cleaned.isEmpty() || "-".equals(cleaned)) {
            return null;
        }
        if (cleaned.endsWith("ms")) {
            cleaned = cleaned.substring(0, cleaned.length() - 2).trim();
        } else if (cleaned.endsWith("%")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }
        try {
            return Double.valueOf(Double.parseDouble(cleaned));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static final class LocalNodeInfo {
        final String ipv4;
        final String hostname;
        final String version;

        LocalNodeInfo(String ipv4, String hostname, String version) {
            this.ipv4 = ipv4;
            this.hostname = hostname;
            this.version = version;
        }
    }
}

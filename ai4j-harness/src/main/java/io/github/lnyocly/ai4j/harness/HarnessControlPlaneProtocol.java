package io.github.lnyocly.ai4j.harness;

import java.util.Locale;

/**
 * Shared pure-Java 8 protocol constants and version-handshake helpers for
 * Harness Center Control Plane HTTP/SSE and Edge Worker endpoints.
 */
public final class HarnessControlPlaneProtocol {

    /** HTTP header carrying the edge worker's control-plane protocol version. */
    public static final String HEADER_PROTOCOL_VERSION = "X-Ai4j-Protocol-Version";

    /** HTTP header carrying a client-generated idempotency key for mutating requests. */
    public static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";

    /** Standard SSE resumption header for incremental event catch-up. */
    public static final String HEADER_LAST_EVENT_ID = "Last-Event-ID";

    /** Optional HTTP header specifying target tenant on unauthenticated edge enrollment/node auth. */
    public static final String HEADER_TENANT_ID = "X-Ai4j-Tenant-Id";

    /** HTTP header carrying the fleet node identifier for edge authentication. */
    public static final String HEADER_NODE_ID = "X-Fleet-Node-Id";

    /** HTTP header carrying the fleet node credential token for edge authentication. */
    public static final String HEADER_NODE_TOKEN = "X-Fleet-Token";

    /** Current control-plane edge protocol major version implemented by V1 clients/servers. */
    public static final int CURRENT_EDGE_PROTOCOL_VERSION = 1;

    /** Default minimum accepted edge protocol version. */
    public static final int DEFAULT_MIN_EDGE_PROTOCOL_VERSION = 1;

    /** Error code returned with HTTP 426 Upgrade Required when edge protocol version is below minimum. */
    public static final String ERROR_PROTOCOL_VERSION_UNSUPPORTED = "PROTOCOL_VERSION_UNSUPPORTED";

    /** Error code returned with HTTP 400 when a request submits or leaks model API keys / Git credentials. */
    public static final String ERROR_ZERO_CREDENTIAL_VIOLATION = "ZERO_CREDENTIAL_VIOLATION";

    /** Error code returned with HTTP 400 when a mutating request omits Idempotency-Key. */
    public static final String ERROR_IDEMPOTENCY_KEY_REQUIRED = "IDEMPOTENCY_KEY_REQUIRED";

    /** Error code returned with HTTP 409 when an Idempotency-Key is reused for a conflicting target. */
    public static final String ERROR_IDEMPOTENCY_KEY_CONFLICT = "IDEMPOTENCY_KEY_CONFLICT";

    /** Public read-only entity type constants for cursor-paginated queries and idempotency records. */
    public static final String ENTITY_TYPE_WORK = HarnessEntityIndex.TYPE_WORK;
    public static final String ENTITY_TYPE_TASK = HarnessEntityIndex.TYPE_TASK;
    public static final String ENTITY_TYPE_EXECUTION = HarnessEntityIndex.TYPE_EXECUTION;
    public static final String ENTITY_TYPE_SUBMISSION = HarnessEntityIndex.TYPE_SUBMISSION;
    public static final String ENTITY_TYPE_ESCALATION = HarnessEntityIndex.TYPE_ESCALATION;
    public static final String ENTITY_TYPE_IDEMPOTENCY = HarnessEntityIndex.TYPE_IDEMPOTENCY;

    private HarnessControlPlaneProtocol() {
    }

    /**
     * Parses the {@link #HEADER_PROTOCOL_VERSION} value into a positive major version integer.
     * Accepts numeric forms such as {@code "1"}, {@code "v1"}, or {@code "1.0"}; returns {@code -1}
     * when missing, blank, non-positive, or malformed.
     */
    public static int parseProtocolVersion(String rawHeader) {
        if (rawHeader == null) {
            return -1;
        }
        String normalized = rawHeader.trim();
        if (normalized.isEmpty()) {
            return -1;
        }
        if (normalized.toLowerCase(Locale.ROOT).startsWith("v")) {
            normalized = normalized.substring(1).trim();
        }
        int dotIdx = normalized.indexOf('.');
        String majorPart = dotIdx >= 0 ? normalized.substring(0, dotIdx).trim() : normalized;
        if (majorPart.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < majorPart.length(); i++) {
            char c = majorPart.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
        }
        try {
            int version = Integer.parseInt(majorPart);
            return version > 0 ? version : -1;
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    /** Returns true when {@code clientVersion} satisfies {@code minRequiredVersion} (minimum 1). */
    public static boolean isSupportedProtocolVersion(int clientVersion, int minRequiredVersion) {
        int effectiveMin = Math.max(DEFAULT_MIN_EDGE_PROTOCOL_VERSION, minRequiredVersion);
        return clientVersion >= effectiveMin;
    }

    /** Builds actionable upgrade instructions for rejected edge protocol handshakes. */
    public static String upgradeGuidance(int clientVersion, int minRequiredVersion) {
        int effectiveMin = Math.max(DEFAULT_MIN_EDGE_PROTOCOL_VERSION, minRequiredVersion);
        String clientLabel = clientVersion <= 0 ? "missing/invalid" : String.valueOf(clientVersion);
        return "Edge protocol version (" + clientLabel + ") is unsupported; minimum required is "
                + effectiveMin + " (header '" + HEADER_PROTOCOL_VERSION + ": " + effectiveMin
                + "'). Upgrade your ai4j-cli / edge worker binary and reconnect.";
    }
}

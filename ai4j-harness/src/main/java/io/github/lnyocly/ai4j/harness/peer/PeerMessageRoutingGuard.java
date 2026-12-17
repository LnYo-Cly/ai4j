package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;

import java.util.Locale;

/**
 * Fail-closed PeerInbox communication boundary.
 *
 * <p>Workers may only report or escalate upward through dedicated channels and negotiate
 * cross-person work through structured Resident CEO {@code PeerRequest}; they must never
 * open direct Worker-to-Worker PeerInbox chat. Any Worker actor attempting to send a peer
 * message is rejected with {@link #ERROR_WORKER_PEER_FORBIDDEN}.</p>
 */
public final class PeerMessageRoutingGuard {

    public static final String ERROR_WORKER_PEER_FORBIDDEN = "PEER_WORKER_DIRECT_CHAT_FORBIDDEN";

    private static final String[] WORKER_ACTOR_PREFIXES = new String[]{
            "worker:", "worker-", "worker_",
            "fleet-node:", "fleet-worker:", "edge-worker:"
    };

    private PeerMessageRoutingGuard() {
    }

    /** Rejects any peer message whose sender is a Worker identity (fail-closed). */
    public static void assertSendAllowed(String senderActorId, String recipientActorId) {
        if (!isWorkerActor(senderActorId)) {
            return;
        }
        throw new HarnessValidationException(ERROR_WORKER_PEER_FORBIDDEN,
                "worker actor '" + HarnessSupport.trimToNull(senderActorId)
                        + "' cannot send PeerInbox messages to '" + HarnessSupport.trimToNull(recipientActorId)
                        + "'; workers report/escalate upward and negotiate via structured PeerRequest");
    }

    /** Returns true when {@code actorId} uses a Worker identity prefix convention. */
    public static boolean isWorkerActor(String actorId) {
        String trimmed = HarnessSupport.trimToNull(actorId);
        if (trimmed == null) {
            return false;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String prefix : WORKER_ACTOR_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}

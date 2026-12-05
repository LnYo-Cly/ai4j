package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.CursorPage;

/**
 * Multi-tenant durable store contract for same-center peer collaboration messages
 * ({@code ai4j_harness_peer_inbox}).
 */
public interface PeerInboxStore {

    /** Sends a peer message idempotently (by optional {@code idempotencyKey}) inside the active tenant fence. */
    PeerSendResult send(PeerSendRequest request);

    /** Returns a single peer message visible to the active tenant, or {@code null} when absent. */
    PeerMessageRecord getMessage(String messageId);

    /** Queries the peer inbox with deterministic keyset cursor pagination. */
    CursorPage<PeerMessageRecord> queryInbox(PeerInboxQuery query);

    /** Acknowledges receipt of a peer message within the active tenant. */
    PeerMessageRecord acknowledge(String messageId, String actorId);

    /** Replies to an existing peer message atomically, preserving {@code correlationId} and marking the parent REPLIED. */
    PeerSendResult reply(String replyToMessageId, PeerSendRequest replyRequest);

    /** Transitions overdue {@code UNREAD} messages whose TTL elapsed at or before {@code nowEpochMs} to {@code EXPIRED}. */
    int expireOverdueMessages(long nowEpochMs);

    /** Returns true when PostgreSQL FORCE RLS and tenant isolation policy are verified (always true on H2). */
    boolean isRlsEnforced();
}

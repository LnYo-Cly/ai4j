import { describe, expect, test } from "bun:test"
import { CENTER_NAMED_SSE_EVENTS, openCenterSseSubscription, type EventSourceLike } from "../src/api/centerSse"
import {
  applyControlReceiptEvent, normalizeReceiptStatus, parseCancelResponseReceipt, parseSteerResponseReceipt,
  receiptsForExecution, upsertControlReceipts, type CenterControlReceipt,
} from "../src/lib/centerControlReceipts"
import { getCenterSseCursor, saveCenterSseCursor } from "../src/lib/centerSseCursor"
import { applyCenterSseEvent, createInitialCenterState } from "../src/lib/centerStore"
import {
  extractCenterConflictInboxItems, extractCenterInboxItems, extractCenterPeerInboxItems,
  isHighPriorityNeedsYouItem, selectNewHighPriorityNeedsYouItems,
} from "../src/lib/icebergInbox"
import {
  formatActorIdentity, formatHubLivenessParts, formatHubRelativeDuration, formatIdentityCard,
} from "../src/lib/identityCard"

describe("Needs-you unified Hub merge", () => {
  test("extractCenterInboxItems surfaces Hub escalation, consent-pending consent and unknown execution codes", () => {
    const items = extractCenterInboxItems({
      centerProfileId: "hub-a", centerName: "Hub A", projectKey: null,
      agenda: {
        actorId: "human:owner",
        awaitingRuling: [
          { itemId: "esc-1", kind: "ESCALATION", escalationId: "esc-1", taskId: "task-1", question: "Choose path", options: ["A", "B"], recommend: "A", reason: "blocking", status: "OPEN" },
          { itemId: "consent_pending:sub-7", kind: "PENDING_CONSENT", submissionId: "sub-7", taskId: "task-2", title: "Submission awaiting ContentPinnedConsent", question: "Done", status: "PENDING_CONSENT" },
          { itemId: "unknown:e-9", kind: "UNKNOWN_EXECUTION", taskId: "task-3", status: "UNKNOWN", reason: "edge lost" },
        ],
        answeredPendingFollowUp: [],
      },
    })
    expect(items.map((it) => it.category)).toEqual(["escalation", "approval", "exception"])
    expect(items[0]).toMatchObject({ code: "ESCALATION", escalationId: "esc-1", recommendedOption: "A" })
    expect(items[1]).toMatchObject({ submissionId: "sub-7", taskId: "task-2", code: "PENDING_CONSENT" })
    expect(items[2]).toMatchObject({ code: "UNKNOWN_EXECUTION", blockedReason: "edge lost" })
  })

  test("extractCenterPeerInboxItems merges teammate PeerRequest proposals and excludes plain chatter / acked rows", () => {
    const items = extractCenterPeerInboxItems({
      centerProfileId: "hub-a", centerName: "Hub A", projectKey: "proj-1",
      messages: [
        { messageId: "m1", status: "UNREAD", messageType: "REQUEST", topic: "Need review", body: "please review my branch", senderActorId: "human:teammate-bob", createdAtEpochMs: 10, metadata: { scopeKey: "proj-1" }, payload: { kind: "PeerRequest", recommendation: "Approve" } },
        { messageId: "m2", status: "ACKNOWLEDGED", messageType: "REQUEST", body: "already handled", metadata: { scopeKey: "proj-1" } },
        { messageId: "m3", status: "UNREAD", messageType: "MESSAGE", body: "worker chatter" },
        { messageId: "m4", status: "UNREAD", messageType: "PROPOSAL", topic: "Split task", body: "split work", metadata: { scopeKey: "proj-other" } },
      ],
    })
    expect(items).toHaveLength(1)
    expect(items[0]).toMatchObject({ category: "decision", title: "Need review", code: "PEER_REQUEST", taskId: null, recommendedOption: "Approve" })
    expect(items[0].id).toContain("m1")
  })

  test("extractCenterConflictInboxItems surfaces EPOCH_FENCED / STALE_READ_SET alerts as exception items", () => {
    const items = extractCenterConflictInboxItems({
      centerProfileId: "hub-a", centerName: "Hub A",
      conflicts: [
        { id: "c1", code: "EPOCH_FENCED", severity: "error", message: "lease epoch fenced", entityId: "exec-1", occurredAtEpochMs: 100 },
        { id: "c2", code: "STALE_READ_SET", severity: "warning", message: "stale read set", entityId: "exec-2", occurredAtEpochMs: 200 },
        { id: "c3", code: "AUTH_FORBIDDEN", severity: "error", message: "nope", occurredAtEpochMs: 300 },
      ],
    })
    expect(items.map((it) => it.code)).toEqual(["EPOCH_FENCED", "STALE_READ_SET"])
    expect(items[0]).toMatchObject({ category: "exception", title: "EPOCH_FENCED · exec-1", blockedReason: "lease epoch fenced" })
  })

  test("selectNewHighPriorityNeedsYouItems emits only unseen blocker items for OS notifications", () => {
    const items = extractCenterInboxItems({
      centerProfileId: "hub-a", centerName: "Hub A",
      agenda: {
        actorId: "human:owner",
        awaitingRuling: [{ itemId: "esc-1", kind: "ESCALATION", escalationId: "esc-1", question: "Need ruling", status: "OPEN" }],
        answeredPendingFollowUp: [],
      },
      tasks: [{ taskId: "task-9", title: "Waiting review", status: "IN_REVIEW", submissionId: "sub-9" }],
    })
    const conflict = extractCenterConflictInboxItems({ centerProfileId: "hub-a", centerName: "Hub A", conflicts: [{ id: "f1", code: "EPOCH_FENCED", severity: "error", message: "fenced", occurredAtEpochMs: 1 }] })
    const all = [...items, ...conflict]
    expect(all.every(isHighPriorityNeedsYouItem)).toBe(true)
    const first = selectNewHighPriorityNeedsYouItems(new Set(), all)
    expect(first).toHaveLength(3)
    const second = selectNewHighPriorityNeedsYouItems(new Set(all.map((it) => it.id)), all)
    expect(second).toHaveLength(0)
  })
})

describe("Steer / Cancel receipts and SSE catch-up hardening", () => {
  test("normalizes receipt statuses and parses Hub steer/cancel responses into queued/applied/rejected receipts", () => {
    expect(normalizeReceiptStatus("PENDING")).toBe("queued")
    expect(normalizeReceiptStatus("APPLIED")).toBe("applied")
    expect(normalizeReceiptStatus("CANCELLED")).toBe("rejected")
    expect(normalizeReceiptStatus("REJECTED")).toBe("rejected")

    const queued = parseSteerResponseReceipt({ steer: { steerId: "st-1", executionId: "exec-1", taskId: "task-1", status: "PENDING" } }, "exec-1")
    expect(queued).toMatchObject({ id: "st-1", kind: "steer", executionId: "exec-1", taskId: "task-1", status: "queued" })
    const applied = parseSteerResponseReceipt({ steer: { steerId: "st-2", executionId: "exec-1", status: "APPLIED", appliedStep: 4 } }, "exec-1")
    expect(applied).toMatchObject({ status: "applied", step: 4 })
    const rejected = parseSteerResponseReceipt({ steer: { steerId: "st-3", executionId: "exec-1", status: "CANCELLED", reason: "cancel acked" } }, "exec-1")
    expect(rejected).toMatchObject({ status: "rejected", reason: "cancel acked" })

    const cancelDirect = parseCancelResponseReceipt({ cancelId: "cx-1", direct: true, cancel: { cancelId: "cx-1", executionId: "exec-1", status: "APPLIED" } })
    expect(cancelDirect).toMatchObject({ kind: "cancel", status: "applied" })
    const cancelPending = parseCancelResponseReceipt({ cancelId: "cx-2", direct: false, cancel: { cancelId: "cx-2", executionId: "exec-2", status: "PENDING" } }, "exec-2")
    expect(cancelPending).toMatchObject({ kind: "cancel", status: "queued", executionId: "exec-2" })
    const cancelRejected = parseCancelResponseReceipt({ cancel: { cancelId: "cx-3", executionId: "exec-3", ackStatus: "REJECTED", ackReason: "already terminal" } })
    expect(cancelRejected).toMatchObject({ status: "rejected", reason: "already terminal" })
  })

  test("SSE control lifecycle patches receipts queued -> applied / rejected and centerStore exposes them", () => {
    let receipts: CenterControlReceipt[] = []
    const baseFrame = { tenantId: "t1", seq: 1, eventId: "e1", payload: {} as Record<string, unknown> }
    receipts = applyControlReceiptEvent(receipts, { ...baseFrame, entityId: "st-1", eventType: "steer.injected", payload: { executionId: "exec-1", taskId: "task-1" } })
    expect(receipts[0]).toMatchObject({ id: "st-1", kind: "steer", status: "queued", executionId: "exec-1" })
    receipts = applyControlReceiptEvent(receipts, { ...baseFrame, seq: 2, entityId: "st-1", eventType: "steer.applied", payload: { directiveId: "st-1", executionId: "exec-1", step: 2 } })
    expect(receipts).toHaveLength(1)
    expect(receipts[0]).toMatchObject({ id: "st-1", status: "applied", step: 2 })
    receipts = applyControlReceiptEvent(receipts, { ...baseFrame, seq: 3, entityId: "st-1", eventType: "steer.rejected", payload: { directiveId: "st-1", executionId: "exec-1", reason: "lease fenced" } })
    expect(receipts[0]).toMatchObject({ status: "rejected", reason: "lease fenced" })
    receipts = applyControlReceiptEvent(receipts, { ...baseFrame, seq: 4, entityId: "cx-9", eventType: "edge.cancel_requested", payload: { executionId: "exec-2" } })
    expect(receiptsForExecution(receipts, "exec-2")).toHaveLength(1)
    expect(receiptsForExecution(receipts, "exec-2")[0].status).toBe("queued")
    const merged = upsertControlReceipts(receipts, { id: "cx-9", kind: "cancel", executionId: "exec-2", status: "applied", updatedAtEpochMs: 5 })
    expect(merged.find((r) => r.id === "cx-9")?.status).toBe("applied")

    let state = createInitialCenterState("t1")
    state = applyCenterSseEvent(state, { tenantId: "t1", seq: 10, eventId: "ev-10", entityId: "st-10", eventType: "steer.applied", payload: { directiveId: "st-10", executionId: "exec-10", step: 5 } })
    expect(state.controlReceipts[0]).toMatchObject({ id: "st-10", kind: "steer", status: "applied", step: 5 })
  })

  test("SSE named event registry registers W1-B control/peer/git events and cursor persists monotonically", () => {
    for (const ev of ["steer.rejected", "steer.cancelled", "edge.cancel_requested", "edge.cancel_applied_direct", "edge.control_acked", "submission.git_metadata_updated", "execution.runtime_report", "peer.message_received"]) {
      expect(CENTER_NAMED_SSE_EVENTS).toContain(ev as never)
    }
    const store = { backing: new Map<string, string>(), getItem(k: string) { return this.backing.get(k) ?? null }, setItem(k: string, v: string) { this.backing.set(k, v) } }
    saveCenterSseCursor("hub-a", 42, store)
    saveCenterSseCursor("hub-a", 10, store)
    saveCenterSseCursor("hub-b", 7, store)
    expect(getCenterSseCursor("hub-a", store)).toBe(42)
    expect(getCenterSseCursor("hub-b", store)).toBe(7)
    expect(getCenterSseCursor("unknown", store)).toBe(0)
  })

  test("SSE reconnect with persisted seq resumes via afterSeq and delivers gap catch-up frames to onRequireSnapshotResync", async () => {
    const seenUrls: string[] = []
    let resyncReasons: string[] = []
    const encoder = new TextEncoder()
    let call = 0
    const fetchImpl = (async (input: RequestInfo | URL) => {
      seenUrls.push(String(input))
      call += 1
      if (call === 1) {
        const stream = new ReadableStream({
          start(controller) {
            controller.enqueue(encoder.encode(`id: 51\nevent: steer.applied\ndata: ${JSON.stringify({ tenantId: "t1", seq: 51, eventType: "steer.applied", entityId: "st-1", payload: { directiveId: "st-1", executionId: "exec-1", step: 1 } })}\n\n`))
            controller.close()
          },
        })
        return new Response(stream, { status: 200, headers: { "Content-Type": "text/event-stream" } })
      }
      const stream = new ReadableStream({
        start(controller) {
          controller.enqueue(encoder.encode(`id: 60\nevent: steer.applied\ndata: ${JSON.stringify({ tenantId: "t1", seq: 60, eventType: "steer.applied", entityId: "st-1", payload: { directiveId: "st-1", executionId: "exec-1", step: 2 } })}\n\n`))
          controller.close()
        },
      })
      return new Response(stream, { status: 200, headers: { "Content-Type": "text/event-stream" } })
    }) as typeof fetch
    const events: number[] = []
    const handle = openCenterSseSubscription({
      fetchFn: fetchImpl, setTimeoutFn: (cb) => setTimeout(cb, 1), clearTimeoutFn: (id) => clearTimeout(id),
      getAccessToken: () => "tok", getTenantId: () => "t1",
      buildStreamUrl: ({ afterSeq }) => `https://hub.test/events/stream?afterSeq=${afterSeq ?? 0}`,
    }, {
      afterSeq: getCenterSseCursor("hub-a", { getItem: () => JSON.stringify({ "hub-a": 50 }), setItem: () => {} }),
      onEvent: (frame) => events.push(frame.seq),
      onRequireSnapshotResync: (reason, detail) => { resyncReasons.push(`${reason}:${detail.lastSeq}->${detail.incomingSeq}`); return { lastSeq: detail.incomingSeq ?? detail.lastSeq } },
    })
    await new Promise((r) => setTimeout(r, 160))
    handle.close()
    expect(seenUrls[0]).toContain("afterSeq=50")
    expect(events).toContain(51)
    expect(events).toContain(60)
    expect(resyncReasons[0]).toBe("sequence_gap:51->60")
  })
})

describe("Readable identity cards and Hub relative durations", () => {
  test("formats 姓名 · 节点名 · Agent without leaking raw machine IDs and humanizes fallback ids", () => {
    expect(formatIdentityCard({ displayName: "张三", nodeName: "macbook-pro", agentName: "reviewer-agent" }).label).toBe("张三 · macbook-pro · reviewer-agent")
    expect(formatIdentityCard({ id: "human:alice_01", nodeId: "node-edge-01", agentId: "reviewer-bot" }).label).toBe("alice 01 · node-edge-01 · reviewer-bot")
    expect(formatActorIdentity({ kind: "human", id: "human:bob", displayName: "Bob" }, { nodeName: "MBP" })).toBe("Bob · MBP")
    expect(formatActorIdentity("human:carol")).toContain("carol")
  })

  test("formats Hub-provided relative durations without wall-clock arithmetic", () => {
    expect(formatHubRelativeDuration(0)).toBe("0s")
    expect(formatHubRelativeDuration(400)).toBe("<1s")
    expect(formatHubRelativeDuration(45_000)).toBe("45s")
    expect(formatHubRelativeDuration(90_000)).toBe("1m 30s")
    expect(formatHubRelativeDuration(3_661_000)).toBe("1h 01m")
    expect(formatHubRelativeDuration(90_061_000)).toBe("1d 1h")
    expect(formatHubRelativeDuration(undefined)).toBe("")
    expect(formatHubRelativeDuration(-5000)).toBe("5s")
    expect(formatHubLivenessParts({ runningForMs: 61_000, idleForMs: 5_000, remainingMs: 120_000 })).toBe("1m 01s · 5s · 2m 00s")
  })
})

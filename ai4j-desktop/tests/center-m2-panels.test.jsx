import { expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { HarnessCenterClient } from "../src/api/centerClient"
import { HarnessCenterM2Client } from "../src/api/centerM2Client"
import { CENTER_M2_SSE_EVENTS, openCenterSseSubscription } from "../src/api/centerSse"
import { CenterDispatchTab } from "../src/components/control-plane/CenterDispatchTab"
import { CenterOpsPanel } from "../src/components/control-plane/CenterOpsPanel"
import { CenterPeerInboxTab } from "../src/components/control-plane/CenterPeerInboxTab"
import i18n from "../src/i18n"
import { centerM2En, centerM2Zh } from "../src/i18n/centerM2Locales"
import { applyCenterSseEvent, createInitialCenterState } from "../src/lib/centerStore"
import { probeSameOriginHub } from "../src/lib/webHostedHub"

function collectLeafKeys(obj, prefix = "") {
  const keys = []
  for (const [k, v] of Object.entries(obj)) {
    const full = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v, full))
    } else {
      keys.push(full)
    }
  }
  return keys.sort()
}

function makeJsonResponse(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  })
}

test("centerM2Locales maintains strict 1:1 zh-CN and en key parity", () => {
  const zhKeys = collectLeafKeys(centerM2Zh)
  const enKeys = collectLeafKeys(centerM2En)
  expect(zhKeys.length).toBeGreaterThan(50)
  expect(zhKeys).toEqual(enKeys)
})

test("HarnessCenterM2Client covers all 17 M2 package, dispatch, review, recovery, and PeerInbox endpoints", async () => {
  const calls = []
  const m2 = new HarnessCenterM2Client({
    baseUrl: "https://hub.example.internal",
    basePath: "/api/harness",
    accessToken: "tok-m2-1",
    tenantId: "tenant-m2",
    fetchImpl: async (input, init) => {
      const url = String(input)
      const method = init?.method || "GET"
      const headers = init?.headers || {}
      const body = init?.body ? JSON.parse(String(init.body)) : undefined
      calls.push({ url, method, headers, body })

      if (url.endsWith("/packages/agents/validate")) {
        return makeJsonResponse({ valid: true, packageType: "AGENT", name: "rev-1", digest: "sha256:1", errors: [], warnings: [] })
      }
      if (url.endsWith("/packages/agents/install")) {
        return makeJsonResponse({ package: { blueprintId: "bp_1", name: "rev-1", version: 1, active: true } })
      }
      if (url.includes("/packages/agents/rev-1")) {
        return makeJsonResponse({ name: "rev-1", active: { blueprintId: "bp_1", name: "rev-1", version: 1, active: true }, versions: [] })
      }
      if (url.includes("/packages/agents")) {
        return makeJsonResponse({ tenantId: "tenant-m2", count: 1, packages: [{ blueprintId: "bp_1", name: "rev-1", version: 1, active: true }] })
      }
      if (url.endsWith("/packages/squads/validate")) {
        return makeJsonResponse({ valid: true, packageType: "SQUAD", name: "sq-1", digest: "sha256:2", errors: [], warnings: [] })
      }
      if (url.endsWith("/packages/squads/install")) {
        return makeJsonResponse({ package: { squadPackageId: "sqp_1", name: "sq-1", version: 1, active: true } })
      }
      if (url.includes("/packages/squads/sq-1")) {
        return makeJsonResponse({ name: "sq-1", active: { squadPackageId: "sqp_1", name: "sq-1", version: 1, active: true }, versions: [] })
      }
      if (url.includes("/packages/squads")) {
        return makeJsonResponse({ tenantId: "tenant-m2", count: 1, packages: [{ squadPackageId: "sqp_1", name: "sq-1", version: 1, active: true }] })
      }
      if (url.includes("/dispatch/candidates")) {
        return makeJsonResponse({ tenantId: "tenant-m2", eligibleCount: 1, totalCount: 1, candidates: [{ nodeId: "edge-1", status: "ACTIVE", eligible: true, stale: false, activeExecutions: 0, maxConcurrentExecutions: 4, remainingCapacity: 4, tags: ["java"], mismatchReasons: [] }] })
      }
      if (url.endsWith("/dispatch")) {
        return makeJsonResponse({ dispatch: { execution: { executionId: "exec_1", taskId: "task_1", status: "READY" }, eligibleNodeCount: 1, effectiveRequiredTags: ["java"], candidates: [] }, execution: { executionId: "exec_1", taskId: "task_1", status: "READY" } })
      }
      if (url.endsWith("/tasks/task_1/dispatch-review")) {
        return makeJsonResponse({ alreadyDispatched: false, execution: { executionId: "exec_rev_1", taskId: "task_1", status: "READY", executionKind: "REVIEW" }, reviewDispatch: { taskId: "task_1", submissionId: "sub_1", alreadyDispatched: false, eligibleNodeCount: 1, excludedActors: ["agent:coder"], excludedNodeIds: ["edge-impl"], candidates: [], execution: { executionId: "exec_rev_1", taskId: "task_1", status: "READY" } } })
      }
      if (url.endsWith("/executions/exec_1/recover")) {
        return makeJsonResponse({ recovery: { mode: "REQUEUE", requeued: true, markedUnknown: false, execution: { executionId: "exec_1", taskId: "task_1", status: "READY" } }, execution: { executionId: "exec_1", taskId: "task_1", status: "READY" } })
      }
      if (url.endsWith("/dispatch/recover")) {
        return makeJsonResponse({ report: { recoveredCount: 1, requeuedCount: 1, markedUnknownCount: 0, fencedLeaseIds: ["lease_1"], staleNodeIds: ["edge-stale"], recoveredExecutions: [] }, recoveredCount: 1, requeuedCount: 1, markedUnknownCount: 0, fencedLeaseIds: ["lease_1"], staleNodeIds: ["edge-stale"], recoveredExecutions: [] })
      }
      if (url.includes("/peers/inbox")) {
        return makeJsonResponse({ items: [{ messageId: "msg_1", senderActorId: "agent:coder", recipientActorId: "agent:reviewer", status: "UNREAD", body: "Please review" }], nextCursor: null, hasMore: false })
      }
      if (url.endsWith("/peers/messages")) {
        return makeJsonResponse({ messageId: "msg_2", status: "UNREAD", message: { messageId: "msg_2", senderActorId: "human:owner", recipientActorId: "agent:reviewer", status: "UNREAD", body: "Check diff" } })
      }
      if (url.endsWith("/peers/messages/msg_1/ack")) {
        return makeJsonResponse({ messageId: "msg_1", status: "ACKNOWLEDGED", message: { messageId: "msg_1", senderActorId: "agent:coder", recipientActorId: "agent:reviewer", status: "ACKNOWLEDGED", body: "Please review" } })
      }
      if (url.endsWith("/peers/messages/msg_1/reply")) {
        return makeJsonResponse({ messageId: "msg_3", replyToMessageId: "msg_1", status: "UNREAD", message: { messageId: "msg_3", senderActorId: "agent:reviewer", recipientActorId: "agent:coder", replyToMessageId: "msg_1", status: "UNREAD", body: "LGTM" } })
      }
      return makeJsonResponse({ errorCode: "NOT_FOUND" }, 404)
    },
  })

  expect((await m2.listAgentPackages({ scope: "repo/x" })).count).toBe(1)
  expect((await m2.getAgentPackage("rev-1")).name).toBe("rev-1")
  expect((await m2.validateAgentPackage({ name: "rev-1" })).valid).toBe(true)
  expect((await m2.installAgentPackage({ name: "rev-1" }, "idem-a1")).package.name).toBe("rev-1")

  expect((await m2.listSquadPackages()).count).toBe(1)
  expect((await m2.getSquadPackage("sq-1")).name).toBe("sq-1")
  expect((await m2.validateSquadPackage({ name: "sq-1" })).valid).toBe(true)
  expect((await m2.installSquadPackage({ name: "sq-1" }, "idem-s1")).package.name).toBe("sq-1")

  expect((await m2.matchDispatchCandidates({ requiredTags: ["java", "gpu"] })).eligibleCount).toBe(1)
  expect((await m2.dispatchExecution({ taskId: "task_1", requiredTags: ["java"] })).execution.executionId).toBe("exec_1")
  expect((await m2.dispatchReview("task_1", { strictNodeIsolation: true })).execution?.executionKind).toBe("REVIEW")
  expect((await m2.recoverExecution("exec_1", { mode: "REQUEUE", force: true })).recovery.requeued).toBe(true)
  expect((await m2.recoverStaleDispatches({ mode: "REQUEUE" })).recoveredCount).toBe(1)

  expect((await m2.queryPeerInbox({ recipient: "agent:reviewer", status: "UNREAD" })).items.length).toBe(1)
  expect((await m2.sendPeerMessage({ recipientActorId: "agent:reviewer", body: "Check diff" })).messageId).toBe("msg_2")
  expect((await m2.ackPeerMessage("msg_1")).status).toBe("ACKNOWLEDGED")
  expect((await m2.replyPeerMessage("msg_1", { body: "LGTM" })).replyToMessageId).toBe("msg_1")

  expect(calls.length).toBe(17)
  for (const call of calls) {
    expect(call.headers.Authorization).toBe("Bearer tok-m2-1")
    expect(call.headers["X-Ai4j-Tenant-Id"]).toBe("tenant-m2")
  }
  const installCall = calls.find((c) => c.url.endsWith("/packages/agents/install"))
  expect(installCall?.headers["Idempotency-Key"]).toBe("idem-a1")
})

test("centerSse registers all 5 M2 named events alongside steer.injected and patches centerStore cleanly", () => {
  const registeredTypes = []
  const listeners = new Map()
  const receivedFrames = []

  const handle = openCenterSseSubscription(
    {
      fetchFn: async () => new Response(""),
      eventSourceFactory: () => ({
        addEventListener(type, listener) {
          registeredTypes.push(type)
          listeners.set(type, listener)
        },
        onerror: null,
        onopen: null,
        close() {},
      }),
      setTimeoutFn: () => 1,
      clearTimeoutFn: () => {},
      getAccessToken: () => "tok-1",
      getTenantId: () => "tenant-a",
      buildStreamUrl: () => "http://127.0.0.1:8080/api/harness/events/stream",
    },
    {
      preferEventSource: true,
      onEvent: (frame) => receivedFrames.push(frame),
    },
  )

  expect(registeredTypes).toContain("steer.injected")
  for (const m2Event of CENTER_M2_SSE_EVENTS) {
    expect(registeredTypes).toContain(m2Event)
  }

  listeners.get("review.dispatched")({
    lastEventId: "101",
    data: JSON.stringify({
      tenantId: "tenant-a",
      seq: 101,
      eventId: "evt-rev-101",
      entityType: "EXECUTION",
      entityId: "exec_rev_101",
      eventType: "review.dispatched",
      payload: { taskId: "task_1", status: "READY", submissionId: "sub_9", reviewerAgentId: "reviewer-pro" },
    }),
  })
  listeners.get("peer.message_received")({
    lastEventId: "102",
    data: JSON.stringify({
      tenantId: "tenant-a",
      seq: 102,
      eventId: "evt-peer-102",
      entityType: "PEER_MESSAGE",
      entityId: "msg_102",
      eventType: "peer.message_received",
      payload: { messageId: "msg_102", recipientActorId: "agent:reviewer" },
    }),
  })
  handle.close()

  expect(receivedFrames.length).toBe(2)
  let state = createInitialCenterState("tenant-a")
  for (const frame of receivedFrames) {
    state = applyCenterSseEvent(state, frame)
  }
  expect(state.lastEventSeq).toBe(102)
  const revExec = state.executions.items.find((e) => e.executionId === "exec_rev_101")
  expect(revExec?.executionKind).toBe("REVIEW")
  expect(revExec?.reviewSubmissionId).toBe("sub_9")
  expect(revExec?.agentId).toBe("reviewer-pro")
  expect(state.recentEvents[0].eventType).toBe("peer.message_received")
})

test("CenterDispatchTab, CenterPeerInboxTab, and CenterOpsPanel SSR render stable data-testid hooks", () => {
  const client = new HarnessCenterClient({ baseUrl: "http://127.0.0.1:8080", accessToken: "t", tenantId: "tenant-a" })
  const m2Client = HarnessCenterM2Client.fromCenterClient(client)

  const dispatchHtml = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <CenterDispatchTab
        m2Client={m2Client}
        tasks={[{ taskId: "task_rev_1", title: "Verify M2 UI", status: "IN_REVIEW", submissionId: "sub_1" }]}
        executions={[{ executionId: "exec_stale_1", taskId: "task_rev_1", status: "CLAIMED", assignedNodeId: "edge-1" }]}
        onRefreshCenter={() => {}}
        onError={() => {}}
        onToast={() => {}}
      />
    </I18nextProvider>,
  )
  expect(dispatchHtml).toContain('data-testid="center-dispatch-tab"')
  expect(dispatchHtml).toContain('data-testid="dispatch-open-package-modal"')
  expect(dispatchHtml).toContain('data-testid="dispatch-preview-candidates-btn"')
  expect(dispatchHtml).toContain('data-testid="dispatch-submit-btn"')
  expect(dispatchHtml).toContain('data-testid="dispatch-review-btn-task_rev_1"')
  expect(dispatchHtml).toContain('data-testid="dispatch-recover-exec-btn-exec_stale_1"')
  expect(dispatchHtml).toContain('data-testid="dispatch-recover-stale-btn"')

  const peersHtml = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <CenterPeerInboxTab
        m2Client={m2Client}
        defaultActorId="human:owner"
        onError={() => {}}
        onToast={() => {}}
      />
    </I18nextProvider>,
  )
  expect(peersHtml).toContain('data-testid="center-peers-tab"')
  expect(peersHtml).toContain('data-testid="peers-send-recipient"')
  expect(peersHtml).toContain('data-testid="peers-send-body"')
  expect(peersHtml).toContain('data-testid="peers-send-btn"')
  expect(peersHtml).toContain('data-testid="peers-filter-status"')
  expect(peersHtml).toContain('data-testid="peers-message-list"')

  const opsHtml = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <CenterOpsPanel
        onToast={() => {}}
        initialProfiles={[{ id: "p1", name: "Hub", baseUrl: "http://127.0.0.1:8080", basePath: "/api/harness", tenantId: "tenant-a" }]}
      />
    </I18nextProvider>,
  )
  expect(opsHtml.length).toBeGreaterThan(100)
})

test("webHostedHub preserves /api/mesh/status detection unchanged", async () => {
  const probedUrls = []
  const result = await probeSameOriginHub({
    win: { location: { origin: "http://127.0.0.1:4173", protocol: "http:", search: "" } },
    fetchImpl: async (input) => {
      const url = String(input)
      probedUrls.push(url)
      if (url.endsWith("/api/auth/methods")) {
        return makeJsonResponse({ methods: [{ providerId: "local", authMode: "LOCAL_SINGLE_OWNER", loginSupported: true, loginFields: [], metadata: {} }] })
      }
      if (url.endsWith("/api/public/harness/board")) {
        return makeJsonResponse({ enabled: false }, 404)
      }
      if (url.endsWith("/api/mesh/status")) {
        return makeJsonResponse({ ok: true, mode: "studio" })
      }
      return makeJsonResponse({}, 404)
    },
  })
  expect(probedUrls.some((u) => u.endsWith("/api/mesh/status"))).toBe(true)
  expect(result.isHubHost).toBe(false)
})

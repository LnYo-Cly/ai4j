import { expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { HarnessCenterClient } from "../src/api/centerClient"
import { HarnessCenterM2Client } from "../src/api/centerDispatchClient"
import { CENTER_M2_SSE_EVENTS, openCenterSseSubscription } from "../src/api/centerSse"
import { CenterDispatchTab } from "../src/components/control-plane/CenterDispatchTab"
import { CenterOpsPanel } from "../src/components/control-plane/CenterOpsPanel"
import { CenterPeerInboxTab } from "../src/components/control-plane/CenterPeerInboxTab"
import i18n from "../src/i18n"
import { centerM2En, centerM2Zh } from "../src/i18n/centerDispatchLocales"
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

function createReactHookHarness(Component) {
  const internals = React.__CLIENT_INTERNALS_DO_NOT_USE_OR_WARN_USERS_THEY_CANNOT_UPGRADE
  const states = []
  const refs = []
  const memos = []
  const effects = []
  let pendingEffects = []
  let latestProps = null
  let latestTree = null
  let stateIdx = 0
  let refIdx = 0
  let memoIdx = 0
  let effectIdx = 0

  const depsChanged = (prev, next) => {
    if (!prev || !next || prev.length !== next.length) return true
    for (let i = 0; i < next.length; i++) {
      if (!Object.is(prev[i], next[i])) return true
    }
    return false
  }

  const dispatcher = {
    readContext: (ctx) => ctx._currentValue,
    useContext: (ctx) => ctx._currentValue,
    useState: (initial) => {
      const idx = stateIdx++
      if (!(idx in states)) {
        states[idx] = typeof initial === "function" ? initial() : initial
      }
      const setState = (next) => {
        const prev = states[idx]
        const resolved = typeof next === "function" ? next(prev) : next
        if (!Object.is(prev, resolved)) {
          states[idx] = resolved
          render(latestProps)
        }
      }
      return [states[idx], setState]
    },
    useRef: (initial) => {
      const idx = refIdx++
      if (!(idx in refs)) refs[idx] = { current: initial }
      return refs[idx]
    },
    useMemo: (factory, deps) => {
      const idx = memoIdx++
      const prev = memos[idx]
      if (!prev || depsChanged(prev.deps, deps)) {
        const value = factory()
        memos[idx] = { value, deps }
        return value
      }
      return prev.value
    },
    useCallback: (fn, deps) => dispatcher.useMemo(() => fn, deps),
    useEffect: (create, deps) => {
      const idx = effectIdx++
      const prev = effects[idx]
      if (!prev || depsChanged(prev.deps, deps)) {
        pendingEffects.push({ idx, create, deps })
      }
    },
    useLayoutEffect: (create, deps) => dispatcher.useEffect(create, deps),
    useSyncExternalStore: (_subscribe, getSnapshot) => getSnapshot(),
    useDebugValue: () => {},
    useId: () => "test-id",
  }

  function render(props) {
    latestProps = props
    stateIdx = 0
    refIdx = 0
    memoIdx = 0
    effectIdx = 0
    pendingEffects = []
    const prevDispatcher = internals.H
    internals.H = dispatcher
    try {
      latestTree = Component(props)
    } finally {
      internals.H = prevDispatcher
    }
    const toRun = pendingEffects.slice()
    pendingEffects = []
    for (const eff of toRun) {
      effects[eff.idx]?.cleanup?.()
      effects[eff.idx] = { deps: eff.deps, cleanup: undefined }
      const cleanup = eff.create()
      if (typeof cleanup === "function") {
        effects[eff.idx].cleanup = cleanup
      }
    }
    return latestTree
  }

  function findByTestId(node, testId) {
    if (!node || typeof node !== "object") return null
    if (Array.isArray(node)) {
      for (const child of node) {
        const found = findByTestId(child, testId)
        if (found) return found
      }
      return null
    }
    if (node.props?.["data-testid"] === testId) return node
    return findByTestId(node.props?.children, testId)
  }

  return {
    render,
    getTree: () => latestTree,
    findByTestId: (id) => findByTestId(latestTree, id),
    unmount: () => {
      for (const eff of effects) eff?.cleanup?.()
    },
  }
}

test("F-01: CenterDispatchTab API errors and parent re-renders with unstable callbacks do not loop fetches", async () => {
  let agentCalls = 0
  let squadCalls = 0
  let errorCount = 0
  const m2Client = new HarnessCenterM2Client({
    baseUrl: "https://hub.example.internal",
    accessToken: "tok-err",
    tenantId: "tenant-a",
    fetchImpl: async (input) => {
      const url = String(input)
      if (url.includes("/packages/agents")) {
        agentCalls += 1
        return makeJsonResponse({ errorCode: "AUTH_FORBIDDEN", message: "forbidden" }, 403)
      }
      if (url.includes("/packages/squads")) {
        squadCalls += 1
        return makeJsonResponse({ errorCode: "AUTH_FORBIDDEN", message: "forbidden" }, 403)
      }
      return makeJsonResponse({}, 404)
    },
  })

  const harness = createReactHookHarness(CenterDispatchTab)
  let renderSeq = 0
  const renderWithFreshInlineCallbacks = (recentEvents = []) => {
    renderSeq += 1
    harness.render({
      m2Client,
      tasks: [],
      executions: [],
      recentEvents,
      onRefreshCenter: () => {},
      onError: () => {
        errorCount += 1
        // Simulate parent setState triggering a re-render with brand-new inline callbacks
        if (renderSeq < 10) {
          renderWithFreshInlineCallbacks(recentEvents)
        }
      },
      onToast: () => {},
    })
  }

  renderWithFreshInlineCallbacks([])
  await new Promise((r) => setTimeout(r, 30))

  // Must have fetched once on mount and NOT looped on error/re-render
  expect(agentCalls).toBe(1)
  expect(squadCalls).toBe(1)
  expect(errorCount).toBe(1)

  // Unrelated SSE events and parent re-renders must NOT re-trigger package fetches
  renderWithFreshInlineCallbacks([
    { tenantId: "tenant-a", seq: 10, eventId: "evt-10", eventType: "task.updated", payload: {} },
  ])
  renderWithFreshInlineCallbacks([
    { tenantId: "tenant-a", seq: 11, eventId: "evt-11", eventType: "execution.updated", payload: {} },
  ])
  await new Promise((r) => setTimeout(r, 20))
  expect(agentCalls).toBe(1)
  expect(squadCalls).toBe(1)

  // A new package.installed SSE event triggers exactly one refresh
  renderWithFreshInlineCallbacks([
    { tenantId: "tenant-a", seq: 12, eventId: "evt-12", eventType: "package.installed", payload: {} },
  ])
  await new Promise((r) => setTimeout(r, 20))
  expect(agentCalls).toBe(2)
  expect(squadCalls).toBe(2)
  harness.unmount()

  // Also verify CenterOpsPanel memoizes onError with useCallback rather than inline arrow props
  const opsSource = readFileSync(
    join(import.meta.dir, "../src/components/control-plane/CenterOpsPanel.tsx"),
    "utf8",
  )
  expect(opsSource).toContain("const handleCenterError = useCallback(")
  expect(opsSource).not.toContain("onError={(err, entityId) =>")
})

test("F-01: CenterPeerInboxTab API errors do not loop and parent re-renders preserve cursor pagination", async () => {
  // Part A: API error + parent re-render with fresh inline onError does NOT loop
  let errFetchCount = 0
  let errorCallbacks = 0
  const failingClient = new HarnessCenterM2Client({
    baseUrl: "https://hub.example.internal",
    accessToken: "tok-err",
    tenantId: "tenant-a",
    fetchImpl: async () => {
      errFetchCount += 1
      return makeJsonResponse({ errorCode: "AUTH_FORBIDDEN", message: "forbidden inbox" }, 403)
    },
  })

  const errHarness = createReactHookHarness(CenterPeerInboxTab)
  let errRenderSeq = 0
  const renderErrTab = () => {
    errRenderSeq += 1
    errHarness.render({
      m2Client: failingClient,
      defaultActorId: "agent:other",
      recentEvents: [],
      onError: () => {
        errorCallbacks += 1
        if (errRenderSeq < 10) renderErrTab()
      },
      onToast: () => {},
    })
  }
  renderErrTab()
  await new Promise((r) => setTimeout(r, 30))
  expect(errFetchCount).toBe(1)
  expect(errorCallbacks).toBe(1)
  errHarness.unmount()

  // Part B: Paginated page 1 + page 2 survives unrelated parent re-renders with fresh callbacks
  const inboxRequests = []
  const pagedClient = new HarnessCenterM2Client({
    baseUrl: "https://hub.example.internal",
    accessToken: "tok-ok",
    tenantId: "tenant-a",
    fetchImpl: async (input) => {
      const url = new URL(String(input))
      const cursor = url.searchParams.get("cursor")
      inboxRequests.push(cursor)
      if (!cursor) {
        return makeJsonResponse({
          items: [{ messageId: "msg_p1", senderActorId: "agent:a", recipientActorId: "human:owner", status: "UNREAD", body: "Page 1" }],
          nextCursor: "cur-2",
          hasMore: true,
        })
      }
      return makeJsonResponse({
        items: [{ messageId: "msg_p2", senderActorId: "agent:b", recipientActorId: "human:owner", status: "UNREAD", body: "Page 2" }],
        nextCursor: null,
        hasMore: false,
      })
    },
  })

  const pageHarness = createReactHookHarness(CenterPeerInboxTab)
  const renderPagedTab = (recentEvents = []) =>
    pageHarness.render({
      m2Client: pagedClient,
      defaultActorId: "human:owner",
      recentEvents,
      onError: () => {},
      onToast: () => {},
    })

  renderPagedTab([])
  await new Promise((r) => setTimeout(r, 20))
  expect(inboxRequests).toEqual([null])
  expect(pageHarness.findByTestId("peers-message-msg_p1")).not.toBeNull()

  const loadMoreBtn = pageHarness.findByTestId("peers-load-more-btn")
  expect(loadMoreBtn).not.toBeNull()
  loadMoreBtn.props.onClick()
  await new Promise((r) => setTimeout(r, 20))
  expect(inboxRequests).toEqual([null, "cur-2"])
  expect(pageHarness.findByTestId("peers-message-msg_p1")).not.toBeNull()
  expect(pageHarness.findByTestId("peers-message-msg_p2")).not.toBeNull()

  // Trigger unrelated parent re-renders with new inline callbacks and non-peer SSE frames
  renderPagedTab([{ tenantId: "tenant-a", seq: 20, eventId: "e20", eventType: "task.updated", payload: {} }])
  renderPagedTab([{ tenantId: "tenant-a", seq: 21, eventId: "e21", eventType: "execution.dispatched", payload: {} }])
  await new Promise((r) => setTimeout(r, 20))

  expect(inboxRequests).toEqual([null, "cur-2"])
  expect(pageHarness.findByTestId("peers-message-msg_p1")).not.toBeNull()
  expect(pageHarness.findByTestId("peers-message-msg_p2")).not.toBeNull()
  pageHarness.unmount()
})

test("F-02: applyCenterSseEvent matches Wave 1 HarnessDispatchService & HarnessRecoveryCoordinator payloads", () => {
  let state = createInitialCenterState("tenant-a")

  // 1. execution.dispatched (real Wave 1 payload omits status -> must default to READY, not RUNNING)
  state = applyCenterSseEvent(state, {
    tenantId: "tenant-a",
    seq: 201,
    eventId: "evt-disp-201",
    entityType: "EXECUTION",
    entityId: "exe_impl_201",
    eventType: "execution.dispatched",
    entityVersion: 1,
    payload: {
      executionId: "exe_impl_201",
      taskId: "task_201",
      executionKind: "IMPLEMENTATION",
      agentId: "coder-java",
      squadId: "core-squad",
      targetNodeId: "edge-1",
      requiredTags: ["java", "gpu"],
      targetModel: "gpt-4.1",
      eligibleNodeCount: 2,
    },
  })
  const implExec = state.executions.items.find((e) => e.executionId === "exe_impl_201")
  expect(implExec?.status).toBe("READY")
  expect(implExec?.executionKind).toBe("IMPLEMENTATION")
  expect(implExec?.agentId).toBe("coder-java")
  expect(implExec?.squadId).toBe("core-squad")
  expect(implExec?.targetNodeId).toBe("edge-1")
  expect(implExec?.requiredTags).toEqual(["java", "gpu"])
  expect(implExec?.targetModel).toBe("gpt-4.1")

  // 2. review.dispatched (real Wave 1 payload omits status & executionKind -> READY + REVIEW)
  state = applyCenterSseEvent(state, {
    tenantId: "tenant-a",
    seq: 202,
    eventId: "evt-rev-202",
    entityType: "EXECUTION",
    entityId: "exe_rev_202",
    eventType: "review.dispatched",
    entityVersion: 1,
    payload: {
      executionId: "exe_rev_202",
      taskId: "task_201",
      submissionId: "sub_202",
      submissionDigest: "sha256:digest202",
      reviewerAgentId: "reviewer-pro",
      excludedActors: ["agent:coder-java"],
      excludedNodeIds: ["edge-1"],
      targetNodeId: "edge-2",
      requiredTags: ["review", "java"],
    },
  })
  const revExec = state.executions.items.find((e) => e.executionId === "exe_rev_202")
  expect(revExec?.status).toBe("READY")
  expect(revExec?.executionKind).toBe("REVIEW")
  expect(revExec?.agentId).toBe("reviewer-pro")
  expect(revExec?.reviewSubmissionId).toBe("sub_202")
  expect(revExec?.reviewSubmissionDigest).toBe("sha256:digest202")
  expect(revExec?.targetNodeId).toBe("edge-2")
  expect(revExec?.requiredTags).toEqual(["review", "java"])
  expect(revExec?.excludedActors).toEqual(["agent:coder-java"])
  expect(revExec?.excludedNodeIds).toEqual(["edge-1"])

  // 3. Transition exe_impl_201 to RUNNING with worker/lease/node, then apply dispatch.recovered (REQUEUE)
  state = applyCenterSseEvent(state, {
    tenantId: "tenant-a",
    seq: 203,
    eventId: "evt-claim-203",
    entityType: "EXECUTION",
    entityId: "exe_impl_201",
    eventType: "execution.claimed",
    entityVersion: 2,
    payload: {
      executionId: "exe_impl_201",
      status: "RUNNING",
      workerId: "worker-edge-1",
      leaseId: "lease_203",
      nodeId: "edge-1",
      fencingToken: 7,
    },
  })
  expect(state.executions.items.find((e) => e.executionId === "exe_impl_201")?.status).toBe("RUNNING")

  state = applyCenterSseEvent(state, {
    tenantId: "tenant-a",
    seq: 204,
    eventId: "evt-rec-204",
    entityType: "EXECUTION",
    entityId: "exe_impl_201",
    eventType: "dispatch.recovered",
    entityVersion: 3,
    payload: {
      mode: "REQUEUE",
      requeued: true,
      markedUnknown: false,
      previousLeaseId: "lease_203",
      previousFencingToken: 7,
      previousWorkerId: "worker-edge-1",
      previousNodeId: "edge-1",
      newStatus: "READY",
      targetNodeId: null,
      requiredTags: ["java"],
      reason: "assigned fleet node heartbeat stale: edge-1",
    },
  })
  const requeued = state.executions.items.find((e) => e.executionId === "exe_impl_201")
  expect(requeued?.status).toBe("READY")
  expect(requeued?.workerId).toBeNull()
  expect(requeued?.leaseId).toBeNull()
  expect(requeued?.assignedNodeId).toBeNull()
  expect(requeued?.targetNodeId).toBeNull()
  expect(requeued?.requiredTags).toEqual(["java"])
  expect(requeued?.fencingToken).toBe(0)

  // 4. dispatch.recovered (MARK_UNKNOWN via payload.newStatus="UNKNOWN") transitions out of RUNNING
  state = applyCenterSseEvent(state, {
    tenantId: "tenant-a",
    seq: 205,
    eventId: "evt-claim-205",
    entityType: "EXECUTION",
    entityId: "exe_rev_202",
    eventType: "execution.claimed",
    entityVersion: 2,
    payload: { executionId: "exe_rev_202", status: "RUNNING", workerId: "worker-2", leaseId: "lease_205", nodeId: "edge-2" },
  })
  state = applyCenterSseEvent(state, {
    tenantId: "tenant-a",
    seq: 206,
    eventId: "evt-rec-206",
    entityType: "EXECUTION",
    entityId: "exe_rev_202",
    eventType: "dispatch.recovered",
    entityVersion: 3,
    payload: {
      mode: "MARK_UNKNOWN",
      requeued: false,
      markedUnknown: true,
      newStatus: "UNKNOWN",
      targetNodeId: "edge-2",
      requiredTags: ["review"],
      reason: "assigned fleet node is REVOKED: edge-2",
    },
  })
  const unknownExec = state.executions.items.find((e) => e.executionId === "exe_rev_202")
  expect(unknownExec?.status).toBe("UNKNOWN")
  expect(unknownExec?.workerId).toBeNull()
  expect(unknownExec?.leaseId).toBeNull()
  expect(unknownExec?.assignedNodeId).toBeNull()
  expect(unknownExec?.error).toBe("assigned fleet node is REVOKED: edge-2")
})

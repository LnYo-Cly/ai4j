import { expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import {
  HarnessCenterClient,
  drainSseBuffer,
  resolveCenterBaseUrl,
} from "../src/api/centerClient"
import { CenterApiError, isConflictErrorCode, parseCenterApiError } from "../src/api/centerTypes"
import { CenterAuthShell, inferCredentialsType } from "../src/components/control-plane/CenterAuthShell"
import { CenterLedgerPane } from "../src/components/control-plane/CenterLedgerPane"
import i18n from "../src/i18n"
import { en } from "../src/i18n/locales/en"
import { centerEn, centerZh } from "../src/i18n/locales/viewsCenter"
import { zhCN } from "../src/i18n/locales/zh-CN"
import {
  applyCenterSseEvent,
  buildWorkBlockerTree,
  createInitialCenterState,
  loadCenterProfiles,
  mergeCursorPage,
  recordCenterConflict,
  sanitizeCenterProfileForStorage,
  saveCenterProfiles,
} from "../src/lib/centerStore"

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

function makeSseStream(chunks) {
  const encoder = new TextEncoder()
  return new ReadableStream({
    start(controller) {
      for (const chunk of chunks) {
        controller.enqueue(encoder.encode(chunk))
      }
      controller.close()
    },
  })
}

test("1,200+ tasks cursor pagination merges cleanly with zero full-overview calls and live SSE patches", async () => {
  const totalTasks = 1240
  const pageSize = 200
  const allTasks = Array.from({ length: totalTasks }, (_, idx) => ({
    taskId: `task-${String(idx + 1).padStart(4, "0")}`,
    workId: idx < 600 ? "work-alpha" : "work-beta",
    scopeKey: "repo/center",
    title: `Center Task ${idx + 1}`,
    status: idx % 15 === 0 ? "BLOCKED" : idx % 5 === 0 ? "IN_REVIEW" : "ACTIVE",
    blockedReason: idx % 15 === 0 ? "Waiting for upstream artifact" : null,
    version: 1,
  }))

  const requestedUrls = []
  const client = new HarnessCenterClient({
    baseUrl: "https://center.team.internal",
    accessToken: "token-alpha",
    tenantId: "tenant-alpha",
    fetchImpl: async (input) => {
      const url = String(input)
      requestedUrls.push(url)
      const parsed = new URL(url)
      const offset = Number(parsed.searchParams.get("cursor") || "0")
      const limit = Number(parsed.searchParams.get("limit") || "50")
      const slice = allTasks.slice(offset, offset + limit)
      const nextOffset = offset + slice.length
      return makeJsonResponse({
        items: slice,
        nextCursor: nextOffset < allTasks.length ? String(nextOffset) : null,
        hasMore: nextOffset < allTasks.length,
        totalCount: allTasks.length,
      })
    },
  })

  let state = createInitialCenterState("tenant-alpha")
  let cursor = null
  let hasMore = true
  while (hasMore) {
    const page = await client.listTasks({ scope: "repo/center", cursor, limit: pageSize })
    state = {
      ...state,
      tasks: mergeCursorPage(state.tasks, page, (item) => item.taskId, state.tasks.loadedPages > 0),
    }
    cursor = page.nextCursor
    hasMore = page.hasMore
  }

  expect(state.tasks.items.length).toBe(totalTasks)
  expect(state.tasks.loadedPages).toBe(7)
  expect(requestedUrls.every((u) => !u.includes("/overview"))).toBe(true)

  // Live SSE incremental patch updates task-0001 in place without refetching all 1,240 tasks
  state = applyCenterSseEvent(state, {
    tenantId: "tenant-alpha",
    seq: 42,
    eventId: "evt-42",
    entityType: "TASK",
    entityId: "task-0001",
    eventType: "task.transitioned",
    entityVersion: 2,
    payload: { taskId: "task-0001", status: "DONE", blockedReason: "" },
  })
  const patched = state.tasks.items.find((t) => t.taskId === "task-0001")
  expect(patched?.status).toBe("DONE")
  expect(patched?.version).toBe(2)
  expect(state.lastEventSeq).toBe(42)
})

test("SSE Last-Event-ID / afterSeq reconnect resumes monotonically with dedup and tenant fence", async () => {
  const seenHeaders = []
  const seenUrls = []
  let connectCount = 0
  const timers = []

  const client = new HarnessCenterClient({
    baseUrl: "https://center.team.internal",
    accessToken: "token-a",
    tenantId: "tenant-a",
    setTimeoutFn: (cb) => {
      timers.push(cb)
      return timers.length
    },
    clearTimeoutFn: () => {},
    fetchImpl: async (input, init) => {
      connectCount += 1
      seenUrls.push(String(input))
      seenHeaders.push(init?.headers || {})
      if (connectCount === 1) {
        return new Response(
          makeSseStream([
            `id: 10\nevent: task.updated\ndata: ${JSON.stringify({
              tenantId: "tenant-a",
              seq: 10,
              eventId: "e-10",
              entityType: "TASK",
              entityId: "task-10",
              eventType: "task.updated",
              payload: { status: "ACTIVE", title: "Task 10" },
            })}\n\n`,
          ]),
          { status: 200, headers: { "Content-Type": "text/event-stream" } },
        )
      }
      // Second connection replays seq 10 (must be deduped), delivers seq 11 + a foreign tenant frame (must be fenced)
      return new Response(
        makeSseStream([
          `id: 10\nevent: task.updated\ndata: ${JSON.stringify({
            tenantId: "tenant-a",
            seq: 10,
            eventId: "e-10",
            entityType: "TASK",
            entityId: "task-10",
            eventType: "task.updated",
            payload: { status: "ACTIVE", title: "Task 10" },
          })}\n\n`,
          `id: 11\nevent: task.completed\ndata: ${JSON.stringify({
            tenantId: "tenant-a",
            seq: 11,
            eventId: "e-11",
            entityType: "TASK",
            entityId: "task-10",
            eventType: "task.completed",
            payload: { status: "DONE" },
          })}\n\n`,
          `id: 12\nevent: task.created\ndata: ${JSON.stringify({
            tenantId: "tenant-b",
            seq: 12,
            eventId: "e-12-foreign",
            entityType: "TASK",
            entityId: "task-foreign",
            eventType: "task.created",
            payload: { status: "ACTIVE", title: "Secret Tenant B Task" },
          })}\n\n`,
        ]),
        { status: 200, headers: { "Content-Type": "text/event-stream" } },
      )
    },
  })

  let state = createInitialCenterState("tenant-a")
  const statuses = []
  const handle = client.subscribeEvents({
    afterSeq: 0,
    onStatusChange: (s) => statuses.push(s),
    onEvent: (frame) => {
      state = applyCenterSseEvent(state, frame)
    },
  })

  // Flush first stream microtasks -> reconnect timer scheduled
  await Bun.sleep(20)
  expect(connectCount).toBe(1)
  expect(handle.getLastSeq()).toBe(10)
  expect(timers.length).toBeGreaterThan(0)

  // Fire scheduled reconnect -> must send Last-Event-ID: 10 and afterSeq=10
  timers.shift()()
  await Bun.sleep(20)
  handle.close()

  expect(connectCount).toBe(2)
  expect(seenHeaders[1]["Last-Event-ID"]).toBe("10")
  expect(seenUrls[1]).toContain("afterSeq=10")
  expect(state.lastEventSeq).toBe(11)
  expect(state.tasks.items.length).toBe(1)
  expect(state.tasks.items[0].status).toBe("DONE")
  expect(state.tasks.items.some((t) => t.taskId === "task-foreign")).toBe(false)
  expect(statuses).toContain("reconnecting")

  const drained = drainSseBuffer("id: 5\r\nevent: connected\r\ndata: {\"seq\":5}\r\n\r\npartial")
  expect(drained.events.length).toBe(1)
  expect(drained.events[0].id).toBe("5")
  expect(drained.remainder).toBe("partial")
})

test("Backend /api/auth/methods drives LOCAL_SINGLE_OWNER, PASSWORD_TOKEN, and OIDC_SSO shell with zero vendor hardcoding", async () => {
  const discoveryPayload = {
    multiTenant: true,
    minEdgeProtocolVersion: 1,
    currentEdgeProtocolVersion: 1,
    methods: [
      {
        providerId: "auth-local",
        displayName: "Local Single Owner",
        authMode: "LOCAL_SINGLE_OWNER",
        loginSupported: true,
        logoutSupported: false,
        tokenRevocationSupported: false,
        directorySupported: false,
        multiTenantSupported: false,
        loginFields: [],
        metadata: {},
      },
      {
        providerId: "auth-satoken",
        displayName: "Team Password Login",
        authMode: "PASSWORD_TOKEN",
        loginSupported: true,
        logoutSupported: true,
        tokenRevocationSupported: true,
        directorySupported: true,
        multiTenantSupported: true,
        loginFields: ["tenantId", "username", "password", "deviceId"],
        metadata: {},
      },
      {
        providerId: "auth-oidc",
        displayName: "Corporate OIDC SSO",
        authMode: "OIDC_SSO",
        loginSupported: true,
        logoutSupported: true,
        tokenRevocationSupported: true,
        directorySupported: true,
        multiTenantSupported: true,
        interactiveLoginUrl: "https://sso.corp.example/oauth2/authorize",
        issuer: "https://sso.corp.example",
        loginFields: ["token"],
        metadata: {},
      },
    ],
  }

  const client = new HarnessCenterClient({
    baseUrl: "https://center.team.internal",
    fetchImpl: async (input) => {
      if (String(input).endsWith("/api/auth/methods")) {
        return makeJsonResponse(discoveryPayload)
      }
      return makeJsonResponse({ errorCode: "NOT_FOUND" }, 404)
    },
  })
  const discovered = await client.discoverAuthMethods()
  expect(discovered.methods.map((m) => m.authMode)).toEqual([
    "LOCAL_SINGLE_OWNER",
    "PASSWORD_TOKEN",
    "OIDC_SSO",
  ])

  const profile = {
    id: "prod",
    name: "Prod Center",
    baseUrl: "https://center.team.internal",
    basePath: "/api/harness",
    providerId: "auth-satoken",
    isSameOrigin: false,
  }

  const htmlPassword = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <CenterAuthShell
        profiles={[profile]}
        activeProfile={profile}
        discovery={discovered}
        principal={null}
        onSelectProfile={() => {}}
        onSaveProfile={() => {}}
        onDiscover={() => {}}
        onLogin={() => {}}
      />
    </I18nextProvider>,
  )
  expect(htmlPassword).toContain("Local Single Owner")
  expect(htmlPassword).toContain("Team Password Login")
  expect(htmlPassword).toContain("Corporate OIDC SSO")
  expect(htmlPassword).toContain('name="tenantId"')
  expect(htmlPassword).toContain('name="username"')
  expect(htmlPassword).toContain('name="password"')
  expect(htmlPassword).toContain('name="deviceId"')

  const htmlOidc = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <CenterAuthShell
        profiles={[{ ...profile, providerId: "auth-oidc" }]}
        activeProfile={{ ...profile, providerId: "auth-oidc" }}
        discovery={discovered}
        principal={null}
        onSelectProfile={() => {}}
        onSaveProfile={() => {}}
        onDiscover={() => {}}
        onLogin={() => {}}
      />
    </I18nextProvider>,
  )
  expect(htmlOidc).toContain("https://sso.corp.example/oauth2/authorize")
  expect(htmlOidc).toContain("https://sso.corp.example")
})

test("Same-origin Web hosting URL resolution, Zero-Credential profile storage, Work blocker tree, and Conflict parsing", () => {
  // 1. Same-origin Web hosting resolution
  const sameOrigin = resolveCenterBaseUrl("", "/api/harness", {
    origin: "https://studio.corp.internal",
    protocol: "https:",
  })
  expect(sameOrigin.isSameOrigin).toBe(true)
  expect(sameOrigin.apiBaseUrl).toBe("https://studio.corp.internal/api/harness")

  const mem = new Map()
  const mockStorage = {
    getItem: (k) => mem.get(k) ?? null,
    setItem: (k, v) => mem.set(k, v),
  }
  const initialLoaded = loadCenterProfiles(mockStorage, {
    origin: "https://studio.corp.internal",
    protocol: "https:",
  })
  expect(initialLoaded.profiles[0].isSameOrigin).toBe(true)

  // Zero-Credential profile storage strips model keys & git tokens
  const polluted = {
    id: "p1",
    name: "Team",
    baseUrl: "https://center.team.internal",
    basePath: "/api/harness",
    apiKey: "dummy-key-value",
    gitToken: "dummy-git-value",
    password: "dummy-password",
  }
  const sanitized = sanitizeCenterProfileForStorage(polluted)
  expect("apiKey" in sanitized).toBe(false)
  expect("gitToken" in sanitized).toBe(false)
  expect("password" in sanitized).toBe(false)
  saveCenterProfiles([sanitized], "p1", mockStorage)
  expect(mem.get("ai4j:center:profiles:v1")).not.toContain("dummy-key-value")

  // 2. Work-to-Task Blocker Tree
  const tree = buildWorkBlockerTree(
    [{ workId: "work-1", title: "Release V1", status: "ACTIVE" }],
    [
      {
        taskId: "t-ok",
        workId: "work-1",
        title: "Healthy Task",
        status: "ACTIVE",
      },
      {
        taskId: "t-blocked",
        workId: "work-1",
        title: "Budget Tripped Task",
        status: "BLOCKED",
        budgetUsage: {
          totalTokens: 50000,
          totalCostUsd: 1.5,
          totalToolCalls: 20,
          totalWallTimeMs: 4000,
          totalSlices: 3,
          failedSlices: 3,
          consecutiveFailures: 3,
          circuitBroken: true,
          trippedReason: "Exceeded maxConsecutiveFailures=3",
        },
      },
    ],
    [{ executionId: "exe-1", taskId: "t-blocked", status: "FAILED", fencingToken: 4 }],
    {
      actorId: "owner-1",
      awaitingRuling: [
        {
          itemId: "esc-1",
          escalationId: "esc-1",
          kind: "ESCALATION",
          taskId: "t-blocked",
          question: "Approve higher budget cap?",
        },
      ],
      answeredPendingFollowUp: [],
    },
  )
  expect(tree.length).toBe(1)
  expect(tree[0].blockedCount).toBe(1)
  expect(tree[0].circuitBrokenCount).toBe(1)
  const blockedNode = tree[0].tasks.find((n) => n.task.taskId === "t-blocked")
  expect(blockedNode?.isBlocked).toBe(true)
  expect(blockedNode?.blockerReason).toContain("maxConsecutiveFailures")
  expect(blockedNode?.pendingRulings.length).toBe(1)

  // 3. Structured conflict alert parsing
  let state = createInitialCenterState("tenant-a")
  const staleErr = parseCenterApiError(409, {
    errorCode: "STALE_READ_SET",
    message: "execution exe-1 read stale fact-9",
  })
  const fencedErr = parseCenterApiError(409, {
    errorCode: "EPOCH_FENCED",
    message: "stale fencingToken=1",
  })
  const zeroCredErr = parseCenterApiError(400, {
    errorCode: "ZERO_CREDENTIAL_VIOLATION",
    message: "Forbidden credential field rejected",
  })
  const protoErr = parseCenterApiError(426, {
    errorCode: "PROTOCOL_VERSION_UNSUPPORTED",
    clientProtocolVersion: 0,
    minEdgeProtocolVersion: 1,
    upgradeGuidance: "Upgrade edge worker to protocol v1",
  })
  expect(protoErr).toBeInstanceOf(CenterApiError)
  state = recordCenterConflict(state, staleErr, "task-1")
  state = recordCenterConflict(state, fencedErr, "exe-1")
  state = recordCenterConflict(state, zeroCredErr, "task-2")
  state = recordCenterConflict(state, protoErr, "edge-1")

  const codes = state.conflicts.map((c) => c.code)
  expect(codes).toContain("STALE_READ_SET")
  expect(codes).toContain("EPOCH_FENCED")
  expect(codes).toContain("ZERO_CREDENTIAL_VIOLATION")
  expect(codes).toContain("PROTOCOL_VERSION_UNSUPPORTED")
  expect(state.conflicts.find((c) => c.code === "PROTOCOL_VERSION_UNSUPPORTED")?.upgradeGuidance).toBe(
    "Upgrade edge worker to protocol v1",
  )
})

test("centerZh and centerEn locales (and harness.nav.center) maintain strict 1:1 recursive key parity", () => {
  expect(collectLeafKeys(centerZh)).toEqual(collectLeafKeys(centerEn))
  expect(en.harness.nav.center.title).toBeTruthy()
  expect(zhCN.harness.nav.center.title).toBeTruthy()
  expect(collectLeafKeys(en.harness.nav)).toEqual(collectLeafKeys(zhCN.harness.nav))
})

test("F-04/F-05/N-01/N-02 regressions: valid AuthCredentials.Type, unclipped 100+ Work tasks, EventSource named events, and AUTH_SELF_REVIEW_DENIED", async () => {
  // F-04: inferCredentialsType never returns invalid 'OIDC' enum; only valid AuthCredentials.Type values
  const VALID_ENUMS = new Set(["LOCAL", "PASSWORD", "BEARER_TOKEN", "OIDC_JWT", "NODE_TOKEN", "CUSTOM"])
  const oidcManifest = {
    providerId: "corp-oidc",
    displayName: "Corp OIDC",
    authMode: "OIDC_SSO",
    loginSupported: true,
    logoutSupported: true,
    tokenRevocationSupported: true,
    directorySupported: true,
    multiTenantSupported: true,
    loginFields: ["tenantId", "code"],
    metadata: {},
  }
  const oidcWithToken = inferCredentialsType(oidcManifest, { token: "jwt-123" })
  const oidcWithoutToken = inferCredentialsType(oidcManifest, { code: "abc" })
  expect(oidcWithToken).toBe("OIDC_JWT")
  expect(oidcWithoutToken).toBe("CUSTOM")
  expect(oidcWithoutToken).not.toBe("OIDC")
  expect(VALID_ENUMS.has(oidcWithToken)).toBe(true)
  expect(VALID_ENUMS.has(oidcWithoutToken)).toBe(true)
  expect(
    inferCredentialsType({ ...oidcManifest, authMode: "LOCAL_SINGLE_OWNER" }, {}),
  ).toBe("LOCAL")
  expect(
    inferCredentialsType({ ...oidcManifest, authMode: "NODE_TOKEN" }, { token: "ntok" }),
  ).toBe("NODE_TOKEN")
  expect(
    inferCredentialsType({ ...oidcManifest, authMode: "PASSWORD_TOKEN" }, { username: "alice" }),
  ).toBe("PASSWORD")

  // F-05: CenterLedgerPane displays all 100 Page-1 tasks (not silently clipped at 60) and offers Show more / Show all for 125 tasks
  const manyTasks = Array.from({ length: 125 }, (_, i) => ({
    taskId: `t-${i + 1}`,
    workId: "w-big",
    title: `Task Item #${i + 1}`,
    status: "ACTIVE",
  }))
  const tree = buildWorkBlockerTree(
    [{ workId: "w-big", title: "Big Work", status: "ACTIVE" }],
    manyTasks,
    [],
    null,
  )
  const html = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <CenterLedgerPane
        blockerTree={tree}
        loadedTaskCount={125}
        loadedPages={2}
        hasMoreTasks={false}
        loadingPage={false}
        scopeFilter=""
        statusFilter=""
        selectedTask={null}
        selectedTaskExecs={[]}
        agenda={null}
        busyAction={null}
        onScopeChange={() => {}}
        onStatusChange={() => {}}
        onApplyFilters={() => {}}
        onSelectTask={() => {}}
        onLoadMoreTasks={() => {}}
        onSendSteer={async () => {}}
        onApproveSubmission={async () => {}}
        onRequestChanges={async () => {}}
        onAnswerEscalation={async () => {}}
      />
    </I18nextProvider>,
  )
  expect(html).toContain("Task Item #65")
  expect(html).toContain("Task Item #100")
  expect(html).toContain("125")

  // N-01: EventSource mode requests single-use SSE ticket (?ticket=, never ?token=) and subscribes to named Harness SSE events
  const listeners = new Map()
  let capturedUrl = ""
  const fakeEventSource = {
    onopen: null,
    onerror: null,
    addEventListener(type, cb) {
      listeners.set(type, cb)
    },
    close() {},
  }
  const received = []
  const client = new HarnessCenterClient({
    baseUrl: "https://center.example",
    accessToken: "tok",
    fetchImpl: async () =>
      new Response(JSON.stringify({ ticket: "sse-ticket-01" }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      }),
    eventSourceFactory: (url) => {
      capturedUrl = url
      return fakeEventSource
    },
  })
  const sub = client.subscribeEvents({
    preferEventSource: true,
    onEvent: (f) => received.push(f),
  })
  await new Promise((r) => setTimeout(r, 10))
  expect(capturedUrl).toContain("ticket=sse-ticket-01")
  expect(capturedUrl).not.toContain("token=")
  expect(listeners.has("task.created")).toBe(true)
  expect(listeners.has("fleet.node_approved")).toBe(true)
  listeners.get("task.created")({
    data: JSON.stringify({
      tenantId: "t1",
      seq: 7,
      eventId: "e7",
      entityType: "TASK",
      entityId: "t-7",
      eventType: "task.created",
      payload: { status: "ACTIVE" },
    }),
    lastEventId: "7",
  })
  expect(received.length).toBe(1)
  expect(received[0].eventType).toBe("task.created")
  expect(received[0].seq).toBe(7)
  sub.close()

  // N-02: Backend AUTH_SELF_REVIEW_DENIED recognized as highlighted conflict with dedicated localized hint
  expect(isConflictErrorCode("AUTH_SELF_REVIEW_DENIED")).toBe(true)
  expect(centerZh.center.conflicts.AUTH_SELF_REVIEW_DENIED).toBeTruthy()
  expect(centerEn.center.conflicts.AUTH_SELF_REVIEW_DENIED).toBeTruthy()
})

test("centerSse subscribes to steer.injected (not execution.steered) and patches target execution live", async () => {
  const listeners = new Map()
  let capturedUrl = ""
  const fakeEventSource = {
    onopen: null,
    onerror: null,
    addEventListener(type, cb) {
      listeners.set(type, cb)
    },
    close() {},
  }
  const received = []
  const client = new HarnessCenterClient({
    baseUrl: "https://hub.example",
    accessToken: "tok",
    tenantId: "tenant-alpha",
    fetchImpl: async () =>
      new Response(JSON.stringify({ ticket: "sse-ticket-02" }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      }),
    eventSourceFactory: (url) => {
      capturedUrl = url
      return fakeEventSource
    },
  })
  const sub = client.subscribeEvents({
    preferEventSource: true,
    onEvent: (frame) => received.push(frame),
  })
  await new Promise((r) => setTimeout(r, 10))
  expect(capturedUrl).toContain("ticket=sse-ticket-02")
  expect(capturedUrl).not.toContain("token=")

  expect(listeners.has("steer.injected")).toBe(true)
  expect(listeners.has("execution.steered")).toBe(false)

  listeners.get("steer.injected")({
    data: JSON.stringify({
      tenantId: "tenant-alpha",
      seq: 18,
      eventId: "evt_steer_18",
      entityType: "STEER",
      entityId: "steer_001",
      eventType: "steer.injected",
      entityVersion: 0,
      timestampEpochMs: 1730000180000,
      payload: {
        executionId: "exec_99",
        taskId: "task_42",
        expectedVersion: 3,
        instructions: "Focus on Java 8 compatibility",
      },
    }),
    lastEventId: "18",
  })

  expect(received.length).toBe(1)
  expect(received[0].eventType).toBe("steer.injected")
  expect(received[0].seq).toBe(18)

  let state = createInitialCenterState("tenant-alpha")
  state = {
    ...state,
    executions: mergeCursorPage(
      state.executions,
      {
        items: [
          {
            executionId: "exec_99",
            taskId: "task_42",
            status: "RUNNING",
            version: 3,
            updatedAtEpochMs: 1730000100000,
          },
        ],
        nextCursor: null,
        hasMore: false,
      },
      (e) => e.executionId,
      false,
    ),
  }

  state = applyCenterSseEvent(state, received[0])
  expect(state.lastEventSeq).toBe(18)
  expect(state.recentEvents[0].eventType).toBe("steer.injected")
  expect(state.executions.items.length).toBe(1)
  expect(state.executions.items[0].executionId).toBe("exec_99")
  expect(state.executions.items[0].version).toBe(4)
  expect(state.executions.items[0].updatedAtEpochMs).toBe(1730000180000)
  sub.close()
})

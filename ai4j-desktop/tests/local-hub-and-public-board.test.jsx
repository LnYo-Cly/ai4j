import { expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { HarnessCenterClient } from "../src/api/centerClient"
import { LocalHubCard } from "../src/components/control-plane/LocalHubCard"
import { PublicHarnessBoardView } from "../src/components/control-plane/PublicHarnessBoardView"
import { WebHostedHubShell } from "../src/components/control-plane/WebHostedHubShell"
import i18n from "../src/i18n"
import { localHubEn, localHubZh } from "../src/i18n/localHubLocales"
import {
  isSameOriginWebHostedCandidate,
  probeSameOriginHub,
} from "../src/lib/webHostedHub"
import {
  createDefaultLocalHubTransport,
  fetchLocalHubStatus,
  startLocalHub,
  stopLocalHub,
} from "../src/services/localHubClient"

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

const SAMPLE_PUBLIC_BOARD = {
  enabled: true,
  title: "AI4J Open Roadmap",
  tenantId: "public-oss",
  generatedAtEpochMs: 1730000500000,
  summary: {
    totalWorks: 2,
    activeTasks: 1,
    inReviewTasks: 1,
    doneTasks: 1,
  },
  works: [
    { id: "work-1", title: "Harness Hub M1", status: "ACTIVE", updatedAtEpochMs: 1730000400000 },
    { id: "work-2", title: "Studio Desktop Polish", status: "DONE", updatedAtEpochMs: 1730000300000 },
  ],
  tasks: [
    {
      id: "task-101",
      workId: "work-1",
      title: "Standalone Hub JAR",
      status: "ACTIVE",
      priority: 1,
      updatedAtEpochMs: 1730000450000,
    },
    {
      id: "task-102",
      workId: "work-1",
      title: "Public Read-Only Board UI",
      status: "IN_REVIEW",
      priority: 2,
      updatedAtEpochMs: 1730000460000,
    },
    {
      id: "task-103",
      workId: "work-2",
      title: "Fix steer.injected SSE",
      status: "DONE",
      priority: 1,
      updatedAtEpochMs: 1730000470000,
    },
  ],
}

test("localHubZh and localHubEn maintain strict 1:1 locale key parity", () => {
  expect(collectLeafKeys(localHubZh)).toEqual(collectLeafKeys(localHubEn))
  expect(i18n.exists("localHub.title")).toBe(true)
  expect(i18n.exists("publicBoard.signInToConsole")).toBe(true)
  expect(i18n.exists("webHub.brandTitle")).toBe(true)
})

test("localHubClient calls GET /hub/status, POST /hub/start, and POST /hub/stop with bearer token", async () => {
  const calls = []
  const transport = createDefaultLocalHubTransport({
    baseUrl: "http://127.0.0.1:4199/api",
    token: "hub-secret-tok",
    fetchImpl: async (url, init) => {
      calls.push({ url: String(url), method: init?.method, auth: init?.headers?.Authorization })
      if (String(url).endsWith("/hub/status")) {
        return new Response(
          JSON.stringify({
            ok: true,
            state: "STOPPED",
            installed: true,
            running: false,
            healthy: false,
            port: 8080,
            hubUrl: "http://127.0.0.1:8080",
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        )
      }
      if (String(url).endsWith("/hub/start")) {
        return new Response(
          JSON.stringify({
            ok: true,
            state: "RUNNING",
            installed: true,
            running: true,
            healthy: true,
            port: 18080,
            pid: 5521,
            hubUrl: "http://127.0.0.1:18080",
            lanUrl: "http://192.168.1.10:18080",
            readinessEndpoint: "/actuator/health/readiness",
            localEdgeRegistered: true,
            peerJoinCommand: "ai4j-cli serve --fleet-center http://192.168.1.10:18080 --fleet-token <NODE_TOKEN>",
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        )
      }
      return new Response(
        JSON.stringify({
          ok: true,
          state: "STOPPED",
          installed: true,
          running: false,
          healthy: false,
          port: 18080,
          hubUrl: "http://127.0.0.1:18080",
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      )
    },
  })

  const s0 = await fetchLocalHubStatus(transport)
  expect(s0.state).toBe("STOPPED")
  const s1 = await startLocalHub(transport, { port: 18080, noUi: false })
  expect(s1.state).toBe("RUNNING")
  expect(s1.pid).toBe(5521)
  expect(s1.localEdgeRegistered).toBe(true)
  const s2 = await stopLocalHub(transport)
  expect(s2.state).toBe("STOPPED")
  expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
    "GET http://127.0.0.1:4199/api/hub/status",
    "POST http://127.0.0.1:4199/api/hub/start",
    "POST http://127.0.0.1:4199/api/hub/stop",
  ])
  expect(calls[0].auth).toBe("Bearer hub-secret-tok")
})

test("LocalHubCard renders UNAVAILABLE install guidance and RUNNING peer onboarding block", () => {
  const missingHtml = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <LocalHubCard
        initialStatus={{
          state: "UNAVAILABLE",
          installed: false,
          running: false,
          healthy: false,
          port: 8080,
          noUi: false,
          hubUrl: "http://127.0.0.1:8080",
          installGuidance: "Set AI4J_HARNESS_HUB_JAR=/opt/ai4j-harness-hub.jar",
        }}
      />
    </I18nextProvider>,
  )
  expect(missingHtml).toContain('data-testid="local-hub-card"')
  expect(missingHtml).toContain('data-testid="local-hub-unavailable-hint"')
  expect(missingHtml).toContain("AI4J_HARNESS_HUB_JAR=/opt/ai4j-harness-hub.jar")
  expect(missingHtml).not.toContain('data-testid="local-hub-peer-guide"')

  const runningHtml = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <LocalHubCard
        initialStatus={{
          state: "RUNNING",
          installed: true,
          running: true,
          healthy: true,
          port: 18080,
          dataDir: "/var/lib/ai4j-hub",
          noUi: false,
          pid: 9410,
          hubUrl: "http://127.0.0.1:18080",
          lanUrl: "http://10.0.0.15:18080",
          readinessEndpoint: "/actuator/health/readiness",
          localEdgeRegistered: true,
          peerJoinCommand: "ai4j-cli serve --fleet-center http://10.0.0.15:18080 --fleet-token <NODE_TOKEN>",
        }}
        onConnectLocalHub={() => {}}
      />
    </I18nextProvider>,
  )
  expect(runningHtml).toContain('data-testid="local-hub-peer-guide"')
  expect(runningHtml).toContain('data-testid="local-hub-connect-btn"')
  expect(runningHtml).toContain("http://10.0.0.15:18080")
  expect(runningHtml).toContain("9410")
  expect(runningHtml).toContain("/var/lib/ai4j-hub")
})

test("HarnessCenterClient.fetchPublicBoard handles 200 payload and 404 disabled fallback", async () => {
  const enabledClient = new HarnessCenterClient({
    baseUrl: "https://hub.oss.example",
    fetchImpl: async (url) => {
      expect(String(url)).toBe("https://hub.oss.example/api/public/harness/board")
      return new Response(JSON.stringify(SAMPLE_PUBLIC_BOARD), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      })
    },
  })
  const board = await enabledClient.fetchPublicBoard()
  expect(board).not.toBeNull()
  expect(board.title).toBe("AI4J Open Roadmap")
  expect(board.summary.totalWorks).toBe(2)
  expect(board.tasks.length).toBe(3)

  const disabledClient = new HarnessCenterClient({
    baseUrl: "https://hub.private.example",
    fetchImpl: async () => new Response("", { status: 404 }),
  })
  const none = await disabledClient.fetchPublicBoard()
  expect(none).toBeNull()
})

test("PublicHarnessBoardView and WebHostedHubShell render public board and smooth 404 auth fallback", () => {
  const boardHtml = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <PublicHarnessBoardView board={SAMPLE_PUBLIC_BOARD} onOpenSignIn={() => {}} />
    </I18nextProvider>,
  )
  expect(boardHtml).toContain('data-testid="public-board-view"')
  expect(boardHtml).toContain('data-testid="public-board-sign-in-btn"')
  expect(boardHtml).toContain("AI4J Open Roadmap")
  expect(boardHtml).toContain("Standalone Hub JAR")
  expect(boardHtml).toContain("Public Read-Only Board UI")

  const webHostedWithBoard = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <WebHostedHubShell initialPublicBoard={SAMPLE_PUBLIC_BOARD} />
    </I18nextProvider>,
  )
  expect(webHostedWithBoard).toContain('data-testid="web-hosted-hub-shell"')
  expect(webHostedWithBoard).toContain('data-testid="public-board-view"')
  expect(webHostedWithBoard).not.toContain('data-testid="local-hub-card"')

  const webHostedWithoutBoard = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <WebHostedHubShell
        initialPublicBoard={null}
        initialAuthDiscovery={{
          methods: [
            {
              providerId: "local",
              displayName: "Local Owner",
              authMode: "LOCAL_SINGLE_OWNER",
              loginSupported: true,
              logoutSupported: true,
              tokenRevocationSupported: true,
              directorySupported: false,
              multiTenantSupported: false,
              loginFields: [],
              metadata: {},
            },
          ],
          multiTenant: false,
          minEdgeProtocolVersion: 1,
          currentEdgeProtocolVersion: 1,
        }}
      />
    </I18nextProvider>,
  )
  expect(webHostedWithoutBoard).toContain('data-testid="center-auth-shell"')
  expect(webHostedWithoutBoard).not.toContain('data-testid="public-board-view"')
  expect(webHostedWithoutBoard).not.toContain('data-testid="local-hub-card"')
})

test("webHostedHub detects same-origin Hub vs Tauri vs local ai4j-cli serve cleanly", async () => {
  expect(
    isSameOriginWebHostedCandidate({
      tauriBridge: { invoke: async () => undefined },
      location: { origin: "http://127.0.0.1:8080", protocol: "http:" },
    }),
  ).toBe(false)

  expect(
    isSameOriginWebHostedCandidate({
      __AI4J_BOOTSTRAP__: { baseUrl: "/api", authMode: "cookie" },
      location: { origin: "http://127.0.0.1:4199", protocol: "http:" },
    }),
  ).toBe(false)

  const hubWin = { location: { origin: "https://hub.team.internal", protocol: "https:" } }
  expect(isSameOriginWebHostedCandidate(hubWin)).toBe(true)

  const detected = await probeSameOriginHub({
    win: hubWin,
    fetchImpl: async (url) => {
      if (String(url).endsWith("/api/auth/methods")) {
        return new Response(
          JSON.stringify({ methods: [], multiTenant: true, minEdgeProtocolVersion: 1, currentEdgeProtocolVersion: 1 }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        )
      }
      return new Response(JSON.stringify(SAMPLE_PUBLIC_BOARD), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      })
    },
  })
  expect(detected.isHubHost).toBe(true)
  expect(detected.publicBoard?.title).toBe("AI4J Open Roadmap")

  const hubNoPublicBoard = await probeSameOriginHub({
    win: hubWin,
    fetchImpl: async (url) => {
      if (String(url).endsWith("/api/auth/methods")) {
        return new Response(
          JSON.stringify({ methods: [], multiTenant: true, minEdgeProtocolVersion: 1, currentEdgeProtocolVersion: 1 }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        )
      }
      return new Response(JSON.stringify({ enabled: false, errorCode: "PUBLIC_BOARD_DISABLED" }), {
        status: 404,
        headers: { "Content-Type": "application/json" },
      })
    },
  })
  expect(hubNoPublicBoard.isHubHost).toBe(true)
  expect(hubNoPublicBoard.publicBoard).toBeNull()

  const studioWorkbenchHost = await probeSameOriginHub({
    win: hubWin,
    fetchImpl: async (url) => {
      if (String(url).endsWith("/api/auth/methods")) {
        return new Response(
          JSON.stringify({ methods: [], multiTenant: true, minEdgeProtocolVersion: 1, currentEdgeProtocolVersion: 1 }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        )
      }
      if (String(url).endsWith("/api/mesh/status")) {
        return new Response(JSON.stringify({ ok: true, state: "STOPPED" }), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        })
      }
      return new Response(JSON.stringify({ errorCode: "NOT_FOUND" }), {
        status: 404,
        headers: { "Content-Type": "application/json" },
      })
    },
  })
  expect(studioWorkbenchHost.isHubHost).toBe(false)

  const notHub = await probeSameOriginHub({
    win: hubWin,
    fetchImpl: async () => new Response("<html>not found</html>", { status: 404, headers: { "Content-Type": "text/html" } }),
  })
  expect(notHub.isHubHost).toBe(false)
})

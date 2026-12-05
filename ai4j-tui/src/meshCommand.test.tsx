import { testRender } from "@opentui/solid"
import { expect, test } from "bun:test"
import { parseCenterSlashCommand } from "./client/centerCommands.js"
import { executeCenterSlashCommand } from "./client/centerRuntimeController.js"
import {
  createDaemonMeshTransport,
  executeMeshSlashCommand,
  parseMeshSlashCommand,
  type MeshTransport,
  type TuiMeshStatus,
} from "./commands/meshCommand.js"
import { CenterDualPaneInspector } from "./components/CenterDualPaneInspector.js"
import { getThemeByName } from "./theme/themes.js"

test("parseMeshSlashCommand parses /mesh, /mesh status, /mesh on, /mesh off, and invalid subcommands", () => {
  expect(parseMeshSlashCommand("/mesh")).toEqual({ kind: "mesh", action: "status" })
  expect(parseMeshSlashCommand("/mesh status")).toEqual({ kind: "mesh", action: "status" })
  expect(parseMeshSlashCommand("/mesh off")).toEqual({ kind: "mesh", action: "off" })
  expect(
    parseMeshSlashCommand("/mesh on prod-mesh --peer tcp://1.2.3.4:11010 --ipv4 10.144.144.1/24 --secret-env TEAM_SECRET"),
  ).toEqual({
    kind: "mesh",
    action: "on",
    networkName: "prod-mesh",
    peers: ["tcp://1.2.3.4:11010"],
    virtualIpv4: "10.144.144.1/24",
    networkSecretEnvRef: "TEAM_SECRET",
  })
  expect(parseMeshSlashCommand("/mesh bogus")).toEqual({
    kind: "mesh",
    action: "usage",
    rawArg: "bogus",
  })
  expect(parseCenterSlashCommand("/mesh on studio-net")).toEqual({
    kind: "mesh",
    action: "on",
    networkName: "studio-net",
    peers: undefined,
    virtualIpv4: undefined,
    networkSecretEnvRef: undefined,
  })
})

test("executeMeshSlashCommand handles status, on/off toggles, and UNAVAILABLE degradation", async () => {
  let state: TuiMeshStatus = {
    state: "STOPPED",
    installed: true,
    enabled: false,
    healthy: false,
    version: "easytier-core 2.2.4",
    networkName: "studio-mesh",
    networkSecretEnvRef: "AI4J_EASYTIER_SECRET",
    secretConfigured: true,
    peers: [],
  }
  const updates: TuiMeshStatus[] = []
  const transport: MeshTransport = {
    async getStatus() {
      return state
    },
    async toggle(opts) {
      if (opts.enabled) {
        state = {
          ...state,
          state: "CONNECTED",
          enabled: true,
          healthy: true,
          networkName: opts.networkName || state.networkName,
          virtualIpv4: opts.virtualIpv4 || "10.144.144.1",
          pid: 7788,
          peers: [
            { peerId: "1", hostname: "local-node", ipv4: "10.144.144.1", cost: "Local", local: true },
            { peerId: "2", hostname: "worker-gpu", ipv4: "10.144.144.2", cost: "p2p", latencyMs: 6.5, tunnelProto: "udp" },
          ],
        }
      } else {
        state = { ...state, state: "STOPPED", enabled: false, healthy: false, pid: null, peers: [] }
      }
      return state
    },
  }

  const onRes = await executeCenterSlashCommand(parseCenterSlashCommand("/mesh on studio-mesh")!, {
    client: null,
    profile: null,
    overview: null,
    liveState: { works: [], tasks: [], executions: [], agenda: null, sseStatus: "disconnected", lastSeq: 0 },
    pendingDeviceAuth: null,
    onOpenDualPane: () => {},
    onSessionUpdated: () => {},
    onPendingDeviceAuth: () => {},
    meshTransport: transport,
    onMeshStatusUpdated: (s) => updates.push(s),
  })
  expect(onRes.level).toBe("success")
  expect(onRes.text).toContain("CONNECTED")
  expect(onRes.text).toContain("10.144.144.1")
  expect(onRes.text).toContain("worker-gpu")
  expect(updates.length).toBe(1)

  const offRes = await executeMeshSlashCommand({ kind: "mesh", action: "off" }, { transport })
  expect(offRes.level).toBe("success")
  expect(offRes.text).toContain("STOPPED")

  // Graceful UNAVAILABLE degradation
  const unavailableTransport: MeshTransport = {
    async getStatus() {
      return {
        state: "UNAVAILABLE",
        installed: false,
        enabled: false,
        healthy: false,
        peers: [],
        message: "easytier-core binary was not found on this host.",
        installGuidance: "Install EasyTier from https://github.com/EasyTier/EasyTier/releases",
      }
    },
    async toggle() {
      return this.getStatus()
    },
  }
  const unavailRes = await executeMeshSlashCommand(
    { kind: "mesh", action: "status" },
    { transport: unavailableTransport },
  )
  expect(unavailRes.level).toBe("info")
  expect(unavailRes.text).toContain("UNAVAILABLE")
  expect(unavailRes.text).toContain("EasyTier/releases")
})

test("createDaemonMeshTransport calls /api/mesh/* with Bearer token", async () => {
  const seen: Array<{ url: string; method?: string; auth?: string }> = []
  const transport = createDaemonMeshTransport(
    () => ({ baseUrl: "http://127.0.0.1:4199", token: "tok-123" }),
    (async (url: string | URL | Request, init?: RequestInit) => {
      const headers = (init?.headers ?? {}) as Record<string, string>
      seen.push({ url: String(url), method: init?.method, auth: headers.Authorization })
      return new Response(
        JSON.stringify({ ok: true, state: "STOPPED", installed: true, enabled: false, healthy: false, peers: [] }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      )
    }) as typeof fetch,
  )

  const res = await transport.getStatus()
  expect(res.state).toBe("STOPPED")
  expect(seen[0]).toEqual({
    url: "http://127.0.0.1:4199/api/mesh/status",
    method: "GET",
    auth: "Bearer tok-123",
  })
})

test("CenterDualPaneInspector renders EasyTier Mesh status and peers in fleet section", async () => {
  const theme = getThemeByName("studio-dark")
  const setup = await testRender(
    () => (
      <CenterDualPaneInspector
        section="fleet"
        theme={theme}
        selectedTask={null}
        selectedAgendaItem={null}
        selectedWork={null}
        selectedNode={{ nodeId: "edge-mac-01", status: "ACTIVE", activeExecutions: 1, maxConcurrentExecutions: 4 }}
        allTasks={[]}
        meshStatus={{
          state: "CONNECTED",
          installed: true,
          enabled: true,
          healthy: true,
          networkName: "studio-mesh",
          virtualIpv4: "10.144.144.5",
          peers: [
            { peerId: "p1", hostname: "edge-mac-01", ipv4: "10.144.144.5", local: true },
            { peerId: "p2", hostname: "center-pg-01", ipv4: "10.144.144.1", latencyMs: 7.4 },
          ],
        }}
      />
    ),
    { width: 96, height: 22 },
  )
  await setup.renderOnce()
  const frame = setup.captureCharFrame()
  expect(frame).toContain("Node edge-mac-01")
  expect(frame).toContain("EasyTier Mesh: [CONNECTED]")
  expect(frame).toContain("10.144.144.5")
  expect(frame).toContain("center-pg-01")
  setup.renderer.destroy()
})

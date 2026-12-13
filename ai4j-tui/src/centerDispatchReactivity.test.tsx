import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { TuiCenterClient, type TuiCenterSseFrame, type TuiSseStatus } from "./client/centerClient.js"
import { TuiCenterM2Client } from "./client/centerDispatchClient.js"
import {
  applyCenterM2SseEvent,
  syncCenterM2SseIncrementally,
  type CenterM2LiveState,
} from "./client/centerRuntimeController.js"
import { HarnessCenterDualPane } from "./components/HarnessCenterDualPane.js"
import { getThemeByName } from "./theme/themes.js"

function jsonResp(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  })
}

describe("OpenTUI M2 SolidJS reactivity & SSE patch regressions (F-01, F-02, F-03, F-04)", () => {
  test("F-01: empty packages and empty PeerInbox fetch at most once without infinite loops or keypress re-fetches", async () => {
    const counts = { agents: 0, squads: 0, peers: 0 }
    const m2Client = new TuiCenterM2Client({
      baseUrl: "https://center.m2.example",
      accessToken: "jwt-1",
      tenantId: "t1",
      fetchImpl: (async (input: string | URL | Request) => {
        const url = String(input)
        if (url.includes("/packages/agents")) {
          counts.agents += 1
          return jsonResp({ tenantId: "t1", packages: [], count: 0 })
        }
        if (url.includes("/packages/squads")) {
          counts.squads += 1
          return jsonResp({ tenantId: "t1", packages: [], count: 0 })
        }
        if (url.includes("/peers/inbox")) {
          counts.peers += 1
          return jsonResp({ items: [], nextCursor: null, hasMore: false })
        }
        return jsonResp({})
      }) as typeof fetch,
    })

    const setup = await testRender(
      () => (
        <HarnessCenterDualPane
          open={true}
          theme={getThemeByName("opencode")}
          profile={{ name: "prod", url: "https://center.m2.example", basePath: "/api/harness", tenantId: "t1" }}
          client={null}
          m2Client={m2Client}
          onClose={() => {}}
        />
      ),
      { width: 132, height: 34 },
    )

    try {
      await setup.renderOnce()
      expect(counts).toEqual({ agents: 0, squads: 0, peers: 0 })

      // Switch to Dispatch with empty [] server response and press j/k/f repeatedly
      setup.mockInput.pressKey("d")
      await Bun.sleep(30)
      setup.mockInput.pressKey("j")
      setup.mockInput.pressKey("k")
      setup.mockInput.pressKey("f")
      setup.mockInput.pressKey("f")
      await Bun.sleep(40)
      await setup.renderOnce()
      expect(counts.agents).toBe(1)
      expect(counts.squads).toBe(1)

      // Switch to Peers with empty [] server response and press j/k/f repeatedly
      setup.mockInput.pressKey("i")
      await Bun.sleep(30)
      setup.mockInput.pressKey("j")
      setup.mockInput.pressKey("k")
      setup.mockInput.pressKey("f")
      setup.mockInput.pressKey("f")
      await Bun.sleep(40)
      await setup.renderOnce()
      expect(counts.peers).toBe(1)

      // Switching back to Dispatch does not re-fetch already-loaded empty lists
      setup.mockInput.pressKey("d")
      await Bun.sleep(30)
      expect(counts).toEqual({ agents: 1, squads: 1, peers: 1 })

      // Explicit 'r' refresh DOES reload packages cleanly once
      setup.mockInput.pressKey("r")
      await Bun.sleep(30)
      expect(counts.agents).toBe(2)
      expect(counts.squads).toBe(2)
    } finally {
      setup.renderer.destroy()
    }
  })

  test("F-02: incoming seq > 0 M2 SSE events do not tear down SSE or re-poll /works and /tasks", async () => {
    const httpCounts = { works: 0, tasks: 0, executions: 0, agenda: 0, nodes: 0, agents: 0, squads: 0, peers: 0 }
    let subscribeCalls = 0
    let closeCalls = 0
    const sseHandlers: {
      onEvent?: (frame: TuiCenterSseFrame) => void
      onStatus?: (status: TuiSseStatus) => void
    } = {}

    const client = new TuiCenterClient({
      baseUrl: "https://center.m2.example",
      accessToken: "jwt-live",
      tenantId: "t1",
      fetchImpl: (async (input: string | URL | Request) => {
        const url = String(input)
        if (url.includes("/works")) {
          httpCounts.works += 1
          return jsonResp({ items: [{ workId: "w-1", title: "M3 Parity", status: "ACTIVE" }], nextCursor: null, hasMore: false })
        }
        if (url.includes("/tasks")) {
          httpCounts.tasks += 1
          return jsonResp({ items: [{ taskId: "t-1", title: "Verify SSE", status: "ACTIVE" }], nextCursor: null, hasMore: false })
        }
        if (url.includes("/executions")) {
          httpCounts.executions += 1
          return jsonResp({ items: [], nextCursor: null, hasMore: false })
        }
        if (url.includes("/agenda")) {
          httpCounts.agenda += 1
          return jsonResp({ actorId: "owner", awaitingRuling: [], answeredPendingFollowUp: [] })
        }
        if (url.includes("/nodes")) {
          httpCounts.nodes += 1
          return jsonResp([])
        }
        if (url.includes("/packages/agents")) {
          httpCounts.agents += 1
          return jsonResp({ tenantId: "t1", packages: [{ blueprintId: "bp-1", name: "coder", version: 2, model: "gpt-4o", active: true }], count: 1 })
        }
        if (url.includes("/packages/squads")) {
          httpCounts.squads += 1
          return jsonResp({ tenantId: "t1", packages: [], count: 0 })
        }
        if (url.includes("/peers/inbox")) {
          httpCounts.peers += 1
          return jsonResp({ items: [], nextCursor: null, hasMore: false })
        }
        return jsonResp({})
      }) as typeof fetch,
    })

    // Spy on subscribeEvents without altering TuiCenterClient public API
    client.subscribeEvents = (opts) => {
      subscribeCalls += 1
      sseHandlers.onEvent = opts.onEvent
      sseHandlers.onStatus = opts.onStatus
      opts.onStatus?.("connected")
      return {
        close: () => {
          closeCalls += 1
        },
        getLastSeq: () => 0,
      }
    }

    const setup = await testRender(
      () => (
        <HarnessCenterDualPane
          open={true}
          theme={getThemeByName("opencode")}
          profile={{ name: "prod", url: "https://center.m2.example", basePath: "/api/harness", tenantId: "t1", accessToken: "jwt-live" }}
          client={client}
          onClose={() => {}}
        />
      ),
      { width: 132, height: 34 },
    )

    try {
      await Bun.sleep(30)
      await setup.renderOnce()
      expect(subscribeCalls).toBe(1)
      expect(closeCalls).toBe(0)
      expect(httpCounts.works).toBe(1)
      expect(httpCounts.tasks).toBe(1)

      sseHandlers.onStatus?.("connected")
      sseHandlers.onEvent?.({
        tenantId: "t1",
        seq: 1,
        eventId: "ev-1",
        entityType: "AGENT_BLUEPRINT",
        entityId: "bp-1",
        eventType: "package.installed",
        payload: { name: "coder", version: 2 },
      })
      sseHandlers.onEvent?.({
        tenantId: "t1",
        seq: 2,
        eventId: "ev-2",
        entityType: "EXECUTION",
        entityId: "exe-22",
        eventType: "execution.dispatched",
        payload: { taskId: "t-1", status: "READY", agentId: "coder" },
      })
      sseHandlers.onEvent?.({
        tenantId: "t1",
        seq: 3,
        eventId: "ev-3",
        entityType: "PEER_MESSAGE",
        entityId: "pm-33",
        eventType: "peer.message.created",
        payload: { messageId: "pm-33", senderActorId: "node-a", recipientActorId: "node-b", body: "ping" },
      })

      await Bun.sleep(40)
      await setup.renderOnce()

      // SSE connection stayed open (exactly 1 subscribe, 0 closes) and /works + /tasks were NEVER re-polled
      expect(subscribeCalls).toBe(1)
      expect(closeCalls).toBe(0)
      expect(httpCounts.works).toBe(1)
      expect(httpCounts.tasks).toBe(1)
      expect(setup.captureCharFrame()).toContain("#3")
    } finally {
      setup.renderer.destroy()
    }
    expect(closeCalls).toBe(1)
  })

  test("F-03 & F-04: partial package refresh preserves failed side and package.installed preserves existing model/capabilities", async () => {
    // F-04: package.installed omitting model & capabilities preserves existing agent metadata
    const initial: CenterM2LiveState = {
      agentPackages: [
        {
          blueprintId: "bp-1",
          name: "coder",
          version: 1,
          model: "gpt-4o",
          capabilities: ["java", "review"],
          active: true,
        },
      ],
      squadPackages: [
        {
          squadPackageId: "sq-1",
          name: "core",
          version: 1,
          leaderAgentId: "coder",
          memberAgentIds: ["coder", "auditor"],
          requiredTags: ["jdk8"],
          active: true,
        },
      ],
      peerMessages: [],
      executions: [],
      lastSeq: 5,
    }

    const agentPatch = applyCenterM2SseEvent(
      initial,
      {
        tenantId: "t1",
        seq: 6,
        eventId: "ev-6",
        entityType: "AGENT_BLUEPRINT",
        entityId: "bp-1",
        eventType: "package.installed",
        payload: { name: "coder", version: 2 },
      },
      "t1",
    )
    expect(agentPatch.state.agentPackages[0]?.version).toBe(2)
    expect(agentPatch.state.agentPackages[0]?.model).toBe("gpt-4o")
    expect(agentPatch.state.agentPackages[0]?.capabilities).toEqual(["java", "review"])

    const squadPatch = applyCenterM2SseEvent(
      agentPatch.state,
      {
        tenantId: "t1",
        seq: 7,
        eventId: "ev-7",
        entityType: "SQUAD_PACKAGE",
        entityId: "sq-1",
        eventType: "package.installed",
        payload: { packageType: "SQUAD", name: "core", version: 3 },
      },
      "t1",
    )
    expect(squadPatch.state.squadPackages[0]?.version).toBe(3)
    expect(squadPatch.state.squadPackages[0]?.leaderAgentId).toBe("coder")
    expect(squadPatch.state.squadPackages[0]?.memberAgentIds).toEqual(["coder", "auditor"])
    expect(squadPatch.state.squadPackages[0]?.requiredTags).toEqual(["jdk8"])

    // F-03: partial refresh failure (squads fails, agents succeeds) passes undefined for squads so existing squads stay intact
    let currentAgents = initial.agentPackages
    let currentSquads = initial.squadPackages
    const partialClient = new TuiCenterM2Client({
      baseUrl: "https://center.m2.example",
      accessToken: "jwt-1",
      tenantId: "t1",
      fetchImpl: (async (input: string | URL | Request) => {
        if (String(input).includes("/packages/agents")) {
          return jsonResp({
            tenantId: "t1",
            packages: [{ blueprintId: "bp-1", name: "coder", version: 2, model: "gpt-4o", active: true }],
            count: 1,
          })
        }
        return jsonResp({ errorCode: "UPSTREAM_UNAVAILABLE", message: "squads error" }, 503)
      }) as typeof fetch,
    })

    let observedArgs: Array<[unknown, unknown]> = []
    await syncCenterM2SseIncrementally({
      patch: agentPatch,
      activeSection: "dispatch",
      m2Client: partialClient,
      onPackagesRefreshed: (agents, squads) => {
        observedArgs.push([agents, squads])
        if (agents !== undefined) currentAgents = agents
        if (squads !== undefined) currentSquads = squads
      },
    })

    expect(observedArgs.length).toBe(1)
    expect(observedArgs[0][0]).toHaveLength(1)
    expect(observedArgs[0][1]).toBeUndefined()
    expect(currentAgents[0]?.version).toBe(2)
    expect(currentSquads).toHaveLength(1)
    expect(currentSquads[0]?.name).toBe("core")
  })
})

import { describe, expect, test } from "bun:test"
import { testRender } from "@opentui/solid"
import { App } from "./App.js"
import {
  executeMultiAgentSlashCommand,
  parseMultiAgentSlashCommand,
  type MultiAgentTransport,
} from "./commands/multiAgentCommand.js"
import { HarnessRuntimesTab } from "./components/HarnessRuntimesTab.js"
import { getThemeByName } from "./theme/themes.js"
import type { Ai4jBackendClient, BackendEvent, TeamBoardSnapshot } from "./client/types.js"

describe("OpenTUI multi-agent parity (/team, /a2a, /agents, live team.board.updated)", () => {
  test("parses /team, /a2a, and /agents slash command families", () => {
    expect(parseMultiAgentSlashCommand("/team")).toEqual({ kind: "team", action: "status" })
    expect(parseMultiAgentSlashCommand("/team on")).toEqual({ kind: "team", action: "on" })
    expect(parseMultiAgentSlashCommand("/team off")).toEqual({ kind: "team", action: "off" })
    expect(parseMultiAgentSlashCommand("/agents")).toEqual({ kind: "agents" })
    expect(parseMultiAgentSlashCommand("/a2a")).toEqual({ kind: "a2a", action: "status" })
    expect(parseMultiAgentSlashCommand("/a2a server start --port 19190 --name StudioNode --token sec-1")).toEqual({
      kind: "a2a",
      action: "server-start",
      port: 19190,
      name: "StudioNode",
      token: "sec-1",
      apiKey: undefined,
    })
    expect(parseMultiAgentSlashCommand("/a2a server stop")).toEqual({ kind: "a2a", action: "server-stop" })
    expect(parseMultiAgentSlashCommand("/a2a add peer-billing http://127.0.0.1:9001 --token tok-9")).toEqual({
      kind: "a2a",
      action: "add",
      name: "peer-billing",
      baseUrl: "http://127.0.0.1:9001",
      token: "tok-9",
      apiKey: undefined,
    })
    expect(parseMultiAgentSlashCommand("/a2a probe rt-1")).toEqual({ kind: "a2a", action: "probe", id: "rt-1" })
    expect(parseMultiAgentSlashCommand("/a2a remove rt-1")).toEqual({ kind: "a2a", action: "remove", id: "rt-1" })
  })

  test("executes /team on/off and /a2a server start/add/status against transport", async () => {
    let enabled = false
    let running = false
    const updatedBoards: TeamBoardSnapshot[] = []
    let mutated = 0

    const transport: MultiAgentTransport = {
      async getTeamBoard() {
        return {
          enabled,
          revision: 1,
          counts: { total: 1, pending: 0, inProgress: 1, blocked: 0, completed: 0 },
          tasks: [{ id: "1", subject: "Audit A2A 1.0", status: "in_progress", owner: "architect", revision: 1 }],
        }
      },
      async setTeamEnabled(next) {
        enabled = next
        return this.getTeamBoard()
      },
      async getInboundA2aStatus() {
        return {
          running,
          protocol: "a2a/1.0",
          baseUrl: running ? "http://localhost:19190" : null,
          agentCardUrl: running ? "http://localhost:19190/.well-known/agent-card.json" : null,
          authMode: "bearer",
          requestCount: 4,
        }
      },
      async startInboundA2aServer() {
        running = true
        return this.getInboundA2aStatus()
      },
      async stopInboundA2aServer() {
        running = false
        return this.getInboundA2aStatus()
      },
      async listRuntimes() {
        return {
          runtimes: [
            {
              id: "rt-a2a-1",
              name: "billing-peer",
              runtimeType: "a2a",
              protocol: "a2a/1.0",
              baseUrl: "http://127.0.0.1:9001",
              health: "ready",
              skills: [{ name: "invoice-check" }],
            },
          ],
          a2aServer: await this.getInboundA2aStatus(),
        }
      },
      async createA2aRuntime(input) {
        return {
          runtime: {
            id: "rt-a2a-new",
            name: input.name,
            runtimeType: "a2a",
            protocol: "a2a/1.0",
            baseUrl: input.baseUrl,
            health: "ready",
            probeMessage: "A2A AgentCard discovered: billing-peer (a2a/1.0, 1 skills)",
          },
        }
      },
      async probeRuntime() {},
      async removeRuntime(id) {
        return { id, removed: true }
      },
    }

    const teamOn = await executeMultiAgentSlashCommand(parseMultiAgentSlashCommand("/team on")!, {
      transport,
      onTeamBoardUpdated: (b) => updatedBoards.push(b),
    })
    expect(teamOn.level).toBe("success")
    expect(teamOn.text).toContain("Agent Team [ON]")
    expect(teamOn.text).toContain("Audit A2A 1.0")
    expect(updatedBoards.length).toBe(1)
    expect(updatedBoards[0].enabled).toBe(true)

    const srvStart = await executeMultiAgentSlashCommand(parseMultiAgentSlashCommand("/a2a server start --port 19190")!, {
      transport,
      onHarnessMutated: () => { mutated++ },
    })
    expect(srvStart.level).toBe("success")
    expect(srvStart.text).toContain("/.well-known/agent-card.json")

    const a2aAdd = await executeMultiAgentSlashCommand(
      parseMultiAgentSlashCommand("/a2a add billing-peer http://127.0.0.1:9001")!,
      { transport, onHarnessMutated: () => { mutated++ } },
    )
    expect(a2aAdd.level).toBe("success")
    expect(a2aAdd.text).toContain("billing-peer")
    expect(mutated).toBe(2)

    const a2aStatus = await executeMultiAgentSlashCommand(parseMultiAgentSlashCommand("/a2a status")!, { transport })
    expect(a2aStatus.text).toContain("Inbound A2A 1.0 [RUNNING]")
    expect(a2aStatus.text).toContain("1 skills")
  })

  test("HarnessRuntimesTab renders Inbound A2A 1.0 status, A2A skills, and live SubAgent/Team activities", async () => {
    const theme = getThemeByName("ai4j-dark")
    const session = await testRender(
      () => (
        <HarnessRuntimesTab
          theme={theme}
          acpPresets={[]}
          detectedInstallations={[]}
          a2aServer={{
            running: true,
            protocol: "a2a/1.0",
            agentCardUrl: "http://localhost:19400/.well-known/agent-card.json",
            authMode: "bearer",
            requestCount: 7,
          }}
          runtimes={[
            {
              id: "rt-a2a-1",
              name: "FinancePeer",
              runtimeType: "a2a",
              protocol: "a2a/1.0",
              health: "ready",
              skills: [{ name: "ledger-audit" }, { name: "tax-check" }],
              probeMessage: "A2A AgentCard discovered: FinancePeer",
              totalRuns: 2,
            },
          ]}
          activities={[
            { id: "sub_1", category: "subagent", label: "repo-scout", runtimeType: "ai4j-sdk", status: "completed", durationMs: 420 },
            { id: "team_1", category: "team", label: "Team: ceo (4)", runtimeType: "a2a", status: "running" },
          ]}
          selectedIdx={0}
        />
      ),
      { width: 120, height: 28 },
    )
    try {
      await session.renderOnce()
      const frame = session.captureCharFrame()
      expect(frame).toContain("Inbound A2A 1.0:")
      expect(frame).toContain("[RUNNING]")
      expect(frame).toContain("agent-card.json")
      expect(frame).toContain("[a2a/1.0]")
      expect(frame).toContain("2sk")
      expect(frame).toContain("Recent SubAgent / Team / Worker Runs (2)")
      expect(frame).toContain("repo-scout")
      expect(frame).toContain("Team: ceo (4)")
    } finally {
      session.renderer.destroy()
    }
  })

  test("App live-updates Sidebar TEAM BOARD on incoming team.board.updated SSE event", async () => {
    const listeners: Array<(ev: BackendEvent) => void> = []
    const mockClient = {
      transportLabel: "mock-daemon",
      async connect() {
        return {
          sessionId: "sess-1",
          workspace: "/tmp/demo",
          workspaceName: "demo",
          model: "gpt-4o",
          provider: "openai",
          protocol: "chat",
          configured: true,
          busy: false,
          approvalMode: "safe",
          mode: "standard",
          turns: [],
          modifiedFiles: [],
          todos: [],
          teamBoard: {
            enabled: false,
            revision: 0,
            counts: { total: 0, pending: 0, inProgress: 0, blocked: 0, completed: 0 },
            tasks: [],
          },
        }
      },
      async disconnect() {},
      onEvent(fn: (ev: BackendEvent) => void) {
        listeners.push(fn)
        return () => {}
      },
      async sendPrompt() {},
      async abortTurn() {},
      async respondApproval() {},
      async respondQuestion() {},
    } as unknown as Ai4jBackendClient

    const session = await testRender(() => <App client={mockClient} />, { width: 130, height: 36 })
    try {
      await session.renderOnce()
      await new Promise((r) => setTimeout(r, 40))
      await session.renderOnce()
      expect(session.captureCharFrame()).not.toContain("Live Synced Team Task")

      for (const fn of listeners) {
        fn({
          event: "team.board.updated",
          data: {
            enabled: true,
            revision: 2,
            counts: { total: 1, pending: 0, inProgress: 1, blocked: 0, completed: 0 },
            tasks: [{ id: "42", subject: "Live Synced Team Task", status: "in_progress", owner: "qa-bot" }],
          },
        })
      }
      await session.renderOnce()
      const frame = session.captureCharFrame()
      expect(frame).toContain("TEAM BOARD")
      expect(frame).toContain("Live Synced Team Task")
    } finally {
      session.renderer.destroy()
    }
  })
})

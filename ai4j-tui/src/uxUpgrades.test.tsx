import { createMockKeys } from "@opentui/core/testing"
import { testRender, useRenderer } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { App, formatTurnsAsMarkdown, summarizeMemoryPayload } from "./App.js"
import { DaemonBackendClient } from "./client/daemonClient.js"
import type {
  Ai4jBackendClient,
  BackendEvent,
  ForkSessionOptions,
  HarnessOverviewPayload,
  InitializeResult,
  McpGatewaySnapshot,
  PluginViewItem,
  RewindMode,
  SaveProviderInput,
  TrajectoryEntryItem,
} from "./client/types.js"
import {
  HarnessModal,
  computeTaskLifecycleStage,
  formatLifecycleRail,
  groupHarnessTasksByStatus,
} from "./components/HarnessModal.js"
import { JobsAndSettingsModal, groupBackgroundJobs } from "./components/JobsAndSettingsModal.js"
import { MessageStream } from "./components/MessageStream.js"
import {
  TrajectoryModal,
  filterTrajectoryEntries,
  kindBadge,
} from "./components/TrajectoryModal.js"
import {
  ModelPickerModal,
  STANDARD_REASONING_LEVELS,
  formatCapabilityBadges,
  normalizeReasoningLevel,
  resolveReasoningOptions,
} from "./components/ModelPickerModal.js"
import { CommandPaletteModal, filterCommandOptions } from "./components/Overlays.js"
import { PluginHubModal } from "./components/PluginHubModal.js"
import { Sidebar, buildContextBreakdownHints } from "./components/Sidebar.js"
import { BUILTIN_THEMES, buildSyntaxStyle } from "./theme/themes.js"
import { copyTextToClipboard, getLatestAssistantText } from "./utils/clipboard.js"

const THEME = BUILTIN_THEMES[0]

function makeMockClient(overrides: Partial<Ai4jBackendClient> = {}) {
  const listeners = new Set<(ev: BackendEvent) => void>()
  const modesSet: string[] = []
  let planModeCalls = 0

  const initResult: InitializeResult = {
    workspace: "g:/repo",
    workspaceName: "ai4j-sdk",
    configured: true,
    config: {
      configured: true,
      workspace: "g:/repo",
      provider: "openai",
      protocol: "chat",
      model: "qwen3.5:4b",
      baseUrl: "http://127.0.0.1:3425/",
      apiKeyConfigured: false,
      apiKeyMasked: "",
      profiles: [],
      presets: [],
    },
    session: {
      sessionId: "sess-ux",
      workspace: "g:/repo",
      workspaceName: "ai4j-sdk",
      mode: "standard",
      planMode: false,
      busy: false,
      configured: true,
      provider: "openai",
      protocol: "chat",
      model: "qwen3.5:4b",
      contextTokens: 12000,
      contextLimit: 100000,
      modifiedFiles: [],
      mcpServers: [],
      pendingApprovals: [],
    },
    presets: [],
  }

  const client: Ai4jBackendClient = {
    transportLabel: "Mock Daemon",
    connect: async () => initResult,
    disconnect: async () => {},
    onEvent: (listener) => {
      listeners.add(listener)
      return () => listeners.delete(listener)
    },
    saveProvider: async () => ({
      configured: true,
      config: initResult.config,
      session: initResult.session,
    }),
    fetchModels: async () => ({ url: "http://127.0.0.1:3425/v1/models", models: [], items: [], count: 0 }),
    searchFiles: async () => [],
    listSessions: async () => [],
    resumeSession: async () => ({ session: initResult.session, turns: [] }),
    deleteSession: async () => {},
    compactSession: async () => ({ session: initResult.session, beforeTokens: 0, afterTokens: 0 }),
    sendPrompt: async () => ({ accepted: true }),
    abort: async () => ({ aborted: true }),
    setMode: async (m) => {
      modesSet.push(m)
      return { ...initResult.session, mode: m }
    },
    setPlanMode: async (enabled) => {
      planModeCalls += 1
      return { ...initResult.session, planMode: Boolean(enabled) }
    },
    approve: async () => {},
    clearSession: async () => initResult.session,
    ...overrides,
  }

  return {
    client,
    modesSet,
    getPlanModeCalls: () => planModeCalls,
    emit: (event: string, data: Record<string, unknown>) => {
      for (const l of listeners) l({ event, data })
    },
  }
}

describe("AI4J OpenTUI UX & Owner Governance Upgrades", () => {
  test("CommandPaletteModal fuzzy-filters by name/description/value, shows match count, and runs selected action", async () => {
    const options = [
      { name: "Switch Model", description: "Change active LLM and thinking level", value: "models" },
      { name: "Compact Context Window", description: "Summarize history to reclaim tokens", value: "compact" },
      { name: "Open Harness Owner Governance", description: "Audit tasks and approve decisions", value: "harness-modal" },
      { name: "Keyboard Shortcuts", description: "View grouped keybindings", value: "shortcuts" },
    ]

    // Pure filter ranking checks
    expect(filterCommandOptions(options, "comp").map((o) => o.value)).toEqual(["compact"])
    expect(filterCommandOptions(options, "sw mod").map((o) => o.value)).toEqual(["models"])
    expect(filterCommandOptions(options, "decisions").map((o) => o.value)).toEqual(["harness-modal"])
    expect(filterCommandOptions(options, "kbs").map((o) => o.value)).toEqual(["shortcuts"])

    const selected: string[] = []
    let closed = false
    const setup = await testRender(
      () => (
        <CommandPaletteModal
          open={true}
          theme={THEME}
          options={options}
          onSelect={(v) => selected.push(v)}
          onClose={() => {
            closed = true
          }}
        />
      ),
      { width: 96, height: 30 },
    )
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("(4 / 4)")

    // Type fuzzy query "comp" -> filters down to 1 / 4
    setup.mockInput.typeText("comp")
    await Bun.sleep(25)
    await setup.renderOnce()
    const filteredFrame = setup.captureCharFrame()
    expect(filteredFrame).toContain("(1 / 4)")
    expect(filteredFrame).toContain("Compact Context Window")
    expect(filteredFrame).not.toContain("Switch Model")

    // Enter executes the filtered command
    setup.mockInput.pressEnter()
    await Bun.sleep(20)
    expect(selected).toEqual(["compact"])

    // Escape closes modal
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    expect(closed).toBe(true)

    setup.renderer.destroy()
  })

  test("Tab cycles presets forward, Shift+Tab cycles presets in reverse without toggling Plan mode, Ctrl+H opens HarnessModal, and /shortcuts opens ShortcutsModal", async () => {
    const { client, modesSet, getPlanModeCalls } = makeMockClient()
    const setup = await testRender(() => <App client={client} />, { width: 120, height: 36 })
    await Bun.sleep(30)
    await setup.renderOnce()

    // Tab cycles standard -> harness
    setup.mockInput.pressTab()
    await Bun.sleep(25)
    await setup.renderOnce()
    expect(modesSet[modesSet.length - 1]).toBe("harness")
    expect(setup.captureCharFrame()).toContain("HARNESS")

    // Shift+Tab cycles harness -> standard in reverse (NEVER toggles Plan mode!)
    setup.mockInput.pressTab({ shift: true })
    await Bun.sleep(25)
    await setup.renderOnce()
    expect(modesSet[modesSet.length - 1]).toBe("standard")
    expect(getPlanModeCalls()).toBe(0)
    expect(setup.captureCharFrame()).toContain("STANDARD")
    expect(setup.captureCharFrame()).not.toContain(" PLAN ")

    // Ctrl+H (Kitty CSI-u keyboard protocol) opens Harness Owner Governance modal
    const kittyInput = createMockKeys(setup.renderer, { kittyKeyboard: true })
    kittyInput.pressKey("h", { ctrl: true })
    await Bun.sleep(25)
    await setup.renderOnce()
    const harnessFrame = setup.captureCharFrame()
    expect(harnessFrame).toContain("Harness 2.0 Control Plane · Owner Governance")
    expect(harnessFrame).not.toContain("· CEO")

    // Close HarnessModal with Escape
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("Owner Governance")

    // Ctrl+G also opens Harness Owner Governance modal (legacy VT100 parity)
    setup.mockInput.pressKey("g", { ctrl: true })
    await Bun.sleep(25)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Harness 2.0 Control Plane · Owner Governance")

    // Close HarnessModal with Escape
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("Owner Governance")

    // /shortcuts opens ShortcutsModal without polluting transcript
    setup.mockInput.typeText("/shortcuts")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(30)
    await setup.renderOnce()
    const shortcutsFrame = setup.captureCharFrame()
    expect(shortcutsFrame).toContain("Keyboard Shortcuts")
    expect(shortcutsFrame).toContain("Ctrl+H / Ctrl+G")
    expect(shortcutsFrame).toContain("Tab / Shift+Tab")
    expect(shortcutsFrame).not.toContain("shift+tab plan")

    // Close ShortcutsModal with Escape and verify Ctrl+/ also opens it
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("Keyboard Shortcuts")

    kittyInput.pressKey("/", { ctrl: true })
    await Bun.sleep(25)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Keyboard Shortcuts")

    setup.renderer.destroy()
  })

  test("HarnessModal displays Owner Action Banner, 5-stage read-only task audit, and accepts/rejects PROPOSED decisions in Ledger", async () => {
    const overview: HarnessOverviewPayload = {
      stats: {
        totalTasks: 2,
        activeTasks: 1,
        inReviewTasks: 1,
        doneTasks: 0,
        awaitingRuling: 1,
        openEscalations: 1,
        facts: 1,
        decisions: 2,
        evidence: 2,
        fleetNodes: 0,
        remoteConnections: 0,
        blueprints: 0,
        squadRuns: 0,
        stateVersion: 14,
        writerEpoch: 1,
      },
      tasks: [
        {
          taskId: "task-101",
          title: "Ship TUI Owner Governance audit pane",
          goal: "Provide read-only lifecycle audit and decision ruling in OpenTUI",
          status: "IN_REVIEW",
          verticalKind: "coding",
          targetNodeId: "local",
          submissionId: "sub-101",
        },
        {
          taskId: "task-102",
          title: "Verify SSE reconnect backoff",
          goal: "Ensure jittered reconnect restores session state",
          status: "ACTIVE",
          verticalKind: "coding",
          targetNodeId: "local",
        },
      ],
      submissions: [
        {
          submissionId: "sub-101",
          taskId: "task-101",
          completionClaim: "All 12 TUI unit tests pass with clean typecheck",
          submissionDigest: "sha256:9f8e7d6c5b4a3210",
          evidenceIds: ["ev-1", "ev-2"],
        },
      ],
      evidence: [
        { evidenceId: "ev-1", taskId: "task-101", kind: "test", summary: "bun test green" },
        { evidenceId: "ev-2", taskId: "task-101", kind: "typecheck", summary: "tsc --noEmit green" },
      ],
      escalations: [
        {
          escalationId: "esc-1",
          taskId: "task-101",
          question: "Allow strict closeout by default for release branch?",
          status: "OPEN",
        },
      ],
      facts: [{ factId: "fact-1", taskId: "task-101", statement: "OpenTUI uses SolidJS signals", source: "agent" }],
      decisions: [
        {
          decisionId: "dec-1",
          taskId: "task-101",
          question: "Use Ctrl+H alongside Ctrl+G for Harness overlay?",
          chosenOption: "Bind both Ctrl+H and Ctrl+G",
          status: "PROPOSED",
        },
        {
          decisionId: "dec-2",
          taskId: "task-101",
          question: "Keep Plan as an optional slash command only?",
          chosenOption: "Do not add separate Plan mode",
          status: "PROPOSED",
        },
      ],
      closeoutSettings: { profile: "strict" },
    }

    // Helper checks for 5-stage lifecycle computation
    expect(computeTaskLifecycleStage(overview, overview.tasks![0])).toBe(2)
    expect(formatLifecycleRail(2, false)).toBe("✓ Plan → ✓ Exec → ● Submit → ○ Review → ○ Done")
    expect(formatLifecycleRail(4, true)).toBe("✓ Plan → ✓ Exec → ✓ Submit → ✓ Review → ✓ Done")

    const decisionCalls: Array<{ id: string; status: "ACCEPTED" | "REJECTED" }> = []
    const setup = await testRender(
      () => (
        <HarnessModal
          open={true}
          theme={THEME}
          overview={overview}
          onDecideDecision={async (decisionId, status) => {
            decisionCalls.push({ id: decisionId, status })
          }}
          onClose={() => {}}
        />
      ),
      { width: 126, height: 36 },
    )
    await setup.renderOnce()
    const tasksFrame = setup.captureCharFrame()

    // Header & Owner Action Banner exact counts (1 review, 2 proposed decisions, 1 open escalation -> 4 total)
    expect(tasksFrame).toContain("Owner Governance")
    expect(tasksFrame).toContain("Owner Action Required (4):")
    expect(tasksFrame).toContain("1 review(s)")
    expect(tasksFrame).toContain("2 proposed decision(s)")
    expect(tasksFrame).toContain("1 open escalation(s)")

    // Selected-task read-only audit pane
    expect(tasksFrame).toContain("✓ Plan → ✓ Exec → ● Submit → ○ Review → ○ Done")
    expect(tasksFrame).toContain("Provide read-only lifecycle audit")
    expect(tasksFrame).toContain("All 12 TUI unit tests pass")
    expect(tasksFrame).toContain("Evidence: 2")

    // Switch to 3:Ledger, press 'a' on first PROPOSED decision, then ↓ and 'd' on second
    setup.mockInput.pressKey("3")
    await Bun.sleep(20)
    await setup.renderOnce()
    const ledgerFrame = setup.captureCharFrame()
    expect(ledgerFrame).toContain("Decisions (2)")
    expect(ledgerFrame).toContain("[a] Accept")
    expect(ledgerFrame).toContain("[d] Reject")

    setup.mockInput.pressKey("a")
    await Bun.sleep(25)
    setup.mockInput.pressArrow("down")
    await Bun.sleep(20)
    setup.mockInput.pressKey("d")
    await Bun.sleep(25)
    await setup.renderOnce()

    expect(decisionCalls).toEqual([
      { id: "dec-1", status: "ACCEPTED" },
      { id: "dec-2", status: "REJECTED" },
    ])

    setup.renderer.destroy()
  })

  test("Sidebar displays context budget compact hints at 70-89% (warning) and >=90% (error)", async () => {
    const lowSetup = await testRender(
      () => (
        <Sidebar
          theme={THEME}
          model="qwen3.5:4b"
          provider="openai/chat"
          transportLabel="Mock"
          mcpActiveCount={1}
          contextTokens={40000}
          contextLimit={100000}
          todos={[]}
          files={[]}
          diffView="unified"
        />
      ),
      { width: 40, height: 24 },
    )
    await lowSetup.renderOnce()
    expect(lowSetup.captureCharFrame()).not.toContain("/compact")
    lowSetup.renderer.destroy()

    const warnSetup = await testRender(
      () => (
        <Sidebar
          theme={THEME}
          model="qwen3.5:4b"
          provider="openai/chat"
          transportLabel="Mock"
          mcpActiveCount={1}
          contextTokens={78000}
          contextLimit={100000}
          todos={[]}
          files={[]}
          diffView="unified"
        />
      ),
      { width: 40, height: 24 },
    )
    await warnSetup.renderOnce()
    expect(warnSetup.captureCharFrame()).toContain("consider /compact")
    warnSetup.renderer.destroy()

    const errSetup = await testRender(
      () => (
        <Sidebar
          theme={THEME}
          model="qwen3.5:4b"
          provider="openai/chat"
          transportLabel="Mock"
          mcpActiveCount={1}
          contextTokens={93000}
          contextLimit={100000}
          todos={[]}
          files={[]}
          diffView="unified"
        />
      ),
      { width: 40, height: 24 },
    )
    await errSetup.renderOnce()
    expect(errSetup.captureCharFrame()).toContain("run /compact")
    errSetup.renderer.destroy()
  })

  test("copyTextToClipboard supports Windows/macOS/Linux fallback chain and /copy copies latest assistant response or warns when empty", async () => {
    // 1. Unit tests for copyTextToClipboard with injectable runner
    const emptyRes = await copyTextToClipboard("", {
      platform: "win32",
      runner: async () => {
        throw new Error("should not be called")
      },
    })
    expect(emptyRes.ok).toBe(false)
    expect(emptyRes.chars).toBe(0)

    const winCalls: Array<{ cmd: string[]; input: string }> = []
    const winRes = await copyTextToClipboard("hello clip", {
      platform: "win32",
      runner: async (cmd, input) => {
        winCalls.push({ cmd, input })
        return { ok: true, exitCode: 0 }
      },
    })
    expect(winRes).toEqual({ ok: true, command: "clip", chars: 10 })
    expect(winCalls).toEqual([{ cmd: ["clip"], input: "hello clip" }])

    const macCalls: string[][] = []
    const macRes = await copyTextToClipboard("hello mac", {
      platform: "darwin",
      runner: async (cmd) => {
        macCalls.push(cmd)
        return { ok: true, exitCode: 0 }
      },
    })
    expect(macRes).toEqual({ ok: true, command: "pbcopy", chars: 9 })
    expect(macCalls).toEqual([["pbcopy"]])

    const linuxTried: string[][] = []
    const linuxRes = await copyTextToClipboard("hello linux", {
      platform: "linux",
      runner: async (cmd) => {
        linuxTried.push(cmd)
        if (cmd[0] === "wl-copy") return { ok: false, error: "wl-copy not found" }
        if (cmd[0] === "xclip") return { ok: true, exitCode: 0 }
        return { ok: false, error: "unexpected" }
      },
    })
    expect(linuxRes).toEqual({ ok: true, command: "xclip", chars: 11 })
    expect(linuxTried).toEqual([["wl-copy"], ["xclip", "-selection", "clipboard"]])

    expect(getLatestAssistantText([{ role: "user", text: "hi" }])).toBeNull()
    expect(
      getLatestAssistantText([
        { role: "assistant", text: "first reply" },
        { role: "user", text: "follow up" },
        { role: "assistant", text: "latest reply" },
      ]),
    ).toBe("latest reply")

    // 2. App integration: /copy with empty assistant turns -> warning toast; after assistant turn -> copies & shows char count
    const { client, emit } = makeMockClient()
    const copiedTexts: string[] = []
    const setup = await testRender(
      () => (
        <App
          client={client}
          onCopyClipboard={async (text) => {
            copiedTexts.push(text)
            return { ok: true, command: "mock-clip", chars: text.length }
          }}
        />
      ),
      { width: 112, height: 32 },
    )
    await Bun.sleep(30)
    await setup.renderOnce()

    // Empty transcript: /copy warns and does not invoke clipboard
    setup.mockInput.typeText("/copy")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(copiedTexts).toEqual([])
    expect(setup.captureCharFrame()).toContain("No assistant response to copy yet")

    // Emit an assistant response and run /copy again
    const replyText = "Plan overlay preserves the system prefix for KV-cache reuse."
    emit("turn.started", { turnId: "t-copy", input: "explain kv cache" })
    emit("turn.completed", {
      turnId: "t-copy",
      output: replyText,
      durationMs: 240,
    })
    await Bun.sleep(30)
    await setup.renderOnce()

    setup.mockInput.typeText("/copy")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(copiedTexts).toEqual([replyText])
    expect(setup.captureCharFrame()).toContain(`Copied last assistant response (${replyText.length} chars)`)

    // Verify Command Palette includes Copy Last Assistant Response
    setup.mockInput.pressKey("p", { ctrl: true })
    await Bun.sleep(25)
    setup.mockInput.typeText("Copy Last")
    await Bun.sleep(25)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Copy Last Assistant Response")

    setup.renderer.destroy()
  })

  test("PluginHubModal renders 4th MCP tab with toggle/refresh, supports / quick-filter with Esc clearing filter before close, and fits 80-col terminal", async () => {
    const plugins: PluginViewItem[] = [
      {
        id: "git-quick-status",
        name: "Git Quick Status",
        version: "1.0.0",
        enabled: true,
        status: "active",
        capabilities: ["TOOL", "COMMAND"],
        source: "official/git-quick-status",
      },
      {
        id: "java-arch-skill",
        name: "Java Architect Skill",
        version: "1.2.0",
        enabled: true,
        status: "active",
        capabilities: ["SKILL"],
        source: "official/java-arch-skill",
      },
    ]

    const mcpGateway: McpGatewaySnapshot = {
      toolMode: "gateway",
      cachePreserving: true,
      pooledServers: 2,
      connectedCount: 1,
      enabledCount: 2,
      circuitOpenCount: 1,
      reuseHits: 4,
      servers: [
        {
          name: "filesystem",
          transport: "stdio",
          enabled: true,
          connected: true,
          state: "connected",
          toolCount: 6,
          command: "npx -y @modelcontextprotocol/server-filesystem",
        },
        {
          name: "github-remote",
          transport: "sse",
          enabled: true,
          connected: false,
          state: "error",
          toolCount: 12,
          circuitOpen: true,
          retryAfterMs: 15000,
          lastError: "Connection refused",
        },
      ],
    }

    const mcpToggles: Array<{ server: string; enabled: boolean }> = []
    let mcpRefreshes = 0
    let closed = false

    const setup = await testRender(
      () => (
        <PluginHubModal
          open={true}
          theme={THEME}
          plugins={plugins}
          marketplace={[]}
          mcpGateway={mcpGateway}
          onRefreshMcp={async () => {
            mcpRefreshes += 1
            return mcpGateway
          }}
          onToggleMcp={async (server, enabled) => {
            mcpToggles.push({ server, enabled })
            return mcpGateway
          }}
          onEnterCreatorMode={() => {}}
          onClose={() => {
            closed = true
          }}
        />
      ),
      { width: 80, height: 28 },
    )
    await Bun.sleep(25)
    await setup.renderOnce()

    const initialFrame = setup.captureCharFrame()
    expect(initialFrame).toContain("[1] Installed (2)")
    expect(initialFrame).toContain("[3] MCP (2)")
    expect(initialFrame).toContain("Git Quick Status")
    expect(initialFrame).toContain("Java Architect Skill")

    // Activate / quick-filter and type "Java"
    setup.mockInput.pressKey("/")
    await Bun.sleep(20)
    setup.mockInput.typeText("Java")
    await Bun.sleep(25)
    await setup.renderOnce()
    const filteredFrame = setup.captureCharFrame()
    expect(filteredFrame).toContain("[1] Installed (1)")
    expect(filteredFrame).toContain("Java Architect Skill")
    expect(filteredFrame).not.toContain("Git Quick Status")

    // Press Enter to confirm filter, then first Esc clears filter WITHOUT closing modal
    setup.mockInput.pressEnter()
    await Bun.sleep(20)
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    await setup.renderOnce()
    expect(closed).toBe(false)
    expect(setup.captureCharFrame()).toContain("[1] Installed (2)")

    // Switch to tab 3 (MCP), verify server details + circuit status, toggle with Space, refresh with r
    setup.mockInput.pressKey("3")
    await Bun.sleep(25)
    await setup.renderOnce()
    const mcpFrame = setup.captureCharFrame()
    expect(mcpFrame).toContain("filesystem")
    expect(mcpFrame).toContain("(stdio)")
    expect(mcpFrame).toContain("6 tools")
    expect(mcpFrame).toContain("github-remote")
    expect(mcpFrame).toContain("CIRCUIT OPEN")

    const refreshesBefore = mcpRefreshes
    setup.mockInput.pressKey(" ")
    await Bun.sleep(25)
    setup.mockInput.pressKey("r")
    await Bun.sleep(25)
    await setup.renderOnce()
    expect(mcpToggles).toEqual([{ server: "filesystem", enabled: false }])
    expect(mcpRefreshes).toBeGreaterThan(refreshesBefore)

    // Esc with empty filter now closes modal
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    expect(closed).toBe(true)

    setup.renderer.destroy()
  })

  test("JobsAndSettingsModal uses responsive narrow width, supports j/k navigation + x kill job, and clarifies Plan Overlay wording", async () => {
    const killed: string[] = []
    let refreshes = 0
    const jobs = [
      { jobId: "job-1", command: "mvn -pl ai4j test", status: "completed", durationMs: 3200 },
      { jobId: "job-2", command: "bun run dev --watch", status: "running", durationMs: 8400 },
    ]

    const setup = await testRender(
      () => (
        <JobsAndSettingsModal
          open={true}
          initialTab="jobs"
          theme={THEME}
          planMode={false}
          closeoutProfile="standard"
          webSearchMode="auto"
          webSearchProvider="auto"
          webFetchProvider="builtin"
          jobs={jobs}
          onRefreshJobs={() => {
            refreshes += 1
          }}
          onKillJob={(id) => killed.push(id)}
          onTogglePlanMode={() => {}}
          onCycleWebSearchMode={() => {}}
          onCycleWebSearchProvider={() => {}}
          onCycleWebFetchProvider={() => {}}
          onToggleCloseoutProfile={() => {}}
          onClose={() => {}}
        />
      ),
      { width: 64, height: 20 },
    )
    await Bun.sleep(20)
    await setup.renderOnce()
    const jobsFrame = setup.captureCharFrame()
    expect(jobsFrame).toContain("[1] Jobs (2)")
    expect(jobsFrame).toContain("[2] Settings")
    expect(jobsFrame).toContain("↑/↓/j/k select · x kill running job · r refresh")
    // Verify modal borders fit inside the 64-col narrow terminal
    expect(jobsFrame).toContain("┌")
    expect(jobsFrame).toContain("┐")
    expect(jobsFrame).toContain("RUNNING (1)")
    expect(jobsFrame).toContain("COMPLETED (1)")

    // Grouped ordering puts running job-2 at index 0 -> pressing x kills it directly
    setup.mockInput.pressKey("x")
    await Bun.sleep(20)
    expect(killed).toEqual(["job-2"])

    // Press j to move down to completed job-1 -> pressing x does NOT kill completed jobs
    setup.mockInput.pressKey("j")
    await Bun.sleep(20)
    setup.mockInput.pressKey("x")
    await Bun.sleep(20)
    expect(killed).toEqual(["job-2"])

    // Press k to move back up to running job-2
    setup.mockInput.pressKey("k")
    await Bun.sleep(20)

    const beforeRefresh = refreshes
    setup.mockInput.pressKey("r")
    await Bun.sleep(20)
    expect(refreshes).toBe(beforeRefresh + 1)

    // Press 2 to switch to Runtime Settings tab and check Plan Overlay wording
    setup.mockInput.pressKey("2")
    await Bun.sleep(20)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("[p] Plan Overlay (KV-Cache Safe, not a mode)")

    setup.renderer.destroy()
  })

  test("ModelPickerModal renders contextWindow & [reasoning] badges, derives dynamic per-model reasoning levels, and marks non-reasoning models unsupported", async () => {
    // 1. Pure resolution unit checks
    expect(
      resolveReasoningOptions({
        reasoning: true,
        reasoningLevels: ["minimal", "low", "high", "xhigh"],
        defaultReasoningLevel: "high",
        metadataAdvertised: true,
      }),
    ).toEqual({
      supported: true,
      levels: ["minimal", "low", "high", "xhigh"],
      defaultLevel: "high",
      source: "advertised",
    })

    expect(
      resolveReasoningOptions({
        reasoning: false,
        reasoningLevels: [],
        metadataAdvertised: true,
      }),
    ).toEqual({
      supported: false,
      levels: [],
      defaultLevel: null,
      source: "unsupported",
    })

    expect(
      resolveReasoningOptions({
        reasoning: false,
        reasoningLevels: [],
        metadataAdvertised: false,
      }),
    ).toEqual({
      supported: true,
      levels: [...STANDARD_REASONING_LEVELS],
      defaultLevel: "medium",
      source: "fallback",
    })

    expect(
      formatCapabilityBadges({
        contextWindow: 512000,
        maxOutputTokens: 64000,
        reasoning: true,
        reasoningLevels: ["low", "high", "xhigh"],
        inputModalities: ["text", "image"],
      }),
    ).toBe("512K · 64K out · [reasoning] · img")

    // 2. Rendered ModelPickerModal with gateway catalog + activeModelMeta
    const selectedInputs: SaveProviderInput[] = []
    const setup = await testRender(
      () => (
        <ModelPickerModal
          open={true}
          theme={THEME}
          currentModel="gpt-5-codex"
          currentProtocol="responses"
          currentReasoningEffort="xhigh"
          activeModelMeta={{
            id: "gpt-5-codex",
            displayName: "GPT-5 Codex",
            contextWindow: 512000,
            maxOutputTokens: 64000,
            reasoning: true,
            reasoningLevels: ["low", "high", "xhigh"],
            defaultReasoningLevel: "xhigh",
            reasoningLevelDescriptions: {
              low: "Fast direct coding",
              high: "Deep multi-file reasoning",
              xhigh: "Maximum architectural synthesis",
            },
            contextWindowSource: "gateway",
          }}
          currentConfig={{
            configured: true,
            workspace: "g:/repo",
            provider: "openai",
            protocol: "responses",
            model: "gpt-5-codex",
            baseUrl: "http://127.0.0.1:3425/",
            apiKeyConfigured: true,
            apiKeyMasked: "sk-***",
            profiles: [],
            presets: [],
          }}
          onFetchModels={async () => ({
            url: "http://127.0.0.1:3425/v1/models",
            count: 2,
            models: ["gpt-5-codex", "gpt-4o-mini"],
            items: [
              {
                id: "gpt-5-codex",
                displayName: "GPT-5 Codex",
                group: "GPT",
                contextWindow: 512000,
                maxOutputTokens: 64000,
                reasoning: true,
                reasoningLevels: ["low", "high", "xhigh"],
                defaultReasoningLevel: "xhigh",
                reasoningLevelDescriptions: {
                  low: "Fast direct coding",
                  high: "Deep multi-file reasoning",
                  xhigh: "Maximum architectural synthesis",
                },
                contextWindowSource: "gateway",
                inputModalities: ["text"],
                toolCall: true,
                recommendedProtocol: "responses",
              },
              {
                id: "gpt-4o-mini",
                displayName: "GPT-4o Mini",
                group: "GPT",
                contextWindow: 128000,
                maxOutputTokens: 16000,
                reasoning: false,
                reasoningLevels: [],
                contextWindowSource: "gateway",
                inputModalities: ["text"],
                toolCall: true,
                recommendedProtocol: "chat",
              },
            ],
          })}
          onSelectModel={async (input) => {
            selectedInputs.push(input)
          }}
          onOpenConnectProvider={() => {}}
          onClose={() => {}}
        />
      ),
      { width: 96, height: 32 },
    )
    await Bun.sleep(30)
    await setup.renderOnce()

    const reasoningFrame = setup.captureCharFrame()
    expect(reasoningFrame).toContain("512K")
    expect(reasoningFrame).toContain("128K")
    expect(reasoningFrame).toContain("[reasoning]")
    expect(reasoningFrame).toContain("xhigh")
    expect(reasoningFrame).toContain("Maximum architectural synthesis")
    expect(reasoningFrame).toContain("(gateway)")

    // Move down to gpt-4o-mini (non-reasoning model) -> clearly indicates unsupported
    setup.mockInput.pressArrow("down")
    await Bun.sleep(25)
    await setup.renderOnce()
    const nonReasoningFrame = setup.captureCharFrame()
    expect(nonReasoningFrame).toContain("not supported (no reasoning levels)")

    // Move back up to gpt-5-codex, press left arrow (xhigh -> high), and press Enter to apply
    setup.mockInput.pressArrow("up")
    await Bun.sleep(25)
    setup.mockInput.pressArrow("left")
    await Bun.sleep(25)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Deep multi-file reasoning")

    setup.mockInput.pressEnter()
    await Bun.sleep(30)
    expect(selectedInputs).toHaveLength(1)
    expect(selectedInputs[0].model).toBe("gpt-5-codex")
    expect(selectedInputs[0].reasoningEffort).toBe("high")
    expect(selectedInputs[0].contextWindow).toBe(512000)

    setup.renderer.destroy()
  })

  test("Sidebar and App display synced contextLimit (512K) and compact contextBreakdown hints", async () => {
    expect(
      buildContextBreakdownHints(
        {
          tokensUntilAutoCompact: 345600,
          mcpDeferredSavedTokens: 14000,
        },
        64000,
        512000,
        true,
        80,
      ),
    ).toEqual(["346K until auto-compact", "14K MCP deferred saved"])

    const sidebarSetup = await testRender(
      () => (
        <Sidebar
          theme={THEME}
          model="gpt-5-codex"
          provider="openai/responses"
          transportLabel="Mock"
          mcpActiveCount={2}
          contextTokens={64000}
          contextLimit={512000}
          autoCompactEnabled={true}
          autoCompactThresholdPercent={80}
          contextBreakdown={{
            tokensUntilAutoCompact: 345600,
            mcpDeferredSavedTokens: 14000,
          }}
          todos={[]}
          files={[]}
          diffView="unified"
        />
      ),
      { width: 40, height: 24 },
    )
    await sidebarSetup.renderOnce()
    const sidebarFrame = sidebarSetup.captureCharFrame()
    expect(sidebarFrame).toContain("64.0K")
    expect(sidebarFrame).toContain("/ 512K tokens (13%)")
    expect(sidebarFrame).not.toContain("/ 128K")
    expect(sidebarFrame).toContain("346K until auto-compact")
    expect(sidebarFrame).toContain("14K MCP deferred saved")
    sidebarSetup.renderer.destroy()

    // End-to-end App sync via SessionSnapshot.activeModelMeta & stats.contextBreakdown
    const { client } = makeMockClient({
      connect: async () => ({
        workspace: "g:/repo",
        workspaceName: "ai4j-sdk",
        configured: true,
        config: {
          configured: true,
          workspace: "g:/repo",
          provider: "openai",
          protocol: "responses",
          model: "claude-opus-4-6",
          baseUrl: "http://127.0.0.1:3425/",
          apiKeyConfigured: true,
          apiKeyMasked: "sk-***",
          profiles: [],
          presets: [],
        },
        session: {
          sessionId: "sess-sync",
          workspace: "g:/repo",
          workspaceName: "ai4j-sdk",
          mode: "standard",
          planMode: false,
          reasoningEffort: "high",
          busy: false,
          configured: true,
          provider: "openai",
          protocol: "responses",
          model: "claude-opus-4-6",
          contextTokens: 51200,
          contextLimit: 512000,
          autoCompactEnabled: true,
          autoCompactThresholdPercent: 80,
          activeModelMeta: {
            id: "claude-opus-4-6",
            displayName: "Claude Opus 4.6",
            contextWindow: 512000,
            maxOutputTokens: 32000,
            reasoning: true,
            reasoningLevels: ["low", "medium", "high", "max"],
            defaultReasoningLevel: "high",
            contextWindowSource: "gateway",
          },
          stats: {
            turns: 2,
            steps: 4,
            totalTokens: 51200,
            tokensPerSec: 42,
            cacheHitPercent: 85,
            toolCalls: 2,
            errorCount: 0,
            contextBreakdown: {
              tokensUntilAutoCompact: 358400,
              mcpDeferredSavedTokens: 18000,
            },
          },
          modifiedFiles: [],
          mcpServers: [],
          pendingApprovals: [],
        },
        presets: [],
      }),
    })

    const appSetup = await testRender(() => <App client={client} />, { width: 124, height: 36 })
    await Bun.sleep(35)
    await appSetup.renderOnce()
    const appFrame = appSetup.captureCharFrame()
    expect(appFrame).toContain("512K")
    expect(appFrame).not.toContain("/ 128K")
    expect(appFrame).toContain("358K until auto-compact")
    expect(appFrame).toContain("18K MCP deferred saved")

    // Open ModelPickerModal (Ctrl+L) -> activeModelMeta populates 512K, [reasoning], and dynamic `max` level
    appSetup.mockInput.pressKey("l", { ctrl: true })
    await Bun.sleep(35)
    await appSetup.renderOnce()
    const modalFrame = appSetup.captureCharFrame()
    expect(modalFrame).toContain("Select Model")
    expect(modalFrame).toContain("512K")
    expect(modalFrame).toContain("[reasoning]")
    expect(modalFrame).toContain(" max ")

    appSetup.renderer.destroy()
  })

  test("TrajectoryModal 5-lane thinking badge & lane filter, HarnessModal status grouping, and JobsModal status grouping", async () => {
    // 1. 5-Lane Trajectory thinking badge + lane filtering
    expect(kindBadge("thinking")).toEqual({ label: "THNK", colorKey: "info" })
    expect(kindBadge("assistant")).toEqual({ label: "MODL", colorKey: "accent" })
    const entries: TrajectoryEntryItem[] = [
      { id: "e1", seq: 1, stepNumber: 1, timestampMs: 1000, kind: "user", role: "user", source: "input", summary: "Fix bug", preview: "Fix bug", durationMs: 0, turnNumber: 1, status: "ok" },
      { id: "e2", seq: 2, stepNumber: 1, timestampMs: 1100, kind: "thinking", role: "assistant", source: "reasoning", summary: "Inspecting stack trace", preview: "Checking...", durationMs: 420, turnNumber: 1, status: "ok" },
      { id: "e3", seq: 3, stepNumber: 1, timestampMs: 1520, kind: "assistant", role: "assistant", source: "reply", summary: "Applied fix", preview: "Done", durationMs: 180, turnNumber: 1, status: "ok" },
      { id: "e4", seq: 4, stepNumber: 2, timestampMs: 1700, kind: "tool", role: "tool", source: "bash", summary: "mvn test", preview: "BUILD SUCCESS", durationMs: 900, turnNumber: 1, status: "ok" },
    ]
    expect(filterTrajectoryEntries(entries, "thinking").map((e) => e.id)).toEqual(["e2"])
    expect(filterTrajectoryEntries(entries, "all")).toHaveLength(4)

    const trajSetup = await testRender(
      () => <TrajectoryModal open={true} theme={THEME} entries={entries} onClose={() => {}} />,
      { width: 100, height: 28 },
    )
    await Bun.sleep(20)
    await trajSetup.renderOnce()
    const trajFrame = trajSetup.captureCharFrame()
    expect(trajFrame).toContain("5-Lane Trajectory")
    expect(trajFrame).toContain("[THNK]")
    expect(trajFrame).toContain("3:Think")
    trajSetup.mockInput.typeText("3")
    await Bun.sleep(20)
    await trajSetup.renderOnce()
    const thinkOnlyFrame = trajSetup.captureCharFrame()
    expect(thinkOnlyFrame).toContain("Inspecting stack trace")
    expect(thinkOnlyFrame).not.toContain("mvn test")
    trajSetup.renderer.destroy()

    // 2. HarnessModal priority status grouping + workspace scope label
    const groupedTasks = groupHarnessTasksByStatus([
      { taskId: "t1", status: "DONE" },
      { taskId: "t2", status: "ACTIVE" },
      { taskId: "t3", status: "IN_REVIEW" },
      { taskId: "t4", status: "BLOCKED" },
    ])
    expect(groupedTasks.map((g) => g.id)).toEqual(["IN_REVIEW", "BLOCKED", "ACTIVE", "DONE"])

    // 3. JobsAndSettingsModal status grouping
    const groupedJobs = groupBackgroundJobs([
      { jobId: "j1", command: "mvn test", status: "completed", durationMs: 2500 },
      { jobId: "j2", command: "bun run dev", status: "running", durationMs: 12000, preview: "Listening on 5173" },
      { jobId: "j3", command: "curl bad", status: "failed", durationMs: 300 },
    ])
    expect(groupedJobs.map((g) => g.id)).toEqual(["running", "failed", "completed"])
  })

  test("AI4J Studio rebrand & responsive two-column Welcome Box displays recent sessions and quick commands", async () => {
    const { client } = makeMockClient({
      listSessions: async () => [
        { sessionId: "sess-101", summary: "Implement Wave 1D Studio shell" },
        { sessionId: "sess-102", summary: "Audit MCP Gateway pooling" },
      ],
    })

    // Wide layout: TopBar shows "ai4j studio", Welcome Box renders both columns
    const wideSetup = await testRender(() => <App client={client} />, { width: 124, height: 38 })
    await Bun.sleep(40)
    await wideSetup.renderOnce()
    const wideFrame = wideSetup.captureCharFrame()

    expect(wideFrame).toContain("ai4j studio")
    expect(wideFrame).toContain("AI4J Studio · ai4j-sdk")
    expect(wideFrame).toContain("openai/chat · qwen3.5:4b")
    expect(wideFrame).toContain("Recent Sessions")
    expect(wideFrame).toContain("Implement Wave 1D Studio shell")
    expect(wideFrame).toContain("Audit MCP Gateway pooling")
    expect(wideFrame).toContain("Quick Commands")
    expect(wideFrame).toContain("/connect")
    expect(wideFrame).toContain("/rewind")
    expect(wideFrame).toContain("/fork")
    expect(wideFrame).toContain("/skills")
    expect(wideFrame).toContain("Ctrl+P")
    wideSetup.renderer.destroy()

    // Narrow layout: right column hides cleanly and falls back to compact quick hint
    const narrowSetup = await testRender(
      () => {
        const renderer = useRenderer()
        return (
          <MessageStream
            theme={THEME}
            syntaxStyle={buildSyntaxStyle(THEME, renderer)}
            turns={[]}
            diffView="unified"
            toolsExpanded={false}
            workspaceName="ai4j-sdk"
            providerSummary="openai/chat · qwen3.5:4b"
            configured={true}
            recentSessions={[{ id: "sess-101", title: "Implement Wave 1D Studio shell" }]}
            sidebarOpen={false}
          />
        )
      },
      { width: 64, height: 28 },
    )
    await narrowSetup.renderOnce()
    const narrowFrame = narrowSetup.captureCharFrame()
    expect(narrowFrame).toContain("AI4J Studio · ai4j-sdk")
    expect(narrowFrame).not.toContain("Recent Sessions")
    expect(narrowFrame).toContain("/connect · /rewind · /fork · /skills · Ctrl+P")
    narrowSetup.renderer.destroy()
  })

  test("DaemonBackendClient.getSkills() parses GET /skills and falls back safely on 404; App surfaces [skill] in slash completion & Command Palette inserting verbatim", async () => {
    // 1. DaemonBackendClient HTTP contract + 404 fallback
    let return404 = false
    const mockServer = Bun.serve({
      port: 0,
      hostname: "127.0.0.1",
      fetch(req) {
        const path = new URL(req.url).pathname
        if (path === "/health") {
          return Response.json({ ok: true })
        }
        if (path === "/initialize") {
          return Response.json({
            workspace: "g:/repo",
            workspaceName: "ai4j-sdk",
            configured: true,
            config: {
              configured: true,
              workspace: "g:/repo",
              provider: "openai",
              protocol: "chat",
              model: "gpt-5",
              apiKeyConfigured: true,
              apiKeyMasked: "sk-***",
              profiles: [],
              presets: [],
            },
            session: {
              workspace: "g:/repo",
              workspaceName: "ai4j-sdk",
              mode: "standard",
              busy: false,
              configured: true,
              provider: "openai",
              protocol: "chat",
              model: "gpt-5",
              contextTokens: 0,
              contextLimit: 128000,
              modifiedFiles: [],
              mcpServers: [],
              pendingApprovals: [],
            },
            presets: [],
          })
        }
        if (path === "/event") {
          return new Response(new ReadableStream({ start() {} }), {
            headers: { "Content-Type": "text/event-stream" },
          })
        }
        if (path === "/skills") {
          if (return404) {
            return Response.json({ error: "Not found" }, { status: 404 })
          }
          return Response.json({
            skills: [
              {
                name: "code-review",
                description: "Run structured Java 8 code review checklist",
                path: ".ai4j/skills/code-review/SKILL.md",
                source: "workspace",
                modelInvocable: true,
              },
            ],
          })
        }
        return Response.json({ error: "not found" }, { status: 404 })
      },
    })

    const daemon = new DaemonBackendClient({
      workspace: "g:/repo",
      attachUrl: `http://127.0.0.1:${mockServer.port}`,
    })
    try {
      await daemon.connect()
      const okSkills = await daemon.getSkills()
      expect(okSkills.skills).toHaveLength(1)
      expect(okSkills.skills[0].name).toBe("code-review")

      return404 = true
      const fallbackSkills = await daemon.getSkills()
      expect(fallbackSkills).toEqual({ skills: [] })
    } finally {
      await daemon.disconnect()
      mockServer.stop(true)
    }

    // 2. App integration: discovered skills in slash popup & Command Palette insert `/<skill> ` verbatim
    const submittedPrompts: string[] = []
    const { client } = makeMockClient({
      getSkills: async () => ({
        skills: [
          {
            name: "code-review",
            description: "Run structured Java 8 code review checklist",
            path: ".ai4j/skills/code-review/SKILL.md",
            source: "workspace",
            modelInvocable: true,
          },
          {
            name: "java-audit",
            description: "Audit module boundaries and dependencies",
            path: ".ai4j/skills/java-audit/SKILL.md",
            source: "user",
            modelInvocable: true,
          },
        ],
      }),
      sendPrompt: async (input) => {
        submittedPrompts.push(input)
        return { accepted: true }
      },
    })

    const setup = await testRender(() => <App client={client} />, { width: 120, height: 36 })
    await Bun.sleep(40)
    await setup.renderOnce()

    // Type "/code" -> slash popup shows /code-review with [skill] badge and description
    setup.mockInput.typeText("/code")
    await Bun.sleep(30)
    await setup.renderOnce()
    const popupFrame = setup.captureCharFrame()
    expect(popupFrame).toContain("/code-review")
    expect(popupFrame).toContain("[skill]")
    expect(popupFrame).toContain("Run structured Java 8 code review checklist")

    // Pressing Enter inserts "/code-review " verbatim into composer without submitting yet
    setup.mockInput.pressEnter()
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(submittedPrompts).toEqual([])
    expect(setup.captureCharFrame()).toContain("/code-review")

    // Typing follow-up arguments and pressing Enter submits verbatim text
    setup.mockInput.typeText("src/App.tsx")
    await Bun.sleep(25)
    setup.mockInput.pressEnter()
    await Bun.sleep(35)
    expect(submittedPrompts).toEqual(["/code-review src/App.tsx"])

    // Open Command Palette via Ctrl+P, filter to "java-audit", press Enter -> inserts "/java-audit " verbatim
    setup.mockInput.pressKey("p", { ctrl: true })
    await Bun.sleep(30)
    setup.mockInput.typeText("java-audit")
    await Bun.sleep(30)
    await setup.renderOnce()
    const paletteFrame = setup.captureCharFrame()
    expect(paletteFrame).toContain("[skill] /java-audit")
    expect(paletteFrame).toContain("Audit module boundaries")

    setup.mockInput.pressEnter()
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(submittedPrompts).toEqual(["/code-review src/App.tsx"])
    expect(setup.captureCharFrame()).toContain("/java-audit")

    setup.renderer.destroy()
  })

  test("Reasoning effort strips default option, defaults reasoning models to medium, hides on non-reasoning models, and keeps sticky persistence", async () => {
    // 1. Pure helpers: strip "default" from levels & defaultReasoningLevel -> fall back to "medium"
    expect(normalizeReasoningLevel("default")).toBeNull()
    expect(normalizeReasoningLevel("off")).toBeNull()
    expect(normalizeReasoningLevel("high")).toBe("high")

    expect(
      resolveReasoningOptions({
        reasoning: true,
        reasoningLevels: ["default", "low", "medium", "high"],
        defaultReasoningLevel: "default",
        metadataAdvertised: true,
      }),
    ).toEqual({
      supported: true,
      levels: ["low", "medium", "high"],
      defaultLevel: "medium",
      source: "advertised",
    })

    // 2. ModelPickerModal sticky persistence when navigating across a non-reasoning model
    const selectedInputs: SaveProviderInput[] = []
    const pickerSetup = await testRender(
      () => (
        <ModelPickerModal
          open={true}
          theme={THEME}
          currentModel="model-a"
          currentProtocol="responses"
          currentReasoningEffort="default"
          currentConfig={{
            configured: true,
            workspace: "g:/repo",
            provider: "openai",
            protocol: "responses",
            model: "model-a",
            baseUrl: "http://127.0.0.1:3425/",
            apiKeyConfigured: true,
            apiKeyMasked: "sk-***",
            profiles: [],
            presets: [],
          }}
          onFetchModels={async () => ({
            url: "http://127.0.0.1:3425/v1/models",
            count: 3,
            models: ["model-a", "model-b-plain", "model-c-reason"],
            items: [
              {
                id: "model-a",
                displayName: "Model A Reasoning",
                group: "GPT",
                reasoning: true,
                reasoningLevels: ["default", "low", "medium", "high"],
                defaultReasoningLevel: "default",
                inputModalities: ["text"],
                toolCall: true,
                recommendedProtocol: "responses",
              },
              {
                id: "model-b-plain",
                displayName: "Model B Plain",
                group: "GPT",
                reasoning: false,
                reasoningLevels: [],
                inputModalities: ["text"],
                toolCall: true,
                recommendedProtocol: "chat",
              },
              {
                id: "model-c-reason",
                displayName: "Model C Reasoning",
                group: "GPT",
                reasoning: true,
                reasoningLevels: ["low", "medium", "high"],
                defaultReasoningLevel: "low",
                inputModalities: ["text"],
                toolCall: true,
                recommendedProtocol: "responses",
              },
            ],
          })}
          onSelectModel={async (input) => {
            selectedInputs.push(input)
          }}
          onOpenConnectProvider={() => {}}
          onClose={() => {}}
        />
      ),
      { width: 96, height: 32 },
    )
    await Bun.sleep(30)
    await pickerSetup.renderOnce()

    // Initial highlight on model-a: "default" option stripped, defaults to "medium"
    const initialPickerFrame = pickerSetup.captureCharFrame()
    expect(initialPickerFrame).not.toContain(" default ")

    // Press right arrow once: medium -> high (sets sticky = "high")
    pickerSetup.mockInput.pressArrow("right")
    await Bun.sleep(20)

    // Move down to model-b-plain (non-reasoning), then down to model-c-reason -> sticky "high" persists!
    pickerSetup.mockInput.pressArrow("down")
    await Bun.sleep(20)
    await pickerSetup.renderOnce()
    expect(pickerSetup.captureCharFrame()).toContain("not supported (no reasoning levels)")

    pickerSetup.mockInput.pressArrow("down")
    await Bun.sleep(20)
    pickerSetup.mockInput.pressEnter()
    await Bun.sleep(25)

    expect(selectedInputs).toHaveLength(1)
    expect(selectedInputs[0].model).toBe("model-c-reason")
    expect(selectedInputs[0].reasoningEffort).toBe("high")
    pickerSetup.renderer.destroy()

    // 3. App-level alignment: defaults reasoning model to medium, hides on non-reasoning, restores sticky on switch back
    const { client, emit } = makeMockClient({
      connect: async () => ({
        workspace: "g:/repo",
        workspaceName: "ai4j-sdk",
        configured: true,
        config: {
          configured: true,
          workspace: "g:/repo",
          provider: "openai",
          protocol: "responses",
          model: "o3-reason",
          baseUrl: "http://127.0.0.1:3425/",
          apiKeyConfigured: true,
          apiKeyMasked: "sk-***",
          profiles: [],
          presets: [],
        },
        session: {
          sessionId: "sess-effort",
          workspace: "g:/repo",
          workspaceName: "ai4j-sdk",
          mode: "standard",
          reasoningEffort: "default",
          busy: false,
          configured: true,
          provider: "openai",
          protocol: "responses",
          model: "o3-reason",
          contextTokens: 0,
          contextLimit: 200000,
          activeModelMeta: {
            id: "o3-reason",
            reasoning: true,
            reasoningLevels: ["low", "medium", "high"],
          },
          modifiedFiles: [],
          mcpServers: [],
          pendingApprovals: [],
        },
        presets: [],
      }),
    })

    const appSetup = await testRender(() => <App client={client} />, { width: 120, height: 34 })
    await Bun.sleep(35)
    await appSetup.renderOnce()
    // Reasoning-capable model with "default" -> normalized to "medium"
    expect(appSetup.captureCharFrame()).toContain("think:medium")

    // Switch to "high" effort (records sticky = "high")
    emit("session.status", {
      workspace: "g:/repo",
      workspaceName: "ai4j-sdk",
      mode: "standard",
      reasoningEffort: "high",
      busy: false,
      configured: true,
      provider: "openai",
      protocol: "responses",
      model: "o3-reason",
      contextTokens: 0,
      contextLimit: 200000,
      activeModelMeta: { id: "o3-reason", reasoning: true, reasoningLevels: ["low", "medium", "high"] },
      modifiedFiles: [],
      mcpServers: [],
      pendingApprovals: [],
    })
    await appSetup.renderOnce()
    expect(appSetup.captureCharFrame()).toContain("think:high")

    // Switch to non-reasoning model -> hides think:...
    emit("session.status", {
      workspace: "g:/repo",
      workspaceName: "ai4j-sdk",
      mode: "standard",
      reasoningEffort: "off",
      busy: false,
      configured: true,
      provider: "openai",
      protocol: "chat",
      model: "gpt-4o-mini",
      contextTokens: 0,
      contextLimit: 128000,
      activeModelMeta: { id: "gpt-4o-mini", reasoning: false, reasoningLevels: [] },
      modifiedFiles: [],
      mcpServers: [],
      pendingApprovals: [],
    })
    await appSetup.renderOnce()
    expect(appSetup.captureCharFrame()).not.toContain("think:")

    // Switch back to reasoning model with null/unset effort -> sticky "high" restored!
    emit("session.status", {
      workspace: "g:/repo",
      workspaceName: "ai4j-sdk",
      mode: "standard",
      reasoningEffort: null,
      busy: false,
      configured: true,
      provider: "openai",
      protocol: "responses",
      model: "claude-opus-4-6",
      contextTokens: 0,
      contextLimit: 512000,
      activeModelMeta: { id: "claude-opus-4-6", reasoning: true, reasoningLevels: ["low", "medium", "high"] },
      modifiedFiles: [],
      mcpServers: [],
      pendingApprovals: [],
    })
    await appSetup.renderOnce()
    expect(appSetup.captureCharFrame()).toContain("think:high")

    appSetup.renderer.destroy()
  })

  test("/rewind opens RewindForkModal listing checkpoints, double-Esc opens when composer is empty, selecting Rewind restores prompt into Composer, and /fork triggers forkSession", async () => {
    const rewindCalls: Array<{ targetTurnId: string; mode: RewindMode }> = []
    const forkCalls: ForkSessionOptions[] = []

    const { client, emit } = makeMockClient({
      listCheckpoints: async () => ({
        checkpoints: [
          {
            turnId: "turn-1",
            index: 1,
            userText: "Refactor HTTP daemon router",
            timestampMs: Date.now() - 60_000,
            fileCount: 2,
            engine: "git",
          },
          {
            turnId: "turn-2",
            index: 2,
            userText: "Add SSE reconnect heartbeat",
            timestampMs: Date.now() - 10_000,
            fileCount: 1,
            engine: "git",
          },
        ],
        canRedo: true,
      }),
      rewindSession: async (targetTurnId, mode) => {
        rewindCalls.push({ targetTurnId, mode })
        const restoredUserText =
          mode === "code_only"
            ? ""
            : targetTurnId === "turn-1"
              ? "Refactor HTTP daemon router"
              : "Add SSE reconnect heartbeat"
        return {
          rewound: true,
          targetTurnId,
          restoredUserText,
          restoredFiles: mode === "conversation_only" ? [] : ["src/Router.java"],
          canRedo: true,
        }
      },
      forkSession: async (opts) => {
        forkCalls.push(opts ?? {})
        return {
          forked: true,
          sessionId: opts?.createWorktree ? "sess-fork-wt-99" : "sess-fork-42",
          parentSessionId: "sess-ux",
          forkedFromTurnId: opts?.fromTurnId,
          worktreePath: opts?.createWorktree ? ".worktrees/fork-99" : undefined,
        }
      },
    })

    const setup = await testRender(() => <App client={client} />, { width: 124, height: 36 })
    await Bun.sleep(35)
    emit("turn.started", { turnId: "turn-1", input: "Refactor HTTP daemon router" })
    emit("turn.completed", { turnId: "turn-1", output: "Router refactored.", durationMs: 120 })
    emit("turn.started", { turnId: "turn-2", input: "Add SSE reconnect heartbeat" })
    emit("turn.completed", { turnId: "turn-2", output: "Heartbeat added.", durationMs: 140 })
    await Bun.sleep(30)
    await setup.renderOnce()

    // 1. /rewind opens modal & lists chronological user turns
    setup.mockInput.typeText("/rewind")
    await Bun.sleep(25)
    setup.mockInput.pressEnter()
    await Bun.sleep(40)
    await setup.renderOnce()
    const rewindFrame = setup.captureCharFrame()
    expect(rewindFrame).toContain("Rewind & Fork Checkpoints")
    expect(rewindFrame).toContain("[redo available]")
    expect(rewindFrame).toContain("Refactor HTTP daemon router")
    expect(rewindFrame).toContain("Add SSE reconnect heartbeat")

    // Navigate up (from latest #2 to #1) and press Enter -> rewinds both & restores prompt into Composer
    setup.mockInput.pressArrow("up")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(40)
    await setup.renderOnce()

    expect(rewindCalls).toEqual([{ targetTurnId: "turn-1", mode: "both" }])
    const afterRewindFrame = setup.captureCharFrame()
    expect(afterRewindFrame).not.toContain("Rewind & Fork Checkpoints")
    expect(afterRewindFrame).toContain("Refactor HTTP daemon router")
    expect(afterRewindFrame).toContain("prompt restored to composer")

    // 2. Non-empty composer: double Esc must NOT open Rewind modal
    setup.mockInput.pressEscape()
    await Bun.sleep(75)
    setup.mockInput.pressEscape()
    await Bun.sleep(75)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("Rewind & Fork Checkpoints")

    // Clear composer by submitting /clear, then double Esc on empty composer MUST open Rewind modal
    // First remove restored text by submitting a quick /fork later; let's test fresh empty-composer App for double-Esc
    setup.renderer.destroy()

    const emptySetup = await testRender(() => <App client={client} />, { width: 124, height: 36 })
    await Bun.sleep(35)
    await emptySetup.renderOnce()

    // Press Esc twice within 600ms on empty composer -> opens Rewind/Fork modal!
    emptySetup.mockInput.pressEscape()
    await Bun.sleep(75)
    emptySetup.mockInput.pressEscape()
    await Bun.sleep(75)
    await emptySetup.renderOnce()
    const doubleEscFrame = emptySetup.captureCharFrame()
    expect(doubleEscFrame).toContain("Rewind & Fork Checkpoints")
    expect(doubleEscFrame).toContain("Add SSE reconnect heartbeat")

    // Press '2' (conversation_only) on latest turn #2
    emptySetup.mockInput.pressKey("2")
    await Bun.sleep(40)
    await emptySetup.renderOnce()
    expect(rewindCalls[1]).toEqual({ targetTurnId: "turn-2", mode: "conversation_only" })

    emptySetup.renderer.destroy()

    // 3. /fork opens modal in fork mode and triggers forkSession (4 = normal fork, 5 = git worktree fork)
    const forkSetup = await testRender(() => <App client={client} />, { width: 124, height: 36 })
    await Bun.sleep(35)
    await forkSetup.renderOnce()

    forkSetup.mockInput.typeText("/fork")
    await Bun.sleep(25)
    forkSetup.mockInput.pressEnter()
    await Bun.sleep(40)
    await forkSetup.renderOnce()
    expect(forkSetup.captureCharFrame()).toContain("Fork & Rewind Checkpoints")

    // Press '4' -> regular fork from selected turn (#2)
    forkSetup.mockInput.pressKey("4")
    await Bun.sleep(40)
    await forkSetup.renderOnce()
    expect(forkCalls[0]).toEqual({ fromTurnId: "turn-2", createWorktree: false })
    expect(forkSetup.captureCharFrame()).toContain("Forked session sess-fork-42")

    // /branch opens modal -> press '5' -> fork + isolated Git worktree
    forkSetup.mockInput.typeText("/branch")
    await Bun.sleep(25)
    forkSetup.mockInput.pressEnter()
    await Bun.sleep(40)
    await forkSetup.renderOnce()
    forkSetup.mockInput.pressKey("5")
    await Bun.sleep(40)
    await forkSetup.renderOnce()
    expect(forkCalls[1]).toEqual({ fromTurnId: "turn-2", createWorktree: true })
    expect(forkSetup.captureCharFrame()).toContain(".worktrees/fork-99")

    forkSetup.renderer.destroy()

    // 4. Demo mode fallback: /rewind lists local INITIAL_TURNS user turn without backend client
    const demoSetup = await testRender(() => <App demoMode={true} />, { width: 120, height: 34 })
    await Bun.sleep(30)
    demoSetup.mockInput.typeText("/rewind")
    await Bun.sleep(25)
    demoSetup.mockInput.pressEnter()
    await Bun.sleep(40)
    await demoSetup.renderOnce()
    const demoFrame = demoSetup.captureCharFrame()
    expect(demoFrame).toContain("Rewind & Fork Checkpoints")
    expect(demoFrame).toContain("ai4j-cli")
    demoSetup.renderer.destroy()
  })

  test("DaemonBackendClient Wave 2D endpoints handle 200 & 404 gracefully; /memory, /redo, and /export work cleanly in App", async () => {
    let return404 = false
    const receivedPaths: string[] = []
    const receivedBodies: Record<string, unknown> = {}

    const mockServer = Bun.serve({
      port: 0,
      hostname: "127.0.0.1",
      async fetch(req) {
        const url = new URL(req.url)
        const path = url.pathname
        receivedPaths.push(`${req.method} ${path}${url.search}`)
        if (path === "/health") return Response.json({ ok: true })
        if (path === "/initialize") {
          return Response.json({
            workspace: "g:/repo",
            workspaceName: "ai4j-sdk",
            configured: true,
            config: {
              configured: true,
              workspace: "g:/repo",
              provider: "openai",
              protocol: "chat",
              model: "qwen3.5:4b",
              baseUrl: "http://127.0.0.1:3425/",
              apiKeyConfigured: false,
              apiKeyMasked: "",
              profiles: [],
              presets: [],
            },
            session: {
              sessionId: "sess-w2d",
              workspace: "g:/repo",
              workspaceName: "ai4j-sdk",
              mode: "standard",
              busy: false,
              configured: true,
              provider: "openai",
              protocol: "chat",
              model: "qwen3.5:4b",
              contextTokens: 0,
              contextLimit: 128000,
              modifiedFiles: [],
              mcpServers: [],
              pendingApprovals: [],
            },
            presets: [],
          })
        }
        if (path === "/event") {
          return new Response(new ReadableStream({ start() {} }), {
            headers: { "Content-Type": "text/event-stream" },
          })
        }
        if (return404) {
          return Response.json({ error: "Not found" }, { status: 404 })
        }
        if (path === "/session/checkpoints") {
          return Response.json({
            checkpoints: [
              {
                turnId: "t-1",
                index: 1,
                userText: "Fix build",
                timestampMs: 1700000000000,
                fileCount: 2,
                engine: "git",
              },
            ],
            canRedo: true,
          })
        }
        if (path === "/session/rewind") {
          receivedBodies.rewind = await req.json()
          return Response.json({
            rewound: true,
            targetTurnId: "t-1",
            restoredUserText: "Fix build",
            restoredFiles: ["pom.xml"],
            canRedo: true,
          })
        }
        if (path === "/session/redo") {
          return Response.json({ redone: true, restoredFiles: ["pom.xml"] })
        }
        if (path === "/session/fork") {
          receivedBodies.fork = await req.json()
          return Response.json({
            forked: true,
            sessionId: "sess-child-1",
            parentSessionId: "sess-w2d",
            forkedFromTurnId: "t-1",
            worktreePath: ".worktrees/fork-1",
          })
        }
        if (path === "/memory/list") {
          return Response.json({
            memories: [
              { id: "m1", name: "User Pref", description: "Java 8", type: "user", scope: "user", modified: "now" },
              { id: "m2", name: "Test Rule", description: "Run tests", type: "feedback", scope: "project", modified: "now" },
              { id: "m3", name: "Feedback 2", description: "Keep diffs tight", type: "feedback", scope: "project", modified: "now" },
              { id: "m4", name: "Arch Note", description: "Monorepo", type: "project", scope: "project", modified: "now" },
              { id: "m5", name: "Docs Link", description: "SSoT", type: "reference", scope: "project", modified: "now" },
            ],
            indexLines: 42,
          })
        }
        if (path === "/session/export") {
          const includeTools = url.searchParams.get("includeTools") === "true"
          return Response.json({
            markdown: includeTools ? "# Export With Tools\n" : "# Export Clean\n",
            filename: "session-export.md",
          })
        }
        return Response.json({ error: "not found" }, { status: 404 })
      },
    })

    const daemon = new DaemonBackendClient({
      workspace: "g:/repo",
      attachUrl: `http://127.0.0.1:${mockServer.port}`,
    })
    try {
      await daemon.connect()
      const cps = await daemon.listCheckpoints()
      expect(cps.checkpoints).toHaveLength(1)
      expect(cps.canRedo).toBe(true)

      const rw = await daemon.rewindSession("t-1", "both")
      expect(rw.rewound).toBe(true)
      expect(rw.restoredUserText).toBe("Fix build")
      expect(receivedBodies.rewind).toEqual({ targetTurnId: "t-1", mode: "both" })

      const rd = await daemon.redoSession()
      expect(rd).toEqual({ redone: true, restoredFiles: ["pom.xml"] })

      const fk = await daemon.forkSession({ fromTurnId: "t-1", createWorktree: true, title: "branch-a" })
      expect(fk.sessionId).toBe("sess-child-1")
      expect(receivedBodies.fork).toEqual({ fromTurnId: "t-1", createWorktree: true, title: "branch-a" })

      const mems = await daemon.listMemories()
      expect(mems.memories).toHaveLength(5)
      expect(mems.indexLines).toBe(42)
      expect(summarizeMemoryPayload(mems)).toBe(
        "Memory (5): user:1 · feedback:2 · project:1 · reference:1 · MEMORY.md 42 lines",
      )

      const expClean = await daemon.exportSessionMarkdown(false)
      expect(expClean).toEqual({ markdown: "# Export Clean\n", filename: "session-export.md" })
      const expTools = await daemon.exportSessionMarkdown(true)
      expect(expTools.markdown).toBe("# Export With Tools\n")
      expect(receivedPaths).toContain("GET /session/export?includeTools=false")
      expect(receivedPaths).toContain("GET /session/export?includeTools=true")

      // 404 fallbacks for listCheckpoints & listMemories
      return404 = true
      expect(await daemon.listCheckpoints()).toEqual({ checkpoints: [], canRedo: false })
      expect(await daemon.listMemories()).toEqual({ memories: [], indexLines: 0 })
    } finally {
      await daemon.disconnect()
      mockServer.stop(true)
    }

    // Pure markdown formatter helper check
    const demoMd = formatTurnsAsMarkdown(
      [
        { id: "u-1", role: "user", timestamp: "10:00", text: "Hello AI4J" },
        { id: "a-1", role: "assistant", timestamp: "10:01", text: "Hello developer!" },
      ],
      { workspaceName: "ai4j-sdk", model: "qwen3.5:4b" },
    )
    expect(demoMd.markdown).toContain("# AI4J Studio Session Export")
    expect(demoMd.markdown).toContain("## User (10:00)")
    expect(demoMd.markdown).toContain("Hello developer!")
    expect(demoMd.filename).toMatch(/^ai4j-session-.*\.md$/)

    // App integration for /memory, /redo, and /export
    let redoCount = 0
    const exportedFiles: Array<{ filename: string; content: string }> = []
    const { client } = makeMockClient({
      listMemories: async () => ({
        memories: [
          { id: "m1", name: "User Pref", description: "Java 8", type: "user", scope: "user", modified: "now" },
          { id: "m2", name: "Test Rule", description: "Run tests", type: "feedback", scope: "project", modified: "now" },
          { id: "m3", name: "Arch", description: "Monorepo", type: "project", scope: "project", modified: "now" },
          { id: "m4", name: "Docs", description: "SSoT", type: "reference", scope: "project", modified: "now" },
        ],
        indexLines: 37,
      }),
      redoSession: async () => {
        redoCount += 1
        return { redone: true, restoredFiles: ["App.tsx"] }
      },
      exportSessionMarkdown: async () => ({
        markdown: "# AI4J Exported Transcript\n\nAll good.\n",
        filename: "transcript.md",
      }),
    })

    const appSetup = await testRender(
      () => (
        <App
          client={client}
          onExportFile={async (filename, content) => {
            exportedFiles.push({ filename, content })
            return `g:/repo/${filename}`
          }}
        />
      ),
      { width: 124, height: 34 },
    )
    await Bun.sleep(35)
    await appSetup.renderOnce()

    // /memory
    appSetup.mockInput.typeText("/memory")
    await Bun.sleep(25)
    appSetup.mockInput.pressEnter()
    await Bun.sleep(35)
    await appSetup.renderOnce()
    expect(appSetup.captureCharFrame()).toContain(
      "Memory (4): user:1 · feedback:1 · project:1 · reference:1 · MEMORY.md 37 lines",
    )

    // /redo
    appSetup.mockInput.typeText("/redo")
    await Bun.sleep(25)
    appSetup.mockInput.pressEnter()
    await Bun.sleep(35)
    await appSetup.renderOnce()
    expect(redoCount).toBe(1)
    expect(appSetup.captureCharFrame()).toContain("Redone last rewound checkpoint (1 file(s): App.tsx)")

    // /export
    appSetup.mockInput.typeText("/export")
    await Bun.sleep(25)
    appSetup.mockInput.pressEnter()
    await Bun.sleep(35)
    await appSetup.renderOnce()
    expect(exportedFiles).toEqual([
      { filename: "transcript.md", content: "# AI4J Exported Transcript\n\nAll good.\n" },
    ])
    expect(appSetup.captureCharFrame()).toContain("Exported transcript.md")

    appSetup.renderer.destroy()
  })
})

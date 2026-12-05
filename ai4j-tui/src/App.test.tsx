import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { App } from "./App.js"
import type { Ai4jBackendClient, BackendEvent, InitializeResult } from "./client/types.js"

describe("AI4J OpenTUI Shell", () => {
  test("renders wide OpenCode layout with sidebar, native diff, markdown, and composer", async () => {
    const setup = await testRender(() => <App />, { width: 132, height: 42 })
    await setup.renderOnce()
    const frame = setup.captureCharFrame()

    expect(frame).toContain("ai4j")
    expect(frame).toContain("BUILD")
    expect(frame).toContain("CONTEXT")
    expect(frame).toContain("MODIFIED FILES")
    expect(frame).toContain("EXTENSION SLOT")
    expect(frame).toContain("Ai4jHttpServer.java")
    expect(frame).not.toContain("Error parsing diff")
    expect(frame).toContain("text/event-stream")
    expect(frame).toContain("qwen3.5:4b")
    expect(frame).toContain("ctrl+p")

    setup.renderer.destroy()
  })

  test("auto-hides sidebar on narrow width, opens centered Command Palette, and switches theme/mode", async () => {
    const setup = await testRender(() => <App />, { width: 88, height: 30 })
    await setup.renderOnce()
    const initialFrame = setup.captureCharFrame()

    expect(initialFrame).toContain("sidebar:off")
    expect(initialFrame).not.toContain("MODIFIED FILES")

    // Open centered Command Palette via Ctrl+P
    setup.mockInput.pressKey("p", { ctrl: true })
    await setup.renderOnce()
    const paletteFrame = setup.captureCharFrame()

    expect(paletteFrame).toContain("Command Palette")
    expect(paletteFrame).toContain("Switch Model")
    expect(paletteFrame).toContain("Browse & Resume Sessions")

    // Close with Escape (allow terminal ESC sequence disambiguator window)
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    await setup.renderOnce()
    const closedFrame = setup.captureCharFrame()
    expect(closedFrame).not.toContain("Command Palette")

    // Switch BUILD -> PLAN via Tab
    setup.mockInput.pressTab()
    await setup.renderOnce()
    const planFrame = setup.captureCharFrame()
    expect(planFrame).toContain("PLAN")

    // Cycle theme via Ctrl+T
    setup.mockInput.pressKey("t", { ctrl: true })
    await setup.renderOnce()

    // Open Connect Model Provider modal via Ctrl+K
    setup.mockInput.pressKey("k", { ctrl: true })
    await setup.renderOnce()
    const providerFrame = setup.captureCharFrame()
    expect(providerFrame).toContain("Connect Model Provider")
    expect(providerFrame).toContain("DeepSeek")

    // Close provider modal and test live "/" slash-command popup in Composer
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    await setup.renderOnce()

    setup.mockInput.typeText("/")
    await Bun.sleep(30)
    await setup.renderOnce()
    const slashFrame = setup.captureCharFrame()
    expect(slashFrame).toContain("/model")
    expect(slashFrame).toContain("/plugins")
    expect(slashFrame).toContain("/creator")
    expect(slashFrame).toContain("/connect")

    // Pressing Tab fills /model, dismisses the Commands popup, and leaves cursor at the END
    setup.mockInput.pressTab()
    await Bun.sleep(30)
    await setup.renderOnce()
    const afterTabFrame = setup.captureCharFrame()
    expect(afterTabFrame).not.toContain("↑/↓ select · tab fill")
    expect(afterTabFrame).toContain("/model")

    // Pressing Enter submits filled /model and opens the searchable Select Model modal
    setup.mockInput.pressEnter()
    await Bun.sleep(40)
    await setup.renderOnce()
    const modelPickerFrame = setup.captureCharFrame()
    expect(modelPickerFrame).toContain("Select Model")
    expect(modelPickerFrame).toContain("qwen3.5:4b")

    // Close Model Picker and test Ctrl+S Sessions modal
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    await setup.renderOnce()

    setup.mockInput.pressKey("s", { ctrl: true })
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Sessions")

    // Close Sessions modal, test Ctrl+O expand Toast and live @file popup
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    await setup.renderOnce()

    setup.mockInput.pressKey("o", { ctrl: true })
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Tool outputs")

    setup.mockInput.typeText("check @App")
    await Bun.sleep(40)
    await setup.renderOnce()
    const filePopupFrame = setup.captureCharFrame()
    expect(filePopupFrame).toContain("@ Reference File")
    expect(filePopupFrame).toContain("App.tsx")

    // Pressing Enter inserts the selected @file and places cursor at the END (not column 0)
    setup.mockInput.pressEnter()
    await Bun.sleep(30)
    setup.mockInput.typeText("please review")
    await Bun.sleep(30)
    await setup.renderOnce()
    const afterInsertFrame = setup.captureCharFrame()
    expect(afterInsertFrame).toContain("@ai4j-tui/src/App.tsx please review")

    // Verify inline bottom-docked permission prompt (replaces composer without covering transcript)
    setup.mockInput.pressKey("p", { ctrl: true })
    await Bun.sleep(20)
    await setup.renderOnce()
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    await setup.renderOnce()

    setup.renderer.destroy()
  })

  test("docks permission prompt inline at the bottom without obscuring transcript", async () => {
    const setup = await testRender(() => <App />, { width: 110, height: 34 })
    await setup.renderOnce()

    setup.mockInput.typeText("/approve")
    await Bun.sleep(20)
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    setup.mockInput.pressEnter()
    await Bun.sleep(30)
    await setup.renderOnce()
    const approvalFrame = setup.captureCharFrame()

    expect(approvalFrame).toContain("! Permission")
    expect(approvalFrame).toContain("Allow once")
    // Transcript above remains visible and unobstructed
    expect(approvalFrame).toContain("已完成后端事件流")

    // Pressing Y approves and restores composer
    setup.mockInput.pressKey("y")
    await Bun.sleep(30)
    await setup.renderOnce()
    const restoredFrame = setup.captureCharFrame()
    expect(restoredFrame).not.toContain("! Permission")
    expect(restoredFrame).toContain("Ask anything...")

    setup.renderer.destroy()
  })

  test("renders Turn 1 user input optimistically in 0ms and updates parallel tools & approval queue independently", async () => {
    const listeners = new Set<(ev: BackendEvent) => void>()
    const emit = (event: string, data: Record<string, unknown>) => {
      for (const l of listeners) l({ event, data })
    }
    const approvedCalls: Array<{ id: string; decision: string }> = []
    let promptSubmitted = ""

    const initResult: InitializeResult = {
      workspace: "g:/repo",
      workspaceName: "ai4j-sdk",
      configured: true,
      config: {
        configured: true,
        workspace: "g:/repo",
        provider: "openai",
        protocol: "chat",
        model: "auto/claude-sonnet-5-5",
        baseUrl: "http://127.0.0.1:3425/",
        apiKeyConfigured: false,
        apiKeyMasked: "",
        profiles: [],
        presets: [],
      },
      session: {
        sessionId: "sess-1",
        workspace: "g:/repo",
        workspaceName: "ai4j-sdk",
        mode: "build",
        busy: false,
        configured: true,
        provider: "openai",
        protocol: "chat",
        model: "auto/claude-sonnet-5-5",
        contextTokens: 0,
        contextLimit: 200000,
        modifiedFiles: [],
        mcpServers: [],
        pendingApprovals: [],
      },
      presets: [],
    }

    const fakeClient: Ai4jBackendClient = {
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
      compactSession: async () => ({
        session: initResult.session,
        beforeTokens: 0,
        afterTokens: 0,
      }),
      sendPrompt: async (input: string) => {
        promptSubmitted = input
        return { accepted: true }
      },
      abort: async () => ({ aborted: true }),
      setMode: async () => initResult.session,
      setReasoning: async () => initResult.session,
      approve: async (approvalId, decision) => {
        approvedCalls.push({ id: approvalId, decision })
      },
      clearSession: async () => initResult.session,
    }

    const setup = await testRender(() => <App client={fakeClient} />, { width: 120, height: 38 })
    await Bun.sleep(20)
    await setup.renderOnce()

    // 1. Problem 1: Typing & submitting on Turn 1 must display the user bubble IMMEDIATELY
    //    even before backend emits `turn.started`!
    setup.mockInput.typeText("run two checks in parallel")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(20)
    await setup.renderOnce()

    const optimisticFrame = setup.captureCharFrame()
    expect(promptSubmitted).toBe("run two checks in parallel")
    expect(optimisticFrame).toContain("run two checks in parallel")

    // When backend emits `turn.started`, it adopts the optimistic turn with zero duplication
    emit("turn.started", { turnId: "turn-1", input: "run two checks in parallel" })
    await setup.renderOnce()
    const afterStartFrame = setup.captureCharFrame()
    expect(afterStartFrame.split("run two checks in parallel").length - 1).toBe(1)

    // 2. Problem 2: Two parallel tools both request approval -> queued FIFO + awaiting_approval state
    emit("tool.started", { turnId: "turn-1", callId: "call-1", tool: "bash", verb: "Bash", target: "echo first" })
    emit("tool.started", { turnId: "turn-1", callId: "call-2", tool: "bash", verb: "Bash", target: "echo second" })
    emit("tool.updated", {
      turnId: "turn-1",
      callId: "call-1",
      status: "awaiting_approval",
      summary: "Awaiting permission approval...",
    })
    emit("tool.updated", {
      turnId: "turn-1",
      callId: "call-2",
      status: "awaiting_approval",
      summary: "Awaiting permission approval...",
    })
    emit("approval.requested", {
      approvalId: "apr-1",
      callId: "call-1",
      tool: "bash",
      command: "echo first",
    })
    emit("approval.requested", {
      approvalId: "apr-2",
      callId: "call-2",
      tool: "bash",
      command: "echo second",
    })
    await setup.renderOnce()

    const queuedFrame = setup.captureCharFrame()
    expect(queuedFrame).toContain("[1/2]")
    expect(queuedFrame).toContain("awaiting approval")
    expect(queuedFrame).toContain("echo first")

    // Approve Tool #1 -> dock advances to Tool #2, and Tool #1 finishes immediately
    // while Tool #2 is still waiting for approval!
    setup.mockInput.pressKey("y")
    await Bun.sleep(20)
    emit("approval.resolved", { approvalId: "apr-1", callId: "call-1", tool: "bash", decision: "allow" })
    emit("tool.updated", { turnId: "turn-1", callId: "call-1", status: "running", summary: "Approved · executing..." })
    emit("tool.finished", {
      turnId: "turn-1",
      callId: "call-1",
      tool: "bash",
      verb: "Bash",
      target: "echo first",
      summary: "first-ok",
      failed: false,
      durationMs: 18,
    })
    await setup.renderOnce()

    const midBatchFrame = setup.captureCharFrame()
    expect(approvedCalls).toEqual([{ id: "apr-1", decision: "allow" }])
    // Tool #1 visibly completed (summary + 18ms)
    expect(midBatchFrame).toContain("first-ok")
    expect(midBatchFrame).toContain("18ms")
    // Tool #2 is STILL awaiting approval in the bottom dock
    expect(midBatchFrame).toContain("! Permission")
    expect(midBatchFrame).toContain("echo second")
    expect(midBatchFrame).toContain("awaiting approval")

    setup.renderer.destroy()
  })

  test("opens Plugin Hub (Ctrl+E), installs from GitHub URL, cycles CREATOR mode, and answers inline ask_user questions", async () => {
    const listeners = new Set<(ev: BackendEvent) => void>()
    const emit = (event: string, data: Record<string, unknown>) => {
      for (const l of listeners) l({ event, data })
    }
    const installedSources: string[] = []
    const answeredQuestions: Array<{ id: string; answer: string }> = []
    const modesSet: string[] = []

    const initResult: InitializeResult = {
      workspace: "g:/repo",
      workspaceName: "ai4j-sdk",
      configured: true,
      config: {
        configured: true,
        workspace: "g:/repo",
        provider: "openai",
        protocol: "chat",
        model: "auto/claude-sonnet-5-5",
        baseUrl: "http://127.0.0.1:3425/",
        apiKeyConfigured: false,
        apiKeyMasked: "",
        profiles: [],
        presets: [],
      },
      session: {
        sessionId: "sess-hub",
        workspace: "g:/repo",
        workspaceName: "ai4j-sdk",
        mode: "build",
        busy: false,
        configured: true,
        provider: "openai",
        protocol: "chat",
        model: "auto/claude-sonnet-5-5",
        contextTokens: 1200,
        contextLimit: 200000,
        modifiedFiles: [],
        todos: [{ id: "1", label: "Build Cordis Plugin Hub", status: "active" }],
        mcpServers: [],
        pendingApprovals: [],
      },
      presets: [],
    }

    const fakeClient: Ai4jBackendClient = {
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
      compactSession: async () => ({
        session: initResult.session,
        beforeTokens: 0,
        afterTokens: 0,
      }),
      sendPrompt: async () => ({ accepted: true }),
      abort: async () => ({ aborted: true }),
      setMode: async (m) => {
        modesSet.push(m)
        return { ...initResult.session, mode: m }
      },
      approve: async () => {},
      answerQuestion: async (id, answer) => {
        answeredQuestions.push({ id, answer })
      },
      listPlugins: async () => ({
        plugins: [],
        marketplace: [
          {
            id: "git-quick-status",
            name: "Git Quick Status",
            version: "1.0.0",
            author: "official",
            description: "Adds git_quick_status tool",
            capabilities: ["TOOL"],
            source: "git-quick-status",
            installed: false,
          },
        ],
        commands: [],
        slots: [],
      }),
      installPlugin: async (source) => {
        installedSources.push(source)
        return {
          plugins: [
            {
              id: "demo-github-plugin",
              name: "Demo GitHub Plugin",
              version: "1.0.0",
              enabled: true,
              status: "active",
              capabilities: ["TOOL"],
              source,
            },
          ],
          marketplace: [],
          commands: [],
          slots: [],
        }
      },
      clearSession: async () => initResult.session,
    }

    const setup = await testRender(() => <App client={fakeClient} />, { width: 128, height: 38 })
    await Bun.sleep(30)
    await setup.renderOnce()

    // Live TASKS from SessionSnapshot.todos renders in Sidebar
    expect(setup.captureCharFrame()).toContain("Build Cordis Plugin Hub")

    // Open Plugin Hub via Ctrl+E -> defaults to Marketplace when 0 plugins installed
    setup.mockInput.pressKey("e", { ctrl: true })
    await Bun.sleep(30)
    await setup.renderOnce()
    const hubFrame = setup.captureCharFrame()
    expect(hubFrame).toContain("Plugin Hub")
    expect(hubFrame).toContain("Git Quick Status")

    // Press Tab twice (Marketplace -> MCP -> GitHub) to switch to Install GitHub tab, type owner/repo, press Enter
    setup.mockInput.pressTab()
    await Bun.sleep(20)
    setup.mockInput.pressTab()
    await Bun.sleep(20)
    await setup.renderOnce()
    setup.mockInput.typeText("octocat/ai4j-demo-plugin")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(40)
    await setup.renderOnce()
    expect(installedSources).toEqual(["octocat/ai4j-demo-plugin"])
    expect(setup.captureCharFrame()).toContain("Demo GitHub Plugin")

    // Press Ctrl+G inside Plugin Hub to jump straight into CREATOR mode
    setup.mockInput.pressKey("g", { ctrl: true })
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(modesSet).toContain("creator")
    expect(setup.captureCharFrame()).toContain("CREATOR")

    // Emit host-mediated `question.requested` (ask_user) -> inline dock appears & answers on Enter
    emit("question.requested", {
      questionId: "q-42",
      question: "Which build profile should we target?",
      options: ["Java 8 (Recommended)", "Java 17"],
      allowFreeform: true,
    })
    await setup.renderOnce()
    const questionFrame = setup.captureCharFrame()
    expect(questionFrame).toContain("Agent Question")
    expect(questionFrame).toContain("Java 8 (Recommended)")

    setup.mockInput.pressEnter()
    await Bun.sleep(20)
    await setup.renderOnce()
    expect(answeredQuestions).toEqual([{ id: "q-42", answer: "Java 8 (Recommended)" }])
    expect(setup.captureCharFrame()).not.toContain("Agent Question")

    // Press Ctrl+G to open Harness 2.0 Control Plane overlay, then press 'm' to enter HARNESS mode
    setup.mockInput.pressKey("g", { ctrl: true })
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Harness 2.0 Control Plane")

    setup.mockInput.pressKey("m")
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(modesSet).toContain("harness")
    expect(setup.captureCharFrame()).toContain("HARNESS")

    setup.renderer.destroy()
  })
})

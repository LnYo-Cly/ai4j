import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { App } from "./App.js"
import { HttpA2uiClient, type A2uiApiClient } from "./client/a2uiClient.js"
import type {
  A2uiActionResponse,
  A2uiEnvelope,
  A2uiRpcResponse,
  A2uiSurfacesListResponse,
} from "./client/a2uiTypes.js"
import type { Ai4jBackendClient, BackendEvent, InitializeResult } from "./client/types.js"
import {
  applyA2uiEnvelope,
  createEmptyA2uiStore,
  isSafeA2uiUrl,
  resolvePointer,
} from "./lib/a2uiStore.js"

function makeFakeBackend(opts?: {
  a2uiClient?: A2uiApiClient
  onPrompt?: (input: string) => void
}) {
  const listeners = new Set<(ev: BackendEvent) => void>()
  const emit = (event: string, data: Record<string, unknown>) => {
    for (const fn of listeners) fn({ event, data })
  }

  const initResult: InitializeResult = {
    workspace: "/tmp/ai4j-tui-a2ui",
    workspaceName: "ai4j-tui-a2ui",
    configured: true,
    config: {
      configured: true,
      workspace: "/tmp/ai4j-tui-a2ui",
      provider: "openai",
      protocol: "chat",
      model: "gpt-4o-mini",
      baseUrl: "https://api.openai.com/v1",
      apiKeyConfigured: true,
      apiKeyMasked: "sk-***",
      profiles: [],
      presets: [],
    },
    session: {
      sessionId: "sess-a2ui-tui",
      workspace: "/tmp/ai4j-tui-a2ui",
      workspaceName: "ai4j-tui-a2ui",
      mode: "standard",
      busy: false,
      configured: true,
      provider: "openai",
      protocol: "chat",
      model: "gpt-4o-mini",
      contextTokens: 1200,
      contextLimit: 128000,
      modifiedFiles: [],
      mcpServers: [],
      pendingApprovals: [],
    },
    presets: [],
  }

  const client: Ai4jBackendClient = {
    transportLabel: "Test · A2UI",
    a2uiClient: opts?.a2uiClient,
    connect: async () => initResult,
    disconnect: async () => {},
    onEvent: (fn) => {
      listeners.add(fn)
      return () => listeners.delete(fn)
    },
    saveProvider: async () => ({
      configured: true,
      config: initResult.config,
      session: initResult.session,
    }),
    fetchModels: async () => ({ url: "", count: 0, models: [] }),
    searchFiles: async () => [],
    listSessions: async () => [],
    resumeSession: async () => ({ session: initResult.session, turns: [] }),
    deleteSession: async () => {},
    compactSession: async () => ({ beforeTokens: 0, afterTokens: 0, session: initResult.session }),
    sendPrompt: async (input) => {
      opts?.onPrompt?.(input)
      return { accepted: true }
    },
    abort: async () => ({ aborted: true }),
    setMode: async () => initResult.session,
    setReasoning: async () => initResult.session,
    approve: async () => {},
    clearSession: async () => initResult.session,
  }

  return { client, emit }
}

describe("AI4J OpenTUI A2UI v1.0 Renderer & Dock", () => {
  test("parses Golden Wire v1.0 fixture and enforces strict URL allowlist", () => {
    const goldenPath = resolve(
      import.meta.dir,
      "../../ai4j-a2ui/src/test/resources/a2ui-golden-v1.json",
    )
    const golden = JSON.parse(readFileSync(goldenPath, "utf8")) as Record<string, A2uiEnvelope>

    let store = createEmptyA2uiStore()
    store = applyA2uiEnvelope(store, golden.singleMessageCreateSurface, { turnId: "t-gold" })
    const sid = golden.singleMessageCreateSurface.createSurface!.surfaceId
    expect(store.surfaces[sid]).toBeDefined()
    expect(store.surfaces[sid].state).toBe("active")

    store = applyA2uiEnvelope(store, golden.updateComponents)
    expect(store.surfaces[sid].components.heading?.text).toBe("Configure Release Target (Validated)")

    store = applyA2uiEnvelope(store, golden.updateDataModel)
    expect(resolvePointer(store.surfaces[sid].dataModel, "/validation/message")).toBe(
      "Path verified in workspace",
    )

    store = applyA2uiEnvelope(store, golden.inboundVersionAlias)
    expect(resolvePointer(store.surfaces[sid].dataModel, "/validation/tone")).toBe("success")

    expect(isSafeA2uiUrl("https://example.com/a.png")).toBe(true)
    expect(isSafeA2uiUrl("/api/files/raw?path=a.png")).toBe(true)
    expect(isSafeA2uiUrl("data:image/png;base64,iVBORw0KGgo=")).toBe(true)
    expect(isSafeA2uiUrl("javascript:alert(1)")).toBe(false)
    expect(isSafeA2uiUrl("data:image/svg+xml,<svg/>")).toBe(false)
  })

  test("renders inline A2UI chronologically between pre/post prose without A2UI 1.0 badge and triggers /a2ui actions", async () => {
    const postedActions: A2uiEnvelope[] = []
    const followups: string[] = []
    const fakeA2ui: A2uiApiClient = {
      listSurfaces: async (): Promise<A2uiSurfacesListResponse> => ({ version: "1.0", surfaces: [] }),
      postAction: async (env): Promise<A2uiActionResponse> => {
        postedActions.push(env)
        return {
          ok: true,
          surfaceId: env.action?.surfaceId,
          state: "active",
          followupMessage: "[A2UI action surface=repo_gate_1 name=runGate env=prod]",
        }
      },
      callRpc: async (): Promise<A2uiRpcResponse> => ({ ok: true }),
    }
    const { client, emit } = makeFakeBackend({
      a2uiClient: fakeA2ui,
      onPrompt: (input) => followups.push(input),
    })

    const setup = await testRender(() => <App client={client} />, { width: 120, height: 42 })
    await Bun.sleep(20)
    await setup.renderOnce()

    emit("turn.started", { turnId: "turn-inline-1", input: "Check repo gates" })
    emit("assistant.delta", { turnId: "turn-inline-1", delta: "Pre-surface intro line.\n" })
    await Bun.sleep(50)

    emit("a2ui.surface", {
      surfaceId: "repo_gate_1",
      turnId: "turn-inline-1",
      state: "active",
      blocking: false,
      envelope: {
        version: "1.0",
        createSurface: {
          surfaceId: "repo_gate_1",
          rootId: "root",
          title: "Repo Gate Summary",
          blocking: false,
          components: [
            { id: "root", component: "Card", child: "col" },
            {
              id: "col",
              component: "Column",
              children: ["dup_h", "metrics_row", "cite_1", "bad_img", "act_row"],
            },
            { id: "dup_h", component: "Text", text: "Repo Gate Summary", variant: "h3" },
            { id: "metrics_row", component: "Row", children: ["m1", "m2", "m3"] },
            { id: "m1", component: "KeyValueMetric", label: "Templates", value: "10", hint: "files" },
            {
              id: "m2",
              component: "KeyValueMetric",
              label: "Staging",
              value: "8 docs",
              hint: "lint PASS",
              tone: "success",
            },
            { id: "m3", component: "KeyValueMetric", label: "Unit Tests", value: "0", hint: "none" },
            {
              id: "cite_1",
              component: "RagCitationCard",
              citationId: "S1",
              sourceTitle: "README.md",
              snippet: "Run test-module.sh before release.",
              score: 0.94,
            },
            { id: "bad_img", component: "Image", url: "javascript:alert(1)", alt: "XSS" },
            { id: "act_row", component: "Row", children: ["btn_dev", "btn_prod"] },
            {
              id: "btn_dev",
              component: "Button",
              label: "Run dev gate",
              variant: "primary",
              action: { "@call": { name: "runGate", args: { env: "dev" } } },
            },
            {
              id: "btn_prod",
              component: "Button",
              label: "Run prod gate",
              variant: "secondary",
              action: { "@call": { name: "runGate", args: { env: "prod" } } },
            },
          ],
          dataModel: {},
        },
      },
    })

    emit("assistant.delta", {
      turnId: "turn-inline-1",
      delta: "Post-surface closing summary.",
    })
    await Bun.sleep(50)
    emit("turn.completed", {
      turnId: "turn-inline-1",
      output: "Pre-surface intro line.\nPost-surface closing summary.",
      durationMs: 420,
    })
    await setup.renderOnce()

    const frame = setup.captureCharFrame()
    const idxPre = frame.indexOf("Pre-surface intro line.")
    const idxSurface = frame.indexOf("Repo Gate Summary")
    const idxPost = frame.indexOf("Post-surface closing summary.")
    expect(idxPre).toBeGreaterThan(-1)
    expect(idxSurface).toBeGreaterThan(idxPre)
    expect(idxPost).toBeGreaterThan(idxSurface)
    expect(frame).not.toContain("A2UI 1.0")
    expect(frame.split("Repo Gate Summary").length - 1).toBe(1)
    expect(frame).toContain("Templates")
    expect(frame).toContain("lint PASS")
    expect(frame).toContain("[S1]")
    expect(frame).toContain("image blocked: unsafe URL")
    expect(frame).toContain("[1] Run dev gate")
    expect(frame).toContain("[2] Run prod gate")
    expect(frame).toContain("Run /a2ui 1..2 to trigger")

    // Trigger inline button #2 via /a2ui 2 slash command
    setup.mockInput.typeText("/a2ui 2")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(40)
    await setup.renderOnce()

    expect(postedActions).toHaveLength(1)
    expect(postedActions[0].action?.surfaceId).toBe("repo_gate_1")
    expect(postedActions[0].action?.name).toBe("runGate")
    expect(postedActions[0].action?.context).toEqual({ env: "prod" })
    expect(followups).toContain("[A2UI action surface=repo_gate_1 name=runGate env=prod]")

    setup.renderer.destroy()
  })

  test("handles blocking ask_user A2UI dock keyboard editing, @checks validation, approval priority, and submit", async () => {
    const postedActions: A2uiEnvelope[] = []
    const fakeA2ui: A2uiApiClient = {
      listSurfaces: async (): Promise<A2uiSurfacesListResponse> => ({ version: "1.0", surfaces: [] }),
      postAction: async (env): Promise<A2uiActionResponse> => {
        postedActions.push(env)
        return {
          ok: true,
          surfaceId: env.action?.surfaceId,
          state: "submitted",
        }
      },
      callRpc: async (): Promise<A2uiRpcResponse> => ({ ok: true }),
    }
    const { client, emit } = makeFakeBackend({ a2uiClient: fakeA2ui })

    const setup = await testRender(() => <App client={client} />, { width: 120, height: 42 })
    await Bun.sleep(20)
    await setup.renderOnce()

    emit("turn.started", { turnId: "turn-form-1", input: "Design deploy config" })
    emit("a2ui.surface", {
      surfaceId: "ask_ms_1",
      turnId: "turn-form-1",
      callId: "call-ask-1",
      state: "active",
      blocking: true,
      envelope: {
        version: "1.0",
        createSurface: {
          surfaceId: "ask_ms_1",
          rootId: "root",
          title: "Deploy Parameters",
          blocking: true,
          sendDataModel: true,
          components: [
            { id: "root", component: "Card", child: "col" },
            {
              id: "col",
              component: "Column",
              children: ["dup_title", "f_name", "f_env", "f_rep", "f_auth", "btn_submit"],
            },
            { id: "dup_title", component: "Text", text: "Deploy Parameters", variant: "h3" },
            {
              id: "f_name",
              component: "TextField",
              label: "Service Name",
              placeholder: "order-service",
              value: { "@path": "/serviceName" },
              "@checks": [{ rule: "required", message: "Service name is required" }],
            },
            {
              id: "f_env",
              component: "ChoicePicker",
              label: "Environment",
              options: ["dev", "staging", "prod"],
              value: { "@path": "/env" },
            },
            {
              id: "f_rep",
              component: "Slider",
              label: "Replicas",
              min: 1,
              max: 10,
              step: 1,
              value: { "@path": "/replicas" },
            },
            {
              id: "f_auth",
              component: "CheckBox",
              label: "Enable Auth",
              value: { "@path": "/enableAuth" },
            },
            {
              id: "btn_submit",
              component: "Button",
              label: "Confirm Deploy",
              variant: "primary",
              action: { "@call": { name: "submitForm", args: { surfaceId: "ask_ms_1" } } },
            },
          ],
          dataModel: {
            serviceName: "",
            env: "staging",
            replicas: 3,
            enableAuth: true,
          },
        },
      },
    })
    await setup.renderOnce()

    const initialDockFrame = setup.captureCharFrame()
    expect(initialDockFrame).toContain("Deploy Parameters")
    expect(initialDockFrame.split("Deploy Parameters").length - 1).toBe(1)
    expect(initialDockFrame).not.toContain("A2UI 1.0")
    expect(initialDockFrame).toContain("Confirm Deploy")

    // Negative control: jump to Confirm Deploy while required field is empty -> shows inline error & blocks submit
    setup.mockInput.pressArrow("up")
    await Bun.sleep(15)
    setup.mockInput.pressEnter()
    await Bun.sleep(20)
    await setup.renderOnce()
    expect(postedActions).toHaveLength(0)
    expect(setup.captureCharFrame()).toContain("Service name is required")

    // Move back Down to focused TextField and type "order-api"
    setup.mockInput.pressArrow("down")
    await Bun.sleep(15)
    setup.mockInput.typeText("order-api")
    await Bun.sleep(20)

    // Move Down to ChoicePicker -> press Right (staging -> prod)
    setup.mockInput.pressArrow("down")
    await Bun.sleep(15)
    setup.mockInput.pressArrow("right")
    await Bun.sleep(15)

    // Move Down to Slider -> press Right (3 -> 4)
    setup.mockInput.pressArrow("down")
    await Bun.sleep(15)
    setup.mockInput.pressArrow("right")
    await Bun.sleep(15)

    // Move Down to CheckBox -> press Space (true -> false)
    setup.mockInput.pressArrow("down")
    await Bun.sleep(15)
    setup.mockInput.pressKey(" ")
    await Bun.sleep(15)
    await setup.renderOnce()

    // Priority invariant: host-owned Tool Approval always supersedes InlineA2uiDock
    emit("approval.requested", {
      approvalId: "apr-priority-1",
      tool: "bash",
      command: "echo priority-check",
    })
    await setup.renderOnce()
    const approvalFrame = setup.captureCharFrame()
    expect(approvalFrame).toContain("echo priority-check")
    expect(approvalFrame).not.toContain("Confirm Deploy")

    emit("approval.resolved", { approvalId: "apr-priority-1", decision: "allow", tool: "bash" })
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Confirm Deploy")

    // Wrap Up to Confirm Deploy button & press Enter to submit preserved edited form state
    setup.mockInput.pressArrow("up")
    await Bun.sleep(15)
    setup.mockInput.pressEnter()
    await Bun.sleep(40)
    await setup.renderOnce()

    expect(postedActions).toHaveLength(1)
    expect(postedActions[0].action?.surfaceId).toBe("ask_ms_1")
    expect(postedActions[0].action?.name).toBe("submitForm")
    expect(postedActions[0].action?.dataModel).toEqual({
      serviceName: "order-api",
      env: "prod",
      replicas: 4,
      enableAuth: false,
    })
    // Dock closes cleanly once state transitions to submitted
    expect(setup.captureCharFrame()).not.toContain("Confirm Deploy")

    setup.renderer.destroy()
  })

  test("HttpA2uiClient sends authorized workspace-scoped GET /a2ui/surfaces, POST /a2ui/action, and POST /a2ui/rpc", async () => {
    const received: Array<{ method: string; path: string; workspace: string | null; auth: string | null; body?: unknown }> = []
    const srv = Bun.serve({
      port: 0,
      hostname: "127.0.0.1",
      async fetch(req) {
        const u = new URL(req.url)
        const body = req.method === "POST" ? await req.json() : undefined
        received.push({
          method: req.method,
          path: u.pathname,
          workspace: u.searchParams.get("workspace"),
          auth: req.headers.get("authorization"),
          body,
        })
        if (u.pathname === "/a2ui/surfaces") {
          return Response.json({ version: "1.0", surfaces: [] })
        }
        if (u.pathname === "/a2ui/action") {
          return Response.json({ ok: true, surfaceId: "s1", state: "submitted" })
        }
        if (u.pathname === "/a2ui/rpc") {
          return Response.json({ ok: true, callId: "c1", dataModelUpdates: { "/valid": true } })
        }
        return new Response("not found", { status: 404 })
      },
    })
    try {
      const api = new HttpA2uiClient({
        getConnection: () => ({
          baseUrl: `http://127.0.0.1:${srv.port}`,
          workspace: "/tmp/ws-a2ui",
          token: "tok-secret",
        }),
      })
      const list = await api.listSurfaces()
      expect(list.version).toBe("1.0")
      const act = await api.postAction({
        version: "1.0",
        action: { surfaceId: "s1", name: "submit", dataModel: { env: "prod" } },
      })
      expect(act.ok).toBe(true)
      expect(act.state).toBe("submitted")
      const rpc = await api.callRpc({
        version: "1.0",
        callAgentFunction: { callId: "c1", surfaceId: "s1", name: "studio.validatePath" },
      })
      expect(rpc.ok).toBe(true)
      expect(rpc.dataModelUpdates).toEqual({ "/valid": true })

      expect(received.map((r) => `${r.method} ${r.path}`)).toEqual([
        "GET /a2ui/surfaces",
        "POST /a2ui/action",
        "POST /a2ui/rpc",
      ])
      expect(received.every((r) => r.workspace === "/tmp/ws-a2ui")).toBe(true)
      expect(received.every((r) => r.auth === "Bearer tok-secret")).toBe(true)
    } finally {
      srv.stop(true)
    }
  })
})

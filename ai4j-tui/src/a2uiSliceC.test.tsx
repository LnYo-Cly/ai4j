import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { App } from "./App.js"
import type { A2uiApiClient } from "./client/a2uiClient.js"
import type {
  A2uiActionResponse,
  A2uiEnvelope,
  A2uiRpcResponse,
  A2uiSurfaceState,
  A2uiSurfacesListResponse,
} from "./client/a2uiTypes.js"
import type { Ai4jBackendClient, BackendEvent, InitializeResult } from "./client/types.js"
import { TuiA2uiSurface } from "./components/TuiA2uiSurface.js"
import { padCellDisplay, renderProgressTrack } from "./components/TuiA2uiDataWidgets.js"
import {
  abortStreamingA2uiSurface,
  applyA2uiEnvelope,
  buildCollapsedA2uiHint,
  createEmptyA2uiStore,
  insertInlineA2uiSegment,
  normalizeReplayedTurnsAndSurfaces,
  removeInlineA2uiSegment,
  startStreamingA2uiSurface,
  stripRawA2uiTags,
} from "./lib/a2uiStore.js"
import { stringDisplayWidth } from "./lib/displayWidth.js"
import { getThemeByName } from "./theme/themes.js"

const GATE_ENVELOPE: A2uiEnvelope = {
  version: "1.0",
  createSurface: {
    surfaceId: "gate_matrix_1",
    rootId: "root",
    title: "仓库状态与测试门禁",
    blocking: false,
    components: [
      { id: "root", component: "Column", children: ["gate_tbl", "cov_bar", "footer_row"] },
      {
        id: "gate_tbl",
        component: "DataTable",
        caption: "最近门禁结果（本地实跑）",
        columns: [
          { key: "env", label: "环境" },
          { key: "docs", label: "渲染文档", align: "right" },
          { key: "status", label: "门禁" },
          { key: "note", label: "说明" },
        ],
        rows: [
          { env: "dev", docs: "5 docs", status: "PASS", note: "lint + validate 全部通过" },
          { env: "prod", docs: "8 docs", status: "PASS", note: "负向用例拦截正常" },
        ],
      },
      {
        id: "cov_bar",
        component: "ProgressBar",
        label: "单测与门禁覆盖率",
        value: 92,
        max: 100,
        tone: "success",
        hint: "11 / 12 项本地门禁校验通过",
      },
      { id: "footer_row", component: "Row", children: ["st_badge", "btn_prod"] },
      { id: "st_badge", component: "StatusBadge", label: "ALL GREEN", tone: "success", detail: "可安全进入下一步" },
      {
        id: "btn_prod",
        component: "Button",
        label: "跑 prod 门禁",
        variant: "primary",
        action: { "@call": { name: "runProdGate", args: { env: "prod" } } },
      },
    ],
    dataModel: {},
  },
}

const ARCHIVED_REPLAY_ENVELOPE: A2uiEnvelope = {
  version: "1.0",
  createSurface: {
    surfaceId: "hist_gate_t1",
    rootId: "root",
    title: "历史扫描快照（Turn 1）",
    blocking: false,
    components: [
      { id: "root", component: "Column", children: ["t1_tbl", "t1_badge"] },
      {
        id: "t1_tbl",
        component: "DataTable",
        caption: "Turn 1 环境对照",
        columns: ["Env", "Docs", "Gate"],
        rows: [
          ["dev", "5", "PASS"],
          ["prod", "8", "FAIL"],
        ],
      },
      { id: "t1_badge", component: "StatusBadge", label: "ARCHIVED SNAPSHOT", tone: "neutral", detail: "只读历史快照" },
    ],
    dataModel: {},
  },
}

const ACTIVE_REPLAY_ENVELOPE: A2uiEnvelope = {
  version: "1.0",
  createSurface: {
    surfaceId: "latest_action_t2",
    rootId: "root",
    title: "最新一轮可执行面板（Turn 2）",
    blocking: false,
    components: [
      { id: "root", component: "Column", children: ["t2_bar", "t2_row"] },
      { id: "t2_bar", component: "ProgressBar", label: "发布准备度", value: 100, max: 100, tone: "success", hint: "所有检查均已就绪" },
      { id: "t2_row", component: "Row", children: ["t2_badge", "t2_btn"] },
      { id: "t2_badge", component: "StatusBadge", label: "READY", tone: "info", detail: "恢复后保持可交互" },
      {
        id: "t2_btn",
        component: "Button",
        label: "触发部署预检",
        variant: "primary",
        action: { "@call": { name: "triggerPreflight", args: { target: "prod" } } },
      },
    ],
    dataModel: {},
  },
}

function makeSliceCBackend(opts?: {
  a2uiClient?: A2uiApiClient
  resumedTurns?: unknown[]
  onPrompt?: (input: string) => void
}) {
  const listeners = new Set<(ev: BackendEvent) => void>()
  const emit = (event: string, data: Record<string, unknown>) => {
    for (const fn of listeners) fn({ event, data })
  }

  const initResult: InitializeResult = {
    workspace: "/tmp/ai4j-tui-slice-c",
    workspaceName: "ai4j-tui-slice-c",
    configured: true,
    config: {
      configured: true,
      workspace: "/tmp/ai4j-tui-slice-c",
      provider: "openai",
      protocol: "responses",
      model: "gpt-4o-mini",
      baseUrl: "https://api.openai.com/v1",
      apiKeyConfigured: true,
      apiKeyMasked: "sk-***",
      profiles: [],
      presets: [],
    },
    session: {
      sessionId: "sess-slice-c",
      workspace: "/tmp/ai4j-tui-slice-c",
      workspaceName: "ai4j-tui-slice-c",
      mode: "standard",
      busy: false,
      configured: true,
      provider: "openai",
      protocol: "responses",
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
    transportLabel: "Test · Slice C",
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
    listSessions: async () => [
      {
        sessionId: "sess-replay-c",
        summary: "Persisted Replay Session",
        updatedAt: Date.now(),
        isCurrent: false,
      },
    ],
    resumeSession: async (sessionId) => ({
      session: { ...initResult.session, sessionId },
      turns: opts?.resumedTurns ?? [],
    }),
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

describe("Slice C: OpenTUI A2UI Data Primitives, Streaming Indicator & Exact-Position Replay", () => {
  test("store streaming lifecycle, tag stripping, CJK cell padding, and replay normalization stay exact", () => {
    let store = createEmptyA2uiStore()
    store = startStreamingA2uiSurface(store, "stream_1", { turnId: "t1", title: "Live Panel" })
    expect(store.surfaces.stream_1?.state).toBe("streaming")
    expect(store.surfaces.stream_1?.title).toBe("Live Panel")

    store = abortStreamingA2uiSurface(store, "stream_1")
    expect(store.surfaces.stream_1).toBeUndefined()
    expect(store.order).toEqual([])

    store = applyA2uiEnvelope(store, GATE_ENVELOPE, { turnId: "t1", state: "archived" })
    // startStreaming does not overwrite an already materialized surface
    store = startStreamingA2uiSurface(store, "gate_matrix_1", { title: "Should Not Clobber" })
    expect(store.surfaces.gate_matrix_1?.state).toBe("archived")
    expect(buildCollapsedA2uiHint(store.surfaces.gate_matrix_1)).toBe("1 table · 1 progress · 1 action")

    const withSeg = insertInlineA2uiSegment(
      { id: "a-t1", role: "assistant", timestamp: "16:00", text: "Hello " },
      "ghost_1",
    )
    const cleaned = removeInlineA2uiSegment(withSeg, "ghost_1")
    expect(cleaned.segments).toBeUndefined()

    expect(stripRawA2uiTags("Intro\n<a2ui>{bad}</a2ui>\nOutro")).toBe("Intro\n\nOutro")
    expect(stripRawA2uiTags("Intro\n<a2ui>{\"partial\":true")).toBe("Intro")

    const paddedCjk = padCellDisplay("环境", 8, "right")
    expect(stringDisplayWidth(paddedCjk)).toBe(8)
    expect(paddedCjk).toBe("    环境")
    const track = renderProgressTrack(50, 10)
    expect(track.filled).toBe("━━━━━")
    expect(track.empty).toBe("─────")

    const replayed = normalizeReplayedTurnsAndSurfaces([
      {
        id: "a-rep-1",
        role: "assistant",
        timestamp: "15:10",
        text: "前文<a2ui>{\"raw\":1}</a2ui>后文",
        segments: [
          { type: "text", text: "Turn 1 前文" },
          { type: "a2ui", surfaceId: "hist_gate_t1", state: "archived", envelope: ARCHIVED_REPLAY_ENVELOPE },
          { type: "text", text: "Turn 1 后文" },
        ],
      },
    ])
    expect(replayed.turns[0].text).toBe("前文后文")
    expect(replayed.turns[0].segments).toEqual([
      { kind: "text", text: "Turn 1 前文" },
      { kind: "a2ui", surfaceId: "hist_gate_t1" },
      { kind: "text", text: "Turn 1 后文" },
    ])
    expect(replayed.seededSurfaces).toHaveLength(1)
    expect(replayed.seededSurfaces[0].surfaceId).toBe("hist_gate_t1")
    expect(replayed.seededSurfaces[0].state).toBe("archived")
  })

  test("anchors open-tag a2ui.streaming in place, swaps into DataTable/ProgressBar/StatusBadge, and clears aborted ghosts", async () => {
    const fakeA2ui: A2uiApiClient = {
      listSurfaces: async (): Promise<A2uiSurfacesListResponse> => ({ version: "1.0", surfaces: [] }),
      postAction: async (): Promise<A2uiActionResponse> => ({ ok: true }),
      callRpc: async (): Promise<A2uiRpcResponse> => ({ ok: true }),
    }
    const { client, emit } = makeSliceCBackend({ a2uiClient: fakeA2ui })

    const setup = await testRender(() => <App client={client} />, { width: 120, height: 46 })
    await Bun.sleep(20)
    await setup.renderOnce()

    emit("turn.started", { turnId: "live-c1", input: "检查门禁" })
    emit("assistant.delta", { turnId: "live-c1", delta: "步骤一：完成扫描，门禁结果如下：\n" })
    await Bun.sleep(40)
    emit("a2ui.streaming", {
      turnId: "live-c1",
      surfaceId: "gate_matrix_1",
      title: "仓库状态与测试门禁",
      state: "streaming",
    })
    await setup.renderOnce()

    const streamingFrame = setup.captureCharFrame()
    expect(streamingFrame).toContain("步骤一：完成扫描，门禁结果如下：")
    expect(streamingFrame).toContain("仓库状态与测试门禁")
    expect(streamingFrame).toContain("streaming…")

    // Swap streaming placeholder seamlessly into validated surface
    emit("a2ui.surface", {
      turnId: "live-c1",
      surfaceId: "gate_matrix_1",
      state: "active",
      blocking: false,
      envelope: GATE_ENVELOPE,
    })
    emit("assistant.delta", { turnId: "live-c1", delta: "步骤二：以上门禁均已通过。" })
    await Bun.sleep(40)
    emit("turn.completed", {
      turnId: "live-c1",
      output: "步骤一：完成扫描，门禁结果如下：\n步骤二：以上门禁均已通过。",
      durationMs: 650,
    })
    await setup.renderOnce()

    const liveFrame = setup.captureCharFrame()
    const idxPre = liveFrame.indexOf("步骤一：完成扫描")
    const idxTable = liveFrame.indexOf("最近门禁结果（本地实跑）")
    const idxPost = liveFrame.indexOf("步骤二：以上门禁均已通过")
    expect(idxPre).toBeGreaterThan(-1)
    expect(idxTable).toBeGreaterThan(idxPre)
    expect(idxPost).toBeGreaterThan(idxTable)
    expect(liveFrame).not.toContain("streaming…")
    expect(liveFrame).not.toContain("A2UI 1.0")
    expect(liveFrame).toContain("5 docs")
    expect(liveFrame).toContain("● PASS")
    expect(liveFrame).toContain("单测与门禁覆盖率")
    expect(liveFrame).toContain("92%")
    expect(liveFrame).toContain("━")
    expect(liveFrame).toContain("● ALL GREEN")
    expect(liveFrame).toContain("[1] 跑 prod 门禁")

    // Negative control: aborted open-tag streaming placeholder clears cleanly
    emit("turn.started", { turnId: "live-c2", input: "验证回退" })
    emit("assistant.delta", { turnId: "live-c2", delta: "尝试渲染草稿：\n" })
    await Bun.sleep(40)
    emit("a2ui.streaming", {
      turnId: "live-c2",
      surfaceId: "aborted_ghost_1",
      title: "Invalid Draft",
      state: "streaming",
    })
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Invalid Draft")

    emit("a2ui.streaming", {
      turnId: "live-c2",
      surfaceId: "aborted_ghost_1",
      state: "aborted",
      reason: "UNKNOWN_COMPONENT",
    })
    emit("assistant.delta", { turnId: "live-c2", delta: "草稿已安全回退。" })
    await Bun.sleep(40)
    emit("turn.completed", { turnId: "live-c2", output: "尝试渲染草稿：\n草稿已安全回退。", durationMs: 210 })
    await setup.renderOnce()

    const afterAbortFrame = setup.captureCharFrame()
    expect(afterAbortFrame).not.toContain("Invalid Draft")
    expect(afterAbortFrame).not.toContain("streaming…")
    expect(afterAbortFrame).toContain("草稿已安全回退。")

    setup.renderer.destroy()
  })

  test("renders DataTable, ProgressBar, and StatusBadge cleanly in narrow 80x28 terminals", async () => {
    const store = applyA2uiEnvelope(createEmptyA2uiStore(), GATE_ENVELOPE, { state: "active" })
    const surface: A2uiSurfaceState = store.surfaces.gate_matrix_1
    const theme = getThemeByName("ai4j-dark")

    const setup = await testRender(
      () => <TuiA2uiSurface theme={theme} surface={surface} />,
      { width: 80, height: 28 },
    )
    await setup.renderOnce()
    const frame = setup.captureCharFrame()
    expect(frame).toContain("仓库状态与测试门禁")
    expect(frame).toContain("最近门禁结果（本地实跑）")
    expect(frame).toContain("● PASS")
    expect(frame).toContain("92%")
    expect(frame).toContain("● ALL GREEN")
    setup.renderer.destroy()
  })

  test("replays persisted segments at exact positions, collapses archived history until Ctrl+O, and keeps latest active surface actionable", async () => {
    const postedActions: A2uiEnvelope[] = []
    const fakeA2ui: A2uiApiClient = {
      listSurfaces: async (): Promise<A2uiSurfacesListResponse> => ({ version: "1.0", surfaces: [] }),
      postAction: async (env): Promise<A2uiActionResponse> => {
        postedActions.push(env)
        return { ok: true, surfaceId: env.action?.surfaceId, state: "active" }
      },
      callRpc: async (): Promise<A2uiRpcResponse> => ({ ok: true }),
    }
    const resumedTurns = [
      { id: "u-rep-1", role: "user", timestamp: "15:10", text: "扫描历史快照" },
      {
        id: "a-rep-1",
        role: "assistant",
        timestamp: "15:10",
        text: "Turn 1 前文说明。\n\nTurn 1 后文结论。",
        segments: [
          { type: "text", text: "Turn 1 前文说明。" },
          {
            type: "a2ui",
            surfaceId: "hist_gate_t1",
            title: "历史扫描快照（Turn 1）",
            state: "archived",
            blocking: false,
            turnId: "rep-1",
            envelope: ARCHIVED_REPLAY_ENVELOPE,
          },
          { type: "text", text: "Turn 1 后文结论。" },
        ],
      },
      { id: "u-rep-2", role: "user", timestamp: "15:12", text: "发布前最后一步" },
      {
        id: "a-rep-2",
        role: "assistant",
        timestamp: "15:12",
        text: "Turn 2 检查通过：",
        segments: [
          { type: "text", text: "Turn 2 检查通过：" },
          {
            type: "a2ui",
            surfaceId: "latest_action_t2",
            title: "最新一轮可执行面板（Turn 2）",
            state: "active",
            blocking: false,
            turnId: "rep-2",
            envelope: ACTIVE_REPLAY_ENVELOPE,
          },
        ],
      },
    ]

    const { client } = makeSliceCBackend({ a2uiClient: fakeA2ui, resumedTurns })
    const setup = await testRender(() => <App client={client} />, { width: 120, height: 48 })
    await Bun.sleep(20)
    await setup.renderOnce()

    // Resume persisted session via /sessions modal
    setup.mockInput.typeText("/sessions")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(40)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Persisted Replay Session")

    setup.mockInput.pressEnter()
    await Bun.sleep(50)
    await setup.renderOnce()

    const collapsedFrame = setup.captureCharFrame()
    const idxT1Pre = collapsedFrame.indexOf("Turn 1 前文说明。")
    const idxT1Bar = collapsedFrame.indexOf("历史扫描快照（Turn 1）")
    const idxT1Post = collapsedFrame.indexOf("Turn 1 后文结论。")
    const idxT2 = collapsedFrame.indexOf("最新一轮可执行面板（Turn 2）")
    expect(idxT1Pre).toBeGreaterThan(-1)
    expect(idxT1Bar).toBeGreaterThan(idxT1Pre)
    expect(idxT1Post).toBeGreaterThan(idxT1Bar)
    expect(idxT2).toBeGreaterThan(idxT1Post)

    // Turn 1 historical surface is collapsed by default
    expect(collapsedFrame).toContain("1 table")
    expect(collapsedFrame).toContain("Archived")
    expect(collapsedFrame).toContain("[ctrl+o expand]")
    expect(collapsedFrame).not.toContain("ARCHIVED SNAPSHOT")

    // Turn 2 active surface stays expanded & interactive
    expect(collapsedFrame).toContain("发布准备度")
    expect(collapsedFrame).toContain("100%")
    expect(collapsedFrame).toContain("● READY")
    expect(collapsedFrame).toContain("[1] 触发部署预检")

    // Press Ctrl+O -> expands Turn 1 historical read-only table inline
    setup.mockInput.pressKey("o", { ctrl: true })
    await Bun.sleep(30)
    await setup.renderOnce()

    const expandedFrame = setup.captureCharFrame()
    expect(expandedFrame).toContain("Turn 1 环境对照")
    expect(expandedFrame).toContain("● PASS")
    expect(expandedFrame).toContain("● FAIL")
    expect(expandedFrame).toContain("● ARCHIVED SNAPSHOT")

    // Trigger Turn 2 active button via /a2ui 1
    setup.mockInput.typeText("/a2ui 1")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(40)
    await setup.renderOnce()

    expect(postedActions).toHaveLength(1)
    expect(postedActions[0].action?.surfaceId).toBe("latest_action_t2")
    expect(postedActions[0].action?.name).toBe("triggerPreflight")
    expect(postedActions[0].action?.context).toEqual({ target: "prod" })

    setup.renderer.destroy()
  })
})

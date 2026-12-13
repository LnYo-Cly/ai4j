import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { App } from "./App.js"
import type { A2uiApiClient } from "./client/a2uiClient.js"
import type {
  A2uiActionResponse,
  A2uiEnvelope,
  A2uiRpcResponse,
  A2uiSurfacesListResponse,
} from "./client/a2uiTypes.js"
import type { Ai4jBackendClient, BackendEvent, InitializeResult } from "./client/types.js"
import { TuiA2uiSurface } from "./components/TuiA2uiSurface.js"
import { serializeA2uiSurfaceToMarkdown } from "./lib/a2uiMarkdown.js"
import {
  applyA2uiEnvelope,
  buildCollapsedA2uiHint,
  collectActiveActionButtons,
  createEmptyA2uiStore,
  validateSurfaceChecks,
} from "./lib/a2uiStore.js"
import {
  evaluateA2uiCondition,
  normalizeChartModel,
  renderUnicodeBar,
  renderUnicodeSparkline,
  resolveDiffPatch,
} from "./lib/a2uiDataHelpers.js"
import { getThemeByName } from "./theme/themes.js"

const GOLDEN_PATH = resolve(import.meta.dir, "../../ai4j-a2ui/src/test/resources/a2ui-golden-v1.json")
const GOLDEN = JSON.parse(readFileSync(GOLDEN_PATH, "utf8")) as { wave2RichSurface: A2uiEnvelope }

const BAR_CHART_ENVELOPE: A2uiEnvelope = {
  version: "1.0",
  createSurface: {
    surfaceId: "bar_chart_1",
    rootId: "root",
    title: "Throughput & Latency",
    blocking: false,
    components: [
      { id: "root", component: "Column", children: ["c_bar", "c_spark"] },
      {
        id: "c_bar",
        component: "Chart",
        chartType: "bar",
        title: "Build Duration (s)",
        yUnit: "s",
        labels: ["ai4j", "ai4j-cli", "ai4j-tui"],
        series: [
          { name: "Before", data: [42, 68, 15], tone: "warning" },
          { name: "After", data: [28, 35, 9], tone: "success" },
        ],
        referenceLine: { value: 30, label: "Target" },
      },
      {
        id: "c_spark",
        component: "Chart",
        chartType: "sparkline",
        title: "Error Rate",
        yUnit: "%",
        labels: ["10:00", "10:05", "10:10", "10:15"],
        data: [3.2, 2.4, 1.1, 0.4],
      },
    ],
    dataModel: {},
  },
}

const BLOCKING_LINKAGE_ENVELOPE: A2uiEnvelope = {
  version: "1.0",
  createSurface: {
    surfaceId: "deploy_linkage_1",
    rootId: "root",
    title: "Deploy Approval Form",
    blocking: true,
    components: [
      { id: "root", component: "Column", children: ["env_picker", "prod_ticket", "submit_btn"] },
      {
        id: "env_picker",
        component: "ChoicePicker",
        label: "Target Env",
        options: ["staging", "prod"],
        value: { "@path": "/targetEnv" },
      },
      {
        id: "prod_ticket",
        component: "TextField",
        label: "Change Ticket",
        placeholder: "CHG-1234",
        value: { "@path": "/ticketId" },
        visibleWhen: { path: "/targetEnv", eq: "prod" },
        "@checks": [{ rule: "required", message: "Ticket required for prod" }],
        validateCall: {
          "@call": {
            name: "studio.validateForm",
            catalogId: "https://ai4j.dev/a2ui/catalogs/studio/v1.0",
            args: { field: "ticketId", regex: "^CHG-[0-9]+$" },
          },
        },
      },
      {
        id: "submit_btn",
        component: "Button",
        label: "Approve Deploy",
        variant: "primary",
        action: { "@call": { name: "approveDeploy" } },
      },
    ],
    dataModel: { targetEnv: "staging", ticketId: "" },
  },
}

function makeWave2Backend(a2uiClient: A2uiApiClient) {
  const listeners = new Set<(ev: BackendEvent) => void>()
  const emit = (event: string, data: Record<string, unknown>) => {
    for (const fn of listeners) fn({ event, data })
  }
  const initResult: InitializeResult = {
    workspace: "/tmp/ai4j-tui-wave2",
    workspaceName: "ai4j-tui-wave2",
    configured: true,
    config: {
      configured: true,
      workspace: "/tmp/ai4j-tui-wave2",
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
      sessionId: "sess-wave2",
      workspace: "/tmp/ai4j-tui-wave2",
      workspaceName: "ai4j-tui-wave2",
      mode: "standard",
      busy: false,
      configured: true,
      provider: "openai",
      protocol: "responses",
      model: "gpt-4o-mini",
      contextTokens: 800,
      contextLimit: 128000,
      modifiedFiles: [],
      mcpServers: [],
      pendingApprovals: [],
    },
    presets: [],
  }
  const client: Ai4jBackendClient = {
    transportLabel: "Test · Wave 2",
    a2uiClient,
    connect: async () => initResult,
    disconnect: async () => {},
    onEvent: (fn) => {
      listeners.add(fn)
      return () => listeners.delete(fn)
    },
    saveProvider: async () => ({ configured: true, config: initResult.config, session: initResult.session }),
    fetchModels: async () => ({ url: "", count: 0, models: [] }),
    searchFiles: async () => [],
    listSessions: async () => [],
    resumeSession: async (sessionId) => ({ session: { ...initResult.session, sessionId }, turns: [] }),
    deleteSession: async () => {},
    compactSession: async () => ({ beforeTokens: 0, afterTokens: 0, session: initResult.session }),
    sendPrompt: async () => ({ accepted: true }),
    abort: async () => ({ aborted: true }),
    setMode: async () => initResult.session,
    setReasoning: async () => initResult.session,
    approve: async () => {},
    clearSession: async () => initResult.session,
  }
  return { client, emit }
}

describe("Wave 2 Slice 3: OpenTUI Chart, Interactive DataTable, DiffView, Form Linkage & /a2ui focus", () => {
  test("shared wave2RichSurface golden fixture parity: chart, diff synthesis, predicates, hidden checks, and Markdown", () => {
    const store = applyA2uiEnvelope(createEmptyA2uiStore(), GOLDEN.wave2RichSurface, { state: "active" })
    const surf = store.surfaces.wave2_ops_1
    expect(surf).toBeDefined()

    const chartModel = normalizeChartModel(surf.components.lat_chart, surf.dataModel)
    expect(chartModel?.chartType).toBe("line")
    expect(chartModel?.series).toHaveLength(2)
    expect(chartModel?.referenceLine?.label).toBe("SLA 150ms")
    expect(renderUnicodeBar(50, 100, 10)).toBe("█████")
    expect(renderUnicodeSparkline([10, 50, 90])).toBe("▁▅█")

    const diff = resolveDiffPatch(surf.components.patch_diff, surf.dataModel)
    expect(diff.filePath).toBe("deploy/gateway.yaml")
    expect(diff.patch).toContain("--- a/deploy/gateway.yaml")
    expect(diff.patch).toContain("-replicas: 2")
    expect(diff.patch).toContain("+replicas: 4")

    expect(evaluateA2uiCondition({ path: "/targetEnv", eq: "prod" }, surf.dataModel)).toBe(false)
    expect(evaluateA2uiCondition({ path: "/targetEnv", eq: "staging" }, surf.dataModel)).toBe(true)

    // Hidden required field does not block validation while targetEnv === "staging"
    const linkageStore = applyA2uiEnvelope(createEmptyA2uiStore(), BLOCKING_LINKAGE_ENVELOPE, { state: "active" })
    expect(validateSurfaceChecks(linkageStore.surfaces.deploy_linkage_1)).toEqual({})

    // DiffView actions are registered for /a2ui 1..N shortcuts & collapsed hint counts Wave 2 widgets
    const btns = collectActiveActionButtons(surf)
    expect(btns).toHaveLength(1)
    expect(btns[0].label).toBe("Apply Patch")
    expect(btns[0].call.name).toBe("applyPatch")
    expect(btns[0].call.args).toEqual({ filePath: "deploy/gateway.yaml" })
    expect(buildCollapsedA2uiHint(surf)).toBe("1 chart · 1 table · 1 diff")

    const md = serializeA2uiSurfaceToMarkdown(surf)
    expect(md).toContain("### Release Telemetry & Patch Review")
    expect(md).toContain("| Label | Gateway | Worker |")
    expect(md).toContain("| Env | P95 | Status |")
    expect(md).toContain("```diff")
    expect(md).toContain("+replicas: 4")
    // Hidden prod_reason is omitted while targetEnv === "staging"
    expect(md).not.toContain("Change Ticket")
  })

  test("renders Unicode bar & sparkline Charts cleanly at both 120x46 and narrow 80x28 terminals", async () => {
    const store = applyA2uiEnvelope(createEmptyA2uiStore(), BAR_CHART_ENVELOPE, { state: "active" })
    const surface = store.surfaces.bar_chart_1
    const theme = getThemeByName("ai4j-dark")

    for (const dims of [
      { width: 120, height: 46 },
      { width: 80, height: 28 },
    ]) {
      const setup = await testRender(() => <TuiA2uiSurface theme={theme} surface={surface} />, dims)
      await setup.renderOnce()
      const frame = setup.captureCharFrame()
      expect(frame).toContain("Build Duration (s)")
      expect(frame).toContain("Target = 30s")
      expect(frame).toContain("█")
      expect(frame).toContain("▓")
      expect(frame).toContain("Error Rate")
      expect(frame).toMatch(/[▁▂▃▄▅▆▇█]/)
      setup.renderer.destroy()
    }
  })

  test("renders native DiffView with Ctrl+D split toggle, /a2ui 1 Apply Patch, and /a2ui copy Markdown", async () => {
    const postedActions: A2uiEnvelope[] = []
    const copiedTexts: string[] = []
    const fakeA2ui: A2uiApiClient = {
      listSurfaces: async (): Promise<A2uiSurfacesListResponse> => ({ version: "1.0", surfaces: [] }),
      postAction: async (env): Promise<A2uiActionResponse> => {
        postedActions.push(env)
        return { ok: true, surfaceId: env.action?.surfaceId, state: "active" }
      },
      callRpc: async (): Promise<A2uiRpcResponse> => ({ ok: true }),
    }
    const { client, emit } = makeWave2Backend(fakeA2ui)
    const setup = await testRender(
      () => (
        <App
          client={client}
          onCopyClipboard={async (text) => {
            copiedTexts.push(text)
            return { ok: true, command: "test", chars: text.length }
          }}
        />
      ),
      { width: 120, height: 50 },
    )
    await Bun.sleep(20)
    emit("turn.started", { turnId: "w2-diff", input: "show telemetry" })
    emit("a2ui.surface", {
      turnId: "w2-diff",
      surfaceId: "wave2_ops_1",
      state: "active",
      blocking: false,
      envelope: GOLDEN.wave2RichSurface,
    })
    emit("turn.completed", { turnId: "w2-diff", output: "", durationMs: 120 })
    await Bun.sleep(30)
    await setup.renderOnce()

    const initialFrame = setup.captureCharFrame()
    expect(initialFrame).toContain("P95 Latency (ms)")
    expect(initialFrame).toContain("SLA 150ms = 150")
    expect(initialFrame).toContain("deploy/gateway.yaml")
    expect(initialFrame).toContain("+2")
    expect(initialFrame).toContain("-2")
    expect(initialFrame).toContain("[unified · ctrl+d]")
    expect(initialFrame).toContain("[1] Apply Patch")
    expect(initialFrame).not.toContain("Change Ticket")

    // Ctrl+D switches native <diff> from unified to split view
    setup.mockInput.pressKey("d", { ctrl: true })
    await Bun.sleep(25)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("[split · ctrl+d]")

    // /a2ui 1 triggers DiffView Apply Patch action
    setup.mockInput.typeText("/a2ui 1")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(40)
    expect(postedActions).toHaveLength(1)
    expect(postedActions[0].action?.name).toBe("applyPatch")
    expect(postedActions[0].action?.context).toEqual({ filePath: "deploy/gateway.yaml" })

    // /a2ui copy serializes full surface to GFM Markdown
    setup.mockInput.typeText("/a2ui copy")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(40)
    expect(copiedTexts).toHaveLength(1)
    expect(copiedTexts[0]).toContain("### Release Telemetry & Patch Review")
    expect(copiedTexts[0]).toContain("```diff")
    expect(copiedTexts[0]).toContain("+replicas: 4")

    setup.renderer.destroy()
  })

  test("blocking form evaluates visibleWhen dynamically and projects validateCall RPC errors on blur", async () => {
    const rpcCalls: A2uiEnvelope[] = []
    const fakeA2ui: A2uiApiClient = {
      listSurfaces: async (): Promise<A2uiSurfacesListResponse> => ({ version: "1.0", surfaces: [] }),
      postAction: async (): Promise<A2uiActionResponse> => ({ ok: true, state: "submitted" }),
      callRpc: async (env): Promise<A2uiRpcResponse> => {
        rpcCalls.push(env)
        const val = String(env.callAgentFunction?.args?.value ?? "")
        const valid = /^CHG-[0-9]+$/.test(val)
        return {
          ok: true,
          callId: env.callAgentFunction?.callId,
          surfaceId: env.callAgentFunction?.surfaceId,
          result: valid ? { valid: true } : { valid: false, errors: ["ticketId must match ^CHG-[0-9]+$"] },
        }
      },
    }
    const { client, emit } = makeWave2Backend(fakeA2ui)
    const setup = await testRender(() => <App client={client} />, { width: 120, height: 42 })
    await Bun.sleep(20)
    emit("a2ui.surface", {
      surfaceId: "deploy_linkage_1",
      state: "active",
      blocking: true,
      envelope: BLOCKING_LINKAGE_ENVELOPE,
    })
    await Bun.sleep(30)
    await setup.renderOnce()

    // Initially staging -> Change Ticket hidden
    expect(setup.captureCharFrame()).toContain("Target Env")
    expect(setup.captureCharFrame()).not.toContain("Change Ticket")

    // Switch ChoicePicker from staging -> prod
    setup.mockInput.pressArrow("right")
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Change Ticket")

    // Move focus to Change Ticket, type invalid ticket, press Tab to blur -> validateCall fires
    setup.mockInput.pressArrow("down")
    await Bun.sleep(20)
    setup.mockInput.typeText("BAD")
    await Bun.sleep(20)
    setup.mockInput.pressTab()
    await Bun.sleep(50)
    await setup.renderOnce()

    expect(rpcCalls).toHaveLength(1)
    expect(rpcCalls[0].callAgentFunction?.name).toBe("studio.validateForm")
    expect(rpcCalls[0].callAgentFunction?.args?.value).toBe("BAD")
    expect(setup.captureCharFrame()).toContain("ticketId must match ^CHG-[0-9]+$")

    setup.renderer.destroy()
  })

  test("/a2ui focus drives j/k nav, s sort, / filter, Space @path selection, Enter rowAction, and Esc exit", async () => {
    const postedActions: A2uiEnvelope[] = []
    const fakeA2ui: A2uiApiClient = {
      listSurfaces: async (): Promise<A2uiSurfacesListResponse> => ({ version: "1.0", surfaces: [] }),
      postAction: async (env): Promise<A2uiActionResponse> => {
        postedActions.push(env)
        return { ok: true, surfaceId: env.action?.surfaceId, state: "active" }
      },
      callRpc: async (): Promise<A2uiRpcResponse> => ({ ok: true }),
    }
    const { client, emit } = makeWave2Backend(fakeA2ui)
    const setup = await testRender(() => <App client={client} />, { width: 120, height: 50 })
    await Bun.sleep(20)
    emit("turn.started", { turnId: "w2-focus", input: "ops" })
    emit("a2ui.surface", {
      turnId: "w2-focus",
      surfaceId: "wave2_ops_1",
      state: "active",
      blocking: false,
      envelope: GOLDEN.wave2RichSurface,
    })
    emit("turn.completed", { turnId: "w2-focus", output: "", durationMs: 80 })
    await Bun.sleep(30)

    // Enter /a2ui focus
    setup.mockInput.typeText("/a2ui focus")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(35)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("A2UI Focus")
    expect(setup.captureCharFrame()).toContain("▸")

    // j/k navigation + s sort cycle
    setup.mockInput.pressKey("j")
    await Bun.sleep(15)
    setup.mockInput.pressKey("k")
    await Bun.sleep(15)
    setup.mockInput.pressKey("s")
    await Bun.sleep(25)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("sort: Env ↑")

    // Live filter via / -> "prod" -> Enter
    setup.mockInput.typeText("/")
    await Bun.sleep(15)
    setup.mockInput.typeText("prod")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(25)
    await setup.renderOnce()
    const filteredFrame = setup.captureCharFrame()
    expect(filteredFrame).toContain("/prod (1/3)")
    expect(filteredFrame).toContain("165")

    // Space toggles @path selection (/selectedEnvs) -> [✓]
    setup.mockInput.pressKey(" ")
    await Bun.sleep(25)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("[✓]")
    expect(setup.captureCharFrame()).toContain("selected: 1")

    // Enter executes rowAction (`rerunGate`) with row payload + updated dataModel.selectedEnvs
    setup.mockInput.pressEnter()
    await Bun.sleep(45)
    expect(postedActions).toHaveLength(1)
    expect(postedActions[0].action?.name).toBe("rerunGate")
    expect(postedActions[0].action?.context).toEqual({
      row: { env: "prod", p95: 165, status: "WARN" },
      rowIndex: 2,
    })
    expect(postedActions[0].action?.dataModel?.selectedEnvs).toEqual(["prod"])

    // First Esc clears filter; second Esc exits focus back to Composer
    setup.mockInput.pressEscape()
    await Bun.sleep(25)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("/prod (1/3)")
    expect(setup.captureCharFrame()).toContain("A2UI Focus")

    setup.mockInput.pressEscape()
    await Bun.sleep(25)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("A2UI Focus")

    setup.renderer.destroy()
  })

  test("negative controls: archived surface stays read-only under /a2ui focus & host Approval preempts focus immediately", async () => {
    const postedActions: A2uiEnvelope[] = []
    const fakeA2ui: A2uiApiClient = {
      listSurfaces: async (): Promise<A2uiSurfacesListResponse> => ({ version: "1.0", surfaces: [] }),
      postAction: async (env): Promise<A2uiActionResponse> => {
        postedActions.push(env)
        return { ok: true }
      },
      callRpc: async (): Promise<A2uiRpcResponse> => ({ ok: true }),
    }
    const { client, emit } = makeWave2Backend(fakeA2ui)
    const setup = await testRender(() => <App client={client} />, { width: 120, height: 50 })
    await Bun.sleep(20)

    // 1. Emit archived Wave 2 surface -> focus allows filter & sort, blocks Space/Enter mutations
    emit("turn.started", { turnId: "w2-arch", input: "history" })
    emit("a2ui.surface", {
      turnId: "w2-arch",
      surfaceId: "wave2_ops_1",
      state: "archived",
      blocking: false,
      envelope: GOLDEN.wave2RichSurface,
    })
    emit("turn.completed", { turnId: "w2-arch", output: "", durationMs: 60 })
    await Bun.sleep(30)

    setup.mockInput.typeText("/a2ui focus")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(35)
    await setup.renderOnce()
    const archFrame = setup.captureCharFrame()
    expect(archFrame).toContain("A2UI Focus")
    expect(archFrame).toContain("(read-only)")
    expect(archFrame).toContain("Environment Gate Matrix")

    // Filter + sort work on archived surface
    setup.mockInput.typeText("/")
    await Bun.sleep(15)
    setup.mockInput.typeText("prod")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(20)
    setup.mockInput.pressKey("s")
    await Bun.sleep(25)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("/prod (1/3)")
    expect(setup.captureCharFrame()).toContain("sort: Env ↑")

    // Space & Enter MUST NOT mutate selection or fire actions
    setup.mockInput.pressKey(" ")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(35)
    await setup.renderOnce()
    expect(postedActions).toHaveLength(0)
    expect(setup.captureCharFrame()).not.toContain("[✓]")

    // 2. Host Approval arrives while /a2ui focus is active -> focus dock yields immediately!
    emit("approval.requested", {
      approvalId: "apr-priority-1",
      tool: "bash",
      command: "kubectl apply -f deploy/gateway.yaml",
    })
    await Bun.sleep(40)
    await setup.renderOnce()
    const approvalFrame = setup.captureCharFrame()
    expect(approvalFrame).not.toContain("A2UI Focus")
    expect(approvalFrame).toContain("kubectl apply -f deploy/gateway.yaml")

    setup.renderer.destroy()
  })
})

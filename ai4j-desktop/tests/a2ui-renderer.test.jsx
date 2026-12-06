import { expect, test } from "bun:test"
import fs from "node:fs"
import path from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { A2uiSurfaceRenderer } from "../src/components/a2ui/A2uiSurfaceRenderer"
import { AssistantTimelineBlocks } from "../src/components/ai/AssistantTimelineBlocks"
import {
  applyA2uiEnvelope,
  createEmptyA2uiStore,
  isSafeA2uiUrl,
  resolveCallDirective,
  resolvePointer,
  setSurfaceLifecycleState,
  updateSurfaceDataPath,
  validateSurfaceChecks,
} from "../src/lib/a2uiStore"
import {
  applyInlineA2uiToTurns,
  extractInlineA2uiSurfaceMeta,
  partitionTurnA2uiSurfaces,
} from "../src/lib/a2uiTimeline"
import {
  createStreamingDeltaStore,
  mergeTurnWithStreamingOverlay,
} from "../src/lib/streamingDeltaBuffer"
import { UiSlotRegistry } from "../src/slots/UiSlotRegistry"

const GOLDEN_PATH = path.resolve(
  import.meta.dir,
  "../../ai4j-a2ui/src/test/resources/a2ui-golden-v1.json",
)

test("A2UI SurfaceStore and Renderer stay in parity with shared Java Golden Wire JSON Fixtures", () => {
  const golden = JSON.parse(fs.readFileSync(GOLDEN_PATH, "utf8"))

  let store = applyA2uiEnvelope(createEmptyA2uiStore(), golden.singleMessageCreateSurface, {
    turnId: "turn-1",
  })
  store = applyA2uiEnvelope(store, golden.updateComponents)
  store = applyA2uiEnvelope(store, golden.updateDataModel)
  store = applyA2uiEnvelope(store, golden.inboundVersionAlias)

  const surface = store.surfaces.deploy_form_1
  expect(surface).toBeDefined()
  expect(resolvePointer(surface.dataModel, "/validation/message")).toBe("Path verified in workspace")
  expect(resolvePointer(surface.dataModel, "/validation/tone")).toBe("success")

  const html = renderToStaticMarkup(
    <A2uiSurfaceRenderer
      surface={surface}
      onUpdatePath={() => {}}
      onAction={() => {}}
    />,
  )
  expect(html).toContain("Configure Release Target (Validated)")
  expect(html).toContain("Path verified in workspace")
  expect(html).toContain("Apply")
  expect(html).toContain("Awaiting Input")

  // Archived surface renders read-only pill and disabled controls (D3)
  const archivedStore = setSurfaceLifecycleState(store, "deploy_form_1", "archived")
  const archivedHtml = renderToStaticMarkup(
    <A2uiSurfaceRenderer
      surface={archivedStore.surfaces.deploy_form_1}
      onUpdatePath={() => {}}
      onAction={() => {}}
    />,
  )
  expect(archivedHtml).toContain("Archived")
  expect(archivedHtml).toContain("disabled")

  // @checks validation catches blank required field
  const cleared = updateSurfaceDataPath(store, "deploy_form_1", "/form/configPath", "")
  expect(validateSurfaceChecks(cleared.surfaces.deploy_form_1)["/form/configPath"]).toBe(
    "Config path is required",
  )
})

test("A2UI Renderer blocks unsafe image URLs and falls back cleanly on unknown components", () => {
  expect(isSafeA2uiUrl("javascript:alert(1)")).toBe(false)
  expect(isSafeA2uiUrl("data:image/svg+xml,<svg/>")).toBe(false)
  expect(isSafeA2uiUrl("https://example.com/ok.png")).toBe(true)

  const store = applyA2uiEnvelope(createEmptyA2uiStore(), {
    version: "1.0",
    createSurface: {
      surfaceId: "sec_1",
      rootId: "root",
      components: [
        { id: "root", component: "Column", children: ["bad_img", "mystery"] },
        { id: "bad_img", component: "Image", url: "javascript:alert(1)", alt: "xss" },
        { id: "mystery", component: "FutureWidgetV9" },
      ],
    },
  })

  const html = renderToStaticMarkup(
    <A2uiSurfaceRenderer
      surface={store.surfaces.sec_1}
      onUpdatePath={() => {}}
      onAction={() => {}}
    />,
  )
  expect(html).toContain("Blocked unsafe image URL")
  expect(html).not.toContain("javascript:alert")
  expect(html).toContain("Unsupported A2UI component")
  expect(html).toContain("FutureWidgetV9")
})

test("Studio Catalog widgets match Java prop names and @call args resolve @path bindings", () => {
  const store = applyA2uiEnvelope(createEmptyA2uiStore(), {
    version: "1.0",
    createSurface: {
      surfaceId: "studio_parity",
      rootId: "root",
      components: [
        { id: "root", component: "Column", children: ["cit", "code", "dt_mode", "dt_legacy"] },
        {
          id: "cit",
          component: "RagCitationCard",
          citationId: "C1",
          sourceTitle: "Architecture Guide",
          sectionTitle: "A2UI Protocol",
          score: 0.94,
          snippet: "Declarative generative UI over AG-UI.",
          sourceUri: "https://example.com/guide",
        },
        {
          id: "code",
          component: "CodePreviewCard",
          title: "A2uiValidator.java",
          language: "java",
          code: "public class A2uiValidator {}",
          path: "ai4j-a2ui/src/main/java/A2uiValidator.java",
        },
        { id: "dt_mode", component: "DateTimeInput", label: "Window", mode: "time", value: { "@path": "/t" } },
        { id: "dt_legacy", component: "DateTimeInput", label: "Legacy", enableDate: true, enableTime: true, value: { "@path": "/dt" } },
      ],
      dataModel: { t: "10:30", dt: "2026-12-03T10:30", form: { configPath: "deploy/prod.yaml" } },
    },
  })

  const html = renderToStaticMarkup(
    <A2uiSurfaceRenderer surface={store.surfaces.studio_parity} onUpdatePath={() => {}} onAction={() => {}} />,
  )
  expect(html).toContain("Architecture Guide")
  expect(html).toContain("A2UI Protocol")
  expect(html).toContain("0.94")
  expect(html).toContain("A2uiValidator.java")
  expect(html).toContain('type="time"')
  expect(html).toContain('type="datetime-local"')

  const resolved = resolveCallDirective(
    { "@call": { name: "studio.validatePath", args: { path: { "@path": "/form/configPath" } } } },
    store.surfaces.studio_parity.dataModel,
  )
  expect(resolved?.args?.path).toBe("deploy/prod.yaml")
})

test("Inline A2UI surfaces interleave chronologically inside AssistantTimelineBlocks instead of staying pinned at the bottom", () => {
  const streamingStore = createStreamingDeltaStore({
    schedule: () => 1,
    cancel: () => {},
  })

  let turns = [
    {
      id: "turn-9-a",
      role: "assistant",
      timestamp: "11:10",
      text: "",
      streaming: true,
      timeline: [],
    },
  ]

  // 1. Pre-card streamed text
  streamingStore.pushDelta("turn-9-a", "text", "步骤一：已完成仓库扫描。")

  // 2. Non-blocking inline a2ui.surface arrives mid-turn
  const surfaceEvent = {
    surfaceId: "inline_metrics_1",
    turnId: "turn-9",
    blocking: false,
    envelope: {
      version: "1.0",
      createSurface: {
        surfaceId: "inline_metrics_1",
        rootId: "root",
        title: "仓库状态与测试门禁",
        components: [
          { id: "root", component: "Card", child: "body" },
          { id: "body", component: "Text", text: "共扫描 3 个环境 profile" },
        ],
      },
    },
  }

  const inlineMeta = extractInlineA2uiSurfaceMeta(surfaceEvent)
  expect(inlineMeta).toEqual({
    surfaceId: "inline_metrics_1",
    rawTurnId: "turn-9",
    assistantTurnId: "turn-9-a",
  })

  // Blocking form must never be extracted as an inline timeline block
  expect(extractInlineA2uiSurfaceMeta({ ...surfaceEvent, blocking: true })).toBeNull()

  const drained = new Map([[inlineMeta.assistantTurnId, streamingStore.drainTurn(inlineMeta.assistantTurnId)]])
  turns = applyInlineA2uiToTurns(turns, drained, inlineMeta.surfaceId, inlineMeta.rawTurnId)

  // 3. Post-card text continues streaming after </a2ui>
  streamingStore.pushDelta("turn-9-a", "text", "步骤二：接下来可以点击上方按钮继续执行门禁。")
  streamingStore.flushPending()

  const liveTurn = mergeTurnWithStreamingOverlay(turns[0], streamingStore.getTurnOverlay("turn-9-a"))
  expect(liveTurn.timeline.map((item) => item.kind)).toEqual(["text", "a2ui", "text"])

  const surfaceStore = applyA2uiEnvelope(createEmptyA2uiStore(), surfaceEvent.envelope, {
    turnId: "turn-9",
    blocking: false,
  })
  const surfaces = [surfaceStore.surfaces.inline_metrics_1]
  const partition = partitionTurnA2uiSurfaces(liveTurn.timeline, surfaces)
  expect(partition.unplaced).toHaveLength(0)

  const html = renderToStaticMarkup(
    <AssistantTimelineBlocks
      orderedTimeline={liveTurn.timeline}
      turnStreaming
      turnSources={[]}
      chatProcessMode="compact"
      slotRegistry={new UiSlotRegistry()}
      sharedSlotProps={{}}
      onDisablePlugin={() => {}}
      onOpenFile={() => {}}
      resolveRawFileUrl={(p) => p}
      onZoomImage={() => {}}
      a2uiSurfacesById={partition.byId}
      a2uiCallbacks={{
        onUpdatePath: () => {},
        onAction: () => {},
      }}
    />,
  )

  const idxBefore = html.indexOf("步骤一：已完成仓库扫描。")
  const idxSurface = html.indexOf('data-a2ui-surface="inline_metrics_1"')
  const idxAfter = html.indexOf("步骤二：接下来可以点击上方按钮继续执行门禁。")
  expect(idxBefore).toBeGreaterThan(-1)
  expect(idxSurface).toBeGreaterThan(idxBefore)
  expect(idxAfter).toBeGreaterThan(idxSurface)

  // Hydrated fallback: when timeline has no a2ui marker, surface stays in unplaced
  const fallbackPartition = partitionTurnA2uiSurfaces(
    [{ id: "t-0", kind: "text", text: "hydrated text" }],
    surfaces,
  )
  expect(fallbackPartition.unplaced.map((s) => s.surfaceId)).toEqual(["inline_metrics_1"])
})

test("A2UI Renderer omits A2UI 1.0 badge, deduplicates ask_user title, and renders de-cardified KPI metric grids with accurate tone", () => {
  const dashStore = applyA2uiEnvelope(createEmptyA2uiStore(), {
    version: "1.0",
    createSurface: {
      surfaceId: "repo_metrics",
      rootId: "root",
      title: "仓库状态与测试门禁",
      components: [
        { id: "root", component: "Card", child: "col" },
        { id: "col", component: "Column", children: ["row1"] },
        { id: "row1", component: "Row", children: ["m1", "m2", "m3"] },
        {
          id: "m1",
          component: "KeyValueMetric",
          label: "单元测试",
          value: "0",
          hint: "无测试框架 / 无测试文件",
        },
        {
          id: "m2",
          component: "KeyValueMetric",
          label: "dev",
          value: "5 docs",
          hint: "lint PASS · validate PASS",
          tone: "success",
        },
        {
          id: "m3",
          component: "KeyValueMetric",
          label: "CI 记录",
          value: "N/A",
          hint: "非 Git 仓库，无历史",
        },
      ],
    },
  })

  const dashHtml = renderToStaticMarkup(
    <A2uiSurfaceRenderer
      surface={dashStore.surfaces.repo_metrics}
      onUpdatePath={() => {}}
      onAction={() => {}}
    />,
  )

  // Negative controls: no developer protocol tag, no emerald forced on neutral hints, no boxed mini-cards on metrics
  expect(dashHtml).not.toContain("A2UI 1.0")
  expect(dashHtml).toContain('data-a2ui-grid="metrics"')
  expect(dashHtml).toContain("sm:grid-cols-3")
  expect(dashHtml).toContain('data-a2ui-metric-tone="neutral"')
  expect(dashHtml).toContain('data-a2ui-metric-tone="success"')
  expect(dashHtml).not.toContain("text-emerald-600")
  expect(dashHtml).toContain("text-[var(--ai4j-text-muted)]")
  expect(dashHtml).toContain("text-[var(--ai4j-success)]")
  // Flattened root Card: should NOT wrap root children in nested Card section border
  expect(dashHtml).not.toContain("border-l-2 border-[var(--ai4j-border-default)]")

  // ask_user blocking form deduplicates identical leading heading text
  const formStore = applyA2uiEnvelope(createEmptyA2uiStore(), {
    version: "1.0",
    createSurface: {
      surfaceId: "ask_form_1",
      rootId: "root",
      title: "微服务部署参数",
      blocking: true,
      components: [
        { id: "root", component: "Card", child: "form_col" },
        { id: "form_col", component: "Column", children: ["title_text", "env_field", "submit_btn"] },
        { id: "title_text", component: "Text", text: "微服务部署参数", variant: "h3" },
        {
          id: "env_field",
          component: "ChoicePicker",
          label: "部署环境",
          options: ["dev", "staging", "prod"],
          value: { "@path": "/env" },
        },
        {
          id: "submit_btn",
          component: "Button",
          label: "Submit",
          variant: "primary",
          action: { "@call": { name: "submitForm" } },
        },
      ],
      dataModel: { env: "staging" },
    },
  })

  const formHtml = renderToStaticMarkup(
    <A2uiSurfaceRenderer
      surface={formStore.surfaces.ask_form_1}
      onUpdatePath={() => {}}
      onAction={() => {}}
    />,
  )
  const titleMatches = formHtml.match(/微服务部署参数/g) || []
  expect(titleMatches).toHaveLength(1)
  expect(formHtml).not.toContain("A2UI 1.0")
})

import { expect, test } from "bun:test"
import fs from "node:fs"
import path from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { A2uiSurfaceRenderer } from "../src/components/a2ui/A2uiSurfaceRenderer"
import { ChatTurnItem } from "../src/components/workbench/ChatTurnItem"
import {
  abortStreamingA2uiSurface,
  applyA2uiEnvelope,
  createEmptyA2uiStore,
  isSafeA2uiUrl,
  resolveCallDirective,
  resolvePointer,
  setSurfaceLifecycleState,
  startStreamingA2uiSurface,
  updateSurfaceDataPath,
  validateSurfaceChecks,
} from "../src/lib/a2uiStore"
import {
  applyInlineA2uiToTurns,
  extractInlineA2uiSurfaceMeta,
  extractStreamingA2uiMeta,
  extractSurfacesFromResumeTurns,
  partitionTurnA2uiSurfaces,
  removeInlineA2uiFromTurns,
} from "../src/lib/a2uiTimeline"
import { mapResumeTurns, mergeHydratedAndLiveTurns } from "../src/lib/sessionEventGuard"
import { hydrateTurnsFromTrajectory } from "../src/lib/trajectoryHydrator"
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
    <ChatTurnItem
      turn={turns[0]}
      turnSpacingClass=""
      streamingStore={streamingStore}
      hasFollowingAssistant={false}
      precedingUserPrompt=""
      inheritedContexts={[]}
      isLatestAssistant={true}
      turnDeliverables={[]}
      expandedCompact={false}
      copied={false}
      usageOpen={false}
      busy={true}
      chatProcessMode="concise"
      skillsByName={new Map()}
      slotRegistry={new UiSlotRegistry()}
      sharedSlotProps={{}}
      onToggleCompact={() => {}}
      onCopyTurnText={() => {}}
      onRequestRewind={() => {}}
      onRequestFork={() => {}}
      onEditResend={() => {}}
      onRegenerate={() => {}}
      onContinueErrorTurn={() => {}}
      onToggleFeedback={() => {}}
      onToggleUsage={() => {}}
      onDisablePlugin={() => {}}
      onOpenWorkspaceFile={() => {}}
      onOpenInApp={() => {}}
      resolveRawFileUrl={(p) => p}
      onZoomImage={() => {}}
      onPreviewDeliverable={() => {}}
      a2uiSurfaces={surfaces}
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

test("Slice B: renders DataTable, ProgressBar, StatusBadge, streaming anchor skeleton, and collapsible historical surfaces", () => {
  const store = applyA2uiEnvelope(createEmptyA2uiStore(), {
    version: "1.0",
    createSurface: {
      surfaceId: "slice_b_widgets",
      rootId: "root",
      title: "Repo Gate Summary",
      components: [
        { id: "root", component: "Column", children: ["tbl", "bar", "badge"] },
        {
          id: "tbl",
          component: "DataTable",
          caption: "Local Gates",
          columns: [
            { key: "env", label: "Env" },
            { key: "docs", label: "Docs", align: "right" },
            { key: "gate", label: "Gate" },
          ],
          rows: [
            { env: "dev", docs: "5", gate: "PASS" },
            { env: "prod", docs: "8", gate: "FAIL" },
          ],
        },
        {
          id: "bar",
          component: "ProgressBar",
          label: "Test Coverage",
          value: 86,
          max: 100,
          tone: "success",
          hint: "12/14 suites passed",
        },
        {
          id: "badge",
          component: "StatusBadge",
          label: "READY",
          tone: "info",
          detail: "lint + validate clean",
        },
      ],
    },
  })

  const html = renderToStaticMarkup(
    <A2uiSurfaceRenderer
      surface={store.surfaces.slice_b_widgets}
      onUpdatePath={() => {}}
      onAction={() => {}}
    />,
  )
  expect(html).toContain('data-a2ui-table="true"')
  expect(html).toContain("Local Gates")
  expect(html).toContain("text-right")
  expect(html).toContain("dev")
  expect(html).toContain("PASS")
  expect(html).toContain("FAIL")
  expect(html).toContain('role="progressbar"')
  expect(html).toContain('data-a2ui-progress-tone="success"')
  expect(html).toContain("86%")
  expect(html).toContain("12/14 suites passed")
  expect(html).toContain('data-a2ui-status-tone="info"')
  expect(html).toContain("READY")
  expect(html).toContain("lint + validate clean")

  // Historical surface with defaultCollapsed=true renders compact 1-line collapsed editorial bar
  const archived = setSurfaceLifecycleState(store, "slice_b_widgets", "archived")
  const collapsedHtml = renderToStaticMarkup(
    <A2uiSurfaceRenderer
      surface={archived.surfaces.slice_b_widgets}
      defaultCollapsed
      onUpdatePath={() => {}}
      onAction={() => {}}
    />,
  )
  expect(collapsedHtml).toContain('data-a2ui-collapsed="true"')
  expect(collapsedHtml).toContain('aria-expanded="false"')
  expect(collapsedHtml).toContain("Repo Gate Summary")
  expect(collapsedHtml).toContain("1 table / 1 progress")
  expect(collapsedHtml).toContain("Archived")
  expect(collapsedHtml).not.toContain('data-a2ui-table="true"')

  // Streaming placeholder renders calm in-place skeleton anchor
  const streamingStore = startStreamingA2uiSurface(createEmptyA2uiStore(), {
    surfaceId: "stream_anchor_1",
    turnId: "turn-2",
    title: "Building Gate Matrix",
  })
  const streamHtml = renderToStaticMarkup(
    <A2uiSurfaceRenderer
      surface={streamingStore.surfaces.stream_anchor_1}
      onUpdatePath={() => {}}
      onAction={() => {}}
    />,
  )
  expect(streamHtml).toContain('data-a2ui-state="streaming"')
  expect(streamHtml).toContain('data-a2ui-streaming="stream_anchor_1"')
  expect(streamHtml).toContain("Building Gate Matrix")
})

test("Slice B: a2ui.streaming places anchor in-place, removes cleanly on abort, and replays persisted segments chronologically", () => {
  const streamingStore = createStreamingDeltaStore({ schedule: () => 1, cancel: () => {} })
  let turns = [
    { id: "turn-12-a", role: "assistant", timestamp: "15:00", text: "", streaming: true, timeline: [] },
  ]

  streamingStore.pushDelta("turn-12-a", "text", "前文分析。")
  const openMeta = extractStreamingA2uiMeta({
    surfaceId: "s_live_1",
    turnId: "turn-12",
    title: "Live Table",
    state: "streaming",
  })
  expect(openMeta?.state).toBe("streaming")
  turns = applyInlineA2uiToTurns(
    turns,
    new Map([[openMeta.assistantTurnId, streamingStore.drainTurn(openMeta.assistantTurnId)]]),
    openMeta.surfaceId,
    openMeta.rawTurnId,
  )
  expect(turns[0].timeline.map((i) => i.kind)).toEqual(["text", "a2ui"])

  // Abort removes the placeholder marker cleanly
  const abortMeta = extractStreamingA2uiMeta({
    surfaceId: "s_live_1",
    turnId: "turn-12",
    state: "aborted",
  })
  turns = removeInlineA2uiFromTurns(turns, new Map(), abortMeta.surfaceId, abortMeta.rawTurnId)
  expect(turns[0].timeline.map((i) => i.kind)).toEqual(["text"])
  expect(abortStreamingA2uiSurface(startStreamingA2uiSurface(createEmptyA2uiStore(), { surfaceId: "s_live_1" }), "s_live_1").order).toEqual([])

  // Replay persisted Slice A segments + TrajectoryLedger entries keeps exact [text, a2ui, text] order
  const rawEnvelope = {
    version: "1.0",
    createSurface: {
      surfaceId: "gate_t1",
      rootId: "root",
      title: "Gate Summary",
      components: [{ id: "root", component: "StatusBadge", label: "PASS", tone: "success" }],
    },
  }
  const rawResumeTurns = [
    { id: "u-turn-1", role: "user", text: "Scan repo", timestamp: "15:01" },
    {
      id: "a-turn-1",
      role: "assistant",
      text: "Before scan.\n\nAfter scan.",
      timestamp: "15:01",
      segments: [
        { type: "text", text: "Before scan." },
        { type: "a2ui", surfaceId: "gate_t1", state: "archived", blocking: false, turnId: "turn-1", envelope: rawEnvelope },
        { type: "text", text: "After scan." },
      ],
    },
  ]
  const mapped = mapResumeTurns(rawResumeTurns, () => undefined)
  expect(mapped[1].timeline.map((i) => i.kind)).toEqual(["text", "a2ui", "text"])
  expect(extractSurfacesFromResumeTurns(rawResumeTurns).map((r) => `${r.surfaceId}:${r.state}`)).toEqual([
    "gate_t1:archived",
  ])

  // Trajectory hydration also recognizes kind="a2ui" and strips raw <a2ui> DSL
  const hydrated = hydrateTurnsFromTrajectory([
    { id: "tr-1", seq: 1, kind: "user", role: "USER", source: "user", turnNumber: 1, stepNumber: 0, turnId: "turn-1", status: "completed", durationMs: 0, timestampMs: 1000, summary: "Scan repo", preview: "Scan repo" },
    { id: "tr-2", seq: 2, kind: "a2ui", role: "A2UI", source: "a2ui:gate_t1", turnNumber: 1, stepNumber: 1, turnId: "turn-1", status: "archived", durationMs: 0, timestampMs: 1001, summary: "[A2UI]", preview: "", surfaceId: "gate_t1", blocking: false },
    { id: "tr-3", seq: 3, kind: "assistant", role: "ASSISTANT", source: "model:history", turnNumber: 1, stepNumber: 2, turnId: "turn-1", status: "completed", durationMs: 0, timestampMs: 1002, summary: "Before", preview: "Before scan.\n<a2ui surface=\"gate_t1\">root = Text(\"x\")</a2ui>\nAfter scan." },
  ])
  expect(hydrated[1].text).not.toContain("<a2ui")

  const merged = mergeHydratedAndLiveTurns(hydrated, mapped, (s) => s)
  expect(merged[1].timeline.map((i) => i.kind)).toEqual(["text", "a2ui", "text"])
  expect(merged[1].timeline[0].text).toBe("Before scan.")
  expect(merged[1].timeline[1].surfaceId).toBe("gate_t1")
  expect(merged[1].timeline[2].text).toBe("After scan.")
})

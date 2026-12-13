import { expect, test } from "bun:test"
import fs from "node:fs"
import path from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { A2uiSurfaceRenderer } from "../src/components/a2ui/A2uiSurfaceRenderer"
import {
  applyA2uiEnvelope,
  createEmptyA2uiStore,
  setSurfaceLifecycleState,
  updateSurfaceDataPath,
} from "../src/lib/a2uiStore"

const GOLDEN_PATH = path.resolve(
  import.meta.dir,
  "../../ai4j-a2ui/src/test/resources/a2ui-golden-v1.json",
)

test("Wave 2 Desktop renders golden wave2RichSurface with SVG Chart, interactive DataTable, DiffView, visibleWhen, and Copy Markdown toolbar", () => {
  const golden = JSON.parse(fs.readFileSync(GOLDEN_PATH, "utf8"))
  let store = applyA2uiEnvelope(createEmptyA2uiStore(), golden.wave2RichSurface, {
    turnId: "turn-w2",
  })

  const stagingHtml = renderToStaticMarkup(
    <A2uiSurfaceRenderer
      surface={store.surfaces.wave2_ops_1}
      onUpdatePath={() => {}}
      onAction={() => {}}
    />,
  )

  // Chart (line + referenceLine)
  expect(stagingHtml).toContain('data-a2ui-chart="line"')
  expect(stagingHtml).toContain("P95 Latency (ms)")
  expect(stagingHtml).toContain("Gateway")
  expect(stagingHtml).toContain("Worker")
  expect(stagingHtml).toContain("SLA 150ms")
  expect(stagingHtml).toContain("<svg")

  // Interactive DataTable (sortable headers, search box, selectable checkboxes, rowActions, CSV button)
  expect(stagingHtml).toContain('data-a2ui-table="true"')
  expect(stagingHtml).toContain('data-a2ui-sort-col="p95"')
  expect(stagingHtml).toContain('data-a2ui-table-search="true"')
  expect(stagingHtml).toContain('data-a2ui-table-csv="true"')
  expect(stagingHtml).toContain('data-a2ui-row-action="rerunGate"')
  expect(stagingHtml).toContain('type="checkbox"')

  // DiffView (before/after synthesized diff + unified/split toggle + Apply Patch action)
  expect(stagingHtml).toContain('data-a2ui-diff="true"')
  expect(stagingHtml).toContain('data-a2ui-diff-mode="unified"')
  expect(stagingHtml).toContain('data-a2ui-diff-toggle="split"')
  expect(stagingHtml).toContain('data-a2ui-diff-action="applyPatch"')
  expect(stagingHtml).toContain("deploy/gateway.yaml")

  // Surface hover Copy Markdown toolbar
  expect(stagingHtml).toContain('data-a2ui-copy-md="true"')

  // visibleWhen: Change Ticket hidden while targetEnv === "staging"
  expect(stagingHtml).not.toContain("Change Ticket")
  expect(stagingHtml).not.toContain('data-a2ui-field="prod_reason"')

  // Switch targetEnv -> "prod": Change Ticket immediately renders
  store = updateSurfaceDataPath(store, "wave2_ops_1", "/targetEnv", "prod")
  const prodHtml = renderToStaticMarkup(
    <A2uiSurfaceRenderer
      surface={store.surfaces.wave2_ops_1}
      onUpdatePath={() => {}}
      onAction={() => {}}
    />,
  )
  expect(prodHtml).toContain("Change Ticket")
  expect(prodHtml).toContain('data-a2ui-field="prod_reason"')
})

test("Wave 2 Desktop renders bar, area, and sparkline charts and preserves client-side table sort/search on archived surfaces while disabling rowActions", () => {
  const store = applyA2uiEnvelope(createEmptyA2uiStore(), {
    version: "1.0",
    createSurface: {
      surfaceId: "w2_variants",
      rootId: "root",
      title: "Telemetry Variants",
      components: [
        { id: "root", component: "Column", children: ["bar_c", "area_c", "spark_c", "tbl", "btn_dis"] },
        {
          id: "bar_c",
          component: "Chart",
          chartType: "bar",
          title: "Suite Counts",
          data: [{ label: "a2ui", value: 22 }, { label: "cli", value: 18 }],
        },
        {
          id: "area_c",
          component: "Chart",
          chartType: "area",
          title: "Throughput",
          labels: ["T1", "T2", "T3"],
          series: [{ name: "req/s", data: [120, 160, 195], tone: "success" }],
        },
        {
          id: "spark_c",
          component: "Chart",
          chartType: "sparkline",
          title: "Error Rate",
          data: [2.1, 1.8, 0.9, 0.4],
          yUnit: "%",
        },
        {
          id: "tbl",
          component: "DataTable",
          caption: "Archived Checks",
          sortable: true,
          searchable: true,
          selectable: { "@path": "/picks" },
          columns: [{ key: "name", label: "Suite" }, { key: "ms", label: "Duration", align: "right" }],
          rows: [{ name: "unit", ms: 42 }, { name: "e2e", ms: 910 }],
          rowActions: [{ label: "Retry", action: { "@call": { name: "retrySuite" } } }],
        },
        {
          id: "btn_dis",
          component: "Button",
          label: "Deploy",
          disabledWhen: { path: "/picks", falsy: true },
          action: { "@call": { name: "deploy" } },
        },
      ],
      dataModel: { picks: [] },
    },
  })

  // Active surface: disabledWhen disables Deploy button when /picks is empty
  const activeHtml = renderToStaticMarkup(
    <A2uiSurfaceRenderer surface={store.surfaces.w2_variants} onUpdatePath={() => {}} onAction={() => {}} />,
  )
  expect(activeHtml).toContain('data-a2ui-chart="bar"')
  expect(activeHtml).toContain('data-a2ui-chart="area"')
  expect(activeHtml).toContain('data-a2ui-chart="sparkline"')
  expect(activeHtml).toContain("0.4%")
  expect(activeHtml).toMatch(/data-a2ui-field="btn_dis"[^>]*disabled=""/)

  // Archived read-only surface: sort buttons & search input remain enabled, while rowActions & checkboxes are disabled!
  const archived = setSurfaceLifecycleState(store, "w2_variants", "archived")
  const archivedHtml = renderToStaticMarkup(
    <A2uiSurfaceRenderer surface={archived.surfaces.w2_variants} onUpdatePath={() => {}} onAction={() => {}} />,
  )
  expect(archivedHtml).toContain('data-a2ui-sort-col="ms"')
  expect(archivedHtml).not.toMatch(/data-a2ui-sort-col="ms"[^>]*disabled=""/)
  expect(archivedHtml).toContain('data-a2ui-table-search="true"')
  expect(archivedHtml).not.toMatch(/data-a2ui-table-search="true"[^>]*disabled=""/)
  expect(archivedHtml).toMatch(/data-a2ui-row-action="retrySuite"[^>]*disabled=""/)

  // Collapsed hint includes chart count
  const collapsedHtml = renderToStaticMarkup(
    <A2uiSurfaceRenderer
      surface={archived.surfaces.w2_variants}
      defaultCollapsed
      onUpdatePath={() => {}}
      onAction={() => {}}
    />,
  )
  expect(collapsedHtml).toContain("3 charts")
  expect(collapsedHtml).toContain("1 table")
})

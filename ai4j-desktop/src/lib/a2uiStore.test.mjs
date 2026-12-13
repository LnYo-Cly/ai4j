import assert from "node:assert/strict"
import fs from "node:fs"
import path from "node:path"
import test from "node:test"
import { fileURLToPath } from "node:url"
import {
  abortStreamingA2uiSurface,
  applyA2uiEnvelope,
  buildOutboundActionEnvelope,
  buildOutboundRpcEnvelope,
  createEmptyA2uiStore,
  isSafeA2uiUrl,
  resolveCallDirective,
  resolvePointer,
  setSurfaceLifecycleState,
  startStreamingA2uiSurface,
  updateSurfaceDataPath,
  validateSurfaceChecks,
} from "./a2uiStore.ts"
import { serializeA2uiSurfaceToMarkdown } from "./a2uiMarkdown.ts"
import {
  buildUnifiedDiff,
  evaluateA2uiCondition,
  normalizeChartModel,
  serializeTableToCsv,
} from "./a2uiDataHelpers.ts"

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const GOLDEN_PATH = path.resolve(
  __dirname,
  "../../../ai4j-a2ui/src/test/resources/a2ui-golden-v1.json",
)

test("Desktop SurfaceStore matches shared Java Golden Wire JSON Fixtures (D5)", () => {
  const golden = JSON.parse(fs.readFileSync(GOLDEN_PATH, "utf8"))

  // 1. Single-message createSurface
  let store = createEmptyA2uiStore()
  store = applyA2uiEnvelope(store, golden.singleMessageCreateSurface, { turnId: "turn-1" })
  const surface = store.surfaces.deploy_form_1
  assert.ok(surface, "deploy_form_1 should be created")
  assert.equal(surface.rootId, "root")
  assert.equal(surface.blocking, true)
  assert.equal(surface.state, "active")
  assert.equal(surface.turnId, "turn-1")
  assert.equal(resolvePointer(surface.dataModel, "/form/env"), "staging")
  assert.equal(resolvePointer(surface.dataModel, "/validation/message"), "Ready to validate")

  // 2. Incremental updateComponents
  store = applyA2uiEnvelope(store, golden.updateComponents)
  assert.equal(
    store.surfaces.deploy_form_1.components.heading.text,
    "Configure Release Target (Validated)",
  )

  // 3. Incremental updateDataModel
  store = applyA2uiEnvelope(store, golden.updateDataModel)
  assert.equal(
    resolvePointer(store.surfaces.deploy_form_1.dataModel, "/validation/message"),
    "Path verified in workspace",
  )

  // 4. Lenient inbound alias: version "v1.0" + `contents` payload
  store = applyA2uiEnvelope(store, golden.inboundVersionAlias)
  assert.equal(
    resolvePointer(store.surfaces.deploy_form_1.dataModel, "/validation/tone"),
    "success",
  )

  // 5. Outbound action & RPC envelopes strictly emit version "1.0"
  const outAction = buildOutboundActionEnvelope(
    store.surfaces.deploy_form_1,
    "submitRelease",
    "submit_btn",
    { source: "release_card" },
  )
  assert.equal(outAction.version, "1.0")
  assert.equal(outAction.action?.surfaceId, "deploy_form_1")

  const outRpc = buildOutboundRpcEnvelope(
    "rpc-1",
    store.surfaces.deploy_form_1,
    "studio.validatePath",
    { path: "deploy/prod.yaml" },
    "path_input",
  )
  assert.equal(outRpc.version, "1.0")
  assert.equal(outRpc.callAgentFunction?.name, "studio.validatePath")

  // 6. deleteSurface cleans up store
  store = applyA2uiEnvelope(store, golden.deleteSurface)
  assert.equal(store.surfaces.deploy_form_1, undefined)
  assert.deepEqual(store.order, [])
})

test("SurfaceStore enforces D3 lifecycle read-only freeze and @checks validation", () => {
  const golden = JSON.parse(fs.readFileSync(GOLDEN_PATH, "utf8"))
  let store = applyA2uiEnvelope(createEmptyA2uiStore(), golden.singleMessageCreateSurface)

  // Clearing required configPath triggers @checks validation failure
  store = updateSurfaceDataPath(store, "deploy_form_1", "/form/configPath", "   ")
  const errs = validateSurfaceChecks(store.surfaces.deploy_form_1)
  assert.equal(errs["/form/configPath"], "Config path is required")

  // Filling configPath clears validation error
  store = updateSurfaceDataPath(store, "deploy_form_1", "/form/configPath", "deploy/prod.yaml")
  assert.deepEqual(validateSurfaceChecks(store.surfaces.deploy_form_1), {})

  // Transition to submitted/archived/expired blocks further edits
  store = setSurfaceLifecycleState(store, "deploy_form_1", "submitted")
  const afterEdit = updateSurfaceDataPath(store, "deploy_form_1", "/form/env", "tampered")
  assert.equal(resolvePointer(afterEdit.surfaces.deploy_form_1.dataModel, "/form/env"), "staging")

  store = setSurfaceLifecycleState(store, "deploy_form_1", "archived")
  assert.equal(store.surfaces.deploy_form_1.state, "archived")
  store = setSurfaceLifecycleState(store, "deploy_form_1", "expired")
  assert.equal(store.surfaces.deploy_form_1.state, "expired")
})

test("isSafeA2uiUrl enforces D2 URL allowlist (blocks javascript:, file:, SVG data URIs)", () => {
  assert.equal(isSafeA2uiUrl("https://example.com/a.png"), true)
  assert.equal(isSafeA2uiUrl("http://127.0.0.1:8080/preview"), true)
  assert.equal(isSafeA2uiUrl("/api/files/raw?path=logo.png"), true)
  assert.equal(isSafeA2uiUrl("data:image/png;base64,iVBORw0KGgo="), true)

  assert.equal(isSafeA2uiUrl("javascript:alert(1)"), false)
  assert.equal(isSafeA2uiUrl("JAVASCRIPT:alert(1)"), false)
  assert.equal(isSafeA2uiUrl("data:image/svg+xml,<svg onload=alert(1)>"), false)
  assert.equal(isSafeA2uiUrl("data:text/html,<script>alert(1)</script>"), false)
  assert.equal(isSafeA2uiUrl("file:///etc/passwd"), false)
  assert.equal(isSafeA2uiUrl(""), false)
})

test("resolveCallDirective resolves @path bindings inside @call arguments including arrays", () => {
  const dataModel = { form: { configPath: "deploy/prod.yaml", env: "production" } }
  const actionDirective = {
    "@call": {
      name: "studio.validatePath",
      args: {
        path: { "@path": "/form/configPath" },
        targets: [{ "@path": "/form/configPath" }, { "@path": "/form/env" }],
        mode: "rpc",
      },
    },
  }
  const resolved = resolveCallDirective(actionDirective, dataModel)
  assert.equal(resolved?.name, "studio.validatePath")
  assert.deepEqual(resolved?.args, {
    path: "deploy/prod.yaml",
    targets: ["deploy/prod.yaml", "production"],
    mode: "rpc",
  })
})

test("SurfaceStore supports open-tag streaming placeholder, in-place upgrade, and abort cleanup", () => {
  let store = createEmptyA2uiStore()
  store = startStreamingA2uiSurface(store, {
    surfaceId: "s_stream_1",
    turnId: "turn-4",
    title: "Gate Matrix",
  })
  assert.equal(store.surfaces.s_stream_1?.state, "streaming")
  assert.equal(store.surfaces.s_stream_1?.title, "Gate Matrix")
  assert.deepEqual(store.order, ["s_stream_1"])

  // In-place upgrade when compiled createSurface arrives preserves order and switches to active
  store = applyA2uiEnvelope(
    store,
    {
      version: "1.0",
      createSurface: {
        surfaceId: "s_stream_1",
        rootId: "root",
        components: [{ id: "root", component: "StatusBadge", label: "PASS", tone: "success" }],
      },
    },
    { turnId: "turn-4", state: "active", blocking: false },
  )
  assert.equal(store.surfaces.s_stream_1?.state, "active")
  assert.equal(store.surfaces.s_stream_1?.title, "Gate Matrix")
  assert.deepEqual(store.order, ["s_stream_1"])

  // Aborting an already-active surface must be a no-op
  const unchanged = abortStreamingA2uiSurface(store, "s_stream_1")
  assert.equal(unchanged.surfaces.s_stream_1?.state, "active")

  // Aborting a streaming placeholder removes it cleanly
  store = startStreamingA2uiSurface(store, { surfaceId: "s_bad_2", turnId: "turn-4" })
  assert.equal(store.surfaces.s_bad_2?.state, "streaming")
  store = abortStreamingA2uiSurface(store, "s_bad_2")
  assert.equal(store.surfaces.s_bad_2, undefined)
  assert.deepEqual(store.order, ["s_stream_1"])
})

test("Wave 2 helpers match shared wave2RichSurface golden fixture and Java parity rules", () => {
  const golden = JSON.parse(fs.readFileSync(GOLDEN_PATH, "utf8"))
  let store = applyA2uiEnvelope(createEmptyA2uiStore(), golden.wave2RichSurface, { turnId: "t-w2" })
  const surface = store.surfaces.wave2_ops_1
  assert.ok(surface, "wave2_ops_1 should be created from golden fixture")

  // Condition evaluator parity: eq / neq / in / notIn / truthy / falsy / all / any / not
  assert.equal(evaluateA2uiCondition({ path: "/targetEnv", eq: "staging" }, surface.dataModel), true)
  assert.equal(evaluateA2uiCondition({ path: "/targetEnv", eq: "prod" }, surface.dataModel), false)
  assert.equal(evaluateA2uiCondition({ path: "/targetEnv", in: ["dev", "staging"] }, surface.dataModel), true)
  assert.equal(evaluateA2uiCondition({ path: "/selectedEnvs", falsy: true }, surface.dataModel), true)
  assert.equal(
    evaluateA2uiCondition(
      { all: [{ path: "/targetEnv", neq: "prod" }, { not: { path: "/selectedEnvs", truthy: true } }] },
      surface.dataModel,
    ),
    true,
  )

  // Chart normalization supports both multi-series and shorthand data
  const chartModel = normalizeChartModel(surface.components.lat_chart, surface.dataModel)
  assert.ok(chartModel)
  assert.equal(chartModel.chartType, "line")
  assert.equal(chartModel.series.length, 2)
  assert.equal(chartModel.referenceLine?.value, 150)

  // LCS unified diff synthesis
  const unified = buildUnifiedDiff("deploy/gateway.yaml", "replicas: 2\ntimeoutMs: 5000", "replicas: 4\ntimeoutMs: 3000")
  assert.ok(unified.includes("--- a/deploy/gateway.yaml"))
  assert.ok(unified.includes("-replicas: 2"))
  assert.ok(unified.includes("+replicas: 4"))

  // Markdown export respects visibleWhen (Change Ticket hidden on staging, shown on prod)
  const stagingMd = serializeA2uiSurfaceToMarkdown(surface)
  assert.ok(stagingMd.includes("### Release Telemetry & Patch Review"))
  assert.ok(stagingMd.includes("| Label | Gateway | Worker |"))
  assert.ok(stagingMd.includes("```diff"))
  assert.ok(!stagingMd.includes("**Change Ticket**"))

  store = updateSurfaceDataPath(store, "wave2_ops_1", "/targetEnv", "prod")
  const prodMd = serializeA2uiSurfaceToMarkdown(store.surfaces.wave2_ops_1)
  assert.ok(prodMd.includes("**Change Ticket**"))

  // Hidden component @checks must not fail validation
  const hiddenCheckStore = applyA2uiEnvelope(createEmptyA2uiStore(), {
    version: "1.0",
    createSurface: {
      surfaceId: "cond_check",
      rootId: "root",
      components: [
        { id: "root", component: "Column", children: ["t"] },
        {
          id: "t",
          component: "TextField",
          label: "Ticket",
          value: { "@path": "/ticket" },
          visibleWhen: { path: "/env", eq: "prod" },
          "@checks": [{ rule: "required", message: "Ticket required in prod" }],
        },
      ],
      dataModel: { env: "staging", ticket: "" },
    },
  })
  assert.deepEqual(validateSurfaceChecks(hiddenCheckStore.surfaces.cond_check), {})
  const prodCheckStore = updateSurfaceDataPath(hiddenCheckStore, "cond_check", "/env", "prod")
  assert.equal(validateSurfaceChecks(prodCheckStore.surfaces.cond_check)["/ticket"], "Ticket required in prod")

  // CSV serialization escapes commas and quotes per RFC 4180
  const csv = serializeTableToCsv([{ label: "Env" }, { label: "Note" }], [["prod", 'ok, "fast"']])
  assert.equal(csv, 'Env,Note\nprod,"ok, ""fast"""')
})

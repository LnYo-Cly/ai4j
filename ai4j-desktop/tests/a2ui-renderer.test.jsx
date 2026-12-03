import { expect, test } from "bun:test"
import fs from "node:fs"
import path from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { A2uiSurfaceRenderer } from "../src/components/a2ui/A2uiSurfaceRenderer"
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

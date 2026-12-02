import { expect, test } from "bun:test"
import fs from "node:fs"
import path from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { A2uiSurfaceRenderer } from "../src/components/a2ui/A2uiSurfaceRenderer"
import {
  applyA2uiEnvelope,
  createEmptyA2uiStore,
  isSafeA2uiUrl,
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

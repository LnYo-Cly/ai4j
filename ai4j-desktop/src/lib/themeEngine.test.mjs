import assert from "node:assert/strict"
import { readFileSync } from "node:fs"
import { dirname, resolve } from "node:path"
import test from "node:test"
import { fileURLToPath } from "node:url"
import {
  DEFAULT_GUI_ZOOM,
  MAX_GUI_ZOOM,
  MIN_GUI_ZOOM,
  clampZoomPercent,
  stepZoomPercent,
} from "./zoomScale.ts"

const __dirname = dirname(fileURLToPath(import.meta.url))

test("clampZoomPercent bounds values to 80-150 and falls back on invalid inputs", () => {
  assert.equal(clampZoomPercent(undefined), DEFAULT_GUI_ZOOM)
  assert.equal(clampZoomPercent("bad"), DEFAULT_GUI_ZOOM)
  assert.equal(clampZoomPercent(40), MIN_GUI_ZOOM)
  assert.equal(clampZoomPercent(220), MAX_GUI_ZOOM)
  assert.equal(clampZoomPercent(114.6), 115)
})

test("stepZoomPercent steps in 10% increments and clamps at bounds", () => {
  assert.equal(stepZoomPercent(100, 1), 110)
  assert.equal(stepZoomPercent(100, -1), 90)
  assert.equal(stepZoomPercent(150, 1), 150)
  assert.equal(stepZoomPercent(80, -1), 80)
})

test("PierreCodeViewer PIERRE_UNSAFE_CSS prevents always-visible macOS horizontal scrollbar line", () => {
  const viewerSrc = readFileSync(
    resolve(__dirname, "../components/ai/PierreCodeViewer.tsx"),
    "utf8",
  )
  assert.match(viewerSrc, /--diffs-overflow-override:\s*auto;/)
  assert.match(viewerSrc, /scrollbar-gutter:\s*auto;/)
  assert.match(viewerSrc, /padding-bottom:\s*10px;/)
})

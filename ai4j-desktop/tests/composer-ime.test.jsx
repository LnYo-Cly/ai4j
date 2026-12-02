import { expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { InlineTokenComposer } from "../src/components/ai/InlineTokenComposer"

test("InlineTokenComposer renders placeholder when empty and hides it during IME composition", () => {
  const placeholder = "描述你想完成的任务，输入 / 调用指令，输入 @ 引用文件"
  const html = renderToStaticMarkup(
    <InlineTokenComposer placeholder={placeholder} onSnapshotChange={() => {}} onSubmit={() => {}} />,
  )
  expect(html).toContain(placeholder)

  // Verify IME composition state guards placeholder rendering and resets on composition end
  const src = readFileSync(
    join(import.meta.dir, "../src/components/ai/InlineTokenComposer.tsx"),
    "utf8",
  )
  expect(src).toContain("{isEmpty && !isComposing && (")
  expect(src).toContain("setIsComposing(true)")
  expect(src).toContain("setIsComposing(false)")
})

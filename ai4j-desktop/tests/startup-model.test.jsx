import { expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import { ModelConfigPopover } from "../src/components/ModelConfigPopover"
import { TooltipProvider } from "../src/components/ui/tooltip"
import "../src/i18n"
import { getActiveModelMeta } from "../src/lib/studioGuards"

test("the model picker renders for both unconfigured startup snapshot shapes", () => {
  for (const snapshot of [{}, { activeModelMeta: { contextWindow: 128000, reasoningLevels: [] } }]) {
    const meta = getActiveModelMeta(snapshot)
    expect(meta).toBeNull()
    const html = renderToStaticMarkup(
      <TooltipProvider>
        <ModelConfigPopover open={false} model="claude-sonnet-5-5" protocol="chat" activeModelMeta={meta} />
      </TooltipProvider>,
    )
    expect(html).toContain("<button")
  }
})

test("a configured session keeps its model ID and context window", () => {
  const meta = { id: "configured-model", contextWindow: 262144, reasoningLevels: ["high"] }
  expect(getActiveModelMeta({ activeModelMeta: meta })).toBe(meta)
})

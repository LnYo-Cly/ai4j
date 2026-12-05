import { expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { AssistantTimelineBlocks } from "../src/components/ai/AssistantTimelineBlocks"
import {
  ActiveTurnStatusBar,
  ActiveTurnStatusBarView,
} from "../src/components/workbench/ActiveTurnStatusBar"
import i18n from "../src/i18n"
import { chatAiEn, chatAiZh } from "../src/i18n/locales/viewsChatAi"
import {
  deriveActiveTurnPhase,
  shouldShowActiveTurnStatusBar,
} from "../src/lib/activeTurnPhase"
import { createStreamingDeltaStore } from "../src/lib/streamingDeltaBuffer"

function collectLeafKeys(obj, prefix = "") {
  const keys = []
  for (const [k, v] of Object.entries(obj)) {
    const full = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v, full))
    } else {
      keys.push(full)
    }
  }
  return keys.sort()
}

function makeAssistantTurn(overrides = {}) {
  return {
    id: "turn-1-a",
    role: "assistant",
    text: "",
    streaming: true,
    timeline: [],
    tools: [],
    ...overrides,
  }
}

test("deriveActiveTurnPhase classifies idle, waiting, thinking, executing-tool, synthesizing, and streaming-text accurately", () => {
  const userTurn = { id: "turn-1-u", role: "user", text: "还需要再写 EnvWindProvider 吗？" }

  // Not busy or retrying -> idle
  expect(deriveActiveTurnPhase([userTurn], null, false, false).phase).toBe("idle")
  expect(deriveActiveTurnPhase([userTurn], null, true, true).phase).toBe("idle")

  // User prompt sent, before assistant placeholder arrives -> waiting
  expect(deriveActiveTurnPhase([userTurn], null, true, false).phase).toBe("waiting")

  // Empty streaming assistant placeholder -> waiting (even with whitespace-only delta)
  const emptyTurn = makeAssistantTurn()
  expect(deriveActiveTurnPhase([userTurn, emptyTurn], null, true, false).phase).toBe("waiting")
  expect(
    deriveActiveTurnPhase(
      [userTurn, emptyTurn],
      { turnId: "turn-1-a", segments: [{ kind: "text", text: "\n  " }], version: 1 },
      true,
      false,
    ).phase,
  ).toBe("waiting")

  // Thinking delta in live overlay -> thinking
  expect(
    deriveActiveTurnPhase(
      [userTurn, emptyTurn],
      { turnId: "turn-1-a", segments: [{ kind: "thinking", text: "检查上层依赖" }], version: 2 },
      true,
      false,
    ).phase,
  ).toBe("thinking")

  // Running tool -> executing-tool (even if earlier preamble text exists)
  const midToolTurn = makeAssistantTurn({
    timeline: [
      { id: "txt-0", kind: "text", text: "我先核对上层代码。" },
      {
        id: "tool-1",
        kind: "tool",
        tool: { id: "tool-1", verb: "bash", summary: "grep EnvWindProvider", status: "running" },
      },
    ],
  })
  const runningInfo = deriveActiveTurnPhase([userTurn, midToolTurn], null, true, false)
  expect(runningInfo.phase).toBe("executing-tool")
  expect(runningInfo.runningToolCount).toBe(1)

  // Completed tool with no trailing answer text yet -> synthesizing
  const postToolTurn = makeAssistantTurn({
    timeline: [
      {
        id: "tool-1",
        kind: "tool",
        tool: { id: "tool-1", verb: "bash", summary: "grep EnvWindProvider", status: "success", durationMs: 80 },
      },
    ],
  })
  expect(deriveActiveTurnPhase([userTurn, postToolTurn], null, true, false).phase).toBe("synthesizing")

  // Awaiting human approval -> idle (Approval dock already owns interaction)
  const approvalTurn = makeAssistantTurn({
    timeline: [
      {
        id: "tool-app",
        kind: "tool",
        tool: { id: "tool-app", verb: "bash", summary: "rm -rf build", status: "awaiting_approval" },
      },
    ],
  })
  expect(deriveActiveTurnPhase([userTurn, approvalTurn], null, true, false).phase).toBe("idle")

  // Positive regression control: completed tool + final answer text streaming (via overlay OR committed) -> streaming-text (HIDDEN!)
  const streamingFinalOverlay = {
    turnId: "turn-1-a",
    segments: [{ kind: "text", text: "底层修复发布并升级到上层应用后，不需要重写 EnvWindProvider。" }],
    version: 3,
  }
  expect(
    deriveActiveTurnPhase([userTurn, postToolTurn], streamingFinalOverlay, true, false).phase,
  ).toBe("streaming-text")
  expect(shouldShowActiveTurnStatusBar("streaming-text")).toBe(false)

  const committedFinalTurn = makeAssistantTurn({
    text: "底层修复发布并升级到上层应用后，不需要重写 EnvWindProvider。",
    timeline: [
      {
        id: "tool-1",
        kind: "tool",
        tool: { id: "tool-1", verb: "bash", summary: "grep EnvWindProvider", status: "success", durationMs: 80 },
      },
      {
        id: "txt-final",
        kind: "text",
        text: "底层修复发布并升级到上层应用后，不需要重写 EnvWindProvider。",
      },
    ],
  })
  expect(deriveActiveTurnPhase([userTurn, committedFinalTurn], null, true, false).phase).toBe(
    "streaming-text",
  )

  // Settling guard: completed assistant turn while busy is still clearing must NOT flash waiting
  const settledTurn = { ...committedFinalTurn, streaming: false }
  expect(deriveActiveTurnPhase([userTurn, settledTurn], null, true, false).phase).toBe("idle")
})

test("ActiveTurnStatusBar hides during streaming-text and renders localized phase labels in zh-CN & en", async () => {
  const prevLang = i18n.language
  try {
    await i18n.changeLanguage("zh-CN")
    const store = createStreamingDeltaStore()
    const postToolTurn = makeAssistantTurn({
      timeline: [
        {
          id: "tool-1",
          kind: "tool",
          tool: { id: "tool-1", verb: "bash", summary: "grep EnvWindProvider", status: "success", durationMs: 80 },
        },
      ],
    })

    // Before final answer text starts -> shows synthesizing with elapsed time
    const synthHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ActiveTurnStatusBar
          turns={[postToolTurn]}
          streamingStore={store}
          busy={true}
          busyElapsedSec={12}
          hasRetry={false}
        />
      </I18nextProvider>,
    )
    expect(synthHtml).toContain('data-testid="active-turn-status-bar"')
    expect(synthHtml).toContain('data-phase="synthesizing"')
    expect(synthHtml).toContain("正在整理结果，用时 12 秒")

    // Once text delta arrives in StreamingDeltaStore overlay -> hides completely!
    store.pushDelta("turn-1-a", "text", "底层修复发布并升级到上层应用后，不需要重写 EnvWindProvider。")
    store.flushPending()
    const streamingTextHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ActiveTurnStatusBar
          turns={[postToolTurn]}
          streamingStore={store}
          busy={true}
          busyElapsedSec={57}
          hasRetry={false}
        />
      </I18nextProvider>,
    )
    expect(streamingTextHtml).toBe("")
    expect(streamingTextHtml).not.toContain("active-turn-status-bar")
    expect(streamingTextHtml).not.toContain("深度求索")

    // English formatting for >= 60s
    await i18n.changeLanguage("en")
    const toolEnHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ActiveTurnStatusBarView phase="executing-tool" busyElapsedSec={75} />
      </I18nextProvider>,
    )
    expect(toolEnHtml).toContain('data-phase="executing-tool"')
    expect(toolEnHtml).toContain("Running tools · 1m 15s")
  } finally {
    await i18n.changeLanguage(prevLang)
  }
})

test("AssistantTimelineBlocks suppresses duplicate empty-turn shimmer when ChatMessageStream status bar is active", async () => {
  const prevLang = i18n.language
  try {
    await i18n.changeLanguage("zh-CN")
    const registry = { getKeyed: () => null }
    const baseProps = {
      orderedTimeline: [],
      turnStreaming: true,
      turnSources: [],
      chatProcessMode: "concise",
      slotRegistry: registry,
      sharedSlotProps: {},
      onDisablePlugin: () => {},
      onOpenFile: () => {},
      resolveRawFileUrl: (p) => p,
      onZoomImage: () => {},
    }

    const hiddenHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <AssistantTimelineBlocks {...baseProps} hideEmptyStreamingIndicator={true} />
      </I18nextProvider>,
    )
    expect(hiddenHtml).toBe("")

    const standaloneHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <AssistantTimelineBlocks {...baseProps} hideEmptyStreamingIndicator={false} />
      </I18nextProvider>,
    )
    expect(standaloneHtml).toContain("思考与执行中")
  } finally {
    await i18n.changeLanguage(prevLang)
  }
})

test("viewsChatAi zh/en maintain 1:1 key parity and activeTurnPhase obeys unidirectional layering", () => {
  expect(collectLeafKeys(chatAiZh)).toEqual(collectLeafKeys(chatAiEn))

  const phaseSource = readFileSync(
    join(import.meta.dir, "../src/lib/activeTurnPhase.ts"),
    "utf8",
  )
  expect(phaseSource).not.toMatch(/from\s+["']@\/components\//)
  expect(phaseSource).not.toMatch(/from\s+["']\.\.\/components\//)
})

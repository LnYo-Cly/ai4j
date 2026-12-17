import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import i18n from "../src/i18n"
import { fetchNetworkProxyStatus, normalizeNetworkProxyConfig } from "../src/api/networkProxyApi"
import { ToolCallCard } from "../src/components/ai/AgentBlocks"
import { AgentLoopFoldBlock, ThinkingStepItem } from "../src/components/workbench/AgentLoopFoldBlock"
import { SettingsView } from "../src/components/SettingsView"
import { formatSystemProxyLabel, NetworkProxySettingsPanel } from "../src/components/settings/NetworkProxySettingsPanel"
import { computeContextBreakdown, computeLiveModelDurationMs } from "../src/lib/contextBreakdown"
import { mergeHydratedAndLiveTurns, shouldIgnoreSessionScopedSseEvent } from "../src/lib/sessionEventGuard"
import { UserTurnRow } from "../src/components/workbench/ChatTurnItem"
import { viewsKnowledgeEn } from "../src/i18n/locales/viewsKnowledgeEn"
import { viewsKnowledgeZh } from "../src/i18n/locales/viewsKnowledgeZh"
import { localizeSettingsOption, localizeSettingsSection } from "../src/i18n/settingsSchema"
import {
  isRenderableAttachmentUrl,
  parseAttachmentMarkup,
  resolveAttachmentPreviewUrl,
} from "../src/lib/attachmentBlocks"
import { resolveActiveMinimapTurnId } from "../src/lib/minimapNav"
import { hydrateTurnsFromTrajectory } from "../src/lib/trajectoryHydrator"
import { UiSlotRegistry } from "../src/slots/UiSlotRegistry"

describe("10+1 User Feedback Regressions", () => {
  test("#1: historical <attachments> XML is stripped and rendered as clickable image preview", () => {
    const legacyRaw = [
      "<attachments>",
      "- [IMAGE] name=image.png mimeType=image/png localPath=/Users/dev/project/.ai4j/attachments/1796435238116-image.png",
      "</attachments>",
      "这种情况是什么原因导致的呢？",
    ].join("\n")

    const parsed = parseAttachmentMarkup(legacyRaw)
    expect(parsed.cleanText).toBe("这种情况是什么原因导致的呢？")
    expect(parsed.attachments).toHaveLength(1)
    expect(parsed.attachments[0].type).toBe("IMAGE")
    expect(parsed.attachments[0].name).toBe("image.png")
    expect(parsed.attachments[0].path).toBe(
      "/Users/dev/project/.ai4j/attachments/1796435238116-image.png",
    )

    // Placeholder omitted data URLs must fall back to localPath via resolveRawFileUrl
    expect(isRenderableAttachmentUrl("[inline data omitted: 512000 chars]")).toBe(false)
    const previewUrl = resolveAttachmentPreviewUrl(
      {
        type: "IMAGE",
        name: "image.png",
        path: "/Users/dev/project/.ai4j/attachments/1796435238116-image.png",
        url: "[inline data omitted: 512000 chars]",
      },
      (p) => `/api/files/raw?path=${encodeURIComponent(p)}`,
    )
    expect(previewUrl).toContain("/api/files/raw?path=")

    // Full trajectory hydration
    const turns = hydrateTurnsFromTrajectory([
      {
        id: "tr-1",
        seq: 1,
        kind: "user",
        turnId: "t-1",
        blocks: [{ type: "TEXT", text: legacyRaw }],
      },
    ])
    expect(turns).toHaveLength(1)
    expect(turns[0].text).toBe("这种情况是什么原因导致的呢？")
    expect(turns[0].attachments?.length).toBe(1)

    // Rendered UserTurnRow displays <img> thumbnail and zero raw <attachments> tags
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <UserTurnRow
          turn={turns[0]}
          turnSpacingClass=""
          hasFollowingAssistant={false}
          copied={false}
          busy={false}
          skillsByName={new Map()}
          slotRegistry={new UiSlotRegistry()}
          sharedSlotProps={{}}
          onCopyTurnText={() => {}}
          onRequestRewind={() => {}}
          onRequestFork={() => {}}
          onEditResend={() => {}}
          onDisablePlugin={() => {}}
          onOpenWorkspaceFile={() => {}}
          resolveRawFileUrl={(p) => `/api/files/raw?path=${encodeURIComponent(p)}`}
          onZoomImage={() => {}}
        />
      </I18nextProvider>,
    )
    expect(html).toContain("<img ")
    expect(html).toContain("/api/files/raw?path=")
    expect(html).not.toContain("&lt;attachments&gt;")
    expect(html).not.toContain("localPath=")
  })

  test("#2: NetworkProxySettingsPanel renders Magpie-style global, plugin, update, and saved proxy controls", () => {
    const norm = normalizeNetworkProxyConfig({
      mode: "auto",
      pluginDownloadMode: "direct",
      appUpdateMode: "custom",
      appUpdateProxyId: "p1",
      savedProxies: [{ id: "p1", name: "Clash", url: "http://127.0.0.1:10809" }],
    })
    expect(norm.mode).toBe("auto")
    expect(norm.pluginDownloadMode).toBe("direct")
    expect(norm.appUpdateMode).toBe("custom")
    expect(norm.savedProxies).toHaveLength(1)

    const fakeClient = {
      getTarget: () => ({ baseUrl: "http://127.0.0.1:9999", isLocal: true }),
      getAuthToken: () => "",
    }
    const html = renderToStaticMarkup(
      <NetworkProxySettingsPanel
        client={fakeClient}
        connected={false}
        settings={{
          revision: 1,
          sections: [],
          values: { network: norm },
        }}
        activeLocale="zh-CN"
        onUpdateSection={async () => {}}
      />,
    )
    expect(html).toContain("跟随系统代理")
    expect(html).toContain("插件下载")
    expect(html).toContain("应用更新")
    expect(html).toContain("添加代理")
    expect(html).toContain("Clash")
  })

  test("#4 & #11: composer removes WebSearch pill, mounts KnowledgeMountPill per CH3, and merges busy Send/Stop into one button", () => {
    const appSrc = readFileSync(join(import.meta.dir, "../src/App.tsx"), "utf8")
    const composerSrc = readFileSync(join(import.meta.dir, "../src/components/workbench/FloatingComposerCard.tsx"), "utf8")
    expect(appSrc).not.toContain("<WebSearchToggleChip")
    expect(composerSrc).not.toContain("<WebSearchToggleChip")
    expect(appSrc).toContain("<FloatingComposerCard")
    expect(composerSrc).toContain("<KnowledgeMountPill")
    expect(composerSrc).toContain("{session.busy && !composer.hasComposerPayload ? (")

    expect(localizeSettingsSection("en", "knowledge", "知识库检索").title).toBe("Knowledge Retrieval")
    expect(localizeSettingsSection("en", "network", "网络与代理").title).toBe("Network & Proxy")
  })

  test("#5: minimap highlights newest bottom turn immediately after starting a new turn", () => {
    // At bottom of scroll container: previous turn sits above top edge (-420),
    // new short turn sits near bottom (520 > 110). Must highlight turn-2!
    const atBottom = resolveActiveMinimapTurnId({
      scrollTop: 980,
      clientHeight: 620,
      scrollHeight: 1600,
      anchors: [
        { id: "turn-1-u", topRelativeToContainer: -420 },
        { id: "turn-2-u", topRelativeToContainer: 520 },
      ],
    })
    expect(atBottom).toBe("turn-2-u")

    // When scrolled up reading earlier history (far from bottom), obey top threshold
    const scrolledUp = resolveActiveMinimapTurnId({
      scrollTop: 200,
      clientHeight: 620,
      scrollHeight: 1600,
      anchors: [
        { id: "turn-1-u", topRelativeToContainer: 40 },
        { id: "turn-2-u", topRelativeToContainer: 920 },
      ],
    })
    expect(scrolledUp).toBe("turn-1-u")
  })

  test("#8: failed ToolCallCard stays collapsed by default and finished AgentLoopFoldBlock collapses despite intermediate tool error", () => {
    const failedTool = {
      id: "call-err-1",
      verb: "apply_patch",
      target: "SCWindFlowLayer.ts",
      status: "error",
      summary: "Failed to locate patch hunk",
      arguments: '{"patch":"*** Begin Patch\\nSECRET_PATCH_BODY"}',
      rawOutput: "Failed to locate patch hunk #1 in file: SCWindFlowLayer.ts",
      durationMs: 13,
    }
    const cardHtml = renderToStaticMarkup(<ToolCallCard tool={failedTool} processMode="concise" />)
    expect(cardHtml).toContain("SCWindFlowLayer.ts")
    expect(cardHtml).not.toContain("SECRET_PATCH_BODY")

    const groupHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <AgentLoopFoldBlock
          steps={[{ id: "step-1", kind: "tool", tool: failedTool }]}
          running={false}
          totalDurationMs={13}
          processMode="concise"
        />
      </I18nextProvider>,
    )
    expect(groupHtml).toContain('aria-expanded="false"')
    expect(groupHtml).not.toContain("SECRET_PATCH_BODY")
  })

  test("#9: thinking content collapses by default and renders Markdown bold instead of raw **asterisks** when expanded", () => {
    const thinkingText = "**Checking chained assignment**\n\nInspecting `SCUVGridDataProvider.ts`."
    const collapsedHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <AgentLoopFoldBlock
          steps={[
            {
              id: "think-1",
              kind: "thinking",
              text: thinkingText,
            },
          ]}
          running={true}
          defaultExpanded={true}
          totalDurationMs={250}
          processMode="concise"
        />
      </I18nextProvider>,
    )
    expect(collapsedHtml).toContain('data-testid="thinking-step-toggle"')
    expect(collapsedHtml).toContain('aria-expanded="false"')
    expect(collapsedHtml).not.toContain('data-testid="thinking-step-body"')
    expect(collapsedHtml).toContain("Checking chained assignment")
    expect(collapsedHtml).not.toContain("**Checking chained assignment**")

    const expandedHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ThinkingStepItem text={thinkingText} streaming={true} defaultOpen={true} />
      </I18nextProvider>,
    )
    expect(expandedHtml).toContain('data-testid="thinking-step-body"')
    expect(expandedHtml).toContain("<strong")
    expect(expandedHtml).toContain("Checking chained assignment")
    expect(expandedHtml).not.toContain("**Checking chained assignment**")
  })

  test("#10: knowledge search test labels replace abstract X-Ray Playground naming", () => {
    expect(viewsKnowledgeZh.knowledge.actions.xrayPlayground).toBe("检索测试")
    expect(viewsKnowledgeZh.knowledge.xray.title).toBe("知识库检索测试")
    expect(viewsKnowledgeZh.knowledge.xray.title).not.toContain("试炼场")
    expect(viewsKnowledgeZh.knowledge.xray.title).not.toContain("X 光")
    expect(viewsKnowledgeEn.knowledge.actions.xrayPlayground).toBe("Search Test")
    expect(viewsKnowledgeEn.knowledge.xray.title).toBe("Knowledge Search Test")
  })

  test("#12: system proxy label distinguishes detected, direct, failed probe, and rejects HTML fallback", async () => {
    expect(
      formatSystemProxyLabel({
        connected: true,
        status: { systemProxyActive: true, detectedSystemProxy: "http://127.0.0.1:10809", detectedSource: "windows-registry" },
        statusError: null,
        refreshing: false,
        isEn: false,
      }),
    ).toContain("http://127.0.0.1:10809")

    expect(
      formatSystemProxyLabel({
        connected: true,
        status: { systemProxyActive: false, detectedSystemProxy: null, detectedSource: "direct" },
        statusError: null,
        refreshing: false,
        isEn: false,
      }),
    ).toContain("当前未检测到系统代理")

    expect(
      formatSystemProxyLabel({
        connected: true,
        status: null,
        statusError: "Non-JSON response",
        refreshing: false,
        isEn: false,
      }),
    ).toContain("探测失败")

    const origFetch = globalThis.fetch
    globalThis.fetch = async () =>
      new Response("<!doctype html><html><body>SPA</body></html>", {
        status: 200,
        headers: { "Content-Type": "text/html" },
      })
    try {
      let threw = false
      try {
        await fetchNetworkProxyStatus("http://127.0.0.1:9999/", "tok")
      } catch {
        threw = true
      }
      expect(threw).toBe(true)
    } finally {
      globalThis.fetch = origFetch
    }
  })

  test("#13: context breakdown header matches sum of buckets and model time excludes tool execution", () => {
    const bd = computeContextBreakdown({
      stats: {
        contextTokens: 7600,
        contextBreakdown: {
          messagesTokens: 7600,
          systemToolsTokens: 6300,
          mcpToolsTokens: 0,
          skillsTokens: 9100,
          systemPromptTokens: 3400,
          memoryFilesTokens: 5500,
        },
      },
      rawContextTokens: 7600,
      effectiveLimit: 1_000_000,
      compactEnabled: true,
      thresholdPercent: 85,
    })
    expect(bd.usedTokens).toBe(7600 + 6300 + 9100 + 3400 + 5500)
    expect(bd.autoCompactBufferTokens).toBe(150_000)
    expect(bd.usedTokens + bd.autoCompactBufferTokens + bd.freeSpaceTokens).toBe(1_000_000)

    const bdOff = computeContextBreakdown({
      stats: { contextTokens: bd.usedTokens, contextBreakdown: bd },
      rawContextTokens: bd.usedTokens,
      effectiveLimit: 1_000_000,
      compactEnabled: false,
      thresholdPercent: 85,
    })
    expect(bdOff.autoCompactBufferTokens).toBe(0)
    expect(bdOff.usedTokens + bdOff.freeSpaceTokens).toBe(1_000_000)

    // Fallback live model time while busy must subtract toolDurationMs and approvalWaitMs
    expect(
      computeLiveModelDurationMs({
        modelDurationMs: 0,
        toolDurationMs: 136_000,
        approvalWaitMs: 10_000,
        busy: true,
        busyElapsedSec: 396,
      }),
    ).toBe(250_000)
    expect(
      computeLiveModelDurationMs({
        modelDurationMs: 18_500,
        toolDurationMs: 136_000,
        busy: true,
        busyElapsedSec: 396,
      }),
    ).toBe(18_500)
  })

  test("#14: concurrent session SSE guard drops cross-session events and preserves live streaming turns", () => {
    expect(shouldIgnoreSessionScopedSseEvent("assistant.delta", { sessionId: "sid-bg" }, "sid-active")).toBe(true)
    expect(shouldIgnoreSessionScopedSseEvent("assistant.delta", { sessionId: "sid-active" }, "sid-active")).toBe(false)
    expect(shouldIgnoreSessionScopedSseEvent("sessions.updated", { sessionId: "sid-bg" }, "sid-active")).toBe(false)
    expect(shouldIgnoreSessionScopedSseEvent("turn.started", { sessionId: "sid-new" }, null)).toBe(false)
    expect(shouldIgnoreSessionScopedSseEvent("assistant.delta", { sessionId: "sid-bg" }, null)).toBe(true)

    const hydrated = [
      { id: "u-1", role: "user", text: "Run build", timestamp: "10:00" },
      { id: "t1-a", role: "assistant", text: "", timestamp: "10:00", streaming: false },
    ]
    const mapped = [
      { id: "u-1", role: "user", text: "Run build", timestamp: "10:00" },
      { id: "t1-a", role: "assistant", text: "Streaming live output...", thinking: "Analyzing", timestamp: "10:00", streaming: true },
    ]
    const merged = mergeHydratedAndLiveTurns(hydrated, mapped, (s) => s)
    expect(merged).toHaveLength(2)
    expect(merged[1].streaming).toBe(true)
    expect(merged[1].text).toBe("Streaming live output...")
    expect(merged[1].thinking).toBe("Analyzing")
  })

  test("#15: Settings schema select options localize cleanly in zh-CN and en (SegmentedControl & SelectMenu) with raw fallback", async () => {
    // 1. Dictionary coverage across all built-in select fields + ragModels EN section
    expect(localizeSettingsSection("en", "ragModels", "知识库向量与重排模型").title).toBe(
      "Knowledge Embedding & Reranker",
    )
    expect(localizeSettingsOption("zh-CN", "general", "theme", "light")).toBe("浅色")
    expect(localizeSettingsOption("zh-CN", "general", "theme", "dark")).toBe("深色")
    expect(localizeSettingsOption("zh-CN", "general", "theme", "system")).toBe("跟随系统")
    expect(localizeSettingsOption("en", "general", "theme", "system")).toBe("System")

    expect(localizeSettingsOption("zh-CN", "general", "chatProcessMode", "concise")).toBe("精简")
    expect(localizeSettingsOption("zh-CN", "general", "chatProcessMode", "standard")).toBe("标准")
    expect(localizeSettingsOption("zh-CN", "general", "chatProcessMode", "detailed")).toBe("详细")
    expect(localizeSettingsOption("zh-CN", "general", "chatProcessMode", "expanded")).toBe("展开")
    expect(localizeSettingsOption("en", "general", "chatProcessMode", "concise")).toBe("Concise")

    expect(localizeSettingsOption("zh-CN", "agent", "defaultPreset", "standard")).toBe("日常开发")
    expect(localizeSettingsOption("en", "agent", "defaultPreset", "creator")).toBe("Plugin Builder")
    expect(localizeSettingsOption("zh-CN", "agent", "outputStyle", "explanatory")).toBe("原理解释")
    expect(localizeSettingsOption("zh-CN", "harness", "profile", "strict")).toBe("严格模式")
    expect(localizeSettingsOption("zh-CN", "shell", "profile", "auto")).toBe("自动选择")
    expect(localizeSettingsOption("zh-CN", "webSearch", "searchMode", "native")).toBe("仅模型原生")
    expect(localizeSettingsOption("zh-CN", "webSearch", "searchProvider", "custom")).toBe("自定义")
    expect(localizeSettingsOption("zh-CN", "webSearch", "fetchProvider", "builtin")).toBe("内置抓取")
    expect(localizeSettingsOption("zh-CN", "knowledge", "retrievalMode", "TOOL_AUTO")).toBe("工具自主检索")
    expect(localizeSettingsOption("zh-CN", "knowledge", "retrievalMode", "PRE_RETRIEVE")).toBe("每轮预检索")
    expect(localizeSettingsOption("zh-CN", "docParser", "mineruMode", "self-hosted")).toBe("自托管")

    // Negative control: unknown/plugin options fall back cleanly to raw value
    expect(localizeSettingsOption("zh-CN", "plugin.custom", "mode", "custom_enum")).toBe("custom_enum")

    // 2. SettingsView SSR renders localized Chinese/English option labels (never raw light/concise in zh-CN)
    const mockClient = { getRemoteStatus: async () => null }
    const sampleSettings = {
      revision: 1,
      sections: [
        {
          id: "general",
          namespace: "general",
          title: "通用与界面",
          description: "外观、过程折叠密度与工作区布局",
          icon: "sliders",
          order: 10,
          source: "builtin",
          fields: [
            { key: "theme", label: "主题", description: "选择界面风格", type: "select", options: ["light", "dark", "system"] },
            { key: "chatProcessMode", label: "过程折叠模式", description: "展示密度", type: "select", options: ["concise", "standard", "detailed", "expanded"] },
          ],
        },
        {
          id: "agent",
          namespace: "agent",
          title: "Agent 与上下文",
          description: "默认预设",
          icon: "bot",
          order: 20,
          source: "builtin",
          fields: [
            { key: "defaultPreset", label: "默认预设", description: "默认预设", type: "select", options: ["standard", "harness", "ptc", "minimal", "creator"] },
          ],
        },
      ],
      values: {
        general: { theme: "light", chatProcessMode: "concise" },
        agent: { defaultPreset: "standard" },
      },
    }

    const prevLang = i18n.language
    try {
      await i18n.changeLanguage("zh-CN")
      const zhHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SettingsView
            client={mockClient}
            settings={sampleSettings}
            onUpdateSection={async () => {}}
            initialSection="general"
          />
        </I18nextProvider>,
      )
      // Duplicate theme selector is excluded from General (owned by Appearance), while chatProcessMode localizes cleanly
      expect(zhHtml).not.toContain("跟随系统")
      expect(zhHtml).toContain("精简")
      expect(zhHtml).toContain("标准")
      expect(zhHtml).toContain("详细")
      expect(zhHtml).toContain("展开")
      expect(zhHtml).not.toContain(">concise<")
      expect(zhHtml).not.toContain(">expanded<")

      // SelectMenu (>4 options) also displays localized label in zh-CN under Agent section
      const zhAgentHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SettingsView
            client={mockClient}
            settings={sampleSettings}
            onUpdateSection={async () => {}}
            initialSection="__agents__"
          />
        </I18nextProvider>,
      )
      expect(zhAgentHtml).toContain("日常开发")
      expect(zhAgentHtml).not.toContain(">standard<")

      await i18n.changeLanguage("en")
      const enHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SettingsView
            client={mockClient}
            settings={sampleSettings}
            onUpdateSection={async () => {}}
            initialSection="general"
          />
        </I18nextProvider>,
      )
      expect(enHtml).not.toContain(">Dark<")
      expect(enHtml).toContain(">Concise<")
      expect(enHtml).toContain(">Expanded<")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})

import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import i18n from "../src/i18n"
import { normalizeNetworkProxyConfig } from "../src/api/networkProxyApi"
import { ToolCallCard } from "../src/components/ai/AgentBlocks"
import { ThoughtChainGroup } from "../src/components/ai/ThoughtChainGroup"
import { NetworkProxySettingsPanel } from "../src/components/settings/NetworkProxySettingsPanel"
import { UserTurnRow } from "../src/components/workbench/ChatTurnAuxiliary"
import { viewsKnowledgeEn } from "../src/i18n/locales/viewsKnowledgeEn"
import { viewsKnowledgeZh } from "../src/i18n/locales/viewsKnowledgeZh"
import { localizeSettingsSection } from "../src/i18n/settingsSchema"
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

  test("#4 & #11: composer removes WebSearch/Knowledge pills and merges busy Send/Stop into one button", () => {
    const appSrc = readFileSync(join(import.meta.dir, "../src/App.tsx"), "utf8")
    expect(appSrc).not.toContain("<WebSearchToggleChip")
    expect(appSrc).not.toContain("<KnowledgeMountPill")
    expect(appSrc).toContain("{busy && !hasComposerPayload ? (")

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

  test("#8: failed ToolCallCard stays collapsed by default and finished ThoughtChainGroup collapses despite intermediate tool error", () => {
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
        <ThoughtChainGroup
          items={[{ id: "step-1", kind: "tool", tool: failedTool }]}
          hasThinking={false}
          searchCount={0}
          toolCount={1}
          totalDurationMs={13}
          hasError={true}
          streaming={false}
          hasFollowingText={true}
          processMode="concise"
        />
      </I18nextProvider>,
    )
    expect(groupHtml).toContain('aria-expanded="false"')
    expect(groupHtml).not.toContain("SECRET_PATCH_BODY")
  })

  test("#9: thinking content renders Markdown bold instead of raw **asterisks**", () => {
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ThoughtChainGroup
          items={[
            {
              id: "think-1",
              kind: "thinking",
              text: "**Checking chained assignment**\n\nInspecting `SCUVGridDataProvider.ts`.",
            },
          ]}
          hasThinking={true}
          searchCount={0}
          toolCount={0}
          totalDurationMs={250}
          hasError={false}
          streaming={true}
          hasFollowingText={false}
          processMode="concise"
        />
      </I18nextProvider>,
    )
    expect(html).toContain("<strong")
    expect(html).toContain("Checking chained assignment")
    expect(html).not.toContain("**Checking chained assignment**")
  })

  test("#10: knowledge search test labels replace abstract X-Ray Playground naming", () => {
    expect(viewsKnowledgeZh.knowledge.actions.xrayPlayground).toBe("检索测试")
    expect(viewsKnowledgeZh.knowledge.xray.title).toBe("知识库检索测试")
    expect(viewsKnowledgeZh.knowledge.xray.title).not.toContain("试炼场")
    expect(viewsKnowledgeZh.knowledge.xray.title).not.toContain("X 光")
    expect(viewsKnowledgeEn.knowledge.actions.xrayPlayground).toBe("Search Test")
    expect(viewsKnowledgeEn.knowledge.xray.title).toBe("Knowledge Search Test")
  })
})

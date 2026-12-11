import { expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import { defaultUrlTransform } from "react-markdown"
import { renderToStaticMarkup } from "react-dom/server"
import { LeftSidebar } from "../src/components/LeftSidebar"
import { MarkdownRenderer } from "../src/components/ai/MarkdownRenderer"
import { isLikelyFileHref, parseFileRef } from "../src/components/ui/file-icon"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { UserTurnRow } from "../src/components/workbench/ChatTurnItem"
import { resolveSnapshotSessionId } from "../src/lib/sessionSync"
import {
  filterDeliverablesForSession,
  selectUnattachedDeliverables,
} from "../src/lib/deliverableScope"
import {
  downloadFileUrl,
  extractRawFilePathFromUrl,
  findMatchingDeliverable,
  isBinaryDeliverablePath,
  isDownloadIntentLinkText,
  openExternalUrl,
  shouldPreferDownloadForFileLink,
  suggestDownloadFileName,
  transformMarkdownUrl,
} from "../src/lib/externalLinks"
import {
  createPromptHistoryState,
  extractSessionPromptHistory,
  navigatePromptHistory,
  recordPromptHistory,
  resetPromptHistory,
} from "../src/lib/promptHistory"
import { UiSlotRegistry } from "../src/slots/UiSlotRegistry"

const noop = () => {}

// ---- Bug 1: Long unbroken URL wrapping in chat bubbles & prose ----

test("Bug 1: UserTurnRow wraps long unbroken URLs inside the bubble without horizontal overflow", () => {
  const longUrl =
    "https://mp.weixin.qq.com/s?__biz=MjM5MjA5MTU5OQ==&mid=2650576025&idx=1&sn=2141eaf8db368d2650ca2178457b899a&chksm=bfecc5fc3f2f6832583b2759107245364abcd239a256b4318d19ba377a310dbee3eb24230a64#rd"
  const html = renderToStaticMarkup(
    <UserTurnRow
      turn={{
        id: "t1-u",
        role: "user",
        text: `${longUrl}\n\n基于这个内容，给我生成一篇总结的word文档`,
      }}
      turnSpacingClass=""
      hasFollowingAssistant={false}
      copied={false}
      busy={false}
      skillsByName={new Map()}
      slotRegistry={new UiSlotRegistry()}
      sharedSlotProps={{}}
      onCopyTurnText={noop}
      onRequestRewind={noop}
      onRequestFork={noop}
      onEditResend={noop}
      onDisablePlugin={noop}
      onOpenWorkspaceFile={noop}
      onZoomImage={noop}
    />,
  )

  expect(html).toContain("break-words")
  expect(html).toContain("[overflow-wrap:anywhere]")
  expect(html).toContain("min-w-0")
  expect(html).toContain("mp.weixin.qq.com")

  const css = readFileSync(join(import.meta.dir, "../src/styles.css"), "utf8")
  expect(css).toContain("overflow-wrap: anywhere;")
})

// ---- Bug 2: Markdown local/download links & external citation links in Tauri ----

test("Bug 2: transformMarkdownUrl preserves file/sandbox/Windows paths while blocking javascript:", () => {
  expect(
    transformMarkdownUrl("sandbox:/mnt/data/河南天气过程总结.docx", defaultUrlTransform),
  ).toBe("sandbox:/mnt/data/河南天气过程总结.docx")
  expect(
    transformMarkdownUrl("file:///Users/demo/河南天气过程总结.docx", defaultUrlTransform),
  ).toBe("file:///Users/demo/河南天气过程总结.docx")
  expect(
    transformMarkdownUrl("C:\\Reports\\summary.docx", defaultUrlTransform),
  ).toBe("C:\\Reports\\summary.docx")
  expect(transformMarkdownUrl("mark://amber", defaultUrlTransform)).toBe("mark://amber")
  expect(transformMarkdownUrl("cite://1,2", defaultUrlTransform)).toBe("cite://1,2")

  // Negative control: dangerous protocols remain stripped
  expect(transformMarkdownUrl("javascript:alert(1)", defaultUrlTransform)).toBe("")
  expect(transformMarkdownUrl("vbscript:msgbox(1)", defaultUrlTransform)).toBe("")
})

test("Bug 2: parseFileRef, isLikelyFileHref, and MarkdownRenderer preserve sandbox/file download links", () => {
  expect(isLikelyFileHref("sandbox:/河南天气过程总结.docx")).toBe(true)
  expect(isLikelyFileHref("file:///Users/demo/河南天气过程总结.docx")).toBe(true)
  expect(isLikelyFileHref("/files/raw?path=report.docx&download=1")).toBe(true)
  expect(isLikelyFileHref("https://mp.weixin.qq.com/s?mid=1")).toBe(false)

  expect(parseFileRef("sandbox:/mnt/data/河南天气过程总结.docx").path).toBe(
    "/mnt/data/河南天气过程总结.docx",
  )
  expect(parseFileRef("file:///C:/docs/report.docx#L10").path).toBe("C:/docs/report.docx")
  expect(parseFileRef("/files/raw?path=sub/report.docx&download=1").path).toBe("sub/report.docx")
  expect(extractRawFilePathFromUrl("http://127.0.0.1:4321/files/raw?path=a.docx&download=1")).toEqual({
    path: "a.docx",
    download: true,
  })
  expect(isBinaryDeliverablePath("河南天气过程总结.docx")).toBe(true)
  expect(isBinaryDeliverablePath("src/App.tsx")).toBe(false)

  const mdHtml = renderToStaticMarkup(
    <MarkdownRenderer
      content="[下载《河南省近期天气过程总结》](sandbox:/河南天气过程总结.docx)"
      onOpenFile={noop}
    />,
  )
  expect(mdHtml).toContain('href="sandbox:/%E6%B2%B3%E5%8D%97%E5%A4%A9%E6%B0%94%E8%BF%87%E7%A8%8B%E6%80%BB%E7%BB%93.docx"')
  expect(mdHtml).toContain('title="/河南天气过程总结.docx"')
  expect(mdHtml).toContain("下载《河南省近期天气过程总结》")
})

test("Bug 2: openExternalUrl and downloadFileUrl invoke Tauri commands and fall back cleanly", async () => {
  const calls = []
  const tauriWin = {
    __TAURI__: {
      core: {
        invoke: async (cmd, args) => {
          calls.push({ cmd, args })
          if (cmd === "save_download_url") return "/Users/demo/Downloads/河南天气过程总结.docx"
          return undefined
        },
      },
    },
  }

  const wechatUrl = "https://mp.weixin.qq.com/s?__biz=abc==&mid=123&idx=1#rd"
  expect(await openExternalUrl(wechatUrl, tauriWin)).toBe(true)
  expect(calls[0]).toEqual({ cmd: "open_external_url", args: { url: wechatUrl } })

  // Negative control: reject non-http(s) URLs
  expect(await openExternalUrl("javascript:alert(1)", tauriWin)).toBe(false)
  expect(calls.length).toBe(1)

  const rawUrl = "http://127.0.0.1:4321/files/raw?path=河南天气过程总结.docx&download=1"
  expect(await downloadFileUrl(rawUrl, "河南天气过程总结.docx", tauriWin)).toBe("saved")
  expect(calls[1]).toEqual({
    cmd: "save_download_url",
    args: { url: rawUrl, fileName: "河南天气过程总结.docx" },
  })
  expect(suggestDownloadFileName("nested/河南天气过程总结.docx", rawUrl)).toBe(
    "河南天气过程总结.docx",
  )

  const cancelWin = {
    __TAURI__: {
      core: {
        invoke: async () => null,
      },
    },
  }
  expect(await downloadFileUrl(rawUrl, "河南天气过程总结.docx", cancelWin)).toBe("cancelled")

  // Verify browser fallback when not in Tauri
  const opened = []
  const browserWin = {
    open: (url, target, features) => {
      opened.push({ url, target, features })
      return null
    },
  }
  expect(await openExternalUrl(wechatUrl, browserWin)).toBe(true)
  expect(opened[0]?.url).toBe(wechatUrl)

  // Verify citation & markdown components no longer bypass openExternalUrl with raw window.open
  const citationSrc = readFileSync(
    join(import.meta.dir, "../src/components/ai/CitationBlocks.tsx"),
    "utf8",
  )
  expect(citationSrc).not.toContain("window.open(")
  expect(citationSrc).toContain("openExternalUrl(")
})

test("Bug 2: findMatchingDeliverable resolves sandbox and relative paths to session deliverables", () => {
  const deliverables = [
    {
      id: "d1",
      title: "河南省近期天气过程总结",
      path: "河南天气过程总结.docx",
      kind: "doc",
      createdAtMs: 1,
    },
  ]
  expect(findMatchingDeliverable("sandbox:/mnt/data/河南天气过程总结.docx", deliverables)?.id).toBe(
    "d1",
  )
  expect(findMatchingDeliverable("/河南天气过程总结.docx", deliverables)?.id).toBe("d1")
  expect(findMatchingDeliverable("河南天气过程总结.docx", deliverables)?.id).toBe("d1")
})

// ---- Bug 3: Multiline ArrowUp cursor navigation & per-session prompt history ----

test("Bug 3: ArrowUp never hijacks non-empty drafts or recalls previous-session history in a new chat", () => {
  const state = createPromptHistoryState()
  recordPromptHistory(state, "上一轮对话的提问")

  // Starting a new conversation clears prompt history completely
  resetPromptHistory(state)
  expect(state.entries).toEqual([])
  expect(
    navigatePromptHistory(state, {
      key: "ArrowUp",
      hasNonEmptyContent: false,
      onFirstLine: true,
      onLastLine: true,
    }),
  ).toEqual({ handled: false })

  // Even when a session DOES have history, ArrowUp with non-empty draft MUST NOT hijack cursor movement
  recordPromptHistory(state, "第一个问题")
  recordPromptHistory(state, "第二个问题\n第二行")
  expect(
    navigatePromptHistory(state, {
      key: "ArrowUp",
      hasNonEmptyContent: true,
      onFirstLine: true,
      onLastLine: true,
    }),
  ).toEqual({ handled: false })
  expect(state.index).toBe(-1)

  // Only an empty composer enters history browsing on ArrowUp
  const step1 = navigatePromptHistory(state, {
    key: "ArrowUp",
    hasNonEmptyContent: false,
    onFirstLine: true,
    onLastLine: true,
  })
  expect(step1).toEqual({ handled: true, nextText: "第二个问题\n第二行", caretPos: "start" })
  expect(state.index).toBe(1)

  // While browsing a multiline history item, ArrowUp on line 2 lets the caret move up instead of cycling
  expect(
    navigatePromptHistory(state, {
      key: "ArrowUp",
      hasNonEmptyContent: true,
      onFirstLine: false,
      onLastLine: true,
    }),
  ).toEqual({ handled: false })
  expect(state.index).toBe(1)

  // Once caret reaches visual line 1, ArrowUp cycles to older prompt
  const step2 = navigatePromptHistory(state, {
    key: "ArrowUp",
    hasNonEmptyContent: true,
    onFirstLine: true,
    onLastLine: false,
  })
  expect(step2).toEqual({ handled: true, nextText: "第一个问题", caretPos: "start" })
  expect(state.index).toBe(0)

  // ArrowDown on non-last line moves caret down; on last line cycles forward and exits back to empty draft
  expect(
    navigatePromptHistory(state, {
      key: "ArrowDown",
      hasNonEmptyContent: true,
      onFirstLine: true,
      onLastLine: false,
    }),
  ).toEqual({ handled: false })
  expect(
    navigatePromptHistory(state, {
      key: "ArrowDown",
      hasNonEmptyContent: true,
      onFirstLine: true,
      onLastLine: true,
    }),
  ).toEqual({ handled: true, nextText: "第二个问题\n第二行", caretPos: "end" })
  expect(
    navigatePromptHistory(state, {
      key: "ArrowDown",
      hasNonEmptyContent: true,
      onFirstLine: false,
      onLastLine: true,
    }),
  ).toEqual({ handled: true, nextText: "", caretPos: "end" })
  expect(state.index).toBe(-1)

  // Resuming a session extracts only that session's user prompts
  const resumedHistory = extractSessionPromptHistory([
    { id: "1-u", role: "user", text: "你好" },
    { id: "1-a", role: "assistant", text: "你好！" },
    { id: "2-u", role: "user", text: "总结天气" },
  ])
  expect(resumedHistory).toEqual(["你好", "总结天气"])
})

// ---- Bug 4: Session-scoped deliverable isolation ----

test("Bug 4: deliverables from previous sessions never leak onto a new conversation stream", () => {
  const prevDeliverables = [
    {
      id: "d-html",
      sessionId: "sess-weather",
      turnId: "turn-weather-1",
      title: "河南天气介绍页",
      path: "河南天气介绍页.html",
      kind: "html",
      createdAtMs: 100,
    },
    {
      id: "d-docx",
      sessionId: "sess-weather",
      turnId: "turn-weather-2",
      title: "河南省近期天气过程总结",
      path: "河南天气过程总结.docx",
      kind: "doc",
      createdAtMs: 200,
    },
  ]

  // Brand-new unsaved conversation (activeSessionId === null) must reject foreign deliverables carrying a sessionId
  expect(filterDeliverablesForSession(prevDeliverables, null)).toEqual([])

  // New session with activeSessionId = "sess-new" filters out foreign session deliverables
  expect(filterDeliverablesForSession(prevDeliverables, "sess-new")).toEqual([])

  // Even for legacy deliverables without sessionId, stale turnId deliverables NEVER render as unattached
  const legacyPrevDeliverables = prevDeliverables.map(({ sessionId: _s, ...rest }) => rest)
  const newChatStreamingTurns = [
    { id: "opt-1-u", role: "user", text: "生成一段建设思路" },
    { id: "opt-1-a", role: "assistant", text: "9、气象融媒体智能生产与业务协同平台", streaming: true },
  ]
  expect(
    selectUnattachedDeliverables(legacyPrevDeliverables, newChatStreamingTurns, "sess-new"),
  ).toEqual([])

  // Turnless deliverable belonging to active session renders only after an assistant turn finishes
  const turnlessActive = [
    {
      id: "d-plan",
      sessionId: "sess-new",
      title: "建设计划",
      kind: "plan",
      createdAtMs: 300,
    },
  ]
  expect(selectUnattachedDeliverables(turnlessActive, newChatStreamingTurns, "sess-new")).toEqual([])
  expect(
    selectUnattachedDeliverables(
      turnlessActive,
      [
        { id: "t1-u", role: "user", text: "生成计划" },
        { id: "t1-a", role: "assistant", text: "已完成", streaming: false },
      ],
      "sess-new",
    ),
  ).toEqual(turnlessActive)
})

test("Bug 2 review fixes: download-intent link detection & HTTP failure handling", async () => {
  // Download intent matches explicit download labels for docx AND html/csv deliverables,
  // while never hijacking source code filenames/identifiers containing "download".
  expect(isDownloadIntentLinkText("下载《河南省近期天气过程总结》")).toBe(true)
  expect(isDownloadIntentLinkText("Download Report")).toBe(true)
  expect(isDownloadIntentLinkText("download.ts")).toBe(false)
  expect(isDownloadIntentLinkText("downloadFileUrl")).toBe(false)

  expect(
    shouldPreferDownloadForFileLink(
      "sandbox:/mnt/data/河南天气介绍页.html",
      "/mnt/data/河南天气介绍页.html",
      "下载《河南天气介绍页》",
    ),
  ).toBe(true)
  expect(
    shouldPreferDownloadForFileLink("src/download.ts", "src/download.ts", "download.ts"),
  ).toBe(false)

  // HTTP 404 from Tauri save_download_url must return "failed" instead of opening the broken loopback URL in browser
  let openedUrl = null
  const tauriHttpErrWin = {
    __TAURI__: {
      core: {
        invoke: async (cmd) => {
          if (cmd === "save_download_url") {
            throw new Error("Download request failed with HTTP 404")
          }
          throw new Error(`unexpected cmd: ${cmd}`)
        },
      },
    },
    open: (u) => {
      openedUrl = u
      return null
    },
  }
  const outcome = await downloadFileUrl(
    "http://127.0.0.1:8080/files/raw?path=missing.docx&download=1",
    "missing.docx",
    tauriHttpErrWin,
  )
  expect(outcome).toBe("failed")
  expect(openedUrl).toBeNull()
})

// ---- Bug 5: Sidebar session selection clears when starting a new conversation ----

test("Bug 5: resolveSnapshotSessionId clears stale activeSessionId even when NON_NULL omits sessionId", () => {
  // Explicit empty string (new daemon wire format after session.clear) clears activeSessionId
  expect(resolveSnapshotSessionId({ sessionId: "", workspace: "/ws/ai4j", busy: false }, "sess-intro")).toBeNull()
  expect(resolveSnapshotSessionId({ sessionId: null, workspace: "/ws/ai4j", busy: false }, "sess-intro")).toBeNull()

  // Legacy daemon wire format where Jackson Include.NON_NULL omitted `sessionId` on a full snapshot
  expect(resolveSnapshotSessionId({ workspace: "/ws/ai4j", mode: "standard", busy: false }, "sess-intro")).toBeNull()

  // Active session id updates cleanly when present
  expect(resolveSnapshotSessionId({ sessionId: "sess-new", workspace: "/ws/ai4j", busy: false }, "sess-intro")).toBe(
    "sess-new",
  )

  // Non-snapshot partial objects do not accidentally drop current activeSessionId
  expect(resolveSnapshotSessionId({}, "sess-intro")).toBe("sess-intro")
})

test("Bug 5: LeftSidebar removes active highlight when activeSessionId becomes null without redundant blue dot", () => {
  const asyncNoop = async () => {}
  const baseProps = {
    open: true,
    onToggleOpen: noop,
    brandSlot: <span>AI4J</span>,
    brandMarkOnly: <span>A</span>,
    navPage: "workbench",
    workbenchTab: "chat",
    onSelectNav: noop,
    pluginMainPanels: [],
    enabledPluginCount: 0,
    harnessAlertCount: 0,
    workspaceName: "ai4j",
    workspacePath: "/ws/ai4j",
    workspaces: [{ workspace: "/ws/ai4j", workspaceName: "ai4j", mode: "standard", busy: false }],
    sessions: [
      { sessionId: "sess-intro", summary: "请求介绍项目", updatedAt: Date.now() - 3600_000 },
      { sessionId: "sess-word", summary: "能否生成 Word 文档", updatedAt: Date.now() - 1800_000 },
    ],
    activeSessionBusy: false,
    activePendingApprovalCount: 0,
    activePendingQuestionCount: 0,
    connected: true,
    theme: "light",
    onToggleTheme: noop,
    onNewSession: noop,
    onRefresh: noop,
    onSwitchWorkspace: noop,
    onOpenCreateWorkspace: noop,
    onRemoveWorkspace: asyncNoop,
    onResumeSession: noop,
    onRenameSession: asyncNoop,
    onPinSession: asyncNoop,
    onArchiveSession: asyncNoop,
    onAutoTitleSession: asyncNoop,
    onDeleteSession: asyncNoop,
    onCopySessionId: noop,
  }

  // Positive control: selected session shows active background pill without redundant blue dot
  const selectedHtml = renderToStaticMarkup(
    <TooltipProvider>
      <LeftSidebar {...baseProps} activeSessionId="sess-intro" />
    </TooltipProvider>,
  )
  expect(selectedHtml).toContain("请求介绍项目")
  expect(selectedHtml).toContain('data-active="true"')
  expect(selectedHtml).toContain("bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]")
  expect(selectedHtml).not.toContain("bg-blue-500")

  // After clicking new conversation (activeSessionId === null), no session row stays selected
  const clearedHtml = renderToStaticMarkup(
    <TooltipProvider>
      <LeftSidebar {...baseProps} activeSessionId={null} />
    </TooltipProvider>,
  )
  expect(clearedHtml).toContain("请求介绍项目")
  expect(clearedHtml).not.toContain('data-active="true"')
  expect(clearedHtml).not.toContain("bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]")
  expect(clearedHtml).not.toContain("bg-blue-500")
})

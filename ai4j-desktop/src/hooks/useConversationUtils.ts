import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type Dispatch, type MutableRefObject, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { splitContextInjections } from "@/lib/contextInjections"
import type { MinimapCompactBoundary, MinimapTurnPair } from "@/components/ai/ConversationMinimap"
import type { InlineTokenComposerHandle } from "@/components/ai/InlineTokenComposer"
import { modeDisplay } from "@/components/workbench/studioMeta"
import { clearTimerRef, makeId, readStorage, readStorageJson, useLatestRef, useWindowListener, writeStorage } from "@/hooks/hookUtils"
import { estimateTurnOffset, VIRTUALIZATION_TURN_THRESHOLD } from "@/lib/chatVirtualization"
import { resolveActiveMinimapTurnId } from "@/lib/minimapNav"
import { mergeTurnWithStreamingOverlay, type StreamingDeltaStore } from "@/lib/streamingDeltaBuffer"
import { stripMarkdownPreview } from "@/lib/trajectoryHydrator"
import { formatTokens } from "@/lib/utils"
import { dispatchOsNotification } from "@/lib/osNotification"
import { getDefaultWorkbenchPersistenceStore } from "@/lib/workbenchPersistence"
import type { AgentMode, ChatToolCall, ChatTurn, NavPage, QuotedSnippet, RightDockTab, SideQuestionTurn, WorkbenchTab } from "@/types"

const FEEDBACK_KEY = "ai4j-desktop-turn-feedback"
const NOTIF_KEY = "ai4j-studio-desktop-notifications"
const hasNotifApi = () => typeof window !== "undefined" && "Notification" in window
const pad2 = (n: number) => String(n).padStart(2, "0")
const formatToolMd = (t: ChatToolCall) =>
  `- **${t.verb}**${t.target ? ` \`${t.target}\`` : ""} (${t.status === "error" ? "失败" : t.status === "running" ? "执行中" : "完成"}${t.durationMs > 0 ? ` ${t.durationMs}ms` : ""})${t.summary ? ` — ${t.summary}` : ""}`
const thinkingMd = (text: string) => ["<details>", "<summary>思考过程</summary>", "", text, "", "</details>", ""]
const escapeSelector = (v: string) => (typeof CSS !== "undefined" && typeof CSS.escape === "function" ? CSS.escape(v) : v.replace(/"/g, '\\"'))

function downloadMarkdownFile(content: string, filename: string) {
  const url = URL.createObjectURL(new Blob([content], { type: "text/markdown;charset=utf-8" }))
  const a = Object.assign(document.createElement("a"), { href: url, download: filename })
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(url)
}

function buildMinimapData(turns: ChatTurn[]) {
  const [pairs, boundaries] = [[] as MinimapTurnPair[], [] as MinimapCompactBoundary[]]
  let segStart = 0
  for (let i = 0; i < turns.length; i++) {
    const turn = turns[i]
    if (turn.role === "compact") {
      if (pairs.length > segStart) {
        boundaries.push({ afterPairIndex: pairs.length - 1, label: `已压缩 ${pairs.length - segStart} 轮` })
        segStart = pairs.length
      }
      continue
    }
    if (turn.role !== "user") continue
    const userText = (splitContextInjections(turn.text).cleanText || turn.text || "").trim()
    const attachmentCount = turn.attachments?.length ?? 0
    const next = turns[i + 1]?.role === "assistant" ? turns[i + 1] : null
    const timeline = next?.timeline ?? []
    const subMessages: MinimapTurnPair["subMessages"] = [
      { id: turn.id, text: userText + (attachmentCount > 0 ? ` (${attachmentCount} 附件)` : ""), timestamp: turn.timestamp, kind: "user" },
    ]
    let [toolCount, hasError, assistantRaw] = [0, Boolean(next?.error), ""]
    for (const item of timeline) {
      if (item.kind === "steer") subMessages.push({ id: item.id, anchorId: item.id, text: item.text, timestamp: item.timestamp || next?.timestamp, kind: "steer" })
      else if (item.kind === "tool") {
        toolCount += 1
        hasError ||= item.tool.status === "error"
      } else if (item.kind === "text" && item.text.trim()) assistantRaw = item.text.trim()
    }
    if (!timeline.length && next?.tools?.length) {
      toolCount = next.tools.length
      hasError ||= next.tools.some((item) => item.status === "error")
    }
    assistantRaw ||= (next?.text ?? "").trim()
    const steerCount = subMessages.length - 1
    pairs.push({
      id: turn.id, index: pairs.length, userText, assistantPreview: assistantRaw ? stripMarkdownPreview(assistantRaw) : "",
      timestamp: turn.timestamp, attachmentCount, toolCount, steerCount, subMessages: steerCount > 0 ? subMessages : undefined, hasError,
    })
  }
  return { minimapTurnPairs: pairs, minimapCompactBoundaries: boundaries }
}

function buildConversationMarkdown(
  turns: ChatTurn[], streamingStore: StreamingDeltaStore, workspaceName: string,
  model: string, mode: AgentMode, activeSessionId: string | null, timeStr: string,
) {
  const lines = [
    `# ${workspaceName} 对话记录`, "", `- 导出时间：${timeStr}`, `- 模型：\`${model}\``,
    `- 模式：${modeDisplay(mode).label}`, ...(activeSessionId ? [`- 会话 ID：\`${activeSessionId}\``] : []), "", "---", "",
  ]
  for (const raw of turns) {
    const turn = raw.role === "assistant" && raw.streaming ? mergeTurnWithStreamingOverlay(raw, streamingStore.getTurnOverlay(raw.id)) : raw
    const ts = turn.timestamp ? ` (${turn.timestamp})` : ""
    if (turn.role === "compact") {
      const cp = turn.compact
      lines.push(`## 上下文压缩检查点${ts}`, "", `> Token 变化：${cp ? formatTokens(cp.beforeTokens) : "?"} → ${cp ? formatTokens(cp.afterTokens) : "?"} tok${cp?.strategy ? ` 策略：${cp.strategy}` : ""}`, "")
      if (cp?.summary || turn.text) lines.push(cp?.summary || turn.text, "")
    } else if (turn.role === "user") {
      lines.push(`## 用户${ts}`, "", splitContextInjections(turn.text).cleanText || turn.text || "", "")
    } else {
      lines.push(`## 助手${ts}`, "")
      if (turn.timeline?.length) {
        for (const item of turn.timeline) {
          if (item.kind === "thinking" && item.text) lines.push(...thinkingMd(item.text))
          else if (item.kind === "tool") lines.push(formatToolMd(item.tool), "")
          else if (item.kind === "steer" && item.text) lines.push(`> **中途插话**：${item.text}`, "")
          else if (item.kind === "text" && item.text) lines.push(item.text, "")
        }
      } else {
        if (turn.thinking) lines.push(...thinkingMd(turn.thinking))
        if (turn.tools?.length) lines.push("### 工具调用摘要", "", ...turn.tools.map(formatToolMd), "")
        if (turn.text) lines.push(turn.text, "")
      }
      if (turn.error) lines.push(`> 错误：${turn.error}`, "")
    }
    lines.push("---", "")
  }
  return lines.join("\n")
}
export interface UseConversationUtilsParams {
  client: DesktopDaemonClient, t: TFunction, connected: boolean, turns: ChatTurn[]
  activeSessionId: string | null, activeWorkspacePath: string | null, workspaceName: string
  model: string, mode: AgentMode, composerInputRef: MutableRefObject<string>
  streamingStore: StreamingDeltaStore, composerRef: MutableRefObject<InlineTokenComposerHandle | null>
  setComposerText: (nextText: string, caretPos?: "start" | "end") => void
  setNavPage: Dispatch<SetStateAction<NavPage>>, setWorkbenchTab: Dispatch<SetStateAction<WorkbenchTab>>
  setRightDockOpen: Dispatch<SetStateAction<boolean>>, setRightDockTab: Dispatch<SetStateAction<RightDockTab>>
  onFocusChatPane?: () => void
  showToast: (msg: string) => void
}
export function useConversationUtils(p: UseConversationUtilsParams) {
  const latest = useLatestRef(p)
  const chatScrollRef = useRef<HTMLDivElement | null>(null)
  const chatBottomRef = useRef<HTMLDivElement | null>(null)
  const isNearBottomRef = useRef(true)
  const prevScrollHeightRef = useRef<number | null>(null)
  const loadingOlderTimerRef = useRef<number | null>(null)
  const minimapRafRef = useRef<number | null>(null)
  const visibleTurnsWindow = Math.max(p.turns.length, VIRTUALIZATION_TURN_THRESHOLD)
  const [loadingOlderHistory, setLoadingOlderHistory] = useState(false)
  const [showScrollDown, setShowScrollDown] = useState(false)
  const [activeMinimapTurnId, setActiveMinimapTurnId] = useState<string | null>(null)
  const [copiedTurnId, setCopiedTurnId] = useState<string | null>(null)
  const [expandedCompactIds, setExpandedCompactIds] = useState<Record<string, boolean>>({})
  const [openTurnUsageId, setOpenTurnUsageId] = useState<string | null>(null)
  const [turnFeedback, setTurnFeedback] = useState<Record<string, "up" | "down">>(() =>
    Object.fromEntries(Object.entries(readStorageJson<Record<string, unknown>>(FEEDBACK_KEY, {})).filter(([, v]) => v === "up" || v === "down")) as Record<string, "up" | "down">,
  )
  const [desktopNotificationsEnabled, setDesktopNotificationsEnabled] = useState(() => readStorage(NOTIF_KEY) !== "false")
  const desktopNotificationsRef = useLatestRef(desktopNotificationsEnabled)
  const [sideQuestionQuote, setSideQuestionQuote] = useState<QuotedSnippet | null>(null)
  const [sideQuestionTurns, setSideQuestionTurns] = useState<SideQuestionTurn[]>([])
  const [sideQuestionFocusSignal, setSideQuestionFocusSignal] = useState(0)
  useEffect(() => {
    setLoadingOlderHistory(false)
    prevScrollHeightRef.current = null
    const savedScroll = getDefaultWorkbenchPersistenceStore().getScrollState(p.activeWorkspacePath, p.activeSessionId)
    const shouldRestoreReadingPos = Boolean(savedScroll && !savedScroll.pinnedAtBottom && savedScroll.scrollTop > 0)
    isNearBottomRef.current = !shouldRestoreReadingPos
    setShowScrollDown(shouldRestoreReadingPos)
    clearTimerRef(loadingOlderTimerRef)
  }, [p.activeSessionId, p.activeWorkspacePath])
  useLayoutEffect(() => {
    const [prevHeight, el] = [prevScrollHeightRef.current, chatScrollRef.current]
    if (prevHeight !== null && el) {
      if (el.scrollHeight > prevHeight) el.scrollTop += el.scrollHeight - prevHeight
      prevScrollHeightRef.current = null
    }
  }, [visibleTurnsWindow])
  useWindowListener("mousedown", (e) => { if (!(e.target as HTMLElement | null)?.closest("[data-turn-usage-popover]")) setOpenTurnUsageId(null) }, Boolean(openTurnUsageId))
  useWindowListener("keydown", (e) => { if (e.key === "Escape") setOpenTurnUsageId(null) }, Boolean(openTurnUsageId))
  const { minimapTurnPairs, minimapCompactBoundaries } = useMemo(() => buildMinimapData(p.turns), [p.turns])
  const scheduleMinimapSync = useCallback(() => {
    if (minimapRafRef.current !== null) return
    minimapRafRef.current = window.requestAnimationFrame(() => {
      minimapRafRef.current = null
      const el = chatScrollRef.current
      const anchors = el?.querySelectorAll<HTMLElement>("[data-turn-anchor]")
      if (!el || !anchors?.length) return
      const top = el.getBoundingClientRect().top
      const measured = Array.from(anchors).map((a) => ({ id: a.getAttribute("data-turn-anchor") || "", topRelativeToContainer: a.getBoundingClientRect().top - top })).filter((a) => Boolean(a.id))
      const best = resolveActiveMinimapTurnId({ scrollTop: el.scrollTop, clientHeight: el.clientHeight, scrollHeight: el.scrollHeight, anchors: measured })
      if (best) setActiveMinimapTurnId((prev) => (prev === best ? prev : best))
    })
  }, [])
  useEffect(() => {
    if (!minimapTurnPairs.length) return setActiveMinimapTurnId(null)
    setActiveMinimapTurnId((prev) => (prev && minimapTurnPairs.some((pair) => pair.id === prev) ? prev : minimapTurnPairs[minimapTurnPairs.length - 1].id))
    scheduleMinimapSync()
  }, [minimapTurnPairs, scheduleMinimapSync])
  useEffect(() => () => { if (minimapRafRef.current !== null) window.cancelAnimationFrame(minimapRafRef.current) }, [])
  const sideQuestionStorageKey = `ai4j:sideq:${p.activeWorkspacePath || "default"}:${p.activeSessionId || "draft"}`
  useEffect(() => {
    const parsed = readStorageJson<SideQuestionTurn[]>(sideQuestionStorageKey, [], true)
    setSideQuestionTurns(Array.isArray(parsed) ? parsed.map((item) => ({ ...item, streaming: false })) : [])
  }, [sideQuestionStorageKey])
  useEffect(() => {
    const serializable = sideQuestionTurns.filter((item) => !item.streaming)
    writeStorage(sideQuestionStorageKey, serializable.length ? JSON.stringify(serializable.slice(-40)) : null, true)
  }, [sideQuestionStorageKey, sideQuestionTurns])
  const mainContextExcerpt = useMemo(() =>
    p.turns.filter((i) => (i.role === "user" || i.role === "assistant") && i.text.trim()).slice(-6)
      .map((i) => `[${i.role === "user" ? "User" : "Assistant"}]\n${i.text.trim().length > 700 ? `${i.text.trim().slice(0, 700)}…` : i.text.trim()}`).join("\n\n"), [p.turns])
  const handleJumpToTurn = useCallback((turnId: string, _pairIndex: number, anchorId?: string) => {
    const curTurns = latest.current.turns
    const fullIdx = curTurns.findIndex((item) => item.id === turnId)
    if (fullIdx < 0) return
    isNearBottomRef.current = false
    setShowScrollDown(true)
    setActiveMinimapTurnId(turnId)
    const scrollToMountedAnchor = () => {
      const el = chatScrollRef.current
      if (!el) return false
      const target =
        (anchorId ? el.querySelector<HTMLElement>(`[data-steer-anchor="${escapeSelector(anchorId)}"]`) : null) ??
        el.querySelector<HTMLElement>(`[data-turn-anchor="${escapeSelector(turnId)}"]`)
      if (target) {
        target.scrollIntoView({ behavior: "smooth", block: "start" })
        return true
      }
      return false
    }
    if (!scrollToMountedAnchor()) {
      const el = chatScrollRef.current
      const est = estimateTurnOffset(curTurns, turnId)
      if (el && est) {
        el.scrollTop = Math.max(0, est.offsetPx)
        el.dispatchEvent(new Event("scroll"))
      }
      window.requestAnimationFrame(() => {
        window.requestAnimationFrame(() => {
          scrollToMountedAnchor()
        })
      })
    }
  }, [latest])

  const stableActions = useMemo(() => ({
    sendDesktopNotification: (title: string, body: string) => {
      if (!desktopNotificationsRef.current) return
      void dispatchOsNotification({
        title, body: body.slice(0, 180), desktopEnabled: desktopNotificationsRef.current, onlyWhenHidden: true,
        browserPermission: hasNotifApi() ? Notification.permission : "unsupported",
        documentHidden: typeof document !== "undefined" ? document.hidden : false,
      })
    },
    maybeRequestNotificationPermission: () => {
      if (!desktopNotificationsRef.current || !hasNotifApi() || Notification.permission !== "default" || readStorage("ai4j-studio-notif-asked") === "1") return
      writeStorage("ai4j-studio-notif-asked", "1")
      try { void Notification.requestPermission().catch(() => {}) } catch { /* ignore */ }
    },
    handleToggleDesktopNotifications: (next: boolean) => {
      setDesktopNotificationsEnabled(next)
      writeStorage(NOTIF_KEY, next ? "true" : "false")
      if (!next || !hasNotifApi()) return
      if (Notification.permission === "default") {
        void Notification.requestPermission().then((perm) => {
          if (perm === "granted" || perm === "denied") latest.current.showToast(latest.current.t(perm === "granted" ? "appWave3.notifEnabled" : "appWave3.notifDenied"))
        }).catch(() => {})
      } else if (Notification.permission === "denied") latest.current.showToast(latest.current.t("appWave3.notifBlocked"))
    },
    handleLoadOlderHistory: (_scrollHeight: number) => {
      setLoadingOlderHistory(false)
    },
    exportConversationMarkdown: async () => {
      const cur = latest.current
      if (!cur.turns.length) return cur.showToast(cur.t("appWave3.exportEmpty"))
      const d = new Date()
      const dateStr = `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`
      const safeName = (cur.workspaceName || "conversation").replace(/[^a-zA-Z0-9\u4e00-\u9fa5_-]+/g, "-").replace(/^-+|-+$/g, "") || "conversation"
      const save = (md: string, file: string) => {
        downloadMarkdownFile(md, file)
        cur.showToast(cur.t("appWave3.exportedFile", { file }))
      }
      if (cur.connected) {
        try {
          const res = await cur.client.exportSessionMarkdown(false)
          if (res?.markdown?.trim()) return save(res.markdown, res.filename?.trim() || `${safeName}-${dateStr}.md`)
        } catch { /* fallback */ }
      }
      save(buildConversationMarkdown(cur.turns, cur.streamingStore, cur.workspaceName, cur.model, cur.mode, cur.activeSessionId, `${dateStr} ${pad2(d.getHours())}:${pad2(d.getMinutes())}`), `${safeName}-${dateStr}.md`)
    },
    handleCopyTurnText: (turnId: string, text: string, msg: string) => {
      if (!text) return
      void navigator.clipboard?.writeText(text)
      setCopiedTurnId(turnId)
      latest.current.showToast(msg)
      window.setTimeout(() => setCopiedTurnId((cur) => (cur === turnId ? null : cur)), 1500)
    },
    handleToggleTurnFeedback: (turnId: string, nextVal: "up" | "down") => {
      const cur = latest.current
      const key = `${cur.activeSessionId || "local"}:${turnId}`
      setTurnFeedback((prev) => {
        const next = { ...prev }
        if (next[key] === nextVal) delete next[key]
        else {
          next[key] = nextVal
          cur.showToast(cur.t(nextVal === "up" ? "appWave3.feedbackUp" : "appWave3.feedbackDown"))
        }
        writeStorage(FEEDBACK_KEY, JSON.stringify(next))
        return next
      })
    },
    handleToggleCompactTurn: (turnId: string) => setExpandedCompactIds((prev) => ({ ...prev, [turnId]: !prev[turnId] })),
    handleToggleTurnUsage: (turnId: string) => setOpenTurnUsageId((cur) => (cur === turnId ? null : turnId)),
    handleOpenSideQuestion: (rawText?: string) => {
      if (rawText?.trim()) setSideQuestionQuote({ id: makeId("sq-q"), text: rawText.trim() })
      latest.current.setNavPage("workbench")
      latest.current.setRightDockOpen(true)
      latest.current.setRightDockTab("side-question")
      setSideQuestionFocusSignal((n) => n + 1)
    },
    handlePromoteSideQuestionToMain: (answerText: string) => {
      const cleaned = answerText.trim()
      if (!cleaned) return
      const cur = latest.current
      cur.setNavPage("workbench")
      cur.setWorkbenchTab("chat")
      cur.onFocusChatPane?.()
      const curText = cur.composerRef.current?.getSnapshot().inlineText ?? cur.composerInputRef.current
      cur.setComposerText(curText.trim() ? `${curText.trim()}\n\n${cleaned}` : cleaned, "end")
      cur.showToast(cur.t("appWave3.sentToMainComposer"))
    },
  }), [desktopNotificationsRef, latest])

  return {
    chatScrollRef, chatBottomRef, isNearBottomRef, visibleTurnsWindow, loadingOlderHistory, showScrollDown, setShowScrollDown,
    minimapTurnPairs, minimapCompactBoundaries, activeMinimapTurnId, setActiveMinimapTurnId, scheduleMinimapSync,
    handleJumpToTurn, copiedTurnId, turnFeedback, expandedCompactIds, setExpandedCompactIds, openTurnUsageId,
    desktopNotificationsEnabled, sideQuestionQuote, setSideQuestionQuote, sideQuestionTurns, setSideQuestionTurns,
    sideQuestionFocusSignal, setSideQuestionFocusSignal, mainContextExcerpt, ...stableActions,
  }
}

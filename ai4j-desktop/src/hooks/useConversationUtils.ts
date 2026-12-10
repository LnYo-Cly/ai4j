import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type Dispatch, type MutableRefObject, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { splitContextInjections } from "@/components/ai/AgentBlocks"
import type { MinimapCompactBoundary, MinimapTurnPair } from "@/components/ai/ConversationMinimap"
import type { InlineTokenComposerHandle } from "@/components/ai/InlineTokenComposer"
import { modeDisplay } from "@/components/workbench/studioMeta"
import { resolveActiveMinimapTurnId } from "@/lib/minimapNav"
import { mergeTurnWithStreamingOverlay, type StreamingDeltaStore } from "@/lib/streamingDeltaBuffer"
import { stripMarkdownPreview } from "@/lib/trajectoryHydrator"
import { formatTokens } from "@/lib/utils"
import type {
  AgentMode,
  ChatToolCall,
  ChatTurn,
  NavPage,
  QuotedSnippet,
  RightDockTab,
  SideQuestionTurn,
  WorkbenchTab,
} from "@/types"

const DEFAULT_VISIBLE_TURNS = 12

function formatToolMarkdownLine(tool: ChatToolCall): string {
  const statusText = tool.status === "error" ? "失败" : tool.status === "running" ? "执行中" : "完成"
  const durText = tool.durationMs > 0 ? ` · ${tool.durationMs}ms` : ""
  const targetText = tool.target ? ` \`${tool.target}\`` : ""
  const summaryText = tool.summary ? ` — ${tool.summary}` : ""
  return `- **${tool.verb}**${targetText} (${statusText}${durText})${summaryText}`
}

export interface UseConversationUtilsParams {
  client: DesktopDaemonClient
  t: TFunction
  connected: boolean
  turns: ChatTurn[]
  activeSessionId: string | null
  activeWorkspacePath: string | null
  workspaceName: string
  model: string
  mode: AgentMode
  composerInputRef: MutableRefObject<string>
  streamingStore: StreamingDeltaStore
  composerRef: MutableRefObject<InlineTokenComposerHandle | null>
  setComposerText: (nextText: string, caretPos?: "start" | "end") => void
  setNavPage: Dispatch<SetStateAction<NavPage>>
  setWorkbenchTab: Dispatch<SetStateAction<WorkbenchTab>>
  setRightDockOpen: Dispatch<SetStateAction<boolean>>
  setRightDockTab: Dispatch<SetStateAction<RightDockTab>>
  showToast: (msg: string) => void
}

export function useConversationUtils(p: UseConversationUtilsParams) {
  const {
    client, t, connected, turns, activeSessionId, activeWorkspacePath, workspaceName,
    model, mode, composerInputRef, streamingStore, composerRef, setComposerText,
    setNavPage, setWorkbenchTab, setRightDockOpen, setRightDockTab, showToast,
  } = p

  const chatScrollRef = useRef<HTMLDivElement | null>(null)
  const chatBottomRef = useRef<HTMLDivElement | null>(null)
  const isNearBottomRef = useRef(true)
  const prevScrollHeightRef = useRef<number | null>(null)
  const loadingOlderTimerRef = useRef<number | null>(null)
  const minimapRafRef = useRef<number | null>(null)

  const [visibleTurnsWindow, setVisibleTurnsWindow] = useState(DEFAULT_VISIBLE_TURNS)
  const [loadingOlderHistory, setLoadingOlderHistory] = useState(false)
  const [showScrollDown, setShowScrollDown] = useState(false)
  const [activeMinimapTurnId, setActiveMinimapTurnId] = useState<string | null>(null)
  const [copiedTurnId, setCopiedTurnId] = useState<string | null>(null)
  const [expandedCompactIds, setExpandedCompactIds] = useState<Record<string, boolean>>({})
  const [openTurnUsageId, setOpenTurnUsageId] = useState<string | null>(null)
  const [turnFeedback, setTurnFeedback] = useState<Record<string, "up" | "down">>(() => {
    try {
      const raw = localStorage.getItem("ai4j-desktop-turn-feedback")
      if (!raw) return {}
      const parsed = JSON.parse(raw) as Record<string, unknown>
      const out: Record<string, "up" | "down"> = {}
      for (const [k, v] of Object.entries(parsed)) {
        if (v === "up" || v === "down") out[k] = v
      }
      return out
    } catch {
      return {}
    }
  })

  const [desktopNotificationsEnabled, setDesktopNotificationsEnabled] = useState<boolean>(() => {
    try {
      return localStorage.getItem("ai4j-studio-desktop-notifications") !== "false"
    } catch {
      return true
    }
  })
  const desktopNotificationsRef = useRef(desktopNotificationsEnabled)
  desktopNotificationsRef.current = desktopNotificationsEnabled

  const [sideQuestionQuote, setSideQuestionQuote] = useState<QuotedSnippet | null>(null)
  const [sideQuestionTurns, setSideQuestionTurns] = useState<SideQuestionTurn[]>([])
  const [sideQuestionFocusSignal, setSideQuestionFocusSignal] = useState(0)

  useEffect(() => {
    setVisibleTurnsWindow(DEFAULT_VISIBLE_TURNS)
    setLoadingOlderHistory(false)
    prevScrollHeightRef.current = null
    isNearBottomRef.current = true
    setShowScrollDown(false)
    if (loadingOlderTimerRef.current !== null) {
      window.clearTimeout(loadingOlderTimerRef.current)
      loadingOlderTimerRef.current = null
    }
  }, [activeSessionId])

  useLayoutEffect(() => {
    const prevHeight = prevScrollHeightRef.current
    const el = chatScrollRef.current
    if (prevHeight !== null && el) {
      const delta = el.scrollHeight - prevHeight
      if (delta > 0) el.scrollTop += delta
      prevScrollHeightRef.current = null
    }
  }, [visibleTurnsWindow])

  useEffect(() => {
    if (!openTurnUsageId) return
    const onMouseDown = (e: MouseEvent) => {
      if (!(e.target as HTMLElement | null)?.closest("[data-turn-usage-popover]")) setOpenTurnUsageId(null)
    }
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") setOpenTurnUsageId(null)
    }
    window.addEventListener("mousedown", onMouseDown)
    window.addEventListener("keydown", onKeyDown)
    return () => {
      window.removeEventListener("mousedown", onMouseDown)
      window.removeEventListener("keydown", onKeyDown)
    }
  }, [openTurnUsageId])

  const sendDesktopNotification = useCallback((title: string, body: string) => {
    if (!desktopNotificationsRef.current || typeof window === "undefined" || typeof document === "undefined") return
    if (!document.hidden || !("Notification" in window) || Notification.permission !== "granted") return
    try {
      const notif = new Notification(title, { body: body.slice(0, 180), icon: "/logo.svg" })
      notif.onclick = () => { window.focus(); notif.close() }
    } catch { /* ignore restricted notification environments */ }
  }, [])

  const maybeRequestNotificationPermission = useCallback(() => {
    if (!desktopNotificationsRef.current || typeof window === "undefined" || !("Notification" in window) || Notification.permission !== "default") return
    try {
      if (localStorage.getItem("ai4j-studio-notif-asked") === "1") return
      localStorage.setItem("ai4j-studio-notif-asked", "1")
      void Notification.requestPermission().catch(() => {})
    } catch { /* ignore storage/permission errors */ }
  }, [])

  const handleToggleDesktopNotifications = useCallback(
    (next: boolean) => {
      setDesktopNotificationsEnabled(next)
      try { localStorage.setItem("ai4j-studio-desktop-notifications", next ? "true" : "false") } catch { /* ignore */ }
      if (next && typeof window !== "undefined" && "Notification" in window) {
        if (Notification.permission === "default") {
          void Notification.requestPermission().then((perm) => {
            if (perm === "granted") showToast(t("appWave3.notifEnabled"))
            else if (perm === "denied") showToast(t("appWave3.notifDenied"))
          }).catch(() => {})
        } else if (Notification.permission === "denied") {
          showToast(t("appWave3.notifBlocked"))
        }
      }
    },
    [showToast, t],
  )

  const { minimapTurnPairs, minimapCompactBoundaries } = useMemo<{
    minimapTurnPairs: MinimapTurnPair[]
    minimapCompactBoundaries: MinimapCompactBoundary[]
  }>(() => {
    const pairs: MinimapTurnPair[] = []
    const boundaries: MinimapCompactBoundary[] = []
    let segmentStartPairIndex = 0
    for (let i = 0; i < turns.length; i++) {
      const turn = turns[i]
      if (turn.role === "compact") {
        if (pairs.length > segmentStartPairIndex) {
          boundaries.push({ afterPairIndex: pairs.length - 1, label: `已压缩 · ${pairs.length - segmentStartPairIndex} 轮` })
          segmentStartPairIndex = pairs.length
        }
        continue
      }
      if (turn.role !== "user") continue
      const { cleanText } = splitContextInjections(turn.text)
      const userText = (cleanText || turn.text || "").trim()
      const attachmentCount = turn.attachments?.length ?? 0
      const nextTurn = turns[i + 1]?.role === "assistant" ? turns[i + 1] : null
      let assistantRaw = ""
      let toolCount = 0
      let steerCount = 0
      let hasError = false
      const subMessages: MinimapTurnPair["subMessages"] = [
        { id: turn.id, text: userText + (attachmentCount > 0 ? ` (${attachmentCount} 附件)` : ""), timestamp: turn.timestamp, kind: "user" },
      ]
      if (nextTurn) {
        if (nextTurn.timeline && nextTurn.timeline.length > 0) {
          for (const item of nextTurn.timeline) {
            if (item.kind === "tool") {
              toolCount += 1
              if (item.tool.status === "error") hasError = true
            } else if (item.kind === "steer") {
              steerCount += 1
              subMessages.push({ id: item.id, anchorId: item.id, text: item.text, timestamp: item.timestamp || nextTurn.timestamp, kind: "steer" })
            } else if (item.kind === "text" && item.text.trim()) {
              assistantRaw = item.text.trim()
            }
          }
        } else {
          toolCount = nextTurn.tools?.length ?? 0
          if (nextTurn.tools?.some((item) => item.status === "error")) hasError = true
        }
        if (!assistantRaw && nextTurn.text) assistantRaw = nextTurn.text.trim()
        if (nextTurn.error) hasError = true
      }
      pairs.push({
        id: turn.id,
        index: pairs.length,
        userText,
        assistantPreview: assistantRaw ? stripMarkdownPreview(assistantRaw) : "",
        timestamp: turn.timestamp,
        attachmentCount,
        toolCount,
        steerCount,
        subMessages: steerCount > 0 ? subMessages : undefined,
        hasError,
      })
    }
    return { minimapTurnPairs: pairs, minimapCompactBoundaries: boundaries }
  }, [turns])

  const syncActiveMinimapTurn = useCallback(() => {
    const container = chatScrollRef.current
    if (!container) return
    const anchors = container.querySelectorAll<HTMLElement>("[data-turn-anchor]")
    if (anchors.length === 0) return
    const containerTop = container.getBoundingClientRect().top
    const measured = Array.from(anchors)
      .map((el) => ({ id: el.getAttribute("data-turn-anchor") || "", topRelativeToContainer: el.getBoundingClientRect().top - containerTop }))
      .filter((a) => Boolean(a.id))
    const bestId = resolveActiveMinimapTurnId({
      scrollTop: container.scrollTop,
      clientHeight: container.clientHeight,
      scrollHeight: container.scrollHeight,
      anchors: measured,
    })
    if (bestId) setActiveMinimapTurnId((prev) => (prev === bestId ? prev : bestId))
  }, [])

  const scheduleMinimapSync = useCallback(() => {
    if (minimapRafRef.current !== null) return
    minimapRafRef.current = window.requestAnimationFrame(() => {
      minimapRafRef.current = null
      syncActiveMinimapTurn()
    })
  }, [syncActiveMinimapTurn])

  useEffect(() => {
    if (minimapTurnPairs.length === 0) {
      setActiveMinimapTurnId(null)
      return
    }
    setActiveMinimapTurnId((prev) =>
      prev && minimapTurnPairs.some((pair) => pair.id === prev) ? prev : minimapTurnPairs[minimapTurnPairs.length - 1].id,
    )
    scheduleMinimapSync()
  }, [minimapTurnPairs, scheduleMinimapSync])

  useEffect(() => () => {
    if (minimapRafRef.current !== null) {
      window.cancelAnimationFrame(minimapRafRef.current)
      minimapRafRef.current = null
    }
  }, [])

  const handleJumpToTurn = useCallback(
    (turnId: string, _pairIndex: number, anchorId?: string) => {
      const fullIdx = turns.findIndex((item) => item.id === turnId)
      if (fullIdx < 0) return
      const neededWindow = turns.length - fullIdx
      const needsExpand = neededWindow > visibleTurnsWindow
      if (needsExpand) {
        prevScrollHeightRef.current = null
        setVisibleTurnsWindow(neededWindow)
      }
      isNearBottomRef.current = false
      setActiveMinimapTurnId(turnId)
      const scrollToAnchor = () => {
        const container = chatScrollRef.current
        if (!container) return
        const esc = (v: string) => (typeof CSS !== "undefined" && typeof CSS.escape === "function" ? CSS.escape(v) : v.replace(/"/g, '\\"'))
        const target =
          (anchorId ? container.querySelector<HTMLElement>(`[data-steer-anchor="${esc(anchorId)}"]`) : null) ??
          container.querySelector<HTMLElement>(`[data-turn-anchor="${esc(turnId)}"]`)
        target?.scrollIntoView({ behavior: "smooth", block: "start" })
      }
      window.requestAnimationFrame(() => {
        if (needsExpand) window.requestAnimationFrame(scrollToAnchor)
        else scrollToAnchor()
      })
    },
    [turns, visibleTurnsWindow],
  )

  const handleLoadOlderHistory = useCallback((scrollHeight: number) => {
    setLoadingOlderHistory(true)
    prevScrollHeightRef.current = scrollHeight
    if (loadingOlderTimerRef.current !== null) window.clearTimeout(loadingOlderTimerRef.current)
    loadingOlderTimerRef.current = window.setTimeout(() => {
      setVisibleTurnsWindow((w) => w + 16)
      setLoadingOlderHistory(false)
      loadingOlderTimerRef.current = null
    }, 180)
  }, [])

  const exportConversationMarkdown = useCallback(async () => {
    if (turns.length === 0) {
      showToast(t("appWave3.exportEmpty"))
      return
    }
    const now = new Date()
    const pad = (n: number) => String(n).padStart(2, "0")
    const dateStr = `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`
    const timeStr = `${dateStr} ${pad(now.getHours())}:${pad(now.getMinutes())}`
    const safeName = (workspaceName || "conversation").replace(/[^a-zA-Z0-9\u4e00-\u9fa5_-]+/g, "-").replace(/^-+|-+$/g, "") || "conversation"
    const triggerDownload = (content: string, filename: string) => {
      const url = URL.createObjectURL(new Blob([content], { type: "text/markdown;charset=utf-8" }))
      const a = document.createElement("a")
      a.href = url
      a.download = filename
      document.body.appendChild(a)
      a.click()
      a.remove()
      URL.revokeObjectURL(url)
      showToast(t("appWave3.exportedFile", { file: filename }))
    }

    if (connected) {
      try {
        const res = await client.exportSessionMarkdown(false)
        if (res?.markdown?.trim()) {
          triggerDownload(res.markdown, res.filename?.trim() || `${safeName}-${dateStr}.md`)
          return
        }
      } catch {
        // Fallback to client-side Markdown generation
      }
    }

    const lines: string[] = [
      `# ${workspaceName} 对话记录`,
      "",
      `- 导出时间：${timeStr}`,
      `- 模型：\`${model}\``,
      `- 模式：${modeDisplay(mode).label}`,
      ...(activeSessionId ? [`- 会话 ID：\`${activeSessionId}\``] : []),
      "",
      "---",
      "",
    ]

    for (const rawTurn of turns) {
      const turn =
        rawTurn.role === "assistant" && rawTurn.streaming
          ? mergeTurnWithStreamingOverlay(rawTurn, streamingStore.getTurnOverlay(rawTurn.id))
          : rawTurn
      const ts = turn.timestamp ? ` (${turn.timestamp})` : ""
      if (turn.role === "compact") {
        const cp = turn.compact
        lines.push(`## 上下文压缩检查点${ts}`, "", `> Token 变化：${cp ? formatTokens(cp.beforeTokens) : "?"} → ${cp ? formatTokens(cp.afterTokens) : "?"} tok${cp?.strategy ? ` · 策略：${cp.strategy}` : ""}`, "")
        if (cp?.summary || turn.text) lines.push(cp?.summary || turn.text, "")
      } else if (turn.role === "user") {
        const { cleanText } = splitContextInjections(turn.text)
        lines.push(`## 用户${ts}`, "", cleanText || turn.text || "", "")
      } else {
        lines.push(`## 助手${ts}`, "")
        if (turn.timeline?.length) {
          for (const item of turn.timeline) {
            if (item.kind === "thinking" && item.text) lines.push("<details>", "<summary>思考过程</summary>", "", item.text, "", "</details>", "")
            else if (item.kind === "tool") lines.push(formatToolMarkdownLine(item.tool), "")
            else if (item.kind === "steer" && item.text) lines.push(`> **中途插话**：${item.text}`, "")
            else if (item.kind === "text" && item.text) lines.push(item.text, "")
          }
        } else {
          if (turn.thinking) lines.push("<details>", "<summary>思考过程</summary>", "", turn.thinking, "", "</details>", "")
          if (turn.tools?.length) lines.push("### 工具调用摘要", "", ...turn.tools.map(formatToolMarkdownLine), "")
          if (turn.text) lines.push(turn.text, "")
        }
        if (turn.error) lines.push(`> 错误：${turn.error}`, "")
      }
      lines.push("---", "")
    }
    triggerDownload(lines.join("\n"), `${safeName}-${dateStr}.md`)
  }, [activeSessionId, client, connected, mode, model, showToast, streamingStore, t, turns, workspaceName])

  const handleCopyTurnText = useCallback(
    (turnId: string, text: string, msg: string) => {
      if (!text) return
      void navigator.clipboard?.writeText(text)
      setCopiedTurnId(turnId)
      showToast(msg)
      window.setTimeout(() => setCopiedTurnId((cur) => (cur === turnId ? null : cur)), 1500)
    },
    [showToast],
  )

  const handleToggleTurnFeedback = useCallback(
    (turnId: string, nextVal: "up" | "down") => {
      const key = `${activeSessionId || "local"}:${turnId}`
      setTurnFeedback((prev) => {
        const next = { ...prev }
        if (next[key] === nextVal) delete next[key]
        else {
          next[key] = nextVal
          showToast(nextVal === "up" ? t("appWave3.feedbackUp") : t("appWave3.feedbackDown"))
        }
        try {
          localStorage.setItem("ai4j-desktop-turn-feedback", JSON.stringify(next))
        } catch {
          // ignore quota errors
        }
        return next
      })
    },
    [activeSessionId, showToast, t],
  )

  const handleToggleCompactTurn = useCallback((turnId: string) => {
    setExpandedCompactIds((prev) => ({ ...prev, [turnId]: !prev[turnId] }))
  }, [])

  const handleToggleTurnUsage = useCallback((turnId: string) => {
    setOpenTurnUsageId((cur) => (cur === turnId ? null : turnId))
  }, [])

  const sideQuestionStorageKey = useMemo(
    () => `ai4j:sideq:${activeWorkspacePath || "default"}:${activeSessionId || "draft"}`,
    [activeSessionId, activeWorkspacePath],
  )

  useEffect(() => {
    try {
      const raw = window.sessionStorage.getItem(sideQuestionStorageKey)
      if (!raw) {
        setSideQuestionTurns([])
        return
      }
      const parsed = JSON.parse(raw) as SideQuestionTurn[]
      if (Array.isArray(parsed)) setSideQuestionTurns(parsed.map((item) => ({ ...item, streaming: false })))
    } catch {
      setSideQuestionTurns([])
    }
  }, [sideQuestionStorageKey])

  useEffect(() => {
    try {
      const serializable = sideQuestionTurns.filter((item) => !item.streaming)
      if (serializable.length === 0) window.sessionStorage.removeItem(sideQuestionStorageKey)
      else window.sessionStorage.setItem(sideQuestionStorageKey, JSON.stringify(serializable.slice(-40)))
    } catch {
      // ignore quota errors
    }
  }, [sideQuestionStorageKey, sideQuestionTurns])

  const mainContextExcerpt = useMemo(() => {
    const recent = turns.filter((item) => (item.role === "user" || item.role === "assistant") && item.text.trim().length > 0).slice(-6)
    return recent
      .map((item) => {
        const body = item.text.trim()
        return `[${item.role === "user" ? "User" : "Assistant"}]\n${body.length > 700 ? `${body.slice(0, 700)}…` : body}`
      })
      .join("\n\n")
  }, [turns])

  const handleOpenSideQuestion = useCallback(
    (rawText?: string) => {
      const text = rawText?.trim()
      if (text) setSideQuestionQuote({ id: `sq-q-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`, text })
      setNavPage("workbench")
      setRightDockOpen(true)
      setRightDockTab("side-question")
      setSideQuestionFocusSignal((n) => n + 1)
    },
    [setNavPage, setRightDockOpen, setRightDockTab],
  )

  const handlePromoteSideQuestionToMain = useCallback(
    (answerText: string) => {
      const cleaned = answerText.trim()
      if (!cleaned) return
      setNavPage("workbench")
      setWorkbenchTab("chat")
      const cur = composerRef.current?.getSnapshot().inlineText ?? composerInputRef.current
      setComposerText(cur.trim() ? `${cur.trim()}\n\n${cleaned}` : cleaned, "end")
      showToast(t("appWave3.sentToMainComposer"))
    },
    [composerInputRef, composerRef, setComposerText, setNavPage, setWorkbenchTab, showToast, t],
  )

  return {
    chatScrollRef, chatBottomRef, isNearBottomRef, visibleTurnsWindow, loadingOlderHistory,
    showScrollDown, setShowScrollDown, minimapTurnPairs, minimapCompactBoundaries,
    activeMinimapTurnId, setActiveMinimapTurnId, scheduleMinimapSync, handleJumpToTurn,
    handleLoadOlderHistory, exportConversationMarkdown, copiedTurnId, handleCopyTurnText,
    turnFeedback, handleToggleTurnFeedback, expandedCompactIds, setExpandedCompactIds,
    handleToggleCompactTurn, openTurnUsageId, handleToggleTurnUsage,
    desktopNotificationsEnabled, sendDesktopNotification, maybeRequestNotificationPermission,
    handleToggleDesktopNotifications, sideQuestionQuote, setSideQuestionQuote,
    sideQuestionTurns, setSideQuestionTurns, sideQuestionFocusSignal, setSideQuestionFocusSignal,
    mainContextExcerpt, handleOpenSideQuestion, handlePromoteSideQuestionToMain,
  }
}

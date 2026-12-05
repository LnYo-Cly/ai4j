import type { TFunction } from "i18next"
import {
  Brain,
  Check,
  ChevronDown,
  ChevronRight,
  Clock,
  Copy,
  GitBranch,
  Layers,
  MessageSquare,
  Search,
  Sparkles,
  Wrench,
  X,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { splitContextInjections } from "@/components/ai/AgentBlocks"
import { Badge } from "@/components/ui/badge"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { cn, formatDuration, formatTokens } from "@/lib/utils"
import type { TrajectoryEntry } from "@/types"

export interface TrajectoryViewProps {
  entries: TrajectoryEntry[]
  onOpenToolTurn?: (entry: TrajectoryEntry) => void
}

type InspectorTab = "overview" | "preview" | "raw" | "source"
type KindFilter = "all" | "user" | "context" | "thinking" | "assistant" | "tool" | "subcall"

function kindMeta(entry: TrajectoryEntry, t: TFunction) {
  switch (entry.kind) {
    case "user":
      return {
        label: t("trajectoryView.kinds.user"),
        badge: "blue" as const,
        lane: 0,
        barClass: "bg-blue-400 dark:bg-blue-500",
        icon: null as "brain" | "reply" | null,
      }
    case "context":
      return {
        label: t("trajectoryView.kinds.context"),
        badge: "emerald" as const,
        lane: 1,
        barClass: "bg-emerald-500 dark:bg-emerald-400",
        icon: null as "brain" | "reply" | null,
      }
    case "compact":
      return {
        label: entry.badge || t("trajectoryView.kinds.compact"),
        badge: "teal" as const,
        lane: 1,
        barClass: "bg-teal-500 dark:bg-teal-400",
        icon: null as "brain" | "reply" | null,
      }
    case "thinking":
      return {
        label: t("trajectoryView.kinds.thinking"),
        badge: "sky" as const,
        lane: 2,
        barClass: "bg-sky-500 dark:bg-cyan-400",
        icon: "brain" as const,
      }
    case "assistant":
      return {
        label: t("trajectoryView.kinds.assistant"),
        badge: "violet" as const,
        lane: 3,
        barClass: "bg-violet-500 dark:bg-violet-400",
        icon: "reply" as const,
      }
    case "tool":
      return {
        label: t("trajectoryView.kinds.tool"),
        badge: "amber" as const,
        lane: 4,
        barClass: "bg-amber-400 dark:bg-amber-500",
        icon: null as "brain" | "reply" | null,
      }
    case "subcall": {
      const cat = entry.agentCategory || "subagent"
      const label =
        cat === "team"
          ? t("trajectoryView.kinds.team")
          : cat === "worker"
            ? t("trajectoryView.kinds.worker")
            : t("trajectoryView.kinds.subagent")
      const badge =
        cat === "team"
          ? ("blue" as const)
          : cat === "worker"
            ? ("emerald" as const)
            : ("violet" as const)
      const barClass =
        cat === "team"
          ? "bg-sky-500"
          : cat === "worker"
            ? "bg-emerald-600"
            : "bg-fuchsia-500"
      return {
        label,
        badge,
        lane: 4,
        barClass,
        icon: null as "brain" | "reply" | null,
      }
    }
    default:
      return {
        label: t("trajectoryView.kinds.error"),
        badge: "rose" as const,
        lane: 4,
        barClass: "bg-rose-500",
        icon: null as "brain" | "reply" | null,
      }
  }
}

function clipSingleLine(text: string, maxLen = 120): string {
  const clean = text.replace(/\s+/g, " ").trim()
  if (clean.length <= maxLen) return clean
  return `${clean.slice(0, maxLen - 1)}…`
}

function normalizeTrajectoryEntries(
  entries: TrajectoryEntry[],
  toolCallOnlyLabels: string[],
): TrajectoryEntry[] {
  const out: TrajectoryEntry[] = []
  for (const e of entries) {
    if (e.kind !== "assistant") {
      out.push(e)
      continue
    }

    const blocks = Array.isArray(e.blocks) ? e.blocks : []
    const reasoningBlocks = blocks.filter(
      (b) => String(b.type || "").toUpperCase() === "REASONING" && typeof b.text === "string" && b.text.trim(),
    )
    const textBlocks = blocks.filter(
      (b) => String(b.type || "").toUpperCase() === "TEXT" && typeof b.text === "string" && b.text.trim(),
    )
    const rawObj =
      e.rawContent && typeof e.rawContent === "object"
        ? (e.rawContent as Record<string, unknown>)
        : null
    const rawThinking = rawObj && typeof rawObj.thinking === "string" ? rawObj.thinking.trim() : ""
    const rawOutput =
      typeof e.rawContent === "string"
        ? e.rawContent.trim()
        : rawObj && typeof rawObj.output === "string"
          ? rawObj.output.trim()
          : ""

    const thinkingText = (
      reasoningBlocks.map((b) => b.text!.trim()).join("\n\n") ||
      rawThinking ||
      (e.thinkingPreview || "").trim()
    ).trim()

    let replyText = (
      textBlocks.map((b) => b.text!).join("\n\n") ||
      rawOutput
    ).trim()

    if (!replyText && !e.toolCallOnly && blocks.length === 0) {
      const candidate = (e.preview || "").trim()
      if (candidate && !toolCallOnlyLabels.includes(candidate) && candidate !== thinkingText) {
        replyText = candidate
      }
    }

    const hasThinking = Boolean(thinkingText)
    const hasReply = Boolean(replyText) && !e.toolCallOnly

    if (hasThinking && hasReply) {
      out.push({
        ...e,
        id: `${e.id}:thinking`,
        kind: "thinking",
        role: "THINKING",
        toolCallOnly: false,
        summary: clipSingleLine(thinkingText),
        preview: thinkingText,
        thinkingPreview: thinkingText,
        blocks: reasoningBlocks.length > 0 ? reasoningBlocks : [{ type: "REASONING", text: thinkingText }],
      })
      const replyBlocks = blocks.filter((b) => String(b.type || "").toUpperCase() !== "REASONING")
      out.push({
        ...e,
        id: `${e.id}:reply`,
        kind: "assistant",
        thinkingPreview: undefined,
        summary: clipSingleLine(replyText) || e.summary,
        preview: replyText,
        blocks: replyBlocks.length > 0 ? replyBlocks : [{ type: "TEXT", text: replyText }],
      })
    } else if (hasThinking && !hasReply) {
      out.push({
        ...e,
        kind: "thinking",
        role: "THINKING",
        toolCallOnly: false,
        summary: clipSingleLine(thinkingText) || e.summary,
        preview: thinkingText,
        thinkingPreview: thinkingText,
        blocks: reasoningBlocks.length > 0 ? reasoningBlocks : [{ type: "REASONING", text: thinkingText }],
      })
    } else {
      out.push(e)
    }
  }
  return out
}

function extractCompactOverview(entry: TrajectoryEntry) {
  if (entry.kind !== "compact") return null
  const meta =
    entry.sourceMeta && typeof entry.sourceMeta === "object"
      ? entry.sourceMeta
      : entry.rawContent && typeof entry.rawContent === "object"
        ? (entry.rawContent as Record<string, unknown>)
        : {}
  const num = (v: unknown): number | undefined => {
    const n = Number(v)
    return Number.isFinite(n) && n >= 0 ? n : undefined
  }
  const beforeTokens = num(meta.beforeTokens ?? meta.estimatedTokensBefore) ?? 0
  const afterTokens = num(meta.afterTokens ?? meta.estimatedTokensAfter) ?? 0
  const beforeItemCount = num(meta.beforeItemCount ?? meta.itemsBefore)
  const afterItemCount = num(meta.afterItemCount ?? meta.itemsAfter)
  const strategy = typeof meta.strategy === "string" && meta.strategy.trim() ? meta.strategy.trim() : undefined
  const fallbackSummary =
    typeof meta.fallbackSummary === "boolean"
      ? meta.fallbackSummary
      : typeof meta.fallback === "boolean"
        ? meta.fallback
        : undefined
  const automatic = typeof meta.automatic === "boolean" ? meta.automatic : undefined
  const forkedPrefix = typeof meta.forkedPrefix === "boolean" ? meta.forkedPrefix : undefined
  const savedPct =
    beforeTokens > 0 ? Math.max(0, Math.round((1 - afterTokens / beforeTokens) * 100)) : 0
  return {
    beforeTokens,
    afterTokens,
    beforeItemCount,
    afterItemCount,
    strategy,
    fallbackSummary,
    automatic,
    forkedPrefix,
    savedPct,
  }
}

function statusLabel(status: string | undefined, t: TFunction): string {
  switch (status) {
    case "running":
      return t("trajectoryView.status.running")
    case "failed":
    case "error":
      return t("trajectoryView.status.failed")
    case "aborted":
      return t("trajectoryView.status.aborted")
    default:
      return t("trajectoryView.status.completed")
  }
}

function formatTimestampMs(ms?: number): string {
  if (!ms || ms <= 0) return "-"
  const d = new Date(ms)
  const pad = (n: number, len = 2) => String(n).padStart(len, "0")
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`
}

function formatSec(ms: number | undefined, t: TFunction): string {
  if (ms === undefined || ms === null || ms < 0) return "-"
  if (ms < 1000) return t("trajectoryView.durationMs", { value: Math.round(ms) })
  const sec = ms / 1000
  return t("trajectoryView.durationSec", { value: sec >= 10 ? sec.toFixed(1) : sec.toFixed(2) })
}

function cleanUserSummary(entry: TrajectoryEntry): string {
  const candidates = [
    Array.isArray(entry.blocks)
      ? entry.blocks
          .filter((b) => String(b.type || "").toUpperCase() === "TEXT" && typeof b.text === "string")
          .map((b) => b.text!)
          .join(" ")
      : "",
    entry.preview || "",
    entry.summary || "",
  ]
  for (const raw of candidates) {
    if (!raw) continue
    const cleaned = splitContextInjections(raw).cleanText.replace(/\s+/g, " ").trim()
    if (cleaned) return cleaned
  }
  return (entry.summary || entry.source || "").trim()
}

const LANE_DEFS = [
  { id: 0, labelKey: "trajectoryView.lanes.input" },
  { id: 1, labelKey: "trajectoryView.lanes.context" },
  { id: 2, labelKey: "trajectoryView.lanes.thinking" },
  { id: 3, labelKey: "trajectoryView.lanes.reply" },
  { id: 4, labelKey: "trajectoryView.lanes.tool" },
] as const

export function TrajectoryView({ entries }: TrajectoryViewProps) {
  const { t } = useTranslation()
  const [kindFilter, setKindFilter] = useState<KindFilter>("all")
  const [showDuration, setShowDuration] = useState(true)
  const [showTurns, setShowTurns] = useState(true)
  const [showCallsOnly, setShowCallsOnly] = useState(false)
  const [thinkingOpen, setThinkingOpen] = useState(true)
  const [query, setQuery] = useState("")
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [inspectorTab, setInspectorTab] = useState<InspectorTab>("overview")
  const [inspectorOpen, setInspectorOpen] = useState(true)
  const inspectorPane = useResizablePane("ai4j:pane:trajectory-inspector", 372, 280, 680)
  const [copiedJsonTab, setCopiedJsonTab] = useState<"raw" | "source" | null>(null)
  const rowRefs = useRef<Record<string, HTMLButtonElement | null>>({})

  const lanes = useMemo(
    () => LANE_DEFS.map((l) => ({ id: l.id, label: t(l.labelKey) })),
    [t],
  )

  const toolCallOnlyLabels = useMemo(
    () => [
      t("trajectoryView.toolCallOnly"),
      t("trajectoryView.toolCallOnly", { lng: "zh-CN" }),
      t("trajectoryView.toolCallOnly", { lng: "en" }),
    ],
    [t],
  )

  const normalizedEntries = useMemo(
    () => normalizeTrajectoryEntries(entries, toolCallOnlyLabels),
    [entries, toolCallOnlyLabels],
  )

  const subcallCount = useMemo(
    () => normalizedEntries.filter((e) => e.kind === "subcall" || e.isSubcall).length,
    [normalizedEntries],
  )

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase()
    return normalizedEntries.filter((e) => {
      if (
        showCallsOnly &&
        e.kind !== "tool" &&
        e.kind !== "subcall" &&
        e.kind !== "assistant" &&
        e.kind !== "thinking"
      ) {
        return false
      }
      if (kindFilter !== "all") {
        if (kindFilter === "context") {
          if (e.kind !== "context" && e.kind !== "compact") return false
        } else if (kindFilter === "subcall") {
          if (e.kind !== "subcall" && !e.isSubcall) return false
        } else if (e.kind !== kindFilter) {
          return false
        }
      }
      if (!q) return true
      return (
        (e.summary || "").toLowerCase().includes(q) ||
        (e.source || "").toLowerCase().includes(q) ||
        (e.toolName || "").toLowerCase().includes(q) ||
        (e.label || "").toLowerCase().includes(q) ||
        (e.preview || "").toLowerCase().includes(q) ||
        (e.requestNumber ? `#${e.requestNumber}`.includes(q) : false)
      )
    })
  }, [normalizedEntries, kindFilter, query, showCallsOnly])

  const selectedEntry = useMemo(() => {
    if (selectedId) {
      const hit = normalizedEntries.find((e) => e.id === selectedId)
      if (hit) return hit
    }
    return filtered[filtered.length - 1] ?? normalizedEntries[normalizedEntries.length - 1] ?? null
  }, [normalizedEntries, filtered, selectedId])

  useEffect(() => {
    if (!selectedId && normalizedEntries.length > 0) {
      setSelectedId(normalizedEntries[normalizedEntries.length - 1].id)
    }
  }, [normalizedEntries, selectedId])

  // Keyboard navigation across filtered timeline entries (ArrowUp / ArrowDown)
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key !== "ArrowUp" && e.key !== "ArrowDown") return
      if (e.metaKey || e.ctrlKey || e.altKey || e.shiftKey) return
      const target = e.target as HTMLElement | null
      if (
        target &&
        (target.tagName === "INPUT" ||
          target.tagName === "TEXTAREA" ||
          target.tagName === "SELECT" ||
          target.isContentEditable)
      ) {
        return
      }
      if (filtered.length === 0) return
      e.preventDefault()
      const currentIdx = selectedEntry
        ? filtered.findIndex((item) => item.id === selectedEntry.id)
        : -1
      const nextIdx =
        e.key === "ArrowDown"
          ? currentIdx < 0
            ? 0
            : Math.min(filtered.length - 1, currentIdx + 1)
          : currentIdx < 0
            ? filtered.length - 1
            : Math.max(0, currentIdx - 1)
      const nextEntry = filtered[nextIdx]
      if (nextEntry) {
        setSelectedId(nextEntry.id)
        setInspectorOpen(true)
        rowRefs.current[nextEntry.id]?.scrollIntoView({ block: "nearest" })
      }
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [filtered, selectedEntry])

  const copyJsonPayload = (tab: "raw" | "source", payload: unknown) => {
    const text = JSON.stringify(payload, null, 2)
    void navigator.clipboard?.writeText(text)
    setCopiedJsonTab(tab)
    window.setTimeout(() => {
      setCopiedJsonTab((cur) => (cur === tab ? null : cur))
    }, 1500)
  }

  const selectFromMinimap = (entry: TrajectoryEntry) => {
    setSelectedId(entry.id)
    setInspectorOpen(true)
    rowRefs.current[entry.id]?.scrollIntoView({ behavior: "smooth", block: "center" })
  }

  const selectedThinking = useMemo(() => {
    if (!selectedEntry) return ""
    if (selectedEntry.thinkingPreview) return selectedEntry.thinkingPreview
    const rb = selectedEntry.blocks?.find((b) => b.type === "REASONING")
    return rb?.text || ""
  }, [selectedEntry])

  const selectedSourceJson = useMemo(() => {
    if (!selectedEntry) return {}
    if (selectedEntry.sourceMeta && Object.keys(selectedEntry.sourceMeta).length > 0) {
      return selectedEntry.sourceMeta
    }
    return {
      kind: selectedEntry.source || selectedEntry.kind,
      turnNumber: selectedEntry.turnNumber,
      stepNumber: selectedEntry.stepNumber,
      ...(selectedEntry.requestNumber ? { requestNumber: selectedEntry.requestNumber } : {}),
      ...(selectedEntry.compactionId ? { compactionId: selectedEntry.compactionId } : {}),
      ...(selectedEntry.agentCategory ? { agentCategory: selectedEntry.agentCategory } : {}),
      ...(selectedEntry.runtimeType ? { runtimeType: selectedEntry.runtimeType } : {}),
    }
  }, [selectedEntry])

  return (
    <div className="flex min-h-0 flex-1 flex-col bg-white dark:bg-[#0C0C0E]">
      {/* DeepSeek Harness Quiet Single-Row Toolbar: Duration  Turns  Calls  Subcalls  |  Search */}
      <div className="flex items-center justify-between gap-2 border-b border-zinc-200/70 px-5 py-2 dark:border-zinc-800/80">
        <div className="flex items-center gap-3">
          <button
            type="button"
            onClick={() => setShowDuration((v) => !v)}
            className={cn(
              "inline-flex items-center gap-1 text-[12px] transition-colors cursor-pointer",
              showDuration
                ? "font-medium text-zinc-900 dark:text-zinc-100"
                : "text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-300",
            )}
            title={t("trajectoryView.toolbar.durationTitle")}
          >
            <Clock className="h-3.5 w-3.5" />
            <span>{t("trajectoryView.toolbar.duration")}</span>
          </button>
          <button
            type="button"
            onClick={() => setShowTurns((v) => !v)}
            className={cn(
              "inline-flex items-center gap-1 text-[12px] transition-colors cursor-pointer",
              showTurns
                ? "font-medium text-zinc-900 dark:text-zinc-100"
                : "text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-300",
            )}
            title={t("trajectoryView.toolbar.turnsTitle")}
          >
            <Layers className="h-3.5 w-3.5" />
            <span>{t("trajectoryView.toolbar.turns")}</span>
          </button>
          <button
            type="button"
            onClick={() => {
              setKindFilter("all")
              setShowCallsOnly((v) => !v)
            }}
            className={cn(
              "inline-flex items-center gap-1 text-[12px] transition-colors cursor-pointer",
              showCallsOnly
                ? "font-medium text-zinc-900 dark:text-zinc-100"
                : "text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-300",
            )}
            title={t("trajectoryView.toolbar.callsTitle")}
          >
            <Wrench className="h-3.5 w-3.5" />
            <span>{t("trajectoryView.toolbar.calls")}</span>
          </button>
          <button
            type="button"
            onClick={() => {
              setShowCallsOnly(false)
              setKindFilter((k) => (k === "subcall" ? "all" : "subcall"))
            }}
            className={cn(
              "inline-flex items-center gap-1 text-[12px] transition-colors cursor-pointer",
              kindFilter === "subcall"
                ? "font-medium text-zinc-900 dark:text-zinc-100"
                : "text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-300",
            )}
            title={t("trajectoryView.toolbar.subcallsTitle")}
          >
            <GitBranch className="h-3.5 w-3.5" />
            <span>
              {subcallCount > 0
                ? t("trajectoryView.toolbar.subcallsCount", { count: subcallCount })
                : t("trajectoryView.toolbar.subcalls")}
            </span>
          </button>
        </div>

        <div className="relative w-full max-w-[210px] sm:w-48">
          <Search className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-zinc-400" />
          <input
            type="text"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder={t("common.search")}
            className="h-7 w-full rounded-lg border border-zinc-200/85 bg-zinc-50/60 pr-2.5 pl-8 text-[12px] text-zinc-800 placeholder:text-zinc-400 focus:border-blue-400 focus:bg-white focus:outline-none dark:border-white/[0.09] dark:bg-[#111114] dark:text-zinc-200 dark:focus:border-blue-500/70 dark:focus:bg-[#141418]"
          />
        </div>
      </div>

      {/* 5-Lane Swimlane Minimap — Full-Width Proportional Tracks */}
      <div className="border-b border-zinc-200/75 bg-[#FAFAFC] px-5 py-2 dark:border-zinc-800/80 dark:bg-[#111113]">
        <div className="flex items-stretch gap-3">
          <div className="flex w-10 shrink-0 flex-col justify-between gap-[4px] py-1 text-right text-[10px] leading-none text-zinc-400 select-none">
            {lanes.map((lane) => (
              <span
                key={lane.id}
                className={cn(
                  "flex h-[9px] items-center justify-end",
                  lane.id === 2 && "font-medium text-sky-600/85 dark:text-cyan-400/85",
                  lane.id === 3 && "font-medium text-violet-600/85 dark:text-violet-400/85",
                )}
              >
                {lane.label}
              </span>
            ))}
          </div>
          <div className="relative min-w-0 flex-1 overflow-x-auto">
            {normalizedEntries.length === 0 ? (
              <div className="flex h-[62px] items-center text-[11.5px] text-zinc-400">
                {t("trajectoryView.minimap.emptyHint")}
              </div>
            ) : (
              <div className="relative min-w-full py-1">
                {/* Subtle full-width background lane tracks */}
                <div className="pointer-events-none absolute inset-x-0 inset-y-1 flex flex-col justify-between gap-[4px]">
                  {lanes.map((lane) => (
                    <div
                      key={`track-${lane.id}`}
                      className="h-[9px] w-full rounded-[3px] bg-zinc-200/45 dark:bg-zinc-800/45"
                    />
                  ))}
                </div>

                {/* Entries distributed across the timeline proportionally (stretch nicely when few, scroll smoothly when many) */}
                <div
                  className={cn(
                    "relative z-10 flex items-stretch gap-1",
                    normalizedEntries.length <= 28 ? "w-full" : "min-w-max",
                  )}
                >
                  {normalizedEntries.map((entry, idx) => {
                    const meta = kindMeta(entry, t)
                    const isSel = selectedEntry?.id === entry.id
                    const prev = idx > 0 ? normalizedEntries[idx - 1] : null
                    const isNewTurn =
                      showTurns &&
                      idx > 0 &&
                      entry.turnNumber > 0 &&
                      prev &&
                      prev.turnNumber !== entry.turnNumber
                    const weight = showDuration
                      ? entry.durationMs && entry.durationMs > 3000
                        ? 3
                        : entry.durationMs && entry.durationMs > 600
                          ? 2
                          : 1
                      : 1
                    const compactWidthPx = showDuration
                      ? entry.durationMs && entry.durationMs > 3000
                        ? 22
                        : entry.durationMs && entry.durationMs > 600
                          ? 14
                          : 9
                      : 10
                    const cleanTitleSummary =
                      entry.kind === "user" ? cleanUserSummary(entry) : entry.summary
                    return (
                      <div
                        key={entry.id}
                        style={
                          normalizedEntries.length <= 28
                            ? { flexGrow: weight, flexBasis: 0, minWidth: "18px" }
                            : { width: `${compactWidthPx}px`, flexShrink: 0 }
                        }
                        className={cn(
                          "flex items-stretch",
                          isNewTurn && "ml-1.5 border-l border-zinc-300/80 pl-1.5 dark:border-zinc-700/80",
                        )}
                      >
                        <button
                          type="button"
                          title={`${meta.label} · ${entry.source}${entry.durationMs > 0 ? ` · ${formatDuration(entry.durationMs)}` : ""} · ${cleanTitleSummary}`}
                          onClick={() => selectFromMinimap(entry)}
                          className="group flex w-full flex-col justify-between gap-[4px] py-0 focus:outline-none cursor-pointer"
                        >
                          {lanes.map((lane) => (
                            <span
                              key={lane.id}
                              className={cn(
                                "block h-[9px] w-full rounded-[3px] transition-all",
                                lane.id === meta.lane
                                  ? cn(
                                      meta.barClass,
                                      isSel
                                        ? "opacity-100 ring-2 ring-zinc-900/75 ring-offset-1 ring-offset-[#FAFAFC] shadow-xs dark:ring-white/85 dark:ring-offset-[#111113]"
                                        : selectedEntry
                                          ? "opacity-45 group-hover:opacity-90"
                                          : "opacity-85 group-hover:opacity-100",
                                    )
                                  : "bg-transparent",
                              )}
                            />
                          ))}
                        </button>
                      </div>
                    )
                  })}
                </div>
              </div>
            )}
          </div>
        </div>
      </div>

      {/* Main Split: Entity Timeline List | Right Inspector Drawer */}
      <div className="flex min-h-0 flex-1 overflow-hidden">
        {/* Left Timeline Rows */}
        <div className="min-w-0 flex-1 overflow-y-auto px-3 py-2">
          {filtered.length === 0 ? (
            <div className="flex h-48 flex-col items-center justify-center gap-1 text-[13px] text-zinc-400">
              <Sparkles className="h-5 w-5 opacity-60" />
              <span>{t("trajectoryView.emptyFiltered")}</span>
            </div>
          ) : (
            filtered.map((entry, idx) => {
              const meta = kindMeta(entry, t)
              const prev = idx > 0 ? filtered[idx - 1] : null
              const showTurnDivider =
                showTurns &&
                entry.turnNumber > 0 &&
                (!prev || prev.turnNumber !== entry.turnNumber)
              const isSelected = selectedEntry?.id === entry.id

              return (
                <div key={entry.id}>
                  {showTurnDivider && (
                    <div className="my-2 flex items-center gap-2 px-1">
                      <span className="rounded-md bg-blue-50/90 px-1.5 py-0.5 text-[10.5px] font-medium text-blue-600 dark:bg-blue-500/16 dark:text-blue-400">
                        {t("trajectoryView.turnLabel", { turn: entry.turnNumber })}
                      </span>
                      <div className="h-px flex-1 bg-zinc-200/70 dark:bg-zinc-800/80" />
                    </div>
                  )}

                  <button
                    ref={(el) => {
                      rowRefs.current[entry.id] = el
                    }}
                    type="button"
                    onClick={() => {
                      setSelectedId(entry.id)
                      setInspectorOpen(true)
                    }}
                    className={cn(
                      "group flex w-full items-center gap-2 rounded-lg border-l-2 px-2 py-[6px] text-left transition-colors cursor-pointer",
                      isSelected
                        ? "border-l-blue-500 bg-blue-50/65 dark:bg-blue-500/12"
                        : "border-l-transparent hover:bg-zinc-50 dark:hover:bg-zinc-900/60",
                    )}
                  >
                    {/* Quiet Left Gutter: highlight request #N pill only on selected row */}
                    <span className="flex w-[64px] shrink-0 items-center justify-end">
                      {entry.requestNumber && isSelected ? (
                        <span className="inline-flex items-center gap-1 whitespace-nowrap rounded-md border border-blue-200/80 bg-blue-50/80 px-1.5 py-[1px] font-mono text-[10px] font-medium text-blue-700 dark:border-blue-800/70 dark:bg-blue-500/16 dark:text-blue-300">
                          <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-blue-500" />
                          {t("trajectoryView.requestNumber", { number: entry.requestNumber })}
                        </span>
                      ) : entry.requestNumber ? (
                        <span className="font-mono text-[10.5px] text-zinc-400">
                          #{entry.requestNumber}
                        </span>
                      ) : (
                        <span className="h-1 w-1 rounded-full bg-zinc-300/80 dark:bg-zinc-700" />
                      )}
                    </span>

                    <Badge
                      variant={meta.badge}
                      className="min-w-[54px] shrink-0 justify-center py-[2.5px] text-[10.5px]"
                    >
                      {meta.icon === "brain" && <Brain className="h-3 w-3 shrink-0" />}
                      {meta.icon === "reply" && <MessageSquare className="h-3 w-3 shrink-0" />}
                      <span>{meta.label}</span>
                    </Badge>

                    <span className="min-w-0 flex-1 truncate font-mono text-[12px] text-zinc-700 dark:text-zinc-200">
                      {entry.kind === "tool" && entry.toolName ? (
                        <>
                          <span className="font-semibold text-zinc-900 dark:text-zinc-100">
                            {entry.toolName}
                          </span>{" "}
                          <span className="text-zinc-500 dark:text-zinc-400">
                            {entry.summary.replace(entry.toolName, "").trim() || entry.target || ""}
                          </span>
                        </>
                      ) : entry.toolCallOnly ? (
                        <span className="text-zinc-400 italic">{t("trajectoryView.toolCallOnly")}</span>
                      ) : entry.kind === "user" ? (
                        cleanUserSummary(entry)
                      ) : (
                        entry.summary || entry.source
                      )}
                    </span>

                    {showDuration && entry.durationMs > 0 && (
                      <span className="shrink-0 font-mono text-[11px] text-zinc-400">
                        {formatDuration(entry.durationMs)}
                      </span>
                    )}
                  </button>
                </div>
              )
            })
          )}
        </div>

        {/* Right Inspector Drawer (Overview | Preview | Raw | Source) */}
        {inspectorOpen && selectedEntry && (
          <>
            <ResizeHandle
              edge="grow-left"
              currentSize={inspectorPane.size}
              minSize={280}
              maxSize={680}
              onResize={inspectorPane.setSize}
              onReset={inspectorPane.resetSize}
            />
            <aside
              style={{ width: inspectorPane.size }}
              className="flex shrink-0 flex-col border-l border-zinc-200/80 bg-white dark:border-zinc-800/80 dark:bg-[#111113]"
            >
            {/* Drawer Header */}
            <div className="flex items-center justify-between px-4 pt-3.5 pb-2">
              <div className="flex items-center gap-2">
                {(() => {
                  const selMeta = kindMeta(selectedEntry, t)
                  return (
                    <Badge variant={selMeta.badge}>
                      {selMeta.icon === "brain" && <Brain className="h-3 w-3 shrink-0" />}
                      {selMeta.icon === "reply" && <MessageSquare className="h-3 w-3 shrink-0" />}
                      <span>{selMeta.label}</span>
                    </Badge>
                  )
                })()}
                <span className="text-[12px] text-zinc-500 dark:text-zinc-400">
                  {t("trajectoryView.inspector.turnStep", {
                    turn: selectedEntry.turnNumber || 1,
                    step: selectedEntry.stepNumber || 1,
                  })}
                </span>
              </div>
              <button
                type="button"
                onClick={() => setInspectorOpen(false)}
                className="rounded-md p-1 text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                aria-label={t("trajectoryView.inspector.close")}
              >
                <X className="h-3.5 w-3.5" />
              </button>
            </div>

            {/* 4 Sub-tabs */}
            <div className="flex items-center gap-4 border-b border-zinc-200/75 px-4 dark:border-zinc-800/80">
              {(
                [
                  ["overview", t("trajectoryView.inspector.tabs.overview")],
                  ["preview", t("trajectoryView.inspector.tabs.preview")],
                  ["raw", t("trajectoryView.inspector.tabs.raw")],
                  ["source", t("trajectoryView.inspector.tabs.source")],
                ] as const
              ).map(([tabId, label]) => {
                const active = inspectorTab === tabId
                return (
                  <button
                    key={tabId}
                    type="button"
                    onClick={() => setInspectorTab(tabId)}
                    className={cn(
                      "relative pb-2 text-[12.5px] transition-colors cursor-pointer",
                      active
                        ? "font-medium text-blue-600 dark:text-blue-400"
                        : "text-zinc-500 hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200",
                    )}
                  >
                    {label}
                    {active && (
                      <span className="absolute right-0 bottom-0 left-0 h-[2px] rounded-full bg-blue-600 dark:bg-blue-400" />
                    )}
                  </button>
                )
              })}
            </div>

            {/* Drawer Body */}
            <div className="min-h-0 flex-1 overflow-y-auto px-4 py-3.5 text-[12.5px]">
              {inspectorTab === "overview" && (
                <div className="space-y-4">
                  <dl className="grid grid-cols-[72px_1fr] gap-y-2 text-[12.5px]">
                    <dt className="text-zinc-400">{t("trajectoryView.inspector.source")}</dt>
                    <dd className="font-mono text-zinc-800 dark:text-zinc-200">
                      {selectedEntry.requestNumber
                        ? t("trajectoryView.requestNumberFull", { number: selectedEntry.requestNumber })
                        : selectedEntry.source || "-"}
                    </dd>
                    <dt className="text-zinc-400">{t("trajectoryView.inspector.status")}</dt>
                    <dd className="text-zinc-800 dark:text-zinc-200">
                      {statusLabel(selectedEntry.status, t)}
                    </dd>
                    {selectedEntry.tokenCount !== undefined && selectedEntry.tokenCount > 0 && (
                      <>
                        <dt className="text-zinc-400">{t("trajectoryView.inspector.tokens")}</dt>
                        <dd className="font-mono text-zinc-800 dark:text-zinc-200">
                          {selectedEntry.tokenCount} tok
                        </dd>
                      </>
                    )}
                    <dt className="text-zinc-400">{t("trajectoryView.inspector.duration")}</dt>
                    <dd className="font-mono text-zinc-800 dark:text-zinc-200">
                      {formatSec(selectedEntry.durationMs ?? 0, t)}
                    </dd>
                    {selectedEntry.agentCategory && (
                      <>
                        <dt className="text-zinc-400">{t("trajectoryView.inspector.agentType")}</dt>
                        <dd className="font-mono text-zinc-800 dark:text-zinc-200">
                          {selectedEntry.agentCategory} ({selectedEntry.runtimeType || "ai4j-sdk"})
                        </dd>
                      </>
                    )}
                  </dl>

                  {/* Compact Checkpoint Overview */}
                  {(() => {
                    const cp = extractCompactOverview(selectedEntry)
                    if (!cp) return null
                    return (
                      <div className="rounded-xl border border-teal-200/80 bg-teal-50/45 p-3 dark:border-teal-900/60 dark:bg-teal-500/12">
                        <div className="mb-2 flex items-center justify-between gap-2 text-[11.5px] font-medium text-teal-800 dark:text-teal-300">
                          <span>{t("trajectoryView.compact.title")}</span>
                          {cp.savedPct > 0 && (
                            <span className="rounded-full bg-teal-100/90 px-2 py-0.5 font-mono text-[10.5px] font-semibold text-teal-700 dark:bg-teal-900/70 dark:text-teal-200">
                              -{cp.savedPct}%
                            </span>
                          )}
                        </div>
                        <dl className="grid grid-cols-[72px_1fr] gap-y-1.5 text-[12px]">
                          <dt className="text-zinc-500 dark:text-zinc-400">
                            {t("trajectoryView.compact.tokenDelta")}
                          </dt>
                          <dd className="font-mono font-medium text-zinc-800 dark:text-zinc-100">
                            {formatTokens(cp.beforeTokens)} → {formatTokens(cp.afterTokens)} tok
                          </dd>
                          {cp.beforeItemCount !== undefined && cp.afterItemCount !== undefined && (
                            <>
                              <dt className="text-zinc-500 dark:text-zinc-400">
                                {t("trajectoryView.compact.messageCount")}
                              </dt>
                              <dd className="font-mono text-zinc-800 dark:text-zinc-200">
                                {t("trajectoryView.compact.messageDelta", {
                                  before: cp.beforeItemCount,
                                  after: cp.afterItemCount,
                                })}
                              </dd>
                            </>
                          )}
                          <dt className="text-zinc-500 dark:text-zinc-400">
                            {t("trajectoryView.compact.strategy")}
                          </dt>
                          <dd className="flex flex-wrap items-center gap-1.5 font-mono text-zinc-800 dark:text-zinc-200">
                            <span>
                              {cp.strategy ||
                                (cp.automatic
                                  ? t("trajectoryView.compact.autoStrategy")
                                  : t("trajectoryView.compact.manualStrategy"))}
                              {cp.automatic !== undefined && cp.strategy
                                ? cp.automatic
                                  ? t("trajectoryView.compact.autoSuffix")
                                  : t("trajectoryView.compact.manualSuffix")
                                : ""}
                            </span>
                            {cp.forkedPrefix && (
                              <span
                                title={t("trajectoryView.compact.kvReuseTitle")}
                                className="inline-flex items-center rounded bg-indigo-100/90 px-1.5 py-0.5 font-sans text-[10.5px] font-medium text-indigo-700 dark:bg-indigo-500/16 dark:text-indigo-300"
                              >
                                {t("trajectoryView.compact.kvReuse")}
                              </span>
                            )}
                          </dd>
                          <dt className="text-zinc-500 dark:text-zinc-400">
                            {t("trajectoryView.compact.fallback")}
                          </dt>
                          <dd>
                            {cp.fallbackSummary ? (
                              <span className="inline-flex items-center rounded bg-amber-100/90 px-1.5 py-0.5 text-[11px] font-medium text-amber-800 dark:bg-amber-500/16 dark:text-amber-300">
                                {t("trajectoryView.compact.fallbackYes")}
                              </span>
                            ) : (
                              <span className="inline-flex items-center rounded bg-emerald-100/80 px-1.5 py-0.5 text-[11px] font-medium text-emerald-700 dark:bg-emerald-500/16 dark:text-emerald-300">
                                {t("trajectoryView.compact.fallbackNo")}
                              </span>
                            )}
                          </dd>
                        </dl>
                      </div>
                    )
                  })()}

                  {/* Preview section with collapsible Thinking block */}
                  <div className="border-t border-zinc-100 pt-3 dark:border-zinc-800/80">
                    <div className="mb-1.5 flex items-center justify-between text-[11.5px] font-medium text-zinc-400">
                      <span>{t("trajectoryView.inspector.tabs.preview")}</span>
                      <button
                        type="button"
                        onClick={() => setInspectorTab("preview")}
                        className="text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
                      >
                        {t("trajectoryView.inspector.expandFull")}
                      </button>
                    </div>

                    {selectedThinking && (
                      <div className="mb-2.5 rounded-xl border border-zinc-200/80 bg-[#FAFAFB] p-2.5 dark:border-zinc-800 dark:bg-zinc-900/60">
                        <button
                          type="button"
                          onClick={() => setThinkingOpen((v) => !v)}
                          className="flex w-full items-center gap-1 text-[11.5px] font-medium text-zinc-500 hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200 cursor-pointer"
                        >
                          <span>{t("trajectoryView.kinds.thinking")}</span>
                          {thinkingOpen ? (
                            <ChevronDown className="h-3.5 w-3.5" />
                          ) : (
                            <ChevronRight className="h-3.5 w-3.5" />
                          )}
                        </button>
                        {thinkingOpen && (
                          <div className="mt-1.5 max-h-44 overflow-y-auto text-[12px] leading-relaxed text-zinc-600 whitespace-pre-wrap break-words dark:text-zinc-300">
                            {selectedThinking}
                          </div>
                        )}
                      </div>
                    )}

                    {(!selectedThinking ||
                      (selectedEntry.preview &&
                        selectedEntry.preview.trim() !== selectedThinking.trim())) && (
                      <div className="max-h-48 overflow-y-auto rounded-xl border border-zinc-200/80 bg-[#FAFAFB] p-3 font-mono text-[12px] leading-relaxed text-zinc-700 whitespace-pre-wrap break-words dark:border-zinc-800 dark:bg-zinc-900/70 dark:text-zinc-300">
                        {selectedEntry.preview ||
                          selectedEntry.summary ||
                          t("trajectoryView.inspector.emptyContent")}
                      </div>
                    )}
                  </div>

                  {/* Request Timing section */}
                  {(selectedEntry.kind === "assistant" ||
                    selectedEntry.kind === "thinking" ||
                    selectedEntry.startedAtMs ||
                    (selectedEntry.ttftMs !== undefined && selectedEntry.ttftMs >= 0)) && (
                    <div className="border-t border-zinc-100 pt-3 dark:border-zinc-800/80">
                      <div className="mb-2 text-[11.5px] font-medium text-zinc-400">
                        {t("trajectoryView.timing.title")}
                      </div>
                      <dl className="grid grid-cols-[88px_1fr] gap-y-2 text-[12px]">
                        <dt className="text-zinc-400">{t("trajectoryView.timing.startTime")}</dt>
                        <dd className="font-mono text-zinc-800 dark:text-zinc-200">
                          {formatTimestampMs(selectedEntry.startedAtMs || selectedEntry.timestampMs)}
                        </dd>
                        <dt className="text-zinc-400">{t("trajectoryView.timing.totalDuration")}</dt>
                        <dd className="font-mono text-zinc-800 dark:text-zinc-200">
                          {formatSec(selectedEntry.durationMs, t)}
                        </dd>
                        <dt className="text-zinc-400">{t("trajectoryView.timing.ttft")}</dt>
                        <dd className="font-mono text-zinc-800 dark:text-zinc-200">
                          {selectedEntry.ttftMs !== undefined && selectedEntry.ttftMs >= 0
                            ? formatSec(selectedEntry.ttftMs, t)
                            : "-"}
                        </dd>
                        <dt className="text-zinc-400">{t("trajectoryView.timing.generation")}</dt>
                        <dd className="font-mono text-zinc-800 dark:text-zinc-200">
                          {selectedEntry.generationMs !== undefined
                            ? formatSec(selectedEntry.generationMs, t)
                            : formatSec(selectedEntry.durationMs, t)}
                        </dd>
                        <dt className="text-zinc-400">{t("trajectoryView.timing.throughput")}</dt>
                        <dd className="font-mono text-zinc-800 dark:text-zinc-200">
                          {selectedEntry.tokensPerSec && selectedEntry.tokensPerSec > 0
                            ? `${selectedEntry.tokensPerSec.toFixed(1)} tok/s`
                            : "-"}
                        </dd>
                      </dl>
                    </div>
                  )}

                  {selectedEntry.blocks && selectedEntry.blocks.length > 0 && (
                    <div className="border-t border-zinc-100 pt-3 dark:border-zinc-800/80">
                      <div className="mb-1.5 text-[11.5px] font-medium text-zinc-400">
                        {t("trajectoryView.inspector.typedIrBlocks")}
                      </div>
                      <div className="flex flex-wrap gap-1.5">
                        {selectedEntry.blocks.map((blk, i) => (
                          <Badge key={i} variant="outline" className="font-mono text-[10.5px]">
                            {blk.type}
                            {blk.name ? `:${blk.name}` : ""}
                          </Badge>
                        ))}
                      </div>
                    </div>
                  )}
                </div>
              )}

              {inspectorTab === "preview" && (
                <div className="space-y-3">
                  {selectedThinking && (
                    <div>
                      <div className="mb-1 text-[11.5px] font-medium text-sky-600 dark:text-cyan-400">
                        {t("trajectoryView.inspector.thinkingProcess")}
                      </div>
                      <div className="rounded-xl border border-sky-200/70 bg-sky-50/35 p-3 text-[12px] leading-relaxed text-zinc-700 whitespace-pre-wrap break-words dark:border-cyan-900/60 dark:bg-cyan-500/12 dark:text-zinc-200">
                        {selectedThinking}
                      </div>
                    </div>
                  )}
                  {(!selectedThinking ||
                    (selectedEntry.preview &&
                      selectedEntry.preview.trim() !== selectedThinking.trim())) && (
                    <div className="rounded-xl border border-zinc-200/80 bg-[#FAFAFB] p-3 font-mono text-[12px] leading-relaxed text-zinc-700 whitespace-pre-wrap break-words dark:border-zinc-800 dark:bg-zinc-900/70 dark:text-zinc-300">
                      {selectedEntry.preview ||
                        selectedEntry.summary ||
                        t("trajectoryView.inspector.noPreviewContent")}
                    </div>
                  )}
                </div>
              )}

              {inspectorTab === "raw" && (
                <div className="space-y-2">
                  <div className="flex items-center justify-end">
                    <button
                      type="button"
                      onClick={() => copyJsonPayload("raw", selectedEntry.rawContent ?? selectedEntry)}
                      className="inline-flex items-center gap-1 rounded-lg border border-zinc-200/90 bg-white px-2 py-1 text-[11px] text-zinc-600 transition-colors hover:bg-zinc-50 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                    >
                      {copiedJsonTab === "raw" ? (
                        <>
                          <Check className="h-3 w-3 text-emerald-500" />
                          <span>{t("common.copied")}</span>
                        </>
                      ) : (
                        <>
                          <Copy className="h-3 w-3 text-zinc-400" />
                          <span>{t("trajectoryView.inspector.copyJson")}</span>
                        </>
                      )}
                    </button>
                  </div>
                  <pre className="rounded-xl border border-zinc-200/80 bg-[#FAFAFB] p-3 font-mono text-[11.5px] leading-relaxed text-zinc-700 whitespace-pre-wrap break-all dark:border-zinc-800 dark:bg-zinc-900/70 dark:text-zinc-300">
                    {JSON.stringify(selectedEntry.rawContent ?? selectedEntry, null, 2)}
                  </pre>
                </div>
              )}

              {inspectorTab === "source" && (
                <div className="space-y-2">
                  <div className="flex items-center justify-end">
                    <button
                      type="button"
                      onClick={() => copyJsonPayload("source", selectedSourceJson)}
                      className="inline-flex items-center gap-1 rounded-lg border border-zinc-200/90 bg-white px-2 py-1 text-[11px] text-zinc-600 transition-colors hover:bg-zinc-50 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                    >
                      {copiedJsonTab === "source" ? (
                        <>
                          <Check className="h-3 w-3 text-emerald-500" />
                          <span>{t("common.copied")}</span>
                        </>
                      ) : (
                        <>
                          <Copy className="h-3 w-3 text-zinc-400" />
                          <span>{t("trajectoryView.inspector.copyJson")}</span>
                        </>
                      )}
                    </button>
                  </div>
                  <pre className="rounded-xl border border-zinc-200/80 bg-[#FAFAFB] p-3 font-mono text-[11.5px] leading-relaxed text-zinc-700 whitespace-pre-wrap break-all dark:border-zinc-800 dark:bg-zinc-900/70 dark:text-zinc-300">
                    {JSON.stringify(selectedSourceJson, null, 2)}
                  </pre>
                </div>
              )}
            </div>
          </aside>
          </>
        )}
      </div>
    </div>
  )
}

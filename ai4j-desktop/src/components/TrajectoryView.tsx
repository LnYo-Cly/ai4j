import { Brain, Clock, GitBranch, Layers, MessageSquare, Sparkles, Wrench } from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { splitContextInjections } from "@/components/ai/AgentBlocks"
import { SearchField } from "@/components/control-plane/controlPlanePrimitives"
import { kindMeta, type InspectorTab, type KindFilter } from "@/components/trajectory/trajectoryHelpers"
import { TrajectoryInspectorPane } from "@/components/trajectory/TrajectoryInspectorPane"
import { Badge } from "@/components/ui/badge"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { cn, formatDuration } from "@/lib/utils"
import type { TrajectoryEntry } from "@/types"

export interface TrajectoryViewProps {
  entries: TrajectoryEntry[]
  onOpenToolTurn?: (entry: TrajectoryEntry) => void
}

const LANE_DEFS = [
  { id: 0, labelKey: "trajectoryView.lanes.input" },
  { id: 1, labelKey: "trajectoryView.lanes.context" },
  { id: 2, labelKey: "trajectoryView.lanes.thinking" },
  { id: 3, labelKey: "trajectoryView.lanes.reply" },
  { id: 4, labelKey: "trajectoryView.lanes.tool" },
] as const

function clipLine(text: string, maxLen = 120): string {
  const clean = text.replace(/\s+/g, " ").trim()
  return clean.length <= maxLen ? clean : `${clean.slice(0, maxLen - 1)}…`
}

function cleanUserSummary(entry: TrajectoryEntry): string {
  const blockText = Array.isArray(entry.blocks)
    ? entry.blocks.filter((b) => String(b.type || "").toUpperCase() === "TEXT" && typeof b.text === "string").map((b) => b.text!).join(" ")
    : ""
  for (const raw of [blockText, entry.preview || "", entry.summary || ""]) {
    if (!raw) continue
    const cleaned = splitContextInjections(raw).cleanText.replace(/\s+/g, " ").trim()
    if (cleaned) return cleaned
  }
  return (entry.summary || entry.source || "").trim()
}

function normalizeEntries(entries: TrajectoryEntry[], toolCallOnlyLabels: string[]): TrajectoryEntry[] {
  const out: TrajectoryEntry[] = []
  for (const e of entries) {
    if (e.kind !== "assistant") {
      out.push(e)
      continue
    }
    const blocks = Array.isArray(e.blocks) ? e.blocks : []
    const reasoning = blocks.filter((b) => String(b.type || "").toUpperCase() === "REASONING" && typeof b.text === "string" && b.text.trim())
    const textBlocks = blocks.filter((b) => String(b.type || "").toUpperCase() === "TEXT" && typeof b.text === "string" && b.text.trim())
    const rawObj = e.rawContent && typeof e.rawContent === "object" ? (e.rawContent as Record<string, unknown>) : null
    const rawThinking = rawObj && typeof rawObj.thinking === "string" ? rawObj.thinking.trim() : ""
    const rawOutput = typeof e.rawContent === "string" ? e.rawContent.trim() : rawObj && typeof rawObj.output === "string" ? rawObj.output.trim() : ""
    const thinking = (reasoning.map((b) => b.text!.trim()).join("\n\n") || rawThinking || (e.thinkingPreview || "").trim()).trim()
    let reply = (textBlocks.map((b) => b.text!).join("\n\n") || rawOutput).trim()
    if (!reply && !e.toolCallOnly && blocks.length === 0) {
      const candidate = (e.preview || "").trim()
      if (candidate && !toolCallOnlyLabels.includes(candidate) && candidate !== thinking) reply = candidate
    }
    const mkThink = (id: string): TrajectoryEntry => ({
      ...e,
      id,
      kind: "thinking",
      role: "THINKING",
      toolCallOnly: false,
      summary: clipLine(thinking) || e.summary,
      preview: thinking,
      thinkingPreview: thinking,
      blocks: reasoning.length > 0 ? reasoning : [{ type: "REASONING", text: thinking }],
    })
    if (thinking && reply && !e.toolCallOnly) {
      out.push(mkThink(`${e.id}:thinking`))
      const replyBlocks = blocks.filter((b) => String(b.type || "").toUpperCase() !== "REASONING")
      out.push({
        ...e,
        id: `${e.id}:reply`,
        kind: "assistant",
        thinkingPreview: undefined,
        summary: clipLine(reply) || e.summary,
        preview: reply,
        blocks: replyBlocks.length > 0 ? replyBlocks : [{ type: "TEXT", text: reply }],
      })
    } else if (thinking && (!reply || e.toolCallOnly)) {
      out.push(mkThink(e.id))
    } else {
      out.push(e)
    }
  }
  return out
}

export function TrajectoryView({ entries }: TrajectoryViewProps) {
  const { t } = useTranslation()
  const [kindFilter, setKindFilter] = useState<KindFilter>("all")
  const [showDuration, setShowDuration] = useState(true)
  const [showTurns, setShowTurns] = useState(true)
  const [showCallsOnly, setShowCallsOnly] = useState(false)
  const [query, setQuery] = useState("")
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [inspectorTab, setInspectorTab] = useState<InspectorTab>("overview")
  const [inspectorOpen, setInspectorOpen] = useState(true)
  const inspectorPane = useResizablePane("ai4j:pane:trajectory-inspector", 372, 280, 680)
  const rowRefs = useRef<Record<string, HTMLButtonElement | null>>({})

  const lanes = useMemo(() => LANE_DEFS.map((l) => ({ id: l.id, label: t(l.labelKey) })), [t])
  const toolCallOnlyLabels = useMemo(
    () => [t("trajectoryView.toolCallOnly"), t("trajectoryView.toolCallOnly", { lng: "zh-CN" }), t("trajectoryView.toolCallOnly", { lng: "en" })],
    [t],
  )
  const normalizedEntries = useMemo(() => normalizeEntries(entries, toolCallOnlyLabels), [entries, toolCallOnlyLabels])
  const subcallCount = useMemo(() => normalizedEntries.filter((e) => e.kind === "subcall" || e.isSubcall).length, [normalizedEntries])

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase()
    return normalizedEntries.filter((e) => {
      if (showCallsOnly && e.kind !== "tool" && e.kind !== "subcall" && e.kind !== "assistant" && e.kind !== "thinking") return false
      if (kindFilter === "context" && e.kind !== "context" && e.kind !== "compact") return false
      if (kindFilter === "subcall" && e.kind !== "subcall" && !e.isSubcall) return false
      if (kindFilter !== "all" && kindFilter !== "context" && kindFilter !== "subcall" && e.kind !== kindFilter) return false
      if (!q) return true
      return `${e.summary || ""} ${e.source || ""} ${e.toolName || ""} ${e.label || ""} ${e.preview || ""} ${e.requestNumber ? `#${e.requestNumber}` : ""}`.toLowerCase().includes(q)
    })
  }, [normalizedEntries, kindFilter, query, showCallsOnly])

  const selectedEntry = useMemo(
    () => (selectedId ? normalizedEntries.find((e) => e.id === selectedId) : null) ?? filtered[filtered.length - 1] ?? normalizedEntries[normalizedEntries.length - 1] ?? null,
    [normalizedEntries, filtered, selectedId],
  )

  useEffect(() => {
    if (!selectedId && normalizedEntries.length > 0) setSelectedId(normalizedEntries[normalizedEntries.length - 1].id)
  }, [normalizedEntries, selectedId])

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if ((e.key !== "ArrowUp" && e.key !== "ArrowDown") || e.metaKey || e.ctrlKey || e.altKey || e.shiftKey) return
      const target = e.target as HTMLElement | null
      if (target && (target.tagName === "INPUT" || target.tagName === "TEXTAREA" || target.tagName === "SELECT" || target.isContentEditable)) return
      if (filtered.length === 0) return
      e.preventDefault()
      const idx = selectedEntry ? filtered.findIndex((item) => item.id === selectedEntry.id) : -1
      const nextIdx = e.key === "ArrowDown" ? (idx < 0 ? 0 : Math.min(filtered.length - 1, idx + 1)) : (idx < 0 ? filtered.length - 1 : Math.max(0, idx - 1))
      const next = filtered[nextIdx]
      if (next) {
        setSelectedId(next.id)
        setInspectorOpen(true)
        rowRefs.current[next.id]?.scrollIntoView({ block: "nearest" })
      }
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [filtered, selectedEntry])

  const selectEntry = (id: string, scrollSmooth = false) => {
    setSelectedId(id)
    setInspectorOpen(true)
    if (scrollSmooth) rowRefs.current[id]?.scrollIntoView({ behavior: "smooth", block: "center" })
  }

  const toolbarToggles = [
    { key: "duration", active: showDuration, onClick: () => setShowDuration((v) => !v), icon: Clock, title: t("trajectoryView.toolbar.durationTitle"), label: t("trajectoryView.toolbar.duration") },
    { key: "turns", active: showTurns, onClick: () => setShowTurns((v) => !v), icon: Layers, title: t("trajectoryView.toolbar.turnsTitle"), label: t("trajectoryView.toolbar.turns") },
    {
      key: "calls",
      active: showCallsOnly,
      onClick: () => {
        setKindFilter("all")
        setShowCallsOnly((v) => !v)
      },
      icon: Wrench,
      title: t("trajectoryView.toolbar.callsTitle"),
      label: t("trajectoryView.toolbar.calls"),
    },
    {
      key: "subcalls",
      active: kindFilter === "subcall",
      onClick: () => {
        setShowCallsOnly(false)
        setKindFilter((k) => (k === "subcall" ? "all" : "subcall"))
      },
      icon: GitBranch,
      title: t("trajectoryView.toolbar.subcallsTitle"),
      label: subcallCount > 0 ? t("trajectoryView.toolbar.subcallsCount", { count: subcallCount }) : t("trajectoryView.toolbar.subcalls"),
    },
  ]

  return (
    <div className="flex min-h-0 flex-1 flex-col bg-[var(--ai4j-surface-0)]">
      <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-default)] px-5 py-2">
        <div className="flex items-center gap-3">
          {toolbarToggles.map(({ key, active, onClick, icon: Icon, title, label }) => (
            <button key={key} type="button" onClick={onClick} title={title} className={cn("inline-flex cursor-pointer items-center gap-1 text-[12px] transition-colors", active ? "font-medium text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)]")}>
              <Icon className="h-3.5 w-3.5" />
              <span>{label}</span>
            </button>
          ))}
        </div>
        <SearchField value={query} onChange={setQuery} placeholder={t("common.search")} className="w-full max-w-[210px] sm:w-48" inputClassName="h-7 rounded-lg bg-[var(--ai4j-surface-1)] focus:bg-[var(--ai4j-surface-0)]" />
      </div>

      <div className="border-b border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-5 py-2">
        <div className="flex items-stretch gap-3">
          <div className="flex w-10 shrink-0 flex-col justify-between gap-[4px] py-1 text-right text-[10px] leading-none text-[var(--ai4j-text-dim)] select-none">
            {lanes.map((lane) => (
              <span key={lane.id} className={cn("flex h-[9px] items-center justify-end", lane.id === 2 && "font-medium text-sky-600/85 dark:text-cyan-400/85", lane.id === 3 && "font-medium text-violet-600/85 dark:text-violet-400/85")}>
                {lane.label}
              </span>
            ))}
          </div>
          <div className="relative min-w-0 flex-1 overflow-x-auto">
            {normalizedEntries.length === 0 ? (
              <div className="flex h-[62px] items-center text-[11.5px] text-[var(--ai4j-text-dim)]">{t("trajectoryView.minimap.emptyHint")}</div>
            ) : (
              <div className="relative min-w-full py-1">
                <div className="pointer-events-none absolute inset-x-0 inset-y-1 flex flex-col justify-between gap-[4px]">
                  {lanes.map((lane) => <div key={`track-${lane.id}`} className="h-[9px] w-full rounded-[3px] bg-[var(--ai4j-alpha-soft)]" />)}
                </div>
                <div className={cn("relative z-10 flex items-stretch gap-1", normalizedEntries.length <= 28 ? "w-full" : "min-w-max")}>
                  {normalizedEntries.map((entry, idx) => {
                    const meta = kindMeta(entry, t)
                    const isSel = selectedEntry?.id === entry.id
                    const prev = idx > 0 ? normalizedEntries[idx - 1] : null
                    const isNewTurn = showTurns && idx > 0 && entry.turnNumber > 0 && prev && prev.turnNumber !== entry.turnNumber
                    const dur = entry.durationMs || 0
                    const weight = showDuration ? (dur > 3000 ? 3 : dur > 600 ? 2 : 1) : 1
                    const widthPx = showDuration ? (dur > 3000 ? 22 : dur > 600 ? 14 : 9) : 10
                    const summary = entry.kind === "user" ? cleanUserSummary(entry) : entry.summary
                    return (
                      <div key={entry.id} style={normalizedEntries.length <= 28 ? { flexGrow: weight, flexBasis: 0, minWidth: "18px" } : { width: `${widthPx}px`, flexShrink: 0 }} className={cn("flex items-stretch", isNewTurn && "ml-1.5 border-l border-[var(--ai4j-border-strong)] pl-1.5")}>
                        <button type="button" title={`${meta.label} · ${entry.source}${dur > 0 ? ` · ${formatDuration(dur)}` : ""} · ${summary}`} onClick={() => selectEntry(entry.id, true)} className="group flex w-full cursor-pointer flex-col justify-between gap-[4px] py-0 focus:outline-none">
                          {lanes.map((lane) => (
                            <span key={lane.id} className={cn("block h-[9px] w-full rounded-[3px] transition-all", lane.id === meta.lane ? cn(meta.barClass, isSel ? "opacity-100 ring-2 ring-[var(--ai4j-text-primary)] ring-offset-1 ring-offset-[var(--ai4j-surface-1)] shadow-xs" : selectedEntry ? "opacity-45 group-hover:opacity-90" : "opacity-85 group-hover:opacity-100") : "bg-transparent")} />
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

      <div className="flex min-h-0 flex-1 overflow-hidden">
        <div className="min-w-0 flex-1 overflow-y-auto px-3 py-2">
          {filtered.length === 0 ? (
            <div className="flex h-48 flex-col items-center justify-center gap-1 text-[13px] text-[var(--ai4j-text-dim)]">
              <Sparkles className="h-5 w-5 opacity-60" />
              <span>{t("trajectoryView.emptyFiltered")}</span>
            </div>
          ) : (
            filtered.map((entry, idx) => {
              const meta = kindMeta(entry, t)
              const prev = idx > 0 ? filtered[idx - 1] : null
              const showTurnDivider = showTurns && entry.turnNumber > 0 && (!prev || prev.turnNumber !== entry.turnNumber)
              const isSelected = selectedEntry?.id === entry.id
              return (
                <div key={entry.id}>
                  {showTurnDivider && (
                    <div className="my-2 flex items-center gap-2 px-1">
                      <span className="rounded-md bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-accent)]">{t("trajectoryView.turnLabel", { turn: entry.turnNumber })}</span>
                      <div className="h-px flex-1 bg-[var(--ai4j-border-subtle)]" />
                    </div>
                  )}
                  <button
                    ref={(el) => { rowRefs.current[entry.id] = el }}
                    type="button"
                    onClick={() => selectEntry(entry.id)}
                    className={cn("group flex w-full cursor-pointer items-center gap-2 rounded-lg border-l-2 px-2 py-[6px] text-left transition-colors", isSelected ? "border-l-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]" : "border-l-transparent hover:bg-[var(--ai4j-alpha-subtle)]")}
                  >
                    <span className="flex w-[64px] shrink-0 items-center justify-end">
                      {entry.requestNumber && isSelected ? (
                        <span className="inline-flex items-center gap-1 whitespace-nowrap rounded-md border border-[var(--ai4j-accent)]/35 bg-[var(--ai4j-accent-soft)] px-1.5 py-[1px] font-mono text-[10px] font-medium text-[var(--ai4j-accent)]">
                          <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ai4j-accent)]" />
                          {t("trajectoryView.requestNumber", { number: entry.requestNumber })}
                        </span>
                      ) : entry.requestNumber ? (
                        <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">#{entry.requestNumber}</span>
                      ) : (
                        <span className="h-1 w-1 rounded-full bg-[var(--ai4j-border-strong)]" />
                      )}
                    </span>
                    <Badge variant={meta.badge} className="min-w-[54px] shrink-0 justify-center py-[2.5px] text-[10.5px]">
                      {meta.icon === "brain" && <Brain className="h-3 w-3 shrink-0" />}
                      {meta.icon === "reply" && <MessageSquare className="h-3 w-3 shrink-0" />}
                      <span>{meta.label}</span>
                    </Badge>
                    <span className="min-w-0 flex-1 truncate font-mono text-[12px] text-[var(--ai4j-text-secondary)]">
                      {entry.kind === "tool" && entry.toolName ? (
                        <>
                          <span className="font-semibold text-[var(--ai4j-text-primary)]">{entry.toolName}</span>{" "}
                          <span className="text-[var(--ai4j-text-muted)]">{entry.summary.replace(entry.toolName, "").trim() || entry.target || ""}</span>
                        </>
                      ) : entry.toolCallOnly ? (
                        <span className="italic text-[var(--ai4j-text-dim)]">{t("trajectoryView.toolCallOnly")}</span>
                      ) : entry.kind === "user" ? cleanUserSummary(entry) : (entry.summary || entry.source)}
                    </span>
                    {showDuration && entry.durationMs > 0 && <span className="shrink-0 font-mono text-[11px] text-[var(--ai4j-text-dim)]">{formatDuration(entry.durationMs)}</span>}
                  </button>
                </div>
              )
            })
          )}
        </div>
        {inspectorOpen && selectedEntry && (
          <>
            <ResizeHandle edge="grow-left" currentSize={inspectorPane.size} minSize={280} maxSize={680} onResize={inspectorPane.setSize} onReset={inspectorPane.resetSize} />
            <TrajectoryInspectorPane width={inspectorPane.size} selectedEntry={selectedEntry} inspectorTab={inspectorTab} onSelectTab={setInspectorTab} onClose={() => setInspectorOpen(false)} />
          </>
        )}
      </div>
    </div>
  )
}

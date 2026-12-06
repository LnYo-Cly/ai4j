import {
  Brain,
  Clock,
  GitBranch,
  Layers,
  MessageSquare,
  Search,
  Sparkles,
  Wrench,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  cleanUserSummary,
  kindMeta,
  LANE_DEFS,
  normalizeTrajectoryEntries,
  type InspectorTab,
  type KindFilter,
} from "@/components/trajectory/trajectoryHelpers"
import { TrajectoryInspectorPane } from "@/components/trajectory/TrajectoryInspectorPane"
import { Badge } from "@/components/ui/badge"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { cn, formatDuration } from "@/lib/utils"
import type { TrajectoryEntry } from "@/types"

export interface TrajectoryViewProps {
  entries: TrajectoryEntry[]
  onOpenToolTurn?: (entry: TrajectoryEntry) => void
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

  const selectFromMinimap = (entry: TrajectoryEntry) => {
    setSelectedId(entry.id)
    setInspectorOpen(true)
    rowRefs.current[entry.id]?.scrollIntoView({ behavior: "smooth", block: "center" })
  }

  return (
    <div className="flex min-h-0 flex-1 flex-col bg-[var(--ai4j-surface-0)]">
      {/* Quiet Single-Row Toolbar */}
      <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-default)] px-5 py-2">
        <div className="flex items-center gap-3">
          <button
            type="button"
            onClick={() => setShowDuration((v) => !v)}
            className={cn(
              "inline-flex items-center gap-1 text-[12px] transition-colors cursor-pointer",
              showDuration
                ? "font-medium text-[var(--ai4j-text-primary)]"
                : "text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)]",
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
                ? "font-medium text-[var(--ai4j-text-primary)]"
                : "text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)]",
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
                ? "font-medium text-[var(--ai4j-text-primary)]"
                : "text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)]",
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
                ? "font-medium text-[var(--ai4j-text-primary)]"
                : "text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)]",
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
          <Search className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ai4j-text-dim)]" />
          <input
            type="text"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder={t("common.search")}
            className="h-7 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] pr-2.5 pl-8 text-[12px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:bg-[var(--ai4j-surface-0)] focus:outline-none"
          />
        </div>
      </div>

      {/* 5-Lane Swimlane Minimap */}
      <div className="border-b border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-5 py-2">
        <div className="flex items-stretch gap-3">
          <div className="flex w-10 shrink-0 flex-col justify-between gap-[4px] py-1 text-right text-[10px] leading-none text-[var(--ai4j-text-dim)] select-none">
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
              <div className="flex h-[62px] items-center text-[11.5px] text-[var(--ai4j-text-dim)]">
                {t("trajectoryView.minimap.emptyHint")}
              </div>
            ) : (
              <div className="relative min-w-full py-1">
                <div className="pointer-events-none absolute inset-x-0 inset-y-1 flex flex-col justify-between gap-[4px]">
                  {lanes.map((lane) => (
                    <div
                      key={`track-${lane.id}`}
                      className="h-[9px] w-full rounded-[3px] bg-[var(--ai4j-alpha-soft)]"
                    />
                  ))}
                </div>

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
                          isNewTurn && "ml-1.5 border-l border-[var(--ai4j-border-strong)] pl-1.5",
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
                                        ? "opacity-100 ring-2 ring-[var(--ai4j-text-primary)] ring-offset-1 ring-offset-[var(--ai4j-surface-1)] shadow-xs"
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
              const showTurnDivider =
                showTurns &&
                entry.turnNumber > 0 &&
                (!prev || prev.turnNumber !== entry.turnNumber)
              const isSelected = selectedEntry?.id === entry.id

              return (
                <div key={entry.id}>
                  {showTurnDivider && (
                    <div className="my-2 flex items-center gap-2 px-1">
                      <span className="rounded-md bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-accent)]">
                        {t("trajectoryView.turnLabel", { turn: entry.turnNumber })}
                      </span>
                      <div className="h-px flex-1 bg-[var(--ai4j-border-subtle)]" />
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
                        ? "border-l-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]"
                        : "border-l-transparent hover:bg-[var(--ai4j-alpha-subtle)]",
                    )}
                  >
                    <span className="flex w-[64px] shrink-0 items-center justify-end">
                      {entry.requestNumber && isSelected ? (
                        <span className="inline-flex items-center gap-1 whitespace-nowrap rounded-md border border-[var(--ai4j-accent)]/35 bg-[var(--ai4j-accent-soft)] px-1.5 py-[1px] font-mono text-[10px] font-medium text-[var(--ai4j-accent)]">
                          <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ai4j-accent)]" />
                          {t("trajectoryView.requestNumber", { number: entry.requestNumber })}
                        </span>
                      ) : entry.requestNumber ? (
                        <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                          #{entry.requestNumber}
                        </span>
                      ) : (
                        <span className="h-1 w-1 rounded-full bg-[var(--ai4j-border-strong)]" />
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

                    <span className="min-w-0 flex-1 truncate font-mono text-[12px] text-[var(--ai4j-text-secondary)]">
                      {entry.kind === "tool" && entry.toolName ? (
                        <>
                          <span className="font-semibold text-[var(--ai4j-text-primary)]">
                            {entry.toolName}
                          </span>{" "}
                          <span className="text-[var(--ai4j-text-muted)]">
                            {entry.summary.replace(entry.toolName, "").trim() || entry.target || ""}
                          </span>
                        </>
                      ) : entry.toolCallOnly ? (
                        <span className="text-[var(--ai4j-text-dim)] italic">
                          {t("trajectoryView.toolCallOnly")}
                        </span>
                      ) : entry.kind === "user" ? (
                        cleanUserSummary(entry)
                      ) : (
                        entry.summary || entry.source
                      )}
                    </span>

                    {showDuration && entry.durationMs > 0 && (
                      <span className="shrink-0 font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                        {formatDuration(entry.durationMs)}
                      </span>
                    )}
                  </button>
                </div>
              )
            })
          )}
        </div>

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
            <TrajectoryInspectorPane
              width={inspectorPane.size}
              selectedEntry={selectedEntry}
              inspectorTab={inspectorTab}
              onSelectTab={setInspectorTab}
              onClose={() => setInspectorOpen(false)}
            />
          </>
        )}
      </div>
    </div>
  )
}

import {
  Bot,
  ChevronDown,
  ChevronRight,
  Clock,
  Cpu,
  MessageSquare,
  RefreshCw,
  Search,
  ShieldCheck,
  Users,
  X,
} from "lucide-react"
import type { TFunction } from "i18next"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { cn, formatDuration, formatRelativeTime } from "@/lib/utils"
import type { AgentActivityItem, AgentCategory, AgentsSnapshot } from "@/types"

type StatusFilter = "all" | "running" | "completed" | "failed"

export interface MultiAgentDrawerProps {
  open: boolean
  initialTab: AgentCategory
  agents: AgentsSnapshot | null
  onClose: () => void
  onRefresh?: () => void
  onFollowUp?: (prompt: string) => void
}

function normalizeStatus(status: string | undefined): "running" | "completed" | "failed" {
  const s = (status || "").toLowerCase()
  if (s === "running" || s === "in_progress" || s === "active" || s === "pending") return "running"
  if (s === "failed" || s === "error" || s === "cancelled" || s === "rejected") return "failed"
  return "completed"
}

function categoryMeta(category: AgentCategory, t: TFunction) {
  if (category === "team") {
    return {
      shortLabel: t("multiAgentDrawer.categories.team.shortLabel"),
      title: t("multiAgentDrawer.categories.team.title"),
      desc: t("multiAgentDrawer.categories.team.desc"),
      badgeVariant: "blue" as const,
    }
  }
  if (category === "worker") {
    return {
      shortLabel: t("multiAgentDrawer.categories.worker.shortLabel"),
      title: t("multiAgentDrawer.categories.worker.title"),
      desc: t("multiAgentDrawer.categories.worker.desc"),
      badgeVariant: "emerald" as const,
    }
  }
  return {
    shortLabel: t("multiAgentDrawer.categories.subagent.shortLabel"),
    title: t("multiAgentDrawer.categories.subagent.title"),
    desc: t("multiAgentDrawer.categories.subagent.desc"),
    badgeVariant: "violet" as const,
  }
}

function buildFollowUpPrompt(item: AgentActivityItem, t: TFunction): string {
  const cat = categoryMeta(item.category, t).shortLabel
  const ref = item.taskId ? `${item.id} / task:${item.taskId}` : item.id
  return t("multiAgentDrawer.followUpPrompt", { category: cat, label: item.label, ref })
}

export function MultiAgentDrawer({
  open,
  initialTab,
  agents,
  onClose,
  onRefresh,
  onFollowUp,
}: MultiAgentDrawerProps) {
  const { t } = useTranslation()
  const [tab, setTab] = useState<AgentCategory>(initialTab)
  const [statusFilter, setStatusFilter] = useState<StatusFilter>("all")
  const [query, setQuery] = useState("")
  const [expandedIds, setExpandedIds] = useState<Record<string, boolean>>({})

  // Sync tab when parent switches pill
  const [prevInitial, setPrevInitial] = useState(initialTab)
  if (initialTab !== prevInitial) {
    setPrevInitial(initialTab)
    setTab(initialTab)
  }

  const categoryItems = useMemo<AgentActivityItem[]>(() => {
    const list = agents?.activities ?? []
    return list.filter((a) => a.category === tab)
  }, [agents, tab])

  const statusCounts = useMemo(() => {
    let running = 0
    let completed = 0
    let failed = 0
    for (const item of categoryItems) {
      const st = normalizeStatus(item.status)
      if (st === "running") running++
      else if (st === "failed") failed++
      else completed++
    }
    return { all: categoryItems.length, running, completed, failed }
  }, [categoryItems])

  const filteredItems = useMemo<AgentActivityItem[]>(() => {
    const q = query.trim().toLowerCase()
    return categoryItems.filter((item) => {
      if (statusFilter !== "all" && normalizeStatus(item.status) !== statusFilter) {
        return false
      }
      if (!q) return true
      const hay = [
        item.id,
        item.label,
        item.role || "",
        item.summary || "",
        item.outputPreview || "",
        item.error || "",
        item.taskId || "",
        item.runtimeType || "",
        item.runtimeInstanceId || "",
        ...(item.members || []),
      ]
        .join(" ")
        .toLowerCase()
      return hay.includes(q)
    })
  }, [categoryItems, query, statusFilter])

  if (!open) return null

  const subCount = agents?.subagentTotal ?? 0
  const teamCount = agents?.teamTotal ?? 0
  const workerCount = agents?.workerTotal ?? 0
  const subRunning = agents?.subagentRunning ?? 0
  const teamRunning = agents?.teamRunning ?? 0
  const workerRunning = agents?.workerRunning ?? 0
  const activeMeta = categoryMeta(tab, t)

  const toggleExpand = (id: string) => {
    setExpandedIds((prev) => ({ ...prev, [id]: !prev[id] }))
  }

  const hasActiveFilters = statusFilter !== "all" || query.trim().length > 0

  return (
    <aside className="flex w-[400px] shrink-0 flex-col border-l border-zinc-200/80 bg-white dark:border-zinc-800/80 dark:bg-[#111113]">
      {/* Header */}
      <div className="flex items-center justify-between border-b border-zinc-200/75 px-4 py-3 dark:border-zinc-800/80">
        <div className="min-w-0">
          <div className="flex items-center gap-2">
            <span className="text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
              {t("multiAgentDrawer.header.title")}
            </span>
            <span className="inline-flex items-center gap-1 rounded-full bg-zinc-100 px-1.5 py-0.5 text-[10px] font-medium text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
              <ShieldCheck className="h-2.5 w-2.5 text-emerald-500" />
              {t("multiAgentDrawer.header.readOnlyBadge")}
            </span>
          </div>
          <div className="mt-0.5 text-[11px] text-zinc-400">
            {t("multiAgentDrawer.header.subtitle")}
          </div>
        </div>
        <div className="flex shrink-0 items-center gap-1">
          {onRefresh && (
            <button
              type="button"
              onClick={onRefresh}
              title={t("multiAgentDrawer.header.refreshAria")}
              aria-label={t("multiAgentDrawer.header.refreshAria")}
              className="rounded-md p-1 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
            >
              <RefreshCw className="h-3.5 w-3.5" />
            </button>
          )}
          <button
            type="button"
            onClick={onClose}
            className="rounded-md p-1 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
            aria-label={t("multiAgentDrawer.header.closeAria")}
          >
            <X className="h-4 w-4" />
          </button>
        </div>
      </div>

      {/* 3 Strictly Separated Category Tabs */}
      <div className="grid grid-cols-3 gap-1 border-b border-zinc-200/75 bg-zinc-50/70 p-1.5 dark:border-zinc-800/80 dark:bg-zinc-900/50">
        {(
          [
            ["subagent", t("multiAgentDrawer.categories.subagent.title"), subCount, subRunning, Bot, "text-violet-600 dark:text-violet-400"],
            ["team", t("multiAgentDrawer.categories.team.title"), teamCount, teamRunning, Users, "text-blue-600 dark:text-blue-400"],
            ["worker", t("multiAgentDrawer.categories.worker.title"), workerCount, workerRunning, Cpu, "text-emerald-600 dark:text-emerald-400"],
          ] as const
        ).map(([id, label, count, running, Icon, tint]) => {
          const active = tab === id
          return (
            <button
              key={id}
              type="button"
              onClick={() => setTab(id)}
              className={cn(
                "flex items-center justify-center gap-1 rounded-lg px-2 py-1.5 text-[11.5px] transition-colors cursor-pointer",
                active
                  ? "bg-white font-medium text-zinc-900 shadow-2xs dark:bg-zinc-800 dark:text-zinc-100"
                  : "text-zinc-500 hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200",
              )}
            >
              <Icon className={cn("h-3.5 w-3.5 shrink-0", tint)} />
              <span className="truncate">{label}</span>
              <span className="font-mono text-[10.5px] opacity-65">{count}</span>
              {running > 0 && (
                <span
                  title={t("multiAgentDrawer.tabs.runningTooltip", { count: running })}
                  className="h-1.5 w-1.5 shrink-0 rounded-full bg-blue-500 animate-pulse"
                />
              )}
            </button>
          )
        })}
      </div>

      {/* Category Explanation */}
      <div className="border-b border-zinc-100 px-3.5 py-2 text-[11px] text-zinc-500 dark:border-zinc-800/70 dark:text-zinc-400">
        {activeMeta.desc}
      </div>

      {/* Compact Status Filter Bar + Search Input */}
      <div className="space-y-2 border-b border-zinc-200/75 bg-zinc-50/40 px-3 py-2.5 dark:border-zinc-800/80 dark:bg-zinc-900/30">
        <div className="flex items-center gap-1">
          {(
            [
              ["all", t("multiAgentDrawer.filters.all"), statusCounts.all],
              ["running", t("multiAgentDrawer.filters.running"), statusCounts.running],
              ["completed", t("multiAgentDrawer.filters.completed"), statusCounts.completed],
              ["failed", t("multiAgentDrawer.filters.failed"), statusCounts.failed],
            ] as const
          ).map(([id, label, count]) => {
            const active = statusFilter === id
            return (
              <button
                key={id}
                type="button"
                onClick={() => setStatusFilter(id)}
                className={cn(
                  "inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] transition-colors cursor-pointer",
                  active
                    ? "bg-zinc-900 font-medium text-white dark:bg-white/[0.12] dark:text-zinc-50 dark:ring-1 dark:ring-white/[0.1]"
                    : "text-zinc-500 hover:bg-zinc-200/60 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-white/[0.06] dark:hover:text-zinc-200",
                )}
              >
                <span>{label}</span>
                <span className="font-mono text-[10px] opacity-70">{count}</span>
              </button>
            )
          })}
        </div>

        <div className="relative">
          <Search className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-zinc-400" />
          <input
            type="text"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder={t("multiAgentDrawer.filters.searchPlaceholder")}
            className="h-8 w-full rounded-lg border border-zinc-200/85 bg-white pr-7 pl-8 text-[12px] text-zinc-800 placeholder:text-zinc-400 focus:border-blue-400 focus:outline-none dark:border-zinc-800 dark:bg-zinc-950/70 dark:text-zinc-100"
          />
          {query && (
            <button
              type="button"
              onClick={() => setQuery("")}
              aria-label={t("multiAgentDrawer.filters.clearSearchAria")}
              className="absolute top-1/2 right-2 -translate-y-1/2 rounded p-0.5 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
            >
              <X className="h-3 w-3" />
            </button>
          )}
        </div>
      </div>

      {/* Live Activity Feed */}
      <div className="min-h-0 flex-1 space-y-2 overflow-y-auto p-3">
        {categoryItems.length === 0 ? (
          <div className="flex h-52 flex-col items-center justify-center gap-2 rounded-xl border border-dashed border-zinc-200/90 bg-zinc-50/40 px-5 text-center dark:border-zinc-800 dark:bg-zinc-900/25">
            <span className="text-[12.5px] font-medium text-zinc-600 dark:text-zinc-300">
              {t("multiAgentDrawer.empty.noRecords", { category: activeMeta.shortLabel })}
            </span>
            <span className="text-[11px] leading-relaxed text-zinc-400">
              {t("multiAgentDrawer.empty.governanceHint")}
            </span>
            {onFollowUp && (
              <Button
                size="sm"
                variant="outline"
                className="mt-1"
                onClick={() => onFollowUp("")}
              >
                <MessageSquare className="h-3.5 w-3.5" />
                <span>{t("multiAgentDrawer.empty.goToChat")}</span>
              </Button>
            )}
          </div>
        ) : filteredItems.length === 0 ? (
          <div className="flex h-40 flex-col items-center justify-center gap-2 rounded-xl border border-dashed border-zinc-200/80 px-4 text-center text-[12px] text-zinc-400 dark:border-zinc-800">
            <span>{t("multiAgentDrawer.empty.noMatch", { category: activeMeta.shortLabel })}</span>
            {hasActiveFilters && (
              <button
                type="button"
                onClick={() => {
                  setStatusFilter("all")
                  setQuery("")
                }}
                className="text-[11.5px] font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
              >
                {t("multiAgentDrawer.empty.resetFilters")}
              </button>
            )}
          </div>
        ) : (
          filteredItems.map((item) => {
            const st = normalizeStatus(item.status)
            const expanded = Boolean(expandedIds[item.id])
            const startedText = item.startedAtEpochMs
              ? new Date(item.startedAtEpochMs).toLocaleTimeString([], {
                  hour: "2-digit",
                  minute: "2-digit",
                  second: "2-digit",
                })
              : null
            const relTime = formatRelativeTime(item.startedAtEpochMs)
            const detailText = item.outputPreview || item.summary || ""

            return (
              <div
                key={item.id}
                className={cn(
                  "rounded-xl border bg-[#FAFAFB] transition-colors dark:bg-zinc-900/60",
                  expanded
                    ? "border-zinc-300/90 dark:border-zinc-700"
                    : "border-zinc-200/80 hover:border-zinc-300/80 dark:border-zinc-800 dark:hover:border-zinc-700/80",
                )}
              >
                <button
                  type="button"
                  onClick={() => toggleExpand(item.id)}
                  className="w-full p-3 text-left cursor-pointer"
                >
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex min-w-0 items-center gap-1.5">
                      {expanded ? (
                        <ChevronDown className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                      ) : (
                        <ChevronRight className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                      )}
                      <Badge
                        variant={categoryMeta(item.category, t).badgeVariant}
                        className="shrink-0 text-[10px]"
                      >
                        {item.role || item.category}
                      </Badge>
                      <span className="truncate text-[12px] font-medium text-zinc-800 dark:text-zinc-200">
                        {item.label}
                      </span>
                    </div>
                    <span
                      className={cn(
                        "inline-flex shrink-0 items-center gap-1 rounded-full px-1.5 py-0.5 text-[10px] font-medium",
                        st === "running"
                          ? "bg-blue-50 text-blue-600 dark:bg-blue-500/16 dark:text-blue-300"
                          : st === "failed"
                            ? "bg-rose-50 text-rose-600 dark:bg-rose-500/16 dark:text-rose-300"
                            : "bg-emerald-50 text-emerald-700 dark:bg-emerald-500/16 dark:text-emerald-300",
                      )}
                    >
                      {st === "running" && (
                        <span className="h-1.5 w-1.5 rounded-full bg-blue-500 animate-pulse" />
                      )}
                      {st === "running"
                        ? t("multiAgentDrawer.status.running")
                        : st === "failed"
                          ? t("multiAgentDrawer.status.failed")
                          : t("multiAgentDrawer.status.completed")}
                    </span>
                  </div>

                  <div className="mt-1.5 flex flex-wrap items-center gap-x-2.5 gap-y-0.5 pl-5 font-mono text-[10.5px] text-zinc-400">
                    <span>{item.runtimeType || "ai4j-sdk"}</span>
                    {item.taskId && <span>task:{item.taskId}</span>}
                    {item.durationMs !== undefined && item.durationMs > 0 && (
                      <span>{formatDuration(item.durationMs)}</span>
                    )}
                    {relTime && (
                      <span className="inline-flex items-center gap-0.5">
                        <Clock className="h-2.5 w-2.5" />
                        {relTime}
                      </span>
                    )}
                  </div>

                  {!expanded && detailText && (
                    <div className="mt-1.5 line-clamp-2 pl-5 text-[11.5px] leading-relaxed text-zinc-500 dark:text-zinc-400">
                      {detailText}
                    </div>
                  )}

                  {!expanded && item.error && (
                    <div className="mt-1 line-clamp-2 pl-5 text-[11px] text-rose-600 dark:text-rose-400">
                      {item.error}
                    </div>
                  )}
                </button>

                {expanded && (
                  <div className="space-y-2.5 border-t border-zinc-200/75 px-3 py-2.5 text-[11.5px] dark:border-zinc-800">
                    <dl className="grid grid-cols-2 gap-x-3 gap-y-1.5 rounded-lg bg-white/90 p-2 text-[11px] dark:bg-[#0C0C0E]">
                      <div>
                        <dt className="text-zinc-400">{t("multiAgentDrawer.detail.activityId")}</dt>
                        <dd className="truncate font-mono text-zinc-700 dark:text-zinc-200" title={item.id}>
                          {item.id}
                        </dd>
                      </div>
                      <div>
                        <dt className="text-zinc-400">{t("multiAgentDrawer.detail.roleCategory")}</dt>
                        <dd className="truncate text-zinc-700 dark:text-zinc-200">
                          {item.role || "—"} ({item.category})
                        </dd>
                      </div>
                      <div>
                        <dt className="text-zinc-400">{t("multiAgentDrawer.detail.runtime")}</dt>
                        <dd className="truncate font-mono text-zinc-700 dark:text-zinc-200">
                          {item.runtimeType || "ai4j-sdk"}
                          {item.runtimeInstanceId ? ` · ${item.runtimeInstanceId}` : ""}
                        </dd>
                      </div>
                      <div>
                        <dt className="text-zinc-400">{t("multiAgentDrawer.detail.durationStart")}</dt>
                        <dd className="truncate font-mono text-zinc-700 dark:text-zinc-200">
                          {item.durationMs !== undefined && item.durationMs > 0
                            ? formatDuration(item.durationMs)
                            : "—"}
                          {startedText ? ` · ${startedText}` : ""}
                        </dd>
                      </div>
                      {item.taskId && (
                        <div className="col-span-2">
                          <dt className="text-zinc-400">{t("multiAgentDrawer.detail.linkedTask")}</dt>
                          <dd className="truncate font-mono text-zinc-700 dark:text-zinc-200">
                            {item.taskId}
                          </dd>
                        </div>
                      )}
                      {item.members && item.members.length > 0 && (
                        <div className="col-span-2">
                          <dt className="text-zinc-400">{t("multiAgentDrawer.detail.squadMembers")}</dt>
                          <dd className="mt-0.5 flex flex-wrap gap-1">
                            {item.members.map((m) => (
                              <span
                                key={m}
                                className="rounded bg-zinc-100 px-1.5 py-0.5 font-mono text-[10px] text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300"
                              >
                                {m}
                              </span>
                            ))}
                          </dd>
                        </div>
                      )}
                    </dl>

                    {item.steps && item.steps.length > 0 && (
                      <div>
                        <div className="mb-1 text-[10.5px] font-medium text-zinc-400">
                          {t("multiAgentDrawer.detail.steps", { count: item.steps.length })}
                        </div>
                        <div className="flex flex-wrap gap-1">
                          {item.steps.slice(-10).map((st, sIdx) => (
                            <span
                              key={`${item.id}-st-${sIdx}`}
                              className="inline-flex items-center gap-1 rounded-md border border-zinc-200/80 bg-white px-1.5 py-0.5 font-mono text-[10px] text-zinc-600 dark:border-zinc-800 dark:bg-[#0C0C0E] dark:text-zinc-300"
                            >
                              <span
                                className={cn(
                                  "h-1.5 w-1.5 rounded-full",
                                  st.status === "running" ? "animate-pulse bg-blue-500" : "bg-emerald-500",
                                )}
                              />
                              <span>{st.name || st.kind}</span>
                            </span>
                          ))}
                        </div>
                      </div>
                    )}

                    {item.changedFiles && item.changedFiles.length > 0 && (
                      <div>
                        <div className="mb-1 text-[10.5px] font-medium text-zinc-400">
                          {t("multiAgentDrawer.detail.changedFiles")}
                        </div>
                        <div className="flex flex-wrap gap-1">
                          {item.changedFiles.map((fp) => (
                            <span
                              key={fp}
                              className="rounded-md bg-blue-50/80 px-1.5 py-0.5 font-mono text-[10px] text-blue-700 dark:bg-blue-500/16 dark:text-blue-300"
                            >
                              {fp}
                            </span>
                          ))}
                        </div>
                      </div>
                    )}

                    {item.summary && (
                      <div>
                        <div className="mb-1 text-[10.5px] font-medium text-zinc-400">
                          {t("multiAgentDrawer.detail.summary")}
                        </div>
                        <div className="rounded-lg border border-zinc-200/70 bg-white px-2.5 py-2 text-[11.5px] leading-relaxed text-zinc-700 whitespace-pre-wrap dark:border-zinc-800 dark:bg-[#0C0C0E] dark:text-zinc-300">
                          {item.summary}
                        </div>
                      </div>
                    )}

                    {item.outputPreview && (
                      <div>
                        <div className="mb-1 text-[10.5px] font-medium text-zinc-400">
                          {t("multiAgentDrawer.detail.outputPreview")}
                        </div>
                        <div className="max-h-48 overflow-y-auto rounded-lg border border-zinc-200/70 bg-white px-2.5 py-2 font-mono text-[11px] leading-relaxed text-zinc-600 whitespace-pre-wrap dark:border-zinc-800 dark:bg-[#0C0C0E] dark:text-zinc-300">
                          {item.outputPreview}
                        </div>
                      </div>
                    )}

                    {item.error && (
                      <div className="rounded-lg border border-rose-200/80 bg-rose-50/70 px-2.5 py-1.5 text-[11px] text-rose-700 whitespace-pre-wrap dark:border-rose-900/60 dark:bg-rose-500/12 dark:text-rose-300">
                        {item.error}
                      </div>
                    )}
                  </div>
                )}

                {onFollowUp && (
                  <div className="flex items-center justify-end border-t border-zinc-200/60 px-3 py-1.5 dark:border-zinc-800/80">
                    <button
                      type="button"
                      onClick={() => onFollowUp(buildFollowUpPrompt(item, t))}
                      className="inline-flex items-center gap-1 rounded-md px-2 py-0.5 text-[11px] font-medium text-blue-600 transition-colors hover:bg-blue-50 dark:text-blue-400 dark:hover:bg-blue-500/16 cursor-pointer"
                    >
                      <MessageSquare className="h-3 w-3" />
                      <span>{t("multiAgentDrawer.actions.followUpInChat")}</span>
                    </button>
                  </div>
                )}
              </div>
            )
          })
        )}
      </div>
    </aside>
  )
}

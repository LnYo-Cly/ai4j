import {
  Bot,
  ChevronDown,
  ChevronRight,
  Clock,
  Cpu,
  MessageSquare,
  RefreshCw,
  Search,
  Users,
  X,
} from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { OrchestrationCanvas } from "@/components/ai/OrchestrationCanvas"
import { RightDockTeamBoardSection } from "@/components/dock/RightDockTeamBoardSection"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { cn, formatDuration, formatRelativeTime } from "@/lib/utils"
import type {
  ActiveGoal,
  AgentsSnapshot,
  HarnessBlueprint,
  HarnessSquadRun,
  TeamBoardSnapshot,
} from "@/types"

type AgentStatusFilter = "all" | "running" | "completed" | "failed"

function normalizeAgentStatus(status: string | undefined): "running" | "completed" | "failed" {
  const s = (status || "").toLowerCase()
  if (s === "running" || s === "in_progress" || s === "active" || s === "pending") return "running"
  if (s === "failed" || s === "error" || s === "cancelled" || s === "rejected") return "failed"
  return "completed"
}

export interface RightDockAgentsTabProps {
  client: DesktopDaemonClient
  agents: AgentsSnapshot | null
  teamBoard?: TeamBoardSnapshot | null
  agentsViewMode: "canvas" | "list"
  onChangeAgentsViewMode: (mode: "canvas" | "list") => void
  harnessBlueprints: HarnessBlueprint[]
  harnessSquadRuns: HarnessSquadRun[]
  activeGoal?: ActiveGoal | null
  workspaceName?: string
  activeModel?: string
  ledgerBackend?: string
  onRefreshAgents?: () => void
  onFollowUpAgent?: (prompt: string) => void
  onOpenFile: (
    path: string,
    opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean },
  ) => void
}

export function RightDockAgentsTab({
  client,
  agents,
  teamBoard,
  agentsViewMode,
  onChangeAgentsViewMode,
  harnessBlueprints,
  harnessSquadRuns,
  activeGoal,
  workspaceName,
  activeModel,
  ledgerBackend,
  onRefreshAgents,
  onFollowUpAgent,
  onOpenFile,
}: RightDockAgentsTabProps) {
  const { t } = useTranslation()
  const [agentSubTab, setAgentSubTab] = useState<"subagent" | "team" | "worker">("subagent")
  const [agentStatusFilter, setAgentStatusFilter] = useState<AgentStatusFilter>("all")
  const [agentQuery, setAgentQuery] = useState("")
  const [expandedAgentIds, setExpandedAgentIds] = useState<Record<string, boolean>>({})

  const categoryAgentItems = useMemo(
    () => (agents?.activities ?? []).filter((a) => a.category === agentSubTab),
    [agents, agentSubTab],
  )

  const agentStatusCounts = useMemo(() => {
    let running = 0
    let completed = 0
    let failed = 0
    for (const item of categoryAgentItems) {
      const st = normalizeAgentStatus(item.status)
      if (st === "running") running++
      else if (st === "failed") failed++
      else completed++
    }
    return { all: categoryAgentItems.length, running, completed, failed }
  }, [categoryAgentItems])

  const filteredAgentItems = useMemo(() => {
    const q = agentQuery.trim().toLowerCase()
    return categoryAgentItems.filter((item) => {
      if (agentStatusFilter !== "all" && normalizeAgentStatus(item.status) !== agentStatusFilter) {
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
        ...(item.members || []),
      ]
        .join(" ")
        .toLowerCase()
      return hay.includes(q)
    })
  }, [categoryAgentItems, agentQuery, agentStatusFilter])

  return (
    <div
      className={cn(
        agentsViewMode === "canvas" ? "flex h-full min-h-0 flex-col" : "space-y-2.5 p-2.5",
      )}
    >
      {/* Read-Only Governance Header + [Canvas | List] Switch */}
      <div
        className={cn(
          "flex shrink-0 items-center justify-between gap-2",
          agentsViewMode === "canvas"
            ? "border-b border-[var(--ai4j-border-default)] px-2.5 py-2"
            : "",
        )}
      >
        <div className="flex min-w-0 items-center gap-1.5">
          <span className="truncate text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("rightDock.agents.headerTitle")}
          </span>
          <SegmentedControl<"canvas" | "list">
            size="xs"
            value={agentsViewMode}
            onValueChange={onChangeAgentsViewMode}
            options={[
              { value: "canvas", label: t("rightDock.agents.viewCanvas") },
              { value: "list", label: t("rightDock.agents.viewList") },
            ]}
            className="shrink-0"
          />
        </div>
        {onRefreshAgents && (
          <button
            type="button"
            onClick={onRefreshAgents}
            title={t("rightDock.agents.refreshSnapshot")}
            aria-label={t("rightDock.agents.refreshSnapshot")}
            className="shrink-0 rounded p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <RefreshCw className="h-3 w-3" />
          </button>
        )}
      </div>

      {agentsViewMode === "canvas" ? (
        <OrchestrationCanvas
          compact
          agents={agents}
          blueprints={harnessBlueprints}
          squadRuns={harnessSquadRuns}
          activeGoal={activeGoal}
          workspaceName={workspaceName}
          activeModel={activeModel}
          ledgerBackend={ledgerBackend}
          client={client}
          onOpenFile={(p, opts) => onOpenFile(p, opts)}
          onFollowUpAgent={onFollowUpAgent}
        />
      ) : (
        <>
          {/* 3 Strictly Separated Category Tabs */}
          <div className="grid grid-cols-3 gap-1 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-2)] p-0.5">
            {(
              [
                {
                  id: "subagent",
                  label: t("dockWave3.subagentTab"),
                  count: agents?.subagentTotal ?? 0,
                  running: agents?.subagentRunning ?? 0,
                  icon: <Bot className="h-3 w-3 shrink-0 text-violet-500" />,
                },
                {
                  id: "team",
                  label: t("dockWave3.teamTab"),
                  count: agents?.teamTotal ?? 0,
                  running: agents?.teamRunning ?? 0,
                  icon: <Users className="h-3 w-3 shrink-0 text-[var(--ai4j-accent)]" />,
                },
                {
                  id: "worker",
                  label: t("dockWave3.workerTab"),
                  count: agents?.workerTotal ?? 0,
                  running: agents?.workerRunning ?? 0,
                  icon: <Cpu className="h-3 w-3 shrink-0 text-emerald-500" />,
                },
              ] as const
            ).map((tab) => (
              <button
                key={tab.id}
                type="button"
                onClick={() => setAgentSubTab(tab.id)}
                className={cn(
                  "flex items-center justify-center gap-1 rounded-lg px-1.5 py-1 text-[11px] transition-colors cursor-pointer",
                  agentSubTab === tab.id
                    ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs"
                    : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                {tab.icon}
                <span className="truncate">{tab.label}</span>
                <span className="font-mono text-[10px] opacity-65">{tab.count}</span>
                {tab.running > 0 && (
                  <span className="h-1.5 w-1.5 shrink-0 animate-pulse rounded-full bg-[var(--ai4j-accent)]" />
                )}
              </button>
            ))}
          </div>

          {/* Status Filter Pills + Search Box */}
          <div className="space-y-1.5">
            <div className="flex flex-wrap items-center gap-1">
              {(
                [
                  ["all", t("common.all"), agentStatusCounts.all],
                  ["running", t("common.running"), agentStatusCounts.running],
                  ["completed", t("common.completed"), agentStatusCounts.completed],
                  ["failed", t("common.failed"), agentStatusCounts.failed],
                ] as const
              ).map(([id, label, count]) => (
                <button
                  key={id}
                  type="button"
                  onClick={() => setAgentStatusFilter(id)}
                  className={cn(
                    "inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[10.5px] transition-colors cursor-pointer",
                    agentStatusFilter === id
                      ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]"
                      : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                  )}
                >
                  <span>{label}</span>
                  <span className="font-mono text-[9.5px] opacity-70">{count}</span>
                </button>
              ))}
            </div>
            <div className="relative">
              <Search className="pointer-events-none absolute top-1/2 left-2 h-3 w-3 -translate-y-1/2 text-[var(--ai4j-text-dim)]" />
              <input
                type="text"
                value={agentQuery}
                onChange={(e) => setAgentQuery(e.target.value)}
                placeholder={t("rightDock.agents.searchPlaceholder")}
                className="h-7 w-full rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] pr-6 pl-7 text-[11.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:outline-none"
              />
              {agentQuery && (
                <button
                  type="button"
                  onClick={() => setAgentQuery("")}
                  aria-label={t("common.clearSearch")}
                  className="absolute top-1/2 right-1.5 -translate-y-1/2 rounded p-0.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  <X className="h-3 w-3" />
                </button>
              )}
            </div>
          </div>

          {categoryAgentItems.length === 0 ? (
            <div className="flex flex-col items-center gap-2 rounded-xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-4 py-6 text-center">
              <span className="text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
                {t("rightDock.agents.emptyCategoryTitle")}
              </span>
              <span className="text-[11px] leading-relaxed text-[var(--ai4j-text-dim)]">
                {t("rightDock.agents.emptyCategoryDesc")}
              </span>
              {onFollowUpAgent && (
                <button
                  type="button"
                  onClick={() => onFollowUpAgent("")}
                  className="mt-1 inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1 text-[11px] font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  <MessageSquare className="h-3 w-3" />
                  <span>{t("rightDock.agents.goToChat")}</span>
                </button>
              )}
            </div>
          ) : filteredAgentItems.length === 0 ? (
            <div className="flex flex-col items-center gap-1.5 rounded-xl border border-dashed border-[var(--ai4j-border-default)] p-4 text-center text-xs text-[var(--ai4j-text-dim)]">
              <span>{t("rightDock.agents.noMatchingActivity")}</span>
              <button
                type="button"
                onClick={() => {
                  setAgentStatusFilter("all")
                  setAgentQuery("")
                }}
                className="text-[11px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
              >
                {t("rightDock.agents.resetFilters")}
              </button>
            </div>
          ) : (
            <div className="space-y-2">
              {filteredAgentItems.map((act) => {
                const st = normalizeAgentStatus(act.status)
                const expanded = Boolean(expandedAgentIds[act.id])
                const relTime = formatRelativeTime(act.startedAtEpochMs)
                return (
                  <div
                    key={act.id}
                    className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-xs transition-colors"
                  >
                    <button
                      type="button"
                      onClick={() =>
                        setExpandedAgentIds((prev) => ({ ...prev, [act.id]: !prev[act.id] }))
                      }
                      className="w-full p-2.5 text-left cursor-pointer"
                    >
                      <div className="flex items-center justify-between gap-2">
                        <div className="flex min-w-0 items-center gap-1.5">
                          {expanded ? (
                            <ChevronDown className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
                          ) : (
                            <ChevronRight className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
                          )}
                          <span className="truncate font-medium text-[var(--ai4j-text-primary)]">
                            {act.label}
                          </span>
                        </div>
                        <span
                          className={cn(
                            "inline-flex shrink-0 items-center gap-1 rounded-full px-1.5 py-0.5 text-[10px] font-medium",
                            st === "running"
                              ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                              : st === "failed"
                                ? "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]"
                                : "bg-emerald-500/15 text-emerald-700 dark:text-emerald-300",
                          )}
                        >
                          {st === "running" && (
                            <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-[var(--ai4j-accent)]" />
                          )}
                          {st === "running"
                            ? t("common.running")
                            : st === "failed"
                              ? t("common.failed")
                              : t("common.completed")}
                        </span>
                      </div>
                      <div className="mt-1 flex flex-wrap items-center gap-x-2 gap-y-0.5 pl-4 font-mono text-[10px] text-[var(--ai4j-text-dim)]">
                        <span>{act.runtimeType || "ai4j-sdk"}</span>
                        {act.taskId && (
                          <span>{t("dockWave3.taskBadge", { id: act.taskId })}</span>
                        )}
                        {act.durationMs !== undefined && act.durationMs > 0 && (
                          <span>{formatDuration(act.durationMs)}</span>
                        )}
                        {relTime && (
                          <span className="inline-flex items-center gap-0.5">
                            <Clock className="h-2.5 w-2.5" />
                            {relTime}
                          </span>
                        )}
                      </div>
                      {!expanded && (act.outputPreview || act.summary) && (
                        <div className="mt-1 line-clamp-2 pl-4 text-[11px] text-[var(--ai4j-text-muted)]">
                          {act.outputPreview || act.summary}
                        </div>
                      )}
                    </button>

                    {expanded && (
                      <div className="space-y-2 border-t border-[var(--ai4j-border-subtle)] px-2.5 py-2 text-[11px]">
                        <div className="grid grid-cols-2 gap-1.5 rounded-lg bg-[var(--ai4j-surface-0)] p-2 font-mono text-[10px]">
                          <div className="truncate text-[var(--ai4j-text-muted)]" title={act.id}>
                            {t("dockWave3.idLabel")}{" "}
                            <span className="text-[var(--ai4j-text-primary)]">{act.id}</span>
                          </div>
                          <div className="truncate text-[var(--ai4j-text-muted)]">
                            {t("rightDock.agents.roleLabel")}{" "}
                            <span className="text-[var(--ai4j-text-primary)]">
                              {act.role || act.category}
                            </span>
                          </div>
                        </div>
                        {act.summary && (
                          <div className="rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2 py-1.5 text-[11px] text-[var(--ai4j-text-secondary)] whitespace-pre-wrap">
                            {act.summary}
                          </div>
                        )}
                        {act.outputPreview && (
                          <div className="max-h-40 overflow-y-auto rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2 py-1.5 font-mono text-[10.5px] text-[var(--ai4j-text-secondary)] whitespace-pre-wrap">
                            {act.outputPreview}
                          </div>
                        )}
                        {act.error && (
                          <div className="rounded-lg border border-rose-500/30 bg-[var(--ai4j-danger-soft)] px-2 py-1.5 text-[10.5px] text-[var(--ai4j-danger)] whitespace-pre-wrap">
                            {act.error}
                          </div>
                        )}
                      </div>
                    )}

                    {onFollowUpAgent && (
                      <div className="flex items-center justify-end border-t border-[var(--ai4j-border-subtle)] px-2.5 py-1">
                        <button
                          type="button"
                          onClick={() =>
                            onFollowUpAgent(
                              t("rightDock.agents.followUpPrompt", {
                                category: act.category,
                                label: act.label,
                                id: act.id,
                              }),
                            )
                          }
                          className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"
                        >
                          <MessageSquare className="h-3 w-3" />
                          <span>{t("rightDock.agents.followUpInChat")}</span>
                        </button>
                      </div>
                    )}
                  </div>
                )
              })}
            </div>
          )}

          {teamBoard && (teamBoard.enabled || teamBoard.tasks.length > 0) && (
            <RightDockTeamBoardSection teamBoard={teamBoard} />
          )}
        </>
      )}
    </div>
  )
}

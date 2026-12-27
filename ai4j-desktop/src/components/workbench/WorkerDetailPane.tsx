import { AlertCircle, ArrowUp, Bot, Copy, ChevronLeft, Columns2, Cpu, FileDiff, FolderGit2, GitBranch, Loader2, Lock, MessageSquare, MessageSquarePlus, Plus, RefreshCw, Search, Send, Users, X } from "lucide-react"
import { lazy, Suspense, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { InlineTokenComposer, type InlineComposerSnapshot, type InlineTokenComposerHandle } from "@/components/ai/InlineTokenComposer"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { AgentCliIcon } from "@/components/control-plane/AgentCliIcon"
import { Badge } from "@/components/ui/badge"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { WorkerViewSelector } from "./WorkerViewSelector"
import { AgentChannelTimeline } from "@/components/workbench/AgentChannelTimeline"
import { AgentLoopFoldBlock, mapWorkerStepsToLoopSteps, type AgentLoopStep } from "@/components/workbench/AgentLoopFoldBlock"
import { cn, formatDuration, formatRelativeTime } from "@/lib/utils"
import { normalizeWorkerStatus, resolveAgentEntityKind, resolveWorkerExecution, resolveWorkerLockedModel, type NormalizedWorkerStatus } from "@/lib/workerRouting"
import type { ActiveGoal, AgentActivityItem, AgentsSnapshot, HarnessBlueprint, HarnessOverview, HarnessSquadRun } from "@/types"

const OrchestrationCanvas = lazy(() => import("@/components/ai/OrchestrationCanvas").then((m) => ({ default: m.OrchestrationCanvas })))

export type WorkerPaneViewMode = "detail" | "list" | "canvas" | "channel"
type StatusFilter = "all" | NormalizedWorkerStatus

export interface WorkerDetailPaneProps {
  client: Pick<DesktopDaemonClient, "steerExecution"> & Partial<Pick<DesktopDaemonClient, "dispatchWorker">>
  agents: AgentsSnapshot | null; selectedWorkerId?: string | null
  onSelectWorkerId?: (workerId: string | null) => void; initialViewMode?: WorkerPaneViewMode
  viewMode?: WorkerPaneViewMode; onViewModeChange?: (mode: WorkerPaneViewMode) => void; hideToolbar?: boolean
  harnessOverview?: HarnessOverview | null; harnessBlueprints?: HarnessBlueprint[]; harnessSquadRuns?: HarnessSquadRun[]
  activeGoal?: ActiveGoal | null; workspaceName?: string; activeModel?: string; liveStreamText?: string; onRefreshAgents?: () => void; onFollowUpAgent?: (prompt: string) => void
  onOpenWorkerPane?: (worker: AgentActivityItem) => void
  onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean }) => void; onToast?: (msg: string) => void
}

const catIcon = (act: Pick<AgentActivityItem, "category" | "runtimeType" | "runtimeInstanceId" | "label" | "role"> & {
  agentId?: string
  targetModel?: string
  command?: string
  clientKind?: string
  identityPlan?: { acpCommand?: string }
}) => {
  if (act.category === "team") return <Users className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
  if (act.category === "subagent") return <Bot className="h-3.5 w-3.5 shrink-0 text-violet-500" />
  if (act.runtimeType || act.runtimeInstanceId || act.agentId || act.command || act.identityPlan?.acpCommand) {
    return (
      <AgentCliIcon
        className="h-3.5 w-3.5 shrink-0"
        runtimeType={act.runtimeType}
        clientKind={act.clientKind}
        command={act.command || act.identityPlan?.acpCommand}
        id={act.runtimeInstanceId || act.agentId}
        name={act.label || act.role}
        providerId={act.targetModel}
      />
    )
  }
  return <Cpu className="h-3.5 w-3.5 shrink-0 text-emerald-500" />
}
const clockHHMM = () => new Date().toTimeString().slice(0, 5)

function StatusBadge({ status, spin, className }: { status: NormalizedWorkerStatus; spin?: boolean; className?: string }) {
  const { t } = useTranslation()
  return <Badge variant={status === "running" ? "blue" : status === "failed" ? "rose" : "emerald"} className={className}>{spin && status === "running" && <Loader2 className="h-2.5 w-2.5 animate-spin" />}{t(`common.${status}`)}</Badge>
}

export function WorkerDetailPane(p: WorkerDetailPaneProps) {
  const { t } = useTranslation()
  const activities = p.agents?.activities ?? []
  const initialViewMode = p.initialViewMode ?? "detail"
  const [internalViewMode, setInternalViewMode] = useState<WorkerPaneViewMode>(initialViewMode)
  const viewMode = p.viewMode ?? internalViewMode
  const setViewMode = (next: WorkerPaneViewMode) => {
    if (p.viewMode === undefined) setInternalViewMode(next)
    p.onViewModeChange?.(next)
  }
  const [activeId, setActiveId] = useState<string | null>(p.selectedWorkerId ?? null)
  const [listFilter, setListFilter] = useState<{ status: StatusFilter; query: string }>({ status: "all", query: "" })
  const [steer, setSteer] = useState<{ draft: string; busy: boolean; error: string | null }>({ draft: "", busy: false, error: null })
  const [dispatchBar, setDispatchBar] = useState<{ open: boolean; draft: string; busy: boolean }>({ open: false, draft: "", busy: false })
  const [sentSteers, setSentSteers] = useState<Record<string, Array<{ id: string; text: string; timestamp: string }>>>({})
  const [nowMs, setNowMs] = useState(() => Date.now())
  const composerRef = useRef<InlineTokenComposerHandle | null>(null)
  const prevSelRef = useRef(p.selectedWorkerId ?? null)

  useEffect(() => {
    if (p.viewMode === undefined) setInternalViewMode(initialViewMode)
  }, [initialViewMode, p.viewMode])
  useEffect(() => {
    const next = p.selectedWorkerId ?? null
    const prev = prevSelRef.current
    prevSelRef.current = next
    if (next && next !== prev) {
      setActiveId(next)
      if (p.viewMode === undefined) setInternalViewMode("detail")
      p.onViewModeChange?.("detail")
    }
  }, [p.selectedWorkerId, p.viewMode, p.onViewModeChange])

  const worker: AgentActivityItem | null = !activities.length ? null : (activeId ? activities.find((a) => a.id === activeId) : undefined) ?? activities.find((a) => normalizeWorkerStatus(a.status) === "running") ?? activities[0]
  const status = worker ? normalizeWorkerStatus(worker.status) : "completed"
  const isRunning = Boolean(worker && status === "running")
  const resolvedExec = useMemo(() => resolveWorkerExecution(worker, p.harnessOverview ?? null), [worker, p.harnessOverview])
  const lockedModel = useMemo(() => resolveWorkerLockedModel(worker, p.harnessOverview?.runtimes ?? [], p.activeModel), [worker, p.harnessOverview?.runtimes, p.activeModel])
  const canSteer = Boolean(isRunning && resolvedExec.executionId)
  const worktreePath = useMemo(() => {
    const direct = (worker as { worktreePath?: string | null } | null)?.worktreePath
    if (direct?.trim()) return direct.trim()
    const execWt = (resolvedExec.execution as { worktreePath?: string | null } | null | undefined)?.worktreePath
    if (execWt?.trim()) return execWt.trim()
    if (worker?.taskId) {
      const tk = (p.harnessOverview?.tasks ?? []).find((t) => t.taskId === worker.taskId)
      const metaWt = typeof tk?.metadata?.worktreePath === "string" ? tk.metadata.worktreePath.trim() : ""
      if (metaWt) return metaWt
      if (tk?.packagePath?.trim()) return tk.packagePath.trim()
    }
    return null
  }, [worker, resolvedExec.execution, p.harnessOverview?.tasks])

  const handleQuickDispatchWorker = async () => {
    const text = dispatchBar.draft.trim()
    if (!text || !p.client.dispatchWorker || dispatchBar.busy) return
    setDispatchBar((prev) => ({ ...prev, busy: true }))
    try {
      await p.client.dispatchWorker({ taskId: worker?.taskId ?? undefined, instructions: text, worktree: true, async: true })
      setDispatchBar({ open: false, draft: "", busy: false })
      p.onToast?.(t("ade.workerDispatchSent"))
      p.onRefreshAgents?.()
    } catch (err) {
      setDispatchBar((prev) => ({ ...prev, busy: false }))
      p.onToast?.(err instanceof Error ? err.message : String(err))
    }
  }

  useEffect(() => {
    setSteer((prev) => ({ ...prev, draft: "", error: null }))
    composerRef.current?.clear()
  }, [worker?.id])
  useEffect(() => {
    if (!isRunning) return
    const timer = window.setInterval(() => setNowMs(Date.now()), 1000)
    return () => window.clearInterval(timer)
  }, [isRunning])

  const startedAtMs = worker?.startedAtEpochMs ?? worker?.startedAtMs
  const elapsedSec = isRunning && startedAtMs ? Math.max(0, Math.floor((nowMs - startedAtMs) / 1000)) : undefined
  const workerSteers = worker ? (sentSteers[worker.id] ?? []) : []
  const loopSteps = useMemo<AgentLoopStep[]>(() => (worker ? [...mapWorkerStepsToLoopSteps(worker.steps ?? []), ...workerSteers.map((st): AgentLoopStep => ({ id: st.id, kind: "steer", text: st.text, timestamp: st.timestamp }))] : []), [worker, workerSteers])

  const selectWorker = (workerId: string) => {
    setActiveId(workerId)
    p.onSelectWorkerId?.(workerId)
    setViewMode("detail")
  }

  const handleSendSteer = async () => {
    const text = (composerRef.current?.getSnapshot().inlineText ?? steer.draft).trim()
    if (!worker || !canSteer || !resolvedExec.executionId || !text || steer.busy) return
    setSteer((prev) => ({ ...prev, busy: true, error: null }))
    try {
      await p.client.steerExecution(resolvedExec.executionId, text, resolvedExec.version)
      setSentSteers((prev) => ({ ...prev, [worker.id]: [...(prev[worker.id] ?? []), { id: `steer-${Date.now()}`, text, timestamp: clockHHMM() }] }))
      setSteer({ draft: "", busy: false, error: null })
      composerRef.current?.clear()
      p.onToast?.(t("overviewPanel.workerSteerSent"))
      p.onRefreshAgents?.()
    } catch (err) { setSteer((prev) => ({ ...prev, busy: false, error: err instanceof Error ? err.message : String(err) })) }
  }

  const handleChannelDirectSteer = async (target: AgentActivityItem, text: string) => {
    const exec = resolveWorkerExecution(target, p.harnessOverview ?? null)
    if (!exec.executionId) return
    try {
      await p.client.steerExecution(exec.executionId, text, exec.version)
      setSentSteers((prev) => ({ ...prev, [target.id]: [...(prev[target.id] ?? []), { id: `steer-${Date.now()}`, text, timestamp: clockHHMM() }] }))
      p.onToast?.(t("overviewPanel.workerSteerSent"))
      p.onRefreshAgents?.()
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err)
      p.onToast?.(msg)
      throw err
    }
  }

  const counts = { all: activities.length, running: 0, completed: 0, failed: 0 }
  for (const a of activities) counts[normalizeWorkerStatus(a.status)] += 1
  const q = listFilter.query.trim().toLowerCase()
  const filtered = activities.filter((a) => (listFilter.status === "all" || normalizeWorkerStatus(a.status) === listFilter.status) && (!q || [a.id, a.label, a.role || "", a.summary || "", a.taskId || "", a.runtimeInstanceId || "", a.runtimeType || ""].join(" ").toLowerCase().includes(q)))
  const lastStepAt = isRunning ? worker?.steps?.reduce((latest, step) => Math.max(latest, step.ts ?? 0), 0) : undefined
  const outputText = (p.liveStreamText || worker?.liveOutput || worker?.outputPreview || "").trim()
  const entityMeta = resolveAgentEntityKind(worker)
  const fullLabel = worker?.label || worker?.role || worker?.id || ""
  const displayLabel = entityMeta.isolatedWorktree ? fullLabel.replace(/ · wt\]$/, "]") : fullLabel
  const taskId = worker?.taskId
  const copyTask = async () => {
    if (!taskId) return
    try {
      await navigator.clipboard.writeText(taskId)
      p.onToast?.(t("common.copied"))
    } catch {
      p.onToast?.(t("common.copyFailed"))
    }
  }

  return (
    <div data-testid="worker-detail-pane" data-view-mode={viewMode} className="flex h-full min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      {!p.hideToolbar && (
        <div className="flex shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
          <WorkerViewSelector value={viewMode} onChange={setViewMode} count={activities.length} />
          <div className="flex shrink-0 items-center gap-1">
            {p.client.dispatchWorker && (
              <button type="button" data-testid="worker-quick-dispatch-btn" onClick={() => setDispatchBar((prev) => ({ ...prev, open: !prev.open }))} className="inline-flex h-6 cursor-pointer items-center gap-1 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 font-mono text-xs text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]">
                <Plus className="h-3 w-3" /><span>{t("ade.workerQuickDispatch")}</span>
              </button>
            )}
            {p.onRefreshAgents && <button type="button" onClick={p.onRefreshAgents} title={t("common.refresh")} aria-label={t("common.refresh")} className="shrink-0 cursor-pointer rounded-md p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><RefreshCw className="h-3.5 w-3.5" /></button>}
          </div>
        </div>
      )}
      {dispatchBar.open && p.client.dispatchWorker && (
        <div data-testid="worker-dispatch-form" className="flex shrink-0 items-center gap-1.5 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-xs">
          <input type="text" data-testid="worker-dispatch-input" value={dispatchBar.draft} onChange={(e) => setDispatchBar((prev) => ({ ...prev, draft: e.target.value }))} onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); void handleQuickDispatchWorker() } }} placeholder={t("ade.workerDispatchPlaceholder")} className="h-7 min-w-0 flex-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 text-xs text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:outline-none" />
          <button type="button" data-testid="worker-dispatch-submit-btn" disabled={!dispatchBar.draft.trim() || dispatchBar.busy} onClick={() => void handleQuickDispatchWorker()} className="inline-flex h-7 shrink-0 cursor-pointer items-center gap-1 rounded-lg bg-[var(--ai4j-accent)] px-2.5 font-medium text-[var(--ai4j-accent-fg)] transition-opacity hover:opacity-90 disabled:opacity-50">
            {dispatchBar.busy ? <Loader2 className="h-3 w-3 animate-spin" /> : <Send className="h-3 w-3" />}<span>{t("ade.workerDispatchSubmit")}</span>
          </button>
        </div>
      )}
      {viewMode === "canvas" ? (
        <Suspense fallback={<div className="flex flex-1 items-center justify-center text-[13px] text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}>
          <OrchestrationCanvas compact agents={p.agents} blueprints={p.harnessBlueprints ?? []} squadRuns={p.harnessSquadRuns ?? []} activeGoal={p.activeGoal} workspaceName={p.workspaceName} activeModel={p.activeModel} selectedWorkerId={worker?.id ?? null} onSelectWorker={selectWorker} onOpenFile={p.onOpenFile} onFollowUpAgent={p.onFollowUpAgent} />
        </Suspense>
      ) : viewMode === "channel" ? (
        <AgentChannelTimeline activities={activities} harnessOverview={p.harnessOverview} sentSteers={sentSteers} selectedWorkerId={worker?.id ?? null} onSelectWorker={selectWorker} onSendDirectSteer={handleChannelDirectSteer} />
      ) : viewMode === "list" ? (
        <div className="flex min-h-0 flex-1 flex-col overflow-hidden text-[13px]">
          <div className="shrink-0 space-y-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2.5">
            <div className="flex flex-wrap items-center gap-1">
              {(["all", "running", "completed", "failed"] as const).map((id) => (
                <button key={id} type="button" onClick={() => setListFilter((f) => ({ ...f, status: id }))} className={cn("inline-flex cursor-pointer items-center gap-1 rounded-md px-2 py-0.5 transition-colors", listFilter.status === id ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]")}><span>{t(`common.${id}`)}</span><span className="font-mono opacity-75">{counts[id]}</span></button>
              ))}
            </div>
            <div className="relative">
              <Search className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ai4j-text-dim)]" />
              <input type="text" value={listFilter.query} onChange={(e) => setListFilter((f) => ({ ...f, query: e.target.value }))} placeholder={t("overviewPanel.workerSearchPlaceholder")} className="h-7 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] pr-6 pl-8 text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:outline-none" />
              {listFilter.query && <button type="button" onClick={() => setListFilter((f) => ({ ...f, query: "" }))} aria-label={t("common.clearSearch")} className="absolute top-1/2 right-1.5 -translate-y-1/2 cursor-pointer rounded p-0.5 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)]"><X className="h-3 w-3" /></button>}
            </div>
          </div>
          <div className="min-h-0 flex-1 space-y-1.5 overflow-y-auto p-3">
            {filtered.length === 0 ? <div className="rounded-xl border border-dashed border-[var(--ai4j-border-default)] px-4 py-8 text-center text-[var(--ai4j-text-dim)]">{t(activities.length === 0 ? "overviewPanel.workerSlotEmpty" : "overviewPanel.workerNoMatches")}</div> : filtered.map((act) => {
              const lm = resolveWorkerLockedModel(act, p.harnessOverview?.runtimes ?? [], p.activeModel)
              const kind = resolveAgentEntityKind(act)
              return (
                <button key={act.id} type="button" data-testid={`worker-list-item-${act.id}`} onClick={() => selectWorker(act.id)} className={cn("w-full cursor-pointer rounded-xl border p-2.5 text-left transition-colors", worker?.id === act.id ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]/40" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] hover:border-[var(--ai4j-border-strong)]")}>
                  <div className="flex items-center justify-between gap-2"><span className="flex min-w-0 items-center gap-1.5">{catIcon(act)}<span className="truncate text-[13px] font-medium">{act.label || act.id}</span></span><StatusBadge status={normalizeWorkerStatus(act.status)} /></div>
                  <div className="mt-1 flex flex-wrap items-center gap-x-2 gap-y-0.5 font-mono text-[var(--ai4j-text-dim)]"><span className="inline-flex items-center gap-0.5 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[var(--ai4j-text-secondary)]">{kind.isolatedWorktree && <GitBranch className="h-2.5 w-2.5 shrink-0" />}<span>{t(kind.labelKey)}</span></span><span className="truncate">{lm.label}</span>{act.taskId && <span>{act.taskId}</span>}{act.durationMs && act.durationMs > 0 ? <span>{formatDuration(act.durationMs)}</span> : null}</div>
                  {(act.outputPreview || act.summary) && <p className="mt-1 line-clamp-2 text-[var(--ai4j-text-muted)]">{act.outputPreview || act.summary}</p>}
                </button>
              )
            })}
          </div>
        </div>
      ) : !worker ? (
        <div className="flex flex-1 flex-col items-center justify-center gap-2 p-6 text-center text-[13px] text-[var(--ai4j-text-dim)]"><Bot className="h-6 w-6 opacity-60" /><span>{t("overviewPanel.workerSlotEmpty")}</span></div>
      ) : (
        <>
          <div className="flex shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-3 py-2">
            <div className="flex min-w-0 items-center gap-2">
              {activities.length > 1 && <button type="button" onClick={() => setViewMode("list")} title={t("overviewPanel.workerBackToList")} aria-label={t("overviewPanel.workerBackToList")} className="flex h-6 w-6 shrink-0 cursor-pointer items-center justify-center rounded-md text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><ChevronLeft className="h-3.5 w-3.5" /></button>}
              {catIcon(worker)}
              <div className="min-w-0">
                <div className="flex items-center gap-1.5">
                  <span title={fullLabel} className="truncate text-[14px] font-semibold leading-tight text-[var(--ai4j-text-primary)]">{displayLabel}</span>
                  <span data-testid="worker-detail-entity-kind" className="inline-flex shrink-0 items-center gap-0.5 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-xs text-[var(--ai4j-text-secondary)]">{entityMeta.isolatedWorktree && <GitBranch className="h-2.5 w-2.5 shrink-0" />}<span>{t(entityMeta.labelKey)}</span></span>
                </div>
                <div className="mt-0.5 flex flex-wrap items-center gap-x-1.5 gap-y-0.5 font-mono text-xs text-[var(--ai4j-text-dim)]">
                  {worktreePath && (
                    <span data-testid="worker-worktree-badge" title={worktreePath} className="inline-flex max-w-[220px] items-center gap-1 truncate rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[var(--ai4j-text-secondary)]">
                      <FolderGit2 className="h-3 w-3 shrink-0" />
                      <span className="truncate">{worktreePath}</span>
                    </span>
                  )}
                  {taskId && (
                    <button type="button" title={taskId} data-testid="worker-copy-task" onClick={copyTask}
                      aria-label={t("common.copy") + " " + taskId}
                      className="inline-flex cursor-pointer items-center gap-1 hover:text-[var(--ai4j-text-primary)]">
                      {taskId.replace(/^(task_[a-f0-9]{8})[a-f0-9]+$/i, "$1…")}<Copy className="size-3" />
                    </button>
                  )}
                  {worker.durationMs && worker.durationMs > 0 ? <><span>{formatDuration(worker.durationMs)}</span></> : null}
                  {startedAtMs && <><span>{formatRelativeTime(startedAtMs)}</span></>}
                </div>
              </div>
            </div>
            <div className="flex shrink-0 items-center gap-1.5">
              {!p.hideToolbar && p.onOpenWorkerPane && (
                <button type="button" data-testid="worker-open-in-pane-btn" title={t("panes.openWorkerInPane")} aria-label={t("panes.openWorkerInPane")} onClick={() => p.onOpenWorkerPane?.(worker)} className="flex h-6 w-6 cursor-pointer items-center justify-center rounded-md text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
                  <Columns2 className="h-3.5 w-3.5" />
                </button>
              )}
              <StatusBadge status={status} spin className="shrink-0" />
            </div>
          </div>
          <div data-testid="worker-transcript" className="min-h-0 flex-1 space-y-3 overflow-x-hidden overflow-y-auto px-3 py-3 text-[13px] sm:px-3.5">
            {worker.summary && <div className="ml-auto max-w-[92%] rounded-2xl bg-[var(--ai4j-surface-2)] px-3.5 py-2 leading-relaxed text-[var(--ai4j-text-primary)]"><div className="mb-0.5 font-medium text-[var(--ai4j-text-dim)]">{t("overviewPanel.workerTaskPrompt")}</div><div className="whitespace-pre-wrap break-words">{worker.summary}</div></div>}
            {lastStepAt ? <div data-testid="worker-last-step" className="text-xs tabular-nums text-[var(--ai4j-text-muted)]">{t("overviewPanel.workerLastStep", { time: new Date(lastStepAt).toLocaleTimeString() })}</div> : null}
            <AgentLoopFoldBlock steps={loopSteps} running={isRunning} liveTitle={isRunning && loopSteps.length === 0 ? t(outputText ? "overviewPanel.workerHasOutput" : "overviewPanel.workerWaitingOutput") : undefined} elapsedSec={elapsedSec} totalDurationMs={worker.durationMs} onOpenFile={p.onOpenFile} />
            {workerSteers.map((st) => <div key={st.id} data-testid="worker-steer-sent-item" className="ml-auto flex max-w-[92%] items-start gap-1.5 rounded-2xl border border-blue-500/25 bg-blue-500/10 px-3 py-1.5 text-[var(--ai4j-text-primary)]"><MessageSquarePlus className="mt-0.5 h-3.5 w-3.5 shrink-0 text-blue-500" /><span className="min-w-0 flex-1 whitespace-pre-wrap break-words">{st.text}</span><span className="shrink-0 font-mono text-[var(--ai4j-text-dim)]">{st.timestamp}</span></div>)}
            {outputText ? <div data-testid="worker-output-prose" className="min-w-0 text-[14px] leading-relaxed text-[var(--ai4j-text-primary)]"><MarkdownRenderer content={outputText} streaming={isRunning} onOpenFile={p.onOpenFile} /></div> : !isRunning && loopSteps.length === 0 && !worker.error ? <div className="py-4 text-center text-[var(--ai4j-text-dim)]">{t("overviewPanel.workerNoOutput")}</div> : null}
            {worker.changedFiles && worker.changedFiles.length > 0 && (
              <div className="space-y-1.5 pt-1">
                <div className="flex items-center gap-1 font-medium text-[var(--ai4j-text-dim)]"><FileDiff className="h-3 w-3" /><span>{t("overviewPanel.workerChangedFiles")}</span></div>
                <div className="flex flex-wrap gap-1.5">{worker.changedFiles.map((fp) => <button key={fp} type="button" onClick={() => p.onOpenFile?.(fp, { preferDiff: true })} className="inline-flex max-w-full cursor-pointer items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 py-1 font-mono text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-accent)] hover:text-[var(--ai4j-text-primary)]"><WorkspaceFileIcon fileName={fp} className="h-3.5 w-3.5 shrink-0" /><span className="max-w-[200px] truncate">{fp}</span></button>)}</div>
              </div>
            )}
            {(worker.error || steer.error) && <div className="flex items-start gap-2 rounded-xl border border-rose-500/30 bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[var(--ai4j-danger)]"><AlertCircle className="mt-0.5 h-3.5 w-3.5 shrink-0" /><span className="min-w-0 flex-1 whitespace-pre-wrap break-words">{steer.error || worker.error}</span></div>}
          </div>
          <div className="shrink-0 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-2.5">
            <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 pt-2.5 pb-2 transition-colors focus-within:border-[var(--ai4j-accent)] focus-within:ring-2 focus-within:ring-[var(--ai4j-accent-soft)] sm:px-3">
              <InlineTokenComposer ref={composerRef} minRows={1} disabled={!canSteer || steer.busy} placeholder={t(canSteer ? "overviewPanel.workerSteerPlaceholder" : "overviewPanel.workerSteerReadonlyPlaceholder")} onOpenFile={p.onOpenFile} onSnapshotChange={(snap: InlineComposerSnapshot) => setSteer((prev) => ({ ...prev, draft: snap.inlineText }))} onKeyDown={(e) => {
                if (e.key === "Enter" && !e.shiftKey) {
                  e.preventDefault()
                  void handleSendSteer()
                }
              }} className="text-[14px]" />
              <div className="mt-2 flex items-center justify-between gap-2 text-[13px]">
                <div className="flex min-w-0 items-center gap-1">{!isRunning && p.onFollowUpAgent && <button type="button" onClick={() => p.onFollowUpAgent?.(worker.label || worker.id)} className="inline-flex cursor-pointer items-center gap-1 rounded-md px-1.5 py-0.5 font-medium text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)]"><MessageSquare className="h-3 w-3 shrink-0" /><span className="truncate">{t("overviewPanel.workerFollowUpMain")}</span></button>}</div>
                <div className="flex shrink-0 items-center gap-1.5">
                  <span data-testid="worker-locked-model" title={t("overviewPanel.workerModelLockedHint")} aria-label={`${t("overviewPanel.workerModelLocked")}: ${lockedModel.label}`} className="inline-flex h-7 max-w-[156px] items-center gap-1.5 text-[var(--ai4j-text-muted)] sm:max-w-[200px]"><Lock className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" /><span className="truncate font-mono">{lockedModel.label}</span></span>
                  <button type="button" data-testid="worker-steer-send-btn" disabled={!canSteer || !steer.draft.trim() || steer.busy} onClick={() => void handleSendSteer()} title={t("overviewPanel.workerSteerSend")} aria-label={t("overviewPanel.workerSteerSend")} className="flex h-7 w-7 shrink-0 cursor-pointer items-center justify-center rounded-full bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)] transition-colors hover:bg-[var(--ai4j-accent-hover)] disabled:cursor-not-allowed disabled:bg-[var(--ai4j-surface-2)] disabled:text-[var(--ai4j-text-dim)]">{steer.busy ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <ArrowUp className="h-3.5 w-3.5" />}</button>
                </div>
              </div>
            </div>
          </div>
        </>
      )}
    </div>
  )
}

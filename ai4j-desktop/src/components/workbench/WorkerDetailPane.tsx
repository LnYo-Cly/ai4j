import {
  AlertCircle, ArrowUp, Bot, ChevronLeft, Clock, Cpu, FileDiff, List, Loader2,
  Lock, MessageSquare, MessageSquarePlus, Network, RefreshCw, Search, Users, X,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { InlineTokenComposer, type InlineComposerSnapshot, type InlineTokenComposerHandle } from "@/components/ai/InlineTokenComposer"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { OrchestrationCanvas } from "@/components/ai/OrchestrationCanvas"
import { Badge } from "@/components/ui/badge"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { AgentLoopFoldBlock, mapWorkerStepsToLoopSteps, type AgentLoopStep } from "@/components/workbench/AgentLoopFoldBlock"
import { cn, formatDuration, formatRelativeTime } from "@/lib/utils"
import { normalizeWorkerStatus, resolveWorkerExecution, resolveWorkerLockedModel, type NormalizedWorkerStatus } from "@/lib/workerRouting"
import type { ActiveGoal, AgentActivityItem, AgentsSnapshot, HarnessBlueprint, HarnessOverview, HarnessSquadRun } from "@/types"

export type WorkerPaneViewMode = "detail" | "list" | "canvas"
type StatusFilter = "all" | NormalizedWorkerStatus

export interface WorkerDetailPaneProps {
  client: Pick<DesktopDaemonClient, "steerExecution">
  agents: AgentsSnapshot | null
  selectedWorkerId?: string | null; onSelectWorkerId?: (workerId: string | null) => void
  initialViewMode?: WorkerPaneViewMode
  harnessOverview?: HarnessOverview | null; harnessBlueprints?: HarnessBlueprint[]; harnessSquadRuns?: HarnessSquadRun[]
  activeGoal?: ActiveGoal | null; workspaceName?: string; activeModel?: string
  onRefreshAgents?: () => void; onFollowUpAgent?: (prompt: string) => void
  onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean }) => void
  onToast?: (msg: string) => void
}

const catIcon = (cat: string) =>
  cat === "team" ? <Users className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
    : cat === "subagent" ? <Bot className="h-3.5 w-3.5 shrink-0 text-violet-500" />
    : <Cpu className="h-3.5 w-3.5 shrink-0 text-emerald-500" />

const clockHHMM = () => { const d = new Date(); return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}` }

export function WorkerDetailPane(props: WorkerDetailPaneProps) {
  const {
    client, agents, selectedWorkerId = null, onSelectWorkerId, initialViewMode = "detail",
    harnessOverview = null, harnessBlueprints = [], harnessSquadRuns = [], activeGoal,
    workspaceName, activeModel, onRefreshAgents, onFollowUpAgent, onOpenFile, onToast,
  } = props
  const { t } = useTranslation()
  const activities = agents?.activities ?? []

  const [viewMode, setViewMode] = useState<WorkerPaneViewMode>(initialViewMode)
  const [activeId, setActiveId] = useState<string | null>(selectedWorkerId)
  const [statusFilter, setStatusFilter] = useState<StatusFilter>("all")
  const [query, setQuery] = useState("")
  const [draftText, setDraftText] = useState("")
  const [steering, setSteering] = useState(false)
  const [steerError, setSteerError] = useState<string | null>(null)
  const [sentSteers, setSentSteers] = useState<Record<string, Array<{ id: string; text: string; timestamp: string }>>>({})
  const [nowMs, setNowMs] = useState(() => Date.now())
  const composerRef = useRef<InlineTokenComposerHandle | null>(null)
  const prevSelectedWorkerIdRef = useRef(selectedWorkerId)

  useEffect(() => { setViewMode(initialViewMode) }, [initialViewMode])
  useEffect(() => {
    const prev = prevSelectedWorkerIdRef.current
    prevSelectedWorkerIdRef.current = selectedWorkerId
    if (selectedWorkerId && selectedWorkerId !== prev) { setActiveId(selectedWorkerId); setViewMode("detail") }
  }, [selectedWorkerId])

  const selectedWorker: AgentActivityItem | null = useMemo(() => {
    if (activities.length === 0) return null
    const exact = activeId ? activities.find((a) => a.id === activeId) : undefined
    return exact ?? activities.find((a) => normalizeWorkerStatus(a.status) === "running") ?? activities[0]
  }, [activities, activeId])

  const status = selectedWorker ? normalizeWorkerStatus(selectedWorker.status) : "completed"
  const isRunning = Boolean(selectedWorker && status === "running")
  const resolvedExec = useMemo(() => resolveWorkerExecution(selectedWorker, harnessOverview), [selectedWorker, harnessOverview])
  const lockedModel = useMemo(() => resolveWorkerLockedModel(selectedWorker, harnessOverview?.runtimes ?? [], activeModel), [selectedWorker, harnessOverview?.runtimes, activeModel])
  const canSteer = Boolean(isRunning && resolvedExec.executionId)

  useEffect(() => { setSteerError(null); setDraftText(""); composerRef.current?.clear() }, [selectedWorker?.id])
  useEffect(() => {
    if (!isRunning) return
    const timer = window.setInterval(() => setNowMs(Date.now()), 1000)
    return () => window.clearInterval(timer)
  }, [isRunning])

  const startedAtMs = selectedWorker?.startedAtEpochMs ?? selectedWorker?.startedAtMs
  const elapsedSec = isRunning && startedAtMs ? Math.max(0, Math.floor((nowMs - startedAtMs) / 1000)) : undefined
  const workerSteers = selectedWorker ? (sentSteers[selectedWorker.id] ?? []) : []
  const loopSteps = useMemo<AgentLoopStep[]>(() => {
    if (!selectedWorker) return []
    return [...mapWorkerStepsToLoopSteps(selectedWorker.steps ?? []), ...workerSteers.map((st): AgentLoopStep => ({ id: st.id, kind: "steer", text: st.text, timestamp: st.timestamp }))]
  }, [selectedWorker, workerSteers])

  const selectWorker = (workerId: string) => { setActiveId(workerId); onSelectWorkerId?.(workerId); setViewMode("detail") }

  const handleSendSteer = async () => {
    const text = (composerRef.current?.getSnapshot().inlineText ?? draftText).trim()
    if (!selectedWorker || !canSteer || !resolvedExec.executionId || !text || steering) return
    setSteering(true); setSteerError(null)
    try {
      await client.steerExecution(resolvedExec.executionId, text, resolvedExec.version)
      const entry = { id: `steer-${Date.now()}`, text, timestamp: clockHHMM() }
      setSentSteers((prev) => ({ ...prev, [selectedWorker.id]: [...(prev[selectedWorker.id] ?? []), entry] }))
      setDraftText(""); composerRef.current?.clear(); onToast?.(t("overviewPanel.workerSteerSent")); onRefreshAgents?.()
    } catch (err) { setSteerError(err instanceof Error ? err.message : String(err)) } finally { setSteering(false) }
  }

  const statusCounts = useMemo(() => {
    let running = 0, completed = 0, failed = 0
    for (const a of activities) { const st = normalizeWorkerStatus(a.status); if (st === "running") running++; else if (st === "failed") failed++; else completed++ }
    return { all: activities.length, running, completed, failed }
  }, [activities])

  const filteredActivities = useMemo(() => {
    const q = query.trim().toLowerCase()
    return activities.filter((a) => (statusFilter === "all" || normalizeWorkerStatus(a.status) === statusFilter) && (!q || [a.id, a.label, a.role || "", a.summary || "", a.taskId || "", a.runtimeInstanceId || "", a.runtimeType || ""].join(" ").toLowerCase().includes(q)))
  }, [activities, statusFilter, query])

  const outputText = (selectedWorker?.liveOutput || selectedWorker?.outputPreview || "").trim()

  return (
    <div data-testid="worker-detail-pane" data-view-mode={viewMode} className="flex h-full min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      <div className="flex shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
        <SegmentedControl<WorkerPaneViewMode>
          size="xs" value={viewMode} onValueChange={setViewMode}
          options={[
            { value: "detail", label: t("overviewPanel.workerViewDetail"), icon: Bot },
            { value: "list", label: t("overviewPanel.workerViewList"), icon: List, count: activities.length },
            { value: "canvas", label: t("overviewPanel.workerViewCanvas"), icon: Network },
          ]}
        />
        {onRefreshAgents && (
          <button type="button" onClick={onRefreshAgents} title={t("common.refresh")} aria-label={t("common.refresh")} className="shrink-0 cursor-pointer rounded-md p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
            <RefreshCw className="h-3.5 w-3.5" />
          </button>
        )}
      </div>

      {viewMode === "canvas" ? (
        <OrchestrationCanvas compact agents={agents} blueprints={harnessBlueprints} squadRuns={harnessSquadRuns} activeGoal={activeGoal} workspaceName={workspaceName} activeModel={activeModel} selectedWorkerId={selectedWorker?.id ?? null} onSelectWorker={selectWorker} onOpenFile={onOpenFile} onFollowUpAgent={onFollowUpAgent} />
      ) : viewMode === "list" ? (
        <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
          <div className="shrink-0 space-y-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2.5">
            <div className="flex flex-wrap items-center gap-1">
              {([["all", t("common.all"), statusCounts.all], ["running", t("common.running"), statusCounts.running], ["completed", t("common.completed"), statusCounts.completed], ["failed", t("common.failed"), statusCounts.failed]] as const).map(([id, label, count]) => (
                <button key={id} type="button" onClick={() => setStatusFilter(id)} className={cn("inline-flex cursor-pointer items-center gap-1 rounded-md px-2 py-0.5 text-[11px] transition-colors", statusFilter === id ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]")}>
                  <span>{label}</span><span className="font-mono text-[10px] opacity-75">{count}</span>
                </button>
              ))}
            </div>
            <div className="relative">
              <Search className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ai4j-text-dim)]" />
              <input type="text" value={query} onChange={(e) => setQuery(e.target.value)} placeholder={t("overviewPanel.workerSearchPlaceholder")} className="h-7 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] pr-6 pl-8 text-[11.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:outline-none" />
              {query && <button type="button" onClick={() => setQuery("")} aria-label={t("common.clearSearch")} className="absolute top-1/2 right-1.5 -translate-y-1/2 cursor-pointer rounded p-0.5 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)]"><X className="h-3 w-3" /></button>}
            </div>
          </div>
          <div className="min-h-0 flex-1 space-y-1.5 overflow-y-auto p-3">
            {filteredActivities.length === 0 ? (
              <div className="rounded-xl border border-dashed border-[var(--ai4j-border-default)] px-4 py-8 text-center text-[12px] text-[var(--ai4j-text-dim)]">{activities.length === 0 ? t("overviewPanel.workerSlotEmpty") : t("overviewPanel.workerNoMatches")}</div>
            ) : filteredActivities.map((act) => {
              const st = normalizeWorkerStatus(act.status), lm = resolveWorkerLockedModel(act, harnessOverview?.runtimes ?? [], activeModel)
              return (
                <button key={act.id} type="button" data-testid={`worker-list-item-${act.id}`} onClick={() => selectWorker(act.id)} className={cn("w-full cursor-pointer rounded-xl border p-2.5 text-left transition-colors", selectedWorker?.id === act.id ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]/40" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] hover:border-[var(--ai4j-border-strong)]")}>
                  <div className="flex items-center justify-between gap-2">
                    <span className="flex min-w-0 items-center gap-1.5">{catIcon(act.category)}<span className="truncate text-[12.5px] font-medium">{act.label || act.id}</span></span>
                    <Badge variant={st === "running" ? "blue" : st === "failed" ? "rose" : "emerald"}>{st === "running" ? t("common.running") : st === "failed" ? t("common.failed") : t("common.completed")}</Badge>
                  </div>
                  <div className="mt-1 flex flex-wrap items-center gap-x-2 gap-y-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                    <span className="truncate">{lm.label}</span>{act.taskId && <span>{act.taskId}</span>}{act.durationMs && act.durationMs > 0 ? <span>{formatDuration(act.durationMs)}</span> : null}
                  </div>
                  {(act.outputPreview || act.summary) && <p className="mt-1 line-clamp-2 text-[11.5px] text-[var(--ai4j-text-muted)]">{act.outputPreview || act.summary}</p>}
                </button>
              )
            })}
          </div>
        </div>
      ) : !selectedWorker ? (
        <div className="flex flex-1 flex-col items-center justify-center gap-2 p-6 text-center text-[12px] text-[var(--ai4j-text-dim)]"><Bot className="h-6 w-6 opacity-60" /><span>{t("overviewPanel.workerSlotEmpty")}</span></div>
      ) : (
        <>
          <div className="flex shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/60 px-3 py-2">
            <div className="flex min-w-0 items-center gap-1.5">
              {activities.length > 1 && <button type="button" onClick={() => setViewMode("list")} title={t("overviewPanel.workerBackToList")} aria-label={t("overviewPanel.workerBackToList")} className="flex h-6 w-6 shrink-0 cursor-pointer items-center justify-center rounded-md text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><ChevronLeft className="h-3.5 w-3.5" /></button>}
              {catIcon(selectedWorker.category)}
              <div className="min-w-0">
                <div className="truncate text-[12.5px] font-semibold leading-tight">{selectedWorker.label || selectedWorker.role || selectedWorker.id}</div>
                <div className="flex flex-wrap items-center gap-x-2 font-mono text-[10px] text-[var(--ai4j-text-dim)]">
                  {selectedWorker.taskId && <span>{selectedWorker.taskId}</span>}
                  {selectedWorker.durationMs && selectedWorker.durationMs > 0 ? <span>{formatDuration(selectedWorker.durationMs)}</span> : null}
                  {startedAtMs && <span className="inline-flex items-center gap-0.5"><Clock className="h-2.5 w-2.5" />{formatRelativeTime(startedAtMs)}</span>}
                </div>
              </div>
            </div>
            <Badge variant={isRunning ? "blue" : status === "failed" ? "rose" : "emerald"} className="shrink-0">
              {isRunning && <Loader2 className="h-2.5 w-2.5 animate-spin" />}
              {isRunning ? t("common.running") : status === "failed" ? t("common.failed") : t("common.completed")}
            </Badge>
          </div>

          <div data-testid="worker-transcript" className="min-h-0 flex-1 space-y-3 overflow-y-auto px-3.5 py-3">
            {selectedWorker.summary && (
              <div className="ml-auto max-w-[92%] rounded-2xl bg-[var(--ai4j-surface-2)] px-3.5 py-2 text-[12.5px] leading-relaxed text-[var(--ai4j-text-primary)]">
                <div className="mb-0.5 text-[10px] font-medium text-[var(--ai4j-text-dim)]">{t("overviewPanel.workerTaskPrompt")}</div>
                <div className="whitespace-pre-wrap break-words">{selectedWorker.summary}</div>
              </div>
            )}
            <AgentLoopFoldBlock steps={loopSteps} running={isRunning} liveTitle={isRunning && loopSteps.length === 0 ? t("overviewPanel.workerWaitingOutput") : undefined} elapsedSec={elapsedSec} totalDurationMs={selectedWorker.durationMs} onOpenFile={onOpenFile} />
            {workerSteers.map((st) => (
              <div key={st.id} data-testid="worker-steer-sent-item" className="ml-auto flex max-w-[92%] items-start gap-1.5 rounded-2xl border border-blue-500/25 bg-blue-500/10 px-3 py-1.5 text-[12px] text-[var(--ai4j-text-primary)]">
                <MessageSquarePlus className="mt-0.5 h-3.5 w-3.5 shrink-0 text-blue-500" /><span className="min-w-0 flex-1 whitespace-pre-wrap break-words">{st.text}</span><span className="shrink-0 font-mono text-[10px] text-[var(--ai4j-text-dim)]">{st.timestamp}</span>
              </div>
            ))}
            {outputText ? (
              <div data-testid="worker-output-prose" className="text-[13.5px] leading-relaxed text-[var(--ai4j-text-primary)]"><MarkdownRenderer content={outputText} streaming={isRunning} onOpenFile={onOpenFile} /></div>
            ) : !isRunning && loopSteps.length === 0 && !selectedWorker.error ? (
              <div className="py-4 text-center text-[12px] text-[var(--ai4j-text-dim)]">{t("overviewPanel.workerNoOutput")}</div>
            ) : null}
            {selectedWorker.changedFiles && selectedWorker.changedFiles.length > 0 && (
              <div className="space-y-1.5 pt-1">
                <div className="flex items-center gap-1 text-[11px] font-medium text-[var(--ai4j-text-dim)]"><FileDiff className="h-3 w-3" /><span>{t("overviewPanel.workerChangedFiles")}</span></div>
                <div className="flex flex-wrap gap-1.5">
                  {selectedWorker.changedFiles.map((fp) => (
                    <button key={fp} type="button" onClick={() => onOpenFile?.(fp, { preferDiff: true })} className="inline-flex cursor-pointer items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 py-1 font-mono text-[11px] text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-accent)] hover:text-[var(--ai4j-text-primary)]">
                      <WorkspaceFileIcon fileName={fp} className="h-3.5 w-3.5 shrink-0" /><span className="max-w-[200px] truncate">{fp}</span>
                    </button>
                  ))}
                </div>
              </div>
            )}
            {(selectedWorker.error || steerError) && (
              <div className="flex items-start gap-2 rounded-xl border border-rose-500/30 bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]">
                <AlertCircle className="mt-0.5 h-3.5 w-3.5 shrink-0" /><span className="min-w-0 flex-1 whitespace-pre-wrap break-words">{steerError || selectedWorker.error}</span>
              </div>
            )}
          </div>

          <div className="shrink-0 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-2.5">
            <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-3 pt-2.5 pb-2 transition-all focus-within:border-[var(--ai4j-accent)] focus-within:ring-2 focus-within:ring-[var(--ai4j-accent-soft)]">
              <InlineTokenComposer ref={composerRef} minRows={1} disabled={!canSteer || steering} placeholder={canSteer ? t("overviewPanel.workerSteerPlaceholder") : t("overviewPanel.workerSteerReadonlyPlaceholder")} onOpenFile={onOpenFile} onSnapshotChange={(snap: InlineComposerSnapshot) => setDraftText(snap.inlineText)} onKeyDown={(e) => { if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); void handleSendSteer() } }} className="text-[13.5px]" />
              <div className="mt-2 flex items-center justify-between gap-2">
                <div className="flex min-w-0 items-center gap-1">
                  {!isRunning && onFollowUpAgent && (
                    <button type="button" onClick={() => onFollowUpAgent(selectedWorker.label || selectedWorker.id)} className="inline-flex cursor-pointer items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)]">
                      <MessageSquare className="h-3 w-3" /><span>{t("overviewPanel.workerFollowUpMain")}</span>
                    </button>
                  )}
                </div>
                <div className="flex shrink-0 items-center gap-1.5">
                  <button type="button" disabled aria-disabled="true" data-testid="worker-locked-model" title={t("overviewPanel.workerModelLockedHint")} aria-label={`${t("overviewPanel.workerModelLocked")}: ${lockedModel.label}`} className="inline-flex h-7 max-w-[200px] cursor-not-allowed items-center gap-1.5 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 text-[11px] font-medium text-[var(--ai4j-text-muted)] opacity-85">
                    <Lock className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" /><span className="truncate font-mono">{lockedModel.label}</span>
                  </button>
                  <button type="button" data-testid="worker-steer-send-btn" disabled={!canSteer || !draftText.trim() || steering} onClick={() => void handleSendSteer()} title={t("overviewPanel.workerSteerSend")} aria-label={t("overviewPanel.workerSteerSend")} className="flex h-7 w-7 shrink-0 cursor-pointer items-center justify-center rounded-full bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)] transition-all hover:bg-[var(--ai4j-accent-hover)] disabled:cursor-not-allowed disabled:bg-[var(--ai4j-surface-2)] disabled:text-[var(--ai4j-text-dim)]">
                    {steering ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <ArrowUp className="h-3.5 w-3.5" />}
                  </button>
                </div>
              </div>
            </div>
          </div>
        </>
      )}
    </div>
  )
}

import {
  Activity, Bot, CheckCircle2, ChevronRight, Cpu, FileDiff, KeyRound, LayoutGrid, List,
  Loader2, Network, Play, Plus, ShieldCheck, Trash2, Users,
} from "lucide-react"
import { lazy, Suspense, type ReactNode, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { SegmentedControl } from "@/components/ui/segmented-control"

const OrchestrationCanvas = lazy(() => import("@/components/ai/OrchestrationCanvas").then((m) => ({ default: m.OrchestrationCanvas })))
import { cn, formatDuration } from "@/lib/utils"
import type { HarnessInspectResponse } from "@/types"
import { A2aInboundServerCard } from "./A2aInboundServerCard"
import { AcpClientDetectionBar } from "./AcpClientDetectionBar"
import { RuntimeCliIcon } from "./AgentCliIcon"
import { CopyButton, EmptyState, SearchField, SectionCard } from "./controlPlanePrimitives"
import { LiveFloorPatrolGrid } from "./LiveFloorPatrolGrid"
import {
  activityStatusLabel, formatCapabilityLabel, formatShortId, formatShortVersion,
  healthDot, healthLabel, type HarnessSubViewContext,
} from "./harnessShared"

const RAIL_ITEM = (active: boolean) =>
  cn(
    "flex w-full cursor-pointer items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-[12px] transition-colors",
    active ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs ring-1 ring-[var(--ai4j-border-default)]" : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-elevated)]/70",
  )
const cleanTag = (raw: string) => raw.replace(/^runtime:/i, "")
const activityVariant = (status?: string): "rose" | "blue" | "emerald" => (status === "failed" ? "rose" : status === "running" ? "blue" : "emerald")

function RailGroup({ label, count, children }: { label: string; count: number; children: ReactNode }) {
  return (
    <div>
      <div className="flex items-center justify-between px-2 pb-1 text-[12px] font-medium text-[var(--ai4j-text-dim)]">
        <span>{label}</span><span className="font-mono tabular-nums">{count}</span>
      </div>
      <div className="space-y-0.5">{children}</div>
    </div>
  )
}

function MetaCell({ label, span2, children }: { label: string; span2?: boolean; children: ReactNode }) {
  return (
    <div className={cn("min-w-0", span2 && "sm:col-span-2")}>
      <div className="text-[12px] text-[var(--ai4j-text-dim)]">{label}</div>
      <div className="mt-1">{children}</div>
    </div>
  )
}

/** Live & Orchestration Floor */
export function HarnessLiveFloorTab({ ctx, topBarLeft }: { ctx: HarnessSubViewContext; topBarLeft?: ReactNode }) {
  const { t } = useTranslation()
  const { overview, client, workspaceName, activeModel, onNavigate, onOpenFile, onSwitchToHarnessChat, onToast } = ctx
  const [viewMode, setViewMode] = useState<"grid" | "canvas" | "sessions">("grid")
  const [selectedActivityId, setSelectedActivityId] = useState<string | null>(null)
  const activities = overview?.agents?.activities ?? []
  const runningCount = (overview?.agents?.workerRunning ?? 0) + (overview?.agents?.subagentRunning ?? 0) + (overview?.agents?.teamRunning ?? 0)
  const selectedActivity = useMemo(() => activities.find((a) => a.id === selectedActivityId) ?? activities[0] ?? null, [activities, selectedActivityId])

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
      <div className="flex shrink-0 flex-wrap items-center justify-between gap-2 bg-[var(--ai4j-surface-0)] px-5 pt-3 pb-1 sm:px-6">
        <div className="flex flex-wrap items-center gap-2">
          {topBarLeft}
          <SegmentedControl<"grid" | "canvas" | "sessions">
            size="sm" value={viewMode} onValueChange={setViewMode}
            options={[
              { value: "grid", label: t("harness.runtime.patrolGrid"), icon: LayoutGrid, count: activities.length },
              { value: "canvas", label: t("harness.runtime.canvas"), icon: Network },
              { value: "sessions", label: t("harness.runtime.sessions"), icon: List, count: activities.length },
            ]}
          />
        </div>
        <div className="text-[12px] text-[var(--ai4j-text-dim)]">{t("harness.runtime.liveSummary", { running: runningCount, squads: overview?.squadRuns?.length ?? 0 })}</div>
      </div>

      {viewMode === "grid" ? (
        <LiveFloorPatrolGrid
          client={client}
          overview={overview}
          activeModel={activeModel}
          onInspectActivity={(id) => {
            setSelectedActivityId(id)
            setViewMode("sessions")
          }}
          onContinueInChat={(label) => onSwitchToHarnessChat(label)}
          onOpenFile={onOpenFile}
          onToast={onToast}
        />
      ) : viewMode === "canvas" ? (
        <Suspense fallback={<div className="flex flex-1 items-center justify-center text-[13px] text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}>
          <OrchestrationCanvas
            agents={overview?.agents ?? null} blueprints={overview?.agentBlueprints ?? []} squadRuns={overview?.squadRuns ?? []}
            activeGoal={overview?.activeGoal} workspaceName={workspaceName} activeModel={activeModel} client={client}
            onOpenFile={onOpenFile} onInspectAgent={(agentId) => onNavigate("agentSquad", { agentId })}
            onFollowUpAgent={onSwitchToHarnessChat} onToast={onToast}
          />
        </Suspense>
      ) : (
        <div className="flex min-h-0 flex-1 overflow-hidden">
          <div className="flex w-[320px] shrink-0 flex-col border-r border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]">
            <div className="min-h-0 flex-1 divide-y divide-[var(--ai4j-border-subtle)] overflow-y-auto">
              {activities.length === 0 ? <EmptyState compact title={t("harness.runtime.noSessions")} /> : activities.map((act) => (
                <button key={act.id} type="button" onClick={() => setSelectedActivityId(act.id)} className={cn("flex w-full cursor-pointer items-start justify-between gap-2 px-4 py-3 text-left transition-colors", selectedActivity?.id === act.id ? "bg-blue-500/12" : "hover:bg-[var(--ai4j-surface-elevated)]")}>
                  <div className="min-w-0 flex-1">
                    <div className="truncate text-[12px] font-medium text-[var(--ai4j-text-primary)]">{act.label}</div>
                    <div className="mt-1 font-mono text-[12px] text-[var(--ai4j-text-dim)]">{act.category} {act.runtimeType || "ai4j-sdk"}{act.durationMs ? ` ${formatDuration(act.durationMs)}` : ""}</div>
                  </div>
                  <Badge variant={activityVariant(act.status)}>{activityStatusLabel(act.status)}</Badge>
                </button>
              ))}
            </div>
          </div>

          <div className="min-w-0 flex-1 overflow-y-auto px-6 py-5">
            {!selectedActivity ? (
              <EmptyState className="h-full" icon={<Activity className="h-6 w-6" />} title={t("harness.runtime.noSessionsDetail")} />
            ) : (
              <div className="mx-auto max-w-3xl space-y-4">
                <div className="flex items-center justify-between gap-2">
                  <div>
                    <h3 className="text-[16px] font-semibold text-[var(--ai4j-text-primary)]">{selectedActivity.label}</h3>
                    <div className="mt-0.5 font-mono text-[12px] text-[var(--ai4j-text-dim)]">{selectedActivity.runtimeType || "ai4j-sdk"}{selectedActivity.taskId ? ` ${formatShortId(selectedActivity.taskId)}` : ""}</div>
                  </div>
                  <Badge variant={activityVariant(selectedActivity.status)}>{activityStatusLabel(selectedActivity.status)}</Badge>
                </div>
                {selectedActivity.steps && selectedActivity.steps.length > 0 && (
                  <SectionCard padded title={t("harness.runtime.toolSteps", { count: selectedActivity.steps.length })} bodyClassName="space-y-1.5">
                    {selectedActivity.steps.map((st, idx) => (
                      <div key={idx} className="flex items-center gap-2 font-mono text-[12px]">
                        {st.status === "running" ? <Loader2 className="h-3 w-3 animate-spin text-blue-500" /> : <CheckCircle2 className="h-3 w-3 text-emerald-500" />}
                        <span className="font-medium text-[var(--ai4j-text-primary)]">{st.name || st.kind}</span>
                        {st.summary && <span className="truncate text-[var(--ai4j-text-dim)]">{st.summary}</span>}
                      </div>
                    ))}
                  </SectionCard>
                )}
                {selectedActivity.changedFiles && selectedActivity.changedFiles.length > 0 && (
                  <div className="space-y-1.5">
                    <div className="text-[12px] font-medium text-[var(--ai4j-text-muted)]">{t("harness.runtime.changedFiles")}</div>
                    <div className="flex flex-wrap gap-1.5">
                      {selectedActivity.changedFiles.map((fp) => (
                        <button key={fp} type="button" onClick={() => onOpenFile?.(fp, { preferDiff: true })} className="inline-flex cursor-pointer items-center gap-1.5 rounded-lg border border-blue-200 bg-blue-500/10 px-2.5 py-1 font-mono text-[12px] text-blue-700 hover:bg-blue-500/20 dark:border-blue-900 dark:text-blue-300">
                          <FileDiff className="h-3.5 w-3.5" /><span>{fp}</span>
                        </button>
                      ))}
                    </div>
                  </div>
                )}
                {(selectedActivity.outputPreview || selectedActivity.liveOutput) && (
                  <SectionCard padded bodyClassName="text-[12px]"><MarkdownRenderer content={selectedActivity.outputPreview || selectedActivity.liveOutput || ""} /></SectionCard>
                )}
              </div>
            )}
          </div>
        </div>
      )}
    </div>
  )
}

/** Agents & Squads Catalog */
export function HarnessAgentSquadTab({ ctx, initialSelectedAgentId = null }: { ctx: HarnessSubViewContext; initialSelectedAgentId?: string | null }) {
  const { t } = useTranslation()
  const { overview, client, onNavigate, onSwitchToHarnessChat } = ctx
  const blueprints = overview?.agentBlueprints ?? []
  const squads = overview?.squadRuns ?? []
  const [query, setQuery] = useState("")
  const [selection, setSelection] = useState<{ kind: "agent" | "squad"; id: string } | null>(() =>
    initialSelectedAgentId ? { kind: "agent", id: initialSelectedAgentId } : blueprints[0] ? { kind: "agent", id: blueprints[0].name } : squads[0] ? { kind: "squad", id: squads[0].squadRunId } : null,
  )
  const [inspected, setInspected] = useState<HarnessInspectResponse | null>(null)
  const [inspectLoading, setInspectLoading] = useState(false)

  useEffect(() => { if (initialSelectedAgentId) setSelection({ kind: "agent", id: initialSelectedAgentId }) }, [initialSelectedAgentId])

  const effectiveSelection = useMemo(() => {
    if (selection) {
      if (selection.kind === "agent" && blueprints.some((b) => b.name === selection.id)) return selection
      if (selection.kind === "squad" && squads.some((s) => s.squadRunId === selection.id)) return selection
    }
    return blueprints[0] ? { kind: "agent" as const, id: blueprints[0].name } : squads[0] ? { kind: "squad" as const, id: squads[0].squadRunId } : null
  }, [selection, blueprints, squads])

  useEffect(() => {
    if (!effectiveSelection) {
      setInspected(null)
      return
    }
    let cancelled = false
    setInspectLoading(true)
    void client.inspectHarnessEntity(effectiveSelection.kind, effectiveSelection.id)
      .then((res) => { if (!cancelled) setInspected(res) })
      .catch(() => { if (!cancelled) setInspected(null) })
      .finally(() => { if (!cancelled) setInspectLoading(false) })
    return () => { cancelled = true }
  }, [client, effectiveSelection?.kind, effectiveSelection?.id])

  const q = query.trim().toLowerCase()
  const filteredAgents = useMemo(() => (q ? blueprints.filter((b) => `${b.name} ${b.description || ""}`.toLowerCase().includes(q)) : blueprints), [blueprints, q])
  const filteredSquads = useMemo(() => (q ? squads.filter((s) => `${s.objective} ${s.squadRunId}`.toLowerCase().includes(q)) : squads), [squads, q])
  const selectedAgent = effectiveSelection?.kind === "agent" ? blueprints.find((b) => b.name === effectiveSelection.id) ?? null : null
  const selectedSquad = effectiveSelection?.kind === "squad" ? squads.find((s) => s.squadRunId === effectiveSelection.id) ?? null : null

  return (
    <div className="flex min-h-0 flex-1 overflow-hidden">
      <div className="flex w-[248px] shrink-0 flex-col border-r border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]">
        <div className="border-b border-[var(--ai4j-border-subtle)] p-3">
          <SearchField value={query} onChange={setQuery} placeholder={t("harness.runtime.searchAgentPlaceholder")} clearLabel={t("common.clearSearch")} />
        </div>
        <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-2.5">
          <RailGroup label={t("harness.runtime.agents")} count={filteredAgents.length}>
            {filteredAgents.map((bp) => (
              <button key={bp.name} type="button" onClick={() => setSelection({ kind: "agent", id: bp.name })} className={RAIL_ITEM(effectiveSelection?.kind === "agent" && effectiveSelection.id === bp.name)}>
                <div className="flex min-w-0 items-center gap-2"><Bot className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" /><span className="truncate">{bp.name}</span></div>
                <span className="shrink-0 font-mono text-[12px] text-[var(--ai4j-text-dim)]">{bp.capabilities?.[0] ? cleanTag(bp.capabilities[0]) : `v${bp.version}`}</span>
              </button>
            ))}
          </RailGroup>
          <RailGroup label={t("harness.runtime.squads")} count={filteredSquads.length}>
            {filteredSquads.map((sq) => (
              <button key={sq.squadRunId} type="button" onClick={() => setSelection({ kind: "squad", id: sq.squadRunId })} className={RAIL_ITEM(effectiveSelection?.kind === "squad" && effectiveSelection.id === sq.squadRunId)}>
                <div className="flex min-w-0 items-center gap-2"><Users className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" /><span className="truncate">{sq.objective}</span></div>
                <span className="shrink-0 font-mono text-[12px] text-[var(--ai4j-text-dim)]">{t("harness.runtime.membersUnit", { count: (sq.memberIds?.length ?? 0) + 1 })}</span>
              </button>
            ))}
          </RailGroup>
        </div>
        <div className="border-t border-[var(--ai4j-border-subtle)] p-2.5">
          <Button size="sm" variant="outline" className="w-full justify-center" onClick={() => onSwitchToHarnessChat(t("harness.prompts.newAgentSquad"))}>
            <Plus className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" /><span>{t("harness.runtime.newAgentSquad")}</span>
          </Button>
        </div>
      </div>

      <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
        {selectedAgent ? (
          <div className="mx-auto max-w-3xl space-y-5">
            <div className="flex flex-wrap items-start justify-between gap-3">
              <div>
                <div className="flex flex-wrap items-center gap-2">
                  <Bot className="h-5 w-5 text-[var(--ai4j-text-muted)]" />
                  <h2 className="text-[16px] font-semibold text-[var(--ai4j-text-primary)]">{inspected?.name || selectedAgent.name}</h2>
                  <Badge variant="violet">{cleanTag(inspected?.role || selectedAgent.capabilities?.[0] || "agent")}</Badge>
                  {inspected?.hostAccess && <Badge variant="outline">{t("harness.runtime.hostAccess", { access: inspected.hostAccess })}</Badge>}
                </div>
                <div className="mt-1 font-mono text-[12px] text-[var(--ai4j-text-dim)]">{selectedAgent.name}{selectedAgent.description ? ` ${selectedAgent.description}` : ""}</div>
              </div>
              <div className="flex items-center gap-2">
                <Button size="sm" variant="outline" onClick={() => onSwitchToHarnessChat(t("harness.prompts.adjustAgentConfig", { name: selectedAgent.name }))}>{t("harness.runtime.adjustConfig")}</Button>
                <Button size="sm" variant="primary" onClick={() => onSwitchToHarnessChat(t("harness.prompts.dispatchAgent", { name: selectedAgent.name }))}><Play className="h-3.5 w-3.5" /><span>{t("harness.runtime.dispatchNow")}</span></Button>
              </div>
            </div>
            {inspectLoading ? (
              <div className="flex items-center gap-2 py-6 text-[12px] text-[var(--ai4j-text-dim)]"><Loader2 className="h-4 w-4 animate-spin" /><span>{t("harness.runtime.loadingInspect")}</span></div>
            ) : (
              <>
                <SectionCard padded title={t("harness.runtime.runtimeAndSquad")}>
                  <div className="flex flex-wrap gap-1.5">
                    {(inspected?.runtimes?.length ? inspected.runtimes : selectedAgent.capabilities ?? []).map((rt) => (
                      <button key={rt} type="button" onClick={() => onNavigate("providers")} className="cursor-pointer rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1 font-mono text-[12px] text-[var(--ai4j-text-secondary)] hover:border-blue-400 hover:text-[var(--ai4j-accent)]">{cleanTag(rt)}</button>
                    ))}
                    {squads.filter((sq) => sq.leaderId === selectedAgent.name || (sq.memberIds ?? []).includes(selectedAgent.name)).map((sq) => (
                      <button key={sq.squadRunId} type="button" onClick={() => setSelection({ kind: "squad", id: sq.squadRunId })} className="inline-flex cursor-pointer items-center gap-1 rounded-lg border border-blue-200/90 bg-blue-500/10 px-2.5 py-1 text-[12px] text-blue-700 hover:bg-blue-500/20 dark:border-blue-900 dark:text-blue-300">
                        <Users className="h-3 w-3" /><span>{sq.objective}{sq.leaderId === selectedAgent.name ? t("harness.runtime.leaderTag") : ""}</span>
                      </button>
                    ))}
                    {inspected?.preset && <Badge variant="blue">{t("harness.runtime.presetTag", { preset: inspected.preset })}</Badge>}
                  </div>
                </SectionCard>
                <SectionCard padded title={t("harness.runtime.systemInstructions")} actions={<>{inspected?.instructions && <span className="font-mono text-[12px] text-[var(--ai4j-text-dim)]">{t("harness.runtime.charsCount", { count: inspected.instructions.length })}</span>}{(inspected?.instructions || selectedAgent.description) && <CopyButton text={inspected?.instructions || selectedAgent.description || ""} label={t("common.copy")} copiedLabel={t("common.copied")} />}</>}>
                  <pre className="max-h-[320px] overflow-y-auto rounded-xl bg-[var(--ai4j-surface-1)] p-3.5 font-mono text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)] whitespace-pre-wrap">{inspected?.instructions || selectedAgent.description || t("harness.runtime.noInstructions")}</pre>
                </SectionCard>
                {inspected?.prompts && inspected.prompts.length > 0 && (
                  <SectionCard padded title={t("harness.runtime.promptsTitle", { count: inspected.prompts.length })} bodyClassName="space-y-2">
                    {inspected.prompts.map((pr, idx) => (
                      <div key={idx} className="flex items-start justify-between gap-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 text-[12px]">
                        <span className="leading-relaxed text-[var(--ai4j-text-secondary)]">{pr}</span>
                        <Button size="sm" variant="outline" className="shrink-0" onClick={() => onSwitchToHarnessChat(t("harness.prompts.dispatchAgentPrompt", { name: selectedAgent.name, prompt: pr }))}>{t("harness.runtime.usePrompt")}</Button>
                      </div>
                    ))}
                  </SectionCard>
                )}
              </>
            )}
          </div>
        ) : selectedSquad ? (
          <div className="mx-auto max-w-3xl space-y-5">
            <div className="flex flex-wrap items-start justify-between gap-3">
              <div>
                <div className="flex items-center gap-2">
                  <Users className="h-5 w-5 text-[var(--ai4j-text-muted)]" />
                  <h2 className="text-[16px] font-semibold text-[var(--ai4j-text-primary)]">{inspected?.name || selectedSquad.objective}</h2>
                  {typeof (inspected?.leaderTurnBudget ?? selectedSquad.leaderTurnBudget) === "number" && <Badge variant="blue">{t("harness.runtime.budgetTurns", { count: inspected?.leaderTurnBudget ?? selectedSquad.leaderTurnBudget })}</Badge>}
                </div>
                <div className="mt-1 font-mono text-[12px] text-[var(--ai4j-text-dim)]">{selectedSquad.squadRunId}</div>
              </div>
              <div className="flex items-center gap-2">
                <Button size="sm" variant="outline" onClick={() => onNavigate("live")}>{t("harness.runtime.viewInCanvas")}</Button>
                <Button size="sm" variant="primary" onClick={() => onSwitchToHarnessChat(t("harness.prompts.launchSquad", { id: selectedSquad.squadRunId, objective: selectedSquad.objective }))}><Play className="h-3.5 w-3.5" /><span>{t("harness.runtime.launchSquad")}</span></Button>
              </div>
            </div>
            <SectionCard padded title={t("harness.runtime.squadMembers")} bodyClassName="space-y-3">
              <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                {[{ id: inspected?.leader || selectedSquad.leaderId, role: t("harness.runtime.roleLeader") }, ...(inspected?.workers ?? selectedSquad.memberIds ?? []).map((w) => ({ id: w, role: t("harness.runtime.roleMember") }))].map((m) => (
                  <button key={`${m.role}-${m.id}`} type="button" onClick={() => setSelection({ kind: "agent", id: m.id })} className="group flex cursor-pointer items-center justify-between rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3.5 py-2.5 text-left hover:border-blue-400">
                    <div className="flex items-center gap-2"><Bot className="h-4 w-4 text-[var(--ai4j-text-muted)]" /><div><div className="text-[12px] font-medium text-[var(--ai4j-text-primary)]">{m.id}</div><div className="text-[12px] text-[var(--ai4j-text-dim)]">{m.role}</div></div></div>
                    <ChevronRight className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)] group-hover:text-blue-500" />
                  </button>
                ))}
              </div>
              {(inspected?.summary || selectedSquad.synthesisReport) && <pre className="max-h-56 overflow-auto rounded-xl bg-[var(--ai4j-surface-1)] p-3 font-mono text-[12px] text-[var(--ai4j-text-secondary)] whitespace-pre-wrap">{selectedSquad.synthesisReport || inspected?.summary}</pre>}
            </SectionCard>
          </div>
        ) : <EmptyState className="h-full" title={t("harness.runtime.noAgentOrSquad")} />}
      </div>
    </div>
  )
}

/** Runtimes & Local Clients */
export function HarnessProvidersTab({ ctx }: { ctx: HarnessSubViewContext }) {
  const { t } = useTranslation()
  const { overview, providerConfig, activeModel, client, busyAction, runAction, onNavigate, onOpenModels, onOpenRuntimeModal, onSwitchToHarnessChat } = ctx
  const runtimes = overview?.runtimes ?? []
  const blueprints = overview?.agentBlueprints ?? []
  const [selectedId, setSelectedId] = useState<string | null>(runtimes[0]?.id ?? null)
  const [confirmRemoveId, setConfirmRemoveId] = useState<string | null>(null)
  const selectedRuntime = useMemo(() => runtimes.find((r) => r.id === selectedId) ?? runtimes[0] ?? null, [runtimes, selectedId])

  useEffect(() => { setConfirmRemoveId(null) }, [selectedRuntime?.id])

  const compatibleAgents = useMemo(() => {
    if (!selectedRuntime) return []
    const rtKind = selectedRuntime.runtimeType.toLowerCase()
    return blueprints.filter((bp) => {
      const caps = (bp.capabilities ?? []).filter((c) => c.toLowerCase().startsWith("runtime:")).map((c) => c.toLowerCase().replace("runtime:", ""))
      return caps.length === 0 || rtKind === "ai4j-sdk" || caps.some((rc) => rc.includes(rtKind) || rtKind.includes(rc))
    })
  }, [selectedRuntime, blueprints])

  const isProbing = Boolean(selectedRuntime && busyAction === `probe-${selectedRuntime.id}`)
  const endpointText = selectedRuntime ? (selectedRuntime.command ? `${selectedRuntime.command} ${(selectedRuntime.args ?? []).join(" ")}`.trim() : selectedRuntime.baseUrl || "") : ""
  const handleRemoveRuntime = (id: string, name: string) =>
    void runAction(`rm-${id}`, async () => {
      await client.removeRuntimeInstance(id)
      setConfirmRemoveId(null)
    }, t("harness.runtime.removedInstance", { name }))

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
      <div className="shrink-0 border-b border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-6 py-3.5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex flex-wrap items-center gap-2 text-[12px]">
            <KeyRound className="h-4 w-4 text-[var(--ai4j-text-dim)]" />
            <span className="font-semibold text-[var(--ai4j-text-primary)]">{t("harness.runtime.mainChatModel", { provider: providerConfig?.provider || t("harness.runtime.unconfigured") })}</span>
            <span className="rounded-md bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-secondary)]">{activeModel || providerConfig?.model || "-"}</span>
            <Badge variant={providerConfig?.apiKeyConfigured ? "emerald" : "amber"}>{t(providerConfig?.apiKeyConfigured ? "harness.runtime.keyConfigured" : "harness.runtime.keyPending")}</Badge>
          </div>
          <div className="flex items-center gap-2">
            {onOpenModels && <Button size="sm" variant="outline" onClick={onOpenModels}><KeyRound className="h-3.5 w-3.5" /><span>{t("harness.runtime.configModelsKey")}</span></Button>}
            <Button size="sm" variant="outline" onClick={() => onSwitchToHarnessChat(t("harness.prompts.configureRuntimeInChat"))}><Play className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" /><span>{t("harness.runtime.configInChat")}</span></Button>
          </div>
        </div>
        <AcpClientDetectionBar presets={overview?.acpPresets ?? []} detectedInstallations={overview?.detectedInstallations ?? []} isScanning={busyAction === "detect-acp"} onRescan={() => void runAction("detect-acp", async () => { await client.listRuntimeInstances(true) }, t("harness.refreshedState"))} onSelectPreset={onOpenRuntimeModal} />
        <A2aInboundServerCard status={overview?.a2aServer ?? null} busyAction={busyAction} onStart={(input) => runAction("a2a-server-start", async () => { await client.startInboundA2aServer(input) }, t("a2aInbound.startedToast"))} onStop={() => runAction("a2a-server-stop", async () => { await client.stopInboundA2aServer() }, t("a2aInbound.stoppedToast"))} />
      </div>

      <div className="flex min-h-0 flex-1 overflow-hidden">
        <div className="flex w-[248px] shrink-0 flex-col border-r border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]">
          <div className="min-h-0 flex-1 overflow-y-auto p-2.5">
            <RailGroup label={t("harness.runtime.ai4jLocal")} count={runtimes.length}>
              {runtimes.map((rt) => (
                <button key={rt.id} type="button" onClick={() => setSelectedId(rt.id)} className={RAIL_ITEM(selectedRuntime?.id === rt.id)}>
                  <div className="flex min-w-0 items-center gap-2"><RuntimeCliIcon runtime={rt} /><span className="truncate">{rt.name}</span></div>
                  <span className="flex shrink-0 items-center gap-1.5 font-mono text-[12px] text-[var(--ai4j-text-dim)]">
                    {formatShortVersion(rt.version) ? `v${formatShortVersion(rt.version)}` : rt.runtimeType}
                    <span className={cn("h-1.5 w-1.5 rounded-full", healthDot(rt.health))} />
                  </span>
                </button>
              ))}
            </RailGroup>
          </div>
          <div className="border-t border-[var(--ai4j-border-subtle)] p-2.5">
            <Button size="sm" variant="outline" className="w-full justify-center" onClick={() => onOpenRuntimeModal()}><Plus className="h-3.5 w-3.5" /><span>{t("harness.runtime.addLocalInstance")}</span></Button>
          </div>
        </div>

        <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
          {selectedRuntime ? (
            <div className="mx-auto max-w-3xl space-y-5">
              <div className="flex items-start justify-between gap-3">
                <div className="min-w-0 flex-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <RuntimeCliIcon runtime={selectedRuntime} className="h-5 w-5 shrink-0" />
                    <h2 className="truncate text-[16px] font-semibold text-[var(--ai4j-text-primary)]">{selectedRuntime.name}</h2>
                    {formatShortVersion(selectedRuntime.version) && <Badge variant="outline" className="font-mono">v{formatShortVersion(selectedRuntime.version)}</Badge>}
                    <Badge variant="outline">{selectedRuntime.runtimeType}</Badge>
                    {selectedRuntime.protocol && <Badge variant="outline" className="font-mono">{selectedRuntime.protocol}</Badge>}
                  </div>
                  <div className="mt-1 truncate font-mono text-[12px] text-[var(--ai4j-text-dim)]">{selectedRuntime.id}{selectedRuntime.executablePath ? ` ${selectedRuntime.executablePath}` : ""}</div>
                </div>
                <div className="flex shrink-0 items-center gap-1.5">
                  <Button size="sm" variant="outline" disabled={isProbing} onClick={() => void runAction(`probe-${selectedRuntime.id}`, async () => { await client.probeRuntimeInstance(selectedRuntime.id) }, t("harness.runtime.probeDone", { name: selectedRuntime.name }))}>
                    {isProbing ? <Loader2 className="h-3.5 w-3.5 animate-spin text-blue-500" /> : <ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />}
                    <span>{t(isProbing ? "harness.runtime.probing" : "harness.runtime.probeConnectivity")}</span>
                  </Button>
                  {!selectedRuntime.builtin && (confirmRemoveId === selectedRuntime.id ? (
                    <div className="inline-flex items-center gap-1">
                      <Button size="sm" variant="primary" onClick={() => handleRemoveRuntime(selectedRuntime.id, selectedRuntime.name)}>{t("common.confirmRemove")}</Button>
                      <Button size="sm" variant="ghost" onClick={() => setConfirmRemoveId(null)}>{t("common.cancel")}</Button>
                    </div>
                  ) : (
                    <Button size="sm" variant="ghost" onClick={() => setConfirmRemoveId(selectedRuntime.id)}><Trash2 className="h-3.5 w-3.5 text-rose-500" /><span>{t("common.remove")}</span></Button>
                  ))}
                </div>
              </div>

              <SectionCard padded bodyClassName="grid grid-cols-1 gap-3.5 text-[12px] sm:grid-cols-2">
                <MetaCell label={t("harness.runtime.defaultModel")}><div className="break-all font-mono text-[var(--ai4j-text-primary)]">{selectedRuntime.model || t("harness.runtime.followMainModel")}</div></MetaCell>
                <MetaCell label={t("harness.runtime.authAndStatus")}>
                  <div className="flex items-center gap-1.5 font-mono text-[var(--ai4j-text-primary)]">
                    <span>{selectedRuntime.authMode || (selectedRuntime.apiKeyConfigured ? "api-key" : "local")}</span>
                    <Badge variant={selectedRuntime.health === "ready" || selectedRuntime.health === "online" ? "emerald" : "amber"}>{healthLabel(selectedRuntime.health)}</Badge>
                  </div>
                </MetaCell>
                {selectedRuntime.providerId && <MetaCell label="Provider ID"><div className="font-mono text-[var(--ai4j-text-primary)]">{selectedRuntime.providerId}</div></MetaCell>}
                {endpointText && (
                  <MetaCell label={t(selectedRuntime.command ? "harness.runtime.launchCommand" : "harness.runtime.serviceEndpoint")}>
                    <div className="flex items-center gap-1.5"><span title={endpointText} className="min-w-0 truncate font-mono text-[12px] text-[var(--ai4j-text-primary)]">{endpointText}</span><CopyButton text={endpointText} title={t("common.copy")} /></div>
                  </MetaCell>
                )}
                {selectedRuntime.permissionMode && (
                  <MetaCell label={t("harness.runtime.permissionIsolation")}>
                    <div className="flex flex-wrap items-center gap-1.5 font-mono text-[12px]"><Badge variant="outline">{selectedRuntime.permissionMode}</Badge>{selectedRuntime.isolationState && <span className="text-[var(--ai4j-text-muted)]">{selectedRuntime.isolationState}</span>}</div>
                  </MetaCell>
                )}
                {selectedRuntime.models && selectedRuntime.models.length > 0 && (
                  <MetaCell span2 label={t("harness.runtime.availableModels", { count: selectedRuntime.models.length })}>
                    <div className="flex flex-wrap gap-1.5">{selectedRuntime.models.map((m) => <span key={m} className="rounded-lg bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-secondary)]">{m}</span>)}</div>
                  </MetaCell>
                )}
                {selectedRuntime.capabilities && selectedRuntime.capabilities.length > 0 && (
                  <MetaCell span2 label={t("harness.runtime.capabilities", { count: selectedRuntime.capabilities.length })}>
                    <div className="flex flex-wrap gap-1.5">{selectedRuntime.capabilities.map((cap) => <span key={cap} title={cap} className="rounded-md border border-emerald-200/80 bg-emerald-500/10 px-2 py-0.5 text-[12px] text-emerald-700 dark:border-emerald-900/60 dark:text-emerald-300">{formatCapabilityLabel(cap)}</span>)}</div>
                  </MetaCell>
                )}
                {selectedRuntime.skills && selectedRuntime.skills.length > 0 && (
                  <MetaCell span2 label={t("a2aInbound.skillsTitle", { count: selectedRuntime.skills.length })}>
                    <div className="flex flex-wrap gap-1.5">{selectedRuntime.skills.map((sk, idx) => <span key={sk.id || sk.name || idx} title={sk.description || sk.name} className="rounded-md border border-blue-200/80 bg-blue-500/10 px-2 py-0.5 text-[12px] text-blue-700 dark:border-blue-900/60 dark:text-blue-300">{sk.name || sk.id}</span>)}</div>
                  </MetaCell>
                )}
                {selectedRuntime.probeMessage && <MetaCell span2 label={t("harness.runtime.probeResult")}><div className="font-mono text-[12px] text-[var(--ai4j-text-secondary)]">{selectedRuntime.probeMessage}</div></MetaCell>}
              </SectionCard>

              <SectionCard padded title={t("harness.runtime.compatibleAgents", { count: compatibleAgents.length })} subtitle={t("harness.runtime.compatibleHint")}>
                {compatibleAgents.length === 0 ? <div className="text-[12px] text-[var(--ai4j-text-dim)]">{t("harness.runtime.noCompatibleAgents")}</div> : (
                  <div className="flex flex-wrap gap-2">
                    {compatibleAgents.map((bp) => (
                      <button key={bp.name} type="button" onClick={() => onNavigate("agentSquad", { agentId: bp.name })} className="inline-flex cursor-pointer items-center gap-1.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[12px] text-[var(--ai4j-text-primary)] hover:border-blue-400 hover:text-[var(--ai4j-accent)]">
                        <Bot className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" /><span>{bp.name}</span>
                      </button>
                    ))}
                  </div>
                )}
              </SectionCard>
            </div>
          ) : <EmptyState className="h-full" icon={<Cpu className="h-5 w-5" />} title={t("harness.runtime.noInstances")} />}
        </div>
      </div>
    </div>
  )
}

import {
  Activity,
  Bot,
  Check,
  CheckCircle2,
  ChevronRight,
  Copy,
  Cpu,
  FileDiff,
  KeyRound,
  List,
  Loader2,
  Network,
  Play,
  Plus,
  Search,
  ShieldCheck,
  Sparkles,
  Trash2,
  Users,
  X,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { OrchestrationCanvas } from "@/components/ai/OrchestrationCanvas"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { cn, formatDuration } from "@/lib/utils"
import type { HarnessInspectResponse } from "@/types"
import { AcpClientDetectionBar } from "./AcpClientDetectionBar"
import { A2aInboundServerCard } from "./A2aInboundServerCard"
import { RuntimeCliIcon } from "./AgentCliIcon"
import {
  activityStatusLabel,
  formatCapabilityLabel,
  formatShortId,
  formatShortVersion,
  healthDot,
  healthLabel,
  type HarnessSubViewContext,
} from "./harnessShared"

/** Live & Orchestration Floor */
export function HarnessLiveFloorTab({ ctx }: { ctx: HarnessSubViewContext }) {
  const { t } = useTranslation()
  const { overview, client, workspaceName, activeModel, onNavigate, onOpenFile, onSwitchToHarnessChat, onToast } = ctx
  const [viewMode, setViewMode] = useState<"canvas" | "sessions">("canvas")
  const [selectedActivityId, setSelectedActivityId] = useState<string | null>(null)

  const activities = overview?.agents?.activities ?? []
  const runningCount =
    (overview?.agents?.workerRunning ?? 0) +
    (overview?.agents?.subagentRunning ?? 0) +
    (overview?.agents?.teamRunning ?? 0)

  const selectedActivity = useMemo(
    () => activities.find((a) => a.id === selectedActivityId) ?? activities[0] ?? null,
    [activities, selectedActivityId],
  )

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
      <div className="flex shrink-0 items-center justify-between border-b border-zinc-200/80 bg-white px-6 py-2.5 dark:border-zinc-800/80 dark:bg-[#0C0C0E]">
        <SegmentedControl<"canvas" | "sessions">
          size="md"
          value={viewMode}
          onValueChange={setViewMode}
          options={[
            { value: "canvas", label: t("harness.runtime.canvas"), icon: Network },
            {
              value: "sessions",
              label: t("harness.runtime.sessions"),
              icon: List,
              count: activities.length,
            },
          ]}
        />
        <div className="text-[11.5px] text-zinc-400">
          {t("harness.runtime.liveSummary", {
            running: runningCount,
            squads: overview?.squadRuns?.length ?? 0,
          })}
        </div>
      </div>

      {viewMode === "canvas" ? (
        <OrchestrationCanvas
          agents={overview?.agents ?? null}
          blueprints={overview?.agentBlueprints ?? []}
          squadRuns={overview?.squadRuns ?? []}
          activeGoal={overview?.activeGoal}
          workspaceName={workspaceName}
          activeModel={activeModel}
          ledgerBackend={overview?.ledgerBackend}
          client={client}
          onOpenFile={onOpenFile}
          onInspectAgent={(agentId) => onNavigate("agentSquad", { agentId })}
          onFollowUpAgent={(prompt) => onSwitchToHarnessChat(prompt)}
          onToast={onToast}
        />
      ) : (
        <div className="flex min-h-0 flex-1 overflow-hidden">
          <div className="flex w-[320px] shrink-0 flex-col border-r border-zinc-200/80 bg-[#FAFAFB] dark:border-zinc-800/80 dark:bg-[#111113]">
            <div className="min-h-0 flex-1 divide-y divide-zinc-100 overflow-y-auto dark:divide-zinc-800/70">
              {activities.length === 0 ? (
                <div className="px-5 py-10 text-center text-[12.5px] text-zinc-400">
                  {t("harness.runtime.noSessions")}
                </div>
              ) : (
                activities.map((act) => (
                  <button
                    key={act.id}
                    type="button"
                    onClick={() => setSelectedActivityId(act.id)}
                    className={cn(
                      "flex w-full items-start justify-between gap-2 px-4 py-3 text-left transition-colors cursor-pointer",
                      selectedActivity?.id === act.id
                        ? "bg-blue-50/70 dark:bg-blue-500/12"
                        : "hover:bg-white dark:hover:bg-zinc-900/60",
                    )}
                  >
                    <div className="min-w-0 flex-1">
                      <div className="truncate text-[12.5px] font-medium text-zinc-900 dark:text-zinc-100">
                        {act.label}
                      </div>
                      <div className="mt-1 font-mono text-[10.5px] text-zinc-400">
                        {act.category} · {act.runtimeType || "ai4j-sdk"}
                        {act.durationMs ? ` · ${formatDuration(act.durationMs)}` : ""}
                      </div>
                    </div>
                    <Badge
                      variant={
                        act.status === "failed" ? "rose" : act.status === "running" ? "blue" : "emerald"
                      }
                    >
                      {activityStatusLabel(act.status)}
                    </Badge>
                  </button>
                ))
              )}
            </div>
          </div>

          <div className="min-w-0 flex-1 overflow-y-auto px-6 py-5">
            {!selectedActivity ? (
              <div className="flex h-full flex-col items-center justify-center text-center text-[12.5px] text-zinc-400">
                <Activity className="h-6 w-6 text-zinc-300" />
                <div className="mt-2 max-w-sm leading-relaxed">
                  {t("harness.runtime.noSessionsDetail")}
                </div>
              </div>
            ) : (
              <div className="mx-auto max-w-3xl space-y-4">
                <div className="flex items-center justify-between gap-2">
                  <div>
                    <h3 className="text-[15px] font-semibold text-zinc-900 dark:text-zinc-100">
                      {selectedActivity.label}
                    </h3>
                    <div className="mt-0.5 font-mono text-[11px] text-zinc-400">
                      {selectedActivity.runtimeType || "ai4j-sdk"}
                      {selectedActivity.taskId ? ` · ${formatShortId(selectedActivity.taskId)}` : ""}
                    </div>
                  </div>
                  <Badge
                    variant={
                      selectedActivity.status === "failed"
                        ? "rose"
                        : selectedActivity.status === "running"
                          ? "blue"
                          : "emerald"
                    }
                  >
                    {activityStatusLabel(selectedActivity.status)}
                  </Badge>
                </div>

                {selectedActivity.steps && selectedActivity.steps.length > 0 && (
                  <div className="space-y-1.5 rounded-2xl border border-zinc-200/80 bg-[#FAFAFB] p-3.5 dark:border-zinc-800 dark:bg-zinc-900/50">
                    <div className="text-[11.5px] font-medium text-zinc-500">
                      {t("harness.runtime.toolSteps", { count: selectedActivity.steps.length })}
                    </div>
                    {selectedActivity.steps.map((st, idx) => (
                      <div key={idx} className="flex items-center gap-2 font-mono text-[11.5px]">
                        {st.status === "running" ? (
                          <Loader2 className="h-3 w-3 animate-spin text-blue-500" />
                        ) : (
                          <CheckCircle2 className="h-3 w-3 text-emerald-500" />
                        )}
                        <span className="font-medium text-zinc-800 dark:text-zinc-200">{st.name || st.kind}</span>
                        {st.summary && <span className="truncate text-zinc-400">{st.summary}</span>}
                      </div>
                    ))}
                  </div>
                )}

                {selectedActivity.changedFiles && selectedActivity.changedFiles.length > 0 && (
                  <div className="space-y-1.5">
                    <div className="text-[11.5px] font-medium text-zinc-500">
                      {t("harness.runtime.changedFiles")}
                    </div>
                    <div className="flex flex-wrap gap-1.5">
                      {selectedActivity.changedFiles.map((fp) => (
                        <button
                          key={fp}
                          type="button"
                          onClick={() => onOpenFile?.(fp, { preferDiff: true })}
                          className="inline-flex items-center gap-1.5 rounded-lg border border-blue-200 bg-blue-50/70 px-2.5 py-1 font-mono text-[11.5px] text-blue-700 hover:bg-blue-100/70 dark:border-blue-900 dark:bg-blue-500/16 dark:text-blue-300 cursor-pointer"
                        >
                          <FileDiff className="h-3.5 w-3.5" />
                          <span>{fp}</span>
                        </button>
                      ))}
                    </div>
                  </div>
                )}

                {(selectedActivity.outputPreview || selectedActivity.liveOutput) && (
                  <div className="rounded-2xl border border-zinc-200/80 bg-white p-4 text-[12.5px] dark:border-zinc-800 dark:bg-zinc-900/60">
                    <MarkdownRenderer content={selectedActivity.outputPreview || selectedActivity.liveOutput || ""} />
                  </div>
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
export function HarnessAgentSquadTab({
  ctx,
  initialSelectedAgentId = null,
}: {
  ctx: HarnessSubViewContext
  initialSelectedAgentId?: string | null
}) {
  const { t } = useTranslation()
  const { overview, client, onNavigate, onSwitchToHarnessChat } = ctx
  const blueprints = overview?.agentBlueprints ?? []
  const squads = overview?.squadRuns ?? []

  const [query, setQuery] = useState("")
  const [selection, setSelection] = useState<{ kind: "agent" | "squad"; id: string } | null>(() => {
    if (initialSelectedAgentId) return { kind: "agent", id: initialSelectedAgentId }
    if (blueprints[0]) return { kind: "agent", id: blueprints[0].name }
    if (squads[0]) return { kind: "squad", id: squads[0].squadRunId }
    return null
  })
  const [inspected, setInspected] = useState<HarnessInspectResponse | null>(null)
  const [inspectLoading, setInspectLoading] = useState(false)
  const [copiedInstr, setCopiedInstr] = useState(false)

  useEffect(() => {
    if (initialSelectedAgentId) {
      setSelection({ kind: "agent", id: initialSelectedAgentId })
    }
  }, [initialSelectedAgentId])

  const effectiveSelection = useMemo(() => {
    if (selection) {
      if (selection.kind === "agent" && blueprints.some((b) => b.name === selection.id)) return selection
      if (selection.kind === "squad" && squads.some((s) => s.squadRunId === selection.id)) return selection
    }
    if (blueprints[0]) return { kind: "agent" as const, id: blueprints[0].name }
    if (squads[0]) return { kind: "squad" as const, id: squads[0].squadRunId }
    return null
  }, [selection, blueprints, squads])

  useEffect(() => {
    if (!effectiveSelection) {
      setInspected(null)
      return
    }
    let cancelled = false
    setInspectLoading(true)
    void client
      .inspectHarnessEntity(effectiveSelection.kind, effectiveSelection.id)
      .then((res) => {
        if (!cancelled) setInspected(res)
      })
      .catch(() => {
        if (!cancelled) setInspected(null)
      })
      .finally(() => {
        if (!cancelled) setInspectLoading(false)
      })
    return () => {
      cancelled = true
    }
  }, [client, effectiveSelection?.kind, effectiveSelection?.id])

  const filteredAgents = useMemo(() => {
    const q = query.trim().toLowerCase()
    if (!q) return blueprints
    return blueprints.filter(
      (b) => b.name.toLowerCase().includes(q) || (b.description || "").toLowerCase().includes(q),
    )
  }, [blueprints, query])

  const filteredSquads = useMemo(() => {
    const q = query.trim().toLowerCase()
    if (!q) return squads
    return squads.filter(
      (s) => s.objective.toLowerCase().includes(q) || s.squadRunId.toLowerCase().includes(q),
    )
  }, [squads, query])

  const selectedAgent =
    effectiveSelection?.kind === "agent"
      ? blueprints.find((b) => b.name === effectiveSelection.id) ?? null
      : null
  const selectedSquad =
    effectiveSelection?.kind === "squad"
      ? squads.find((s) => s.squadRunId === effectiveSelection.id) ?? null
      : null

  const cleanRuntimeTag = (raw: string) => raw.replace(/^runtime:/i, "")

  return (
    <div className="flex min-h-0 flex-1 overflow-hidden">
      {/* Left Identity & Organization Catalog Rail */}
      <div className="flex w-[248px] shrink-0 flex-col border-r border-zinc-200/80 bg-[#FAFAFB] dark:border-zinc-800/80 dark:bg-[#111113]">
        <div className="border-b border-zinc-200/70 p-3 dark:border-zinc-800/70">
          <div className="relative">
            <Search className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-zinc-400" />
            <Input
              type="text"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder={t("harness.runtime.searchAgentPlaceholder")}
              className="rounded-xl pr-7 pl-8 text-[12px]"
            />
            {query && (
              <Tip content={t("common.clearSearch")}>
                <button
                  type="button"
                  onClick={() => setQuery("")}
                  aria-label={t("common.clearSearch")}
                  className="absolute top-1/2 right-2 -translate-y-1/2 rounded p-0.5 text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
                >
                  <X className="h-3 w-3" />
                </button>
              </Tip>
            )}
          </div>
        </div>

        <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-2.5">
          <div>
            <div className="flex items-center justify-between px-2 pb-1 text-[11px] font-semibold tracking-wide text-zinc-400 uppercase">
              <span>{t("harness.runtime.agents")}</span>
              <span className="font-mono">{filteredAgents.length}</span>
            </div>
            <div className="space-y-0.5">
              {filteredAgents.map((bp) => {
                const active = effectiveSelection?.kind === "agent" && effectiveSelection.id === bp.name
                return (
                  <button
                    key={bp.name}
                    type="button"
                    onClick={() => setSelection({ kind: "agent", id: bp.name })}
                    className={cn(
                      "flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-[12.5px] transition-colors cursor-pointer",
                      active
                        ? "bg-white font-medium text-zinc-900 shadow-2xs ring-1 ring-zinc-200/80 dark:bg-zinc-800/90 dark:text-zinc-100 dark:ring-zinc-700"
                        : "text-zinc-600 hover:bg-white/70 dark:text-zinc-300 dark:hover:bg-zinc-900/60",
                    )}
                  >
                    <div className="flex min-w-0 items-center gap-2">
                      <Bot className="h-3.5 w-3.5 shrink-0 text-violet-500" />
                      <span className="truncate">{bp.name}</span>
                    </div>
                    <span className="shrink-0 font-mono text-[10px] text-zinc-400">
                      {bp.capabilities?.[0] ? cleanRuntimeTag(bp.capabilities[0]) : `v${bp.version}`}
                    </span>
                  </button>
                )
              })}
            </div>
          </div>

          <div>
            <div className="flex items-center justify-between px-2 pb-1 text-[11px] font-semibold tracking-wide text-zinc-400 uppercase">
              <span>{t("harness.runtime.squads")}</span>
              <span className="font-mono">{filteredSquads.length}</span>
            </div>
            <div className="space-y-0.5">
              {filteredSquads.map((sq) => {
                const active = effectiveSelection?.kind === "squad" && effectiveSelection.id === sq.squadRunId
                return (
                  <button
                    key={sq.squadRunId}
                    type="button"
                    onClick={() => setSelection({ kind: "squad", id: sq.squadRunId })}
                    className={cn(
                      "flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-[12.5px] transition-colors cursor-pointer",
                      active
                        ? "bg-white font-medium text-zinc-900 shadow-2xs ring-1 ring-zinc-200/80 dark:bg-zinc-800/90 dark:text-zinc-100 dark:ring-zinc-700"
                        : "text-zinc-600 hover:bg-white/70 dark:text-zinc-300 dark:hover:bg-zinc-900/60",
                    )}
                  >
                    <div className="flex min-w-0 items-center gap-2">
                      <Users className="h-3.5 w-3.5 shrink-0 text-blue-500" />
                      <span className="truncate">{sq.objective}</span>
                    </div>
                    <span className="shrink-0 font-mono text-[10px] text-zinc-400">
                      {t("harness.runtime.membersUnit", { count: (sq.memberIds?.length ?? 0) + 1 })}
                    </span>
                  </button>
                )
              })}
            </div>
          </div>
        </div>

        <div className="border-t border-zinc-200/70 p-2.5 dark:border-zinc-800/70">
          <Button
            size="sm"
            variant="outline"
            className="w-full justify-center"
            onClick={() => onSwitchToHarnessChat(t("harness.prompts.newAgentSquad"))}
          >
            <Sparkles className="h-3.5 w-3.5 text-violet-500" />
            <span>{t("harness.runtime.newAgentSquad")}</span>
          </Button>
        </div>
      </div>

      {/* Right Persistent Detail Pane */}
      <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
        {selectedAgent ? (
          <div className="mx-auto max-w-3xl space-y-5">
            <div className="flex flex-wrap items-start justify-between gap-3">
              <div>
                <div className="flex flex-wrap items-center gap-2">
                  <Bot className="h-5 w-5 text-violet-500" />
                  <h2 className="text-[17px] font-semibold text-zinc-900 dark:text-zinc-100">
                    {inspected?.name || selectedAgent.name}
                  </h2>
                  <Badge variant="violet">
                    {cleanRuntimeTag(inspected?.role || selectedAgent.capabilities?.[0] || "agent")}
                  </Badge>
                  {inspected?.hostAccess && (
                    <Badge variant="outline">
                      {t("harness.runtime.hostAccess", { access: inspected.hostAccess })}
                    </Badge>
                  )}
                </div>
                <div className="mt-1 font-mono text-[11.5px] text-zinc-400">
                  {selectedAgent.name}
                  {selectedAgent.description ? ` · ${selectedAgent.description}` : ""}
                </div>
              </div>
              <div className="flex items-center gap-2">
                <Button
                  size="sm"
                  variant="outline"
                  onClick={() =>
                    onSwitchToHarnessChat(t("harness.prompts.adjustAgentConfig", { name: selectedAgent.name }))
                  }
                >
                  {t("harness.runtime.adjustConfig")}
                </Button>
                <Button
                  size="sm"
                  variant="primary"
                  onClick={() =>
                    onSwitchToHarnessChat(t("harness.prompts.dispatchAgent", { name: selectedAgent.name }))
                  }
                >
                  <Play className="h-3.5 w-3.5" />
                  <span>{t("harness.runtime.dispatchNow")}</span>
                </Button>
              </div>
            </div>

            {inspectLoading ? (
              <div className="flex items-center gap-2 py-6 text-[12.5px] text-zinc-400">
                <Loader2 className="h-4 w-4 animate-spin" />
                <span>{t("harness.runtime.loadingInspect")}</span>
              </div>
            ) : (
              <>
                <div className="rounded-2xl border border-zinc-200/85 bg-white p-4 dark:border-zinc-800 dark:bg-zinc-900/60">
                  <div className="text-[11.5px] font-semibold text-zinc-500">
                    {t("harness.runtime.runtimeAndSquad")}
                  </div>
                  <div className="mt-2 flex flex-wrap gap-1.5">
                    {(inspected?.runtimes && inspected.runtimes.length > 0
                      ? inspected.runtimes
                      : selectedAgent.capabilities ?? []
                    ).map((rt) => (
                      <button
                        key={rt}
                        type="button"
                        onClick={() => onNavigate("providers")}
                        className="rounded-lg border border-zinc-200/90 bg-[#FAFAFB] px-2.5 py-1 font-mono text-[11.5px] text-zinc-700 hover:border-blue-400 hover:text-blue-700 dark:hover:text-blue-300 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 cursor-pointer"
                      >
                        {cleanRuntimeTag(rt)}
                      </button>
                    ))}
                    {squads
                      .filter(
                        (sq) =>
                          sq.leaderId === selectedAgent.name ||
                          (sq.memberIds ?? []).includes(selectedAgent.name),
                      )
                      .map((sq) => (
                        <button
                          key={sq.squadRunId}
                          type="button"
                          onClick={() => setSelection({ kind: "squad", id: sq.squadRunId })}
                          className="inline-flex items-center gap-1 rounded-lg border border-blue-200/90 bg-blue-50/60 px-2.5 py-1 text-[11.5px] text-blue-700 hover:bg-blue-100/70 dark:border-blue-900 dark:bg-blue-500/16 dark:text-blue-300 cursor-pointer"
                        >
                          <Users className="h-3 w-3" />
                          <span>
                            {sq.objective}
                            {sq.leaderId === selectedAgent.name ? t("harness.runtime.leaderTag") : ""}
                          </span>
                        </button>
                      ))}
                    {inspected?.preset && (
                      <Badge variant="blue">
                        {t("harness.runtime.presetTag", { preset: inspected.preset })}
                      </Badge>
                    )}
                  </div>
                </div>

                <div className="rounded-2xl border border-zinc-200/85 bg-white p-5 dark:border-zinc-800 dark:bg-zinc-900/60">
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-[12px] font-semibold text-zinc-700 dark:text-zinc-200">
                      {t("harness.runtime.systemInstructions")}
                    </span>
                    <div className="flex items-center gap-2">
                      {inspected?.instructions && (
                        <span className="font-mono text-[10.5px] text-zinc-400">
                          {t("harness.runtime.charsCount", { count: inspected.instructions.length })}
                        </span>
                      )}
                      {(inspected?.instructions || selectedAgent.description) && (
                        <button
                          type="button"
                          onClick={() => {
                            void navigator.clipboard?.writeText(
                              inspected?.instructions || selectedAgent.description || "",
                            )
                            setCopiedInstr(true)
                            window.setTimeout(() => setCopiedInstr(false), 1400)
                          }}
                          className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[11px] text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                        >
                          {copiedInstr ? (
                            <Check className="h-3 w-3 text-emerald-500" />
                          ) : (
                            <Copy className="h-3 w-3" />
                          )}
                          <span>{copiedInstr ? t("common.copied") : t("common.copy")}</span>
                        </button>
                      )}
                    </div>
                  </div>
                  <pre className="mt-3 max-h-[320px] overflow-y-auto rounded-xl bg-[#FAFAFB] p-3.5 font-mono text-[12px] leading-relaxed text-zinc-700 whitespace-pre-wrap dark:bg-[#0B0B0D] dark:text-zinc-300">
                    {inspected?.instructions || selectedAgent.description || t("harness.runtime.noInstructions")}
                  </pre>
                </div>

                {inspected?.prompts && inspected.prompts.length > 0 && (
                  <div className="space-y-2 rounded-2xl border border-zinc-200/85 bg-white p-5 dark:border-zinc-800 dark:bg-zinc-900/60">
                    <div className="text-[12px] font-semibold text-zinc-700 dark:text-zinc-200">
                      {t("harness.runtime.promptsTitle", { count: inspected.prompts.length })}
                    </div>
                    <div className="space-y-2">
                      {inspected.prompts.map((pr, idx) => (
                        <div
                          key={idx}
                          className="flex items-start justify-between gap-3 rounded-xl border border-zinc-200/70 bg-[#FAFAFB] p-3 text-[12px] dark:border-zinc-800 dark:bg-zinc-950/40"
                        >
                          <span className="leading-relaxed text-zinc-700 dark:text-zinc-300">{pr}</span>
                          <Button
                            size="sm"
                            variant="outline"
                            className="shrink-0"
                            onClick={() =>
                              onSwitchToHarnessChat(
                                t("harness.prompts.dispatchAgentPrompt", {
                                  name: selectedAgent.name,
                                  prompt: pr,
                                }),
                              )
                            }
                          >
                            {t("harness.runtime.usePrompt")}
                          </Button>
                        </div>
                      ))}
                    </div>
                  </div>
                )}
              </>
            )}
          </div>
        ) : selectedSquad ? (
          <div className="mx-auto max-w-3xl space-y-5">
            <div className="flex flex-wrap items-start justify-between gap-3">
              <div>
                <div className="flex items-center gap-2">
                  <Users className="h-5 w-5 text-blue-500" />
                  <h2 className="text-[17px] font-semibold text-zinc-900 dark:text-zinc-100">
                    {inspected?.name || selectedSquad.objective}
                  </h2>
                  {typeof (inspected?.leaderTurnBudget ?? selectedSquad.leaderTurnBudget) === "number" && (
                    <Badge variant="blue">
                      {t("harness.runtime.budgetTurns", {
                        count: inspected?.leaderTurnBudget ?? selectedSquad.leaderTurnBudget,
                      })}
                    </Badge>
                  )}
                </div>
                <div className="mt-1 font-mono text-[11.5px] text-zinc-400">
                  {selectedSquad.squadRunId}
                </div>
              </div>
              <div className="flex items-center gap-2">
                <Button size="sm" variant="outline" onClick={() => onNavigate("live")}>
                  {t("harness.runtime.viewInCanvas")}
                </Button>
                <Button
                  size="sm"
                  variant="primary"
                  onClick={() =>
                    onSwitchToHarnessChat(
                      t("harness.prompts.launchSquad", {
                        id: selectedSquad.squadRunId,
                        objective: selectedSquad.objective,
                      }),
                    )
                  }
                >
                  <Play className="h-3.5 w-3.5" />
                  <span>{t("harness.runtime.launchSquad")}</span>
                </Button>
              </div>
            </div>

            <div className="space-y-3 rounded-2xl border border-zinc-200/85 bg-white p-5 dark:border-zinc-800 dark:bg-zinc-900/60">
              <div className="text-[12px] font-semibold text-zinc-700 dark:text-zinc-200">
                {t("harness.runtime.squadMembers")}
              </div>
              <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                {[
                  { id: inspected?.leader || selectedSquad.leaderId, role: t("harness.runtime.roleLeader") },
                  ...(inspected?.workers ?? selectedSquad.memberIds ?? []).map((w) => ({
                    id: w,
                    role: t("harness.runtime.roleMember"),
                  })),
                ].map((m) => (
                  <button
                    key={`${m.role}-${m.id}`}
                    type="button"
                    onClick={() => setSelection({ kind: "agent", id: m.id })}
                    className="group flex items-center justify-between rounded-xl border border-zinc-200/85 bg-[#FAFAFB] px-3.5 py-2.5 text-left transition-colors hover:border-blue-400 dark:border-zinc-800 dark:bg-zinc-950/40 cursor-pointer"
                  >
                    <div className="flex items-center gap-2">
                      <Bot className="h-4 w-4 text-violet-500" />
                      <div>
                        <div className="text-[12.5px] font-medium text-zinc-900 dark:text-zinc-100">{m.id}</div>
                        <div className="text-[11px] text-zinc-400">{m.role}</div>
                      </div>
                    </div>
                    <ChevronRight className="h-3.5 w-3.5 text-zinc-300 transition-colors group-hover:text-blue-500 dark:text-zinc-600" />
                  </button>
                ))}
              </div>
              {(inspected?.summary || selectedSquad.synthesisReport) && (
                <pre className="mt-2 max-h-56 overflow-auto rounded-xl bg-[#FAFAFB] p-3 font-mono text-[11.5px] text-zinc-600 whitespace-pre-wrap dark:bg-[#0B0B0D] dark:text-zinc-300">
                  {selectedSquad.synthesisReport || inspected?.summary}
                </pre>
              )}
            </div>
          </div>
        ) : (
          <div className="flex h-full items-center justify-center text-[13px] text-zinc-400">
            {t("harness.runtime.noAgentOrSquad")}
          </div>
        )}
      </div>
    </div>
  )
}

/** Runtimes & Local Clients */
export function HarnessProvidersTab({ ctx }: { ctx: HarnessSubViewContext }) {
  const { t } = useTranslation()
  const {
    overview,
    providerConfig,
    activeModel,
    client,
    busyAction,
    runAction,
    onNavigate,
    onOpenModels,
    onOpenRuntimeModal,
    onSwitchToHarnessChat,
  } = ctx

  const runtimes = overview?.runtimes ?? []
  const acpPresets = overview?.acpPresets ?? []
  const detectedInstallations = overview?.detectedInstallations ?? []
  const blueprints = overview?.agentBlueprints ?? []

  const [selectedId, setSelectedId] = useState<string | null>(runtimes[0]?.id ?? null)
  const [copiedEndpoint, setCopiedEndpoint] = useState(false)
  const [confirmRemoveId, setConfirmRemoveId] = useState<string | null>(null)

  const selectedRuntime = useMemo(
    () => runtimes.find((r) => r.id === selectedId) ?? runtimes[0] ?? null,
    [runtimes, selectedId],
  )

  useEffect(() => {
    setConfirmRemoveId(null)
  }, [selectedRuntime?.id])

  const haRuntimes = useMemo(
    () => runtimes.filter((r) => r.source === "ha-cli" || r.id.startsWith("ha:")),
    [runtimes],
  )
  const localRuntimes = useMemo(
    () => runtimes.filter((r) => r.source !== "ha-cli" && !r.id.startsWith("ha:")),
    [runtimes],
  )

  const compatibleAgents = useMemo(() => {
    if (!selectedRuntime) return []
    const rtKind = selectedRuntime.runtimeType.replace(/^ha:/, "").toLowerCase()
    return blueprints.filter((bp) => {
      const runtimeCaps = (bp.capabilities ?? [])
        .filter((c) => c.toLowerCase().startsWith("runtime:"))
        .map((c) => c.toLowerCase().replace("runtime:", ""))
      if (runtimeCaps.length === 0) return true
      if (rtKind === "ai4j-sdk") return true
      return runtimeCaps.some((rc) => rc.includes(rtKind) || rtKind.includes(rc))
    })
  }, [selectedRuntime, blueprints])

  const isProbing = Boolean(selectedRuntime && busyAction === `probe-${selectedRuntime.id}`)

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
      {/* Compact Top Provider & Local Client Detection Bar */}
      <div className="shrink-0 border-b border-zinc-200/80 bg-white px-6 py-3.5 dark:border-zinc-800/80 dark:bg-[#0C0C0E]">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex flex-wrap items-center gap-2 text-[12.5px]">
            <KeyRound className="h-4 w-4 text-zinc-400" />
            <span className="font-semibold text-zinc-900 dark:text-zinc-100">
              {t("harness.runtime.mainChatModel", {
                provider: providerConfig?.provider || t("harness.runtime.unconfigured"),
              })}
            </span>
            <span className="rounded-md bg-zinc-100 px-2 py-0.5 font-mono text-[11px] text-zinc-700 dark:bg-zinc-800 dark:text-zinc-300">
              {activeModel || providerConfig?.model || "-"}
            </span>
            <Badge variant={providerConfig?.apiKeyConfigured ? "emerald" : "amber"}>
              {providerConfig?.apiKeyConfigured
                ? t("harness.runtime.keyConfigured")
                : t("harness.runtime.keyPending")}
            </Badge>
          </div>
          <div className="flex items-center gap-2">
            {onOpenModels && (
              <Button size="sm" variant="outline" onClick={onOpenModels}>
                <KeyRound className="h-3.5 w-3.5" />
                <span>{t("harness.runtime.configModelsKey")}</span>
              </Button>
            )}
            <Button
              size="sm"
              variant="outline"
              onClick={() => onSwitchToHarnessChat(t("harness.prompts.configureRuntimeInChat"))}
            >
              <Sparkles className="h-3.5 w-3.5 text-blue-500" />
              <span>{t("harness.runtime.configInChat")}</span>
            </Button>
          </div>
        </div>

        {/* Local ACP Agent CLI Detection Pills (Existence + Local Version + Agent Brand Icon) */}
        <AcpClientDetectionBar
          presets={acpPresets}
          detectedInstallations={detectedInstallations}
          isScanning={busyAction === "detect-acp"}
          onRescan={() =>
            void runAction(
              "detect-acp",
              async () => { await client.listRuntimeInstances(true) },
              t("harness.refreshedState"),
            )
          }
          onSelectPreset={(prefill) => onOpenRuntimeModal(prefill)}
        />
        <A2aInboundServerCard
          status={overview?.a2aServer ?? null}
          busyAction={busyAction}
          onStart={(input) => runAction("a2a-server-start", async () => { await client.startInboundA2aServer(input) }, t("a2aInbound.startedToast"))}
          onStop={() => runAction("a2a-server-stop", async () => { await client.stopInboundA2aServer() }, t("a2aInbound.stoppedToast"))}
        />
      </div>

      {/* CatalogSplit: Left Instance Rail + Right Instance Detail */}
      <div className="flex min-h-0 flex-1 overflow-hidden">
        <div className="flex w-[248px] shrink-0 flex-col border-r border-zinc-200/80 bg-[#FAFAFB] dark:border-zinc-800/80 dark:bg-[#111113]">
          <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-2.5">
            {haRuntimes.length > 0 && (
              <div>
                <div className="flex items-center justify-between px-2 pb-1 text-[11px] font-semibold tracking-wide text-zinc-400 uppercase">
                  <span>{t("harness.runtime.haManaged")}</span>
                  <span className="font-mono">{haRuntimes.length}</span>
                </div>
                <div className="space-y-0.5">
                  {haRuntimes.map((rt) => (
                    <button
                      key={rt.id}
                      type="button"
                      onClick={() => setSelectedId(rt.id)}
                      className={cn(
                        "flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-[12.5px] transition-colors cursor-pointer",
                        selectedRuntime?.id === rt.id
                          ? "bg-white font-medium text-zinc-900 shadow-2xs ring-1 ring-zinc-200/80 dark:bg-zinc-800/90 dark:text-zinc-100 dark:ring-zinc-700"
                          : "text-zinc-600 hover:bg-white/70 dark:text-zinc-300 dark:hover:bg-zinc-900/60",
                      )}
                    >
                      <div className="flex min-w-0 items-center gap-2">
                        <RuntimeCliIcon runtime={rt} />
                        <span className="truncate">{rt.name}</span>
                      </div>
                      <span className="flex shrink-0 items-center gap-1.5 font-mono text-[10px] text-zinc-400">
                        {formatShortVersion(rt.version) ? `v${formatShortVersion(rt.version)}` : rt.runtimeType.replace(/^ha:/, "")}
                        <span className={cn("h-1.5 w-1.5 rounded-full", healthDot(rt.health))} />
                      </span>
                    </button>
                  ))}
                </div>
              </div>
            )}

            <div>
              <div className="flex items-center justify-between px-2 pb-1 text-[11px] font-semibold tracking-wide text-zinc-400 uppercase">
                <span>{t("harness.runtime.ai4jLocal")}</span>
                <span className="font-mono">{localRuntimes.length}</span>
              </div>
              <div className="space-y-0.5">
                {localRuntimes.map((rt) => (
                  <button
                    key={rt.id}
                    type="button"
                    onClick={() => setSelectedId(rt.id)}
                    className={cn(
                      "flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-[12.5px] transition-colors cursor-pointer",
                      selectedRuntime?.id === rt.id
                        ? "bg-white font-medium text-zinc-900 shadow-2xs ring-1 ring-zinc-200/80 dark:bg-zinc-800/90 dark:text-zinc-100 dark:ring-zinc-700"
                        : "text-zinc-600 hover:bg-white/70 dark:text-zinc-300 dark:hover:bg-zinc-900/60",
                    )}
                  >
                    <div className="flex min-w-0 items-center gap-2">
                      <RuntimeCliIcon runtime={rt} />
                      <span className="truncate">{rt.name}</span>
                    </div>
                    <span className="flex shrink-0 items-center gap-1.5 font-mono text-[10px] text-zinc-400">
                      {formatShortVersion(rt.version) ? `v${formatShortVersion(rt.version)}` : rt.runtimeType}
                      <span className={cn("h-1.5 w-1.5 rounded-full", healthDot(rt.health))} />
                    </span>
                  </button>
                ))}
              </div>
            </div>
          </div>

          <div className="border-t border-zinc-200/70 p-2.5 dark:border-zinc-800/70">
            <Button
              size="sm"
              variant="outline"
              className="w-full justify-center"
              onClick={() => onOpenRuntimeModal()}
            >
              <Plus className="h-3.5 w-3.5" />
              <span>{t("harness.runtime.addLocalInstance")}</span>
            </Button>
          </div>
        </div>

        {/* Right Persistent Runtime Detail */}
        <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
          {selectedRuntime ? (
            <div className="mx-auto max-w-3xl space-y-5">
              <div className="flex items-start justify-between gap-3">
                <div className="min-w-0 flex-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <RuntimeCliIcon runtime={selectedRuntime} className="h-5 w-5 shrink-0" />
                    <h2 className="truncate text-[16px] font-semibold text-zinc-900 dark:text-zinc-100">
                      {selectedRuntime.name}
                    </h2>
                    {formatShortVersion(selectedRuntime.version) && (
                      <Badge variant="outline" className="font-mono">
                        v{formatShortVersion(selectedRuntime.version)}
                      </Badge>
                    )}
                    <Badge variant="outline">{selectedRuntime.runtimeType.replace(/^ha:/, "")}</Badge>
                    {selectedRuntime.protocol && <Badge variant="outline" className="font-mono">{selectedRuntime.protocol}</Badge>}
                    {(selectedRuntime.source === "ha-cli" || selectedRuntime.id.startsWith("ha:")) && (
                      <Badge variant="blue">{t("harness.runtime.haManaged")}</Badge>
                    )}
                  </div>
                  <div className="mt-1 truncate font-mono text-[11px] text-zinc-400">
                    {selectedRuntime.id}
                    {selectedRuntime.executablePath ? ` · ${selectedRuntime.executablePath}` : ""}
                  </div>
                </div>
                <div className="flex shrink-0 items-center gap-1.5">
                  <Button
                    size="sm"
                    variant="outline"
                    disabled={isProbing}
                    onClick={() =>
                      void runAction(
                        `probe-${selectedRuntime.id}`,
                        async () => {
                          await client.probeRuntimeInstance(selectedRuntime.id)
                        },
                        t("harness.runtime.probeDone", { name: selectedRuntime.name }),
                      )
                    }
                  >
                    {isProbing ? (
                      <Loader2 className="h-3.5 w-3.5 animate-spin text-blue-500" />
                    ) : (
                      <ShieldCheck className="h-3.5 w-3.5 text-emerald-500" />
                    )}
                    <span>{isProbing ? t("harness.runtime.probing") : t("harness.runtime.probeConnectivity")}</span>
                  </Button>
                  {!selectedRuntime.builtin &&
                    selectedRuntime.source !== "ha-cli" &&
                    !selectedRuntime.id.startsWith("ha:") &&
                    (confirmRemoveId === selectedRuntime.id ? (
                      <div className="inline-flex items-center gap-1">
                        <Button
                          size="sm"
                          variant="primary"
                          onClick={() =>
                            void runAction(
                              `rm-${selectedRuntime.id}`,
                              async () => {
                                await client.removeRuntimeInstance(selectedRuntime.id)
                                setConfirmRemoveId(null)
                              },
                              t("harness.runtime.removedInstance", { name: selectedRuntime.name }),
                            )
                          }
                        >
                          {t("common.confirmRemove")}
                        </Button>
                        <Button size="sm" variant="ghost" onClick={() => setConfirmRemoveId(null)}>
                          {t("common.cancel")}
                        </Button>
                      </div>
                    ) : (
                      <Button
                        size="sm"
                        variant="ghost"
                        onClick={() => setConfirmRemoveId(selectedRuntime.id)}
                      >
                        <Trash2 className="h-3.5 w-3.5 text-rose-500" />
                        <span>{t("common.remove")}</span>
                      </Button>
                    ))}
                </div>
              </div>

              {/* Runtime Metadata Grid */}
              <div className="grid grid-cols-1 gap-3.5 rounded-2xl border border-zinc-200/85 bg-white p-5 text-[12.5px] sm:grid-cols-2 dark:border-zinc-800 dark:bg-zinc-900/60">
                <div>
                  <div className="text-[11px] text-zinc-400">{t("harness.runtime.defaultModel")}</div>
                  <div className="mt-0.5 break-all font-mono text-zinc-800 dark:text-zinc-200">
                    {selectedRuntime.model || t("harness.runtime.followMainModel")}
                  </div>
                </div>
                <div>
                  <div className="text-[11px] text-zinc-400">{t("harness.runtime.authAndStatus")}</div>
                  <div className="mt-0.5 flex items-center gap-1.5 font-mono text-zinc-800 dark:text-zinc-200">
                    <span>{selectedRuntime.authMode || (selectedRuntime.apiKeyConfigured ? "api-key" : "local")}</span>
                    <Badge
                      variant={
                        selectedRuntime.health === "ready" || selectedRuntime.health === "online"
                          ? "emerald"
                          : "amber"
                      }
                    >
                      {healthLabel(selectedRuntime.health)}
                    </Badge>
                  </div>
                </div>
                {selectedRuntime.providerId && (
                  <div>
                    <div className="text-[11px] text-zinc-400">Provider ID</div>
                    <div className="mt-0.5 font-mono text-zinc-800 dark:text-zinc-200">
                      {selectedRuntime.providerId}
                    </div>
                  </div>
                )}
                {(selectedRuntime.command || selectedRuntime.baseUrl) && (
                  <div className="min-w-0">
                    <div className="text-[11px] text-zinc-400">
                      {selectedRuntime.command
                        ? t("harness.runtime.launchCommand")
                        : t("harness.runtime.serviceEndpoint")}
                    </div>
                    <div className="mt-0.5 flex items-center gap-1.5">
                      <span
                        title={
                          selectedRuntime.command
                            ? `${selectedRuntime.command} ${(selectedRuntime.args ?? []).join(" ")}`
                            : selectedRuntime.baseUrl || ""
                        }
                        className="min-w-0 truncate font-mono text-[12px] text-zinc-800 dark:text-zinc-200"
                      >
                        {selectedRuntime.command
                          ? `${selectedRuntime.command} ${(selectedRuntime.args ?? []).join(" ")}`
                          : selectedRuntime.baseUrl}
                      </span>
                      <button
                        type="button"
                        onClick={() => {
                          const txt = selectedRuntime.command
                            ? `${selectedRuntime.command} ${(selectedRuntime.args ?? []).join(" ")}`
                            : selectedRuntime.baseUrl || ""
                          void navigator.clipboard?.writeText(txt)
                          setCopiedEndpoint(true)
                          window.setTimeout(() => setCopiedEndpoint(false), 1400)
                        }}
                        title={t("common.copy")}
                        className="shrink-0 rounded p-0.5 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                      >
                        {copiedEndpoint ? (
                          <Check className="h-3 w-3 text-emerald-500" />
                        ) : (
                          <Copy className="h-3 w-3" />
                        )}
                      </button>
                    </div>
                  </div>
                )}
                {selectedRuntime.permissionMode && (
                  <div>
                    <div className="text-[11px] text-zinc-400">{t("harness.runtime.permissionIsolation")}</div>
                    <div className="mt-0.5 flex flex-wrap items-center gap-1.5 font-mono text-[11.5px] text-zinc-800 dark:text-zinc-200">
                      <Badge variant="outline">{selectedRuntime.permissionMode}</Badge>
                      {selectedRuntime.isolationState && (
                        <span className="text-zinc-500">{selectedRuntime.isolationState}</span>
                      )}
                    </div>
                  </div>
                )}
                {selectedRuntime.models && selectedRuntime.models.length > 0 && (
                  <div className="sm:col-span-2">
                    <div className="text-[11px] text-zinc-400">
                      {t("harness.runtime.availableModels", { count: selectedRuntime.models.length })}
                    </div>
                    <div className="mt-1.5 flex flex-wrap gap-1.5">
                      {selectedRuntime.models.map((m) => (
                        <span
                          key={m}
                          className="rounded-lg bg-zinc-100 px-2 py-0.5 font-mono text-[11px] text-zinc-700 dark:bg-zinc-800 dark:text-zinc-300"
                        >
                          {m}
                        </span>
                      ))}
                    </div>
                  </div>
                )}
                {selectedRuntime.capabilities && selectedRuntime.capabilities.length > 0 && (
                  <div className="sm:col-span-2">
                    <div className="text-[11px] text-zinc-400">
                      {t("harness.runtime.capabilities", { count: selectedRuntime.capabilities.length })}
                    </div>
                    <div className="mt-1.5 flex flex-wrap gap-1.5">
                      {selectedRuntime.capabilities.map((cap) => (
                        <span
                          key={cap}
                          title={cap}
                          className="rounded-md border border-emerald-200/80 bg-emerald-50/50 px-2 py-0.5 text-[11px] text-emerald-700 dark:border-emerald-900/60 dark:bg-emerald-500/12 dark:text-emerald-300"
                        >
                          {formatCapabilityLabel(cap)}
                        </span>
                      ))}
                    </div>
                  </div>
                )}
                {selectedRuntime.skills && selectedRuntime.skills.length > 0 && (
                  <div className="sm:col-span-2">
                    <div className="text-[11px] text-zinc-400">{t("a2aInbound.skillsTitle", { count: selectedRuntime.skills.length })}</div>
                    <div className="mt-1.5 flex flex-wrap gap-1.5">
                      {selectedRuntime.skills.map((sk, idx) => (
                        <span key={sk.id || sk.name || idx} title={sk.description || sk.name} className="rounded-md border border-blue-200/80 bg-blue-50/50 px-2 py-0.5 text-[11px] text-blue-700 dark:border-blue-900/60 dark:bg-blue-500/12 dark:text-blue-300">
                          {sk.name || sk.id}
                        </span>
                      ))}
                    </div>
                  </div>
                )}
                {selectedRuntime.probeMessage && (
                  <div className="sm:col-span-2">
                    <div className="text-[11px] text-zinc-400">{t("harness.runtime.probeResult")}</div>
                    <div className="mt-0.5 font-mono text-[11.5px] text-zinc-600 dark:text-zinc-300">
                      {selectedRuntime.probeMessage}
                    </div>
                  </div>
                )}
              </div>

              {/* Compatible Agents */}
              <div className="space-y-2.5 rounded-2xl border border-zinc-200/85 bg-white p-5 dark:border-zinc-800 dark:bg-zinc-900/60">
                <div className="flex items-center justify-between">
                  <span className="text-[12px] font-semibold text-zinc-700 dark:text-zinc-200">
                    {t("harness.runtime.compatibleAgents", { count: compatibleAgents.length })}
                  </span>
                  <span className="text-[11px] text-zinc-400">{t("harness.runtime.compatibleHint")}</span>
                </div>
                {compatibleAgents.length === 0 ? (
                  <div className="text-[12px] text-zinc-400">{t("harness.runtime.noCompatibleAgents")}</div>
                ) : (
                  <div className="flex flex-wrap gap-2">
                    {compatibleAgents.map((bp) => (
                      <button
                        key={bp.name}
                        type="button"
                        onClick={() => onNavigate("agentSquad", { agentId: bp.name })}
                        className="inline-flex items-center gap-1.5 rounded-xl border border-zinc-200/90 bg-[#FAFAFB] px-3 py-1.5 text-[12px] text-zinc-700 hover:border-blue-400 hover:text-blue-700 dark:hover:text-blue-300 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-200 cursor-pointer"
                      >
                        <Bot className="h-3.5 w-3.5 text-violet-500" />
                        <span>{bp.name}</span>
                      </button>
                    ))}
                  </div>
                )}
              </div>
            </div>
          ) : (
            <div className="flex h-full items-center justify-center text-[13px] text-zinc-400">
              <Cpu className="mr-2 h-4 w-4" />
              {t("harness.runtime.noInstances")}
            </div>
          )}
        </div>
      </div>
    </div>
  )
}

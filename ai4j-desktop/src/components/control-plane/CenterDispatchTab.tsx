import { Bot, CheckCircle2, Cpu, Package, RefreshCw, Send, Users } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HarnessCenterM2Client } from "@/api/centerM2Client"
import type {
  AgentBlueprintRecord,
  DispatchCandidateMatch,
  DispatchResult,
  SquadPackageRecord,
} from "@/api/centerM2Types"
import type {
  CenterExecutionRecord,
  CenterSseEventFrame,
  CenterTaskRecord,
} from "@/api/centerTypes"
import { CenterPackageModal } from "@/components/control-plane/CenterPackageModal"
import { CenterReviewRecoverSection } from "@/components/control-plane/CenterReviewRecoverSection"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"

export interface CenterDispatchTabProps {
  m2Client: HarnessCenterM2Client
  tasks: CenterTaskRecord[]
  executions: CenterExecutionRecord[]
  recentEvents?: CenterSseEventFrame[]
  onRefreshCenter: () => Promise<void> | void
  onError: (err: unknown, entityId?: string | null) => void
  onToast: (msg: string) => void
}

function parseCsvTags(raw: string): string[] {
  return raw
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean)
}

export function CenterDispatchTab({
  m2Client,
  tasks,
  executions,
  recentEvents = [],
  onRefreshCenter,
  onError,
  onToast,
}: CenterDispatchTabProps) {
  const { t } = useTranslation()

  const [agentPackages, setAgentPackages] = useState<AgentBlueprintRecord[]>([])
  const [squadPackages, setSquadPackages] = useState<SquadPackageRecord[]>([])
  const [loadingPackages, setLoadingPackages] = useState(false)
  const [packageModalOpen, setPackageModalOpen] = useState(false)
  const [inspectedPackage, setInspectedPackage] = useState<{
    name: string
    versionsCount: number
    summary: string
  } | null>(null)

  const [taskId, setTaskId] = useState("")
  const [agentId, setAgentId] = useState("")
  const [squadId, setSquadId] = useState("")
  const [requiredTagsRaw, setRequiredTagsRaw] = useState("")
  const [targetNodeId, setTargetNodeId] = useState("")
  const [targetModel, setTargetModel] = useState("")
  const [inputSummary, setInputSummary] = useState("")
  const [candidates, setCandidates] = useState<DispatchCandidateMatch[]>([])
  const [candidatesMeta, setCandidatesMeta] = useState<{ eligible: number; total: number } | null>(null)
  const [latestDispatch, setLatestDispatch] = useState<DispatchResult | null>(null)
  const [busyKey, setBusyKey] = useState<string | null>(null)

  const callbacksRef = useRef({ onError, onToast, onRefreshCenter })
  callbacksRef.current = { onError, onToast, onRefreshCenter }

  const loadPackages = useCallback(async () => {
    setLoadingPackages(true)
    try {
      const [agentsRes, squadsRes] = await Promise.all([
        m2Client.listAgentPackages(),
        m2Client.listSquadPackages(),
      ])
      setAgentPackages(agentsRes.packages ?? [])
      setSquadPackages(squadsRes.packages ?? [])
    } catch (err) {
      callbacksRef.current.onError(err)
    } finally {
      setLoadingPackages(false)
    }
  }, [m2Client])

  useEffect(() => {
    void loadPackages()
  }, [loadPackages])

  const latestPackageEventKey = useMemo(() => {
    const matched = recentEvents.find((ev) => ev.eventType === "package.installed")
    return matched ? `${matched.eventId}:${matched.seq}` : ""
  }, [recentEvents])
  const lastSeenPackageEventRef = useRef<string>(latestPackageEventKey)

  useEffect(() => {
    if (latestPackageEventKey && latestPackageEventKey !== lastSeenPackageEventRef.current) {
      lastSeenPackageEventRef.current = latestPackageEventKey
      void loadPackages()
    }
  }, [latestPackageEventKey, loadPackages])

  const handleInspect = async (kind: "agent" | "squad", name: string) => {
    try {
      if (kind === "agent") {
        const d = await m2Client.getAgentPackage(name)
        setInspectedPackage({
          name: d.name,
          versionsCount: d.versions?.length ?? 0,
          summary: d.active?.model ? `${d.active.model} · v${d.active.version}` : `v${d.active?.version ?? 1}`,
        })
      } else {
        const d = await m2Client.getSquadPackage(name)
        setInspectedPackage({
          name: d.name,
          versionsCount: d.versions?.length ?? 0,
          summary: d.active?.leaderAgentId
            ? `leader=${d.active.leaderAgentId} · v${d.active.version}`
            : `v${d.active?.version ?? 1}`,
        })
      }
    } catch (err) {
      onError(err, name)
    }
  }

  const handlePreviewCandidates = async () => {
    setBusyKey("preview")
    try {
      const res = await m2Client.matchDispatchCandidates({
        agentId: agentId.trim() || undefined,
        squadId: squadId.trim() || undefined,
        targetNodeId: targetNodeId.trim() || undefined,
        requiredTags: parseCsvTags(requiredTagsRaw),
      })
      setCandidates(res.candidates ?? [])
      setCandidatesMeta({ eligible: res.eligibleCount, total: res.totalCount })
    } catch (err) {
      onError(err)
    } finally {
      setBusyKey(null)
    }
  }

  const handleDispatch = async () => {
    const resolvedTaskId = taskId.trim() || tasks[0]?.taskId || ""
    if (!resolvedTaskId) return
    setBusyKey("dispatch")
    try {
      const res = await m2Client.dispatchExecution({
        taskId: resolvedTaskId,
        agentId: agentId.trim() || undefined,
        squadId: squadId.trim() || undefined,
        targetNodeId: targetNodeId.trim() || undefined,
        targetModel: targetModel.trim() || undefined,
        requiredTags: parseCsvTags(requiredTagsRaw),
        inputSummary: inputSummary.trim() || undefined,
      })
      setLatestDispatch(res.dispatch)
      if (res.dispatch.candidates?.length) {
        setCandidates(res.dispatch.candidates)
        setCandidatesMeta({ eligible: res.dispatch.eligibleNodeCount, total: res.dispatch.candidates.length })
      }
      onToast(t("centerDispatch.form.dispatchedToast", { id: res.execution.executionId, count: res.dispatch.eligibleNodeCount }))
      await onRefreshCenter()
    } catch (err) {
      onError(err, resolvedTaskId)
    } finally {
      setBusyKey(null)
    }
  }

  return (
    <div data-testid="center-dispatch-tab" className="min-h-0 flex-1 space-y-4 overflow-y-auto p-5">
      {/* Identity Packages Card */}
      <div className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/70">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h3 className="text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
              {t("centerDispatch.packagesTitle")}
            </h3>
            <p className="text-[12px] text-zinc-500 dark:text-zinc-400">
              {t("centerDispatch.subtitle")}
            </p>
          </div>
          <div className="flex items-center gap-2">
            <Button size="sm" variant="ghost" disabled={loadingPackages} onClick={() => void loadPackages()}>
              <RefreshCw className={`h-3.5 w-3.5 ${loadingPackages ? "animate-spin" : ""}`} />
              <span>{t("common.refresh")}</span>
            </Button>
            <Button
              size="sm"
              variant="primary"
              data-testid="dispatch-open-package-modal"
              onClick={() => setPackageModalOpen(true)}
            >
              <Package className="h-3.5 w-3.5" />
              <span>{t("centerDispatch.openPackageModal")}</span>
            </Button>
          </div>
        </div>

        <div className="mt-3 grid grid-cols-1 gap-3 lg:grid-cols-2">
          <div data-testid="dispatch-agent-list" className="space-y-1.5">
            <div className="flex items-center gap-1.5 text-[12px] font-medium text-zinc-600 dark:text-zinc-300">
              <Bot className="h-3.5 w-3.5 text-blue-500" />
              <span>{t("centerDispatch.agentPackages", { count: agentPackages.length })}</span>
            </div>
            {agentPackages.length === 0 ? (
              <p className="rounded-xl border border-dashed border-zinc-300/80 p-3 text-[12px] text-zinc-500 dark:border-zinc-700">
                {t("centerDispatch.noAgentPackages")}
              </p>
            ) : (
              agentPackages.map((pkg) => (
                <button
                  key={pkg.blueprintId || pkg.name}
                  type="button"
                  data-testid={`dispatch-package-agent-${pkg.name}`}
                  onClick={() => void handleInspect("agent", pkg.name)}
                  className="flex w-full items-center justify-between rounded-xl border border-zinc-200/80 bg-zinc-50/70 px-3 py-2 text-left text-[12px] hover:border-blue-400 dark:border-zinc-800 dark:bg-zinc-950/60"
                >
                  <div className="min-w-0">
                    <span className="font-mono font-semibold text-zinc-900 dark:text-zinc-100">{pkg.name}</span>
                    {pkg.model && <span className="ml-2 text-zinc-500">{pkg.model}</span>}
                  </div>
                  <div className="flex items-center gap-1">
                    {Boolean(pkg.metadata?.reviewEligible) && (
                      <Badge variant="emerald">{t("centerDispatch.reviewEligibleBadge")}</Badge>
                    )}
                    <Badge variant="outline">{t("centerDispatch.versionBadge", { version: pkg.version })}</Badge>
                  </div>
                </button>
              ))
            )}
          </div>

          <div data-testid="dispatch-squad-list" className="space-y-1.5">
            <div className="flex items-center gap-1.5 text-[12px] font-medium text-zinc-600 dark:text-zinc-300">
              <Users className="h-3.5 w-3.5 text-indigo-500" />
              <span>{t("centerDispatch.squadPackages", { count: squadPackages.length })}</span>
            </div>
            {squadPackages.length === 0 ? (
              <p className="rounded-xl border border-dashed border-zinc-300/80 p-3 text-[12px] text-zinc-500 dark:border-zinc-700">
                {t("centerDispatch.noSquadPackages")}
              </p>
            ) : (
              squadPackages.map((pkg) => (
                <button
                  key={pkg.squadPackageId || pkg.name}
                  type="button"
                  data-testid={`dispatch-package-squad-${pkg.name}`}
                  onClick={() => void handleInspect("squad", pkg.name)}
                  className="flex w-full items-center justify-between rounded-xl border border-zinc-200/80 bg-zinc-50/70 px-3 py-2 text-left text-[12px] hover:border-blue-400 dark:border-zinc-800 dark:bg-zinc-950/60"
                >
                  <div className="min-w-0">
                    <span className="font-mono font-semibold text-zinc-900 dark:text-zinc-100">{pkg.name}</span>
                    {pkg.leaderAgentId && (
                      <span className="ml-2 text-zinc-500">
                        {t("centerDispatch.leaderLabel", { id: pkg.leaderAgentId })}
                      </span>
                    )}
                  </div>
                  <div className="flex items-center gap-1">
                    <Badge variant="sky">
                      {t("centerDispatch.membersCount", { count: pkg.memberAgentIds?.length ?? 0 })}
                    </Badge>
                    <Badge variant="outline">{t("centerDispatch.versionBadge", { version: pkg.version })}</Badge>
                  </div>
                </button>
              ))
            )}
          </div>
        </div>

        {inspectedPackage && (
          <div
            data-testid="dispatch-package-inspect-banner"
            className="mt-3 rounded-xl border border-blue-200/80 bg-blue-50/60 px-3 py-2 text-[12px] text-blue-900 dark:border-blue-500/35 dark:bg-blue-500/10 dark:text-blue-200"
          >
            <strong>{t("centerDispatch.inspectTitle", { name: inspectedPackage.name })}</strong> ·{" "}
            {inspectedPackage.summary} ·{" "}
            {t("centerDispatch.inspectVersions", { count: inspectedPackage.versionsCount })}
          </div>
        )}
      </div>

      {/* Capability-Tag Dispatch & Live Candidate Preview */}
      <div className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/70">
        <h3 className="text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
          {t("centerDispatch.form.title")}
        </h3>
        <div className="mt-3 grid grid-cols-1 gap-2.5 md:grid-cols-3">
          <Input
            data-testid="dispatch-task-input"
            value={taskId}
            onChange={(e) => setTaskId(e.target.value)}
            placeholder={tasks[0]?.taskId || t("centerDispatch.form.taskPlaceholder")}
            className="h-8 font-mono text-[12px]"
          />
          <select
            data-testid="dispatch-agent-select"
            value={agentId}
            onChange={(e) => setAgentId(e.target.value)}
            className="h-8 rounded-lg border border-zinc-200 bg-white px-2.5 text-[12px] dark:border-zinc-700 dark:bg-zinc-950"
          >
            <option value="">{t("centerDispatch.form.agentLabel")}: {t("centerDispatch.form.noneOption")}</option>
            {agentPackages.map((p) => (
              <option key={p.name} value={p.name}>{p.name} (v{p.version})</option>
            ))}
          </select>
          <select
            data-testid="dispatch-squad-select"
            value={squadId}
            onChange={(e) => setSquadId(e.target.value)}
            className="h-8 rounded-lg border border-zinc-200 bg-white px-2.5 text-[12px] dark:border-zinc-700 dark:bg-zinc-950"
          >
            <option value="">{t("centerDispatch.form.squadLabel")}: {t("centerDispatch.form.noneOption")}</option>
            {squadPackages.map((p) => (
              <option key={p.name} value={p.name}>{p.name} (v{p.version})</option>
            ))}
          </select>
          <Input
            data-testid="dispatch-tags-input"
            value={requiredTagsRaw}
            onChange={(e) => setRequiredTagsRaw(e.target.value)}
            placeholder={t("centerDispatch.form.tagsPlaceholder")}
            className="h-8 font-mono text-[12px]"
          />
          <Input
            data-testid="dispatch-target-node-input"
            value={targetNodeId}
            onChange={(e) => setTargetNodeId(e.target.value)}
            placeholder={t("centerDispatch.form.targetNodePlaceholder")}
            className="h-8 font-mono text-[12px]"
          />
          <Input
            data-testid="dispatch-model-input"
            value={targetModel}
            onChange={(e) => setTargetModel(e.target.value)}
            placeholder={t("centerDispatch.form.modelPlaceholder")}
            className="h-8 font-mono text-[12px]"
          />
        </div>
        <div className="mt-2.5 flex flex-wrap items-center gap-2">
          <Input
            data-testid="dispatch-summary-input"
            value={inputSummary}
            onChange={(e) => setInputSummary(e.target.value)}
            placeholder={t("centerDispatch.form.summaryPlaceholder")}
            className="h-8 min-w-[240px] flex-1 text-[12px]"
          />
          <Button
            size="sm"
            variant="outline"
            data-testid="dispatch-preview-candidates-btn"
            disabled={busyKey === "preview"}
            onClick={() => void handlePreviewCandidates()}
          >
            <Cpu className="h-3.5 w-3.5" />
            <span>{busyKey === "preview" ? t("centerDispatch.form.previewing") : t("centerDispatch.form.previewBtn")}</span>
          </Button>
          <Button
            size="sm"
            variant="primary"
            data-testid="dispatch-submit-btn"
            disabled={busyKey === "dispatch" || (!taskId.trim() && tasks.length === 0)}
            onClick={() => void handleDispatch()}
          >
            <Send className="h-3.5 w-3.5" />
            <span>{busyKey === "dispatch" ? t("centerDispatch.form.dispatching") : t("centerDispatch.form.dispatchBtn")}</span>
          </Button>
        </div>

        {candidatesMeta && (
          <div data-testid="dispatch-candidates-list" className="mt-3 space-y-1.5">
            <div className="text-[12px] font-medium text-zinc-600 dark:text-zinc-300">
              {t("centerDispatch.form.candidatesSummary", candidatesMeta)}
            </div>
            <div className="grid grid-cols-1 gap-2 md:grid-cols-2">
              {candidates.map((c) => (
                <div
                  key={c.nodeId}
                  data-testid={`dispatch-candidate-${c.nodeId}`}
                  className="flex items-center justify-between rounded-xl border border-zinc-200/80 bg-zinc-50/70 px-3 py-2 text-[12px] dark:border-zinc-800 dark:bg-zinc-950/60"
                >
                  <div className="min-w-0">
                    <div className="font-mono font-semibold text-zinc-900 dark:text-zinc-100">{c.nodeId}</div>
                    <div className="text-[11px] text-zinc-500">
                      {t("centerDispatch.form.capacityInfo", { active: c.activeExecutions, max: c.maxConcurrentExecutions, remaining: c.remainingCapacity })}
                      {c.mismatchReasons?.length > 0 ? ` · ${c.mismatchReasons.join(", ")}` : ""}
                    </div>
                  </div>
                  <div className="flex items-center gap-1">
                    {c.stale && <Badge variant="amber">{t("centerDispatch.form.staleBadge")}</Badge>}
                    <Badge variant={c.eligible ? "emerald" : "rose"}>
                      {c.eligible ? t("centerDispatch.form.eligibleBadge") : t("centerDispatch.form.ineligibleBadge")}
                    </Badge>
                  </div>
                </div>
              ))}
            </div>
          </div>
        )}

        {latestDispatch && (
          <div
            data-testid="dispatch-latest-result"
            className="mt-3 flex items-center gap-2 rounded-xl border border-emerald-300/80 bg-emerald-50/70 px-3 py-2 text-[12px] text-emerald-900 dark:border-emerald-500/35 dark:bg-emerald-500/10 dark:text-emerald-200"
          >
            <CheckCircle2 className="h-4 w-4 shrink-0" />
            <span>
              {t("centerDispatch.form.latestResult", {
                executionId: latestDispatch.execution.executionId,
                status: latestDispatch.execution.status,
                tags: latestDispatch.effectiveRequiredTags?.join(", ") || "-",
              })}
            </span>
          </div>
        )}
      </div>

      <CenterReviewRecoverSection
        m2Client={m2Client}
        tasks={tasks}
        executions={executions}
        onRefreshCenter={onRefreshCenter}
        onError={onError}
        onToast={onToast}
      />

      <CenterPackageModal
        open={packageModalOpen}
        onOpenChange={setPackageModalOpen}
        m2Client={m2Client}
        onInstalled={async (kind, name, version) => {
          onToast(t("centerDispatch.modal.installedToast", { kind, name, version }))
          await loadPackages()
        }}
        onError={onError}
      />
    </div>
  )
}

import { Bot, CheckCircle2, Cpu, Package, RefreshCw, Send, Users } from "lucide-react"
import { type ReactNode, useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HarnessCenterM2Client } from "@/api/centerDispatchClient"
import type { AgentBlueprintRecord, DispatchCandidateMatch, DispatchResult, SquadPackageRecord } from "@/api/centerDispatchTypes"
import type { CenterExecutionRecord, CenterSseEventFrame, CenterTaskRecord } from "@/api/centerTypes"
import { CenterPackageModal } from "@/components/control-plane/CenterPackageModal"
import { CenterReviewRecoverSection } from "@/components/control-plane/CenterReviewRecoverSection"
import { AlertBanner, DashedEmpty, SelectBox, useSseEventRefresh } from "@/components/control-plane/centerPrimitives"
import { CP_CARD_CLASS } from "@/components/control-plane/controlPlanePrimitives"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"

export interface CenterDispatchTabProps {
  m2Client: HarnessCenterM2Client
  tasks: CenterTaskRecord[]
  initialTaskId?: string
  executions: CenterExecutionRecord[]
  recentEvents?: CenterSseEventFrame[]
  hideInnerRefresh?: boolean
  onRefreshCenter: () => Promise<void> | void
  onError: (err: unknown, entityId?: string | null) => void
  onToast: (msg: string) => void
}

const parseCsvTags = (raw: string) => raw.split(",").map((s) => s.trim()).filter(Boolean)
const EXTRA_INPUTS = [
  ["tags", "dispatch-tags-input", "centerDispatch.form.tagsLabel", "centerDispatch.form.tagsPlaceholder"],
  ["nodeId", "dispatch-target-node-input", "centerDispatch.form.targetNodeLabel", "centerDispatch.form.targetNodePlaceholder"],
  ["model", "dispatch-model-input", "centerDispatch.form.modelLabel", "centerDispatch.form.modelPlaceholder"],
] as const

export function CenterDispatchTab({ m2Client, initialTaskId, tasks, executions, recentEvents = [], hideInnerRefresh = false, onRefreshCenter, onError, onToast }: CenterDispatchTabProps) {
  const { t } = useTranslation()
  const [pkgs, setPkgs] = useState({
    agents: [] as AgentBlueprintRecord[], squads: [] as SquadPackageRecord[], loading: false, modalOpen: false,
    inspected: null as { name: string; versionsCount: number; summary: string } | null,
  })
  const [form, setForm] = useState({ taskId: initialTaskId ?? "", agentId: "", squadId: "", tags: "", nodeId: "", model: "", summary: "" })
  const [matchState, setMatchState] = useState({ candidates: [] as DispatchCandidateMatch[], meta: null as { eligible: number; total: number } | null, latest: null as DispatchResult | null })
  const [busyKey, setBusyKey] = useState<string | null>(null)

  const callbacksRef = useRef({ onError, onToast, onRefreshCenter })
  callbacksRef.current = { onError, onToast, onRefreshCenter }

  const loadPackages = useCallback(async () => {
    setPkgs((p) => ({ ...p, loading: true }))
    try {
      const [agentsRes, squadsRes] = await Promise.all([m2Client.listAgentPackages(), m2Client.listSquadPackages()])
      setPkgs((p) => ({ ...p, agents: agentsRes.packages ?? [], squads: squadsRes.packages ?? [], loading: false }))
    } catch (err) {
      callbacksRef.current.onError(err)
      setPkgs((p) => ({ ...p, loading: false }))
    }
  }, [m2Client])

  useEffect(() => { void loadPackages() }, [loadPackages])
  useSseEventRefresh(recentEvents, "package.installed", () => { void loadPackages() })

  const handleInspect = async (kind: "agent" | "squad", name: string) => {
    try {
      const d = kind === "agent" ? await m2Client.getAgentPackage(name) : await m2Client.getSquadPackage(name)
      const active = d.active as { model?: string; leaderAgentId?: string; version?: number } | undefined
      const detail = active?.model ? `${active.model} v${active.version}` : active?.leaderAgentId ? `leader=${active.leaderAgentId} v${active.version}` : `v${active?.version ?? 1}`
      setPkgs((p) => ({ ...p, inspected: { name: d.name, versionsCount: d.versions?.length ?? 0, summary: detail } }))
    } catch (err) {
      onError(err, name)
    }
  }

  const runDispatchAction = async (mode: "preview" | "dispatch") => {
    const resolvedTaskId = form.taskId.trim() || tasks[0]?.taskId || ""
    if (mode === "dispatch" && !resolvedTaskId) return
    setBusyKey(mode)
    try {
      const common = { agentId: form.agentId.trim() || undefined, squadId: form.squadId.trim() || undefined, targetNodeId: form.nodeId.trim() || undefined, requiredTags: parseCsvTags(form.tags) }
      if (mode === "preview") {
        const res = await m2Client.matchDispatchCandidates(common)
        setMatchState((m) => ({ ...m, candidates: res.candidates ?? [], meta: { eligible: res.eligibleCount, total: res.totalCount } }))
      } else {
        const res = await m2Client.dispatchExecution({ ...common, taskId: resolvedTaskId, targetModel: form.model.trim() || undefined, inputSummary: form.summary.trim() || undefined })
        setMatchState((m) => ({
          latest: res.dispatch,
          candidates: res.dispatch.candidates?.length ? res.dispatch.candidates : m.candidates,
          meta: res.dispatch.candidates?.length ? { eligible: res.dispatch.eligibleNodeCount, total: res.dispatch.candidates.length } : m.meta,
        }))
        onToast(t("centerDispatch.form.dispatchedToast", { id: res.execution.executionId, count: res.dispatch.eligibleNodeCount }))
        await onRefreshCenter()
      }
    } catch (err) {
      onError(err, mode === "dispatch" ? resolvedTaskId : undefined)
    } finally {
      setBusyKey(null)
    }
  }

  const renderPkgCol = (testId: string, icon: ReactNode, title: string, emptyText: string, rows: Array<{ key: string, testId: string, name: string, sub?: string | null, extra?: ReactNode, version: number, onClick: () => void }>) => (
    <div data-testid={testId} className="space-y-1.5">
      <div className="flex items-center gap-1.5 text-[12px] font-medium text-zinc-600 dark:text-zinc-300">{icon}<span>{title}</span></div>
      {rows.length === 0 ? <DashedEmpty className="p-3 text-left">{emptyText}</DashedEmpty> : rows.map((r) => (
        <button key={r.key} type="button" data-testid={r.testId} onClick={r.onClick} className="flex w-full items-center justify-between rounded-xl border border-zinc-200/80 bg-zinc-50/70 px-3 py-2 text-left text-[12px] hover:border-blue-400 dark:border-zinc-800 dark:bg-zinc-950/60">
          <div className="min-w-0"><span className="font-mono font-semibold text-zinc-900 dark:text-zinc-100">{r.name}</span>{r.sub && <span className="ml-2 text-zinc-500">{r.sub}</span>}</div>
          <div className="flex items-center gap-1">{r.extra}<Badge variant="outline">{t("centerDispatch.versionBadge", { version: r.version })}</Badge></div>
        </button>
      ))}
    </div>
  )

  return (
    <div data-testid="center-dispatch-tab" className="min-h-0 flex-1 overflow-y-auto p-5">
      <div className="mx-auto w-full max-w-5xl space-y-5">
      <div className={`${CP_CARD_CLASS} p-5`}>
        <div className="flex items-start justify-between gap-3">
          <div className="min-w-0">
            <h3 className="text-sm font-semibold text-[var(--ai4j-text-primary)]">{t("centerDispatch.packagesTitle")}</h3>
            <p className="mt-0.5 text-xs text-[var(--ai4j-text-muted)]">{t("centerDispatch.subtitle")}</p>
          </div>
          <div className="flex shrink-0 items-center gap-2">
            {!hideInnerRefresh && (
              <Button size="sm" variant="ghost" disabled={pkgs.loading} onClick={() => void loadPackages()}><RefreshCw className={`h-3.5 w-3.5 ${pkgs.loading ? "animate-spin" : ""}`} /><span>{t("common.refresh")}</span></Button>
            )}
            <Button size="sm" variant="primary" data-testid="dispatch-open-package-modal" onClick={() => setPkgs((p) => ({ ...p, modalOpen: true }))}><Package className="h-3.5 w-3.5" /><span>{t("centerDispatch.openPackageModal")}</span></Button>
          </div>
        </div>

        <div className="mt-4 grid grid-cols-1 gap-3 lg:grid-cols-2">
          {renderPkgCol("dispatch-agent-list", <Bot className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, t("centerDispatch.agentPackages", { count: pkgs.agents.length }), t("centerDispatch.noAgentPackages"),
            pkgs.agents.map((pkg) => ({ key: pkg.blueprintId || pkg.name, testId: `dispatch-package-agent-${pkg.name}`, name: pkg.name, sub: pkg.model, version: pkg.version, extra: Boolean(pkg.metadata?.reviewEligible) && <Badge variant="emerald">{t("centerDispatch.reviewEligibleBadge")}</Badge>, onClick: () => void handleInspect("agent", pkg.name) })))}
          {renderPkgCol("dispatch-squad-list", <Users className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, t("centerDispatch.squadPackages", { count: pkgs.squads.length }), t("centerDispatch.noSquadPackages"),
            pkgs.squads.map((pkg) => ({ key: pkg.squadPackageId || pkg.name, testId: `dispatch-package-squad-${pkg.name}`, name: pkg.name, sub: pkg.leaderAgentId ? t("centerDispatch.leaderLabel", { id: pkg.leaderAgentId }) : undefined, version: pkg.version, extra: <Badge variant="sky">{t("centerDispatch.membersCount", { count: pkg.memberAgentIds?.length ?? 0 })}</Badge>, onClick: () => void handleInspect("squad", pkg.name) })))}
        </div>
        {pkgs.inspected && (
          <AlertBanner tone="blue" testId="dispatch-package-inspect-banner" className="mt-3">
            <strong>{t("centerDispatch.inspectTitle", { name: pkgs.inspected.name })}</strong> {pkgs.inspected.summary} {t("centerDispatch.inspectVersions", { count: pkgs.inspected.versionsCount })}
          </AlertBanner>
        )}
      </div>

      <div className={`${CP_CARD_CLASS} space-y-4 p-5`}>
        <h3 className="text-sm font-semibold text-[var(--ai4j-text-primary)]">{t("centerDispatch.form.title")}</h3>
        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3">
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("centerDispatch.form.taskLabel")}</label>
            <Input data-testid="dispatch-task-input" value={form.taskId} onChange={(e) => setForm((f) => ({ ...f, taskId: e.target.value }))} placeholder={tasks[0]?.taskId || t("centerDispatch.form.taskPlaceholder")} className="h-8 font-mono text-xs" />
          </div>
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("centerDispatch.form.agentLabel")}</label>
            <SelectBox testId="dispatch-agent-select" value={form.agentId} onChange={(agentId) => setForm((f) => ({ ...f, agentId }))} className="h-8 w-full text-xs" options={[{ value: "", label: t("centerDispatch.form.noneOption") }, ...pkgs.agents.map((p) => ({ value: p.name, label: `${p.name} (v${p.version})` }))]} />
          </div>
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("centerDispatch.form.squadLabel")}</label>
            <SelectBox testId="dispatch-squad-select" value={form.squadId} onChange={(squadId) => setForm((f) => ({ ...f, squadId }))} className="h-8 w-full text-xs" options={[{ value: "", label: t("centerDispatch.form.noneOption") }, ...pkgs.squads.map((p) => ({ value: p.name, label: `${p.name} (v${p.version})` }))]} />
          </div>
          {EXTRA_INPUTS.map(([key, testId, lbl, ph]) => (
            <div key={key} className="space-y-1">
              <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t(lbl)}</label>
              <Input data-testid={testId} value={form[key]} onChange={(e) => setForm((f) => ({ ...f, [key]: e.target.value }))} placeholder={t(ph)} className="h-8 font-mono text-xs" />
            </div>
          ))}
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Input data-testid="dispatch-summary-input" value={form.summary} onChange={(e) => setForm((f) => ({ ...f, summary: e.target.value }))} placeholder={t("centerDispatch.form.summaryPlaceholder")} className="h-8 min-w-[240px] flex-1 text-xs" />
          <Button size="sm" variant="outline" data-testid="dispatch-preview-candidates-btn" disabled={busyKey === "preview"} onClick={() => void runDispatchAction("preview")}><Cpu className="h-3.5 w-3.5" /><span>{busyKey === "preview" ? t("centerDispatch.form.previewing") : t("centerDispatch.form.previewBtn")}</span></Button>
          <Button size="sm" variant="primary" data-testid="dispatch-submit-btn" disabled={busyKey === "dispatch" || (!form.taskId.trim() && tasks.length === 0)} onClick={() => void runDispatchAction("dispatch")}><Send className="h-3.5 w-3.5" /><span>{busyKey === "dispatch" ? t("centerDispatch.form.dispatching") : t("centerDispatch.form.dispatchBtn")}</span></Button>
        </div>

        {matchState.meta && (
          <div data-testid="dispatch-candidates-list" className="mt-3 space-y-1.5">
            <div className="text-[12px] font-medium text-zinc-600 dark:text-zinc-300">{t("centerDispatch.form.candidatesSummary", matchState.meta)}</div>
            <div className="grid grid-cols-1 gap-2 md:grid-cols-2">
              {matchState.candidates.map((c) => (
                <div key={c.nodeId} data-testid={`dispatch-candidate-${c.nodeId}`} className="flex items-center justify-between rounded-xl border border-zinc-200/80 bg-zinc-50/70 px-3 py-2 text-[12px] dark:border-zinc-800 dark:bg-zinc-950/60">
                  <div className="min-w-0">
                    <div className="font-mono font-semibold text-zinc-900 dark:text-zinc-100">{c.nodeId}</div>
                    <div className="text-[12px] text-zinc-500">{t("centerDispatch.form.capacityInfo", { active: c.activeExecutions, max: c.maxConcurrentExecutions, remaining: c.remainingCapacity })}{c.mismatchReasons?.length > 0 ? ` ${c.mismatchReasons.join(", ")}` : ""}</div>
                  </div>
                  <div className="flex items-center gap-1">{c.stale && <Badge variant="amber">{t("centerDispatch.form.staleBadge")}</Badge>}<Badge variant={c.eligible ? "emerald" : "rose"}>{c.eligible ? t("centerDispatch.form.eligibleBadge") : t("centerDispatch.form.ineligibleBadge")}</Badge></div>
                </div>
              ))}
            </div>
          </div>
        )}
        {matchState.latest && (
          <AlertBanner tone="emerald" testId="dispatch-latest-result" className="mt-3" icon={<CheckCircle2 className="h-4 w-4 shrink-0" />}>
            {t("centerDispatch.form.latestResult", { executionId: matchState.latest.execution.executionId, status: matchState.latest.execution.status, tags: matchState.latest.effectiveRequiredTags?.join(", ") || "-" })}
          </AlertBanner>
        )}
      </div>

      <CenterReviewRecoverSection m2Client={m2Client} tasks={tasks} executions={executions} onRefreshCenter={onRefreshCenter} onError={onError} onToast={onToast} />
      <CenterPackageModal
        open={pkgs.modalOpen} onOpenChange={(modalOpen) => setPkgs((p) => ({ ...p, modalOpen }))} m2Client={m2Client} onError={onError}
        onInstalled={async (kind, name, version) => {
          onToast(t("centerDispatch.modal.installedToast", { kind, name, version }))
          await loadPackages()
        }}
      />
      </div>
    </div>
  )
}

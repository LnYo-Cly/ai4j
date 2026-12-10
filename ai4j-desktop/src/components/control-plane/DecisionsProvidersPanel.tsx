import type { TFunction } from "i18next"
import { Activity, AlertCircle, Cpu, KeyRound, Loader2, Pencil, Plus, Star, Trash2 } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { createDecisionsClient, runSaveAndProbeFlow } from "@/api/decisionsClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Switch } from "@/components/ui/switch"
import type { SystemOneStatusSnapshot } from "@/types"
import {
  getDecisionsVendorPreset, type DecisionsPointBinding, type DecisionsPointEvaluationRecord,
  type DecisionsPointItem, type DecisionsProbeResult, type DecisionsProviderItem,
  type DecisionsProviderSaveInput, type DecisionsSettings,
} from "@/types/decisions"
import { AlertBanner } from "./centerPrimitives"
import { CompactModal, CP_CARD_CLASS, CP_DIVIDER_CLASS, EmptyState, SectionHeader } from "./controlPlanePrimitives"
import { DecisionsGateAndPointsSection, type DecisionsGateDraft } from "./DecisionsGateAndPointsSection"
import { DecisionsProviderModal } from "./DecisionsProviderModal"
import type { HarnessSubViewContext } from "./harnessShared"

export function formatSentinelBackendBadge(sys1: SystemOneStatusSnapshot | undefined, t: TFunction): { label: string; variant: "emerald" | "blue" | "teal" } {
  if (sys1?.managedByHarnessDecisions || sys1?.backend === "harness-decisions" || sys1?.backendUsed === "harness-decisions") {
    const vendor = sys1.vendor ? getDecisionsVendorPreset(sys1.vendor).label : "Decisions"
    return { variant: "teal", label: t("decisions.sentinelManagedBadge", { vendor, model: sys1.model || "default" }) }
  }
  if (sys1?.backendUsed === "typesafe-systemone") return { variant: "emerald", label: `${t("harness.system.sentinelBackendTypesafe")} (${sys1.model || "jev-latest"})` }
  return { variant: "blue", label: t(sys1?.backendUsed === "llm-fallback" ? "harness.system.sentinelBackendLlm" : "harness.system.sentinelBackendRules") }
}

export interface DecisionsProvidersPanelViewProps {
  providers: DecisionsProviderItem[]
  settings: DecisionsSettings | null
  points: DecisionsPointItem[]
  recentEvaluations: DecisionsPointEvaluationRecord[]
  probeResults: Record<string, DecisionsProbeResult>
  busyAction: string | null
  errorMessage?: string | null
  onAddClick: () => void
  onEditClick: (p: DecisionsProviderItem) => void
  onDeleteClick: (p: DecisionsProviderItem) => void
  onProbeClick: (p: DecisionsProviderItem) => void
  onSetDefaultClick: (p: DecisionsProviderItem) => void
  onToggleEnabled: (p: DecisionsProviderItem, enabled: boolean) => void
  onTogglePoint: (point: DecisionsPointItem, enabled: boolean) => void
  onSyncPointDigest: (point: DecisionsPointItem) => void
  onSaveGate: (draft: DecisionsGateDraft) => void
}

export function DecisionsProvidersPanelView({
  providers, settings, points, recentEvaluations, probeResults, busyAction, errorMessage,
  onAddClick, onEditClick, onDeleteClick, onProbeClick, onSetDefaultClick,
  onToggleEnabled, onTogglePoint, onSyncPointDigest, onSaveGate,
}: DecisionsProvidersPanelViewProps) {
  const { t } = useTranslation()
  const defaultId = settings?.defaultProviderId || null

  return (
    <section className="space-y-3" data-testid="decisions-providers-section">
      <SectionHeader
        className="px-1" icon={<Cpu className="h-4 w-4 text-teal-500" />} title={t("decisions.sectionTitle")}
        count={providers.length > 0 ? providers.length : undefined} subtitle={t("decisions.sectionSubtitle")}
        actions={<Button size="sm" variant="outline" data-testid="decisions-add-provider-btn" onClick={onAddClick}><Plus className="h-3.5 w-3.5" /><span>{t("decisions.addProvider")}</span></Button>}
      />
      {errorMessage && <AlertBanner tone="rose" role="alert" className="px-4 py-2.5" icon={<AlertCircle className="h-4 w-4 shrink-0" />}>{errorMessage}</AlertBanner>}

      <div className={`${CP_CARD_CLASS} ${CP_DIVIDER_CLASS}`}>
        {providers.length === 0 ? (
          <EmptyState compact testId="decisions-empty-state" title={t("decisions.emptyTitle")} description={t("decisions.emptyDesc")} />
        ) : providers.map((provider) => {
          const preset = getDecisionsVendorPreset(provider.vendor)
          const isDefault = Boolean(provider.isDefault || provider.providerId === defaultId)
          const probe = probeResults[provider.providerId]
          const probing = busyAction === `decisions-probe-${provider.providerId}`
          const rowBusy = busyAction?.endsWith(provider.providerId) ?? false
          const probeOk = probe ? probe.ok : provider.lastProbeOk
          const probeMsg = probe?.message ?? provider.lastProbeMessage
          return (
            <div key={provider.providerId} data-testid={`decisions-provider-row-${provider.providerId}`} className="flex flex-wrap items-center justify-between gap-3 px-5 py-3.5 text-[12.5px]">
              <div className="min-w-0 flex-1 space-y-1">
                <div className="flex flex-wrap items-center gap-1.5">
                  <span className="font-medium text-zinc-900 dark:text-zinc-100">{provider.name}</span>
                  <Badge variant={preset.badgeVariant}>{preset.label}</Badge>
                  {isDefault && <Badge variant="emerald">{t("decisions.defaultBadge")}</Badge>}
                  {probeOk === true ? <Badge variant="emerald">{probe?.latencyMs != null ? t("decisions.probeOkBadge", { ms: probe.latencyMs }) : t("decisions.probeOkSimpleBadge")}</Badge>
                    : <Badge variant={probeOk === false ? "rose" : "default"}>{probeOk === false ? t("decisions.probeFailBadge") : t("decisions.probeNeverBadge")}</Badge>}
                </div>
                <div className="flex flex-wrap items-center gap-2 font-mono text-[11px] text-zinc-400">
                  <span>{provider.model}</span>
                  {provider.baseUrl && <span className="truncate">· {provider.baseUrl}</span>}
                  <span className="inline-flex items-center gap-1">· <KeyRound className="h-3 w-3" />{provider.apiKeyMasked || provider.credentialRef || t("decisions.noSecretBadge")}</span>
                </div>
                {probeOk === false && probeMsg && <div className="truncate font-mono text-[10.5px] text-rose-500 dark:text-rose-400">{probeMsg}</div>}
              </div>
              <div className="flex shrink-0 flex-wrap items-center gap-1.5">
                {!isDefault && <Button size="sm" variant="ghost" disabled={rowBusy} data-testid={`decisions-provider-default-${provider.providerId}`} onClick={() => onSetDefaultClick(provider)}><Star className="h-3.5 w-3.5" /><span>{t("decisions.setDefault")}</span></Button>}
                <Button size="sm" variant="outline" disabled={probing} data-testid={`decisions-provider-probe-${provider.providerId}`} onClick={() => onProbeClick(provider)}>
                  {probing ? <Loader2 className="h-3 w-3 animate-spin" /> : <Activity className="h-3 w-3" />}<span>{probing ? t("decisions.probingBtn") : t("decisions.probeBtn")}</span>
                </Button>
                <Button size="icon-sm" variant="ghost" aria-label={t("decisions.editBtn")} data-testid={`decisions-provider-edit-${provider.providerId}`} onClick={() => onEditClick(provider)}><Pencil className="h-3.5 w-3.5" /></Button>
                <Button size="icon-sm" variant="ghost" aria-label={t("decisions.deleteBtn")} data-testid={`decisions-provider-delete-${provider.providerId}`} onClick={() => onDeleteClick(provider)}><Trash2 className="h-3.5 w-3.5 text-rose-500" /></Button>
                <Switch checked={provider.enabled !== false} disabled={rowBusy} data-testid={`decisions-provider-enabled-${provider.providerId}`} aria-label={provider.name} onCheckedChange={(checked) => onToggleEnabled(provider, checked)} />
              </div>
            </div>
          )
        })}
      </div>

      <DecisionsGateAndPointsSection providers={providers} points={points} recentEvaluations={recentEvaluations} settings={settings} busyAction={busyAction} onTogglePoint={onTogglePoint} onSyncPointDigest={onSyncPointDigest} onSaveGate={onSaveGate} />
    </section>
  )
}

export function DecisionsProvidersPanel({ ctx }: { ctx: HarnessSubViewContext }) {
  const { t } = useTranslation()
  const { client, overview, runAction, onToast } = ctx
  const api = useMemo(() => createDecisionsClient(client), [client])
  const [data, setData] = useState(() => ({
    providers: overview?.decisionsProviders ?? [] as DecisionsProviderItem[],
    settings: overview?.decisionsSettings ?? null as DecisionsSettings | null,
    points: overview?.decisionsPoints ?? [] as DecisionsPointItem[],
    recentEvaluations: overview?.recentDecisionPointEvaluations ?? [] as DecisionsPointEvaluationRecord[],
  }))
  const [probeResults, setProbeResults] = useState<Record<string, DecisionsProbeResult>>({})
  const [ui, setUi] = useState({ busy: null as string | null, error: null as string | null, modalOpen: false, editing: null as DecisionsProviderItem | null, deleteTarget: null as DecisionsProviderItem | null })

  const toastProbe = (probe: DecisionsProbeResult, fallbackModel: string) =>
    onToast(probe.ok ? t("decisions.probeOkToast", { model: probe.model || fallbackModel, ms: probe.latencyMs }) : t("decisions.probeFailToast", { message: probe.message || `HTTP ${probe.statusCode}` }))

  const refreshAll = useCallback(async () => {
    try {
      const [provRes, settings, ptsRes] = await Promise.all([api.listProviders(), api.getSettings(), api.listPoints()])
      setData({ providers: provRes.providers ?? [], settings, points: ptsRes.points ?? [], recentEvaluations: ptsRes.recentEvaluations ?? [] })
      setUi((u) => ({ ...u, error: null }))
    } catch (err) {
      setUi((u) => ({ ...u, error: t("decisions.loadError", { message: err instanceof Error ? err.message : String(err) }) }))
    }
  }, [api, t])

  useEffect(() => { void refreshAll() }, [refreshAll, ctx.activeNodeId, ctx.workspaceName])

  const runMutation = async (key: string, fn: () => Promise<void>, toastMessage?: string) => {
    setUi((u) => ({ ...u, busy: key, error: null }))
    try {
      await runAction(key, async () => {
        try {
          await fn()
          await refreshAll()
        } catch (err) {
          setUi((u) => ({ ...u, error: t("decisions.actionError", { message: err instanceof Error ? err.message : String(err) }) }))
          throw err
        }
      }, toastMessage)
    } finally {
      setUi((u) => ({ ...u, busy: null }))
    }
  }

  const handleModalSubmit = async (payload: DecisionsProviderSaveInput, probeAfterSave: boolean, opts?: { wasDefault?: boolean; onSaved?: (saved: DecisionsProviderItem) => void }) => {
    setUi((u) => ({ ...u, busy: "decisions-modal-save", error: null }))
    try {
      const { provider, probe } = await runSaveAndProbeFlow({
        saveProvider: (input) => api.saveProvider(input),
        probeProvider: (id) => api.probeProvider(id),
        updateSettings: (input) => api.updateSettings(input),
        onSaved: (saved) => {
          opts?.onSaved?.(saved)
          setUi((u) => ({ ...u, editing: saved }))
        },
        onProbeResult: (id, res) => setProbeResults((prev) => ({ ...prev, [id]: res })),
        onRefreshAfterSave: () => runAction("decisions-sync-overview", refreshAll),
      }, payload, probeAfterSave, Boolean(opts?.wasDefault))
      if (probe) toastProbe(probe, provider.model)
      else onToast(t("decisions.providerSavedToast", { name: provider.name }))
      return probe
    } finally {
      setUi((u) => ({ ...u, busy: null }))
    }
  }

  const updatePoint = (point: DecisionsPointItem, enabled: boolean) => {
    const existing: DecisionsPointBinding[] = data.settings?.enabledPoints ?? data.points
      .filter((p) => p.enabled)
      .map((p) => ({ pointId: p.pointId, bindingDigestPrefix: p.bindingDigestPrefix ?? p.declarationDigest?.slice(0, 12) ?? undefined, providerId: p.bindingProviderId ?? undefined }))
    const rest = existing.filter((b) => b.pointId !== point.pointId)
    const next = enabled ? [...rest, { pointId: point.pointId, bindingDigestPrefix: point.declarationDigest?.slice(0, 12) ?? point.bindingDigestPrefix ?? undefined, providerId: point.bindingProviderId ?? undefined }] : rest
    void runMutation(`decisions-point-${point.pointId}`, async () => { await api.updateSettings({ enabledPoints: next }) }, t("decisions.pointUpdatedToast"))
  }

  return (
    <>
      <DecisionsProvidersPanelView
        {...data} probeResults={probeResults} busyAction={ui.busy} errorMessage={ui.error}
        onAddClick={() => setUi((u) => ({ ...u, modalOpen: true, editing: null }))}
        onEditClick={(editing) => setUi((u) => ({ ...u, modalOpen: true, editing }))}
        onDeleteClick={(deleteTarget) => setUi((u) => ({ ...u, deleteTarget }))}
        onProbeClick={(p) => void runMutation(`decisions-probe-${p.providerId}`, async () => {
          const res = await api.probeProvider(p.providerId)
          setProbeResults((prev) => ({ ...prev, [p.providerId]: res.probe }))
          toastProbe(res.probe, p.model)
        })}
        onSetDefaultClick={(p) => void runMutation(`decisions-default-${p.providerId}`, async () => { await api.updateSettings({ defaultProviderId: p.providerId }) }, t("decisions.providerDefaultToast", { name: p.name }))}
        onToggleEnabled={(p, enabled) => void runMutation(`decisions-toggle-${p.providerId}`, async () => { await api.saveProvider({ providerId: p.providerId, enabled }) }, t("decisions.providerToggledToast"))}
        onTogglePoint={updatePoint} onSyncPointDigest={(point) => updatePoint(point, true)}
        onSaveGate={(draft) => void runMutation("decisions-gate-save", async () => { await api.updateSettings({ gateMode: draft.gateMode, gateProviderId: draft.gateProviderId ?? "", gateMinConfidence: draft.gateMinConfidence }) }, t("decisions.gateSavedToast"))}
      />
      <DecisionsProviderModal open={ui.modalOpen} editing={ui.editing} isFirstProvider={data.providers.length === 0} busy={ui.busy === "decisions-modal-save"} onOpenChange={(modalOpen) => setUi((u) => ({ ...u, modalOpen }))} onSubmit={handleModalSubmit} />
      <CompactModal
        open={Boolean(ui.deleteTarget)} onOpenChange={(open) => !open && setUi((u) => ({ ...u, deleteTarget: null }))} testId="decisions-delete-dialog"
        title={t("decisions.deleteDialogTitle")} description={ui.deleteTarget ? t("decisions.deleteDialogDesc", { name: ui.deleteTarget.name, id: ui.deleteTarget.providerId }) : ""}
        footer={(
          <>
            <Button variant="ghost" size="sm" onClick={() => setUi((u) => ({ ...u, deleteTarget: null }))}>{t("common.cancel")}</Button>
            <Button variant="destructive" size="sm" data-testid="decisions-delete-confirm-btn" disabled={ui.busy?.startsWith("decisions-delete-")} onClick={() => ui.deleteTarget && void runMutation(`decisions-delete-${ui.deleteTarget.providerId}`, async () => {
              await api.deleteProvider(ui.deleteTarget!.providerId)
              setUi((u) => ({ ...u, deleteTarget: null }))
            }, t("decisions.providerDeletedToast", { name: ui.deleteTarget.name }))}>{t("decisions.confirmDeleteBtn")}</Button>
          </>
        )}
      >{null}</CompactModal>
    </>
  )
}

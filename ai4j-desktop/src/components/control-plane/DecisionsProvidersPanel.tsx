import type { TFunction } from "i18next"
import {
  Activity,
  AlertCircle,
  Cpu,
  KeyRound,
  Loader2,
  Pencil,
  Plus,
  Star,
  Trash2,
} from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { createDecisionsClient, runSaveAndProbeFlow } from "@/api/decisionsClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Switch } from "@/components/ui/switch"
import type { SystemOneStatusSnapshot } from "@/types"
import {
  getDecisionsVendorPreset,
  type DecisionsPointBinding,
  type DecisionsPointEvaluationRecord,
  type DecisionsPointItem,
  type DecisionsProbeResult,
  type DecisionsProviderItem,
  type DecisionsProviderSaveInput,
  type DecisionsSettings,
} from "@/types/decisions"
import {
  DecisionsGateAndPointsSection,
  type DecisionsGateDraft,
} from "./DecisionsGateAndPointsSection"
import { DecisionsProviderModal } from "./DecisionsProviderModal"
import type { HarnessSubViewContext } from "./harnessShared"

export function formatSentinelBackendBadge(
  sys1: SystemOneStatusSnapshot | undefined,
  t: TFunction,
): { label: string; variant: "emerald" | "blue" | "teal" } {
  if (
    sys1?.managedByHarnessDecisions ||
    sys1?.backend === "harness-decisions" ||
    sys1?.backendUsed === "harness-decisions"
  ) {
    const vendorLabel = sys1.vendor ? getDecisionsVendorPreset(sys1.vendor).label : "Decisions"
    return {
      variant: "teal",
      label: t("decisions.sentinelManagedBadge", {
        vendor: vendorLabel,
        model: sys1.model || "default",
      }),
    }
  }
  if (sys1?.backendUsed === "typesafe-systemone") {
    return {
      variant: "emerald",
      label: `${t("harness.system.sentinelBackendTypesafe")} (${sys1.model || "jev-latest"})`,
    }
  }
  if (sys1?.backendUsed === "llm-fallback") {
    return { variant: "blue", label: t("harness.system.sentinelBackendLlm") }
  }
  return { variant: "blue", label: t("harness.system.sentinelBackendRules") }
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
  onEditClick: (provider: DecisionsProviderItem) => void
  onDeleteClick: (provider: DecisionsProviderItem) => void
  onProbeClick: (provider: DecisionsProviderItem) => void
  onSetDefaultClick: (provider: DecisionsProviderItem) => void
  onToggleEnabled: (provider: DecisionsProviderItem, enabled: boolean) => void
  onTogglePoint: (point: DecisionsPointItem, enabled: boolean) => void
  onSyncPointDigest: (point: DecisionsPointItem) => void
  onSaveGate: (draft: DecisionsGateDraft) => void
}

export function DecisionsProvidersPanelView({
  providers,
  settings,
  points,
  recentEvaluations,
  probeResults,
  busyAction,
  errorMessage,
  onAddClick,
  onEditClick,
  onDeleteClick,
  onProbeClick,
  onSetDefaultClick,
  onToggleEnabled,
  onTogglePoint,
  onSyncPointDigest,
  onSaveGate,
}: DecisionsProvidersPanelViewProps) {
  const { t } = useTranslation()
  const defaultId = settings?.defaultProviderId || null

  return (
    <section className="space-y-3" data-testid="decisions-providers-section">
      <div className="flex flex-wrap items-center justify-between gap-2 px-1">
        <div>
          <div className="inline-flex items-center gap-1.5 text-[13px] font-semibold text-zinc-800 dark:text-zinc-200">
            <Cpu className="h-4 w-4 text-teal-500" />
            <span>{t("decisions.sectionTitle")}</span>
            {providers.length > 0 && (
              <span className="font-mono text-[11px] font-normal text-zinc-400">
                {providers.length}
              </span>
            )}
          </div>
          <p className="mt-0.5 text-[11.5px] text-zinc-500 dark:text-zinc-400">
            {t("decisions.sectionSubtitle")}
          </p>
        </div>
        <Button
          size="sm"
          variant="outline"
          data-testid="decisions-add-provider-btn"
          onClick={onAddClick}
        >
          <Plus className="h-3.5 w-3.5" />
          <span>{t("decisions.addProvider")}</span>
        </Button>
      </div>

      {errorMessage && (
        <div
          role="alert"
          className="flex items-center gap-2 rounded-xl border border-rose-200 bg-rose-50 px-4 py-2.5 text-[12px] text-rose-700 dark:border-rose-500/30 dark:bg-rose-500/10 dark:text-rose-300"
        >
          <AlertCircle className="h-4 w-4 shrink-0" />
          <span>{errorMessage}</span>
        </div>
      )}

      {/* Provider list */}
      <div className="divide-y divide-zinc-100 overflow-hidden rounded-2xl border border-zinc-200/85 bg-white dark:divide-zinc-800/70 dark:border-zinc-800/80 dark:bg-zinc-900/75">
        {providers.length === 0 ? (
          <div className="px-5 py-7 text-center" data-testid="decisions-empty-state">
            <div className="text-[12.5px] font-medium text-zinc-700 dark:text-zinc-200">
              {t("decisions.emptyTitle")}
            </div>
            <p className="mx-auto mt-1 max-w-xl text-[11.5px] text-zinc-400">
              {t("decisions.emptyDesc")}
            </p>
          </div>
        ) : (
          providers.map((provider) => {
            const preset = getDecisionsVendorPreset(provider.vendor)
            const isDefault = Boolean(provider.isDefault || provider.providerId === defaultId)
            const probe = probeResults[provider.providerId]
            const probing = busyAction === `decisions-probe-${provider.providerId}`
            const rowBusy = busyAction?.endsWith(provider.providerId) ?? false
            const probeOk = probe ? probe.ok : provider.lastProbeOk
            const probeLatency = probe?.latencyMs
            const probeMsg = probe?.message ?? provider.lastProbeMessage

            return (
              <div
                key={provider.providerId}
                data-testid={`decisions-provider-row-${provider.providerId}`}
                className="flex flex-wrap items-center justify-between gap-3 px-5 py-3.5 text-[12.5px]"
              >
                <div className="min-w-0 flex-1 space-y-1">
                  <div className="flex flex-wrap items-center gap-1.5">
                    <span className="font-medium text-zinc-900 dark:text-zinc-100">
                      {provider.name}
                    </span>
                    <Badge variant={preset.badgeVariant}>{preset.label}</Badge>
                    {isDefault && <Badge variant="emerald">{t("decisions.defaultBadge")}</Badge>}
                    {probeOk === true ? (
                      <Badge variant="emerald">
                        {probeLatency != null
                          ? t("decisions.probeOkBadge", { ms: probeLatency })
                          : t("decisions.probeOkSimpleBadge")}
                      </Badge>
                    ) : probeOk === false ? (
                      <Badge variant="rose">{t("decisions.probeFailBadge")}</Badge>
                    ) : (
                      <Badge variant="default">{t("decisions.probeNeverBadge")}</Badge>
                    )}
                  </div>

                  <div className="flex flex-wrap items-center gap-2 font-mono text-[11px] text-zinc-400">
                    <span>{provider.model}</span>
                    {provider.baseUrl && <span className="truncate">· {provider.baseUrl}</span>}
                    <span className="inline-flex items-center gap-1">
                      · <KeyRound className="h-3 w-3" />
                      {provider.apiKeyMasked
                        ? provider.apiKeyMasked
                        : provider.credentialRef
                          ? provider.credentialRef
                          : t("decisions.noSecretBadge")}
                    </span>
                  </div>

                  {probeOk === false && probeMsg && (
                    <div className="truncate font-mono text-[10.5px] text-rose-500 dark:text-rose-400">
                      {probeMsg}
                    </div>
                  )}
                </div>

                <div className="flex shrink-0 flex-wrap items-center gap-1.5">
                  {!isDefault && (
                    <Button
                      size="sm"
                      variant="ghost"
                      disabled={rowBusy}
                      data-testid={`decisions-provider-default-${provider.providerId}`}
                      onClick={() => onSetDefaultClick(provider)}
                    >
                      <Star className="h-3.5 w-3.5" />
                      <span>{t("decisions.setDefault")}</span>
                    </Button>
                  )}
                  <Button
                    size="sm"
                    variant="outline"
                    disabled={probing}
                    data-testid={`decisions-provider-probe-${provider.providerId}`}
                    onClick={() => onProbeClick(provider)}
                  >
                    {probing ? (
                      <Loader2 className="h-3 w-3 animate-spin" />
                    ) : (
                      <Activity className="h-3 w-3" />
                    )}
                    <span>{probing ? t("decisions.probingBtn") : t("decisions.probeBtn")}</span>
                  </Button>
                  <Button
                    size="icon-sm"
                    variant="ghost"
                    aria-label={t("decisions.editBtn")}
                    data-testid={`decisions-provider-edit-${provider.providerId}`}
                    onClick={() => onEditClick(provider)}
                  >
                    <Pencil className="h-3.5 w-3.5" />
                  </Button>
                  <Button
                    size="icon-sm"
                    variant="ghost"
                    aria-label={t("decisions.deleteBtn")}
                    data-testid={`decisions-provider-delete-${provider.providerId}`}
                    onClick={() => onDeleteClick(provider)}
                  >
                    <Trash2 className="h-3.5 w-3.5 text-rose-500" />
                  </Button>
                  <Switch
                    checked={provider.enabled !== false}
                    disabled={rowBusy}
                    data-testid={`decisions-provider-enabled-${provider.providerId}`}
                    aria-label={provider.name}
                    onCheckedChange={(checked) => onToggleEnabled(provider, checked)}
                  />
                </div>
              </div>
            )
          })
        )}
      </div>

      {/* Advisory Decision Points & Proposal Confidence Gate */}
      <DecisionsGateAndPointsSection
        providers={providers}
        points={points}
        recentEvaluations={recentEvaluations}
        settings={settings}
        busyAction={busyAction}
        onTogglePoint={onTogglePoint}
        onSyncPointDigest={onSyncPointDigest}
        onSaveGate={onSaveGate}
      />
    </section>
  )
}

export function DecisionsProvidersPanel({ ctx }: { ctx: HarnessSubViewContext }) {
  const { t } = useTranslation()
  const { client, overview, runAction, onToast } = ctx
  const api = useMemo(() => createDecisionsClient(client), [client])

  const [providers, setProviders] = useState<DecisionsProviderItem[]>(
    () => overview?.decisionsProviders ?? [],
  )
  const [settings, setSettings] = useState<DecisionsSettings | null>(
    () => overview?.decisionsSettings ?? null,
  )
  const [points, setPoints] = useState<DecisionsPointItem[]>(
    () => overview?.decisionsPoints ?? [],
  )
  const [recentEvaluations, setRecentEvaluations] = useState<DecisionsPointEvaluationRecord[]>(
    () => overview?.recentDecisionPointEvaluations ?? [],
  )
  const [probeResults, setProbeResults] = useState<Record<string, DecisionsProbeResult>>({})
  const [busyAction, setBusyAction] = useState<string | null>(null)
  const [errorMessage, setErrorMessage] = useState<string | null>(null)

  const [modalOpen, setModalOpen] = useState(false)
  const [editing, setEditing] = useState<DecisionsProviderItem | null>(null)
  const [deleteTarget, setDeleteTarget] = useState<DecisionsProviderItem | null>(null)

  const refreshAll = useCallback(async () => {
    try {
      const [provRes, setRes, ptsRes] = await Promise.all([
        api.listProviders(),
        api.getSettings(),
        api.listPoints(),
      ])
      setProviders(provRes.providers ?? [])
      setSettings(setRes)
      setPoints(ptsRes.points ?? [])
      setRecentEvaluations(ptsRes.recentEvaluations ?? [])
      setErrorMessage(null)
    } catch (err) {
      setErrorMessage(
        t("decisions.loadError", {
          message: err instanceof Error ? err.message : String(err),
        }),
      )
    }
  }, [api, t])

  useEffect(() => {
    void refreshAll()
  }, [refreshAll, ctx.activeNodeId, ctx.workspaceName])

  const runMutation = async (
    key: string,
    fn: () => Promise<void>,
    toastMessage?: string,
  ): Promise<void> => {
    setBusyAction(key)
    setErrorMessage(null)
    try {
      await runAction(
        key,
        async () => {
          try {
            await fn()
            await refreshAll()
          } catch (err) {
            const msg = err instanceof Error ? err.message : String(err)
            setErrorMessage(t("decisions.actionError", { message: msg }))
            throw err
          }
        },
        toastMessage,
      )
    } finally {
      setBusyAction(null)
    }
  }

  const handleModalSubmit = async (
    payload: DecisionsProviderSaveInput,
    probeAfterSave: boolean,
    opts?: { wasDefault?: boolean; onSaved?: (saved: DecisionsProviderItem) => void },
  ): Promise<DecisionsProbeResult | null> => {
    setBusyAction("decisions-modal-save")
    setErrorMessage(null)
    try {
      const { provider, probe } = await runSaveAndProbeFlow(
        {
          saveProvider: (input) => api.saveProvider(input),
          probeProvider: (id) => api.probeProvider(id),
          updateSettings: (input) => api.updateSettings(input),
          onSaved: (saved) => {
            opts?.onSaved?.(saved)
            setEditing(saved)
          },
          onProbeResult: (id, res) =>
            setProbeResults((prev) => ({ ...prev, [id]: res })),
          onRefreshAfterSave: () =>
            runAction("decisions-sync-overview", async () => {
              await refreshAll()
            }),
        },
        payload,
        probeAfterSave,
        Boolean(opts?.wasDefault),
      )
      if (probe) {
        onToast(
          probe.ok
            ? t("decisions.probeOkToast", {
                model: probe.model || provider.model,
                ms: probe.latencyMs,
              })
            : t("decisions.probeFailToast", {
                message: probe.message || `HTTP ${probe.statusCode}`,
              }),
        )
      } else {
        onToast(t("decisions.providerSavedToast", { name: provider.name }))
      }
      return probe
    } finally {
      setBusyAction(null)
    }
  }

  const buildNextPointBindings = (
    target: DecisionsPointItem,
    enabled: boolean,
  ): DecisionsPointBinding[] => {
    const existing: DecisionsPointBinding[] =
      settings?.enabledPoints ??
      points
        .filter((p) => p.enabled)
        .map((p) => ({
          pointId: p.pointId,
          bindingDigestPrefix: p.bindingDigestPrefix ?? p.declarationDigest?.slice(0, 12) ?? undefined,
          providerId: p.bindingProviderId ?? undefined,
        }))
    const rest = existing.filter((b) => b.pointId !== target.pointId)
    if (!enabled) return rest
    const digest = target.declarationDigest ? target.declarationDigest.slice(0, 12) : undefined
    return [
      ...rest,
      {
        pointId: target.pointId,
        bindingDigestPrefix: digest ?? target.bindingDigestPrefix ?? undefined,
        providerId: target.bindingProviderId ?? undefined,
      },
    ]
  }

  return (
    <>
      <DecisionsProvidersPanelView
        providers={providers}
        settings={settings}
        points={points}
        recentEvaluations={recentEvaluations}
        probeResults={probeResults}
        busyAction={busyAction}
        errorMessage={errorMessage}
        onAddClick={() => {
          setEditing(null)
          setModalOpen(true)
        }}
        onEditClick={(p) => {
          setEditing(p)
          setModalOpen(true)
        }}
        onDeleteClick={(p) => setDeleteTarget(p)}
        onProbeClick={(p) =>
          void runMutation(`decisions-probe-${p.providerId}`, async () => {
            const res = await api.probeProvider(p.providerId)
            setProbeResults((prev) => ({ ...prev, [p.providerId]: res.probe }))
            onToast(
              res.probe.ok
                ? t("decisions.probeOkToast", {
                    model: res.probe.model || p.model,
                    ms: res.probe.latencyMs,
                  })
                : t("decisions.probeFailToast", {
                    message: res.probe.message || `HTTP ${res.probe.statusCode}`,
                  }),
            )
          })
        }
        onSetDefaultClick={(p) =>
          void runMutation(
            `decisions-default-${p.providerId}`,
            async () => {
              await api.updateSettings({ defaultProviderId: p.providerId })
            },
            t("decisions.providerDefaultToast", { name: p.name }),
          )
        }
        onToggleEnabled={(p, enabled) =>
          void runMutation(
            `decisions-toggle-${p.providerId}`,
            async () => {
              await api.saveProvider({ providerId: p.providerId, enabled })
            },
            t("decisions.providerToggledToast"),
          )
        }
        onTogglePoint={(point, enabled) =>
          void runMutation(
            `decisions-point-${point.pointId}`,
            async () => {
              await api.updateSettings({
                enabledPoints: buildNextPointBindings(point, enabled),
              })
            },
            t("decisions.pointUpdatedToast"),
          )
        }
        onSyncPointDigest={(point) =>
          void runMutation(
            `decisions-point-${point.pointId}`,
            async () => {
              await api.updateSettings({
                enabledPoints: buildNextPointBindings(point, true),
              })
            },
            t("decisions.pointUpdatedToast"),
          )
        }
        onSaveGate={(draft) =>
          void runMutation(
            "decisions-gate-save",
            async () => {
              await api.updateSettings({
                gateMode: draft.gateMode,
                gateProviderId: draft.gateProviderId ?? "",
                gateMinConfidence: draft.gateMinConfidence,
              })
            },
            t("decisions.gateSavedToast"),
          )
        }
      />

      <DecisionsProviderModal
        open={modalOpen}
        editing={editing}
        isFirstProvider={providers.length === 0}
        busy={busyAction === "decisions-modal-save"}
        onOpenChange={setModalOpen}
        onSubmit={handleModalSubmit}
      />

      <Dialog open={Boolean(deleteTarget)} onOpenChange={(open) => !open && setDeleteTarget(null)}>
        <DialogContent className="max-w-md" data-testid="decisions-delete-dialog">
          <DialogHeader>
            <DialogTitle>{t("decisions.deleteDialogTitle")}</DialogTitle>
            <DialogDescription>
              {deleteTarget
                ? t("decisions.deleteDialogDesc", {
                    name: deleteTarget.name,
                    id: deleteTarget.providerId,
                  })
                : ""}
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="ghost" size="sm" onClick={() => setDeleteTarget(null)}>
              {t("common.cancel")}
            </Button>
            <Button
              variant="destructive"
              size="sm"
              data-testid="decisions-delete-confirm-btn"
              disabled={busyAction?.startsWith("decisions-delete-")}
              onClick={() => {
                if (!deleteTarget) return
                const target = deleteTarget
                void runMutation(
                  `decisions-delete-${target.providerId}`,
                  async () => {
                    await api.deleteProvider(target.providerId)
                    setDeleteTarget(null)
                  },
                  t("decisions.providerDeletedToast", { name: target.name }),
                )
              }}
            >
              {t("decisions.confirmDeleteBtn")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  )
}

import { Pause, Play, Plus, PowerOff, Send, Server, ShieldAlert, ShieldCheck, Trash2 } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type {
  A2aCancelOutcome,
  A2aExpertGrantRecord,
  A2aExpertServiceRecord,
  A2aExpertShareMode,
  A2aRevokeGrantResponse,
  CreateA2aGrantRequest,
  FrozenSanitizedPayload,
  PublishA2aServiceRequest,
} from "@/api/a2aDirectoryClient"
import { ExpertFrozenPayloadDialog } from "@/components/a2a/ExpertFrozenPayloadDialog"
import { ExpertInvocationStatusBanner } from "@/components/a2a/ExpertInvocationStatusBanner"
import type { LiveInvocationBannerState } from "@/components/a2a/useLiveA2aExpertDirectory"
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
import { StructuredEmptyState } from "@/components/ui/empty-state"
import { Input } from "@/components/ui/input"
import { SelectMenu } from "@/components/ui/select-menu"

export interface ExpertSharePanelProps {
  services: A2aExpertServiceRecord[]
  grantsByService: Record<string, A2aExpertGrantRecord[]>
  busyAction?: string | null
  invocationBanner?: LiveInvocationBannerState | null
  onDismissBanner?: () => void
  onPublishService?: (req: PublishA2aServiceRequest) => Promise<void>
  onPauseService?: (serviceId: string) => Promise<void>
  onOfflineService?: (serviceId: string) => Promise<void>
  onResumeService?: (serviceId: string) => Promise<void>
  onCreateGrant?: (serviceId: string, req: CreateA2aGrantRequest) => Promise<void>
  onRevokeGrant?: (serviceId: string, grantId: string, reason?: string) => Promise<A2aRevokeGrantResponse | void>
  onInvokeService?: (service: A2aExpertServiceRecord, grant: A2aExpertGrantRecord | null, frozen: FrozenSanitizedPayload) => Promise<void>
  onQueryRemoteStatus?: (invocationId: string) => Promise<void>
  onCancelInvocation?: (invocationId: string) => Promise<void>
}

interface RevokeTarget {
  serviceId: string
  grant: A2aExpertGrantRecord
}

function outcomeLabelKey(outcome: A2aCancelOutcome["outcome"]): string {
  if (outcome === "cancelled") return "a2aExperts.outcomeCancelled"
  if (outcome === "cancel_requested") return "a2aExperts.outcomeCancelRequested"
  return "a2aExperts.outcomeAlreadyCompleted"
}

export function ExpertSharePanel({
  services,
  grantsByService,
  busyAction = null,
  invocationBanner = null,
  onPublishService,
  onPauseService,
  onOfflineService,
  onResumeService,
  onCreateGrant,
  onRevokeGrant,
  onInvokeService,
  onQueryRemoteStatus,
  onCancelInvocation,
}: ExpertSharePanelProps) {
  const { t } = useTranslation()
  const [publishOpen, setPublishOpen] = useState(false)
  const [publishForm, setPublishForm] = useState({
    name: "",
    executionHost: "127.0.0.1",
    shareMode: "REMOTE_A2A_INVOCATION" as A2aExpertShareMode,
    allowedTools: "read_file, search_docs, query_metrics",
  })
  const [grantServiceId, setGrantServiceId] = useState<string | null>(null)
  const [grantForm, setGrantForm] = useState({
    granteePrincipalId: "",
    projectId: "",
    quotaGroupLabel: "研发只读配额组",
    dailyCallLimit: "50",
    maxConcurrency: "2",
    maxDurationSeconds: "120",
  })
  const [revokeTarget, setRevokeTarget] = useState<RevokeTarget | null>(null)
  const [revokeReason, setRevokeReason] = useState("")
  const [lastRevokeOutcomes, setLastRevokeOutcomes] = useState<A2aCancelOutcome[] | null>(null)
  const [invokeTarget, setInvokeTarget] = useState<A2aExpertServiceRecord | null>(null)
  const [localOfflineBanner, setLocalOfflineBanner] = useState<LiveInvocationBannerState | null>(null)

  const effectiveBanner = invocationBanner ?? localOfflineBanner

  const handlePublish = async () => {
    if (!onPublishService || !publishForm.name.trim() || !publishForm.executionHost.trim()) return
    const tools = publishForm.allowedTools.split(",").map((s) => s.trim()).filter(Boolean)
    await onPublishService({
      name: publishForm.name.trim(),
      executionHost: publishForm.executionHost.trim(),
      shareMode: publishForm.shareMode,
      allowedTools: tools,
      sharedRuntimeInstanceEnabled: false,
    })
    setPublishOpen(false)
    setPublishForm({ name: "", executionHost: "127.0.0.1", shareMode: "REMOTE_A2A_INVOCATION", allowedTools: "read_file, search_docs, query_metrics" })
  }

  const handleCreateGrant = async () => {
    if (!onCreateGrant || !grantServiceId) return
    if (!grantForm.granteePrincipalId.trim() && !grantForm.projectId.trim()) return
    await onCreateGrant(grantServiceId, {
      granteePrincipalId: grantForm.granteePrincipalId.trim() || undefined,
      projectId: grantForm.projectId.trim() || undefined,
      quotaGroupLabel: grantForm.quotaGroupLabel.trim() || "default-readonly",
      dailyCallLimit: Math.max(1, Number.parseInt(grantForm.dailyCallLimit, 10) || 50),
      maxConcurrency: Math.max(1, Number.parseInt(grantForm.maxConcurrency, 10) || 2),
      maxDurationSeconds: Math.max(10, Number.parseInt(grantForm.maxDurationSeconds, 10) || 120),
      allowSharedRuntimeInstance: false,
    })
    setGrantServiceId(null)
  }

  const handleConfirmRevoke = async () => {
    if (!onRevokeGrant || !revokeTarget) return
    const resp = await onRevokeGrant(revokeTarget.serviceId, revokeTarget.grant.grantId, revokeReason.trim() || undefined)
    setLastRevokeOutcomes(resp && Array.isArray(resp.cancelOutcomes) ? resp.cancelOutcomes : [])
  }

  const handleOpenInvoke = (svc: A2aExpertServiceRecord) => {
    if (svc.status !== "ONLINE") {
      setLocalOfflineBanner({ kind: "offline", serviceName: svc.name, invocation: null, cancelOutcome: null })
      return
    }
    setLocalOfflineBanner(null)
    setInvokeTarget(svc)
  }

  const activeInvokeGrant = invokeTarget
    ? (grantsByService[invokeTarget.serviceId] ?? []).find((g) => !g.revoked) ?? null
    : null

  const invokeInitialPlan = useMemo(
    () => [t("a2aExperts.defaultInvokePlanRead"), t("a2aExperts.defaultInvokePlanVerify")],
    [invokeTarget?.serviceId, invokeTarget?.executionHost, t],
  )
  const invokeInitialAttachments = useMemo(
    () =>
      invokeTarget
        ? [
            {
              id: `ctx-${invokeTarget.serviceId}`,
              name: "sanitized-context.txt",
              mimeType: "text/plain",
              sanitizedPreview: `service=${invokeTarget.serviceId} host=${invokeTarget.executionHost}`,
            },
          ]
        : [],
    [invokeTarget?.serviceId, invokeTarget?.executionHost, t],
  )

  return (
    <section data-testid="a2a-expert-share-panel" className="flex flex-col gap-4 rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <Server className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
          <h3 className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{t("a2aExperts.panelTitle")}</h3>
        </div>
        {onPublishService && (
          <Button variant="primary" size="sm" data-testid="a2a-expert-publish-btn" onClick={() => setPublishOpen(true)}>
            <Plus className="h-3.5 w-3.5" />
            <span>{t("a2aExperts.publishAction")}</span>
          </Button>
        )}
      </div>

      {effectiveBanner && (
        <ExpertInvocationStatusBanner
          kind={effectiveBanner.kind}
          serviceName={effectiveBanner.serviceName}
          invocation={effectiveBanner.invocation}
          cancelOutcome={effectiveBanner.cancelOutcome}
          busy={Boolean(busyAction)}
          onQueryRemoteStatus={onQueryRemoteStatus}
          onCancelInvocation={onCancelInvocation}
        />
      )}

      {services.length === 0 ? (
        <StructuredEmptyState
          kind="missing"
          testId="a2a-expert-empty"
          icon={<Server className="h-5 w-5" />}
          title={t("a2aExperts.emptyTitle")}
          description={t("a2aExperts.emptyDesc")}
        />
      ) : (
        <div className="flex flex-col gap-3">
          {services.map((svc) => {
            const grants = grantsByService[svc.serviceId] ?? []
            const isOnline = svc.status === "ONLINE"
            const isPaused = svc.status === "PAUSED"
            const isRemote = svc.shareMode === "REMOTE_A2A_INVOCATION"
            const statusVariant = isOnline ? "emerald" : isPaused ? "amber" : "rose"
            const statusText = isOnline
              ? t("a2aExperts.statusOnline")
              : isPaused
                ? t("a2aExperts.statusPaused")
                : t("a2aExperts.statusOffline")
            return (
              <div
                key={svc.serviceId}
                data-testid={`a2a-expert-card-${svc.serviceId}`}
                className="flex flex-col gap-3 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-3.5"
              >
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{svc.name}</span>
                    <Badge variant={statusVariant} data-testid={`a2a-expert-status-${svc.serviceId}`}>{statusText}</Badge>
                    <Badge variant={isRemote ? "blue" : "outline"} data-testid={`a2a-expert-mode-${svc.serviceId}`}>
                      {isRemote ? t("a2aExperts.shareModeRemote") : t("a2aExperts.shareModeDefinition")}
                    </Badge>
                    <Badge variant="outline" data-testid={`a2a-expert-shared-instance-${svc.serviceId}`}>
                      {svc.sharedRuntimeInstanceEnabled ? t("a2aExperts.sharedInstanceEnabled") : t("a2aExperts.sharedInstanceClosed")}
                    </Badge>
                  </div>
                  <div className="flex flex-wrap items-center gap-1.5">
                    {isRemote && onInvokeService && (
                      <Button variant="outline" size="sm" data-testid={`a2a-expert-invoke-${svc.serviceId}`} onClick={() => handleOpenInvoke(svc)}>
                        <Send className="h-3.5 w-3.5" />
                        <span>{t("a2aExperts.invokeAction")}</span>
                      </Button>
                    )}
                    {isOnline && onPauseService && (
                      <Button variant="outline" size="sm" data-testid={`a2a-expert-pause-${svc.serviceId}`} disabled={busyAction === `pause-${svc.serviceId}`} onClick={() => void onPauseService(svc.serviceId)}>
                        <Pause className="h-3.5 w-3.5" />
                        <span>{t("a2aExperts.pauseAction")}</span>
                      </Button>
                    )}
                    {!isOnline && onResumeService && (
                      <Button variant="outline" size="sm" data-testid={`a2a-expert-resume-${svc.serviceId}`} disabled={busyAction === `resume-${svc.serviceId}`} onClick={() => void onResumeService(svc.serviceId)}>
                        <Play className="h-3.5 w-3.5" />
                        <span>{t("a2aExperts.resumeAction")}</span>
                      </Button>
                    )}
                    {svc.status !== "OFFLINE" && onOfflineService && (
                      <Button variant="ghost" size="sm" data-testid={`a2a-expert-offline-${svc.serviceId}`} disabled={busyAction === `offline-${svc.serviceId}`} onClick={() => void onOfflineService(svc.serviceId)}>
                        <PowerOff className="h-3.5 w-3.5" />
                        <span>{t("a2aExperts.offlineAction")}</span>
                      </Button>
                    )}
                    {isRemote && onCreateGrant && (
                      <Button variant="outline" size="sm" data-testid={`a2a-expert-add-grant-${svc.serviceId}`} onClick={() => setGrantServiceId(svc.serviceId)}>
                        <Plus className="h-3.5 w-3.5" />
                        <span>{t("a2aExperts.newGrantAction")}</span>
                      </Button>
                    )}
                  </div>
                </div>

                <div className="flex flex-wrap items-center gap-3 text-[12px] text-[var(--ai4j-text-muted)]">
                  <span>{t("a2aExperts.executionHost")}：<code className="font-mono text-[var(--ai4j-text-primary)]">{svc.executionHost}</code></span>
                  <span className="flex flex-wrap items-center gap-1">
                    <ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
                    <span>{t("a2aExperts.allowedTools")}：</span>
                    {svc.allowedTools.map((tool) => (
                      <code key={tool} className="rounded-[var(--ai4j-radius-xs)] bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-secondary)]">{tool}</code>
                    ))}
                  </span>
                </div>

                {grants.length > 0 && (
                  <div className="flex flex-col gap-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5">
                    <div className="text-[12px] font-medium text-[var(--ai4j-text-secondary)]">{t("a2aExperts.grantsTitle")}</div>
                    {grants.map((grant) => (
                      <div
                        key={grant.grantId}
                        data-testid={`a2a-grant-row-${grant.grantId}`}
                        className="flex flex-wrap items-center justify-between gap-2 rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12px]"
                      >
                        <div className="flex flex-wrap items-center gap-2.5 text-[var(--ai4j-text-secondary)]">
                          <Badge variant={grant.revoked ? "rose" : "emerald"}>
                            {grant.revoked ? t("a2aExperts.grantRevokedBadge") : t("a2aExperts.grantActiveBadge")}
                          </Badge>
                          <span className="font-medium text-[var(--ai4j-text-primary)]">
                            {[grant.granteePrincipalId, grant.projectId].filter(Boolean).join(" / ")}
                          </span>
                          <Badge variant="outline">{grant.quotaGroupLabel}</Badge>
                          <span className="font-mono tabular-nums text-[var(--ai4j-text-muted)]">
                            {t("a2aExperts.grantDailyLimit")} {grant.remainingDailyCalls}/{grant.dailyCallLimit}
                          </span>
                          <span className="font-mono tabular-nums text-[var(--ai4j-text-muted)]">
                            {t("a2aExperts.grantMaxConcurrency")} {grant.maxConcurrency}
                          </span>
                          <span className="font-mono tabular-nums text-[var(--ai4j-text-muted)]">
                            {t("a2aExperts.grantMaxDuration")} {t("a2aExperts.grantDurationSec", { seconds: grant.maxDurationSeconds })}
                          </span>
                        </div>
                        {!grant.revoked && onRevokeGrant && (
                          <Button
                            variant="destructive"
                            size="sm"
                            data-testid={`a2a-grant-revoke-btn-${grant.grantId}`}
                            onClick={() => {
                              setLastRevokeOutcomes(null)
                              setRevokeReason("")
                              setRevokeTarget({ serviceId: svc.serviceId, grant })
                            }}
                          >
                            <Trash2 className="h-3.5 w-3.5" />
                            <span>{t("a2aExperts.revokeAction")}</span>
                          </Button>
                        )}
                      </div>
                    ))}
                  </div>
                )}
              </div>
            )
          })}
        </div>
      )}

      {invokeTarget && onInvokeService && (
        <ExpertFrozenPayloadDialog
          key={invokeTarget.serviceId}
          open={Boolean(invokeTarget)}
          onOpenChange={(open) => { if (!open) setInvokeTarget(null) }}
          service={invokeTarget}
          grant={activeInvokeGrant}
          initialQuery={t("a2aExperts.defaultInvokeQuery")}
          initialExecutionPlan={invokeInitialPlan}
          initialAttachments={invokeInitialAttachments}
          requestedTools={invokeTarget.allowedTools}
          sending={busyAction === `invoke-${invokeTarget.serviceId}`}
          onConfirmSend={async (frozen) => {
            await onInvokeService(invokeTarget, activeInvokeGrant, frozen)
            setInvokeTarget(null)
          }}
        />
      )}

      <Dialog open={publishOpen} onOpenChange={setPublishOpen}>
        <DialogContent data-testid="a2a-expert-publish-dialog" className="max-w-md">
          <DialogHeader>
            <DialogTitle>{t("a2aExperts.publishAction")}</DialogTitle>
          </DialogHeader>
          <div className="mt-3 flex flex-col gap-3">
            <Input data-testid="a2a-publish-name-input" value={publishForm.name} onChange={(e) => setPublishForm((p) => ({ ...p, name: e.target.value }))} placeholder={t("a2aExperts.publishFormName")} />
            <Input data-testid="a2a-publish-host-input" value={publishForm.executionHost} onChange={(e) => setPublishForm((p) => ({ ...p, executionHost: e.target.value }))} placeholder={t("a2aExperts.publishFormHost")} />
            <SelectMenu
              value={publishForm.shareMode}
              onValueChange={(v) => setPublishForm((p) => ({ ...p, shareMode: v as A2aExpertShareMode }))}
              options={[
                { value: "REMOTE_A2A_INVOCATION", label: t("a2aExperts.shareModeRemote") },
                { value: "DEFINITION_SHARE", label: t("a2aExperts.shareModeDefinition") },
              ]}
            />
            <Input data-testid="a2a-publish-tools-input" value={publishForm.allowedTools} onChange={(e) => setPublishForm((p) => ({ ...p, allowedTools: e.target.value }))} placeholder={t("a2aExperts.publishFormTools")} />
            <div className="rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12px] text-[var(--ai4j-text-muted)]">
              {t("a2aExperts.sharedInstanceClosed")}
            </div>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setPublishOpen(false)}>{t("common.cancel")}</Button>
            <Button variant="primary" size="sm" data-testid="a2a-publish-submit-btn" disabled={!publishForm.name.trim() || !publishForm.executionHost.trim()} onClick={() => void handlePublish()}>
              {t("a2aExperts.publishAction")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={Boolean(grantServiceId)} onOpenChange={(open) => { if (!open) setGrantServiceId(null) }}>
        <DialogContent data-testid="a2a-grant-create-dialog" className="max-w-md">
          <DialogHeader>
            <DialogTitle>{t("a2aExperts.newGrantAction")}</DialogTitle>
          </DialogHeader>
          <div className="mt-3 flex flex-col gap-3">
            <Input data-testid="a2a-grant-grantee-input" value={grantForm.granteePrincipalId} onChange={(e) => setGrantForm((p) => ({ ...p, granteePrincipalId: e.target.value }))} placeholder={t("a2aExperts.grantGranteeLabel")} />
            <Input data-testid="a2a-grant-project-input" value={grantForm.projectId} onChange={(e) => setGrantForm((p) => ({ ...p, projectId: e.target.value }))} placeholder={t("a2aExperts.grantProjectLabel")} />
            <Input data-testid="a2a-grant-quota-group-input" value={grantForm.quotaGroupLabel} onChange={(e) => setGrantForm((p) => ({ ...p, quotaGroupLabel: e.target.value }))} placeholder={t("a2aExperts.grantQuotaGroupLabel")} />
            <div className="grid grid-cols-3 gap-2">
              <Input data-testid="a2a-grant-daily-input" value={grantForm.dailyCallLimit} onChange={(e) => setGrantForm((p) => ({ ...p, dailyCallLimit: e.target.value }))} placeholder={t("a2aExperts.grantDailyLimit")} />
              <Input data-testid="a2a-grant-concurrency-input" value={grantForm.maxConcurrency} onChange={(e) => setGrantForm((p) => ({ ...p, maxConcurrency: e.target.value }))} placeholder={t("a2aExperts.grantMaxConcurrency")} />
              <Input data-testid="a2a-grant-duration-input" value={grantForm.maxDurationSeconds} onChange={(e) => setGrantForm((p) => ({ ...p, maxDurationSeconds: e.target.value }))} placeholder={t("a2aExperts.grantMaxDuration")} />
            </div>
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setGrantServiceId(null)}>{t("common.cancel")}</Button>
            <Button variant="primary" size="sm" data-testid="a2a-grant-submit-btn" disabled={!grantForm.granteePrincipalId.trim() && !grantForm.projectId.trim()} onClick={() => void handleCreateGrant()}>
              {t("a2aExperts.newGrantAction")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={Boolean(revokeTarget)} onOpenChange={(open) => { if (!open) { setRevokeTarget(null); setLastRevokeOutcomes(null) } }}>
        <DialogContent data-testid="a2a-grant-revoke-dialog" className="max-w-md">
          <DialogHeader>
            <DialogTitle className="flex items-center gap-2">
              <ShieldAlert className="h-4 w-4 text-[var(--ai4j-danger)]" />
              <span>{t("a2aExperts.revokeDialogTitle")}</span>
            </DialogTitle>
            <DialogDescription>{t("a2aExperts.revokeDialogDesc")}</DialogDescription>
          </DialogHeader>
          <div className="mt-3 flex flex-col gap-3">
            <Input data-testid="a2a-grant-revoke-reason-input" value={revokeReason} onChange={(e) => setRevokeReason(e.target.value)} placeholder={t("a2aExperts.revokeReasonPlaceholder")} />
            {lastRevokeOutcomes !== null && (
              <div data-testid="a2a-grant-revoke-outcomes" className="flex flex-col gap-1.5 rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3 text-[12px]">
                <div className="font-medium text-[var(--ai4j-text-primary)]">{t("a2aExperts.revokeOutcomesTitle")}</div>
                {lastRevokeOutcomes.map((item) => (
                  <div key={item.invocationId} className="flex items-center justify-between gap-2 font-mono text-[var(--ai4j-text-secondary)]">
                    <span className="truncate">{item.remoteTaskId}</span>
                    <Badge variant={item.outcome === "already_completed" ? "outline" : "amber"}>{t(outcomeLabelKey(item.outcome))}</Badge>
                  </div>
                ))}
              </div>
            )}
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => { setRevokeTarget(null); setLastRevokeOutcomes(null) }}>{t("common.cancel")}</Button>
            <Button
              variant="default"
              size="sm"
              data-testid="a2a-grant-revoke-confirm-btn"
              className="bg-[var(--radix-red-solid)] text-white hover:bg-[var(--radix-red-solid-hover)]"
              onClick={() => void handleConfirmRevoke()}
            >
              {t("a2aExperts.revokeConfirmAction")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </section>
  )
}

import { AlertTriangle, CheckCircle2, Compass, RefreshCw, ShieldCheck } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import type { DecisionsPointEvaluationRecord, DecisionsPointItem, DecisionsProviderItem, DecisionsSettings, ProposalGateMode } from "@/types/decisions"
import { CP_DIVIDER_CLASS, FieldRow, SectionCard } from "./controlPlanePrimitives"

const INHERIT_PROVIDER = "__inherit__"
const GATE_DESC_KEY: Record<ProposalGateMode, string> = { off: "decisions.gateModeOffDesc", "secondary-guard": "decisions.gateModeGuardDesc", "auto-promote": "decisions.gateModeAutoDesc" }

export interface DecisionsGateDraft {
  gateMode: ProposalGateMode
  gateProviderId: string | null
  gateMinConfidence: number
}

export interface DecisionsGateAndPointsSectionProps {
  providers: DecisionsProviderItem[]
  points: DecisionsPointItem[]
  recentEvaluations: DecisionsPointEvaluationRecord[]
  settings: DecisionsSettings | null
  busyAction: string | null
  onTogglePoint: (point: DecisionsPointItem, enabled: boolean) => Promise<void> | void
  onSyncPointDigest: (point: DecisionsPointItem) => Promise<void> | void
  onSaveGate: (draft: DecisionsGateDraft) => Promise<void> | void
}

const clampConf = (v: number | undefined) => (typeof v === "number" && Number.isFinite(v) ? Math.max(0.5, Math.min(1, Math.round(v * 100) / 100)) : 0.85)
const readGate = (s: DecisionsSettings | null) => ({ mode: s?.gateMode ?? ("off" as ProposalGateMode), provider: s?.gateProviderId || INHERIT_PROVIDER, confidence: clampConf(s?.gateMinConfidence) })

export function DecisionsGateAndPointsSection({
  providers, points, recentEvaluations, settings, busyAction, onTogglePoint, onSyncPointDigest, onSaveGate,
}: DecisionsGateAndPointsSectionProps) {
  const { t } = useTranslation()
  const [gate, setGate] = useState(() => readGate(settings))

  useEffect(() => {
    setGate(readGate(settings))
  }, [settings?.gateMode, settings?.gateProviderId, settings?.gateMinConfidence, settings?.updatedAtEpochMs])

  const gateOptions = useMemo(() => [
    { value: "off" as const, label: t("decisions.gateModeOff") },
    { value: "secondary-guard" as const, label: t("decisions.gateModeGuard") },
    { value: "auto-promote" as const, label: t("decisions.gateModeAuto") },
  ], [t])
  const providerOptions = useMemo(() => [
    { value: INHERIT_PROVIDER, label: t("decisions.gateProviderInherit") },
    ...providers.map((p) => ({ value: p.providerId, label: p.name, hint: p.model })),
  ], [providers, t])
  const savingGate = busyAction === "decisions-gate-save"

  return (
    <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
      <SectionCard testId="decisions-points-section" className="flex flex-col" icon={<Compass className="h-3.5 w-3.5 text-sky-500" />} title={t("decisions.pointsTitle")} count={points.length} subtitle={t("decisions.pointsSubtitle")}>
        <div className={CP_DIVIDER_CLASS}>
          {points.length === 0 ? <div className="px-5 py-6 text-center text-[12px] text-zinc-400">{t("decisions.pointsEmpty")}</div> : points.map((point) => {
            const drifted = point.enabled && point.registered && !point.digestMatches
            const digest = point.declarationDigest ? point.declarationDigest.slice(0, 12) : point.bindingDigestPrefix || "-"
            const pointBusy = busyAction === `decisions-point-${point.pointId}`
            return (
              <div key={point.pointId} data-testid={`decisions-point-row-${point.pointId}`} className="flex flex-wrap items-start justify-between gap-3 px-5 py-3.5 text-[12px]">
                <div className="min-w-0 flex-1 space-y-1">
                  <div className="flex flex-wrap items-center gap-1.5">
                    <span className="font-mono font-medium text-zinc-900 dark:text-zinc-100">{point.pointId}</span>
                    {point.triggerHook && <Badge variant="sky">{point.triggerHook}</Badge>}
                    {!point.registered ? <Badge variant="amber">{t("decisions.pointUnregistered")}</Badge>
                      : !point.enabled ? <Badge variant="default">{t("decisions.pointUnbound")}</Badge>
                      : drifted ? <Badge variant="rose"><AlertTriangle className="mr-1 h-3 w-3" />{t("decisions.pointDigestDrift")}</Badge>
                      : <Badge variant="emerald"><CheckCircle2 className="mr-1 h-3 w-3" />{t("decisions.pointDigestMatched")}</Badge>}
                  </div>
                  {point.description && <div className="text-[11.5px] text-zinc-500 dark:text-zinc-400">{point.description}</div>}
                  <div className="flex flex-wrap items-center gap-2 font-mono text-[10.5px] text-zinc-400">
                    <span>{t("decisions.pointDigestLabel", { digest })}</span>
                    {point.effectiveProviderId && <span>· {t("decisions.pointProviderLabel", { provider: point.effectiveProviderId })}</span>}
                  </div>
                  {drifted && (
                    <div className="mt-1 flex flex-wrap items-center gap-2 rounded-lg border border-rose-200/80 bg-rose-50/70 px-2.5 py-1.5 text-[11px] text-rose-700 dark:border-rose-500/30 dark:bg-rose-500/10 dark:text-rose-300">
                      <span className="flex-1">{t("decisions.pointDigestDriftHint")}</span>
                      <Button size="sm" variant="outline" disabled={pointBusy} data-testid={`decisions-point-sync-${point.pointId}`} onClick={() => void onSyncPointDigest(point)}><RefreshCw className="h-3 w-3" /><span>{t("decisions.pointSyncDigest")}</span></Button>
                    </div>
                  )}
                </div>
                <Switch checked={Boolean(point.enabled)} disabled={pointBusy || (!point.registered && !point.enabled)} data-testid={`decisions-point-toggle-${point.pointId}`} aria-label={point.pointId} onCheckedChange={(checked) => void onTogglePoint(point, checked)} />
              </div>
            )
          })}
        </div>
        {recentEvaluations.length > 0 && (
          <div className="border-t border-zinc-100 bg-[#FAFAFB] px-5 py-2.5 dark:border-zinc-800/70 dark:bg-[#111113]">
            <div className="mb-1.5 text-[10.5px] font-medium uppercase tracking-wide text-zinc-400">{t("decisions.pointRecentTitle")}</div>
            <div className="space-y-1">
              {recentEvaluations.slice(0, 3).map((ev, idx) => (
                <div key={ev.eventId || `${ev.pointId}-${idx}`} className="flex items-center justify-between gap-2 font-mono text-[10.5px] text-zinc-500 dark:text-zinc-400">
                  <span className="truncate">{ev.pointId} · {ev.status || "OK"}{ev.model ? ` (${ev.model})` : ""}</span>
                  {typeof ev.latencyMs === "number" && <span className="shrink-0 text-zinc-400">{ev.latencyMs}ms</span>}
                </div>
              ))}
            </div>
          </div>
        )}
      </SectionCard>

      <SectionCard testId="decisions-gate-section" className="flex flex-col" bodyClassName="flex flex-1 flex-col justify-between" icon={<ShieldCheck className="h-3.5 w-3.5 text-emerald-500" />} title={t("decisions.gateTitle")} subtitle={t("decisions.gateSubtitle")}>
        <div className="space-y-4 px-5 py-4 text-[12px]">
          <FieldRow label={t("decisions.gateModeLabel")} hint={t(GATE_DESC_KEY[gate.mode])}>
            <div data-testid="decisions-gate-mode"><SegmentedControl value={gate.mode} options={gateOptions} onValueChange={(mode) => setGate((g) => ({ ...g, mode }))} fullWidth size="sm" /></div>
          </FieldRow>
          <div className="flex flex-wrap items-center justify-between gap-2">
            <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">{t("decisions.gateProviderLabel")}</label>
            <div data-testid="decisions-gate-provider"><SelectMenu value={gate.provider} options={providerOptions} onValueChange={(provider) => setGate((g) => ({ ...g, provider }))} disabled={gate.mode === "off"} size="sm" className="min-w-[180px]" /></div>
          </div>
          <div className="space-y-1.5">
            <div className="flex items-center justify-between">
              <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">{t("decisions.gateConfidenceLabel")}</label>
              <span data-testid="decisions-gate-confidence-value" className="rounded-md bg-zinc-100 px-2 py-0.5 font-mono text-[11.5px] font-medium text-zinc-800 dark:bg-white/[0.08] dark:text-zinc-200">{gate.confidence.toFixed(2)}</span>
            </div>
            <input type="range" min={0.5} max={1} step={0.05} value={gate.confidence} disabled={gate.mode === "off"} data-testid="decisions-gate-confidence" aria-label={t("decisions.gateConfidenceLabel")} onChange={(e) => setGate((g) => ({ ...g, confidence: clampConf(Number(e.target.value)) }))} className="h-1.5 w-full cursor-pointer accent-emerald-600 disabled:cursor-not-allowed disabled:opacity-45" />
            <p className="text-[11px] text-zinc-400">{t("decisions.gateConfidenceHint")}</p>
          </div>
        </div>
        <div className="flex items-center justify-end border-t border-zinc-100 bg-[#FAFAFB] px-5 py-3 dark:border-zinc-800/70 dark:bg-[#111113]">
          <Button size="sm" variant="primary" disabled={savingGate} data-testid="decisions-gate-save" onClick={() => void onSaveGate({ gateMode: gate.mode, gateProviderId: gate.provider === INHERIT_PROVIDER ? null : gate.provider, gateMinConfidence: gate.confidence })}>
            {savingGate ? t("decisions.saving") : t("decisions.gateSaveBtn")}
          </Button>
        </div>
      </SectionCard>
    </div>
  )
}

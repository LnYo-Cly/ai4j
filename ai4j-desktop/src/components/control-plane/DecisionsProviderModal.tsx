import { Activity, AlertCircle, CheckCircle2, ChevronDown, ChevronRight, Loader2 } from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"
import { useImeGuard } from "@/hooks/useImeGuard"
import { cn } from "@/lib/utils"
import {
  DECISIONS_VENDOR_PRESETS, getDecisionsVendorPreset, type DecisionsProbeResult,
  type DecisionsProviderItem, type DecisionsProviderSaveInput, type DecisionsVendor,
} from "@/types/decisions"
import { AlertBanner } from "./centerPrimitives"
import { CompactModal, FieldRow } from "./controlPlanePrimitives"

export interface DecisionsProviderFormState {
  providerId: string, name: string, vendor: DecisionsVendor, model: string, baseUrl: string
  apiKey: string, credentialRef: string, requestTimeoutMs: string, maxRetries: string, enabled: boolean, setDefault: boolean
}

export function createInitialProviderForm(editing?: DecisionsProviderItem | null, isFirstProvider = false): DecisionsProviderFormState {
  const preset = editing ? getDecisionsVendorPreset(editing.vendor) : DECISIONS_VENDOR_PRESETS[0]
  return {
    providerId: editing?.providerId || "", name: editing?.name || "", vendor: preset.code,
    model: editing?.model || preset.defaultModel, baseUrl: editing ? (editing.baseUrl ?? "") : preset.defaultBaseUrl,
    apiKey: "", credentialRef: editing?.credentialRef ?? "",
    requestTimeoutMs: editing?.requestTimeoutMs != null ? String(editing.requestTimeoutMs) : "15000",
    maxRetries: editing?.maxRetries != null ? String(editing.maxRetries) : "1",
    enabled: editing ? editing.enabled !== false : true, setDefault: editing ? Boolean(editing.isDefault) : isFirstProvider,
  }
}

export function buildProviderSavePayload(form: DecisionsProviderFormState, editing?: DecisionsProviderItem | null): DecisionsProviderSaveInput {
  const payload: DecisionsProviderSaveInput = {
    name: form.name.trim() || `${getDecisionsVendorPreset(form.vendor).label} (${form.model.trim()})`,
    vendor: form.vendor, model: form.model.trim(), baseUrl: form.baseUrl.trim(), enabled: form.enabled, setDefault: form.setDefault,
  }
  const id = editing?.providerId || form.providerId.trim()
  if (id) payload.providerId = id
  if (form.apiKey.trim()) payload.apiKey = form.apiKey.trim()
  const credRef = form.credentialRef.trim()
  if (credRef || editing?.credentialRef) payload.credentialRef = credRef
  const timeout = Number.parseInt(form.requestTimeoutMs, 10)
  if (Number.isFinite(timeout) && timeout > 0) payload.requestTimeoutMs = timeout
  const retries = Number.parseInt(form.maxRetries, 10)
  if (Number.isFinite(retries) && retries >= 0) payload.maxRetries = retries
  return payload
}

export const shouldResetProviderModal = (wasOpen: boolean, nextOpen: boolean): boolean => nextOpen && !wasOpen
export const bindPersistedProviderToForm = (form: DecisionsProviderFormState, saved: DecisionsProviderItem): DecisionsProviderFormState =>
  ({ ...form, providerId: saved.providerId, apiKey: "" })

export interface DecisionsProviderFormBodyProps {
  form: DecisionsProviderFormState, editing?: DecisionsProviderItem | null, advancedOpen: boolean
  validationError?: string | null, probeFeedback?: DecisionsProbeResult | null
  onChange: (patch: Partial<DecisionsProviderFormState>) => void, onSelectVendor: (vendor: DecisionsVendor) => void
  onToggleAdvanced: () => void, onEnterSubmit?: () => void
}

export function DecisionsProviderFormBody({
  form, editing, advancedOpen, validationError, probeFeedback, onChange, onSelectVendor, onToggleAdvanced, onEnterSubmit,
}: DecisionsProviderFormBodyProps) {
  const { t } = useTranslation()
  const imeGuard = useImeGuard()
  const preset = getDecisionsVendorPreset(form.vendor)

  const handleKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (imeGuard.shouldIgnoreKeyDown(e)) return
    if (e.key === "Enter" && onEnterSubmit) {
      e.preventDefault()
      onEnterSubmit()
    }
  }

  type FieldDef = { key: keyof DecisionsProviderFormState, label: string, testId: string, ph: string, mono?: boolean, type?: string, autoComplete?: string }
  const pairRows: [FieldDef[], FieldDef[]] = [
    [
      { key: "name", label: t("decisions.fieldName"), testId: "decisions-input-name", ph: t("decisions.fieldNamePlaceholder") },
      { key: "model", label: t("decisions.fieldModel"), testId: "decisions-input-model", ph: preset.defaultModel || t("decisions.fieldModelPlaceholder"), mono: true },
    ],
    [
      { key: "apiKey", label: t("decisions.fieldApiKey"), testId: "decisions-input-apikey", type: "password", autoComplete: "new-password", ph: editing?.hasSecret ? t("decisions.fieldApiKeyKeepPlaceholder", { masked: editing.apiKeyMasked || "••••" }) : t("decisions.fieldApiKeyCreatePlaceholder") },
      { key: "credentialRef", label: t("decisions.fieldCredentialRef"), testId: "decisions-input-credential-ref", ph: t("decisions.fieldCredentialRefPlaceholder"), mono: true },
    ],
  ]
  const advFields = [
    { key: "providerId" as const, label: t("decisions.fieldProviderId"), testId: "decisions-input-provider-id", disabled: Boolean(editing), ph: t("decisions.fieldProviderIdPlaceholder"), ime: true },
    { key: "requestTimeoutMs" as const, label: t("decisions.fieldTimeoutMs"), type: "number", min: 1000, max: 120000 },
    { key: "maxRetries" as const, label: t("decisions.fieldMaxRetries"), type: "number", min: 0, max: 5 },
  ]
  const renderPair = (row: FieldDef[]) => (
    <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
      {row.map((f) => (
        <FieldRow key={f.key} label={f.label}>
          <Input data-testid={f.testId} type={f.type} autoComplete={f.autoComplete} value={String(form[f.key])} onChange={(e) => onChange({ [f.key]: e.target.value })} onKeyDown={handleKeyDown} {...imeGuard.compositionProps} placeholder={f.ph} className={f.mono ? "font-mono text-[12px]" : undefined} />
        </FieldRow>
      ))}
    </div>
  )

  return (
    <div className="space-y-3.5 py-1" data-testid="decisions-provider-form">
      <FieldRow label={t("decisions.fieldVendor")}>
        <div role="radiogroup" aria-label={t("decisions.fieldVendor")} className="grid grid-cols-2 gap-1.5 sm:grid-cols-3">
          {DECISIONS_VENDOR_PRESETS.map((p) => (
            <button key={p.code} type="button" role="radio" aria-checked={form.vendor === p.code} data-testid={`decisions-vendor-option-${p.code}`} onClick={() => onSelectVendor(p.code)} className={cn("flex flex-col items-start rounded-lg border px-2.5 py-1.5 text-left transition-colors cursor-pointer", form.vendor === p.code ? "border-blue-500/70 bg-blue-50/70 text-blue-800 dark:border-blue-400/60 dark:bg-blue-500/15 dark:text-blue-200" : "border-zinc-200 bg-white text-zinc-700 hover:border-zinc-300 hover:bg-zinc-50 dark:border-zinc-800 dark:bg-zinc-900/60 dark:text-zinc-300 dark:hover:border-zinc-700")}>
              <span className="text-[11.5px] font-medium leading-tight">{p.label}</span><span className="font-mono text-[10px] opacity-65">{p.code}</span>
            </button>
          ))}
        </div>
      </FieldRow>
      {renderPair(pairRows[0])}
      <FieldRow label={<>{t("decisions.fieldBaseUrl")}{preset.requiresBaseUrl ? <span className="ml-1 text-rose-500">*</span> : null}</>}>
        <Input data-testid="decisions-input-baseurl" value={form.baseUrl} onChange={(e) => onChange({ baseUrl: e.target.value })} onKeyDown={handleKeyDown} {...imeGuard.compositionProps} placeholder={preset.defaultBaseUrl || t("decisions.fieldBaseUrlPlaceholder")} className="font-mono text-[12px]" />
        {preset.requiresBaseUrl && <p className="text-[11px] text-amber-600 dark:text-amber-400">{t("decisions.fieldBaseUrlRequiredHint")}</p>}
      </FieldRow>
      {renderPair(pairRows[1])}
      <div className="rounded-xl border border-zinc-200/80 bg-zinc-50/70 dark:border-zinc-800 dark:bg-zinc-900/50">
        <button type="button" data-testid="decisions-advanced-toggle" onClick={onToggleAdvanced} className="flex w-full items-center justify-between px-3 py-2 text-[11.5px] font-medium text-zinc-600 hover:text-zinc-900 dark:text-zinc-300 dark:hover:text-zinc-100 cursor-pointer">
          <span>{t("decisions.advancedToggle")}</span>{advancedOpen ? <ChevronDown className="h-3.5 w-3.5 text-zinc-400" /> : <ChevronRight className="h-3.5 w-3.5 text-zinc-400" />}
        </button>
        {advancedOpen && (
          <div className="space-y-3 border-t border-zinc-200/70 px-3 py-3 dark:border-zinc-800/80">
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
              {advFields.map((f) => (
                <FieldRow key={f.key} label={f.label}>
                  <Input data-testid={f.testId} type={f.type} min={f.min} max={f.max} disabled={f.disabled} value={form[f.key]} onChange={(e) => onChange({ [f.key]: e.target.value })} {...(f.ime ? imeGuard.compositionProps : {})} placeholder={f.ph} className="font-mono text-[11.5px]" />
                </FieldRow>
              ))}
            </div>
            <div className="flex flex-wrap items-center justify-between gap-3 pt-1 text-[12px]">
              {([["enabled", "decisions.fieldEnabled"], ["setDefault", "decisions.fieldSetDefault"]] as const).map(([key, labelKey]) => (
                <label key={key} className="inline-flex items-center gap-2 text-zinc-700 dark:text-zinc-300"><Switch checked={form[key]} onCheckedChange={(checked) => onChange({ [key]: checked })} /><span>{t(labelKey)}</span></label>
              ))}
            </div>
          </div>
        )}
      </div>
      {validationError && <AlertBanner tone="rose" role="alert" className="rounded-lg text-[11.5px]" icon={<AlertCircle className="h-3.5 w-3.5 shrink-0" />}>{validationError}</AlertBanner>}
      {probeFeedback && (
        <AlertBanner tone={probeFeedback.ok ? "emerald" : "amber"} testId="decisions-modal-probe-banner" className="rounded-lg text-[11.5px]" icon={probeFeedback.ok ? <CheckCircle2 className="h-3.5 w-3.5 shrink-0" /> : <AlertCircle className="h-3.5 w-3.5 shrink-0" />}>
          <span className="truncate">{probeFeedback.ok ? t("decisions.probeBannerOk", { model: probeFeedback.model || form.model, ms: probeFeedback.latencyMs }) : t("decisions.probeBannerFail", { message: probeFeedback.message || `HTTP ${probeFeedback.statusCode}` })}</span>
        </AlertBanner>
      )}
    </div>
  )
}

export interface DecisionsProviderModalProps {
  open: boolean, editing: DecisionsProviderItem | null, isFirstProvider: boolean, busy: boolean, onOpenChange: (open: boolean) => void
  onSubmit: (payload: DecisionsProviderSaveInput, probeAfterSave: boolean, opts?: { wasDefault?: boolean, onSaved?: (saved: DecisionsProviderItem) => void }) => Promise<DecisionsProbeResult | null>
}

export function DecisionsProviderModal({ open, editing, isFirstProvider, busy, onOpenChange, onSubmit }: DecisionsProviderModalProps) {
  const { t } = useTranslation()
  const wasOpenRef = useRef(false)
  const [st, setSt] = useState(() => ({ bound: editing, form: createInitialProviderForm(editing, isFirstProvider), advancedOpen: false, error: null as string | null, probe: null as DecisionsProbeResult | null }))

  useEffect(() => {
    const justOpened = shouldResetProviderModal(wasOpenRef.current, open)
    wasOpenRef.current = open
    if (justOpened) setSt({ bound: editing, form: createInitialProviderForm(editing, isFirstProvider), advancedOpen: false, error: null, probe: null })
  }, [open, editing, isFirstProvider])

  const handleSelectVendor = (nextVendor: DecisionsVendor) => {
    const prev = getDecisionsVendorPreset(st.form.vendor)
    const next = getDecisionsVendorPreset(nextVendor)
    setSt((s) => ({
      ...s, error: null,
      form: {
        ...s.form, vendor: nextVendor,
        model: !s.form.model.trim() || s.form.model.trim() === prev.defaultModel ? next.defaultModel : s.form.model,
        baseUrl: !s.form.baseUrl.trim() || s.form.baseUrl.trim() === prev.defaultBaseUrl ? next.defaultBaseUrl : s.form.baseUrl,
      },
    }))
  }

  const handleSubmit = async (probeAfterSave: boolean) => {
    const preset = getDecisionsVendorPreset(st.form.vendor)
    if (!st.form.model.trim()) return setSt((s) => ({ ...s, error: t("decisions.validationModelRequired") }))
    if (preset.requiresBaseUrl && !st.form.baseUrl.trim()) return setSt((s) => ({ ...s, error: t("decisions.validationBaseUrlRequired") }))
    setSt((s) => ({ ...s, error: null, probe: null }))
    try {
      const probe = await onSubmit(buildProviderSavePayload(st.form, st.bound), probeAfterSave, {
        wasDefault: Boolean(st.bound?.isDefault),
        onSaved: (saved) => setSt((s) => ({ ...s, bound: saved, form: bindPersistedProviderToForm(s.form, saved) })),
      })
      if (!probeAfterSave || !probe || probe.ok) onOpenChange(false)
      else setSt((s) => ({ ...s, probe }))
    } catch (err) {
      setSt((s) => ({ ...s, error: err instanceof Error ? err.message : String(err) }))
    }
  }

  return (
    <CompactModal
      open={open} onOpenChange={onOpenChange} maxWidth="lg" testId="decisions-provider-modal"
      title={st.bound ? t("decisions.modalEditTitle") : t("decisions.modalCreateTitle")} description={t("decisions.modalDesc")}
      footer={(
        <>
          <Button variant="ghost" size="sm" disabled={busy} onClick={() => onOpenChange(false)}>{t("common.cancel")}</Button>
          <Button variant="outline" size="sm" data-testid="decisions-modal-save-probe" disabled={busy} onClick={() => void handleSubmit(true)}>{busy ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Activity className="h-3.5 w-3.5" />}<span>{t("decisions.saveAndProbe")}</span></Button>
          <Button variant="primary" size="sm" data-testid="decisions-modal-save" disabled={busy} onClick={() => void handleSubmit(false)}>{busy ? t("decisions.saving") : t("common.save")}</Button>
        </>
      )}
    >
      <DecisionsProviderFormBody
        form={st.form} editing={st.bound} advancedOpen={st.advancedOpen} validationError={st.error} probeFeedback={st.probe}
        onChange={(patch) => setSt((s) => ({ ...s, form: { ...s.form, ...patch }, error: null }))}
        onSelectVendor={handleSelectVendor} onToggleAdvanced={() => setSt((s) => ({ ...s, advancedOpen: !s.advancedOpen }))} onEnterSubmit={() => void handleSubmit(false)}
      />
    </CompactModal>
  )
}

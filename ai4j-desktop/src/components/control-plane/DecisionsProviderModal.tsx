import {
  Activity,
  AlertCircle,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Loader2,
} from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"
import { useImeGuard } from "@/hooks/useImeGuard"
import { cn } from "@/lib/utils"
import {
  DECISIONS_VENDOR_PRESETS,
  getDecisionsVendorPreset,
  type DecisionsProbeResult,
  type DecisionsProviderItem,
  type DecisionsProviderSaveInput,
  type DecisionsVendor,
} from "@/types/decisions"

export interface DecisionsProviderFormState {
  providerId: string
  name: string
  vendor: DecisionsVendor
  model: string
  baseUrl: string
  apiKey: string
  credentialRef: string
  requestTimeoutMs: string
  maxRetries: string
  enabled: boolean
  setDefault: boolean
}

export function createInitialProviderForm(
  editing?: DecisionsProviderItem | null,
  isFirstProvider = false,
): DecisionsProviderFormState {
  if (editing) {
    const preset = getDecisionsVendorPreset(editing.vendor)
    return {
      providerId: editing.providerId || "",
      name: editing.name || "",
      vendor: preset.code,
      model: editing.model || preset.defaultModel,
      baseUrl: editing.baseUrl ?? "",
      apiKey: "",
      credentialRef: editing.credentialRef ?? "",
      requestTimeoutMs:
        editing.requestTimeoutMs != null ? String(editing.requestTimeoutMs) : "15000",
      maxRetries: editing.maxRetries != null ? String(editing.maxRetries) : "1",
      enabled: editing.enabled !== false,
      setDefault: Boolean(editing.isDefault),
    }
  }
  const preset = DECISIONS_VENDOR_PRESETS[0]
  return {
    providerId: "",
    name: "",
    vendor: preset.code,
    model: preset.defaultModel,
    baseUrl: preset.defaultBaseUrl,
    apiKey: "",
    credentialRef: "",
    requestTimeoutMs: "15000",
    maxRetries: "1",
    enabled: true,
    setDefault: isFirstProvider,
  }
}

export function buildProviderSavePayload(
  form: DecisionsProviderFormState,
  editing?: DecisionsProviderItem | null,
): DecisionsProviderSaveInput {
  const payload: DecisionsProviderSaveInput = {
    name: form.name.trim() || `${getDecisionsVendorPreset(form.vendor).label} (${form.model.trim()})`,
    vendor: form.vendor,
    model: form.model.trim(),
    baseUrl: form.baseUrl.trim(),
    enabled: form.enabled,
    setDefault: form.setDefault,
  }
  const explicitId = editing?.providerId || form.providerId.trim()
  if (explicitId) {
    payload.providerId = explicitId
  }
  if (form.apiKey.trim()) {
    payload.apiKey = form.apiKey.trim()
  }
  const credRef = form.credentialRef.trim()
  if (credRef || editing?.credentialRef) {
    payload.credentialRef = credRef
  }
  const timeout = Number.parseInt(form.requestTimeoutMs, 10)
  if (Number.isFinite(timeout) && timeout > 0) {
    payload.requestTimeoutMs = timeout
  }
  const retries = Number.parseInt(form.maxRetries, 10)
  if (Number.isFinite(retries) && retries >= 0) {
    payload.maxRetries = retries
  }
  return payload
}

export interface DecisionsProviderFormBodyProps {
  form: DecisionsProviderFormState
  editing?: DecisionsProviderItem | null
  advancedOpen: boolean
  validationError?: string | null
  probeFeedback?: DecisionsProbeResult | null
  onChange: (patch: Partial<DecisionsProviderFormState>) => void
  onSelectVendor: (vendor: DecisionsVendor) => void
  onToggleAdvanced: () => void
  onEnterSubmit?: () => void
}

export function DecisionsProviderFormBody({
  form,
  editing,
  advancedOpen,
  validationError,
  probeFeedback,
  onChange,
  onSelectVendor,
  onToggleAdvanced,
  onEnterSubmit,
}: DecisionsProviderFormBodyProps) {
  const { t } = useTranslation()
  const imeGuard = useImeGuard()
  const activePreset = getDecisionsVendorPreset(form.vendor)

  const handleKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (imeGuard.shouldIgnoreKeyDown(e)) return
    if (e.key === "Enter" && onEnterSubmit) {
      e.preventDefault()
      onEnterSubmit()
    }
  }

  return (
    <div className="space-y-3.5 py-1" data-testid="decisions-provider-form">
      {/* Vendor selector */}
      <div className="space-y-1.5">
        <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
          {t("decisions.fieldVendor")}
        </label>
        <div
          role="radiogroup"
          aria-label={t("decisions.fieldVendor")}
          className="grid grid-cols-2 gap-1.5 sm:grid-cols-3"
        >
          {DECISIONS_VENDOR_PRESETS.map((preset) => {
            const selected = form.vendor === preset.code
            return (
              <button
                key={preset.code}
                type="button"
                role="radio"
                aria-checked={selected}
                data-testid={`decisions-vendor-option-${preset.code}`}
                onClick={() => onSelectVendor(preset.code)}
                className={cn(
                  "flex flex-col items-start rounded-lg border px-2.5 py-1.5 text-left transition-colors cursor-pointer",
                  selected
                    ? "border-blue-500/70 bg-blue-50/70 text-blue-800 dark:border-blue-400/60 dark:bg-blue-500/15 dark:text-blue-200"
                    : "border-zinc-200 bg-white text-zinc-700 hover:border-zinc-300 hover:bg-zinc-50 dark:border-zinc-800 dark:bg-zinc-900/60 dark:text-zinc-300 dark:hover:border-zinc-700",
                )}
              >
                <span className="text-[11.5px] font-medium leading-tight">{preset.label}</span>
                <span className="font-mono text-[10px] opacity-65">{preset.code}</span>
              </button>
            )
          })}
        </div>
      </div>

      {/* Name + Model */}
      <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
        <div className="space-y-1">
          <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
            {t("decisions.fieldName")}
          </label>
          <Input
            data-testid="decisions-input-name"
            value={form.name}
            onChange={(e) => onChange({ name: e.target.value })}
            onKeyDown={handleKeyDown}
            {...imeGuard.compositionProps}
            placeholder={t("decisions.fieldNamePlaceholder")}
          />
        </div>
        <div className="space-y-1">
          <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
            {t("decisions.fieldModel")}
          </label>
          <Input
            data-testid="decisions-input-model"
            value={form.model}
            onChange={(e) => onChange({ model: e.target.value })}
            onKeyDown={handleKeyDown}
            {...imeGuard.compositionProps}
            placeholder={activePreset.defaultModel || t("decisions.fieldModelPlaceholder")}
            className="font-mono text-[12px]"
          />
        </div>
      </div>

      {/* Base URL */}
      <div className="space-y-1">
        <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
          {t("decisions.fieldBaseUrl")}
          {activePreset.requiresBaseUrl ? <span className="ml-1 text-rose-500">*</span> : null}
        </label>
        <Input
          data-testid="decisions-input-baseurl"
          value={form.baseUrl}
          onChange={(e) => onChange({ baseUrl: e.target.value })}
          onKeyDown={handleKeyDown}
          {...imeGuard.compositionProps}
          placeholder={activePreset.defaultBaseUrl || t("decisions.fieldBaseUrlPlaceholder")}
          className="font-mono text-[12px]"
        />
        {activePreset.requiresBaseUrl && (
          <p className="text-[11px] text-amber-600 dark:text-amber-400">
            {t("decisions.fieldBaseUrlRequiredHint")}
          </p>
        )}
      </div>

      {/* Write-only API Key + Credential Ref */}
      <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
        <div className="space-y-1">
          <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
            {t("decisions.fieldApiKey")}
          </label>
          <Input
            data-testid="decisions-input-apikey"
            type="password"
            autoComplete="new-password"
            value={form.apiKey}
            onChange={(e) => onChange({ apiKey: e.target.value })}
            onKeyDown={handleKeyDown}
            {...imeGuard.compositionProps}
            placeholder={
              editing?.hasSecret
                ? t("decisions.fieldApiKeyKeepPlaceholder", {
                    masked: editing.apiKeyMasked || "••••",
                  })
                : t("decisions.fieldApiKeyCreatePlaceholder")
            }
          />
        </div>
        <div className="space-y-1">
          <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
            {t("decisions.fieldCredentialRef")}
          </label>
          <Input
            data-testid="decisions-input-credential-ref"
            value={form.credentialRef}
            onChange={(e) => onChange({ credentialRef: e.target.value })}
            onKeyDown={handleKeyDown}
            {...imeGuard.compositionProps}
            placeholder={t("decisions.fieldCredentialRefPlaceholder")}
            className="font-mono text-[12px]"
          />
        </div>
      </div>

      {/* Collapsible Advanced Section */}
      <div className="rounded-xl border border-zinc-200/80 bg-zinc-50/70 dark:border-zinc-800 dark:bg-zinc-900/50">
        <button
          type="button"
          data-testid="decisions-advanced-toggle"
          onClick={onToggleAdvanced}
          className="flex w-full items-center justify-between px-3 py-2 text-[11.5px] font-medium text-zinc-600 hover:text-zinc-900 dark:text-zinc-300 dark:hover:text-zinc-100 cursor-pointer"
        >
          <span>{t("decisions.advancedToggle")}</span>
          {advancedOpen ? (
            <ChevronDown className="h-3.5 w-3.5 text-zinc-400" />
          ) : (
            <ChevronRight className="h-3.5 w-3.5 text-zinc-400" />
          )}
        </button>
        {advancedOpen && (
          <div className="space-y-3 border-t border-zinc-200/70 px-3 py-3 dark:border-zinc-800/80">
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
              <div className="space-y-1">
                <label className="text-[11px] text-zinc-500 dark:text-zinc-400">
                  {t("decisions.fieldProviderId")}
                </label>
                <Input
                  data-testid="decisions-input-provider-id"
                  value={form.providerId}
                  disabled={Boolean(editing)}
                  onChange={(e) => onChange({ providerId: e.target.value })}
                  {...imeGuard.compositionProps}
                  placeholder={t("decisions.fieldProviderIdPlaceholder")}
                  className="font-mono text-[11.5px]"
                />
              </div>
              <div className="space-y-1">
                <label className="text-[11px] text-zinc-500 dark:text-zinc-400">
                  {t("decisions.fieldTimeoutMs")}
                </label>
                <Input
                  type="number"
                  min={1000}
                  max={120000}
                  value={form.requestTimeoutMs}
                  onChange={(e) => onChange({ requestTimeoutMs: e.target.value })}
                  className="font-mono text-[11.5px]"
                />
              </div>
              <div className="space-y-1">
                <label className="text-[11px] text-zinc-500 dark:text-zinc-400">
                  {t("decisions.fieldMaxRetries")}
                </label>
                <Input
                  type="number"
                  min={0}
                  max={5}
                  value={form.maxRetries}
                  onChange={(e) => onChange({ maxRetries: e.target.value })}
                  className="font-mono text-[11.5px]"
                />
              </div>
            </div>
            <div className="flex flex-wrap items-center justify-between gap-3 pt-1 text-[12px]">
              <label className="inline-flex items-center gap-2 text-zinc-700 dark:text-zinc-300">
                <Switch
                  checked={form.enabled}
                  onCheckedChange={(checked) => onChange({ enabled: checked })}
                />
                <span>{t("decisions.fieldEnabled")}</span>
              </label>
              <label className="inline-flex items-center gap-2 text-zinc-700 dark:text-zinc-300">
                <Switch
                  checked={form.setDefault}
                  onCheckedChange={(checked) => onChange({ setDefault: checked })}
                />
                <span>{t("decisions.fieldSetDefault")}</span>
              </label>
            </div>
          </div>
        )}
      </div>

      {validationError && (
        <div
          role="alert"
          className="flex items-center gap-2 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-[11.5px] text-rose-700 dark:border-rose-500/30 dark:bg-rose-500/10 dark:text-rose-300"
        >
          <AlertCircle className="h-3.5 w-3.5 shrink-0" />
          <span>{validationError}</span>
        </div>
      )}

      {probeFeedback && (
        <div
          data-testid="decisions-modal-probe-banner"
          className={cn(
            "flex items-center gap-2 rounded-lg border px-3 py-2 text-[11.5px]",
            probeFeedback.ok
              ? "border-emerald-200 bg-emerald-50 text-emerald-700 dark:border-emerald-500/30 dark:bg-emerald-500/10 dark:text-emerald-300"
              : "border-amber-200 bg-amber-50 text-amber-800 dark:border-amber-500/30 dark:bg-amber-500/10 dark:text-amber-300",
          )}
        >
          {probeFeedback.ok ? (
            <CheckCircle2 className="h-3.5 w-3.5 shrink-0" />
          ) : (
            <AlertCircle className="h-3.5 w-3.5 shrink-0" />
          )}
          <span className="truncate">
            {probeFeedback.ok
              ? t("decisions.probeBannerOk", {
                  model: probeFeedback.model || form.model,
                  ms: probeFeedback.latencyMs,
                })
              : t("decisions.probeBannerFail", {
                  message: probeFeedback.message || `HTTP ${probeFeedback.statusCode}`,
                })}
          </span>
        </div>
      )}
    </div>
  )
}

export function shouldResetProviderModal(wasOpen: boolean, nextOpen: boolean): boolean {
  return nextOpen && !wasOpen
}

export function bindPersistedProviderToForm(
  form: DecisionsProviderFormState,
  saved: DecisionsProviderItem,
): DecisionsProviderFormState {
  return {
    ...form,
    providerId: saved.providerId,
    apiKey: "",
  }
}

export interface DecisionsProviderModalProps {
  open: boolean
  editing: DecisionsProviderItem | null
  isFirstProvider: boolean
  busy: boolean
  onOpenChange: (open: boolean) => void
  onSubmit: (
    payload: DecisionsProviderSaveInput,
    probeAfterSave: boolean,
    opts?: {
      wasDefault?: boolean
      onSaved?: (saved: DecisionsProviderItem) => void
    },
  ) => Promise<DecisionsProbeResult | null>
}

export function DecisionsProviderModal({
  open,
  editing,
  isFirstProvider,
  busy,
  onOpenChange,
  onSubmit,
}: DecisionsProviderModalProps) {
  const { t } = useTranslation()
  const wasOpenRef = useRef(false)
  const [boundEditing, setBoundEditing] = useState<DecisionsProviderItem | null>(editing)
  const [form, setForm] = useState<DecisionsProviderFormState>(() =>
    createInitialProviderForm(editing, isFirstProvider),
  )
  const [advancedOpen, setAdvancedOpen] = useState(false)
  const [validationError, setValidationError] = useState<string | null>(null)
  const [probeFeedback, setProbeFeedback] = useState<DecisionsProbeResult | null>(null)

  useEffect(() => {
    const justOpened = shouldResetProviderModal(wasOpenRef.current, open)
    wasOpenRef.current = open
    if (!justOpened) return
    setBoundEditing(editing)
    setForm(createInitialProviderForm(editing, isFirstProvider))
    setAdvancedOpen(false)
    setValidationError(null)
    setProbeFeedback(null)
  }, [open, editing, isFirstProvider])

  const handleSelectVendor = (nextVendor: DecisionsVendor) => {
    const prevPreset = getDecisionsVendorPreset(form.vendor)
    const nextPreset = getDecisionsVendorPreset(nextVendor)
    const shouldAutofillModel = !form.model.trim() || form.model.trim() === prevPreset.defaultModel
    const shouldAutofillBase =
      !form.baseUrl.trim() || form.baseUrl.trim() === prevPreset.defaultBaseUrl
    setForm((prev) => ({
      ...prev,
      vendor: nextVendor,
      model: shouldAutofillModel ? nextPreset.defaultModel : prev.model,
      baseUrl: shouldAutofillBase ? nextPreset.defaultBaseUrl : prev.baseUrl,
    }))
    setValidationError(null)
  }

  const handleSubmit = async (probeAfterSave: boolean) => {
    const preset = getDecisionsVendorPreset(form.vendor)
    if (!form.model.trim()) {
      setValidationError(t("decisions.validationModelRequired"))
      return
    }
    if (preset.requiresBaseUrl && !form.baseUrl.trim()) {
      setValidationError(t("decisions.validationBaseUrlRequired"))
      return
    }
    setValidationError(null)
    setProbeFeedback(null)
    const payload = buildProviderSavePayload(form, boundEditing)
    try {
      const probe = await onSubmit(payload, probeAfterSave, {
        wasDefault: Boolean(boundEditing?.isDefault),
        onSaved: (savedProvider) => {
          setBoundEditing(savedProvider)
          setForm((prev) => bindPersistedProviderToForm(prev, savedProvider))
        },
      })
      if (!probeAfterSave || !probe || probe.ok) {
        onOpenChange(false)
      } else {
        setProbeFeedback(probe)
      }
    } catch (err) {
      setValidationError(err instanceof Error ? err.message : String(err))
    }
  }

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-lg" data-testid="decisions-provider-modal">
        <DialogHeader>
          <DialogTitle>
            {boundEditing ? t("decisions.modalEditTitle") : t("decisions.modalCreateTitle")}
          </DialogTitle>
          <DialogDescription>{t("decisions.modalDesc")}</DialogDescription>
        </DialogHeader>

        <DecisionsProviderFormBody
          form={form}
          editing={boundEditing}
          advancedOpen={advancedOpen}
          validationError={validationError}
          probeFeedback={probeFeedback}
          onChange={(patch) => {
            setForm((prev) => ({ ...prev, ...patch }))
            setValidationError(null)
          }}
          onSelectVendor={handleSelectVendor}
          onToggleAdvanced={() => setAdvancedOpen((v) => !v)}
          onEnterSubmit={() => void handleSubmit(false)}
        />

        <DialogFooter className="gap-2">
          <Button variant="ghost" size="sm" disabled={busy} onClick={() => onOpenChange(false)}>
            {t("common.cancel")}
          </Button>
          <Button
            variant="outline"
            size="sm"
            data-testid="decisions-modal-save-probe"
            disabled={busy}
            onClick={() => void handleSubmit(true)}
          >
            {busy ? (
              <Loader2 className="h-3.5 w-3.5 animate-spin" />
            ) : (
              <Activity className="h-3.5 w-3.5" />
            )}
            <span>{t("decisions.saveAndProbe")}</span>
          </Button>
          <Button
            variant="primary"
            size="sm"
            data-testid="decisions-modal-save"
            disabled={busy}
            onClick={() => void handleSubmit(false)}
          >
            {busy ? t("decisions.saving") : t("common.save")}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

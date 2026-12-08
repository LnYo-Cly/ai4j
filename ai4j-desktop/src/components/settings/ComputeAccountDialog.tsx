import { Lock } from "lucide-react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { PoolRuntimeUpsertInput } from "@/api/computePoolClient"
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
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import type { RuntimeInstanceItem } from "@/runtimeTypes"

const KNOWN_PROVIDERS = ["openai", "anthropic", "deepseek", "zhipu", "gemini", "ollama"] as const
const SDK_PROTOCOL_OPTIONS = [
  { value: "chat", label: "chat (Chat Completions)" },
  { value: "responses", label: "responses (Responses API)" },
  { value: "messages", label: "messages (Anthropic)" },
  { value: "gemini", label: "gemini (Gemini Native)" },
] as const

export function normalizeSdkProtocol(raw?: string | null): string {
  const norm = (raw || "").trim().toLowerCase()
  if (!norm || norm === "chat_completions" || norm === "chat-completions" || norm === "openai_chat") {
    return "chat"
  }
  if (norm === "anthropic") return "messages"
  return SDK_PROTOCOL_OPTIONS.some((o) => o.value === norm) ? norm : "chat"
}

export interface ComputeAccountDialogProps {
  open: boolean
  initialItem: RuntimeInstanceItem | null
  saving: boolean
  onOpenChange: (open: boolean) => void
  onSubmit: (payload: PoolRuntimeUpsertInput, isEdit: boolean) => Promise<void>
}

export function ComputeAccountDialog({
  open,
  initialItem,
  saving,
  onOpenChange,
  onSubmit,
}: ComputeAccountDialogProps) {
  const { t } = useTranslation()
  const isEdit = Boolean(initialItem)

  const [runtimeType, setRuntimeType] = useState<"ai4j-sdk" | "acp" | "a2a">("ai4j-sdk")
  const [name, setName] = useState("")
  const [poolGroup, setPoolGroup] = useState("default")
  const [maxConcurrent, setMaxConcurrent] = useState("2")
  const [weight, setWeight] = useState("100")
  const [tier, setTier] = useState("5")
  const [enabled, setEnabled] = useState(true)

  const [providerSelect, setProviderSelect] = useState<string>("openai")
  const [customProvider, setCustomProvider] = useState("")
  const [protocol, setProtocol] = useState<string>("chat")
  const [baseUrl, setBaseUrl] = useState("")
  const [model, setModel] = useState("")

  const [command, setCommand] = useState("")
  const [argsText, setArgsText] = useState("")
  const [isolationMode, setIsolationMode] = useState<"isolated" | "shared">("isolated")
  const [permissionMode, setPermissionMode] = useState<"safe" | "auto" | "read-only">("safe")
  const [mcpPolicy, setMcpPolicy] = useState<"inherit" | "none">("inherit")

  const [apiKey, setApiKey] = useState("")
  const [token, setToken] = useState("")
  const [validationError, setValidationError] = useState<string | null>(null)

  const clearSecrets = () => {
    setApiKey("")
    setToken("")
  }

  useEffect(() => {
    if (!open) {
      clearSecrets()
      setValidationError(null)
      return
    }
    const rt = initialItem?.runtimeType
    setRuntimeType(rt === "acp" || rt === "a2a" ? rt : "ai4j-sdk")
    setName(initialItem?.name ?? "")
    setPoolGroup(initialItem?.poolGroup?.trim() || "default")
    setMaxConcurrent(String(initialItem?.maxConcurrent ?? 2))
    setWeight(String(initialItem?.weight ?? 100))
    setTier(String(initialItem?.tier ?? 5))
    setEnabled(initialItem?.enabled !== false)

    const rawProvider = (initialItem?.providerId || "openai").trim()
    const isKnown = (KNOWN_PROVIDERS as readonly string[]).includes(rawProvider)
    setProviderSelect(isKnown ? rawProvider : "custom")
    setCustomProvider(isKnown ? "" : rawProvider)
    setProtocol(normalizeSdkProtocol(initialItem?.protocol))
    setBaseUrl(initialItem?.baseUrl ?? "")
    setModel(initialItem?.model ?? "")

    setCommand(initialItem?.command ?? "")
    setArgsText(Array.isArray(initialItem?.args) ? initialItem.args.join(" ") : "")
    setIsolationMode(initialItem?.isolationMode === "shared" ? "shared" : "isolated")
    const perm = initialItem?.permissionMode
    setPermissionMode(perm === "auto" || perm === "read-only" ? perm : "safe")
    setMcpPolicy(initialItem?.mcpPolicy === "none" ? "none" : "inherit")

    clearSecrets()
    setValidationError(null)
  }, [open, initialItem])

  const handleClose = (nextOpen: boolean) => {
    if (!nextOpen) clearSecrets()
    onOpenChange(nextOpen)
  }

  const handleSave = async () => {
    const trimmedName = name.trim()
    if (!trimmedName) {
      setValidationError(t("computePool.validationNameRequired"))
      return
    }
    setValidationError(null)
    const parsedMax = Math.max(1, Math.min(64, Number.parseInt(maxConcurrent, 10) || 1))
    const parsedWeight = Math.max(1, Math.min(1000, Number.parseInt(weight, 10) || 1))
    const parsedTier = Math.max(1, Math.min(9, Number.parseInt(tier, 10) || 5))

    const payload: PoolRuntimeUpsertInput = {
      ...(initialItem?.id ? { id: initialItem.id } : {}),
      name: trimmedName,
      runtimeType,
      poolGroup: poolGroup.trim() || "default",
      maxConcurrent: parsedMax,
      weight: parsedWeight,
      tier: parsedTier,
      enabled,
    }

    if (runtimeType === "ai4j-sdk") {
      const effectiveProvider =
        providerSelect === "custom" ? customProvider.trim() : providerSelect
      if (effectiveProvider) payload.providerId = effectiveProvider
      if (protocol) payload.protocol = protocol
      if (baseUrl.trim()) payload.baseUrl = baseUrl.trim()
      if (model.trim()) payload.model = model.trim()
      if (apiKey.trim()) payload.apiKey = apiKey.trim()
    } else if (runtimeType === "acp") {
      if (command.trim()) payload.command = command.trim()
      const parsedArgs = argsText
        .trim()
        .split(/\s+/)
        .filter(Boolean)
      payload.args = parsedArgs
      payload.isolationMode = isolationMode
      payload.permissionMode = permissionMode
      payload.mcpPolicy = mcpPolicy
      if (apiKey.trim()) payload.apiKey = apiKey.trim()
    } else if (runtimeType === "a2a") {
      if (baseUrl.trim()) payload.baseUrl = baseUrl.trim()
      if (token.trim()) payload.token = token.trim()
    }

    try {
      await onSubmit(payload, isEdit)
    } finally {
      clearSecrets()
    }
  }

  const fieldLabelCls = "mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-secondary)]"
  const tierNum = Math.max(1, Math.min(9, Number.parseInt(tier, 10) || 5))
  const tierGroupLabel =
    tierNum <= 3
      ? t("computePool.tierFast")
      : tierNum <= 6
        ? t("computePool.tierBalanced")
        : t("computePool.tierFlagship")

  return (
    <Dialog open={open} onOpenChange={handleClose}>
      <DialogContent
        data-testid="compute-account-dialog"
        className="max-h-[88vh] max-w-xl overflow-y-auto"
      >
        <DialogHeader>
          <DialogTitle>
            {isEdit ? t("computePool.dialogEditTitle") : t("computePool.dialogAddTitle")}
          </DialogTitle>
          <DialogDescription>{t("computePool.dialogDesc")}</DialogDescription>
        </DialogHeader>

        <div className="mt-4 space-y-3.5">
          <div>
            <span className={fieldLabelCls}>{t("computePool.fieldRuntimeType")}</span>
            <SegmentedControl<"ai4j-sdk" | "acp" | "a2a">
              fullWidth
              size="sm"
              disabled={isEdit}
              value={runtimeType}
              onValueChange={setRuntimeType}
              options={[
                { value: "ai4j-sdk", label: t("computePool.typeSdk") },
                { value: "acp", label: t("computePool.typeAcp") },
                { value: "a2a", label: t("computePool.typeA2a") },
              ]}
            />
          </div>

          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <div>
              <label className={fieldLabelCls}>{t("computePool.fieldName")}</label>
              <Input
                data-testid="compute-form-name"
                value={name}
                onChange={(e) => setName(e.target.value)}
                placeholder={t("computePool.fieldNamePlaceholder")}
              />
            </div>
            <div>
              <label className={fieldLabelCls}>{t("computePool.fieldPoolGroup")}</label>
              <Input
                data-testid="compute-form-pool"
                value={poolGroup}
                onChange={(e) => setPoolGroup(e.target.value)}
                placeholder={t("computePool.fieldPoolGroupPlaceholder")}
              />
            </div>
          </div>

          <div className="grid grid-cols-3 gap-3">
            <div>
              <label className={fieldLabelCls}>{t("computePool.fieldMaxConcurrent")}</label>
              <Input
                type="number"
                min={1}
                max={64}
                value={maxConcurrent}
                onChange={(e) => setMaxConcurrent(e.target.value)}
              />
            </div>
            <div>
              <label className={fieldLabelCls}>{t("computePool.fieldWeight")}</label>
              <Input
                type="number"
                min={1}
                max={1000}
                value={weight}
                onChange={(e) => setWeight(e.target.value)}
              />
            </div>
            <div>
              <label className={fieldLabelCls}>
                {t("computePool.fieldTier")} · {tierGroupLabel}
              </label>
              <Input
                type="number"
                min={1}
                max={9}
                value={tier}
                onChange={(e) => setTier(e.target.value)}
              />
            </div>
          </div>

          {runtimeType === "ai4j-sdk" && (
            <div className="space-y-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <div>
                  <span className={fieldLabelCls}>{t("computePool.fieldProvider")}</span>
                  <SelectMenu
                    className="w-full"
                    value={providerSelect}
                    onValueChange={setProviderSelect}
                    options={[
                      ...KNOWN_PROVIDERS.map((p) => ({ value: p, label: p })),
                      { value: "custom", label: t("computePool.providerCustom") },
                    ]}
                  />
                </div>
                <div>
                  <span className={fieldLabelCls}>{t("computePool.fieldProtocol")}</span>
                  <SelectMenu
                    className="w-full"
                    value={protocol}
                    onValueChange={setProtocol}
                    options={SDK_PROTOCOL_OPTIONS.map((p) => ({ value: p.value, label: p.label }))}
                  />
                </div>
              </div>
              {providerSelect === "custom" && (
                <div>
                  <label className={fieldLabelCls}>{t("computePool.providerCustom")}</label>
                  <Input
                    value={customProvider}
                    onChange={(e) => setCustomProvider(e.target.value)}
                    placeholder="openrouter / vllm / siliconflow"
                  />
                </div>
              )}
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <div>
                  <label className={fieldLabelCls}>{t("computePool.fieldBaseUrl")}</label>
                  <Input
                    value={baseUrl}
                    onChange={(e) => setBaseUrl(e.target.value)}
                    placeholder={t("computePool.fieldBaseUrlPlaceholder")}
                  />
                </div>
                <div>
                  <label className={fieldLabelCls}>{t("computePool.fieldModel")}</label>
                  <Input
                    data-testid="compute-form-model"
                    value={model}
                    onChange={(e) => setModel(e.target.value)}
                    placeholder={t("computePool.fieldModelPlaceholder")}
                  />
                </div>
              </div>
              <div>
                <label className={fieldLabelCls}>
                  <span className="inline-flex items-center gap-1">
                    <Lock className="h-3 w-3 text-emerald-500" />
                    <span>{t("computePool.fieldApiKey")}</span>
                  </span>
                </label>
                <Input
                  type="password"
                  autoComplete="new-password"
                  data-testid="compute-form-apikey"
                  value={apiKey}
                  onChange={(e) => setApiKey(e.target.value)}
                  placeholder={
                    isEdit
                      ? t("computePool.fieldApiKeyPlaceholder")
                      : t("computePool.fieldApiKeyNewPlaceholder")
                  }
                />
              </div>
            </div>
          )}

          {runtimeType === "acp" && (
            <div className="space-y-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <div>
                  <label className={fieldLabelCls}>{t("computePool.fieldCommand")}</label>
                  <Input
                    value={command}
                    onChange={(e) => setCommand(e.target.value)}
                    placeholder={t("computePool.fieldCommandPlaceholder")}
                  />
                </div>
                <div>
                  <label className={fieldLabelCls}>{t("computePool.fieldArgs")}</label>
                  <Input
                    value={argsText}
                    onChange={(e) => setArgsText(e.target.value)}
                    placeholder={t("computePool.fieldArgsPlaceholder")}
                  />
                </div>
              </div>
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <div>
                  <span className={fieldLabelCls}>{t("computePool.fieldIsolationMode")}</span>
                  <SegmentedControl<"isolated" | "shared">
                    fullWidth
                    size="sm"
                    value={isolationMode}
                    onValueChange={setIsolationMode}
                    options={[
                      { value: "isolated", label: t("computePool.isolationIsolated") },
                      { value: "shared", label: t("computePool.isolationShared") },
                    ]}
                  />
                </div>
                <div>
                  <span className={fieldLabelCls}>{t("computePool.fieldMcpPolicy")}</span>
                  <SegmentedControl<"inherit" | "none">
                    fullWidth
                    size="sm"
                    value={mcpPolicy}
                    onValueChange={setMcpPolicy}
                    options={[
                      { value: "inherit", label: t("computePool.mcpInherit") },
                      { value: "none", label: t("computePool.mcpNone") },
                    ]}
                  />
                </div>
              </div>
              <div>
                <span className={fieldLabelCls}>{t("computePool.fieldPermissionMode")}</span>
                <SegmentedControl<"safe" | "auto" | "read-only">
                  fullWidth
                  size="sm"
                  value={permissionMode}
                  onValueChange={setPermissionMode}
                  options={[
                    { value: "safe", label: t("computePool.permSafe") },
                    { value: "auto", label: t("computePool.permAuto") },
                    { value: "read-only", label: t("computePool.permReadOnly") },
                  ]}
                />
              </div>
              <div>
                <label className={fieldLabelCls}>
                  <span className="inline-flex items-center gap-1">
                    <Lock className="h-3 w-3 text-emerald-500" />
                    <span>{t("computePool.fieldApiKey")}</span>
                  </span>
                </label>
                <Input
                  type="password"
                  autoComplete="new-password"
                  data-testid="compute-form-apikey"
                  value={apiKey}
                  onChange={(e) => setApiKey(e.target.value)}
                  placeholder={
                    isEdit
                      ? t("computePool.fieldApiKeyPlaceholder")
                      : t("computePool.fieldApiKeyNewPlaceholder")
                  }
                />
              </div>
            </div>
          )}

          {runtimeType === "a2a" && (
            <div className="space-y-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
              <div>
                <label className={fieldLabelCls}>{t("computePool.fieldBaseUrl")}</label>
                <Input
                  value={baseUrl}
                  onChange={(e) => setBaseUrl(e.target.value)}
                  placeholder={t("computePool.fieldBaseUrlPlaceholder")}
                />
              </div>
              <div>
                <label className={fieldLabelCls}>
                  <span className="inline-flex items-center gap-1">
                    <Lock className="h-3 w-3 text-emerald-500" />
                    <span>{t("computePool.fieldToken")}</span>
                  </span>
                </label>
                <Input
                  type="password"
                  autoComplete="new-password"
                  data-testid="compute-form-apikey"
                  value={token}
                  onChange={(e) => setToken(e.target.value)}
                  placeholder={t("computePool.fieldTokenPlaceholder")}
                />
              </div>
            </div>
          )}

          <div className="flex items-center justify-between rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2">
            <div>
              <div className="text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">
                {t("computePool.fieldEnabled")}
              </div>
              <div className="text-[11px] text-[var(--ai4j-text-muted)]">
                {t("computePool.fieldTierHint")}
              </div>
            </div>
            <Switch checked={enabled} onCheckedChange={setEnabled} />
          </div>

          {validationError && (
            <div className="rounded-lg border border-rose-500/30 bg-rose-500/10 px-3 py-2 text-[12px] text-rose-600 dark:text-rose-300">
              {validationError}
            </div>
          )}
        </div>

        <DialogFooter>
          <Button variant="outline" size="sm" onClick={() => handleClose(false)} disabled={saving}>
            {t("computePool.cancel")}
          </Button>
          <Button variant="primary" size="sm" data-testid="compute-form-save" onClick={() => void handleSave()} disabled={saving}>
            {saving ? t("computePool.saving") : t("computePool.save")}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

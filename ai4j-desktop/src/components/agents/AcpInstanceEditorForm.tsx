import { ChevronDown, ChevronRight, Plus, X } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Switch } from "@/components/ui/switch"
import { getEnabledInstanceModels, resolveInstanceIsolationMode, suggestInstanceName, type AgentPlatformGroup } from "@/lib/acpCatalogModel"
import type { RuntimeInstanceItem } from "@/runtimeTypes"

export interface AcpInstanceFormValues {
  id?: string
  name: string
  command: string
  args: string
  isolationMode: "shared" | "isolated"
  authMode: "subscription" | "api-key"
  apiKey: string
  baseUrl: string
  envVars: Record<string, string>
  clearRelayCredentials?: boolean
  models: string[]
  permissionMode: "safe" | "auto" | "read-only"
  maxConcurrent: number
  enabled: boolean
}

interface AcpInstanceEditorFormProps {
  platform: AgentPlatformGroup | null
  editing?: RuntimeInstanceItem | null
  initialIsolationMode?: "shared" | "isolated"
  busy?: boolean
  onCancel: () => void
  onSubmit: (values: AcpInstanceFormValues) => Promise<void>
}

export function AcpInstanceEditorForm({ platform, editing, initialIsolationMode, busy = false, onCancel, onSubmit }: AcpInstanceEditorFormProps) {
  const { t } = useTranslation()
  const isCustom = !platform || platform.isCustom
  const defaultIsolation: "shared" | "isolated" = editing
    ? resolveInstanceIsolationMode(editing)
    : (initialIsolationMode ?? "shared")

  const [name, setName] = useState(() => {
    if (editing?.name) return editing.name
    if (!platform) return ""
    return suggestInstanceName(platform)
  })
  const [command, setCommand] = useState(() => editing?.command || platform?.defaultCommand || "")
  const [args, setArgs] = useState(() => (editing?.args ?? platform?.defaultArgs ?? []).join(" "))
  const [isolationMode, setIsolationMode] = useState<"shared" | "isolated">(defaultIsolation)
  const [apiKey, setApiKey] = useState("")
  const [baseUrl, setBaseUrl] = useState(() => editing?.baseUrl || "")
  const [envPairs, setEnvPairs] = useState<Array<{ key: string; value: string }>>([])
  const [envKeyDraft, setEnvKeyDraft] = useState("")
  const [envValueDraft, setEnvValueDraft] = useState("")
  const [models, setModels] = useState<string[]>(() => (editing ? getEnabledInstanceModels(editing) : []))
  const [modelDraft, setModelDraft] = useState("")
  const [permissionMode, setPermissionMode] = useState<"safe" | "auto" | "read-only">(() => {
    const p = (editing?.permissionMode || "safe").toLowerCase()
    return p === "auto" ? "auto" : p === "read-only" ? "read-only" : "safe"
  })
  const [maxConcurrent, setMaxConcurrent] = useState(() => String(editing?.maxConcurrent ?? 2))
  const [enabled, setEnabled] = useState(() => (editing ? editing.enabled !== false : true))
  const [advancedOpen, setAdvancedOpen] = useState(() => Boolean(!isCustom && platform && !platform.installed))

  const pushModel = () => {
    const clean = modelDraft.trim()
    if (!clean) return
    if (!models.some((m) => m.toLowerCase() === clean.toLowerCase())) {
      setModels((prev) => [...prev, clean])
    }
    setModelDraft("")
  }

  const pushEnvPair = () => {
    const k = envKeyDraft.trim()
    const v = envValueDraft.trim()
    if (!k || !v) return
    setEnvPairs((prev) => {
      const rest = prev.filter((item) => item.key !== k)
      return [...rest, { key: k, value: v }]
    })
    setEnvKeyDraft("")
    setEnvValueDraft("")
  }

  const relayNeedsEndpoint = !isCustom && !editing && isolationMode === "isolated" && !apiKey.trim() && !baseUrl.trim()
  const canSave = Boolean(name.trim() && command.trim()) && !relayNeedsEndpoint

  const handleSave = async () => {
    if (!canSave) return
    const finalModels = [...models]
    const pendingModel = modelDraft.trim()
    if (pendingModel && !finalModels.some((m) => m.toLowerCase() === pendingModel.toLowerCase())) {
      finalModels.push(pendingModel)
    }
    const finalEnv: Record<string, string> = {}
    for (const pair of envPairs) {
      if (pair.key && pair.value) finalEnv[pair.key] = pair.value
    }
    const pendingKey = envKeyDraft.trim()
    const pendingVal = envValueDraft.trim()
    if (pendingKey && pendingVal) {
      finalEnv[pendingKey] = pendingVal
    }
    const parsedConc = Math.max(1, Math.min(64, Number.parseInt(maxConcurrent, 10) || 2))
    await onSubmit({
      id: editing?.id,
      name: name.trim(),
      command: command.trim(),
      args: args.trim(),
      isolationMode,
      authMode: isolationMode === "isolated" && (!isCustom || Object.keys(finalEnv).length > 0) ? "api-key" : "subscription",
      apiKey: isolationMode === "isolated" ? apiKey.trim() : "",
      baseUrl: isolationMode === "isolated" ? baseUrl.trim() : "",
      envVars: isolationMode === "isolated" ? finalEnv : {},
      clearRelayCredentials: Boolean(editing && defaultIsolation === "isolated" && isolationMode === "shared"),
      models: finalModels,
      permissionMode,
      maxConcurrent: parsedConc,
      enabled,
    })
  }

  const commandFields = (
    <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
      <div className="space-y-1">
        <label className="text-xs font-medium text-[var(--ai4j-text-muted)]">
          {t("agentsView.commandLabel")}
          {isCustom && <span className="ml-0.5 text-[var(--ai4j-danger)]">*</span>}
        </label>
        <Input
          data-testid="acp-instance-command-input"
          value={command}
          onChange={(e) => setCommand(e.target.value)}
          placeholder={t("agentsView.commandPlaceholder")}
          className="h-8 font-mono text-xs"
        />
      </div>
      <div className="space-y-1">
        <label className="text-xs font-medium text-[var(--ai4j-text-muted)]">{t("agentsView.argsLabel")}</label>
        <Input
          data-testid="acp-instance-args-input"
          value={args}
          onChange={(e) => setArgs(e.target.value)}
          placeholder={t("agentsView.argsPlaceholder")}
          className="h-8 font-mono text-xs"
        />
      </div>
    </div>
  )

  return (
    <div data-testid="acp-instance-editor-form" className="flex flex-col">
      <div className="max-h-[62vh] space-y-4 overflow-y-auto px-5 py-4">
        <div className="space-y-1">
          <label className="text-xs font-medium text-[var(--ai4j-text-muted)]">
            {t(isCustom ? "agentsView.customNameLabel" : "agentsView.instanceNameLabel")}
            <span className="ml-0.5 text-[var(--ai4j-danger)]">*</span>
          </label>
          <Input
            data-testid="acp-instance-name-input"
            value={name}
            onChange={(e) => setName(e.target.value)}
            placeholder={t(isCustom ? "agentsView.customNamePlaceholder" : "agentsView.instanceNamePlaceholder")}
            className="h-8 text-xs"
          />
        </div>

        {isCustom && commandFields}

        <div className="flex flex-wrap items-center justify-between gap-2">
          <SegmentedControl<"shared" | "isolated">
            size="sm"
            value={isolationMode}
            onValueChange={setIsolationMode}
            options={[
              { value: "shared", label: t(isCustom ? "agentsView.envInherit" : "agentsView.authModeLocal") },
              { value: "isolated", label: t(isCustom ? "agentsView.envIsolated" : "agentsView.authModeRelay") },
            ]}
          />
          <label className="inline-flex cursor-pointer items-center gap-2 text-xs text-[var(--ai4j-text-secondary)]">
            <span>{t("agentsView.workerRole")}</span>
            <Switch data-testid="acp-instance-worker-switch" checked={enabled} onCheckedChange={setEnabled} />
          </label>
        </div>

        {isolationMode === "isolated" && (
          isCustom ? (
            <div className="space-y-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
              <label className="text-xs font-medium text-[var(--ai4j-text-muted)]">{t("agentsView.envVarsLabel")}</label>
              <div className="flex flex-wrap gap-1.5">
                <Input
                  data-testid="acp-instance-env-key-input"
                  value={envKeyDraft}
                  onChange={(e) => setEnvKeyDraft(e.target.value)}
                  placeholder={t("agentsView.envKeyPlaceholder")}
                  className="h-8 min-w-[150px] flex-1 font-mono text-xs"
                />
                <Input
                  type="password"
                  autoComplete="new-password"
                  data-testid="acp-instance-env-value-input"
                  value={envValueDraft}
                  onChange={(e) => setEnvValueDraft(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter") {
                      e.preventDefault()
                      pushEnvPair()
                    }
                  }}
                  placeholder={t("agentsView.envValuePlaceholder")}
                  className="h-8 min-w-[120px] flex-1 font-mono text-xs"
                />
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  data-testid="acp-instance-add-env-btn"
                  disabled={!envKeyDraft.trim() || !envValueDraft.trim()}
                  onClick={pushEnvPair}
                >
                  <Plus className="h-3.5 w-3.5" />
                  <span>{t("agentsView.addEnvVar")}</span>
                </Button>
              </div>
              {envPairs.length > 0 && (
                <div className="flex flex-wrap gap-1.5 pt-0.5">
                  {envPairs.map((item) => (
                    <span key={item.key} className="inline-flex items-center gap-1 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2 py-0.5 font-mono text-xs text-[var(--ai4j-text-primary)]">
                      <span>{item.key}=••••</span>
                      <button
                        type="button"
                        aria-label={`remove ${item.key}`}
                        onClick={() => setEnvPairs((prev) => prev.filter((p) => p.key !== item.key))}
                        className="cursor-pointer rounded p-0.5 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)]"
                      >
                        <X className="h-3 w-3" />
                      </button>
                    </span>
                  ))}
                </div>
              )}
            </div>
          ) : (
            <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
              <Input
                type="password"
                autoComplete="new-password"
                data-testid="acp-instance-apikey-input"
                value={apiKey}
                onChange={(e) => setApiKey(e.target.value)}
                placeholder={t("agentsView.apiKeyLabel")}
                className="h-8 font-mono text-xs"
              />
              <Input
                data-testid="acp-instance-baseurl-input"
                value={baseUrl}
                onChange={(e) => setBaseUrl(e.target.value)}
                placeholder={t("agentsView.baseUrlLabel")}
                className="h-8 font-mono text-xs"
              />
            </div>
          )
        )}

        <div className="space-y-1.5">
          <label className="text-xs font-medium text-[var(--ai4j-text-muted)]">{t("agentsView.modelsLabel")}</label>
          <div className="flex gap-1.5">
            <Input
              data-testid="acp-instance-model-input"
              value={modelDraft}
              onChange={(e) => setModelDraft(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") {
                  e.preventDefault()
                  pushModel()
                }
              }}
              placeholder={t("agentsView.modelPlaceholder")}
              className="h-8 flex-1 font-mono text-xs"
            />
            <Button type="button" size="sm" variant="outline" data-testid="acp-instance-add-model-btn" disabled={!modelDraft.trim()} onClick={pushModel}>
              <Plus className="h-3.5 w-3.5" />
              <span>{t("agentsView.addModel")}</span>
            </Button>
          </div>
          {models.length > 0 && (
            <div data-testid="acp-instance-models-list" className="flex flex-wrap gap-1.5 pt-0.5">
              {models.map((m) => (
                <span key={m} className="inline-flex items-center gap-1 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 font-mono text-xs text-[var(--ai4j-text-primary)]">
                  <span>{m}</span>
                  <button
                    type="button"
                    aria-label={`remove ${m}`}
                    onClick={() => setModels((prev) => prev.filter((item) => item !== m))}
                    className="cursor-pointer rounded p-0.5 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)]"
                  >
                    <X className="h-3 w-3" />
                  </button>
                </span>
              ))}
            </div>
          )}
        </div>

        <div className="border-t border-[var(--ai4j-border-subtle)] pt-3">
          <button
            type="button"
            data-testid="acp-instance-advanced-toggle"
            onClick={() => setAdvancedOpen((prev) => !prev)}
            className="flex w-full cursor-pointer items-center justify-between text-xs font-medium text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]"
          >
            <span>{t(isCustom ? "agentsView.permissionsToggle" : "agentsView.advancedToggle")}</span>
            {advancedOpen ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
          </button>

          {advancedOpen && (
            <div className="mt-3 space-y-3">
              {!isCustom && commandFields}
              <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
                <div className="space-y-1 sm:col-span-2">
                  <label className="text-xs text-[var(--ai4j-text-dim)]">{t("agentsView.permissionLabel")}</label>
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
                <div className="space-y-1">
                  <label className="text-xs text-[var(--ai4j-text-dim)]">{t("agentsView.concurrencyLabel")}</label>
                  <Input type="number" min={1} max={64} value={maxConcurrent} onChange={(e) => setMaxConcurrent(e.target.value)} className="h-8 font-mono text-xs" />
                </div>
              </div>
            </div>
          )}
        </div>
      </div>

      <div className="flex items-center justify-between gap-3 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/60 px-5 py-3">
        <span className="text-xs text-[var(--ai4j-text-dim)]">
          {!canSave ? t(relayNeedsEndpoint ? "agentsView.relayRequiredHint" : "agentsView.requiredFieldsHint") : ""}
        </span>
        <div className="flex items-center gap-2">
          <Button type="button" size="sm" variant="ghost" onClick={onCancel}>{t("agentsView.cancel")}</Button>
          <Button
            type="button"
            size="sm"
            variant="primary"
            data-testid="acp-instance-save-btn"
            disabled={busy || !canSave}
            onClick={() => void handleSave()}
          >
            {t("agentsView.saveInstance")}
          </Button>
        </div>
      </div>
    </div>
  )
}

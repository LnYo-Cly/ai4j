import { Activity, Check, ChevronRight, Globe, RefreshCw, SlidersHorizontal, Trash2 } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { createPoolRuntime, discoverPoolRuntimeModels, removePoolRuntime, testPoolRuntimeConnectivity, updatePoolRuntime } from "@/api/computePoolClient"
import { AgentCliIcon } from "@/components/control-plane/AgentCliIcon"
import { SETTINGS_MODELS_ID } from "@/components/settings/settingsIds"
import { useSettingsNavigate } from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { Tip } from "@/components/ui/tooltip"
import { buildAgentCatalog, getEnabledInstanceModels, isIsolatedAccount, type AgentPlatformGroup } from "@/lib/acpCatalogModel"
import { cn } from "@/lib/utils"
import type { AcpPresetItem, DetectedCliInstallation, RuntimeInstanceItem } from "@/runtimeTypes"
import type { ProviderConfigSnapshot, SessionSnapshot } from "@/types"
import { AcpAgentDetailDrawer } from "./AcpAgentDetailDrawer"
import type { AcpInstanceFormValues } from "./AcpInstanceEditorForm"
import { AgentSchedulingSection } from "./AgentSchedulingSection"

export interface AcpAgentCatalogViewProps {
  client: DesktopDaemonClient
  connected?: boolean
  config?: ProviderConfigSnapshot | null
  presets?: AcpPresetItem[]
  detectedInstallations?: DetectedCliInstallation[]
  runtimes?: RuntimeInstanceItem[]
  activeRuntimeId?: string | null
  activeRuntimeModel?: string | null
  activeBuiltinModel?: string | null
  showScheduling?: boolean
  onSessionSnapshot?: (snap: SessionSnapshot) => void
  onChanged?: () => Promise<void> | void
  onOpenModels?: () => void
  onToast?: (msg: string) => void
  className?: string
}

const CARD_CLS = "overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] divide-y divide-[var(--ai4j-border-subtle)]"
const ROW_CLS = "flex w-full cursor-pointer items-center justify-between gap-3 px-4 py-3 text-left transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
const SECTION_TITLE_CLS = "px-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]"

export function AcpAgentCatalogView({
  client,
  connected = true,
  config = null,
  presets: externalPresets,
  detectedInstallations: externalDetected,
  runtimes: externalRuntimes,
  activeRuntimeId = "sdk-default",
  activeRuntimeModel = null,
  activeBuiltinModel = null,
  showScheduling = true,
  onSessionSnapshot,
  onChanged,
  onOpenModels,
  onToast,
  className,
}: AcpAgentCatalogViewProps) {
  const { t } = useTranslation()
  const settingsNavigate = useSettingsNavigate()
  const handleOpenModels = onOpenModels ?? (settingsNavigate ? () => settingsNavigate(SETTINGS_MODELS_ID) : undefined)
  const [localPresets, setLocalPresets] = useState<AcpPresetItem[]>(externalPresets ?? [])
  const [localDetected, setLocalDetected] = useState<DetectedCliInstallation[]>(externalDetected ?? [])
  const [localRuntimes, setLocalRuntimes] = useState<RuntimeInstanceItem[]>(externalRuntimes ?? [])
  const [scanning, setScanning] = useState(false)
  const [busyKey, setBusyKey] = useState<string | null>(null)
  const [drawer, setDrawer] = useState<{ open: boolean; platformId: string | null; custom: boolean }>({ open: false, platformId: null, custom: false })

  useEffect(() => { if (externalPresets) setLocalPresets(externalPresets) }, [externalPresets])
  useEffect(() => { if (externalDetected) setLocalDetected(externalDetected) }, [externalDetected])
  useEffect(() => { if (externalRuntimes) setLocalRuntimes(externalRuntimes) }, [externalRuntimes])

  const loadRuntimes = useCallback(async (forceRefresh = false) => {
    if (!connected) return
    if (forceRefresh) setScanning(true)
    try {
      const res = await client.listRuntimeInstances(forceRefresh)
      setLocalPresets(res.acpPresets ?? [])
      setLocalDetected(res.detectedInstallations ?? [])
      setLocalRuntimes(res.runtimes ?? [])
      if (forceRefresh) await onChanged?.()
    } catch (err) {
      if (forceRefresh) onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      if (forceRefresh) setScanning(false)
    }
  }, [client, connected, onChanged, onToast])

  useEffect(() => {
    if (connected && (!externalPresets || externalPresets.length === 0)) {
      void loadRuntimes(false)
    }
  }, [connected, externalPresets, loadRuntimes])

  // A newly registered instance is verified with a real minimal prompt in the background, so a
  // missing host login or a rejected relay key surfaces right after onboarding instead of at the
  // first dispatched task.
  const verifyCreatedInstance = (id: string, name: string) => {
    void testPoolRuntimeConnectivity(client, id)
      .then(async (res) => {
        if (res.ok === false || res.error) {
          onToast?.(t("agentsView.testFailedToast", { name, msg: res.error || res.runtime?.probeMessage || t("modelsView.stateFailed") }))
        } else {
          onToast?.(t("agentsView.testPassedToast", { name, model: res.testedModel || t("agentsView.defaultModelChip"), ms: res.latencyMs ?? 0 }))
        }
        await loadRuntimes(false)
      })
      .catch((err) => onToast?.(err instanceof Error ? err.message : String(err)))
  }

  const catalog = useMemo(
    () => buildAgentCatalog({ presets: localPresets, detectedInstallations: localDetected, runtimes: localRuntimes, activeRuntimeId }),
    [localPresets, localDetected, localRuntimes, activeRuntimeId],
  )

  const allPlatforms = useMemo(() => [...catalog.available, ...catalog.more], [catalog])
  const selectedPlatform = useMemo(
    () => (drawer.platformId ? allPlatforms.find((p) => p.id === drawer.platformId) ?? null : null),
    [allPlatforms, drawer.platformId],
  )

  const runOp = async (key: string, fn: () => Promise<void>) => {
    setBusyKey(key)
    try {
      await fn()
      await loadRuntimes(false)
      await onChanged?.()
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyKey(null)
    }
  }

  const handleActivateChat = (runtimeId: string, model?: string | null) =>
    runOp(`chat-${runtimeId}`, async () => {
      const snap = await client.setSessionRuntime(runtimeId, model)
      onSessionSnapshot?.(snap)
      onToast?.(t("agentsView.chatSwitchedToast", { name: snap.activeRuntimeName || runtimeId }))
    })

  const handleSaveInstance = (platform: AgentPlatformGroup | null, values: AcpInstanceFormValues) =>
    runOp("save-instance", async () => {
      const secretEnv = values.envVars && Object.keys(values.envVars).length > 0 ? values.envVars : undefined
      const payload = {
        name: values.name,
        runtimeType: "acp" as const,
        command: values.command,
        args: values.args ? values.args.split(/\s+/).filter(Boolean) : [],
        isolationMode: values.isolationMode,
        authMode: values.authMode,
        ...(values.clearRelayCredentials ? { clearRelayCredentials: true } : {}),
        ...(values.apiKey ? { apiKey: values.apiKey } : {}),
        ...(values.baseUrl ? { baseUrl: values.baseUrl } : {}),
        ...(secretEnv ? { secretEnv } : {}),
        model: values.models[0] || undefined,
        models: values.models,
        permissionMode: values.permissionMode,
        maxConcurrent: values.maxConcurrent,
        enabled: values.enabled,
        ...(platform && !platform.isCustom ? { clientKind: platform.kind } : {}),
      }
      if (values.id) {
        await updatePoolRuntime(client, { id: values.id, ...payload })
        onToast?.(t("agentsView.savedToast", { name: values.name }))
      } else {
        const res = await createPoolRuntime(client, payload)
        onToast?.(t(res.existed ? "agentsView.existedToast" : "agentsView.savedToast", { name: values.name }))
        if (!res.existed && res.runtime?.id) verifyCreatedInstance(res.runtime.id, values.name)
      }
    })

  const handleQuickCreate = (platform: AgentPlatformGroup, opts: { activateChat?: boolean; enableWorker?: boolean }) =>
    runOp(`quick-${platform.id}`, async () => {
      const res = await createPoolRuntime(client, {
        name: platform.name,
        runtimeType: "acp",
        command: platform.defaultCommand,
        args: platform.defaultArgs,
        clientKind: platform.kind,
        isolationMode: "shared",
        permissionMode: "safe",
        maxConcurrent: 2,
        enabled: opts.enableWorker !== false,
      })
      if (res.existed) {
        onToast?.(t("agentsView.existedToast", { name: platform.name }))
        return
      }
      if (opts.activateChat && res.runtime?.id) {
        const snap = await client.setSessionRuntime(res.runtime.id)
        onSessionSnapshot?.(snap)
        onToast?.(t("agentsView.chatSwitchedToast", { name: platform.name }))
      } else {
        onToast?.(t("agentsView.enabledToast", { name: platform.name }))
      }
      if (res.runtime?.id) verifyCreatedInstance(res.runtime.id, platform.name)
    })

  const formatConnectedSecondary = (p: AgentPlatformGroup): string => {
    if (p.builtin) return activeBuiltinModel || t("agentsView.builtinDesc")
    const parts: string[] = []
    if (p.version) parts.push(p.version)
    if (p.instances.length > 1) {
      parts.push(t("agentsView.instancesBadge", { count: p.instances.length }))
    } else if (p.instances.length === 1) {
      const inst = p.instances[0]
      const enabledModels = getEnabledInstanceModels(inst)
      if (enabledModels.length === 1) parts.push(enabledModels[0])
      else if (enabledModels.length > 1) parts.push(t("agentsView.enabledModelsSummary", { count: enabledModels.length }))
      else parts.push(isIsolatedAccount(inst) ? t("agentsView.accountIsolated") : t("agentsView.accountLocal"))
    }
    return parts.join(" · ") || p.defaultCommand
  }

  const formatDetectedSecondary = (p: AgentPlatformGroup): string => {
    if (p.version) return p.version
    return [p.defaultCommand, ...p.defaultArgs].filter(Boolean).join(" ") || t("agentsView.localReady")
  }

  const formatBridgeSecondary = (p: AgentPlatformGroup): string => {
    const missing = t("agentsView.missingBridgeShort", { cmd: p.defaultCommand })
    return p.version ? `${p.version} · ${missing}` : missing
  }

  const renderIcon = (p: AgentPlatformGroup, muted = false) => (
    <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]">
      <AgentCliIcon
        icon={p.icon}
        clientKind={p.kind}
        id={p.id}
        command={p.defaultCommand}
        name={p.name}
        muted={muted}
        className="h-[18px] w-[18px]"
      />
    </span>
  )

  const renderConnectedRow = (p: AgentPlatformGroup) => (
    <button
      key={p.id}
      type="button"
      data-testid={`agent-platform-row-${p.id}`}
      onClick={() => setDrawer({ open: true, platformId: p.id, custom: false })}
      className={ROW_CLS}
    >
      <div className="flex min-w-0 items-center gap-3">
        {renderIcon(p)}
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-2">
            <span className="truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{p.name}</span>
            {p.isActiveInChat && (
              <span
                data-testid={`agent-in-use-${p.id}`}
                className="inline-flex items-center gap-1 rounded-md border border-[var(--ai4j-success-border)] bg-[var(--ai4j-success-soft)] px-1.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-success)]"
              >
                <Check className="h-3 w-3" />
                <span>{t("agentsView.inUseBadge")}</span>
              </span>
            )}
            {p.instances.length > 1 && (
              <span className="rounded-md bg-[var(--ai4j-surface-1)] px-1.5 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-muted)]">
                {t("agentsView.instancesBadge", { count: p.instances.length })}
              </span>
            )}
          </div>
          <div className="mt-0.5 truncate text-xs text-[var(--ai4j-text-muted)]">{formatConnectedSecondary(p)}</div>
        </div>
      </div>
      <div className="flex shrink-0 items-center gap-2.5">
        {!p.isActiveInChat && <span className="h-2 w-2 rounded-full bg-[var(--ai4j-success-solid)]" />}
        <ChevronRight className="h-4 w-4 text-[var(--ai4j-text-dim)]" />
      </div>
    </button>
  )

  const renderDetectedRow = (p: AgentPlatformGroup) => {
    const busy = busyKey === `quick-${p.id}`
    return (
      <div
        key={p.id}
        data-testid={`agent-platform-row-${p.id}`}
        className="flex items-center justify-between gap-3 px-4 py-3 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
      >
        <button
          type="button"
          onClick={() => setDrawer({ open: true, platformId: p.id, custom: false })}
          className="flex min-w-0 flex-1 cursor-pointer items-center gap-3 text-left"
        >
          {renderIcon(p)}
          <div className="min-w-0">
            <div className="truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{p.name}</div>
            <div className="mt-0.5 truncate font-mono text-xs text-[var(--ai4j-text-muted)]">{formatDetectedSecondary(p)}</div>
          </div>
        </button>
        <div className="flex shrink-0 items-center gap-1.5">
          <Button
            size="sm"
            variant="outline"
            data-testid={`agent-quick-enable-${p.id}`}
            disabled={busy || !connected}
            onClick={(e) => {
              e.stopPropagation()
              void handleQuickCreate(p, { enableWorker: true })
            }}
          >
            {t("agentsView.enableBtn")}
          </Button>
          <button
            type="button"
            aria-label={p.name}
            onClick={() => setDrawer({ open: true, platformId: p.id, custom: false })}
            className="flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
          >
            <ChevronRight className="h-4 w-4" />
          </button>
        </div>
      </div>
    )
  }

  const renderNeedsBridgeRow = (p: AgentPlatformGroup) => (
    <button
      key={p.id}
      type="button"
      data-testid={`agent-platform-row-${p.id}`}
      onClick={() => setDrawer({ open: true, platformId: p.id, custom: false })}
      className={ROW_CLS}
    >
      <div className="flex min-w-0 items-center gap-3">
        {renderIcon(p)}
        <div className="min-w-0">
          <div className="truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{p.name}</div>
          <div className="mt-0.5 truncate text-xs text-[var(--ai4j-text-muted)]">{formatBridgeSecondary(p)}</div>
        </div>
      </div>
      <div className="flex shrink-0 items-center gap-2.5">
        <span className="h-2 w-2 rounded-full bg-[var(--ai4j-warning-solid)]" />
        <ChevronRight className="h-4 w-4 text-[var(--ai4j-text-dim)]" />
      </div>
    </button>
  )

  const renderMoreRow = (p: AgentPlatformGroup) => (
    <button
      key={p.id}
      type="button"
      data-testid={`agent-platform-row-${p.id}`}
      onClick={() => setDrawer({ open: true, platformId: p.id, custom: false })}
      className={ROW_CLS}
    >
      <div className="flex min-w-0 items-center gap-3">
        {renderIcon(p, true)}
        <div className="min-w-0">
          <div className="truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{p.name}</div>
          <div className="mt-0.5 truncate text-xs text-[var(--ai4j-text-muted)]">{t("agentsView.notInstalled")}</div>
        </div>
      </div>
      <ChevronRight className="h-4 w-4 shrink-0 text-[var(--ai4j-text-dim)]" />
    </button>
  )

  return (
    <div data-testid="acp-agent-catalog" className={cn("min-w-0 space-y-5", className)}>
      <div className="flex items-center justify-between gap-3">
        <h2 data-testid="acp-agent-catalog-title" className="text-[18px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
          {t("agentsView.title")}
        </h2>
        <Button
          size="sm"
          variant="outline"
          data-testid="acp-agent-rescan-btn"
          disabled={scanning || !connected}
          onClick={() => void loadRuntimes(true)}
        >
          <RefreshCw className={cn("h-3.5 w-3.5", scanning && "animate-spin")} />
          <span>{t("agentsView.rescan")}</span>
        </Button>
      </div>

      <section className="space-y-2">
        <h3 className={SECTION_TITLE_CLS}>{t("agentsView.connectedSection")}</h3>
        <div data-testid="agent-group-connected" className={CARD_CLS}>
          {catalog.connected.map(renderConnectedRow)}
        </div>
      </section>

      {catalog.detected.length > 0 && (
        <section className="space-y-2">
          <h3 className={SECTION_TITLE_CLS}>{t("agentsView.detectedSection")}</h3>
          <div data-testid="agent-group-detected" className={CARD_CLS}>
            {catalog.detected.map(renderDetectedRow)}
          </div>
        </section>
      )}

      {catalog.needsBridge.length > 0 && (
        <section className="space-y-2">
          <h3 className={SECTION_TITLE_CLS}>{t("agentsView.needsBridgeSection")}</h3>
          <div data-testid="agent-group-needs-bridge" className={CARD_CLS}>
            {catalog.needsBridge.map(renderNeedsBridgeRow)}
          </div>
        </section>
      )}

      <section className="space-y-2">
        <h3 className={SECTION_TITLE_CLS}>{t("agentsView.moreSection")}</h3>
        <div data-testid="agent-group-more" className={CARD_CLS}>
          {catalog.more.map(renderMoreRow)}
          <button
            type="button"
            data-testid="agent-custom-row"
            onClick={() => setDrawer({ open: true, platformId: null, custom: true })}
            className={ROW_CLS}
          >
            <div className="flex min-w-0 items-center gap-3">
              <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)]">
                <SlidersHorizontal className="h-4 w-4" />
              </span>
              <div className="min-w-0">
                <div className="truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{t("agentsView.customAgentTitle")}</div>
                <div className="mt-0.5 truncate text-xs text-[var(--ai4j-text-muted)]">{t("agentsView.customAgentHint")}</div>
              </div>
            </div>
            <ChevronRight className="h-4 w-4 shrink-0 text-[var(--ai4j-text-dim)]" />
          </button>
        </div>
      </section>

      {catalog.remoteA2a.length > 0 && (
        <section className="space-y-2">
          <h3 className={SECTION_TITLE_CLS}>{t("agentsView.remoteA2aSection")}</h3>
          <div data-testid="agent-group-a2a" className={CARD_CLS}>
            {catalog.remoteA2a.map((rt) => (
              <div key={rt.id} className="flex items-center justify-between gap-3 px-4 py-3">
                <div className="flex min-w-0 items-center gap-3">
                  <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-accent)]">
                    <Globe className="h-4 w-4" />
                  </span>
                  <div className="min-w-0">
                    <div className="truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{rt.name}</div>
                    <div className="mt-0.5 truncate font-mono text-xs text-[var(--ai4j-text-muted)]">{rt.baseUrl || rt.id}</div>
                  </div>
                </div>
                <div className="flex shrink-0 items-center gap-1">
                  <Tip content={t("agentsView.testConnectionTip")}>
                    <Button size="icon-sm" variant="ghost" aria-label={t("agentsView.testConnection")} disabled={busyKey === rt.id} onClick={() => void runOp(rt.id, async () => { await testPoolRuntimeConnectivity(client, rt.id); onToast?.(t("agentsView.probeDoneToast", { name: rt.name })) })}>
                      <Activity className="h-3.5 w-3.5" />
                    </Button>
                  </Tip>
                  <Tip content={t("computePool.removeAccount")}>
                    <Button size="icon-sm" variant="ghost" aria-label={t("computePool.removeAccount")} disabled={busyKey === rt.id} onClick={() => void runOp(rt.id, async () => { await removePoolRuntime(client, rt.id); onToast?.(t("agentsView.removedToast", { name: rt.name })) })}>
                      <Trash2 className="h-3.5 w-3.5 text-[var(--ai4j-danger)]" />
                    </Button>
                  </Tip>
                </div>
              </div>
            ))}
          </div>
        </section>
      )}

      {showScheduling && (
        <AgentSchedulingSection
          client={client}
          connected={connected}
          config={config}
          runtimes={localRuntimes}
          onChanged={onChanged}
          onToast={onToast}
        />
      )}

      <AcpAgentDetailDrawer
        open={drawer.open}
        platform={selectedPlatform}
        customMode={drawer.custom}
        activeRuntimeId={activeRuntimeId || "sdk-default"}
        activeRuntimeModel={activeRuntimeModel}
        activeBuiltinModel={activeBuiltinModel}
        busyKey={busyKey}
        scanning={scanning}
        onClose={() => setDrawer({ open: false, platformId: null, custom: false })}
        onRescan={() => loadRuntimes(true)}
        onSaveInstance={handleSaveInstance}
        onQuickCreate={handleQuickCreate}
        onActivateChat={handleActivateChat}
        onToggleWorker={(inst, enabled) => runOp(inst.id, async () => {
          await updatePoolRuntime(client, { id: inst.id, enabled })
          onToast?.(t("agentsView.savedToast", { name: inst.name }))
        })}
        onDiscoverModels={(inst) => runOp(`discover-${inst.id}`, async () => {
          const res = await discoverPoolRuntimeModels(client, inst.id)
          const count = res.availableModels?.length ?? 0
          onToast?.(count > 0
            ? t("agentsView.fetchModelsToast", { name: inst.name, count })
            : t("agentsView.fetchModelsEmptyToast", { name: inst.name }))
        })}
        onSelectInstanceModel={(inst, model) => runOp(inst.id, async () => {
          await updatePoolRuntime(client, { id: inst.id, model })
          onToast?.(t("agentsView.savedToast", { name: inst.name }))
        })}
        onUpdateInstanceModels={(inst, models, primaryModel) => runOp(inst.id, async () => {
          await updatePoolRuntime(client, { id: inst.id, models, model: primaryModel })
          onToast?.(t("agentsView.savedToast", { name: inst.name }))
        })}
        onProbeInstance={(inst, model) => runOp(`probe-${inst.id}`, async () => {
          const res = await testPoolRuntimeConnectivity(client, inst.id, model)
          if (res.ok === false || res.error) {
            onToast?.(t("agentsView.testFailedToast", { name: inst.name, msg: res.error || res.runtime?.probeMessage || t("modelsView.stateFailed") }))
          } else {
            onToast?.(t("agentsView.testPassedToast", { name: inst.name, model: res.testedModel || model || t("agentsView.defaultModelChip"), ms: res.latencyMs ?? 0 }))
          }
        })}
        onRemoveInstance={(inst) => runOp(inst.id, async () => {
          await removePoolRuntime(client, inst.id)
          if (activeRuntimeId === inst.id) {
            const snap = await client.setSessionRuntime("sdk-default")
            onSessionSnapshot?.(snap)
          }
          onToast?.(t("agentsView.removedToast", { name: inst.name }))
        })}
        onOpenModels={handleOpenModels}
      />
    </div>
  )
}

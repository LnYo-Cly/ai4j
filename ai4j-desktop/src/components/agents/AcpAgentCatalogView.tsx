import { Activity, ChevronRight, Globe, RefreshCw, SlidersHorizontal, Trash2 } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { createPoolRuntime, probePoolRuntime, removePoolRuntime, updatePoolRuntime } from "@/api/computePoolClient"
import { AgentCliIcon } from "@/components/control-plane/AgentCliIcon"
import { Button } from "@/components/ui/button"
import { buildAgentCatalog, getInstanceModels, type AgentPlatformGroup } from "@/lib/acpCatalogModel"
import { cn } from "@/lib/utils"
import type { AcpPresetItem, DetectedCliInstallation, RuntimeInstanceItem } from "@/runtimeTypes"
import type { SessionSnapshot } from "@/types"
import { AcpAgentDetailDrawer } from "./AcpAgentDetailDrawer"
import type { AcpInstanceFormValues } from "./AcpInstanceEditorForm"

export interface AcpAgentCatalogViewProps {
  client: DesktopDaemonClient
  connected?: boolean
  presets?: AcpPresetItem[]
  detectedInstallations?: DetectedCliInstallation[]
  runtimes?: RuntimeInstanceItem[]
  activeRuntimeId?: string | null
  activeRuntimeModel?: string | null
  activeBuiltinModel?: string | null
  onSessionSnapshot?: (snap: SessionSnapshot) => void
  onChanged?: () => Promise<void> | void
  onOpenModels?: () => void
  onToast?: (msg: string) => void
  className?: string
}

const CARD_CLS = "overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] divide-y divide-[var(--ai4j-border-subtle)]"
const ROW_CLS = "flex w-full cursor-pointer items-center justify-between gap-3 px-4 py-3 text-left transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"

export function AcpAgentCatalogView({
  client,
  connected = true,
  presets: externalPresets,
  detectedInstallations: externalDetected,
  runtimes: externalRuntimes,
  activeRuntimeId = "sdk-default",
  activeRuntimeModel = null,
  activeBuiltinModel = null,
  onSessionSnapshot,
  onChanged,
  onOpenModels,
  onToast,
  className,
}: AcpAgentCatalogViewProps) {
  const { t } = useTranslation()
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
      const payload = {
        name: values.name,
        runtimeType: "acp" as const,
        command: values.command,
        args: values.args ? values.args.split(/\s+/).filter(Boolean) : [],
        isolationMode: values.isolationMode,
        authMode: values.authMode,
        ...(values.apiKey ? { apiKey: values.apiKey } : {}),
        ...(values.baseUrl ? { baseUrl: values.baseUrl } : {}),
        model: values.models[0] || undefined,
        models: values.models,
        permissionMode: values.permissionMode,
        maxConcurrent: values.maxConcurrent,
        enabled: values.enabled,
        ...(platform && !platform.isCustom ? { clientKind: platform.kind } : {}),
      }
      if (values.id) {
        await updatePoolRuntime(client, { id: values.id, ...payload })
      } else {
        await createPoolRuntime(client, payload)
      }
      onToast?.(t("agentsView.savedToast", { name: values.name }))
    })

  const handleQuickCreate = (platform: AgentPlatformGroup, opts: { activateChat?: boolean; enableWorker?: boolean }) =>
    runOp(`quick-${platform.id}`, async () => {
      const res = await createPoolRuntime(client, {
        name: platform.name,
        runtimeType: "acp",
        command: platform.defaultCommand,
        args: platform.defaultArgs,
        isolationMode: "shared",
        permissionMode: "safe",
        maxConcurrent: 2,
        enabled: opts.enableWorker !== false,
      })
      if (opts.activateChat && res.runtime?.id) {
        const snap = await client.setSessionRuntime(res.runtime.id)
        onSessionSnapshot?.(snap)
        onToast?.(t("agentsView.chatSwitchedToast", { name: platform.name }))
      } else {
        onToast?.(t("agentsView.savedToast", { name: platform.name }))
      }
    })

  const formatSecondary = (p: AgentPlatformGroup): string => {
    if (p.builtin) return activeBuiltinModel || t("agentsView.builtinDesc")
    if (!p.installed && p.instances.length === 0) return t("agentsView.notInstalled")
    if (p.cliOnly && p.instances.length === 0) {
      return p.version ? `${p.version} · ${t("agentsView.cliOnly")}` : t("agentsView.cliOnly")
    }
    const parts: string[] = []
    if (p.version) parts.push(p.version)
    if (p.instances.length > 1) {
      parts.push(t("agentsView.instancesBadge", { count: p.instances.length }))
    } else if (p.instances.length === 1) {
      const inst = p.instances[0]
      const models = getInstanceModels(inst)
      if (models.length === 1) parts.push(models[0])
      else if (models.length > 1) parts.push(`${models[0]} +${models.length - 1}`)
      else parts.push(inst.isolationMode === "shared" ? t("agentsView.accountLocal") : t("agentsView.accountIsolated"))
    }
    return parts.join(" · ") || t("agentsView.localReady")
  }

  const renderPlatformRow = (p: AgentPlatformGroup) => {
    const dotCls = p.builtin || p.acpAvailable
      ? "bg-[var(--ai4j-success-solid)]"
      : p.cliOnly
        ? "bg-[var(--ai4j-warning-solid)]"
        : "bg-[var(--ai4j-border-strong)]"
    return (
      <button
        key={p.id}
        type="button"
        data-testid={`agent-platform-row-${p.id}`}
        onClick={() => setDrawer({ open: true, platformId: p.id, custom: false })}
        className={ROW_CLS}
      >
        <div className="flex min-w-0 items-center gap-3">
          <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]">
            <AgentCliIcon
              icon={p.icon}
              clientKind={p.kind}
              id={p.id}
              command={p.defaultCommand}
              name={p.name}
              muted={!p.installed && !p.builtin}
              className="h-[18px] w-[18px]"
            />
          </span>
          <div className="min-w-0">
            <div className="flex flex-wrap items-center gap-2">
              <span className="truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{p.name}</span>
              {p.isActiveInChat && (
                <span data-testid={`agent-in-use-${p.id}`} className="rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-text-secondary)]">
                  {t("agentsView.inUseBadge")}
                </span>
              )}
              {p.instances.length > 1 && (
                <span className="rounded-md bg-[var(--ai4j-surface-1)] px-1.5 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-muted)]">
                  {t("agentsView.instancesBadge", { count: p.instances.length })}
                </span>
              )}
            </div>
            <div className="mt-0.5 truncate text-xs text-[var(--ai4j-text-muted)]">{formatSecondary(p)}</div>
          </div>
        </div>
        <div className="flex shrink-0 items-center gap-2.5">
          {!p.builtin && <span className={cn("h-2 w-2 rounded-full", dotCls)} />}
          <ChevronRight className="h-4 w-4 text-[var(--ai4j-text-dim)]" />
        </div>
      </button>
    )
  }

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

      <section data-testid="agent-group-available" className={CARD_CLS}>
        {catalog.available.map(renderPlatformRow)}
      </section>

      <section className="space-y-2.5">
        <h3 className="px-1 text-[13px] font-medium text-[var(--ai4j-text-muted)]">{t("agentsView.moreSection")}</h3>
        <div data-testid="agent-group-more" className={CARD_CLS}>
          {catalog.more.map(renderPlatformRow)}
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
        <section className="space-y-2.5">
          <h3 className="px-1 text-[13px] font-medium text-[var(--ai4j-text-muted)]">{t("agentsView.remoteA2aSection")}</h3>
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
                  <Button size="icon-sm" variant="ghost" disabled={busyKey === rt.id} onClick={() => void runOp(rt.id, async () => { await probePoolRuntime(client, rt.id); onToast?.(t("agentsView.probeDoneToast", { name: rt.name })) })}>
                    <Activity className="h-3.5 w-3.5" />
                  </Button>
                  <Button size="icon-sm" variant="ghost" disabled={busyKey === rt.id} onClick={() => void runOp(rt.id, async () => { await removePoolRuntime(client, rt.id); onToast?.(t("agentsView.removedToast", { name: rt.name })) })}>
                    <Trash2 className="h-3.5 w-3.5 text-[var(--ai4j-danger)]" />
                  </Button>
                </div>
              </div>
            ))}
          </div>
        </section>
      )}

      <AcpAgentDetailDrawer
        open={drawer.open}
        platform={selectedPlatform}
        customMode={drawer.custom}
        activeRuntimeId={activeRuntimeId || "sdk-default"}
        activeRuntimeModel={activeRuntimeModel}
        activeBuiltinModel={activeBuiltinModel}
        busyKey={busyKey}
        onClose={() => setDrawer({ open: false, platformId: null, custom: false })}
        onSaveInstance={handleSaveInstance}
        onQuickCreate={handleQuickCreate}
        onActivateChat={handleActivateChat}
        onToggleWorker={(inst, enabled) => runOp(inst.id, async () => {
          await updatePoolRuntime(client, { id: inst.id, enabled })
          onToast?.(t("agentsView.savedToast", { name: inst.name }))
        })}
        onProbeInstance={(inst) => runOp(inst.id, async () => {
          await probePoolRuntime(client, inst.id)
          onToast?.(t("agentsView.probeDoneToast", { name: inst.name }))
        })}
        onRemoveInstance={(inst) => runOp(inst.id, async () => {
          await removePoolRuntime(client, inst.id)
          if (activeRuntimeId === inst.id) {
            const snap = await client.setSessionRuntime("sdk-default")
            onSessionSnapshot?.(snap)
          }
          onToast?.(t("agentsView.removedToast", { name: inst.name }))
        })}
        onOpenModels={onOpenModels}
      />
    </div>
  )
}

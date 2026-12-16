import { ChevronDown, ChevronRight, Download, Globe, KeyRound, Loader2, Network, Power, RefreshCw, SlidersHorizontal } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { badgeFromMap } from "@/components/control-plane/centerPrimitives"
import { EmptyDashedBox, SETTINGS_CARD_CLS, SettingsAlert } from "@/components/settings/settingsPrimitives"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { cn } from "@/lib/utils"
import {
  createDefaultMeshTransport, fetchMeshStatus, installMesh, toggleMesh,
  type EasyTierMeshStatus, type EasyTierState, type MeshHttpTransport,
} from "@/services/meshClient"

export interface CenterMeshCardProps {
  transport?: MeshHttpTransport
  initialStatus?: EasyTierMeshStatus | null
  onToast?: (msg: string) => void
}

const MESH_BADGE = { CONNECTED: "emerald", STARTING: "blue", DEGRADED: "amber", UNAVAILABLE: "outline", ERROR: "rose" } as const
const CFG_FIELDS = [
  ["networkName", "mesh.form.networkName", "mesh.form.networkNamePlaceholder"],
  ["secretEnvRef", "mesh.form.secretEnvRef", "mesh.form.secretEnvRefPlaceholder"],
  ["virtualIpv4", "mesh.form.virtualIpv4", "mesh.form.virtualIpv4Placeholder"],
  ["peers", "mesh.form.peers", "mesh.form.peersPlaceholder"],
] as const

export function CenterMeshCard({ transport, initialStatus = null, onToast }: CenterMeshCardProps) {
  const { t } = useTranslation()
  const resolved = useMemo(() => transport ?? createDefaultMeshTransport(), [transport])
  const [status, setStatus] = useState<EasyTierMeshStatus | null>(initialStatus)
  const [busy, setBusy] = useState<"load" | "toggle" | "install" | null>(initialStatus ? null : "load")
  const [error, setError] = useState<string | null>(null)
  const [configOpen, setConfigOpen] = useState(false)
  const [mirrorOpen, setMirrorOpen] = useState(false)
  const [installOpts, setInstallOpts] = useState({ mirrorPrefix: "", downloadUrl: "" })
  const [cfg, setCfg] = useState({
    networkName: initialStatus?.networkName || "ai4j-mesh",
    secretEnvRef: initialStatus?.networkSecretEnvRef || "AI4J_EASYTIER_SECRET",
    virtualIpv4: initialStatus?.virtualIpv4 || "",
    peers: (initialStatus?.configuredPeers ?? []).join(", "),
  })

  const applyStatus = useCallback((next: EasyTierMeshStatus) => {
    setStatus(next)
    setCfg((c) => ({
      networkName: next.networkName || c.networkName,
      secretEnvRef: next.networkSecretEnvRef || c.secretEnvRef,
      virtualIpv4: next.config?.virtualIpv4 ?? next.virtualIpv4 ?? "",
      peers: (next.configuredPeers ?? []).join(", "),
    }))
  }, [])

  const runRefresh = useCallback(async () => {
    setBusy("load")
    setError(null)
    try {
      applyStatus(await fetchMeshStatus(resolved))
    } catch (err) {
      setError(err instanceof Error ? err.message : t("mesh.loadFailed"))
    } finally {
      setBusy(null)
    }
  }, [applyStatus, resolved, t])

  useEffect(() => {
    if (initialStatus) applyStatus(initialStatus)
    else void runRefresh()
  }, [applyStatus, initialStatus, runRefresh])

  const handleInstall = async () => {
    setBusy("install")
    setError(null)
    try {
      const next = await installMesh(resolved, {
        mirrorPrefix: installOpts.mirrorPrefix.trim() || undefined,
        downloadUrl: installOpts.downloadUrl.trim() || undefined,
      })
      applyStatus(next)
      setMirrorOpen(false)
      onToast?.(t("mesh.installedToast", { version: next.installedVersion || next.version || "latest" }))
    } catch (err) {
      setError(err instanceof Error ? err.message : t("mesh.installFailed"))
    } finally {
      setBusy(null)
    }
  }

  const handleToggle = async (targetEnabled: boolean) => {
    setBusy("toggle")
    setError(null)
    try {
      const next = await toggleMesh(resolved, {
        enabled: targetEnabled,
        networkName: cfg.networkName.trim() || undefined,
        networkSecretEnvRef: cfg.secretEnvRef.trim() || undefined,
        virtualIpv4: cfg.virtualIpv4.trim() || undefined,
        peers: targetEnabled ? cfg.peers.split(",").map((s) => s.trim()).filter(Boolean) : undefined,
      })
      applyStatus(next)
      onToast?.(
        next.state === "UNAVAILABLE"
          ? t("mesh.unavailableToast")
          : next.enabled
            ? t("mesh.enabledToast", { state: next.state })
            : t("mesh.disabledToast"),
      )
    } catch (err) {
      setError(err instanceof Error ? err.message : t("mesh.loadFailed"))
    } finally {
      setBusy(null)
    }
  }

  const st: EasyTierState = status?.state ?? "UNAVAILABLE"
  const isEnabled = Boolean(status?.enabled)
  const isUnavailable = status !== null && (!status.installed || st === "UNAVAILABLE")
  const peers = status?.peers ?? []
  const metrics = [
    { label: t("mesh.meta.network"), value: status?.networkName || cfg.networkName || "ai4j-mesh" },
    { id: "center-mesh-ipv4", label: t("mesh.meta.virtualIp"), value: status?.virtualIpv4 || t("mesh.meta.unassigned") },
    {
      label: <span className="inline-flex items-center gap-1"><KeyRound className="h-3 w-3" /><span>{t("mesh.meta.secretRef")}</span></span>,
      value: (
        <span className="flex items-center gap-1.5">
          <span className="truncate">{status?.networkSecretEnvRef || cfg.secretEnvRef}</span>
          <Badge variant={status?.secretConfigured ? "emerald" : "default"}>{status?.secretConfigured ? t("mesh.meta.secretSet") : t("mesh.meta.secretUnset")}</Badge>
        </span>
      ),
    },
    { label: t("mesh.meta.pid"), value: status?.pid ?? "-" },
  ]

  return (
    <div data-testid="center-mesh-card" className={cn(SETTINGS_CARD_CLS, "py-4")}>
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0 space-y-1">
          <div className="flex flex-wrap items-center gap-2">
            <Network className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
            <h3 className="text-sm font-semibold text-[var(--ai4j-text-primary)]">{t("mesh.title")}</h3>
            <Badge variant="outline">{t("mesh.pluginBadge")}</Badge>
            <Badge data-testid="center-mesh-state" variant={badgeFromMap(MESH_BADGE, st)}>{t(`mesh.state.${st}`)}</Badge>
            {status?.version && <span className="font-mono text-xs text-[var(--ai4j-text-muted)]">{status.version}</span>}
          </div>
        </div>

        <div className="flex shrink-0 flex-wrap items-center gap-1.5">
          {isUnavailable ? (
            <>
              <Button
                size="sm"
                variant="primary"
                data-testid="center-mesh-install-btn"
                disabled={busy !== null}
                onClick={() => void handleInstall()}
              >
                {busy === "install" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Download className="h-3.5 w-3.5" />}
                <span>{busy === "install" ? t("mesh.installing") : t("mesh.installAction")}</span>
              </Button>
              <Button size="icon-sm" variant="ghost" data-testid="center-mesh-refresh" title={t("mesh.refreshAction")} aria-label={t("mesh.refreshAction")} disabled={busy !== null} onClick={() => void runRefresh()}>
                <RefreshCw className={cn("h-3.5 w-3.5", busy === "load" && "animate-spin")} />
              </Button>
            </>
          ) : (
            <>
              <Button size="sm" variant="ghost" data-testid="center-mesh-refresh" disabled={busy !== null} onClick={() => void runRefresh()}>
                <RefreshCw className={cn("h-3.5 w-3.5", busy === "load" && "animate-spin")} />
                <span>{t("mesh.refreshAction")}</span>
              </Button>
              <Button size="sm" variant="outline" data-testid="center-mesh-config-btn" onClick={() => setConfigOpen((v) => !v)}>
                <SlidersHorizontal className="h-3.5 w-3.5" />
                <span>{configOpen ? t("mesh.hideConfigAction") : t("mesh.configureAction")}</span>
              </Button>
              <Button size="sm" variant={isEnabled ? "outline" : "primary"} role="switch" aria-checked={isEnabled} data-testid="center-mesh-toggle" disabled={busy !== null} onClick={() => void handleToggle(!isEnabled)}>
                <Power className="h-3.5 w-3.5" />
                <span>{busy === "toggle" ? t("mesh.toggling") : isEnabled ? t("mesh.disableAction") : t("mesh.enableAction")}</span>
              </Button>
            </>
          )}
        </div>
      </div>

      {isUnavailable ? (
        <div data-testid="center-mesh-unavailable-hint" className="mt-3 space-y-2 border-t border-[var(--ai4j-border-subtle)] pt-3">
          <button
            type="button"
            data-testid="center-mesh-mirror-toggle"
            onClick={() => setMirrorOpen((v) => !v)}
            className="inline-flex items-center gap-1 text-xs text-[var(--ai4j-text-muted)] transition-colors hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            {mirrorOpen ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
            <span>{t("mesh.mirrorToggle")}</span>
          </button>
          {mirrorOpen && (
            <div className="grid grid-cols-1 gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 sm:grid-cols-2">
              <Input
                value={installOpts.mirrorPrefix}
                onChange={(e) => setInstallOpts((o) => ({ ...o, mirrorPrefix: e.target.value }))}
                placeholder={t("mesh.mirrorPlaceholder")}
                className="h-8 font-mono text-xs"
              />
              <Input
                value={installOpts.downloadUrl}
                onChange={(e) => setInstallOpts((o) => ({ ...o, downloadUrl: e.target.value }))}
                placeholder={t("mesh.downloadUrlPlaceholder")}
                className="h-8 font-mono text-xs"
              />
            </div>
          )}
          <p className="text-xs text-[var(--ai4j-text-dim)]">
            {status?.installGuidance || t("mesh.unavailableDefaultGuidance")}
          </p>
        </div>
      ) : (
        <>
          <div className="mt-3 grid grid-cols-2 gap-2 text-xs sm:grid-cols-4">
            {metrics.map((m, idx) => (
              <div key={m.id || idx} className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2">
                <div className="text-[var(--ai4j-text-muted)]">{m.label}</div>
                <div data-testid={m.id} className="mt-0.5 truncate font-mono font-medium text-[var(--ai4j-text-primary)]">{m.value}</div>
              </div>
            ))}
          </div>

          {configOpen && (
            <div className="mt-3 grid grid-cols-1 gap-2.5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 sm:grid-cols-2">
              {CFG_FIELDS.map(([key, labelKey, phKey]) => (
                <label key={key} className="space-y-1 text-xs text-[var(--ai4j-text-muted)]">
                  <span>{t(labelKey)}</span><Input value={cfg[key]} onChange={(e) => setCfg((c) => ({ ...c, [key]: e.target.value }))} placeholder={t(phKey)} className="h-8 font-mono text-xs" />
                </label>
              ))}
              <div className="flex justify-end sm:col-span-2"><Button size="sm" variant="primary" disabled={busy !== null} onClick={() => void handleToggle(true)}><span>{t("mesh.applyAndEnable")}</span></Button></div>
            </div>
          )}

          <div className="mt-3" data-testid="center-mesh-peers">
            <div className="mb-1.5 flex items-center gap-1.5 text-xs font-medium text-[var(--ai4j-text-muted)]"><Globe className="h-3.5 w-3.5" /><span>{t("mesh.peersTitle", { count: peers.length })}</span></div>
            {peers.length === 0 ? <EmptyDashedBox className="py-2.5 text-left text-xs">{status?.message || t("mesh.noPeers")}</EmptyDashedBox> : (
              <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
                {peers.map((peer, idx) => (
                  <div key={`${peer.peerId || peer.ipv4 || peer.hostname || idx}`} className="flex items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-xs">
                    <div className="min-w-0">
                      <div className="flex items-center gap-1.5 font-mono font-medium text-[var(--ai4j-text-primary)]">
                        <span className="truncate">{peer.hostname || peer.peerId || "peer"}</span>
                        {peer.local && <Badge variant="blue">{t("mesh.peerLocal")}</Badge>}
                        {peer.cost && !peer.local && <Badge variant="outline">{peer.cost}</Badge>}
                      </div>
                      <div className="mt-0.5 font-mono text-xs text-[var(--ai4j-text-muted)]">{peer.ipv4 || "-"}{peer.tunnelProto ? ` ${peer.tunnelProto}` : ""}</div>
                    </div>
                    <div className="shrink-0 text-right font-mono text-xs text-[var(--ai4j-text-muted)]">
                      {typeof peer.latencyMs === "number" && <div>{t("mesh.peerLatency", { ms: peer.latencyMs.toFixed(1) })}</div>}
                      {typeof peer.lossRate === "number" && peer.lossRate > 0 && <div className="text-[var(--radix-amber-11)]">{t("mesh.peerLoss", { rate: peer.lossRate.toFixed(1) })}</div>}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </div>
        </>
      )}
      {error && <SettingsAlert tone="danger" testId="center-mesh-error" className="mt-3">{error}</SettingsAlert>}
    </div>
  )
}

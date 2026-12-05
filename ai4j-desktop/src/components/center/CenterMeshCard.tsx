import {
  AlertTriangle,
  Globe,
  KeyRound,
  Network,
  Power,
  RefreshCw,
  SlidersHorizontal,
} from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import {
  createDefaultMeshTransport,
  fetchMeshStatus,
  toggleMesh,
  type EasyTierMeshStatus,
  type EasyTierState,
  type MeshHttpTransport,
} from "@/services/meshClient"

export interface CenterMeshCardProps {
  transport?: MeshHttpTransport
  initialStatus?: EasyTierMeshStatus | null
  onToast?: (msg: string) => void
}

function meshStateBadgeVariant(state: EasyTierState): "emerald" | "amber" | "rose" | "blue" | "default" {
  switch (state) {
    case "CONNECTED":
      return "emerald"
    case "STARTING":
      return "blue"
    case "DEGRADED":
    case "UNAVAILABLE":
      return "amber"
    case "ERROR":
      return "rose"
    default:
      return "default"
  }
}

export function CenterMeshCard({ transport, initialStatus = null, onToast }: CenterMeshCardProps) {
  const { t } = useTranslation()
  const resolvedTransport = useMemo(() => transport ?? createDefaultMeshTransport(), [transport])

  const [status, setStatus] = useState<EasyTierMeshStatus | null>(initialStatus)
  const [loading, setLoading] = useState(!initialStatus)
  const [toggling, setToggling] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [configOpen, setConfigOpen] = useState(false)

  const [networkName, setNetworkName] = useState(initialStatus?.networkName || "ai4j-mesh")
  const [secretEnvRef, setSecretEnvRef] = useState(
    initialStatus?.networkSecretEnvRef || "AI4J_EASYTIER_SECRET",
  )
  const [virtualIpv4, setVirtualIpv4] = useState(initialStatus?.virtualIpv4 || "")
  const [peersInput, setPeersInput] = useState((initialStatus?.configuredPeers ?? []).join(", "))

  const syncFormFromStatus = useCallback((next: EasyTierMeshStatus) => {
    if (next.networkName) setNetworkName(next.networkName)
    if (next.networkSecretEnvRef) setSecretEnvRef(next.networkSecretEnvRef)
    setVirtualIpv4(next.config?.virtualIpv4 ?? next.virtualIpv4 ?? "")
    setPeersInput((next.configuredPeers ?? []).join(", "))
  }, [])

  const refresh = useCallback(async () => {
    setLoading(true)
    setError(null)
    try {
      const next = await fetchMeshStatus(resolvedTransport)
      setStatus(next)
      syncFormFromStatus(next)
    } catch (err) {
      setError(err instanceof Error ? err.message : t("mesh.loadFailed"))
    } finally {
      setLoading(false)
    }
  }, [resolvedTransport, syncFormFromStatus, t])

  useEffect(() => {
    if (initialStatus) {
      setStatus(initialStatus)
      syncFormFromStatus(initialStatus)
      return
    }
    void refresh()
  }, [initialStatus, refresh, syncFormFromStatus])

  const handleToggle = async (targetEnabled: boolean) => {
    setToggling(true)
    setError(null)
    try {
      const parsedPeers = peersInput
        .split(",")
        .map((item) => item.trim())
        .filter(Boolean)
      const next = await toggleMesh(resolvedTransport, {
        enabled: targetEnabled,
        networkName: networkName.trim() || undefined,
        networkSecretEnvRef: secretEnvRef.trim() || undefined,
        virtualIpv4: virtualIpv4.trim() || undefined,
        peers: targetEnabled ? parsedPeers : undefined,
      })
      setStatus(next)
      syncFormFromStatus(next)
      if (next.state === "UNAVAILABLE") {
        onToast?.(t("mesh.unavailableToast"))
      } else if (next.enabled) {
        onToast?.(t("mesh.enabledToast", { state: next.state }))
      } else {
        onToast?.(t("mesh.disabledToast"))
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : t("mesh.loadFailed"))
    } finally {
      setToggling(false)
    }
  }

  const currentState: EasyTierState = status?.state ?? "UNAVAILABLE"
  const isEnabled = Boolean(status?.enabled)
  const isUnavailable = status !== null && (!status.installed || currentState === "UNAVAILABLE")
  const peers = status?.peers ?? []

  return (
    <div
      data-testid="center-mesh-card"
      className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/70"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-2">
            <Network className="h-4 w-4 text-blue-500" />
            <h3 className="text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
              {t("mesh.title")}
            </h3>
            <Badge
              data-testid="center-mesh-state"
              variant={meshStateBadgeVariant(currentState)}
            >
              {t(`mesh.state.${currentState}`)} · {currentState}
            </Badge>
            {status?.version && (
              <span className="font-mono text-[11px] text-zinc-500">{status.version}</span>
            )}
          </div>
          <p className="mt-0.5 text-[12px] text-zinc-500 dark:text-zinc-400">
            {t("mesh.subtitle")}
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-1.5">
          <Button
            size="sm"
            variant="ghost"
            data-testid="center-mesh-refresh"
            disabled={loading || toggling}
            onClick={() => void refresh()}
          >
            <RefreshCw className={`h-3.5 w-3.5 ${loading ? "animate-spin" : ""}`} />
            <span>{t("mesh.refreshAction")}</span>
          </Button>
          <Button
            size="sm"
            variant="outline"
            data-testid="center-mesh-config-btn"
            onClick={() => setConfigOpen((prev) => !prev)}
          >
            <SlidersHorizontal className="h-3.5 w-3.5" />
            <span>{configOpen ? t("mesh.hideConfigAction") : t("mesh.configureAction")}</span>
          </Button>
          <Button
            size="sm"
            variant={isEnabled ? "outline" : "primary"}
            role="switch"
            aria-checked={isEnabled}
            data-testid="center-mesh-toggle"
            disabled={loading || toggling}
            onClick={() => void handleToggle(!isEnabled)}
          >
            <Power className="h-3.5 w-3.5" />
            <span>
              {toggling
                ? t("mesh.toggling")
                : isEnabled
                  ? t("mesh.disableAction")
                  : t("mesh.enableAction")}
            </span>
          </Button>
        </div>
      </div>

      {/* Telemetry Summary Strip */}
      <div className="mt-3 grid grid-cols-2 gap-2 text-[11.5px] sm:grid-cols-4">
        <div className="rounded-xl border border-zinc-200/75 bg-zinc-50/75 px-3 py-2 dark:border-zinc-800 dark:bg-zinc-950/60">
          <div className="text-zinc-500">{t("mesh.meta.network")}</div>
          <div className="mt-0.5 truncate font-mono font-medium text-zinc-900 dark:text-zinc-100">
            {status?.networkName || networkName || "ai4j-mesh"}
          </div>
        </div>
        <div className="rounded-xl border border-zinc-200/75 bg-zinc-50/75 px-3 py-2 dark:border-zinc-800 dark:bg-zinc-950/60">
          <div className="text-zinc-500">{t("mesh.meta.virtualIp")}</div>
          <div
            data-testid="center-mesh-ipv4"
            className="mt-0.5 truncate font-mono font-medium text-zinc-900 dark:text-zinc-100"
          >
            {status?.virtualIpv4 || t("mesh.meta.unassigned")}
          </div>
        </div>
        <div className="rounded-xl border border-zinc-200/75 bg-zinc-50/75 px-3 py-2 dark:border-zinc-800 dark:bg-zinc-950/60">
          <div className="flex items-center gap-1 text-zinc-500">
            <KeyRound className="h-3 w-3" />
            <span>{t("mesh.meta.secretRef")}</span>
          </div>
          <div className="mt-0.5 flex items-center gap-1.5 font-mono font-medium text-zinc-900 dark:text-zinc-100">
            <span className="truncate">{status?.networkSecretEnvRef || secretEnvRef}</span>
            <Badge variant={status?.secretConfigured ? "emerald" : "default"}>
              {status?.secretConfigured ? t("mesh.meta.secretSet") : t("mesh.meta.secretUnset")}
            </Badge>
          </div>
        </div>
        <div className="rounded-xl border border-zinc-200/75 bg-zinc-50/75 px-3 py-2 dark:border-zinc-800 dark:bg-zinc-950/60">
          <div className="text-zinc-500">{t("mesh.meta.pid")}</div>
          <div className="mt-0.5 truncate font-mono font-medium text-zinc-900 dark:text-zinc-100">
            {status?.pid ?? "-"}
          </div>
        </div>
      </div>

      {/* Graceful Degradation Banner when easytier-core is not installed */}
      {isUnavailable && (
        <div
          data-testid="center-mesh-unavailable-hint"
          className="mt-3 rounded-xl border border-amber-300/80 bg-amber-50/75 p-3 text-[12px] text-amber-900 dark:border-amber-500/35 dark:bg-amber-500/10 dark:text-amber-200"
        >
          <div className="flex items-center gap-1.5 font-semibold">
            <AlertTriangle className="h-4 w-4 shrink-0" />
            <span>{t("mesh.unavailableTitle")}</span>
          </div>
          <p className="mt-1 text-[11.5px] opacity-90">
            {status?.installGuidance || t("mesh.unavailableDefaultGuidance")}
          </p>
        </div>
      )}

      {/* Optional Error Banner */}
      {error && (
        <div
          data-testid="center-mesh-error"
          className="mt-3 rounded-xl border border-rose-300/80 bg-rose-50/80 px-3 py-2 text-[12px] text-rose-800 dark:border-rose-500/35 dark:bg-rose-500/10 dark:text-rose-200"
        >
          {error}
        </div>
      )}

      {/* Collapsible Redacted Config Form */}
      {configOpen && (
        <div className="mt-3 grid grid-cols-1 gap-2.5 rounded-xl border border-zinc-200/80 bg-zinc-50/60 p-3 sm:grid-cols-2 dark:border-zinc-800 dark:bg-zinc-950/50">
          <label className="space-y-1 text-[11.5px] text-zinc-600 dark:text-zinc-400">
            <span>{t("mesh.form.networkName")}</span>
            <Input
              value={networkName}
              onChange={(e) => setNetworkName(e.target.value)}
              placeholder={t("mesh.form.networkNamePlaceholder")}
              className="h-8 font-mono text-[12px]"
            />
          </label>
          <label className="space-y-1 text-[11.5px] text-zinc-600 dark:text-zinc-400">
            <span>{t("mesh.form.secretEnvRef")}</span>
            <Input
              value={secretEnvRef}
              onChange={(e) => setSecretEnvRef(e.target.value)}
              placeholder={t("mesh.form.secretEnvRefPlaceholder")}
              className="h-8 font-mono text-[12px]"
            />
          </label>
          <label className="space-y-1 text-[11.5px] text-zinc-600 dark:text-zinc-400">
            <span>{t("mesh.form.virtualIpv4")}</span>
            <Input
              value={virtualIpv4}
              onChange={(e) => setVirtualIpv4(e.target.value)}
              placeholder={t("mesh.form.virtualIpv4Placeholder")}
              className="h-8 font-mono text-[12px]"
            />
          </label>
          <label className="space-y-1 text-[11.5px] text-zinc-600 dark:text-zinc-400">
            <span>{t("mesh.form.peers")}</span>
            <Input
              value={peersInput}
              onChange={(e) => setPeersInput(e.target.value)}
              placeholder={t("mesh.form.peersPlaceholder")}
              className="h-8 font-mono text-[12px]"
            />
          </label>
          <div className="flex justify-end sm:col-span-2">
            <Button
              size="sm"
              variant="primary"
              disabled={toggling}
              onClick={() => void handleToggle(true)}
            >
              <span>{t("mesh.applyAndEnable")}</span>
            </Button>
          </div>
        </div>
      )}

      {/* Peer Topology Table */}
      <div className="mt-3" data-testid="center-mesh-peers">
        <div className="mb-1.5 flex items-center gap-1.5 text-[11.5px] font-medium text-zinc-600 dark:text-zinc-400">
          <Globe className="h-3.5 w-3.5" />
          <span>{t("mesh.peersTitle", { count: peers.length })}</span>
        </div>
        {peers.length === 0 ? (
          <div className="rounded-xl border border-dashed border-zinc-200 px-3 py-2.5 text-[11.5px] text-zinc-500 dark:border-zinc-800">
            {status?.message || t("mesh.noPeers")}
          </div>
        ) : (
          <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
            {peers.map((peer, idx) => (
              <div
                key={`${peer.peerId || peer.ipv4 || peer.hostname || idx}`}
                className="flex items-center justify-between gap-2 rounded-xl border border-zinc-200/80 bg-zinc-50/60 px-3 py-2 text-[11.5px] dark:border-zinc-800 dark:bg-zinc-950/60"
              >
                <div className="min-w-0">
                  <div className="flex items-center gap-1.5 font-mono font-medium text-zinc-900 dark:text-zinc-100">
                    <span className="truncate">{peer.hostname || peer.peerId || "peer"}</span>
                    {peer.local && <Badge variant="blue">{t("mesh.peerLocal")}</Badge>}
                    {peer.cost && !peer.local && <Badge variant="outline">{peer.cost}</Badge>}
                  </div>
                  <div className="mt-0.5 font-mono text-[11px] text-zinc-500">
                    {peer.ipv4 || "-"}
                    {peer.tunnelProto ? ` · ${peer.tunnelProto}` : ""}
                  </div>
                </div>
                <div className="shrink-0 text-right font-mono text-[11px] text-zinc-500">
                  {typeof peer.latencyMs === "number" && (
                    <div>{t("mesh.peerLatency", { ms: peer.latencyMs.toFixed(1) })}</div>
                  )}
                  {typeof peer.lossRate === "number" && peer.lossRate > 0 && (
                    <div className="text-amber-600 dark:text-amber-400">
                      {t("mesh.peerLoss", { rate: peer.lossRate.toFixed(1) })}
                    </div>
                  )}
                </div>
              </div>
            ))}
          </div>
        )}
      </div>
    </div>
  )
}

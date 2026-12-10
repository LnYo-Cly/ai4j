import { Globe, KeyRound, Network } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { badgeFromMap, DashedEmpty, ServiceCardShell } from "@/components/control-plane/centerPrimitives"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { createDefaultMeshTransport, fetchMeshStatus, toggleMesh, type EasyTierMeshStatus, type EasyTierState, type MeshHttpTransport } from "@/services/meshClient"

export interface CenterMeshCardProps {
  transport?: MeshHttpTransport
  initialStatus?: EasyTierMeshStatus | null
  onToast?: (msg: string) => void
}

const MESH_BADGE = { CONNECTED: "emerald", STARTING: "blue", DEGRADED: "amber", UNAVAILABLE: "amber", ERROR: "rose" } as const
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
  const [busy, setBusy] = useState<"load" | "toggle" | null>(initialStatus ? null : "load")
  const [error, setError] = useState<string | null>(null)
  const [configOpen, setConfigOpen] = useState(false)
  const [cfg, setCfg] = useState({
    networkName: initialStatus?.networkName || "ai4j-mesh",
    secretEnvRef: initialStatus?.networkSecretEnvRef || "AI4J_EASYTIER_SECRET",
    virtualIpv4: initialStatus?.virtualIpv4 || "",
    peers: (initialStatus?.configuredPeers ?? []).join(", "),
  })

  const applyStatus = useCallback((next: EasyTierMeshStatus) => {
    setStatus(next)
    setCfg((c) => ({ networkName: next.networkName || c.networkName, secretEnvRef: next.networkSecretEnvRef || c.secretEnvRef, virtualIpv4: next.config?.virtualIpv4 ?? next.virtualIpv4 ?? "", peers: (next.configuredPeers ?? []).join(", ") }))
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
      onToast?.(next.state === "UNAVAILABLE" ? t("mesh.unavailableToast") : next.enabled ? t("mesh.enabledToast", { state: next.state }) : t("mesh.disabledToast"))
    } catch (err) {
      setError(err instanceof Error ? err.message : t("mesh.loadFailed"))
    } finally {
      setBusy(null)
    }
  }

  const st: EasyTierState = status?.state ?? "UNAVAILABLE"
  const isEnabled = Boolean(status?.enabled)
  const peers = status?.peers ?? []

  return (
    <ServiceCardShell
      prefix="center-mesh" icon={<Network className="h-4 w-4 text-blue-500" />} title={t("mesh.title")} subtitle={t("mesh.subtitle")}
      stateLabel={`${t(`mesh.state.${st}`)} · ${st}`} stateVariant={badgeFromMap(MESH_BADGE, st)}
      extraBadge={status?.version && <span className="font-mono text-[11px] text-zinc-500">{status.version}</span>}
      busy={busy !== null} loading={busy === "load"} active={isEnabled} configOpen={configOpen} toggleAsSwitch
      refreshLabel={t("mesh.refreshAction")} configLabel={configOpen ? t("mesh.hideConfigAction") : t("mesh.configureAction")}
      toggleLabel={busy === "toggle" ? t("mesh.toggling") : isEnabled ? t("mesh.disableAction") : t("mesh.enableAction")}
      onRefresh={() => void runRefresh()} onToggleConfig={() => setConfigOpen((v) => !v)} onToggleActive={() => void handleToggle(!isEnabled)}
      unavailable={status !== null && (!status.installed || st === "UNAVAILABLE")} unavailableTitle={t("mesh.unavailableTitle")}
      unavailableBody={<p className="mt-1 text-[11.5px] opacity-90">{status?.installGuidance || t("mesh.unavailableDefaultGuidance")}</p>}
      error={error}
      metrics={[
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
      ]}
    >
      {configOpen && (
        <div className="mt-3 grid grid-cols-1 gap-2.5 rounded-xl border border-zinc-200/80 bg-zinc-50/60 p-3 sm:grid-cols-2 dark:border-zinc-800 dark:bg-zinc-950/50">
          {CFG_FIELDS.map(([key, labelKey, phKey]) => (
            <label key={key} className="space-y-1 text-[11.5px] text-zinc-600 dark:text-zinc-400">
              <span>{t(labelKey)}</span><Input value={cfg[key]} onChange={(e) => setCfg((c) => ({ ...c, [key]: e.target.value }))} placeholder={t(phKey)} className="h-8 font-mono text-[12px]" />
            </label>
          ))}
          <div className="flex justify-end sm:col-span-2"><Button size="sm" variant="primary" disabled={busy !== null} onClick={() => void handleToggle(true)}><span>{t("mesh.applyAndEnable")}</span></Button></div>
        </div>
      )}
      <div className="mt-3" data-testid="center-mesh-peers">
        <div className="mb-1.5 flex items-center gap-1.5 text-[11.5px] font-medium text-zinc-600 dark:text-zinc-400"><Globe className="h-3.5 w-3.5" /><span>{t("mesh.peersTitle", { count: peers.length })}</span></div>
        {peers.length === 0 ? <DashedEmpty className="py-2.5 text-left text-[11.5px]">{status?.message || t("mesh.noPeers")}</DashedEmpty> : (
          <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
            {peers.map((peer, idx) => (
              <div key={`${peer.peerId || peer.ipv4 || peer.hostname || idx}`} className="flex items-center justify-between gap-2 rounded-xl border border-zinc-200/80 bg-zinc-50/60 px-3 py-2 text-[11.5px] dark:border-zinc-800 dark:bg-zinc-950/60">
                <div className="min-w-0">
                  <div className="flex items-center gap-1.5 font-mono font-medium text-zinc-900 dark:text-zinc-100">
                    <span className="truncate">{peer.hostname || peer.peerId || "peer"}</span>
                    {peer.local && <Badge variant="blue">{t("mesh.peerLocal")}</Badge>}
                    {peer.cost && !peer.local && <Badge variant="outline">{peer.cost}</Badge>}
                  </div>
                  <div className="mt-0.5 font-mono text-[11px] text-zinc-500">{peer.ipv4 || "-"}{peer.tunnelProto ? ` · ${peer.tunnelProto}` : ""}</div>
                </div>
                <div className="shrink-0 text-right font-mono text-[11px] text-zinc-500">
                  {typeof peer.latencyMs === "number" && <div>{t("mesh.peerLatency", { ms: peer.latencyMs.toFixed(1) })}</div>}
                  {typeof peer.lossRate === "number" && peer.lossRate > 0 && <div className="text-amber-600 dark:text-amber-400">{t("mesh.peerLoss", { rate: peer.lossRate.toFixed(1) })}</div>}
                </div>
              </div>
            ))}
          </div>
        )}
      </div>
    </ServiceCardShell>
  )
}

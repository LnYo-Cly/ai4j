import { Link2, Server, Terminal } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import {
  createDefaultLocalHubTransport, fetchLocalHubStatus, startLocalHub, stopLocalHub,
  type LocalHubHttpTransport, type LocalHubState, type LocalHubStatus,
} from "@/services/localHubClient"
import { AlertBanner, badgeFromMap, CopyActionButton, ServiceCardShell, useClipboardCopy } from "./centerPrimitives"

export interface LocalHubCardProps {
  transport?: LocalHubHttpTransport
  initialStatus?: LocalHubStatus | null
  onConnectLocalHub?: (hubUrl: string) => void
  onToast?: (msg: string) => void
}

const HUB_BADGE = { RUNNING: "emerald", STARTING: "blue", DEGRADED: "amber", UNAVAILABLE: "amber", ERROR: "rose" } as const

export function LocalHubCard({ transport, initialStatus = null, onConnectLocalHub, onToast }: LocalHubCardProps) {
  const { t } = useTranslation()
  const resolved = useMemo(() => transport ?? createDefaultLocalHubTransport(), [transport])
  const [status, setStatus] = useState<LocalHubStatus | null>(initialStatus)
  const [busy, setBusy] = useState<"load" | "start" | "stop" | null>(initialStatus ? null : "load")
  const [error, setError] = useState<string | null>(null)
  const [configOpen, setConfigOpen] = useState(false)
  const { copiedKey, copy } = useClipboardCopy(onToast, t("common.copied"))
  const [cfg, setCfg] = useState({ port: String(initialStatus?.port ?? 8080), dataDir: initialStatus?.dataDir || "", noUi: Boolean(initialStatus?.noUi), autoRegisterEdge: true })

  const applyStatus = useCallback((next: LocalHubStatus) => {
    setStatus(next)
    setCfg((c) => ({ ...c, port: String(next.port || 8080), dataDir: next.dataDir || c.dataDir, noUi: Boolean(next.noUi) }))
  }, [])

  const runOp = useCallback(async (mode: "load" | "start" | "stop") => {
    setBusy(mode)
    setError(null)
    try {
      if (mode === "load") applyStatus(await fetchLocalHubStatus(resolved))
      else if (mode === "start") {
        const p = Number(cfg.port.trim())
        const next = await startLocalHub(resolved, { port: Number.isInteger(p) && p > 0 ? p : undefined, dataDir: cfg.dataDir.trim() || undefined, noUi: cfg.noUi, autoRegisterLocalEdge: cfg.autoRegisterEdge })
        applyStatus(next)
        if (next.state === "UNAVAILABLE") onToast?.(t("localHub.unavailableToast"))
        else if (next.running) onToast?.(t("localHub.startedToast", { url: next.hubUrl }))
      } else {
        applyStatus(await stopLocalHub(resolved))
        onToast?.(t("localHub.stoppedToast"))
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : t("localHub.loadFailed"))
    } finally {
      setBusy(null)
    }
  }, [applyStatus, cfg.autoRegisterEdge, cfg.dataDir, cfg.noUi, cfg.port, onToast, resolved, t])

  useEffect(() => {
    if (initialStatus) applyStatus(initialStatus)
    else void runOp("load")
  }, [applyStatus, initialStatus])

  const st: LocalHubState = status?.state ?? "STOPPED"
  const isRunning = Boolean(status?.running)
  const port = status?.port ?? 8080
  const hubUrl = status?.hubUrl || `http://127.0.0.1:${port}`
  const lanUrl = status?.lanUrl || hubUrl
  const health = isRunning ? (status?.healthy ? `${t("localHub.meta.healthy")} (${status.readinessEndpoint || "/actuator/health/readiness"})` : t("localHub.meta.unhealthy")) : t("localHub.meta.notStarted")

  const handleConnect = () => {
    onConnectLocalHub?.(hubUrl)
    onToast?.(t("localHub.connectedToast", { url: hubUrl }))
  }

  return (
    <ServiceCardShell
      prefix="local-hub" icon={<Server className="h-4 w-4 text-blue-500" />} title={t("localHub.title")} subtitle={t("localHub.subtitle")}
      stateLabel={`${t(`localHub.state.${st}`)} · ${st}`} stateVariant={badgeFromMap(HUB_BADGE, st)}
      extraBadge={status?.localEdgeRegistered && <Badge data-testid="local-hub-edge-badge" variant="emerald">{t("localHub.meta.localEdgeRegistered")}</Badge>}
      busy={busy !== null} loading={busy === "load"} active={isRunning} configOpen={configOpen}
      refreshLabel={t("localHub.refreshAction")} configLabel={configOpen ? t("localHub.hideConfigAction") : t("localHub.configureAction")}
      toggleLabel={busy === "start" ? t("localHub.starting") : busy === "stop" ? t("localHub.stopping") : isRunning ? t("localHub.stopAction") : t("localHub.startAction")}
      onRefresh={() => void runOp("load")} onToggleConfig={() => setConfigOpen((v) => !v)} onToggleActive={() => void runOp(isRunning ? "stop" : "start")}
      unavailable={status !== null && (!status.installed || st === "UNAVAILABLE")} unavailableTitle={t("localHub.unavailableTitle")}
      unavailableBody={<p className="mt-1 font-mono text-[11.5px] opacity-90">{status?.installGuidance || t("localHub.unavailableDefaultGuidance")}</p>}
      error={error}
      metrics={[
        { id: "local-hub-port", label: t("localHub.meta.port"), value: String(port), title: String(port) },
        { id: "local-hub-datadir", label: t("localHub.meta.dataDir"), value: status?.dataDir || "~/.ai4j/harness-hub", title: status?.dataDir || "~/.ai4j/harness-hub" },
        { id: "local-hub-pid", label: t("localHub.meta.pid"), value: status?.pid != null ? String(status.pid) : "-" },
        { id: "local-hub-health", label: t("localHub.meta.health"), value: health, title: health },
      ]}
    >
      {configOpen && (
        <div data-testid="local-hub-config-form" className="mt-3 grid grid-cols-1 gap-2.5 rounded-xl border border-zinc-200/80 bg-zinc-50/60 p-3 sm:grid-cols-2 dark:border-zinc-800 dark:bg-zinc-950/50">
          <label className="space-y-1 text-[11.5px] text-zinc-600 dark:text-zinc-400"><span>{t("localHub.form.port")}</span><Input type="number" min={1} max={65535} value={cfg.port} onChange={(e) => setCfg((c) => ({ ...c, port: e.target.value }))} className="h-8 font-mono text-[12px]" /></label>
          <label className="space-y-1 text-[11.5px] text-zinc-600 dark:text-zinc-400"><span>{t("localHub.form.dataDir")}</span><Input value={cfg.dataDir} onChange={(e) => setCfg((c) => ({ ...c, dataDir: e.target.value }))} placeholder={t("localHub.form.dataDirPlaceholder")} className="h-8 font-mono text-[12px]" /></label>
          {([["noUi", "localHub.form.noUi"], ["autoRegisterEdge", "localHub.form.autoRegisterEdge"]] as const).map(([field, key]) => (
            <label key={field} className="flex items-center gap-2 text-[11.5px] text-zinc-700 dark:text-zinc-300">
              <input type="checkbox" checked={cfg[field]} onChange={(e) => setCfg((c) => ({ ...c, [field]: e.target.checked }))} className="h-3.5 w-3.5 rounded border-zinc-300" /><span>{t(key)}</span>
            </label>
          ))}
          <div className="flex justify-end sm:col-span-2"><Button size="sm" variant="primary" disabled={busy !== null} onClick={() => void runOp("start")}><span>{t("localHub.applyAndStart")}</span></Button></div>
        </div>
      )}
      {isRunning && (
        <AlertBanner tone="emerald" testId="local-hub-peer-guide" className="mt-3 space-y-2.5 p-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-1.5 text-[12px] font-semibold"><Terminal className="h-3.5 w-3.5" /><span>{t("localHub.peerGuideTitle")}</span></div>
            <div className="flex flex-wrap items-center gap-1.5">
              {onConnectLocalHub && <Button size="sm" variant="primary" data-testid="local-hub-connect-btn" onClick={handleConnect}><Link2 className="h-3.5 w-3.5" /><span>{t("localHub.connectControlPlane")}</span></Button>}
              <CopyActionButton testId="local-hub-copy-url" copied={copiedKey === "url"} label={t("localHub.copyUrl")} copiedLabel={t("common.copied")} onClick={() => void copy("url", lanUrl)} />
            </div>
          </div>
          <div className="grid grid-cols-1 gap-2 text-[11.5px] sm:grid-cols-2">
            {([["local-hub-url", "localHub.hubUrlLabel", hubUrl], [undefined, "localHub.lanUrlLabel", lanUrl]] as const).map(([tid, key, val]) => (
              <div key={key} className="rounded-lg bg-white/90 px-2.5 py-1.5 dark:bg-zinc-950/70"><div className="text-[10.5px] text-zinc-500">{t(key)}</div><div data-testid={tid} className="font-mono text-zinc-900 dark:text-zinc-100">{val}</div></div>
            ))}
          </div>
          {status?.peerJoinCommand && (
            <div className="space-y-1">
              <div className="flex items-center justify-between gap-2 text-[11px]">
                <span>{t("localHub.peerGuideHint")}</span>
                <CopyActionButton variant="ghost" testId="local-hub-copy-join-cmd" copied={copiedKey === "peerCmd"} label={t("localHub.copyCommand")} copiedLabel={t("common.copied")} onClick={() => void copy("peerCmd", status.peerJoinCommand!)} />
              </div>
              <pre className="overflow-x-auto rounded-lg bg-zinc-950 px-3 py-2 font-mono text-[11.5px] text-emerald-300">{status.peerJoinCommand}</pre>
            </div>
          )}
        </AlertBanner>
      )}
    </ServiceCardShell>
  )
}

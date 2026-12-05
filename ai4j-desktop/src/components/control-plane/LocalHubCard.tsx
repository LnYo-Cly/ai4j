import {
  AlertTriangle,
  Check,
  Copy,
  Link2,
  Power,
  RefreshCw,
  Server,
  SlidersHorizontal,
  Terminal,
} from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import {
  createDefaultLocalHubTransport,
  fetchLocalHubStatus,
  startLocalHub,
  stopLocalHub,
  type LocalHubHttpTransport,
  type LocalHubState,
  type LocalHubStatus,
} from "@/services/localHubClient"

export interface LocalHubCardProps {
  transport?: LocalHubHttpTransport
  initialStatus?: LocalHubStatus | null
  onConnectLocalHub?: (hubUrl: string) => void
  onToast?: (msg: string) => void
}

function hubStateBadgeVariant(state: LocalHubState): "emerald" | "amber" | "rose" | "blue" | "default" {
  if (state === "RUNNING") return "emerald"
  if (state === "STARTING") return "blue"
  if (state === "DEGRADED" || state === "UNAVAILABLE") return "amber"
  if (state === "ERROR") return "rose"
  return "default"
}

export function LocalHubCard({
  transport,
  initialStatus = null,
  onConnectLocalHub,
  onToast,
}: LocalHubCardProps) {
  const { t } = useTranslation()
  const resolvedTransport = useMemo(() => transport ?? createDefaultLocalHubTransport(), [transport])

  const [status, setStatus] = useState<LocalHubStatus | null>(initialStatus)
  const [loading, setLoading] = useState(!initialStatus)
  const [busyAction, setBusyAction] = useState<"start" | "stop" | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [configOpen, setConfigOpen] = useState(false)
  const [copiedKey, setCopiedKey] = useState<string | null>(null)
  const [portInput, setPortInput] = useState(String(initialStatus?.port ?? 8080))
  const [dataDirInput, setDataDirInput] = useState(initialStatus?.dataDir || "")
  const [noUi, setNoUi] = useState(Boolean(initialStatus?.noUi))
  const [autoRegisterEdge, setAutoRegisterEdge] = useState(true)

  const syncForm = useCallback((next: LocalHubStatus) => {
    setPortInput(String(next.port || 8080))
    if (next.dataDir) setDataDirInput(next.dataDir)
    setNoUi(Boolean(next.noUi))
  }, [])

  const refresh = useCallback(async () => {
    setLoading(true)
    setError(null)
    try {
      const next = await fetchLocalHubStatus(resolvedTransport)
      setStatus(next)
      syncForm(next)
    } catch (err) {
      setError(err instanceof Error ? err.message : t("localHub.loadFailed"))
    } finally {
      setLoading(false)
    }
  }, [resolvedTransport, syncForm, t])

  useEffect(() => {
    if (initialStatus) {
      setStatus(initialStatus)
      syncForm(initialStatus)
      return
    }
    void refresh()
  }, [initialStatus, refresh, syncForm])

  const copyText = async (key: string, value: string) => {
    try {
      await navigator.clipboard.writeText(value)
      setCopiedKey(key)
      onToast?.(t("common.copied"))
      setTimeout(() => setCopiedKey((prev) => (prev === key ? null : prev)), 1800)
    } catch {
      onToast?.(value)
    }
  }

  const handleStart = async () => {
    setBusyAction("start")
    setError(null)
    try {
      const parsedPort = Number(portInput.trim())
      const next = await startLocalHub(resolvedTransport, {
        port: Number.isInteger(parsedPort) && parsedPort > 0 ? parsedPort : undefined,
        dataDir: dataDirInput.trim() || undefined,
        noUi,
        autoRegisterLocalEdge: autoRegisterEdge,
      })
      setStatus(next)
      syncForm(next)
      if (next.state === "UNAVAILABLE") onToast?.(t("localHub.unavailableToast"))
      else if (next.running) onToast?.(t("localHub.startedToast", { url: next.hubUrl }))
    } catch (err) {
      setError(err instanceof Error ? err.message : t("localHub.loadFailed"))
    } finally {
      setBusyAction(null)
    }
  }

  const handleStop = async () => {
    setBusyAction("stop")
    setError(null)
    try {
      const next = await stopLocalHub(resolvedTransport)
      setStatus(next)
      syncForm(next)
      onToast?.(t("localHub.stoppedToast"))
    } catch (err) {
      setError(err instanceof Error ? err.message : t("localHub.loadFailed"))
    } finally {
      setBusyAction(null)
    }
  }

  const currentState: LocalHubState = status?.state ?? "STOPPED"
  const isRunning = Boolean(status?.running)
  const isUnavailable = status !== null && (!status.installed || currentState === "UNAVAILABLE")
  const effectivePort = status?.port ?? 8080
  const effectiveHubUrl = status?.hubUrl || `http://127.0.0.1:${effectivePort}`
  const effectiveLanUrl = status?.lanUrl || effectiveHubUrl
  const healthLabel = isRunning
    ? status?.healthy
      ? `${t("localHub.meta.healthy")} (${status.readinessEndpoint || "/actuator/health/readiness"})`
      : t("localHub.meta.unhealthy")
    : t("localHub.meta.notStarted")

  const metrics = [
    { id: "local-hub-port", label: t("localHub.meta.port"), value: String(effectivePort) },
    { id: "local-hub-datadir", label: t("localHub.meta.dataDir"), value: status?.dataDir || "~/.ai4j/harness-hub" },
    { id: "local-hub-pid", label: t("localHub.meta.pid"), value: status?.pid != null ? String(status.pid) : "-" },
    { id: "local-hub-health", label: t("localHub.meta.health"), value: healthLabel },
  ]

  return (
    <div
      data-testid="local-hub-card"
      className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/70"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-2">
            <Server className="h-4 w-4 text-blue-500" />
            <h3 className="text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
              {t("localHub.title")}
            </h3>
            <Badge data-testid="local-hub-state" variant={hubStateBadgeVariant(currentState)}>
              {t(`localHub.state.${currentState}`)} · {currentState}
            </Badge>
            {status?.localEdgeRegistered && (
              <Badge data-testid="local-hub-edge-badge" variant="emerald">
                {t("localHub.meta.localEdgeRegistered")}
              </Badge>
            )}
          </div>
          <p className="mt-0.5 text-[12px] text-zinc-500 dark:text-zinc-400">{t("localHub.subtitle")}</p>
        </div>

        <div className="flex flex-wrap items-center gap-1.5">
          <Button size="sm" variant="ghost" data-testid="local-hub-refresh" disabled={loading || busyAction !== null} onClick={() => void refresh()}>
            <RefreshCw className={`h-3.5 w-3.5 ${loading ? "animate-spin" : ""}`} />
            <span>{t("localHub.refreshAction")}</span>
          </Button>
          <Button size="sm" variant="outline" data-testid="local-hub-config-btn" onClick={() => setConfigOpen((prev) => !prev)}>
            <SlidersHorizontal className="h-3.5 w-3.5" />
            <span>{configOpen ? t("localHub.hideConfigAction") : t("localHub.configureAction")}</span>
          </Button>
          <Button
            size="sm"
            variant={isRunning ? "outline" : "primary"}
            data-testid="local-hub-toggle"
            disabled={loading || busyAction !== null}
            onClick={() => void (isRunning ? handleStop() : handleStart())}
          >
            <Power className="h-3.5 w-3.5" />
            <span>
              {busyAction === "start" ? t("localHub.starting") : busyAction === "stop" ? t("localHub.stopping") : isRunning ? t("localHub.stopAction") : t("localHub.startAction")}
            </span>
          </Button>
        </div>
      </div>

      <div className="mt-3 grid grid-cols-2 gap-2 text-[11.5px] sm:grid-cols-4">
        {metrics.map((item) => (
          <div key={item.id} className="rounded-xl border border-zinc-200/75 bg-zinc-50/75 px-3 py-2 dark:border-zinc-800 dark:bg-zinc-950/60">
            <div className="text-zinc-500">{item.label}</div>
            <div data-testid={item.id} title={item.value} className="mt-0.5 truncate font-mono font-medium text-zinc-900 dark:text-zinc-100">
              {item.value}
            </div>
          </div>
        ))}
      </div>

      {isUnavailable && (
        <div
          data-testid="local-hub-unavailable-hint"
          className="mt-3 rounded-xl border border-amber-300/80 bg-amber-50/75 p-3 text-[12px] text-amber-900 dark:border-amber-500/35 dark:bg-amber-500/10 dark:text-amber-200"
        >
          <div className="flex items-center gap-1.5 font-semibold">
            <AlertTriangle className="h-4 w-4 shrink-0" />
            <span>{t("localHub.unavailableTitle")}</span>
          </div>
          <p className="mt-1 font-mono text-[11.5px] opacity-90">
            {status?.installGuidance || t("localHub.unavailableDefaultGuidance")}
          </p>
        </div>
      )}

      {error && (
        <div
          data-testid="local-hub-error"
          className="mt-3 rounded-xl border border-rose-300/80 bg-rose-50/80 px-3 py-2 text-[12px] text-rose-800 dark:border-rose-500/35 dark:bg-rose-500/10 dark:text-rose-200"
        >
          {error}
        </div>
      )}

      {configOpen && (
        <div
          data-testid="local-hub-config-form"
          className="mt-3 grid grid-cols-1 gap-2.5 rounded-xl border border-zinc-200/80 bg-zinc-50/60 p-3 sm:grid-cols-2 dark:border-zinc-800 dark:bg-zinc-950/50"
        >
          <label className="space-y-1 text-[11.5px] text-zinc-600 dark:text-zinc-400">
            <span>{t("localHub.form.port")}</span>
            <Input type="number" min={1} max={65535} value={portInput} onChange={(e) => setPortInput(e.target.value)} className="h-8 font-mono text-[12px]" />
          </label>
          <label className="space-y-1 text-[11.5px] text-zinc-600 dark:text-zinc-400">
            <span>{t("localHub.form.dataDir")}</span>
            <Input value={dataDirInput} onChange={(e) => setDataDirInput(e.target.value)} placeholder={t("localHub.form.dataDirPlaceholder")} className="h-8 font-mono text-[12px]" />
          </label>
          <label className="flex items-center gap-2 text-[11.5px] text-zinc-700 dark:text-zinc-300">
            <input type="checkbox" checked={noUi} onChange={(e) => setNoUi(e.target.checked)} className="h-3.5 w-3.5 rounded border-zinc-300" />
            <span>{t("localHub.form.noUi")}</span>
          </label>
          <label className="flex items-center gap-2 text-[11.5px] text-zinc-700 dark:text-zinc-300">
            <input type="checkbox" checked={autoRegisterEdge} onChange={(e) => setAutoRegisterEdge(e.target.checked)} className="h-3.5 w-3.5 rounded border-zinc-300" />
            <span>{t("localHub.form.autoRegisterEdge")}</span>
          </label>
          <div className="flex justify-end sm:col-span-2">
            <Button size="sm" variant="primary" disabled={busyAction !== null} onClick={() => void handleStart()}>
              <span>{t("localHub.applyAndStart")}</span>
            </Button>
          </div>
        </div>
      )}

      {isRunning && (
        <div
          data-testid="local-hub-peer-guide"
          className="mt-3 space-y-2.5 rounded-xl border border-emerald-300/75 bg-emerald-50/55 p-3 dark:border-emerald-500/30 dark:bg-emerald-500/10"
        >
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-1.5 text-[12px] font-semibold text-emerald-900 dark:text-emerald-200">
              <Terminal className="h-3.5 w-3.5" />
              <span>{t("localHub.peerGuideTitle")}</span>
            </div>
            <div className="flex flex-wrap items-center gap-1.5">
              {onConnectLocalHub && (
                <Button
                  size="sm"
                  variant="primary"
                  data-testid="local-hub-connect-btn"
                  onClick={() => {
                    onConnectLocalHub(effectiveHubUrl)
                    onToast?.(t("localHub.connectedToast", { url: effectiveHubUrl }))
                  }}
                >
                  <Link2 className="h-3.5 w-3.5" />
                  <span>{t("localHub.connectControlPlane")}</span>
                </Button>
              )}
              <Button size="sm" variant="outline" data-testid="local-hub-copy-url" onClick={() => void copyText("url", effectiveLanUrl)}>
                {copiedKey === "url" ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}
                <span>{copiedKey === "url" ? t("common.copied") : t("localHub.copyUrl")}</span>
              </Button>
            </div>
          </div>

          <div className="grid grid-cols-1 gap-2 text-[11.5px] sm:grid-cols-2">
            <div className="rounded-lg bg-white/90 px-2.5 py-1.5 dark:bg-zinc-950/70">
              <div className="text-[10.5px] text-zinc-500">{t("localHub.hubUrlLabel")}</div>
              <div data-testid="local-hub-url" className="font-mono text-zinc-900 dark:text-zinc-100">{effectiveHubUrl}</div>
            </div>
            <div className="rounded-lg bg-white/90 px-2.5 py-1.5 dark:bg-zinc-950/70">
              <div className="text-[10.5px] text-zinc-500">{t("localHub.lanUrlLabel")}</div>
              <div className="font-mono text-zinc-900 dark:text-zinc-100">{effectiveLanUrl}</div>
            </div>
          </div>

          {status?.peerJoinCommand && (
            <div className="space-y-1">
              <div className="flex items-center justify-between gap-2 text-[11px] text-emerald-800 dark:text-emerald-300">
                <span>{t("localHub.peerGuideHint")}</span>
                <Button size="sm" variant="ghost" data-testid="local-hub-copy-join-cmd" onClick={() => void copyText("peerCmd", status.peerJoinCommand!)}>
                  {copiedKey === "peerCmd" ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}
                  <span>{copiedKey === "peerCmd" ? t("common.copied") : t("localHub.copyCommand")}</span>
                </Button>
              </div>
              <pre className="overflow-x-auto rounded-lg bg-zinc-950 px-3 py-2 font-mono text-[11.5px] text-emerald-300">
                {status.peerJoinCommand}
              </pre>
            </div>
          )}
        </div>
      )}
    </div>
  )
}

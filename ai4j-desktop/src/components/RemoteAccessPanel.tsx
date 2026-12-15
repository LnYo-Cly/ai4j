import {
  Check, ChevronDown, Copy, Globe, Link2, Loader2, Lock, QrCode, Radio,
  RefreshCw, ShieldCheck, Smartphone, Trash2, Wifi,
} from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  LabeledField, SETTINGS_CARD_CLS, SettingsAlert, SettingsRow, SettingsSectionHeader, toErrMsg, useBusyAction,
} from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"
import {
  DEFAULT_REMOTE_STATUS,
  describeImChannel,
  emitRemoteStatusChanged,
  extractHostLabel,
  formatPairingCountdown,
  resolveActiveEndpoint,
} from "@/lib/remoteAccessHelpers"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { ChannelReceiverHealth, RemoteAccessStatus, RemotePairedDevice, RemotePairingCreateResponse } from "@/types"
import { qrToSvgData } from "@/utils/qrSvg"

export interface RemoteAccessPanelProps {
  client: DesktopDaemonClient
  connected?: boolean
  onStatusChange?: (status: RemoteAccessStatus) => void
  onToast?: (message: string) => void
}

const CH_STYLE = {
  connected: { dot: "bg-emerald-500", text: "text-emerald-700 dark:text-emerald-300", card: "border-emerald-500/25 bg-emerald-500/5", key: "settingsView.remote.channelConnected" },
  connecting: { dot: "bg-amber-500 animate-pulse", text: "text-amber-700 dark:text-amber-300", card: "border-amber-500/25 bg-amber-500/5", key: "settingsView.remote.channelConnecting" },
  reconnecting: { dot: "bg-amber-500 animate-pulse", text: "text-amber-700 dark:text-amber-300", card: "border-amber-500/25 bg-amber-500/5", key: "settingsView.remote.channelReconnecting" },
  error: { dot: "bg-rose-500", text: "text-rose-700 dark:text-rose-300", card: "border-rose-500/25 bg-rose-500/5", key: "settingsView.remote.channelError" },
  disconnected: { dot: "bg-[var(--ai4j-text-dim)]", text: "text-[var(--ai4j-text-muted)]", card: "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]", key: "settingsView.remote.channelDisconnected" },
} as const

const resolveChStyle = (st: string) => {
  const l = (st || "").toLowerCase()
  return l === "connected" || l === "online" || l === "running"
    ? CH_STYLE.connected
    : l === "connecting" || l === "reconnecting"
      ? CH_STYLE[l]
      : l === "error" || l === "failed"
        ? CH_STYLE.error
        : CH_STYLE.disconnected
}

const isChConnected = (st: string) => {
  const l = (st || "").toLowerCase()
  return l === "connected" || l === "online" || l === "running"
}

export function RemoteAccessPanel({ client, connected = true, onStatusChange, onToast }: RemoteAccessPanelProps) {
  const { t } = useTranslation()
  const [data, setData] = useState({
    loading: true,
    status: DEFAULT_REMOTE_STATUS,
    devices: [] as RemotePairedDevice[],
    channels: [] as ChannelReceiverHealth[],
  })
  const [netDraft, setNetDraft] = useState({ publicUrl: "", allowedHosts: "" })
  const [networkExpanded, setNetworkExpanded] = useState(false)
  const [pairing, setPairing] = useState<RemotePairingCreateResponse | null>(null)
  const [revokeTarget, setRevokeTarget] = useState<RemotePairedDevice | null>(null)
  const [nowMs, setNowMs] = useState(() => Date.now())
  const [copiedText, setCopiedText] = useState<string | null>(null)
  const prevDeviceCountRef = useRef<number | null>(null)
  const { busyKey, errorMsg, setErrorMsg, runAction } = useBusyAction()

  const syncStatus = useCallback((status: RemoteAccessStatus) => {
    setData((p) => ({ ...p, status }))
    onStatusChange?.(status)
    emitRemoteStatusChanged(status)
  }, [onStatusChange])

  const refreshAll = useCallback(async () => {
    setData((p) => ({ ...p, loading: true }))
    setErrorMsg(null)
    try {
      const [status, devRes, chRes] = await Promise.all([
        client.getRemoteStatus(),
        client.listRemoteDevices(),
        client.listRemoteChannels(),
      ])
      const devices = devRes.devices ?? []
      prevDeviceCountRef.current = devices.length
      setData({ loading: false, status, devices, channels: chRes.channels ?? [] })
      onStatusChange?.(status)
      emitRemoteStatusChanged(status)
      setNetDraft({ publicUrl: status.publicUrl ?? "", allowedHosts: (status.allowedHosts ?? []).join(", ") })
    } catch (err) {
      setErrorMsg(toErrMsg(err))
      setData((p) => ({ ...p, loading: false }))
    }
  }, [client, onStatusChange, setErrorMsg])

  useEffect(() => { void refreshAll() }, [refreshAll])

  useEffect(() => {
    if (!pairing) return
    setNowMs(Date.now())
    const timer = window.setInterval(() => setNowMs(Date.now()), 1000)
    return () => window.clearInterval(timer)
  }, [pairing])

  const remainingMs = pairing ? pairing.expiresAtEpochMs - nowMs : 0
  const isQrExpired = Boolean(pairing && remainingMs <= 0)
  const { status, devices, channels, loading } = data

  // Poll devices while QR code is active and unexpired so freshly paired phones appear live
  useEffect(() => {
    if (!connected || !status.enabled || !pairing || isQrExpired) return
    const timer = window.setInterval(() => {
      void Promise.all([client.getRemoteStatus(), client.listRemoteDevices()]).then(([nextStatus, devRes]) => {
        const nextDevices = devRes.devices ?? []
        const prev = prevDeviceCountRef.current
        if (prev !== null && nextDevices.length > prev) {
          onToast?.(t("settingsView.remote.pairedSuccessToast"))
        }
        prevDeviceCountRef.current = nextDevices.length
        setData((p) => ({ ...p, status: nextStatus, devices: nextDevices }))
        onStatusChange?.(nextStatus)
        emitRemoteStatusChanged(nextStatus)
      }).catch(() => {})
    }, 3000)
    return () => window.clearInterval(timer)
  }, [client, connected, status.enabled, pairing, isQrExpired, onStatusChange, onToast, t])

  const qrSvg = useMemo(() => {
    const payload = (pairing?.qrPayload || pairing?.pairUrl || "").trim()
    if (!payload) return null
    try { return qrToSvgData(payload, { margin: 4, ecLevel: "M" }) } catch { return null }
  }, [pairing])

  const savedPublicUrl = (status.publicUrl ?? "").trim()
  const savedAllowedHosts = (status.allowedHosts ?? []).join(", ").trim()
  const isNetworkDirty = netDraft.publicUrl.trim() !== savedPublicUrl || netDraft.allowedHosts.trim() !== savedAllowedHosts
  const endpoint = resolveActiveEndpoint(status)
  const endpointSummary = endpoint.kind === "tunnel" && endpoint.host
    ? t("settingsView.remote.summaryTunnel", { host: endpoint.host })
    : endpoint.kind === "lan" && endpoint.host
      ? t("settingsView.remote.summaryLan", { host: endpoint.host })
      : t("settingsView.remote.summaryDefault")
  const connectedChannelCount = useMemo(() => channels.filter((c) => isChConnected(c.status)).length, [channels])

  const handleCopy = (text: string, label?: string) => {
    void navigator.clipboard?.writeText(text)
    setCopiedText(text)
    if (label) onToast?.(label)
    window.setTimeout(() => setCopiedText((cur) => (cur === text ? null : cur)), 1800)
  }

  const handleToggleEnabled = (enabled: boolean) => runAction("toggle", async () => {
    syncStatus(await client.updateRemoteConfig({ enabled }))
    if (!enabled) setPairing(null)
    onToast?.(t("settingsView.remote.configSaved"))
  })

  const handleEnableAndPair = () => runAction("enable-pair", async () => {
    const updated = await client.updateRemoteConfig({ enabled: true })
    syncStatus(updated)
    setPairing(await client.createRemotePairing({ ttlSeconds: 300 }))
    setNowMs(Date.now())
  })

  const handleGenerateQr = () => runAction("qr", async () => {
    setPairing(await client.createRemotePairing({ ttlSeconds: 300 }))
    setNowMs(Date.now())
    void client.getRemoteStatus().then(syncStatus)
  })

  const handleSaveNetworkConfig = () => runAction("config", async () => {
    const allowedHosts = netDraft.allowedHosts.split(/[,\n]/).map((s) => s.trim()).filter(Boolean)
    const updated = await client.updateRemoteConfig({
      enabled: status.enabled,
      publicUrl: netDraft.publicUrl.trim(),
      allowedHosts,
    })
    syncStatus(updated)
    setNetDraft({ publicUrl: updated.publicUrl ?? "", allowedHosts: (updated.allowedHosts ?? []).join(", ") })
    onToast?.(t("settingsView.remote.configSaved"))
  })

  const handleResetNetworkDraft = () => {
    setNetDraft({ publicUrl: status.publicUrl ?? "", allowedHosts: (status.allowedHosts ?? []).join(", ") })
  }

  const handleConfirmRevoke = () => {
    const dev = revokeTarget
    if (!dev) return
    return runAction(`revoke:${dev.deviceId}`, async () => {
      await client.revokeRemoteDevice(dev.deviceId)
      setData((p) => {
        const nextDevices = p.devices.filter((d) => d.deviceId !== dev.deviceId)
        prevDeviceCountRef.current = nextDevices.length
        return { ...p, devices: nextDevices }
      })
      setRevokeTarget(null)
      onToast?.(t("settingsView.remote.deviceRevoked", { name: dev.deviceName || dev.deviceId }))
      void client.getRemoteStatus().then(syncStatus)
    })
  }

  return (
    <div data-testid="remote-access-panel" className="space-y-5">
      <SettingsSectionHeader
        icon={<Smartphone className="h-4 w-4 text-[var(--ai4j-accent)]" />}
        title={t("settingsView.remote.title")}
        actions={
          <Button variant="ghost" size="sm" disabled={loading} onClick={() => void refreshAll()}>
            <RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />
            <span>{t("common.refresh")}</span>
          </Button>
        }
      />

      {!connected && <SettingsAlert tone="warning">{t("settingsView.remote.offlineNotice")}</SettingsAlert>}
      {errorMsg && <SettingsAlert tone="danger">{errorMsg}</SettingsAlert>}

      {/* Primary Hero: Mobile Remote Access + Instant QR Pairing */}
      <div className={SETTINGS_CARD_CLS}>
        <SettingsRow
          title={t("settingsView.remote.toggleLabel")}
          badge={
            <span
              className={cn(
                "inline-flex items-center gap-1 rounded-full border px-2 py-0.5 font-mono text-xs font-normal",
                status.enabled
                  ? "border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300"
                  : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]",
              )}
            >
              {status.enabled ? <ShieldCheck className="h-3 w-3" /> : <Lock className="h-3 w-3" />}
              <span>
                {status.enabled
                  ? (status.port > 0 ? t("settingsView.remote.badgeEnabled", { port: status.port }) : t("settingsView.remote.badgeEnabledNoPort"))
                  : t("settingsView.remote.badgeLocalOnly")}
              </span>
            </span>
          }
          control={
            <Switch
              checked={status.enabled}
              disabled={busyKey === "toggle" || busyKey === "enable-pair" || !connected}
              onCheckedChange={(next) => void handleToggleEnabled(next)}
            />
          }
        />

        {!status.enabled ? (
          <div className="mb-1 flex flex-wrap items-center justify-between gap-4 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-4">
            <div className="flex min-w-[200px] flex-1 items-center gap-3">
              <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]">
                <QrCode className="h-5 w-5" />
              </div>
              <div className="min-w-0">
                <div className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">{t("settingsView.remote.pairHeroTitle")}</div>
                <div className="mt-0.5 text-xs text-[var(--ai4j-text-muted)]">{t("settingsView.remote.pairHeroHint")}</div>
              </div>
            </div>
            <Button
              type="button"
              variant="primary"
              size="sm"
              data-testid="remote-enable-and-pair"
              disabled={busyKey === "enable-pair" || busyKey === "toggle" || !connected}
              onClick={() => void handleEnableAndPair()}
            >
              {busyKey === "enable-pair" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <QrCode className="h-3.5 w-3.5" />}
              <span>{t(busyKey === "enable-pair" ? "settingsView.remote.enablingAndPairing" : "settingsView.remote.enableAndPair")}</span>
            </Button>
          </div>
        ) : !pairing ? (
          <div className="mb-1 flex flex-wrap items-center justify-between gap-4 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-4">
            <div className="flex min-w-[200px] flex-1 items-center gap-3">
              <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl bg-emerald-500/10 text-emerald-600 dark:text-emerald-400">
                <QrCode className="h-5 w-5" />
              </div>
              <div className="min-w-0">
                <div className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">{t("settingsView.remote.readyToPair")}</div>
                {endpoint.host && <div className="mt-0.5 font-mono text-xs text-[var(--ai4j-text-muted)]">{endpointSummary}</div>}
              </div>
            </div>
            <Button
              type="button"
              variant="primary"
              size="sm"
              data-testid="remote-generate-qr"
              disabled={busyKey === "qr" || !connected}
              onClick={() => void handleGenerateQr()}
            >
              {busyKey === "qr" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <QrCode className="h-3.5 w-3.5" />}
              <span>{t(busyKey === "qr" ? "settingsView.remote.generatingQr" : "settingsView.remote.generateQr")}</span>
            </Button>
          </div>
        ) : (
          <div className="mb-1 flex flex-col items-center gap-5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-4 sm:flex-row">
            {qrSvg && (
              <div className="relative shrink-0 rounded-2xl bg-white p-3 shadow-xs ring-1 ring-[var(--ai4j-border-default)]">
                <svg
                  data-testid="remote-pairing-qr"
                  width={152}
                  height={152}
                  viewBox={`0 0 ${qrSvg.viewBoxSize} ${qrSvg.viewBoxSize}`}
                  shapeRendering="crispEdges"
                  aria-label={t("settingsView.remote.qrSectionTitle")}
                  className={cn("block h-[152px] w-[152px] transition-opacity", isQrExpired && "opacity-25 grayscale")}
                >
                  <rect width={qrSvg.viewBoxSize} height={qrSvg.viewBoxSize} fill="white" />
                  <path d={qrSvg.path} fill="black" />
                </svg>
                {isQrExpired && (
                  <button
                    type="button"
                    disabled={busyKey === "qr" || !connected}
                    onClick={() => void handleGenerateQr()}
                    className="absolute inset-0 flex flex-col items-center justify-center gap-1 rounded-2xl bg-white/75 text-xs font-medium text-neutral-900 backdrop-blur-[1px] hover:bg-white/85 cursor-pointer"
                  >
                    <RefreshCw className={cn("h-4 w-4", busyKey === "qr" && "animate-spin")} />
                    <span>{t("settingsView.remote.refreshQr")}</span>
                  </button>
                )}
              </div>
            )}
            <div className="min-w-0 flex-1 space-y-2.5 text-center sm:text-left">
              <div className="flex flex-wrap items-center justify-center gap-2 sm:justify-start">
                <span className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">{t("settingsView.remote.scanWithPhone")}</span>
                <span className={cn("inline-flex items-center rounded-full border px-2 py-0.5 font-mono text-xs font-medium", isQrExpired ? "border-rose-500/30 bg-rose-500/10 text-rose-600 dark:text-rose-400" : "border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-400")}>
                  {isQrExpired ? t("settingsView.remote.qrExpired") : t("settingsView.remote.qrExpiresIn", { time: formatPairingCountdown(remainingMs) })}
                </span>
              </div>
              <div title={pairing.pairUrl} className="truncate rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 py-1.5 font-mono text-xs text-[var(--ai4j-text-secondary)]">
                {pairing.pairUrl}
              </div>
              <div className="flex flex-wrap items-center justify-center gap-2 sm:justify-start">
                <Button variant="outline" size="sm" onClick={() => handleCopy(pairing.pairUrl, t("settingsView.remote.pairUrlCopied"))}>
                  {copiedText === pairing.pairUrl ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <Link2 className="h-3.5 w-3.5" />}
                  <span>{t(copiedText === pairing.pairUrl ? "common.copied" : "settingsView.remote.copyPairUrl")}</span>
                </Button>
                <Button variant="ghost" size="sm" disabled={busyKey === "qr" || !connected} onClick={() => void handleGenerateQr()}>
                  <RefreshCw className={cn("h-3.5 w-3.5", busyKey === "qr" && "animate-spin")} />
                  <span>{t("settingsView.remote.regenerateQr")}</span>
                </Button>
              </div>
            </div>
          </div>
        )}
      </div>

      {/* Paired Devices */}
      <div className={SETTINGS_CARD_CLS}>
        <div className="flex items-center justify-between py-3.5">
          <h3 className="flex items-center gap-2 text-[15px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
            <Smartphone className="h-4 w-4 text-[var(--ai4j-text-dim)]" />
            <span>{t("settingsView.remote.devicesTitle")}</span>
          </h3>
          <span className="rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-xs text-[var(--ai4j-text-muted)]">
            {t("settingsView.remote.devicesCount", { count: devices.length })}
          </span>
        </div>
        {devices.length === 0 ? (
          <div className="pb-3 text-xs text-[var(--ai4j-text-dim)]">{t("settingsView.remote.devicesEmpty")}</div>
        ) : (
          <div className="divide-y divide-[var(--ai4j-border-subtle)] rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5">
            {devices.map((dev) => (
              <div key={dev.deviceId} className="flex flex-wrap items-center justify-between gap-3 py-3">
                <div className="flex min-w-0 flex-1 items-center gap-3">
                  <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]">
                    <Smartphone className="h-4 w-4" />
                  </div>
                  <div className="min-w-0 flex-1">
                    <div className="flex items-center gap-2">
                      <span className="truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{dev.deviceName || dev.deviceId}</span>
                      {dev.remoteAddress && <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-xs text-[var(--ai4j-text-muted)]">{dev.remoteAddress}</span>}
                    </div>
                    <div className="mt-0.5 flex flex-wrap items-center gap-x-3 text-xs text-[var(--ai4j-text-dim)]">
                      <span>{t("settingsView.remote.deviceLastSeen", { time: formatRelativeTime(dev.lastSeenAtEpochMs) })}</span>
                      <span>{t("settingsView.remote.devicePairedAt", { time: formatRelativeTime(dev.pairedAtEpochMs) })}</span>
                    </div>
                  </div>
                </div>
                <Button
                  type="button"
                  variant="ghost"
                  size="sm"
                  disabled={busyKey === `revoke:${dev.deviceId}`}
                  onClick={() => setRevokeTarget(dev)}
                  className="text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-danger-soft)] hover:text-[var(--ai4j-danger)]"
                >
                  <Trash2 className="h-3.5 w-3.5" />
                  <span>{t(busyKey === `revoke:${dev.deviceId}` ? "settingsView.remote.revokingDevice" : "settingsView.remote.revokeDevice")}</span>
                </Button>
              </div>
            ))}
          </div>
        )}
      </div>

      {/* Collapsible Advanced Network & Tunnel */}
      <div className={SETTINGS_CARD_CLS}>
        <button
          type="button"
          data-testid="remote-advanced-network-toggle"
          aria-expanded={networkExpanded}
          onClick={() => setNetworkExpanded((v) => !v)}
          className="flex w-full items-center justify-between gap-3 py-3.5 text-left transition-colors hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          <span className="flex items-center gap-2 text-[15px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
            <Globe className="h-4 w-4 text-[var(--ai4j-text-dim)]" />
            <span>{t("settingsView.remote.advancedNetworkTitle")}</span>
          </span>
          <span className="flex items-center gap-2 text-xs text-[var(--ai4j-text-muted)]">
            <span className="rounded-md bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono">{endpointSummary}</span>
            <ChevronDown className={cn("h-4 w-4 text-[var(--ai4j-text-dim)] transition-transform duration-200", networkExpanded && "rotate-180")} />
          </span>
        </button>

        {networkExpanded && (
          <div data-testid="remote-advanced-network-content" className="space-y-3.5 pb-2 pt-1">
            <LabeledField
              label={
                <span className="inline-flex items-center gap-1.5">
                  <Wifi className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                  <span>{t("settingsView.remote.lanUrlsLabel")}</span>
                </span>
              }
            >
              {status.lanUrls?.length ? (
                <div className="flex flex-wrap gap-1.5">
                  {status.lanUrls.map((url, idx) => (
                    <button
                      key={url}
                      type="button"
                      onClick={() => handleCopy(url, t("common.copied"))}
                      className="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1 font-mono text-xs text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-accent)] cursor-pointer"
                    >
                      <span>{extractHostLabel(url) || url}</span>
                      {idx === 0 && !savedPublicUrl && (
                        <span className="rounded bg-[var(--ai4j-accent-soft)] px-1 py-0.25 font-sans text-xs font-medium text-[var(--ai4j-accent-text)]">
                          {t("settingsView.remote.lanPrimaryTag")}
                        </span>
                      )}
                      {copiedText === url ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3 opacity-60" />}
                    </button>
                  ))}
                </div>
              ) : (
                <p className="text-xs text-[var(--ai4j-text-dim)]">{t("settingsView.remote.lanUrlsEmpty")}</p>
              )}
            </LabeledField>

            <LabeledField label={t("settingsView.remote.publicUrlLabel")}>
              <Input
                type="url"
                value={netDraft.publicUrl}
                onChange={(e) => setNetDraft((p) => ({ ...p, publicUrl: e.target.value }))}
                placeholder={t("settingsView.remote.publicUrlPlaceholder")}
                className="font-mono text-xs"
              />
            </LabeledField>

            <LabeledField label={t("settingsView.remote.allowedHostsLabel")}>
              <Input
                type="text"
                value={netDraft.allowedHosts}
                onChange={(e) => setNetDraft((p) => ({ ...p, allowedHosts: e.target.value }))}
                placeholder={t("settingsView.remote.allowedHostsPlaceholder")}
                className="font-mono text-xs"
              />
            </LabeledField>

            <div className="flex items-center justify-end gap-2 pt-1">
              {isNetworkDirty && (
                <Button type="button" variant="ghost" size="sm" disabled={busyKey === "config"} onClick={handleResetNetworkDraft}>
                  {t("settingsView.remote.resetConfig")}
                </Button>
              )}
              <Button
                type="button"
                variant={isNetworkDirty ? "primary" : "outline"}
                size="sm"
                disabled={!isNetworkDirty || busyKey === "config" || !connected}
                onClick={() => void handleSaveNetworkConfig()}
              >
                {t(busyKey === "config" ? "settingsView.remote.savingConfig" : "settingsView.remote.saveConfig")}
              </Button>
            </div>
          </div>
        )}
      </div>

      {/* IM Outbound Channels */}
      <div className={cn(SETTINGS_CARD_CLS, "pt-3.5")}>
        <div className="flex items-center justify-between">
          <h3 className="flex items-center gap-2 text-[15px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
            <Radio className="h-4 w-4 text-[var(--ai4j-text-dim)]" />
            <span>{t("settingsView.remote.channelsTitle")}</span>
          </h3>
          {channels.length > 0 && (
            <span className={cn("rounded-full px-2 py-0.5 font-mono text-xs", connectedChannelCount > 0 ? "bg-emerald-500/12 text-emerald-700 dark:text-emerald-300" : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]")}>
              {t("settingsView.remote.channelsConnectedCount", { connected: connectedChannelCount, total: channels.length })}
            </span>
          )}
        </div>
        {channels.length === 0 ? (
          <div className="mt-2 text-xs text-[var(--ai4j-text-dim)]">{t("settingsView.remote.channelsEmpty")}</div>
        ) : (
          <div className="mt-3 grid grid-cols-1 gap-2 sm:grid-cols-3">
            {channels.map((ch) => {
              const meta = resolveChStyle(ch.status)
              const desc = describeImChannel(ch.channelId)
              const label = desc.nameKey ? t(desc.nameKey) : desc.fallbackName
              const timeHint = ch.lastEventAt
                ? t("settingsView.remote.channelLastEvent", { time: formatRelativeTime(ch.lastEventAt) })
                : ch.lastConnectedAt
                  ? t("settingsView.remote.channelLastConnected", { time: formatRelativeTime(ch.lastConnectedAt) })
                  : null
              return (
                <div key={ch.channelId} title={ch.lastError || undefined} className={cn("flex flex-col gap-1.5 rounded-xl border px-3 py-2.5 text-xs", meta.card)}>
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex min-w-0 items-center gap-1.5">
                      <span className={cn("h-2 w-2 shrink-0 rounded-full", meta.dot)} />
                      <span className="truncate font-medium text-[var(--ai4j-text-primary)]">{label}</span>
                      {desc.protocol && (
                        <span className="rounded bg-[var(--ai4j-surface-2)] px-1 py-0.25 font-mono text-[11px] text-[var(--ai4j-text-dim)]">{desc.protocol}</span>
                      )}
                    </div>
                    <span className={cn("shrink-0 font-medium", meta.text)}>{t(meta.key)}</span>
                  </div>
                  {(timeHint || ch.lastError || ch.reconnectAttempts > 0) && (
                    <div className="flex flex-wrap items-center gap-x-2 text-xs text-[var(--ai4j-text-dim)]">
                      {timeHint && <span>{timeHint}</span>}
                      {ch.reconnectAttempts > 0 && <span>{t("settingsView.remote.channelReconnects", { count: ch.reconnectAttempts })}</span>}
                      {ch.lastError && <span className="truncate text-rose-600 dark:text-rose-400">{ch.lastError}</span>}
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        )}
      </div>

      {/* Confirm Device Revoke Dialog */}
      <Dialog open={Boolean(revokeTarget)} onOpenChange={(next) => { if (!next && !busyKey?.startsWith("revoke:")) setRevokeTarget(null) }}>
        <DialogContent className="max-w-[400px]">
          <DialogHeader>
            <DialogTitle>{t("settingsView.remote.revokeConfirmTitle")}</DialogTitle>
            <DialogDescription>
              {t("settingsView.remote.revokeConfirmDesc", { name: revokeTarget?.deviceName || revokeTarget?.deviceId || "" })}
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button type="button" variant="outline" size="sm" disabled={Boolean(busyKey?.startsWith("revoke:"))} onClick={() => setRevokeTarget(null)}>
              {t("common.cancel")}
            </Button>
            <Button type="button" variant="destructive" size="sm" disabled={Boolean(busyKey?.startsWith("revoke:"))} onClick={() => void handleConfirmRevoke()}>
              {busyKey?.startsWith("revoke:") && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              <span>{t("settingsView.remote.revokeDevice")}</span>
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}

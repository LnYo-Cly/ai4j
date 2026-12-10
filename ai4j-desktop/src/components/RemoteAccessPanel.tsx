import { Check, Copy, Globe, Link2, Lock, QrCode, Radio, RefreshCw, ShieldCheck, Smartphone, Trash2, Wifi } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { EmptyDashedBox, LabeledField, SETTINGS_CARD_CLS, SETTINGS_DIVIDE_CARD_CLS, SettingsAlert, SettingsRow, SettingsSectionHeader, toErrMsg, useBusyAction } from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { ChannelReceiverHealth, RemoteAccessStatus, RemotePairedDevice, RemotePairingCreateResponse } from "@/types"
import { qrToSvgData } from "@/utils/qrSvg"

export interface RemoteAccessPanelProps {
  client: DesktopDaemonClient; connected?: boolean; onStatusChange?: (status: RemoteAccessStatus) => void; onToast?: (message: string) => void
}

const DEFAULT_STATUS: RemoteAccessStatus = { enabled: false, bindHost: "127.0.0.1", port: 0, lanUrls: [], allowedHosts: [], pairingActive: false, pairedDeviceCount: 0 }
const formatCountdown = (ms: number) => {
  const s = Math.max(0, Math.ceil(ms / 1000))
  return `${String(Math.floor(s / 60)).padStart(2, "0")}:${String(s % 60).padStart(2, "0")}`
}
const formatChannelLabel = (id: string) => {
  const l = id.toLowerCase()
  return l.includes("feishu") || l.includes("lark") ? `Feishu WS (${id})` : l.includes("dingtalk") || l.includes("ding") ? `DingTalk Stream (${id})` : l.includes("telegram") || l.includes("tg") ? `Telegram Long-Polling (${id})` : id
}
const CH_STYLE = {
  connected: { dot: "bg-emerald-500", pill: "border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300", key: "settingsView.remote.channelConnected" },
  connecting: { dot: "bg-amber-500 animate-pulse", pill: "border-amber-500/30 bg-amber-500/10 text-amber-700 dark:text-amber-300", key: "settingsView.remote.channelConnecting" },
  reconnecting: { dot: "bg-amber-500 animate-pulse", pill: "border-amber-500/30 bg-amber-500/10 text-amber-700 dark:text-amber-300", key: "settingsView.remote.channelReconnecting" },
  error: { dot: "bg-rose-500", pill: "border-rose-500/30 bg-rose-500/10 text-rose-700 dark:text-rose-300", key: "settingsView.remote.channelError" },
  disconnected: { dot: "bg-[var(--ai4j-text-dim)]", pill: "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)]", key: "settingsView.remote.channelDisconnected" },
} as const
const resolveChStyle = (st: string) => {
  const l = (st || "").toLowerCase()
  return l === "connected" || l === "online" || l === "running" ? CH_STYLE.connected : l === "connecting" || l === "reconnecting" ? CH_STYLE[l] : l === "error" || l === "failed" ? CH_STYLE.error : CH_STYLE.disconnected
}

export function RemoteAccessPanel({ client, connected = true, onStatusChange, onToast }: RemoteAccessPanelProps) {
  const { t } = useTranslation()
  const [data, setData] = useState({ loading: true, status: DEFAULT_STATUS, devices: [] as RemotePairedDevice[], channels: [] as ChannelReceiverHealth[] })
  const [netDraft, setNetDraft] = useState({ publicUrl: "", allowedHosts: "" })
  const [pairing, setPairing] = useState<RemotePairingCreateResponse | null>(null)
  const [nowMs, setNowMs] = useState(() => Date.now())
  const [copiedText, setCopiedText] = useState<string | null>(null)
  const { busyKey, errorMsg, setErrorMsg, runAction } = useBusyAction()

  const syncStatus = useCallback((status: RemoteAccessStatus) => {
    setData((p) => ({ ...p, status }))
    onStatusChange?.(status)
  }, [onStatusChange])

  const refreshAll = useCallback(async () => {
    setData((p) => ({ ...p, loading: true }))
    setErrorMsg(null)
    try {
      const [status, devRes, chRes] = await Promise.all([client.getRemoteStatus(), client.listRemoteDevices(), client.listRemoteChannels()])
      setData({ loading: false, status, devices: devRes.devices ?? [], channels: chRes.channels ?? [] })
      onStatusChange?.(status)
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

  const qrSvg = useMemo(() => {
    const payload = (pairing?.qrPayload || pairing?.pairUrl || "").trim()
    if (!payload) return null
    try { return qrToSvgData(payload, { margin: 4, ecLevel: "M" }) } catch { return null }
  }, [pairing])

  const remainingMs = pairing ? pairing.expiresAtEpochMs - nowMs : 0
  const isQrExpired = Boolean(pairing && remainingMs <= 0)
  const { status, devices, channels, loading } = data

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
  const handleSaveNetworkConfig = () => runAction("config", async () => {
    const allowedHosts = netDraft.allowedHosts.split(/[,\n]/).map((s) => s.trim()).filter(Boolean)
    const updated = await client.updateRemoteConfig({ enabled: status.enabled, publicUrl: netDraft.publicUrl.trim(), allowedHosts })
    syncStatus(updated)
    setNetDraft({ publicUrl: updated.publicUrl ?? "", allowedHosts: (updated.allowedHosts ?? []).join(", ") })
    onToast?.(t("settingsView.remote.configSaved"))
  })
  const handleGenerateQr = () => runAction("qr", async () => {
    setPairing(await client.createRemotePairing({ ttlSeconds: 300 }))
    setNowMs(Date.now())
    void client.getRemoteStatus().then(syncStatus)
  })
  const handleRevokeDevice = (dev: RemotePairedDevice) => runAction(`revoke:${dev.deviceId}`, async () => {
    await client.revokeRemoteDevice(dev.deviceId)
    setData((p) => ({ ...p, devices: p.devices.filter((d) => d.deviceId !== dev.deviceId) }))
    onToast?.(t("settingsView.remote.deviceRevoked", { name: dev.deviceName || dev.deviceId }))
    void client.getRemoteStatus().then(syncStatus)
  })

  return (
    <div data-testid="remote-access-panel" className="space-y-4">
      <SettingsSectionHeader icon={<Smartphone className="h-4 w-4 text-[var(--ai4j-accent)]" />} title={t("settingsView.remote.title")} subtitle={t("settingsView.remote.subtitle")} actions={<Button variant="ghost" size="sm" disabled={loading} onClick={() => void refreshAll()}><RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} /><span>{t("common.refresh")}</span></Button>} />
      {!connected && <SettingsAlert tone="warning">{t("settingsView.remote.offlineNotice")}</SettingsAlert>}
      {errorMsg && <SettingsAlert tone="danger">{errorMsg}</SettingsAlert>}

      <div className={SETTINGS_DIVIDE_CARD_CLS}>
        <SettingsRow title={t("settingsView.remote.toggleLabel")} description={t("settingsView.remote.toggleDesc")} badge={<span className={cn("inline-flex items-center gap-1 rounded-full border px-2 py-0.5 font-mono text-[10.5px] font-normal", status.enabled ? "border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]")}>{status.enabled ? <ShieldCheck className="h-3 w-3" /> : <Lock className="h-3 w-3" />}<span>{status.enabled ? (status.port > 0 ? t("settingsView.remote.badgeEnabled", { host: status.bindHost || "0.0.0.0", port: status.port }) : t("settingsView.remote.badgeEnabledNoPort", { host: status.bindHost || "0.0.0.0" })) : t("settingsView.remote.badgeLocalOnly")}</span></span>} control={<Switch checked={status.enabled} disabled={busyKey === "toggle" || !connected} onCheckedChange={(next) => void handleToggleEnabled(next)} />} />
        <div className="space-y-3 px-5 py-4">
          <LabeledField label={<span className="inline-flex items-center gap-1.5 text-[12px] text-[var(--ai4j-text-primary)]"><Globe className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />{t("settingsView.remote.publicUrlLabel")}</span>}>
            <p className="text-[11.5px] text-[var(--ai4j-text-muted)]">{t("settingsView.remote.publicUrlDesc")}</p>
            <Input type="url" value={netDraft.publicUrl} onChange={(e) => setNetDraft((p) => ({ ...p, publicUrl: e.target.value }))} placeholder={t("settingsView.remote.publicUrlPlaceholder")} className="font-mono text-[12px]" />
          </LabeledField>
          <LabeledField label={t("settingsView.remote.allowedHostsLabel")}><Input type="text" value={netDraft.allowedHosts} onChange={(e) => setNetDraft((p) => ({ ...p, allowedHosts: e.target.value }))} placeholder={t("settingsView.remote.allowedHostsPlaceholder")} className="font-mono text-[11.5px]" /></LabeledField>
          <LabeledField label={<span className="inline-flex items-center gap-1.5"><Wifi className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />{t("settingsView.remote.lanUrlsLabel")}</span>}>
            {status.lanUrls?.length ? (
              <div className="flex flex-wrap gap-1.5">{status.lanUrls.map((url) => <button key={url} type="button" onClick={() => handleCopy(url, t("common.copied"))} className="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1 font-mono text-[11.5px] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-accent)] cursor-pointer"><span>{url}</span>{copiedText === url ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3 opacity-60" />}</button>)}</div>
            ) : <p className="text-[11.5px] text-[var(--ai4j-text-dim)]">{t("settingsView.remote.lanUrlsEmpty")}</p>}
          </LabeledField>
          <div className="flex justify-end"><Button variant="primary" size="sm" disabled={busyKey === "config" || !connected} onClick={() => void handleSaveNetworkConfig()}>{t(busyKey === "config" ? "settingsView.remote.savingConfig" : "settingsView.remote.saveConfig")}</Button></div>
        </div>
      </div>

      <div className={cn(SETTINGS_CARD_CLS, "p-5")}>
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="min-w-[200px] flex-1"><div className="flex items-center gap-1.5 text-[13px] font-medium text-[var(--ai4j-text-primary)]"><QrCode className="h-4 w-4 text-[var(--ai4j-accent)]" /><span>{t("settingsView.remote.qrSectionTitle")}</span></div><p className="mt-1 text-[11.5px] text-[var(--ai4j-text-muted)]">{t("settingsView.remote.qrSectionDesc")}</p></div>
          <Button variant="outline" size="sm" disabled={!status.enabled || busyKey === "qr" || !connected} onClick={() => void handleGenerateQr()}><QrCode className="h-3.5 w-3.5" /><span>{t(busyKey === "qr" ? "settingsView.remote.generatingQr" : pairing ? "settingsView.remote.regenerateQr" : "settingsView.remote.generateQr")}</span></Button>
        </div>
        {!status.enabled && <EmptyDashedBox className="mt-3 py-2 text-left text-[11.5px]">{t("settingsView.remote.enableFirstHint")}</EmptyDashedBox>}
        {pairing && (
          <div className="mt-4 flex flex-col items-center gap-4 rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4 sm:flex-row">
            {qrSvg && <div className={cn("shrink-0 rounded-2xl bg-white p-3 shadow-xs ring-1 ring-[var(--ai4j-border-default)]", isQrExpired && "opacity-35 grayscale")}><svg width={156} height={156} viewBox={`0 0 ${qrSvg.viewBoxSize} ${qrSvg.viewBoxSize}`} shapeRendering="crispEdges" aria-label={t("settingsView.remote.qrSectionTitle")} className="block h-[156px] w-[156px]"><rect width={qrSvg.viewBoxSize} height={qrSvg.viewBoxSize} fill="white" /><path d={qrSvg.path} fill="black" /></svg></div>}
            <div className="min-w-0 flex-1 space-y-2 text-center sm:text-left">
              <div className="inline-flex items-center rounded-full border border-[var(--ai4j-border-default)] px-2.5 py-0.5 font-mono text-[11px] font-medium"><span className={isQrExpired ? "text-rose-600 dark:text-rose-400" : "text-emerald-700 dark:text-emerald-400"}>{isQrExpired ? t("settingsView.remote.qrExpired") : t("settingsView.remote.qrExpiresIn", { time: formatCountdown(remainingMs) })}</span></div>
              <div className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 py-2 font-mono text-[11.5px] break-all text-[var(--ai4j-text-secondary)]">{pairing.pairUrl}</div>
              <Button variant="outline" size="sm" onClick={() => handleCopy(pairing.pairUrl, t("settingsView.remote.pairUrlCopied"))}>{copiedText === pairing.pairUrl ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <Link2 className="h-3.5 w-3.5" />}<span>{t(copiedText === pairing.pairUrl ? "common.copied" : "settingsView.remote.copyPairUrl")}</span></Button>
            </div>
          </div>
        )}
      </div>

      <div className={SETTINGS_CARD_CLS}>
        <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] px-5 py-3">
          <div className="flex items-center gap-2"><Smartphone className="h-4 w-4 text-[var(--ai4j-text-dim)]" /><span className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("settingsView.remote.devicesTitle")}</span></div>
          <span className="rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-muted)]">{t("settingsView.remote.devicesCount", { count: devices.length })}</span>
        </div>
        {devices.length === 0 ? <div className="px-5 py-5 text-center text-[12px] text-[var(--ai4j-text-dim)]">{t("settingsView.remote.devicesEmpty")}</div> : (
          <div className="divide-y divide-[var(--ai4j-border-subtle)]">
            {devices.map((dev) => (
              <div key={dev.deviceId} className="flex flex-wrap items-center justify-between gap-3 px-5 py-3">
                <div className="min-w-0 flex-1">
                  <div className="flex items-center gap-2"><span className="truncate text-[13px] font-medium text-[var(--ai4j-text-primary)]">{dev.deviceName || dev.deviceId}</span>{dev.remoteAddress && <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">{dev.remoteAddress}</span>}</div>
                  <div className="mt-0.5 flex flex-wrap items-center gap-x-3 text-[11.5px] text-[var(--ai4j-text-dim)]"><span>{t("settingsView.remote.devicePairedAt", { time: formatRelativeTime(dev.pairedAtEpochMs) })}</span><span>{t("settingsView.remote.deviceLastSeen", { time: formatRelativeTime(dev.lastSeenAtEpochMs) })}</span></div>
                </div>
                <Button variant="destructive" size="sm" disabled={busyKey === `revoke:${dev.deviceId}`} onClick={() => void handleRevokeDevice(dev)}><Trash2 className="h-3.5 w-3.5" /><span>{t(busyKey === `revoke:${dev.deviceId}` ? "settingsView.remote.revokingDevice" : "settingsView.remote.revokeDevice")}</span></Button>
              </div>
            ))}
          </div>
        )}
      </div>

      <div className={cn(SETTINGS_CARD_CLS, "p-5")}>
        <div className="flex items-center gap-2"><Radio className="h-4 w-4 text-[var(--ai4j-accent)]" /><span className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("settingsView.remote.channelsTitle")}</span></div>
        <p className="mt-1 text-[11.5px] text-[var(--ai4j-text-muted)]">{t("settingsView.remote.channelsDesc")}</p>
        {channels.length === 0 ? <EmptyDashedBox className="mt-3 py-2.5 text-left text-[11.5px]">{t("settingsView.remote.channelsEmpty")}</EmptyDashedBox> : (
          <div className="mt-3 flex flex-wrap gap-2">
            {channels.map((ch) => {
              const meta = resolveChStyle(ch.status)
              const timeHint = ch.lastEventAt ? t("settingsView.remote.channelLastEvent", { time: formatRelativeTime(ch.lastEventAt) }) : ch.lastConnectedAt ? t("settingsView.remote.channelLastConnected", { time: formatRelativeTime(ch.lastConnectedAt) }) : null
              return (
                <div key={ch.channelId} title={ch.lastError || undefined} className={cn("flex flex-col gap-1 rounded-xl border px-3 py-2 text-[11.5px]", meta.pill)}>
                  <div className="flex items-center gap-2"><span className={cn("h-2 w-2 shrink-0 rounded-full", meta.dot)} /><span className="font-medium">{formatChannelLabel(ch.channelId)}</span><span className="font-mono text-[10.5px] opacity-80">{t(meta.key)}</span>{ch.reconnectAttempts > 0 && <span className="rounded bg-black/5 px-1.5 font-mono text-[10px] dark:bg-white/10">{t("settingsView.remote.channelReconnects", { count: ch.reconnectAttempts })}</span>}</div>
                  {(timeHint || ch.lastError) && <div className="flex flex-wrap items-center gap-x-2 text-[10.5px] opacity-75">{timeHint && <span>{timeHint}</span>}{ch.lastError && <span className="max-w-[260px] truncate">{ch.lastError}</span>}</div>}
                </div>
              )
            })}
          </div>
        )}
      </div>
    </div>
  )
}

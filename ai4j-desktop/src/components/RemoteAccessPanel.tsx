import {
  AlertCircle,
  Check,
  Copy,
  Globe,
  Link2,
  Lock,
  QrCode,
  Radio,
  RefreshCw,
  ShieldCheck,
  Smartphone,
  Trash2,
  Wifi,
} from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { Button } from "@/components/ui/button"
import { Switch } from "@/components/ui/switch"
import { cn, formatRelativeTime } from "@/lib/utils"
import type {
  ChannelReceiverHealth,
  RemoteAccessStatus,
  RemotePairedDevice,
  RemotePairingCreateResponse,
} from "@/types"
import { qrToSvgData } from "@/utils/qrSvg"

interface RemoteAccessPanelProps {
  client: DesktopDaemonClient
  connected?: boolean
  onStatusChange?: (status: RemoteAccessStatus) => void
  onToast?: (message: string) => void
}

function formatCountdown(remainingMs: number): string {
  const totalSec = Math.max(0, Math.ceil(remainingMs / 1000))
  const mins = Math.floor(totalSec / 60)
  const secs = totalSec % 60
  return `${String(mins).padStart(2, "0")}:${String(secs).padStart(2, "0")}`
}

function formatChannelLabel(channelId: string): string {
  const lower = channelId.toLowerCase()
  if (lower.includes("feishu") || lower.includes("lark")) {
    return `Feishu WS (${channelId})`
  }
  if (lower.includes("dingtalk") || lower.includes("ding")) {
    return `DingTalk Stream (${channelId})`
  }
  if (lower.includes("telegram") || lower.includes("tg")) {
    return `Telegram Long-Polling (${channelId})`
  }
  return channelId
}

export function RemoteAccessPanel({
  client,
  connected = true,
  onStatusChange,
  onToast,
}: RemoteAccessPanelProps) {
  const { t } = useTranslation()

  const [loading, setLoading] = useState(true)
  const [status, setStatus] = useState<RemoteAccessStatus>({
    enabled: false,
    bindHost: "127.0.0.1",
    port: 0,
    lanUrls: [],
    allowedHosts: [],
    pairingActive: false,
    pairedDeviceCount: 0,
  })
  const [devices, setDevices] = useState<RemotePairedDevice[]>([])
  const [channels, setChannels] = useState<ChannelReceiverHealth[]>([])

  const [publicUrlDraft, setPublicUrlDraft] = useState("")
  const [allowedHostsDraft, setAllowedHostsDraft] = useState("")
  const [savingToggle, setSavingToggle] = useState(false)
  const [savingConfig, setSavingConfig] = useState(false)
  const [creatingQr, setCreatingQr] = useState(false)
  const [revokingId, setRevokingId] = useState<string | null>(null)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)

  const [pairing, setPairing] = useState<RemotePairingCreateResponse | null>(null)
  const [nowMs, setNowMs] = useState(() => Date.now())
  const [copiedText, setCopiedText] = useState<string | null>(null)

  const refreshAll = useCallback(async () => {
    setLoading(true)
    setErrorMsg(null)
    try {
      const [st, devRes, chRes] = await Promise.all([
        client.getRemoteStatus(),
        client.listRemoteDevices(),
        client.listRemoteChannels(),
      ])
      setStatus(st)
      onStatusChange?.(st)
      setPublicUrlDraft(st.publicUrl ?? "")
      setAllowedHostsDraft((st.allowedHosts ?? []).join(", "))
      setDevices(devRes.devices ?? [])
      setChannels(chRes.channels ?? [])
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setLoading(false)
    }
  }, [client, onStatusChange])

  useEffect(() => {
    void refreshAll()
  }, [refreshAll])

  // Countdown tick while pairing QR is visible
  useEffect(() => {
    if (!pairing) return
    setNowMs(Date.now())
    const timer = window.setInterval(() => {
      setNowMs(Date.now())
    }, 1000)
    return () => window.clearInterval(timer)
  }, [pairing])

  const qrSvg = useMemo(() => {
    if (!pairing) return null
    const payload = (pairing.qrPayload || pairing.pairUrl || "").trim()
    if (!payload) return null
    try {
      return qrToSvgData(payload, { margin: 4, ecLevel: "M" })
    } catch {
      return null
    }
  }, [pairing])

  const remainingMs = pairing ? pairing.expiresAtEpochMs - nowMs : 0
  const isQrExpired = Boolean(pairing && remainingMs <= 0)

  const handleCopy = (text: string, label?: string) => {
    void navigator.clipboard?.writeText(text)
    setCopiedText(text)
    if (label) onToast?.(label)
    window.setTimeout(() => {
      setCopiedText((cur) => (cur === text ? null : cur))
    }, 1800)
  }

  const handleToggleEnabled = async (next: boolean) => {
    setSavingToggle(true)
    setErrorMsg(null)
    try {
      const updated = await client.updateRemoteConfig({ enabled: next })
      setStatus(updated)
      onStatusChange?.(updated)
      if (!next) setPairing(null)
      onToast?.(t("settingsView.remote.configSaved"))
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setSavingToggle(false)
    }
  }

  const handleSaveNetworkConfig = async () => {
    setSavingConfig(true)
    setErrorMsg(null)
    try {
      const parsedHosts = allowedHostsDraft
        .split(/[,\n]/)
        .map((s) => s.trim())
        .filter(Boolean)
      const updated = await client.updateRemoteConfig({
        enabled: status.enabled,
        publicUrl: publicUrlDraft.trim(),
        allowedHosts: parsedHosts,
      })
      setStatus(updated)
      onStatusChange?.(updated)
      setPublicUrlDraft(updated.publicUrl ?? "")
      setAllowedHostsDraft((updated.allowedHosts ?? []).join(", "))
      onToast?.(t("settingsView.remote.configSaved"))
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setSavingConfig(false)
    }
  }

  const handleGenerateQr = async () => {
    setCreatingQr(true)
    setErrorMsg(null)
    try {
      const created = await client.createRemotePairing({ ttlSeconds: 300 })
      setPairing(created)
      setNowMs(Date.now())
      void client.getRemoteStatus().then((st) => {
        setStatus(st)
        onStatusChange?.(st)
      })
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setCreatingQr(false)
    }
  }

  const handleRevokeDevice = async (device: RemotePairedDevice) => {
    setRevokingId(device.deviceId)
    setErrorMsg(null)
    try {
      await client.revokeRemoteDevice(device.deviceId)
      setDevices((prev) => prev.filter((d) => d.deviceId !== device.deviceId))
      onToast?.(t("settingsView.remote.deviceRevoked", { name: device.deviceName || device.deviceId }))
      void client.getRemoteStatus().then((st) => {
        setStatus(st)
        onStatusChange?.(st)
      })
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setRevokingId(null)
    }
  }

  const channelStatusMeta = (st: string) => {
    const lower = (st || "").toLowerCase()
    if (lower === "connected" || lower === "online" || lower === "running") {
      return {
        dot: "bg-emerald-500",
        pill: "border-emerald-200/80 bg-emerald-50/75 text-emerald-700 dark:border-emerald-900/60 dark:bg-emerald-500/12 dark:text-emerald-300",
        label: t("settingsView.remote.channelConnected"),
      }
    }
    if (lower === "connecting") {
      return {
        dot: "bg-amber-400 animate-pulse",
        pill: "border-amber-200/80 bg-amber-50/75 text-amber-700 dark:border-amber-900/60 dark:bg-amber-500/12 dark:text-amber-300",
        label: t("settingsView.remote.channelConnecting"),
      }
    }
    if (lower === "reconnecting") {
      return {
        dot: "bg-amber-500 animate-pulse",
        pill: "border-amber-200/80 bg-amber-50/75 text-amber-700 dark:border-amber-900/60 dark:bg-amber-500/12 dark:text-amber-300",
        label: t("settingsView.remote.channelReconnecting"),
      }
    }
    if (lower === "error" || lower === "failed") {
      return {
        dot: "bg-rose-500",
        pill: "border-rose-200/80 bg-rose-50/75 text-rose-700 dark:border-rose-900/60 dark:bg-rose-500/12 dark:text-rose-300",
        label: t("settingsView.remote.channelError"),
      }
    }
    return {
      dot: "bg-zinc-400",
      pill: "border-zinc-200/80 bg-zinc-50 text-zinc-600 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-400",
      label: t("settingsView.remote.channelDisconnected"),
    }
  }

  return (
    <div className="space-y-4">
      {/* Header */}
      <div className="flex flex-wrap items-start justify-between gap-3 px-1">
        <div className="min-w-0 flex-1">
          <div className="flex items-center gap-2">
            <Smartphone className="h-4 w-4 text-blue-500 dark:text-blue-400" />
            <h2 className="text-[15px] font-semibold text-zinc-900 dark:text-zinc-100">
              {t("settingsView.remote.title")}
            </h2>
          </div>
          <p className="mt-1 text-[12px] leading-relaxed text-zinc-400">
            {t("settingsView.remote.subtitle")}
          </p>
        </div>
        <Button
          variant="ghost"
          size="sm"
          disabled={loading}
          onClick={() => void refreshAll()}
        >
          <RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />
          <span>{t("common.refresh")}</span>
        </Button>
      </div>

      {!connected && (
        <div className="flex items-center gap-2 rounded-xl border border-amber-200/90 bg-amber-50/75 px-3.5 py-2.5 text-[12px] text-amber-800 dark:border-amber-900/60 dark:bg-amber-500/12 dark:text-amber-300">
          <AlertCircle className="h-3.5 w-3.5 shrink-0" />
          <span>{t("settingsView.remote.offlineNotice")}</span>
        </div>
      )}

      {errorMsg && (
        <div className="flex items-center gap-2 rounded-xl border border-rose-200/90 bg-rose-50/80 px-3.5 py-2.5 text-[12px] text-rose-700 dark:border-rose-900/60 dark:bg-rose-500/12 dark:text-rose-300">
          <AlertCircle className="h-3.5 w-3.5 shrink-0" />
          <span className="min-w-0 flex-1 break-words">{errorMsg}</span>
        </div>
      )}

      {/* 1. Opt-in Toggle & Network / Tunnel Config */}
      <div className="divide-y divide-zinc-100 rounded-2xl border border-zinc-200/80 bg-white dark:divide-white/[0.06] dark:border-white/[0.07] dark:bg-[#161619]">
        {/* Toggle Row */}
        <div className="flex flex-wrap items-center justify-between gap-4 px-5 py-4">
          <div className="min-w-[200px] flex-1">
            <div className="flex flex-wrap items-center gap-2">
              <span className="text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
                {t("settingsView.remote.toggleLabel")}
              </span>
              {status.enabled ? (
                <span className="inline-flex items-center gap-1 rounded-full border border-emerald-200/90 bg-emerald-50/85 px-2 py-0.5 font-mono text-[10.5px] font-medium text-emerald-700 dark:border-emerald-900/60 dark:bg-emerald-500/15 dark:text-emerald-300">
                  <ShieldCheck className="h-3 w-3" />
                  <span>
                    {status.port > 0
                      ? t("settingsView.remote.badgeEnabled", {
                          host: status.bindHost || "0.0.0.0",
                          port: status.port,
                        })
                      : t("settingsView.remote.badgeEnabledNoPort", {
                          host: status.bindHost || "0.0.0.0",
                        })}
                  </span>
                </span>
              ) : (
                <span className="inline-flex items-center gap-1 rounded-full border border-zinc-200/90 bg-zinc-100/85 px-2 py-0.5 font-mono text-[10.5px] font-medium text-zinc-600 dark:border-zinc-700 dark:bg-zinc-800/80 dark:text-zinc-300">
                  <Lock className="h-3 w-3" />
                  <span>{t("settingsView.remote.badgeLocalOnly")}</span>
                </span>
              )}
            </div>
            <p className="mt-1 text-[11.5px] leading-relaxed text-zinc-400">
              {t("settingsView.remote.toggleDesc")}
            </p>
          </div>
          <Switch
            checked={status.enabled}
            disabled={savingToggle || !connected}
            onCheckedChange={(next) => void handleToggleEnabled(next)}
          />
        </div>

        {/* Public / Tunnel URL & LAN URLs */}
        <div className="space-y-3.5 px-5 py-4">
          <div className="space-y-1.5">
            <label className="flex items-center gap-1.5 text-[12.5px] font-medium text-zinc-800 dark:text-zinc-200">
              <Globe className="h-3.5 w-3.5 text-zinc-400" />
              <span>{t("settingsView.remote.publicUrlLabel")}</span>
            </label>
            <p className="text-[11.5px] text-zinc-400">
              {t("settingsView.remote.publicUrlDesc")}
            </p>
            <input
              type="url"
              value={publicUrlDraft}
              onChange={(e) => setPublicUrlDraft(e.target.value)}
              placeholder={t("settingsView.remote.publicUrlPlaceholder")}
              className="h-9 w-full rounded-xl bg-zinc-50 px-3 font-mono text-[12px] text-zinc-800 outline-none ring-1 ring-zinc-200/85 transition-colors placeholder:text-zinc-400 focus:bg-white focus:ring-blue-400/70 dark:bg-[#111114] dark:text-zinc-100 dark:placeholder:text-zinc-500 dark:ring-white/[0.09] dark:focus:bg-[#141418] dark:focus:ring-blue-500/60"
            />
          </div>

          <div className="space-y-1.5">
            <label className="block text-[12px] font-medium text-zinc-700 dark:text-zinc-300">
              {t("settingsView.remote.allowedHostsLabel")}
            </label>
            <input
              type="text"
              value={allowedHostsDraft}
              onChange={(e) => setAllowedHostsDraft(e.target.value)}
              placeholder={t("settingsView.remote.allowedHostsPlaceholder")}
              className="h-8 w-full rounded-xl bg-zinc-50 px-3 font-mono text-[11.5px] text-zinc-800 outline-none ring-1 ring-zinc-200/85 transition-colors placeholder:text-zinc-400 focus:bg-white focus:ring-blue-400/70 dark:bg-[#111114] dark:text-zinc-100 dark:placeholder:text-zinc-500 dark:ring-white/[0.09] dark:focus:bg-[#141418] dark:focus:ring-blue-500/60"
            />
          </div>

          <div className="space-y-1.5">
            <div className="flex items-center gap-1.5 text-[12px] font-medium text-zinc-700 dark:text-zinc-300">
              <Wifi className="h-3.5 w-3.5 text-zinc-400" />
              <span>{t("settingsView.remote.lanUrlsLabel")}</span>
            </div>
            {status.lanUrls && status.lanUrls.length > 0 ? (
              <div className="flex flex-wrap gap-1.5">
                {status.lanUrls.map((url) => {
                  const isCopied = copiedText === url
                  return (
                    <button
                      key={url}
                      type="button"
                      onClick={() => handleCopy(url, t("common.copied"))}
                      className="inline-flex items-center gap-1.5 rounded-lg border border-zinc-200/85 bg-zinc-50 px-2.5 py-1 font-mono text-[11.5px] text-zinc-700 transition-colors hover:border-blue-300 hover:bg-blue-50/50 hover:text-blue-700 dark:border-white/[0.08] dark:bg-zinc-900/70 dark:text-zinc-300 dark:hover:border-blue-800 dark:hover:text-blue-300 cursor-pointer"
                    >
                      <span>{url}</span>
                      {isCopied ? (
                        <Check className="h-3 w-3 text-emerald-500" />
                      ) : (
                        <Copy className="h-3 w-3 opacity-60" />
                      )}
                    </button>
                  )
                })}
              </div>
            ) : (
              <p className="text-[11.5px] text-zinc-400">{t("settingsView.remote.lanUrlsEmpty")}</p>
            )}
          </div>

          <div className="flex justify-end pt-1">
            <Button
              variant="primary"
              size="sm"
              disabled={savingConfig || !connected}
              onClick={() => void handleSaveNetworkConfig()}
            >
              {savingConfig
                ? t("settingsView.remote.savingConfig")
                : t("settingsView.remote.saveConfig")}
            </Button>
          </div>
        </div>
      </div>

      {/* 2. QR Code Pairing Card */}
      <div className="rounded-2xl border border-zinc-200/80 bg-white p-5 dark:border-white/[0.07] dark:bg-[#161619]">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="min-w-[200px] flex-1">
            <div className="flex items-center gap-1.5 text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
              <QrCode className="h-4 w-4 text-blue-500 dark:text-blue-400" />
              <span>{t("settingsView.remote.qrSectionTitle")}</span>
            </div>
            <p className="mt-1 text-[11.5px] leading-relaxed text-zinc-400">
              {t("settingsView.remote.qrSectionDesc")}
            </p>
          </div>
          <Button
            variant="outline"
            size="sm"
            disabled={!status.enabled || creatingQr || !connected}
            onClick={() => void handleGenerateQr()}
          >
            <QrCode className="h-3.5 w-3.5" />
            <span>
              {creatingQr
                ? t("settingsView.remote.generatingQr")
                : pairing
                  ? t("settingsView.remote.regenerateQr")
                  : t("settingsView.remote.generateQr")}
            </span>
          </Button>
        </div>

        {!status.enabled && (
          <p className="mt-3 rounded-xl border border-dashed border-zinc-200 bg-zinc-50/70 px-3.5 py-2.5 text-[11.5px] text-zinc-500 dark:border-white/[0.08] dark:bg-zinc-900/40 dark:text-zinc-400">
            {t("settingsView.remote.enableFirstHint")}
          </p>
        )}

        {pairing && (
          <div className="mt-4 flex flex-col items-center gap-4 rounded-2xl border border-zinc-200/80 bg-[#FAFAFB] p-4 sm:flex-row sm:items-center dark:border-white/[0.07] dark:bg-[#111114]">
            {qrSvg && (
              <div
                className={cn(
                  "shrink-0 rounded-2xl bg-white p-3 shadow-xs ring-1 ring-zinc-200/80 transition-opacity",
                  isQrExpired && "opacity-35 grayscale",
                )}
              >
                <svg
                  width={168}
                  height={168}
                  viewBox={`0 0 ${qrSvg.viewBoxSize} ${qrSvg.viewBoxSize}`}
                  shapeRendering="crispEdges"
                  aria-label={t("settingsView.remote.qrSectionTitle")}
                  className="block h-[168px] w-[168px]"
                >
                  <rect width={qrSvg.viewBoxSize} height={qrSvg.viewBoxSize} fill="#FFFFFF" />
                  <path d={qrSvg.path} fill="#111827" />
                </svg>
              </div>
            )}

            <div className="min-w-0 flex-1 space-y-2.5 text-center sm:text-left">
              <div className="inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 font-mono text-[11px] font-medium">
                {isQrExpired ? (
                  <span className="text-rose-600 dark:text-rose-400">
                    {t("settingsView.remote.qrExpired")}
                  </span>
                ) : (
                  <span className="text-emerald-700 dark:text-emerald-400">
                    {t("settingsView.remote.qrExpiresIn", {
                      time: formatCountdown(remainingMs),
                    })}
                  </span>
                )}
              </div>

              <div className="rounded-xl border border-zinc-200/85 bg-white px-3 py-2 font-mono text-[11.5px] break-all text-zinc-700 dark:border-white/[0.08] dark:bg-zinc-950/70 dark:text-zinc-300">
                {pairing.pairUrl}
              </div>

              <div className="flex flex-wrap items-center justify-center gap-2 sm:justify-start">
                <Button
                  variant="outline"
                  size="sm"
                  onClick={() =>
                    handleCopy(pairing.pairUrl, t("settingsView.remote.pairUrlCopied"))
                  }
                >
                  {copiedText === pairing.pairUrl ? (
                    <Check className="h-3.5 w-3.5 text-emerald-500" />
                  ) : (
                    <Link2 className="h-3.5 w-3.5" />
                  )}
                  <span>
                    {copiedText === pairing.pairUrl
                      ? t("common.copied")
                      : t("settingsView.remote.copyPairUrl")}
                  </span>
                </Button>
              </div>
            </div>
          </div>
        )}
      </div>

      {/* 3. Paired Devices List */}
      <div className="rounded-2xl border border-zinc-200/80 bg-white dark:border-white/[0.07] dark:bg-[#161619]">
        <div className="flex items-center justify-between border-b border-zinc-100 px-5 py-3.5 dark:border-white/[0.06]">
          <div className="flex items-center gap-2">
            <Smartphone className="h-4 w-4 text-zinc-400" />
            <span className="text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
              {t("settingsView.remote.devicesTitle")}
            </span>
          </div>
          <span className="rounded-full bg-zinc-100 px-2 py-0.5 font-mono text-[11px] text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
            {t("settingsView.remote.devicesCount", { count: devices.length })}
          </span>
        </div>

        {devices.length === 0 ? (
          <div className="px-5 py-6 text-center text-[12px] text-zinc-400">
            {t("settingsView.remote.devicesEmpty")}
          </div>
        ) : (
          <div className="divide-y divide-zinc-100 dark:divide-white/[0.06]">
            {devices.map((dev) => (
              <div
                key={dev.deviceId}
                className="flex flex-wrap items-center justify-between gap-3 px-5 py-3"
              >
                <div className="min-w-0 flex-1">
                  <div className="flex items-center gap-2">
                    <span className="truncate text-[13px] font-medium text-zinc-800 dark:text-zinc-100">
                      {dev.deviceName || dev.deviceId}
                    </span>
                    {dev.remoteAddress && (
                      <span className="rounded bg-zinc-100 px-1.5 py-0.5 font-mono text-[10.5px] text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
                        {dev.remoteAddress}
                      </span>
                    )}
                  </div>
                  <div className="mt-0.5 flex flex-wrap items-center gap-x-3 gap-y-0.5 text-[11.5px] text-zinc-400">
                    <span>
                      {t("settingsView.remote.devicePairedAt", {
                        time: formatRelativeTime(dev.pairedAtEpochMs),
                      })}
                    </span>
                    <span>
                      {t("settingsView.remote.deviceLastSeen", {
                        time: formatRelativeTime(dev.lastSeenAtEpochMs),
                      })}
                    </span>
                  </div>
                </div>
                <Button
                  variant="destructive"
                  size="sm"
                  disabled={revokingId === dev.deviceId}
                  onClick={() => void handleRevokeDevice(dev)}
                >
                  <Trash2 className="h-3.5 w-3.5" />
                  <span>
                    {revokingId === dev.deviceId
                      ? t("settingsView.remote.revokingDevice")
                      : t("settingsView.remote.revokeDevice")}
                  </span>
                </Button>
              </div>
            ))}
          </div>
        )}
      </div>

      {/* 4. IM Outbound Long-Connections Status */}
      <div className="rounded-2xl border border-zinc-200/80 bg-white p-5 dark:border-white/[0.07] dark:bg-[#161619]">
        <div className="flex items-center gap-2">
          <Radio className="h-4 w-4 text-indigo-500 dark:text-indigo-400" />
          <span className="text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
            {t("settingsView.remote.channelsTitle")}
          </span>
        </div>
        <p className="mt-1 text-[11.5px] leading-relaxed text-zinc-400">
          {t("settingsView.remote.channelsDesc")}
        </p>

        {channels.length === 0 ? (
          <p className="mt-3 rounded-xl border border-dashed border-zinc-200 bg-zinc-50/70 px-3.5 py-3 text-[11.5px] text-zinc-400 dark:border-white/[0.08] dark:bg-zinc-900/40">
            {t("settingsView.remote.channelsEmpty")}
          </p>
        ) : (
          <div className="mt-3 flex flex-wrap gap-2">
            {channels.map((ch) => {
              const meta = channelStatusMeta(ch.status)
              const timeHint = ch.lastEventAt
                ? t("settingsView.remote.channelLastEvent", {
                    time: formatRelativeTime(ch.lastEventAt),
                  })
                : ch.lastConnectedAt
                  ? t("settingsView.remote.channelLastConnected", {
                      time: formatRelativeTime(ch.lastConnectedAt),
                    })
                  : null
              return (
                <div
                  key={ch.channelId}
                  title={ch.lastError || undefined}
                  className={cn(
                    "flex flex-col gap-1 rounded-xl border px-3 py-2 text-[11.5px]",
                    meta.pill,
                  )}
                >
                  <div className="flex items-center gap-2">
                    <span className={cn("h-2 w-2 shrink-0 rounded-full", meta.dot)} />
                    <span className="font-medium">{formatChannelLabel(ch.channelId)}</span>
                    <span className="font-mono text-[10.5px] opacity-80">{meta.label}</span>
                    {ch.reconnectAttempts > 0 && (
                      <span className="rounded bg-black/5 px-1.5 py-0 font-mono text-[10px] dark:bg-white/10">
                        {t("settingsView.remote.channelReconnects", {
                          count: ch.reconnectAttempts,
                        })}
                      </span>
                    )}
                  </div>
                  {(timeHint || ch.lastError) && (
                    <div className="flex flex-wrap items-center gap-x-2 text-[10.5px] opacity-75">
                      {timeHint && <span>{timeHint}</span>}
                      {ch.lastError && <span className="truncate max-w-[260px]">{ch.lastError}</span>}
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        )}
      </div>
    </div>
  )
}

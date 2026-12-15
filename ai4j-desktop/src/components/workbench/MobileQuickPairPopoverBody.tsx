import { Check, ChevronRight, Link2, Loader2, QrCode, RefreshCw, Smartphone, WifiOff } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import {
  formatPairingCountdown,
  type RemotePairingClient,
  resolveActiveEndpoint,
} from "@/lib/remoteAccessHelpers"
import { cn } from "@/lib/utils"
import type { RemoteAccessStatus, RemotePairingCreateResponse } from "@/types"
import { qrToSvgData } from "@/utils/qrSvg"

export interface MobileQuickPairPopoverBodyProps {
  remoteClient: RemotePairingClient | null
  connected: boolean
  status: RemoteAccessStatus
  onStatusChange: (status: RemoteAccessStatus, broadcast?: boolean) => void
  onOpenRemoteSettings: () => void
  onToast?: (message: string) => void
}

export function MobileQuickPairPopoverBody({
  remoteClient,
  connected,
  status,
  onStatusChange,
  onOpenRemoteSettings,
  onToast,
}: MobileQuickPairPopoverBodyProps) {
  const { t } = useTranslation()
  const [pairing, setPairing] = useState<RemotePairingCreateResponse | null>(null)
  const [busy, setBusy] = useState<"load" | "enable" | "qr" | null>(null)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [nowMs, setNowMs] = useState(() => Date.now())
  const [copied, setCopied] = useState(false)
  const prevPairedCountRef = useRef<number | null>(status.pairedDeviceCount ?? 0)

  const generateQr = useCallback(async () => {
    if (!remoteClient) return
    setBusy("qr")
    setErrorMsg(null)
    try {
      const res = await remoteClient.createRemotePairing({ ttlSeconds: 300 })
      setPairing(res)
      setNowMs(Date.now())
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setBusy(null)
    }
  }, [remoteClient])

  // On open (mount): refresh remote status & auto-generate QR when already enabled
  useEffect(() => {
    if (!connected || !remoteClient) return
    let active = true
    setErrorMsg(null)
    setBusy("load")
    void remoteClient.getRemoteStatus().then(async (st) => {
      if (!active) return
      prevPairedCountRef.current = st.pairedDeviceCount ?? 0
      onStatusChange(st)
      if (!st.enabled) {
        setPairing(null)
        setBusy(null)
        return
      }
      setBusy("qr")
      try {
        const res = await remoteClient.createRemotePairing({ ttlSeconds: 300 })
        if (!active) return
        setPairing(res)
        setNowMs(Date.now())
      } catch (err) {
        if (active) setErrorMsg(err instanceof Error ? err.message : String(err))
      } finally {
        if (active) setBusy(null)
      }
    }).catch((err) => {
      if (!active) return
      setErrorMsg(err instanceof Error ? err.message : String(err))
      setBusy(null)
    })
    return () => { active = false }
  }, [connected, remoteClient, onStatusChange])

  useEffect(() => {
    if (!pairing) return
    setNowMs(Date.now())
    const timer = window.setInterval(() => setNowMs(Date.now()), 1000)
    return () => window.clearInterval(timer)
  }, [pairing])

  useEffect(() => {
    if (!connected || !remoteClient || !status.enabled || !pairing) return
    const timer = window.setInterval(() => {
      void remoteClient.getRemoteStatus().then((st) => {
        const prev = prevPairedCountRef.current
        const nextCount = st.pairedDeviceCount ?? 0
        if (prev !== null && nextCount > prev) {
          onToast?.(t("settingsView.remote.pairedSuccessToast"))
        }
        prevPairedCountRef.current = nextCount
        onStatusChange(st, true)
      }).catch(() => {})
    }, 3000)
    return () => window.clearInterval(timer)
  }, [connected, remoteClient, status.enabled, pairing, onStatusChange, onToast, t])

  const handleEnableAndPair = async () => {
    if (!remoteClient || !connected) return
    setBusy("enable")
    setErrorMsg(null)
    try {
      const updated = await remoteClient.updateRemoteConfig({ enabled: true })
      prevPairedCountRef.current = updated.pairedDeviceCount ?? 0
      onStatusChange(updated, true)
      const res = await remoteClient.createRemotePairing({ ttlSeconds: 300 })
      setPairing(res)
      setNowMs(Date.now())
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setBusy(null)
    }
  }

  const handleCopyLink = () => {
    if (!pairing?.pairUrl) return
    void navigator.clipboard?.writeText(pairing.pairUrl)
    setCopied(true)
    onToast?.(t("settingsView.remote.pairUrlCopied"))
    window.setTimeout(() => setCopied(false), 1800)
  }

  const qrSvg = useMemo(() => {
    const payload = (pairing?.qrPayload || pairing?.pairUrl || "").trim()
    if (!payload) return null
    try { return qrToSvgData(payload, { margin: 4, ecLevel: "M" }) } catch { return null }
  }, [pairing])

  const remainingMs = pairing ? pairing.expiresAtEpochMs - nowMs : 0
  const isQrExpired = Boolean(pairing && remainingMs <= 0)
  const endpoint = resolveActiveEndpoint(status)

  return (
    <>
      <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] px-3.5 py-2.5">
        <div className="flex items-center gap-2 text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
          <Smartphone className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
          <span>{t("settingsView.remote.quickPairTitle")}</span>
        </div>
        <span
          className={cn(
            "inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-xs font-medium",
            status.enabled
              ? "bg-emerald-500/12 text-emerald-700 dark:text-emerald-300"
              : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]",
          )}
        >
          <span className={cn("h-1.5 w-1.5 rounded-full", status.enabled ? "bg-emerald-500" : "bg-[var(--ai4j-text-dim)]")} />
          <span>{status.enabled ? t("settingsView.remote.badgeEnabledNoPort") : t("settingsView.remote.badgeLocalOnly")}</span>
        </span>
      </div>

      <div className="p-3.5">
        {errorMsg && (
          <div className="mb-3 rounded-lg border border-rose-500/30 bg-rose-500/10 px-2.5 py-1.5 text-xs text-rose-600 dark:text-rose-300">
            {errorMsg}
          </div>
        )}

        {!connected || !remoteClient ? (
          <div className="flex flex-col items-center gap-2 py-5 text-center text-xs text-[var(--ai4j-text-muted)]">
            <WifiOff className="h-5 w-5 text-[var(--ai4j-text-dim)]" />
            <span>{t("settingsView.remote.quickPairOffline")}</span>
          </div>
        ) : !status.enabled ? (
          <div className="flex flex-col items-center gap-3 py-2 text-center">
            <div className="flex h-11 w-11 items-center justify-center rounded-2xl bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]">
              <QrCode className="h-5 w-5" />
            </div>
            <div className="space-y-1">
              <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("settingsView.remote.pairHeroTitle")}</div>
              <p className="text-xs text-[var(--ai4j-text-muted)]">{t("settingsView.remote.quickPairLocalHint")}</p>
            </div>
            <Button
              type="button"
              variant="primary"
              size="sm"
              data-testid="mobile-quick-enable-pair"
              disabled={busy !== null}
              onClick={() => void handleEnableAndPair()}
              className="w-full"
            >
              {busy === "enable" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <QrCode className="h-3.5 w-3.5" />}
              <span>{t(busy === "enable" ? "settingsView.remote.enablingAndPairing" : "settingsView.remote.enableAndPair")}</span>
            </Button>
          </div>
        ) : (
          <div className="flex flex-col items-center gap-3">
            <div className="relative flex h-[176px] w-[176px] items-center justify-center rounded-2xl bg-white p-2.5 shadow-xs ring-1 ring-[var(--ai4j-border-default)]">
              {busy === "load" || busy === "qr" ? (
                <Loader2 className="h-5 w-5 animate-spin text-[var(--ai4j-text-dim)]" />
              ) : qrSvg ? (
                <svg
                  data-testid="mobile-quick-pair-qr"
                  width={156}
                  height={156}
                  viewBox={`0 0 ${qrSvg.viewBoxSize} ${qrSvg.viewBoxSize}`}
                  shapeRendering="crispEdges"
                  aria-label={t("settingsView.remote.qrSectionTitle")}
                  className={cn("block h-[156px] w-[156px] transition-opacity", isQrExpired && "opacity-25 grayscale")}
                >
                  <rect width={qrSvg.viewBoxSize} height={qrSvg.viewBoxSize} fill="white" />
                  <path d={qrSvg.path} fill="black" />
                </svg>
              ) : null}
              {isQrExpired && busy === null && (
                <button
                  type="button"
                  onClick={() => void generateQr()}
                  className="absolute inset-0 flex flex-col items-center justify-center gap-1 rounded-2xl bg-white/75 text-xs font-medium text-neutral-900 backdrop-blur-[1px] hover:bg-white/85 cursor-pointer"
                >
                  <RefreshCw className="h-4 w-4" />
                  <span>{t("settingsView.remote.refreshQr")}</span>
                </button>
              )}
            </div>

            <div className="w-full space-y-2">
              <div className="flex items-center justify-between gap-2">
                <span className={cn("font-mono text-xs font-medium", isQrExpired ? "text-rose-600 dark:text-rose-400" : "text-emerald-700 dark:text-emerald-400")}>
                  {pairing ? (isQrExpired ? t("settingsView.remote.qrExpiredShort") : t("settingsView.remote.qrExpiresIn", { time: formatPairingCountdown(remainingMs) })) : t("settingsView.remote.scanWithPhone")}
                </span>
                <div className="flex items-center gap-1">
                  <button
                    type="button"
                    disabled={busy !== null}
                    onClick={() => void generateQr()}
                    aria-label={t("settingsView.remote.refreshQr")}
                    className="inline-flex h-7 w-7 items-center justify-center rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-50 cursor-pointer"
                  >
                    <RefreshCw className={cn("h-3.5 w-3.5", busy === "qr" && "animate-spin")} />
                  </button>
                  <button
                    type="button"
                    disabled={!pairing?.pairUrl}
                    onClick={handleCopyLink}
                    className="inline-flex h-7 items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 text-xs font-medium text-[var(--ai4j-text-secondary)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-50 cursor-pointer"
                  >
                    {copied ? <Check className="h-3 w-3 text-emerald-500" /> : <Link2 className="h-3 w-3" />}
                    <span>{t(copied ? "common.copied" : "settingsView.remote.copyPairUrl")}</span>
                  </button>
                </div>
              </div>
              {endpoint.host && (
                <div className="truncate rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 py-1 text-center font-mono text-xs text-[var(--ai4j-text-muted)]">
                  {endpoint.host}
                </div>
              )}
            </div>
          </div>
        )}
      </div>

      <div className="flex items-center justify-between border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/60 px-3.5 py-2 text-xs">
        <span className="text-[var(--ai4j-text-muted)]">
          {status.pairedDeviceCount > 0
            ? t("settingsView.remote.quickPairPairedBadge", { count: status.pairedDeviceCount })
            : t("settingsView.remote.quickPairNoDevice")}
        </span>
        <button
          type="button"
          data-testid="mobile-quick-open-settings"
          onClick={onOpenRemoteSettings}
          className="inline-flex items-center gap-0.5 font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
        >
          <span>{t("settingsView.remote.quickPairManage")}</span>
          <ChevronRight className="h-3.5 w-3.5" />
        </button>
      </div>
    </>
  )
}

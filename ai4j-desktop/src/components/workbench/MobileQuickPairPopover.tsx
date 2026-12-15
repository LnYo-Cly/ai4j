import { Loader2, Smartphone } from "lucide-react"
import { lazy, Suspense, useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { Tip } from "@/components/ui/tooltip"
import {
  DEFAULT_REMOTE_STATUS,
  emitRemoteStatusChanged,
  isRemotePairingClient,
  REMOTE_STATUS_EVENT,
} from "@/lib/remoteAccessHelpers"
import { cn } from "@/lib/utils"
import type { RemoteAccessStatus } from "@/types"

const MobileQuickPairPopoverBody = lazy(() =>
  import("./MobileQuickPairPopoverBody").then((m) => ({ default: m.MobileQuickPairPopoverBody })),
)

export interface MobileQuickPairPopoverProps {
  daemonClient?: unknown
  connected: boolean
  sidebarOpen: boolean
  onOpenRemoteSettings: () => void
  onToast?: (message: string) => void
}

export function MobileQuickPairPopover({
  daemonClient,
  connected,
  sidebarOpen,
  onOpenRemoteSettings,
  onToast,
}: MobileQuickPairPopoverProps) {
  const { t } = useTranslation()
  const remoteClient = useMemo(() => (isRemotePairingClient(daemonClient) ? daemonClient : null), [daemonClient])
  const [popoverOpen, setPopoverOpen] = useState(false)
  const [status, setStatus] = useState<RemoteAccessStatus>(DEFAULT_REMOTE_STATUS)

  const handleStatusChange = useCallback((next: RemoteAccessStatus, broadcast = false) => {
    setStatus(next)
    if (broadcast) emitRemoteStatusChanged(next)
  }, [])

  useEffect(() => {
    if (!connected || !remoteClient) return
    let active = true
    void remoteClient.getRemoteStatus().then((st) => {
      if (active && st) setStatus(st)
    }).catch(() => {})
    return () => { active = false }
  }, [connected, remoteClient])

  useEffect(() => {
    if (typeof window === "undefined") return
    const onExternalStatus = (e: Event) => {
      const detail = (e as CustomEvent<RemoteAccessStatus>).detail
      if (detail) setStatus(detail)
    }
    window.addEventListener(REMOTE_STATUS_EVENT, onExternalStatus)
    return () => window.removeEventListener(REMOTE_STATUS_EVENT, onExternalStatus)
  }, [])

  const tooltipLabel = status.enabled && status.pairedDeviceCount > 0
    ? t("settingsView.remote.quickPairTooltipPaired", { count: status.pairedDeviceCount })
    : t("settingsView.remote.quickPairTooltip")

  const triggerBtn = (
    <button
      type="button"
      data-testid="nav-utility-mobile-pair"
      aria-label={t("settingsView.remote.quickPairTitle")}
      className={cn(
        "relative inline-flex shrink-0 items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer",
        sidebarOpen ? "h-[var(--ai4j-control-h)] w-[var(--ai4j-control-h)]" : "h-9 w-9",
        popoverOpen && "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]",
      )}
    >
      <Smartphone className="h-4 w-4 shrink-0" />
      {status.enabled && (
        <span
          data-testid="nav-utility-mobile-active-dot"
          className="absolute top-1.5 right-1.5 h-1.5 w-1.5 rounded-full bg-emerald-500 ring-2 ring-[var(--ai4j-surface-1)]"
        />
      )}
    </button>
  )

  return (
    <Popover open={popoverOpen} onOpenChange={setPopoverOpen}>
      <Tip content={tooltipLabel} side={sidebarOpen ? "top" : "right"}>
        <PopoverTrigger asChild>{triggerBtn}</PopoverTrigger>
      </Tip>
      {popoverOpen && (
        <PopoverContent
          data-testid="mobile-quick-pair-popover"
          side="right"
          align="end"
          sideOffset={10}
          className="w-[300px] overflow-hidden p-0"
        >
          <Suspense
            fallback={
              <div className="flex h-44 items-center justify-center">
                <Loader2 className="h-4 w-4 animate-spin text-[var(--ai4j-text-dim)]" />
              </div>
            }
          >
            <MobileQuickPairPopoverBody
              remoteClient={remoteClient}
              connected={connected}
              status={status}
              onStatusChange={handleStatusChange}
              onOpenRemoteSettings={() => {
                setPopoverOpen(false)
                onOpenRemoteSettings()
              }}
              onToast={onToast}
            />
          </Suspense>
        </PopoverContent>
      )}
    </Popover>
  )
}

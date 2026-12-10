import { X } from "lucide-react"
import type React from "react"
import { useEffect } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"

interface OverlayShellProps {
  open: boolean
  onClose: () => void
  ariaLabel: string
  backdropTestId: string
  containerClass?: string
  children: React.ReactNode
}

function MobileOverlayShell({ open, onClose, ariaLabel, backdropTestId, containerClass, children }: OverlayShellProps) {
  useEffect(() => {
    if (!open) return
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key !== "Escape") return
      e.preventDefault()
      onClose()
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [open, onClose])

  if (!open) return null
  return (
    <div className={cn("fixed inset-0 z-50 flex", containerClass)} role="dialog" aria-modal="true" aria-label={ariaLabel}>
      <div data-testid={backdropTestId} aria-hidden="true" onClick={onClose} className="fixed inset-0 bg-black/45 backdrop-blur-[1px] ai4j-fade-anim" />
      {children}
    </div>
  )
}

export function MobileSidebarDrawer({ open, onClose, children }: { open: boolean; onClose: () => void; children: React.ReactNode }) {
  const { t } = useTranslation()
  return (
    <MobileOverlayShell open={open} onClose={onClose} ariaLabel={t("mobile.openMenu")} backdropTestId="mobile-sidebar-backdrop">
      <div data-testid="mobile-sidebar-drawer" className="relative z-10 flex h-full max-w-[calc(100vw-48px)] shadow-2xl ai4j-mobile-drawer-in">{children}</div>
      <button type="button" data-testid="mobile-sidebar-close" onClick={onClose} aria-label={t("common.close")} className="relative z-10 mt-2.5 ml-2 flex h-9 w-9 shrink-0 cursor-pointer items-center justify-center rounded-full border border-white/15 bg-black/55 text-white shadow-md backdrop-blur-xs transition-colors hover:bg-black/75 active:scale-95">
        <X className="h-4 w-4" />
      </button>
    </MobileOverlayShell>
  )
}

export function MobileOverviewSheet({ open, onClose, children }: { open: boolean; onClose: () => void; children: React.ReactNode }) {
  const { t } = useTranslation()
  return (
    <MobileOverlayShell open={open} onClose={onClose} ariaLabel={t("overviewPanel.title")} backdropTestId="mobile-overview-backdrop" containerClass="flex-col justify-end">
      <div data-testid="mobile-overview-sheet" className="relative z-10 flex max-h-[88dvh] w-full flex-col overflow-hidden rounded-t-2xl border-t border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] pb-[env(safe-area-inset-bottom)] shadow-2xl ai4j-mobile-sheet-in">
        <div className="flex shrink-0 justify-center pt-2 pb-1"><span className="h-1 w-9 rounded-full bg-[var(--ai4j-border-strong)]" /></div>
        {children}
      </div>
    </MobileOverlayShell>
  )
}

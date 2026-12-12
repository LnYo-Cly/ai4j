import { Globe, Languages, MessageSquare, Moon, Sun } from "lucide-react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { AuthMethodsDiscoveryResponse, CenterFleetNodeRecord, PublicHarnessBoardResponse } from "@/api/centerTypes"
import { CenterOpsPanel } from "@/components/control-plane/CenterOpsPanel"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { toggleAppLanguage } from "@/i18n"

export { AppEntryGate, WebHostedWorkbenchReturnPill } from "@/components/control-plane/AppEntryGate"

export interface WebHostedHubShellProps {
  initialAuthDiscovery?: AuthMethodsDiscoveryResponse | null
  initialPublicBoard?: PublicHarnessBoardResponse | null
  onSwitchToWorkbench?: (node?: CenterFleetNodeRecord) => void
}

export function WebHostedHubShell({ initialAuthDiscovery = null, initialPublicBoard = null, onSwitchToWorkbench }: WebHostedHubShellProps) {
  const { t, i18n } = useTranslation()
  const [toast, setToast] = useState<string | null>(null)
  const [dark, setDark] = useState(() => typeof document !== "undefined" && document.documentElement.classList.contains("dark"))

  useEffect(() => {
    if (!toast) return
    const timer = window.setTimeout(() => setToast(null), 3200)
    return () => window.clearTimeout(timer)
  }, [toast])

  const handleToggleTheme = () => {
    const next = !dark
    setDark(next)
    if (typeof document !== "undefined") {
      const root = document.documentElement
      root.classList.toggle("dark", next)
      root.dataset.mode = next ? "dark" : "light"
      root.style.colorScheme = next ? "dark" : "light"
      root.style.removeProperty("--ai4j-surface-0")
      root.style.removeProperty("--ai4j-text-primary")
      root.style.removeProperty("background-color")
      root.style.removeProperty("color")
    }
    try {
      window.localStorage.setItem("ai4j-desktop-theme", next ? "dark" : "light")
    } catch {
      // ignore storage errors
    }
  }

  return (
    <div data-testid="web-hosted-hub-shell" className="flex h-[100dvh] w-screen flex-col overflow-hidden bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      <header className="flex h-12 shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-3 sm:gap-3 sm:px-5">
        <div className="flex min-w-0 items-center gap-2">
          <Globe className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
          <span className="truncate text-[14px] font-semibold">{t("webHub.brandTitle")}</span>
          <Badge variant="default" className="hidden sm:inline-flex">{t("webHub.sameOriginTag")}</Badge>
        </div>
        <div className="flex shrink-0 items-center gap-1 sm:gap-1.5">
          {onSwitchToWorkbench && (
            <Button size="sm" variant="outline" data-testid="web-hub-open-workbench" onClick={() => onSwitchToWorkbench()}>
              <MessageSquare className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
              <span className="hidden sm:inline">{t("webHub.openLocalWorkbench")}</span>
              <span className="sm:hidden">{t("webHub.openWorkbenchShort")}</span>
            </Button>
          )}
          <Button size="sm" variant="ghost" aria-label={t("common.switchLanguage")} onClick={() => toggleAppLanguage()}>
            <Languages className="h-3.5 w-3.5" />
            <span className="font-mono text-[12px]">{i18n.language?.startsWith("en") ? "EN" : "中"}</span>
          </Button>
          <Button size="icon-sm" variant="ghost" aria-label={t("common.toggleTheme")} onClick={handleToggleTheme}>
            {dark ? <Sun className="h-3.5 w-3.5" /> : <Moon className="h-3.5 w-3.5" />}
          </Button>
        </div>
      </header>
      <CenterOpsPanel
        webHostedMode
        initialAuthDiscovery={initialAuthDiscovery}
        initialPublicBoard={initialPublicBoard}
        onOpenNodeWorkbench={onSwitchToWorkbench ? (node) => onSwitchToWorkbench(node) : undefined}
        onToast={setToast}
      />
      {toast && (
        <div role="status" data-testid="web-hosted-hub-toast" className="fixed right-4 bottom-[calc(1rem+env(safe-area-inset-bottom))] z-50 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-text-primary)] px-3.5 py-2 text-[12px] text-[var(--ai4j-surface-0)] shadow-[var(--ai4j-shadow-md)]">
          {toast}
        </div>
      )}
    </div>
  )
}

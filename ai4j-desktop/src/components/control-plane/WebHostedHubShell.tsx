import { Globe, Languages, Moon, Sun } from "lucide-react"
import { lazy, Suspense, useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { AuthMethodsDiscoveryResponse, PublicHarnessBoardResponse } from "@/api/centerTypes"
import { CenterOpsPanel } from "@/components/control-plane/CenterOpsPanel"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { toggleAppLanguage } from "@/i18n"
import { isSameOriginWebHostedCandidate, probeSameOriginHub, type WebHostedHubProbeResult } from "@/lib/webHostedHub"

const LazyStudioApp = lazy(() => import("@/App"))
const Splash = () => (
  <div role="status" className="flex h-[100dvh] w-screen items-center justify-center bg-[#FAFAFB] text-[13px] text-zinc-500 dark:bg-[#0B0B0D] dark:text-zinc-400">
    AI4J Studio…
  </div>
)

export interface WebHostedHubShellProps {
  initialAuthDiscovery?: AuthMethodsDiscoveryResponse | null
  initialPublicBoard?: PublicHarnessBoardResponse | null
  onSwitchToWorkbench?: () => void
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
      document.documentElement.classList.toggle("dark", next)
      document.documentElement.dataset.mode = next ? "dark" : "light"
    }
    try {
      window.localStorage.setItem("ai4j-desktop-theme", next ? "dark" : "light")
    } catch {
      // ignore storage errors
    }
  }

  return (
    <div data-testid="web-hosted-hub-shell" className="flex h-[100dvh] w-screen flex-col overflow-hidden bg-[#FAFAFB] text-zinc-900 dark:bg-[#0B0B0D] dark:text-zinc-100">
      <header className="flex h-12 shrink-0 items-center justify-between gap-3 border-b border-zinc-200/85 bg-white px-5 dark:border-zinc-800/85 dark:bg-[#111113]">
        <div className="flex min-w-0 items-center gap-2.5">
          <Globe className="h-4 w-4 shrink-0 text-blue-500" />
          <span className="truncate text-[14px] font-semibold tracking-tight">{t("webHub.brandTitle")}</span>
          <Badge variant="blue">{t("webHub.sameOriginTag")}</Badge>
        </div>
        <div className="flex shrink-0 items-center gap-1.5">
          {onSwitchToWorkbench && <Button size="sm" variant="ghost" onClick={onSwitchToWorkbench}><span>{t("webHub.openLocalWorkbench")}</span></Button>}
          <Button size="sm" variant="ghost" aria-label={t("common.switchLanguage")} onClick={() => toggleAppLanguage()}>
            <Languages className="h-3.5 w-3.5" />
            <span className="font-mono text-[11px]">{i18n.language?.startsWith("en") ? "EN" : "中"}</span>
          </Button>
          <Button size="icon-sm" variant="ghost" aria-label={t("common.toggleTheme")} onClick={handleToggleTheme}>
            {dark ? <Sun className="h-3.5 w-3.5" /> : <Moon className="h-3.5 w-3.5" />}
          </Button>
        </div>
      </header>
      <CenterOpsPanel webHostedMode initialAuthDiscovery={initialAuthDiscovery} initialPublicBoard={initialPublicBoard} onToast={setToast} />
      {toast && (
        <div role="status" data-testid="web-hosted-hub-toast" className="fixed right-5 bottom-5 z-50 rounded-xl border border-zinc-200/90 bg-zinc-900 px-3.5 py-2 text-[12px] text-white shadow-lg dark:border-zinc-700 dark:bg-zinc-100 dark:text-zinc-900">
          {toast}
        </div>
      )}
    </div>
  )
}

export function AppEntryGate() {
  const shouldProbe = isSameOriginWebHostedCandidate()
  const [probe, setProbe] = useState<WebHostedHubProbeResult | null>(() => (shouldProbe ? null : { isHubHost: false, authDiscovery: null, publicBoard: null }))
  const [forceWorkbench, setForceWorkbench] = useState(false)

  useEffect(() => {
    if (!shouldProbe) return
    let cancelled = false
    void probeSameOriginHub().then((res) => !cancelled && setProbe(res))
    return () => {
      cancelled = true
    }
  }, [shouldProbe])

  if (!forceWorkbench && probe === null) return <Splash />
  if (!forceWorkbench && probe?.isHubHost) {
    return <WebHostedHubShell initialAuthDiscovery={probe.authDiscovery} initialPublicBoard={probe.publicBoard} onSwitchToWorkbench={() => setForceWorkbench(true)} />
  }
  return <Suspense fallback={<Splash />}><LazyStudioApp /></Suspense>
}

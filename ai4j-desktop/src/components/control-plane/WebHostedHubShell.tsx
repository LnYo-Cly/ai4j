import { ArrowLeft, Globe, Languages, MessageSquare, Moon, Sun } from "lucide-react"
import { lazy, Suspense, useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { AuthMethodsDiscoveryResponse, CenterFleetNodeRecord, PublicHarnessBoardResponse } from "@/api/centerTypes"
import { CenterOpsPanel } from "@/components/control-plane/CenterOpsPanel"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { toggleAppLanguage } from "@/i18n"
import { isSameOriginWebHostedCandidate, probeSameOriginHub, type WebHostedHubProbeResult } from "@/lib/webHostedHub"

const LazyStudioApp = lazy(() => import("@/App"))
const Splash = () => (
  <div role="status" className="flex h-[100dvh] w-screen items-center justify-center bg-[var(--ai4j-surface-0)] text-[13px] text-[var(--ai4j-text-muted)]">
    AI4J Studio…
  </div>
)

export interface WebHostedHubShellProps {
  initialAuthDiscovery?: AuthMethodsDiscoveryResponse | null
  initialPublicBoard?: PublicHarnessBoardResponse | null
  onSwitchToWorkbench?: (node?: CenterFleetNodeRecord) => void
}

export function WebHostedWorkbenchReturnPill({
  nodeLabel,
  onReturnToHub,
}: {
  nodeLabel?: string | null
  onReturnToHub: () => void
}) {
  const { t } = useTranslation()
  return (
    <div className="fixed right-3 bottom-[calc(0.75rem+env(safe-area-inset-bottom))] z-[var(--ai4j-z-floating-toolbar,95)] flex items-center gap-1.5 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] px-2.5 py-1 text-[11.5px] text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md">
      {nodeLabel && (
        <span className="hidden max-w-[140px] truncate font-mono text-[10.5px] text-[var(--ai4j-text-muted)] sm:inline">
          {t("webHub.connectedNodeBanner", { node: nodeLabel })}
        </span>
      )}
      <button
        type="button"
        data-testid="web-hub-return-console"
        onClick={onReturnToHub}
        className="inline-flex cursor-pointer items-center gap-1 rounded-full bg-[var(--ai4j-accent-soft)] px-2 py-0.5 font-medium text-[var(--ai4j-accent)] transition-colors hover:opacity-90"
      >
        <ArrowLeft className="h-3 w-3" />
        <span>{t("webHub.backToHubConsole")}</span>
      </button>
    </div>
  )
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
    <div data-testid="web-hosted-hub-shell" className="flex h-[100dvh] w-screen flex-col overflow-hidden bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      <header className="flex h-12 shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-3 sm:gap-3 sm:px-5">
        <div className="flex min-w-0 items-center gap-2">
          <Globe className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
          <span className="truncate text-[13.5px] font-semibold tracking-tight sm:text-[14px]">{t("webHub.brandTitle")}</span>
          <Badge variant="blue" className="hidden sm:inline-flex">{t("webHub.sameOriginTag")}</Badge>
        </div>
        <div className="flex shrink-0 items-center gap-1 sm:gap-1.5">
          {onSwitchToWorkbench && (
            <Button size="sm" variant="outline" data-testid="web-hub-open-workbench" onClick={() => onSwitchToWorkbench()}>
              <MessageSquare className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
              <span className="hidden sm:inline">{t("webHub.openLocalWorkbench")}</span>
              <span className="sm:hidden">{t("webHub.openWorkbenchShort")}</span>
            </Button>
          )}
          <Button size="sm" variant="ghost" aria-label={t("common.switchLanguage")} onClick={() => toggleAppLanguage()}>
            <Languages className="h-3.5 w-3.5" />
            <span className="font-mono text-[11px]">{i18n.language?.startsWith("en") ? "EN" : "中"}</span>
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

export function AppEntryGate() {
  const shouldProbe = isSameOriginWebHostedCandidate()
  const [probe, setProbe] = useState<WebHostedHubProbeResult | null>(() => (shouldProbe ? null : { isHubHost: false, authDiscovery: null, publicBoard: null }))
  const [forceWorkbench, setForceWorkbench] = useState(false)
  const [selectedHubNode, setSelectedHubNode] = useState<CenterFleetNodeRecord | null>(null)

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
    return (
      <WebHostedHubShell
        initialAuthDiscovery={probe.authDiscovery}
        initialPublicBoard={probe.publicBoard}
        onSwitchToWorkbench={(node) => {
          setSelectedHubNode(node ?? null)
          setForceWorkbench(true)
        }}
      />
    )
  }
  return (
    <>
      <Suspense fallback={<Splash />}><LazyStudioApp /></Suspense>
      {forceWorkbench && probe?.isHubHost && (
        <WebHostedWorkbenchReturnPill
          nodeLabel={selectedHubNode?.displayName || selectedHubNode?.nodeId || null}
          onReturnToHub={() => setForceWorkbench(false)}
        />
      )}
    </>
  )
}

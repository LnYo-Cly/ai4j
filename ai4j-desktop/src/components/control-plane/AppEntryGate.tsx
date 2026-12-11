import { ArrowLeft } from "lucide-react"
import { lazy, Suspense, useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { CenterFleetNodeRecord } from "@/api/centerTypes"
import { isSameOriginWebHostedCandidate, probeSameOriginHub, type WebHostedHubProbeResult } from "@/lib/webHostedHub"

const LazyStudioApp = lazy(() => import("@/App"))
const LazyWebHostedHubShell = lazy(() =>
  import("@/components/control-plane/WebHostedHubShell").then((m) => ({ default: m.WebHostedHubShell })),
)

const Splash = () => (
  <div
    role="status"
    className="flex h-[100dvh] w-screen items-center justify-center bg-[var(--ai4j-surface-0)] text-[13px] text-[var(--ai4j-text-muted)]"
  >
    AI4J Studio…
  </div>
)

export function WebHostedWorkbenchReturnPill({
  nodeLabel,
  onReturnToHub,
}: {
  nodeLabel?: string | null
  onReturnToHub: () => void
}) {
  const { t } = useTranslation()
  return (
    <div className="fixed top-[calc(0.5rem+env(safe-area-inset-top))] left-1/2 z-[var(--ai4j-z-floating-toolbar,95)] flex -translate-x-1/2 items-center gap-1.5 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] px-2.5 py-1 text-[11.5px] text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md">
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

export function AppEntryGate() {
  const shouldProbe = isSameOriginWebHostedCandidate()
  const [probe, setProbe] = useState<WebHostedHubProbeResult | null>(() =>
    shouldProbe ? null : { isHubHost: false, authDiscovery: null, publicBoard: null },
  )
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
      <Suspense fallback={<Splash />}>
        <LazyWebHostedHubShell
          initialAuthDiscovery={probe.authDiscovery}
          initialPublicBoard={probe.publicBoard}
          onSwitchToWorkbench={(node) => {
            setSelectedHubNode(node ?? null)
            setForceWorkbench(true)
          }}
        />
      </Suspense>
    )
  }
  return (
    <>
      <Suspense fallback={<Splash />}>
        <LazyStudioApp />
      </Suspense>
      {forceWorkbench && probe?.isHubHost && (
        <WebHostedWorkbenchReturnPill
          nodeLabel={selectedHubNode?.displayName || selectedHubNode?.nodeId || null}
          onReturnToHub={() => setForceWorkbench(false)}
        />
      )}
    </>
  )
}

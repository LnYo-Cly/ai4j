import { lazy, Suspense, useEffect, useState } from "react"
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

export function AppEntryGate() {
  const shouldProbe = isSameOriginWebHostedCandidate()
  const [probe, setProbe] = useState<WebHostedHubProbeResult | null>(() =>
    shouldProbe ? null : { isHubHost: false, authDiscovery: null, publicBoard: null },
  )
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
    return (
      <Suspense fallback={<Splash />}>
        <LazyWebHostedHubShell
          initialAuthDiscovery={probe.authDiscovery}
          initialPublicBoard={probe.publicBoard}
          onSwitchToWorkbench={() => setForceWorkbench(true)}
        />
      </Suspense>
    )
  }
  return (
    <Suspense fallback={<Splash />}>
      <LazyStudioApp />
    </Suspense>
  )
}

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
    className="flex h-[100dvh] w-screen items-center justify-center bg-[var(--ai4j-surface-0)] text-[14px] text-[var(--ai4j-text-muted)]"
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
    <div className="flex h-9 shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 text-[12px] text-[var(--ai4j-text-primary)]">
      <button
        type="button"
        data-testid="web-hub-return-console"
        onClick={onReturnToHub}
        className="inline-flex cursor-pointer items-center gap-1.5 rounded-[var(--ai4j-radius-sm)] bg-[var(--radix-blue-3)] px-2.5 py-1 font-medium text-[var(--radix-blue-11)] transition-colors duration-250 ease-out hover:opacity-90"
      >
        <ArrowLeft className="h-3.5 w-3.5" />
        <span>{t("webHub.backToHubConsole")}</span>
      </button>
      {nodeLabel && (
        <span className="min-w-0 truncate font-mono text-[12px] text-[var(--ai4j-text-muted)]">
          {t("webHub.connectedNodeBanner", { node: nodeLabel })}
        </span>
      )}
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
          showHeaderWorkbenchButton={false}
          onSwitchToWorkbench={(node) => {
            setSelectedHubNode(node ?? null)
            setForceWorkbench(true)
          }}
        />
      </Suspense>
    )
  }
  if (forceWorkbench && probe?.isHubHost) {
    return (
      <div className="flex h-[100dvh] w-screen flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
        <WebHostedWorkbenchReturnPill
          nodeLabel={selectedHubNode?.displayName || selectedHubNode?.nodeId || null}
          onReturnToHub={() => setForceWorkbench(false)}
        />
        <div className="flex min-h-0 flex-1 overflow-hidden">
          <Suspense fallback={<Splash />}>
            <LazyStudioApp />
          </Suspense>
        </div>
      </div>
    )
  }
  return (
    <div className="h-[100dvh] w-screen overflow-hidden bg-[var(--ai4j-surface-0)]">
      <Suspense fallback={<Splash />}>
        <LazyStudioApp />
      </Suspense>
    </div>
  )
}

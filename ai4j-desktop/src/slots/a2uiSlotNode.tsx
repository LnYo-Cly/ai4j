import { lazy, Suspense, useEffect, useState } from "react"
import type { A2uiEnvelope } from "@/a2ui/types"
import { applyA2uiEnvelope, createEmptyA2uiStore, updateSurfaceDataPath } from "@/lib/a2uiStore"

const A2uiSurfaceRenderer = lazy(() =>
  import("@/components/a2ui/A2uiSurfaceRenderer").then((m) => ({ default: m.A2uiSurfaceRenderer })),
)

export interface A2uiSlotNodeProps {
  envelope: A2uiEnvelope
  onAction?: (name: string, dataModel: Record<string, unknown>, context?: Record<string, unknown>) => void
}

/** Self-contained A2UI v1.0 declarative plugin slot renderer (`kind: "a2ui"`). */
export function A2uiSlotNode({ envelope, onAction }: A2uiSlotNodeProps) {
  const [store, setStore] = useState(() => applyA2uiEnvelope(createEmptyA2uiStore(), envelope))

  useEffect(() => {
    setStore(applyA2uiEnvelope(createEmptyA2uiStore(), envelope))
  }, [envelope])

  const surface = store.order[0] ? store.surfaces[store.order[0]] : undefined
  if (!surface) return null

  return (
    <Suspense fallback={null}>
      <A2uiSurfaceRenderer
        surface={surface}
        compact
        onUpdatePath={(sid, ptr, val) => setStore((prev) => updateSurfaceDataPath(prev, sid, ptr, val))}
        onAction={(sid, name, _compId, ctx) => {
          const s = store.surfaces[sid]
          if (s && onAction) onAction(name, s.dataModel, ctx)
        }}
      />
    </Suspense>
  )
}

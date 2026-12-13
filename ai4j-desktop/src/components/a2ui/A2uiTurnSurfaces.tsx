import type { A2uiSurfaceState } from "@/a2ui/types"
import { A2uiSurfaceRenderer, type A2uiSurfaceVersionConflict } from "@/components/a2ui/A2uiSurfaceRenderer"

export interface A2uiTurnSurfacesProps {
  surfaces?: A2uiSurfaceState[]
  busyAction?: string | null
  versionConflicts?: Record<string, A2uiSurfaceVersionConflict>
  onRefreshSurface?: (surfaceId: string) => void
  onUpdatePath: (surfaceId: string, pointer: string, value: unknown) => void
  onAction: (
    surfaceId: string,
    name: string,
    sourceComponentId?: string,
    context?: Record<string, unknown>,
  ) => void
  onRpc?: (
    surfaceId: string,
    name: string,
    args?: Record<string, unknown>,
    sourceComponentId?: string,
    catalogId?: string,
  ) => void
  onOpenFile?: (path: string) => void
}

export type A2uiTurnCallbacks = Omit<A2uiTurnSurfacesProps, "surfaces" | "onOpenFile">

export function A2uiTurnSurfaces({
  surfaces,
  busyAction,
  versionConflicts,
  onRefreshSurface,
  onUpdatePath,
  onAction,
  onRpc,
  onOpenFile,
}: A2uiTurnSurfacesProps) {
  if (!surfaces || surfaces.length === 0) return null
  return (
    <div className="mt-3 space-y-2.5">
      {surfaces.map((surface) => (
        <A2uiSurfaceRenderer
          key={surface.surfaceId}
          surface={surface}
          defaultCollapsed={surface.state !== "active" && surface.state !== "streaming"}
          busyAction={busyAction}
          versionConflict={versionConflicts?.[surface.surfaceId]}
          onRefreshSurface={onRefreshSurface}
          onUpdatePath={onUpdatePath}
          onAction={onAction}
          onRpc={onRpc}
          onOpenFile={onOpenFile}
        />
      ))}
    </div>
  )
}

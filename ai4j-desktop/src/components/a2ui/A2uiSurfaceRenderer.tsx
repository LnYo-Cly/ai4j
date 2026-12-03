import { AlertTriangle, Archive, CheckCircle2, Clock, Sparkles } from "lucide-react"
import { Component, type ErrorInfo, type ReactNode } from "react"
import type { A2uiLifecycleState, A2uiSurfaceState } from "@/a2ui/types"
import { type A2uiRenderContext, renderBasicComponent } from "@/components/a2ui/basicCatalog"
import { renderStudioComponent } from "@/components/a2ui/studioCatalog"
import { resolveDynamicValue } from "@/lib/a2uiStore"
import { cn } from "@/lib/utils"

const MAX_RENDER_DEPTH = 24

interface BoundaryProps {
  surfaceId: string
  children: ReactNode
}

interface BoundaryState {
  hasError: boolean
  message: string
}

class A2uiErrorBoundary extends Component<BoundaryProps, BoundaryState> {
  state: BoundaryState = { hasError: false, message: "" }

  static getDerivedStateFromError(error: Error): BoundaryState {
    return { hasError: true, message: error?.message || "Render error" }
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.warn(`[A2UI] Surface '${this.props.surfaceId}' render error:`, error, info.componentStack)
  }

  render() {
    if (!this.state.hasError) return this.props.children
    return (
      <div className="flex items-center gap-2 rounded-xl border border-rose-200/85 bg-rose-50/75 px-3 py-2 text-[12px] text-rose-700 dark:border-rose-900/60 dark:bg-rose-950/35 dark:text-rose-300">
        <AlertTriangle className="h-4 w-4 shrink-0" />
        <span>
          A2UI surface <code className="font-mono">{this.props.surfaceId}</code> failed to render:{" "}
          {this.state.message}
        </span>
      </div>
    )
  }
}

function StatePill({ state, blocking }: { state: A2uiLifecycleState; blocking: boolean }) {
  if (state === "active") {
    return blocking ? (
      <span className="inline-flex items-center gap-1 rounded-full bg-blue-50 px-2 py-0.5 text-[10.5px] font-medium text-blue-700 dark:bg-blue-500/15 dark:text-blue-300">
        <Sparkles className="h-3 w-3" />
        Awaiting Input
      </span>
    ) : null
  }
  if (state === "submitted") {
    return (
      <span className="inline-flex items-center gap-1 rounded-full bg-emerald-50 px-2 py-0.5 text-[10.5px] font-medium text-emerald-700 dark:bg-emerald-500/15 dark:text-emerald-300">
        <CheckCircle2 className="h-3 w-3" />
        Submitted
      </span>
    )
  }
  if (state === "expired") {
    return (
      <span className="inline-flex items-center gap-1 rounded-full bg-amber-50 px-2 py-0.5 text-[10.5px] font-medium text-amber-700 dark:bg-amber-500/15 dark:text-amber-300">
        <Clock className="h-3 w-3" />
        Expired
      </span>
    )
  }
  return (
    <span className="inline-flex items-center gap-1 rounded-full bg-zinc-100 px-2 py-0.5 text-[10.5px] font-medium text-zinc-600 dark:bg-zinc-800 dark:text-zinc-400">
      <Archive className="h-3 w-3" />
      Archived · Read-only
    </span>
  )
}

export interface A2uiSurfaceRendererProps {
  surface: A2uiSurfaceState
  busyAction?: string | null
  compact?: boolean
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

export function A2uiSurfaceRenderer({
  surface,
  busyAction,
  compact = false,
  onUpdatePath,
  onAction,
  onRpc,
  onOpenFile,
}: A2uiSurfaceRendererProps) {
  const readOnly = surface.state !== "active"

  const renderNode = (id: string, depth: number, visited: Set<string>): ReactNode => {
    if (depth > MAX_RENDER_DEPTH || visited.has(id)) {
      return null
    }
    const comp = surface.components[id]
    if (!comp) return null

    const nextVisited = new Set(visited)
    nextVisited.add(id)

    const ctx: A2uiRenderContext = {
      surface,
      readOnly,
      busyAction,
      renderChild: (childId, nextDepth) => renderNode(childId, nextDepth, nextVisited),
      onUpdatePath: (pointer, value) => onUpdatePath(surface.surfaceId, pointer, value),
      onTriggerCall: (componentId, call) => {
        if (readOnly) return
        const resolvedArgs = call.args
          ? (resolveDynamicValue(call.args, surface.dataModel) as Record<string, unknown>)
          : undefined
        const isStudioRpc =
          Boolean(onRpc) &&
          (call.name.startsWith("studio.") ||
            resolvedArgs?.mode === "rpc" ||
            resolvedArgs?.rpc === true)
        if (isStudioRpc && onRpc) {
          onRpc(surface.surfaceId, call.name, resolvedArgs, componentId, call.catalogId)
          return
        }
        onAction(surface.surfaceId, call.name, componentId, resolvedArgs)
      },
      onOpenFile,
    }

    const studioNode = renderStudioComponent(comp, ctx)
    if (studioNode !== undefined) return studioNode

    const basicNode = renderBasicComponent(comp, ctx, depth)
    if (basicNode !== undefined) return basicNode

    return (
      <div className="rounded-lg border border-dashed border-zinc-300 bg-zinc-50/70 px-2.5 py-1.5 text-[11.5px] text-zinc-500 dark:border-zinc-700 dark:bg-zinc-900/50 dark:text-zinc-400">
        Unsupported A2UI component: <code className="font-mono">{comp.component}</code>
      </div>
    )
  }

  const rootExists = Boolean(surface.components[surface.rootId])
  const showHeader = Boolean(surface.title || surface.state !== "active" || surface.blocking)

  return (
    <A2uiErrorBoundary surfaceId={surface.surfaceId}>
      <div
        data-a2ui-surface={surface.surfaceId}
        data-a2ui-state={surface.state}
        className={cn(
          "rounded-2xl border bg-white/95 shadow-2xs transition-opacity dark:bg-[#161619]/95",
          surface.blocking && surface.state === "active"
            ? "border-blue-200/90 dark:border-blue-500/35"
            : "border-zinc-200/85 dark:border-zinc-800/90",
          surface.state === "expired" && "opacity-75",
          compact ? "p-2.5" : "p-3.5",
        )}
      >
        {showHeader && (
          <div className="mb-2.5 flex flex-wrap items-center justify-between gap-2">
            <div className="flex min-w-0 items-center gap-1.5">
              <span className="truncate text-[12.5px] font-semibold text-zinc-800 dark:text-zinc-100">
                {surface.title || "Interactive View"}
              </span>
              <span className="rounded bg-zinc-100 px-1.5 py-0.5 font-mono text-[10px] text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
                A2UI 1.0
              </span>
            </div>
            <StatePill state={surface.state} blocking={surface.blocking} />
          </div>
        )}
        {rootExists ? (
          renderNode(surface.rootId, 0, new Set())
        ) : (
          <div className="text-[12px] text-zinc-500 dark:text-zinc-400">
            Waiting for A2UI surface components...
          </div>
        )}
      </div>
    </A2uiErrorBoundary>
  )
}

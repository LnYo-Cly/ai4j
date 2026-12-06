import { AlertTriangle, Archive, CheckCircle2, Clock } from "lucide-react"
import { Component, type ErrorInfo, type ReactNode } from "react"
import type { A2uiComponent, A2uiLifecycleState, A2uiSurfaceState } from "@/a2ui/types"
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
      <div className="flex items-center gap-2 rounded-lg bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]">
        <AlertTriangle className="h-4 w-4 shrink-0" />
        <span>
          Surface <code className="font-mono">{this.props.surfaceId}</code> failed to render:{" "}
          {this.state.message}
        </span>
      </div>
    )
  }
}

function StatePill({ state, blocking }: { state: A2uiLifecycleState; blocking: boolean }) {
  if (state === "active") {
    return blocking ? (
      <span className="inline-flex items-center gap-1.5 text-[11px] font-medium text-[var(--ai4j-accent)]">
        <span className="h-1.5 w-1.5 rounded-full bg-[var(--ai4j-accent)]" />
        Awaiting Input
      </span>
    ) : null
  }
  if (state === "submitted") {
    return (
      <span className="inline-flex items-center gap-1 text-[11px] font-medium text-[var(--ai4j-success)]">
        <CheckCircle2 className="h-3 w-3" />
        Submitted
      </span>
    )
  }
  if (state === "expired") {
    return (
      <span className="inline-flex items-center gap-1 text-[11px] font-medium text-[var(--ai4j-warning)]">
        <Clock className="h-3 w-3" />
        Expired
      </span>
    )
  }
  return (
    <span className="inline-flex items-center gap-1 text-[11px] font-medium text-[var(--ai4j-text-muted)]">
      <Archive className="h-3 w-3" />
      Archived
    </span>
  )
}

function resolveTextProp(
  comp: A2uiComponent | undefined,
  key: string,
  dataModel: Record<string, unknown>,
): string {
  if (!comp) return ""
  const val = resolveDynamicValue(comp[key], dataModel)
  return val === undefined || val === null ? "" : String(val).trim()
}

/**
 * Detects a redundant leading `Text` heading whose content identically duplicates `headerTitle`
 * (for example `ask_user` blocking forms that populate both `surface.title` and `title_text`).
 */
function findDuplicateLeadingTitleId(
  surface: A2uiSurfaceState,
  rootChildIds: string[],
  headerTitle: string,
): string | null {
  const normHeader = headerTitle.trim().toLowerCase()
  if (!normHeader || rootChildIds.length === 0) return null

  let candidateId = rootChildIds[0]
  let candidate = surface.components[candidateId]
  if (candidate && candidate.component === "Column") {
    const colKids = candidate.child
      ? [candidate.child]
      : Array.isArray(candidate.children)
        ? candidate.children
        : []
    if (colKids.length > 0) {
      candidateId = colKids[0]
      candidate = surface.components[candidateId]
    }
  }
  if (!candidate || candidate.component !== "Text") return null
  const text = resolveTextProp(candidate, "text", surface.dataModel).toLowerCase()
  return text === normHeader ? candidateId : null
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
  const rootComp = surface.components[surface.rootId]
  const rootIsCard = rootComp?.component === "Card"
  const rootCardTitle = rootIsCard ? resolveTextProp(rootComp, "title", surface.dataModel) : ""
  const rootCardSubtitle = rootIsCard ? resolveTextProp(rootComp, "subtitle", surface.dataModel) : ""
  const rootChildIds = rootIsCard
    ? rootComp.child
      ? [rootComp.child]
      : Array.isArray(rootComp.children)
        ? rootComp.children
        : []
    : []

  const surfaceTitle = (surface.title || "").trim()
  const headerTitle = surfaceTitle || rootCardTitle
  const secondaryCardTitle =
    surfaceTitle && rootCardTitle && rootCardTitle.toLowerCase() !== surfaceTitle.toLowerCase()
      ? rootCardTitle
      : ""
  const headerSubtitle = !secondaryCardTitle ? rootCardSubtitle : ""
  const duplicateTitleId = headerTitle
    ? findDuplicateLeadingTitleId(surface, rootIsCard ? rootChildIds : [surface.rootId], headerTitle)
    : null

  const renderNode = (id: string, depth: number, visited: Set<string>): ReactNode => {
    if (depth > MAX_RENDER_DEPTH || visited.has(id) || id === duplicateTitleId) {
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
      <div className="border-l-2 border-[var(--ai4j-border-default)] pl-2.5 py-0.5 text-[11.5px] text-[var(--ai4j-text-muted)]">
        Unsupported A2UI component: <code className="font-mono">{comp.component}</code>
      </div>
    )
  }

  const rootExists = Boolean(rootComp)
  const hasStateBadge = surface.state !== "active" || surface.blocking
  const showHeader = Boolean(headerTitle || hasStateBadge)

  const renderBodyContent = (): ReactNode => {
    if (!rootExists) {
      return (
        <div className="text-[12px] text-[var(--ai4j-text-muted)]">
          Waiting for surface components...
        </div>
      )
    }
    if (rootIsCard) {
      const visited = new Set<string>([surface.rootId])
      const renderedChildren = rootChildIds
        .map((childId) => ({ id: childId, node: renderNode(childId, 1, visited) }))
        .filter((entry) => entry.node !== null && entry.node !== undefined)
      return (
        <div className={compact ? "space-y-3" : "space-y-3.5"}>
          {secondaryCardTitle && (
            <div className="space-y-0.5">
              <div className="text-[13.5px] font-semibold tracking-[-0.01em] text-[var(--ai4j-text-primary)]">
                {secondaryCardTitle}
              </div>
              {rootCardSubtitle && (
                <div className="text-[12px] text-[var(--ai4j-text-muted)]">{rootCardSubtitle}</div>
              )}
            </div>
          )}
          {renderedChildren.map((entry) => (
            <div key={entry.id}>{entry.node}</div>
          ))}
        </div>
      )
    }
    return renderNode(surface.rootId, 0, new Set())
  }

  return (
    <A2uiErrorBoundary surfaceId={surface.surfaceId}>
      <section
        data-a2ui-surface={surface.surfaceId}
        data-a2ui-state={surface.state}
        className={cn(
          "rounded-xl border transition-colors",
          surface.state !== "active"
            ? "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/45"
            : surface.blocking
              ? "border-[var(--ai4j-accent)]/30 bg-[var(--ai4j-surface-elevated)]"
              : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/50",
          surface.state === "expired" && "opacity-75",
          compact ? "px-3.5 py-3" : "px-5 py-4",
        )}
      >
        {showHeader && (
          <div className="mb-3.5 flex flex-wrap items-baseline justify-between gap-3 border-b border-[var(--ai4j-border-subtle)] pb-2.5">
            <div className="min-w-0 flex-1">
              {headerTitle && (
                <h3 className="truncate text-[13.5px] font-semibold tracking-[-0.01em] text-[var(--ai4j-text-primary)]">
                  {headerTitle}
                </h3>
              )}
              {headerSubtitle && (
                <p className="mt-0.5 truncate text-[12px] text-[var(--ai4j-text-muted)]">
                  {headerSubtitle}
                </p>
              )}
            </div>
            <StatePill state={surface.state} blocking={surface.blocking} />
          </div>
        )}
        {renderBodyContent()}
      </section>
    </A2uiErrorBoundary>
  )
}

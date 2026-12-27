import { AlertTriangle, Archive, Check, CheckCircle2, ChevronDown, ChevronRight, Clock, Copy, RefreshCw } from "lucide-react"
import { Component, type ErrorInfo, type ReactNode, useEffect, useState, useSyncExternalStore } from "react"
import { useTranslation } from "react-i18next"
import type { A2uiComponent, A2uiLifecycleState, A2uiSurfaceState } from "@/a2ui/types"
import {
  getA2uiSurfaceConflict,
  hasA2uiSurfaceRefreshHandler,
  requestA2uiSurfaceRefresh,
  subscribeA2uiSurfaceConflicts,
} from "@/api/a2uiClient"
import { A2uiUnknownFallbackCard } from "@/components/a2ui/A2uiUnknownFallbackCard"
import { AskUserWizardCard, extractAskUserWizardFields } from "@/components/a2ui/AskUserWizardCard"
import { type A2uiRenderContext, renderBasicComponent } from "@/components/a2ui/basicCatalog"
import { renderStudioComponent } from "@/components/a2ui/studioCatalog"
import { serializeA2uiSurfaceToMarkdown } from "@/lib/a2uiMarkdown"
import { resolveDynamicValue } from "@/lib/a2uiStore"
import { isComponentDisabled, isComponentVisible } from "@/lib/a2uiDataHelpers"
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
      <div
        data-testid="w14-a2ui-error-fallback"
        data-auto-approve="false"
        role="alert"
        className="flex items-center gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
      >
        <AlertTriangle className="h-4 w-4 shrink-0" aria-hidden="true" />
        <span>
          Surface <code className="font-mono">{this.props.surfaceId}</code> failed to render:{" "}
          {this.state.message}
        </span>
      </div>
    )
  }
}

function StatePill({ state, blocking }: { state: A2uiLifecycleState; blocking: boolean }) {
  if (state === "streaming") {
    return (
      <span className="inline-flex items-center gap-1.5 text-[12px] font-medium text-[var(--ai4j-text-muted)]">
        <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-[var(--ai4j-accent)]" />
        Generating
      </span>
    )
  }
  if (state === "active") {
    return blocking ? (
      <span className="inline-flex items-center gap-1.5 text-[12px] font-medium text-[var(--ai4j-accent)]">
        <span className="h-1.5 w-1.5 rounded-full bg-[var(--ai4j-accent)]" />
        Awaiting Input
      </span>
    ) : null
  }
  if (state === "submitted") {
    return (
      <span className="inline-flex items-center gap-1 text-[12px] font-medium text-[var(--ai4j-success)]">
        <CheckCircle2 className="h-3 w-3" />
        Submitted
      </span>
    )
  }
  if (state === "expired") {
    return (
      <span className="inline-flex items-center gap-1 text-[12px] font-medium text-[var(--ai4j-warning)]">
        <Clock className="h-3 w-3" />
        Expired
      </span>
    )
  }
  return (
    <span className="inline-flex items-center gap-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]">
      <Archive className="h-3 w-3" />
      Archived
    </span>
  )
}

function buildCollapsedHint(surface: A2uiSurfaceState): string {
  const comps = Object.values(surface.components)
  let charts = 0
  let tables = 0
  let diffs = 0
  let metrics = 0
  let progress = 0
  let citations = 0
  for (const c of comps) {
    if (c.component === "Chart") charts += 1
    else if (c.component === "DataTable") tables += 1
    else if (c.component === "DiffView") diffs += 1
    else if (c.component === "KeyValueMetric") metrics += 1
    else if (c.component === "ProgressBar") progress += 1
    else if (c.component === "RagCitationCard") citations += 1
  }
  const parts: string[] = []
  if (charts > 0) parts.push(`${charts} chart${charts > 1 ? "s" : ""}`)
  if (tables > 0) parts.push(`${tables} table${tables > 1 ? "s" : ""}`)
  if (diffs > 0) parts.push(`${diffs} diff${diffs > 1 ? "s" : ""}`)
  if (metrics > 0) parts.push(`${metrics} metric${metrics > 1 ? "s" : ""}`)
  if (progress > 0) parts.push(`${progress} progress`)
  if (citations > 0) parts.push(`${citations} citation${citations > 1 ? "s" : ""}`)
  const dataKeys = Object.keys(surface.dataModel || {}).length
  if (parts.length === 0 && dataKeys > 0) {
    parts.push(`${dataKeys} field${dataKeys > 1 ? "s" : ""}`)
  }
  return parts.join(" / ")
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

export interface A2uiSurfaceVersionConflict {
  expectedVersion?: number
  currentVersion?: number
  message?: string
}

export interface A2uiSurfaceRendererProps {
  surface: A2uiSurfaceState
  busyAction?: string | null
  compact?: boolean
  defaultCollapsed?: boolean
  versionConflict?: A2uiSurfaceVersionConflict | null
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

export function A2uiSurfaceRenderer({
  surface,
  busyAction,
  compact = false,
  defaultCollapsed = false,
  versionConflict,
  onRefreshSurface,
  onUpdatePath,
  onAction,
  onRpc,
  onOpenFile,
}: A2uiSurfaceRendererProps) {
  const { t } = useTranslation()
  const isHistorical = surface.state !== "active" && surface.state !== "streaming"
  const [collapsed, setCollapsed] = useState<boolean>(Boolean(defaultCollapsed && isHistorical))
  const [copiedMd, setCopiedMd] = useState(false)
  const subscribedConflict = useSyncExternalStore(
    subscribeA2uiSurfaceConflicts,
    () => getA2uiSurfaceConflict(surface.surfaceId),
    () => getA2uiSurfaceConflict(surface.surfaceId),
  )
  const effectiveConflict = versionConflict ?? subscribedConflict
  const effectiveRefresh = onRefreshSurface ?? (hasA2uiSurfaceRefreshHandler() ? requestA2uiSurfaceRefresh : undefined)

  useEffect(() => {
    if (!isHistorical) {
      setCollapsed(false)
    } else if (defaultCollapsed) {
      setCollapsed(true)
    }
  }, [defaultCollapsed, isHistorical, surface.surfaceId])

  const handleCopyMarkdown = () => {
    const md = serializeA2uiSurfaceToMarkdown(surface)
    if (!md) return
    void navigator.clipboard?.writeText(md).catch(() => {})
    setCopiedMd(true)
    window.setTimeout(() => setCopiedMd(false), 1500)
  }

  const wizardFields = extractAskUserWizardFields(surface)
  if (wizardFields && !compact) {
    return (
      <A2uiErrorBoundary surfaceId={surface.surfaceId}>
        <AskUserWizardCard
          surface={surface}
          fields={wizardFields}
          busyAction={busyAction}
          onUpdatePath={onUpdatePath}
          onAction={onAction}
        />
      </A2uiErrorBoundary>
    )
  }

  if (surface.state === "streaming") {
    const streamTitle = (surface.title || "").trim()
    return (
      <section
        data-a2ui-surface={surface.surfaceId}
        data-a2ui-state="streaming"
        data-a2ui-streaming={surface.surfaceId}
        className={cn(
          "rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/35",
          compact ? "px-3.5 py-2.5" : "px-4 py-3",
        )}
      >
        <div className="flex items-center gap-2 text-[12px] font-medium text-[var(--ai4j-text-muted)]">
          <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-[var(--ai4j-accent)]" />
          <span className="truncate">{streamTitle || "Generating structured view..."}</span>
        </div>
        <div className="mt-2.5 space-y-2">
          <div className="h-2.5 w-3/4 animate-pulse rounded bg-[var(--ai4j-alpha-soft)]" />
          <div className="h-2.5 w-1/2 animate-pulse rounded bg-[var(--ai4j-alpha-subtle)]" />
        </div>
      </section>
    )
  }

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
    if (!comp || !isComponentVisible(comp, surface.dataModel)) return null

    const nextVisited = new Set(visited)
    nextVisited.add(id)

    const compDisabled = readOnly || isComponentDisabled(comp, surface.dataModel)

    const ctx: A2uiRenderContext = {
      surface,
      readOnly,
      disabled: compDisabled,
      busyAction,
      renderChild: (childId, nextDepth) => renderNode(childId, nextDepth, nextVisited),
      onUpdatePath: (pointer, value) => onUpdatePath(surface.surfaceId, pointer, value),
      onTriggerCall: (componentId, call, options) => {
        if (readOnly) return
        const resolvedArgs = call.args
          ? (resolveDynamicValue(call.args, surface.dataModel) as Record<string, unknown>)
          : undefined
        const isStudioRpc =
          Boolean(onRpc) &&
          (options?.forceRpc === true ||
            call.name.startsWith("studio.") ||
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

    return <A2uiUnknownFallbackCard comp={comp} dataModel={surface.dataModel} />
  }

  const rootExists = Boolean(rootComp)
  const hasStateBadge = surface.state !== "active" || surface.blocking
  const showHeader = Boolean(headerTitle || hasStateBadge)
  const collapsedHint = isHistorical ? buildCollapsedHint(surface) : ""

  if (isHistorical && collapsed) {
    return (
      <A2uiErrorBoundary surfaceId={surface.surfaceId}>
        <section
          data-a2ui-surface={surface.surfaceId}
          data-a2ui-state={surface.state}
          data-a2ui-collapsed="true"
          className={cn(
            "rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/30 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]",
            surface.state === "expired" && "opacity-75",
          )}
        >
          <button
            type="button"
            aria-expanded="false"
            onClick={() => setCollapsed(false)}
            className="flex w-full items-center justify-between gap-3 px-3.5 py-2 text-left cursor-pointer"
          >
            <div className="flex min-w-0 items-center gap-2">
              <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
              <span className="truncate text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
                {headerTitle || surface.surfaceId}
              </span>
              {collapsedHint && (
                <span className="truncate text-[12px] text-[var(--ai4j-text-muted)]"> {collapsedHint}
                </span>
              )}
            </div>
            <StatePill state={surface.state} blocking={surface.blocking} />
          </button>
        </section>
      </A2uiErrorBoundary>
    )
  }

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
              <div className="text-[14px] font-semibold tracking-[-0.01em] text-[var(--ai4j-text-primary)]">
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

  const copyMarkdownButton = (
    <button
      type="button"
      data-a2ui-copy-md="true"
      data-copied={copiedMd ? "true" : "false"}
      aria-label={copiedMd ? "Copied Markdown" : "Copy Markdown"}
      title="Copy surface as Markdown"
      onClick={handleCopyMarkdown}
      className={cn(
        "inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[12px] font-medium transition-opacity duration-150 cursor-pointer",
        copiedMd
          ? "text-[var(--ai4j-success)] opacity-100"
          : "text-[var(--ai4j-text-muted)] opacity-0 hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover/a2ui:opacity-100 focus:opacity-100",
      )}
    >
      {copiedMd ? <Check className="h-3 w-3" /> : <Copy className="h-3 w-3" />}
      <span>{copiedMd ? "Copied" : "Markdown"}</span>
    </button>
  )

  return (
    <A2uiErrorBoundary surfaceId={surface.surfaceId}>
      <section
        data-a2ui-surface={surface.surfaceId}
        data-a2ui-state={surface.state}
        data-a2ui-collapsed="false"
        className={cn(
          "group/a2ui relative rounded-lg border transition-colors",
          surface.state !== "active"
            ? "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/30"
            : surface.blocking
              ? "border-[var(--ai4j-accent)]/35 bg-[var(--ai4j-surface-elevated)] shadow-[var(--ai4j-shadow-sm)]"
              : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/35",
          surface.state === "expired" && "opacity-75",
          compact ? "px-3.5 py-3" : "px-4 py-3.5",
        )}
      >
        {showHeader ? (
          <div className="mb-3 flex flex-wrap items-center justify-between gap-3 border-b border-[var(--ai4j-border-subtle)] pb-2">
            <div className="flex min-w-0 flex-1 items-center gap-1.5">
              {isHistorical && (
                <button
                  type="button"
                  aria-expanded="true"
                  aria-label="Collapse surface"
                  onClick={() => setCollapsed(true)}
                  className="-ml-1 rounded p-0.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  <ChevronDown className="h-3.5 w-3.5" />
                </button>
              )}
              <div className="min-w-0 flex-1">
                {headerTitle && (
                  <h3 className="truncate text-[14px] font-semibold tracking-[-0.01em] text-[var(--ai4j-text-primary)]">
                    {headerTitle}
                  </h3>
                )}
                {headerSubtitle && (
                  <p className="mt-0.5 truncate text-[12px] text-[var(--ai4j-text-muted)]">
                    {headerSubtitle}
                  </p>
                )}
              </div>
            </div>
            <div className="flex shrink-0 items-center gap-2">
              {copyMarkdownButton}
              <StatePill state={surface.state} blocking={surface.blocking} />
            </div>
          </div>
        ) : (
          <div className="absolute top-2 right-2 z-10">{copyMarkdownButton}</div>
        )}
        {effectiveConflict && (
          <div
            data-testid="w14-a2ui-version-conflict"
            data-auto-approve="false"
            role="status"
            className="mb-3 flex flex-wrap items-center justify-between gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-warning)]"
          >
            <div className="flex min-w-0 items-center gap-1.5">
              <AlertTriangle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span className="break-words">
                {effectiveConflict.message ||
                  t("w14Resilience.versionConflictNotice", {
                    defaultValue: "Surface state changed on the server; refresh the authoritative snapshot before retrying.",
                  })}
              </span>
            </div>
            {effectiveRefresh && (
              <button
                type="button"
                data-testid="w14-a2ui-conflict-refresh"
                onClick={() => effectiveRefresh(surface.surfaceId)}
                className="inline-flex items-center gap-1 rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-surface-elevated)] px-2 py-1 text-[12px] font-medium text-[var(--ai4j-text-primary)] hover:bg-[var(--ai4j-surface-2)] cursor-pointer"
              >
                <RefreshCw className="h-3 w-3" aria-hidden="true" />
                <span>{t("w14Resilience.versionConflictRefresh", { defaultValue: "Refresh" })}</span>
              </button>
            )}
          </div>
        )}
        {renderBodyContent()}
      </section>
    </A2uiErrorBoundary>
  )
}

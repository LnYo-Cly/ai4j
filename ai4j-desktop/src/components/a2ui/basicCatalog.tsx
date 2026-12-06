import {
  AlertCircle,
  AlertTriangle,
  CheckCircle2,
  ChevronRight,
  ExternalLink,
  FileText,
  Folder,
  Info,
  Link2,
  Search,
  Sparkles,
  Terminal,
  Volume2,
  X,
} from "lucide-react"
import { type ReactNode, useState } from "react"
import type { A2uiComponent, A2uiSurfaceState } from "@/a2ui/types"
import { renderBasicInputComponent } from "@/components/a2ui/basicInputs"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Button } from "@/components/ui/button"
import { isSafeA2uiUrl, resolveDynamicValue } from "@/lib/a2uiStore"
import { cn } from "@/lib/utils"

export interface A2uiRenderContext {
  surface: A2uiSurfaceState
  readOnly: boolean
  disabled?: boolean
  busyAction?: string | null
  renderChild: (id: string, depth: number) => ReactNode
  onUpdatePath: (pointer: string, value: unknown) => void
  onTriggerCall: (
    componentId: string,
    call: { name: string; catalogId?: string; args?: Record<string, unknown> },
    options?: { forceRpc?: boolean },
  ) => void
  onOpenFile?: (path: string) => void
}

const GAP_MAP: Record<string, string> = {
  none: "gap-0",
  xs: "gap-1.5",
  sm: "gap-3",
  md: "gap-3.5",
  lg: "gap-4",
}

function asString(val: unknown, fallback = ""): string {
  if (val === undefined || val === null) return fallback
  return String(val)
}

function resolveProp(comp: A2uiComponent, key: string, ctx: A2uiRenderContext): unknown {
  return resolveDynamicValue(comp[key], ctx.surface.dataModel)
}

function renderNamedIcon(name: string, className: string): ReactNode {
  const key = name.trim().toLowerCase()
  switch (key) {
    case "check":
    case "success":
    case "check-circle":
      return <CheckCircle2 className={className} />
    case "alert":
    case "warning":
      return <AlertTriangle className={className} />
    case "error":
      return <AlertCircle className={className} />
    case "file":
    case "document":
      return <FileText className={className} />
    case "folder":
      return <Folder className={className} />
    case "search":
      return <Search className={className} />
    case "terminal":
    case "code":
      return <Terminal className={className} />
    case "link":
      return <Link2 className={className} />
    case "sparkles":
    case "ai":
      return <Sparkles className={className} />
    case "chevron":
    case "arrow":
      return <ChevronRight className={className} />
    default:
      return <Info className={className} />
  }
}

function TabsPrimitive({
  comp,
  ctx,
  depth,
}: {
  comp: A2uiComponent
  ctx: A2uiRenderContext
  depth: number
}) {
  const rawTabs = Array.isArray(comp.tabs) ? comp.tabs : []
  const childIds = Array.isArray(comp.children) ? comp.children : []
  const tabDefs =
    rawTabs.length > 0
      ? rawTabs.map((item, idx) => {
          if (typeof item === "string") {
            return { label: item, childId: childIds[idx] }
          }
          const rec = (item || {}) as Record<string, unknown>
          return {
            label: asString(resolveDynamicValue(rec.title ?? rec.label, ctx.surface.dataModel), `Tab ${idx + 1}`),
            childId: asString(rec.child, childIds[idx] || ""),
          }
        })
      : childIds.map((id, idx) => ({ label: `Tab ${idx + 1}`, childId: id }))

  const [activeIdx, setActiveIdx] = useState(0)
  const safeIdx = Math.min(activeIdx, Math.max(0, tabDefs.length - 1))
  const current = tabDefs[safeIdx]

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap gap-4 border-b border-[var(--ai4j-border-subtle)]">
        {tabDefs.map((tab, idx) => (
          <button
            key={`${comp.id}-tab-${idx}`}
            type="button"
            onClick={() => setActiveIdx(idx)}
            className={cn(
              "-mb-px border-b-2 pb-2 text-[12.5px] font-medium transition-colors cursor-pointer",
              idx === safeIdx
                ? "border-[var(--ai4j-accent)] text-[var(--ai4j-text-primary)]"
                : "border-transparent text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            {tab.label}
          </button>
        ))}
      </div>
      <div>{current?.childId ? ctx.renderChild(current.childId, depth + 1) : null}</div>
    </div>
  )
}

function ModalPrimitive({
  comp,
  ctx,
  depth,
}: {
  comp: A2uiComponent
  ctx: A2uiRenderContext
  depth: number
}) {
  const title = asString(resolveProp(comp, "title", ctx), "Details")
  const initialOpen = Boolean(resolveProp(comp, "open", ctx))
  const [open, setOpen] = useState(initialOpen)
  const childIds = comp.child ? [comp.child] : comp.children || []

  return (
    <div>
      <Button type="button" variant="outline" size="sm" onClick={() => setOpen(true)}>
        {title}
      </Button>
      {open && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/45 p-4 backdrop-blur-[1px]">
          <div className="w-full max-w-lg rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-5 shadow-[var(--ai4j-shadow-lg)]">
            <div className="mb-3 flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] pb-2.5">
              <span className="text-[13.5px] font-semibold text-[var(--ai4j-text-primary)]">{title}</span>
              <button
                type="button"
                onClick={() => setOpen(false)}
                className="rounded-md p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
            <div className="space-y-3">{childIds.map((id) => ctx.renderChild(id, depth + 1))}</div>
          </div>
        </div>
      )}
    </div>
  )
}

/**
 * Renders any of the 18 standard A2UI v1.0 Basic Catalog primitives using flat editorial layout
 * primitives (hairlines, grids, and whitespace instead of nested bordered cards).
 */
export function renderBasicComponent(
  comp: A2uiComponent,
  ctx: A2uiRenderContext,
  depth: number,
): ReactNode | undefined {
  const inputNode = renderBasicInputComponent(comp, ctx, depth)
  if (inputNode !== undefined) return inputNode

  const type = comp.component
  const gapKey = asString(resolveProp(comp, "gap", ctx), "sm")
  const gapClass = GAP_MAP[gapKey] || "gap-3"
  const childIds = comp.child ? [comp.child] : Array.isArray(comp.children) ? comp.children : []

  switch (type) {
    case "Column": {
      const rendered = childIds
        .map((id) => ({ id, node: ctx.renderChild(id, depth + 1) }))
        .filter((entry) => entry.node !== null && entry.node !== undefined)
      return (
        <div className={cn("flex flex-col", gapClass)}>
          {rendered.map((entry) => (
            <div key={entry.id} className="min-w-0">
              {entry.node}
            </div>
          ))}
        </div>
      )
    }

    case "Row": {
      const rendered = childIds
        .map((id) => ({ id, node: ctx.renderChild(id, depth + 1) }))
        .filter((entry) => entry.node !== null && entry.node !== undefined)

      const allMetrics =
        rendered.length >= 2 &&
        rendered.every((entry) => ctx.surface.components[entry.id]?.component === "KeyValueMetric")

      if (allMetrics) {
        const colCount = rendered.length === 2 ? 2 : rendered.length === 4 ? 4 : 3
        const gridCols =
          colCount === 2
            ? "grid-cols-1 sm:grid-cols-2"
            : colCount === 4
              ? "grid-cols-2 sm:grid-cols-4"
              : "grid-cols-1 sm:grid-cols-3"
        return (
          <div data-a2ui-grid="metrics" className={cn("grid items-start gap-y-3.5", gridCols)}>
            {rendered.map((entry, idx) => {
              const colPos = idx % colCount
              const isRowStart = colPos === 0
              const isRowEnd = colPos === colCount - 1 || idx === rendered.length - 1
              const isLaterRow = idx >= colCount
              return (
                <div
                  key={entry.id}
                  className={cn(
                    "min-w-0",
                    !isRowStart && "sm:border-l sm:border-[var(--ai4j-border-subtle)] sm:pl-4",
                    !isRowEnd && "sm:pr-4",
                    isLaterRow && "sm:border-t sm:border-[var(--ai4j-border-subtle)] sm:pt-3",
                  )}
                >
                  {entry.node}
                </div>
              )
            })}
          </div>
        )
      }

      const allSections =
        rendered.length >= 2 &&
        rendered.every((entry) => {
          const t = ctx.surface.components[entry.id]?.component
          return t === "Card" || t === "RagCitationCard"
        })

      if (allSections) {
        const gridCols =
          rendered.length === 2
            ? "grid-cols-1 sm:grid-cols-2"
            : rendered.length === 4
              ? "grid-cols-1 sm:grid-cols-2 lg:grid-cols-4"
              : "grid-cols-1 sm:grid-cols-3"
        return (
          <div data-a2ui-grid="sections" className={cn("grid items-start gap-4", gridCols)}>
            {rendered.map((entry) => (
              <div key={entry.id} className="min-w-0">
                {entry.node}
              </div>
            ))}
          </div>
        )
      }

      return (
        <div className={cn("flex flex-wrap items-center gap-2", gapKey === "none" && "gap-0")}>
          {rendered.map((entry) => (
            <div key={entry.id} className="min-w-0">
              {entry.node}
            </div>
          ))}
        </div>
      )
    }

    case "List": {
      const horizontal = asString(resolveProp(comp, "direction", ctx)) === "horizontal"
      const items = resolveProp(comp, "items", ctx)
      return (
        <div
          className={cn(
            horizontal
              ? "flex flex-row flex-wrap gap-3"
              : "divide-y divide-[var(--ai4j-border-subtle)]",
          )}
        >
          {childIds.map((id) => {
            const node = ctx.renderChild(id, depth + 1)
            return node !== null && node !== undefined ? (
              <div key={id} className={horizontal ? "min-w-0" : "py-2 first:pt-0 last:pb-0"}>
                {node}
              </div>
            ) : null
          })}
          {childIds.length === 0 && Array.isArray(items) && items.map((item, idx) => (
            <div
              key={`${comp.id}-item-${idx}`}
              className={cn(
                "text-[12.5px] text-[var(--ai4j-text-secondary)]",
                horizontal
                  ? "rounded-md bg-[var(--ai4j-alpha-subtle)] px-2.5 py-1"
                  : "py-2 first:pt-0 last:pb-0",
              )}
            >
              {typeof item === "string" ? item : JSON.stringify(item)}
            </div>
          ))}
        </div>
      )
    }

    case "Card": {
      // Nested Card renders as a borderless quiet section rather than a stacked box-in-box
      const title = asString(resolveProp(comp, "title", ctx))
      const subtitle = asString(resolveProp(comp, "subtitle", ctx))
      const rendered = childIds
        .map((id) => ({ id, node: ctx.renderChild(id, depth + 1) }))
        .filter((entry) => entry.node !== null && entry.node !== undefined)
      return (
        <div className="space-y-2.5 border-l-2 border-[var(--ai4j-border-default)] pl-3.5 py-0.5">
          {(title || subtitle) && (
            <div className="space-y-0.5">
              {title && (
                <div className="text-[13px] font-semibold tracking-[-0.01em] text-[var(--ai4j-text-primary)]">
                  {title}
                </div>
              )}
              {subtitle && (
                <div className="text-[11.5px] text-[var(--ai4j-text-muted)]">{subtitle}</div>
              )}
            </div>
          )}
          <div className="space-y-2.5">
            {rendered.map((entry) => (
              <div key={entry.id}>{entry.node}</div>
            ))}
          </div>
        </div>
      )
    }

    case "Modal":
      return <ModalPrimitive comp={comp} ctx={ctx} depth={depth} />

    case "Tabs":
      return <TabsPrimitive comp={comp} ctx={ctx} depth={depth} />

    case "Divider": {
      const vertical = asString(resolveProp(comp, "orientation", ctx)) === "vertical"
      return vertical ? (
        <div className="mx-1 h-4 w-px bg-[var(--ai4j-border-subtle)]" />
      ) : (
        <hr className="my-0.5 border-0 border-t border-[var(--ai4j-border-subtle)]" />
      )
    }

    case "Text": {
      const text = asString(resolveProp(comp, "text", ctx))
      const variant = asString(resolveProp(comp, "variant", ctx), "body").toLowerCase()
      if (variant === "markdown") {
        return <MarkdownRenderer content={text} onOpenFile={ctx.onOpenFile} />
      }
      const cls =
        variant === "h1"
          ? "text-[16px] font-semibold tracking-[-0.015em] text-[var(--ai4j-text-primary)]"
          : variant === "h2"
            ? "text-[14.5px] font-semibold tracking-[-0.01em] text-[var(--ai4j-text-primary)]"
            : variant === "h3"
              ? "text-[13px] font-semibold text-[var(--ai4j-text-primary)]"
              : variant === "caption" || variant === "muted"
                ? "text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]"
                : "text-[13px] leading-relaxed text-[var(--ai4j-text-secondary)]"
      return <div className={cn("whitespace-pre-wrap break-words", cls)}>{text}</div>
    }

    case "Image": {
      const url = asString(resolveProp(comp, "url", ctx))
      const alt = asString(resolveProp(comp, "alt", ctx), "A2UI image")
      if (!isSafeA2uiUrl(url)) {
        return (
          <div className="inline-flex items-center gap-1.5 rounded-md bg-amber-500/10 px-2.5 py-1 text-[11.5px] text-[var(--ai4j-warning)]">
            <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
            <span>Blocked unsafe image URL</span>
          </div>
        )
      }
      return (
        <img
          src={url}
          alt={alt}
          loading="lazy"
          className="max-h-72 max-w-full rounded-lg border border-[var(--ai4j-border-subtle)] object-contain"
        />
      )
    }

    case "Icon": {
      const name = asString(resolveProp(comp, "name", ctx), "info")
      const tone = asString(resolveProp(comp, "tone", ctx))
      const toneClass =
        tone === "success"
          ? "text-[var(--ai4j-success)]"
          : tone === "warning"
            ? "text-[var(--ai4j-warning)]"
            : tone === "error" || tone === "danger"
              ? "text-[var(--ai4j-danger)]"
              : "text-[var(--ai4j-text-muted)]"
      return <span className="inline-flex items-center">{renderNamedIcon(name, cn("h-4 w-4", toneClass))}</span>
    }

    case "Video": {
      const url = asString(resolveProp(comp, "url", ctx))
      const poster = asString(resolveProp(comp, "poster", ctx))
      if (!isSafeA2uiUrl(url)) {
        return <div className="text-[11.5px] text-[var(--ai4j-warning)]">Blocked unsafe video URL</div>
      }
      return (
        <video
          src={url}
          poster={poster && isSafeA2uiUrl(poster) ? poster : undefined}
          controls
          className="max-h-72 w-full rounded-lg border border-[var(--ai4j-border-subtle)]"
        />
      )
    }

    case "AudioPlayer": {
      const url = asString(resolveProp(comp, "url", ctx))
      const title = asString(resolveProp(comp, "title", ctx), "Audio")
      if (!isSafeA2uiUrl(url)) {
        return <div className="text-[11.5px] text-[var(--ai4j-warning)]">Blocked unsafe audio URL</div>
      }
      return (
        <div className="flex items-center gap-2.5 py-1">
          <Volume2 className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
          <span className="text-[12px] font-medium text-[var(--ai4j-text-secondary)]">{title}</span>
          <audio src={url} controls className="h-8 flex-1" />
        </div>
      )
    }

    default:
      return undefined
  }
}

export { ExternalLink }

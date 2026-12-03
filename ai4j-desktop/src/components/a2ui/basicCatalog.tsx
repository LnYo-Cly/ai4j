import {
  AlertCircle,
  AlertTriangle,
  Check,
  CheckCircle2,
  ChevronRight,
  ExternalLink,
  FileText,
  Folder,
  Info,
  Link2,
  Play,
  Search,
  Sparkles,
  Terminal,
  Volume2,
  X,
} from "lucide-react"
import { type ReactNode, useState } from "react"
import type { A2uiComponent, A2uiSurfaceState } from "@/a2ui/types"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import {
  isPathDirective,
  isSafeA2uiUrl,
  normalizePointer,
  resolveCallDirective,
  resolveDynamicValue,
} from "@/lib/a2uiStore"
import { cn } from "@/lib/utils"

export interface A2uiRenderContext {
  surface: A2uiSurfaceState
  readOnly: boolean
  busyAction?: string | null
  renderChild: (id: string, depth: number) => ReactNode
  onUpdatePath: (pointer: string, value: unknown) => void
  onTriggerCall: (
    componentId: string,
    call: { name: string; catalogId?: string; args?: Record<string, unknown> },
  ) => void
  onOpenFile?: (path: string) => void
}

const GAP_MAP: Record<string, string> = {
  none: "gap-0",
  xs: "gap-1.5",
  sm: "gap-2",
  md: "gap-3",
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
    <div className="space-y-2.5">
      <div className="flex flex-wrap gap-1 border-b border-zinc-200/80 pb-1.5 dark:border-zinc-800">
        {tabDefs.map((tab, idx) => (
          <button
            key={`${comp.id}-tab-${idx}`}
            type="button"
            onClick={() => setActiveIdx(idx)}
            className={cn(
              "rounded-lg px-2.5 py-1 text-[12px] font-medium transition-colors cursor-pointer",
              idx === safeIdx
                ? "bg-zinc-900 text-white dark:bg-zinc-100 dark:text-zinc-900"
                : "text-zinc-600 hover:bg-zinc-100 dark:text-zinc-400 dark:hover:bg-zinc-800/70",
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
          <div className="w-full max-w-lg rounded-2xl border border-zinc-200 bg-white p-4 shadow-xl dark:border-zinc-800 dark:bg-zinc-950">
            <div className="mb-3 flex items-center justify-between gap-2 border-b border-zinc-100 pb-2 dark:border-zinc-800">
              <span className="text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">{title}</span>
              <button
                type="button"
                onClick={() => setOpen(false)}
                className="rounded-md p-1 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 cursor-pointer"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
            <div className="space-y-2.5">{childIds.map((id) => ctx.renderChild(id, depth + 1))}</div>
          </div>
        </div>
      )}
    </div>
  )
}

/**
 * Renders any of the 18 standard A2UI v1.0 Basic Catalog primitives.
 * Returns `undefined` if `comp.component` is not in the Basic Catalog.
 */
export function renderBasicComponent(
  comp: A2uiComponent,
  ctx: A2uiRenderContext,
  depth: number,
): ReactNode | undefined {
  const type = comp.component
  const gapClass = GAP_MAP[asString(resolveProp(comp, "gap", ctx), "sm")] || "gap-2"
  const childIds = comp.child ? [comp.child] : Array.isArray(comp.children) ? comp.children : []

  switch (type) {
    case "Column":
      return (
        <div className={cn("flex flex-col", gapClass)}>
          {childIds.map((id) => (
            <div key={id}>{ctx.renderChild(id, depth + 1)}</div>
          ))}
        </div>
      )

    case "Row":
      return (
        <div className={cn("flex flex-wrap items-center", gapClass)}>
          {childIds.map((id) => (
            <div key={id} className="min-w-0">
              {ctx.renderChild(id, depth + 1)}
            </div>
          ))}
        </div>
      )

    case "List": {
      const horizontal = asString(resolveProp(comp, "direction", ctx)) === "horizontal"
      const items = resolveProp(comp, "items", ctx)
      return (
        <div className={cn("flex", horizontal ? "flex-row flex-wrap gap-2" : "flex-col gap-2")}>
          {childIds.map((id) => (
            <div key={id}>{ctx.renderChild(id, depth + 1)}</div>
          ))}
          {childIds.length === 0 && Array.isArray(items) && items.map((item, idx) => (
            <div
              key={`${comp.id}-item-${idx}`}
              className="rounded-lg border border-zinc-200/70 bg-zinc-50/70 px-2.5 py-1.5 text-[12.5px] text-zinc-700 dark:border-zinc-800 dark:bg-zinc-900/60 dark:text-zinc-200"
            >
              {typeof item === "string" ? item : JSON.stringify(item)}
            </div>
          ))}
        </div>
      )
    }

    case "Card": {
      const title = asString(resolveProp(comp, "title", ctx))
      const subtitle = asString(resolveProp(comp, "subtitle", ctx))
      return (
        <div className="rounded-xl border border-zinc-200/85 bg-white/95 p-3.5 shadow-2xs dark:border-zinc-800/90 dark:bg-zinc-900/85">
          {(title || subtitle) && (
            <div className="mb-2.5 space-y-0.5">
              {title && <div className="text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">{title}</div>}
              {subtitle && <div className="text-[12px] text-zinc-500 dark:text-zinc-400">{subtitle}</div>}
            </div>
          )}
          <div className="space-y-2.5">{childIds.map((id) => <div key={id}>{ctx.renderChild(id, depth + 1)}</div>)}</div>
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
        <div className="mx-1 h-4 w-px bg-zinc-200 dark:bg-zinc-800" />
      ) : (
        <hr className="my-1 border-zinc-200/80 dark:border-zinc-800" />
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
          ? "text-[17px] font-semibold tracking-tight text-zinc-900 dark:text-zinc-50"
          : variant === "h2"
            ? "text-[15px] font-semibold text-zinc-900 dark:text-zinc-100"
            : variant === "h3"
              ? "text-[13.5px] font-semibold text-zinc-800 dark:text-zinc-100"
              : variant === "caption" || variant === "muted"
                ? "text-[11.5px] text-zinc-500 dark:text-zinc-400"
                : "text-[13px] leading-relaxed text-zinc-700 dark:text-zinc-200"
      return <div className={cn("whitespace-pre-wrap break-words", cls)}>{text}</div>
    }

    case "Image": {
      const url = asString(resolveProp(comp, "url", ctx))
      const alt = asString(resolveProp(comp, "alt", ctx), "A2UI image")
      if (!isSafeA2uiUrl(url)) {
        return (
          <div className="inline-flex items-center gap-1.5 rounded-lg border border-amber-200/80 bg-amber-50/70 px-2.5 py-1.5 text-[11.5px] text-amber-800 dark:border-amber-900/60 dark:bg-amber-950/30 dark:text-amber-300">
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
          className="max-h-72 max-w-full rounded-lg border border-zinc-200/70 object-contain dark:border-zinc-800"
        />
      )
    }

    case "Icon": {
      const name = asString(resolveProp(comp, "name", ctx), "info")
      const tone = asString(resolveProp(comp, "tone", ctx))
      const toneClass =
        tone === "success"
          ? "text-emerald-600 dark:text-emerald-400"
          : tone === "warning"
            ? "text-amber-600 dark:text-amber-400"
            : tone === "error" || tone === "danger"
              ? "text-rose-600 dark:text-rose-400"
              : "text-zinc-500 dark:text-zinc-400"
      return <span className="inline-flex items-center">{renderNamedIcon(name, cn("h-4 w-4", toneClass))}</span>
    }

    case "Video": {
      const url = asString(resolveProp(comp, "url", ctx))
      const poster = asString(resolveProp(comp, "poster", ctx))
      if (!isSafeA2uiUrl(url)) {
        return <div className="text-[11.5px] text-amber-600">Blocked unsafe video URL</div>
      }
      return (
        <video
          src={url}
          poster={poster && isSafeA2uiUrl(poster) ? poster : undefined}
          controls
          className="max-h-72 w-full rounded-lg border border-zinc-200/80 dark:border-zinc-800"
        />
      )
    }

    case "AudioPlayer": {
      const url = asString(resolveProp(comp, "url", ctx))
      const title = asString(resolveProp(comp, "title", ctx), "Audio")
      if (!isSafeA2uiUrl(url)) {
        return <div className="text-[11.5px] text-amber-600">Blocked unsafe audio URL</div>
      }
      return (
        <div className="flex items-center gap-2 rounded-lg border border-zinc-200/80 bg-zinc-50/70 px-2.5 py-2 dark:border-zinc-800 dark:bg-zinc-900/50">
          <Volume2 className="h-4 w-4 shrink-0 text-zinc-500" />
          <span className="text-[12px] font-medium text-zinc-700 dark:text-zinc-200">{title}</span>
          <audio src={url} controls className="h-8 flex-1" />
        </div>
      )
    }

    case "Button": {
      const label = asString(resolveProp(comp, "label", ctx), "Action")
      const variantRaw = asString(resolveProp(comp, "variant", ctx), "secondary").toLowerCase()
      const call =
        resolveCallDirective(comp.action, ctx.surface.dataModel) ||
        (typeof comp.action === "string" ? { name: comp.action } : null)
      const isBusy = Boolean(call && ctx.busyAction === `${comp.id}:${call.name}`)
      const btnVariant =
        variantRaw === "primary"
          ? "primary"
          : variantRaw === "destructive" || variantRaw === "danger"
            ? "destructive"
            : variantRaw === "ghost"
              ? "ghost"
              : "outline"

      return (
        <Button
          type="button"
          size="sm"
          variant={btnVariant}
          disabled={ctx.readOnly || isBusy || !call}
          onClick={() => call && ctx.onTriggerCall(comp.id, call)}
          className="h-8 rounded-lg px-3 text-[12px]"
        >
          {isBusy ? <Play className="mr-1.5 h-3 w-3 animate-pulse" /> : null}
          {comp.child ? ctx.renderChild(comp.child, depth + 1) : label}
        </Button>
      )
    }

    case "TextField": {
      const label = asString(resolveProp(comp, "label", ctx))
      const placeholder = asString(resolveProp(comp, "placeholder", ctx))
      const boundPath = isPathDirective(comp.value) ? normalizePointer(comp.value["@path"]) : null
      const currentVal = asString(resolveProp(comp, "value", ctx))
      const errorMsg = boundPath ? ctx.surface.validationErrors[boundPath] : undefined
      return (
        <label className="block space-y-1">
          {label && <span className="block text-[12px] font-medium text-zinc-700 dark:text-zinc-300">{label}</span>}
          <Input
            value={currentVal}
            placeholder={placeholder}
            disabled={ctx.readOnly}
            onChange={(e) => boundPath && ctx.onUpdatePath(boundPath, e.target.value)}
            className={cn(
              "h-8 text-[12.5px]",
              errorMsg && "border-rose-400 focus-visible:ring-rose-400",
            )}
          />
          {errorMsg && <span className="block text-[11px] text-rose-600 dark:text-rose-400">{errorMsg}</span>}
        </label>
      )
    }

    case "CheckBox": {
      const label = asString(resolveProp(comp, "label", ctx))
      const boundPath = isPathDirective(comp.value) ? normalizePointer(comp.value["@path"]) : null
      const checked = Boolean(resolveProp(comp, "value", ctx))
      return (
        <label
          className={cn(
            "inline-flex items-center gap-2 text-[12.5px] text-zinc-700 dark:text-zinc-200 select-none",
            ctx.readOnly ? "opacity-65" : "cursor-pointer",
          )}
        >
          <input
            type="checkbox"
            checked={checked}
            disabled={ctx.readOnly}
            onChange={(e) => boundPath && ctx.onUpdatePath(boundPath, e.target.checked)}
            className="h-4 w-4 rounded border-zinc-300 accent-zinc-900 dark:border-zinc-700 dark:accent-zinc-100"
          />
          <span>{label}</span>
        </label>
      )
    }

    case "ChoicePicker": {
      const label = asString(resolveProp(comp, "label", ctx))
      const boundPath = isPathDirective(comp.value) ? normalizePointer(comp.value["@path"]) : null
      const multiple = Boolean(resolveProp(comp, "multiple", ctx))
      const currentVal = resolveProp(comp, "value", ctx)
      const selectedList = Array.isArray(currentVal)
        ? currentVal.map((v) => String(v))
        : currentVal !== undefined && currentVal !== null && String(currentVal) !== ""
          ? [String(currentVal)]
          : []
      const rawOptions = Array.isArray(comp.options) ? comp.options : []
      const options = rawOptions.map((item) => {
        if (typeof item === "string") return { value: item, label: item }
        const rec = (item || {}) as Record<string, unknown>
        const value = asString(resolveDynamicValue(rec.value, ctx.surface.dataModel))
        const optLabel = asString(resolveDynamicValue(rec.label, ctx.surface.dataModel), value)
        return { value, label: optLabel }
      })
      const errorMsg = boundPath ? ctx.surface.validationErrors[boundPath] : undefined

      const toggleOption = (val: string) => {
        if (ctx.readOnly || !boundPath) return
        if (multiple) {
          const next = selectedList.includes(val)
            ? selectedList.filter((x) => x !== val)
            : [...selectedList, val]
          ctx.onUpdatePath(boundPath, next)
        } else {
          ctx.onUpdatePath(boundPath, val)
        }
      }

      return (
        <div className="space-y-1.5">
          {label && <div className="text-[12px] font-medium text-zinc-700 dark:text-zinc-300">{label}</div>}
          <div className="flex flex-wrap gap-1.5">
            {options.map((opt) => {
              const active = selectedList.includes(opt.value)
              return (
                <button
                  key={opt.value}
                  type="button"
                  disabled={ctx.readOnly}
                  onClick={() => toggleOption(opt.value)}
                  className={cn(
                    "inline-flex items-center gap-1 rounded-lg border px-2.5 py-1 text-[12px] font-medium transition-colors",
                    active
                      ? "border-zinc-900 bg-zinc-900 text-white dark:border-zinc-100 dark:bg-zinc-100 dark:text-zinc-900"
                      : "border-zinc-200 bg-white text-zinc-700 hover:bg-zinc-50 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800",
                    ctx.readOnly ? "opacity-65 cursor-not-allowed" : "cursor-pointer",
                  )}
                >
                  {active && <Check className="h-3 w-3 shrink-0" />}
                  <span>{opt.label}</span>
                </button>
              )
            })}
          </div>
          {errorMsg && <span className="block text-[11px] text-rose-600 dark:text-rose-400">{errorMsg}</span>}
        </div>
      )
    }

    case "Slider": {
      const label = asString(resolveProp(comp, "label", ctx))
      const boundPath = isPathDirective(comp.value) ? normalizePointer(comp.value["@path"]) : null
      const min = Number(resolveProp(comp, "min", ctx) ?? 0)
      const max = Number(resolveProp(comp, "max", ctx) ?? 100)
      const step = Number(resolveProp(comp, "step", ctx) ?? 1)
      const current = Number(resolveProp(comp, "value", ctx) ?? min)
      return (
        <div className="space-y-1">
          <div className="flex items-center justify-between text-[12px]">
            <span className="font-medium text-zinc-700 dark:text-zinc-300">{label}</span>
            <span className="font-mono text-[11.5px] text-zinc-500">{Number.isNaN(current) ? min : current}</span>
          </div>
          <input
            type="range"
            min={min}
            max={max}
            step={step}
            disabled={ctx.readOnly}
            value={Number.isNaN(current) ? min : current}
            onChange={(e) => boundPath && ctx.onUpdatePath(boundPath, Number(e.target.value))}
            className="w-full accent-zinc-900 dark:accent-zinc-100"
          />
        </div>
      )
    }

    case "DateTimeInput": {
      const label = asString(resolveProp(comp, "label", ctx))
      const boundPath = isPathDirective(comp.value) ? normalizePointer(comp.value["@path"]) : null
      const rawMode = asString(resolveProp(comp, "mode", ctx)).toLowerCase()
      const enableDate = resolveProp(comp, "enableDate", ctx)
      const enableTime = resolveProp(comp, "enableTime", ctx)
      const mode =
        rawMode ||
        (enableDate === false && enableTime === true
          ? "time"
          : enableDate !== false && enableTime === true
            ? "datetime"
            : "date")
      const inputType = mode === "time" ? "time" : mode === "datetime" ? "datetime-local" : "date"
      const current = asString(resolveProp(comp, "value", ctx))
      return (
        <label className="block space-y-1">
          {label && <span className="block text-[12px] font-medium text-zinc-700 dark:text-zinc-300">{label}</span>}
          <Input
            type={inputType}
            value={current}
            disabled={ctx.readOnly}
            onChange={(e) => boundPath && ctx.onUpdatePath(boundPath, e.target.value)}
            className="h-8 text-[12.5px]"
          />
        </label>
      )
    }

    default:
      return undefined
  }
}

export { ExternalLink }

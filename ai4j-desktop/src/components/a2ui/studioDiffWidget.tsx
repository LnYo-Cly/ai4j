import { Columns2, FileDiff, Rows2 } from "lucide-react"
import { useState } from "react"
import type { A2uiComponent } from "@/a2ui/types"
import type { A2uiRenderContext } from "@/components/a2ui/basicCatalog"
import { PierreDiffSurface } from "@/components/ai/PierreCodeViewer"
import { Button } from "@/components/ui/button"
import { resolveCallDirective, resolveDynamicValue } from "@/lib/a2uiStore"
import { countUnifiedDiffStats, resolveDiffPatch } from "@/lib/a2uiWave2"
import { cn } from "@/lib/utils"

function asString(val: unknown, fallback = ""): string {
  if (val === undefined || val === null) return fallback
  return String(val)
}

/**
 * Approval-safe declarative `DiffView` reusing `PierreDiffSurface` (`@pierre/diffs`).
 * Never mutates disk directly; optional `actions` dispatch standard A2UI `@call` actions.
 */
export function StudioDiffWidget({
  comp,
  ctx,
}: {
  comp: A2uiComponent
  ctx: A2uiRenderContext
}) {
  const defaultModeRaw = asString(
    resolveDynamicValue(comp.viewMode ?? comp.mode, ctx.surface.dataModel),
    "unified",
  )
    .trim()
    .toLowerCase()
  const [mode, setMode] = useState<"unified" | "split">(
    defaultModeRaw === "split" ? "split" : "unified",
  )

  const { filePath, patch } = resolveDiffPatch(comp, ctx.surface.dataModel)
  if (!patch) return null

  const title = asString(resolveDynamicValue(comp.title, ctx.surface.dataModel)).trim()
  const stats = countUnifiedDiffStats(patch)
  const rawActions = Array.isArray(comp.actions) ? comp.actions : []
  const actionsDisabled = ctx.readOnly || Boolean(ctx.disabled)

  return (
    <div
      data-a2ui-diff="true"
      data-a2ui-diff-mode={mode}
      className="overflow-hidden rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)]"
    >
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/70 px-3 py-1.5">
        <div className="flex min-w-0 items-center gap-2">
          <FileDiff className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
          {ctx.onOpenFile ? (
            <button
              type="button"
              onClick={() => ctx.onOpenFile?.(filePath)}
              className="truncate font-mono text-[11.5px] font-medium text-[var(--ai4j-text-primary)] hover:text-[var(--ai4j-accent)] hover:underline cursor-pointer"
            >
              {filePath}
            </button>
          ) : (
            <span className="truncate font-mono text-[11.5px] font-medium text-[var(--ai4j-text-primary)]">
              {filePath}
            </span>
          )}
          {title && title !== filePath && (
            <span className="truncate text-[11px] text-[var(--ai4j-text-muted)]">· {title}</span>
          )}
          <span className="inline-flex items-center gap-1.5 font-mono text-[10.5px] tabular-nums">
            <span className="text-[var(--ai4j-diff-added)]">+{stats.added}</span>
            <span className="text-[var(--ai4j-diff-removed)]">-{stats.removed}</span>
          </span>
        </div>

        <div className="inline-flex items-center rounded-md bg-[var(--ai4j-surface-2)] p-0.5 text-[11px]">
          <button
            type="button"
            data-a2ui-diff-toggle="unified"
            aria-pressed={mode === "unified"}
            onClick={() => setMode("unified")}
            className={cn(
              "inline-flex items-center gap-1 rounded px-2 py-0.5 font-medium transition-colors cursor-pointer",
              mode === "unified"
                ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-2xs"
                : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <Rows2 className="h-3 w-3" />
            <span>Unified</span>
          </button>
          <button
            type="button"
            data-a2ui-diff-toggle="split"
            aria-pressed={mode === "split"}
            onClick={() => setMode("split")}
            className={cn(
              "inline-flex items-center gap-1 rounded px-2 py-0.5 font-medium transition-colors cursor-pointer",
              mode === "split"
                ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-2xs"
                : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <Columns2 className="h-3 w-3" />
            <span>Split</span>
          </button>
        </div>
      </div>

      <div className="max-h-96 overflow-auto">
        <PierreDiffSurface patch={patch} fileName={filePath} diffStyle={mode} />
      </div>

      {rawActions.length > 0 && (
        <div className="flex flex-wrap items-center justify-end gap-2 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/45 px-3 py-2">
          {rawActions.map((item, idx) => {
            if (!item || typeof item !== "object") return null
            const rec = item as Record<string, unknown>
            const label = asString(resolveDynamicValue(rec.label, ctx.surface.dataModel), "Action").trim()
            const variantRaw = asString(
              resolveDynamicValue(rec.variant, ctx.surface.dataModel),
              "secondary",
            ).toLowerCase()
            const call =
              resolveCallDirective(rec.action, ctx.surface.dataModel) ||
              (typeof rec.action === "string" ? { name: rec.action } : null)
            if (!call) return null
            const isBusy = ctx.busyAction === `${comp.id}:${call.name}`
            const btnVariant =
              variantRaw === "primary"
                ? "primary"
                : variantRaw === "destructive" || variantRaw === "danger"
                  ? "destructive"
                  : variantRaw === "ghost"
                    ? "ghost"
                    : "secondary"
            return (
              <Button
                key={`${comp.id}-diff-act-${idx}`}
                type="button"
                size="sm"
                variant={btnVariant}
                data-a2ui-diff-action={call.name}
                disabled={actionsDisabled || isBusy}
                onClick={() =>
                  ctx.onTriggerCall(comp.id, {
                    ...call,
                    args: { filePath, ...(call.args || {}) },
                  })
                }
                className="h-7 rounded-md px-3 text-[12px]"
              >
                {label}
              </Button>
            )
          })}
        </div>
      )}
    </div>
  )
}

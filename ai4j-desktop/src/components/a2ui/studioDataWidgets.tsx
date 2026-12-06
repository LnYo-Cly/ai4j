import type { ReactNode } from "react"
import type { A2uiComponent } from "@/a2ui/types"
import type { A2uiRenderContext } from "@/components/a2ui/basicCatalog"
import { resolveDynamicValue } from "@/lib/a2uiStore"
import { cn } from "@/lib/utils"

interface TableColumnSpec {
  key: string
  label: string
  align: "left" | "center" | "right"
}

interface SemanticToneStyle {
  toneKey: string
  dotClass: string
  pillClass: string
  barClass: string
  textClass: string
}

function asString(val: unknown, fallback = ""): string {
  if (val === undefined || val === null) return fallback
  if (Array.isArray(val)) {
    return val
      .map((item) => asString(item))
      .filter(Boolean)
      .join(", ")
  }
  return String(val)
}

function resolveProp(comp: A2uiComponent, key: string, ctx: A2uiRenderContext): unknown {
  return resolveDynamicValue(comp[key], ctx.surface.dataModel)
}

export function resolveSemanticTone(toneRaw: string): SemanticToneStyle {
  const tone = toneRaw.trim().toLowerCase()
  if (tone === "success" || tone === "positive" || tone === "ok" || tone === "pass") {
    return {
      toneKey: "success",
      dotClass: "bg-[var(--ai4j-success)]",
      pillClass: "bg-[var(--ai4j-diff-added-bg)] text-[var(--ai4j-success)]",
      barClass: "bg-[var(--ai4j-success)]",
      textClass: "text-[var(--ai4j-success)]",
    }
  }
  if (tone === "warning" || tone === "warn" || tone === "pending") {
    return {
      toneKey: "warning",
      dotClass: "bg-[var(--ai4j-warning)]",
      pillClass: "bg-amber-500/12 text-[var(--ai4j-warning)]",
      barClass: "bg-[var(--ai4j-warning)]",
      textClass: "text-[var(--ai4j-warning)]",
    }
  }
  if (tone === "error" || tone === "danger" || tone === "negative" || tone === "fail" || tone === "failed") {
    return {
      toneKey: "error",
      dotClass: "bg-[var(--ai4j-danger)]",
      pillClass: "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]",
      barClass: "bg-[var(--ai4j-danger)]",
      textClass: "text-[var(--ai4j-danger)]",
    }
  }
  if (tone === "accent" || tone === "info") {
    return {
      toneKey: "info",
      dotClass: "bg-[var(--ai4j-accent)]",
      pillClass: "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]",
      barClass: "bg-[var(--ai4j-accent)]",
      textClass: "text-[var(--ai4j-accent)]",
    }
  }
  return {
    toneKey: "neutral",
    dotClass: "bg-[var(--ai4j-text-dim)]",
    pillClass: "bg-[var(--ai4j-alpha-subtle)] text-[var(--ai4j-text-secondary)]",
    barClass: "bg-[var(--ai4j-accent)]",
    textClass: "text-[var(--ai4j-text-secondary)]",
  }
}

function normalizeColumns(rawCols: unknown): TableColumnSpec[] {
  if (!Array.isArray(rawCols)) return []
  const out: TableColumnSpec[] = []
  for (const item of rawCols) {
    if (item && typeof item === "object" && !Array.isArray(item)) {
      const rec = item as Record<string, unknown>
      const key = asString(rec.key ?? rec.id ?? rec.label ?? rec.title).trim()
      const label = asString(rec.label ?? rec.title ?? rec.header ?? key).trim()
      const rawAlign = asString(rec.align).trim().toLowerCase()
      const align: "left" | "center" | "right" =
        rawAlign === "right" ? "right" : rawAlign === "center" ? "center" : "left"
      if (label) {
        out.push({ key: key || label, label, align })
      }
    } else {
      const label = asString(item).trim()
      if (label) {
        out.push({ key: label, label, align: "left" })
      }
    }
  }
  return out
}

function extractRowCells(
  row: unknown,
  columns: TableColumnSpec[],
  dataModel: Record<string, unknown>,
): string[] {
  if (Array.isArray(row)) {
    return columns.map((_, idx) => {
      const cell = idx < row.length ? resolveDynamicValue(row[idx], dataModel) : ""
      return asString(cell).trim()
    })
  }
  if (row && typeof row === "object") {
    const rec = row as Record<string, unknown>
    return columns.map((col) => {
      const raw = col.key in rec ? rec[col.key] : rec[col.label]
      return asString(resolveDynamicValue(raw, dataModel)).trim()
    })
  }
  return columns.map((_, idx) => (idx === 0 ? asString(row).trim() : ""))
}

function isConciseMetricValue(text: string): boolean {
  if (!text || text.length > 18) return false
  return /^[+-]?\d[\d.,/]*(?:\s*(?:%|ms|s|kb|mb|gb|tok|docs?))?$/i.test(text)
}

function detectCellStatusTone(text: string): SemanticToneStyle | null {
  const upper = text.trim().toUpperCase()
  if (upper === "PASS" || upper === "PASSED" || upper === "OK" || upper === "SUCCESS" || upper === "READY") {
    return resolveSemanticTone("success")
  }
  if (upper === "WARN" || upper === "WARNING" || upper === "PENDING" || upper === "SKIPPED") {
    return resolveSemanticTone("warning")
  }
  if (upper === "FAIL" || upper === "FAILED" || upper === "ERROR" || upper === "BLOCKED") {
    return resolveSemanticTone("error")
  }
  return null
}

function renderCellContent(text: string, colIdx: number): ReactNode {
  if (!text) {
    return <span className="text-[var(--ai4j-text-dim)]">—</span>
  }
  const statusTone = detectCellStatusTone(text)
  if (statusTone) {
    return (
      <span className={cn("inline-flex items-center gap-1.5 font-medium", statusTone.textClass)}>
        <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", statusTone.dotClass)} />
        <span>{text}</span>
      </span>
    )
  }
  if (isConciseMetricValue(text)) {
    return <span className="font-mono text-[12px] tabular-nums text-[var(--ai4j-text-primary)]">{text}</span>
  }
  return (
    <span className={colIdx === 0 ? "font-medium text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-secondary)]"}>
      {text}
    </span>
  )
}

function formatCompactNumber(num: number): string {
  return Math.abs(num - Math.round(num)) < 0.0001 ? String(Math.round(num)) : num.toFixed(1)
}

/**
 * Renders the 3 Slice-A/B Studio data primitives (`DataTable`, `ProgressBar`, `StatusBadge`)
 * in a flat, hairline editorial style without heavy borders or card-in-card stacking.
 */
export function renderStudioDataWidget(
  comp: A2uiComponent,
  ctx: A2uiRenderContext,
): ReactNode | undefined {
  switch (comp.component) {
    case "DataTable": {
      const columns = normalizeColumns(resolveProp(comp, "columns", ctx))
      const rawRows = resolveProp(comp, "rows", ctx)
      const rows = Array.isArray(rawRows) ? rawRows : []
      const caption = asString(resolveProp(comp, "caption", ctx)).trim()
      if (columns.length === 0) return null

      return (
        <div data-a2ui-table="true" className="w-full min-w-0">
          {caption && (
            <div className="mb-1.5 text-[11.5px] font-medium tracking-[-0.005em] text-[var(--ai4j-text-muted)]">
              {caption}
            </div>
          )}
          <div className="overflow-x-auto">
            <table className="w-full border-collapse text-left">
              <thead>
                <tr className="border-b border-[var(--ai4j-border-default)]">
                  {columns.map((col, idx) => (
                    <th
                      key={`${comp.id}-col-${idx}`}
                      scope="col"
                      className={cn(
                        "py-1.5 pr-4 last:pr-0 text-[11px] font-medium tracking-[0.02em] text-[var(--ai4j-text-muted)] whitespace-nowrap",
                        col.align === "right" && "text-right",
                        col.align === "center" && "text-center",
                      )}
                    >
                      {col.label}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody className="divide-y divide-[var(--ai4j-border-subtle)]">
                {rows.length === 0 ? (
                  <tr>
                    <td
                      colSpan={columns.length}
                      className="py-2.5 text-[12px] text-[var(--ai4j-text-muted)]"
                    >
                      No rows
                    </td>
                  </tr>
                ) : (
                  rows.map((row, rIdx) => {
                    const cells = extractRowCells(row, columns, ctx.surface.dataModel)
                    return (
                      <tr
                        key={`${comp.id}-row-${rIdx}`}
                        className="transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
                      >
                        {cells.map((cell, cIdx) => (
                          <td
                            key={`${comp.id}-r${rIdx}-c${cIdx}`}
                            className={cn(
                              "py-2 pr-4 last:pr-0 text-[12.5px] leading-snug align-top tabular-nums",
                              columns[cIdx]?.align === "right" && "text-right",
                              columns[cIdx]?.align === "center" && "text-center",
                            )}
                          >
                            {renderCellContent(cell, cIdx)}
                          </td>
                        ))}
                      </tr>
                    )
                  })
                )}
              </tbody>
            </table>
          </div>
        </div>
      )
    }

    case "ProgressBar": {
      const label = asString(resolveProp(comp, "label", ctx)).trim()
      const rawVal = Number(resolveProp(comp, "value", ctx))
      const rawMax = Number(resolveProp(comp, "max", ctx))
      const value = Number.isFinite(rawVal) ? rawVal : 0
      const max = Number.isFinite(rawMax) && rawMax > 0 ? rawMax : 100
      const pct = Math.max(0, Math.min(100, (value / max) * 100))
      const toneRaw = asString(resolveProp(comp, "tone", ctx))
      const hint = asString(resolveProp(comp, "hint", ctx)).trim()
      const tone = resolveSemanticTone(toneRaw || "info")
      const showFraction = Math.abs(max - 100) > 0.0001

      return (
        <div data-a2ui-progress-tone={tone.toneKey} className="space-y-1.5 py-0.5">
          <div className="flex items-baseline justify-between gap-3">
            <span className="truncate text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
              {label || "Progress"}
            </span>
            <div className="flex shrink-0 items-baseline gap-1.5 font-mono tabular-nums">
              <span className="text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
                {Math.round(pct)}%
              </span>
              {showFraction && (
                <span className="text-[11px] text-[var(--ai4j-text-muted)]">
                  {formatCompactNumber(value)}/{formatCompactNumber(max)}
                </span>
              )}
            </div>
          </div>
          <div
            role="progressbar"
            aria-label={label || "Progress"}
            aria-valuenow={value}
            aria-valuemin={0}
            aria-valuemax={max}
            className="h-1.5 w-full overflow-hidden rounded-full bg-[var(--ai4j-alpha-soft)]"
          >
            <div
              className={cn("h-full rounded-full transition-[width] duration-300 ease-out", tone.barClass)}
              style={{ width: `${pct}%` }}
            />
          </div>
          {hint && (
            <div className="text-[11px] leading-snug text-[var(--ai4j-text-muted)]">{hint}</div>
          )}
        </div>
      )
    }

    case "StatusBadge": {
      const label = asString(resolveProp(comp, "label", ctx)).trim()
      if (!label) return null
      const toneRaw = asString(resolveProp(comp, "tone", ctx))
      const detail = asString(resolveProp(comp, "detail", ctx)).trim()
      const tone = resolveSemanticTone(toneRaw)

      return (
        <span
          data-a2ui-status-tone={tone.toneKey}
          className="inline-flex flex-wrap items-center gap-2 py-0.5"
        >
          <span
            className={cn(
              "inline-flex items-center gap-1.5 rounded-full px-2 py-0.5 text-[11px] font-medium leading-tight",
              tone.pillClass,
            )}
          >
            <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", tone.dotClass)} />
            <span>{label}</span>
          </span>
          {detail && (
            <span className="text-[12px] leading-snug text-[var(--ai4j-text-muted)]">{detail}</span>
          )}
        </span>
      )
    }

    default:
      return undefined
  }
}

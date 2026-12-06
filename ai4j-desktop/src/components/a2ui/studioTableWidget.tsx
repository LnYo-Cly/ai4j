import { ArrowDown, ArrowUp, ArrowUpDown, Download, Search, X } from "lucide-react"
import { type ReactNode, useMemo, useState } from "react"
import type { A2uiComponent } from "@/a2ui/types"
import type { A2uiRenderContext } from "@/components/a2ui/basicCatalog"
import { resolveSemanticTone } from "@/components/a2ui/studioDataWidgets"
import {
  isPathDirective,
  normalizePointer,
  resolveCallDirective,
  resolveDynamicValue,
  resolvePointer,
} from "@/lib/a2uiStore"
import {
  type NormalizedTableColumn,
  extractRowSelectionValue,
  serializeTableToCsv,
} from "@/lib/a2uiWave2"
import { cn } from "@/lib/utils"

interface RowActionSpec {
  label: string
  variant: string
  action: unknown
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

function normalizeColumns(rawCols: unknown): NormalizedTableColumn[] {
  if (!Array.isArray(rawCols)) return []
  const out: NormalizedTableColumn[] = []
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
  columns: NormalizedTableColumn[],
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

function detectCellStatusTone(text: string) {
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

function parseSortableNumber(text: string): number | null {
  const cleaned = text.replace(/,/g, "").trim()
  const m = cleaned.match(/^([+-]?\d+(?:\.\d+)?)(?:\s*(?:%|ms|s|kb|mb|gb|tok|docs?))?$/i)
  if (!m) return null
  const num = Number(m[1])
  return Number.isFinite(num) ? num : null
}

function compareCells(a: string, b: string): number {
  const na = parseSortableNumber(a)
  const nb = parseSortableNumber(b)
  if (na !== null && nb !== null) {
    return na - nb
  }
  return a.localeCompare(b, undefined, { numeric: true, sensitivity: "base" })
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

/**
 * Interactive flat editorial `DataTable` supporting client-side sorting, keyword search,
 * CSV export, `@path`-bound row selection, and `rowActions` injecting `context.row`.
 * Historical/archived read-only surfaces retain client-side sort, filter, and CSV export
 * while strictly disabling `rowActions` and selection mutations.
 */
export function StudioDataTableWidget({
  comp,
  ctx,
}: {
  comp: A2uiComponent
  ctx: A2uiRenderContext
}) {
  const dm = ctx.surface.dataModel
  const columns = useMemo(
    () => normalizeColumns(resolveDynamicValue(comp.columns, dm)),
    [comp.columns, dm],
  )
  const rawRowsProp = resolveDynamicValue(comp.rows, dm)
  const rows = useMemo(() => (Array.isArray(rawRowsProp) ? rawRowsProp : []), [rawRowsProp])
  const caption = asString(resolveDynamicValue(comp.caption, dm)).trim()

  const sortableProp = resolveDynamicValue(comp.sortable, dm)
  const sortable = sortableProp !== false
  const searchableProp = resolveDynamicValue(comp.searchable, dm)
  const showSearch = searchableProp === true || (searchableProp !== false && rows.length > 8)

  const selectablePath = isPathDirective(comp.selectable)
    ? normalizePointer(comp.selectable["@path"])
    : null
  const selectableEnabled = Boolean(selectablePath || resolveDynamicValue(comp.selectable, dm) === true)
  const selectableKey = asString(resolveDynamicValue(comp.selectableKey, dm)).trim() || undefined

  const rowActions: RowActionSpec[] = useMemo(() => {
    if (!Array.isArray(comp.rowActions)) return []
    const out: RowActionSpec[] = []
    for (const item of comp.rowActions) {
      if (!item || typeof item !== "object") continue
      const rec = item as Record<string, unknown>
      const label = asString(resolveDynamicValue(rec.label, dm)).trim()
      if (label && rec.action) {
        out.push({
          label,
          variant: asString(resolveDynamicValue(rec.variant, dm), "ghost").toLowerCase(),
          action: rec.action,
        })
      }
    }
    return out
  }, [comp.rowActions, dm])

  const [sortColIdx, setSortColIdx] = useState<number | null>(null)
  const [sortDir, setSortDir] = useState<"asc" | "desc">("asc")
  const [query, setQuery] = useState("")
  const [localSelection, setLocalSelection] = useState<string[]>([])

  const selectedValues = useMemo<string[]>(() => {
    if (selectablePath) {
      const bound = resolvePointer(dm, selectablePath)
      return Array.isArray(bound) ? bound.map((v) => String(v)) : []
    }
    return localSelection
  }, [dm, localSelection, selectablePath])

  const indexedRows = useMemo(
    () =>
      rows.map((rawRow, originalIndex) => {
        const cells = extractRowCells(rawRow, columns, dm)
        const selectionValue = extractRowSelectionValue(rawRow, columns, selectableKey, originalIndex, dm)
        return { rawRow, originalIndex, cells, selectionValue }
      }),
    [columns, dm, rows, selectableKey],
  )

  const visibleRows = useMemo(() => {
    const q = query.trim().toLowerCase()
    const filtered = q
      ? indexedRows.filter((entry) => entry.cells.some((c) => c.toLowerCase().includes(q)))
      : indexedRows
    if (!sortable || sortColIdx === null || sortColIdx >= columns.length) {
      return filtered
    }
    const factor = sortDir === "asc" ? 1 : -1
    return [...filtered].sort(
      (a, b) => compareCells(a.cells[sortColIdx] ?? "", b.cells[sortColIdx] ?? "") * factor,
    )
  }, [columns.length, indexedRows, query, sortColIdx, sortDir, sortable])

  if (columns.length === 0) return null

  const mutationsDisabled = ctx.readOnly || Boolean(ctx.disabled)

  const handleSortClick = (idx: number) => {
    if (!sortable) return
    if (sortColIdx !== idx) {
      setSortColIdx(idx)
      setSortDir("asc")
    } else if (sortDir === "asc") {
      setSortDir("desc")
    } else {
      setSortColIdx(null)
      setSortDir("asc")
    }
  }

  const updateSelection = (next: string[]) => {
    if (mutationsDisabled) return
    if (selectablePath) {
      ctx.onUpdatePath(selectablePath, next)
    } else {
      setLocalSelection(next)
    }
  }

  const toggleRowSelection = (val: string) => {
    const exists = selectedValues.includes(val)
    updateSelection(exists ? selectedValues.filter((v) => v !== val) : [...selectedValues, val])
  }

  const allVisibleSelected =
    visibleRows.length > 0 && visibleRows.every((r) => selectedValues.includes(r.selectionValue))

  const toggleAllVisible = () => {
    if (mutationsDisabled || visibleRows.length === 0) return
    const visibleIds = visibleRows.map((r) => r.selectionValue)
    if (allVisibleSelected) {
      updateSelection(selectedValues.filter((v) => !visibleIds.includes(v)))
    } else {
      const merged = [...selectedValues]
      for (const id of visibleIds) {
        if (!merged.includes(id)) merged.push(id)
      }
      updateSelection(merged)
    }
  }

  const handleExportCsv = () => {
    const csv = serializeTableToCsv(
      columns,
      visibleRows.map((r) => r.cells),
    )
    if (!csv) return
    void navigator.clipboard?.writeText(csv).catch(() => {})
    if (typeof Blob !== "undefined" && typeof URL !== "undefined" && typeof document !== "undefined") {
      const blob = new Blob([`\uFEFF${csv}`], { type: "text/csv;charset=utf-8;" })
      const url = URL.createObjectURL(blob)
      const a = document.createElement("a")
      a.href = url
      a.download = `${(caption || comp.id || "table").replace(/[^a-zA-Z0-9_-]+/g, "_")}.csv`
      a.click()
      URL.revokeObjectURL(url)
    }
  }

  const colSpanTotal =
    columns.length + (selectableEnabled ? 1 : 0) + (rowActions.length > 0 ? 1 : 0)

  return (
    <div data-a2ui-table="true" className="group/a2uitbl w-full min-w-0 space-y-1.5">
      {(caption || showSearch || rows.length > 0) && (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex min-w-0 items-center gap-2">
            {caption && (
              <span className="truncate text-[11.5px] font-medium tracking-[-0.005em] text-[var(--ai4j-text-muted)]">
                {caption}
              </span>
            )}
            {query.trim().length > 0 && (
              <span className="font-mono text-[10.5px] tabular-nums text-[var(--ai4j-text-dim)]">
                {visibleRows.length}/{rows.length}
              </span>
            )}
            {selectableEnabled && selectedValues.length > 0 && (
              <span className="rounded-full bg-[var(--ai4j-accent-soft)] px-2 py-0.5 font-mono text-[10.5px] font-medium text-[var(--ai4j-accent)]">
                {selectedValues.length} selected
              </span>
            )}
          </div>

          <div className="flex items-center gap-1.5">
            {showSearch && (
              <div className="relative flex items-center">
                <Search className="pointer-events-none absolute left-2 h-3 w-3 text-[var(--ai4j-text-dim)]" />
                <input
                  type="text"
                  value={query}
                  data-a2ui-table-search="true"
                  placeholder="Filter rows..."
                  aria-label="Filter table rows"
                  onChange={(e) => setQuery(e.target.value)}
                  className="h-6.5 w-36 rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)]/80 pl-6.5 pr-6 text-[11.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:outline-none sm:w-44"
                />
                {query && (
                  <button
                    type="button"
                    aria-label="Clear filter"
                    onClick={() => setQuery("")}
                    className="absolute right-1.5 rounded p-0.5 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  >
                    <X className="h-2.5 w-2.5" />
                  </button>
                )}
              </div>
            )}
            {rows.length > 0 && (
              <button
                type="button"
                data-a2ui-table-csv="true"
                onClick={handleExportCsv}
                title="Export CSV"
                className="inline-flex h-6.5 items-center gap-1 rounded-md px-2 text-[11px] text-[var(--ai4j-text-muted)] opacity-70 transition-opacity hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] hover:opacity-100 group-hover/a2uitbl:opacity-100 cursor-pointer"
              >
                <Download className="h-3 w-3" />
                <span>CSV</span>
              </button>
            )}
          </div>
        </div>
      )}

      <div className="overflow-x-auto">
        <table className="w-full border-collapse text-left">
          <thead>
            <tr className="border-b border-[var(--ai4j-border-default)]">
              {selectableEnabled && (
                <th scope="col" className="w-7 py-1.5 pr-2">
                  <input
                    type="checkbox"
                    aria-label="Select all rows"
                    checked={allVisibleSelected}
                    disabled={mutationsDisabled || visibleRows.length === 0}
                    onChange={toggleAllVisible}
                    className="h-3.5 w-3.5 rounded border-[var(--ai4j-border-strong)] accent-[var(--ai4j-accent)] disabled:opacity-50"
                  />
                </th>
              )}
              {columns.map((col, idx) => {
                const isSorted = sortColIdx === idx
                return (
                  <th
                    key={`${comp.id}-col-${idx}`}
                    scope="col"
                    aria-sort={
                      isSorted ? (sortDir === "asc" ? "ascending" : "descending") : "none"
                    }
                    className={cn(
                      "py-1.5 pr-4 last:pr-0 text-[11px] font-medium tracking-[0.02em] text-[var(--ai4j-text-muted)] whitespace-nowrap",
                      col.align === "right" && "text-right",
                      col.align === "center" && "text-center",
                    )}
                  >
                    {sortable ? (
                      <button
                        type="button"
                        data-a2ui-sort-col={col.key}
                        onClick={() => handleSortClick(idx)}
                        className={cn(
                          "inline-flex items-center gap-1 rounded py-0.5 text-[11px] font-medium transition-colors hover:text-[var(--ai4j-text-primary)] cursor-pointer",
                          isSorted && "text-[var(--ai4j-text-primary)]",
                          col.align === "right" && "flex-row-reverse",
                        )}
                      >
                        <span>{col.label}</span>
                        {isSorted ? (
                          sortDir === "asc" ? (
                            <ArrowUp className="h-3 w-3 text-[var(--ai4j-accent)]" />
                          ) : (
                            <ArrowDown className="h-3 w-3 text-[var(--ai4j-accent)]" />
                          )
                        ) : (
                          <ArrowUpDown className="h-2.5 w-2.5 opacity-40" />
                        )}
                      </button>
                    ) : (
                      col.label
                    )}
                  </th>
                )
              })}
              {rowActions.length > 0 && (
                <th
                  scope="col"
                  className="py-1.5 pl-2 text-right text-[11px] font-medium tracking-[0.02em] text-[var(--ai4j-text-muted)] whitespace-nowrap"
                >
                  Actions
                </th>
              )}
            </tr>
          </thead>

          <tbody className="divide-y divide-[var(--ai4j-border-subtle)]">
            {visibleRows.length === 0 ? (
              <tr>
                <td colSpan={colSpanTotal} className="py-2.5 text-[12px] text-[var(--ai4j-text-muted)]">
                  {rows.length === 0 ? "No rows" : "No matching rows"}
                </td>
              </tr>
            ) : (
              visibleRows.map((entry) => {
                const checked = selectedValues.includes(entry.selectionValue)
                return (
                  <tr
                    key={`${comp.id}-row-${entry.originalIndex}`}
                    data-a2ui-row-key={entry.selectionValue}
                    className={cn(
                      "transition-colors hover:bg-[var(--ai4j-alpha-subtle)]",
                      checked && "bg-[var(--ai4j-accent-soft)]/35",
                    )}
                  >
                    {selectableEnabled && (
                      <td className="w-7 py-2 pr-2 align-top">
                        <input
                          type="checkbox"
                          aria-label={`Select ${entry.selectionValue}`}
                          checked={checked}
                          disabled={mutationsDisabled}
                          onChange={() => toggleRowSelection(entry.selectionValue)}
                          className="mt-0.5 h-3.5 w-3.5 rounded border-[var(--ai4j-border-strong)] accent-[var(--ai4j-accent)] disabled:opacity-50"
                        />
                      </td>
                    )}
                    {entry.cells.map((cell, cIdx) => (
                      <td
                        key={`${comp.id}-r${entry.originalIndex}-c${cIdx}`}
                        className={cn(
                          "py-2 pr-4 last:pr-0 text-[12.5px] leading-snug align-top tabular-nums",
                          columns[cIdx]?.align === "right" && "text-right",
                          columns[cIdx]?.align === "center" && "text-center",
                        )}
                      >
                        {renderCellContent(cell, cIdx)}
                      </td>
                    ))}
                    {rowActions.length > 0 && (
                      <td className="py-1.5 pl-2 text-right align-top whitespace-nowrap">
                        <div className="inline-flex items-center justify-end gap-1">
                          {rowActions.map((act, aIdx) => {
                            const call =
                              resolveCallDirective(act.action, dm) ||
                              (typeof act.action === "string" ? { name: act.action } : null)
                            if (!call) return null
                            const isBusy = ctx.busyAction === `${comp.id}:${call.name}`
                            return (
                              <button
                                key={`${comp.id}-r${entry.originalIndex}-act-${aIdx}`}
                                type="button"
                                data-a2ui-row-action={call.name}
                                disabled={mutationsDisabled || isBusy}
                                onClick={() =>
                                  ctx.onTriggerCall(comp.id, {
                                    ...call,
                                    args: {
                                      ...(call.args || {}),
                                      row: entry.rawRow,
                                      rowIndex: entry.originalIndex,
                                    },
                                  })
                                }
                                className={cn(
                                  "rounded-md px-2 py-0.5 text-[11.5px] font-medium transition-colors",
                                  act.variant === "danger" || act.variant === "destructive"
                                    ? "text-[var(--ai4j-danger)] hover:bg-[var(--ai4j-danger-soft)]"
                                    : act.variant === "primary"
                                      ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent)] hover:text-[var(--ai4j-accent-fg)]"
                                      : "text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-alpha-soft)]",
                                  mutationsDisabled
                                    ? "opacity-45 cursor-not-allowed"
                                    : "cursor-pointer",
                                )}
                              >
                                {act.label}
                              </button>
                            )
                          })}
                        </div>
                      </td>
                    )}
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

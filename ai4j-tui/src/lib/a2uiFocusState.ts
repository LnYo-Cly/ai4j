import type { A2uiCallDescriptor, A2uiComponent, A2uiSurfaceState } from "../client/a2uiTypes.js"
import {
  isPathDirective,
  normalizePointer,
  resolveCallDirective,
  resolveDynamicValue,
  resolvePointer,
} from "./a2uiStore.js"
import { isComponentVisible } from "./a2uiDataHelpers.js"

export interface A2uiFocusState {
  surfaceId: string
  tableId: string | null
  selectedRowIndex: number
  filterMode: boolean
  filterQuery: string
  sortColIdx: number | null
  sortDir: "asc" | "desc"
}

export interface NormalizedTuiTableColumn {
  key: string
  label: string
  align: "left" | "right" | "center"
}

export interface TuiTableRowAction {
  label: string
  call: A2uiCallDescriptor
}

export interface DerivedTableRow {
  originalIndex: number
  rawRow: unknown
  cells: string[]
  selectionValue: string
}

export interface DerivedTableView {
  tableId: string
  columns: NormalizedTuiTableColumn[]
  totalRows: number
  visibleRows: DerivedTableRow[]
  selectablePath: string | null
  selectableEnabled: boolean
  selectedValues: string[]
  rowActions: TuiTableRowAction[]
  sortColIdx: number | null
  sortDir: "asc" | "desc"
  filterQuery: string
}

function asString(val: unknown, fallback = ""): string {
  if (val === undefined || val === null) return fallback
  return String(val)
}

export function normalizeTuiTableColumns(
  rawColumns: unknown,
  rawRows: unknown[],
): NormalizedTuiTableColumn[] {
  if (Array.isArray(rawColumns) && rawColumns.length > 0) {
    return rawColumns
      .map((col, idx): NormalizedTuiTableColumn | null => {
        if (typeof col === "string" || typeof col === "number") {
          const text = String(col).trim()
          return text ? { key: text, label: text, align: "left" } : null
        }
        if (col && typeof col === "object") {
          const rec = col as Record<string, unknown>
          const key = asString(rec.key ?? rec.id ?? rec.field ?? rec.label, `col_${idx}`).trim()
          const label = asString(rec.label ?? rec.title ?? rec.header ?? key, key).trim()
          const alignRaw = asString(rec.align, "left").toLowerCase()
          const align: "left" | "right" | "center" =
            alignRaw === "right" ? "right" : alignRaw === "center" ? "center" : "left"
          return { key, label, align }
        }
        return null
      })
      .filter((c): c is NormalizedTuiTableColumn => c !== null)
  }
  const first = rawRows[0]
  if (first && typeof first === "object" && !Array.isArray(first)) {
    return Object.keys(first as Record<string, unknown>).map((k) => ({
      key: k,
      label: k,
      align: "left",
    }))
  }
  return []
}

function extractRowCells(
  row: unknown,
  columns: NormalizedTuiTableColumn[],
  dataModel: Record<string, unknown>,
): string[] {
  if (Array.isArray(row)) {
    return columns.map((_, idx) => asString(resolveDynamicValue(row[idx], dataModel), "—"))
  }
  if (row && typeof row === "object") {
    const rec = row as Record<string, unknown>
    return columns.map((col) =>
      asString(resolveDynamicValue(col.key in rec ? rec[col.key] : rec[col.label], dataModel), "—"),
    )
  }
  return columns.map((_, idx) => (idx === 0 ? asString(row, "—") : "—"))
}

function extractSelectionValue(
  row: unknown,
  columns: NormalizedTuiTableColumn[],
  selectableKey: string | undefined,
  rowIndex: number,
  dataModel: Record<string, unknown>,
): string {
  if (row && typeof row === "object" && !Array.isArray(row)) {
    const rec = row as Record<string, unknown>
    if (selectableKey && selectableKey in rec) {
      const val = asString(resolveDynamicValue(rec[selectableKey], dataModel)).trim()
      if (val) return val
    }
    const firstKey = columns[0]?.key
    if (firstKey && firstKey in rec) {
      const val = asString(resolveDynamicValue(rec[firstKey], dataModel)).trim()
      if (val) return val
    }
  } else if (Array.isArray(row) && row.length > 0) {
    const val = asString(resolveDynamicValue(row[0], dataModel)).trim()
    if (val) return val
  }
  return `row-${rowIndex}`
}

function parseSortableNum(text: string): number | null {
  const cleaned = text.replace(/,/g, "").trim()
  const m = cleaned.match(/^([+-]?\d+(?:\.\d+)?)(?:\s*(?:%|ms|s|kb|mb|gb|tok|docs?))?$/i)
  if (!m) return null
  const n = Number(m[1])
  return Number.isFinite(n) ? n : null
}

function compareCells(a: string, b: string): number {
  const na = parseSortableNum(a)
  const nb = parseSortableNum(b)
  if (na !== null && nb !== null) return na - nb
  return a.localeCompare(b, undefined, { numeric: true, sensitivity: "base" })
}

/** Finds the first visible `DataTable` component in a surface for `/a2ui focus` navigation. */
export function findFirstVisibleTableId(surface: A2uiSurfaceState): string | null {
  const visited = new Set<string>()
  const walk = (id: string): string | null => {
    if (!id || visited.has(id)) return null
    visited.add(id)
    const comp = surface.components[id]
    if (!comp || !isComponentVisible(comp, surface.dataModel)) return null
    if (comp.component === "DataTable") return comp.id
    const kids =
      typeof comp.child === "string"
        ? [comp.child]
        : Array.isArray(comp.children)
          ? comp.children
          : []
    for (const kid of kids) {
      const found = walk(kid)
      if (found) return found
    }
    return null
  }
  return walk(surface.rootId) ?? surface.componentOrder.find((id) => surface.components[id]?.component === "DataTable") ?? null
}

export function createInitialFocusState(surface: A2uiSurfaceState): A2uiFocusState {
  return {
    surfaceId: surface.surfaceId,
    tableId: findFirstVisibleTableId(surface),
    selectedRowIndex: 0,
    filterMode: false,
    filterQuery: "",
    sortColIdx: null,
    sortDir: "asc",
  }
}

/** Computes the exact sorted, filtered, selection-annotated view of a `DataTable`. */
export function deriveTableView(
  comp: A2uiComponent,
  surface: A2uiSurfaceState,
  focusState?: A2uiFocusState | null,
): DerivedTableView {
  const dm = surface.dataModel
  const rawRowsVal = resolveDynamicValue(comp.rows, dm)
  const rawRows = Array.isArray(rawRowsVal) ? rawRowsVal : []
  const columns = normalizeTuiTableColumns(resolveDynamicValue(comp.columns, dm), rawRows)
  const selectablePath = isPathDirective(comp.selectable)
    ? normalizePointer(comp.selectable["@path"])
    : null
  const selectableEnabled = Boolean(selectablePath || resolveDynamicValue(comp.selectable, dm) === true)
  const selectableKey = asString(resolveDynamicValue(comp.selectableKey, dm)).trim() || undefined

  const boundSelection = selectablePath ? resolvePointer(dm, selectablePath) : undefined
  const selectedValues = Array.isArray(boundSelection) ? boundSelection.map(String) : []

  const rowActions: TuiTableRowAction[] = []
  if (Array.isArray(comp.rowActions)) {
    for (const item of comp.rowActions) {
      if (!item || typeof item !== "object") continue
      const rec = item as Record<string, unknown>
      const label = asString(resolveDynamicValue(rec.label, dm)).trim()
      const call =
        resolveCallDirective(rec.action, dm) ||
        (typeof rec.action === "string" ? { name: rec.action } : null)
      if (label && call) rowActions.push({ label, call })
    }
  }

  const isFocusedTable =
    Boolean(focusState) &&
    focusState!.surfaceId === surface.surfaceId &&
    focusState!.tableId === comp.id
  const filterQuery = isFocusedTable ? focusState!.filterQuery : ""
  const sortColIdx = isFocusedTable ? focusState!.sortColIdx : null
  const sortDir = isFocusedTable ? focusState!.sortDir : "asc"

  const indexed: DerivedTableRow[] = rawRows.map((rawRow, originalIndex) => ({
    originalIndex,
    rawRow,
    cells: extractRowCells(rawRow, columns, dm),
    selectionValue: extractSelectionValue(rawRow, columns, selectableKey, originalIndex, dm),
  }))

  const q = filterQuery.trim().toLowerCase()
  const filtered = q
    ? indexed.filter((r) => r.cells.some((c) => c.toLowerCase().includes(q)))
    : indexed

  const visibleRows =
    sortColIdx !== null && sortColIdx >= 0 && sortColIdx < columns.length
      ? [...filtered].sort(
          (a, b) =>
            compareCells(a.cells[sortColIdx] ?? "", b.cells[sortColIdx] ?? "") *
            (sortDir === "asc" ? 1 : -1),
        )
      : filtered

  return {
    tableId: comp.id,
    columns,
    totalRows: rawRows.length,
    visibleRows,
    selectablePath,
    selectableEnabled,
    selectedValues,
    rowActions,
    sortColIdx,
    sortDir,
    filterQuery,
  }
}

export function moveFocusRow(state: A2uiFocusState, delta: number, rowCount: number): A2uiFocusState {
  if (rowCount <= 0) return { ...state, selectedRowIndex: 0 }
  const next = (state.selectedRowIndex + delta + rowCount) % rowCount
  return { ...state, selectedRowIndex: next }
}

export function cycleFocusSort(state: A2uiFocusState, colCount: number): A2uiFocusState {
  if (colCount <= 0) return state
  if (state.sortColIdx === null) {
    return { ...state, sortColIdx: 0, sortDir: "asc", selectedRowIndex: 0 }
  }
  if (state.sortDir === "asc") {
    return { ...state, sortDir: "desc", selectedRowIndex: 0 }
  }
  const nextCol = state.sortColIdx + 1
  if (nextCol >= colCount) {
    return { ...state, sortColIdx: null, sortDir: "asc", selectedRowIndex: 0 }
  }
  return { ...state, sortColIdx: nextCol, sortDir: "asc", selectedRowIndex: 0 }
}

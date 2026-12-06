import type { KeyEvent } from "@opentui/core"
import { useKeyboard } from "@opentui/solid"
import { Show, createMemo } from "solid-js"
import type { A2uiCallDescriptor, A2uiSurfaceState } from "../client/a2uiTypes.js"
import {
  cycleFocusSort,
  deriveTableView,
  moveFocusRow,
  type A2uiFocusState,
} from "../lib/a2uiFocusState.js"
import { collectActiveActionButtons } from "../lib/a2uiStore.js"
import type { ResolvedTheme } from "../theme/themes.js"
import type { ToastLevel } from "./ToastOverlay.js"

export interface TuiA2uiFocusDockProps {
  theme: ResolvedTheme
  surface: A2uiSurfaceState
  focusState: A2uiFocusState
  onChangeFocus: (next: A2uiFocusState) => void
  onExitFocus: () => void
  onUpdatePath: (surfaceId: string, pointer: string, value: unknown) => void
  onDispatchCall: (surfaceId: string, componentId: string, call: A2uiCallDescriptor) => void
  onNotify: (message: string, level?: ToastLevel) => void
}

/**
 * Compact bottom keyboard dock for `/a2ui focus` inline surface navigation.
 * Supports `j`/`k` row selection, `/` live filter, `s` column sort, `Space` `@path`
 * checkbox selection, `Enter` rowAction / primary button execution, and `Esc` exit.
 * Host Approval, Question, and Blocking A2UI docks always take strict priority.
 */
export function TuiA2uiFocusDock(props: TuiA2uiFocusDockProps) {
  const isReadOnly = () => props.surface.state !== "active"
  const tableComp = createMemo(() => {
    const tid = props.focusState.tableId
    return tid ? props.surface.components[tid] : undefined
  })
  const tableView = createMemo(() => {
    const comp = tableComp()
    return comp ? deriveTableView(comp, props.surface, props.focusState) : null
  })

  useKeyboard((key: KeyEvent) => {
    if (key.ctrl || key.meta || key.option) return
    const fs = props.focusState
    const view = tableView()

    if (fs.filterMode) {
      if (key.name === "escape") {
        key.preventDefault()
        props.onChangeFocus({ ...fs, filterMode: false, filterQuery: "", selectedRowIndex: 0 })
        return
      }
      if (key.name === "return" || key.name === "enter") {
        key.preventDefault()
        props.onChangeFocus({ ...fs, filterMode: false, selectedRowIndex: 0 })
        return
      }
      if (key.name === "backspace") {
        key.preventDefault()
        props.onChangeFocus({ ...fs, filterQuery: fs.filterQuery.slice(0, -1), selectedRowIndex: 0 })
        return
      }
      if (key.name === "space") {
        key.preventDefault()
        props.onChangeFocus({ ...fs, filterQuery: `${fs.filterQuery} `, selectedRowIndex: 0 })
        return
      }
      if (typeof key.sequence === "string" && key.sequence.length === 1 && key.sequence >= " ") {
        key.preventDefault()
        props.onChangeFocus({ ...fs, filterQuery: `${fs.filterQuery}${key.sequence}`, selectedRowIndex: 0 })
      }
      return
    }

    if (key.name === "escape") {
      key.preventDefault()
      if (fs.filterQuery.length > 0) {
        props.onChangeFocus({ ...fs, filterQuery: "", selectedRowIndex: 0 })
        props.onNotify("Filter cleared · press Esc again to exit focus", "info")
      } else {
        props.onExitFocus()
      }
      return
    }

    if (key.name === "q") {
      key.preventDefault()
      props.onExitFocus()
      return
    }

    if (key.name === "j" || key.name === "down") {
      key.preventDefault()
      props.onChangeFocus(moveFocusRow(fs, 1, view?.visibleRows.length ?? 0))
      return
    }

    if (key.name === "k" || key.name === "up") {
      key.preventDefault()
      props.onChangeFocus(moveFocusRow(fs, -1, view?.visibleRows.length ?? 0))
      return
    }

    if (key.sequence === "/" || key.name === "/" || key.name === "slash") {
      key.preventDefault()
      props.onChangeFocus({ ...fs, filterMode: true })
      return
    }

    if (key.name === "s") {
      key.preventDefault()
      props.onChangeFocus(cycleFocusSort(fs, view?.columns.length ?? 0))
      return
    }

    if (key.name === "space" || key.sequence === " ") {
      key.preventDefault()
      if (isReadOnly()) {
        props.onNotify("Archived surface is read-only (sort & filter remain available)", "info")
        return
      }
      if (!view || !view.selectableEnabled || !view.selectablePath || view.visibleRows.length === 0) {
        return
      }
      const idx = Math.max(0, Math.min(fs.selectedRowIndex, view.visibleRows.length - 1))
      const row = view.visibleRows[idx]
      const current = view.selectedValues
      const next = current.includes(row.selectionValue)
        ? current.filter((v) => v !== row.selectionValue)
        : [...current, row.selectionValue]
      props.onUpdatePath(props.surface.surfaceId, view.selectablePath, next)
      return
    }

    if (key.name === "return" || key.name === "enter") {
      key.preventDefault()
      if (isReadOnly()) {
        props.onNotify("Archived surface is read-only — actions are disabled", "info")
        return
      }
      if (view && view.rowActions.length > 0 && view.visibleRows.length > 0) {
        const idx = Math.max(0, Math.min(fs.selectedRowIndex, view.visibleRows.length - 1))
        const row = view.visibleRows[idx]
        const act = view.rowActions[0]
        props.onDispatchCall(props.surface.surfaceId, view.tableId, {
          ...act.call,
          args: { ...(act.call.args || {}), row: row.rawRow, rowIndex: row.originalIndex },
        })
        return
      }
      const buttons = collectActiveActionButtons(props.surface)
      if (buttons.length > 0) {
        const primary = buttons.find((b) => b.variant === "primary") ?? buttons[0]
        props.onDispatchCall(props.surface.surfaceId, primary.componentId, primary.call)
      }
    }
  })

  const sortLabel = createMemo(() => {
    const v = tableView()
    const colIdx = props.focusState.sortColIdx
    if (!v || colIdx === null || !v.columns[colIdx]) return ""
    return `sort: ${v.columns[colIdx].label} ${props.focusState.sortDir === "asc" ? "↑" : "↓"}`
  })

  const statusSummary = createMemo(() => {
    const parts: string[] = []
    const v = tableView()
    if (props.focusState.filterMode) {
      parts.push(`/${props.focusState.filterQuery}▏`)
    } else if (props.focusState.filterQuery.length > 0) {
      parts.push(`/${props.focusState.filterQuery} (${v?.visibleRows.length ?? 0}/${v?.totalRows ?? 0})`)
    }
    const sort = sortLabel()
    if (sort) parts.push(sort)
    if (v?.selectableEnabled) parts.push(`selected: ${v.selectedValues.length}`)
    return parts.join(" · ")
  })

  const headerTitle = createMemo(() => {
    const raw = props.surface.title || props.surface.surfaceId
    const clipped = raw.length > 34 ? `${raw.slice(0, 33)}…` : raw
    return `A2UI Focus · ${clipped}${isReadOnly() ? " (read-only)" : ""}`
  })

  return (
    <box flexDirection="column" flexShrink={0} width="100%" paddingLeft={2} paddingRight={2} paddingBottom={1}>
      <box
        flexDirection="column"
        flexShrink={0}
        width="100%"
        backgroundColor={props.theme.backgroundElement}
        border={["left"]}
        borderColor={isReadOnly() ? props.theme.textDim : props.theme.primary}
        paddingLeft={2}
        paddingRight={2}
        paddingTop={0}
        paddingBottom={0}
        gap={0}
      >
        <box flexDirection="row" justifyContent="space-between" width="100%" gap={2}>
          <text fg={isReadOnly() ? props.theme.textMuted : props.theme.primary}>
            <b>{headerTitle()}</b>
          </text>
          <Show when={statusSummary().length > 0}>
            <text fg={props.focusState.filterMode ? props.theme.accent : props.theme.info}>
              {statusSummary()}
            </text>
          </Show>
        </box>
        <text fg={props.theme.textDim}>
          {props.focusState.filterMode
            ? "Type to filter rows · Enter apply · Esc clear"
            : isReadOnly()
              ? "j/k nav · / filter · s sort · Esc exit (read-only)"
              : "j/k nav · / filter · s sort · Space select · Enter run · Esc exit"}
        </text>
      </box>
    </box>
  )
}

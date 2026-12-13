import type { KeyEvent } from "@opentui/core"
import { useKeyboard } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal } from "solid-js"
import type { A2uiCallDescriptor, A2uiComponent, A2uiSurfaceState } from "../client/a2uiTypes.js"
import {
  collectActiveActionButtons,
  collectInteractiveControlIds,
  findDuplicateLeadingTitleId,
  isPathDirective,
  normalizeChoiceOptions,
  normalizePointer,
  resolveCallDirective,
  resolveDynamicValue,
  resolvePointer,
  resolveSurfaceEffectiveRootId,
} from "../lib/a2uiStore.js"
import { isComponentVisible } from "../lib/a2uiDataHelpers.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { renderSliderBar } from "./TuiA2uiSurface.js"

export interface InlineA2uiDockProps {
  theme: ResolvedTheme
  surface: A2uiSurfaceState
  busyAction: string | null
  onUpdatePath: (surfaceId: string, pointer: string, value: unknown) => void
  onDispatchCall: (surfaceId: string, componentId: string, call: A2uiCallDescriptor) => void
}

type DockRow =
  | { key: string; kind: "single"; id: string }
  | { key: string; kind: "row"; ids: string[] }

function collectDockRows(surface: A2uiSurfaceState, duplicateTitleId: string | null): DockRow[] {
  const rows: DockRow[] = []
  const visited = new Set<string>()
  const walk = (id: string, depth: number) => {
    if (!id || depth > 14 || visited.has(id) || id === duplicateTitleId) return
    visited.add(id)
    const comp = surface.components[id]
    if (!comp || !isComponentVisible(comp, surface.dataModel)) return
    if (comp.component === "Card" || comp.component === "Column") {
      const kids = typeof comp.child === "string" ? [comp.child] : (comp.children ?? [])
      for (const cid of kids) walk(cid, depth + 1)
      return
    }
    if (comp.component === "Row") {
      const kids = (typeof comp.child === "string" ? [comp.child] : (comp.children ?? [])).filter(
        (cid) => isComponentVisible(surface.components[cid], surface.dataModel) && cid !== duplicateTitleId,
      )
      if (kids.length > 0) {
        rows.push({ key: `row:${comp.id}:${kids.join(",")}`, kind: "row", ids: kids })
      }
      return
    }
    rows.push({ key: `node:${comp.id}`, kind: "single", id: comp.id })
  }
  walk(resolveSurfaceEffectiveRootId(surface), 0)
  return rows
}

function dockRowsEqual(a: DockRow[], b: DockRow[]): boolean {
  if (a.length !== b.length) return false
  for (let i = 0; i < a.length; i++) {
    if (a[i].key !== b[i].key) return false
  }
  return true
}

function stringArraysEqual(a: string[], b: string[]): boolean {
  if (a.length !== b.length) return false
  for (let i = 0; i < a.length; i++) {
    if (a[i] !== b[i]) return false
  }
  return true
}

/**
 * Bottom-docked keyboard-navigable interactive dock for blocking A2UI v1.0 forms
 * (such as multi-field `ask_user` prompts). Replaces Composer while active while
 * yielding priority to host-owned `InlineApprovalDock`.
 */
export function InlineA2uiDock(props: InlineA2uiDockProps) {
  const [focusIdx, setFocusIdx] = createSignal(0)
  const [choiceCursorById, setChoiceCursorById] = createSignal<Record<string, number>>({})

  const controlIds = createMemo(() => collectInteractiveControlIds(props.surface), [], {
    equals: stringArraysEqual,
  })
  const duplicateTitleId = createMemo(() => findDuplicateLeadingTitleId(props.surface))
  const dockRows = createMemo(() => collectDockRows(props.surface, duplicateTitleId()), [], {
    equals: dockRowsEqual,
  })

  const surfaceId = createMemo(() => props.surface.surfaceId)
  createEffect(() => {
    void surfaceId()
    setFocusIdx(0)
    setChoiceCursorById({})
  })

  const focusedId = () => {
    const ids = controlIds()
    if (ids.length === 0) return null
    const clamped = Math.max(0, Math.min(ids.length - 1, focusIdx()))
    return ids[clamped]
  }

  const triggerFieldValidate = (comp: A2uiComponent | undefined) => {
    if (!comp || !comp.validateCall) return
    const call = resolveCallDirective(comp.validateCall, props.surface.dataModel)
    if (!call) return
    const ptr = resolveFieldPath(comp)
    const val = resolveFieldValue(comp)
    props.onDispatchCall(props.surface.surfaceId, comp.id, {
      ...call,
      args: { ...(call.args || {}), ...(ptr ? { path: ptr } : {}), value: val },
    })
  }

  const moveFocus = (delta: number) => {
    const curId = focusedId()
    const curComp = curId ? props.surface.components[curId] : undefined
    if (curComp && (curComp.component === "TextField" || curComp.component === "DateTimeInput")) {
      triggerFieldValidate(curComp)
    }
    const len = controlIds().length
    if (len <= 0) return
    setFocusIdx((cur) => (cur + delta + len) % len)
  }

  const triggerPrimaryButton = () => {
    const btns = collectActiveActionButtons(props.surface)
    if (btns.length === 0) return
    const primary = btns.find((b) => b.variant === "primary") ?? btns[0]
    props.onDispatchCall(props.surface.surfaceId, primary.componentId, primary.call)
  }

  const resolveText = (raw: unknown): string => {
    const v = resolveDynamicValue(raw, props.surface.dataModel)
    return v === undefined || v === null ? "" : String(v)
  }

  const resolveFieldValue = (comp: A2uiComponent): unknown => {
    if (isPathDirective(comp.value)) {
      return resolvePointer(props.surface.dataModel, comp.value["@path"])
    }
    return resolveDynamicValue(comp.value, props.surface.dataModel)
  }

  const resolveFieldPath = (comp: A2uiComponent): string | null =>
    isPathDirective(comp.value) ? normalizePointer(comp.value["@path"]) : null

  const toggleMultiOption = (comp: A2uiComponent, optionValue: string) => {
    const ptr = resolveFieldPath(comp)
    if (!ptr) return
    const raw = resolveFieldValue(comp)
    const current = Array.isArray(raw) ? raw.map(String) : []
    const next = current.includes(optionValue)
      ? current.filter((v) => v !== optionValue)
      : [...current, optionValue]
    props.onUpdatePath(props.surface.surfaceId, ptr, next)
  }

  useKeyboard((key: KeyEvent) => {
    if (props.surface.state !== "active") return
    const curId = focusedId()
    const comp = curId ? props.surface.components[curId] : undefined

    if (key.ctrl && key.name === "return") {
      key.preventDefault()
      triggerPrimaryButton()
      return
    }
    if (key.name === "tab") {
      key.preventDefault()
      moveFocus(key.shift ? -1 : 1)
      return
    }
    if (key.name === "down") {
      key.preventDefault()
      moveFocus(1)
      return
    }
    if (key.name === "up") {
      key.preventDefault()
      moveFocus(-1)
      return
    }

    if (!comp) return

    if (comp.component === "TextField" || comp.component === "DateTimeInput") {
      if (key.name === "return") {
        key.preventDefault()
        const ids = controlIds()
        if (focusIdx() < ids.length - 1) {
          moveFocus(1)
        } else {
          triggerFieldValidate(comp)
          triggerPrimaryButton()
        }
      }
      return
    }

    if (comp.component === "ChoicePicker") {
      const options = normalizeChoiceOptions(resolveDynamicValue(comp.options, props.surface.dataModel))
      if (options.length === 0) return
      const multi = comp.variant === "multipleSelection" || comp.multiple === true
      const rawVal = resolveFieldValue(comp)
      const currentSingleIdx = Math.max(
        0,
        options.findIndex((o) => o.value === String(rawVal ?? "")),
      )
      const curIdx = multi ? (choiceCursorById()[comp.id] ?? 0) : currentSingleIdx

      if (key.name === "left" || key.name === "right") {
        key.preventDefault()
        const nextIdx = (curIdx + (key.name === "right" ? 1 : -1) + options.length) % options.length
        setChoiceCursorById((m) => ({ ...m, [comp.id]: nextIdx }))
        if (!multi) {
          const ptr = resolveFieldPath(comp)
          if (ptr) props.onUpdatePath(props.surface.surfaceId, ptr, options[nextIdx].value)
        }
        return
      }
      if (key.name === "space") {
        key.preventDefault()
        if (multi) {
          toggleMultiOption(comp, options[curIdx].value)
        } else {
          const ptr = resolveFieldPath(comp)
          if (ptr) props.onUpdatePath(props.surface.surfaceId, ptr, options[curIdx].value)
        }
        return
      }
      if (key.name === "return") {
        key.preventDefault()
        moveFocus(1)
      }
      return
    }

    if (comp.component === "Slider") {
      const min = typeof comp.min === "number" ? comp.min : 0
      const max = typeof comp.max === "number" ? comp.max : 100
      const step = typeof comp.step === "number" && comp.step > 0 ? comp.step : 1
      const raw = Number(resolveFieldValue(comp))
      const cur = Number.isNaN(raw) ? min : raw
      if (key.name === "left" || key.name === "right") {
        key.preventDefault()
        const delta = key.name === "right" ? step : -step
        const next = Math.max(min, Math.min(max, Number((cur + delta).toFixed(4))))
        const ptr = resolveFieldPath(comp)
        if (ptr) props.onUpdatePath(props.surface.surfaceId, ptr, next)
        return
      }
      if (key.name === "return") {
        key.preventDefault()
        moveFocus(1)
      }
      return
    }

    if (comp.component === "CheckBox") {
      if (key.name === "space" || key.name === "return") {
        key.preventDefault()
        const ptr = resolveFieldPath(comp)
        if (ptr) props.onUpdatePath(props.surface.surfaceId, ptr, !Boolean(resolveFieldValue(comp)))
      }
      return
    }

    if (comp.component === "Button") {
      if (key.name === "return" || key.name === "space") {
        key.preventDefault()
        const call = resolveCallDirective(comp.action ?? comp.onClick, props.surface.dataModel)
        if (call) {
          props.onDispatchCall(props.surface.surfaceId, comp.id, call)
        }
      }
    }
  })

  const renderControl = (id: string) => {
    const comp = () => props.surface.components[id]
    const kind = comp()?.component
    if (!kind) return null
    const isFocused = () => focusedId() === id

    if (kind === "Text") {
      const txt = () => resolveText(comp()?.text ?? comp()?.value)
      const variant = () => String(comp()?.variant ?? "body").toLowerCase()
      return (
        <Show when={txt().length > 0}>
          <text fg={variant() === "caption" || variant() === "muted" ? props.theme.textDim : props.theme.text}>
            {txt()}
          </text>
        </Show>
      )
    }

    if (kind === "Divider") {
      return <text fg={props.theme.borderSubtle}>{"─".repeat(48)}</text>
    }

    if (kind === "FormStatusBanner") {
      return (
        <box flexDirection="row" gap={1}>
          <text fg={props.theme.info}>●</text>
          <text fg={props.theme.textMuted}>{resolveText(comp()?.message ?? comp()?.text)}</text>
        </box>
      )
    }

    if (kind === "TextField" || kind === "DateTimeInput") {
      const label = () => resolveText(comp()?.label) || "Input"
      const placeholder = () => resolveText(comp()?.placeholder)
      const ptr = () => {
        const c = comp()
        return c ? resolveFieldPath(c) : null
      }
      const val = () => {
        const c = comp()
        return c ? String(resolveFieldValue(c) ?? "") : ""
      }
      const err = () => {
        const p = ptr()
        return p ? props.surface.validationErrors[p] : undefined
      }
      return (
        <box flexDirection="column" width="100%" gap={0}>
          <box flexDirection="row" gap={1}>
            <text fg={isFocused() ? props.theme.accent : props.theme.textDim}>
              {isFocused() ? "❯" : " "}
            </text>
            <text fg={isFocused() ? props.theme.text : props.theme.textMuted}>
              <b>{label()}</b>
            </text>
          </box>
          <box
            flexDirection="row"
            width="100%"
            backgroundColor={props.theme.backgroundPanel}
            border={["left"]}
            borderColor={isFocused() ? props.theme.primary : props.theme.borderSubtle}
            paddingLeft={1}
            paddingRight={1}
          >
            <input
              value={val()}
              focused={isFocused()}
              placeholder={placeholder() || "Type value..."}
              backgroundColor={props.theme.backgroundPanel}
              focusedBackgroundColor={props.theme.backgroundPanel}
              textColor={props.theme.text}
              focusedTextColor={props.theme.text}
              placeholderColor={props.theme.textDim}
              width="100%"
              onInput={(v: string) => {
                const p = ptr()
                if (p && v !== val()) props.onUpdatePath(props.surface.surfaceId, p, v)
              }}
            />
          </box>
          <Show when={err()}>
            {(msg) => <text fg={props.theme.error}>  ✗ {msg()}</text>}
          </Show>
        </box>
      )
    }

    if (kind === "ChoicePicker") {
      const label = () => resolveText(comp()?.label) || "Select"
      const options = () =>
        normalizeChoiceOptions(resolveDynamicValue(comp()?.options, props.surface.dataModel))
      const multi = () => comp()?.variant === "multipleSelection" || comp()?.multiple === true
      const ptr = () => {
        const c = comp()
        return c ? resolveFieldPath(c) : null
      }
      const err = () => {
        const p = ptr()
        return p ? props.surface.validationErrors[p] : undefined
      }
      const selectedSet = () => {
        const c = comp()
        const raw = c ? resolveFieldValue(c) : undefined
        return new Set(
          Array.isArray(raw) ? raw.map(String) : raw != null ? [String(raw)] : [],
        )
      }
      const activeCursor = () => choiceCursorById()[id] ?? 0

      return (
        <box
          flexDirection="column"
          width="100%"
          backgroundColor={isFocused() ? props.theme.backgroundPanel : undefined}
          paddingLeft={1}
          paddingRight={1}
          gap={0}
        >
          <box flexDirection="row" gap={1}>
            <text fg={isFocused() ? props.theme.accent : props.theme.textDim}>
              {isFocused() ? "❯" : " "}
            </text>
            <text fg={isFocused() ? props.theme.text : props.theme.textMuted}>
              <b>{label()}</b>
            </text>
            <Show when={isFocused()}>
              <text fg={props.theme.textDim}>
                {multi() ? "(←/→ move · space toggle)" : "(←/→ choose)"}
              </text>
            </Show>
          </box>
          <box flexDirection="row" gap={2} paddingLeft={2} flexWrap="wrap">
            <For each={options()}>
              {(opt, idx) => {
                const chosen = () => selectedSet().has(opt.value)
                const cursorHere = () => multi() && isFocused() && activeCursor() === idx()
                const marker = () =>
                  multi() ? (chosen() ? "[✓]" : "[ ]") : chosen() ? "●" : "○"
                return (
                  <text
                    fg={
                      chosen()
                        ? props.theme.primary
                        : cursorHere()
                          ? props.theme.text
                          : props.theme.textDim
                    }
                  >
                    {chosen() || cursorHere() ? (
                      <b>{`${marker()} ${opt.label}`}</b>
                    ) : (
                      `${marker()} ${opt.label}`
                    )}
                  </text>
                )
              }}
            </For>
          </box>
          <Show when={err()}>
            {(msg) => <text fg={props.theme.error}>  ✗ {msg()}</text>}
          </Show>
        </box>
      )
    }

    if (kind === "Slider") {
      const label = () => resolveText(comp()?.label) || "Value"
      const min = () => (typeof comp()?.min === "number" ? (comp()!.min as number) : 0)
      const max = () => (typeof comp()?.max === "number" ? (comp()!.max as number) : 100)
      const val = () => {
        const c = comp()
        const raw = c ? Number(resolveFieldValue(c)) : Number.NaN
        return Number.isNaN(raw) ? min() : raw
      }
      return (
        <box
          flexDirection="row"
          width="100%"
          backgroundColor={isFocused() ? props.theme.backgroundPanel : undefined}
          paddingLeft={1}
          paddingRight={1}
          gap={1}
        >
          <text fg={isFocused() ? props.theme.accent : props.theme.textDim}>
            {isFocused() ? "❯" : " "}
          </text>
          <text fg={isFocused() ? props.theme.text : props.theme.textMuted}>
            <b>{label()}</b>
          </text>
          <text fg={isFocused() ? props.theme.primary : props.theme.textMuted}>
            {renderSliderBar(val(), min(), max())}
          </text>
          <text fg={props.theme.text}>
            <b>{val()}</b>
          </text>
          <text fg={props.theme.textDim}>
            ({min()}..{max()})
          </text>
        </box>
      )
    }

    if (kind === "CheckBox") {
      const label = () => resolveText(comp()?.label)
      const checked = () => {
        const c = comp()
        return c ? Boolean(resolveFieldValue(c)) : false
      }
      return (
        <box
          flexDirection="row"
          width="100%"
          backgroundColor={isFocused() ? props.theme.backgroundPanel : undefined}
          paddingLeft={1}
          paddingRight={1}
          gap={1}
        >
          <text fg={isFocused() ? props.theme.accent : props.theme.textDim}>
            {isFocused() ? "❯" : " "}
          </text>
          <text fg={checked() ? props.theme.primary : props.theme.textDim}>
            {checked() ? "[✓]" : "[ ]"}
          </text>
          <text fg={isFocused() ? props.theme.text : props.theme.textMuted}>{label()}</text>
        </box>
      )
    }

    if (kind === "Button") {
      const label = () => resolveText(comp()?.label ?? comp()?.text ?? "Submit")
      const variant = () => String(comp()?.variant ?? "primary").toLowerCase()
      const isBusy = () => Boolean(props.busyAction?.startsWith(`${id}:`))
      const fg = () =>
        variant() === "danger" || variant() === "destructive"
          ? props.theme.error
          : isFocused() || variant() === "primary"
            ? props.theme.primary
            : props.theme.textMuted
      return (
        <box
          flexDirection="row"
          backgroundColor={isFocused() ? props.theme.backgroundPanel : undefined}
          paddingLeft={1}
          paddingRight={1}
          gap={1}
        >
          <text fg={isFocused() ? props.theme.accent : props.theme.textDim}>
            {isFocused() ? "❯" : " "}
          </text>
          <text fg={fg()}>
            <b>{isBusy() ? `[ ${label()}... ]` : `[ ${label()} ]`}</b>
          </text>
        </box>
      )
    }

    return null
  }

  return (
    <box
      flexDirection="column"
      flexShrink={0}
      width="100%"
      paddingLeft={2}
      paddingRight={2}
      paddingBottom={1}
    >
      <box
        flexDirection="column"
        flexShrink={0}
        width="100%"
        backgroundColor={props.theme.backgroundElement}
        border={["left"]}
        borderColor={props.theme.accent}
        paddingLeft={2}
        paddingRight={2}
        paddingTop={1}
        paddingBottom={1}
        gap={1}
      >
        <box flexDirection="row" justifyContent="space-between" width="100%">
          <text fg={props.theme.accent}>
            <b>{props.surface.title || "Action Required"}</b>
          </text>
          <text fg={props.theme.textDim}>
            ↑/↓ field · ←/→ adjust · space toggle · enter confirm
          </text>
        </box>

        <For each={dockRows()}>
          {(row) => (
            <Show
              when={row.kind === "row"}
              fallback={renderControl(row.kind === "single" ? row.id : "")}
            >
              <box flexDirection="row" width="100%" gap={2} flexWrap="wrap">
                <For each={row.kind === "row" ? row.ids : []}>{(cid) => renderControl(cid)}</For>
              </box>
            </Show>
          )}
        </For>
      </box>
    </box>
  )
}

import type { KeyEvent, SelectOption } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal } from "solid-js"
import type { ResolvedTheme } from "../theme/themes.js"

export function scoreCommandOption(option: SelectOption, rawQuery: string): number {
  const query = rawQuery.trim().toLowerCase()
  if (!query) return 1

  const name = (option.name ?? "").toLowerCase()
  const desc = (option.description ?? "").toLowerCase()
  const val = typeof option.value === "string" ? option.value.toLowerCase() : ""
  const haystack = `${name} ${val} ${desc}`

  if (name === query || val === query) return 100
  if (name.startsWith(query) || val.startsWith(query)) return 85
  if (name.includes(query)) return 70
  if (val.includes(query)) return 60
  if (desc.includes(query)) return 45

  // Multi-token AND match (e.g. "sw mod" -> "Switch Model")
  const tokens = query.split(/\s+/).filter(Boolean)
  if (tokens.length > 1) {
    return tokens.every((tok) => haystack.includes(tok)) ? 40 : 0
  }

  // Fuzzy subsequence match against name + value (single-token queries only)
  const target = `${name} ${val}`
  let qi = 0
  let consecutive = 0
  let bestRun = 0
  for (let i = 0; i < target.length && qi < query.length; i++) {
    if (target[i] === query[qi]) {
      qi++
      consecutive++
      if (consecutive > bestRun) bestRun = consecutive
    } else {
      consecutive = 0
    }
  }
  if (qi === query.length) {
    return 15 + bestRun * 2
  }
  return 0
}

export function filterCommandOptions(options: SelectOption[], rawQuery: string): SelectOption[] {
  const q = rawQuery.trim()
  if (!q) return options
  return options
    .map((opt, idx) => ({ opt, idx, score: scoreCommandOption(opt, q) }))
    .filter((entry) => entry.score > 0)
    .sort((a, b) => (b.score !== a.score ? b.score - a.score : a.idx - b.idx))
    .map((entry) => entry.opt)
}

export interface CommandPaletteModalProps {
  open: boolean
  initialQuery?: string
  theme: ResolvedTheme
  options: SelectOption[]
  onSelect: (value: string) => void
  onClose: () => void
}

export function CommandPaletteModal(props: CommandPaletteModalProps) {
  const dims = useTerminalDimensions()
  const modalWidth = () => Math.min(72, Math.max(48, dims().width - 8))

  const [filterQuery, setFilterQuery] = createSignal("")
  const [selectedIdx, setSelectedIdx] = createSignal(0)

  createEffect(() => {
    if (props.open) {
      setFilterQuery(props.initialQuery ?? "")
      setSelectedIdx(0)
    }
  })

  const filteredOptions = createMemo(() => filterCommandOptions(props.options, filterQuery()))

  createEffect(() => {
    const len = filteredOptions().length
    if (len === 0) {
      setSelectedIdx(0)
    } else if (selectedIdx() >= len) {
      setSelectedIdx(len - 1)
    }
  })

  const visibleWindow = createMemo(() => {
    const items = filteredOptions()
    const maxVisible = Math.min(10, Math.max(5, Math.floor((dims().height - 12) / 2)))
    if (items.length <= maxVisible) {
      return { items, offset: 0 }
    }
    const idx = selectedIdx()
    const start = Math.max(0, Math.min(idx - Math.floor(maxVisible / 2), items.length - maxVisible))
    return { items: items.slice(start, start + maxVisible), offset: start }
  })

  const runSelected = () => {
    const items = filteredOptions()
    const chosen = items[selectedIdx()] ?? items[0]
    if (chosen && typeof chosen.value === "string") {
      props.onSelect(chosen.value)
    }
  }

  useKeyboard((key: KeyEvent) => {
    if (!props.open) return
    if (key.name === "escape") {
      props.onClose()
      return
    }
    const len = filteredOptions().length
    if (len === 0) return
    if (key.name === "down") {
      key.preventDefault()
      setSelectedIdx((i) => (i + 1) % len)
      return
    }
    if (key.name === "up") {
      key.preventDefault()
      setSelectedIdx((i) => (i - 1 + len) % len)
      return
    }
  })

  return (
    <Show when={props.open}>
      <box
        position="absolute"
        top={0}
        left={0}
        width="100%"
        height="100%"
        justifyContent="center"
        alignItems="center"
        zIndex={50}
      >
        <box
          flexDirection="column"
          width={modalWidth()}
          backgroundColor={props.theme.backgroundOverlay}
          border={true}
          borderStyle="rounded"
          borderColor={props.theme.border}
          paddingLeft={2}
          paddingRight={2}
          paddingTop={1}
          paddingBottom={1}
          gap={1}
        >
          {/* Header */}
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <box flexDirection="row" gap={1}>
              <text fg={props.theme.primary}>
                <b>Command Palette</b>
              </text>
              <text fg={props.theme.textDim}>
                ({filteredOptions().length} / {props.options.length})
              </text>
            </box>
            <text fg={props.theme.textDim}>esc close</text>
          </box>

          {/* Live fuzzy search input */}
          <box
            flexDirection="row"
            width="100%"
            backgroundColor={props.theme.backgroundElement}
            border={["left"]}
            borderColor={props.theme.primary}
            paddingLeft={1}
            paddingRight={1}
          >
            <input
              focused={props.open}
              value={filterQuery()}
              placeholder="Type to filter commands..."
              placeholderColor={props.theme.textDim}
              backgroundColor={props.theme.backgroundElement}
              focusedBackgroundColor={props.theme.backgroundElement}
              textColor={props.theme.text}
              focusedTextColor={props.theme.text}
              width="100%"
              onInput={(v: string) => {
                setFilterQuery(v)
                setSelectedIdx(0)
              }}
              onSubmit={runSelected}
            />
          </box>

          {/* Filtered command list */}
          <box flexDirection="column" width="100%" gap={0}>
            <Show
              when={filteredOptions().length > 0}
              fallback={<text fg={props.theme.textDim}>  No matching commands for "{filterQuery()}"</text>}
            >
              <For each={visibleWindow().items}>
                {(opt, localIdx) => {
                  const isSelected = () => visibleWindow().offset + localIdx() === selectedIdx()
                  const maxDesc = () => Math.max(24, modalWidth() - 10)
                  return (
                    <box
                      flexDirection="column"
                      width="100%"
                      backgroundColor={
                        isSelected() ? props.theme.backgroundElement : props.theme.backgroundOverlay
                      }
                      paddingLeft={1}
                      paddingRight={1}
                    >
                      <box flexDirection="row" gap={1} width="100%">
                        <text fg={isSelected() ? props.theme.primary : props.theme.textDim}>
                          {isSelected() ? "▶" : " "}
                        </text>
                        <text fg={isSelected() ? props.theme.primary : props.theme.text}>
                          <b>{opt.name}</b>
                        </text>
                      </box>
                      <Show when={opt.description}>
                        <text fg={isSelected() ? props.theme.textMuted : props.theme.textDim}>
                          {"  "}{(opt.description ?? "").slice(0, maxDesc())}
                        </text>
                      </Show>
                    </box>
                  )
                }}
              </For>
            </Show>
          </box>

          <text fg={props.theme.textDim}>type to search · ↑/↓ navigate · enter run · esc close</text>
        </box>
      </box>
    </Show>
  )
}

export interface ShortcutsModalProps {
  open: boolean
  theme: ResolvedTheme
  onClose: () => void
}

interface ShortcutRow {
  keys: string
  label: string
}

interface ShortcutGroup {
  title: string
  rows: ShortcutRow[]
}

const SHORTCUT_GROUPS: ShortcutGroup[] = [
  {
    title: "Navigation & Modals",
    rows: [
      { keys: "Ctrl+P", label: "Fuzzy Command Palette" },
      { keys: "Ctrl+L", label: "Select Model, thinking effort & protocol" },
      { keys: "Ctrl+S", label: "Browse, resume, or delete Sessions" },
      { keys: "Ctrl+E", label: "Plugin Hub & Marketplace" },
      { keys: "Ctrl+H / Ctrl+G", label: "Harness Owner Governance overlay" },
      { keys: "Ctrl+Y", label: "Trajectory & Context-Delta inspector" },
      { keys: "Ctrl+K", label: "Connect / configure Model Provider" },
      { keys: "/kb", label: "Knowledge Base modal · /kb wiki|models|tune|distill|mcp|inspect|delete" },
      { keys: "Ctrl+B / Ctrl+T", label: "Toggle Sidebar · Cycle Theme" },
      { keys: "Alt+T", label: "Expand / collapse compact Tasks drawer" },
      { keys: "Ctrl+/", label: "Open this Keyboard Shortcuts modal (/shortcuts)" },
    ],
  },
  {
    title: "Editing & Context",
    rows: [
      { keys: "Tab / Shift+Tab", label: "Cycle Agent Preset (forward / reverse)" },
      { keys: "/cmd · @file · #kb", label: "Slash command, file, and #knowledge autocomplete" },
      { keys: "↑ / ↓", label: "Navigate prompt history (single-line draft)" },
      { keys: "Shift+Enter", label: "Insert multiline newline" },
      { keys: "Esc Esc", label: "Open Rewind / Fork checkpoint picker (empty composer)" },
      { keys: "/compact · /undo · /copy", label: "Compact context · Revert turn edits · Copy last reply" },
      { keys: "/memory · /redo · /export", label: "Memory summary · Redo checkpoint · Export Markdown" },
      { keys: "Esc · Ctrl+C", label: "Abort active turn / Close modal · Quit TUI" },
    ],
  },
  {
    title: "Diff, Tools & Knowledge Base",
    rows: [
      { keys: "Ctrl+D", label: "Toggle unified / split native diff view" },
      { keys: "Ctrl+O", label: "Expand / collapse tool outputs, thinking & KB citations" },
      { keys: "/kb wiki · /kb models", label: "Knowledge Wiki browser · 1-click semantic model upgrade" },
      { keys: "/kb tune · /kb distill", label: "AI Auto-Tune · Session Distill · /kb mcp (7 read-only tools)" },
      { keys: "/kb reindex · inspect", label: "Shadow reindex · Inspect pipeline · /kb delete <dataset>" },
    ],
  },
  {
    title: "Harness Governance (inside Ctrl+H)",
    rows: [
      { keys: "1-5", label: "Switch Tasks / Reviews / Ledger / Fleet / Runtimes" },
      { keys: "y / x", label: "Approve & Complete / Request Changes (Reviews)" },
      { keys: "a / d", label: "Accept / Reject PROPOSED decision (Ledger)" },
      { keys: "s · p · m · r", label: "Standard/Strict · Probe · Enter HARNESS · Refresh" },
    ],
  },
]

export function ShortcutsModal(props: ShortcutsModalProps) {
  const dims = useTerminalDimensions()
  const modalWidth = () => Math.min(76, Math.max(52, dims().width - 8))

  useKeyboard((key: KeyEvent) => {
    if (!props.open) return
    if (key.name === "escape" || key.name === "q") {
      props.onClose()
    }
  })

  return (
    <Show when={props.open}>
      <box
        position="absolute"
        top={0}
        left={0}
        width="100%"
        height="100%"
        justifyContent="center"
        alignItems="center"
        zIndex={55}
      >
        <box
          flexDirection="column"
          width={modalWidth()}
          backgroundColor={props.theme.backgroundOverlay}
          border={true}
          borderStyle="rounded"
          borderColor={props.theme.primary}
          paddingLeft={2}
          paddingRight={2}
          paddingTop={1}
          paddingBottom={1}
          gap={1}
        >
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <text fg={props.theme.primary}>
              <b>Keyboard Shortcuts</b>
            </text>
            <text fg={props.theme.textDim}>esc / q close</text>
          </box>

          <For each={SHORTCUT_GROUPS}>
            {(group) => (
              <box flexDirection="column" width="100%" gap={0}>
                <text fg={props.theme.accent}>
                  <b>{group.title}</b>
                </text>
                <For each={group.rows}>
                  {(row) => (
                    <box flexDirection="row" width="100%" gap={2} paddingLeft={1}>
                      <text fg={props.theme.primary}>
                        <b>{row.keys.padEnd(18)}</b>
                      </text>
                      <text fg={props.theme.textMuted}>{row.label}</text>
                    </box>
                  )}
                </For>
              </box>
            )}
          </For>

          <text fg={props.theme.textDim}>Tip: run /shortcuts or Ctrl+P anytime without polluting chat history</text>
        </box>
      </box>
    </Show>
  )
}

export interface ApprovalModalProps {
  open: boolean
  theme: ResolvedTheme
  toolName: string
  command: string
  onDecision: (decision: "allow" | "always" | "reject") => void
}

export function ApprovalModal(props: ApprovalModalProps) {
  const dims = useTerminalDimensions()
  const modalWidth = () => Math.min(68, Math.max(46, dims().width - 8))

  return (
    <Show when={props.open}>
      <box
        position="absolute"
        top={0}
        left={0}
        width="100%"
        height="100%"
        justifyContent="center"
        alignItems="center"
        zIndex={60}
      >
        <box
          flexDirection="column"
          width={modalWidth()}
          backgroundColor={props.theme.backgroundOverlay}
          border={true}
          borderStyle="rounded"
          borderColor={props.theme.warning}
          paddingLeft={2}
          paddingRight={2}
          paddingTop={1}
          paddingBottom={1}
          gap={1}
        >
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <text fg={props.theme.warning}>
              <b>Permission Required · {props.toolName}</b>
            </text>
            <text fg={props.theme.textDim}>safe mode</text>
          </box>

          <box
            backgroundColor={props.theme.backgroundElement}
            border={["left"]}
            borderColor={props.theme.warning}
            paddingLeft={2}
            paddingRight={2}
            paddingTop={1}
            paddingBottom={1}
          >
            <text fg={props.theme.text}>{props.command}</text>
          </box>

          <box flexDirection="row" gap={3}>
            <text fg={props.theme.success}>
              <b>[Y]</b> Allow once
            </text>
            <text fg={props.theme.accent}>
              <b>[A]</b> Always allow
            </text>
            <text fg={props.theme.error}>
              <b>[N]</b> Reject
            </text>
            <text fg={props.theme.textDim}>[Esc] Cancel</text>
          </box>
        </box>
      </box>
    </Show>
  )
}

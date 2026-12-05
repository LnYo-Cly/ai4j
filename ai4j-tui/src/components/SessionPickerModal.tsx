import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal } from "solid-js"
import type { SessionListItem } from "../client/types.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { Spinner } from "./Spinner.js"

export interface SessionPickerModalProps {
  open: boolean
  theme: ResolvedTheme
  onLoadSessions?: () => Promise<SessionListItem[]>
  onResumeSession: (sessionId: string) => Promise<void>
  onDeleteSession?: (sessionId: string) => Promise<void>
  onNewSession: () => Promise<void>
  onClose: () => void
}

function formatTimestamp(epochMs?: number): string {
  if (!epochMs || epochMs <= 0) return ""
  const d = new Date(epochMs)
  const mm = String(d.getMonth() + 1).padStart(2, "0")
  const dd = String(d.getDate()).padStart(2, "0")
  const hh = String(d.getHours()).padStart(2, "0")
  const mi = String(d.getMinutes()).padStart(2, "0")
  return `${mm}-${dd} ${hh}:${mi}`
}

export function SessionPickerModal(props: SessionPickerModalProps) {
  const dims = useTerminalDimensions()
  const modalWidth = () => Math.min(82, Math.max(48, dims().width - 6))

  const [query, setQuery] = createSignal("")
  const [sessions, setSessions] = createSignal<SessionListItem[]>([])
  const [selectedIdx, setSelectedIdx] = createSignal(0)
  const [loading, setLoading] = createSignal(false)
  const [busyAction, setBusyAction] = createSignal<string | null>(null)
  const [errorMsg, setErrorMsg] = createSignal<string | null>(null)

  const refresh = async () => {
    if (!props.onLoadSessions) {
      setSessions([])
      return
    }
    setLoading(true)
    setErrorMsg(null)
    try {
      const list = await props.onLoadSessions()
      setSessions(list)
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setLoading(false)
    }
  }

  createEffect(() => {
    if (props.open) {
      setQuery("")
      setSelectedIdx(0)
      setBusyAction(null)
      setErrorMsg(null)
      void refresh()
    }
  })

  const filtered = createMemo(() => {
    const q = query().trim().toLowerCase()
    const items = sessions()
    if (!q) return items
    return items.filter(
      (s) =>
        s.sessionId.toLowerCase().includes(q) ||
        s.summary.toLowerCase().includes(q) ||
        (s.model ?? "").toLowerCase().includes(q),
    )
  })

  createEffect(() => {
    const len = filtered().length
    if (len === 0) setSelectedIdx(0)
    else if (selectedIdx() >= len) setSelectedIdx(len - 1)
  })

  const visibleWindow = createMemo(() => {
    const items = filtered()
    const maxVisible = Math.min(10, Math.max(4, dims().height - 15))
    if (items.length <= maxVisible) return { items, offset: 0 }
    const idx = selectedIdx()
    const start = Math.max(0, Math.min(idx - Math.floor(maxVisible / 2), items.length - maxVisible))
    return { items: items.slice(start, start + maxVisible), offset: start }
  })

  const handleResume = async () => {
    if (busyAction()) return
    const item = filtered()[selectedIdx()]
    if (!item) return
    setBusyAction("Resuming session...")
    setErrorMsg(null)
    try {
      await props.onResumeSession(item.sessionId)
      setBusyAction(null)
      props.onClose()
    } catch (err) {
      setBusyAction(null)
      setErrorMsg(err instanceof Error ? err.message : String(err))
    }
  }

  const handleDelete = async () => {
    if (busyAction() || !props.onDeleteSession) return
    const item = filtered()[selectedIdx()]
    if (!item) return
    setBusyAction("Deleting session...")
    setErrorMsg(null)
    try {
      await props.onDeleteSession(item.sessionId)
      setBusyAction(null)
      await refresh()
    } catch (err) {
      setBusyAction(null)
      setErrorMsg(err instanceof Error ? err.message : String(err))
    }
  }

  const handleNew = async () => {
    if (busyAction()) return
    setBusyAction("Starting fresh session...")
    setErrorMsg(null)
    try {
      await props.onNewSession()
      setBusyAction(null)
      props.onClose()
    } catch (err) {
      setBusyAction(null)
      setErrorMsg(err instanceof Error ? err.message : String(err))
    }
  }

  useKeyboard((key: KeyEvent) => {
    if (!props.open) return
    if (key.name === "escape") {
      props.onClose()
      return
    }
    if (key.ctrl && key.name === "n") {
      void handleNew()
      return
    }
    if (key.ctrl && key.name === "x") {
      void handleDelete()
      return
    }
    const len = filtered().length
    if (len === 0) return
    if (key.name === "down") {
      setSelectedIdx((i) => (i + 1) % len)
      return
    }
    if (key.name === "up") {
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
        zIndex={70}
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
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <box flexDirection="row" gap={1}>
              <text fg={props.theme.primary}>
                <b>Sessions</b>
              </text>
              <Show
                when={loading()}
                fallback={<text fg={props.theme.textDim}>({filtered().length})</text>}
              >
                <Spinner fg={props.theme.primary} />
                <text fg={props.theme.textDim}>loading...</text>
              </Show>
            </box>
            <text fg={props.theme.textDim}>esc close</text>
          </box>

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
              value={query()}
              placeholder="Search sessions by summary, ID, or model..."
              placeholderColor={props.theme.textDim}
              backgroundColor={props.theme.backgroundElement}
              focusedBackgroundColor={props.theme.backgroundElement}
              textColor={props.theme.text}
              focusedTextColor={props.theme.text}
              width="100%"
              onInput={(v: string) => {
                setQuery(v)
                setSelectedIdx(0)
              }}
              onSubmit={() => void handleResume()}
            />
          </box>

          <box flexDirection="column" width="100%" gap={0}>
            <Show
              when={filtered().length > 0}
              fallback={
                <text fg={props.theme.textDim}>
                  {loading()
                    ? "  Loading workspace sessions..."
                    : "  No saved sessions yet. Start chatting or press Ctrl+N for a new session."}
                </text>
              }
            >
              <For each={visibleWindow().items}>
                {(item, localIdx) => {
                  const isSelected = () => visibleWindow().offset + localIdx() === selectedIdx()
                  const maxTitle = () => Math.max(18, modalWidth() - 34)
                  const title = () =>
                    item.summary.length > maxTitle()
                      ? item.summary.slice(0, maxTitle() - 3) + "..."
                      : item.summary
                  return (
                    <box
                      flexDirection="row"
                      justifyContent="space-between"
                      width="100%"
                      backgroundColor={
                        isSelected() ? props.theme.backgroundElement : props.theme.backgroundOverlay
                      }
                      paddingLeft={1}
                      paddingRight={1}
                    >
                      <box flexDirection="row" gap={1}>
                        <text
                          fg={
                            isSelected()
                              ? props.theme.primary
                              : item.isCurrent
                                ? props.theme.success
                                : props.theme.textDim
                          }
                        >
                          {isSelected() ? "▶" : item.isCurrent ? "●" : " "}
                        </text>
                        <text fg={isSelected() ? props.theme.primary : props.theme.text}>
                          <b>{title()}</b>
                        </text>
                        <Show when={item.isCurrent}>
                          <text fg={props.theme.success}>active</text>
                        </Show>
                      </box>
                      <text fg={props.theme.textDim}>
                        {item.model ? `${item.model} · ` : ""}
                        {formatTimestamp(item.updatedAt || item.createdAt)}
                      </text>
                    </box>
                  )
                }}
              </For>
            </Show>
          </box>

          <Show when={errorMsg()}>
            {(err) => <text fg={props.theme.error}>✗ {err()}</text>}
          </Show>

          <text fg={busyAction() ? props.theme.primary : props.theme.textDim}>
            {busyAction()
              ? busyAction()
              : "↑/↓ select · enter resume · ctrl+n new · ctrl+x delete · esc close"}
          </text>
        </box>
      </box>
    </Show>
  )
}

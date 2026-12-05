import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal } from "solid-js"
import type {
  RewindMode,
  SessionCheckpointItem,
  SessionCheckpointsPayload,
} from "../client/types.js"
import type { ChatTurn } from "../data/demoSession.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { Spinner } from "./Spinner.js"

export type RewindForkIntent = "rewind" | "fork"

export interface RewindForkModalProps {
  open: boolean
  intent?: RewindForkIntent
  theme: ResolvedTheme
  turns: ChatTurn[]
  onLoadCheckpoints?: () => Promise<SessionCheckpointsPayload>
  onRewind: (checkpoint: SessionCheckpointItem, mode: RewindMode) => Promise<void>
  onFork: (checkpoint: SessionCheckpointItem | null, opts: { createWorktree: boolean }) => Promise<void>
  onClose: () => void
}

export function buildFallbackCheckpoints(turns: ChatTurn[]): SessionCheckpointItem[] {
  return turns
    .filter((t) => t.role === "user")
    .map((t, idx) => ({
      turnId: t.id.startsWith("u-") ? t.id.slice(2) : t.id,
      index: idx + 1,
      userText: t.text,
      timestampMs: 0,
      fileCount: 0,
      engine: "local",
    }))
}

function formatCheckpointTime(epochMs: number): string {
  if (!epochMs || epochMs <= 0) return ""
  const d = new Date(epochMs)
  const hh = String(d.getHours()).padStart(2, "0")
  const mi = String(d.getMinutes()).padStart(2, "0")
  return `${hh}:${mi}`
}

function summarizePrompt(text: string, maxLen: number): string {
  const singleLine = text.replace(/\s+/g, " ").trim()
  if (!singleLine) return "(empty prompt)"
  if (singleLine.length <= maxLen) return singleLine
  return singleLine.slice(0, Math.max(1, maxLen - 3)) + "..."
}

export function RewindForkModal(props: RewindForkModalProps) {
  const dims = useTerminalDimensions()
  const modalWidth = () => Math.min(86, Math.max(52, dims().width - 6))
  const intent = () => props.intent ?? "rewind"

  const [checkpoints, setCheckpoints] = createSignal<SessionCheckpointItem[]>([])
  const [canRedo, setCanRedo] = createSignal(false)
  const [selectedIdx, setSelectedIdx] = createSignal(0)
  const [loading, setLoading] = createSignal(false)
  const [busyAction, setBusyAction] = createSignal<string | null>(null)
  const [errorMsg, setErrorMsg] = createSignal<string | null>(null)

  let loadSeq = 0
  let userNavigated = false

  createEffect(() => {
    if (!props.open) return
    const seq = ++loadSeq
    userNavigated = false
    setBusyAction(null)
    setErrorMsg(null)
    setCanRedo(false)

    const fallback = buildFallbackCheckpoints(props.turns)
    setCheckpoints(fallback)
    setSelectedIdx(Math.max(0, fallback.length - 1))

    if (!props.onLoadCheckpoints) {
      setLoading(false)
      return
    }

    setLoading(true)
    void props
      .onLoadCheckpoints()
      .then((payload) => {
        if (seq !== loadSeq) return
        setCanRedo(Boolean(payload?.canRedo))
        const serverList = Array.isArray(payload?.checkpoints) ? payload.checkpoints : []
        if (serverList.length > 0) {
          setCheckpoints(serverList)
          if (!userNavigated) {
            setSelectedIdx(serverList.length - 1)
          } else {
            setSelectedIdx((i) => Math.min(i, serverList.length - 1))
          }
        }
      })
      .catch(() => {
        // Keep local fallback checkpoints cleanly on 404 or offline daemon
      })
      .finally(() => {
        if (seq === loadSeq) setLoading(false)
      })
  })

  createEffect(() => {
    const len = checkpoints().length
    if (len === 0) setSelectedIdx(0)
    else if (selectedIdx() >= len) setSelectedIdx(len - 1)
  })

  const selectedCheckpoint = createMemo(() => checkpoints()[selectedIdx()] ?? null)

  const visibleWindow = createMemo(() => {
    const items = checkpoints()
    const maxVisible = Math.min(8, Math.max(3, dims().height - 19))
    if (items.length <= maxVisible) return { items, offset: 0 }
    const idx = selectedIdx()
    const start = Math.max(0, Math.min(idx - Math.floor(maxVisible / 2), items.length - maxVisible))
    return { items: items.slice(start, start + maxVisible), offset: start }
  })

  const runRewind = async (mode: RewindMode) => {
    if (busyAction()) return
    const target = selectedCheckpoint()
    if (!target) {
      setErrorMsg("No checkpoint selected to rewind")
      return
    }
    const label =
      mode === "both"
        ? "Rewinding code & conversation..."
        : mode === "conversation_only"
          ? "Rewinding conversation..."
          : "Rewinding code..."
    setBusyAction(label)
    setErrorMsg(null)
    try {
      await props.onRewind(target, mode)
      setBusyAction(null)
      props.onClose()
    } catch (err) {
      setBusyAction(null)
      setErrorMsg(err instanceof Error ? err.message : String(err))
    }
  }

  const runFork = async (createWorktree: boolean) => {
    if (busyAction()) return
    const target = selectedCheckpoint()
    setBusyAction(createWorktree ? "Forking session + Git worktree..." : "Forking session...")
    setErrorMsg(null)
    try {
      await props.onFork(target, { createWorktree })
      setBusyAction(null)
      props.onClose()
    } catch (err) {
      setBusyAction(null)
      setErrorMsg(err instanceof Error ? err.message : String(err))
    }
  }

  useKeyboard((key: KeyEvent) => {
    if (!props.open || key.defaultPrevented) return
    if (key.name === "escape") {
      key.preventDefault()
      props.onClose()
      return
    }
    if (busyAction()) return

    const len = checkpoints().length
    if (key.name === "up" || key.name === "k") {
      key.preventDefault()
      if (len > 0) {
        userNavigated = true
        setSelectedIdx((i) => Math.max(0, i - 1))
      }
      return
    }
    if (key.name === "down" || key.name === "j") {
      key.preventDefault()
      if (len > 0) {
        userNavigated = true
        setSelectedIdx((i) => Math.min(len - 1, i + 1))
      }
      return
    }
    if (key.name === "1") {
      key.preventDefault()
      void runRewind("both")
      return
    }
    if (key.name === "2") {
      key.preventDefault()
      void runRewind("conversation_only")
      return
    }
    if (key.name === "3") {
      key.preventDefault()
      void runRewind("code_only")
      return
    }
    if (key.name === "4") {
      key.preventDefault()
      void runFork(false)
      return
    }
    if (key.name === "5") {
      key.preventDefault()
      void runFork(true)
      return
    }
    if (key.name === "return" || key.name === "enter") {
      key.preventDefault()
      if (intent() === "fork") {
        void runFork(false)
      } else {
        void runRewind("both")
      }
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
        zIndex={72}
      >
        <box
          flexDirection="column"
          width={modalWidth()}
          backgroundColor={props.theme.backgroundOverlay}
          border={true}
          borderStyle="rounded"
          borderColor={intent() === "fork" ? props.theme.accent : props.theme.primary}
          paddingLeft={2}
          paddingRight={2}
          paddingTop={1}
          paddingBottom={1}
          gap={1}
        >
          {/* Header */}
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <box flexDirection="row" gap={1}>
              <text fg={intent() === "fork" ? props.theme.accent : props.theme.primary}>
                <b>{intent() === "fork" ? "Fork & Rewind Checkpoints" : "Rewind & Fork Checkpoints"}</b>
              </text>
              <Show
                when={loading()}
                fallback={<text fg={props.theme.textDim}>({checkpoints().length})</text>}
              >
                <Spinner fg={props.theme.primary} />
              </Show>
              <Show when={canRedo()}>
                <text fg={props.theme.success}>[redo available]</text>
              </Show>
            </box>
            <text fg={props.theme.textDim}>esc close</text>
          </box>

          {/* Chronological user turn / checkpoint list */}
          <box flexDirection="column" width="100%" gap={0}>
            <Show
              when={checkpoints().length > 0}
              fallback={
                <text fg={props.theme.textDim}>
                  {loading()
                    ? "  Loading checkpoints..."
                    : "  No user turns recorded yet. Press [4] or [5] to fork current session."}
                </text>
              }
            >
              <For each={visibleWindow().items}>
                {(cp, localIdx) => {
                  const globalIdx = () => visibleWindow().offset + localIdx()
                  const isSelected = () => globalIdx() === selectedIdx()
                  const displayIndex = () => (cp.index > 0 ? cp.index : globalIdx() + 1)
                  const metaParts = () => {
                    const parts: string[] = []
                    if (cp.fileCount > 0) parts.push(`${cp.fileCount}f`)
                    if (cp.engine) parts.push(cp.engine)
                    const ts = formatCheckpointTime(cp.timestampMs)
                    if (ts) parts.push(ts)
                    return parts.join(" · ")
                  }
                  const maxPrompt = () => Math.max(18, modalWidth() - 28)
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
                      <box flexDirection="row" gap={1} flexShrink={1}>
                        <text fg={isSelected() ? props.theme.primary : props.theme.textDim}>
                          {isSelected() ? "▶" : " "}
                        </text>
                        <text fg={isSelected() ? props.theme.accent : props.theme.textDim}>
                          <b>#{displayIndex()}</b>
                        </text>
                        <text fg={isSelected() ? props.theme.text : props.theme.textMuted}>
                          {summarizePrompt(cp.userText, maxPrompt())}
                        </text>
                      </box>
                      <Show when={metaParts().length > 0}>
                        <text fg={props.theme.textDim} flexShrink={0}>
                          {metaParts()}
                        </text>
                      </Show>
                    </box>
                  )
                }}
              </For>
            </Show>
          </box>

          {/* Action choices */}
          <box
            flexDirection="column"
            width="100%"
            backgroundColor={props.theme.backgroundElement}
            border={["left"]}
            borderColor={intent() === "fork" ? props.theme.accent : props.theme.primary}
            paddingLeft={2}
            paddingRight={2}
            paddingTop={1}
            paddingBottom={1}
            gap={0}
          >
            <box flexDirection="row" gap={1}>
              <text fg={intent() === "rewind" ? props.theme.primary : props.theme.textMuted}>
                <b>{intent() === "rewind" ? "[1 / Enter]" : "[1]"}</b>
              </text>
              <text fg={props.theme.text}>Rewind Code + Conversation & restore prompt to Composer</text>
            </box>
            <box flexDirection="row" gap={1}>
              <text fg={props.theme.textMuted}>
                <b>[2]</b>
              </text>
              <text fg={props.theme.textMuted}>Rewind Conversation Only</text>
            </box>
            <box flexDirection="row" gap={1}>
              <text fg={props.theme.textMuted}>
                <b>[3]</b>
              </text>
              <text fg={props.theme.textMuted}>Rewind Code Only</text>
            </box>
            <box flexDirection="row" gap={1}>
              <text fg={intent() === "fork" ? props.theme.accent : props.theme.textMuted}>
                <b>{intent() === "fork" ? "[4 / Enter]" : "[4]"}</b>
              </text>
              <text fg={props.theme.text}>Fork New Session from selected turn</text>
            </box>
            <box flexDirection="row" gap={1}>
              <text fg={props.theme.accent}>
                <b>[5]</b>
              </text>
              <text fg={props.theme.textMuted}>Fork + Isolated Git Worktree</text>
            </box>
          </box>

          <Show when={errorMsg()}>
            {(err) => <text fg={props.theme.error}>✗ {err()}</text>}
          </Show>

          <text fg={busyAction() ? props.theme.primary : props.theme.textDim}>
            {busyAction()
              ? busyAction()
              : "↑/↓/j/k pick turn · 1-3 rewind · 4-5 fork · enter default · esc close"}
          </text>
        </box>
      </box>
    </Show>
  )
}

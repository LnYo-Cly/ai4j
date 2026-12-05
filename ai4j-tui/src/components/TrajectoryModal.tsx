import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createEffect, createSignal, untrack } from "solid-js"
import type { TrajectoryEntryItem, TrajectoryPayload } from "../client/types.js"
import type { ResolvedTheme } from "../theme/themes.js"

export interface TrajectoryModalProps {
  open: boolean
  theme: ResolvedTheme
  entries: TrajectoryEntryItem[]
  stats?: TrajectoryPayload["stats"]
  onRefresh?: () => Promise<TrajectoryPayload | null>
  onClose: () => void
}

export type TrajectoryLaneFilter = "all" | "user" | "context" | "thinking" | "assistant" | "tool"

export function kindBadge(
  kind: string,
): { label: string; colorKey: "info" | "success" | "accent" | "warning" | "error" | "primary" } {
  switch (kind) {
    case "user":
      return { label: "USER", colorKey: "primary" }
    case "context":
      return { label: "CTX ", colorKey: "success" }
    case "thinking":
      return { label: "THNK", colorKey: "info" }
    case "assistant":
      return { label: "MODL", colorKey: "accent" }
    case "tool":
      return { label: "TOOL", colorKey: "warning" }
    default:
      return { label: "SYS ", colorKey: "error" }
  }
}

export function filterTrajectoryEntries(
  entries: TrajectoryEntryItem[],
  lane: TrajectoryLaneFilter,
): TrajectoryEntryItem[] {
  if (lane === "all") return entries
  return entries.filter((e) => e.kind === lane)
}

export function TrajectoryModal(props: TrajectoryModalProps) {
  const dims = useTerminalDimensions()
  const [selectedIdx, setSelectedIdx] = createSignal(0)
  const [laneFilter, setLaneFilter] = createSignal<TrajectoryLaneFilter>("all")
  const [loading, setLoading] = createSignal(false)

  const hMargin = () => (dims().width < 84 ? 2 : 4)
  const vMarginTop = () => (dims().height < 24 ? 1 : 2)
  const vMarginBottom = () => (dims().height < 24 ? 1 : 3)
  const summaryMaxLen = () => Math.max(24, dims().width - hMargin() * 2 - 26)

  const filteredEntries = () => filterTrajectoryEntries(props.entries, laneFilter())

  createEffect(() => {
    if (!props.open) return
    untrack(() => {
      setLaneFilter("all")
      const len = props.entries.length
      setSelectedIdx(Math.max(0, len - 1))
      if (props.onRefresh) {
        setLoading(true)
        void props.onRefresh().finally(() => setLoading(false))
      }
    })
  })

  useKeyboard((key: KeyEvent) => {
    if (!props.open) return
    if (key.name === "escape" || (key.ctrl && key.name === "y")) {
      props.onClose()
      return
    }
    const laneKeyMap: Record<string, TrajectoryLaneFilter> = {
      "0": "all",
      "1": "user",
      "2": "context",
      "3": "thinking",
      "4": "assistant",
      "5": "tool",
    }
    if (key.name && laneKeyMap[key.name]) {
      const nextLane = laneKeyMap[key.name]
      setLaneFilter(nextLane)
      const nextLen = filterTrajectoryEntries(props.entries, nextLane).length
      setSelectedIdx(Math.max(0, nextLen - 1))
      return
    }
    if (key.name === "r" && props.onRefresh) {
      setLoading(true)
      void props.onRefresh().finally(() => setLoading(false))
      return
    }
    const len = filteredEntries().length
    if (len === 0) return
    if (key.name === "up" || key.name === "k") {
      setSelectedIdx((i) => Math.max(0, i - 1))
    } else if (key.name === "down" || key.name === "j") {
      setSelectedIdx((i) => Math.min(len - 1, i + 1))
    }
  })

  const selected = () => filteredEntries()[selectedIdx()] ?? null
  const visibleSlice = () => {
    const all = filteredEntries()
    const idx = selectedIdx()
    const windowSize = Math.max(4, Math.min(10, dims().height - 16))
    const start = Math.max(0, Math.min(idx - Math.floor(windowSize / 2), all.length - windowSize))
    return all.slice(start, start + windowSize).map((item, offset) => ({
      item,
      index: start + offset,
    }))
  }

  return (
    <Show when={props.open}>
      <box
        position="absolute"
        top={vMarginTop()}
        left={hMargin()}
        right={hMargin()}
        bottom={vMarginBottom()}
        border={true}
        borderStyle="rounded"
        borderColor={props.theme.primary}
        backgroundColor={props.theme.backgroundPanel}
        flexDirection="column"
        padding={1}
        zIndex={50}
      >
        {/* Header */}
        <box flexDirection="row" justifyContent="space-between" marginBottom={1}>
          <box flexDirection="row" gap={1}>
            <text fg={props.theme.primary}>
              <b>5-Lane Trajectory & Context-Delta Inspector</b>
            </text>
            <text fg={props.theme.textMuted}>
              ({filteredEntries().length}/{props.entries.length} entities{loading() ? " · refreshing..." : ""})
            </text>
          </box>
          <text fg={props.theme.textDim}>0-5 lane · ↑/↓ select · r refresh · Esc</text>
        </box>

        {/* 5-Lane Quick Filter Strip */}
        <box flexDirection="row" gap={1} marginBottom={1}>
          {(
            [
              ["0", "all", "All"],
              ["1", "user", "User"],
              ["2", "context", "Ctx"],
              ["3", "thinking", "Think"],
              ["4", "assistant", "Reply"],
              ["5", "tool", "Tool"],
            ] as const
          ).map(([keyChar, lane, label]) => (
            <text
              fg={laneFilter() === lane ? props.theme.background : props.theme.textMuted}
              bg={laneFilter() === lane ? props.theme.primary : undefined}
            >
              <b> {keyChar}:{label} </b>
            </text>
          ))}
        </box>

        {/* Telemetry Summary Bar */}
        <Show when={props.stats}>
          {(st) => (
            <box flexDirection="row" gap={2} marginBottom={1}>
              <box flexDirection="row" gap={1}>
                <text fg={props.theme.textMuted}>Turns:</text>
                <text fg={props.theme.text}>
                  <b>{st().turns}</b>
                </text>
              </box>
              <box flexDirection="row" gap={1}>
                <text fg={props.theme.textMuted}>Tokens:</text>
                <text fg={props.theme.text}>
                  <b>{st().totalTokens}</b>
                </text>
              </box>
              <box flexDirection="row" gap={1}>
                <text fg={props.theme.textMuted}>Speed:</text>
                <text fg={props.theme.text}>
                  <b>{st().tokensPerSec} tok/s</b>
                </text>
              </box>
              <box flexDirection="row" gap={1}>
                <text fg={props.theme.textMuted}>Cache:</text>
                <text fg={props.theme.success}>
                  <b>{st().cacheHitPercent}%</b>
                </text>
              </box>
              <box flexDirection="row" gap={1}>
                <text fg={props.theme.textMuted}>Tools:</text>
                <text fg={props.theme.warning}>
                  <b>{st().toolCalls}</b>
                </text>
              </box>
            </box>
          )}
        </Show>

        {/* Entity List */}
        <box flexDirection="column" flexGrow={1}>
          <Show
            when={filteredEntries().length > 0}
            fallback={
              <text fg={props.theme.textDim}>
                {props.entries.length === 0
                  ? "No trajectory entries yet. Send a prompt to inspect Time-context, Mode-delta, Thinking, Reply, and tool calls."
                  : `No entries in lane [${laneFilter()}]. Press 0 to show all lanes.`}
              </text>
            }
          >
            <For each={visibleSlice()}>
              {({ item, index }) => {
                const badge = kindBadge(item.kind)
                const isSel = () => index === selectedIdx()
                const color = () => props.theme[badge.colorKey]
                return (
                  <box
                    flexDirection="row"
                    gap={1}
                    backgroundColor={isSel() ? props.theme.backgroundElement : undefined}
                    paddingLeft={1}
                    paddingRight={1}
                  >
                    <text fg={color()}>
                      <b>[{badge.label}]</b>
                    </text>
                    <text fg={props.theme.textDim}>T{item.turnNumber}</text>
                    <text fg={isSel() ? props.theme.text : props.theme.textMuted}>
                      {(item.summary || item.source || "").slice(0, summaryMaxLen())}
                    </text>
                    <Show when={item.durationMs > 0}>
                      <text fg={props.theme.textDim}>({item.durationMs}ms)</text>
                    </Show>
                  </box>
                )
              }}
            </For>
          </Show>
        </box>

        {/* Selected Entry Preview */}
        <Show when={selected()}>
          {(entry) => (
            <box
              marginTop={1}
              border={true}
              borderColor={props.theme.borderSubtle}
              paddingLeft={1}
              paddingRight={1}
              flexDirection="column"
              height={6}
            >
              <box flexDirection="row" gap={1}>
                <text fg={props.theme.primary}>
                  <b>{entry().source}</b>
                </text>
                <text fg={props.theme.textDim}>
                  · role={entry().role} · status={entry().status} · {entry().durationMs}ms
                </text>
              </box>
              <text fg={props.theme.textMuted}>
                {(entry().preview || entry().summary || "").slice(0, 320)}
              </text>
            </box>
          )}
        </Show>
      </box>
    </Show>
  )
}

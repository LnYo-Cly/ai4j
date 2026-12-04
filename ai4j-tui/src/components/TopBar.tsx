import { useTerminalDimensions } from "@opentui/solid"
import { Show } from "solid-js"
import type { AgentMode } from "../client/types.js"
import type { ResolvedTheme } from "../theme/themes.js"

export interface TopBarProps {
  theme: ResolvedTheme
  mode: AgentMode
  planMode?: boolean
  kbBadge?: string | null
  runningJobsCount?: number
  reconnectingLabel?: string | null
  sessionTitle: string
  contextPercent: number
  contextTokensLabel: string
  sidebarOpen: boolean
}

function buildHairlineBar(percent: number, width = 10): string {
  const clamped = Math.max(0, Math.min(100, percent))
  const filled = Math.max(clamped > 0 ? 1 : 0, Math.round((clamped / 100) * width))
  return "━".repeat(filled) + "─".repeat(Math.max(0, width - filled))
}

function clipTitle(title: string, maxLen: number): string {
  if (title.length <= maxLen) return title
  return `${title.slice(0, Math.max(1, maxLen - 1))}…`
}

export function TopBar(props: TopBarProps) {
  const dims = useTerminalDimensions()
  const effectiveWidth = () => dims().width - (props.sidebarOpen ? 34 : 0)
  const isCompact = () => effectiveWidth() < 96
  const barWidth = () => (isCompact() ? 6 : 10)
  const displayTitle = () =>
    clipTitle(props.sessionTitle, isCompact() ? (props.kbBadge ? 8 : 14) : props.kbBadge ? 20 : 36)
  const displayKbBadge = () => {
    const raw = props.kbBadge
    if (!raw) return null
    if (!isCompact() || raw.length <= 21) return raw
    const match = /^\[KB:\s+(.+?)\s+(\(\d+\))\]$/.exec(raw)
    if (!match) return clipTitle(raw, 21)
    return `[KB: ${clipTitle(match[1], 10)} ${match[2]}]`
  }
  const modeColor = () =>
    props.mode === "harness"
      ? props.theme.success
      : props.mode === "ptc"
        ? props.theme.info
        : props.mode === "minimal"
          ? props.theme.warning
          : props.mode === "creator"
            ? props.theme.success
            : props.theme.primary
  const modeLabel = () => {
    switch (props.mode) {
      case "harness":
        return " HARNESS "
      case "ptc":
        return " PTC "
      case "minimal":
        return " MINIMAL "
      case "creator":
        return " CREATOR "
      default:
        return " STANDARD "
    }
  }

  const contextColor = () =>
    props.contextPercent >= 90
      ? props.theme.error
      : props.contextPercent >= 70
        ? props.theme.warning
        : props.theme.primary

  return (
    <box
      flexDirection="row"
      justifyContent="space-between"
      alignItems="center"
      flexShrink={0}
      height={1}
      width="100%"
      backgroundColor={props.theme.backgroundPanel}
      paddingLeft={isCompact() ? 1 : 2}
      paddingRight={isCompact() ? 1 : 2}
    >
      <box flexDirection="row" gap={1} alignItems="center" flexShrink={1}>
        <text fg={props.theme.primary} flexShrink={0}>
          <b>ai4j studio</b>
        </text>
        <text fg={props.theme.textDim} flexShrink={0}>/</text>
        <text fg={props.theme.text}>{displayTitle()}</text>
        <text fg={props.theme.background} bg={modeColor()} flexShrink={0}>
          <b>{modeLabel()}</b>
        </text>
        <Show when={props.planMode}>
          <text fg={props.theme.background} bg={props.theme.accent} flexShrink={0}>
            <b> PLAN </b>
          </text>
        </Show>
        <Show when={displayKbBadge()}>
          {(badge) => (
            <text fg={props.theme.info} bg={props.theme.backgroundElement} flexShrink={0}>
              {badge()}
            </text>
          )}
        </Show>
        <Show when={(props.runningJobsCount ?? 0) > 0}>
          <text fg={props.theme.warning} flexShrink={0}>
            ⚙ {props.runningJobsCount} job{(props.runningJobsCount ?? 0) > 1 ? "s" : ""}
          </text>
        </Show>
        <Show when={props.reconnectingLabel}>
          <text fg={props.theme.background} bg={props.theme.warning} flexShrink={0}>
            <b> ↻ {props.reconnectingLabel} </b>
          </text>
        </Show>
      </box>

      <box flexDirection="row" gap={isCompact() ? 1 : 2} alignItems="center" flexShrink={0}>
        <box flexDirection="row" gap={1} flexShrink={0}>
          <text fg={contextColor()} flexShrink={0}>{buildHairlineBar(props.contextPercent, barWidth())}</text>
          <text
            fg={props.contextPercent >= 90 ? props.theme.error : props.contextPercent >= 70 ? props.theme.warning : props.theme.textMuted}
            flexShrink={0}
          >
            {props.contextPercent}% · {props.contextTokensLabel}
          </text>
        </box>
        <text fg={props.theme.textDim} flexShrink={0}>
          {props.sidebarOpen ? "sidebar:on" : "sidebar:off"}
        </text>
      </box>
    </box>
  )
}

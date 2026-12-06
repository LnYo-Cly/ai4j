import { For, Show, type JSX } from "solid-js"
import type { ContextBreakdown, TeamBoardSnapshot } from "../client/types.js"
import type { ModifiedFile, TodoItem } from "../data/demoSession.js"
import { clipTodoText, computeTodoSummary, formatMiniProgressBar } from "../lib/todoHelpers.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { Spinner } from "./Spinner.js"

export interface SidebarProps {
  theme: ResolvedTheme
  model: string
  provider: string
  transportLabel: string
  mcpActiveCount: number
  contextTokens: number
  contextLimit: number
  contextBreakdown?: ContextBreakdown | null
  autoCompactEnabled?: boolean
  autoCompactThresholdPercent?: number
  todos: TodoItem[]
  teamBoard?: TeamBoardSnapshot | null
  files: ModifiedFile[]
  diffView: "unified" | "split"
  activeGoalTitle?: string | null
  runningJobsCount?: number
  totalJobsCount?: number
  webSearchSummary?: string | null
  kbMountedCount?: number
  kbTotalCount?: number
  kbRetrievalMode?: string
  customSlot?: JSX.Element
}

export function formatContextTokensCompact(tokens: number): string {
  if (!Number.isFinite(tokens) || tokens <= 0) return "0"
  if (tokens >= 1_000_000) {
    const m = tokens / 1_000_000
    return Number.isInteger(m) ? `${m}M` : `${m.toFixed(1).replace(/\.0$/, "")}M`
  }
  if (tokens >= 10_000) {
    return `${Math.round(tokens / 1_000)}K`
  }
  if (tokens >= 1_000) {
    return `${(tokens / 1_000).toFixed(1).replace(/\.0$/, "")}K`
  }
  return String(Math.round(tokens))
}

function formatUsedContextTokens(tokens: number): string {
  const safe = Math.max(0, tokens)
  if (safe >= 1_000_000) {
    return `${(safe / 1_000_000).toFixed(1)}M`
  }
  return `${(safe / 1_000).toFixed(1)}K`
}

export function buildContextBreakdownHints(
  breakdown: ContextBreakdown | null | undefined,
  contextTokens: number,
  contextLimit: number,
  autoCompactEnabled?: boolean,
  autoCompactThresholdPercent?: number,
): string[] {
  if (!breakdown) return []
  const hints: string[] = []
  const effectiveLimit = Math.max(1024, contextLimit || breakdown.contextLimit || 128000)
  const effectiveUsed = Math.max(0, breakdown.usedTokens ?? contextTokens)
  const compactEnabled = breakdown.autoCompactEnabled ?? autoCompactEnabled

  let untilAutoCompact: number | null = null
  if (compactEnabled !== false) {
    if (typeof breakdown.tokensUntilAutoCompact === "number") {
      untilAutoCompact = Math.max(0, breakdown.tokensUntilAutoCompact)
    } else if (typeof breakdown.autoCompactThresholdTokens === "number" && breakdown.autoCompactThresholdTokens > 0) {
      untilAutoCompact = Math.max(0, breakdown.autoCompactThresholdTokens - effectiveUsed)
    } else {
      const pct = breakdown.autoCompactThresholdPercent ?? autoCompactThresholdPercent
      if (typeof pct === "number" && pct > 0) {
        const threshold = Math.round(effectiveLimit * (pct / 100))
        untilAutoCompact = Math.max(0, threshold - effectiveUsed)
      } else {
        const buffer = breakdown.autocompactBufferTokens ?? breakdown.autoCompactBufferTokens
        if (typeof buffer === "number" && buffer > 0) {
          untilAutoCompact = Math.max(0, effectiveLimit - buffer - effectiveUsed)
        }
      }
    }
  }

  if (untilAutoCompact !== null) {
    hints.push(`${formatContextTokensCompact(untilAutoCompact)} until auto-compact`)
  }

  const mcpSaved = breakdown.mcpDeferredSavedTokens ?? 0
  if (mcpSaved > 0) {
    hints.push(`${formatContextTokensCompact(mcpSaved)} MCP deferred saved`)
  }

  if (hints.length === 0) {
    const parts: string[] = []
    if ((breakdown.systemPromptTokens ?? 0) > 0) {
      parts.push(`sys ${formatContextTokensCompact(breakdown.systemPromptTokens!)}`)
    }
    if ((breakdown.toolDefTokens ?? 0) > 0) {
      parts.push(`tool ${formatContextTokensCompact(breakdown.toolDefTokens!)}`)
    }
    const conv = breakdown.conversationTokens ?? breakdown.historyTokens ?? 0
    if (conv > 0) {
      parts.push(`msg ${formatContextTokensCompact(conv)}`)
    }
    if (parts.length > 0) {
      hints.push(parts.join(" · "))
    }
  }

  return hints
}

function progressBar(ratio: number, width = 18): string {
  const filled = Math.max(ratio > 0 ? 1 : 0, Math.min(width, Math.round(ratio * width)))
  return "━".repeat(filled) + "─".repeat(Math.max(0, width - filled))
}

export function Sidebar(props: SidebarProps) {
  const effectiveLimit = () =>
    Math.max(1024, props.contextLimit || props.contextBreakdown?.contextLimit || 128000)
  const ratio = () => Math.min(1, props.contextTokens / Math.max(1, effectiveLimit()))
  const percent = () => Math.round(ratio() * 100)
  const contextBarColor = () =>
    percent() >= 90 ? props.theme.error : percent() >= 70 ? props.theme.warning : props.theme.primary
  const breakdownHints = () =>
    buildContextBreakdownHints(
      props.contextBreakdown,
      props.contextTokens,
      effectiveLimit(),
      props.autoCompactEnabled,
      props.autoCompactThresholdPercent,
    )

  return (
    <box
      flexDirection="column"
      flexShrink={0}
      width={34}
      height="100%"
      backgroundColor={props.theme.backgroundPanel}
      border={["left"]}
      borderColor={props.theme.borderSubtle}
      paddingLeft={2}
      paddingRight={2}
      paddingTop={1}
      paddingBottom={1}
      gap={1}
    >
      {/* Context Section */}
      <box flexDirection="column" gap={0}>
        <text fg={props.theme.textMuted}>
          <b>CONTEXT</b>
        </text>
        <box flexDirection="row" gap={1}>
          <text fg={props.theme.text}>{formatUsedContextTokens(props.contextTokens)}</text>
          <text fg={props.theme.textDim}>
            / {formatContextTokensCompact(effectiveLimit())} tokens ({percent()}%)
          </text>
        </box>
        <text fg={contextBarColor()}>{progressBar(ratio())}</text>
        <Show when={percent() >= 90}>
          <text fg={props.theme.error}>run /compact</text>
        </Show>
        <Show when={percent() >= 70 && percent() < 90}>
          <text fg={props.theme.warning}>consider /compact</text>
        </Show>
        <For each={breakdownHints()}>
          {(hint) => <text fg={props.theme.textDim}>{hint}</text>}
        </For>
        <box flexDirection="row" gap={1}>
          <text fg={props.theme.textDim}>{props.provider} ·</text>
          <text fg={props.theme.textMuted}>{props.model}</text>
        </box>
      </box>

      {/* Tasks / Todo Section */}
      <Show when={props.todos.length > 0}>
        {(() => {
          const summary = () => computeTodoSummary(props.todos)
          const visible = () => props.todos.slice(0, 6)
          const overflow = () => Math.max(0, props.todos.length - 6)
          return (
            <box flexDirection="column" gap={0} paddingTop={1}>
              <box flexDirection="row" justifyContent="space-between" width="100%">
                <box flexDirection="row" gap={1}>
                  <text fg={props.theme.textMuted}>
                    <b>TASKS</b>
                  </text>
                  <text fg={summary().allDone ? props.theme.success : props.theme.textDim}>
                    {summary().done}/{summary().total}
                  </text>
                </box>
                <text fg={summary().allDone ? props.theme.success : props.theme.primary}>
                  {formatMiniProgressBar(summary().ratio, 6)}
                </text>
              </box>
              <For each={visible()}>
                {(todo) => {
                  const labelText = () =>
                    clipTodoText(todo.status === "active" && todo.activeForm ? todo.activeForm : todo.label, 27)
                  const labelColor = () =>
                    todo.status === "done"
                      ? props.theme.textDim
                      : todo.status === "active"
                        ? props.theme.text
                        : props.theme.textMuted
                  return (
                    <box flexDirection="row" gap={1} width="100%">
                      <Show
                        when={todo.status === "active"}
                        fallback={
                          <text fg={todo.status === "done" ? props.theme.success : props.theme.textDim}>
                            {todo.status === "done" ? "✓" : "○"}
                          </text>
                        }
                      >
                        <Spinner fg={props.theme.primary} />
                      </Show>
                      <text fg={labelColor()}>
                        {todo.status === "active" ? <b>{labelText()}</b> : labelText()}
                      </text>
                    </box>
                  )
                }}
              </For>
              <Show when={overflow() > 0}>
                <text fg={props.theme.textDim}>  +{overflow()} more</text>
              </Show>
            </box>
          )
        })()}
      </Show>

      {/* Shared Agent Team Task Board (when enabled or tasks exist) */}
      <Show when={props.teamBoard && (props.teamBoard.enabled || props.teamBoard.tasks.length > 0)}>
        <box flexDirection="column" flexShrink={0} gap={0} paddingTop={1}>
          <box flexDirection="row" justifyContent="space-between" width="100%" height={1} flexShrink={0}>
            <text fg={props.theme.textMuted}>
              <b>TEAM BOARD</b>
            </text>
            <text fg={props.theme.textDim}>
              {props.teamBoard!.counts.completed}/{props.teamBoard!.counts.total}
            </text>
          </box>
          <Show
            when={props.teamBoard!.tasks.length > 0}
            fallback={<text fg={props.theme.textDim}>Ready (team_task_*)</text>}
          >
            <For each={props.teamBoard!.tasks.slice(0, 5)}>
              {(task) => (
                <box flexDirection="row" gap={1} width="100%">
                  <text
                    fg={
                      task.status === "completed"
                        ? props.theme.success
                        : task.status === "in_progress"
                          ? props.theme.primary
                          : task.ready === false
                            ? props.theme.warning
                            : props.theme.textDim
                    }
                  >
                    {task.status === "completed"
                      ? "✓"
                      : task.status === "in_progress"
                        ? "▸"
                        : task.ready === false
                          ? "⊘"
                          : "○"}
                  </text>
                  <text fg={task.status === "completed" ? props.theme.textDim : props.theme.textMuted}>
                    {clipTodoText(task.owner ? `${task.subject} @${task.owner}` : task.subject, 27)}
                  </text>
                </box>
              )}
            </For>
            <Show when={props.teamBoard!.tasks.length > 5}>
              <text fg={props.theme.textDim}>  +{props.teamBoard!.tasks.length - 5} more</text>
            </Show>
          </Show>
        </box>
      </Show>

      {/* Modified Files Section */}
      <box flexDirection="column" gap={0} paddingTop={1}>
        <text fg={props.theme.textMuted}>
          <b>MODIFIED FILES</b>
        </text>
        <Show
          when={props.files.length > 0}
          fallback={<text fg={props.theme.textDim}>No changes yet</text>}
        >
          <For each={props.files}>
            {(file) => (
              <box flexDirection="row" justifyContent="space-between" width="100%">
                <text fg={props.theme.textMuted}>{file.path}</text>
                <box flexDirection="row" gap={1}>
                  <text fg={props.theme.success}>+{file.added}</text>
                  <text fg={props.theme.error}>-{file.removed}</text>
                </box>
              </box>
            )}
          </For>
        </Show>
      </box>

      {/* Runtime / Extensions Section */}
      <box flexDirection="column" gap={0} paddingTop={1}>
        <text fg={props.theme.textMuted}>
          <b>AI4J RUNTIME</b>
        </text>
        <box flexDirection="row" gap={1}>
          <text fg={props.theme.success}>●</text>
          <text fg={props.theme.textMuted}>{props.transportLabel}</text>
        </box>
        <box flexDirection="row" gap={1}>
          <text fg={props.mcpActiveCount > 0 ? props.theme.success : props.theme.textDim}>●</text>
          <text fg={props.theme.textDim}>MCP</text>
          <text fg={props.theme.textMuted}>{props.mcpActiveCount} active</text>
        </box>
        <box flexDirection="row" gap={1}>
          <text fg={props.theme.accent}>●</text>
          <text fg={props.theme.textDim}>Theme</text>
          <text fg={props.theme.textMuted}>{props.theme.label}</text>
        </box>
        <box flexDirection="row" gap={1}>
          <text fg={props.theme.accent}>●</text>
          <text fg={props.theme.textDim}>Diff</text>
          <text fg={props.theme.textMuted}>{props.diffView}</text>
        </box>
        <Show when={(props.totalJobsCount ?? 0) > 0}>
          <box flexDirection="row" gap={1}>
            <text fg={(props.runningJobsCount ?? 0) > 0 ? props.theme.warning : props.theme.textDim}>●</text>
            <text fg={props.theme.textDim}>Jobs</text>
            <text fg={props.theme.textMuted}>
              {props.runningJobsCount ?? 0} running / {props.totalJobsCount ?? 0}
            </text>
          </box>
        </Show>
        <Show when={props.kbTotalCount !== undefined || (props.kbMountedCount ?? 0) > 0}>
          <box flexDirection="row" gap={1}>
            <text fg={(props.kbMountedCount ?? 0) > 0 ? props.theme.info : props.theme.textDim}>●</text>
            <text fg={props.theme.textDim}>KB</text>
            <text fg={props.theme.textMuted}>
              {(props.kbMountedCount ?? 0) > 0
                ? `${props.kbMountedCount}/${props.kbTotalCount ?? props.kbMountedCount} mounted · /kb`
                : `${props.kbTotalCount ?? 0} datasets · /kb · #ds`}
            </text>
          </box>
        </Show>
        <Show when={props.webSearchSummary}>
          <box flexDirection="row" gap={1}>
            <text fg={props.theme.info}>●</text>
            <text fg={props.theme.textDim}>Web</text>
            <text fg={props.theme.textMuted}>{props.webSearchSummary}</text>
          </box>
        </Show>
        <Show when={props.activeGoalTitle}>
          <box flexDirection="column" paddingTop={1}>
            <text fg={props.theme.textMuted}>
              <b>ACTIVE GOAL</b>
            </text>
            <text fg={props.theme.text}>{props.activeGoalTitle}</text>
          </box>
        </Show>
      </box>

      {/* OpenCode/Pi Style Plugin Slot */}
      <Show when={props.customSlot}>
        <box
          flexDirection="column"
          marginTop={1}
          paddingLeft={1}
          paddingRight={1}
          paddingTop={1}
          paddingBottom={1}
          backgroundColor={props.theme.backgroundElement}
          border={["left"]}
          borderColor={props.theme.accent}
        >
          {props.customSlot}
        </box>
      </Show>
    </box>
  )
}

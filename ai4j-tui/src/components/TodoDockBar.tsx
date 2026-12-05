import { For, Show } from "solid-js"
import type { TeamBoardSnapshot } from "../client/types.js"
import type { TodoItem } from "../data/demoSession.js"
import { clipTodoText, computeTodoSummary, formatMiniProgressBar } from "../lib/todoHelpers.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { Spinner } from "./Spinner.js"

export interface TodoDockBarProps {
  theme: ResolvedTheme
  todos: TodoItem[]
  teamBoard?: TeamBoardSnapshot | null
  sidebarOpen: boolean
  expanded: boolean
}

const MAX_DOCK_ROWS = 6

/**
 * Claude-Code / Codex style bottom-docked compact task strip & Alt+T expandable drawer.
 * Automatically surfaces above Composer whenever the right sidebar is hidden (narrow terminals
 * or toggled off) or when explicitly expanded via Alt+T.
 */
export function TodoDockBar(props: TodoDockBarProps) {
  const hasTodos = () => props.todos.length > 0
  const teamTasks = () => props.teamBoard?.tasks ?? []
  const hasTeamTasks = () => Boolean(props.teamBoard && (props.teamBoard.enabled || teamTasks().length > 0))
  const shouldRender = () => (!props.sidebarOpen || props.expanded) && (hasTodos() || teamTasks().length > 0)
  const summary = () => computeTodoSummary(props.todos)
  const visibleTodos = () => props.todos.slice(0, MAX_DOCK_ROWS)
  const hiddenTodosCount = () => Math.max(0, props.todos.length - MAX_DOCK_ROWS)

  return (
    <Show when={shouldRender()}>
      <box
        flexDirection="column"
        width="100%"
        paddingLeft={3}
        paddingRight={3}
        paddingBottom={0}
      >
        <box
          flexDirection="column"
          width="100%"
          backgroundColor={props.theme.backgroundPanel}
          border={["top", "left", "right"]}
          borderColor={summary().allDone ? props.theme.success : props.theme.borderSubtle}
          paddingLeft={2}
          paddingRight={2}
          paddingTop={0}
          paddingBottom={0}
          gap={0}
        >
          {/* Compact 1-line summary header (always visible when dock is shown) */}
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <box flexDirection="row" gap={1}>
              <Show
                when={hasTodos()}
                fallback={
                  <>
                    <text fg={props.theme.accent}>●</text>
                    <text fg={props.theme.text}>
                      <b>TEAM BOARD</b>
                    </text>
                    <text fg={props.theme.textMuted}>
                      {props.teamBoard?.counts.inProgress ?? 0} active · {props.teamBoard?.counts.pending ?? 0} pending
                    </text>
                  </>
                }
              >
                <Show
                  when={summary().active > 0}
                  fallback={
                    <text fg={summary().allDone ? props.theme.success : props.theme.textMuted}>
                      {summary().allDone ? "✓" : "○"}
                    </text>
                  }
                >
                  <Spinner fg={props.theme.primary} />
                </Show>
                <text fg={summary().allDone ? props.theme.success : props.theme.text}>
                  <b>
                    {summary().done}/{summary().total}
                  </b>
                </text>
                <text fg={summary().allDone ? props.theme.textDim : props.theme.text}>
                  {clipTodoText(summary().focusText, 48)}
                </text>
              </Show>
            </box>

            <box flexDirection="row" gap={1}>
              <Show when={hasTodos()}>
                <text fg={summary().allDone ? props.theme.success : props.theme.primary}>
                  {formatMiniProgressBar(summary().ratio, 6)}
                </text>
              </Show>
              <text fg={props.theme.textDim}>
                {props.expanded ? "[Alt+T 收起]" : "[Alt+T 展开]"}
              </text>
            </box>
          </box>

          {/* Expanded checklist drawer */}
          <Show when={props.expanded}>
            <box flexDirection="column" gap={0} paddingTop={0} paddingBottom={0}>
              <For each={visibleTodos()}>
                {(todo) => {
                  const text = () => (todo.status === "active" && todo.activeForm ? todo.activeForm : todo.label)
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
                      <text fg={todo.status === "done" ? props.theme.textDim : todo.status === "active" ? props.theme.text : props.theme.textMuted}>
                        {todo.status === "active" ? <b>{clipTodoText(text(), 68)}</b> : clipTodoText(text(), 68)}
                      </text>
                    </box>
                  )
                }}
              </For>
              <Show when={hiddenTodosCount() > 0}>
                <text fg={props.theme.textDim}>  +{hiddenTodosCount()} more tasks</text>
              </Show>

              <Show when={hasTeamTasks() && teamTasks().length > 0}>
                <box flexDirection="column" gap={0} paddingTop={1}>
                  <text fg={props.theme.textMuted}>
                    <b>TEAM BOARD</b> ({props.teamBoard!.counts.completed}/{props.teamBoard!.counts.total})
                  </text>
                  <For each={teamTasks().slice(0, 4)}>
                    {(t) => (
                      <box flexDirection="row" gap={1} width="100%">
                        <text fg={t.status === "completed" ? props.theme.success : t.status === "in_progress" ? props.theme.primary : props.theme.textDim}>
                          {t.status === "completed" ? "✓" : t.status === "in_progress" ? "▸" : t.ready === false ? "⊘" : "○"}
                        </text>
                        <text fg={t.status === "completed" ? props.theme.textDim : props.theme.textMuted}>
                          {clipTodoText(t.subject, 52)}
                        </text>
                        <Show when={t.owner}>
                          <text fg={props.theme.accent}>@{t.owner}</text>
                        </Show>
                      </box>
                    )}
                  </For>
                </box>
              </Show>
            </box>
          </Show>
        </box>
      </box>
    </Show>
  )
}

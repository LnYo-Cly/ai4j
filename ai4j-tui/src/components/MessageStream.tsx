import type { SyntaxStyle } from "@opentui/core"
import { useTerminalDimensions } from "@opentui/solid"
import { For, Show } from "solid-js"
import type { A2uiSurfaceState } from "../client/a2uiTypes.js"
import type { ChatTurn, ToolCallItem } from "../data/demoSession.js"
import type { A2uiFocusState } from "../lib/a2uiFocusState.js"
import { clipTodoText, computeTodoSummary, isTodoToolVerb, parseTodoToolItems } from "../lib/todoHelpers.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { BrandMark } from "./BrandMark.js"
import { Spinner } from "./Spinner.js"
import { TuiA2uiSurface } from "./TuiA2uiSurface.js"

export interface RecentSessionSummary {
  id: string
  title: string
}

export interface MessageStreamProps {
  theme: ResolvedTheme
  syntaxStyle: SyntaxStyle
  turns: ChatTurn[]
  diffView: "unified" | "split"
  toolsExpanded: boolean
  workspaceName: string
  providerSummary: string
  configured: boolean
  recentSessions?: RecentSessionSummary[]
  sidebarOpen?: boolean
  a2uiSurfacesById?: Record<string, A2uiSurfaceState>
  a2uiUnplacedForTurn?: (turnId: string, placedIds: Set<string>) => A2uiSurfaceState[]
  a2uiFocusState?: A2uiFocusState | null
}

const WELCOME_QUICK_COMMANDS: Array<{ key: string; label: string }> = [
  { key: "/connect", label: "Configure provider" },
  { key: "/rewind", label: "Rewind last edits" },
  { key: "/fork", label: "Fork session" },
  { key: "/skills", label: "Discover skills" },
  { key: "Ctrl+P", label: "Command Palette" },
]

function truncateLabel(text: string, maxLen = 28): string {
  const clean = text.replace(/\s+/g, " ").trim()
  if (clean.length <= maxLen) return clean
  return `${clean.slice(0, Math.max(1, maxLen - 1))}…`
}

function clipForDisplay(text: string, maxLines = 18): string {
  const lines = text.replace(/\r/g, "").split("\n")
  if (lines.length <= maxLines) return text
  return `${lines.slice(0, maxLines).join("\n")}\n... (+${lines.length - maxLines} more lines)`
}

function ToolCallBlock(props: {
  tool: ToolCallItem
  theme: ResolvedTheme
  syntaxStyle: SyntaxStyle
  diffView: "unified" | "split"
  expanded: boolean
}) {
  const iconColor = () =>
    props.tool.status === "running"
      ? props.theme.primary
      : props.tool.status === "awaiting_approval"
        ? props.theme.warning
        : props.tool.status === "error"
          ? props.theme.error
          : props.theme.success
  const surfaceBg = () =>
    props.tool.status === "error"
      ? props.theme.toolErrorBg
      : props.tool.status === "success"
        ? props.theme.toolSuccessBg
        : props.theme.backgroundPanel
  const hasDetails = () => Boolean(props.tool.arguments || props.tool.rawOutput)
  const todoItems = () =>
    isTodoToolVerb(props.tool.verb) ? parseTodoToolItems(props.tool.arguments, props.tool.rawOutput) : null

  return (
    <Show
      when={!isTodoToolVerb(props.tool.verb)}
      fallback={(() => {
        const items = () => todoItems() ?? []
        const summary = () => computeTodoSummary(items())
        const headline = () =>
          items().length > 0
            ? summary().allDone
              ? `${summary().total}/${summary().total} 已完成`
              : `${summary().done}/${summary().total} · ${clipTodoText(summary().focusText, 52)}`
            : props.tool.target || props.tool.summary || "任务清单"
        return (
          <box flexDirection="column" width="100%" paddingLeft={1} gap={0}>
            <box flexDirection="row" justifyContent="space-between" width="100%">
              <box flexDirection="row" gap={1}>
                <Show
                  when={props.tool.status === "running"}
                  fallback={
                    <text fg={summary().allDone ? props.theme.success : iconColor()}>
                      {summary().allDone ? "✓" : "●"}
                    </text>
                  }
                >
                  <Spinner fg={props.theme.primary} />
                </Show>
                <text fg={props.theme.textMuted}>
                  <b>Todo</b>
                </text>
                <text fg={props.theme.textDim}>·</text>
                <text fg={props.theme.textMuted}>{headline()}</text>
              </box>
              <Show when={items().length > 0}>
                <text fg={props.theme.textDim}>
                  {props.expanded ? "[ctrl+o collapse]" : "[ctrl+o checklist]"}
                </text>
              </Show>
            </box>
            <Show when={props.expanded && items().length > 0}>
              <box flexDirection="column" paddingLeft={2} gap={0}>
                <For each={items()}>
                  {(it, idx) => (
                    <box flexDirection="row" gap={1}>
                      <text fg={props.theme.textDim}>{idx() === 0 ? "⎿" : " "}</text>
                      <text fg={it.status === "done" ? props.theme.success : it.status === "active" ? props.theme.primary : props.theme.textDim}>
                        {it.status === "done" ? "✓" : it.status === "active" ? "▸" : "☐"}
                      </text>
                      <text fg={it.status === "done" ? props.theme.textDim : it.status === "active" ? props.theme.text : props.theme.textMuted}>
                        {it.status === "active" && it.activeForm ? it.activeForm : it.label}
                      </text>
                    </box>
                  )}
                </For>
              </box>
            </Show>
          </box>
        )
      })()}
    >
    <box
      flexDirection="column"
      width="100%"
      backgroundColor={surfaceBg()}
      border={["left"]}
      borderColor={iconColor()}
      paddingLeft={2}
      paddingRight={2}
      paddingTop={0}
      paddingBottom={0}
      gap={0}
    >
      <box flexDirection="row" justifyContent="space-between" width="100%">
        <box flexDirection="row" gap={1}>
          <Show
            when={props.tool.status === "running"}
            fallback={
              <text fg={iconColor()}>
                {props.tool.status === "error"
                  ? "✗"
                  : props.tool.status === "awaiting_approval"
                    ? "⏸"
                    : "●"}
              </text>
            }
          >
            <Spinner fg={props.theme.primary} />
          </Show>
          <text fg={props.theme.text}>
            <b>{props.tool.verb}</b>
          </text>
          <text fg={props.theme.textMuted}>{props.tool.target}</text>
        </box>
        <box flexDirection="row" gap={2}>
          <Show when={hasDetails()}>
            <text fg={props.theme.textDim}>
              {props.expanded ? "[ctrl+o collapse]" : "[ctrl+o details]"}
            </text>
          </Show>
          <text fg={props.tool.status === "awaiting_approval" ? props.theme.warning : props.theme.textDim}>
            {props.tool.status === "running"
              ? "running"
              : props.tool.status === "awaiting_approval"
                ? "awaiting approval"
                : `${props.tool.durationMs}ms`}
          </text>
        </box>
      </box>

      <Show when={props.tool.summary}>
        <box flexDirection="row" gap={1} paddingLeft={2}>
          <text fg={props.theme.textDim}>⎿</text>
          <text fg={props.theme.textMuted}>{props.tool.summary}</text>
        </box>
      </Show>

      {/* Expandable raw tool arguments & output (toggle with Ctrl+O) */}
      <Show when={props.expanded && hasDetails()}>
        <box
          flexDirection="column"
          width="100%"
          marginTop={1}
          marginBottom={1}
          paddingLeft={2}
          paddingRight={1}
          backgroundColor={props.theme.backgroundPanel}
          border={["left"]}
          borderColor={props.theme.borderSubtle}
          gap={0}
        >
          <Show when={props.tool.arguments}>
            {(args) => (
              <box flexDirection="column" gap={0}>
                <text fg={props.theme.textDim}>
                  <b>args:</b>
                </text>
                <text fg={props.theme.textMuted}>{clipForDisplay(args(), 8)}</text>
              </box>
            )}
          </Show>
          <Show when={props.tool.rawOutput}>
            {(out) => (
              <box flexDirection="column" gap={0} marginTop={props.tool.arguments ? 1 : 0}>
                <text fg={props.theme.textDim}>
                  <b>output:</b>
                </text>
                <text fg={props.theme.text}>{clipForDisplay(out(), 20)}</text>
              </box>
            )}
          </Show>
        </box>
      </Show>

      <Show when={props.tool.diff}>
        {(diff) => (
          <box flexDirection="column" width="100%" marginTop={1} marginBottom={1}>
            <diff
              diff={diff().patch}
              view={props.diffView}
              filetype={diff().filetype}
              syntaxStyle={props.syntaxStyle}
              showLineNumbers={true}
              wrapMode="word"
              fg={props.theme.text}
              addedBg={props.theme.diffAddedBg}
              removedBg={props.theme.diffRemovedBg}
              contextBg={props.theme.diffContextBg}
              addedSignColor={props.theme.diffAddedSign}
              removedSignColor={props.theme.diffRemovedSign}
              lineNumberFg={props.theme.textDim}
              width="100%"
            />
          </box>
        )}
      </Show>
    </box>
    </Show>
  )
}

export function MessageStream(props: MessageStreamProps) {
  const dims = useTerminalDimensions()
  const showRightColumn = () => dims().width - (props.sidebarOpen ? 34 : 0) >= 76

  return (
    <scrollbox
      flexGrow={1}
      flexShrink={1}
      width="100%"
      stickyScroll={true}
      stickyStart="bottom"
      backgroundColor={props.theme.background}
    >
      <box
        flexDirection="column"
        width="100%"
        paddingLeft={3}
        paddingRight={3}
        paddingTop={1}
        paddingBottom={2}
        gap={1}
      >
        {/* Two-column Welcome Box on empty session; compact 1-row AI4J Studio bar once turns exist */}
        <Show
          when={props.turns.length === 0}
          fallback={
            <box flexDirection="row" gap={2} alignItems="center" marginBottom={1}>
              <BrandMark theme={props.theme} compact={true} />
              <text fg={props.theme.textDim}>AI4J Studio · {props.workspaceName} ·</text>
              <text fg={props.theme.textMuted}>{props.theme.label}</text>
            </box>
          }
        >
          <box
            flexDirection="row"
            width="100%"
            backgroundColor={props.theme.backgroundPanel}
            border={true}
            borderStyle="rounded"
            borderColor={props.configured ? props.theme.border : props.theme.warning}
            paddingLeft={2}
            paddingRight={2}
            paddingTop={1}
            paddingBottom={1}
            gap={2}
          >
            {/* Left column: dual-tone Braille BrandMark + AI4J ascii_font + AI4J Studio workspace & provider */}
            <box flexDirection="column" flexGrow={1} flexShrink={1} gap={1}>
              <BrandMark theme={props.theme} />
              <box flexDirection="column" gap={0}>
                <ascii_font text="AI4J" font="tiny" color={props.theme.primary} />
                <text fg={props.theme.text}>
                  <b>AI4J Studio · {props.workspaceName}</b>
                </text>
                <text fg={props.configured ? props.theme.textMuted : props.theme.warning}>
                  {props.configured
                    ? `● ${props.providerSummary}`
                    : "! Provider not configured · run /connect or Ctrl+K"}
                </text>
                <Show when={!showRightColumn()}>
                  <text fg={props.theme.textDim}>
                    /connect · /rewind · /fork · /skills · Ctrl+P
                  </text>
                </Show>
              </box>
            </box>

            {/* Right column: Recent Sessions & Quick Commands (shown when terminal width is sufficient) */}
            <Show when={showRightColumn()}>
              <box
                flexDirection="column"
                width={36}
                flexShrink={0}
                border={["left"]}
                borderColor={props.theme.borderSubtle}
                paddingLeft={2}
                gap={1}
              >
                <box flexDirection="column" gap={0}>
                  <text fg={props.theme.primary}>
                    <b>Recent Sessions</b>
                  </text>
                  <Show
                    when={(props.recentSessions?.length ?? 0) > 0}
                    fallback={<text fg={props.theme.textDim}>  No recent sessions yet</text>}
                  >
                    <For each={(props.recentSessions ?? []).slice(0, 4)}>
                      {(sess) => (
                        <box flexDirection="row" gap={1}>
                          <text fg={props.theme.textDim}>•</text>
                          <text fg={props.theme.textMuted}>
                            {truncateLabel(sess.title || sess.id, 30)}
                          </text>
                        </box>
                      )}
                    </For>
                  </Show>
                </box>

                <box flexDirection="column" gap={0}>
                  <text fg={props.theme.accent}>
                    <b>Quick Commands</b>
                  </text>
                  <For each={WELCOME_QUICK_COMMANDS}>
                    {(cmd) => (
                      <box flexDirection="row" gap={1}>
                        <text fg={props.theme.primary}>
                          <b>{cmd.key.padEnd(9)}</b>
                        </text>
                        <text fg={props.theme.textDim}>{cmd.label}</text>
                      </box>
                    )}
                  </For>
                </box>
              </box>
            </Show>
          </box>
        </Show>

        <For each={props.turns}>
          {(turn) => (
            <Show
              when={turn.role === "user"}
              fallback={
                <box flexDirection="column" width="100%" gap={1} marginBottom={1}>
                  {/* Optional thinking block (compact preview by default, full when Ctrl+O expanded) */}
                  <Show when={turn.thinking}>
                    {(thinking) => {
                      const displayThinking = () => {
                        const raw = thinking().trim()
                        if (props.toolsExpanded || raw.length <= 220) return raw
                        return `${raw.slice(0, 217)}... [ctrl+o expand]`
                      }
                      return (
                        <box
                          flexDirection="column"
                          border={["left"]}
                          borderColor={props.theme.borderSubtle}
                          paddingLeft={2}
                        >
                          <text fg={props.theme.textDim}>
                            <i>Thinking · {displayThinking()}</i>
                          </text>
                        </box>
                      )
                    }}
                  </Show>

                  {/* Tool execution blocks */}
                  <Show when={turn.tools && turn.tools.length > 0}>
                    <box flexDirection="column" width="100%" gap={1}>
                      <For each={turn.tools}>
                        {(tool) => (
                          <ToolCallBlock
                            tool={tool}
                            theme={props.theme}
                            syntaxStyle={props.syntaxStyle}
                            diffView={props.diffView}
                            expanded={props.toolsExpanded}
                          />
                        )}
                      </For>
                    </box>
                  </Show>

                  {/* Native streaming Markdown answer + inline chronological A2UI surfaces */}
                  <Show
                    when={turn.segments && turn.segments.length > 0}
                    fallback={
                      <Show when={turn.text.length > 0}>
                        <box flexDirection="column" width="100%" paddingLeft={1}>
                          <markdown
                            content={turn.text}
                            syntaxStyle={props.syntaxStyle}
                            conceal={true}
                            streaming={Boolean(turn.streaming)}
                            fg={props.theme.text}
                            width="100%"
                          />
                        </box>
                      </Show>
                    }
                  >
                    <For each={turn.segments}>
                      {(seg) => (
                        <Show
                          when={seg.kind === "a2ui"}
                          fallback={
                            <Show when={seg.kind === "text" && seg.text.length > 0}>
                              <box flexDirection="column" width="100%" paddingLeft={1}>
                                <markdown
                                  content={seg.kind === "text" ? seg.text : ""}
                                  syntaxStyle={props.syntaxStyle}
                                  conceal={true}
                                  streaming={Boolean(turn.streaming)}
                                  fg={props.theme.text}
                                  width="100%"
                                />
                              </box>
                            </Show>
                          }
                        >
                          <Show when={seg.kind === "a2ui" ? props.a2uiSurfacesById?.[seg.surfaceId] : undefined}>
                            {(surf) => <TuiA2uiSurface theme={props.theme} surface={surf()} expanded={props.toolsExpanded} diffView={props.diffView} syntaxStyle={props.syntaxStyle} focusState={props.a2uiFocusState} />}
                          </Show>
                        </Show>
                      )}
                    </For>
                  </Show>

                  {/* Hydrated fallback A2UI surfaces not anchored in live segments */}
                  {(() => {
                    const unplaced = () => {
                      if (!props.a2uiUnplacedForTurn) return []
                      const placed = new Set<string>()
                      for (const seg of turn.segments ?? []) {
                        if (seg.kind === "a2ui") placed.add(seg.surfaceId)
                      }
                      return props.a2uiUnplacedForTurn(turn.id, placed)
                    }
                    return (
                      <Show when={unplaced().length > 0}>
                        <For each={unplaced()}>
                          {(surf) => <TuiA2uiSurface theme={props.theme} surface={surf} expanded={props.toolsExpanded} diffView={props.diffView} syntaxStyle={props.syntaxStyle} focusState={props.a2uiFocusState} />}
                        </For>
                      </Show>
                    )
                  })()}

                  {/* Concise [S1] knowledge citation sources */}
                  <Show when={turn.citations && turn.citations.length > 0}>
                    <box
                      flexDirection="column"
                      width="100%"
                      backgroundColor={props.theme.backgroundPanel}
                      border={["left"]}
                      borderColor={props.theme.info}
                      paddingLeft={2}
                      paddingRight={2}
                      gap={0}
                    >
                      <text fg={props.theme.info}>
                        <b>Sources</b>
                      </text>
                      <For each={turn.citations!.slice(0, 6)}>
                        {(cite) => {
                          const doc = cite.sourceName || cite.documentId || cite.datasetName || "source"
                          const sec = cite.sectionTitle?.trim() ? `#${cite.sectionTitle.trim()}` : ""
                          const page = cite.pageNumber != null ? ` (p.${cite.pageNumber})` : ""
                          const score =
                            typeof cite.score === "number" ? ` · ${cite.score.toFixed(2)}` : ""
                          return (
                            <box flexDirection="row" gap={1} width="100%">
                              <text fg={props.theme.info} flexShrink={0}>
                                <b>[{cite.citationId}]</b>
                              </text>
                              <text fg={props.theme.textMuted}>
                                {truncateLabel(`${doc}${sec}${page}`, 64)}
                              </text>
                              <Show when={cite.datasetName || score}>
                                <text fg={props.theme.textDim}>
                                  {cite.datasetName ? `(${cite.datasetName}${score})` : score}
                                </text>
                              </Show>
                            </box>
                          )
                        }}
                      </For>
                    </box>
                  </Show>

                  {/* Error card if this turn failed */}
                  <Show when={turn.error}>
                    {(err) => (
                      <box
                        flexDirection="column"
                        width="100%"
                        backgroundColor={props.theme.toolErrorBg}
                        border={["left"]}
                        borderColor={props.theme.error}
                        paddingLeft={2}
                        paddingRight={2}
                        paddingTop={1}
                        paddingBottom={1}
                        gap={0}
                      >
                        <text fg={props.theme.error}>
                          <b>✗ Request Failed · {props.providerSummary}</b>
                        </text>
                        <text fg={props.theme.text}>{err()}</text>
                        <text fg={props.theme.textDim}>
                          按 Ctrl+K（或输入 /connect）检查模型提供商、Base URL 与 API Key 配置
                        </text>
                      </box>
                    )}
                  </Show>

                  {/* Subtle response telemetry */}
                  <Show when={turn.meta}>
                    {(meta) => (
                      <text fg={props.theme.textDim}>
                        {" "}
                        {turn.timestamp} · {meta()}
                      </text>
                    )}
                  </Show>
                </box>
              }
            >
              {/* OpenCode-style borderless elevated user prompt card */}
              <box
                flexDirection="column"
                width="100%"
                backgroundColor={props.theme.backgroundElement}
                border={["left"]}
                borderColor={props.theme.primary}
                paddingLeft={2}
                paddingRight={2}
                paddingTop={1}
                paddingBottom={1}
                gap={0}
              >
                <text fg={props.theme.text}>{turn.text}</text>
              </box>
            </Show>
          )}
        </For>
      </box>
    </scrollbox>
  )
}

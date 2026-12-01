import type { KeyEvent } from "@opentui/core"
import { useKeyboard } from "@opentui/solid"
import { For, Show, createEffect, createSignal } from "solid-js"
import type { ResolvedTheme } from "../theme/themes.js"

export interface InlineQuestionDockProps {
  theme: ResolvedTheme
  questionId: string
  question: string
  options: string[]
  allowFreeform: boolean
  onAnswer: (answer: string) => void
}

/**
 * Claude Code / OpenCode-style inline bottom-docked clarification question prompt
 * for the host-mediated `ask_user` tool. Supports arrow-key option selection and
 * optional freeform text answers without obscuring the transcript above.
 */
export function InlineQuestionDock(props: InlineQuestionDockProps) {
  const [selectedIdx, setSelectedIdx] = createSignal(0)
  const [customMode, setCustomMode] = createSignal(false)
  const [customText, setCustomText] = createSignal("")

  const hasOptions = () => props.options.length > 0
  const totalChoices = () =>
    props.options.length + (props.allowFreeform ? 1 : 0)

  createEffect(() => {
    void props.questionId
    setSelectedIdx(0)
    setCustomText("")
    setCustomMode(!hasOptions())
  })

  useKeyboard((key: KeyEvent) => {
    if (customMode()) {
      if (key.name === "escape" && hasOptions()) {
        key.preventDefault()
        setCustomMode(false)
        return
      }
      if (key.name === "return") {
        key.preventDefault()
        const trimmed = customText().trim()
        if (trimmed) {
          props.onAnswer(trimmed)
        }
      }
      return
    }
    const count = totalChoices()
    if (key.name === "up" && count > 0) {
      key.preventDefault()
      setSelectedIdx((i) => (i - 1 + count) % count)
      return
    }
    if (key.name === "down" && count > 0) {
      key.preventDefault()
      setSelectedIdx((i) => (i + 1) % count)
      return
    }
    if (key.name === "return" && count > 0) {
      key.preventDefault()
      const idx = selectedIdx()
      if (idx < props.options.length) {
        props.onAnswer(props.options[idx])
      } else if (props.allowFreeform) {
        setCustomMode(true)
      }
      return
    }
    if (key.name === "escape") {
      key.preventDefault()
      props.onAnswer("")
    }
  })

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
            <b>? Agent Question</b>
          </text>
          <text fg={props.theme.textDim}>
            {customMode() ? "enter send · esc back" : "↑/↓ choose · enter confirm"}
          </text>
        </box>

        <text fg={props.theme.text}>{props.question}</text>

        <Show
          when={!customMode()}
          fallback={
            <box
              flexDirection="row"
              width="100%"
              backgroundColor={props.theme.backgroundPanel}
              border={["left"]}
              borderColor={props.theme.primary}
              paddingLeft={1}
              paddingRight={1}
            >
              <input
                value={customText()}
                focused={true}
                placeholder="Type your answer and press Enter..."
                backgroundColor={props.theme.backgroundPanel}
                focusedBackgroundColor={props.theme.backgroundPanel}
                textColor={props.theme.text}
                focusedTextColor={props.theme.text}
                placeholderColor={props.theme.textDim}
                width="100%"
                onInput={(v: string) => setCustomText(v)}
              />
            </box>
          }
        >
          <box flexDirection="column" gap={0} width="100%">
            <For each={props.options}>
              {(opt, idx) => {
                const sel = () => selectedIdx() === idx()
                return (
                  <box
                    flexDirection="row"
                    gap={1}
                    width="100%"
                    backgroundColor={
                      sel() ? props.theme.backgroundPanel : props.theme.backgroundElement
                    }
                    paddingLeft={1}
                    paddingRight={1}
                  >
                    <text fg={sel() ? props.theme.accent : props.theme.textDim}>
                      {sel() ? "❯" : " "}
                    </text>
                    <text fg={sel() ? props.theme.text : props.theme.textMuted}>
                      {idx() + 1}. {opt}
                    </text>
                  </box>
                )
              }}
            </For>
            <Show when={props.allowFreeform}>
              <box
                flexDirection="row"
                gap={1}
                width="100%"
                backgroundColor={
                  selectedIdx() === props.options.length
                    ? props.theme.backgroundPanel
                    : props.theme.backgroundElement
                }
                paddingLeft={1}
                paddingRight={1}
              >
                <text fg={selectedIdx() === props.options.length ? props.theme.accent : props.theme.textDim}>
                  {selectedIdx() === props.options.length ? "❯" : " "}
                </text>
                <text fg={selectedIdx() === props.options.length ? props.theme.text : props.theme.textDim}>
                  Other (type custom answer...)
                </text>
              </box>
            </Show>
          </box>
        </Show>
      </box>
    </box>
  )
}

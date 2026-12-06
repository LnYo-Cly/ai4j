import { Show } from "solid-js"
import { clipDisplayWidth } from "../lib/displayWidth.js"
import type { WikiModalState } from "../lib/kbV3State.js"
import type { ResolvedTheme } from "../theme/themes.js"

function renderProgressBar(percent: number, width = 16): string {
  const clamped = Math.max(0, Math.min(100, Math.round(percent)))
  const filled = Math.round((clamped / 100) * width)
  return `${"█".repeat(filled)}${"░".repeat(Math.max(0, width - filled))} ${clamped}%`
}

export interface KnowledgeWikiBannersProps {
  theme: ResolvedTheme
  state: WikiModalState
  isNarrow: boolean
  innerWidth: number
}

export function KnowledgeWikiBanners(props: KnowledgeWikiBannersProps) {
  return (
    <>
      <Show when={props.state.phase === "confirm_compile" && props.state.estimate}>
        {(est) => (
          <box
            flexDirection="column"
            width="100%"
            backgroundColor={props.theme.backgroundPanel}
            border={["left"]}
            borderColor={props.theme.warning}
            paddingLeft={1}
            paddingRight={1}
            flexShrink={0}
          >
            <text fg={props.theme.warning}>
              <b>
                {clipDisplayWidth(
                  `Compile Estimate (${est().incremental ? "Incremental" : "Full Rebuild"}) · ${est().docsToProcess}/${est().totalDocs} docs (${est().docsSkipped} skipped)`,
                  Math.max(24, props.innerWidth - 3),
                )}
              </b>
            </text>
            <text fg={props.theme.text}>
              {clipDisplayWidth(
                `Calls: ~${est().estimatedLlmCalls} LLM · Tokens: ~${est().estimatedInputTokens} in / ~${est().estimatedOutputTokens} out · Model: ${est().compilerModel || "active chat model"}${est().llmAvailable ? "" : " (LLM unavailable)"}`,
                Math.max(24, props.innerWidth - 3),
              )}
            </text>
            <text fg={props.theme.textDim}>
              {clipDisplayWidth(
                "Press y / Enter to compile · f toggle full/incremental · n / Esc back",
                Math.max(24, props.innerWidth - 3),
              )}
            </text>
          </box>
        )}
      </Show>

      <Show when={props.state.phase === "compiling" && props.state.progress}>
        {(prog) => (
          <box
            flexDirection="column"
            width="100%"
            backgroundColor={props.theme.backgroundPanel}
            border={["left"]}
            borderColor={props.theme.info}
            paddingLeft={1}
            paddingRight={1}
            flexShrink={0}
          >
            <text fg={props.theme.info}>
              <b>
                {clipDisplayWidth(
                  `[${prog().phase}] ${renderProgressBar(prog().progressPercent, props.isNarrow ? 12 : 18)} (${prog().processedDocs}/${prog().totalDocs} docs · ${prog().preservedHumanPages} human preserved)`,
                  Math.max(24, props.innerWidth - 3),
                )}
              </b>
            </text>
            <text fg={props.theme.textMuted}>
              {clipDisplayWidth(
                prog().message || prog().currentDocName || "Synthesizing Wiki pages...",
                Math.max(24, props.innerWidth - 3),
              )}
            </text>
          </box>
        )}
      </Show>
    </>
  )
}

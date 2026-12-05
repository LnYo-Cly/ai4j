import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal } from "solid-js"
import type { DistillCandidateView } from "../lib/kbV2Client.js"
import type { DistillModalState } from "../lib/kbV2State.js"
import type { ResolvedTheme } from "../theme/themes.js"

export interface KnowledgeDistillModalProps {
  open: boolean
  theme: ResolvedTheme
  state: DistillModalState | null
  onSelectIdx: (idx: number) => void
  onToggleCandidate: (idx: number) => void
  onToggleMergeToWiki?: () => void
  onEditCandidate: (idx: number, patch: { title?: string; canonicalAnswer?: string }) => void
  onCommit: () => void | Promise<void>
  onClose: () => void
}

function clip(text: string, maxLen: number): string {
  const clean = text.replace(/\s+/g, " ").trim()
  if (clean.length <= maxLen) return clean
  return `${clean.slice(0, Math.max(1, maxLen - 1))}…`
}

export function formatConflictBadge(cand: DistillCandidateView): {
  label: string
  level: "error" | "warning" | "success"
} {
  if (cand.conflictStatus === "CONFLICT") {
    const layer = (cand.matchedKnowledgeLayer ?? "").trim().toUpperCase()
    return {
      label: layer ? `CONFLICT (${layer})` : "CONFLICT",
      level: "error",
    }
  }
  if (cand.conflictStatus === "DUPLICATE") {
    return { label: "DUPLICATE", level: "warning" }
  }
  return { label: "NEW", level: "success" }
}

export function KnowledgeDistillModal(props: KnowledgeDistillModalProps) {
  const dims = useTerminalDimensions()
  const isNarrow = () => dims().width < 98
  const [editField, setEditField] = createSignal<null | "title" | "answer">(null)
  const [draftTitle, setDraftTitle] = createSignal("")
  const [draftAnswer, setDraftAnswer] = createSignal("")

  const currentCandidate = createMemo<DistillCandidateView | null>(() => {
    const st = props.state
    if (!st || st.candidates.length === 0) return null
    return st.candidates[st.selectedIdx] ?? st.candidates[0] ?? null
  })

  const selectedCount = createMemo(() => {
    const list = props.state?.candidates ?? []
    return list.filter((c) => c.selected !== false).length
  })

  createEffect(() => {
    if (!props.open) {
      setEditField(null)
    }
  })

  const beginEdit = () => {
    const cand = currentCandidate()
    if (!cand) return
    setDraftTitle(cand.title || "")
    setDraftAnswer(cand.canonicalAnswer || "")
    setEditField("title")
  }

  const commitEdit = () => {
    const st = props.state
    if (!st) return
    props.onEditCandidate(st.selectedIdx, {
      title: draftTitle().trim() || currentCandidate()?.title || "Untitled Note",
      canonicalAnswer: draftAnswer().trim() || currentCandidate()?.canonicalAnswer || "",
    })
    setEditField(null)
  }

  useKeyboard((key: KeyEvent) => {
    if (!props.open || !props.state) return
    if (props.state.committing) return

    if (editField() !== null) {
      if (key.name === "escape") {
        key.preventDefault()
        setEditField(null)
        return
      }
      if (key.name === "tab") {
        key.preventDefault()
        setEditField((f) => (f === "title" ? "answer" : "title"))
        return
      }
      return
    }

    if (key.name === "escape" || key.name === "q") {
      key.preventDefault()
      props.onClose()
      return
    }

    const total = props.state.candidates.length
    if ((key.name === "down" || key.name === "j") && total > 0) {
      key.preventDefault()
      props.onSelectIdx(Math.min(total - 1, props.state.selectedIdx + 1))
      return
    }
    if ((key.name === "up" || key.name === "k") && total > 0) {
      key.preventDefault()
      props.onSelectIdx(Math.max(0, props.state.selectedIdx - 1))
      return
    }
    if ((key.name === "space" || key.sequence === " ") && total > 0) {
      key.preventDefault()
      props.onToggleCandidate(props.state.selectedIdx)
      return
    }
    if (key.name === "w" && props.onToggleMergeToWiki) {
      key.preventDefault()
      props.onToggleMergeToWiki()
      return
    }
    if (key.name === "e" && total > 0) {
      key.preventDefault()
      beginEdit()
      return
    }
    if (key.name === "return" || key.name === "enter") {
      key.preventDefault()
      void props.onCommit()
    }
  })

  const leftWidth = () => Math.max(30, Math.min(46, Math.floor((dims().width - 10) * 0.44)))
  const detailClip = () =>
    isNarrow() ? Math.max(40, dims().width - 14) : Math.max(32, dims().width - leftWidth() - 18)

  const badgeColor = (level: "error" | "warning" | "success") =>
    level === "error"
      ? props.theme.error
      : level === "warning"
        ? props.theme.warning
        : props.theme.success

  return (
    <Show when={props.open && props.state}>
      {(st) => (
        <box
          position="absolute"
          top={2}
          left={isNarrow() ? 1 : 3}
          right={isNarrow() ? 1 : 3}
          bottom={2}
          border={true}
          borderStyle="rounded"
          borderColor={props.theme.accent}
          backgroundColor={props.theme.backgroundOverlay}
          flexDirection="column"
          padding={1}
          gap={1}
          zIndex={62}
        >
          {/* Header */}
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <box flexDirection="row" gap={1} flexShrink={1}>
              <text fg={props.theme.accent}>
                <b>Knowledge Distill Approval</b>
              </text>
              <text fg={props.theme.textMuted}>
                → {clip(st().dataset.name, 22)} ({selectedCount()}/{st().candidates.length} selected)
              </text>
              <text fg={st().mergeToWiki ? props.theme.success : props.theme.textDim}>
                {st().mergeToWiki ? "[✓ Merge to Wiki]" : "[ ] Merge to Wiki"}
              </text>
            </box>
            <text fg={props.theme.textDim}>
              {editField() ? "Tab switch · Enter save · Esc back" : "Esc discard"}
            </text>
          </box>

          {/* Body: responsive dual-pane or stacked */}
          <box
            flexDirection={isNarrow() ? "column" : "row"}
            flexGrow={1}
            flexShrink={1}
            width="100%"
            gap={1}
          >
            {/* Candidate list */}
            <box
              flexDirection="column"
              width={isNarrow() ? "100%" : leftWidth()}
              flexShrink={0}
              backgroundColor={props.theme.backgroundPanel}
              border={isNarrow() ? ["bottom"] : ["right"]}
              borderColor={props.theme.borderSubtle}
              paddingLeft={1}
              paddingRight={1}
              gap={0}
            >
              <text fg={props.theme.info}>
                <b>Candidates ({st().preview.analyzedTurnCount} exchange(s))</b>
              </text>
              <For each={st().candidates}>
                {(cand, idx) => {
                  const active = () => idx() === st().selectedIdx
                  const checked = () => cand.selected !== false
                  const badge = formatConflictBadge(cand)
                  const titleMax = isNarrow()
                    ? Math.max(24, dims().width - 18)
                    : Math.max(18, leftWidth() - 12)
                  return (
                    <box
                      flexDirection="column"
                      width="100%"
                      backgroundColor={active() ? props.theme.backgroundElement : props.theme.backgroundPanel}
                      paddingLeft={1}
                      paddingRight={1}
                    >
                      <box flexDirection="row" width="100%" gap={1}>
                        <text fg={active() ? props.theme.primary : props.theme.textDim} flexShrink={0}>
                          {active() ? "▶" : " "}
                        </text>
                        <text fg={checked() ? props.theme.success : props.theme.textDim} flexShrink={0}>
                          {checked() ? "[✓]" : "[ ]"}
                        </text>
                        <text fg={active() ? props.theme.text : props.theme.textMuted}>
                          {clip(cand.title || cand.question, titleMax)}
                        </text>
                      </box>
                      <box flexDirection="row" justifyContent="space-between" width="100%" paddingLeft={6}>
                        <text fg={badgeColor(badge.level)} flexShrink={0}>
                          <b>{badge.label}</b>
                        </text>
                        <text fg={props.theme.textDim} flexShrink={0}>
                          {cand.layer || "EXPERIENCE"}
                        </text>
                      </box>
                    </box>
                  )
                }}
              </For>
            </box>

            {/* Detail / Inline Edit Pane */}
            <box flexDirection="column" flexGrow={1} flexShrink={1} gap={1}>
              <Show when={currentCandidate()}>
                {(cand) => {
                  const badge = createMemo(() => formatConflictBadge(cand()))
                  return (
                    <Show
                      when={editField() === null}
                      fallback={
                        <box flexDirection="column" width="100%" gap={1}>
                          <text fg={props.theme.primary}>
                            <b>Edit Candidate Card (local draft only)</b>
                          </text>
                          <text fg={props.theme.textMuted}>Title:</text>
                          <box
                            backgroundColor={props.theme.backgroundElement}
                            border={["left"]}
                            borderColor={editField() === "title" ? props.theme.primary : props.theme.borderSubtle}
                            paddingLeft={1}
                            paddingRight={1}
                          >
                            <input
                              focused={props.open && editField() === "title"}
                              value={draftTitle()}
                              width="100%"
                              backgroundColor={props.theme.backgroundElement}
                              focusedBackgroundColor={props.theme.backgroundElement}
                              textColor={props.theme.text}
                              focusedTextColor={props.theme.text}
                              onInput={(v: string) => setDraftTitle(v)}
                              onSubmit={commitEdit}
                            />
                          </box>
                          <text fg={props.theme.textMuted}>Canonical Answer:</text>
                          <box
                            backgroundColor={props.theme.backgroundElement}
                            border={["left"]}
                            borderColor={editField() === "answer" ? props.theme.primary : props.theme.borderSubtle}
                            paddingLeft={1}
                            paddingRight={1}
                          >
                            <input
                              focused={props.open && editField() === "answer"}
                              value={draftAnswer()}
                              width="100%"
                              backgroundColor={props.theme.backgroundElement}
                              focusedBackgroundColor={props.theme.backgroundElement}
                              textColor={props.theme.text}
                              focusedTextColor={props.theme.text}
                              onInput={(v: string) => setDraftAnswer(v)}
                              onSubmit={commitEdit}
                            />
                          </box>
                        </box>
                      }
                    >
                      <box flexDirection="column" width="100%" gap={1}>
                        <box flexDirection="row" justifyContent="space-between" width="100%">
                          <text fg={props.theme.primary}>
                            <b>{clip(cand().title || "Untitled", detailClip() - 16)}</b>
                          </text>
                          <text fg={props.theme.textDim}>
                            {cand().layer || "EXPERIENCE"}
                            {cand().confidence != null ? ` · ${(cand().confidence! * 100).toFixed(0)}%` : ""}
                          </text>
                        </box>

                        {/* Conflict / Duplicate Warning Callout */}
                        <Show when={cand().conflictStatus !== "NONE"}>
                          <box
                            flexDirection="column"
                            width="100%"
                            backgroundColor={props.theme.toolErrorBg}
                            border={["left"]}
                            borderColor={badgeColor(badge().level)}
                            paddingLeft={1}
                            paddingRight={1}
                            gap={0}
                          >
                            <text fg={badgeColor(badge().level)}>
                              <b>
                                ⚠ {badge().label}
                                {cand().matchedDocumentTitle ? ` · ${cand().matchedDocumentTitle}` : ""}
                                {cand().conflictScore > 0 ? ` (${cand().conflictScore.toFixed(2)})` : ""}
                              </b>
                            </text>
                            <Show when={cand().conflictReason}>
                              <text fg={props.theme.text}>
                                {clip(cand().conflictReason!, detailClip())}
                              </text>
                            </Show>
                            <Show when={cand().matchedSnippet}>
                              <text fg={props.theme.textMuted}>
                                Matched: "{clip(cand().matchedSnippet!, detailClip() * 2)}"
                              </text>
                            </Show>
                          </box>
                        </Show>

                        {/* Question & Answer */}
                        <box
                          flexDirection="column"
                          width="100%"
                          backgroundColor={props.theme.backgroundPanel}
                          paddingLeft={1}
                          paddingRight={1}
                          gap={0}
                        >
                          <text fg={props.theme.info}>
                            <b>Q:</b> {clip(cand().question || "", detailClip() - 4)}
                          </text>
                          <text fg={props.theme.text}>
                            <b>A:</b> {clip(cand().canonicalAnswer || "", detailClip() * 2)}
                          </text>
                          <Show when={(cand().applicabilityEntities?.length ?? 0) > 0}>
                            <text fg={props.theme.textDim}>
                              Tags: {cand().applicabilityEntities.join(", ")}
                            </text>
                          </Show>
                        </box>
                      </box>
                    </Show>
                  )
                }}
              </Show>
            </box>
          </box>

          {/* Status line */}
          <Show when={st().statusMsg}>
            <text fg={st().statusError ? props.theme.error : props.theme.success} flexShrink={0}>
              {st().statusMsg}
            </text>
          </Show>

          {/* Footer keybindings */}
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <text fg={props.theme.textDim}>
              {editField()
                ? "Tab title/answer · Enter save draft · Esc cancel edit"
                : `j/k nav · Space toggle · w wiki-merge · e edit · Enter commit (${selectedCount()}) · Esc discard`}
            </text>
            <text fg={props.theme.textDim}>/kb distill</text>
          </box>
        </box>
      )}
    </Show>
  )
}

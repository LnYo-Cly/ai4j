import type { KeyEvent, PasteEvent, TextareaRenderable } from "@opentui/core"
import { useKeyboard, usePaste } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal } from "solid-js"
import type { KnowledgeDatasetView } from "../client/knowledgeClient.js"
import type { AgentMode, FileSearchItem } from "../client/types.js"
import type { KbProgressState } from "../lib/kbCommands.js"
import type { ResolvedTheme } from "../theme/themes.js"
import {
  KnowledgeMentionPopup,
  KnowledgeProgressBar,
  applyHashMentionSelection,
  extractActiveHashMention,
  filterDatasetsForHashMention,
} from "./KnowledgeMentionPopup.js"
import { Spinner } from "./Spinner.js"

export interface SlashCommandDef {
  command: string
  description: string
  shortcut?: string
  badge?: string
  insertVerbatim?: boolean
}

export const SLASH_COMMANDS: SlashCommandDef[] = [
  { command: "/model", description: "Switch active model, thinking level, and protocol", shortcut: "ctrl+l" },
  { command: "/plugins", description: "Plugin Hub: GitHub install, Marketplace & Cordis", shortcut: "ctrl+e" },
  { command: "/creator", description: "CREATOR mode: let AI write & hot-load TUI/GUI plugins live" },
  { command: "/connect", description: "Connect or configure a model provider (API key / Base URL)", shortcut: "ctrl+k" },
  { command: "/kb", description: "Knowledge Base modal & commands (/kb use|off|add|sync|search|wiki|models|automount|tune|distill|mcp|status)" },
  { command: "/kb wiki", description: "Browse/compile Knowledge Wiki & Obsidian mirror (/kb wiki [index|page|compile|mirror])", badge: "[kb]", insertVerbatim: true },
  { command: "/kb models", description: "Discover & apply Chat Provider or local Ollama embeddings (/kb models [apply <preset>])", badge: "[kb]", insertVerbatim: true },
  { command: "/kb automount", description: "Toggle workspace auto-mount on a dataset (/kb automount <dataset-ref> on|off)", badge: "[kb]", insertVerbatim: true },
  { command: "/kb tune", description: "AI Auto-Tune RAG pipeline (/kb tune [dataset] [--deep] [--judge] [--generate-qa])", badge: "[kb]", insertVerbatim: true },
  { command: "/kb distill", description: "Distill session Q&A cards with conflict review (/kb distill [--last N] [--dataset <id>])", badge: "[kb]", insertVerbatim: true },
  { command: "/kb mcp", description: "Show local read-only Knowledge MCP & copy config (/kb mcp [--copy claude|codex|cursor|http|stdio])", badge: "[kb]", insertVerbatim: true },
  { command: "/skills", description: "Browse discovered skills and insert /<skill> verbatim" },
  { command: "/mcp", description: "Inspect and toggle MCP Gateway servers" },
  { command: "/plan", description: "Toggle KV-cache-stable Plan overlay (/plan | /plan off)" },
  { command: "/harness", description: "Switch to HARNESS preset (STANDARD + HA governance)" },
  { command: "/jobs", description: "Show running & recent background shell jobs" },
  { command: "/settings", description: "Show active Web Search / Pruner / Harness settings" },
  { command: "/control", description: "Open Harness Owner Governance modal (Tasks / Reviews / Ledger)", shortcut: "ctrl+h" },
  { command: "/decisions-provider", description: "Manage Decisions providers (list|add|probe|default|enable|disable|delete)", badge: "[harness]" },
  { command: "/decisions-gate", description: "Configure proposal confidence gate & advisory decision points", badge: "[harness]" },
  { command: "/trajectory", description: "Open Trajectory & TTFT execution timeline" },
  { command: "/sessions", description: "Browse, resume, create, or delete workspace sessions", shortcut: "ctrl+s" },
  { command: "/rewind", description: "Rewind code/conversation checkpoint or fork", shortcut: "esc esc" },
  { command: "/redo", description: "Redo the last rewound file/conversation checkpoint" },
  { command: "/fork", description: "Fork session from a checkpoint (optional Git worktree)" },
  { command: "/branch", description: "Alias for /fork — branch session from a checkpoint" },
  { command: "/memory", description: "Show persistent memory summary & MEMORY.md line count" },
  { command: "/export", description: "Export session transcript to Markdown file & clipboard" },
  { command: "/undo", description: "Revert file edits from the last agent turn" },
  { command: "/copy", description: "Copy the latest assistant response to system clipboard" },
  { command: "/compact", description: "Compact conversation history to free context window" },
  { command: "/mode", description: "Cycle STANDARD / HARNESS / PTC / MINIMAL / CREATOR preset", shortcut: "tab" },
  { command: "/theme", description: "Cycle built-in themes (OpenCode / Claude / Catppuccin / Tokyo)", shortcut: "ctrl+t" },
  { command: "/sidebar", description: "Show or hide right context sidebar", shortcut: "ctrl+b" },
  { command: "/diff", description: "Switch native <diff> between unified and split view", shortcut: "ctrl+d" },
  { command: "/clear", description: "Clear current transcript and reset session context" },
  { command: "/commands", description: "Open searchable Command Palette", shortcut: "ctrl+p" },
  { command: "/shortcuts", description: "Show grouped keyboard shortcuts overlay", shortcut: "ctrl+/" },
  { command: "/stop-daemon", description: "Stop shared background Java JVM daemon" },
  { command: "/help", description: "Show keyboard shortcuts overlay" },
  { command: "/quit", description: "Exit AI4J Studio", shortcut: "ctrl+c" },
]

const DEMO_FILES: FileSearchItem[] = [
  { path: "ai4j-cli/src/main/java/io/github/lnyocly/ai4j/cli/Ai4jCli.java", size: 5400 },
  { path: "ai4j-cli/src/main/java/io/github/lnyocly/ai4j/cli/rpc/TuiBridgeService.java", size: 28400 },
  { path: "ai4j-cli/src/main/java/io/github/lnyocly/ai4j/cli/rpc/Ai4jHttpDaemonServer.java", size: 17200 },
  { path: "ai4j-tui/src/App.tsx", size: 19800 },
  { path: "ai4j-tui/src/components/Composer.tsx", size: 9200 },
  { path: "ai4j-tui/src/components/ModelPickerModal.tsx", size: 11400 },
  { path: "ai4j-tui/package.json", size: 420 },
]

function formatFileSize(bytes: number): string {
  if (bytes < 1024) return `${bytes}B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)}K`
  return `${(bytes / (1024 * 1024)).toFixed(1)}M`
}

function extractActiveAtMention(text: string): { query: string; startIdx: number } | null {
  const match = /(?:^|\s)@([^\s@]*)$/.exec(text)
  if (!match) return null
  const atOffset = match.index + (match[0].startsWith("@") ? 0 : 1)
  return { query: match[1] ?? "", startIdx: atOffset }
}

export interface ComposerProps {
  theme: ResolvedTheme
  mode: AgentMode
  planMode?: boolean
  model: string
  provider: string
  reasoningEffort?: string | null
  focused: boolean
  busy: boolean
  commands?: SlashCommandDef[]
  knowledgeDatasets?: KnowledgeDatasetView[]
  mountedKnowledgeIds?: string[]
  knowledgeProgress?: KbProgressState | null
  onSelectKnowledgeDataset?: (dataset: KnowledgeDatasetView) => void
  onSearchFiles?: (query: string) => Promise<FileSearchItem[]>
  onPopupOpenChange?: (open: boolean) => void
  onDraftChange?: (draft: string) => void
  onPasteFolded?: (label: string) => void
  onRegisterInsert?: (insertFn: (text: string) => void) => void
  onRegisterSetText?: (setTextFn: (text: string) => void) => void
  onSubmit: (value: string) => void
}

export function Composer(props: ComposerProps) {
  let editorRef: TextareaRenderable | undefined
  const pasteDecoder = new TextDecoder()

  const [draft, setDraft] = createSignal("")
  const [selectedIdx, setSelectedIdx] = createSignal(0)
  const [dismissedDraft, setDismissedDraft] = createSignal<string | null>(null)

  // @file autocomplete state
  const [fileResults, setFileResults] = createSignal<FileSearchItem[]>([])
  const [fileLoading, setFileLoading] = createSignal(false)
  let fileSearchTimer: ReturnType<typeof setTimeout> | null = null
  let fileSearchSeq = 0

  // Input history state
  const [history, setHistory] = createSignal<string[]>([])
  const [historyIdx, setHistoryIdx] = createSignal(-1) // -1 = editing new draft
  const [savedLiveDraft, setSavedLiveDraft] = createSignal("")

  // Large paste folding storage (placeholder token -> full pasted content)
  const pastedBlocks = new Map<string, string>()
  let pasteSeq = 0

  const accentColor = () =>
    props.planMode
      ? props.theme.accent
      : props.mode === "harness" || props.mode === "creator"
        ? props.theme.success
        : props.mode === "ptc"
          ? props.theme.info
          : props.mode === "minimal"
            ? props.theme.warning
            : props.theme.primary
  const modeLabel = () => {
    const base =
      props.mode === "harness"
        ? "Harness"
        : props.mode === "ptc"
          ? "PTC"
          : props.mode === "minimal"
            ? "Minimal"
            : props.mode === "creator"
              ? "Creator"
              : "Standard"
    return props.planMode ? `${base} · Plan` : base
  }
  const allCommands = () => props.commands ?? SLASH_COMMANDS

  const setEditorText = (text: string) => {
    setDraft(text)
    if (editorRef) {
      editorRef.setText(text)
      editorRef.gotoBufferEnd()
      queueMicrotask(() => editorRef?.gotoBufferEnd())
    }
  }

  const insertVerbatimToken = (text: string) => {
    const current = editorRef?.plainText ?? draft()
    let next: string
    if (!current || current.startsWith("/")) {
      next = text
    } else {
      const sep = current.endsWith(" ") || current.endsWith("\n") ? "" : " "
      next = `${current}${sep}${text}`
    }
    setDismissedDraft(null)
    setEditorText(next)
    setSelectedIdx(0)
  }

  const replaceDraftText = (text: string) => {
    setDismissedDraft(null)
    setEditorText(text)
    setSelectedIdx(0)
  }

  createEffect(() => {
    props.onRegisterInsert?.(insertVerbatimToken)
  })

  createEffect(() => {
    props.onRegisterSetText?.(replaceDraftText)
  })

  createEffect(() => {
    props.onDraftChange?.(draft())
  })

  const syncDraft = () => {
    const next = editorRef?.plainText ?? ""
    if (next !== draft()) {
      setDraft(next)
      setSelectedIdx(0)
      if (dismissedDraft() !== null && next !== dismissedDraft()) {
        setDismissedDraft(null)
      }
    }
  }

  // Slash command detection
  const isSlashQuery = createMemo(() => {
    const text = draft()
    if (!props.focused) return false
    if (!text.startsWith("/")) return false
    if (text.includes("\n") || text.includes(" ")) return false
    if (dismissedDraft() === text) return false
    return true
  })

  // @file mention detection (only when slash menu isn't active)
  const activeAtMention = createMemo(() => {
    if (!props.focused || isSlashQuery()) return null
    const text = draft()
    if (dismissedDraft() === text) return null
    return extractActiveAtMention(text)
  })

  // #knowledge mention detection (suppressed on `# ` space and when no datasets exist)
  const activeHashMention = createMemo(() => {
    if (!props.focused || isSlashQuery() || activeAtMention() !== null) return null
    if ((props.knowledgeDatasets?.length ?? 0) === 0) return null
    const text = draft()
    if (dismissedDraft() === text) return null
    return extractActiveHashMention(text)
  })

  const filteredKnowledge = createMemo(() => {
    const mention = activeHashMention()
    if (!mention) return []
    return filterDatasetsForHashMention(props.knowledgeDatasets ?? [], mention.query)
  })

  const filteredCommands = createMemo(() => {
    if (!isSlashQuery()) return []
    const query = draft().slice(1).toLowerCase()
    if (!query) return allCommands()
    const scored: Array<{ item: SlashCommandDef; score: number; idx: number }> = []
    allCommands().forEach((item, idx) => {
      const cmdName = item.command.slice(1).toLowerCase()
      const badge = (item.badge ?? "").toLowerCase()
      const desc = item.description.toLowerCase()
      let score = 0
      if (cmdName === query) score = 4
      else if (cmdName.startsWith(query)) score = 3
      else if (cmdName.includes(query)) score = 2
      else if (badge.includes(query) || desc.includes(query)) score = 1
      if (score > 0) scored.push({ item, score, idx })
    })
    scored.sort((a, b) => (b.score !== a.score ? b.score - a.score : a.idx - b.idx))
    return scored.map((entry) => entry.item)
  })

  const slashMenuOpen = createMemo(() => isSlashQuery())
  const fileMenuOpen = createMemo(() => activeAtMention() !== null)
  const hashMenuOpen = createMemo(() => activeHashMention() !== null)
  const anyPopupOpen = createMemo(() => slashMenuOpen() || fileMenuOpen() || hashMenuOpen())

  createEffect(() => {
    props.onPopupOpenChange?.(anyPopupOpen())
  })

  // Trigger live @file search whenever @<query> changes
  createEffect(() => {
    const mention = activeAtMention()
    if (fileSearchTimer) {
      clearTimeout(fileSearchTimer)
      fileSearchTimer = null
    }
    if (!mention) {
      setFileResults([])
      setFileLoading(false)
      return
    }
    const q = mention.query
    const seq = ++fileSearchSeq
    if (!props.onSearchFiles) {
      const lower = q.toLowerCase()
      setFileResults(
        DEMO_FILES.filter((f) => !lower || f.path.toLowerCase().includes(lower)).slice(0, 12),
      )
      setFileLoading(false)
      return
    }
    setFileLoading(true)
    fileSearchTimer = setTimeout(() => {
      void props
        .onSearchFiles!(q)
        .then((list) => {
          if (seq === fileSearchSeq) {
            setFileResults(list)
            setSelectedIdx(0)
            setFileLoading(false)
          }
        })
        .catch(() => {
          if (seq === fileSearchSeq) {
            setFileResults([])
            setFileLoading(false)
          }
        })
    }, 55)
  })

  createEffect(() => {
    const len = slashMenuOpen()
      ? filteredCommands().length
      : fileMenuOpen()
        ? fileResults().length
        : filteredKnowledge().length
    if (len > 0 && selectedIdx() >= len) {
      setSelectedIdx(0)
    }
  })

  const visibleCommands = createMemo(() => {
    const items = filteredCommands()
    const maxVisible = 7
    if (items.length <= maxVisible) return { items, offset: 0 }
    const idx = selectedIdx()
    const start = Math.max(0, Math.min(idx - Math.floor(maxVisible / 2), items.length - maxVisible))
    return { items: items.slice(start, start + maxVisible), offset: start }
  })

  const visibleFiles = createMemo(() => {
    const items = fileResults()
    const maxVisible = 7
    if (items.length <= maxVisible) return { items, offset: 0 }
    const idx = selectedIdx()
    const start = Math.max(0, Math.min(idx - Math.floor(maxVisible / 2), items.length - maxVisible))
    return { items: items.slice(start, start + maxVisible), offset: start }
  })

  const insertSelectedFile = (): boolean => {
    const mention = activeAtMention()
    const files = fileResults()
    if (!mention || files.length === 0) return false
    const chosen = files[selectedIdx()] ?? files[0]
    if (!chosen) return false
    setEditorText(`${draft().slice(0, mention.startIdx)}@${chosen.path} `)
    setSelectedIdx(0)
    setDismissedDraft(null)
    return true
  }

  const insertSelectedKnowledge = (): boolean => {
    const mention = activeHashMention()
    const items = filteredKnowledge()
    if (!mention || items.length === 0) return false
    const chosen = items[selectedIdx()] ?? items[0]
    if (!chosen) return false
    setEditorText(applyHashMentionSelection(draft(), mention, chosen))
    setSelectedIdx(0)
    setDismissedDraft(null)
    props.onSelectKnowledgeDataset?.(chosen)
    return true
  }

  // Fold large multi-line pastes into compact [Pasted #1 · N lines] badges
  usePaste((event: PasteEvent) => {
    if (!props.focused || !editorRef) return
    const text = pasteDecoder.decode(event.bytes).replace(/\r\n/g, "\n").replace(/\r/g, "\n")
    const lineCount = text.split("\n").length
    if (lineCount >= 6 || text.length >= 400) {
      event.preventDefault()
      pasteSeq += 1
      const token = `[Pasted #${pasteSeq} · ${lineCount} lines]`
      pastedBlocks.set(token, text)
      const current = editorRef.plainText
      const sep = current.length > 0 && !current.endsWith(" ") && !current.endsWith("\n") ? " " : ""
      setEditorText(`${current}${sep}${token} `)
      props.onPasteFolded?.(`Folded large paste (${lineCount} lines, ${text.length} chars)`)
    } else {
      queueMicrotask(syncDraft)
    }
  })

  useKeyboard((key: KeyEvent) => {
    if (!props.focused) return

    // 1. Active popup navigation (/command, @file, #knowledge)
    if (slashMenuOpen() || fileMenuOpen() || hashMenuOpen()) {
      const len = slashMenuOpen()
        ? filteredCommands().length
        : fileMenuOpen()
          ? fileResults().length
          : filteredKnowledge().length
      if (key.name === "escape") {
        key.preventDefault()
        setDismissedDraft(draft())
        return
      }
      if (key.name === "down" && len > 0) {
        key.preventDefault()
        setSelectedIdx((i) => (i + 1) % len)
        return
      }
      if (key.name === "up" && len > 0) {
        key.preventDefault()
        setSelectedIdx((i) => (i - 1 + len) % len)
        return
      }
      if (key.name === "tab" && len > 0) {
        key.preventDefault()
        if (slashMenuOpen()) {
          const chosen = filteredCommands()[selectedIdx()] ?? filteredCommands()[0]
          if (chosen) {
            const nextText = chosen.insertVerbatim ? `${chosen.command} ` : chosen.command
            setDismissedDraft(chosen.insertVerbatim ? null : nextText)
            setEditorText(nextText)
            setSelectedIdx(0)
          }
        } else if (fileMenuOpen()) {
          insertSelectedFile()
        } else {
          insertSelectedKnowledge()
        }
        return
      }
      queueMicrotask(syncDraft)
      return
    }

    // 3. Input history navigation (↑/↓ on single-line or empty draft)
    const hist = history()
    const currentText = draft()
    const isSingleLine = !currentText.includes("\n")
    if (isSingleLine && hist.length > 0) {
      if (key.name === "up") {
        key.preventDefault()
        const currIdx = historyIdx()
        if (currIdx === -1) {
          setSavedLiveDraft(currentText)
          const nextIdx = hist.length - 1
          setHistoryIdx(nextIdx)
          setEditorText(hist[nextIdx])
        } else if (currIdx > 0) {
          const nextIdx = currIdx - 1
          setHistoryIdx(nextIdx)
          setEditorText(hist[nextIdx])
        }
        return
      }
      if (key.name === "down" && historyIdx() !== -1) {
        key.preventDefault()
        const nextIdx = historyIdx() + 1
        if (nextIdx >= hist.length) {
          setHistoryIdx(-1)
          setEditorText(savedLiveDraft())
        } else {
          setHistoryIdx(nextIdx)
          setEditorText(hist[nextIdx])
        }
        return
      }
    }

    queueMicrotask(syncDraft)
  })

  const expandFoldedPastes = (raw: string): string => {
    let expanded = raw
    for (const [token, content] of pastedBlocks.entries()) {
      if (expanded.includes(token)) {
        expanded = expanded.split(token).join(content)
      }
    }
    pastedBlocks.clear()
    return expanded
  }

  const handleSubmit = () => {
    if (!editorRef) return
    const raw = editorRef.plainText.trim()
    if (!raw) return

    // If @file or #knowledge popup is active, Enter inserts the selected reference instead of sending incomplete prompt
    if (fileMenuOpen() && fileResults().length > 0) {
      insertSelectedFile()
      return
    }
    if (hashMenuOpen() && filteredKnowledge().length > 0) {
      insertSelectedKnowledge()
      return
    }

    // If / slash popup is active and matches exist, insert verbatim skills or run highlighted command
    if (slashMenuOpen()) {
      const matches = filteredCommands()
      if (matches.length > 0) {
        const chosen = matches[selectedIdx()] ?? matches[0]
        if (chosen.insertVerbatim) {
          setDismissedDraft(null)
          setEditorText(`${chosen.command} `)
          setSelectedIdx(0)
          return
        }
        editorRef.clear()
        setDraft("")
        setSelectedIdx(0)
        setDismissedDraft(null)
        setHistoryIdx(-1)
        props.onSubmit(chosen.command)
        return
      }
    }

    const finalPayload = expandFoldedPastes(raw)
    editorRef.clear()
    setDraft("")
    setSelectedIdx(0)
    setDismissedDraft(null)
    setHistoryIdx(-1)
    setSavedLiveDraft("")

    // Record non-duplicate user prompt in input history
    if (!raw.startsWith("/")) {
      setHistory((prev) => {
        if (prev[prev.length - 1] === raw) return prev
        return [...prev.slice(-49), raw]
      })
    }

    props.onSubmit(finalPayload)
  }

  return (
    <box
      flexDirection="column"
      flexShrink={0}
      width="100%"
      paddingLeft={2}
      paddingRight={2}
      paddingBottom={1}
    >
      {/* Inline OpenCode-style live / slash-command completion popup */}
      <Show when={slashMenuOpen()}>
        <box flexDirection="column" flexShrink={0} width="100%" backgroundColor={props.theme.backgroundOverlay} border={["left"]} borderColor={accentColor()} paddingLeft={2} paddingRight={2} paddingTop={1} paddingBottom={1}>
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <text fg={props.theme.primary}><b>Commands</b></text>
            <text fg={props.theme.textDim}>↑/↓ select · tab fill · enter run · esc close</text>
          </box>
          <Show when={filteredCommands().length > 0} fallback={<text fg={props.theme.textDim}>  No matching slash command</text>}>
            <For each={visibleCommands().items}>
              {(item, localIdx) => {
                const isSelected = () => visibleCommands().offset + localIdx() === selectedIdx()
                return (
                  <box flexDirection="row" justifyContent="space-between" width="100%" backgroundColor={isSelected() ? props.theme.backgroundElement : props.theme.backgroundOverlay} paddingLeft={1} paddingRight={1}>
                    <box flexDirection="row" gap={1}>
                      <text fg={isSelected() ? props.theme.primary : props.theme.textMuted}><b>{isSelected() ? `▶ ${item.command}` : `  ${item.command}`}</b></text>
                      <Show when={item.badge}><text fg={props.theme.accent}>{item.badge}</text></Show>
                      <text fg={isSelected() ? props.theme.text : props.theme.textDim}>{item.description}</text>
                    </box>
                    <Show when={item.shortcut}><text fg={props.theme.textDim}>{item.shortcut}</text></Show>
                  </box>
                )
              }}
            </For>
          </Show>
        </box>
      </Show>

      {/* Inline OpenCode-style live @file reference fuzzy popup */}
      <Show when={fileMenuOpen()}>
        <box flexDirection="column" flexShrink={0} width="100%" backgroundColor={props.theme.backgroundOverlay} border={["left"]} borderColor={props.theme.accent} paddingLeft={2} paddingRight={2} paddingTop={1} paddingBottom={1}>
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <box flexDirection="row" gap={1}>
              <text fg={props.theme.accent}><b>@ Reference File</b></text>
              <Show when={fileLoading()} fallback={<text fg={props.theme.textDim}>({fileResults().length})</text>}><Spinner fg={props.theme.accent} /></Show>
            </box>
            <text fg={props.theme.textDim}>↑/↓ select · tab/enter insert · esc close</text>
          </box>
          <Show when={fileResults().length > 0} fallback={<text fg={props.theme.textDim}>{fileLoading() ? "  Searching workspace files..." : "  No matching files found"}</text>}>
            <For each={visibleFiles().items}>
              {(file, localIdx) => {
                const isSelected = () => visibleFiles().offset + localIdx() === selectedIdx()
                return (
                  <box flexDirection="row" justifyContent="space-between" width="100%" backgroundColor={isSelected() ? props.theme.backgroundElement : props.theme.backgroundOverlay} paddingLeft={1} paddingRight={1}>
                    <text fg={isSelected() ? props.theme.primary : props.theme.text}>{isSelected() ? `▶ @${file.path}` : `  @${file.path}`}</text>
                    <text fg={props.theme.textDim}>{formatFileSize(file.size)}</text>
                  </box>
                )
              }}
            </For>
          </Show>
        </box>
      </Show>

      {/* Inline #knowledge dataset autocomplete popup & single-line sync/add progress bar */}
      <Show when={hashMenuOpen()}>
        <KnowledgeMentionPopup
          theme={props.theme}
          datasets={filteredKnowledge()}
          mountedDatasetIds={props.mountedKnowledgeIds}
          selectedIdx={selectedIdx()}
        />
      </Show>
      <KnowledgeProgressBar theme={props.theme} progress={props.knowledgeProgress ?? null} />

      {/* OpenCode-style borderless surface input card with 1-side left accent */}
      <box
        flexDirection="column"
        flexShrink={0}
        width="100%"
        backgroundColor={props.theme.backgroundElement}
        border={["left"]}
        borderColor={accentColor()}
        paddingLeft={2}
        paddingRight={2}
        paddingTop={1}
        paddingBottom={1}
        gap={1}
      >
        <textarea
          ref={(el: TextareaRenderable) => {
            editorRef = el
          }}
          focused={props.focused}
          width="100%"
          height={2}
          minHeight={2}
          maxHeight={6}
          placeholder="Ask anything...  (@ files · / commands · ↑/↓ history · Shift+Enter newline)"
          placeholderColor={props.theme.textDim}
          backgroundColor={props.theme.backgroundElement}
          focusedBackgroundColor={props.theme.backgroundElement}
          textColor={props.theme.text}
          focusedTextColor={props.theme.text}
          keyBindings={[
            { name: "return", action: "submit" },
            { name: "return", shift: true, action: "newline" },
            { name: "linefeed", action: "newline" },
          ]}
          onContentChange={() => syncDraft()}
          onSubmit={handleSubmit}
        />

        <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
          <box flexDirection="row" gap={1} flexShrink={1}>
            <text fg={accentColor()} flexShrink={0}>
              <b>{modeLabel()}</b>
            </text>
            <text fg={props.theme.textMuted} flexShrink={0}>{props.model}</text>
            <text fg={props.theme.textDim}>{props.provider}</text>
            <Show when={props.reasoningEffort && props.reasoningEffort !== "off" && props.reasoningEffort !== "default"}>
              <text fg={props.theme.accent} flexShrink={0}>think:{props.reasoningEffort}</text>
            </Show>
          </box>
          <Show
            when={props.busy}
            fallback={<text fg={props.theme.textDim} flexShrink={0}>@ file · / cmd · enter</text>}
          >
            <box flexDirection="row" gap={1} flexShrink={0}>
              <Spinner fg={props.theme.primary} />
              <text fg={props.theme.primary}>streaming... (esc abort)</text>
            </box>
          </Show>
        </box>
      </box>

      {/* Ultra-low-noise single-line bottom shortcut strip */}
      <box flexDirection="row" justifyContent="space-between" flexShrink={0} width="100%" paddingLeft={1} paddingRight={1}>
        <box flexDirection="row" gap={1}>
          <text fg={props.theme.textMuted}>/</text><text fg={props.theme.textDim}>cmd ·</text>
          <text fg={props.theme.textMuted}>@</text><text fg={props.theme.textDim}>file ·</text>
          <text fg={props.theme.textMuted}>#</text><text fg={props.theme.textDim}>kb ·</text>
          <text fg={props.theme.textMuted}>ctrl+p</text><text fg={props.theme.textDim}>palette ·</text>
          <text fg={props.theme.textMuted}>ctrl+h/g</text><text fg={props.theme.textDim}>harness ·</text>
          <text fg={props.theme.textMuted}>ctrl+/</text><text fg={props.theme.textDim}>keys</text>
        </box>
        <box flexDirection="row" gap={1}>
          <text fg={props.theme.textMuted}>ctrl+c</text><text fg={props.theme.textDim}>quit</text>
        </box>
      </box>
    </box>
  )
}

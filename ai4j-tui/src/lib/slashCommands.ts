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
  { command: "/kb", description: "Knowledge Base modal & commands (/kb use|off|add|sync|reindex|inspect|delete|search|wiki|models|automount|tune|distill|mcp|status)" },
  { command: "/kb use", description: "Mount one or more datasets to current session (/kb use <dataset>)", badge: "[kb]", insertVerbatim: true },
  { command: "/kb off", description: "Unmount dataset(s) from current session (/kb off [dataset])", badge: "[kb]" },
  { command: "/kb add", description: "Ingest local file or link folder (/kb add <path> [--dataset <id>] [--preset <name>])", badge: "[kb]", insertVerbatim: true },
  { command: "/kb sync", description: "Incrementally sync linked folder dataset(s) (/kb sync [dataset])", badge: "[kb]" },
  { command: "/kb reindex", description: "Shadow rebuild index for dataset(s) requiring reindex (/kb reindex [dataset])", badge: "[kb]" },
  { command: "/kb inspect", description: "Inspect dataset pipeline, badges, counts & indexed documents (/kb inspect [dataset])", badge: "[kb]" },
  { command: "/kb delete", description: "Delete a knowledge dataset and clean up session mounts (/kb delete <dataset>)", badge: "[kb]", insertVerbatim: true },
  { command: "/kb search", description: "Search knowledge datasets without polluting chat (/kb search <query>)", badge: "[kb]", insertVerbatim: true },
  { command: "/kb status", description: "Show mounted knowledge datasets, retrieval mode & badges", badge: "[kb]" },
  { command: "/kb wiki", description: "Browse/compile Knowledge Wiki & Obsidian mirror (/kb wiki [index|page|compile|mirror])", badge: "[kb]" },
  { command: "/kb models", description: "Discover & apply Chat Provider or local Ollama embeddings (/kb models [apply <preset>])", badge: "[kb]" },
  { command: "/kb automount", description: "Toggle workspace auto-mount on a dataset (/kb automount <dataset-ref> on|off)", badge: "[kb]", insertVerbatim: true },
  { command: "/kb tune", description: "AI Auto-Tune RAG pipeline (/kb tune [dataset] [--deep] [--judge] [--generate-qa] [--yes])", badge: "[kb]" },
  { command: "/kb distill", description: "Distill session Q&A cards with conflict review (/kb distill [--last N] [--dataset <id>])", badge: "[kb]" },
  { command: "/kb mcp", description: "Show local read-only Knowledge MCP & copy config (/kb mcp [--copy claude|claude-stdio|codex|codex-stdio|cursor|stdio])", badge: "[kb]" },
  { command: "/skills", description: "Browse discovered skills and insert /<skill> verbatim" },
  { command: "/a2ui", description: "Trigger numbered action on the latest inline A2UI surface (/a2ui [1..N|focus|copy])" },
  { command: "/a2ui focus", description: "Keyboard-focus latest A2UI surface (j/k nav, / filter, s sort, Space select, Enter run)", badge: "[a2ui]" },
  { command: "/a2ui copy", description: "Copy the latest A2UI surface as GitHub-Flavored Markdown", badge: "[a2ui]" },
  { command: "/mcp", description: "Inspect and toggle MCP Gateway servers" },
  { command: "/plan", description: "Toggle KV-cache-stable Plan overlay (/plan | /plan off)" },
  { command: "/task", description: "local|hub create / start / submit / review / accept / consent / complete (run /task for usage)", insertVerbatim: true },
  { command: "/harness", description: "Switch to HARNESS preset (STANDARD + HA governance)" },
  { command: "/jobs", description: "Show running & recent background shell jobs" },
  { command: "/settings", description: "Show active Web Search / Pruner / Harness settings" },
  { command: "/control", description: "Open Harness Owner Governance modal (Tasks / Reviews / Ledger)", shortcut: "ctrl+h" },
  { command: "/packages", description: "List or inspect Center Agent/Squad packages (/packages [agents|squads|inspect <kind> <name>])", badge: "[center]" },
  { command: "/dispatch", description: "Dispatch task with capability tags or preview candidates (/dispatch <taskId> [--tags a,b] [--preview])", badge: "[center]", insertVerbatim: true },
  { command: "/dispatch-review", description: "Dispatch automatic independent review (/dispatch-review <taskId> [--reviewer <id>] [--strict-node])", badge: "[center]", insertVerbatim: true },
  { command: "/recover", description: "Atomically recover stale or disconnected execution (/recover <execId|stale> [--mode REQUEUE|REASSIGN|MARK_UNKNOWN])", badge: "[center]", insertVerbatim: true },
  { command: "/peers", description: "PeerInbox messages (/peers [inbox|send <to> <msg>|reply <id> <msg>|ack <id>])", badge: "[center]" },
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

/**
 * Determines whether the current composer draft should open the inline slash command popup.
 * Supports single-token queries (`/kb`) and one-level space-delimited subcommand queries
 * (`/kb `, `/kb re`) when at least one registered command shares that space-prefixed namespace.
 */
export function isSlashCommandQuery(
  text: string,
  commands: ReadonlyArray<SlashCommandDef>,
): boolean {
  if (!text.startsWith("/") || text.includes("\n")) return false
  if (!text.includes(" ")) return true
  const subMatch = /^(\/[a-z0-9_-]+)\s+([a-z0-9_-]*)$/i.exec(text)
  if (!subMatch) return false
  const normalized = `${subMatch[1].toLowerCase()} ${subMatch[2].toLowerCase()}`
  return commands.some((item) => {
    const cmdLower = item.command.toLowerCase()
    return cmdLower.includes(" ") && cmdLower.startsWith(normalized)
  })
}

export function filterSlashCommands(
  text: string,
  commands: ReadonlyArray<SlashCommandDef>,
): SlashCommandDef[] {
  const rawQuery = text.slice(1).toLowerCase()
  const query = rawQuery.replace(/\s+/g, " ")
  if (!query) return [...commands]

  const hasSpace = query.includes(" ")
  const scored: Array<{ item: SlashCommandDef; score: number; idx: number }> = []
  commands.forEach((item, idx) => {
    const cmdName = item.command.slice(1).toLowerCase()
    const badge = (item.badge ?? "").toLowerCase()
    const desc = item.description.toLowerCase()
    let score = 0
    if (hasSpace) {
      if (cmdName === query) score = 5
      else if (cmdName.startsWith(query)) score = 4
    } else {
      if (cmdName === query) score = 4
      else if (cmdName.startsWith(query)) score = 3
      else if (cmdName.includes(query)) score = 2
      else if (badge.includes(query) || desc.includes(query)) score = 1
    }
    if (score > 0) scored.push({ item, score, idx })
  })
  scored.sort((a, b) => (b.score !== a.score ? b.score - a.score : a.idx - b.idx))
  return scored.map((entry) => entry.item)
}

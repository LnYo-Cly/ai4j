/**
 * Pure parsers & classifiers for all 50+ built-in AI4J SDK tool calls.
 * Zero component imports — obeys unidirectional `src/lib/` layering.
 */

export type ToolArchetype =
  | "terminal"
  | "diff"
  | "read"
  | "grep"
  | "glob"
  | "script"
  | "web_search"
  | "web_fetch"
  | "kb"
  | "image"
  | "deliverable"
  | "todo"
  | "workflow"
  | "orchestration"
  | "plugin"
  | "mcp"
  | "structured"

export interface ToolClassification {
  archetype: ToolArchetype
  verbKey: string
  readOnlyExploration: boolean
  pluginId?: string
  pluginTool?: string
  mcpServer?: string
  mcpTool?: string
}

export interface GrepFileGroup {
  file: string
  hits: Array<{ line?: number; text: string }>
}

export interface KeyValueEntry {
  key: string
  value: string
  isMultiline: boolean
}

const ANSI_ESCAPE_RE = /\x1B(?:[@-Z\\-_]|\[[0-?]*[ -/]*[@-~])/g

/** Strips terminal ANSI escape codes so terminal outputs never leak raw `\x1b[32m` garbage. */
export function stripAnsi(text: string): string {
  if (!text) return ""
  return text.replace(ANSI_ESCAPE_RE, "")
}

/** Extracts an integer exit code from bash output or summary when present. */
export function extractExitCode(
  rawOutput?: string | null,
  summary?: string | null,
  status?: string | null,
): number | null {
  const sources = [summary || "", rawOutput || ""]
  for (const src of sources) {
    const clean = stripAnsi(src)
    const m =
      clean.match(/(?:^|\b)exit(?:ed)?(?:[\s_]+with)?(?:[\s_]+code)?[\s:=]+(-?\d+)\b/i) ||
      clean.match(/"exitCode"\s*:\s*(-?\d+)/)
    if (m) {
      const code = Number.parseInt(m[1], 10)
      if (Number.isFinite(code)) return code
    }
  }
  if (status === "error") return 1
  if (status === "done") return 0
  return null
}

/** Classifies any canonical AI4J SDK / CLI / MCP / Harness tool name into an archetype + i18n verb key. */
export function classifyToolArchetype(verb?: string | null, rawName?: string | null): ToolClassification {
  const v = (verb || "").trim().toLowerCase()
  const n = (rawName || verb || "").trim().toLowerCase()
  const key = n || v

  if (key.startsWith("plugin__")) {
    const parts = key.split("__").filter(Boolean)
    return {
      archetype: "plugin",
      verbKey: "tools.verbs.plugin_call",
      readOnlyExploration: false,
      pluginId: parts[1] || parts[0],
      pluginTool: parts.slice(2).join("__") || parts[1] || key,
    }
  }
  if (key.startsWith("mcp__")) {
    const parts = key.split("__").filter(Boolean)
    return {
      archetype: "mcp",
      verbKey: "tools.verbs.mcp_call",
      readOnlyExploration: false,
      mcpServer: parts[1] || parts[0],
      mcpTool: parts.slice(2).join("__") || parts[1] || key,
    }
  }
  if (key === "mcp_call" || key === "mcp_list_tools") {
    return {
      archetype: "mcp",
      verbKey: key === "mcp_list_tools" ? "tools.verbs.mcp_list_tools" : "tools.verbs.mcp_call",
      readOnlyExploration: key === "mcp_list_tools",
    }
  }

  if (
    v === "bash" || v === "shell" || v === "run_command" ||
    key === "bash" || key === "bash_process" ||
    v === "jobstart" || v === "joblist" || v === "jobout" || v === "jobkill" ||
    key.startsWith("job_")
  ) {
    const verbKey =
      key === "bash_process"
        ? "tools.verbs.bash_process"
        : key === "job_start" || v === "jobstart"
          ? "tools.verbs.job_start"
          : key === "job_list" || v === "joblist"
            ? "tools.verbs.job_list"
            : key === "job_output" || v === "jobout"
              ? "tools.verbs.job_output"
              : key === "job_kill" || v === "jobkill"
                ? "tools.verbs.job_kill"
                : "tools.verbs.bash"
    return { archetype: "terminal", verbKey, readOnlyExploration: false }
  }

  if (v === "read" || v === "read_file" || key === "read" || key === "read_file") {
    return { archetype: "read", verbKey: "tools.verbs.read", readOnlyExploration: true }
  }
  if (v === "grep" || v === "search" || key === "grep") {
    return { archetype: "grep", verbKey: "tools.verbs.grep", readOnlyExploration: true }
  }
  if (v === "glob" || key === "glob") {
    return { archetype: "glob", verbKey: "tools.verbs.glob", readOnlyExploration: true }
  }
  if (
    v === "edit" || v === "edit_file" || v === "apply_patch" ||
    v === "write" || v === "write_file" ||
    key === "edit" || key === "write" || key === "apply_patch" || key === "update_agents_md"
  ) {
    const verbKey =
      key === "apply_patch" || v === "apply_patch"
        ? "tools.verbs.apply_patch"
        : key === "write" || v === "write" || v === "write_file"
          ? "tools.verbs.write"
          : key === "update_agents_md"
            ? "tools.verbs.update_agents_md"
            : "tools.verbs.edit"
    return { archetype: "diff", verbKey, readOnlyExploration: false }
  }

  if (v === "runcode" || v === "run_code" || key === "run_code") {
    return { archetype: "script", verbKey: "tools.verbs.run_code", readOnlyExploration: false }
  }
  if (v === "websearch" || v === "web_search" || key === "web_search") {
    return { archetype: "web_search", verbKey: "tools.verbs.web_search", readOnlyExploration: false }
  }
  if (v === "webfetch" || v === "web_fetch" || key === "web_fetch") {
    return { archetype: "web_fetch", verbKey: "tools.verbs.web_fetch", readOnlyExploration: false }
  }
  if (key.startsWith("kb_") || v.startsWith("kb")) {
    const verbKey =
      key === "kb_grep"
        ? "tools.verbs.kb_grep"
        : key === "kb_list_datasets"
          ? "tools.verbs.kb_list_datasets"
          : key === "kb_get_document"
            ? "tools.verbs.kb_get_document"
            : key === "kb_get_chunk"
              ? "tools.verbs.kb_get_chunk"
              : key === "kb_get_wiki_page"
                ? "tools.verbs.kb_get_wiki_page"
                : "tools.verbs.kb_search"
    return { archetype: "kb", verbKey, readOnlyExploration: true }
  }
  if (v === "readimg" || v === "read_image" || key === "read_image") {
    return { archetype: "image", verbKey: "tools.verbs.read_image", readOnlyExploration: true }
  }
  if (v === "present" || key === "present") {
    return { archetype: "deliverable", verbKey: "tools.verbs.present", readOnlyExploration: false }
  }
  if (v === "todo" || key === "todo_write") {
    return { archetype: "todo", verbKey: "tools.verbs.todo_write", readOnlyExploration: false }
  }
  if (
    v === "skill" || key === "skill" ||
    v === "worktree" || key === "enter_worktree" || key === "exit_worktree" ||
    v === "exitplan" || key === "exit_plan_mode" ||
    v === "goal" || v === "harnessgoal" || key === "goal_manage" || key === "harness_goal_manage"
  ) {
    const verbKey =
      key === "skill" || v === "skill"
        ? "tools.verbs.skill"
        : key === "exit_worktree"
          ? "tools.verbs.exit_worktree"
          : key === "enter_worktree" || v === "worktree"
            ? "tools.verbs.enter_worktree"
            : key === "exit_plan_mode" || v === "exitplan"
              ? "tools.verbs.exit_plan_mode"
              : "tools.verbs.goal_manage"
    return { archetype: "workflow", verbKey, readOnlyExploration: false }
  }
  if (
    v === "subagent" || v === "agent_list" || v === "teamrun" || v === "worker" || v === "reviewer" ||
    key.startsWith("subagent") || key.startsWith("team_task") || key.startsWith("harness_") ||
    key === "list_agents" || key === "wait_agent" || key === "send_message"
  ) {
    const verbKey =
      key === "harness_dispatch_worker" || v === "worker"
        ? "tools.verbs.harness_dispatch_worker"
        : key === "harness_dispatch_reviewer" || v === "reviewer"
          ? "tools.verbs.harness_dispatch_reviewer"
          : key === "harness_worker_wait"
            ? "tools.verbs.harness_worker_wait"
            : key === "harness_subagent_run"
              ? "tools.verbs.harness_subagent_run"
              : key === "harness_team_run" || v === "teamrun"
                ? "tools.verbs.harness_team_run"
                : key === "harness_worktree_merge"
                  ? "tools.verbs.harness_worktree_merge"
                  : key === "list_agents" || v === "agent_list"
                    ? "tools.verbs.list_agents"
                    : key === "wait_agent"
                      ? "tools.verbs.wait_agent"
                      : key === "send_message"
                        ? "tools.verbs.send_message"
                        : key.startsWith("team_task")
                          ? "tools.verbs.team_task"
                          : key === "subagent_fork"
                            ? "tools.verbs.subagent_fork"
                            : "tools.verbs.subagent"
    return { archetype: "orchestration", verbKey, readOnlyExploration: false }
  }

  return {
    archetype: "structured",
    verbKey:
      key === "ask_user"
        ? "tools.verbs.ask_user"
        : key === "runtime_inspect" || v === "inspect"
          ? "tools.verbs.runtime_inspect"
          : key === "plugin_manager" || v === "pluginmgr"
            ? "tools.verbs.plugin_manager"
            : "",
    readOnlyExploration: false,
  }
}

/** Parses JSON arguments string into clean key-value entries so no raw minified JSON ever dumps directly. */
export function parseKeyValueArgs(rawArgs?: string | null): KeyValueEntry[] {
  if (!rawArgs || !rawArgs.trim()) return []
  try {
    const parsed = JSON.parse(rawArgs) as unknown
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      const entries: KeyValueEntry[] = []
      for (const [k, v] of Object.entries(parsed as Record<string, unknown>)) {
        if (v === undefined || v === null || v === "") continue
        const str = typeof v === "string" ? v : JSON.stringify(v, null, 2)
        entries.push({ key: k, value: str, isMultiline: str.includes("\n") || str.length > 90 })
      }
      return entries
    }
  } catch {
    // fallback below
  }
  return [{ key: "input", value: rawArgs.trim(), isMultiline: rawArgs.length > 90 }]
}

/** Extracts grep hits formatted as `file:line:content` (or JSON hits) grouped by file path. */
export function parseGrepHits(rawOutput?: string | null): GrepFileGroup[] {
  if (!rawOutput || !rawOutput.trim()) return []
  const clean = stripAnsi(rawOutput).trim()

  // Try structured JSON first
  if (clean.startsWith("{") || clean.startsWith("[")) {
    try {
      const parsed = JSON.parse(clean) as { matches?: Array<{ path?: string; file?: string; line?: number; text?: string; snippet?: string }> } | Array<{ path?: string; file?: string; line?: number; text?: string; snippet?: string }>
      const arr = Array.isArray(parsed) ? parsed : Array.isArray(parsed?.matches) ? parsed.matches : null
      if (arr && arr.length > 0) {
        const grouped = new Map<string, Array<{ line?: number; text: string }>>()
        for (const item of arr) {
          const f = String(item.path || item.file || "").trim()
          if (!f) continue
          const list = grouped.get(f) ?? []
          list.push({ line: typeof item.line === "number" ? item.line : undefined, text: String(item.text || item.snippet || "") })
          grouped.set(f, list)
        }
        return Array.from(grouped.entries()).map(([file, hits]) => ({ file, hits }))
      }
    } catch {
      // fall through to line parser
    }
  }

  const grouped = new Map<string, Array<{ line?: number; text: string }>>()
  const lines = clean.split(/\r?\n/)
  for (const line of lines) {
    const trimmed = line.trim()
    if (!trimmed) continue
    // Match `path/to/file.ts:42: matched text` (supports Windows drive letters C:\...)
    const m = trimmed.match(/^((?:[A-Za-z]:[\\/])?[^:\r\n]+):(\d+):(.*)$/)
    if (m) {
      const file = m[1].trim()
      const lineNum = Number.parseInt(m[2], 10)
      const snippet = m[3].trim()
      const list = grouped.get(file) ?? []
      list.push({ line: Number.isFinite(lineNum) ? lineNum : undefined, text: snippet })
      grouped.set(file, list)
    }
  }
  return Array.from(grouped.entries()).map(([file, hits]) => ({ file, hits }))
}

/** Extracts file paths from glob output (plain newline list or JSON array/object). */
export function parseGlobFiles(rawOutput?: string | null): string[] {
  if (!rawOutput || !rawOutput.trim()) return []
  const clean = stripAnsi(rawOutput).trim()
  if (clean.startsWith("{") || clean.startsWith("[")) {
    try {
      const parsed = JSON.parse(clean) as { files?: unknown[]; matches?: unknown[] } | unknown[]
      const arr = Array.isArray(parsed)
        ? parsed
        : Array.isArray(parsed?.files)
          ? parsed.files
          : Array.isArray(parsed?.matches)
            ? parsed.matches
            : null
      if (arr) {
        return arr.map((x) => String(x || "").trim()).filter(Boolean)
      }
    } catch {
      // fall through
    }
  }
  return clean
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter((l) => l.length > 0 && !l.startsWith("Found ") && !l.startsWith("Total:") && l.length < 300)
}

/** Strips line-number prefixes (e.g. `12: code` or `  12 | code`) from read tool outputs for clean code highlighting. */
export function extractReadCodeSnippet(rawOutput?: string | null): { code: string; startLine: number } {
  const clean = stripAnsi(rawOutput || "")
  if (!clean.trim()) return { code: "", startLine: 1 }

  // Unwrap JSON `{ content, startLine }` if daemon returns JSON
  if (clean.trim().startsWith("{")) {
    try {
      const obj = JSON.parse(clean) as { content?: string; startLine?: number }
      if (typeof obj.content === "string") {
        return { code: obj.content, startLine: typeof obj.startLine === "number" ? obj.startLine : 1 }
      }
    } catch {
      // ignore
    }
  }

  const lines = clean.split(/\r?\n/)
  let firstLineNum: number | null = null
  const stripped: string[] = []
  let matchedPrefixed = 0
  for (const line of lines) {
    const m = line.match(/^\s*(\d+)(?:\s*\||\t|: )(.*)$/)
    if (m) {
      if (firstLineNum === null) firstLineNum = Number.parseInt(m[1], 10)
      stripped.push(m[2])
      matchedPrefixed++
    } else {
      stripped.push(line)
    }
  }
  if (matchedPrefixed >= Math.max(1, Math.floor(lines.length * 0.5))) {
    return { code: stripped.join("\n"), startLine: firstLineNum ?? 1 }
  }
  return { code: clean, startLine: 1 }
}

/** Formats tail-folded terminal lines cleanly (returns last N lines + hidden count). */
export function foldTerminalLines(
  rawText: string,
  tailLimit = 18,
): { visibleText: string; hiddenCount: number; totalLines: number } {
  const clean = stripAnsi(rawText || "").replace(/\r\n/g, "\n")
  const lines = clean.split("\n")
  if (lines.length <= tailLimit) {
    return { visibleText: clean, hiddenCount: 0, totalLines: lines.length }
  }
  const hiddenCount = lines.length - tailLimit
  return {
    visibleText: lines.slice(-tailLimit).join("\n"),
    hiddenCount,
    totalLines: lines.length,
  }
}

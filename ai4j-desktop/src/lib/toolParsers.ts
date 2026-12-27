export type ToolArchetype =
  | "terminal" | "diff" | "read" | "grep" | "glob" | "script"
  | "web_search" | "web_fetch" | "kb" | "image" | "deliverable"
  | "todo" | "workflow" | "orchestration" | "plugin" | "mcp" | "structured"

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

export const isRecord = (v: unknown): v is Record<string, unknown> =>
  Boolean(v) && typeof v === "object" && !Array.isArray(v)

export const trimmedString = (v: unknown): string => (typeof v === "string" ? v.trim() : "")

export function firstString(...values: unknown[]): string {
  for (const v of values) {
    const s = trimmedString(v)
    if (s) return s
  }
  return ""
}

export const truncateText = (text: string, maxLen: number): string =>
  text.length <= maxLen ? text : `${text.slice(0, Math.max(0, maxLen - 1))}…`

export function tryParseJson(raw?: string | null): unknown {
  const s = trimmedString(raw)
  if (!s || (s[0] !== "{" && s[0] !== "[")) return null
  try {
    return JSON.parse(s)
  } catch {
    return null
  }
}

export function tryParseJsonObject(raw?: string | null): Record<string, unknown> | null {
  const parsed = tryParseJson(raw)
  return isRecord(parsed) ? parsed : null
}

function readJsonString(s: string, start: number): { value: string; end: number } | null {
  let value = ""
  for (let i = start + 1; i < s.length; i++) {
    const ch = s[i]
    if (ch === '"') return { value, end: i + 1 }
    if (ch !== "\\") { value += ch; continue }
    const escape = s[++i]
    if (escape === undefined) return null
    if (escape === "u") {
      const hex = s.slice(i + 1, i + 5)
      if (!/^[0-9a-fA-F]{4}$/.test(hex)) return null
      value += String.fromCharCode(Number.parseInt(hex, 16))
      i += 4
      continue
    }
    value += escape === "n" ? "\n" : escape === "t" ? "\t" : escape === "r" ? "\r" : escape === "b" ? "\b" : escape === "f" ? "\f" : escape
  }
  return null
}

function skipJsonContainer(s: string, start: number): number {
  let depth = 0
  for (let i = start; i < s.length; i++) {
    const ch = s[i]
    if (ch === '"') {
      const text = readJsonString(s, i)
      if (!text) return -1
      i = text.end - 1
      continue
    }
    if (ch === "{" || ch === "[") depth++
    else if ((ch === "}" || ch === "]") && --depth === 0) return i + 1
  }
  return -1
}

/**
 * Read top-level scalar members of a JSON object whose text may be cut short: the daemon clips
 * tool output to 4000 characters and appends a plain-text marker, so `JSON.parse` rejects the
 * members serialized before the cut. Nested members and text inside strings are never reported,
 * and a member whose own value is truncated is dropped rather than guessed.
 */
export function readJsonObjectFields(raw: string | null | undefined, keys: readonly string[]): Record<string, unknown> {
  const s = trimmedString(raw)
  const fields: Record<string, unknown> = {}
  if (s[0] !== "{") return fields
  const wanted = new Set(keys)
  let i = 1
  const skipSpace = () => { while (i < s.length && " \t\r\n".includes(s[i])) i++ }
  while (i < s.length) {
    skipSpace()
    if (s[i] === ",") { i++; continue }
    if (s[i] !== '"') break
    const key = readJsonString(s, i)
    if (!key) break
    i = key.end
    skipSpace()
    if (s[i] !== ":") break
    i++
    skipSpace()
    if (s[i] === '"') {
      const text = readJsonString(s, i)
      if (!text) break
      i = text.end
      if (wanted.has(key.value)) fields[key.value] = text.value
    } else if (s[i] === "{" || s[i] === "[") {
      const end = skipJsonContainer(s, i)
      if (end < 0) break
      i = end
    } else {
      const token = /^(?:true|false|null|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)/.exec(s.slice(i))
      if (!token) break
      i += token[0].length
      if (wanted.has(key.value)) {
        fields[key.value] = token[0] === "true" ? true : token[0] === "false" ? false : token[0] === "null" ? null : Number(token[0])
      }
    }
  }
  return fields
}

export const stripAnsi = (text: string): string => (text ? text.replace(ANSI_ESCAPE_RE, "") : "")

export function extractExitCode(
  rawOutput?: string | null,
  summary?: string | null,
  status?: string | null,
): number | null {
  for (const src of [summary || "", rawOutput || ""]) {
    const clean = stripAnsi(src)
    const m =
      clean.match(/(?:^|\b)exit(?:ed)?(?:[\s_]+with)?(?:[\s_]+code)?[\s:=]+(-?\d+)\b/i) ||
      clean.match(/"exitCode"\s*:\s*(-?\d+)/)
    if (m && Number.isFinite(Number.parseInt(m[1], 10))) return Number.parseInt(m[1], 10)
  }
  return status === "error" ? 1 : status === "done" ? 0 : null
}

const TOOL_GROUPS: ReadonlyArray<[ToolArchetype, boolean, readonly string[]]> = [
  ["mcp", false, ["mcp_call"]],
  ["mcp", true, ["mcp_list_tools"]],
  ["terminal", false, ["bash:shell,run_command", "bash_process", "job_start:jobstart", "job_list:joblist", "job_output:jobout", "job_kill:jobkill"]],
  ["read", true, ["read:read_file"]],
  ["grep", true, ["grep:search"]],
  ["glob", true, ["glob"]],
  ["diff", false, ["edit:edit_file", "write:write_file", "apply_patch", "update_agents_md"]],
  ["script", false, ["run_code:runcode"]],
  ["web_search", false, ["web_search:websearch"]],
  ["web_fetch", false, ["web_fetch:webfetch"]],
  ["kb", true, ["kb_grep", "kb_list_datasets", "kb_get_document", "kb_get_chunk", "kb_get_wiki_page"]],
  ["image", true, ["read_image:readimg"]],
  ["deliverable", false, ["present"]],
  ["todo", false, ["todo_write:todo"]],
  ["workflow", false, ["skill", "enter_worktree:worktree", "exit_worktree", "exit_plan_mode:exitplan", "goal_manage:goal,harnessgoal,harness_goal_manage"]],
  ["orchestration", false, [
    "subagent", "subagent_fork", "list_agents:agent_list", "wait_agent", "send_message",
    "harness_dispatch_worker:worker", "harness_dispatch_reviewer:reviewer",
    "harness_task_manage:harnesstask", "harness_context_get:harnessctx", "harness_fact_record:harnessfact",
    "harness_decision_propose:harnessdec", "harness_evidence_record:harnessevid", "harness_relation_manage:harnessrel",
    "harness_control_request:harnessctrl", "harness_submission_request:harnesssub", "harness_goal_manage:harnessgoal",
    "harness_worker_wait:workerwait", "harness_subagent_run", "harness_team_run:teamrun", "harness_worktree_merge",
  ]],
  ["structured", false, ["ask_user", "runtime_inspect:inspect", "plugin_manager:pluginmgr"]],
]

const TOOL_INDEX = new Map<string, ToolClassification>()
for (const [archetype, readOnlyExploration, specs] of TOOL_GROUPS) {
  for (const spec of specs) {
    const [canonical, aliases] = spec.split(":")
    const cls: ToolClassification = { archetype, verbKey: `tools.verbs.${canonical}`, readOnlyExploration }
    for (const name of aliases ? [canonical, ...aliases.split(",")] : [canonical]) TOOL_INDEX.set(name, cls)
  }
}

export function classifyToolArchetype(verb?: string | null, rawName?: string | null): ToolClassification {
  const v = (verb || "").trim().toLowerCase()
  const key = (rawName || verb || "").trim().toLowerCase() || v
  if (key.startsWith("plugin__") || key.startsWith("mcp__")) {
    const parts = key.split("__").filter(Boolean)
    const ns = parts[1] || parts[0]
    const tool = parts.slice(2).join("__") || parts[1] || key
    return key.startsWith("plugin__")
      ? { archetype: "plugin", verbKey: "tools.verbs.plugin_call", readOnlyExploration: false, pluginId: ns, pluginTool: tool }
      : { archetype: "mcp", verbKey: "tools.verbs.mcp_call", readOnlyExploration: false, mcpServer: ns, mcpTool: tool }
  }
  const exact = TOOL_INDEX.get(key) ?? TOOL_INDEX.get(v)
  if (exact) return exact
  if (key.startsWith("job_")) return { archetype: "terminal", verbKey: "tools.verbs.bash", readOnlyExploration: false }
  if (key.startsWith("kb_") || v.startsWith("kb")) return { archetype: "kb", verbKey: "tools.verbs.kb_search", readOnlyExploration: true }
  if (key.startsWith("team_task")) return { archetype: "orchestration", verbKey: "tools.verbs.team_task", readOnlyExploration: false }
  if (key.startsWith("subagent") || key.startsWith("harness_")) {
    return { archetype: "orchestration", verbKey: "tools.verbs.subagent", readOnlyExploration: false }
  }
  return { archetype: "structured", verbKey: "", readOnlyExploration: false }
}

export function parseKeyValueArgs(rawArgs?: string | null): KeyValueEntry[] {
  const trimmed = trimmedString(rawArgs)
  if (!trimmed) return []
  const parsed = tryParseJsonObject(trimmed)
  if (!parsed) return [{ key: "input", value: trimmed, isMultiline: rawArgs!.length > 90 }]
  return Object.entries(parsed).flatMap(([key, val]) => {
    if (val === undefined || val === null || val === "") return []
    const value = typeof val === "string" ? val : JSON.stringify(val, null, 2)
    return [{ key, value, isMultiline: value.includes("\n") || value.length > 90 }]
  })
}

export function parseGrepHits(rawOutput?: string | null): GrepFileGroup[] {
  const clean = stripAnsi(rawOutput || "").trim()
  if (!clean) return []
  const grouped = new Map<string, Array<{ line?: number; text: string }>>()
  const pushHit = (file: string, line: number | undefined, text: string) => {
    const list = grouped.get(file) ?? []
    list.push({ line, text })
    grouped.set(file, list)
  }

  const parsed = tryParseJson(clean)
  const arr = Array.isArray(parsed) ? parsed : isRecord(parsed) && Array.isArray(parsed.matches) ? parsed.matches : null
  if (arr && arr.length > 0) {
    for (const item of arr) {
      if (!isRecord(item)) continue
      const file = String(item.path || item.file || "").trim()
      if (file) pushHit(file, typeof item.line === "number" ? item.line : undefined, String(item.text || item.snippet || ""))
    }
  } else {
    for (const line of clean.split(/\r?\n/)) {
      const m = line.trim().match(/^((?:[A-Za-z]:[\\/])?[^:\r\n]+):(\d+):(.*)$/)
      if (!m) continue
      const lineNum = Number.parseInt(m[2], 10)
      pushHit(m[1].trim(), Number.isFinite(lineNum) ? lineNum : undefined, m[3].trim())
    }
  }
  return Array.from(grouped, ([file, hits]) => ({ file, hits }))
}

export function parseGlobFiles(rawOutput?: string | null): string[] {
  const clean = stripAnsi(rawOutput || "").trim()
  if (!clean) return []
  const parsed = tryParseJson(clean)
  const arr = Array.isArray(parsed)
    ? parsed
    : isRecord(parsed)
      ? (Array.isArray(parsed.files) ? parsed.files : Array.isArray(parsed.matches) ? parsed.matches : null)
      : null
  if (arr) return arr.map((x) => String(x || "").trim()).filter(Boolean)
  return clean.split(/\r?\n/).map((l) => l.trim()).filter((l) => l && !l.startsWith("Found ") && !l.startsWith("Total:") && l.length < 300)
}

export function extractReadCodeSnippet(rawOutput?: string | null): { code: string; startLine: number } {
  const clean = stripAnsi(rawOutput || "")
  if (!clean.trim()) return { code: "", startLine: 1 }
  const obj = tryParseJsonObject(clean)
  if (obj && typeof obj.content === "string") {
    return { code: obj.content, startLine: typeof obj.startLine === "number" ? obj.startLine : 1 }
  }
  const lines = clean.split(/\r?\n/)
  let firstLineNum: number | null = null
  let matched = 0
  const stripped = lines.map((line) => {
    const m = line.match(/^\s*(\d+)(?:\s*\||\t|: )(.*)$/)
    if (!m) return line
    if (firstLineNum === null) firstLineNum = Number.parseInt(m[1], 10)
    matched++
    return m[2]
  })
  return matched >= Math.max(1, Math.floor(lines.length * 0.5))
    ? { code: stripped.join("\n"), startLine: firstLineNum ?? 1 }
    : { code: clean, startLine: 1 }
}

export function foldTerminalLines(
  rawText: string,
  tailLimit = 18,
): { visibleText: string; hiddenCount: number; totalLines: number } {
  const clean = stripAnsi(rawText || "").replace(/\r\n/g, "\n")
  const lines = clean.split("\n")
  return lines.length <= tailLimit
    ? { visibleText: clean, hiddenCount: 0, totalLines: lines.length }
    : { visibleText: lines.slice(-tailLimit).join("\n"), hiddenCount: lines.length - tailLimit, totalLines: lines.length }
}

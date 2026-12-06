/**
 * Pure session formatting and demo memory helpers extracted from App.tsx
 * to keep App.tsx strictly below its code-health line ceiling.
 */

import type { KnowledgeCitationItem } from "../client/knowledgeClient.js"
import type { AgentMode, MemoryListPayload, SessionCheckpointItem } from "../client/types.js"
import type { ChatTurn } from "../data/demoSession.js"

export const DEMO_MEMORIES_PAYLOAD: MemoryListPayload = {
  memories: [
    {
      id: "demo-user-1",
      name: "Java 8 & Maven preference",
      description: "Keep Java modules compatible with Java 8 baseline",
      type: "user",
      scope: "user",
      modified: "today",
    },
    {
      id: "demo-feedback-1",
      name: "Targeted regression tests",
      description: "Run smallest relevant module test suite after edits",
      type: "feedback",
      scope: "project",
      modified: "today",
    },
    {
      id: "demo-project-1",
      name: "OpenTUI daemon architecture",
      description: "Shared JVM daemon on loopback HTTP/SSE",
      type: "project",
      scope: "project",
      modified: "today",
    },
    {
      id: "demo-ref-1",
      name: "Regression SSoT",
      description: "docs/05-TEST-QA/Regression-SSoT.md",
      type: "reference",
      scope: "project",
      modified: "today",
    },
  ],
  indexLines: 24,
}

export function isNotFoundError(err: unknown): boolean {
  if (!err || typeof err !== "object") return false
  const status = (err as { status?: unknown }).status
  if (status === 404) return true
  const msg = err instanceof Error ? err.message : String(err)
  return /\b404\b|not found/i.test(msg)
}

export function summarizeMemoryPayload(payload: MemoryListPayload): string {
  const counts = { user: 0, feedback: 0, project: 0, reference: 0, other: 0 }
  const items = Array.isArray(payload.memories) ? payload.memories : []
  for (const item of items) {
    const t = (item.type ?? "").trim().toLowerCase()
    if (t === "user") counts.user += 1
    else if (t === "feedback") counts.feedback += 1
    else if (t === "project") counts.project += 1
    else if (t === "reference") counts.reference += 1
    else counts.other += 1
  }
  const extra = counts.other > 0 ? ` · other:${counts.other}` : ""
  const lines = typeof payload.indexLines === "number" ? payload.indexLines : 0
  return `Memory (${items.length}): user:${counts.user} · feedback:${counts.feedback} · project:${counts.project} · reference:${counts.reference}${extra} · MEMORY.md ${lines} lines`
}

function formatCitationMarkdownLines(citations: KnowledgeCitationItem[]): string[] {
  const out: string[] = []
  for (const cite of citations) {
    const doc = cite.sourceName || cite.documentId || cite.datasetName || "source"
    const sec = cite.sectionTitle?.trim() ? `#${cite.sectionTitle.trim()}` : ""
    const page = cite.pageNumber != null ? ` (p.${cite.pageNumber})` : ""
    const ds = cite.datasetName ? ` — ${cite.datasetName}` : ""
    const score = typeof cite.score === "number" ? ` (${cite.score.toFixed(2)})` : ""
    const pathPart = cite.sourcePath?.trim() ? ` \`${cite.sourcePath.trim()}\`` : ""
    out.push(`- **[${cite.citationId}]** ${doc}${sec}${page}${ds}${score}${pathPart}`)
    const snippet = cite.snippet?.replace(/\s+/g, " ").trim()
    if (snippet) {
      out.push(`  > ${snippet}`)
    }
  }
  return out
}

export function appendMissingCitationsToExport(markdown: string, turns: ChatTurn[]): string {
  const citedTurns = turns.filter((t) => Array.isArray(t.citations) && t.citations.length > 0)
  if (citedTurns.length === 0) return markdown
  if (markdown.includes("### Sources") || markdown.includes("## Knowledge Sources")) {
    return markdown
  }
  const extra: string[] = ["", "## Knowledge Sources", ""]
  citedTurns.forEach((turn, idx) => {
    const heading = turn.timestamp ? `Turn ${idx + 1} (${turn.timestamp})` : `Turn ${idx + 1}`
    extra.push(`### ${heading}`)
    extra.push(...formatCitationMarkdownLines(turn.citations!))
    extra.push("")
  })
  return `${markdown.trimEnd()}\n${extra.join("\n").trimEnd()}\n`
}

export function formatTurnsAsMarkdown(
  turns: ChatTurn[],
  opts: { workspaceName?: string; model?: string; includeTools?: boolean } = {},
): { markdown: string; filename: string } {
  const now = new Date()
  const stamp = [
    now.getFullYear(),
    String(now.getMonth() + 1).padStart(2, "0"),
    String(now.getDate()).padStart(2, "0"),
    "-",
    String(now.getHours()).padStart(2, "0"),
    String(now.getMinutes()).padStart(2, "0"),
    String(now.getSeconds()).padStart(2, "0"),
  ].join("")
  const lines: string[] = [
    "# AI4J Studio Session Export",
    "",
    `- Workspace: ${opts.workspaceName || "ai4j-sdk"}`,
    `- Model: ${opts.model || "unknown"}`,
    `- Turns: ${turns.length}`,
    "",
  ]
  for (const turn of turns) {
    const roleTitle = turn.role === "user" ? "User" : "Assistant"
    lines.push(`## ${roleTitle}${turn.timestamp ? ` (${turn.timestamp})` : ""}`)
    lines.push("")
    if (turn.text) {
      lines.push(turn.text)
      lines.push("")
    }
    if (opts.includeTools && Array.isArray(turn.tools) && turn.tools.length > 0) {
      lines.push("### Tool Calls")
      for (const tool of turn.tools) {
        lines.push(`- **${tool.verb}** \`${tool.target}\` (${tool.status}): ${tool.summary}`)
      }
      lines.push("")
    }
    if (Array.isArray(turn.citations) && turn.citations.length > 0) {
      lines.push("### Sources")
      lines.push(...formatCitationMarkdownLines(turn.citations))
      lines.push("")
    }
  }
  return {
    markdown: lines.join("\n").trimEnd() + "\n",
    filename: `ai4j-session-${stamp}.md`,
  }
}

export function truncateTurnsAtCheckpoint(prev: ChatTurn[], checkpoint: SessionCheckpointItem): ChatTurn[] {
  const byIdIdx = prev.findIndex(
    (t) => t.role === "user" && (t.id === checkpoint.turnId || t.id === `u-${checkpoint.turnId}`),
  )
  if (byIdIdx >= 0) {
    return prev.slice(0, byIdIdx)
  }
  if (checkpoint.index > 0) {
    let userSeen = 0
    for (let i = 0; i < prev.length; i++) {
      if (prev[i].role === "user") {
        userSeen += 1
        if (userSeen === checkpoint.index) {
          return prev.slice(0, i)
        }
      }
    }
  }
  return prev
}

export function buildDemoTurnPair(
  idBase: string,
  timestamp: string,
  prompt: string,
  mode: AgentMode,
): { userTurn: ChatTurn; initialAssistant: ChatTurn; assistantId: string } {
  const userTurn: ChatTurn = {
    id: `u-${idBase}`,
    role: "user",
    timestamp,
    text: prompt,
  }
  const assistantId = `a-${idBase}`
  const initialAssistant: ChatTurn = {
    id: assistantId,
    role: "assistant",
    timestamp,
    thinking: `Analyzing "${prompt.slice(0, 48)}" in ${mode.toUpperCase()} mode...`,
    tools: [
      {
        id: `tool-${idBase}`,
        verb: "Grep",
        target: "ai4j-cli/src/main/java",
        status: "running",
        summary: "Scanning RPC & daemon handlers...",
        durationMs: 0,
      },
    ],
    text: "",
    streaming: true,
  }
  return { userTurn, initialAssistant, assistantId }
}

export function completeDemoAssistantTurn(
  turn: ChatTurn,
  idBase: string,
  prompt: string,
  mode: AgentMode,
  themeLabel: string,
  model: string,
): ChatTurn {
  return {
    ...turn,
    tools: [
      {
        id: `tool-${idBase}`,
        verb: "Grep",
        target: "ai4j-cli/src/main/java",
        status: "success",
        summary: "Matched 4 files in 22ms",
        durationMs: 22,
      },
    ],
    text: `已收到指令：**${prompt}**\n\n当前处于 \`${mode.toUpperCase()}\` 模式（主题 \`${themeLabel}\`）。去掉 \`--demo\` 启动即可直连共享 JVM 后端。`,
    streaming: false,
    meta: `${model} · 0.6s · demo stream`,
  }
}

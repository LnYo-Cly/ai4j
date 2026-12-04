/**
 * Pure session formatting and demo memory helpers extracted from App.tsx
 * to keep App.tsx strictly below its code-health line ceiling.
 */

import type { MemoryListPayload } from "../client/types.js"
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
  }
  return {
    markdown: lines.join("\n").trimEnd() + "\n",
    filename: `ai4j-session-${stamp}.md`,
  }
}

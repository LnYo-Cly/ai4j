import type { KnowledgeCitationItem } from "../client/knowledgeClient.js"
import type { MemoryListPayload } from "../client/types.js"

export type ToolStatus = "running" | "awaiting_approval" | "success" | "error"

export interface ToolCallItem {
  id: string
  verb: string
  target: string
  status: ToolStatus
  summary: string
  durationMs: number
  arguments?: string
  rawOutput?: string
  diff?: {
    file: string
    filetype: string
    patch: string
  }
}

export type ChatTurnSegment =
  | { kind: "text"; text: string }
  | { kind: "a2ui"; surfaceId: string }

export interface ChatTurn {
  id: string
  role: "user" | "assistant"
  timestamp: string
  text: string
  segments?: ChatTurnSegment[]
  thinking?: string
  tools?: ToolCallItem[]
  citations?: KnowledgeCitationItem[]
  streaming?: boolean
  meta?: string
  error?: string
}

export interface TodoItem {
  id: string
  label: string
  activeForm?: string
  status: "done" | "active" | "pending"
}

export interface ModifiedFile {
  path: string
  added: number
  removed: number
}

export const SAMPLE_DIFF_PATCH = `--- a/ai4j-cli/src/main/java/io/github/lnyocly/ai4j/cli/server/Ai4jHttpServer.java
+++ b/ai4j-cli/src/main/java/io/github/lnyocly/ai4j/cli/server/Ai4jHttpServer.java
@@ -24,5 +24,8 @@ public final class Ai4jHttpServer {
     public void handleEventStream(HttpExchange exchange) throws IOException {
-        exchange.sendResponseHeaders(200, 0);
-        writeEvent(exchange, "ready", "{}");
+        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
+        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
+        exchange.sendResponseHeaders(200, 0);
+        writeEvent(exchange, "session.status", "{\\"state\\":\\"ready\\",\\"engine\\":\\"ai4j-sdk\\"}");
+        eventBus.subscribe(event -> writeEvent(exchange, event.getType().name(), JsonCodec.toJson(event)));
     }
 }`

export const INITIAL_TURNS: ChatTurn[] = [
  {
    id: "u-1",
    role: "user",
    timestamp: "11:16",
    text: "帮我检查 ai4j-cli 的事件流接口，并接入新的 OpenTUI 前端渲染层。",
  },
  {
    id: "a-1",
    role: "assistant",
    timestamp: "11:16",
    thinking:
      "先检查 ai4j-cli 的事件总线与 ACP 协议边界，确认无需改动核心 Java 8 SDK，仅通过薄协议层向 OpenTUI 推送实时事件。",
    tools: [
      {
        id: "t-1",
        verb: "Read",
        target: "ai4j-cli/src/main/java/.../CliUiEventBus.java",
        status: "success",
        summary: "Read 34 lines · 15 strongly-typed UI events ready",
        durationMs: 14,
      },
      {
        id: "t-2",
        verb: "Edit",
        target: "ai4j-cli/src/main/java/.../Ai4jHttpServer.java",
        status: "success",
        summary: "Updated SSE headers and wired CliUiEventBus bridge (+5 -2)",
        durationMs: 38,
        diff: {
          file: "Ai4jHttpServer.java",
          filetype: "java",
          patch: SAMPLE_DIFF_PATCH,
        },
      },
    ],
    text: `已完成后端事件流与 **OpenTUI (Solid + Zig)** 前端的桥接设计，关键特性如下：

- **无框三层表面系统**：画布、侧栏、输入块通过低饱和度明度差自然分层，告别老式四面线框
- **原生 Diff 与 Markdown**：内置行号语法高亮 Diff（支持 \`Ctrl+D\` 切换 unified / split 双栏）和流式 Markdown 渲染
- **真正居中的浮层 Modal**：按 \`Ctrl+P\` 打开命令面板，\`Ctrl+T\` 秒切 4 套高质感主题，\`Tab\` 切换 \`BUILD\` / \`PLAN\` 模式`,
    meta: "qwen3.5:4b · 1.8s · 48 tok/s",
  },
]

export const INITIAL_TODOS: TodoItem[] = [
  { id: "1", label: "Decouple CliUiEventBus & dispatcher", status: "done" },
  { id: "2", label: "OpenTUI Solid visual shell POC", status: "done" },
  { id: "3", label: "Bridge Java backend via ACP / SSE", status: "active" },
  { id: "4", label: "Expose TUI extension slots", status: "pending" },
]

export const INITIAL_FILES: ModifiedFile[] = [
  { path: "Ai4jHttpServer.java", added: 5, removed: 2 },
  { path: "theme/themes.ts", added: 186, removed: 0 },
  { path: "src/App.tsx", added: 260, removed: 0 },
]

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

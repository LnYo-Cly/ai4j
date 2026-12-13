import type { ChatToolCall, ChatTurn } from "@/types"

export interface TurnChangedFileItem {
  path: string
  basename: string
  dirPath: string
  added: number
  removed: number
  patch: string
}

function splitPathParts(rawFile: string): { basename: string; dirPath: string } {
  const clean = rawFile.replace(/:\d+(?:-\d+)?$/, "")
  const norm = clean.replace(/\\/g, "/")
  const idx = norm.lastIndexOf("/")
  return idx >= 0 ? { basename: norm.slice(idx + 1), dirPath: norm.slice(0, idx) } : { basename: norm, dirPath: "" }
}

function countPatchLines(patch?: string) {
  let added = 0
  let removed = 0
  for (const line of (patch || "").split(/\r?\n/)) {
    if (line.startsWith("+") && !line.startsWith("+++")) added++
    else if (line.startsWith("-") && !line.startsWith("---")) removed++
  }
  return { added, removed }
}

export function extractTurnChangedFiles(turn: ChatTurn): TurnChangedFileItem[] {
  const seen = new Set<string>()
  const tools: ChatToolCall[] = []
  const push = (t: ChatToolCall) => {
    if (!seen.has(t.id)) {
      seen.add(t.id)
      tools.push(t)
    }
  }
  for (const item of turn.timeline ?? []) if (item.kind === "tool") push(item.tool)
  for (const t of turn.tools ?? []) push(t)
  const byPath = new Map<string, TurnChangedFileItem>()
  for (const tool of tools) {
    const patch = tool.diff?.patch
    const rawFile = tool.diff?.file
    if (!rawFile || !patch) continue
    const key = rawFile.replace(/\\/g, "/")
    const { added, removed } = countPatchLines(patch)
    const existing = byPath.get(key)
    if (existing) {
      existing.added += added
      existing.removed += removed
      existing.patch = `${existing.patch.trimEnd()}\n${patch}`
    } else {
      const parsed = splitPathParts(rawFile)
      byPath.set(key, { path: rawFile, basename: parsed.basename, dirPath: parsed.dirPath, added, removed, patch })
    }
  }
  return Array.from(byPath.values())
}

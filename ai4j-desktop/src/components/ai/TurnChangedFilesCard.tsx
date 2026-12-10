import { ChevronDown, ChevronRight, FileDiff } from "lucide-react"
import { useState } from "react"
import { OpenInAppMenu } from "@/components/ai/OpenInAppMenu"
import { parseFileRef, WorkspaceFileIcon } from "@/components/ui/file-icon"
import type { ChatToolCall, ChatTurn, ExternalAppTarget } from "@/types"

export interface TurnChangedFileItem { path: string; basename: string; dirPath: string; added: number; removed: number; patch: string }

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
      const parsed = parseFileRef(rawFile)
      byPath.set(key, { path: rawFile, basename: parsed.basename, dirPath: parsed.dirPath, added, removed, patch })
    }
  }
  return Array.from(byPath.values())
}

const DiffCounts = ({ added, removed, size }: { added: number; removed: number; size: string }) => (
  <span className={`inline-flex shrink-0 items-center gap-1 font-mono font-medium tabular-nums ${size}`}>
    <span className="text-emerald-600 dark:text-emerald-400">+{added}</span>
    <span className="text-rose-500 dark:text-rose-400">-{removed}</span>
  </span>
)

export function TurnChangedFilesCard({ files, onOpenFileDiff, onReviewAll, onOpenInApp }: {
  files: TurnChangedFileItem[]
  onOpenFileDiff: (item: TurnChangedFileItem) => void
  onReviewAll: (files: TurnChangedFileItem[]) => void
  onOpenInApp?: (path: string, app: ExternalAppTarget, line?: number) => void
}) {
  const [expanded, setExpanded] = useState(false)
  if (!files.length) return null
  const totalAdded = files.reduce((sum, f) => sum + f.added, 0)
  const totalRemoved = files.reduce((sum, f) => sum + f.removed, 0)
  const Chevron = expanded ? ChevronDown : ChevronRight

  return (
    <div className="overflow-hidden rounded-2xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/90 dark:bg-[#161619]">
      <div className="flex items-center justify-between gap-2 px-3.5 py-2">
        <button type="button" onClick={() => setExpanded((v) => !v)} className="flex min-w-0 flex-1 cursor-pointer items-center gap-2 text-left text-[13px] transition-colors hover:text-zinc-950 dark:hover:text-zinc-50">
          <span className="font-medium text-zinc-700 dark:text-zinc-200">{files.length} 个文件已变更</span>
          <DiffCounts added={totalAdded} removed={totalRemoved} size="text-[12px]" />
          <Chevron className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
        </button>
        <div className="flex shrink-0 items-center gap-1.5">
          {onOpenInApp && files.length === 1 && <OpenInAppMenu path={files[0].path} onOpenInApp={onOpenInApp} />}
          <button type="button" onClick={() => onReviewAll(files)} title="在右侧工作台审阅本轮变更 Diff" className="inline-flex shrink-0 cursor-pointer items-center gap-1.5 rounded-lg border border-zinc-200/90 bg-[#FAFAFB] px-2.5 py-1 text-[12px] font-medium text-zinc-700 transition-colors hover:border-zinc-300 hover:bg-zinc-100 hover:text-zinc-900 dark:border-zinc-700/80 dark:bg-zinc-900 dark:text-zinc-200 dark:hover:border-zinc-600 dark:hover:bg-zinc-800 dark:hover:text-zinc-100">
            <FileDiff className="h-3.5 w-3.5 text-zinc-500 dark:text-zinc-400" /><span>审阅</span>
          </button>
        </div>
      </div>
      {expanded && (
        <div className="border-t border-zinc-100 px-2 py-1.5 dark:border-zinc-800/80">
          {files.map((item) => (
            <div key={item.path} className="group/row flex w-full items-center justify-between gap-2 rounded-lg px-2 py-1 text-left text-[12.5px] transition-colors hover:bg-zinc-100/85 dark:hover:bg-zinc-800/70">
              <button type="button" onClick={() => onOpenFileDiff(item)} title={`查看 ${item.path} 变更差异`} className="flex min-w-0 flex-1 cursor-pointer items-center gap-2 py-0.5 text-left">
                <WorkspaceFileIcon fileName={item.basename} className="h-4 w-4 shrink-0" />
                <span className="shrink-0 font-medium text-zinc-800 dark:text-zinc-100">{item.basename}</span>
                {item.dirPath && <span className="min-w-0 flex-1 truncate font-mono text-[11.5px] text-zinc-400 dark:text-zinc-500">{item.dirPath}</span>}
              </button>
              <div className="flex shrink-0 items-center gap-1.5">
                <DiffCounts added={item.added} removed={item.removed} size="text-[11.5px]" />
                {onOpenInApp && <OpenInAppMenu path={item.path} onOpenInApp={onOpenInApp} compact className="opacity-70 transition-opacity group-hover/row:opacity-100" />}
              </div>
            </div>
          ))}
        </div>
      )}
    </div>
  )
}

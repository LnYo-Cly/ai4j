import { ChevronDown, ChevronRight, Compass, Loader2 } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { classifyToolArchetype } from "@/lib/toolParsers"
import { cn, formatDuration } from "@/lib/utils"
import type { ChatToolCall } from "@/types"

interface ExplorationGroupRowProps {
  tools: ChatToolCall[]
  renderTool: (tool: ChatToolCall) => React.ReactNode
}

/**
 * Codex-style calm single-line folding for consecutive read-only exploration calls
 * (`read`, `grep`, `glob`, `kb_*`, `read_image`). Keeps long agent turns scannable.
 */
export function ExplorationGroupRow({ tools, renderTool }: ExplorationGroupRowProps) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)

  if (tools.length === 0) return null

  let readCount = 0
  let grepCount = 0
  let globCount = 0
  let kbCount = 0
  let totalDuration = 0
  let hasRunning = false

  for (const tool of tools) {
    const cls = classifyToolArchetype(tool.verb, tool.rawName)
    if (cls.archetype === "read" || cls.archetype === "image") readCount++
    else if (cls.archetype === "grep") grepCount++
    else if (cls.archetype === "glob") globCount++
    else if (cls.archetype === "kb") kbCount++
    totalDuration += tool.durationMs || 0
    if (tool.status === "running") hasRunning = true
  }

  const parts: string[] = []
  if (readCount > 0) parts.push(t("tools.exploredFiles", { count: readCount }))
  if (grepCount > 0) parts.push(t("tools.exploredSearches", { count: grepCount }))
  if (globCount > 0) parts.push(t("tools.exploredGlobs", { count: globCount }))
  if (kbCount > 0) parts.push(t("tools.exploredKb", { count: kbCount }))

  const summaryText = t("tools.exploredGroup", {
    parts: parts.length > 0 ? parts.join(" · ") : t("tools.exploredFiles", { count: tools.length }),
  })

  return (
    <div className="my-0.5">
      <button
        type="button"
        data-testid="exploration-group-toggle"
        aria-expanded={open}
        onClick={() => setOpen((v) => !v)}
        className={cn(
          "group flex w-full items-center gap-1.5 rounded-lg px-1.5 py-[3px] text-left text-[12.5px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer",
        )}
      >
        {hasRunning ? (
          <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" />
        ) : open ? (
          <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        ) : (
          <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        )}
        <Compass className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        <span className="min-w-0 flex-1 truncate">{summaryText}</span>
        {totalDuration > 0 && !hasRunning && (
          <span className="shrink-0 font-mono text-[11px] tabular-nums text-[var(--ai4j-text-dim)]">
            {formatDuration(totalDuration)}
          </span>
        )}
      </button>

      {open && (
        <div className="mt-0.5 ml-3 border-l border-[var(--ai4j-border-subtle)] pl-2.5 space-y-0.5">
          {tools.map((tool) => (
            <div key={tool.id}>{renderTool(tool)}</div>
          ))}
        </div>
      )}
    </div>
  )
}

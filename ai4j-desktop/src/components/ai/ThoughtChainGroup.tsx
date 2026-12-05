import {
  CheckCircle2,
  ChevronDown,
  ChevronUp,
  Loader2,
  Sparkles,
} from "lucide-react"
import type { ReactNode } from "react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { ToolCallCard, type ChatProcessMode } from "@/components/ai/AgentBlocks"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Shimmer } from "@/components/ai/Shimmer"
import { WebSearchToolCard } from "@/components/ai/WebSearchToolCard"
import { cn, formatDuration } from "@/lib/utils"
import { isWebToolVerb, type ProcessTimelineItem } from "@/lib/webSearchParser"
import type { ChatToolCall } from "@/types"

function ThinkingSubStep({
  text,
  streaming,
  defaultOpen,
}: {
  text: string
  streaming: boolean
  defaultOpen: boolean
}) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(defaultOpen || streaming)
  const trimmed = text.trim()
  if (!trimmed) return null

  return (
    <div className="my-1">
      <button
        type="button"
        onClick={() => setOpen((v) => !v)}
        className="group flex w-full items-center gap-1.5 rounded-md px-1 py-[3px] text-left text-[12.5px] text-zinc-600 transition-colors hover:bg-zinc-100/75 hover:text-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800/55 dark:hover:text-zinc-100 cursor-pointer"
      >
        {streaming ? (
          <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-blue-500 dark:text-blue-400" />
        ) : (
          <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-zinc-400 dark:text-zinc-500" />
        )}
        {streaming ? (
          <Shimmer className="shrink-0 font-medium">
            {t("thoughtChain.thinkingContent")}
          </Shimmer>
        ) : (
          <span className="shrink-0 font-medium text-zinc-700 dark:text-zinc-200">
            {t("thoughtChain.thinkingContent")}
          </span>
        )}
        {open ? (
          <ChevronUp className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
        ) : (
          <ChevronDown className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
        )}
      </button>

      {open && (
        <div className="mt-1 mb-1.5 ml-[10px] border-l border-zinc-200/90 pl-3.5 text-[12.5px] leading-relaxed text-zinc-500 dark:border-zinc-700/75 dark:text-zinc-400">
          <MarkdownRenderer
            content={trimmed}
            streaming={streaming}
            className="text-[12.5px] leading-relaxed text-zinc-500 dark:text-zinc-400 [&_p]:my-1 [&_ul]:my-1 [&_ol]:my-1 [&_strong]:font-semibold [&_strong]:text-zinc-700 dark:[&_strong]:text-zinc-200"
          />
        </div>
      )}
    </div>
  )
}

export interface ThoughtChainGroupProps {
  items: ProcessTimelineItem[]
  hasThinking: boolean
  searchCount: number
  toolCount: number
  totalDurationMs: number
  hasError: boolean
  streaming?: boolean
  hasFollowingText?: boolean
  processMode?: ChatProcessMode
  renderPluginTool?: (tool: ChatToolCall) => ReactNode | null
  onOpenFile?: (
    path: string,
    opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean },
  ) => void
}

export function ThoughtChainGroup({
  items,
  hasThinking,
  searchCount,
  toolCount,
  totalDurationMs,
  hasError,
  streaming = false,
  hasFollowingText = false,
  processMode = "concise",
  renderPluginTool,
  onOpenFile,
}: ThoughtChainGroupProps) {
  const { t } = useTranslation()
  const isActivelyStreaming =
    streaming || items.some((step) => step.kind === "tool" && step.tool.status === "running")

  const shouldStartOpen =
    isActivelyStreaming ||
    processMode === "expanded" ||
    processMode === "detailed" ||
    !hasFollowingText

  const [open, setOpen] = useState(shouldStartOpen)
  const userToggledRef = useRef(false)
  const prevStreamingRef = useRef(isActivelyStreaming)

  useEffect(() => {
    const wasStreaming = prevStreamingRef.current
    prevStreamingRef.current = isActivelyStreaming
    if (userToggledRef.current) return
    if (isActivelyStreaming || processMode === "expanded" || processMode === "detailed") {
      setOpen(true)
      return
    }
    if (wasStreaming && !isActivelyStreaming && hasFollowingText) {
      setOpen(false)
    }
  }, [isActivelyStreaming, hasFollowingText, processMode])

  if (items.length === 0) return null

  const headerTitle = hasThinking
    ? isActivelyStreaming
      ? t("thoughtChain.thinkingLive")
      : t("thoughtChain.thinkingDone")
    : isActivelyStreaming
      ? t("thoughtChain.executingLive")
      : t("thoughtChain.executingDone")

  const metaParts: string[] = []
  if (searchCount > 0) {
    metaParts.push(t("thoughtChain.searchCountMeta", { count: searchCount }))
  } else if (toolCount > 0) {
    metaParts.push(t("thoughtChain.stepCountMeta", { count: toolCount }))
  }
  if (totalDurationMs > 0 && !isActivelyStreaming) {
    metaParts.push(formatDuration(totalDurationMs))
  }

  return (
    <div className="my-1">
      <button
        type="button"
        aria-expanded={open}
        aria-label={t("thoughtChain.toggleGroup")}
        onClick={() => {
          userToggledRef.current = true
          setOpen((v) => !v)
        }}
        className={cn(
          "group inline-flex max-w-full items-center gap-1.5 rounded-lg px-1.5 py-1 text-left text-[13px] transition-colors cursor-pointer",
          hasError
            ? "text-rose-700 hover:bg-rose-50/80 dark:text-rose-300 dark:hover:bg-rose-500/12"
            : "text-zinc-700 hover:bg-zinc-100/80 dark:text-zinc-200 dark:hover:bg-zinc-800/60",
        )}
      >
        {isActivelyStreaming && (
          <Sparkles className="h-3.5 w-3.5 shrink-0 animate-pulse text-blue-500 dark:text-blue-400" />
        )}
        {isActivelyStreaming ? (
          <Shimmer className="shrink-0 font-medium">{headerTitle}</Shimmer>
        ) : (
          <span className="shrink-0 font-medium">{headerTitle}</span>
        )}
        {metaParts.length > 0 && (
          <span className="truncate text-[11.5px] font-normal text-zinc-400 dark:text-zinc-500">
            · {metaParts.join(" · ")}
          </span>
        )}
        {open ? (
          <ChevronUp className="h-3.5 w-3.5 shrink-0 text-zinc-400 transition-transform" />
        ) : (
          <ChevronDown className="h-3.5 w-3.5 shrink-0 text-zinc-400 transition-transform" />
        )}
      </button>

      {open && (
        <div className="mt-1 space-y-1 pl-1">
          {items.map((step, idx) => {
            const isLastStep = idx === items.length - 1
            if (step.kind === "thinking") {
              return (
                <ThinkingSubStep
                  key={step.id}
                  text={step.text}
                  streaming={Boolean(streaming && isLastStep)}
                  defaultOpen
                />
              )
            }

            const pluginNode = renderPluginTool?.(step.tool)
            if (pluginNode) {
              return <div key={step.id}>{pluginNode}</div>
            }

            if (isWebToolVerb(step.tool.verb)) {
              return (
                <WebSearchToolCard
                  key={step.id}
                  tool={step.tool}
                  nested
                  processMode={processMode}
                />
              )
            }

            return (
              <ToolCallCard
                key={step.id}
                tool={step.tool}
                processMode={processMode}
                onOpenFile={onOpenFile}
              />
            )
          })}
        </div>
      )}
    </div>
  )
}

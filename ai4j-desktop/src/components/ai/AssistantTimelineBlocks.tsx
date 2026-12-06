import React from "react"
import { useTranslation } from "react-i18next"
import type { A2uiSurfaceState } from "@/a2ui/types"
import { A2uiSurfaceRenderer } from "@/components/a2ui/A2uiSurfaceRenderer"
import type { A2uiTurnCallbacks } from "@/components/a2ui/A2uiTurnSurfaces"
import {
  ContextInjectionBlock,
  ToolCallCard,
  type ChatProcessMode,
} from "@/components/ai/AgentBlocks"
import type { CitationSource } from "@/components/ai/CitationBlocks"
import { TurnImageGallery } from "@/components/ai/DeliverableCard"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Shimmer } from "@/components/ai/Shimmer"
import { ThoughtChainGroup } from "@/components/ai/ThoughtChainGroup"
import { WebSearchToolCard } from "@/components/ai/WebSearchToolCard"
import { isInternalHiddenContextSource } from "@/lib/studioGuards"
import { cn } from "@/lib/utils"
import { groupTimelineSegments, isWebToolVerb } from "@/lib/webSearchParser"
import { SlotKeyedView, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { ChatTimelineItem, ChatToolCall } from "@/types"
import type { KnowledgeCitationItem } from "@/types/knowledge"

export interface LightboxImageInfo {
  src: string
  name: string
  path?: string
  downloadUrl?: string
}

export const AssistantTimelineBlocks = React.memo(function AssistantTimelineBlocks({
  orderedTimeline,
  turnStreaming,
  hideEmptyStreamingIndicator = false,
  turnSources,
  knowledgeCitations,
  resolveKnowledgeMediaUrl,
  onOpenKnowledgeCitation,
  chatProcessMode,
  slotRegistry,
  sharedSlotProps,
  onDisablePlugin,
  onOpenFile,
  resolveRawFileUrl,
  onZoomImage,
  a2uiSurfacesById,
  a2uiCallbacks,
}: {
  orderedTimeline: ChatTimelineItem[]
  turnStreaming?: boolean
  hideEmptyStreamingIndicator?: boolean
  turnSources: CitationSource[]
  knowledgeCitations?: KnowledgeCitationItem[]
  resolveKnowledgeMediaUrl?: (url: string) => string
  onOpenKnowledgeCitation?: (citation: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void
  chatProcessMode: ChatProcessMode
  slotRegistry: UiSlotRegistry
  sharedSlotProps: Record<string, unknown>
  onDisablePlugin: (pluginId: string) => void
  onOpenFile: (
    path: string,
    opts?: {
      startLine?: number
      endLine?: number
      diffPatch?: string
      preferDiff?: boolean
      preferDownload?: boolean
    },
  ) => void
  resolveRawFileUrl: (path: string, download?: boolean) => string
  onZoomImage: (img: LightboxImageInfo) => void
  a2uiSurfacesById?: Record<string, A2uiSurfaceState>
  a2uiCallbacks?: A2uiTurnCallbacks
}) {
  const { t } = useTranslation()
  const timelineSegments = groupTimelineSegments(orderedTimeline)

  if (timelineSegments.length === 0) {
    if (!turnStreaming || hideEmptyStreamingIndicator) return null
    return (
      <div className="inline-flex items-center gap-2 py-1 text-[13px] text-zinc-400">
        <span className="h-1.5 w-1.5 animate-ping rounded-full bg-blue-500" />
        <Shimmer>{t("chatStream.thinkingAndExecuting")}</Shimmer>
      </div>
    )
  }

  const renderPluginTool = (tool: ChatToolCall) => {
    const custom = slotRegistry.getKeyed("chat.toolRenderer", tool.verb.toLowerCase())
    if (!custom) return null
    return (
      <SlotKeyedView
        entry={custom}
        slotId="chat.toolRenderer"
        props={{ ...sharedSlotProps, tool }}
        onDisablePlugin={onDisablePlugin}
        fallback={
          isWebToolVerb(tool.verb) ? (
            <WebSearchToolCard tool={tool} processMode={chatProcessMode} />
          ) : (
            <ToolCallCard tool={tool} processMode={chatProcessMode} onOpenFile={onOpenFile} />
          )
        }
      />
    )
  }

  return (
    <>
      {timelineSegments.map((seg, segIdx) => {
        const isLastSeg = segIdx === timelineSegments.length - 1
        const itemGap =
          segIdx === 0
            ? ""
            : seg.kind === "single" && (seg.item.kind === "media" || seg.item.kind === "a2ui")
              ? "mt-3"
              : "mt-2"

        if (seg.kind === "thought-chain") {
          const hasFollowingText = timelineSegments
            .slice(segIdx + 1)
            .some(
              (s) =>
                s.kind === "single" &&
                ((s.item.kind === "text" && s.item.text.trim().length > 0) || s.item.kind === "a2ui"),
            )
          return (
            <div key={seg.id} className={itemGap}>
              <ThoughtChainGroup
                items={seg.items}
                hasThinking={seg.hasThinking}
                searchCount={seg.searchCount}
                toolCount={seg.toolCount}
                totalDurationMs={seg.totalDurationMs}
                hasError={seg.hasError}
                streaming={Boolean(turnStreaming && isLastSeg)}
                hasFollowingText={hasFollowingText}
                processMode={chatProcessMode}
                renderPluginTool={renderPluginTool}
                onOpenFile={onOpenFile}
              />
            </div>
          )
        }

        const item = seg.item
        if (item.kind === "context") {
          if (isInternalHiddenContextSource(item.context.source)) return null
          return (
            <div key={item.id} className={itemGap}>
              <ContextInjectionBlock block={item.context} />
            </div>
          )
        }

        if (item.kind === "tool") {
          const pluginNode = renderPluginTool(item.tool)
          return (
            <div key={item.id} className={itemGap}>
              {pluginNode ??
                (isWebToolVerb(item.tool.verb) ? (
                  <WebSearchToolCard tool={item.tool} processMode={chatProcessMode} />
                ) : (
                  <ToolCallCard tool={item.tool} processMode={chatProcessMode} onOpenFile={onOpenFile} />
                ))}
            </div>
          )
        }

        if (item.kind === "media") {
          return (
            <div key={item.id} className={itemGap}>
              <TurnImageGallery
                items={[item.media]}
                resolveRawFileUrl={resolveRawFileUrl}
                onZoomImage={onZoomImage}
              />
            </div>
          )
        }

        if (item.kind === "a2ui") {
          const surface = a2uiSurfacesById?.[item.surfaceId]
          if (!surface || !a2uiCallbacks) return null
          return (
            <div key={item.id} className={itemGap}>
              <A2uiSurfaceRenderer
                surface={surface}
                defaultCollapsed={surface.state !== "active" && surface.state !== "streaming"}
                {...a2uiCallbacks}
                onOpenFile={(p) => onOpenFile(p)}
              />
            </div>
          )
        }

        if (item.kind === "steer") {
          return (
            <div
              key={item.id}
              data-steer-anchor={item.id}
              className={cn(itemGap, "flex flex-col items-end gap-1 py-1 scroll-mt-4")}
            >
              <div className="min-w-0 max-w-[82%] rounded-2xl border border-blue-200/80 bg-blue-50/75 px-3.5 py-2 text-[13.5px] leading-relaxed text-zinc-900 dark:border-blue-800/70 dark:bg-blue-500/12 dark:text-zinc-100">
                <div className="mb-1 flex items-center justify-between gap-3 text-[10.5px] font-medium text-blue-600 dark:text-blue-400">
                  <span>中途插话 · 已注入当前回合</span>
                  {item.timestamp && <span className="font-mono opacity-75">{item.timestamp}</span>}
                </div>
                <div className="whitespace-pre-wrap break-words [overflow-wrap:anywhere]">{item.text}</div>
              </div>
            </div>
          )
        }

        if (item.kind !== "text") return null

        return (
          <div key={item.id} className={itemGap}>
            <MarkdownRenderer
              content={item.text}
              sources={turnSources}
              knowledgeCitations={knowledgeCitations}
              resolveKnowledgeMediaUrl={resolveKnowledgeMediaUrl}
              onOpenKnowledgeCitation={onOpenKnowledgeCitation}
              streaming={Boolean(turnStreaming && isLastSeg)}
              resolveImageUrl={(src) => resolveRawFileUrl(src, false)}
              onOpenFile={onOpenFile}
              onImageClick={(info) =>
                onZoomImage({
                  ...info,
                  downloadUrl: info.path ? resolveRawFileUrl(info.path, true) : undefined,
                })
              }
            />
          </div>
        )
      })}
    </>
  )
})

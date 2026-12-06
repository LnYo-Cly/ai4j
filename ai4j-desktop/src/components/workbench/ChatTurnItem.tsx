import {
  Check,
  Copy,
  Database,
  RotateCcw,
  ThumbsDown,
  ThumbsUp,
} from "lucide-react"
import React, { useMemo } from "react"
import { useTranslation } from "react-i18next"
import type { A2uiSurfaceState } from "@/a2ui/types"
import { A2uiTurnSurfaces, type A2uiTurnCallbacks } from "@/components/a2ui/A2uiTurnSurfaces"
import type { ChatProcessMode } from "@/components/ai/AgentBlocks"
import {
  AssistantTimelineBlocks,
  type LightboxImageInfo,
} from "@/components/ai/AssistantTimelineBlocks"
import { extractTurnSources, SourcesBlock } from "@/components/ai/CitationBlocks"
import { ArtifactDeliverableCard } from "@/components/ai/DeliverableCard"
import { extractTurnChangedFiles, TurnChangedFilesCard } from "@/components/ai/TurnChangedFilesCard"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { CompactTurnRow, UserTurnRow } from "@/components/workbench/ChatTurnAuxiliary"
import { useStreamingTurnOverlay } from "@/hooks/useStreamingTurnOverlay"
import { partitionTurnA2uiSurfaces } from "@/lib/a2uiTimeline"
import {
  mergeTurnWithStreamingOverlay,
  type StreamingDeltaStore,
} from "@/lib/streamingDeltaBuffer"
import { cn, formatDuration, formatTokens } from "@/lib/utils"
import { SlotListView, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type {
  ChatTimelineItem,
  ChatTurn,
  ContextInjectionItem,
  DeliverableItem,
  ExternalAppTarget,
  SkillItem,
} from "@/types"
import type { KnowledgeCitationItem } from "@/types/knowledge"

export interface ChatTurnItemProps {
  turn: ChatTurn
  turnSpacingClass: string
  streamingStore: StreamingDeltaStore
  hasFollowingAssistant: boolean
  precedingUserPrompt: string
  inheritedContexts: ContextInjectionItem[]
  isLatestAssistant: boolean
  turnDeliverables: DeliverableItem[]
  expandedCompact: boolean
  copied: boolean
  usageOpen: boolean
  feedback?: "up" | "down"
  busy: boolean
  chatProcessMode: ChatProcessMode
  skillsByName: Map<string, SkillItem>
  slotRegistry: UiSlotRegistry
  sharedSlotProps: Record<string, unknown>
  onToggleCompact: (turnId: string) => void
  onCopyTurnText: (turnId: string, text: string, toastMsg: string) => void
  onRequestRewind: (target: { turnId: string; rawTurnId: string; userText: string }) => void
  onRequestFork: (target: { turnId: string; rawTurnId: string; userText: string }) => void
  onEditResend: (text: string) => void
  onRegenerate: (prompt: string) => void
  onContinueErrorTurn: () => void
  onToggleFeedback: (turnId: string, value: "up" | "down") => void
  onToggleUsage: (turnId: string) => void
  onDisablePlugin: (pluginId: string) => void
  onOpenWorkspaceFile: (
    path: string,
    opts?: {
      startLine?: number
      endLine?: number
      diffPatch?: string
      preferDiff?: boolean
      preferDownload?: boolean
    },
  ) => void
  onReviewChanges?: () => void
  onOpenInApp: (filePath: string, app: ExternalAppTarget, line?: number) => void
  resolveRawFileUrl: (path: string, download?: boolean) => string
  onZoomImage: (img: LightboxImageInfo) => void
  onPreviewDeliverable: (item: DeliverableItem) => void
  a2uiSurfaces?: A2uiSurfaceState[]
  a2uiCallbacks?: A2uiTurnCallbacks
  knowledgeCitations?: KnowledgeCitationItem[]
  resolveKnowledgeMediaUrl?: (url: string) => string
  onOpenKnowledgeCitation?: (citation: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void
}

function buildOrderedTimeline(
  turn: ChatTurn,
  inheritedContexts: ContextInjectionItem[],
): ChatTimelineItem[] {
  const orderedTimeline: ChatTimelineItem[] = []
  if (turn.timeline && turn.timeline.length > 0) {
    for (const ctx of inheritedContexts) {
      const exists = turn.timeline.some(
        (item) =>
          item.kind === "context" &&
          item.context.source === ctx.source &&
          item.context.body === ctx.body,
      )
      if (!exists) {
        orderedTimeline.push({
          id: `${turn.id}-inh-ctx-${orderedTimeline.length}`,
          kind: "context",
          context: ctx,
        })
      }
    }
    orderedTimeline.push(...turn.timeline)
  } else {
    for (const ctx of inheritedContexts) {
      orderedTimeline.push({
        id: `${turn.id}-ctx-${orderedTimeline.length}`,
        kind: "context",
        context: ctx,
      })
    }
    if (turn.thinking) {
      orderedTimeline.push({
        id: `${turn.id}-thinking`,
        kind: "thinking",
        text: turn.thinking,
      })
    }
    for (const tool of turn.tools || []) {
      orderedTimeline.push({
        id: tool.id,
        kind: "tool",
        tool,
      })
    }
    for (const media of turn.media || []) {
      orderedTimeline.push({
        id: `media-${media.id}`,
        kind: "media",
        media,
      })
    }
    if (turn.text) {
      orderedTimeline.push({
        id: `${turn.id}-text`,
        kind: "text",
        text: turn.text,
      })
    }
  }
  return orderedTimeline
}

/**
 * Memoized single-turn renderer. Only the actively streaming assistant turn subscribes
 * to `streamingStore` via `useStreamingTurnOverlay`; historical turns stay frozen.
 */
export const ChatTurnItem = React.memo(function ChatTurnItem({
  turn,
  turnSpacingClass,
  streamingStore,
  hasFollowingAssistant,
  precedingUserPrompt,
  inheritedContexts,
  isLatestAssistant,
  turnDeliverables,
  expandedCompact,
  copied,
  usageOpen,
  feedback,
  busy,
  chatProcessMode,
  skillsByName,
  slotRegistry,
  sharedSlotProps,
  onToggleCompact,
  onCopyTurnText,
  onRequestRewind,
  onRequestFork,
  onEditResend,
  onRegenerate,
  onContinueErrorTurn,
  onToggleFeedback,
  onToggleUsage,
  onDisablePlugin,
  onOpenWorkspaceFile,
  onReviewChanges,
  onOpenInApp,
  resolveRawFileUrl,
  onZoomImage,
  onPreviewDeliverable,
  a2uiSurfaces,
  a2uiCallbacks,
  knowledgeCitations,
  resolveKnowledgeMediaUrl,
  onOpenKnowledgeCitation,
}: ChatTurnItemProps) {
  const { t } = useTranslation()
  const liveOverlay = useStreamingTurnOverlay(
    streamingStore,
    turn.role === "assistant" && turn.streaming ? turn.id : null,
  )

  const effectiveTurn = useMemo(
    () => (turn.role === "assistant" ? mergeTurnWithStreamingOverlay(turn, liveOverlay) : turn),
    [turn, liveOverlay],
  )

  const orderedTimeline = useMemo(
    () =>
      effectiveTurn.role === "assistant"
        ? buildOrderedTimeline(effectiveTurn, inheritedContexts)
        : [],
    [effectiveTurn, inheritedContexts],
  )
  const a2uiPartition = useMemo(
    () => partitionTurnA2uiSurfaces(orderedTimeline, a2uiSurfaces),
    [orderedTimeline, a2uiSurfaces],
  )
  const turnSources = useMemo(
    () => (effectiveTurn.role === "assistant" ? extractTurnSources(effectiveTurn) : []),
    [effectiveTurn],
  )
  const turnChangedFiles = useMemo(
    () =>
      effectiveTurn.role === "assistant" && !effectiveTurn.streaming
        ? extractTurnChangedFiles(effectiveTurn)
        : [],
    [effectiveTurn],
  )

  if (turn.role === "compact") {
    return (
      <CompactTurnRow
        turn={turn}
        turnSpacingClass={turnSpacingClass}
        expandedCompact={expandedCompact}
        onToggleCompact={onToggleCompact}
      />
    )
  }

  if (turn.role === "user") {
    return (
      <UserTurnRow
        turn={turn}
        turnSpacingClass={turnSpacingClass}
        hasFollowingAssistant={hasFollowingAssistant}
        copied={copied}
        busy={busy}
        skillsByName={skillsByName}
        slotRegistry={slotRegistry}
        sharedSlotProps={sharedSlotProps}
        onCopyTurnText={onCopyTurnText}
        onRequestRewind={onRequestRewind}
        onRequestFork={onRequestFork}
        onEditResend={onEditResend}
        onDisablePlugin={onDisablePlugin}
        onOpenWorkspaceFile={onOpenWorkspaceFile}
        resolveRawFileUrl={resolveRawFileUrl}
        onZoomImage={onZoomImage}
      />
    )
  }

  const tu = effectiveTurn.turnUsage
  const tuTotal = tu?.totalTokens ?? 0
  const tuProviderModel = [tu?.provider, tu?.model].filter(Boolean).join("/")

  return (
    <div className={cn(turnSpacingClass, "group")}>
      <AssistantTimelineBlocks
        orderedTimeline={orderedTimeline}
        turnStreaming={effectiveTurn.streaming}
        hideEmptyStreamingIndicator={busy}
        turnSources={turnSources}
        knowledgeCitations={knowledgeCitations}
        resolveKnowledgeMediaUrl={resolveKnowledgeMediaUrl}
        onOpenKnowledgeCitation={onOpenKnowledgeCitation}
        chatProcessMode={chatProcessMode}
        slotRegistry={slotRegistry}
        sharedSlotProps={sharedSlotProps}
        onDisablePlugin={onDisablePlugin}
        onOpenFile={onOpenWorkspaceFile}
        resolveRawFileUrl={resolveRawFileUrl}
        onZoomImage={onZoomImage}
        a2uiSurfacesById={a2uiPartition.byId}
        a2uiCallbacks={a2uiCallbacks}
      />

      {a2uiCallbacks && a2uiPartition.unplaced.length > 0 && (
        <A2uiTurnSurfaces
          surfaces={a2uiPartition.unplaced}
          {...a2uiCallbacks}
          onOpenFile={(p) => onOpenWorkspaceFile(p)}
        />
      )}

      {!effectiveTurn.streaming && turnSources.length > 0 && (
        <div className="mt-3.5">
          <SourcesBlock sources={turnSources} onOpenFile={(p) => onOpenWorkspaceFile(p)} />
        </div>
      )}

      {!effectiveTurn.streaming && turnChangedFiles.length > 0 && (
        <div className="mt-3.5">
          <TurnChangedFilesCard
            files={turnChangedFiles}
            onOpenInApp={onOpenInApp}
            onOpenFileDiff={(item) =>
              onOpenWorkspaceFile(item.path, {
                diffPatch: item.patch,
                preferDiff: true,
              })
            }
            onReviewAll={(allFiles) => {
              if (onReviewChanges) {
                onReviewChanges()
                return
              }
              const first = allFiles[0]
              if (first) {
                onOpenWorkspaceFile(first.path, {
                  diffPatch: first.patch,
                  preferDiff: true,
                })
              }
            }}
          />
        </div>
      )}

      {!effectiveTurn.streaming && turnDeliverables.length > 0 && (
        <div className="mt-3.5 flex flex-wrap gap-2.5">
          {turnDeliverables.map((d) => (
            <ArtifactDeliverableCard
              key={d.id}
              deliverable={d}
              resolveRawFileUrl={resolveRawFileUrl}
              onPreview={onPreviewDeliverable}
            />
          ))}
        </div>
      )}

      {effectiveTurn.error && !effectiveTurn.streaming && (
        <div className="mt-1.5 flex items-center gap-2 text-xs text-[var(--ai4j-danger)]">
          <span className="truncate">{effectiveTurn.error}</span>
          <button
            type="button"
            onClick={onContinueErrorTurn}
            className="shrink-0 rounded-md border border-rose-500/30 bg-[var(--ai4j-danger-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ai4j-danger)] hover:opacity-85 cursor-pointer"
          >
            {t("turnActions.continueGenerating")}
          </button>
        </div>
      )}

      {!effectiveTurn.streaming && (effectiveTurn.text || precedingUserPrompt || tuTotal > 0) && (
        <div
          className={cn(
            "mt-1.5 -ml-2 flex flex-wrap items-center gap-0.5 transition-opacity",
            usageOpen
              ? "opacity-100"
              : isLatestAssistant
                ? "opacity-75 group-hover:opacity-100 focus-within:opacity-100"
                : "opacity-0 group-hover:opacity-100 focus-within:opacity-100",
          )}
        >
          {effectiveTurn.text && (
            <button
              type="button"
              onClick={() => onCopyTurnText(effectiveTurn.id, effectiveTurn.text, t("turnActions.copiedAnswer"))}
              className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              {copied ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <Copy className="h-3.5 w-3.5" />}
              <span>{copied ? t("turnActions.copied") : t("turnActions.copyFull")}</span>
            </button>
          )}
          {precedingUserPrompt && (
            <button
              type="button"
              disabled={busy}
              onClick={() => onRegenerate(precedingUserPrompt)}
              className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-40 cursor-pointer"
            >
              <RotateCcw className="h-3.5 w-3.5" />
              <span>{t("turnActions.regenerate")}</span>
            </button>
          )}
          <button
            type="button"
            title={t("turnActions.helpful")}
            aria-label={t("turnActions.thumbsUp")}
            aria-pressed={feedback === "up"}
            onClick={() => onToggleFeedback(effectiveTurn.id, "up")}
            className={cn(
              "inline-flex h-7 w-7 items-center justify-center rounded-md transition-colors cursor-pointer",
              feedback === "up"
                ? "bg-emerald-500/15 text-emerald-600 dark:text-emerald-400"
                : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <ThumbsUp className="h-3.5 w-3.5" />
          </button>
          <button
            type="button"
            title={t("turnActions.needsWork")}
            aria-label={t("turnActions.thumbsDown")}
            aria-pressed={feedback === "down"}
            onClick={() => onToggleFeedback(effectiveTurn.id, "down")}
            className={cn(
              "inline-flex h-7 w-7 items-center justify-center rounded-md transition-colors cursor-pointer",
              feedback === "down"
                ? "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]"
                : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <ThumbsDown className="h-3.5 w-3.5" />
          </button>

          {tuTotal > 0 && (
            <Popover
              open={usageOpen}
              onOpenChange={(next) => {
                if (next !== usageOpen) onToggleUsage(effectiveTurn.id)
              }}
            >
              <PopoverTrigger asChild>
                <button
                  type="button"
                  data-turn-usage-popover
                  className={cn(
                    "inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] transition-colors cursor-pointer",
                    usageOpen
                      ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                      : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                  )}
                >
                  <Database className="h-3.5 w-3.5" />
                  <span className="font-mono">
                    {t("turnActions.usagePill", { tokens: formatTokens(tuTotal) })}
                  </span>
                </button>
              </PopoverTrigger>
              <PopoverContent
                data-turn-usage-popover
                side="top"
                align="start"
                sideOffset={8}
                className="w-[280px] rounded-2xl p-3.5 text-[12px]"
              >
                <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] pb-2">
                  <span className="font-medium text-[var(--ai4j-text-primary)]">
                    {t("turnActions.usageTitle")}
                  </span>
                  <span className="font-mono font-semibold text-[var(--ai4j-text-primary)]">
                    {Math.round(tuTotal).toLocaleString("en-US")} tok
                  </span>
                </div>
                <div className="mt-2 space-y-1.5 text-[11.5px]">
                  {tuProviderModel && (
                    <div className="flex items-center justify-between gap-2">
                      <span className="shrink-0 text-[var(--ai4j-text-muted)]">
                        {t("turnActions.providerModel")}
                      </span>
                      <span className="min-w-0 truncate font-mono text-[var(--ai4j-text-primary)]">
                        {tuProviderModel}
                      </span>
                    </div>
                  )}
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-[var(--ai4j-text-muted)]">{t("turnActions.uncachedInput")}</span>
                    <span className="font-mono text-[var(--ai4j-text-primary)]">
                      {Math.round(
                        tu?.uncachedInputTokens ??
                          Math.max(0, (tu?.inputTokens ?? 0) - (tu?.cacheReadTokens ?? 0)),
                      ).toLocaleString("en-US")}{" "}
                      tok
                    </span>
                  </div>
                  {(tu?.cacheReadTokens ?? 0) > 0 && (
                    <div className="flex items-center justify-between gap-2">
                      <span className="text-[var(--ai4j-text-muted)]">{t("turnActions.cacheRead")}</span>
                      <span className="font-mono text-emerald-600 dark:text-emerald-400">
                        {Math.round(tu?.cacheReadTokens ?? 0).toLocaleString("en-US")} tok
                      </span>
                    </div>
                  )}
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-[var(--ai4j-text-muted)]">{t("turnActions.output")}</span>
                    <span className="font-mono text-[var(--ai4j-text-primary)]">
                      {Math.round(tu?.outputTokens ?? 0).toLocaleString("en-US")} tok
                    </span>
                  </div>
                  {(tu?.durationMs ?? 0) > 0 && (
                    <div className="flex items-center justify-between gap-2">
                      <span className="text-[var(--ai4j-text-muted)]">{t("turnActions.duration")}</span>
                      <span className="font-mono text-[var(--ai4j-text-primary)]">
                        {formatDuration(tu?.durationMs)}
                      </span>
                    </div>
                  )}
                </div>
              </PopoverContent>
            </Popover>
          )}

          <SlotListView
            registry={slotRegistry}
            slotId="message.assistant.actions"
            props={{ ...sharedSlotProps, turn: effectiveTurn, text: effectiveTurn.text }}
            compact
            onDisablePlugin={onDisablePlugin}
          />

          {effectiveTurn.timestamp && (
            <span className="ml-1 font-mono text-[11px] text-[var(--ai4j-text-dim)]">
              {effectiveTurn.timestamp}
            </span>
          )}
        </div>
      )}
    </div>
  )
})

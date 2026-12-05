import { Loader2, Sparkles } from "lucide-react"
import React, { useMemo } from "react"
import { useTranslation } from "react-i18next"
import { Shimmer } from "@/components/ai/Shimmer"
import { useStreamingTurnOverlay } from "@/hooks/useStreamingTurnOverlay"
import {
  deriveActiveTurnPhase,
  findActiveStreamingAssistantTurn,
  shouldShowActiveTurnStatusBar,
  type ActiveTurnPhase,
} from "@/lib/activeTurnPhase"
import type { StreamingDeltaStore } from "@/lib/streamingDeltaBuffer"
import type { ChatTurn } from "@/types"

export interface ActiveTurnStatusBarViewProps {
  phase: ActiveTurnPhase
  busyElapsedSec: number
}

export function ActiveTurnStatusBarView({
  phase,
  busyElapsedSec,
}: ActiveTurnStatusBarViewProps) {
  const { t } = useTranslation()

  if (!shouldShowActiveTurnStatusBar(phase)) {
    return null
  }

  const safeSec = Math.max(0, Math.floor(busyElapsedSec))
  const elapsed =
    safeSec >= 60
      ? t("chatStream.elapsedMinutesSeconds", {
          minutes: Math.floor(safeSec / 60),
          seconds: safeSec % 60,
        })
      : t("chatStream.elapsedSeconds", { seconds: safeSec })

  const label =
    phase === "executing-tool"
      ? t("chatStream.executingTool", { elapsed })
      : phase === "thinking"
        ? t("chatStream.thinking", { elapsed })
        : phase === "synthesizing"
          ? t("chatStream.synthesizing", { elapsed })
          : t("chatStream.waiting", { elapsed })

  const isToolSpinning = phase === "executing-tool"

  return (
    <div
      data-testid="active-turn-status-bar"
      data-phase={phase}
      className="flex items-center gap-2 pt-1.5 text-[12.5px] font-medium text-blue-600 dark:text-blue-400"
    >
      {isToolSpinning ? (
        <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin" />
      ) : (
        <Sparkles className="h-3.5 w-3.5 shrink-0 animate-pulse" />
      )}
      <Shimmer variant="blue" duration={2.1}>
        {label}
      </Shimmer>
    </div>
  )
}

export interface ActiveTurnStatusBarProps {
  turns: ChatTurn[]
  streamingStore: StreamingDeltaStore
  busy: boolean
  busyElapsedSec: number
  hasRetry: boolean
}

/**
 * Isolated subscriber to the active streaming turn overlay so `ChatMessageStream` and
 * `App.tsx` never re-render per token while keeping exploration/execution status accurate
 * across waiting -> thinking -> executing-tool -> synthesizing -> streaming-text transitions.
 */
export const ActiveTurnStatusBar = React.memo(function ActiveTurnStatusBar({
  turns,
  streamingStore,
  busy,
  busyElapsedSec,
  hasRetry,
}: ActiveTurnStatusBarProps) {
  const activeTurnId = useMemo(
    () => (busy && !hasRetry ? findActiveStreamingAssistantTurn(turns)?.id ?? null : null),
    [turns, busy, hasRetry],
  )
  const liveOverlay = useStreamingTurnOverlay(streamingStore, activeTurnId)

  const { phase } = useMemo(
    () => deriveActiveTurnPhase(turns, liveOverlay, busy, hasRetry),
    [turns, liveOverlay, busy, hasRetry],
  )

  return <ActiveTurnStatusBarView phase={phase} busyElapsedSec={busyElapsedSec} />
})

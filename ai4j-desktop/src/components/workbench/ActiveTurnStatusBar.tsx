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
import { classifyToolArchetype } from "@/lib/toolParsers"
import type { ChatTurn } from "@/types"

export interface ActiveTurnStatusBarViewProps {
  phase: ActiveTurnPhase
  busyElapsedSec: number
  activeToolLabel?: string | null
}

export function ActiveTurnStatusBarView({
  phase,
  busyElapsedSec,
  activeToolLabel,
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
      ? activeToolLabel
        ? `${activeToolLabel} (${elapsed})`
        : t("chatStream.executingTool", { elapsed })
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
      className="flex items-center gap-2 pt-1.5 text-[12.5px] font-medium text-[var(--ai4j-accent)]"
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

export const ActiveTurnStatusBar = React.memo(function ActiveTurnStatusBar({
  turns,
  streamingStore,
  busy,
  busyElapsedSec,
  hasRetry,
}: ActiveTurnStatusBarProps) {
  const { t } = useTranslation()
  const activeTurn = useMemo(
    () => (busy && !hasRetry ? findActiveStreamingAssistantTurn(turns) : null),
    [turns, busy, hasRetry],
  )
  const activeTurnId = activeTurn?.id ?? null
  const liveOverlay = useStreamingTurnOverlay(streamingStore, activeTurnId)

  const { phase } = useMemo(
    () => deriveActiveTurnPhase(turns, liveOverlay, busy, hasRetry),
    [turns, liveOverlay, busy, hasRetry],
  )

  const activeToolLabel = useMemo(() => {
    if (phase !== "executing-tool" || !activeTurn) return null
    const candidates = [
      ...(activeTurn.timeline || []).filter((i) => i.kind === "tool").map((i) => i.tool),
      ...(activeTurn.tools || []),
    ]
    for (let i = candidates.length - 1; i >= 0; i--) {
      const tool = candidates[i]
      if (tool?.status === "running") {
        const cls = classifyToolArchetype(tool.verb, tool.rawName)
        const verb = cls.verbKey ? t(cls.verbKey) : tool.verb
        const target = (tool.target || "").trim()
        return target
          ? t("tools.runningToolWithTarget", { verb, target: target.slice(0, 44) })
          : t("tools.runningTool", { verb })
      }
    }
    return null
  }, [phase, activeTurn, t])

  return (
    <ActiveTurnStatusBarView
      phase={phase}
      busyElapsedSec={busyElapsedSec}
      activeToolLabel={activeToolLabel}
    />
  )
})

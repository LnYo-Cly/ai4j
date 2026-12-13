import { Loader2, Sparkles } from "lucide-react"
import React, { useMemo } from "react"
import { useTranslation } from "react-i18next"
import { Shimmer } from "@/components/ai/Shimmer"
import { useLiveElapsedSec } from "@/hooks/useLiveElapsedSec"
import { useStreamingTurnOverlay } from "@/hooks/useStreamingTurnOverlay"
import { deriveActiveTurnPhase, findActiveStreamingAssistantTurn, shouldShowActiveTurnStatusBar, type ActiveTurnPhase } from "@/lib/activeTurnPhase"
import type { StreamingDeltaStore } from "@/lib/streamingDeltaBuffer"
import { classifyToolArchetype } from "@/lib/toolParsers"
import type { ChatTurn } from "@/types"

export interface ActiveTurnStatusBarViewProps { phase: ActiveTurnPhase; busyElapsedSec: number; activeToolLabel?: string | null }
export interface ActiveTurnStatusBarProps { turns: ChatTurn[]; streamingStore: StreamingDeltaStore; busy: boolean; busyElapsedSec: number; hasRetry: boolean }

const PHASE_KEYS: Partial<Record<ActiveTurnPhase, string>> = {
  "executing-tool": "chatStream.executingTool",
  thinking: "chatStream.thinking",
  synthesizing: "chatStream.synthesizing",
}

export function ActiveTurnStatusBarView({ phase, busyElapsedSec, activeToolLabel }: ActiveTurnStatusBarViewProps) {
  const { t } = useTranslation()
  if (!shouldShowActiveTurnStatusBar(phase)) return null
  const safeSec = Math.max(0, Math.floor(busyElapsedSec))
  const elapsed = safeSec >= 60 ? t("chatStream.elapsedMinutesSeconds", { minutes: Math.floor(safeSec / 60), seconds: safeSec % 60 }) : t("chatStream.elapsedSeconds", { seconds: safeSec })
  const label = phase === "executing-tool" && activeToolLabel ? `${activeToolLabel} (${elapsed})` : t(PHASE_KEYS[phase] ?? "chatStream.waiting", { elapsed })
  return (
    <div data-testid="active-turn-status-bar" data-phase={phase} className="flex items-center gap-2 pt-1.5 text-[12px] font-medium text-[var(--ai4j-accent)]">
      {phase === "executing-tool" ? <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin" /> : <Sparkles className="h-3.5 w-3.5 shrink-0 animate-pulse" />}
      <Shimmer variant="blue" duration={2.1}>{label}</Shimmer>
    </div>
  )
}

export const ActiveTurnStatusBar = React.memo(function ActiveTurnStatusBar({ turns, streamingStore, busy, busyElapsedSec, hasRetry }: ActiveTurnStatusBarProps) {
  const { t } = useTranslation()
  const activeTurn = useMemo(() => (busy && !hasRetry ? findActiveStreamingAssistantTurn(turns) : null), [turns, busy, hasRetry])
  const liveOverlay = useStreamingTurnOverlay(streamingStore, activeTurn?.id ?? null)
  const { phase } = useMemo(() => deriveActiveTurnPhase(turns, liveOverlay, busy, hasRetry), [turns, liveOverlay, busy, hasRetry])
  const activeToolLabel = useMemo(() => {
    if (phase !== "executing-tool" || !activeTurn) return null
    const running = [...(activeTurn.timeline || []).filter((i) => i.kind === "tool").map((i) => i.tool), ...(activeTurn.tools || [])].reverse().find((tool) => tool?.status === "running")
    if (!running) return null
    const cls = classifyToolArchetype(running.verb, running.rawName)
    const verb = cls.verbKey ? t(cls.verbKey) : running.verb
    const target = (running.target || "").trim()
    return target ? t("tools.runningToolWithTarget", { verb, target: target.slice(0, 44) }) : t("tools.runningTool", { verb })
  }, [phase, activeTurn, t])
  const liveElapsedSec = useLiveElapsedSec(busy && !hasRetry, busyElapsedSec)
  return <ActiveTurnStatusBarView phase={phase} busyElapsedSec={liveElapsedSec} activeToolLabel={activeToolLabel} />
})

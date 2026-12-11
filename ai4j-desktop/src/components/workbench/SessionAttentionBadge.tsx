import { Archive, GitBranch, Pin } from "lucide-react"
import { useTranslation } from "react-i18next"
import type { SessionAttentionLevel, WorkspaceAttentionSummary } from "@/lib/sessionAttention"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { SessionRoutingState } from "@/lib/workerRouting"

export function SessionStructureIcon({ isForked, pinned, archived }: { isForked: boolean; pinned?: boolean; archived?: boolean }) {
  if (isForked) return <GitBranch className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
  if (pinned && !archived) return <Pin className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
  if (archived) return <Archive className="h-3 w-3 shrink-0 opacity-60" />
  return null
}

export function SessionRowStatus({
  sessionId, level, route, updatedAt,
}: {
  sessionId: string
  level: SessionAttentionLevel
  route?: SessionRoutingState
  updatedAt?: number
}) {
  const { t } = useTranslation()
  const needsAttention = Boolean(route?.hasPendingDecision) || level === "awaiting_approval" || level === "awaiting_question"
  if (needsAttention) {
    const pendingLabel = route?.hasPendingDecision
      ? t("overviewPanel.sessionNeedsYou", { count: route.pendingCount })
      : t(level === "awaiting_approval" ? "sessionAttention.awaitingApproval" : "sessionAttention.awaitingQuestion")
    const title = route?.hasPendingDecision && route.hasRunningWorker
      ? `${pendingLabel} · ${t("overviewPanel.sessionWorkerRunning", { count: route.runningCount })}`
      : pendingLabel
    return (
      <span
        data-testid={route?.hasPendingDecision ? `session-route-pending-${sessionId}` : undefined}
        data-session-route={route?.hasPendingDecision ? "pending" : undefined}
        data-attention-level={!route?.hasPendingDecision ? level : undefined}
        title={title}
        aria-label={title}
        className="shrink-0 text-[10px] leading-none text-amber-500 group-hover:hidden"
      >
        ●
      </span>
    )
  }
  if (route?.hasRunningWorker || level === "running") {
    const label = route?.hasRunningWorker
      ? t("overviewPanel.sessionWorkerRunning", { count: route.runningCount })
      : t("sessionAttention.running")
    return (
      <span
        data-testid={route?.hasRunningWorker ? `session-route-running-${sessionId}` : undefined}
        data-session-route={route?.hasRunningWorker ? "running" : undefined}
        data-attention-level={!route?.hasRunningWorker ? "running" : undefined}
        title={label}
        aria-label={label}
        className="inline-block shrink-0 animate-spin text-[11px] leading-none text-emerald-600 group-hover:hidden dark:text-emerald-400"
      >
        ◐
      </span>
    )
  }
  if (level === "completed_unread") {
    const label = t("sessionAttention.completedUnread")
    return (
      <span
        data-attention-level="completed_unread"
        title={label}
        aria-label={label}
        className="h-1.5 w-1.5 shrink-0 rounded-full bg-sky-500/85 group-hover:hidden dark:bg-sky-400"
      />
    )
  }
  return (
    <span className="shrink-0 text-[10.5px] text-[var(--ai4j-text-dim)] transition-opacity group-hover:hidden">
      {formatRelativeTime(updatedAt)}
    </span>
  )
}

export function WorkspaceAttentionIndicator({
  summary, fallbackRunning, expanded = false,
}: {
  summary?: WorkspaceAttentionSummary | null
  fallbackRunning?: boolean
  expanded?: boolean
}) {
  const { t } = useTranslation()
  if (expanded) return null
  const highest = summary?.highestLevel ?? (fallbackRunning ? "running" : "idle")
  if (highest === "awaiting_approval" || highest === "awaiting_question") {
    return (
      <span
        data-workspace-attention="awaiting"
        title={t("sessionAttention.workspaceAwaitingTooltip", { count: summary?.awaitingCount ?? 1 })}
        className="h-1.5 w-1.5 shrink-0 rounded-full bg-amber-500"
      />
    )
  }
  if (highest === "running" || fallbackRunning) {
    return (
      <span
        data-workspace-attention="running"
        title={t("sessionAttention.running")}
        className={cn("h-1.5 w-1.5 shrink-0 animate-pulse rounded-full bg-emerald-500/85")}
      />
    )
  }
  if (highest === "completed_unread") {
    return (
      <span
        data-workspace-attention="unread"
        title={t("sessionAttention.workspaceUnreadTooltip", { count: summary?.unreadCompletedCount ?? 1 })}
        className="h-1.5 w-1.5 shrink-0 rounded-full bg-sky-500/80 dark:bg-sky-400"
      />
    )
  }
  return null
}

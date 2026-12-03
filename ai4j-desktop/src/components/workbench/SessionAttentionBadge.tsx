import { Archive, GitBranch, Pin } from "lucide-react"
import { useTranslation } from "react-i18next"
import type {
  SessionAttentionLevel,
  WorkspaceAttentionSummary,
} from "@/lib/sessionAttention"
import { cn, formatRelativeTime } from "@/lib/utils"

export function SessionAttentionDot({
  level,
  isForked,
  pinned,
  archived,
  isActiveNav,
}: {
  level: SessionAttentionLevel
  isForked: boolean
  pinned?: boolean
  archived?: boolean
  isActiveNav: boolean
}) {
  const { t } = useTranslation()

  if (level === "awaiting_approval" || level === "awaiting_question") {
    const label =
      level === "awaiting_approval"
        ? t("sessionAttention.awaitingApproval")
        : t("sessionAttention.awaitingQuestion")
    return (
      <span
        data-attention-level={level}
        title={label}
        aria-label={label}
        className="relative flex h-2.5 w-2.5 items-center justify-center"
      >
        <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-amber-400/75" />
        <span className="relative inline-flex h-2 w-2 rounded-full bg-amber-500 shadow-[0_0_6px_rgba(245,158,11,0.75)]" />
      </span>
    )
  }

  if (level === "running") {
    return (
      <span
        data-attention-level="running"
        title={t("sessionAttention.running")}
        aria-label={t("sessionAttention.running")}
        className="h-2 w-2 animate-pulse rounded-full bg-blue-500 shadow-[0_0_6px_rgba(59,130,246,0.7)]"
      />
    )
  }

  if (level === "completed_unread") {
    return (
      <span
        data-attention-level="completed_unread"
        title={t("sessionAttention.completedUnread")}
        aria-label={t("sessionAttention.completedUnread")}
        className="h-2 w-2 rounded-full bg-sky-500 ring-2 ring-sky-500/25 dark:bg-sky-400 dark:ring-sky-400/25"
      />
    )
  }

  if (isForked) {
    return <GitBranch className="h-3 w-3 text-violet-500/80 dark:text-violet-400/80" />
  }
  if (pinned && !archived) {
    return <Pin className="h-3 w-3 text-zinc-400" />
  }
  if (archived) {
    return <Archive className="h-3 w-3 opacity-60" />
  }

  return (
    <span
      className={cn(
        "h-1.5 w-1.5 rounded-full transition-colors",
        isActiveNav
          ? "bg-blue-500"
          : "bg-transparent group-hover:bg-zinc-300 dark:group-hover:bg-zinc-600",
      )}
    />
  )
}

export function SessionAttentionMeta({
  level,
  updatedAt,
}: {
  level: SessionAttentionLevel
  updatedAt?: number
}) {
  const { t } = useTranslation()

  if (level === "awaiting_approval" || level === "awaiting_question") {
    return (
      <span className="shrink-0 rounded-full bg-amber-500/15 px-1.5 py-[1px] text-[10px] font-medium text-amber-700 transition-opacity group-hover:hidden dark:bg-amber-400/18 dark:text-amber-300">
        {level === "awaiting_approval"
          ? t("sessionAttention.awaitingApproval")
          : t("sessionAttention.awaitingQuestion")}
      </span>
    )
  }

  if (level === "running") {
    return (
      <span className="shrink-0 text-[10.5px] font-medium text-blue-600 transition-opacity group-hover:hidden dark:text-blue-400">
        {t("sessionAttention.running")}
      </span>
    )
  }

  if (level === "completed_unread") {
    return (
      <span className="shrink-0 rounded-full bg-sky-500/12 px-1.5 py-[1px] text-[10px] font-medium text-sky-700 transition-opacity group-hover:hidden dark:bg-sky-400/18 dark:text-sky-300">
        {t("sessionAttention.completedUnread")}
      </span>
    )
  }

  return (
    <span className="shrink-0 text-[10.5px] text-zinc-400 transition-opacity group-hover:hidden">
      {formatRelativeTime(updatedAt)}
    </span>
  )
}

export function WorkspaceAttentionIndicator({
  summary,
  fallbackRunning,
}: {
  summary?: WorkspaceAttentionSummary | null
  fallbackRunning?: boolean
}) {
  const { t } = useTranslation()
  const highest = summary?.highestLevel ?? (fallbackRunning ? "running" : "idle")

  if (highest === "awaiting_approval" || highest === "awaiting_question") {
    const count = summary?.awaitingCount ?? 1
    return (
      <span
        data-workspace-attention="awaiting"
        title={t("sessionAttention.workspaceAwaitingTooltip", { count })}
        className="relative flex h-2.5 w-2.5 shrink-0 items-center justify-center"
      >
        <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-amber-400/75" />
        <span className="relative inline-flex h-2 w-2 rounded-full bg-amber-500" />
      </span>
    )
  }

  if (highest === "running" || fallbackRunning) {
    return (
      <span
        data-workspace-attention="running"
        title={t("sessionAttention.running")}
        className="h-2 w-2 shrink-0 animate-pulse rounded-full bg-blue-500 shadow-[0_0_6px_rgba(59,130,246,0.65)]"
      />
    )
  }

  if (highest === "completed_unread") {
    const count = summary?.unreadCompletedCount ?? 1
    return (
      <span
        data-workspace-attention="unread"
        title={t("sessionAttention.workspaceUnreadTooltip", { count })}
        className="h-2 w-2 shrink-0 rounded-full bg-sky-500 dark:bg-sky-400"
      />
    )
  }

  return null
}

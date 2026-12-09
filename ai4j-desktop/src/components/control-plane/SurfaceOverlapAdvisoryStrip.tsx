import {
  AlertTriangle,
  ChevronDown,
  ChevronRight,
  FileCode2,
  Link2,
  Send,
} from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { cn } from "@/lib/utils"
import type { SurfaceOverlapAdvisory, SurfaceOverlapConfidence } from "@/types/surfaceOverlap"

export interface SurfaceOverlapAdvisoryStripProps {
  overlaps: SurfaceOverlapAdvisory[]
  truncated?: boolean
  cap?: number
  focusTaskId?: string | null
  compact?: boolean
  defaultExpanded?: boolean
  title?: string
  onAddDependsOn?: (
    fromTaskId: string,
    toTaskId: string,
    overlap: SurfaceOverlapAdvisory,
  ) => void | Promise<void>
  onSteerOverlap?: (overlap: SurfaceOverlapAdvisory) => void | Promise<void>
  onSelectTask?: (taskId: string) => void
  busyKey?: string | null
  testId?: string
  className?: string
}

const STATUS_PRIORITY: Record<string, number> = {
  IN_REVIEW: 5,
  ACTIVE: 4,
  WAITING: 3,
  BLOCKED: 2,
  PLANNED: 1,
}

export function splitOverlapPath(raw: string): { name: string; dir: string } {
  const norm = raw.replace(/\\/g, "/").replace(/\/+$/, "")
  const parts = norm.split("/").filter(Boolean)
  if (parts.length <= 1) return { name: norm, dir: "" }
  const name = parts[parts.length - 1]
  const dirParts = parts.slice(0, -1)
  const dir =
    dirParts.length <= 2
      ? dirParts.join("/")
      : `${dirParts[0]}/…/${dirParts[dirParts.length - 1]}`
  return { name, dir }
}

/**
 * Recommends which task should wait on the other so IN_REVIEW lands before ACTIVE/PLANNED.
 * Returns { waiterId, leaderId } meaning waiterId DEPENDS_ON leaderId.
 */
export function resolveRecommendedDependsOrder(ov: SurfaceOverlapAdvisory): {
  waiterId: string
  leaderId: string
} {
  const rankA = STATUS_PRIORITY[(ov.status ?? "").toUpperCase()] ?? 0
  const rankB = STATUS_PRIORITY[(ov.targetStatus ?? "").toUpperCase()] ?? 0
  if (rankB > rankA) {
    return { waiterId: ov.taskId, leaderId: ov.targetTaskId }
  }
  return { waiterId: ov.targetTaskId, leaderId: ov.taskId }
}

function confidenceDot(conf: SurfaceOverlapConfidence): string {
  if (conf === "high") return "bg-amber-500"
  if (conf === "medium") return "bg-blue-500"
  return "bg-[var(--ai4j-text-dim)]"
}

export function SurfaceOverlapAdvisoryStrip({
  overlaps,
  truncated = false,
  cap = 64,
  focusTaskId = null,
  compact = false,
  defaultExpanded = false,
  title,
  onAddDependsOn,
  onSteerOverlap,
  onSelectTask,
  busyKey = null,
  testId = "surface-overlap-strip",
  className,
}: SurfaceOverlapAdvisoryStripProps) {
  const { t } = useTranslation()
  const [expanded, setExpanded] = useState(defaultExpanded)
  const [showLow, setShowLow] = useState(false)

  const scoped = useMemo(() => {
    if (!focusTaskId) return overlaps
    return overlaps
      .filter((o) => o.taskId === focusTaskId || o.targetTaskId === focusTaskId)
      .map((o) =>
        o.targetTaskId === focusTaskId
          ? {
              ...o,
              taskId: o.targetTaskId,
              title: o.targetTitle,
              status: o.targetStatus,
              nodeId: o.targetNodeId,
              targetTaskId: o.taskId,
              targetTitle: o.title,
              targetStatus: o.status,
              targetNodeId: o.nodeId,
            }
          : o,
      )
  }, [overlaps, focusTaskId])

  const primaryOverlaps = useMemo(() => scoped.filter((o) => o.confidence !== "low"), [scoped])
  const lowOverlaps = useMemo(() => scoped.filter((o) => o.confidence === "low"), [scoped])

  if (scoped.length === 0 && !truncated) return null

  const statusText = (raw?: string | null) => {
    const key = (raw ?? "").toUpperCase()
    if (key === "IN_REVIEW") return t("overlap.statusInReview")
    if (key === "ACTIVE") return t("overlap.statusActive")
    if (key === "PLANNED") return t("overlap.statusPlanned")
    if (key === "BLOCKED") return t("overlap.statusBlocked")
    if (key === "WAITING") return t("overlap.statusWaiting")
    return raw || ""
  }

  const reasonText = (ov: SurfaceOverlapAdvisory) => {
    if (ov.source === "submit_bundle") return t("overlap.reasonSubmitBundle")
    if (ov.source === "worktree_dirty") return t("overlap.reasonWorktreeDirty")
    if (ov.source === "branch_diff") return t("overlap.reasonBranchDiff")
    if (ov.source === "token_hint") return t("overlap.reasonTokenHint")
    if (ov.confidence === "low") return t("overlap.reasonHotspot")
    if (ov.confidence === "medium") return t("overlap.reasonDirPrefix")
    return t("overlap.reasonActivePlan")
  }

  // ---- Compact Mode: Pre-Create Notice OR Right Task Drawer Section ----
  if (compact) {
    const isModalDraft = !focusTaskId
    return (
      <div
        data-testid={testId}
        role="region"
        aria-label={title || t("overlap.stripTitle")}
        className={cn(
          isModalDraft
            ? "rounded-lg border border-amber-400/45 bg-amber-500/[0.04] px-3 py-2 text-[11.5px]"
            : "rounded-xl border border-amber-500/30 bg-amber-500/[0.04] p-3 text-[12px]",
          className,
        )}
      >
        <div className="flex items-center justify-between gap-2">
          <div className="flex min-w-0 items-center gap-1.5 font-medium text-[var(--ai4j-text-primary)]">
            <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-amber-500" />
            <span className="truncate">
              {title || t("overlap.drawerOverlapHeading")}
            </span>
            <span className="shrink-0 text-[10.5px] font-normal text-[var(--ai4j-text-dim)]">
              · {t("overlap.advisoryOnly")}
            </span>
          </div>
        </div>

        <div className="mt-2 space-y-2">
          {scoped.map((ov, idx) => {
            const firstPath = ov.paths?.[0]
            const parsed = firstPath ? splitOverlapPath(firstPath) : null
            const { waiterId, leaderId } = resolveRecommendedDependsOrder(ov)
            const depBusy = busyKey === `dep:${waiterId}:${leaderId}`
            const steerBusy = busyKey === `steer:${ov.taskId}:${ov.targetTaskId}`

            if (isModalDraft) {
              return (
                <div
                  key={`${ov.targetTaskId}-${idx}`}
                  data-testid={`surface-overlap-item-${ov.taskId}-${ov.targetTaskId}`}
                  className="flex items-center justify-between gap-2 text-[11.5px]"
                >
                  <div className="flex min-w-0 items-center gap-1.5">
                    <span className="shrink-0 font-mono font-medium text-[var(--ai4j-text-primary)]">
                      {ov.targetTaskId}
                    </span>
                    {ov.targetTitle && (
                      <span className="truncate text-[var(--ai4j-text-muted)]">
                        {ov.targetTitle}
                      </span>
                    )}
                  </div>
                  {parsed && (
                    <span
                      title={firstPath}
                      className="shrink-0 rounded bg-[var(--ai4j-surface-1)] px-1.5 py-0.5 font-mono text-[10.5px] text-amber-700 dark:text-amber-300"
                    >
                      {parsed.name}
                    </span>
                  )}
                </div>
              )
            }

            return (
              <div
                key={`${ov.targetTaskId}-${idx}`}
                data-testid={`surface-overlap-item-${ov.taskId}-${ov.targetTaskId}`}
                className="space-y-1.5 rounded-lg bg-[var(--ai4j-surface-1)]/80 px-2.5 py-2"
              >
                <div className="flex items-center justify-between gap-2">
                  <div className="flex min-w-0 items-center gap-1.5">
                    <span className="font-mono text-[11.5px] font-medium text-[var(--ai4j-text-primary)]">
                      {ov.targetTaskId}
                    </span>
                    <span className="truncate text-[11.5px] text-[var(--ai4j-text-secondary)]">
                      {ov.targetTitle || ""}
                    </span>
                  </div>
                  <span className="shrink-0 text-[10.5px] text-[var(--ai4j-text-dim)]">
                    {[statusText(ov.targetStatus), ov.targetNodeId].filter(Boolean).join(" · ")}
                  </span>
                </div>
                {parsed && (
                  <div className="flex items-center gap-1.5 text-[11px]" title={firstPath}>
                    <FileCode2 className="h-3 w-3 shrink-0 text-amber-600 dark:text-amber-400" />
                    <span className="font-mono font-medium text-[var(--ai4j-text-primary)]">
                      {parsed.name}
                    </span>
                    {parsed.dir && (
                      <span className="truncate font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                        {parsed.dir}
                      </span>
                    )}
                  </div>
                )}
                {(onAddDependsOn || onSteerOverlap) && (
                  <div className="flex flex-wrap items-center justify-between gap-1.5 pt-0.5">
                    <span className="text-[10.5px] text-[var(--ai4j-text-dim)]">
                      {reasonText(ov)}
                    </span>
                    <div className="flex items-center gap-1">
                      {onAddDependsOn && (
                        <Button
                          size="sm"
                          variant="outline"
                          disabled={depBusy}
                          data-testid={`drawer-depends-on-${ov.taskId}-${ov.targetTaskId}`}
                          className="h-6 gap-1 px-2 text-[11px]"
                          onClick={() => void onAddDependsOn(waiterId, leaderId, ov)}
                        >
                          <Link2 className="h-3 w-3" />
                          <span>
                            {t("overlap.waitOrderBtn", {
                              waiter: waiterId,
                              leader: leaderId,
                            })}
                          </span>
                        </Button>
                      )}
                      {onSteerOverlap && (
                        <Button
                          size="sm"
                          variant="ghost"
                          disabled={steerBusy}
                          data-testid={`drawer-steer-${ov.taskId}-${ov.targetTaskId}`}
                          className="h-6 gap-1 px-2 text-[11px] text-[var(--ai4j-text-muted)]"
                          onClick={() => void onSteerOverlap(ov)}
                        >
                          <Send className="h-3 w-3" />
                          <span>{t("overlap.steerHint")}</span>
                        </Button>
                      )}
                    </div>
                  </div>
                )}
              </div>
            )
          })}
        </div>
      </div>
    )
  }

  // ---- Standard Mode: Ultra-Slim 1-Line Summary Bar (Collapsible Details) ----
  const lead = primaryOverlaps[0] ?? lowOverlaps[0]
  const leadPath = lead?.paths?.[0] ? splitOverlapPath(lead.paths[0]) : null

  const renderDetailRow = (ov: SurfaceOverlapAdvisory, idx: number) => {
    const { waiterId, leaderId } = resolveRecommendedDependsOrder(ov)
    const depBusy = busyKey === `dep:${waiterId}:${leaderId}`
    const steerBusy = busyKey === `steer:${ov.taskId}:${ov.targetTaskId}`
    const paths = ov.paths ?? []
    const parsedPaths = paths.slice(0, 2).map((p) => ({ raw: p, ...splitOverlapPath(p) }))
    const extraPaths = Math.max(0, paths.length - parsedPaths.length)

    return (
      <div
        key={`${ov.taskId}::${ov.targetTaskId}::${idx}`}
        data-testid={`surface-overlap-item-${ov.taskId}-${ov.targetTaskId}`}
        className="flex flex-wrap items-center justify-between gap-x-4 gap-y-2 py-2.5"
      >
        <div className="min-w-0 flex-1 space-y-1">
          <div className="flex flex-wrap items-center gap-1.5 text-[12px]">
            <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", confidenceDot(ov.confidence))} />
            {parsedPaths.map((fp) => (
              <span
                key={fp.raw}
                title={fp.raw}
                className="inline-flex items-baseline gap-1 font-mono"
              >
                <span className="font-semibold text-[var(--ai4j-text-primary)]">{fp.name}</span>
                {fp.dir && (
                  <span className="text-[10.5px] text-[var(--ai4j-text-dim)]">{fp.dir}</span>
                )}
              </span>
            ))}
            {extraPaths > 0 && (
              <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">+{extraPaths}</span>
            )}
            <span className="text-[11px] text-[var(--ai4j-text-muted)]">· {reasonText(ov)}</span>
          </div>

          <div className="flex flex-wrap items-center gap-x-4 gap-y-1 pl-3 text-[11.5px] text-[var(--ai4j-text-muted)]">
            <button
              type="button"
              onClick={() => onSelectTask?.(ov.taskId)}
              className={cn(
                "inline-flex max-w-[360px] items-center gap-1 text-left",
                onSelectTask && "cursor-pointer hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <span className="shrink-0 font-mono font-medium text-[var(--ai4j-text-primary)]">
                {ov.taskId}
              </span>
              <span className="shrink-0 text-[10.5px] text-[var(--ai4j-text-dim)]">
                ({[statusText(ov.status), ov.nodeId].filter(Boolean).join(" · ")})
              </span>
              {ov.title && <span className="truncate">{ov.title}</span>}
            </button>
            <button
              type="button"
              onClick={() => onSelectTask?.(ov.targetTaskId)}
              className={cn(
                "inline-flex max-w-[360px] items-center gap-1 text-left",
                onSelectTask && "cursor-pointer hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <span className="shrink-0 font-mono font-medium text-[var(--ai4j-text-primary)]">
                {ov.targetTaskId}
              </span>
              <span className="shrink-0 text-[10.5px] text-[var(--ai4j-text-dim)]">
                ({[statusText(ov.targetStatus), ov.targetNodeId].filter(Boolean).join(" · ")})
              </span>
              {ov.targetTitle && <span className="truncate">{ov.targetTitle}</span>}
            </button>
          </div>
        </div>

        <div className="flex shrink-0 items-center gap-1.5">
          {onAddDependsOn && (
            <Button
              size="sm"
              variant="outline"
              disabled={depBusy}
              title={t("overlap.waitOrderTooltip", {
                waiter: waiterId,
                leader: leaderId,
              })}
              data-testid={`overlap-depends-on-${ov.taskId}-${ov.targetTaskId}`}
              className="h-7 gap-1 px-2.5 text-[11px]"
              onClick={() => void onAddDependsOn(waiterId, leaderId, ov)}
            >
              <Link2 className="h-3 w-3" />
              <span>
                {t("overlap.waitOrderBtn", {
                  waiter: waiterId,
                  leader: leaderId,
                })}
              </span>
            </Button>
          )}
          {onSteerOverlap && (
            <Button
              size="sm"
              variant="ghost"
              disabled={steerBusy}
              data-testid={`overlap-steer-${ov.taskId}-${ov.targetTaskId}`}
              className="h-7 gap-1 px-2 text-[11px] text-[var(--ai4j-text-muted)]"
              onClick={() => void onSteerOverlap(ov)}
            >
              <Send className="h-3 w-3" />
              <span>{t("overlap.steerHint")}</span>
            </Button>
          )}
        </div>
      </div>
    )
  }

  return (
    <div
      data-testid={testId}
      role="region"
      aria-label={title || t("overlap.stripTitle")}
      className={cn(
        "rounded-2xl border border-amber-500/30 bg-[var(--ai4j-surface-elevated)] px-3.5",
        className,
      )}
    >
      {/* Razor-slim 36px 1-line summary bar */}
      <div className="flex items-center justify-between gap-3 py-2 text-[12px]">
        <div className="flex min-w-0 items-center gap-2">
          <span
            className={cn(
              "h-2 w-2 shrink-0 rounded-full",
              primaryOverlaps.length > 0 ? "bg-amber-500" : "bg-[var(--ai4j-text-dim)]",
            )}
          />
          <span className="shrink-0 font-medium text-[var(--ai4j-text-primary)]">
            {primaryOverlaps.length > 0
              ? t("overlap.compactSummary", { count: primaryOverlaps.length })
              : t("overlap.compactLowOnly", { count: lowOverlaps.length })}
          </span>
          {lead && leadPath && (
            <span className="hidden min-w-0 items-center gap-1 truncate text-[11.5px] text-[var(--ai4j-text-muted)] sm:inline-flex">
              <span>·</span>
              <span className="font-mono text-[var(--ai4j-text-secondary)]">{lead.taskId}</span>
              <span>/</span>
              <span className="font-mono text-[var(--ai4j-text-secondary)]">{lead.targetTaskId}</span>
              <span>{t("overlap.coEditingVerb")}</span>
              <code
                title={lead.paths?.[0]}
                className="truncate rounded bg-[var(--ai4j-surface-1)] px-1.5 py-0.5 font-mono text-[11px] text-amber-700 dark:text-amber-300"
              >
                {leadPath.name}
              </code>
            </span>
          )}
          {truncated && (
            <span
              data-testid="surface-overlap-truncated"
              className="inline-flex shrink-0 items-center gap-1 text-[11px] text-amber-700 dark:text-amber-300"
            >
              <AlertTriangle className="h-3 w-3" />
              {t("overlap.truncatedShort", { cap })}
            </span>
          )}
        </div>

        <div className="flex shrink-0 items-center gap-2">
          {primaryOverlaps.length > 0 && lowOverlaps.length > 0 && !expanded && (
            <span className="text-[11px] text-[var(--ai4j-text-dim)]">
              +{lowOverlaps.length} {t("overlap.lowShort")}
            </span>
          )}
          <button
            type="button"
            data-testid="surface-overlap-expand"
            onClick={() => setExpanded((v) => !v)}
            className="inline-flex cursor-pointer items-center gap-1 rounded-md px-2 py-0.5 text-[11.5px] font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-surface-1)] hover:text-[var(--ai4j-text-primary)]"
          >
            <span>
              {expanded ? t("overlap.collapseDetails") : t("overlap.expandDetails")}
            </span>
            {expanded ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
          </button>
        </div>
      </div>

      {/* On-demand expanded details panel */}
      {expanded && (
        <div
          data-testid="surface-overlap-details"
          className="border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/45 px-1"
        >
          <div className="divide-y divide-[var(--ai4j-border-subtle)] py-0.5">
            {primaryOverlaps.map((ov, i) => renderDetailRow(ov, i))}

            {lowOverlaps.length > 0 && (
              <div className="py-1.5">
                <button
                  type="button"
                  data-testid="surface-overlap-toggle-low"
                  onClick={() => setShowLow((prev) => !prev)}
                  className="inline-flex cursor-pointer items-center gap-1 text-[11px] text-[var(--ai4j-text-dim)] transition-colors hover:text-[var(--ai4j-text-primary)]"
                >
                  {showLow ? <ChevronDown className="h-3 w-3" /> : <ChevronRight className="h-3 w-3" />}
                  <span>{t("overlap.lowHotspotToggle", { count: lowOverlaps.length })}</span>
                </button>
                {showLow && (
                  <div className="mt-1 divide-y divide-[var(--ai4j-border-subtle)]">
                    {lowOverlaps.map((ov, i) => renderDetailRow(ov, primaryOverlaps.length + i))}
                  </div>
                )}
              </div>
            )}
          </div>
        </div>
      )}
    </div>
  )
}

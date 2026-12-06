import { ChevronDown, ChevronUp, Clock, Edit3, FileText, Folder, Globe, Hash, Loader2, Trash2, X } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { MemoryEntryItem, MemoryEntryType } from "@/types"

const TYPE_BADGE_VARIANT: Record<MemoryEntryType, "blue" | "amber" | "emerald" | "violet"> = {
  user: "blue",
  feedback: "amber",
  project: "emerald",
  reference: "violet",
}

function formatModifiedRelative(modified?: string): string {
  if (!modified) return ""
  const asNum = Number(modified)
  if (Number.isFinite(asNum) && asNum > 1_000_000_000) {
    return formatRelativeTime(asNum < 10_000_000_000 ? asNum * 1000 : asNum)
  }
  const parsed = Date.parse(modified)
  if (Number.isFinite(parsed)) return formatRelativeTime(parsed)
  return modified
}

export interface MemoryEntryCardProps {
  item: MemoryEntryItem
  connected: boolean
  expanded: boolean
  isConfirmingDelete: boolean
  isDeleting: boolean
  onToggleExpand: () => void
  onEdit: () => void
  onRequestDelete: () => void
  onCancelDelete: () => void
  onConfirmDelete: () => void
}

export function MemoryEntryCard({
  item,
  connected,
  expanded,
  isConfirmingDelete,
  isDeleting,
  onToggleExpand,
  onEdit,
  onRequestDelete,
  onCancelDelete,
  onConfirmDelete,
}: MemoryEntryCardProps) {
  const { t } = useTranslation()
  const relTime = formatModifiedRelative(item.modified)
  const bodyTrimmed = (item.body || "").trim()

  return (
    <div className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4 transition-colors hover:border-[var(--ai4j-border-strong)]">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="min-w-0 flex-1 space-y-1">
          <div className="flex flex-wrap items-center gap-2">
            <h3 className="text-[14px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
              {item.name}
            </h3>
            <Badge variant={TYPE_BADGE_VARIANT[item.type] || "default"}>{item.type}</Badge>
            <Badge variant={item.scope === "global" ? "sky" : "outline"}>
              {item.scope === "global" ? (
                <Globe className="h-2.5 w-2.5" />
              ) : (
                <Folder className="h-2.5 w-2.5" />
              )}
              <span>
                {item.scope === "global" ? t("memory.scopeGlobal") : t("memory.scopeProject")}
              </span>
            </Badge>
            {item.originSessionId && (
              <span
                title={`${t("memory.originSession")}: ${item.originSessionId}`}
                className="inline-flex items-center gap-1 rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-muted)]"
              >
                <Hash className="h-2.5 w-2.5 opacity-70" />
                <span>{item.originSessionId.slice(0, 12)}</span>
              </span>
            )}
          </div>

          {item.description && (
            <p className="text-[12.5px] leading-relaxed text-[var(--ai4j-text-secondary)]">
              {item.description}
            </p>
          )}
        </div>

        <div className="flex shrink-0 items-center gap-1.5">
          {relTime && (
            <span
              title={item.modified}
              className="mr-1 inline-flex items-center gap-1 text-[11px] text-[var(--ai4j-text-dim)]"
            >
              <Clock className="h-3 w-3" />
              <span>{relTime}</span>
            </span>
          )}
          <Button variant="ghost" size="sm" onClick={onEdit} disabled={!connected}>
            <Edit3 className="h-3.5 w-3.5" />
            <span>{t("memory.edit")}</span>
          </Button>
          {isConfirmingDelete ? (
            <div className="flex items-center gap-1">
              <Button
                variant="destructive"
                size="sm"
                disabled={isDeleting}
                onClick={onConfirmDelete}
                className="bg-[var(--ai4j-danger-soft)]"
              >
                {isDeleting ? (
                  <Loader2 className="h-3.5 w-3.5 animate-spin" />
                ) : (
                  <Trash2 className="h-3.5 w-3.5" />
                )}
                <span>{t("memory.confirmDelete")}</span>
              </Button>
              <Button
                variant="ghost"
                size="icon-sm"
                onClick={onCancelDelete}
                aria-label={t("common.cancel")}
              >
                <X className="h-3.5 w-3.5" />
              </Button>
            </div>
          ) : (
            <Button
              variant="ghost"
              size="icon-sm"
              disabled={!connected}
              onClick={onRequestDelete}
              title={t("common.delete")}
              aria-label={t("common.delete")}
              className="text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-danger)]"
            >
              <Trash2 className="h-3.5 w-3.5" />
            </Button>
          )}
        </div>
      </div>

      {bodyTrimmed && (
        <div className="mt-2.5 border-t border-[var(--ai4j-border-subtle)] pt-2.5">
          <div
            className={cn(
              "rounded-lg bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12.5px] leading-relaxed text-[var(--ai4j-text-secondary)] whitespace-pre-wrap",
              !expanded && "line-clamp-2",
            )}
          >
            {bodyTrimmed}
          </div>
          <div className="mt-1.5 flex flex-wrap items-center justify-between gap-2">
            <button
              type="button"
              onClick={onToggleExpand}
              className="inline-flex items-center gap-1 text-[11.5px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
            >
              {expanded ? (
                <>
                  <ChevronUp className="h-3.5 w-3.5" />
                  <span>{t("memory.collapseBody")}</span>
                </>
              ) : (
                <>
                  <ChevronDown className="h-3.5 w-3.5" />
                  <span>{t("memory.expandBody")}</span>
                </>
              )}
            </button>
            {expanded && (item.path || item.provenance) && (
              <div className="flex flex-wrap items-center gap-3 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                {item.provenance && <span>provenance: {item.provenance}</span>}
                {item.path && (
                  <span
                    className="inline-flex max-w-[360px] items-center gap-1 truncate"
                    title={item.path}
                  >
                    <FileText className="h-3 w-3 shrink-0" />
                    <span className="truncate">{item.path}</span>
                  </span>
                )}
              </div>
            )}
          </div>
        </div>
      )}
    </div>
  )
}

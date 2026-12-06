import { Database, Globe, Lock } from "lucide-react"
import { useEffect, useRef } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"
import type { DatasetView } from "@/types/knowledge"

export interface KnowledgeMentionPopupProps {
  query: string
  datasets: DatasetView[]
  mountedDatasetIds: string[]
  activeIndex: number
  onHoverIndex: (idx: number) => void
  onPick: (dataset: DatasetView) => void
}

function resolveMentionModeBadge(
  mode: string | null | undefined,
  t: (key: string) => string,
): string {
  const normalized = (mode || "").toUpperCase()
  if (normalized === "HYBRID") return t("knowledge.modes.hybrid")
  if (normalized === "DENSE_ONLY") return t("knowledge.modes.dense")
  return t("knowledge.modes.bm25")
}

export function KnowledgeMentionPopup({
  query,
  datasets,
  mountedDatasetIds,
  activeIndex,
  onHoverIndex,
  onPick,
}: KnowledgeMentionPopupProps) {
  const { t } = useTranslation()
  const itemRefs = useRef<Array<HTMLButtonElement | null>>([])

  useEffect(() => {
    const activeEl = itemRefs.current[activeIndex]
    if (activeEl && typeof activeEl.scrollIntoView === "function") {
      activeEl.scrollIntoView({ block: "nearest" })
    }
  }, [activeIndex, datasets.length])

  if (datasets.length === 0) return null

  const mountedSet = new Set(mountedDatasetIds)

  return (
    <div
      data-testid="knowledge-hash-popup"
      className="absolute bottom-full left-0 right-0 z-[110] mb-2 overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md"
    >
      <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-2 text-[11px] text-[var(--ai4j-text-muted)]">
        <span className="font-semibold text-[var(--ai4j-text-primary)]">
          {t("knowledge.chat.hashPopupTitle")}
          {query ? <span className="ml-1.5 font-mono text-[var(--ai4j-accent)]">#{query}</span> : null}
        </span>
        <span className="hidden sm:inline text-[10.5px] text-[var(--ai4j-text-dim)]">
          {t("knowledge.chat.hashPopupHint")}
        </span>
      </div>

      <div
        role="listbox"
        aria-label={t("knowledge.chat.hashPopupTitle")}
        className="max-h-56 overflow-y-auto p-1.5"
      >
        {datasets.map((ds, idx) => {
          const active = idx === activeIndex
          const mounted = mountedSet.has(ds.id)
          const modeLabel = resolveMentionModeBadge(ds.effectiveRetrievalMode, t)
          return (
            <button
              key={ds.id}
              ref={(el) => {
                itemRefs.current[idx] = el
              }}
              id={`kb-mention-option-${ds.id}`}
              type="button"
              role="option"
              aria-selected={active}
              onMouseEnter={() => onHoverIndex(idx)}
              onMouseDown={(e) => {
                e.preventDefault()
                onPick(ds)
              }}
              className={cn(
                "flex w-full items-center gap-2.5 rounded-xl px-2.5 py-2 text-left text-[12.5px] transition-colors cursor-pointer",
                active
                  ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]",
              )}
            >
              {ds.scope === "REMOTE" ? (
                <Globe className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
              ) : (
                <Database className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
              )}
              <div className="min-w-0 flex-1">
                <div className="flex items-center gap-1.5">
                  <span className="truncate font-medium text-[var(--ai4j-text-primary)]">
                    #{ds.name}
                  </span>
                  {ds.readOnly && <Lock className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />}
                  {mounted && (
                    <span className="rounded-full bg-[var(--ai4j-surface-2)] px-1.5 py-0 text-[10px] text-[var(--ai4j-success)]">
                      {t("common.enabled")}
                    </span>
                  )}
                </div>
                {ds.description && (
                  <div className="truncate text-[11px] text-[var(--ai4j-text-muted)]">
                    {ds.description}
                  </div>
                )}
              </div>
              <span
                data-testid={`kb-mention-mode-${ds.id}`}
                className="shrink-0 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]"
              >
                {modeLabel}
              </span>
            </button>
          )
        })}
      </div>
    </div>
  )
}

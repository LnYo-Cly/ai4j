import { Lock } from "lucide-react"
import { useEffect, useRef } from "react"
import { useTranslation } from "react-i18next"
import { DatasetScopeIcon } from "@/components/workbench/workbenchLeafParts"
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
const MODE_KEYS: Record<string, string> = { HYBRID: "knowledge.modes.hybrid", DENSE_ONLY: "knowledge.modes.dense" }

export function KnowledgeMentionPopup({ query, datasets, mountedDatasetIds, activeIndex, onHoverIndex, onPick }: KnowledgeMentionPopupProps) {
  const { t } = useTranslation()
  const itemRefs = useRef<Array<HTMLButtonElement | null>>([])
  useEffect(() => {
    const activeEl = itemRefs.current[activeIndex]
    if (activeEl && typeof activeEl.scrollIntoView === "function") activeEl.scrollIntoView({ block: "nearest" })
  }, [activeIndex, datasets.length])
  if (datasets.length === 0) return null
  const mountedSet = new Set(mountedDatasetIds)
  const handlePick = (e: React.MouseEvent, ds: DatasetView) => {
    e.preventDefault()
    onPick(ds)
  }
  return (
    <div data-testid="knowledge-hash-popup" className="absolute right-0 bottom-full left-0 z-[110] mb-2 overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md">
      <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-2 text-[11px] text-[var(--ai4j-text-muted)]">
        <span className="font-semibold text-[var(--ai4j-text-primary)]">{t("knowledge.chat.hashPopupTitle")}{query ? <span className="ml-1.5 font-mono text-[var(--ai4j-accent)]">#{query}</span> : null}</span>
        <span className="hidden text-[10.5px] text-[var(--ai4j-text-dim)] sm:inline">{t("knowledge.chat.hashPopupHint")}</span>
      </div>
      <div role="listbox" aria-label={t("knowledge.chat.hashPopupTitle")} className="max-h-56 overflow-y-auto p-1.5">
        {datasets.map((ds, idx) => {
          const active = idx === activeIndex
          const modeKey = MODE_KEYS[(ds.effectiveRetrievalMode || "").toUpperCase()] ?? "knowledge.modes.bm25"
          return (
            <button key={ds.id} ref={(el) => { itemRefs.current[idx] = el }} id={`kb-mention-option-${ds.id}`} type="button" role="option" aria-selected={active} onMouseEnter={() => onHoverIndex(idx)} onMouseDown={(e) => handlePick(e, ds)} className={cn("flex w-full items-center gap-2.5 rounded-xl px-2.5 py-2 text-left text-[12.5px] transition-colors cursor-pointer", active ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]")}>
              <DatasetScopeIcon scope={ds.scope} />
              <div className="min-w-0 flex-1">
                <div className="flex items-center gap-1.5">
                  <span className="truncate font-medium text-[var(--ai4j-text-primary)]">#{ds.name}</span>
                  {ds.readOnly && <Lock className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />}
                  {mountedSet.has(ds.id) && <span className="rounded-full bg-[var(--ai4j-surface-2)] px-1.5 py-0 text-[10px] text-[var(--ai4j-success)]">{t("common.enabled")}</span>}
                </div>
                {ds.description && <div className="truncate text-[11px] text-[var(--ai4j-text-muted)]">{ds.description}</div>}
              </div>
              <span data-testid={`kb-mention-mode-${ds.id}`} className="shrink-0 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">{t(modeKey)}</span>
            </button>
          )
        })}
      </div>
    </div>
  )
}

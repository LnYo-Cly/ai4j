import { BookOpen, Check, ExternalLink, Lock } from "lucide-react"
import { type ReactNode, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Popover, PopoverAnchor, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { DatasetScopeIcon } from "@/components/workbench/workbenchLeafParts"
import { cn } from "@/lib/utils"
import type { DatasetScope, DatasetView, SessionMountConfig, SessionRetrievalMode } from "@/types/knowledge"

export interface KnowledgeMountPillProps {
  datasets: DatasetView[]
  mount: SessionMountConfig
  connected: boolean
  saving?: boolean
  open?: boolean
  onOpenChange?: (open: boolean) => void
  triggerMode?: "pill" | "anchor"
  children?: ReactNode
  onToggleDataset: (datasetId: string) => Promise<void>
  onChangeMode: (mode: SessionRetrievalMode) => Promise<void>
  onOpenKnowledgeWorkspace: () => void
}
const SCOPE_META: ReadonlyArray<readonly [DatasetScope, string]> = [["PERSONAL", "knowledge.groups.personal"], ["WORKSPACE", "knowledge.groups.workspace"], ["REMOTE", "knowledge.groups.remote"]]

export function KnowledgeMountPill({ datasets, mount, connected, saving = false, open: controlledOpen, onOpenChange, triggerMode = "pill", children, onToggleDataset, onChangeMode, onOpenKnowledgeWorkspace }: KnowledgeMountPillProps) {
  const { t } = useTranslation()
  const [internalOpen, setInternalOpen] = useState(false)
  const open = controlledOpen !== undefined ? controlledOpen : internalOpen
  const setOpen = (next: boolean) => {
    if (controlledOpen === undefined) setInternalOpen(next)
    onOpenChange?.(next)
  }
  const mountedSet = useMemo(() => new Set(mount.mountedDatasetIds || []), [mount.mountedDatasetIds])
  const activeMountedCount = useMemo(() => datasets.filter((d) => mountedSet.has(d.id)).length, [datasets, mountedSet])
  const grouped = useMemo(() => {
    const map: Record<DatasetScope, DatasetView[]> = { PERSONAL: [], WORKSPACE: [], REMOTE: [] }
    for (const ds of datasets) map[ds.scope || "PERSONAL"].push(ds)
    return map
  }, [datasets])
  const openWorkspace = () => {
    setOpen(false)
    onOpenKnowledgeWorkspace()
  }

  return (
    <Popover open={open} onOpenChange={setOpen}>
      {triggerMode === "anchor" ? (
        <PopoverAnchor asChild>
          <span className="inline-flex">{children}</span>
        </PopoverAnchor>
      ) : (
        <PopoverTrigger asChild>
          <button type="button" disabled={!connected} data-testid="knowledge-mount-pill" title={t("knowledge.chat.mountPopoverTitle")} className={cn("inline-flex h-7 shrink-0 items-center gap-1.5 rounded-full border px-2.5 text-[11.5px] font-medium transition-colors disabled:opacity-45 cursor-pointer", activeMountedCount > 0 ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "border-[var(--ai4j-border-subtle)] bg-transparent text-[var(--ai4j-text-muted)] hover:border-[var(--ai4j-border-default)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]")}>
            <BookOpen className="h-3.5 w-3.5 shrink-0" />
            <span className="max-w-[120px] sm:max-w-none truncate">{activeMountedCount > 0 ? t("knowledge.chat.mountButtonCount", { count: activeMountedCount }) : t("knowledge.chat.mountButtonLabel")}</span>
          </button>
        </PopoverTrigger>
      )}
      <PopoverContent data-testid="knowledge-mount-popover" align="start" side="top" sideOffset={8} className="w-[320px] max-w-[calc(100vw-24px)] overflow-hidden p-0">
        <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-2.5">
          <span className="text-[12px] font-semibold text-[var(--ai4j-text-primary)]">{t("knowledge.chat.mountPopoverTitle")}</span>
          <button type="button" onClick={openWorkspace} className="inline-flex items-center gap-1 text-[11px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"><span>{t("knowledge.navTitle")}</span><ExternalLink className="h-3 w-3" /></button>
        </div>
        <div className="max-h-60 space-y-2.5 overflow-y-auto p-2">
          {datasets.length === 0 ? (
            <div className="px-2 py-5 text-center text-[12px] text-[var(--ai4j-text-muted)]">{t("knowledge.chat.mountPopoverEmpty")}</div>
          ) : SCOPE_META.map(([scope, labelKey]) => {
            const list = grouped[scope]
            if (list.length === 0) return null
            return (
              <div key={scope}>
                <div className="px-2 pb-1 text-[10.5px] font-medium text-[var(--ai4j-text-dim)]">{t(labelKey)}</div>
                <div className="space-y-0.5">
                  {list.map((ds) => {
                    const checked = mountedSet.has(ds.id)
                    return (
                      <button key={ds.id} type="button" disabled={saving} onClick={() => void onToggleDataset(ds.id)} className={cn("flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left text-[12px] transition-colors cursor-pointer", checked ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]")}>
                        <span className={cn("flex h-4 w-4 shrink-0 items-center justify-center rounded border", checked ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)]" : "border-[var(--ai4j-border-strong)] bg-[var(--ai4j-surface-0)]")}>{checked && <Check className="h-3 w-3" />}</span>
                        <DatasetScopeIcon scope={ds.scope} />
                        <span className="min-w-0 flex-1 truncate font-medium">{ds.name}</span>
                        {ds.readOnly && <Lock className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />}
                        <span className="shrink-0 font-mono text-[10px] text-[var(--ai4j-text-dim)]">{ds.documentCount}</span>
                      </button>
                    )
                  })}
                </div>
              </div>
            )
          })}
        </div>
        <div className="space-y-2 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
          <div className="text-[11px] font-medium text-[var(--ai4j-text-muted)]">{t("knowledge.chat.retrievalModeLabel")}</div>
          <SegmentedControl fullWidth size="sm" disabled={saving} value={mount.retrievalMode} onValueChange={(v) => void onChangeMode(v as SessionRetrievalMode)} options={[{ value: "TOOL_AUTO", label: t("knowledge.chat.modeToolAuto") }, { value: "PRE_RETRIEVE", label: t("knowledge.chat.modePreRetrieve") }]} />
          <div className="text-[10.5px] leading-snug text-[var(--ai4j-text-muted)]">{t(mount.retrievalMode === "PRE_RETRIEVE" ? "knowledge.chat.modePreRetrieveDesc" : "knowledge.chat.modeToolAutoDesc")}</div>
        </div>
      </PopoverContent>
    </Popover>
  )
}

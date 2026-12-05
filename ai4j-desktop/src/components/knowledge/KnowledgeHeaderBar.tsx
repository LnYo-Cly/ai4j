import { Activity, Check, Database, Lock, Pin, Plug, RefreshCw, Sliders, Sparkles } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { canMutateDataset } from "@/lib/knowledgeUtils"
import { canAutoTuneDataset } from "@/lib/knowledgeV2Utils"
import type { DatasetView, KnowledgeProgressEvent } from "@/types/knowledge"

export type RightDrawerMode = "none" | "xray" | "pipeline" | "autotune"

export function KnowledgeHeaderBar({
  activeDataset,
  isMounted,
  rightDrawer,
  syncingDatasetId,
  syncProgress,
  onToggleMount,
  onRequestReindex,
  onToggleDrawer,
  onOpenMcpModal,
}: {
  activeDataset: DatasetView | null
  isMounted: boolean
  rightDrawer: RightDrawerMode
  syncingDatasetId: string | null
  syncProgress: KnowledgeProgressEvent | null
  onToggleMount: (datasetId: string) => void
  onRequestReindex: (dataset: DatasetView) => void
  onToggleDrawer: (target: "xray" | "pipeline" | "autotune") => void
  onOpenMcpModal?: () => void
}) {
  const { t } = useTranslation()
  const canAutoTune = canAutoTuneDataset(activeDataset)
  const effectiveModeBadge =
    activeDataset?.effectiveRetrievalMode === "HYBRID"
      ? t("knowledge.modes.hybrid")
      : t("knowledge.modes.bm25")

  return (
    <header className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-2">
      <div className="flex min-w-0 items-center gap-2">
        <Database className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
        <span className="truncate text-[13.5px] font-semibold text-[var(--ai4j-text-primary)]">
          {activeDataset ? activeDataset.name : t("knowledge.pageTitle")}
        </span>
        {activeDataset && (
          <>
            <span className="rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-text-secondary)]">
              {effectiveModeBadge}
            </span>
            {!canMutateDataset(activeDataset) && (
              <span className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-[10.5px] text-[var(--ai4j-text-muted)]">
                <Lock className="h-2.5 w-2.5" />
                {t("knowledge.modes.readOnly")}
              </span>
            )}
            {activeDataset.reindexRequired && canMutateDataset(activeDataset) && (
              <button
                type="button"
                onClick={() => onRequestReindex(activeDataset)}
                className="inline-flex items-center gap-1 rounded-full border border-[var(--ai4j-warning)] bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-warning)] cursor-pointer"
              >
                <RefreshCw className="h-2.5 w-2.5" />
                {t("knowledge.modes.reindexRequired")}
              </button>
            )}
          </>
        )}
      </div>

      <div className="flex items-center gap-1.5">
        {syncingDatasetId && syncProgress && (
          <span className="mr-2 font-mono text-[11px] text-[var(--ai4j-accent)]">
            {t("knowledge.modals.syncProgress", {
              current: syncProgress.current,
              total: syncProgress.total,
              stage: syncProgress.stage,
            })}
          </span>
        )}
        {activeDataset && (
          <Button
            variant={isMounted ? "primary" : "secondary"}
            size="sm"
            onClick={() => onToggleMount(activeDataset.id)}
          >
            {isMounted ? <Check className="h-3.5 w-3.5" /> : <Pin className="h-3.5 w-3.5" />}
            <span>
              {isMounted
                ? t("knowledge.actions.mountedInSession")
                : t("knowledge.actions.mountSession")}
            </span>
          </Button>
        )}
        {activeDataset && (
          <span
            title={
              canAutoTune
                ? t("knowledgeV2.actions.aiAutoTune")
                : t("knowledgeV2.actions.aiAutoTuneRemoteDisabled")
            }
          >
            <Button
              variant={rightDrawer === "autotune" ? "primary" : "secondary"}
              size="sm"
              disabled={!canAutoTune}
              data-testid="kb-header-autotune-btn"
              onClick={() => canAutoTune && onToggleDrawer("autotune")}
            >
              <Sparkles className="h-3.5 w-3.5" />
              <span>{t("knowledgeV2.actions.aiAutoTune")}</span>
            </Button>
          </span>
        )}
        {activeDataset && activeDataset.scope !== "REMOTE" && (
          <Button
            variant={rightDrawer === "pipeline" ? "primary" : "secondary"}
            size="sm"
            onClick={() => onToggleDrawer("pipeline")}
          >
            <Sliders className="h-3.5 w-3.5" />
            <span>{t("knowledge.actions.pipelineTuning")}</span>
          </Button>
        )}
        <Button
          variant={rightDrawer === "xray" ? "primary" : "secondary"}
          size="sm"
          onClick={() => onToggleDrawer("xray")}
        >
          <Activity className="h-3.5 w-3.5" />
          <span>{t("knowledge.actions.xrayPlayground")}</span>
        </Button>
        {onOpenMcpModal && (
          <Button
            variant="secondary"
            size="sm"
            data-testid="kb-header-mcp-btn"
            onClick={onOpenMcpModal}
          >
            <Plug className="h-3.5 w-3.5" />
            <span>{t("knowledgeV2.actions.mcpConnect")}</span>
          </Button>
        )}
      </div>
    </header>
  )
}

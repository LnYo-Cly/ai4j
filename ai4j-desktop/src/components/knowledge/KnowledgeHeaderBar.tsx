import { BookOpen, ChevronDown, Database, FlaskConical, Lock, Pin, Plug, RefreshCw, Search, SlidersHorizontal, Square } from "lucide-react"
import { useTranslation } from "react-i18next"
import type { KnowledgeV3ApiClient } from "@/api/knowledgeV3Client"
import { handleTitlebarMouseDown, hasOverlayWindowControls } from "@/components/WindowControls"
import { KnowledgeSemanticUpgradePopover } from "@/components/knowledge/KnowledgeSemanticUpgradePopover"
import { Button } from "@/components/ui/button"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuSeparator, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { Kbd } from "@/components/ui/kbd"
import { Switch } from "@/components/ui/switch"
import { UpdateCapsule } from "@/components/workbench/UpdateCapsule"
import { canMutateDataset } from "@/lib/knowledgeUtils"
import { canAutoTuneDataset } from "@/lib/knowledgeV2Utils"
import { cn } from "@/lib/utils"
import type { DatasetView, KnowledgeProgressEvent } from "@/types/knowledge"

export type RightDrawerMode = "none" | "xray" | "pipeline" | "autotune"

export function KnowledgeHeaderBar({
  activeDataset,
  isMounted,
  rightDrawer,
  syncingDatasetId,
  syncProgress,
  syncingByDataset,
  kbV3Client,
  isMac = false,
  embeddedInPane = false,
  onToggleMount,
  onToggleAutoMountWorkspace,
  onRequestReindex,
  onCancelSync,
  onRefreshDatasets,
  onRefreshSettings,
  onOpenRagModelsSettings,
  onToggleDrawer,
  onOpenMcpModal,
  onOpenCommandPalette,
  onToast,
}: {
  activeDataset: DatasetView | null
  isMounted: boolean
  rightDrawer: RightDrawerMode
  syncingDatasetId: string | null
  syncProgress: KnowledgeProgressEvent | null
  syncingByDataset?: Record<string, KnowledgeProgressEvent | null>
  kbV3Client?: KnowledgeV3ApiClient
  isMac?: boolean
  embeddedInPane?: boolean
  onToggleMount: (datasetId: string) => void
  onToggleAutoMountWorkspace?: (dataset: DatasetView) => void
  onRequestReindex: (dataset: DatasetView) => void
  onCancelSync?: (datasetId: string) => void
  onRefreshDatasets?: () => Promise<void>
  onRefreshSettings?: () => Promise<void>
  onOpenRagModelsSettings?: () => void
  onToggleDrawer: (target: "xray" | "pipeline" | "autotune") => void
  onOpenMcpModal?: () => void
  onOpenCommandPalette?: () => void
  onToast?: (msg: string) => void
}) {
  const { t } = useTranslation()
  const showWindowChrome = !embeddedInPane
  const needsWindowControlsInset = showWindowChrome && hasOverlayWindowControls()
  const canAutoTune = canAutoTuneDataset(activeDataset)
  const activeSyncId =
    activeDataset && syncingByDataset && activeDataset.id in syncingByDataset
      ? activeDataset.id
      : syncingByDataset
        ? Object.keys(syncingByDataset)[0] ?? null
        : syncingDatasetId
  const activeSyncProgress =
    activeSyncId && syncingByDataset && activeSyncId in syncingByDataset
      ? syncingByDataset[activeSyncId]
      : syncProgress
  const hasTuningMenu = Boolean(activeDataset || onOpenMcpModal)
  const tuningMenuActive = rightDrawer === "autotune" || rightDrawer === "pipeline"

  return (
    <header
      data-window-chrome={showWindowChrome ? "true" : undefined}
      data-window-controls-inset={needsWindowControlsInset ? "true" : undefined}
      data-tauri-drag-region={showWindowChrome || undefined}
      onMouseDown={showWindowChrome ? handleTitlebarMouseDown : undefined}
      className={cn(
        "flex h-12 shrink-0 select-none items-center justify-between gap-2 overflow-hidden border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-4",
        needsWindowControlsInset && "pr-[148px]",
      )}
    >
      <div className="flex min-w-0 flex-1 items-center gap-2 overflow-hidden">
        <Database className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
        <h1 className="min-w-0 truncate text-[14px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
          {activeDataset ? activeDataset.name : t("knowledge.pageTitle")}
        </h1>
        {activeDataset && (
          <>
            <KnowledgeSemanticUpgradePopover
              activeDataset={activeDataset}
              kbV3Client={kbV3Client}
              onRefreshDatasets={onRefreshDatasets}
              onRefreshSettings={onRefreshSettings}
              onRequestReindex={onRequestReindex}
              onOpenSettings={onOpenRagModelsSettings}
              onToast={onToast}
            />
            {activeDataset.obsidianVault && (
              <span
                data-testid="kb-obsidian-vault-badge"
                className="inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-full border border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] px-2 py-0.5 text-xs font-medium text-[var(--ai4j-accent)]"
              >
                <BookOpen className="h-2.5 w-2.5" />
                {t("knowledgeV3.modes.obsidianVaultBadge")}
              </span>
            )}
            {!canMutateDataset(activeDataset) && (
              <span className="inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-xs text-[var(--ai4j-text-muted)]">
                <Lock className="h-2.5 w-2.5" />
                {t("knowledge.modes.readOnly")}
              </span>
            )}
            {activeDataset.reindexRequired && canMutateDataset(activeDataset) && (
              <button
                type="button"
                onClick={() => onRequestReindex(activeDataset)}
                className="inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-full border border-[var(--ai4j-warning)] bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-xs font-medium text-[var(--ai4j-warning)] cursor-pointer"
              >
                <RefreshCw className="h-2.5 w-2.5" />
                {t("knowledge.modes.reindexRequired")}
              </button>
            )}
          </>
        )}
      </div>

      <div className="flex shrink-0 items-center gap-1.5">
        {activeSyncId && (
          <div className="mr-1 inline-flex shrink-0 items-center gap-1.5 whitespace-nowrap rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-0.5 text-xs text-[var(--ai4j-accent)]">
            <RefreshCw className="h-3 w-3 animate-spin" />
            <span className="font-mono">
              {activeSyncProgress
                ? t("knowledge.modals.syncProgress", {
                    current: activeSyncProgress.current,
                    total: activeSyncProgress.total,
                    stage: activeSyncProgress.stage,
                  })
                : t("knowledge.modes.syncing")}
            </span>
            {onCancelSync && (
              <button
                type="button"
                data-testid="kb-cancel-sync-btn"
                onClick={() => onCancelSync(activeSyncId)}
                title={t("knowledge.actions.cancelSync")}
                aria-label={t("knowledge.actions.cancelSync")}
                className="inline-flex items-center gap-0.5 rounded px-1 py-0.5 text-xs font-medium text-[var(--ai4j-danger)] hover:bg-[var(--ai4j-danger-soft)] cursor-pointer"
              >
                <Square className="h-2.5 w-2.5" />
                <span>{t("knowledge.actions.cancelSync")}</span>
              </button>
            )}
          </div>
        )}
        {activeDataset && onToggleAutoMountWorkspace && activeDataset.scope !== "REMOTE" && (
          <label
            title={t("knowledgeV3.modes.autoMountTip")}
            className="inline-flex h-7 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2 text-xs text-[var(--ai4j-text-secondary)] cursor-pointer"
          >
            <span>{t("knowledgeV3.modes.autoMountLabel")}</span>
            <Switch
              data-testid="kb-automount-toggle"
              checked={Boolean(activeDataset.autoMountWorkspace)}
              onCheckedChange={() => onToggleAutoMountWorkspace(activeDataset)}
            />
          </label>
        )}
        {activeDataset && (
          <button
            type="button"
            data-testid="kb-header-mount-btn"
            aria-pressed={isMounted}
            onClick={() => onToggleMount(activeDataset.id)}
            className={cn(
              "inline-flex h-7 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg border px-2.5 text-xs font-medium transition-colors cursor-pointer",
              isMounted
                ? "border-[var(--ai4j-success-border)] bg-[var(--ai4j-success-soft)] text-[var(--ai4j-success)] hover:bg-[var(--ai4j-surface-2)]"
                : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            {isMounted ? (
              <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ai4j-success)]" />
            ) : (
              <Pin className="h-3 w-3 shrink-0" />
            )}
            <span>
              {isMounted
                ? t("knowledge.actions.mountedInSession")
                : t("knowledge.actions.mountSession")}
            </span>
          </button>
        )}
        {hasTuningMenu && (
          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <Button
                variant="secondary"
                size="sm"
                data-testid="kb-header-tuning-menu-btn"
                className={cn(
                  "shrink-0",
                  tuningMenuActive &&
                    "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)]",
                )}
              >
                <SlidersHorizontal className="h-3.5 w-3.5" />
                <span>{t("knowledgeV2.actions.tuningAndIntegrations")}</span>
                <ChevronDown className="h-3 w-3 opacity-70" />
              </Button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="end" className="min-w-[200px]">
              {activeDataset && (
                <DropdownMenuItem
                  disabled={!canAutoTune}
                  data-testid="kb-header-autotune-btn"
                  title={
                    canAutoTune
                      ? t("knowledgeV2.actions.aiAutoTune")
                      : t("knowledgeV2.actions.aiAutoTuneRemoteDisabled")
                  }
                  onSelect={() => {
                    if (canAutoTune) onToggleDrawer("autotune")
                  }}
                  className={cn(
                    rightDrawer === "autotune" &&
                      "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]",
                  )}
                >
                  <FlaskConical className="h-3.5 w-3.5 shrink-0" />
                  <span>{t("knowledgeV2.actions.aiAutoTune")}</span>
                </DropdownMenuItem>
              )}
              {activeDataset && activeDataset.scope !== "REMOTE" && (
                <DropdownMenuItem
                  data-testid="kb-header-pipeline-btn"
                  onSelect={() => onToggleDrawer("pipeline")}
                  className={cn(
                    rightDrawer === "pipeline" &&
                      "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]",
                  )}
                >
                  <SlidersHorizontal className="h-3.5 w-3.5 shrink-0" />
                  <span>{t("knowledge.actions.pipelineTuning")}</span>
                </DropdownMenuItem>
              )}
              {activeDataset && onOpenMcpModal && <DropdownMenuSeparator />}
              {onOpenMcpModal && (
                <DropdownMenuItem
                  data-testid="kb-header-mcp-btn"
                  onSelect={onOpenMcpModal}
                >
                  <Plug className="h-3.5 w-3.5 shrink-0" />
                  <span>{t("knowledgeV2.actions.mcpConnect")}</span>
                </DropdownMenuItem>
              )}
            </DropdownMenuContent>
          </DropdownMenu>
        )}
        <Button
          variant="primary"
          size="sm"
          data-testid="kb-header-xray-btn"
          aria-pressed={rightDrawer === "xray"}
          onClick={() => onToggleDrawer("xray")}
          className="shrink-0"
        >
          <Search className="h-3.5 w-3.5" />
          <span>{t("knowledge.actions.xrayPlayground")}</span>
        </Button>
        {onOpenCommandPalette && (
          <button
            type="button"
            onClick={onOpenCommandPalette}
            title={t("header.commandPaletteTip", { shortcut: isMac ? "⌘K" : "Ctrl+K" })}
            aria-label={t("header.commandPaletteTip", { shortcut: isMac ? "⌘K" : "Ctrl+K" })}
            className="inline-flex h-7 shrink-0 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 text-xs text-[var(--ai4j-text-muted)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <Search className="h-3 w-3" />
            <Kbd size="xs">{isMac ? "⌘K" : "Ctrl K"}</Kbd>
          </button>
        )}
        <UpdateCapsule />
      </div>
    </header>
  )
}

import {
  BookOpen,
  FileCheck2,
  FileCode2,
  FolderTree,
  GitCompareArrows,
  Globe,
  Maximize2,
  MessageSquareQuote,
  Package,
  Terminal,
  X,
} from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { cn } from "@/lib/utils"
import type {
  DelegationView,
  NextGenRightDockBridge,
  NextGenRightTab,
  PreviewBotRecord,
  PreviewDiffFile,
  PreviewEvidenceArtifact,
  PreviewGroupChat,
} from "@/types/nextGenPreview"
import {
  NextGenRightBotPane,
  NextGenRightGroupPane,
  NextGenRightTaskPane,
} from "./NextGenRightContextPanes"
import { NextGenRightLivePanes } from "./NextGenRightLivePanes"

interface NextGenRightDrawerProps {
  open: boolean
  width: number
  dragging: boolean
  activeTab: NextGenRightTab
  activePluginKey: string | null
  isLiveProject: boolean
  rightDock?: NextGenRightDockBridge | null
  evidenceArtifacts: PreviewEvidenceArtifact[]
  activeEvidenceId: string | null
  diffFiles: PreviewDiffFile[]
  selectedTask: DelegationView | null
  activeBot: PreviewBotRecord | null
  activeGroup: PreviewGroupChat | null
  onSelectTab: (tab: NextGenRightTab) => void
  onSelectFileTab: (filePath: string) => void
  onSelectPluginTab: (pluginKey: string) => void
  onSelectEvidence: (artifactId: string) => void
  onOpenFullscreenEvidence: (artifact: PreviewEvidenceArtifact) => void
  onToggleBotField: (botId: string, field: "dreamEnabled" | "feishuBound", next: boolean) => void
  onOpenKnowledgeInNextGen?: (
    datasetId: string,
    documentId: string,
    focus?: { chunkId?: string | null; startOffset?: number | null; endOffset?: number | null },
  ) => void
  onClose: () => void
}

export function NextGenRightDrawer({
  open,
  width,
  dragging,
  activeTab,
  activePluginKey,
  isLiveProject,
  rightDock,
  evidenceArtifacts,
  activeEvidenceId,
  diffFiles,
  selectedTask,
  activeBot,
  activeGroup,
  onSelectTab,
  onSelectFileTab,
  onSelectPluginTab,
  onSelectEvidence,
  onOpenFullscreenEvidence,
  onToggleBotField,
  onOpenKnowledgeInNextGen,
  onClose,
}: NextGenRightDrawerProps) {
  const { t } = useTranslation()

  if (!open) return null

  const activeEvidence =
    evidenceArtifacts.find((a) => a.id === activeEvidenceId) ?? evidenceArtifacts[0] ?? null
  const openFileTabs = rightDock?.openFileTabs ?? []
  const hasCitation = Boolean(rightDock?.knowledgeCitationTarget?.citation)
  const hasSideQuestion = Boolean(
    activeTab === "side_question" ||
      (rightDock?.sideQuestionTurns?.length ?? 0) > 0 ||
      rightDock?.sideQuestionQuote,
  )
  const hasDeliverables = Boolean(
    activeTab === "deliverables" || (rightDock?.deliverables?.length ?? 0) > 0,
  )
  const hasJobs = Boolean(
    activeTab === "jobs" ||
      (rightDock?.jobs?.runningCount ?? 0) > 0 ||
      (rightDock?.jobs?.jobs?.length ?? 0) > 0,
  )
  const modifiedCount = isLiveProject
    ? (rightDock?.modifiedFiles?.length ?? 0)
    : diffFiles.length

  const isLiveWorkspaceTab =
    activeTab === "changes" ||
    activeTab === "files" ||
    activeTab === "file_tab" ||
    activeTab === "preview" ||
    activeTab === "deliverables" ||
    activeTab === "citations" ||
    activeTab === "side_question" ||
    activeTab === "jobs" ||
    activeTab === "plugin"

  return (
    <aside
      data-testid="nextgen-right-drawer"
      style={{ width }}
      className={cn(
        "flex h-full shrink-0 flex-col border-l border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]",
        !dragging && "transition-[width] duration-150",
      )}
    >
      {/* Layer 1: Dual-Layer 40px Header — Left dynamic object tabs, Right 3 compact workspace mode buttons + close */}
      <div className="flex h-11 shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-2.5">
        <div className="flex min-w-0 flex-1 items-center gap-1 overflow-x-auto">
          {/* Open Workspace File Tabs (Lumzel-style closable tabs) */}
          {openFileTabs.map((ft) => {
            const tabKey = `file:${ft.path.replace(/\\/g, "/")}`
            const selected = activeTab === "file_tab" && rightDock?.tab === tabKey
            const baseName = ft.path.split(/[\\/]/).pop() || ft.path
            return (
              <div
                key={ft.path}
                className={cn(
                  "inline-flex shrink-0 items-center gap-1 rounded-lg pl-2 pr-1 py-1 text-[12px] transition-colors",
                  selected
                    ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                    : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                <button
                  type="button"
                  onClick={() => onSelectFileTab(ft.path)}
                  className="inline-flex max-w-[130px] items-center gap-1 truncate cursor-pointer"
                  title={ft.path}
                >
                  <FileCode2 className="h-3 w-3 shrink-0 opacity-70" />
                  <span className="truncate">{baseName}</span>
                </button>
                <button
                  type="button"
                  onClick={(e) => {
                    e.stopPropagation()
                    rightDock?.onCloseFileTab(ft.path)
                  }}
                  aria-label={`Close ${baseName}`}
                  className="rounded p-0.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  <X className="h-2.5 w-2.5" />
                </button>
              </div>
            )
          })}

          {/* Active Evidence HTML Tab */}
          {(evidenceArtifacts.length > 0 || activeTab === "evidence") && (
            <button
              type="button"
              data-testid="drawer-tab-evidence"
              onClick={() => onSelectTab("evidence")}
              className={cn(
                "inline-flex shrink-0 items-center gap-1.5 rounded-lg px-2.5 py-1 text-[12px] font-medium transition-colors cursor-pointer",
                activeTab === "evidence"
                  ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <FileCheck2 className="h-3.5 w-3.5 text-emerald-500" />
              <span>{t("nextGenPreview.drawer.evidence")}</span>
            </button>
          )}

          {/* Contextual On-Demand Tabs (Citations, Side Q&A, Deliverables, Jobs, Plugin slots, Task/Bot/Group) */}
          {hasCitation && (
            <button
              type="button"
              data-testid="drawer-tab-citations"
              onClick={() => onSelectTab("citations")}
              className={cn(
                "inline-flex shrink-0 items-center gap-1 rounded-lg px-2 py-1 text-[12px] font-medium transition-colors cursor-pointer",
                activeTab === "citations"
                  ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <BookOpen className="h-3 w-3 text-[var(--ai4j-accent)]" />
              <span>{t("nextGenPreview.drawer.citations")}</span>
            </button>
          )}

          {hasSideQuestion && (
            <button
              type="button"
              data-testid="drawer-tab-side_question"
              onClick={() => onSelectTab("side_question")}
              className={cn(
                "inline-flex shrink-0 items-center gap-1 rounded-lg px-2 py-1 text-[12px] font-medium transition-colors cursor-pointer",
                activeTab === "side_question"
                  ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <MessageSquareQuote className="h-3 w-3 text-[var(--ai4j-accent)]" />
              <span>{t("nextGenPreview.drawer.sideQuestion")}</span>
            </button>
          )}

          {hasDeliverables && (
            <button
              type="button"
              data-testid="drawer-tab-deliverables"
              onClick={() => onSelectTab("deliverables")}
              className={cn(
                "inline-flex shrink-0 items-center gap-1 rounded-lg px-2 py-1 text-[12px] font-medium transition-colors cursor-pointer",
                activeTab === "deliverables"
                  ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <Package className="h-3 w-3" />
              <span>{t("nextGenPreview.workspaceDrawer.deliverables")}</span>
            </button>
          )}

          {hasJobs && (
            <button
              type="button"
              data-testid="drawer-tab-jobs"
              onClick={() => onSelectTab("jobs")}
              className={cn(
                "inline-flex shrink-0 items-center gap-1 rounded-lg px-2 py-1 text-[12px] font-medium transition-colors cursor-pointer",
                activeTab === "jobs"
                  ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <Terminal className="h-3 w-3" />
              <span>{t("nextGenPreview.workspaceDrawer.jobs")}</span>
            </button>
          )}

          {(rightDock?.pluginTabs ?? []).map((pt) => (
            <button
              key={pt.key}
              type="button"
              onClick={() => onSelectPluginTab(pt.key)}
              className={cn(
                "shrink-0 rounded-lg px-2 py-1 text-[12px] font-medium transition-colors cursor-pointer",
                activeTab === "plugin" && activePluginKey === pt.key
                  ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              {pt.title}
            </button>
          ))}

          {selectedTask && (
            <button
              type="button"
              data-testid="drawer-tab-task"
              onClick={() => onSelectTab("task")}
              className={cn(
                "shrink-0 rounded-lg px-2 py-1 text-[12px] font-medium transition-colors cursor-pointer",
                activeTab === "task"
                  ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              {t("nextGenPreview.drawer.task")}
            </button>
          )}
          {activeBot && (
            <button
              type="button"
              data-testid="drawer-tab-bot"
              onClick={() => onSelectTab("bot")}
              className={cn(
                "shrink-0 rounded-lg px-2 py-1 text-[12px] font-medium transition-colors cursor-pointer",
                activeTab === "bot"
                  ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              {t("nextGenPreview.drawer.bot")}
            </button>
          )}
          {activeGroup && (
            <button
              type="button"
              data-testid="drawer-tab-group"
              onClick={() => onSelectTab("group")}
              className={cn(
                "shrink-0 rounded-lg px-2 py-1 text-[12px] font-medium transition-colors cursor-pointer",
                activeTab === "group"
                  ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              {t("nextGenPreview.drawer.group")}
            </button>
          )}
        </div>

        {/* 3 Compact Workspace Mode Triggers (Changes / Files / Preview) + Close */}
        <div className="flex shrink-0 items-center gap-0.5 border-l border-[var(--ai4j-border-subtle)] pl-1.5">
          <button
            type="button"
            data-testid="drawer-tab-changes"
            title={t("nextGenPreview.workspaceDrawer.changes")}
            onClick={() => onSelectTab("changes")}
            className={cn(
              "inline-flex items-center gap-1 rounded-lg px-2 py-1 text-[11.5px] transition-colors cursor-pointer",
              activeTab === "changes"
                ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <GitCompareArrows className="h-3.5 w-3.5" />
            <span className="hidden xl:inline">{t("nextGenPreview.workspaceDrawer.changes")}</span>
            {modifiedCount > 0 && (
              <span className="font-mono text-[10px] text-[var(--ai4j-accent)]">
                {modifiedCount}
              </span>
            )}
          </button>
          <button
            type="button"
            data-testid="drawer-tab-files"
            title={t("nextGenPreview.workspaceDrawer.files")}
            onClick={() => onSelectTab("files")}
            className={cn(
              "inline-flex items-center gap-1 rounded-lg px-2 py-1 text-[11.5px] transition-colors cursor-pointer",
              activeTab === "files"
                ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <FolderTree className="h-3.5 w-3.5" />
            <span className="hidden xl:inline">{t("nextGenPreview.workspaceDrawer.files")}</span>
          </button>
          <button
            type="button"
            data-testid="drawer-tab-preview"
            title={t("nextGenPreview.workspaceDrawer.preview")}
            onClick={() => onSelectTab("preview")}
            className={cn(
              "inline-flex items-center gap-1 rounded-lg px-2 py-1 text-[11.5px] transition-colors cursor-pointer",
              activeTab === "preview"
                ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <Globe className="h-3.5 w-3.5" />
            <span className="hidden xl:inline">{t("nextGenPreview.workspaceDrawer.preview")}</span>
          </button>
          <button
            type="button"
            data-testid="nextgen-drawer-close"
            title={t("nextGenPreview.drawer.close")}
            onClick={onClose}
            className="ml-0.5 rounded-lg p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <X className="h-4 w-4" />
          </button>
        </div>
      </div>

      {/* Layer 2: Full-Bleed Workspace Content */}
      <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
        {isLiveWorkspaceTab && (
          <NextGenRightLivePanes
            open={open}
            width={width}
            activeTab={activeTab}
            activePluginKey={activePluginKey}
            rightDock={rightDock}
            previewDiffFiles={diffFiles}
            isLiveProject={isLiveProject}
            onSelectDrawerTab={onSelectTab}
            onOpenKnowledgeInNextGen={onOpenKnowledgeInNextGen}
          />
        )}

        {activeTab === "evidence" && (
          <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
            {evidenceArtifacts.length > 0 && (
              <div className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
                <div className="flex flex-wrap items-center gap-1">
                  {evidenceArtifacts.map((item) => (
                    <button
                      key={item.id}
                      type="button"
                      onClick={() => onSelectEvidence(item.id)}
                      className={cn(
                        "rounded-md px-2 py-1 text-[11.5px] transition-colors cursor-pointer",
                        activeEvidence?.id === item.id
                          ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]"
                          : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                      )}
                    >
                      {item.badge}
                    </button>
                  ))}
                </div>
                {activeEvidence && (
                  <Button
                    size="sm"
                    variant="ghost"
                    data-testid="nextgen-evidence-fullscreen-btn"
                    onClick={() => onOpenFullscreenEvidence(activeEvidence)}
                  >
                    <Maximize2 className="h-3.5 w-3.5" />
                    <span>{t("nextGenPreview.drawer.fullscreen")}</span>
                  </Button>
                )}
              </div>
            )}

            {activeEvidence ? (
              <div className="flex min-h-0 flex-1 flex-col">
                <div className="shrink-0 border-b border-[var(--ai4j-border-subtle)] px-3.5 py-2.5">
                  <div className="flex items-center gap-2 text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
                    <FileCheck2 className="h-3.5 w-3.5 text-emerald-500" />
                    <span className="truncate">{activeEvidence.title}</span>
                  </div>
                  <div className="mt-0.5 text-[11px] text-[var(--ai4j-text-muted)]">
                    {activeEvidence.statsSummary}
                  </div>
                </div>
                {activeEvidence.htmlContent ? (
                  <iframe
                    title={activeEvidence.title}
                    data-testid="nextgen-evidence-iframe"
                    sandbox="allow-same-origin"
                    srcDoc={activeEvidence.htmlContent}
                    className="min-h-0 w-full flex-1 border-0 bg-[var(--ai4j-surface-0)]"
                  />
                ) : (
                  <div className="p-4 text-[12.5px] text-[var(--ai4j-text-muted)]">
                    {activeEvidence.markdownContent || activeEvidence.subtitle}
                  </div>
                )}
              </div>
            ) : (
              <div className="flex flex-1 items-center justify-center p-6 text-center text-[12.5px] text-[var(--ai4j-text-muted)]">
                {t("nextGenPreview.drawer.noEvidence")}
              </div>
            )}
          </div>
        )}

        {activeTab === "task" && selectedTask && (
          <NextGenRightTaskPane
            task={selectedTask}
            onSelectEvidence={onSelectEvidence}
            onSelectTab={onSelectTab}
          />
        )}

        {activeTab === "bot" && activeBot && (
          <NextGenRightBotPane bot={activeBot} onToggleBotField={onToggleBotField} />
        )}

        {activeTab === "group" && activeGroup && <NextGenRightGroupPane group={activeGroup} />}
      </div>
    </aside>
  )
}

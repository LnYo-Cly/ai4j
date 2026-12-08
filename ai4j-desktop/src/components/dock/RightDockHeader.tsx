import {
  BookOpen,
  Check,
  ChevronLeft,
  FileCode2,
  FileDiff,
  FileText,
  Folder,
  Globe,
  MessageSquareQuote,
  MoreHorizontal,
  Plus,
  Puzzle,
  ShieldCheck,
  Terminal,
  Users,
  X,
} from "lucide-react"
import type React from "react"
import { useTranslation } from "react-i18next"
import { SIDE_QUESTION_SHORTCUT_LABEL } from "@/components/ai/SelectionQuoteToolbar"
import type { OpenFileTabItem } from "@/components/ai/WorkspaceFileTabViewer"
import { handleTitlebarMouseDown } from "@/components/WindowControls"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { cn } from "@/lib/utils"
import type { KeyedSlotEntry } from "@/slots/UiSlotRegistry"
import type { RightDockTab } from "@/types"

export interface RightDockHeaderProps {
  activeTab: RightDockTab
  activeFileTab: OpenFileTabItem | null
  activePluginTab: KeyedSlotEntry | undefined
  hasSecondaryPanelActive: boolean
  showWindowControlsInset: boolean
  compactHeaderActions: boolean
  openFileTabs: OpenFileTabItem[]
  sessionFileDiffs: Record<string, string>
  modifiedFilesCount: number
  deliverablesCount: number
  jobsRunningCount: number
  totalAgents: number
  sideQuestionTurnsCount: number
  hasKnowledgeCitation?: boolean
  knowledgeCitationCount?: number
  pluginTabs: KeyedSlotEntry[]
  onSelectTab: (tab: RightDockTab) => void
  onCloseFileTab?: (path: string) => void
  onClose: () => void
}

export function RightDockHeader({
  activeTab,
  activeFileTab,
  activePluginTab,
  hasSecondaryPanelActive,
  showWindowControlsInset,
  compactHeaderActions,
  openFileTabs,
  sessionFileDiffs,
  modifiedFilesCount,
  deliverablesCount,
  jobsRunningCount,
  totalAgents,
  sideQuestionTurnsCount,
  hasKnowledgeCitation = false,
  knowledgeCitationCount = 0,
  pluginTabs,
  onSelectTab,
  onCloseFileTab,
  onClose,
}: RightDockHeaderProps) {
  const { t } = useTranslation()

  const secondaryPanelMeta: Record<string, { label: string; icon: React.ReactNode }> = {
    preview: {
      label: t("dock.preview"),
      icon: <Globe className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />,
    },
    "side-question": {
      label: t("dock.sideQuestion"),
      icon: <MessageSquareQuote className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />,
    },
    deliverables: {
      label: t("dock.deliverables"),
      icon: <FileText className="h-3.5 w-3.5 text-emerald-500" />,
    },
    jobs: { label: t("dock.jobs"), icon: <Terminal className="h-3.5 w-3.5 text-amber-500" /> },
    agents: { label: t("dock.agents"), icon: <Users className="h-3.5 w-3.5 text-violet-500" /> },
    knowledge: {
      label: t("knowledge.chat.citationDockTitle"),
      icon: <BookOpen className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />,
    },
    harness: {
      label: t("iceberg.drawerTitle"),
      icon: <ShieldCheck className="h-3.5 w-3.5 text-amber-500" />,
    },
  }

  const moreMenuBadgeCount =
    deliverablesCount +
    jobsRunningCount +
    totalAgents +
    (hasKnowledgeCitation ? knowledgeCitationCount : 0)
  const moreMenuActive =
    activeTab === "deliverables" ||
    activeTab === "jobs" ||
    activeTab === "agents" ||
    Boolean(activePluginTab) ||
    (compactHeaderActions &&
      (activeTab === "preview" || activeTab === "side-question" || activeTab === "knowledge"))

  return (
    <div
      data-right-dock-header="true"
      data-tauri-drag-region
      onMouseDown={handleTitlebarMouseDown}
      className={cn(
        "flex h-12 shrink-0 select-none items-center justify-between gap-1.5 overflow-hidden border-b border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5",
        showWindowControlsInset && "pr-[144px]",
      )}
    >
      {activeFileTab ? (
        <div className="ai4j-scroll-fade-x flex min-w-0 flex-1 items-center gap-1 overflow-x-auto pr-2 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
          <Tip content={t("dock.backToList")}>
            <button
              type="button"
              onClick={() => onSelectTab("overview")}
              className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <ChevronLeft className="h-4 w-4" />
            </button>
          </Tip>
          <span className="h-4 w-px shrink-0 bg-[var(--ai4j-border-default)]" />
          {openFileTabs.map((ft) => {
            const norm = ft.path.replace(/\\/g, "/")
            const tabKey = `file:${norm}`
            const isActive = activeTab === tabKey
            const isDiff = ft.viewMode === "diff" && Boolean(sessionFileDiffs[norm] || ft.diffPatch)
            return (
              <div
                key={tabKey}
                className={cn(
                  "group/ftab flex shrink-0 items-center gap-1 rounded-lg py-1 pr-1 pl-2 text-[11.5px] transition-colors whitespace-nowrap",
                  isActive
                    ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                    : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                <button
                  type="button"
                  onClick={() => onSelectTab(tabKey)}
                  title={ft.path}
                  className="inline-flex items-center gap-1.5 cursor-pointer"
                >
                  <WorkspaceFileIcon fileName={ft.basename} className="h-3.5 w-3.5" />
                  <span className="max-w-[140px] truncate">{ft.basename}</span>
                  {isDiff && (
                    <span className="text-[10px] font-normal text-[var(--ai4j-accent)]">(diff)</span>
                  )}
                </button>
                {onCloseFileTab && (
                  <button
                    type="button"
                    onClick={(e) => {
                      e.stopPropagation()
                      onCloseFileTab(ft.path)
                    }}
                    title={t("common.close")}
                    aria-label={`${t("common.close")} ${ft.basename}`}
                    className="rounded p-0.5 text-[var(--ai4j-text-dim)] opacity-70 transition-opacity hover:bg-[var(--ai4j-alpha-medium)] hover:text-[var(--ai4j-text-primary)] hover:opacity-100 cursor-pointer"
                  >
                    <X className="h-2.5 w-2.5" />
                  </button>
                )}
              </div>
            )
          })}
          <Tip content={t("dock.files")}>
            <button
              type="button"
              onClick={() => onSelectTab("files")}
              className="flex h-6 w-6 shrink-0 items-center justify-center rounded-md text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <Plus className="h-3.5 w-3.5" />
            </button>
          </Tip>
        </div>
      ) : hasSecondaryPanelActive ? (
        <div className="flex min-w-0 flex-1 items-center gap-1.5">
          <Tip content={t("dock.backToList")}>
            <button
              type="button"
              onClick={() => onSelectTab("overview")}
              className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <ChevronLeft className="h-4 w-4" />
            </button>
          </Tip>
          <span className="inline-flex min-w-0 items-center gap-1.5 text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
            {secondaryPanelMeta[activeTab]?.icon ?? (
              <Puzzle className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
            )}
            <span className="truncate">
              {secondaryPanelMeta[activeTab]?.label ?? activePluginTab?.title ?? activeTab}
            </span>
          </span>
        </div>
      ) : (
        <div
          data-right-dock-tabs="true"
          className="min-w-0 flex-1 overflow-x-auto [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
        >
          <SegmentedControl<"overview" | "files">
            size="sm"
            value={activeTab === "files" ? "files" : "overview"}
            onValueChange={(next) => onSelectTab(next)}
            options={[
              {
                value: "overview",
                label: t("dock.changes"),
                icon: FileDiff,
                count: modifiedFilesCount > 0 ? modifiedFilesCount : undefined,
              },
              {
                value: "files",
                label: t("dock.files"),
                icon: Folder,
              },
            ]}
          />
        </div>
      )}

      {/* Compact Right Utility Icons */}
      <div data-right-dock-actions="true" className="flex shrink-0 items-center gap-0.5">
        {!compactHeaderActions && openFileTabs.length > 0 && !activeFileTab && (
          <Tip content={openFileTabs[openFileTabs.length - 1].basename}>
            <button
              type="button"
              onClick={() =>
                onSelectTab(
                  `file:${openFileTabs[openFileTabs.length - 1].path.replace(/\\/g, "/")}`,
                )
              }
              className="flex h-7 w-7 items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <FileCode2 className="h-3.5 w-3.5" />
            </button>
          </Tip>
        )}

        {!compactHeaderActions && hasKnowledgeCitation && (
          <Tip content={t("knowledge.chat.citationDockTitle")}>
            <button
              type="button"
              data-testid="right-dock-knowledge-tab-btn"
              aria-label={t("knowledge.chat.citationDockTitle")}
              onClick={() => onSelectTab(activeTab === "knowledge" ? "overview" : "knowledge")}
              className={cn(
                "relative flex h-7 w-7 items-center justify-center rounded-lg transition-colors cursor-pointer",
                activeTab === "knowledge"
                  ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                  : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <BookOpen className="h-3.5 w-3.5" />
              {knowledgeCitationCount > 0 && (
                <span className="absolute top-1 right-1 h-1.5 w-1.5 rounded-full bg-[var(--ai4j-accent)]" />
              )}
            </button>
          </Tip>
        )}

        {!compactHeaderActions && (
          <Tip content={t("dock.preview")}>
            <button
              type="button"
              aria-label={t("dock.preview")}
              onClick={() => onSelectTab(activeTab === "preview" ? "overview" : "preview")}
              className={cn(
                "flex h-7 w-7 items-center justify-center rounded-lg transition-colors cursor-pointer",
                activeTab === "preview"
                  ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                  : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <Globe className="h-3.5 w-3.5" />
            </button>
          </Tip>
        )}

        {!compactHeaderActions && (
          <Tip content={t("dock.sideQuestion")} shortcut={SIDE_QUESTION_SHORTCUT_LABEL}>
            <button
              type="button"
              aria-label={t("dock.sideQuestion")}
              onClick={() =>
                onSelectTab(activeTab === "side-question" ? "overview" : "side-question")
              }
              className={cn(
                "relative flex h-7 w-7 items-center justify-center rounded-lg transition-colors cursor-pointer",
                activeTab === "side-question"
                  ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                  : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <MessageSquareQuote className="h-3.5 w-3.5" />
              {sideQuestionTurnsCount > 0 && (
                <span className="absolute top-1 right-1 h-1.5 w-1.5 rounded-full bg-[var(--ai4j-accent)]" />
              )}
            </button>
          </Tip>
        )}

        <DropdownMenu>
          <Tip content={t("dock.morePanels")}>
            <DropdownMenuTrigger asChild>
              <button
                type="button"
                aria-label={t("dock.morePanels")}
                className={cn(
                  "relative flex h-7 w-7 items-center justify-center rounded-lg transition-colors cursor-pointer",
                  moreMenuActive
                    ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                    : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                <MoreHorizontal className="h-3.5 w-3.5" />
                {(moreMenuBadgeCount > 0 || (compactHeaderActions && sideQuestionTurnsCount > 0)) && (
                  <span className="absolute top-1 right-1 h-1.5 w-1.5 rounded-full bg-emerald-500" />
                )}
              </button>
            </DropdownMenuTrigger>
          </Tip>
          <DropdownMenuContent align="end" className="w-48">
            <DropdownMenuLabel>{t("dock.morePanels")}</DropdownMenuLabel>
            {compactHeaderActions && (
              <>
                {openFileTabs.length > 0 && !activeFileTab && (
                  <DropdownMenuItem
                    onSelect={() =>
                      onSelectTab(
                        `file:${openFileTabs[openFileTabs.length - 1].path.replace(/\\/g, "/")}`,
                      )
                    }
                  >
                    <FileCode2 className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                    <span className="flex-1 truncate">
                      {openFileTabs[openFileTabs.length - 1].basename}
                    </span>
                  </DropdownMenuItem>
                )}
                <DropdownMenuItem
                  onSelect={() => onSelectTab(activeTab === "preview" ? "overview" : "preview")}
                >
                  <Globe className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                  <span className="flex-1">{t("dock.preview")}</span>
                  {activeTab === "preview" && (
                    <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                  )}
                </DropdownMenuItem>
                <DropdownMenuItem
                  onSelect={() =>
                    onSelectTab(activeTab === "side-question" ? "overview" : "side-question")
                  }
                >
                  <MessageSquareQuote className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                  <span className="flex-1">{t("dock.sideQuestion")}</span>
                  {sideQuestionTurnsCount > 0 && (
                    <span className="font-mono text-[11px] text-[var(--ai4j-accent)]">
                      {sideQuestionTurnsCount}
                    </span>
                  )}
                  {activeTab === "side-question" && (
                    <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                  )}
                </DropdownMenuItem>
                <DropdownMenuSeparator />
              </>
            )}
            {hasKnowledgeCitation && (
              <DropdownMenuItem
                data-testid="right-dock-more-knowledge"
                onSelect={() => onSelectTab("knowledge")}
              >
                <BookOpen className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                <span className="flex-1 truncate">{t("knowledge.chat.citationDockTitle")}</span>
                {knowledgeCitationCount > 0 && (
                  <span className="font-mono text-[11px] text-[var(--ai4j-accent)]">
                    {knowledgeCitationCount}
                  </span>
                )}
                {activeTab === "knowledge" && (
                  <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                )}
              </DropdownMenuItem>
            )}
            <DropdownMenuItem onSelect={() => onSelectTab("deliverables")}>
              <FileText className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
              <span className="flex-1">{t("dock.deliverables")}</span>
              {deliverablesCount > 0 && (
                <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                  {deliverablesCount}
                </span>
              )}
              {activeTab === "deliverables" && (
                <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
              )}
            </DropdownMenuItem>
            <DropdownMenuItem onSelect={() => onSelectTab("jobs")}>
              <Terminal className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
              <span className="flex-1">{t("dock.jobs")}</span>
              {jobsRunningCount > 0 && (
                <span className="font-mono text-[11px] text-amber-500">{jobsRunningCount}</span>
              )}
              {activeTab === "jobs" && <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />}
            </DropdownMenuItem>
            <DropdownMenuItem onSelect={() => onSelectTab("agents")}>
              <Users className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
              <span className="flex-1">{t("dock.agents")}</span>
              {totalAgents > 0 && (
                <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                  {totalAgents}
                </span>
              )}
              {activeTab === "agents" && (
                <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
              )}
            </DropdownMenuItem>
            {pluginTabs.length > 0 && (
              <>
                <DropdownMenuSeparator />
                {pluginTabs.map((pt) => (
                  <DropdownMenuItem key={pt.key} onSelect={() => onSelectTab(pt.key)}>
                    <Puzzle className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                    <span className="flex-1 truncate">{pt.title}</span>
                    {activeTab === pt.key && (
                      <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                    )}
                  </DropdownMenuItem>
                ))}
              </>
            )}
          </DropdownMenuContent>
        </DropdownMenu>

        <span className="mx-0.5 h-4 w-px bg-[var(--ai4j-border-default)]" />

        <Tip content={t("dock.collapseDock")}>
          <button
            type="button"
            onClick={onClose}
            aria-label={t("dock.collapseDock")}
            className="flex h-7 w-7 items-center justify-center rounded-lg text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <X className="h-3.5 w-3.5" />
          </button>
        </Tip>
      </div>
    </div>
  )
}

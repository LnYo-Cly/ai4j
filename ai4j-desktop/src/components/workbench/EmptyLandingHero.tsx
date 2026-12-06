import { ArrowRight, GitBranch, Loader2, PanelRight, Redo2, Sparkles } from "lucide-react"
import type React from "react"
import { useTranslation } from "react-i18next"
import { ModeDropdownButton } from "@/components/ai/ComposerParts"
import { Kbd } from "@/components/ui/kbd"
import { BrandMark } from "@/components/workbench/studioMeta"
import { WorkspacePickerPopover } from "@/components/workbench/WorkspacePickerPopover"
import { isNoProjectWorkspace } from "@/lib/sessionTitle"
import type { AgentMode, HarnessOverview, SessionSnapshot } from "@/types"

interface EmptyLandingHeroProps {
  harnessOverview: HarnessOverview | null
  workspaceName: string
  activeWorkspacePath: string | null
  activeWorkspaceBranch: string | null
  workspaces?: SessionSnapshot[]
  switchingWorkspacePath?: string | null
  gitChangedFilesCount: number
  mode: AgentMode
  modeSwitching: boolean
  canRedo: boolean
  redoing: boolean
  busy: boolean
  isMac: boolean
  composerCard: React.ReactNode
  branchSlot?: React.ReactNode
  onOpenHarnessBrief: () => void
  onSelectMode: (mode: AgentMode) => void
  onSwitchWorkspace?: (workspacePath: string) => void
  onSelectNoProject?: () => void
  onOpenCreateWorkspace?: () => void
  onOpenRightWorkspaceFiles: () => void
  onRedo: () => void
  onSelectStarterPrompt: (prompt: string) => void
}

export function EmptyLandingHero({
  harnessOverview,
  workspaceName,
  activeWorkspacePath,
  activeWorkspaceBranch,
  workspaces = [],
  switchingWorkspacePath = null,
  gitChangedFilesCount,
  mode,
  modeSwitching,
  canRedo,
  redoing,
  busy,
  isMac,
  composerCard,
  branchSlot,
  onOpenHarnessBrief,
  onSelectMode,
  onSwitchWorkspace,
  onSelectNoProject,
  onOpenCreateWorkspace,
  onOpenRightWorkspaceFiles,
  onRedo,
  onSelectStarterPrompt,
}: EmptyLandingHeroProps) {
  const { t } = useTranslation()
  const brief = harnessOverview?.ambient?.dream?.morningBrief
  const isNoProject = isNoProjectWorkspace(activeWorkspacePath)

  const starterPrompts = isNoProject
    ? [
        t("workspacePicker.generalStarterBrainstorm"),
        t("workspacePicker.generalStarterExplain"),
        t("workspacePicker.generalStarterWrite"),
      ]
    : [
        ...(gitChangedFilesCount > 0 ? [t("chat.starterReviewChanges")] : []),
        t("chat.starterArch"),
        t("chat.starterSkills"),
        t("chat.starterRegression"),
      ]

  return (
    <div className="flex min-h-0 flex-1 flex-col items-center justify-center overflow-y-auto px-3 pb-[calc(2.5rem+env(safe-area-inset-bottom))] sm:px-6">
      <div className="flex w-full max-w-[740px] flex-col items-center">
        {/* Centered Brand Hero */}
        <div className="mb-5 flex items-center gap-3">
          <div className="flex h-10 w-10 items-center justify-center rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] shadow-2xs">
            <BrandMark className="h-6 w-6 shrink-0" />
          </div>
          <h2 className="text-[22px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
            {t("chat.heroTitle")}
          </h2>
        </div>

        {/* Optional Dream Morning Brief Pill */}
        {brief && !isNoProject && (
          <button
            type="button"
            onClick={onOpenHarnessBrief}
            className="mb-5 inline-flex max-w-full items-center gap-2 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-3.5 py-1.5 text-[12px] text-[var(--ai4j-accent)] shadow-2xs transition-colors hover:border-[var(--ai4j-accent)] cursor-pointer"
          >
            <Sparkles className="h-3.5 w-3.5 shrink-0" />
            <span className="font-medium">
              {t("chat.morningBriefPill", { date: brief.date })}
            </span>
            <span className="truncate font-mono text-[11px] tabular-nums opacity-80">
              {t("chat.morningBriefStats", {
                facts: brief.activeFactsCount ?? 0,
                review: brief.inReviewTasks ?? 0,
              })}
            </span>
            <ArrowRight className="h-3 w-3 shrink-0 opacity-70" />
          </button>
        )}

        {/* Clean Single-Row Interactive Project + Branch/Worktree + Mode Bar directly above Composer */}
        <div className="mb-2 flex w-full items-center justify-between gap-2 px-1 text-[12px] text-[var(--ai4j-text-muted)]">
          <div className="flex min-w-0 items-center gap-1.5">
            <WorkspacePickerPopover
              workspaceName={workspaceName}
              activeWorkspacePath={activeWorkspacePath}
              workspaces={workspaces}
              switchingWorkspacePath={switchingWorkspacePath}
              bordered
              side="bottom"
              align="start"
              onSwitchWorkspace={(p) => onSwitchWorkspace?.(p)}
              onSelectNoProject={() => onSelectNoProject?.()}
              onOpenCreateWorkspace={() => onOpenCreateWorkspace?.()}
            />

            {!isNoProject && branchSlot
              ? branchSlot
              : !isNoProject && activeWorkspaceBranch && (
                  <span className="hidden items-center gap-1 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2 py-1 font-mono text-[11px] text-[var(--ai4j-text-muted)] sm:inline-flex">
                    <GitBranch className="h-3 w-3 opacity-70" />
                    <span className="max-w-[120px] truncate">{activeWorkspaceBranch}</span>
                    {gitChangedFilesCount > 0 && (
                      <span className="ml-0.5 rounded bg-amber-500/15 px-1 text-[10px] font-medium tabular-nums text-amber-700 dark:text-amber-300">
                        {gitChangedFilesCount}
                      </span>
                    )}
                  </span>
                )}

            <ModeDropdownButton
              mode={mode}
              switching={modeSwitching}
              bordered
              side="bottom"
              onSelectMode={onSelectMode}
            />
          </div>

          {!isNoProject && (
            <div className="flex shrink-0 items-center gap-1.5">
              <button
                type="button"
                onClick={onOpenRightWorkspaceFiles}
                className="inline-flex items-center gap-1 rounded-lg px-2 py-1 text-[11.5px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <PanelRight className="h-3.5 w-3.5" />
                <span className="hidden sm:inline">{t("chat.openRightWorkspace")}</span>
              </button>
            </div>
          )}
        </div>

        {/* Floating Redo Pill (if rewound back to empty landing) */}
        {canRedo && (
          <div className="mb-2.5 flex justify-center">
            <button
              type="button"
              disabled={redoing || busy}
              onClick={onRedo}
              className="inline-flex items-center gap-1.5 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-3 py-1 text-[12px] font-medium text-[var(--ai4j-accent)] shadow-2xs transition-colors hover:border-[var(--ai4j-accent)] disabled:opacity-50 cursor-pointer"
            >
              {redoing ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <Redo2 className="h-3.5 w-3.5" />
              )}
              <span>{redoing ? t("chat.redoing") : t("chat.redoBanner")}</span>
            </button>
          </div>
        )}

        {/* Floating Composer Card */}
        {composerCard}

        {/* Dynamic Workspace-Aware Starter Chips */}
        <div className="mt-4 flex flex-wrap items-center justify-center gap-2">
          {starterPrompts.map((prompt) => (
            <button
              key={prompt}
              type="button"
              onClick={() => onSelectStarterPrompt(prompt)}
              className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-transparent px-3 py-1.5 text-[12px] text-[var(--ai4j-text-muted)] transition-colors hover:border-[var(--ai4j-border-default)] hover:bg-[var(--ai4j-surface-1)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              {prompt}
            </button>
          ))}
        </div>

        <div className="mt-5 flex flex-wrap items-center justify-center gap-x-4 gap-y-1.5 text-[11px] text-[var(--ai4j-text-dim)]">
          <span className="inline-flex items-center gap-1.5">
            <Kbd size="xs">{isMac ? "⌘K" : "Ctrl K"}</Kbd>
            <span>{t("chat.hintCommandPalette")}</span>
          </span>
          <span className="inline-flex items-center gap-1.5">
            <Kbd size="xs">/</Kbd>
            <span>{t("chat.hintSlashCommands")}</span>
          </span>
          <span className="inline-flex items-center gap-1.5">
            <Kbd size="xs">{isMac ? "⌘/" : "Ctrl /"}</Kbd>
            <span>{t("chat.hintShortcuts")}</span>
          </span>
        </div>
      </div>
    </div>
  )
}

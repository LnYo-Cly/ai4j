import { Archive, ArrowRight, FileText, GitBranch, Loader2, PanelRight, Redo2 } from "lucide-react"
import type React from "react"
import { useTranslation } from "react-i18next"
import { Kbd } from "@/components/ui/kbd"
import { BrandMark } from "@/components/workbench/studioMeta"
import { WorkspacePickerPopover, type WorkspacePickerPopoverProps } from "@/components/workbench/WorkspacePickerPopover"
import { isNoProjectWorkspace } from "@/lib/sessionTitle"
import { deriveResumableTasks } from "@/lib/sessionTaskRecovery"
import type { HarnessOverview } from "@/types"

interface EmptyLandingHeroProps extends Partial<Pick<WorkspacePickerPopoverProps, "workspaces" | "switchingWorkspacePath" | "onSwitchWorkspace" | "onSelectNoProject" | "onOpenCreateWorkspace">> {
  harnessOverview: HarnessOverview | null
  workspaceName: string
  activeWorkspacePath: string | null
  activeWorkspaceBranch: string | null
  gitChangedFilesCount: number
  canRedo: boolean
  redoing: boolean
  busy: boolean
  isMac: boolean
  hasComposerDraft?: boolean
  composerCard: React.ReactNode
  branchSlot?: React.ReactNode
  onOpenHarnessBrief: (taskId?: string) => void
  onOpenRightWorkspaceFiles: () => void
  onRedo: () => void
  onSelectStarterPrompt: (prompt: string) => void
}

export function EmptyLandingHero(p: EmptyLandingHeroProps) {
  const { t } = useTranslation()
  const brief = p.harnessOverview?.ambient?.dream?.morningBrief
  const isNoProject = isNoProjectWorkspace(p.activeWorkspacePath)
  const topArchivedResumable = !isNoProject
    ? deriveResumableTasks(p.harnessOverview).find((tk) => tk.originSessionArchived || (tk.status || "").toUpperCase() !== "DONE")
    : undefined
  const starterPrompts = isNoProject
    ? [t("workspacePicker.generalStarterBrainstorm"), t("workspacePicker.generalStarterExplain"), t("workspacePicker.generalStarterWrite")]
    : [...(p.gitChangedFilesCount > 0 ? [t("chat.starterReviewChanges")] : []), t("chat.starterArch"), t("chat.starterSkills"), t("chat.starterRegression")]
  const hints: ReadonlyArray<readonly [string, string]> = [[p.isMac ? "⌘K" : "Ctrl K", "chat.hintCommandPalette"], ["/", "chat.hintSlashCommands"], [p.isMac ? "⌘/" : "Ctrl /", "chat.hintShortcuts"]]

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-y-auto px-3 pb-[calc(2.5rem+env(safe-area-inset-bottom))] sm:px-6">
      <div className="ai4j-overview-shift flex min-h-full w-full flex-col items-center justify-center">
        <div className="ai4j-reveal-up flex w-full max-w-[740px] flex-col items-center">
        <div className="mb-5 flex items-center gap-3">
          <div className="flex h-10 w-10 items-center justify-center rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] shadow-[var(--ai4j-shadow-sm)]"><BrandMark className="h-6 w-6 shrink-0" /></div>
          <h2 className="text-[20px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{t("chat.heroTitle")}</h2>
        </div>
        {brief && !isNoProject && (
          <button type="button" onClick={() => p.onOpenHarnessBrief()} className="mb-4 inline-flex max-w-full items-center gap-2 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-3 py-1.5 text-[13px] text-[var(--ai4j-accent)] shadow-[var(--ai4j-shadow-sm)] transition-colors hover:border-[var(--ai4j-accent)] cursor-pointer">
            <FileText className="h-3.5 w-3.5 shrink-0" /><span className="font-medium">{t("chat.morningBriefPill", { date: brief.date })}</span>
            <span className="truncate font-mono tabular-nums opacity-85">{t("chat.morningBriefStats", { facts: brief.activeFactsCount ?? 0, review: brief.inReviewTasks ?? 0 })}</span>
            <ArrowRight className="h-3 w-3 shrink-0 opacity-75" />
          </button>
        )}
        {!brief && topArchivedResumable && (
          <button
            type="button"
            data-testid="landing-resume-task-pill"
            onClick={() => p.onOpenHarnessBrief(topArchivedResumable.taskId)}
            className="mb-4 inline-flex max-w-full cursor-pointer items-center gap-2 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[13px] text-[var(--ai4j-text-secondary)] shadow-[var(--ai4j-shadow-sm)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:text-[var(--ai4j-text-primary)]"
          >
            <Archive className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
            <span className="truncate font-medium">{t("iceberg.landingResumeTask", { title: topArchivedResumable.title })}</span>
            <span className="shrink-0 font-mono text-[var(--ai4j-text-dim)]">{topArchivedResumable.status}</span>
            <ArrowRight className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
          </button>
        )}
        <div className="mb-2 flex w-full flex-wrap items-center justify-between gap-2 px-1 text-[13px] text-[var(--ai4j-text-muted)]">
          <div className="flex min-w-0 flex-wrap items-center gap-1.5">
            <WorkspacePickerPopover workspaceName={p.workspaceName} activeWorkspacePath={p.activeWorkspacePath} workspaces={p.workspaces ?? []} switchingWorkspacePath={p.switchingWorkspacePath ?? null} bordered side="bottom" align="start" onSwitchWorkspace={(path) => p.onSwitchWorkspace?.(path)} onSelectNoProject={() => p.onSelectNoProject?.()} onOpenCreateWorkspace={() => p.onOpenCreateWorkspace?.()} />
            {!isNoProject && p.branchSlot ? p.branchSlot : !isNoProject && p.activeWorkspaceBranch && (
              <span className="hidden items-center gap-1 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2 py-1 font-mono text-[var(--ai4j-text-muted)] sm:inline-flex">
                <GitBranch className="h-3 w-3 opacity-70" /><span className="max-w-[120px] truncate">{p.activeWorkspaceBranch}</span>
                {p.gitChangedFilesCount > 0 && <span className="ml-0.5 rounded bg-amber-500/15 px-1 font-medium tabular-nums text-amber-700 dark:text-amber-300">{p.gitChangedFilesCount}</span>}
              </span>
            )}
          </div>
          {!isNoProject && <button type="button" onClick={p.onOpenRightWorkspaceFiles} className="inline-flex shrink-0 items-center gap-1 rounded-lg px-2 py-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"><PanelRight className="h-3.5 w-3.5" /><span className="hidden sm:inline">{t("chat.openRightWorkspace")}</span></button>}
        </div>
        {p.canRedo && (
          <div className="mb-2.5 flex justify-center">
            <button type="button" disabled={p.redoing || p.busy} onClick={p.onRedo} className="inline-flex items-center gap-1.5 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-3 py-1 text-[13px] font-medium text-[var(--ai4j-accent)] shadow-2xs transition-colors hover:border-[var(--ai4j-accent)] disabled:opacity-50 cursor-pointer">{p.redoing ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Redo2 className="h-3.5 w-3.5" />}<span>{t(p.redoing ? "chat.redoing" : "chat.redoBanner")}</span></button>
          </div>
        )}
        {p.composerCard}
        {!p.hasComposerDraft && (
          <div data-testid="starter-prompts-list" className="mt-4 flex flex-wrap items-center justify-center gap-2">
            {starterPrompts.map((prompt) => (
              <button
                key={prompt}
                type="button"
                data-testid="starter-prompt-chip"
                onClick={() => p.onSelectStarterPrompt(prompt)}
                className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-transparent px-3 py-1.5 text-[13px] text-[var(--ai4j-text-muted)] transition-colors hover:border-[var(--ai4j-border-default)] hover:bg-[var(--ai4j-surface-1)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                {prompt}
              </button>
            ))}
          </div>
        )}
        <div data-testid="landing-shortcut-hints" className="mt-4 flex flex-wrap items-center justify-center gap-x-4 gap-y-2 text-[13px] text-[var(--ai4j-text-muted)]">
          {hints.map(([kbd, key]) => <span key={key} className="inline-flex items-center gap-1.5"><Kbd size="xs">{kbd}</Kbd><span>{t(key)}</span></span>)}
        </div>
        </div>
      </div>
    </div>
  )
}

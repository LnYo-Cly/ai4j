import { ArrowRight, Folder, GitBranch, Loader2, PanelRight, Redo2, Sparkles } from "lucide-react"
import type React from "react"
import { useTranslation } from "react-i18next"
import { ModeDropdownButton } from "@/components/ai/ComposerParts"
import { Kbd } from "@/components/ui/kbd"
import { BrandMark } from "@/components/workbench/studioMeta"
import type { AgentMode, HarnessOverview } from "@/types"

interface EmptyLandingHeroProps {
  harnessOverview: HarnessOverview | null
  workspaceName: string
  activeWorkspacePath: string | null
  activeWorkspaceBranch: string | null
  gitChangedFilesCount: number
  mode: AgentMode
  modeSwitching: boolean
  canRedo: boolean
  redoing: boolean
  busy: boolean
  isMac: boolean
  composerCard: React.ReactNode
  onOpenHarnessBrief: () => void
  onSelectMode: (mode: AgentMode) => void
  onOpenRightWorkspaceFiles: () => void
  onRedo: () => void
  onSelectStarterPrompt: (prompt: string) => void
}

export function EmptyLandingHero({
  harnessOverview,
  workspaceName,
  activeWorkspacePath,
  activeWorkspaceBranch,
  gitChangedFilesCount,
  mode,
  modeSwitching,
  canRedo,
  redoing,
  busy,
  isMac,
  composerCard,
  onOpenHarnessBrief,
  onSelectMode,
  onOpenRightWorkspaceFiles,
  onRedo,
  onSelectStarterPrompt,
}: EmptyLandingHeroProps) {
  const { t } = useTranslation()
  const brief = harnessOverview?.ambient?.dream?.morningBrief

  return (
    <div className="flex min-h-0 flex-1 flex-col items-center justify-center overflow-y-auto px-3 pb-[calc(2.5rem+env(safe-area-inset-bottom))] sm:px-6">
      <div className="flex w-full max-w-[740px] flex-col items-center">
        {/* Centered Twin-Crescent Brand Hero */}
        <div className="mb-5 flex items-center gap-3">
          <div className="flex h-10 w-10 items-center justify-center rounded-2xl border border-zinc-200/85 bg-[#FAFAFB] shadow-2xs dark:border-zinc-800 dark:bg-[#161619]">
            <BrandMark className="h-6 w-6 shrink-0" />
          </div>
          <h2 className="text-[23px] font-semibold tracking-tight text-zinc-900 dark:text-zinc-100">
            {t("chat.heroTitle")}
          </h2>
        </div>

        {/* Optional Dream Morning Brief Pill */}
        {brief && (
          <button
            type="button"
            onClick={onOpenHarnessBrief}
            className="mb-5 inline-flex max-w-full items-center gap-2 rounded-full border border-[#DCD9FF] bg-[#F6F5FF] px-3.5 py-1.5 text-[12px] text-[#4A50C8] shadow-2xs transition-colors hover:border-[#BEB8FF] hover:bg-[#EEEBFF] dark:border-[#3A387A] dark:bg-[#1D1B3B] dark:text-[#CFCBFF] dark:hover:border-[#5360E8] cursor-pointer"
          >
            <Sparkles className="h-3.5 w-3.5 shrink-0 text-[#6D6CF2] dark:text-[#BEB8FF]" />
            <span className="font-medium">
              {t("chat.morningBriefPill", { date: brief.date })}
            </span>
            <span className="truncate font-mono text-[11px] opacity-80">
              {t("chat.morningBriefStats", {
                facts: brief.activeFactsCount ?? 0,
                review: brief.inReviewTasks ?? 0,
              })}
            </span>
            <ArrowRight className="h-3 w-3 shrink-0 opacity-70" />
          </button>
        )}

        {/* Clean Single-Row Workspace & Git Branch Bar directly above Composer */}
        <div className="mb-2 flex w-full items-center justify-between gap-2 px-1 text-[12px] text-zinc-500 dark:text-zinc-400">
          <div className="flex min-w-0 items-center gap-1.5">
            <span
              title={activeWorkspacePath || workspaceName}
              className="inline-flex min-w-0 items-center gap-1.5 rounded-lg border border-zinc-200/80 bg-[#FAFAFB] px-2.5 py-1 text-zinc-700 dark:border-zinc-800 dark:bg-[#161619] dark:text-zinc-200"
            >
              <Folder className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
              <span className="max-w-[180px] truncate font-medium">{workspaceName}</span>
            </span>
            <ModeDropdownButton
              mode={mode}
              switching={modeSwitching}
              bordered
              side="bottom"
              onSelectMode={onSelectMode}
            />
          </div>

          <div className="flex shrink-0 items-center gap-2">
            {activeWorkspaceBranch && (
              <span className="hidden items-center gap-1 rounded-md bg-zinc-100/80 px-2 py-0.5 font-mono text-[11px] text-zinc-500 sm:inline-flex dark:bg-zinc-800/80 dark:text-zinc-400">
                <GitBranch className="h-3 w-3 opacity-70" />
                <span className="max-w-[120px] truncate">{activeWorkspaceBranch}</span>
                {gitChangedFilesCount > 0 && (
                  <span className="ml-0.5 rounded bg-amber-100/90 px-1 text-[10px] font-medium text-amber-700 dark:bg-amber-500/20 dark:text-amber-300">
                    {gitChangedFilesCount}
                  </span>
                )}
              </span>
            )}
            <button
              type="button"
              onClick={onOpenRightWorkspaceFiles}
              className="inline-flex items-center gap-1 rounded-lg px-2 py-1 text-[11.5px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
            >
              <PanelRight className="h-3.5 w-3.5" />
              <span className="hidden sm:inline">{t("chat.openRightWorkspace")}</span>
            </button>
          </div>
        </div>

        {/* Floating Redo Pill (if rewound back to empty landing) */}
        {canRedo && (
          <div className="mb-2.5 flex justify-center">
            <button
              type="button"
              disabled={redoing || busy}
              onClick={onRedo}
              className="inline-flex items-center gap-1.5 rounded-full border border-blue-200/90 bg-blue-50/85 px-3 py-1 text-[12px] font-medium text-blue-700 shadow-2xs transition-colors hover:bg-blue-100/80 disabled:opacity-50 dark:border-blue-800/70 dark:bg-blue-500/15 dark:text-blue-300 dark:hover:bg-blue-500/25 cursor-pointer"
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
          {[
            ...(gitChangedFilesCount > 0 ? [t("chat.starterReviewChanges")] : []),
            t("chat.starterArch"),
            t("chat.starterSkills"),
            t("chat.starterRegression"),
          ].map((prompt) => (
            <button
              key={prompt}
              type="button"
              onClick={() => onSelectStarterPrompt(prompt)}
              className="rounded-xl border border-zinc-200/75 bg-transparent px-3 py-1.5 text-[12px] text-zinc-500 transition-colors hover:border-zinc-300 hover:bg-zinc-50 hover:text-zinc-800 dark:border-zinc-800/90 dark:text-zinc-400 dark:hover:border-zinc-700 dark:hover:bg-[#161619] dark:hover:text-zinc-200 cursor-pointer"
            >
              {prompt}
            </button>
          ))}
        </div>

        <div className="mt-5 flex flex-wrap items-center justify-center gap-x-4 gap-y-1.5 text-[11px] text-zinc-400 dark:text-zinc-500">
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

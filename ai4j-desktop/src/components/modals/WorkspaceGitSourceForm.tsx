import React from "react"
import { useTranslation } from "react-i18next"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"

export interface WorkspaceGitSourceFormProps {
  repoUrl: string
  onRepoUrlChange: (v: string) => void
  gitBranch: string
  onGitBranchChange: (v: string) => void
  gitName: string
  onGitNameChange: (v: string) => void
  gitShallow: boolean
  onGitShallowChange: (v: boolean) => void
  gitToken: string
  onGitTokenChange: (v: string) => void
  showGitAdvanced: boolean
  onToggleGitAdvanced: () => void
}

export const WorkspaceGitSourceForm: React.FC<WorkspaceGitSourceFormProps> = ({
  repoUrl,
  onRepoUrlChange,
  gitBranch,
  onGitBranchChange,
  gitName,
  onGitNameChange,
  gitShallow,
  onGitShallowChange,
  gitToken,
  onGitTokenChange,
  showGitAdvanced,
  onToggleGitAdvanced,
}) => {
  const { t } = useTranslation()

  return (
    <div className="space-y-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4">
      <div>
        <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-primary)]">
          {t("createWorkspace.git.repoUrlLabel")}
        </label>
        <Input
          autoFocus
          value={repoUrl}
          onChange={(e) => onRepoUrlChange(e.target.value)}
          placeholder={t("createWorkspace.git.repoUrlPlaceholder")}
          className="h-9 bg-[var(--ai4j-surface-0)] font-mono text-[12.5px]"
        />
        <p className="mt-1 text-[11px] text-[var(--ai4j-text-dim)]">
          {t("createWorkspace.git.repoUrlHintPrefix")}
          <code className="font-mono">~/.ai4j/workspaces/</code>
          {t("createWorkspace.git.repoUrlHintSuffix")}
        </p>
      </div>

      <div className="grid grid-cols-2 gap-3">
        <div>
          <label className="mb-1 block text-[12px] text-[var(--ai4j-text-secondary)]">
            {t("createWorkspace.git.branchLabel")}
          </label>
          <Input
            value={gitBranch}
            onChange={(e) => onGitBranchChange(e.target.value)}
            placeholder={t("createWorkspace.git.branchPlaceholder")}
            className="h-8 bg-[var(--ai4j-surface-0)] text-[12px]"
          />
        </div>
        <div>
          <label className="mb-1 block text-[12px] text-[var(--ai4j-text-secondary)]">
            {t("createWorkspace.git.nameLabel")}
          </label>
          <Input
            value={gitName}
            onChange={(e) => onGitNameChange(e.target.value)}
            placeholder={t("createWorkspace.git.namePlaceholder")}
            className="h-8 bg-[var(--ai4j-surface-0)] text-[12px]"
          />
        </div>
      </div>

      <div className="flex items-center justify-between pt-1">
        <div className="flex items-center gap-2 text-[12px] text-[var(--ai4j-text-secondary)]">
          <Switch size="sm" checked={gitShallow} onCheckedChange={onGitShallowChange} />
          <span>{t("createWorkspace.git.shallowLabel")}</span>
        </div>
        <button
          type="button"
          onClick={onToggleGitAdvanced}
          className="text-[11.5px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
        >
          {showGitAdvanced ? t("createWorkspace.git.hideToken") : t("createWorkspace.git.showToken")}
        </button>
      </div>

      {showGitAdvanced && (
        <div>
          <label className="mb-1 block text-[12px] text-[var(--ai4j-text-secondary)]">
            {t("createWorkspace.git.tokenLabel")}
          </label>
          <Input
            type="password"
            value={gitToken}
            onChange={(e) => onGitTokenChange(e.target.value)}
            placeholder="ghp_..."
            className="h-8 bg-[var(--ai4j-surface-0)] font-mono text-[12px]"
          />
        </div>
      )}
    </div>
  )
}

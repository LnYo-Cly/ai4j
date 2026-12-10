import React from "react"
import { useTranslation } from "react-i18next"
import { MODAL_SECTION_CLS, ModalField, ModalSwitchRow } from "@/components/modals/modalFormPrimitives"
import { Input } from "@/components/ui/input"

export interface WorkspaceGitSourceFormProps {
  repoUrl: string; onRepoUrlChange: (v: string) => void
  gitBranch: string; onGitBranchChange: (v: string) => void
  gitName: string; onGitNameChange: (v: string) => void
  gitShallow: boolean; onGitShallowChange: (v: boolean) => void
  gitToken: string; onGitTokenChange: (v: string) => void
  showGitAdvanced: boolean; onToggleGitAdvanced: () => void
}

export const WorkspaceGitSourceForm: React.FC<WorkspaceGitSourceFormProps> = ({
  repoUrl, onRepoUrlChange, gitBranch, onGitBranchChange, gitName, onGitNameChange,
  gitShallow, onGitShallowChange, gitToken, onGitTokenChange, showGitAdvanced, onToggleGitAdvanced,
}) => {
  const { t } = useTranslation()
  return (
    <div className={MODAL_SECTION_CLS}>
      <ModalField label={t("createWorkspace.git.repoUrlLabel")} hint={<>{t("createWorkspace.git.repoUrlHintPrefix")}<code className="font-mono">~/.ai4j/workspaces/</code>{t("createWorkspace.git.repoUrlHintSuffix")}</>}>
        <Input autoFocus value={repoUrl} onChange={(e) => onRepoUrlChange(e.target.value)} placeholder={t("createWorkspace.git.repoUrlPlaceholder")} className="h-9 bg-[var(--ai4j-surface-0)] font-mono text-[12.5px]" />
      </ModalField>
      <div className="grid grid-cols-2 gap-3">
        <ModalField label={t("createWorkspace.git.branchLabel")} mutedLabel>
          <Input value={gitBranch} onChange={(e) => onGitBranchChange(e.target.value)} placeholder={t("createWorkspace.git.branchPlaceholder")} className="h-8 bg-[var(--ai4j-surface-0)] text-[12px]" />
        </ModalField>
        <ModalField label={t("createWorkspace.git.nameLabel")} mutedLabel>
          <Input value={gitName} onChange={(e) => onGitNameChange(e.target.value)} placeholder={t("createWorkspace.git.namePlaceholder")} className="h-8 bg-[var(--ai4j-surface-0)] text-[12px]" />
        </ModalField>
      </div>
      <div className="flex items-center justify-between pt-1">
        <ModalSwitchRow checked={gitShallow} onCheckedChange={onGitShallowChange} label={t("createWorkspace.git.shallowLabel")} />
        <button type="button" onClick={onToggleGitAdvanced} className="text-[11.5px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer">
          {t(showGitAdvanced ? "createWorkspace.git.hideToken" : "createWorkspace.git.showToken")}
        </button>
      </div>
      {showGitAdvanced && (
        <ModalField label={t("createWorkspace.git.tokenLabel")} mutedLabel>
          <Input type="password" value={gitToken} onChange={(e) => onGitTokenChange(e.target.value)} placeholder="ghp_..." className="h-8 bg-[var(--ai4j-surface-0)] font-mono text-[12px]" />
        </ModalField>
      )}
    </div>
  )
}

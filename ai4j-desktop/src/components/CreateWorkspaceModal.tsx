import {
  AlertCircle,
  Cloud,
  FolderGit2,
  FolderOpen,
  GitBranch,
  Loader2,
  Terminal,
  Upload,
  X,
} from "lucide-react"
import React from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { LocalFolderWorkspaceSection } from "@/components/modals/LocalFolderWorkspaceSection"
import { useCreateWorkspaceForm } from "@/components/modals/useCreateWorkspaceForm"
import {
  WorkspaceCloudSourceForm,
  WorkspaceUploadSourceForm,
} from "@/components/modals/WorkspaceCloudUploadForm"
import { WorkspaceGitSourceForm } from "@/components/modals/WorkspaceGitSourceForm"
import { WorkspaceSshForm } from "@/components/modals/WorkspaceSshForm"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { cn } from "@/lib/utils"
import type { SessionSnapshot } from "@/types"

export interface CreateWorkspaceModalProps {
  open: boolean
  client: DesktopDaemonClient
  currentWorkspace?: string
  onClose: () => void
  onCreated: (createdPath: string, allWorkspaces: SessionSnapshot[]) => void
}

export const CreateWorkspaceModal: React.FC<CreateWorkspaceModalProps> = ({
  open,
  client,
  currentWorkspace,
  onClose,
  onCreated,
}) => {
  const { t } = useTranslation()
  const form = useCreateWorkspaceForm({ open, client, currentWorkspace, onClose, onCreated })

  if (!open) return null

  const primaryCtaLabel = form.busy
    ? form.primaryMode === "ssh"
      ? t("createWorkspace.cta.creatingSsh")
      : form.projectSource === "github"
        ? t("createWorkspace.cta.cloning")
        : form.projectSource === "cloud"
          ? t("createWorkspace.cta.importingCloud")
          : form.projectSource === "upload"
            ? t("createWorkspace.cta.uploading")
            : t("createWorkspace.cta.opening")
    : form.primaryMode === "ssh"
      ? t("createWorkspace.cta.createSsh")
      : form.projectSource === "local"
        ? t("createWorkspace.cta.openLocal")
        : form.projectSource === "github"
          ? t("createWorkspace.cta.cloneGit")
          : form.projectSource === "cloud"
            ? t("createWorkspace.cta.importCloud")
            : t("createWorkspace.cta.uploadCreate")

  const localNeedsSelection =
    form.primaryMode === "project" &&
    form.projectSource === "local" &&
    form.nativeFolderPickerAvailable &&
    !form.useManualBrowser &&
    !form.pathInput.trim()
  const primaryDisabled = form.busy || form.pickingNative || localNeedsSelection

  const sourceCards = [
    {
      id: "local" as const,
      label: t("createWorkspace.sources.localLabel"),
      desc: form.nativeFolderPickerAvailable
        ? t("createWorkspace.sources.localDescNative")
        : t("createWorkspace.sources.localDescBrowser"),
      icon: FolderOpen,
      color: "text-[var(--ai4j-accent)]",
    },
    {
      id: "github" as const,
      label: t("createWorkspace.sources.githubLabel"),
      desc: t("createWorkspace.sources.githubDesc"),
      icon: GitBranch,
      color: "text-violet-500",
    },
    {
      id: "cloud" as const,
      label: t("createWorkspace.sources.cloudLabel"),
      desc: t("createWorkspace.sources.cloudDesc"),
      icon: Cloud,
      color: "text-sky-500",
    },
    {
      id: "upload" as const,
      label: t("createWorkspace.sources.uploadLabel"),
      desc: t("createWorkspace.sources.uploadDesc"),
      icon: Upload,
      color: "text-amber-500",
    },
  ]

  return (
    <Dialog open onOpenChange={(next) => !next && !form.busy && !form.pickingNative && onClose()}>
      <DialogContent
        hideClose
        aria-label={t("createWorkspace.title")}
        className="flex max-h-[86vh] w-[calc(100vw-32px)] max-w-[680px] flex-col overflow-hidden p-0"
      >
        {/* Modal Header + Project / SSH Switch */}
        <div className="flex items-center justify-between border-b border-[var(--ai4j-border-default)] px-5 py-3.5">
          <div className="flex items-center gap-3">
            <DialogTitle className="text-[15px]">{t("createWorkspace.title")}</DialogTitle>
            <div className="flex items-center rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-2)] p-0.5 text-[12px]">
              <button
                type="button"
                onClick={() => {
                  form.setPrimaryMode("project")
                  form.setError(null)
                }}
                className={cn(
                  "flex items-center gap-1.5 rounded-lg px-2.5 py-1 font-medium transition cursor-pointer",
                  form.primaryMode === "project"
                    ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-2xs"
                    : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                <FolderGit2 className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                <span>{t("createWorkspace.modeProject")}</span>
              </button>
              <button
                type="button"
                onClick={() => {
                  form.setPrimaryMode("ssh")
                  form.setError(null)
                }}
                className={cn(
                  "flex items-center gap-1.5 rounded-lg px-2.5 py-1 font-medium transition cursor-pointer",
                  form.primaryMode === "ssh"
                    ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-2xs"
                    : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                <Terminal className="h-3.5 w-3.5 text-emerald-500" />
                <span>{t("createWorkspace.modeSsh")}</span>
              </button>
            </div>
          </div>
          <button
            type="button"
            onClick={onClose}
            disabled={form.busy || form.pickingNative}
            className="rounded-lg p-1.5 text-[var(--ai4j-text-muted)] transition hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            aria-label={t("createWorkspace.close")}
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        {/* Body */}
        <div className="min-h-0 flex-1 overflow-y-auto px-5 py-4">
          {form.primaryMode === "project" ? (
            <div className="space-y-4">
              <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
                {sourceCards.map((item) => {
                  const Icon = item.icon
                  const active = form.projectSource === item.id
                  return (
                    <button
                      key={item.id}
                      type="button"
                      onClick={() => {
                        form.setProjectSource(item.id)
                        form.setError(null)
                      }}
                      className={cn(
                        "flex flex-col items-start rounded-xl border px-3 py-2.5 text-left transition cursor-pointer",
                        active
                          ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-text-primary)] shadow-2xs"
                          : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]",
                      )}
                    >
                      <Icon className={cn("mb-1.5 h-4 w-4", active ? item.color : "text-[var(--ai4j-text-dim)]")} />
                      <span className="text-[12.5px] font-medium leading-tight text-[var(--ai4j-text-primary)]">
                        {item.label}
                      </span>
                      <span className="mt-0.5 text-[10.5px] text-[var(--ai4j-text-dim)]">{item.desc}</span>
                    </button>
                  )
                })}
              </div>

              {form.projectSource === "local" && (
                <LocalFolderWorkspaceSection
                  nativeAvailable={form.nativeFolderPickerAvailable}
                  useManualBrowser={form.useManualBrowser}
                  onToggleManualBrowser={form.handleToggleManualBrowser}
                  pathInput={form.pathInput}
                  onPathInputChange={form.setPathInput}
                  additionalFolders={form.additionalFolders}
                  onPickNativeAddFolder={() => void form.handlePickNativeAddFolder()}
                  onAddManualFolderPath={form.handleAddManualFolderPath}
                  onRemovePrimaryFolder={form.handleRemovePrimaryFolder}
                  onRemoveAdditionalFolder={form.handleRemoveAdditionalFolder}
                  onToggleAdditionalWritable={form.handleToggleAdditionalWritable}
                  onPromotePrimaryFolder={form.handlePromotePrimaryFolder}
                  localDisplayName={form.localDisplayName}
                  onLocalDisplayNameChange={form.setLocalDisplayName}
                  pickingNative={form.pickingNative}
                  busy={form.busy}
                  onPickNativeFolder={() => void form.handlePickNativeFolder()}
                  onSubmitNativePath={() => void form.handleSubmitLocal()}
                  browseData={form.browseData}
                  browseLoading={form.browseLoading}
                  currentWorkspace={currentWorkspace}
                  showNewFolder={form.showNewFolder}
                  onToggleNewFolder={() => form.setShowNewFolder((v) => !v)}
                  newFolderName={form.newFolderName}
                  onNewFolderNameChange={form.setNewFolderName}
                  onLoadDirectory={(target) => void form.loadDirectory(target)}
                  onCreateLocalFolder={() => void form.handleCreateLocalFolder()}
                />
              )}

              {form.projectSource === "github" && (
                <WorkspaceGitSourceForm
                  repoUrl={form.repoUrl}
                  onRepoUrlChange={form.setRepoUrl}
                  gitBranch={form.gitBranch}
                  onGitBranchChange={form.setGitBranch}
                  gitName={form.gitName}
                  onGitNameChange={form.setGitName}
                  gitShallow={form.gitShallow}
                  onGitShallowChange={form.setGitShallow}
                  gitToken={form.gitToken}
                  onGitTokenChange={form.setGitToken}
                  showGitAdvanced={form.showGitAdvanced}
                  onToggleGitAdvanced={() => form.setShowGitAdvanced((v) => !v)}
                />
              )}

              {form.projectSource === "cloud" && (
                <WorkspaceCloudSourceForm
                  cloudProvider={form.cloudProvider}
                  onCloudProviderChange={form.setCloudProvider}
                  cloudUrl={form.cloudUrl}
                  onCloudUrlChange={form.setCloudUrl}
                  cloudName={form.cloudName}
                  onCloudNameChange={form.setCloudName}
                />
              )}

              {form.projectSource === "upload" && (
                <WorkspaceUploadSourceForm
                  uploadFiles={form.uploadFiles}
                  uploadName={form.uploadName}
                  onUploadNameChange={form.setUploadName}
                  uploadExtractZip={form.uploadExtractZip}
                  onUploadExtractZipChange={form.setUploadExtractZip}
                  onQueueFiles={form.queueIncomingFiles}
                  onClearFiles={() => form.setUploadFiles([])}
                />
              )}
            </div>
          ) : (
            <WorkspaceSshForm
              sshPresets={form.sshPresets}
              sshName={form.sshName}
              onSshNameChange={form.setSshName}
              sshHost={form.sshHost}
              onSshHostChange={form.setSshHost}
              sshPort={form.sshPort}
              onSshPortChange={form.setSshPort}
              sshUser={form.sshUser}
              onSshUserChange={form.setSshUser}
              sshRemotePath={form.sshRemotePath}
              onSshRemotePathChange={form.setSshRemotePath}
              sshAuthType={form.sshAuthType}
              onSshAuthTypeChange={form.setSshAuthType}
              sshIdentityFile={form.sshIdentityFile}
              onSshIdentityFileChange={form.setSshIdentityFile}
              sshPassword={form.sshPassword}
              onSshPasswordChange={form.setSshPassword}
              sshShowPassword={form.sshShowPassword}
              onToggleShowPassword={() => form.setSshShowPassword((v) => !v)}
              sshSavePassword={form.sshSavePassword}
              onSshSavePasswordChange={form.setSshSavePassword}
              sshTestResult={form.sshTestResult}
              onSelectPresetHost={form.selectPresetHost}
            />
          )}

          {form.error && (
            <div className="mt-3 flex items-start gap-2 rounded-xl border border-rose-500/30 bg-rose-500/10 px-3 py-2 text-[12px] text-[var(--ai4j-danger)]">
              <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" />
              <span className="leading-relaxed">{form.error}</span>
            </div>
          )}
        </div>

        {/* Footer */}
        <div className="flex items-center justify-between border-t border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-5 py-3">
          <div className="text-[11.5px] text-[var(--ai4j-text-dim)]">
            {form.primaryMode === "ssh" ? (
              <Button
                variant="outline"
                size="sm"
                disabled={form.sshTesting || form.busy}
                onClick={() => void form.handleTestSsh()}
              >
                {form.sshTesting ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Terminal className="h-3.5 w-3.5" />}
                <span>
                  {form.sshTesting
                    ? t("createWorkspace.ssh.testingConnection")
                    : t("createWorkspace.ssh.testConnection")}
                </span>
              </Button>
            ) : (
              <span>{t("createWorkspace.footer.persistHint")}</span>
            )}
          </div>
          <div className="flex items-center gap-2">
            <Button variant="outline" size="sm" disabled={form.busy || form.pickingNative} onClick={onClose}>
              {t("createWorkspace.footer.cancel")}
            </Button>
            <Button variant="primary" size="sm" disabled={primaryDisabled} onClick={form.handlePrimarySubmit}>
              {form.busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              <span>{primaryCtaLabel}</span>
            </Button>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  )
}

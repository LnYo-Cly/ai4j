import { Cloud, FolderGit2, FolderOpen, GitBranch, Loader2, Terminal, Upload } from "lucide-react"
import React from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { LocalFolderWorkspaceSection } from "@/components/modals/LocalFolderWorkspaceSection"
import { ModalAlert, ModalCloseButton, ModalFooterButtons, PillTabBar } from "@/components/modals/modalFormPrimitives"
import { type ProjectSource, useCreateWorkspaceForm } from "@/components/modals/useCreateWorkspaceForm"
import { WorkspaceCloudSourceForm, WorkspaceUploadSourceForm } from "@/components/modals/WorkspaceCloudUploadForm"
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

const CTA_KEYS: Record<ProjectSource, [string, string]> = {
  local: ["createWorkspace.cta.openLocal", "createWorkspace.cta.opening"],
  github: ["createWorkspace.cta.cloneGit", "createWorkspace.cta.cloning"],
  cloud: ["createWorkspace.cta.importCloud", "createWorkspace.cta.importingCloud"],
  upload: ["createWorkspace.cta.uploadCreate", "createWorkspace.cta.uploading"],
}

export const CreateWorkspaceModal: React.FC<CreateWorkspaceModalProps> = ({ open, client, currentWorkspace, onClose, onCreated }) => {
  const { t } = useTranslation()
  const form = useCreateWorkspaceForm({ open, client, currentWorkspace, onClose, onCreated })

  if (!open) return null

  const primaryCtaLabel = t(
    form.primaryMode === "ssh"
      ? (form.busy ? "createWorkspace.cta.creatingSsh" : "createWorkspace.cta.createSsh")
      : CTA_KEYS[form.projectSource][form.busy ? 1 : 0],
  )
  const localNeedsSelection = form.primaryMode === "project" && form.projectSource === "local" && form.nativeFolderPickerAvailable && !form.useManualBrowser && !(form.pathInput ?? "").trim()

  const sourceCards: ReadonlyArray<[ProjectSource, string, string, typeof FolderOpen, string]> = [
    ["local", t("createWorkspace.sources.localLabel"), t(form.nativeFolderPickerAvailable ? "createWorkspace.sources.localDescNative" : "createWorkspace.sources.localDescBrowser"), FolderOpen, "text-[var(--ai4j-accent)]"],
    ["github", t("createWorkspace.sources.githubLabel"), t("createWorkspace.sources.githubDesc"), GitBranch, "text-violet-500"],
    ["cloud", t("createWorkspace.sources.cloudLabel"), t("createWorkspace.sources.cloudDesc"), Cloud, "text-sky-500"],
    ["upload", t("createWorkspace.sources.uploadLabel"), t("createWorkspace.sources.uploadDesc"), Upload, "text-amber-500"],
  ]

  return (
    <Dialog open onOpenChange={(next) => !next && !form.busy && !form.pickingNative && onClose()}>
      <DialogContent hideClose aria-label={t("createWorkspace.title")} className="flex max-h-[86vh] w-[calc(100vw-32px)] max-w-[680px] flex-col overflow-hidden p-0">
        <div className="flex items-center justify-between border-b border-[var(--ai4j-border-default)] px-5 py-3.5">
          <div className="flex items-center gap-3">
            <DialogTitle className="text-[16px]">{t("createWorkspace.title")}</DialogTitle>
            <PillTabBar
              value={form.primaryMode}
              onChange={(mode) => {
                form.setPrimaryMode(mode)
                form.setError(null)
              }}
              className="border border-[var(--ai4j-border-subtle)] p-0.5"
              items={[
                { id: "project", label: t("createWorkspace.modeProject"), icon: <FolderGit2 className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /> },
                { id: "ssh", label: t("createWorkspace.modeSsh"), icon: <Terminal className="h-3.5 w-3.5 text-emerald-500" /> },
              ]}
            />
          </div>
          <ModalCloseButton onClick={onClose} disabled={form.busy || form.pickingNative} ariaLabel={t("createWorkspace.close")} className="p-1.5 text-[var(--ai4j-text-muted)]" />
        </div>

        <div className="min-h-0 flex-1 overflow-y-auto px-5 py-4">
          {form.primaryMode === "project" ? (
            <div className="space-y-4">
              <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
                {sourceCards.map(([id, label, desc, Icon, color]) => {
                  const active = form.projectSource === id
                  return (
                    <button key={id} type="button" onClick={() => {
                      form.setProjectSource(id)
                      form.setError(null)
                    }} className={cn("flex flex-col items-start rounded-xl border px-3 py-2.5 text-left transition cursor-pointer", active ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-text-primary)] shadow-2xs" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]")}>
                      <Icon className={cn("mb-1.5 h-4 w-4", active ? color : "text-[var(--ai4j-text-dim)]")} />
                      <span className="text-[12px] font-medium leading-tight text-[var(--ai4j-text-primary)]">{label}</span>
                      <span className="mt-0.5 text-[12px] text-[var(--ai4j-text-dim)]">{desc}</span>
                    </button>
                  )
                })}
              </div>
              {form.projectSource === "local" && <LocalFolderWorkspaceSection {...form.localProps} />}
              {form.projectSource === "github" && <WorkspaceGitSourceForm {...form.gitProps} />}
              {form.projectSource === "cloud" && <WorkspaceCloudSourceForm {...form.cloudProps} />}
              {form.projectSource === "upload" && <WorkspaceUploadSourceForm {...form.uploadProps} />}
            </div>
          ) : (
            <WorkspaceSshForm {...form.sshProps} />
          )}
          {form.error && <ModalAlert className="mt-3">{form.error}</ModalAlert>}
        </div>

        <div className="flex items-center justify-between border-t border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-5 py-3">
          <div className="text-[12px] text-[var(--ai4j-text-dim)]">
            {form.primaryMode === "ssh" ? (
              <Button variant="outline" size="sm" disabled={form.sshTesting || form.busy} onClick={() => void form.handleTestSsh()}>
                {form.sshTesting ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Terminal className="h-3.5 w-3.5" />}
                <span>{t(form.sshTesting ? "createWorkspace.ssh.testingConnection" : "createWorkspace.ssh.testConnection")}</span>
              </Button>
            ) : (
              <span>{t("createWorkspace.footer.persistHint")}</span>
            )}
          </div>
          <div className="flex items-center gap-2">
            <ModalFooterButtons cancelVariant="outline" cancelLabel={t("createWorkspace.footer.cancel")} submitLabel={primaryCtaLabel} onCancel={onClose} onSubmit={form.handlePrimarySubmit} cancelDisabled={form.busy || form.pickingNative} submitDisabled={form.busy || form.pickingNative || localNeedsSelection} submitting={form.busy} />
          </div>
        </div>
      </DialogContent>
    </Dialog>
  )
}

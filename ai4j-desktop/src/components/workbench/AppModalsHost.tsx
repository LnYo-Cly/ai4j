import { CheckCircle2, KeyRound, Loader2, Lock } from "lucide-react"
import { lazy, Suspense, useEffect, useState, type Dispatch, type SetStateAction } from "react"
import { useTranslation } from "react-i18next"
import { Toaster } from "sonner"
import type { DesktopDaemonClient } from "@/api/client"
import { ImageLightboxModal } from "@/components/ai/DeliverableCard"
import { CommandPaletteModal } from "@/components/CommandPaletteModal"
import { SessionActionModals } from "@/components/modals/SessionActionModals"
import { UpdateAvailableModal } from "@/components/modals/UpdateAvailableModal"
import { ShortcutsModal } from "@/components/ShortcutsModal"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { KnowledgeComposerDropDialog } from "@/components/workbench/KnowledgeComposerDropDialog"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import type { useComposerKnowledgeDrop } from "@/hooks/useComposerKnowledgeDrop"
import type { useKnowledgeState } from "@/hooks/useKnowledgeState"
import type { useSessionActions } from "@/hooks/useSessionActions"
import { cn } from "@/lib/utils"
import type { NavPage, SessionSnapshot, WorkbenchTab } from "@/types"
import type { IcebergSecretDraft } from "@/types/iceberg"

const CreateWorkspaceModal = lazy(() =>
  import("@/components/CreateWorkspaceModal").then((m) => ({ default: m.CreateWorkspaceModal })),
)
const EditWorkspaceModal = lazy(() =>
  import("@/components/modals/EditWorkspaceModal").then((m) => ({ default: m.EditWorkspaceModal })),
)
const KnowledgeDistillModal = lazy(() =>
  import("@/components/knowledge/KnowledgeDistillModal").then((m) => ({ default: m.KnowledgeDistillModal })),
)

export interface LightboxImageTarget {
  src: string
  name: string
  path?: string
  downloadUrl?: string
}

export interface AppModalsHostProps {
  client: DesktopDaemonClient
  session: AppSessionState
  actions: ReturnType<typeof useSessionActions>
  knowledge: ReturnType<typeof useKnowledgeState>
  composerDrop: ReturnType<typeof useComposerKnowledgeDrop>
  isMac: boolean
  theme: "light" | "dark"
  isMobileViewport: boolean
  sidebarOpen: boolean
  mobileDrawerOpen: boolean
  rightDockOpen: boolean
  commandPaletteOpen: boolean
  setCommandPaletteOpen: Dispatch<SetStateAction<boolean>>
  shortcutsModalOpen: boolean
  setShortcutsModalOpen: Dispatch<SetStateAction<boolean>>
  lightboxImage: LightboxImageTarget | null
  setLightboxImage: Dispatch<SetStateAction<LightboxImageTarget | null>>
  distillModalOpen: boolean
  setDistillModalOpen: Dispatch<SetStateAction<boolean>>
  createWorkspaceOpen: boolean
  setCreateWorkspaceOpen: Dispatch<SetStateAction<boolean>>
  editingWorkspace: SessionSnapshot | null
  setEditingWorkspace: Dispatch<SetStateAction<SessionSnapshot | null>>
  teamDisableConfirmOpen: boolean
  setTeamDisableConfirmOpen: Dispatch<SetStateAction<boolean>>
  secretVaultOpen?: boolean
  onCloseSecretVault?: () => void
  onSaveSecretLocally?: (draft: IcebergSecretDraft) => Promise<void>
  onExportMarkdown: () => void
  onOpenSecretVault: () => void
  onToggleTheme: () => void
  onToggleSidebar: () => void
  onToggleRightDock: () => void
  onOpenPreview: () => void
  onNavigate: (page: NavPage, tab?: WorkbenchTab) => void
  onAttachChatOnly: (files: File[]) => void
  showToast: (msg: string) => void
}

export function AppModalsHost(p: AppModalsHostProps) {
  const { t } = useTranslation()
  const {
    client, session, actions, knowledge, composerDrop, isMac, theme, isMobileViewport,
    sidebarOpen, mobileDrawerOpen, rightDockOpen,
    commandPaletteOpen, setCommandPaletteOpen, shortcutsModalOpen, setShortcutsModalOpen,
    lightboxImage, setLightboxImage, distillModalOpen, setDistillModalOpen,
    createWorkspaceOpen, setCreateWorkspaceOpen, editingWorkspace, setEditingWorkspace,
    teamDisableConfirmOpen, setTeamDisableConfirmOpen, secretVaultOpen = false, onCloseSecretVault, onSaveSecretLocally,
    onExportMarkdown, onOpenSecretVault,
    onToggleTheme, onToggleSidebar, onToggleRightDock, onOpenPreview, onNavigate,
    onAttachChatOnly, showToast,
  } = p
  const { set, applySnapshot } = session
  const [secretTarget, setSecretTarget] = useState<"runtime" | "provider">("runtime")
  const [secretName, setSecretName] = useState("")
  const [secretBaseUrl, setSecretBaseUrl] = useState("")
  const [secretModel, setSecretModel] = useState("")
  const [secretValue, setSecretValue] = useState("")
  const [secretSaving, setSecretSaving] = useState(false)
  const [secretSaved, setSecretSaved] = useState(false)
  const [secretErr, setSecretErr] = useState<string | null>(null)

  useEffect(() => {
    setSecretName(""); setSecretBaseUrl(""); setSecretModel(""); setSecretValue(""); setSecretSaved(false); setSecretErr(null)
  }, [session.activeWorkspacePath, secretVaultOpen])

  const handleSaveSecret = async () => {
    if (!onSaveSecretLocally || !secretName.trim() || !secretValue.trim()) return
    setSecretSaving(true); setSecretErr(null)
    try {
      await onSaveSecretLocally({
        target: secretTarget, name: secretName.trim(), secret: secretValue.trim(),
        baseUrl: secretBaseUrl.trim() || undefined, model: secretModel.trim() || undefined,
      })
      setSecretValue(""); setSecretName(""); setSecretBaseUrl(""); setSecretModel(""); setSecretSaved(true)
    } catch (err) {
      setSecretErr(err instanceof Error ? err.message : String(err))
    } finally {
      setSecretSaving(false)
    }
  }

  return (
    <>
      <CommandPaletteModal
        open={commandPaletteOpen}
        onClose={() => setCommandPaletteOpen(false)}
        isMac={isMac}
        mode={session.mode}
        theme={theme}
        sidebarOpen={isMobileViewport ? mobileDrawerOpen : sidebarOpen}
        rightDockOpen={rightDockOpen}
        sessions={session.sessions}
        activeSessionId={session.activeSessionId}
        workspaces={session.workspaces}
        activeWorkspacePath={session.activeWorkspacePath}
        onSelectWorkspace={(wsPath) => void actions.handleSwitchWorkspace(wsPath)}
        models={session.modelCatalog.map((m) => m.id)}
        activeModel={session.model}
        onSelectModel={(m) => {
          void client
            .saveProvider({
              provider: session.config?.provider ?? "openai",
              protocol: session.protocol,
              model: m,
              ...(session.reasoningEffort && session.reasoningEffort !== "default" ? { reasoningEffort: session.reasoningEffort } : {}),
            })
            .then((res) => {
              set.setConfig(res.config)
              applySnapshot(res.session, { syncBusy: false })
              showToast(t("appWave3.modelSwitched", { model: m }))
            })
        }}
        onNewSession={() => void actions.handleNewSession()}
        onCompact={() => void actions.handleCompact()}
        onUndo={() => void actions.handleUndo()}
        onExportMarkdown={onExportMarkdown}
        onOpenDistillKnowledge={session.turns.length > 0 ? () => setDistillModalOpen(true) : undefined}
        onOpenSecretVault={onOpenSecretVault}
        onToggleTheme={onToggleTheme}
        onToggleSidebar={onToggleSidebar}
        onToggleRightDock={onToggleRightDock}
        onOpenPreview={onOpenPreview}
        onOpenShortcuts={() => setShortcutsModalOpen(true)}
        onNavigate={onNavigate}
        onChangeMode={(m) => void actions.handleModeChange(m)}
        onResumeSession={(sid) => void actions.handleResumeSession(sid)}
      />

      <ShortcutsModal open={shortcutsModalOpen} isMac={isMac} onClose={() => setShortcutsModalOpen(false)} />
      <ImageLightboxModal image={lightboxImage} onClose={() => setLightboxImage(null)} />
      <UpdateAvailableModal />

      <SessionActionModals
        rewindDialogTarget={actions.rewindDialogTarget}
        rewindMode={actions.rewindMode}
        rewinding={actions.rewinding}
        onChangeRewindMode={actions.setRewindMode}
        onCloseRewind={() => actions.setRewindDialogTarget(null)}
        onConfirmRewind={() => void actions.handleConfirmRewind()}
        forkDialogTarget={actions.forkDialogTarget}
        forkTitle={actions.forkTitle}
        forkCreateWorktree={actions.forkCreateWorktree}
        forking={actions.forking}
        onChangeForkTitle={actions.setForkTitle}
        onChangeForkWorktree={actions.setForkCreateWorktree}
        onCloseFork={() => actions.setForkDialogTarget(null)}
        onConfirmFork={() => void actions.handleConfirmFork()}
        teamDisableConfirmOpen={teamDisableConfirmOpen}
        onCloseTeamDisable={() => setTeamDisableConfirmOpen(false)}
        onConfirmTeamDisable={() => {
          setTeamDisableConfirmOpen(false)
          void actions.commitTeamCollaboration(false)
        }}
      />

      <KnowledgeComposerDropDialog
        files={composerDrop.pendingDropFiles}
        localItems={composerDrop.pendingLocalItems}
        datasets={knowledge.datasets}
        mountedDatasetIds={knowledge.sessionMount.mountedDatasetIds}
        onAttachChatOnly={onAttachChatOnly}
        onSaveToKnowledgeBase={composerDrop.handleSaveFilesToKb}
        onAttachLocalChatOnly={composerDrop.handleAttachLocalChatOnly}
        onSaveLocalToKnowledgeBase={composerDrop.handleSaveLocalToKb}
        onClose={composerDrop.closeDropDialog}
      />

      {distillModalOpen && (
        <Suspense fallback={null}>
          <KnowledgeDistillModal
            open={distillModalOpen}
            onOpenChange={setDistillModalOpen}
            kbV2Client={knowledge.kbV2Client}
            datasets={knowledge.datasets}
            defaultDatasetId={knowledge.sessionMount.mountedDatasetIds[0] ?? null}
            sessionId={session.activeSessionId}
            turns={session.turns}
            onRefreshDatasets={knowledge.refreshDatasets}
            onToast={showToast}
          />
        </Suspense>
      )}

      {createWorkspaceOpen && (
        <Suspense fallback={null}>
          <CreateWorkspaceModal
            open={createWorkspaceOpen}
            client={client}
            currentWorkspace={client.getWorkspace() ?? undefined}
            onClose={() => setCreateWorkspaceOpen(false)}
            onCreated={(createdPath, allWorkspaces) => {
              set.setWorkspaces(allWorkspaces)
              showToast(t("appWave3.workspaceCreated"))
              if (createdPath) void actions.handleSwitchWorkspace(createdPath)
            }}
          />
        </Suspense>
      )}

      {editingWorkspace && (
        <Suspense fallback={null}>
          <EditWorkspaceModal
            workspace={editingWorkspace}
            client={client}
            onClose={() => setEditingWorkspace(null)}
            onSaved={(res, previousPath) => {
              set.setWorkspaces(res.workspaces ?? [])
              const updated = res.workspace
              const currentKey = (session.activeWorkspacePath || "").replace(/\\/g, "/").toLowerCase()
              const prevKey = previousPath.replace(/\\/g, "/").toLowerCase()
              if (updated && currentKey && currentKey === prevKey) {
                if (updated.path.replace(/\\/g, "/").toLowerCase() !== prevKey) {
                  void actions.handleSwitchWorkspace(updated.path)
                } else {
                  set.setWorkspaceName(updated.name)
                  set.setActiveWorkspaceAdditionalFolders(updated.additionalFolders ?? [])
                }
              }
              showToast(t("workspaceFolders.saveSuccess"))
            }}
            onRemoveWorkspace={async (wsPath) => {
              const list = await client.removeWorkspace(wsPath)
              set.setWorkspaces(list)
              showToast(t("appWave3.workspaceRemoved"))
              const currentKey = (session.activeWorkspacePath || "").replace(/\\/g, "/").toLowerCase()
              if (currentKey === wsPath.replace(/\\/g, "/").toLowerCase() && list.length > 0 && list[0].workspace) {
                void actions.handleSwitchWorkspace(list[0].workspace)
              }
            }}
          />
        </Suspense>
      )}

      {secretVaultOpen && onCloseSecretVault && (
        <Dialog open={secretVaultOpen} onOpenChange={(o) => !o && onCloseSecretVault()}>
          <DialogContent data-testid="iceberg-secret-entry-card">
            <DialogHeader>
              <DialogTitle className="flex items-center gap-1.5"><KeyRound className="h-4 w-4 text-emerald-600 dark:text-emerald-400" /><span>{t("iceberg.secretCardTitle")}</span></DialogTitle>
              <DialogDescription>{t("iceberg.secretCardDesc")}</DialogDescription>
            </DialogHeader>
            <div className="space-y-2.5 pt-2">
              {secretErr && <div className="rounded-lg border border-rose-500/30 bg-rose-500/10 px-2.5 py-1.5 text-[11.5px] text-rose-600 dark:text-rose-300">{secretErr}</div>}
              <div className="flex items-center gap-1.5">
                {(["runtime", "provider"] as const).map((tgt) => (
                  <button key={tgt} type="button" onClick={() => { setSecretTarget(tgt); setSecretSaved(false) }} className={cn("cursor-pointer rounded-md border px-2 py-0.5 text-[11px] font-medium", secretTarget === tgt ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "border-[var(--ai4j-border-default)] text-[var(--ai4j-text-muted)]")}>
                    {tgt === "runtime" ? "Runtime Vault" : "Provider"}
                  </button>
                ))}
              </div>
              <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
                <Input data-testid="secret-vault-name" value={secretName} onChange={(e) => { setSecretName(e.target.value); setSecretSaved(false) }} placeholder={t("iceberg.secretNamePlaceholder")} autoComplete="off" className="h-8 text-[12px]" />
                <Input data-testid="secret-vault-value" type="password" value={secretValue} onChange={(e) => { setSecretValue(e.target.value); setSecretSaved(false) }} onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); void handleSaveSecret() } }} placeholder={t("iceberg.secretValuePlaceholder")} autoComplete="new-password" className="h-8 text-[12px]" />
                <Input value={secretBaseUrl} onChange={(e) => setSecretBaseUrl(e.target.value)} placeholder="Base URL (optional)" autoComplete="off" className="h-8 text-[12px]" />
                <Input value={secretModel} onChange={(e) => setSecretModel(e.target.value)} placeholder="Model (optional)" autoComplete="off" className="h-8 text-[12px]" />
              </div>
              {secretSaved && <span data-testid="secret-vault-saved" className="inline-flex items-center gap-1 text-[11.5px] text-emerald-600 dark:text-emerald-400"><CheckCircle2 className="h-3.5 w-3.5" />{t("iceberg.secretSavedNotice")}</span>}
            </div>
            <DialogFooter>
              <Button variant="outline" size="sm" onClick={onCloseSecretVault}>{t("common.close")}</Button>
              <Button data-testid="secret-vault-save" size="sm" variant="primary" disabled={secretSaving || !secretName.trim() || !secretValue.trim()} onClick={() => void handleSaveSecret()}>
                {secretSaving ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Lock className="h-3.5 w-3.5" />}{t("iceberg.secretSaveLocal")}
              </Button>
            </DialogFooter>
          </DialogContent>
        </Dialog>
      )}

      <Toaster
        position="bottom-right"
        theme={theme}
        richColors
        toastOptions={{ className: "text-[12.5px] font-sans" }}
      />
    </>
  )
}

import { CheckCircle2, KeyRound, Loader2, Lock } from "lucide-react"
import { lazy, Suspense, useCallback, useEffect, useState, type Dispatch, type SetStateAction } from "react"
import { useTranslation } from "react-i18next"
import { Toaster } from "sonner"
import type { DesktopDaemonClient } from "@/api/client"
import {
  fetchQuitImpactSummary,
  hasTauriIpc,
  invokeConfirmFullQuit,
  invokeHideMainWindowToTray,
  type HostLifecycleMode,
  type QuitImpactSummary,
} from "@/api/hostLifecycleClient"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { useTrayRequestQuitListener } from "@/hooks/useTrayRequestQuitListener"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import { useAppUpdate } from "@/hooks/useAppUpdate"
import type { useComposerController } from "@/hooks/useComposerController"
import type { useComposerKnowledgeDrop } from "@/hooks/useComposerKnowledgeDrop"
import type { useConversationUtils } from "@/hooks/useConversationUtils"
import type { useIcebergWorkbench } from "@/hooks/useIcebergWorkbench"
import type { useKnowledgeState } from "@/hooks/useKnowledgeState"
import type { useSessionActions } from "@/hooks/useSessionActions"
import type { useShellChrome } from "@/hooks/useShellChrome"
import { cn } from "@/lib/utils"
import type { NavPage, SessionSnapshot, WorkbenchTab } from "@/types"

const CommandPaletteModal = lazy(() => import("@/components/CommandPaletteModal").then((m) => ({ default: m.CommandPaletteModal })))
const CreateWorkspaceModal = lazy(() => import("@/components/CreateWorkspaceModal").then((m) => ({ default: m.CreateWorkspaceModal })))
const EditWorkspaceModal = lazy(() => import("@/components/modals/EditWorkspaceModal").then((m) => ({ default: m.EditWorkspaceModal })))
const ImageLightboxModal = lazy(() => import("@/components/ai/DeliverableCard").then((m) => ({ default: m.ImageLightboxModal })))
const KnowledgeComposerDropDialog = lazy(() => import("@/components/workbench/KnowledgeComposerDropDialog").then((m) => ({ default: m.KnowledgeComposerDropDialog })))
const KnowledgeDistillModal = lazy(() => import("@/components/knowledge/KnowledgeDistillModal").then((m) => ({ default: m.KnowledgeDistillModal })))
const QuitImpactDialog = lazy(() => import("@/components/workbench/QuitImpactDialog").then((m) => ({ default: m.QuitImpactDialog })))
const SessionActionModals = lazy(() => import("@/components/modals/SessionActionModals").then((m) => ({ default: m.SessionActionModals })))
const ShortcutsModal = lazy(() => import("@/components/ShortcutsModal").then((m) => ({ default: m.ShortcutsModal })))
const UpdateAvailableModal = lazy(() => import("@/components/modals/UpdateAvailableModal").then((m) => ({ default: m.UpdateAvailableModal })))

export interface LightboxImageTarget { src: string; name: string; path?: string; downloadUrl?: string }
export interface AppModalsState { createWs: boolean; palette: boolean; shortcuts: boolean; distill: boolean; teamDisable: boolean; effort: boolean; overview: boolean }

export interface AppModalsHostProps {
  client: DesktopDaemonClient; hostLifecycleMode?: HostLifecycleMode; session: AppSessionState; actions: ReturnType<typeof useSessionActions>
  chrome: ReturnType<typeof useShellChrome>; conv: ReturnType<typeof useConversationUtils>; composer: ReturnType<typeof useComposerController>
  composerDrop: ReturnType<typeof useComposerKnowledgeDrop>; knowledge: ReturnType<typeof useKnowledgeState>; iceberg: ReturnType<typeof useIcebergWorkbench>
  isMac: boolean; isMobileViewport: boolean; sidebarOpen: boolean; rightDockOpen: boolean; modals: AppModalsState
  setModal: <K extends keyof AppModalsState>(key: K, val: boolean) => void
  lightboxImage: LightboxImageTarget | null; setLightboxImage: Dispatch<SetStateAction<LightboxImageTarget | null>>
  editingWorkspace: SessionSnapshot | null; setEditingWorkspace: Dispatch<SetStateAction<SessionSnapshot | null>>
  secretVaultOpen?: boolean; onOpenSecretVault: () => void; onToggleSidebar: () => void; onToggleRightDock: () => void
  onOpenPreview: () => void; workspaceName?: string; onOpenFile?: (path: string) => void; onOpenFilesPanel?: () => void
  onOpenCapabilitiesTab?: (tab: "plugins" | "mcp" | "automation" | "identities") => void
  onToggleSplitPane?: () => void
  onNavigate: (page: NavPage, tab?: WorkbenchTab) => void; showToast: (msg: string) => void
}

const EMPTY_SECRET = { target: "runtime" as "runtime" | "provider", name: "", baseUrl: "", model: "", value: "" }
const normPath = (p?: string | null) => (p || "").replace(/\\/g, "/").toLowerCase()

export function AppModalsHost(p: AppModalsHostProps) {
  const { t, i18n } = useTranslation()
  const { client, session, actions, chrome, conv, composer, composerDrop, knowledge, iceberg, modals, setModal, showToast } = p
  const activeLocale = i18n.language?.toLowerCase().startsWith("en") ? "en" : "zh-CN"
  const { set, applySnapshot } = session
  const secretVaultOpen = p.secretVaultOpen ?? false
  const appUpdate = useAppUpdate()
  const showSessionActions = Boolean(actions.rewindDialogTarget || actions.forkDialogTarget || modals.teamDisable)
  const showDropDialog = Boolean(composerDrop.pendingDropFiles?.length || composerDrop.pendingLocalItems?.length)
  const [secret, setSecret] = useState(EMPTY_SECRET)
  const [secretUi, setSecretUi] = useState<{ saving: boolean; saved: boolean; err: string | null }>({ saving: false, saved: false, err: null })
  const [trayQuitOpen, setTrayQuitOpen] = useState(false)
  const [trayQuitSummary, setTrayQuitSummary] = useState<QuitImpactSummary | null>(null)

  const handleTrayRequestQuit = useCallback((payload?: Partial<QuitImpactSummary> | null) => {
    const mode = p.hostLifecycleMode ?? "desktop_managed"
    if (payload && typeof payload.activeRunCount === "number" && typeof payload.willKillDaemon === "boolean") {
      setTrayQuitSummary({
        mode: payload.mode ?? mode,
        willKillDaemon: payload.willKillDaemon,
        daemonRunning: payload.daemonRunning ?? true,
        activeRunCount: payload.activeRunCount,
        enabledScheduleCount: typeof payload.enabledScheduleCount === "number" ? payload.enabledScheduleCount : (payload.impactedSchedules?.length ?? 0),
        impactedSchedules: Array.isArray(payload.impactedSchedules) ? payload.impactedSchedules : [],
        recommendedAction: payload.recommendedAction ?? (payload.willKillDaemon ? "hide_to_tray" : "safe_quit_detached"),
        summaryMessage: payload.summaryMessage ?? "",
      })
      setTrayQuitOpen(true)
      return
    }
    void fetchQuitImpactSummary(client, mode, activeLocale).then((summary) => {
      setTrayQuitSummary(summary)
      setTrayQuitOpen(true)
    }).catch((err) => showToast(err instanceof Error ? err.message : String(err)))
  }, [activeLocale, client, p.hostLifecycleMode, showToast])

  useTrayRequestQuitListener(handleTrayRequestQuit)

  useEffect(() => {
    setSecret((prev) => ({ ...EMPTY_SECRET, target: prev.target }))
    setSecretUi({ saving: false, saved: false, err: null })
  }, [session.activeWorkspacePath, secretVaultOpen])

  const patchSecret = (patch: Partial<typeof EMPTY_SECRET>) => {
    setSecret((prev) => ({ ...prev, ...patch }))
    setSecretUi((prev) => (prev.saved ? { ...prev, saved: false } : prev))
  }

  const handleSaveSecret = async () => {
    if (!secret.name.trim() || !secret.value.trim()) return
    setSecretUi({ saving: true, saved: false, err: null })
    try {
      await iceberg.handleSaveSecretLocally({ target: secret.target, name: secret.name.trim(), secret: secret.value.trim(), baseUrl: secret.baseUrl.trim() || undefined, model: secret.model.trim() || undefined })
      setSecret((prev) => ({ ...EMPTY_SECRET, target: prev.target }))
      setSecretUi({ saving: false, saved: true, err: null })
    } catch (err) { setSecretUi({ saving: false, saved: false, err: err instanceof Error ? err.message : String(err) }) }
  }

  return (
    <>
      {modals.palette && (
        <Suspense fallback={null}>
          <CommandPaletteModal
            open={modals.palette} onClose={() => setModal("palette", false)} isMac={p.isMac} theme={chrome.theme}
            client={client} activeWorkspaceName={p.workspaceName} onOpenFile={p.onOpenFile} onOpenFilesPanel={p.onOpenFilesPanel} onOpenCapabilitiesTab={p.onOpenCapabilitiesTab}
            sidebarOpen={p.isMobileViewport ? chrome.mobileDrawerOpen : p.sidebarOpen} rightDockOpen={p.rightDockOpen}
            sessions={session.sessions} activeSessionId={session.activeSessionId} workspaces={session.workspaces} activeWorkspacePath={session.activeWorkspacePath}
            onSelectWorkspace={(wsPath) => void actions.handleSwitchWorkspace(wsPath)} models={session.modelCatalog.map((m) => m.id)} activeModel={session.model}
            onSelectModel={(m) => void client.saveProvider({ provider: session.config?.provider ?? "openai", protocol: session.protocol, model: m, ...(session.config?.activeProfile ? { profileName: session.config.activeProfile } : {}), ...(session.reasoningEffort && session.reasoningEffort !== "default" ? { reasoningEffort: session.reasoningEffort } : {}) }).then((res) => {
              set.setConfig(res.config)
              applySnapshot(res.session, { syncBusy: false })
              showToast(t("appWave3.modelSwitched", { model: m }))
            })}
            onNewSession={() => void actions.handleNewSession()} onCompact={() => void actions.handleCompact()} onUndo={() => void actions.handleUndo()}
            onExportMarkdown={() => void conv.exportConversationMarkdown()} onOpenDistillKnowledge={session.turns.length > 0 ? () => setModal("distill", true) : undefined}
            onOpenSecretVault={p.onOpenSecretVault} onToggleTheme={chrome.handleToggleTheme} onToggleSidebar={p.onToggleSidebar} onToggleRightDock={p.onToggleRightDock}
            onOpenPreview={p.onOpenPreview} onOpenShortcuts={() => setModal("shortcuts", true)} onNavigate={p.onNavigate}
            onToggleSplitPane={p.onToggleSplitPane}
            onResumeSession={(sid) => void actions.handleResumeSession(sid)}
          />
        </Suspense>
      )}
      {modals.shortcuts && (
        <Suspense fallback={null}>
          <ShortcutsModal open={modals.shortcuts} isMac={p.isMac} onClose={() => setModal("shortcuts", false)} />
        </Suspense>
      )}
      {p.lightboxImage && (
        <Suspense fallback={null}>
          <ImageLightboxModal image={p.lightboxImage} onClose={() => p.setLightboxImage(null)} />
        </Suspense>
      )}
      {appUpdate.update && appUpdate.modalOpen && (
        <Suspense fallback={null}>
          <UpdateAvailableModal />
        </Suspense>
      )}
      {showSessionActions && (
        <Suspense fallback={null}>
          <SessionActionModals
            rewindDialogTarget={actions.rewindDialogTarget} rewindMode={actions.rewindMode} rewinding={actions.rewinding}
            onChangeRewindMode={actions.setRewindMode} onCloseRewind={() => actions.setRewindDialogTarget(null)} onConfirmRewind={() => void actions.handleConfirmRewind()}
            forkDialogTarget={actions.forkDialogTarget} forkTitle={actions.forkTitle} forkCreateWorktree={actions.forkCreateWorktree} forking={actions.forking}
            onChangeForkTitle={actions.setForkTitle} onChangeForkWorktree={actions.setForkCreateWorktree} onCloseFork={() => actions.setForkDialogTarget(null)} onConfirmFork={() => void actions.handleConfirmFork()}
            teamDisableConfirmOpen={modals.teamDisable} onCloseTeamDisable={() => setModal("teamDisable", false)}
            onConfirmTeamDisable={() => {
              setModal("teamDisable", false)
              void actions.commitTeamCollaboration(false)
            }}
          />
        </Suspense>
      )}
      {showDropDialog && (
        <Suspense fallback={null}>
          <KnowledgeComposerDropDialog
            files={composerDrop.pendingDropFiles} localItems={composerDrop.pendingLocalItems} datasets={knowledge.datasets}
            mountedDatasetIds={knowledge.sessionMount.mountedDatasetIds} onAttachChatOnly={(dropped) => void composer.handleFilePick(dropped)}
            onSaveToKnowledgeBase={composerDrop.handleSaveFilesToKb} onAttachLocalChatOnly={composerDrop.handleAttachLocalChatOnly}
            onSaveLocalToKnowledgeBase={composerDrop.handleSaveLocalToKb} onClose={composerDrop.closeDropDialog}
          />
        </Suspense>
      )}
      {modals.distill && <Suspense fallback={null}><KnowledgeDistillModal open={modals.distill} onOpenChange={(o) => setModal("distill", o)} kbV2Client={knowledge.kbV2Client} datasets={knowledge.datasets} defaultDatasetId={knowledge.sessionMount.mountedDatasetIds[0] ?? null} sessionId={session.activeSessionId} turns={session.turns} onRefreshDatasets={knowledge.refreshDatasets} onToast={showToast} /></Suspense>}
      {modals.createWs && (
        <Suspense fallback={null}>
          <CreateWorkspaceModal open={modals.createWs} client={client} currentWorkspace={client.getWorkspace() ?? undefined} onClose={() => setModal("createWs", false)} onCreated={(createdPath, all) => {
            set.setWorkspaces(all)
            showToast(t("appWave3.workspaceCreated"))
            if (createdPath) void actions.handleSwitchWorkspace(createdPath)
          }} />
        </Suspense>
      )}
      {p.editingWorkspace && (
        <Suspense fallback={null}>
          <EditWorkspaceModal
            workspace={p.editingWorkspace} client={client} onClose={() => p.setEditingWorkspace(null)}
            onSaved={(res, prevPath) => {
              set.setWorkspaces(res.workspaces ?? [])
              const upd = res.workspace
              if (upd && normPath(session.activeWorkspacePath) && normPath(session.activeWorkspacePath) === normPath(prevPath)) {
                if (normPath(upd.path) !== normPath(prevPath)) void actions.handleSwitchWorkspace(upd.path)
                else {
                  set.setWorkspaceName(upd.name)
                  set.setActiveWorkspaceAdditionalFolders(upd.additionalFolders ?? [])
                }
              }
              showToast(t("workspaceFolders.saveSuccess"))
            }}
            onRemoveWorkspace={async (wsPath) => {
              const list = await client.removeWorkspace(wsPath)
              set.setWorkspaces(list)
              showToast(t("appWave3.workspaceRemoved"))
              if (normPath(session.activeWorkspacePath) === normPath(wsPath) && list[0]?.workspace) void actions.handleSwitchWorkspace(list[0].workspace)
            }}
          />
        </Suspense>
      )}
      {secretVaultOpen && (
        <Dialog open={secretVaultOpen} onOpenChange={(o) => !o && iceberg.setShowSecretEntryCard(false)}>
          <DialogContent data-testid="iceberg-secret-entry-card">
            <DialogHeader><DialogTitle className="flex items-center gap-1.5"><KeyRound className="h-4 w-4 text-emerald-600 dark:text-emerald-400" /><span>{t("iceberg.secretCardTitle")}</span></DialogTitle><DialogDescription>{t("iceberg.secretCardDesc")}</DialogDescription></DialogHeader>
            <div className="space-y-2.5 pt-2">
              {secretUi.err && <div className="rounded-lg border border-rose-500/30 bg-rose-500/10 px-2.5 py-1.5 text-[12px] text-rose-600 dark:text-rose-300">{secretUi.err}</div>}
              <div className="flex items-center gap-1.5">{(["runtime", "provider"] as const).map((tgt) => <button key={tgt} type="button" onClick={() => patchSecret({ target: tgt })} className={cn("cursor-pointer rounded-md border px-2 py-0.5 text-[12px] font-medium", secret.target === tgt ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "border-[var(--ai4j-border-default)] text-[var(--ai4j-text-muted)]")}>{tgt === "runtime" ? "Runtime Vault" : "Provider"}</button>)}</div>
              <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
                <Input data-testid="secret-vault-name" value={secret.name} onChange={(e) => patchSecret({ name: e.target.value })} placeholder={t("iceberg.secretNamePlaceholder")} autoComplete="off" className="h-8 text-[12px]" />
                <Input data-testid="secret-vault-value" type="password" value={secret.value} onChange={(e) => patchSecret({ value: e.target.value })} onKeyDown={(e) => {
                  if (e.key === "Enter") {
                    e.preventDefault()
                    void handleSaveSecret()
                  }
                }} placeholder={t("iceberg.secretValuePlaceholder")} autoComplete="new-password" className="h-8 text-[12px]" />
                <Input value={secret.baseUrl} onChange={(e) => patchSecret({ baseUrl: e.target.value })} placeholder="Base URL (optional)" autoComplete="off" className="h-8 text-[12px]" />
                <Input value={secret.model} onChange={(e) => patchSecret({ model: e.target.value })} placeholder="Model (optional)" autoComplete="off" className="h-8 text-[12px]" />
              </div>
              {secretUi.saved && <span data-testid="secret-vault-saved" className="inline-flex items-center gap-1 text-[12px] text-emerald-600 dark:text-emerald-400"><CheckCircle2 className="h-3.5 w-3.5" />{t("iceberg.secretSavedNotice")}</span>}
            </div>
            <DialogFooter>
              <Button variant="outline" size="sm" onClick={() => iceberg.setShowSecretEntryCard(false)}>{t("common.close")}</Button>
              <Button data-testid="secret-vault-save" size="sm" variant="primary" disabled={secretUi.saving || !secret.name.trim() || !secret.value.trim()} onClick={() => void handleSaveSecret()}>{secretUi.saving ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Lock className="h-3.5 w-3.5" />}{t("iceberg.secretSaveLocal")}</Button>
            </DialogFooter>
          </DialogContent>
        </Dialog>
      )}
      {trayQuitOpen && (
        <Suspense fallback={null}>
          <QuitImpactDialog
            open={trayQuitOpen}
            onOpenChange={setTrayQuitOpen}
            summary={trayQuitSummary}
            activeLocale={activeLocale}
            onHideToTray={() => {
              setTrayQuitOpen(false)
              if (hasTauriIpc()) void invokeHideMainWindowToTray().catch((err) => showToast(err instanceof Error ? err.message : String(err)))
            }}
            onConfirmQuit={() => {
              setTrayQuitOpen(false)
              if (hasTauriIpc()) void invokeConfirmFullQuit().catch((err) => showToast(err instanceof Error ? err.message : String(err)))
            }}
          />
        </Suspense>
      )}
      <Toaster position="bottom-right" theme={chrome.theme} richColors toastOptions={{ className: "text-[12px] font-sans" }} />
    </>
  )
}

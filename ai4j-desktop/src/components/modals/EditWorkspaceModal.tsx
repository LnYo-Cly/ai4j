import { Folder, Loader2 } from "lucide-react"
import type React from "react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { ModalAlert, ModalCloseButton } from "@/components/modals/modalFormPrimitives"
import { WorkspaceFolderListEditor } from "@/components/modals/WorkspaceFolderListEditor"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { canUseNativeFolderPicker, pickNativeFolder } from "@/lib/nativeDialog"
import { isDefaultWorkspaceName, resolveDisplayWorkspaceName } from "@/lib/sessionTitle"
import { addAdditionalFolder, folderBasename, normalizeAdditionalFolders, promoteFolderToPrimary, removeAdditionalFolder, removePrimaryFolder, toggleAdditionalFolderWritable } from "@/lib/workspaceFolders"
import type { SessionSnapshot, WorkspaceCreateResponse, WorkspaceFolderItem } from "@/types"

interface EditWorkspaceModalProps {
  workspace: SessionSnapshot | null; client: DesktopDaemonClient; onClose: () => void
  onSaved: (res: WorkspaceCreateResponse, previousPath: string) => void; onRemoveWorkspace: (path: string) => Promise<void>
}

export const EditWorkspaceModal: React.FC<EditWorkspaceModalProps> = ({ workspace, client, onClose, onSaved, onRemoveWorkspace }) => {
  const { t } = useTranslation()
  const isBuiltinDefault = Boolean(workspace && (workspace.sourceType === "default" || workspace.kind === "default" || isDefaultWorkspaceName(workspace.workspaceName)))
  const nativePickerAvailable = canUseNativeFolderPicker({ isLocalTarget: client.getTarget().isLocal })
  const [name, setName] = useState("")
  const [primaryPath, setPrimaryPath] = useState("")
  const [additionalFolders, setAdditionalFolders] = useState<WorkspaceFolderItem[]>([])
  const [busyMode, setBusyMode] = useState<"picking" | "saving" | "removing" | null>(null)
  const [confirmRemove, setConfirmRemove] = useState(false)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    if (!workspace) return
    setName(isDefaultWorkspaceName(workspace.workspaceName) ? resolveDisplayWorkspaceName(workspace.workspaceName, t("appWave3.defaultWorkspace")) : workspace.workspaceName || folderBasename(workspace.workspace))
    setPrimaryPath(workspace.workspace)
    setAdditionalFolders(normalizeAdditionalFolders(workspace.workspace, workspace.additionalFolders))
    setConfirmRemove(false)
    setBusyMode(null)
    setError(null)
  }, [workspace, t])

  if (!workspace) return null

  const applyFolders = (next: { primaryPath: string; additionalFolders: WorkspaceFolderItem[] } | null) => {
    if (!next) return
    setPrimaryPath(next.primaryPath)
    setAdditionalFolders(next.additionalFolders)
  }

  const runAction = async (mode: "picking" | "saving" | "removing", task: () => Promise<void>, fallbackErr?: string) => {
    if (busyMode) return
    setBusyMode(mode)
    setError(null)
    try { await task() } catch (e) { setError(e instanceof Error ? e.message : (fallbackErr ?? String(e))) } finally { setBusyMode(null) }
  }

  const handleSave = () => {
    if (!primaryPath.trim()) return
    void runAction("saving", async () => {
      const res = await client.updateWorkspace({
        path: workspace.workspace,
        primaryPath: isBuiltinDefault ? workspace.workspace : primaryPath.trim(),
        name: isBuiltinDefault ? undefined : name.trim() || folderBasename(primaryPath),
        additionalFolders,
      })
      onSaved(res, workspace.workspace)
      onClose()
    })
  }

  return (
    <Dialog open onOpenChange={(next) => { if (!next && !busyMode) onClose() }}>
      <DialogContent hideClose className="w-[min(92vw,520px)] max-w-[520px] gap-0 overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-0 shadow-[var(--ai4j-shadow-lg)]">
        <div className="flex items-center justify-between px-5 pt-5 pb-3">
          <DialogTitle className="text-[17px] font-semibold text-[var(--ai4j-text-primary)]">{t("workspaceFolders.editProjectTitle")}</DialogTitle>
          <ModalCloseButton onClick={onClose} disabled={busyMode === "saving" || busyMode === "removing"} ariaLabel={t("common.close")} className="flex h-7 w-7 items-center justify-center p-0" />
        </div>
        <div className="space-y-4 px-5 pb-5">
          <div className="flex items-center overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] focus-within:border-[var(--ai4j-accent)] focus-within:bg-[var(--ai4j-surface-0)] focus-within:ring-2 focus-within:ring-[var(--ai4j-accent-soft)]">
            <div className="flex h-10 w-10 shrink-0 items-center justify-center border-r border-[var(--ai4j-border-subtle)] text-[var(--ai4j-text-muted)]"><Folder className="h-4 w-4" /></div>
            <input value={name} disabled={isBuiltinDefault || busyMode === "saving"} onChange={(e) => setName(e.target.value)} placeholder={t("workspaceFolders.projectNamePlaceholder")}
              onKeyDown={(e) => {
                if (e.key === "Enter" && busyMode !== "saving") {
                  e.preventDefault()
                  handleSave()
                }
              }}
              className="h-10 flex-1 bg-transparent px-3 text-[13.5px] font-medium text-[var(--ai4j-text-primary)] outline-none disabled:opacity-60" />
          </div>

          <div className="space-y-2">
            <span className="text-[12.5px] font-medium text-[var(--ai4j-text-secondary)]">{t("workspaceFolders.sourceFolders")}</span>
            <WorkspaceFolderListEditor primaryPath={primaryPath} additionalFolders={additionalFolders} allowChangePrimary={!isBuiltinDefault} nativePickerAvailable={nativePickerAvailable}
              pickingFolder={busyMode === "picking"} disabled={busyMode === "saving" || busyMode === "removing"}
              onPickNativeAddFolder={() => void runAction("picking", async () => {
                const picked = await pickNativeFolder({ defaultPath: primaryPath || workspace.workspace, title: t("workspaceFolders.addFolder") })
                if (picked) setAdditionalFolders((prev) => addAdditionalFolder(primaryPath, prev, picked, false))
              }, t("workspaceFolders.pickAdditionalFailed"))}
              onAddManualFolderPath={(raw) => setAdditionalFolders((prev) => addAdditionalFolder(primaryPath, prev, raw, false))}
              onRemovePrimary={() => applyFolders(removePrimaryFolder(primaryPath, additionalFolders))}
              onRemoveAdditional={(p) => setAdditionalFolders((prev) => removeAdditionalFolder(prev, p))}
              onToggleWritable={(p) => setAdditionalFolders((prev) => toggleAdditionalFolderWritable(prev, p))}
              onPromotePrimary={(p) => applyFolders(promoteFolderToPrimary(primaryPath, additionalFolders, p))} />
            <p className="text-[11px] leading-relaxed text-[var(--ai4j-text-dim)]">{t(isBuiltinDefault ? "workspaceFolders.defaultWorkspacePrimaryLocked" : "workspaceFolders.sourceFoldersHint")}</p>
          </div>

          {error && <ModalAlert className="rounded-lg break-all">{error}</ModalAlert>}

          {confirmRemove ? (
            <div className="rounded-xl border border-rose-500/30 bg-rose-500/10 p-3">
              <div className="text-[12.5px] font-medium text-rose-700 dark:text-rose-300">{t("workspaceFolders.removeConfirmTitle", { name: name || workspace.workspaceName })}</div>
              <p className="mt-1 text-[11.5px] text-rose-600/85 dark:text-rose-300/85">{t("workspaceFolders.removeConfirmDesc")}</p>
              <div className="mt-3 flex items-center justify-end gap-2">
                <Button variant="ghost" size="sm" disabled={busyMode === "removing"} onClick={() => setConfirmRemove(false)}>{t("common.cancel")}</Button>
                <button type="button" disabled={busyMode === "removing"} onClick={() => void runAction("removing", async () => {
                  await onRemoveWorkspace(workspace.workspace)
                  onClose()
                })} className="inline-flex h-8 items-center gap-1.5 rounded-lg bg-rose-600 px-3 text-[12px] font-medium text-white hover:bg-rose-700 disabled:opacity-50 cursor-pointer">
                  {busyMode === "removing" && <Loader2 className="h-3.5 w-3.5 animate-spin" />}<span>{t("common.confirmRemove")}</span>
                </button>
              </div>
            </div>
          ) : (
            <div className="flex items-center justify-between pt-1">
              {!isBuiltinDefault ? (
                <button type="button" disabled={busyMode === "saving"} onClick={() => setConfirmRemove(true)} className="h-9 rounded-xl bg-rose-500/12 px-3.5 text-[12.5px] font-medium text-rose-600 transition hover:bg-rose-500/20 disabled:opacity-50 dark:text-rose-300 cursor-pointer">{t("workspaceFolders.removeLocalProject")}</button>
              ) : <span />}
              <div className="flex items-center gap-2">
                <Button variant="ghost" disabled={busyMode === "saving"} onClick={onClose} className="h-9 rounded-xl px-4 text-[13px]">{t("common.cancel")}</Button>
                <Button variant="primary" disabled={busyMode === "saving" || !primaryPath.trim()} onClick={handleSave} className="h-9 rounded-xl px-4 text-[13px]">
                  {busyMode === "saving" && <Loader2 className="h-3.5 w-3.5 animate-spin" />}<span>{t("common.save")}</span>
                </Button>
              </div>
            </div>
          )}
        </div>
      </DialogContent>
    </Dialog>
  )
}

import React, { useEffect, useState } from "react"
import { AlertCircle, Folder, Loader2, X } from "lucide-react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { WorkspaceFolderListEditor } from "@/components/modals/WorkspaceFolderListEditor"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { canUseNativeFolderPicker, pickNativeFolder } from "@/lib/nativeDialog"
import {
  addAdditionalFolder,
  folderBasename,
  normalizeAdditionalFolders,
  promoteFolderToPrimary,
  removeAdditionalFolder,
  removePrimaryFolder,
  toggleAdditionalFolderWritable,
} from "@/lib/workspaceFolders"
import type { SessionSnapshot, WorkspaceCreateResponse, WorkspaceFolderItem } from "@/types"

interface EditWorkspaceModalProps {
  workspace: SessionSnapshot | null
  client: DesktopDaemonClient
  onClose: () => void
  onSaved: (res: WorkspaceCreateResponse, previousPath: string) => void
  onRemoveWorkspace: (path: string) => Promise<void>
}

export const EditWorkspaceModal: React.FC<EditWorkspaceModalProps> = ({
  workspace,
  client,
  onClose,
  onSaved,
  onRemoveWorkspace,
}) => {
  const { t } = useTranslation()
  const open = Boolean(workspace)
  const isBuiltinDefault = Boolean(
    workspace && (workspace.sourceType === "default" || workspace.kind === "default" || workspace.workspaceName === "默认工作区"),
  )
  const nativePickerAvailable = canUseNativeFolderPicker({
    isLocalTarget: client.getTarget().isLocal,
  })

  const [name, setName] = useState("")
  const [primaryPath, setPrimaryPath] = useState("")
  const [additionalFolders, setAdditionalFolders] = useState<WorkspaceFolderItem[]>([])
  const [picking, setPicking] = useState(false)
  const [saving, setSaving] = useState(false)
  const [confirmRemove, setConfirmRemove] = useState(false)
  const [removing, setRemoving] = useState(false)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    if (!workspace) return
    setName(workspace.workspaceName || folderBasename(workspace.workspace))
    setPrimaryPath(workspace.workspace)
    setAdditionalFolders(normalizeAdditionalFolders(workspace.workspace, workspace.additionalFolders))
    setConfirmRemove(false)
    setRemoving(false)
    setSaving(false)
    setError(null)
  }, [workspace])

  if (!workspace) return null

  const handlePickAddFolder = async () => {
    if (picking || saving) return
    setPicking(true)
    setError(null)
    try {
      const picked = await pickNativeFolder({
        defaultPath: primaryPath || workspace.workspace,
        title: t("workspaceFolders.addFolder"),
      })
      if (picked) {
        setAdditionalFolders((prev) => addAdditionalFolder(primaryPath, prev, picked, false))
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : t("workspaceFolders.pickAdditionalFailed"))
    } finally {
      setPicking(false)
    }
  }

  const handleSave = async () => {
    if (!primaryPath.trim() || saving) return
    setSaving(true)
    setError(null)
    try {
      const res = await client.updateWorkspace({
        path: workspace.workspace,
        primaryPath: isBuiltinDefault ? workspace.workspace : primaryPath.trim(),
        name: isBuiltinDefault ? undefined : name.trim() || folderBasename(primaryPath),
        additionalFolders,
      })
      onSaved(res, workspace.workspace)
      onClose()
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e))
    } finally {
      setSaving(false)
    }
  }

  const handleConfirmRemove = async () => {
    if (removing) return
    setRemoving(true)
    setError(null)
    try {
      await onRemoveWorkspace(workspace.workspace)
      onClose()
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e))
    } finally {
      setRemoving(false)
    }
  }

  return (
    <Dialog open={open} onOpenChange={(next) => { if (!next && !saving && !removing && !picking) onClose() }}>
      <DialogContent className="w-[min(92vw,520px)] max-w-[520px] gap-0 overflow-hidden rounded-2xl border border-zinc-200/90 bg-white p-0 shadow-2xl dark:border-zinc-800 dark:bg-[#18181B]">
        <div className="flex items-center justify-between px-5 pt-5 pb-3">
          <DialogTitle className="text-[17px] font-semibold text-zinc-900 dark:text-zinc-100">
            {t("workspaceFolders.editProjectTitle")}
          </DialogTitle>
          <button
            type="button"
            disabled={saving || removing}
            onClick={onClose}
            className="flex h-7 w-7 items-center justify-center rounded-lg text-zinc-400 transition hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <div className="space-y-4 px-5 pb-5">
          {/* Project display name input (matches Fig 2) */}
          <div className="flex items-center overflow-hidden rounded-xl border border-zinc-200 bg-zinc-50/60 focus-within:border-blue-500 focus-within:bg-white focus-within:ring-2 focus-within:ring-blue-500/15 dark:border-zinc-700/80 dark:bg-[#111114] dark:focus-within:border-blue-500/70 dark:focus-within:bg-[#141418]">
            <div className="flex h-10 w-10 shrink-0 items-center justify-center border-r border-zinc-200/80 text-zinc-500 dark:border-zinc-800 dark:text-zinc-400">
              <Folder className="h-4 w-4" />
            </div>
            <input
              value={name}
              disabled={isBuiltinDefault || saving}
              onChange={(e) => setName(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter" && !saving) {
                  e.preventDefault()
                  void handleSave()
                }
              }}
              placeholder={t("workspaceFolders.projectNamePlaceholder")}
              className="h-10 flex-1 bg-transparent px-3 text-[13.5px] font-medium text-zinc-900 outline-none disabled:opacity-60 dark:text-zinc-100"
            />
          </div>

          {/* Source folders list */}
          <div className="space-y-2">
            <div className="flex items-baseline justify-between gap-2">
              <span className="text-[12.5px] font-medium text-zinc-700 dark:text-zinc-300">
                {t("workspaceFolders.sourceFolders")}
              </span>
            </div>
            <WorkspaceFolderListEditor
              primaryPath={primaryPath}
              additionalFolders={additionalFolders}
              allowChangePrimary={!isBuiltinDefault}
              nativePickerAvailable={nativePickerAvailable}
              pickingFolder={picking}
              disabled={saving || removing}
              onPickNativeAddFolder={() => void handlePickAddFolder()}
              onAddManualFolderPath={(raw) =>
                setAdditionalFolders((prev) => addAdditionalFolder(primaryPath, prev, raw, false))
              }
              onRemovePrimary={() => {
                const next = removePrimaryFolder(primaryPath, additionalFolders)
                if (next) {
                  setPrimaryPath(next.primaryPath)
                  setAdditionalFolders(next.additionalFolders)
                }
              }}
              onRemoveAdditional={(p) =>
                setAdditionalFolders((prev) => removeAdditionalFolder(prev, p))
              }
              onToggleWritable={(p) =>
                setAdditionalFolders((prev) => toggleAdditionalFolderWritable(prev, p))
              }
              onPromotePrimary={(p) => {
                const next = promoteFolderToPrimary(primaryPath, additionalFolders, p)
                setPrimaryPath(next.primaryPath)
                setAdditionalFolders(next.additionalFolders)
              }}
            />
            <p className="text-[11px] leading-relaxed text-zinc-400 dark:text-zinc-500">
              {isBuiltinDefault
                ? t("workspaceFolders.defaultWorkspacePrimaryLocked")
                : t("workspaceFolders.sourceFoldersHint")}
            </p>
          </div>

          {error && (
            <div className="flex items-start gap-2 rounded-lg border border-rose-500/30 bg-rose-500/10 px-3 py-2 text-[12px] text-rose-600 dark:text-rose-300">
              <AlertCircle className="mt-0.5 h-3.5 w-3.5 shrink-0" />
              <span className="break-all">{error}</span>
            </div>
          )}

          {confirmRemove ? (
            <div className="rounded-xl border border-rose-500/30 bg-rose-50/70 p-3 dark:bg-rose-500/10">
              <div className="text-[12.5px] font-medium text-rose-700 dark:text-rose-300">
                {t("workspaceFolders.removeConfirmTitle", { name: name || workspace.workspaceName })}
              </div>
              <p className="mt-1 text-[11.5px] text-rose-600/80 dark:text-rose-300/80">
                {t("workspaceFolders.removeConfirmDesc")}
              </p>
              <div className="mt-3 flex items-center justify-end gap-2">
                <button
                  type="button"
                  disabled={removing}
                  onClick={() => setConfirmRemove(false)}
                  className="h-8 rounded-lg px-3 text-[12px] text-zinc-600 hover:bg-zinc-200/70 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                >
                  {t("common.cancel")}
                </button>
                <button
                  type="button"
                  disabled={removing}
                  onClick={() => void handleConfirmRemove()}
                  className="inline-flex h-8 items-center gap-1.5 rounded-lg bg-rose-600 px-3 text-[12px] font-medium text-white hover:bg-rose-700 disabled:opacity-50 cursor-pointer"
                >
                  {removing && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                  <span>{t("common.confirmRemove")}</span>
                </button>
              </div>
            </div>
          ) : (
            <div className="flex items-center justify-between pt-1">
              {!isBuiltinDefault ? (
                <button
                  type="button"
                  disabled={saving}
                  onClick={() => setConfirmRemove(true)}
                  className="h-9 rounded-xl bg-rose-50 px-3.5 text-[12.5px] font-medium text-rose-600 transition hover:bg-rose-100 disabled:opacity-50 dark:bg-rose-500/14 dark:text-rose-300 dark:hover:bg-rose-500/22 cursor-pointer"
                >
                  {t("workspaceFolders.removeLocalProject")}
                </button>
              ) : (
                <span />
              )}

              <div className="flex items-center gap-2">
                <button
                  type="button"
                  disabled={saving}
                  onClick={onClose}
                  className="h-9 rounded-xl px-4 text-[13px] font-medium text-zinc-500 transition hover:bg-zinc-100 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
                >
                  {t("common.cancel")}
                </button>
                <button
                  type="button"
                  disabled={saving || !primaryPath.trim()}
                  onClick={() => void handleSave()}
                  className="inline-flex h-9 items-center gap-1.5 rounded-xl bg-zinc-900 px-4 text-[13px] font-medium text-white shadow-2xs transition hover:bg-zinc-700 disabled:opacity-50 dark:bg-zinc-100 dark:text-zinc-900 dark:hover:bg-white cursor-pointer"
                >
                  {saving && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                  <span>{t("common.save")}</span>
                </button>
              </div>
            </div>
          )}
        </div>
      </DialogContent>
    </Dialog>
  )
}

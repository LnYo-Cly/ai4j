import type React from "react"
import { useEffect, useState } from "react"
import { AlertCircle, Folder, Loader2, X } from "lucide-react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { WorkspaceFolderListEditor } from "@/components/modals/WorkspaceFolderListEditor"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { canUseNativeFolderPicker, pickNativeFolder } from "@/lib/nativeDialog"
import { isDefaultWorkspaceName, resolveDisplayWorkspaceName } from "@/lib/sessionTitle"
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
    workspace &&
      (workspace.sourceType === "default" ||
        workspace.kind === "default" ||
        isDefaultWorkspaceName(workspace.workspaceName)),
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
    setName(
      isDefaultWorkspaceName(workspace.workspaceName)
        ? resolveDisplayWorkspaceName(workspace.workspaceName, t("appWave3.defaultWorkspace"))
        : workspace.workspaceName || folderBasename(workspace.workspace),
    )
    setPrimaryPath(workspace.workspace)
    setAdditionalFolders(normalizeAdditionalFolders(workspace.workspace, workspace.additionalFolders))
    setConfirmRemove(false)
    setRemoving(false)
    setSaving(false)
    setError(null)
  }, [workspace, t])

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
      <DialogContent hideClose className="w-[min(92vw,520px)] max-w-[520px] gap-0 overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-0 shadow-[var(--ai4j-shadow-lg)]">
        <div className="flex items-center justify-between px-5 pt-5 pb-3">
          <DialogTitle className="text-[17px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("workspaceFolders.editProjectTitle")}
          </DialogTitle>
          <button
            type="button"
            disabled={saving || removing}
            onClick={onClose}
            aria-label={t("common.close")}
            className="flex h-7 w-7 items-center justify-center rounded-lg text-[var(--ai4j-text-dim)] transition hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <div className="space-y-4 px-5 pb-5">
          <div className="flex items-center overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] focus-within:border-[var(--ai4j-accent)] focus-within:bg-[var(--ai4j-surface-0)] focus-within:ring-2 focus-within:ring-[var(--ai4j-accent-soft)]">
            <div className="flex h-10 w-10 shrink-0 items-center justify-center border-r border-[var(--ai4j-border-subtle)] text-[var(--ai4j-text-muted)]">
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
              className="h-10 flex-1 bg-transparent px-3 text-[13.5px] font-medium text-[var(--ai4j-text-primary)] outline-none disabled:opacity-60"
            />
          </div>

          <div className="space-y-2">
            <div className="flex items-baseline justify-between gap-2">
              <span className="text-[12.5px] font-medium text-[var(--ai4j-text-secondary)]">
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
            <p className="text-[11px] leading-relaxed text-[var(--ai4j-text-dim)]">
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
            <div className="rounded-xl border border-rose-500/30 bg-rose-500/10 p-3">
              <div className="text-[12.5px] font-medium text-rose-700 dark:text-rose-300">
                {t("workspaceFolders.removeConfirmTitle", { name: name || workspace.workspaceName })}
              </div>
              <p className="mt-1 text-[11.5px] text-rose-600/85 dark:text-rose-300/85">
                {t("workspaceFolders.removeConfirmDesc")}
              </p>
              <div className="mt-3 flex items-center justify-end gap-2">
                <button
                  type="button"
                  disabled={removing}
                  onClick={() => setConfirmRemove(false)}
                  className="h-8 rounded-lg px-3 text-[12px] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"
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
                  className="h-9 rounded-xl bg-rose-500/12 px-3.5 text-[12.5px] font-medium text-rose-600 transition hover:bg-rose-500/20 disabled:opacity-50 dark:text-rose-300 cursor-pointer"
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
                  className="h-9 rounded-xl px-4 text-[13px] font-medium text-[var(--ai4j-text-muted)] transition hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  {t("common.cancel")}
                </button>
                <button
                  type="button"
                  disabled={saving || !primaryPath.trim()}
                  onClick={() => void handleSave()}
                  className="inline-flex h-9 items-center gap-1.5 rounded-xl bg-[var(--ai4j-accent)] px-4 text-[13px] font-medium text-[var(--ai4j-accent-contrast)] shadow-2xs transition hover:opacity-90 disabled:opacity-50 cursor-pointer"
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

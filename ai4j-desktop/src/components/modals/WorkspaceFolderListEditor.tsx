import React, { useState } from "react"
import { Folder, FolderPlus, Loader2, Lock, Pencil, X } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Tip } from "@/components/ui/tooltip"
import { folderBasename } from "@/lib/workspaceFolders"
import type { WorkspaceFolderItem } from "@/types"

const noop = () => {}

export interface WorkspaceFolderListEditorProps {
  primaryPath: string
  additionalFolders?: WorkspaceFolderItem[]
  allowChangePrimary?: boolean
  nativePickerAvailable: boolean
  pickingFolder?: boolean
  disabled?: boolean
  onPickNativeAddFolder?: () => void
  onAddManualFolderPath?: (rawPath: string) => void
  onRemovePrimary?: () => void
  onRemoveAdditional?: (path: string) => void
  onToggleWritable?: (path: string) => void
  onPromotePrimary?: (path: string) => void
}

export const WorkspaceFolderListEditor: React.FC<WorkspaceFolderListEditorProps> = ({
  primaryPath,
  additionalFolders = [],
  allowChangePrimary = true,
  nativePickerAvailable,
  pickingFolder = false,
  disabled = false,
  onPickNativeAddFolder = noop,
  onAddManualFolderPath = noop,
  onRemovePrimary,
  onRemoveAdditional = noop,
  onToggleWritable = noop,
  onPromotePrimary = noop,
}) => {
  const { t } = useTranslation()
  const [manualInputOpen, setManualInputOpen] = useState(false)
  const [manualPath, setManualPath] = useState("")

  const trimmedPrimary = primaryPath.trim()
  const primaryLabel = folderBasename(trimmedPrimary)
  const canRemovePrimary = Boolean(allowChangePrimary && onRemovePrimary && additionalFolders.length > 0)

  const commitManualPath = () => {
    const clean = manualPath.trim()
    if (!clean) return
    onAddManualFolderPath(clean)
    setManualPath("")
    setManualInputOpen(false)
  }

  return (
    <div className="overflow-hidden rounded-xl border border-zinc-200/90 bg-white dark:border-zinc-800 dark:bg-[#141418]">
      <div className="divide-y divide-zinc-100 dark:divide-zinc-800/80">
        {trimmedPrimary && (
          <div className="group flex items-center gap-2.5 px-3.5 py-2.5">
            <Folder className="h-4 w-4 shrink-0 text-zinc-400 dark:text-zinc-500" />
            <div className="min-w-0 flex-1" title={trimmedPrimary}>
              <div className="truncate text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
                {primaryLabel}
              </div>
              <div className="truncate font-mono text-[10.5px] text-zinc-400 dark:text-zinc-500">
                {trimmedPrimary}
              </div>
            </div>
            <span className="shrink-0 rounded-full border border-zinc-200 bg-zinc-50 px-2.5 py-0.5 text-[11px] font-medium text-zinc-600 dark:border-zinc-700 dark:bg-zinc-800/90 dark:text-zinc-300">
              {t("workspaceFolders.primaryBadge")}
            </span>
            {canRemovePrimary ? (
              <Tip content={t("workspaceFolders.removeFolder")}>
                <button
                  type="button"
                  disabled={disabled}
                  onClick={onRemovePrimary}
                  aria-label={t("workspaceFolders.removeFolder")}
                  className="flex h-6 w-6 shrink-0 items-center justify-center rounded-md text-zinc-400 transition hover:bg-zinc-100 hover:text-zinc-700 disabled:opacity-40 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                >
                  <X className="h-3.5 w-3.5" />
                </button>
              </Tip>
            ) : (
              <span className="h-6 w-6 shrink-0" aria-hidden="true" />
            )}
          </div>
        )}

        {additionalFolders.map((folder) => {
          const label = folder.alias?.trim() || folderBasename(folder.path)
          const writable = Boolean(folder.writable)
          return (
            <div key={folder.path} className="group flex items-center gap-2.5 px-3.5 py-2.5">
              <Folder className="h-4 w-4 shrink-0 text-zinc-400 dark:text-zinc-500" />
              <div className="min-w-0 flex-1" title={folder.path}>
                <div className="truncate text-[13px] text-zinc-800 dark:text-zinc-200">{label}</div>
                <div className="truncate font-mono text-[10.5px] text-zinc-400 dark:text-zinc-500">
                  {folder.path}
                </div>
              </div>

              <Tip content={writable ? t("workspaceFolders.writableTip") : t("workspaceFolders.readOnlyTip")}>
                <button
                  type="button"
                  disabled={disabled}
                  onClick={() => onToggleWritable(folder.path)}
                  className={
                    writable
                      ? "inline-flex shrink-0 items-center gap-1 rounded-full border border-emerald-500/35 bg-emerald-500/10 px-2 py-0.5 text-[11px] font-medium text-emerald-700 transition hover:bg-emerald-500/18 disabled:opacity-50 dark:border-emerald-500/30 dark:text-emerald-300 cursor-pointer"
                      : "inline-flex shrink-0 items-center gap-1 rounded-full border border-zinc-200 bg-zinc-50 px-2 py-0.5 text-[11px] font-medium text-zinc-500 transition hover:border-blue-400/50 hover:text-blue-600 disabled:opacity-50 dark:border-zinc-700 dark:bg-zinc-800/70 dark:text-zinc-400 dark:hover:text-blue-300 cursor-pointer"
                  }
                >
                  {writable ? <Pencil className="h-2.5 w-2.5" /> : <Lock className="h-2.5 w-2.5" />}
                  <span>{writable ? t("workspaceFolders.writableBadge") : t("workspaceFolders.readOnlyBadge")}</span>
                </button>
              </Tip>

              {allowChangePrimary && (
                <Tip content={t("workspaceFolders.setPrimaryTip")}>
                  <button
                    type="button"
                    disabled={disabled}
                    onClick={() => onPromotePrimary(folder.path)}
                    className="hidden shrink-0 rounded-full border border-zinc-200 bg-white px-2 py-0.5 text-[11px] text-zinc-500 transition hover:border-zinc-300 hover:bg-zinc-50 hover:text-zinc-800 group-hover:inline-flex disabled:opacity-50 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-400 dark:hover:text-zinc-100 cursor-pointer"
                  >
                    {t("workspaceFolders.setPrimary")}
                  </button>
                </Tip>
              )}

              <Tip content={t("workspaceFolders.removeFolder")}>
                <button
                  type="button"
                  disabled={disabled}
                  onClick={() => onRemoveAdditional(folder.path)}
                  aria-label={t("workspaceFolders.removeFolder")}
                  className="flex h-6 w-6 shrink-0 items-center justify-center rounded-md text-zinc-400 transition hover:bg-zinc-100 hover:text-rose-600 disabled:opacity-40 dark:hover:bg-zinc-800 dark:hover:text-rose-400 cursor-pointer"
                >
                  <X className="h-3.5 w-3.5" />
                </button>
              </Tip>
            </div>
          )
        })}

        {manualInputOpen ? (
          <div className="flex items-center gap-2 bg-zinc-50/70 px-3 py-2 dark:bg-zinc-900/50">
            <input
              autoFocus
              value={manualPath}
              disabled={disabled}
              onChange={(e) => setManualPath(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") {
                  e.preventDefault()
                  commitManualPath()
                }
                if (e.key === "Escape") {
                  e.preventDefault()
                  setManualInputOpen(false)
                  setManualPath("")
                }
              }}
              placeholder={t("workspaceFolders.addFolderInputPlaceholder")}
              className="h-7 flex-1 rounded-md border border-zinc-200 bg-white px-2 font-mono text-[11.5px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
            />
            <button
              type="button"
              disabled={disabled || !manualPath.trim()}
              onClick={commitManualPath}
              className="h-7 rounded-md bg-zinc-900 px-2.5 text-[11.5px] font-medium text-white transition hover:bg-zinc-700 disabled:opacity-40 dark:bg-zinc-100 dark:text-zinc-900 dark:hover:bg-white cursor-pointer"
            >
              {t("workspaceFolders.addFolderAction")}
            </button>
            <button
              type="button"
              onClick={() => {
                setManualInputOpen(false)
                setManualPath("")
              }}
              className="h-7 rounded-md px-2 text-[11.5px] text-zinc-500 hover:bg-zinc-200/70 dark:text-zinc-400 dark:hover:bg-zinc-800 cursor-pointer"
            >
              {t("workspaceFolders.cancelAdd")}
            </button>
          </div>
        ) : (
          <div className="flex items-center justify-between bg-zinc-50/40 px-3.5 py-2 dark:bg-zinc-900/35">
            <button
              type="button"
              disabled={disabled || pickingFolder}
              onClick={() => {
                if (nativePickerAvailable) {
                  onPickNativeAddFolder()
                } else {
                  setManualInputOpen(true)
                }
              }}
              className="flex flex-1 items-center gap-2 py-0.5 text-left text-[12.5px] font-medium text-zinc-600 transition hover:text-zinc-900 disabled:opacity-50 dark:text-zinc-300 dark:hover:text-zinc-100 cursor-pointer"
            >
              {pickingFolder ? (
                <Loader2 className="h-4 w-4 shrink-0 animate-spin text-blue-500" />
              ) : (
                <FolderPlus className="h-4 w-4 shrink-0 text-zinc-400" />
              )}
              <span>{t("workspaceFolders.addFolder")}</span>
            </button>
            {nativePickerAvailable && (
              <button
                type="button"
                disabled={disabled || pickingFolder}
                onClick={() => setManualInputOpen(true)}
                className="shrink-0 text-[11px] text-zinc-400 transition hover:text-blue-600 dark:hover:text-blue-400 cursor-pointer"
              >
                {t("workspaceFolders.addPathManual")}
              </button>
            )}
          </div>
        )}
      </div>
    </div>
  )
}

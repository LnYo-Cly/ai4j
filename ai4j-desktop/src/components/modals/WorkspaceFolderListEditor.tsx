import { Folder, FolderPlus, Loader2, Lock, Pencil, X } from "lucide-react"
import React, { useState } from "react"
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
    <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)]">
      <div className="divide-y divide-[var(--ai4j-border-subtle)]">
        {trimmedPrimary && (
          <div className="group flex items-center gap-2.5 px-3.5 py-2.5">
            <Folder className="h-4 w-4 shrink-0 text-[var(--ai4j-text-dim)]" />
            <div className="min-w-0 flex-1" title={trimmedPrimary}>
              <div className="truncate text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                {primaryLabel}
              </div>
              <div className="truncate font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                {trimmedPrimary}
              </div>
            </div>
            <span className="shrink-0 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-text-secondary)]">
              {t("workspaceFolders.primaryBadge")}
            </span>
            {canRemovePrimary ? (
              <Tip content={t("workspaceFolders.removeFolder")}>
                <button
                  type="button"
                  disabled={disabled}
                  onClick={onRemovePrimary}
                  aria-label={t("workspaceFolders.removeFolder")}
                  className="flex h-6 w-6 shrink-0 items-center justify-center rounded-md text-[var(--ai4j-text-dim)] transition hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-40 cursor-pointer"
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
              <Folder className="h-4 w-4 shrink-0 text-[var(--ai4j-text-dim)]" />
              <div className="min-w-0 flex-1" title={folder.path}>
                <div className="truncate text-[13px] text-[var(--ai4j-text-primary)]">{label}</div>
                <div className="truncate font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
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
                      : "inline-flex shrink-0 items-center gap-1 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 text-[11px] font-medium text-[var(--ai4j-text-muted)] transition hover:border-[var(--ai4j-accent)]/50 hover:text-[var(--ai4j-accent)] disabled:opacity-50 cursor-pointer"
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
                    className="hidden shrink-0 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 py-0.5 text-[11px] text-[var(--ai4j-text-muted)] transition hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:inline-flex disabled:opacity-50 cursor-pointer"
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
                  className="flex h-6 w-6 shrink-0 items-center justify-center rounded-md text-[var(--ai4j-text-dim)] transition hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-danger)] disabled:opacity-40 cursor-pointer"
                >
                  <X className="h-3.5 w-3.5" />
                </button>
              </Tip>
            </div>
          )
        })}

        {manualInputOpen ? (
          <div className="flex items-center gap-2 bg-[var(--ai4j-surface-1)] px-3 py-2">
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
              className="h-7 flex-1 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 font-mono text-[11.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] outline-none focus:border-[var(--ai4j-accent)]"
            />
            <button
              type="button"
              disabled={disabled || !manualPath.trim()}
              onClick={commitManualPath}
              className="h-7 rounded-md bg-[var(--ai4j-accent)] px-2.5 text-[11.5px] font-medium text-[var(--ai4j-accent-fg)] transition hover:bg-[var(--ai4j-accent-hover)] disabled:opacity-40 cursor-pointer"
            >
              {t("workspaceFolders.addFolderAction")}
            </button>
            <button
              type="button"
              onClick={() => {
                setManualInputOpen(false)
                setManualPath("")
              }}
              className="h-7 rounded-md px-2 text-[11.5px] text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"
            >
              {t("workspaceFolders.cancelAdd")}
            </button>
          </div>
        ) : (
          <div className="flex items-center justify-between bg-[var(--ai4j-surface-1)]/60 px-3.5 py-2">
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
              className="flex flex-1 items-center gap-2 py-0.5 text-left text-[12.5px] font-medium text-[var(--ai4j-text-secondary)] transition hover:text-[var(--ai4j-text-primary)] disabled:opacity-50 cursor-pointer"
            >
              {pickingFolder ? (
                <Loader2 className="h-4 w-4 shrink-0 animate-spin text-[var(--ai4j-accent)]" />
              ) : (
                <FolderPlus className="h-4 w-4 shrink-0 text-[var(--ai4j-text-dim)]" />
              )}
              <span>{t("workspaceFolders.addFolder")}</span>
            </button>
            {nativePickerAvailable && (
              <button
                type="button"
                disabled={disabled || pickingFolder}
                onClick={() => setManualInputOpen(true)}
                className="shrink-0 text-[11px] text-[var(--ai4j-text-dim)] transition hover:text-[var(--ai4j-accent)] cursor-pointer"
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

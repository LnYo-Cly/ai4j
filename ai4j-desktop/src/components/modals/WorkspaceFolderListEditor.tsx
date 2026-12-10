import { Folder, FolderPlus, Loader2, Lock, Pencil, X } from "lucide-react"
import React, { type ReactNode, useState } from "react"
import { useTranslation } from "react-i18next"
import { Tip } from "@/components/ui/tooltip"
import { cn } from "@/lib/utils"
import { folderBasename } from "@/lib/workspaceFolders"
import type { WorkspaceFolderItem } from "@/types"

const noop = () => {}

export interface WorkspaceFolderListEditorProps {
  primaryPath: string; additionalFolders?: WorkspaceFolderItem[]; allowChangePrimary?: boolean
  nativePickerAvailable: boolean; pickingFolder?: boolean; disabled?: boolean
  onPickNativeAddFolder?: () => void; onAddManualFolderPath?: (rawPath: string) => void
  onRemovePrimary?: () => void; onRemoveAdditional?: (path: string) => void
  onToggleWritable?: (path: string) => void; onPromotePrimary?: (path: string) => void
}

function FolderRow({ label, path, bold, children }: { label: string; path: string; bold?: boolean; children: ReactNode }) {
  return (
    <div className="group flex items-center gap-2.5 px-3.5 py-2.5">
      <Folder className="h-4 w-4 shrink-0 text-[var(--ai4j-text-dim)]" />
      <div className="min-w-0 flex-1" title={path}>
        <div className={cn("truncate text-[13px] text-[var(--ai4j-text-primary)]", bold && "font-medium")}>{label}</div>
        <div className="truncate font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">{path}</div>
      </div>
      {children}
    </div>
  )
}

function RemoveIconBtn({ title, disabled, dangerHover, onClick }: { title: string; disabled: boolean; dangerHover?: boolean; onClick: () => void }) {
  return (
    <Tip content={title}>
      <button type="button" disabled={disabled} onClick={onClick} aria-label={title} className={cn("flex h-6 w-6 shrink-0 items-center justify-center rounded-md text-[var(--ai4j-text-dim)] transition hover:bg-[var(--ai4j-alpha-soft)] disabled:opacity-40 cursor-pointer", dangerHover ? "hover:text-[var(--ai4j-danger)]" : "hover:text-[var(--ai4j-text-primary)]")}><X className="h-3.5 w-3.5" /></button>
    </Tip>
  )
}

export const WorkspaceFolderListEditor: React.FC<WorkspaceFolderListEditorProps> = ({
  primaryPath, additionalFolders = [], allowChangePrimary = true, nativePickerAvailable,
  pickingFolder = false, disabled = false, onPickNativeAddFolder = noop, onAddManualFolderPath = noop,
  onRemovePrimary, onRemoveAdditional = noop, onToggleWritable = noop, onPromotePrimary = noop,
}) => {
  const { t } = useTranslation()
  const [manualInputOpen, setManualInputOpen] = useState(false)
  const [manualPath, setManualPath] = useState("")
  const trimmedPrimary = primaryPath.trim()
  const canRemovePrimary = Boolean(allowChangePrimary && onRemovePrimary && additionalFolders.length > 0)
  const closeManual = () => {
    setManualInputOpen(false)
    setManualPath("")
  }
  const commitManualPath = () => {
    if (!manualPath.trim()) return
    onAddManualFolderPath(manualPath.trim())
    closeManual()
  }

  return (
    <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)]">
      <div className="divide-y divide-[var(--ai4j-border-subtle)]">
        {trimmedPrimary && (
          <FolderRow label={folderBasename(trimmedPrimary)} path={trimmedPrimary} bold>
            <span className="shrink-0 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-text-secondary)]">{t("workspaceFolders.primaryBadge")}</span>
            {canRemovePrimary && onRemovePrimary ? <RemoveIconBtn title={t("workspaceFolders.removeFolder")} disabled={disabled} onClick={onRemovePrimary} /> : <span className="h-6 w-6 shrink-0" aria-hidden="true" />}
          </FolderRow>
        )}
        {additionalFolders.map((folder) => {
          const writable = Boolean(folder.writable)
          return (
            <FolderRow key={folder.path} label={folder.alias?.trim() || folderBasename(folder.path)} path={folder.path}>
              <Tip content={t(writable ? "workspaceFolders.writableTip" : "workspaceFolders.readOnlyTip")}>
                <button type="button" disabled={disabled} onClick={() => onToggleWritable(folder.path)} className={cn("inline-flex shrink-0 items-center gap-1 rounded-full border px-2 py-0.5 text-[11px] font-medium transition disabled:opacity-50 cursor-pointer", writable ? "border-emerald-500/35 bg-emerald-500/10 text-emerald-700 hover:bg-emerald-500/18 dark:border-emerald-500/30 dark:text-emerald-300" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)] hover:border-[var(--ai4j-accent)]/50 hover:text-[var(--ai4j-accent)]")}>
                  {writable ? <Pencil className="h-2.5 w-2.5" /> : <Lock className="h-2.5 w-2.5" />}<span>{t(writable ? "workspaceFolders.writableBadge" : "workspaceFolders.readOnlyBadge")}</span>
                </button>
              </Tip>
              {allowChangePrimary && (
                <Tip content={t("workspaceFolders.setPrimaryTip")}>
                  <button type="button" disabled={disabled} onClick={() => onPromotePrimary(folder.path)} className="hidden shrink-0 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 py-0.5 text-[11px] text-[var(--ai4j-text-muted)] transition hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:inline-flex disabled:opacity-50 cursor-pointer">{t("workspaceFolders.setPrimary")}</button>
                </Tip>
              )}
              <RemoveIconBtn title={t("workspaceFolders.removeFolder")} disabled={disabled} dangerHover onClick={() => onRemoveAdditional(folder.path)} />
            </FolderRow>
          )
        })}
        {manualInputOpen ? (
          <div className="flex items-center gap-2 bg-[var(--ai4j-surface-1)] px-3 py-2">
            <input autoFocus value={manualPath} disabled={disabled} onChange={(e) => setManualPath(e.target.value)} placeholder={t("workspaceFolders.addFolderInputPlaceholder")}
              onKeyDown={(e) => {
                if (e.key === "Enter") {
                  e.preventDefault()
                  commitManualPath()
                }
                if (e.key === "Escape") {
                  e.preventDefault()
                  closeManual()
                }
              }}
              className="h-7 flex-1 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 font-mono text-[11.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] outline-none focus:border-[var(--ai4j-accent)]" />
            <button type="button" disabled={disabled || !manualPath.trim()} onClick={commitManualPath} className="h-7 rounded-md bg-[var(--ai4j-accent)] px-2.5 text-[11.5px] font-medium text-[var(--ai4j-accent-fg)] transition hover:bg-[var(--ai4j-accent-hover)] disabled:opacity-40 cursor-pointer">{t("workspaceFolders.addFolderAction")}</button>
            <button type="button" onClick={closeManual} className="h-7 rounded-md px-2 text-[11.5px] text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer">{t("workspaceFolders.cancelAdd")}</button>
          </div>
        ) : (
          <div className="flex items-center justify-between bg-[var(--ai4j-surface-1)]/60 px-3.5 py-2">
            <button type="button" disabled={disabled || pickingFolder} onClick={() => (nativePickerAvailable ? onPickNativeAddFolder() : setManualInputOpen(true))} className="flex flex-1 items-center gap-2 py-0.5 text-left text-[12.5px] font-medium text-[var(--ai4j-text-secondary)] transition hover:text-[var(--ai4j-text-primary)] disabled:opacity-50 cursor-pointer">
              {pickingFolder ? <Loader2 className="h-4 w-4 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : <FolderPlus className="h-4 w-4 shrink-0 text-[var(--ai4j-text-dim)]" />}<span>{t("workspaceFolders.addFolder")}</span>
            </button>
            {nativePickerAvailable && <button type="button" disabled={disabled || pickingFolder} onClick={() => setManualInputOpen(true)} className="shrink-0 text-[11px] text-[var(--ai4j-text-dim)] transition hover:text-[var(--ai4j-accent)] cursor-pointer">{t("workspaceFolders.addPathManual")}</button>}
          </div>
        )}
      </div>
    </div>
  )
}

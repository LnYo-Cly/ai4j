import { FolderOpen, Loader2, Plus, StickyNote } from "lucide-react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { KnowledgeRemoteFolderBrowser } from "@/components/knowledge/KnowledgeRemoteFolderBrowser"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"
import { useImeGuard } from "@/hooks/useImeGuard"
import { canUseNativeFolderPicker, inferFolderDisplayName, pickNativeFolder } from "@/lib/nativeDialog"
import { cn } from "@/lib/utils"
import type { FsBrowseResult } from "@/types"
import type { CreateDatasetInput, DatasetScope, RagPresetId } from "@/types/knowledge"

export {
  ConfirmDeleteDialog,
  ConfirmReindexDialog,
  ConnectRemoteModal,
  KnowledgeDeleteConfirmDialog,
  type KnowledgeDeleteTarget,
} from "@/components/knowledge/KnowledgeConfirmModals"

const PRESET_IDS: RagPresetId[] = ["AUTO_ROUTING", "TECH_DOC", "TABULAR_DATA", "MULTIMODAL_DOC"]

export function CreateDatasetModal({
  open,
  onOpenChange,
  onSubmit,
}: {
  open: boolean
  onOpenChange: (open: boolean) => void
  onSubmit: (input: CreateDatasetInput) => Promise<void>
}) {
  const { t } = useTranslation()
  const ime = useImeGuard()
  const [name, setName] = useState("")
  const [description, setDescription] = useState("")
  const [scope, setScope] = useState<DatasetScope>("PERSONAL")
  const [preset, setPreset] = useState<RagPresetId>("AUTO_ROUTING")
  const [persistToManifest, setPersistToManifest] = useState(false)
  const [autoMountWorkspace, setAutoMountWorkspace] = useState(false)
  const [submitting, setSubmitting] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)

  useEffect(() => {
    if (open) {
      setName("")
      setDescription("")
      setScope("PERSONAL")
      setPreset("AUTO_ROUTING")
      setPersistToManifest(false)
      setAutoMountWorkspace(false)
      setErrorMsg(null)
    }
  }, [open])

  const handleConfirm = async () => {
    if (!name.trim() || submitting) return
    setSubmitting(true)
    setErrorMsg(null)
    try {
      await onSubmit({
        name: name.trim(),
        description: description.trim() || undefined,
        scope,
        preset,
        persistToManifest: scope === "WORKSPACE" ? persistToManifest : false,
        autoMountWorkspace,
      })
      onOpenChange(false)
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-lg">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <Plus className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{t("knowledge.modals.createTitle")}</span>
          </DialogTitle>
          <DialogDescription>{t("knowledge.modals.createDesc")}</DialogDescription>
        </DialogHeader>

        <div className="mt-3 space-y-3.5">
          <div>
            <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-muted)]">
              {t("knowledge.modals.nameLabel")}
            </label>
            <Input
              autoFocus
              value={name}
              onChange={(e) => setName(e.target.value)}
              {...ime.compositionProps}
              onKeyDown={(e) => {
                if (ime.shouldIgnoreKeyDown(e)) return
                if (e.key === "Enter") {
                  e.preventDefault()
                  void handleConfirm()
                }
              }}
              placeholder={t("knowledge.modals.namePlaceholder")}
            />
          </div>

          <div>
            <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-muted)]">
              {t("knowledge.modals.descLabel")}
            </label>
            <Input
              value={description}
              onChange={(e) => setDescription(e.target.value)}
              {...ime.compositionProps}
              placeholder={t("knowledge.modals.descPlaceholder")}
            />
          </div>

          <div>
            <label className="mb-1.5 block text-[12px] font-medium text-[var(--ai4j-text-muted)]">
              {t("knowledge.modals.scopeLabel")}
            </label>
            <div className="grid grid-cols-2 gap-2">
              {(["PERSONAL", "WORKSPACE"] as const).map((s) => (
                <button
                  key={s}
                  type="button"
                  onClick={() => setScope(s)}
                  className={cn(
                    "rounded-xl border px-3 py-2 text-left text-[12.5px] font-medium transition-colors cursor-pointer",
                    scope === s
                      ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                      : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)]",
                  )}
                >
                  {s === "PERSONAL" ? t("knowledge.groups.personal") : t("knowledge.groups.workspace")}
                </button>
              ))}
            </div>
          </div>

          <div>
            <label className="mb-1.5 block text-[12px] font-medium text-[var(--ai4j-text-muted)]">
              {t("knowledge.modals.presetLabel")}
            </label>
            <div className="grid grid-cols-2 gap-2">
              {PRESET_IDS.map((pid) => (
                <button
                  key={pid}
                  type="button"
                  onClick={() => setPreset(pid)}
                  className={cn(
                    "rounded-xl border p-2.5 text-left transition-colors cursor-pointer",
                    preset === pid
                      ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]"
                      : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] hover:bg-[var(--ai4j-surface-2)]",
                  )}
                >
                  <div className="text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
                    {t(`knowledge.pipeline.presets.${pid}.name`)}
                  </div>
                  <div className="mt-0.5 line-clamp-2 text-[11px] text-[var(--ai4j-text-muted)]">
                    {t(`knowledge.pipeline.presets.${pid}.desc`)}
                  </div>
                </button>
              ))}
            </div>
          </div>

          {scope === "WORKSPACE" && (
            <label className="flex items-center justify-between gap-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2.5 text-[12px] text-[var(--ai4j-text-secondary)] cursor-pointer">
              <span>{t("knowledge.modals.persistManifestLabel")}</span>
              <Switch checked={persistToManifest} onCheckedChange={setPersistToManifest} />
            </label>
          )}
          <label className="flex items-center justify-between gap-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2.5 text-[12px] text-[var(--ai4j-text-secondary)] cursor-pointer">
            <span>{t("knowledgeV3.modes.autoMountLabel")}</span>
            <Switch checked={autoMountWorkspace} onCheckedChange={setAutoMountWorkspace} />
          </label>
          {errorMsg && (
            <div
              role="alert"
              className="rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
            >
              {errorMsg}
            </div>
          )}
        </div>

        <DialogFooter className="mt-5">
          <Button variant="ghost" size="sm" onClick={() => onOpenChange(false)}>
            {t("common.cancel")}
          </Button>
          <Button
            variant="primary"
            size="sm"
            disabled={!name.trim() || submitting}
            onClick={() => void handleConfirm()}
          >
            {submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            <span>{t("common.confirm")}</span>
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

export function LinkFolderModal({
  open,
  onOpenChange,
  isLocalTarget,
  browseDirectory,
  onSubmit,
}: {
  open: boolean
  onOpenChange: (open: boolean) => void
  isLocalTarget: boolean
  browseDirectory?: (path?: string) => Promise<FsBrowseResult>
  onSubmit: (input: CreateDatasetInput) => Promise<void>
}) {
  const { t } = useTranslation()
  const ime = useImeGuard()
  const [name, setName] = useState("")
  const [folderPath, setFolderPath] = useState("")
  const [scope, setScope] = useState<DatasetScope>("WORKSPACE")
  const [autoSync, setAutoSync] = useState(false)
  const [autoMountWorkspace, setAutoMountWorkspace] = useState(false)
  const [submitting, setSubmitting] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [browserOpen, setBrowserOpen] = useState(false)
  const canPickNative = canUseNativeFolderPicker({ isLocalTarget })
  const canBrowseDaemon = Boolean(browseDirectory)

  useEffect(() => {
    if (open) {
      setName("")
      setFolderPath("")
      setScope("WORKSPACE")
      setAutoSync(false)
      setAutoMountWorkspace(false)
      setErrorMsg(null)
      setBrowserOpen(false)
    }
  }, [open])

  const handleBrowse = async () => {
    if (canPickNative) {
      try {
        const picked = await pickNativeFolder({ title: t("knowledge.modals.linkFolderTitle") })
        if (picked) {
          setFolderPath(picked)
          if (!name.trim()) setName(inferFolderDisplayName(picked))
          return
        }
      } catch {
        // fallback to daemon directory browser if available
      }
    }
    if (canBrowseDaemon) {
      setBrowserOpen((v) => !v)
    }
  }

  const handleConfirm = async () => {
    const cleanPath = folderPath.trim()
    const resolvedName = name.trim() || inferFolderDisplayName(cleanPath)
    if (!cleanPath || !resolvedName || submitting) return
    setSubmitting(true)
    setErrorMsg(null)
    try {
      await onSubmit({
        name: resolvedName,
        scope,
        sourceType: "LINKED_FOLDER",
        preset: "AUTO_ROUTING",
        linkedFolderPath: cleanPath,
        autoSync,
        autoMountWorkspace,
      })
      onOpenChange(false)
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-lg">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <FolderOpen className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{t("knowledge.modals.linkFolderTitle")}</span>
          </DialogTitle>
          <DialogDescription>{t("knowledge.modals.linkFolderDesc")}</DialogDescription>
        </DialogHeader>

        <div className="mt-3 space-y-3.5">
          <div>
            <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-muted)]">
              {t("knowledge.modals.folderPathLabel")}
            </label>
            <div className="flex items-center gap-2">
              <Input
                autoFocus
                value={folderPath}
                onChange={(e) => setFolderPath(e.target.value)}
                {...ime.compositionProps}
                placeholder={t("knowledge.modals.folderPathPlaceholder")}
                className="font-mono text-[12px]"
              />
              {(canPickNative || canBrowseDaemon) && (
                <Button
                  variant="secondary"
                  size="sm"
                  data-testid="kb-link-folder-browse-btn"
                  onClick={() => void handleBrowse()}
                >
                  {t("knowledge.actions.chooseFolder")}
                </Button>
              )}
            </div>
            {browserOpen && browseDirectory && (
              <div className="mt-2">
                <KnowledgeRemoteFolderBrowser
                  initialPath={folderPath}
                  browseDirectory={browseDirectory}
                  onSelectPath={(picked) => {
                    setFolderPath(picked)
                    if (!name.trim()) setName(inferFolderDisplayName(picked))
                  }}
                  onClose={() => setBrowserOpen(false)}
                />
              </div>
            )}
          </div>

          <div>
            <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-muted)]">
              {t("knowledge.modals.nameLabel")}
            </label>
            <Input
              value={name}
              onChange={(e) => setName(e.target.value)}
              {...ime.compositionProps}
              onKeyDown={(e) => {
                if (ime.shouldIgnoreKeyDown(e)) return
                if (e.key === "Enter") {
                  e.preventDefault()
                  void handleConfirm()
                }
              }}
              placeholder={t("knowledge.modals.namePlaceholder")}
            />
          </div>

          <div className="grid grid-cols-2 gap-2">
            {(["WORKSPACE", "PERSONAL"] as const).map((s) => (
              <button
                key={s}
                type="button"
                onClick={() => setScope(s)}
                className={cn(
                  "rounded-xl border px-3 py-2 text-left text-[12px] font-medium transition-colors cursor-pointer",
                  scope === s
                    ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                    : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)]",
                )}
              >
                {s === "PERSONAL" ? t("knowledge.groups.personal") : t("knowledge.groups.workspace")}
              </button>
            ))}
          </div>

          <label className="flex items-center justify-between gap-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2.5 text-[12px] text-[var(--ai4j-text-secondary)] cursor-pointer">
            <span>{t("knowledge.modals.autoSyncLabel")}</span>
            <Switch checked={autoSync} onCheckedChange={setAutoSync} />
          </label>
          <label className="flex items-center justify-between gap-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2.5 text-[12px] text-[var(--ai4j-text-secondary)] cursor-pointer">
            <span>{t("knowledgeV3.modes.autoMountLabel")}</span>
            <Switch checked={autoMountWorkspace} onCheckedChange={setAutoMountWorkspace} />
          </label>
          {errorMsg && (
            <div
              role="alert"
              className="rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
            >
              {errorMsg}
            </div>
          )}
        </div>

        <DialogFooter className="mt-5">
          <Button variant="ghost" size="sm" onClick={() => onOpenChange(false)}>
            {t("common.cancel")}
          </Button>
          <Button
            variant="primary"
            size="sm"
            disabled={!folderPath.trim() || submitting}
            onClick={() => void handleConfirm()}
          >
            {submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            <span>{t("common.confirm")}</span>
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

export function CreateNoteModal({
  open,
  onOpenChange,
  onSubmit,
}: {
  open: boolean
  onOpenChange: (open: boolean) => void
  onSubmit: (payload: { title: string; content: string; tags: string[] }) => Promise<void>
}) {
  const { t } = useTranslation()
  const ime = useImeGuard()
  const [title, setTitle] = useState("")
  const [tagsText, setTagsText] = useState("")
  const [content, setContent] = useState("")
  const [submitting, setSubmitting] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)

  useEffect(() => {
    if (open) {
      setTitle("")
      setTagsText("")
      setContent("")
      setErrorMsg(null)
    }
  }, [open])

  const handleConfirm = async () => {
    if (!content.trim() || submitting) return
    setSubmitting(true)
    setErrorMsg(null)
    try {
      const tags = tagsText
        .split(/[,，]/)
        .map((s) => s.trim())
        .filter(Boolean)
      await onSubmit({ title: title.trim() || "Note", content, tags })
      onOpenChange(false)
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-xl">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <StickyNote className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{t("knowledge.modals.newNoteTitle")}</span>
          </DialogTitle>
          <DialogDescription>{t("knowledge.modals.newNoteDesc")}</DialogDescription>
        </DialogHeader>

        <div className="mt-3 space-y-3">
          <Input
            autoFocus
            value={title}
            onChange={(e) => setTitle(e.target.value)}
            {...ime.compositionProps}
            placeholder={t("knowledge.canvas.noteTitlePlaceholder")}
          />
          <Input
            value={tagsText}
            onChange={(e) => setTagsText(e.target.value)}
            {...ime.compositionProps}
            placeholder={t("knowledge.canvas.noteTagsPlaceholder")}
          />
          <textarea
            value={content}
            onChange={(e) => setContent(e.target.value)}
            {...ime.compositionProps}
            onKeyDown={(e) => {
              if (ime.shouldIgnoreKeyDown(e)) return
              if (e.key === "Enter" && (e.metaKey || e.ctrlKey)) {
                e.preventDefault()
                void handleConfirm()
              }
            }}
            rows={9}
            placeholder={t("knowledge.canvas.noteContentPlaceholder")}
            className="w-full resize-y rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-3 font-mono text-[12.5px] leading-relaxed text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:outline-none"
          />
          {errorMsg && (
            <div
              role="alert"
              className="rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
            >
              {errorMsg}
            </div>
          )}
        </div>

        <DialogFooter className="mt-4">
          <Button variant="ghost" size="sm" onClick={() => onOpenChange(false)}>
            {t("common.cancel")}
          </Button>
          <Button
            variant="primary"
            size="sm"
            disabled={!content.trim() || submitting}
            onClick={() => void handleConfirm()}
          >
            {submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            <span>{t("common.save")}</span>
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

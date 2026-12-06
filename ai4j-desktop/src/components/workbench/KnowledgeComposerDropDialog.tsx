import { BookOpen, Database, Loader2, Paperclip } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { filterWritableDatasets } from "@/lib/knowledgeV2Utils"
import { analyzeDroppedKnowledgeFiles } from "@/lib/knowledgeV3Utils"
import type { DatasetView, InspectedLocalPathItem } from "@/types/knowledge"

const AUTO_CREATE_VALUE = "__auto_create__"

export interface KnowledgeComposerDropBodyProps {
  files?: File[]
  localItems?: InspectedLocalPathItem[]
  datasets: DatasetView[]
  mountedDatasetIds: string[]
  onAttachChatOnly?: (files: File[]) => Promise<void> | void
  onSaveToKnowledgeBase?: (files: File[], targetDatasetId: string | null) => Promise<void>
  onAttachLocalChatOnly?: (items: InspectedLocalPathItem[]) => Promise<void> | void
  onSaveLocalToKnowledgeBase?: (
    items: InspectedLocalPathItem[],
    targetDatasetId: string | null,
  ) => Promise<void>
  onClose: () => void
}

export function KnowledgeComposerDropBody({
  files = [],
  localItems = [],
  datasets,
  mountedDatasetIds,
  onAttachChatOnly,
  onSaveToKnowledgeBase,
  onAttachLocalChatOnly,
  onSaveLocalToKnowledgeBase,
  onClose,
}: KnowledgeComposerDropBodyProps) {
  const { t } = useTranslation()
  const isLocalMode = localItems.length > 0
  const displayNames = useMemo(
    () => (isLocalMode ? localItems.map((i) => i.name) : files.map((f) => f.name)),
    [isLocalMode, localItems, files],
  )
  const writableDatasets = useMemo(() => filterWritableDatasets(datasets), [datasets])
  const analysis = useMemo(
    () =>
      analyzeDroppedKnowledgeFiles(
        displayNames.map((name) => ({ name })),
        "Chat Knowledge",
      ),
    [displayNames],
  )

  const defaultTarget = useMemo(() => {
    const mountedWritable = writableDatasets.find((d) => mountedDatasetIds.includes(d.id))
    if (mountedWritable) return mountedWritable.id
    return writableDatasets[0]?.id || AUTO_CREATE_VALUE
  }, [writableDatasets, mountedDatasetIds])

  const [selectedDatasetId, setSelectedDatasetId] = useState<string>(defaultTarget)
  const [saving, setSaving] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)

  useEffect(() => {
    setSelectedDatasetId(defaultTarget)
    setErrorMsg(null)
  }, [defaultTarget, files, localItems])

  const handleOnlyThisChat = async () => {
    if (saving) return
    if (isLocalMode) {
      await onAttachLocalChatOnly?.(localItems)
    } else {
      await onAttachChatOnly?.(files)
    }
    onClose()
  }

  const handleSaveToKb = async () => {
    if (saving) return
    setSaving(true)
    setErrorMsg(null)
    try {
      const targetId = selectedDatasetId === AUTO_CREATE_VALUE ? null : selectedDatasetId
      if (isLocalMode) {
        await onSaveLocalToKnowledgeBase?.(localItems, targetId)
      } else {
        await onSaveToKnowledgeBase?.(files, targetId)
      }
      onClose()
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setSaving(false)
    }
  }

  return (
    <div className="mt-3 space-y-3.5" data-testid="kb-composer-drop-dialog">
      <div className="flex flex-wrap gap-1.5">
        {displayNames.slice(0, 6).map((name, idx) => (
          <span
            key={`${idx}-${name}`}
            className="rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-secondary)]"
          >
            {name}
          </span>
        ))}
        {displayNames.length > 6 && (
          <span className="rounded-lg bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-muted)]">
            +{displayNames.length - 6}
          </span>
        )}
      </div>

      <div>
        <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
          {t("knowledgeV3.composerDrop.targetDatasetLabel")}
        </label>
        <select
          disabled={saving}
          value={selectedDatasetId}
          onChange={(e) => setSelectedDatasetId(e.target.value)}
          data-testid="kb-composer-drop-dataset-select"
          className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 text-[12px] text-[var(--ai4j-text-primary)]"
        >
          {writableDatasets.map((ds) => (
            <option key={ds.id} value={ds.id}>
              {ds.name} ({ds.scope})
            </option>
          ))}
          <option value={AUTO_CREATE_VALUE}>
            {t("knowledgeV3.composerDrop.autoCreateOption", {
              name: analysis.suggestedDatasetName,
            })}
          </option>
        </select>
      </div>

      {errorMsg && (
        <div
          role="alert"
          className="rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
        >
          {errorMsg}
        </div>
      )}

      <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
        <button
          type="button"
          disabled={saving}
          data-testid="kb-composer-drop-chat-only"
          onClick={() => void handleOnlyThisChat()}
          className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3 text-left transition-colors hover:border-[var(--ai4j-border-strong)] cursor-pointer disabled:opacity-60"
        >
          <div className="flex items-center gap-1.5 text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
            <Paperclip className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
            <span>{t("knowledgeV3.composerDrop.onlyThisChatBtn")}</span>
          </div>
          <p className="mt-1 text-[11px] leading-relaxed text-[var(--ai4j-text-muted)]">
            {t("knowledgeV3.composerDrop.onlyThisChatDesc")}
          </p>
        </button>

        <button
          type="button"
          disabled={saving}
          data-testid="kb-composer-drop-save-kb"
          onClick={() => void handleSaveToKb()}
          className="rounded-xl border border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] p-3 text-left transition-colors hover:opacity-95 cursor-pointer disabled:opacity-60"
        >
          <div className="flex items-center gap-1.5 text-[12.5px] font-semibold text-[var(--ai4j-accent)]">
            {saving ? (
              <Loader2 className="h-3.5 w-3.5 animate-spin" />
            ) : (
              <Database className="h-3.5 w-3.5" />
            )}
            <span>
              {saving
                ? t("knowledgeV3.composerDrop.savingBtn")
                : t("knowledgeV3.composerDrop.saveToKbBtn")}
            </span>
          </div>
          <p className="mt-1 text-[11px] leading-relaxed text-[var(--ai4j-text-secondary)]">
            {t("knowledgeV3.composerDrop.saveToKbDesc")}
          </p>
        </button>
      </div>

      <DialogFooter className="mt-2">
        <Button variant="ghost" size="sm" disabled={saving} onClick={onClose}>
          {t("common.cancel")}
        </Button>
      </DialogFooter>
    </div>
  )
}

export interface KnowledgeComposerDropDialogProps {
  files: File[] | null
  localItems?: InspectedLocalPathItem[] | null
  datasets: DatasetView[]
  mountedDatasetIds: string[]
  onAttachChatOnly: (files: File[]) => Promise<void> | void
  onSaveToKnowledgeBase: (files: File[], targetDatasetId: string | null) => Promise<void>
  onAttachLocalChatOnly?: (items: InspectedLocalPathItem[]) => Promise<void> | void
  onSaveLocalToKnowledgeBase?: (
    items: InspectedLocalPathItem[],
    targetDatasetId: string | null,
  ) => Promise<void>
  onClose: () => void
}

export function KnowledgeComposerDropDialog({
  files,
  localItems = null,
  datasets,
  mountedDatasetIds,
  onAttachChatOnly,
  onSaveToKnowledgeBase,
  onAttachLocalChatOnly,
  onSaveLocalToKnowledgeBase,
  onClose,
}: KnowledgeComposerDropDialogProps) {
  const { t } = useTranslation()
  const count = (localItems?.length ?? 0) > 0 ? localItems!.length : files?.length ?? 0
  const open = count > 0

  return (
    <Dialog open={open} onOpenChange={(next) => !next && onClose()}>
      <DialogContent className="max-w-lg">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <BookOpen className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{t("knowledgeV3.composerDrop.title")}</span>
          </DialogTitle>
          <DialogDescription>
            {t("knowledgeV3.composerDrop.subtitle", { count })}
          </DialogDescription>
        </DialogHeader>
        {open && (
          <KnowledgeComposerDropBody
            files={files ?? []}
            localItems={localItems ?? []}
            datasets={datasets}
            mountedDatasetIds={mountedDatasetIds}
            onAttachChatOnly={onAttachChatOnly}
            onSaveToKnowledgeBase={onSaveToKnowledgeBase}
            onAttachLocalChatOnly={onAttachLocalChatOnly}
            onSaveLocalToKnowledgeBase={onSaveLocalToKnowledgeBase}
            onClose={onClose}
          />
        )}
      </DialogContent>
    </Dialog>
  )
}

import { BookOpen, Loader2, Lock, Upload, WifiOff } from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { KnowledgeStarterChipsBar } from "@/components/knowledge/KnowledgeStarterChipsBar"
import { Button } from "@/components/ui/button"
import { StructuredEmptyState } from "@/components/ui/empty-state"
import {
  analyzeDroppedKnowledgeFiles,
  type DropAnalysisResult,
} from "@/lib/knowledgeV3Utils"
import {
  canUseTauriNativeDragDrop,
  isPointInsideElement,
  subscribeTauriDragDrop,
} from "@/lib/tauriDragDrop"
import { cn } from "@/lib/utils"

export interface DroppedKnowledgeFile {
  file: File
  relativePath: string
}

export interface WebkitEntryLike {
  isFile: boolean
  isDirectory: boolean
  name: string
  fullPath?: string
  file?: (cb: (f: File) => void, err?: (e: unknown) => void) => void
  createReader?: () => {
    readEntries: (cb: (entries: WebkitEntryLike[]) => void, err?: (e: unknown) => void) => void
  }
}

export interface DroppedDataTransferLike {
  items?: ArrayLike<
    Pick<DataTransferItem, "getAsFile"> & {
      webkitGetAsEntry?: () => WebkitEntryLike | null
    }
  > | null
  files?: ArrayLike<File> | null
}

function toDroppedKnowledgeFile(file: File): DroppedKnowledgeFile {
  return {
    file,
    relativePath:
      (file as File & { webkitRelativePath?: string }).webkitRelativePath || file.name,
  }
}

async function readEntryRecursively(
  entry: WebkitEntryLike,
  prefix = "",
): Promise<DroppedKnowledgeFile[]> {
  if (entry.isFile && entry.file) {
    return new Promise((resolve) => {
      entry.file?.(
        (file) => {
          const rel = prefix ? `${prefix}/${file.name}` : file.name
          resolve([{ file, relativePath: rel }])
        },
        () => resolve([]),
      )
    })
  }
  if (entry.isDirectory && entry.createReader) {
    const reader = entry.createReader()
    const nextPrefix = prefix ? `${prefix}/${entry.name}` : entry.name
    const allEntries: WebkitEntryLike[] = []
    const readBatch = (): Promise<void> =>
      new Promise((resolve) => {
        reader.readEntries(
          (batch) => {
            if (!batch || batch.length === 0) {
              resolve()
              return
            }
            allEntries.push(...batch)
            void readBatch().then(resolve)
          },
          () => resolve(),
        )
      })
    await readBatch()
    const nested: DroppedKnowledgeFile[] = []
    for (const child of allEntries) {
      nested.push(...(await readEntryRecursively(child, nextPrefix)))
    }
    return nested
  }
  return []
}

/**
 * Synchronously captures all WebKit FileSystem entries and `File` fallbacks from a
 * `DataTransfer` BEFORE any `await`, because Chromium/WebView2/WKWebView clear
 * `dataTransfer.items` and `dataTransfer.files` as soon as the drop event handler yields.
 */
export function snapshotDroppedDataTransfer(
  dataTransfer: DroppedDataTransferLike | null | undefined,
): {
  entries: WebkitEntryLike[]
  itemFiles: DroppedKnowledgeFile[]
  fallbackFiles: DroppedKnowledgeFile[]
} {
  const entries: WebkitEntryLike[] = []
  const itemFiles: DroppedKnowledgeFile[] = []
  const items = dataTransfer?.items
  if (items && items.length > 0) {
    for (let i = 0; i < items.length; i++) {
      const item = items[i]
      if (!item) continue
      const entry =
        typeof item.webkitGetAsEntry === "function" ? item.webkitGetAsEntry() : null
      if (entry) {
        entries.push(entry)
        continue
      }
      if (typeof item.getAsFile === "function") {
        const file = item.getAsFile()
        if (file) itemFiles.push(toDroppedKnowledgeFile(file))
      }
    }
  }
  const fallbackFiles = Array.from(dataTransfer?.files || []).map(toDroppedKnowledgeFile)
  return { entries, itemFiles, fallbackFiles }
}

export async function extractDroppedFiles(
  dataTransfer: DroppedDataTransferLike | null | undefined,
): Promise<DroppedKnowledgeFile[]> {
  // Snapshot all entries and File references synchronously before the first `await`.
  const { entries, itemFiles, fallbackFiles } = snapshotDroppedDataTransfer(dataTransfer)

  if (entries.length > 0 || itemFiles.length > 0) {
    const collected: DroppedKnowledgeFile[] = []
    for (const entry of entries) {
      collected.push(...(await readEntryRecursively(entry)))
    }
    if (itemFiles.length > 0) {
      collected.push(...itemFiles)
    }
    if (collected.length > 0) return collected
  }

  return fallbackFiles
}

export interface KnowledgeZeroFrictionWelcomeProps {
  starterQuestions?: string[]
  isLocalTarget?: boolean
  connected?: boolean
  accessDenied?: boolean
  onReconnect?: () => void
  onRequestAccess?: () => void
  onDropAutoCreate: (
    files: DroppedKnowledgeFile[],
    analysis: DropAnalysisResult,
  ) => Promise<void>
  onNativeLocalDrop?: (paths: string[]) => Promise<void>
  onOpenLinkFolder: () => void
  onOpenCreateDataset: () => void
  onTestStarterQuestion?: (question: string) => void
  onAskStarterInChat?: (question: string) => void
}

export function KnowledgeZeroFrictionWelcome({
  starterQuestions = [],
  isLocalTarget = true,
  connected = true,
  accessDenied = false,
  onReconnect,
  onRequestAccess,
  onDropAutoCreate,
  onNativeLocalDrop,
  onOpenLinkFolder,
  onOpenCreateDataset,
  onTestStarterQuestion,
  onAskStarterInChat,
}: KnowledgeZeroFrictionWelcomeProps) {
  const { t } = useTranslation()
  const [dragOver, setDragOver] = useState(false)
  const [busyCount, setBusyCount] = useState<number | null>(null)
  const [detectedObsidian, setDetectedObsidian] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const fileInputRef = useRef<HTMLInputElement | null>(null)
  const dropzoneRef = useRef<HTMLDivElement | null>(null)
  const dragDepthRef = useRef(0)
  const busyRef = useRef(false)
  busyRef.current = busyCount !== null
  const onNativeLocalDropRef = useRef(onNativeLocalDrop)
  onNativeLocalDropRef.current = onNativeLocalDrop

  useEffect(() => {
    if (!canUseTauriNativeDragDrop({ isLocalTarget }) || !onNativeLocalDropRef.current) {
      return
    }
    return subscribeTauriDragDrop({
      onDragEnter: ({ position }) => {
        if (!position || isPointInsideElement(position, dropzoneRef.current)) {
          setDragOver(true)
        }
      },
      onDragOver: ({ position }) => {
        if (position) {
          setDragOver(isPointInsideElement(position, dropzoneRef.current))
        } else {
          setDragOver(true)
        }
      },
      onDragLeave: () => {
        dragDepthRef.current = 0
        setDragOver(false)
      },
      onDragDrop: ({ paths, position }) => {
        dragDepthRef.current = 0
        setDragOver(false)
        if (!paths.length || busyRef.current || !onNativeLocalDropRef.current) return
        if (position && dropzoneRef.current && !isPointInsideElement(position, dropzoneRef.current)) {
          return
        }
        setBusyCount(paths.length)
        setErrorMsg(null)
        void onNativeLocalDropRef.current(paths)
          .catch((err) => {
            setErrorMsg(err instanceof Error ? err.message : String(err))
          })
          .finally(() => {
            setBusyCount(null)
          })
      },
    })
  }, [isLocalTarget])

  const handleIngestDropped = async (dropped: DroppedKnowledgeFile[]) => {
    if (dropped.length === 0 || busyCount !== null) return
    const analysis = analyzeDroppedKnowledgeFiles(
      dropped.map((d) => ({ name: d.file.name, relativePath: d.relativePath })),
    )
    setDetectedObsidian(analysis.isObsidianVault)
    const allowedRel = new Set(analysis.visibleFiles.map((v) => v.relativePath || v.name))
    const filtered = dropped.filter((d) => allowedRel.has(d.relativePath || d.file.name))
    if (filtered.length === 0) {
      setErrorMsg(t("knowledgeV3.welcome.noSupportedFilesError"))
      return
    }

    setBusyCount(filtered.length)
    setErrorMsg(null)
    try {
      await onDropAutoCreate(filtered, analysis)
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyCount(null)
    }
  }

  return (
    <div
      data-testid="kb-zero-friction-welcome"
      className="flex min-w-0 flex-1 flex-col bg-[var(--ai4j-surface-0)]"
    >
      <input
        ref={fileInputRef}
        type="file"
        multiple
        className="hidden"
        onChange={(e) => {
          const picked = Array.from(e.target.files || []).map((file) => ({
            file,
            relativePath:
              (file as File & { webkitRelativePath?: string }).webkitRelativePath || file.name,
          }))
          e.target.value = ""
          if (picked.length > 0) void handleIngestDropped(picked)
        }}
      />

      {starterQuestions.length > 0 && (
        <KnowledgeStarterChipsBar
          questions={starterQuestions}
          onTestInXray={onTestStarterQuestion}
          onAskInChat={onAskStarterInChat}
        />
      )}

      <div className="flex min-h-0 flex-1 flex-col items-center justify-center p-8 text-center">
        {!connected ? (
          <StructuredEmptyState
            kind="disconnected"
            testId="kb-empty-disconnected"
            className="w-full max-w-md"
            icon={<WifiOff className="h-5 w-5" />}
            title={t("knowledge.empty.disconnectedTitle")}
            description={t("knowledge.empty.disconnectedDesc")}
            primaryAction={
              <Button variant="primary" size="sm" data-testid="kb-empty-reconnect-btn" onClick={() => onReconnect?.()}>
                <span>{t("knowledge.empty.disconnectedCta")}</span>
              </Button>
            }
          />
        ) : accessDenied ? (
          <StructuredEmptyState
            kind="no-permission"
            testId="kb-empty-no-permission"
            className="w-full max-w-md"
            icon={<Lock className="h-5 w-5" />}
            title={t("knowledge.empty.noPermTitle")}
            description={t("knowledge.empty.noPermDesc")}
            primaryAction={
              <Button variant="primary" size="sm" data-testid="kb-empty-request-access-btn" onClick={() => onRequestAccess?.()}>
                <span>{t("knowledge.empty.noPermCta")}</span>
              </Button>
            }
          />
        ) : (
        <div
          ref={dropzoneRef}
          data-testid="kb-welcome-dropzone"
          data-empty-state-kind="missing"
          onDragEnter={(e) => {
            e.preventDefault()
            dragDepthRef.current += 1
            setDragOver(true)
          }}
          onDragOver={(e) => {
            e.preventDefault()
            e.dataTransfer.dropEffect = "copy"
            setDragOver(true)
          }}
          onDragLeave={(e) => {
            e.preventDefault()
            dragDepthRef.current = Math.max(0, dragDepthRef.current - 1)
            const nextTarget = e.relatedTarget as Node | null
            if (dragDepthRef.current === 0 || (nextTarget && !e.currentTarget.contains(nextTarget))) {
              dragDepthRef.current = 0
              setDragOver(false)
            }
          }}
          onDrop={(e) => {
            e.preventDefault()
            dragDepthRef.current = 0
            setDragOver(false)
            void extractDroppedFiles(e.dataTransfer).then(handleIngestDropped)
          }}
          className={cn(
            "w-full max-w-md rounded-2xl border border-dashed p-8 transition-colors",
            dragOver
              ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]"
              : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]",
          )}
        >
          <div className="mx-auto flex size-10 items-center justify-center rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)]">
            {busyCount !== null ? <Loader2 className="h-5 w-5 animate-spin" /> : <BookOpen className="h-5 w-5" />}
          </div>

          <h3 className="mt-4 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
            {dragOver ? t("knowledgeV3.welcome.dropZoneActive") : t("knowledge.empty.missingTitle")}
          </h3>
          <p className="mx-auto mt-1.5 max-w-sm text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
            {busyCount !== null
              ? t("knowledgeV3.welcome.creatingProgress", { count: busyCount })
              : t("knowledge.empty.missingDesc")}
          </p>

          {detectedObsidian && (
            <div
              data-testid="kb-welcome-obsidian-badge"
              className="mt-3 inline-flex items-center gap-1.5 rounded-full border border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] px-3 py-1 text-[12px] font-medium text-[var(--ai4j-accent)]"
            >
              <span>{t("knowledgeV3.welcome.obsidianDetectedBadge")}</span>
            </div>
          )}

          {errorMsg && (
            <div
              role="alert"
              className="mt-3 rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
            >
              {errorMsg}
            </div>
          )}

          <div className="mt-4 flex justify-center">
            <Button
              variant="primary"
              size="sm"
              data-testid="kb-empty-add-materials-btn"
              disabled={busyCount !== null}
              onClick={() => fileInputRef.current?.click()}
            >
              <Upload className="h-3.5 w-3.5" />
              <span>{t("knowledge.empty.missingCta")}</span>
            </Button>
          </div>
          <div className="mt-3 flex flex-wrap items-center justify-center gap-4 text-[12px] text-[var(--ai4j-text-muted)]">
            <button type="button" disabled={busyCount !== null} onClick={onOpenLinkFolder} className="cursor-pointer transition-colors hover:text-[var(--ai4j-text-primary)] disabled:opacity-50">
              {t("knowledge.actions.linkFolder")}
            </button>
            <button type="button" disabled={busyCount !== null} onClick={onOpenCreateDataset} className="cursor-pointer transition-colors hover:text-[var(--ai4j-text-primary)] disabled:opacity-50">
              {t("knowledge.actions.createDataset")}
            </button>
          </div>
        </div>
        )}
      </div>
    </div>
  )
}

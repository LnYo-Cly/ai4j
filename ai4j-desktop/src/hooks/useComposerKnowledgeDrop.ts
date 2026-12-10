import type React from "react"
import { useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import { runWithToast, useLatestRef } from "@/hooks/hookUtils"
import { buildFileUploadPayload, createLinkedFolderDataset, formatPathReasons, uploadItemsToDataset } from "@/hooks/useKnowledgeSyncManager"
import { analyzeDroppedKnowledgeFiles, hasKnowledgeDocumentFiles } from "@/lib/knowledgeV3Utils"
import {
  buildLocalChatAttachmentBlock, canUseTauriNativeDragDrop, classifyInspectedLocalPaths,
  isPointInsideElement, partitionUnsupportedLocalPaths, subscribeTauriDragDrop,
} from "@/lib/tauriDragDrop"
import type { TypedBlock } from "@/types"
import type { DatasetView, InspectedLocalPathItem } from "@/types/knowledge"

const onFilesDrag = (e: React.DragEvent, fn: (e: React.DragEvent) => void) => {
  if (!e.dataTransfer?.types?.includes("Files")) return
  e.preventDefault()
  fn(e)
}

export function useComposerKnowledgeDrop(opts: {
  active: boolean, connected: boolean, isLocalTarget: boolean, kbClient: KnowledgeApiClient
  datasets: DatasetView[], refreshDatasets: () => Promise<void>, ensureDatasetMounted: (datasetId: string) => Promise<void>
  onAttachChatFiles: (files: File[]) => Promise<void>, onAppendAttachments: (blocks: TypedBlock[]) => void, onToast: (msg: string) => void
}) {
  const { active, connected, isLocalTarget, onAttachChatFiles } = opts
  const { t } = useTranslation()
  const [isDragOverComposer, setIsDragOverComposer] = useState(false)
  const [pendingDropFiles, setPendingDropFiles] = useState<File[] | null>(null)
  const [pendingLocalItems, setPendingLocalItems] = useState<InspectedLocalPathItem[] | null>(null)
  const composerContainerRef = useRef<HTMLDivElement | null>(null)
  const dragDepthRef = useRef(0)
  const stateRef = useLatestRef(opts)
  const resetDrag = () => {
    dragDepthRef.current = 0
    setIsDragOverComposer(false)
  }

  const handleAttachLocalChatOnly = useCallback((items: InspectedLocalPathItem[]) => {
    const blocks = items.map(buildLocalChatAttachmentBlock)
    if (blocks.length > 0) stateRef.current.onAppendAttachments(blocks)
  }, [stateRef])
  const handleNativeDropPaths = useCallback(async (paths: string[]) => {
    const cur = stateRef.current
    if (!paths.length || !cur.connected) return
    await runWithToast(async () => {
      const { directories, supportedFiles, unsupported } = classifyInspectedLocalPaths(await cur.kbClient.inspectLocalPaths(paths))
      for (const dir of directories) {
        const created = await createLinkedFolderDataset(cur.kbClient, dir)
        await cur.refreshDatasets()
        await cur.ensureDatasetMounted(created.id)
        void cur.kbClient.syncDatasetStream(created.id).catch(() => {})
        cur.onToast(t("knowledgeV3.welcome.linkedFolderToast", { name: created.name }))
      }
      if (supportedFiles.length > 0) {
        setPendingDropFiles(null)
        setPendingLocalItems(supportedFiles)
      }
      const { chatOnlyMedia, rejected } = partitionUnsupportedLocalPaths(unsupported)
      if (chatOnlyMedia.length > 0) handleAttachLocalChatOnly(chatOnlyMedia)
      if (rejected.length > 0) cur.onToast(t("knowledgeV3.composerDrop.unsupportedPathsNotice", { count: rejected.length, reasons: formatPathReasons(rejected, 2) }))
    }, cur.onToast)
  }, [handleAttachLocalChatOnly, stateRef, t])
  useEffect(() => {
    if (!active || !connected || !canUseTauriNativeDragDrop({ isLocalTarget })) return
    const inside = (pos?: { x: number, y: number }) => !pos || isPointInsideElement(pos, composerContainerRef.current)
    return subscribeTauriDragDrop({
      onDragEnter: ({ position }) => { if (inside(position)) setIsDragOverComposer(true) },
      onDragOver: ({ position }) => setIsDragOverComposer(inside(position)),
      onDragLeave: resetDrag,
      onDragDrop: ({ paths, position }) => {
        resetDrag()
        if (paths.length && (!position || !composerContainerRef.current || isPointInsideElement(position, composerContainerRef.current))) void handleNativeDropPaths(paths)
      },
    })
  }, [active, connected, isLocalTarget, handleNativeDropPaths])
  const saveBatchToKb = useCallback(async <T extends { name: string }>(
    items: T[], targetDatasetId: string | null, uploadOne: (dsId: string, item: T) => Promise<unknown>,
  ) => {
    const cur = stateRef.current
    const targetDataset = targetDatasetId ? { id: targetDatasetId, name: cur.datasets.find((d) => d.id === targetDatasetId)?.name || "" } : null
    const { datasetId, datasetName, uploadedCount } = await uploadItemsToDataset({
      kbClient: cur.kbClient, items, uploadOne, targetDataset,
      analysis: targetDataset ? undefined : analyzeDroppedKnowledgeFiles(items.map((i) => ({ name: i.name })), "Chat Knowledge"),
      onPartialError: async (dsId, count) => {
        if (count > 0 || !targetDatasetId) {
          await cur.refreshDatasets().catch(() => {})
          await cur.ensureDatasetMounted(dsId).catch(() => {})
        }
      },
    })
    await cur.refreshDatasets()
    await cur.ensureDatasetMounted(datasetId)
    cur.onToast(t("knowledgeV3.composerDrop.savedToast", { name: datasetName, count: uploadedCount }))
  }, [stateRef, t])
  const handleSaveFilesToKb = useCallback((dropped: File[], targetDatasetId: string | null) =>
    saveBatchToKb(dropped, targetDatasetId, async (dsId, file) => stateRef.current.kbClient.uploadDocument(dsId, await buildFileUploadPayload(file))), [saveBatchToKb, stateRef])
  const handleSaveLocalToKb = useCallback((items: InspectedLocalPathItem[], targetDatasetId: string | null) =>
    saveBatchToKb(items, targetDatasetId, (dsId, item) => stateRef.current.kbClient.uploadDocument(dsId, { fileName: item.name, title: item.name, localFilePath: item.path })), [saveBatchToKb, stateRef])
  const htmlDropProps = {
    onDragEnter: (e: React.DragEvent) => onFilesDrag(e, () => {
      dragDepthRef.current += 1
      setIsDragOverComposer(true)
    }),
    onDragOver: (e: React.DragEvent) => onFilesDrag(e, (ev) => { ev.dataTransfer.dropEffect = "copy" }),
    onDragLeave: (e: React.DragEvent) => onFilesDrag(e, () => {
      dragDepthRef.current = Math.max(0, dragDepthRef.current - 1)
      if (dragDepthRef.current === 0) setIsDragOverComposer(false)
    }),
    onDrop: (e: React.DragEvent) => {
      e.preventDefault()
      resetDrag()
      if (!e.dataTransfer?.files?.length) return
      const dropped = Array.from(e.dataTransfer.files)
      if (stateRef.current.connected && hasKnowledgeDocumentFiles(dropped)) {
        setPendingLocalItems(null)
        setPendingDropFiles(dropped)
      } else void onAttachChatFiles(dropped)
    },
  }
  const closeDropDialog = useCallback(() => {
    setPendingDropFiles(null)
    setPendingLocalItems(null)
  }, [])
  return {
    composerContainerRef, isDragOverComposer, pendingDropFiles, pendingLocalItems, htmlDropProps,
    handleNativeDropPaths, handleSaveFilesToKb, handleSaveLocalToKb, handleAttachLocalChatOnly, closeDropDialog,
  }
}

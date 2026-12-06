import type React from "react"
import { useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import { fileToBase64 } from "@/lib/knowledgeUtils"
import {
  analyzeDroppedKnowledgeFiles,
  hasKnowledgeDocumentFiles,
} from "@/lib/knowledgeV3Utils"
import {
  canUseTauriNativeDragDrop,
  classifyInspectedLocalPaths,
  isPointInsideElement,
  subscribeTauriDragDrop,
} from "@/lib/tauriDragDrop"
import type { TypedBlock } from "@/types"
import type { DatasetView, InspectedLocalPathItem } from "@/types/knowledge"

const IMAGE_EXTS = new Set(["png", "jpg", "jpeg", "gif", "webp", "bmp", "svg"])
const AUDIO_EXTS = new Set(["mp3", "wav", "ogg", "m4a", "flac"])
const VIDEO_EXTS = new Set(["mp4", "mov", "webm", "mkv"])

function inferLocalBlockType(fileName: string): TypedBlock["type"] {
  const dot = fileName.lastIndexOf(".")
  const ext = dot > 0 ? fileName.slice(dot + 1).toLowerCase() : ""
  if (IMAGE_EXTS.has(ext)) return "IMAGE"
  if (AUDIO_EXTS.has(ext)) return "AUDIO"
  if (VIDEO_EXTS.has(ext)) return "VIDEO"
  return "DOCUMENT"
}

export function useComposerKnowledgeDrop({
  active,
  connected,
  isLocalTarget,
  kbClient,
  datasets,
  refreshDatasets,
  ensureDatasetMounted,
  onAttachChatFiles,
  onAppendAttachments,
  onToast,
}: {
  active: boolean
  connected: boolean
  isLocalTarget: boolean
  kbClient: KnowledgeApiClient
  datasets: DatasetView[]
  refreshDatasets: () => Promise<void>
  ensureDatasetMounted: (datasetId: string) => Promise<void>
  onAttachChatFiles: (files: File[]) => Promise<void>
  onAppendAttachments: (blocks: TypedBlock[]) => void
  onToast: (msg: string) => void
}) {
  const { t } = useTranslation()
  const [isDragOverComposer, setIsDragOverComposer] = useState(false)
  const [pendingDropFiles, setPendingDropFiles] = useState<File[] | null>(null)
  const [pendingLocalItems, setPendingLocalItems] = useState<InspectedLocalPathItem[] | null>(null)
  const composerContainerRef = useRef<HTMLDivElement | null>(null)
  const dragDepthRef = useRef(0)

  const stateRef = useRef({
    connected,
    datasets,
    kbClient,
    refreshDatasets,
    ensureDatasetMounted,
    onAppendAttachments,
    onToast,
  })
  stateRef.current = {
    connected,
    datasets,
    kbClient,
    refreshDatasets,
    ensureDatasetMounted,
    onAppendAttachments,
    onToast,
  }

  const handleAttachLocalChatOnly = useCallback(
    (items: InspectedLocalPathItem[]) => {
      const blocks: TypedBlock[] = items.map((item) => ({
        type: inferLocalBlockType(item.name),
        name: item.name,
        path: item.path,
        sizeBytes: item.sizeBytes,
      }))
      if (blocks.length > 0) {
        stateRef.current.onAppendAttachments(blocks)
      }
    },
    [],
  )

  const handleNativeDropPaths = useCallback(
    async (paths: string[]) => {
      if (!paths.length || !stateRef.current.connected) return
      try {
        const inspected = await stateRef.current.kbClient.inspectLocalPaths(paths)
        const { directories, supportedFiles, unsupported } = classifyInspectedLocalPaths(inspected)

        for (const dir of directories) {
          const created = await stateRef.current.kbClient.createDataset({
            name: dir.name || "Linked Folder",
            scope: "PERSONAL",
            sourceType: "LINKED_FOLDER",
            linkedFolderPath: dir.path,
            preset: dir.isObsidianVault ? "TECH_DOC" : "AUTO_ROUTING",
            autoSync: true,
          })
          await stateRef.current.refreshDatasets()
          await stateRef.current.ensureDatasetMounted(created.id)
          void stateRef.current.kbClient.syncDatasetStream(created.id).catch(() => {})
          stateRef.current.onToast(t("knowledgeV3.welcome.linkedFolderToast", { name: created.name }))
        }

        if (supportedFiles.length > 0) {
          setPendingDropFiles(null)
          setPendingLocalItems(supportedFiles)
        } else if (directories.length === 0) {
          const existingLocalMedia = unsupported.filter((item) => item.exists && !item.isDir)
          if (existingLocalMedia.length > 0) {
            handleAttachLocalChatOnly(existingLocalMedia)
          } else if (unsupported.length > 0) {
            const reasons = unsupported
              .map((item) => item.reason || item.name || item.path)
              .filter(Boolean)
              .slice(0, 2)
              .join("; ")
            stateRef.current.onToast(
              t("knowledgeV3.welcome.unsupportedPathsNotice", {
                count: unsupported.length,
                reasons,
              }),
            )
          }
        }
      } catch (err) {
        stateRef.current.onToast(err instanceof Error ? err.message : String(err))
      }
    },
    [handleAttachLocalChatOnly, t],
  )

  useEffect(() => {
    if (!active || !connected || !canUseTauriNativeDragDrop({ isLocalTarget })) {
      return
    }
    return subscribeTauriDragDrop({
      onDragEnter: ({ position }) => {
        if (!position || isPointInsideElement(position, composerContainerRef.current)) {
          setIsDragOverComposer(true)
        }
      },
      onDragOver: ({ position }) => {
        if (position) {
          setIsDragOverComposer(isPointInsideElement(position, composerContainerRef.current))
        } else {
          setIsDragOverComposer(true)
        }
      },
      onDragLeave: () => {
        dragDepthRef.current = 0
        setIsDragOverComposer(false)
      },
      onDragDrop: ({ paths, position }) => {
        dragDepthRef.current = 0
        setIsDragOverComposer(false)
        if (!paths.length) return
        if (
          position &&
          composerContainerRef.current &&
          !isPointInsideElement(position, composerContainerRef.current)
        ) {
          return
        }
        void handleNativeDropPaths(paths)
      },
    })
  }, [active, connected, isLocalTarget, handleNativeDropPaths])

  const handleSaveFilesToKb = useCallback(
    async (dropped: File[], targetDatasetId: string | null) => {
      let dsId = targetDatasetId
      let dsName = stateRef.current.datasets.find((d) => d.id === targetDatasetId)?.name || ""
      if (!dsId) {
        const analysis = analyzeDroppedKnowledgeFiles(
          dropped.map((f) => ({ name: f.name })),
          "Chat Knowledge",
        )
        const created = await stateRef.current.kbClient.createDataset({
          name: analysis.suggestedDatasetName,
          scope: "PERSONAL",
          sourceType: "UPLOAD",
          preset: analysis.recommendedPreset,
        })
        dsId = created.id
        dsName = created.name
      }
      for (const file of dropped) {
        const base64 = await fileToBase64(file)
        await stateRef.current.kbClient.uploadDocument(dsId, {
          fileName: file.name,
          title: file.name,
          contentBase64: base64,
          mimeType: file.type || undefined,
        })
      }
      await stateRef.current.refreshDatasets()
      await stateRef.current.ensureDatasetMounted(dsId)
      stateRef.current.onToast(
        t("knowledgeV3.composerDrop.savedToast", { name: dsName, count: dropped.length }),
      )
    },
    [t],
  )

  const handleSaveLocalToKb = useCallback(
    async (items: InspectedLocalPathItem[], targetDatasetId: string | null) => {
      let dsId = targetDatasetId
      let dsName = stateRef.current.datasets.find((d) => d.id === targetDatasetId)?.name || ""
      if (!dsId) {
        const analysis = analyzeDroppedKnowledgeFiles(
          items.map((i) => ({ name: i.name })),
          "Chat Knowledge",
        )
        const created = await stateRef.current.kbClient.createDataset({
          name: analysis.suggestedDatasetName,
          scope: "PERSONAL",
          sourceType: "UPLOAD",
          preset: analysis.recommendedPreset,
        })
        dsId = created.id
        dsName = created.name
      }
      for (const item of items) {
        await stateRef.current.kbClient.uploadDocument(dsId, {
          fileName: item.name,
          title: item.name,
          localFilePath: item.path,
        })
      }
      await stateRef.current.refreshDatasets()
      await stateRef.current.ensureDatasetMounted(dsId)
      stateRef.current.onToast(
        t("knowledgeV3.composerDrop.savedToast", { name: dsName, count: items.length }),
      )
    },
    [t],
  )

  const htmlDropProps = {
    onDragEnter: (e: React.DragEvent) => {
      if (!e.dataTransfer?.types?.includes("Files")) return
      e.preventDefault()
      dragDepthRef.current += 1
      setIsDragOverComposer(true)
    },
    onDragOver: (e: React.DragEvent) => {
      if (!e.dataTransfer?.types?.includes("Files")) return
      e.preventDefault()
      e.dataTransfer.dropEffect = "copy"
    },
    onDragLeave: (e: React.DragEvent) => {
      if (!e.dataTransfer?.types?.includes("Files")) return
      e.preventDefault()
      dragDepthRef.current = Math.max(0, dragDepthRef.current - 1)
      if (dragDepthRef.current === 0) setIsDragOverComposer(false)
    },
    onDrop: (e: React.DragEvent) => {
      e.preventDefault()
      dragDepthRef.current = 0
      setIsDragOverComposer(false)
      if (e.dataTransfer?.files && e.dataTransfer.files.length > 0) {
        const dropped = Array.from(e.dataTransfer.files)
        if (stateRef.current.connected && hasKnowledgeDocumentFiles(dropped)) {
          setPendingLocalItems(null)
          setPendingDropFiles(dropped)
        } else {
          void onAttachChatFiles(dropped)
        }
      }
    },
  }

  const closeDropDialog = useCallback(() => {
    setPendingDropFiles(null)
    setPendingLocalItems(null)
  }, [])

  return {
    composerContainerRef,
    isDragOverComposer,
    pendingDropFiles,
    pendingLocalItems,
    htmlDropProps,
    handleNativeDropPaths,
    handleSaveFilesToKb,
    handleSaveLocalToKb,
    handleAttachLocalChatOnly,
    closeDropDialog,
  }
}

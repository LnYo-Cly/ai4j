import { useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type {
  BackgroundJobItem,
  FileSearchItem,
  FileTreeEntry,
  RightDockTab,
  WorkspaceFolderItem,
} from "@/types"

export interface UseRightDockStateParams {
  open: boolean
  activeTab: RightDockTab
  workspacePath?: string | null
  additionalFolders: WorkspaceFolderItem[]
  client: DesktopDaemonClient
  onSelectTab: (tab: RightDockTab) => void
}

export function useRightDockState({
  open,
  activeTab,
  workspacePath,
  additionalFolders,
  client,
  onSelectTab,
}: UseRightDockStateParams) {
  const { t } = useTranslation()
  const [isNarrowOverlay, setIsNarrowOverlay] = useState(
    () => typeof window !== "undefined" && window.innerWidth < 1080,
  )
  useEffect(() => {
    const onResize = () => setIsNarrowOverlay(window.innerWidth < 1080)
    window.addEventListener("resize", onResize)
    return () => window.removeEventListener("resize", onResize)
  }, [])

  const [omniboxQuery, setOmniboxQuery] = useState("")
  const [omniboxFiles, setOmniboxFiles] = useState<FileSearchItem[]>([])
  const [omniboxSearching, setOmniboxSearching] = useState(false)
  const [activeTreeRoot, setActiveTreeRoot] = useState("")
  const [treeEntries, setTreeEntries] = useState<FileTreeEntry[]>([])
  const [expandedDirs, setExpandedDirs] = useState<Record<string, FileTreeEntry[]>>({})
  const [fileFilter, setFileFilter] = useState("")
  const [treeLoading, setTreeLoading] = useState(false)
  const [selectedJobId, setSelectedJobId] = useState<string | null>(null)
  const [jobOutputText, setJobOutputText] = useState("")
  const [agentsViewMode, setAgentsViewMode] = useState<"canvas" | "list">("canvas")
  const [reviewedPaths, setReviewedPaths] = useState<Record<string, boolean>>({})
  const [changedOnly, setChangedOnly] = useState(false)
  const [previewInput, setPreviewInput] = useState("")
  const [previewTarget, setPreviewTarget] = useState("")
  const [previewNonce, setPreviewNonce] = useState(0)
  const [previewViewport, setPreviewViewport] = useState<"auto" | 1280 | 860 | 390>("auto")

  const resolveLivePreviewSrc = useCallback(
    (raw: string): { src: string; isWorkspaceFile: boolean; displayLabel: string } | null => {
      const trimmed = raw.trim()
      if (!trimmed) return null
      if (/^https?:\/\//i.test(trimmed)) {
        return { src: trimmed, isWorkspaceFile: false, displayLabel: trimmed }
      }
      if (/^(localhost|127\.0\.0\.1|0\.0\.0\.0|\[::1\])(:\d+)?(\/.*)?$/i.test(trimmed)) {
        const normalized = `http://${trimmed}`
        return { src: normalized, isWorkspaceFile: false, displayLabel: normalized }
      }
      const normalizedPath = trimmed.replace(/^\.\/+/, "")
      return {
        src: client.resolveRawFileUrl(normalizedPath, false),
        isWorkspaceFile: true,
        displayLabel: normalizedPath,
      }
    },
    [client],
  )

  const openInLivePreview = useCallback(
    (target: string) => {
      const trimmed = target.trim()
      if (!trimmed) return
      setPreviewInput(trimmed)
      setPreviewTarget(trimmed)
      setPreviewNonce((n) => n + 1)
      onSelectTab("preview")
    },
    [onSelectTab],
  )

  const loadRootTree = useCallback(
    async (rootOverride?: string) => {
      const targetRoot = rootOverride !== undefined ? rootOverride : activeTreeRoot
      setTreeLoading(true)
      try {
        const res = await client.listFileTree("", targetRoot || undefined)
        setTreeEntries(res.entries)
      } catch {
        // ignore offline
      } finally {
        setTreeLoading(false)
      }
    },
    [client, activeTreeRoot],
  )

  const prevWorkspacePathRef = useRef<string | null | undefined>(workspacePath)
  useEffect(() => {
    if (prevWorkspacePathRef.current === workspacePath) return
    prevWorkspacePathRef.current = workspacePath
    setActiveTreeRoot("")
    setExpandedDirs({})
    setTreeEntries([])
    if (open && activeTab === "files") {
      void loadRootTree("")
    }
  }, [workspacePath, open, activeTab, loadRootTree])

  useEffect(() => {
    if (activeTreeRoot && !additionalFolders.some((f) => f.path === activeTreeRoot)) {
      setActiveTreeRoot("")
      setExpandedDirs({})
      setTreeEntries([])
    }
  }, [activeTreeRoot, additionalFolders])

  useEffect(() => {
    if (open && activeTab === "files" && treeEntries.length === 0) {
      void loadRootTree()
    }
  }, [open, activeTab, treeEntries.length, loadRootTree])

  useEffect(() => {
    const q = omniboxQuery.trim()
    if (!open || activeTab !== "overview" || !q) {
      setOmniboxFiles([])
      setOmniboxSearching(false)
      return
    }
    let cancelled = false
    setOmniboxSearching(true)
    const timer = window.setTimeout(() => {
      void client
        .searchFiles(q, 8)
        .then((items) => {
          if (!cancelled) setOmniboxFiles(items)
        })
        .catch(() => {
          if (!cancelled) setOmniboxFiles([])
        })
        .finally(() => {
          if (!cancelled) setOmniboxSearching(false)
        })
    }, 140)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
  }, [open, activeTab, omniboxQuery, client])

  const toggleDir = async (dirPath: string) => {
    if (expandedDirs[dirPath]) {
      setExpandedDirs((prev) => {
        const copy = { ...prev }
        delete copy[dirPath]
        return copy
      })
      return
    }
    try {
      const res = await client.listFileTree(dirPath, activeTreeRoot || undefined)
      setExpandedDirs((prev) => ({ ...prev, [dirPath]: res.entries }))
    } catch {
      // ignore
    }
  }

  const inspectJob = async (job: BackgroundJobItem) => {
    setSelectedJobId(job.jobId)
    try {
      const out = await client.getJobOutput(job.jobId, 0)
      setJobOutputText(out.output ?? out.preview ?? t("rightDock.jobs.noOutput"))
    } catch {
      setJobOutputText(job.preview ?? t("rightDock.jobs.unableToReadOutput"))
    }
  }

  return {
    isNarrowOverlay,
    omniboxQuery,
    setOmniboxQuery,
    omniboxFiles,
    omniboxSearching,
    activeTreeRoot,
    setActiveTreeRoot,
    treeEntries,
    expandedDirs,
    setExpandedDirs,
    fileFilter,
    setFileFilter,
    treeLoading,
    selectedJobId,
    jobOutputText,
    agentsViewMode,
    setAgentsViewMode,
    reviewedPaths,
    setReviewedPaths,
    changedOnly,
    setChangedOnly,
    previewInput,
    setPreviewInput,
    previewTarget,
    setPreviewTarget,
    previewNonce,
    setPreviewNonce,
    previewViewport,
    setPreviewViewport,
    resolveLivePreviewSrc,
    openInLivePreview,
    loadRootTree,
    toggleDir,
    inspectJob,
  }
}

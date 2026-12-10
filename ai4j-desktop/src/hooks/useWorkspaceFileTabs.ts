import { useCallback, useEffect, useMemo, useState, type Dispatch, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { extractTurnChangedFiles } from "@/components/ai/TurnChangedFilesCard"
import type { OpenFileTabItem } from "@/components/ai/WorkspaceFileTabViewer"
import { parseFileRef } from "@/components/ui/file-icon"
import {
  buildSyntheticDeliverable,
  downloadFileUrl,
  findMatchingDeliverable,
  isBinaryDeliverablePath,
} from "@/lib/externalLinks"
import type {
  ChatTurn,
  DeliverableItem,
  ExternalAppTarget,
  FileReadResult,
  RightDockTab,
} from "@/types"

export interface OpenWorkspaceFileOptions {
  startLine?: number
  endLine?: number
  diffPatch?: string
  preferDiff?: boolean
  preferDownload?: boolean
}

export interface UseWorkspaceFileTabsParams {
  client: DesktopDaemonClient
  t: TFunction
  connected: boolean
  activeWorkspacePath: string | null
  turns: ChatTurn[]
  deliverables: DeliverableItem[]
  rightDockTab: RightDockTab
  maxRightDockWidth: number
  setRightDockOpen: Dispatch<SetStateAction<boolean>>
  setRightDockTab: Dispatch<SetStateAction<RightDockTab>>
  setRightDockWidth: Dispatch<SetStateAction<number>>
  setSelectedDeliverable: Dispatch<SetStateAction<DeliverableItem | null>>
  showToast: (msg: string) => void
  onWorkspaceReset?: () => void
}

const EXTERNAL_APP_LABELS: Record<ExternalAppTarget, string> = {
  idea: "IntelliJ IDEA",
  vscode: "VS Code",
  cursor: "Cursor",
  explorer: "Explorer",
}

export function useWorkspaceFileTabs(p: UseWorkspaceFileTabsParams) {
  const {
    client, t, connected, activeWorkspacePath, turns, deliverables,
    rightDockTab, maxRightDockWidth, setRightDockOpen, setRightDockTab,
    setRightDockWidth, setSelectedDeliverable, showToast, onWorkspaceReset,
  } = p

  const [previewFile, setPreviewFile] = useState<FileReadResult | null>(null)
  const [openFileTabs, setOpenFileTabs] = useState<OpenFileTabItem[]>([])

  const sessionFileDiffs = useMemo(() => {
    const map: Record<string, string> = {}
    for (const turn of turns) {
      if (turn.role !== "assistant") continue
      for (const item of extractTurnChangedFiles(turn)) {
        const key = item.path.replace(/\\/g, "/")
        map[key] = map[key] ? `${map[key].trimEnd()}\n${item.patch}` : item.patch
      }
    }
    return map
  }, [turns])

  useEffect(() => {
    setOpenFileTabs([])
    onWorkspaceReset?.()
    setRightDockTab((cur) => (cur.startsWith("file:") ? "overview" : cur))
  }, [activeWorkspacePath])

  const handleOpenInApp = useCallback(
    async (filePath: string, app: ExternalAppTarget, line?: number) => {
      if (!connected) {
        showToast(t("appWave3.daemonDisconnectedExternal"))
        return
      }
      const res = await client.openInApp(filePath, app, line)
      const label = EXTERNAL_APP_LABELS[app]
      showToast(
        res.opened
          ? t("appWave3.openedInApp", { app: label, path: filePath })
          : res.error || t("appWave3.openInAppFailed", { app: label, path: filePath }),
      )
    },
    [client, connected, showToast, t],
  )

  const handleOpenInAppCb = useCallback(
    (filePath: string, app: ExternalAppTarget, line?: number) => {
      void handleOpenInApp(filePath, app, line)
    },
    [handleOpenInApp],
  )

  const handleOpenWorkspaceFile = useCallback(
    async (filePath: string, opts?: OpenWorkspaceFileOptions) => {
      const parsed = parseFileRef(filePath)
      const matchedDeliverable = findMatchingDeliverable(parsed.path, deliverables)
      if (matchedDeliverable || isBinaryDeliverablePath(parsed.path) || opts?.preferDownload) {
        const target = matchedDeliverable ?? buildSyntheticDeliverable(parsed.path, parsed.basename)
        setSelectedDeliverable(target)
        setRightDockTab("deliverables")
        setRightDockOpen(true)
        if (opts?.preferDownload && target.path) {
          const outcome = await downloadFileUrl(client.resolveRawFileUrl(target.path, true), target.path || target.title)
          if (outcome === "saved") showToast(t("appWave3.savedDeliverable", { title: target.title }))
          else if (outcome === "failed") showToast(t("appWave3.downloadDeliverableFailed", { title: target.title }))
        }
        return
      }

      const normPath = parsed.path.replace(/\\/g, "/")
      const matchedDiff = opts?.diffPatch || sessionFileDiffs[normPath]
      const initialViewMode: "code" | "diff" = opts?.preferDiff && matchedDiff ? "diff" : "code"

      setSelectedDeliverable(null)
      setRightDockOpen(true)
      setRightDockTab(`file:${normPath}`)
      setRightDockWidth((w) => {
        const preferred = Math.min(540, maxRightDockWidth)
        return w < preferred ? preferred : Math.min(w, maxRightDockWidth)
      })

      setOpenFileTabs((prev) => {
        const idx = prev.findIndex((tab) => tab.path.replace(/\\/g, "/") === normPath)
        if (idx >= 0) {
          const next = [...prev]
          next[idx] = {
            ...next[idx],
            startLine: opts?.startLine ?? parsed.startLine ?? next[idx].startLine,
            endLine: opts?.endLine ?? parsed.endLine ?? next[idx].endLine,
            diffPatch: matchedDiff ?? next[idx].diffPatch,
            viewMode: opts?.preferDiff !== undefined ? initialViewMode : next[idx].viewMode,
            loading: !next[idx].content,
            error: null,
          }
          return next
        }
        return [
          ...prev,
          {
            path: parsed.path,
            basename: parsed.basename,
            content: "",
            size: 0,
            loading: true,
            error: null,
            startLine: opts?.startLine ?? parsed.startLine,
            endLine: opts?.endLine ?? parsed.endLine,
            diffPatch: matchedDiff,
            viewMode: initialViewMode,
          },
        ]
      })

      try {
        const [res, gitDiff] = await Promise.all([
          client.readWorkspaceFile(parsed.path),
          matchedDiff ? Promise.resolve(null) : client.readWorkspaceFileDiff(parsed.path).catch(() => null),
        ])
        const resolvedDiff = matchedDiff || (gitDiff?.hasDiff ? gitDiff.patch : undefined)
        setPreviewFile(res)
        setOpenFileTabs((prev) =>
          prev.map((tab) =>
            tab.path.replace(/\\/g, "/") === normPath
              ? {
                  ...tab,
                  content: res.content,
                  size: res.size,
                  truncated: res.truncated,
                  diffPatch: resolvedDiff ?? tab.diffPatch,
                  viewMode: opts?.preferDiff && resolvedDiff ? "diff" : tab.viewMode,
                  loading: false,
                  error: null,
                }
              : tab,
          ),
        )
      } catch (err) {
        const msg = err instanceof Error ? err.message : String(err)
        setOpenFileTabs((prev) =>
          prev.map((tab) => (tab.path.replace(/\\/g, "/") === normPath ? { ...tab, loading: false, error: msg } : tab)),
        )
        if (!matchedDiff) showToast(msg)
      }
    },
    [client, deliverables, maxRightDockWidth, sessionFileDiffs, setRightDockOpen, setRightDockTab, setRightDockWidth, setSelectedDeliverable, showToast, t],
  )

  const handleOpenWorkspaceFileCb = useCallback(
    (filePath: string, opts?: OpenWorkspaceFileOptions) => {
      void handleOpenWorkspaceFile(filePath, opts)
    },
    [handleOpenWorkspaceFile],
  )

  const handleCloseFileTab = useCallback(
    (targetPath: string) => {
      const norm = targetPath.replace(/\\/g, "/")
      const closingKey = `file:${norm}`
      setOpenFileTabs((prev) => {
        const idx = prev.findIndex((tab) => tab.path.replace(/\\/g, "/") === norm)
        const next = prev.filter((tab) => tab.path.replace(/\\/g, "/") !== norm)
        if (rightDockTab === closingKey) {
          const fallback = next[Math.max(0, idx - 1)]
          setRightDockTab(fallback ? `file:${fallback.path.replace(/\\/g, "/")}` : "overview")
        }
        return next
      })
    },
    [rightDockTab, setRightDockTab],
  )

  const handleToggleFileTabMode = useCallback((targetPath: string, nextMode: "code" | "diff") => {
    const norm = targetPath.replace(/\\/g, "/")
    setOpenFileTabs((prev) =>
      prev.map((tab) => (tab.path.replace(/\\/g, "/") === norm ? { ...tab, viewMode: nextMode } : tab)),
    )
  }, [])

  const handleRefreshFileTab = useCallback(
    (targetPath: string) => {
      const norm = targetPath.replace(/\\/g, "/")
      setOpenFileTabs((prev) =>
        prev.map((tab) => (tab.path.replace(/\\/g, "/") === norm ? { ...tab, loading: true, error: null } : tab)),
      )
      void Promise.all([
        client.readWorkspaceFile(targetPath),
        client.readWorkspaceFileDiff(targetPath).catch(() => null),
      ])
        .then(([res, gitDiff]) => {
          setPreviewFile(res)
          setOpenFileTabs((prev) =>
            prev.map((tab) =>
              tab.path.replace(/\\/g, "/") === norm
                ? {
                    ...tab,
                    content: res.content,
                    size: res.size,
                    truncated: res.truncated,
                    diffPatch: gitDiff?.hasDiff ? gitDiff.patch : tab.diffPatch,
                    loading: false,
                    error: null,
                  }
                : tab,
            ),
          )
        })
        .catch((err) => {
          const msg = err instanceof Error ? err.message : String(err)
          setOpenFileTabs((prev) =>
            prev.map((tab) => (tab.path.replace(/\\/g, "/") === norm ? { ...tab, loading: false, error: msg } : tab)),
          )
        })
    },
    [client],
  )

  const resolveRawFileUrl = useCallback((filePath: string, dl?: boolean) => client.resolveRawFileUrl(filePath, dl), [client])

  return {
    previewFile,
    setPreviewFile,
    openFileTabs,
    sessionFileDiffs,
    handleOpenWorkspaceFile,
    handleOpenWorkspaceFileCb,
    handleCloseFileTab,
    handleToggleFileTabMode,
    handleRefreshFileTab,
    handleOpenInApp,
    handleOpenInAppCb,
    resolveRawFileUrl,
  }
}

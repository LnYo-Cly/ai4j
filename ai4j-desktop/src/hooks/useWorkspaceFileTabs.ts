import { useCallback, useEffect, useMemo, useState, type Dispatch, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { extractTurnChangedFiles } from "@/lib/turnChangedFiles"
import type { OpenFileTabItem } from "@/components/ai/WorkspaceFileTabViewer"
import { parseFileRef } from "@/components/ui/file-icon"
import { toErrMsg, useLatestRef } from "@/hooks/hookUtils"
import { buildSyntheticDeliverable, downloadFileUrl, findMatchingDeliverable, isBinaryDeliverablePath } from "@/lib/externalLinks"
import type { ChatTurn, DeliverableItem, ExternalAppTarget, FileReadResult, RightDockTab } from "@/types"

export interface OpenWorkspaceFileOptions {
  startLine?: number, endLine?: number, diffPatch?: string, preferDiff?: boolean, preferDownload?: boolean
}
export interface UseWorkspaceFileTabsParams {
  client: DesktopDaemonClient, t: TFunction, connected: boolean, activeWorkspacePath: string | null
  turns: ChatTurn[], deliverables: DeliverableItem[], rightDockTab: RightDockTab, maxRightDockWidth: number
  setRightDockOpen: Dispatch<SetStateAction<boolean>>, setRightDockTab: Dispatch<SetStateAction<RightDockTab>>
  setRightDockWidth: Dispatch<SetStateAction<number>>, setSelectedDeliverable: Dispatch<SetStateAction<DeliverableItem | null>>
  showToast: (msg: string) => void, onWorkspaceReset?: () => void
}

const EXTERNAL_APP_LABELS: Record<ExternalAppTarget, string> = { idea: "IntelliJ IDEA", vscode: "VS Code", cursor: "Cursor", explorer: "Explorer" }
const normPath = (fp: string) => fp.replace(/\\/g, "/")

export function useWorkspaceFileTabs(p: UseWorkspaceFileTabsParams) {
  const latest = useLatestRef(p)
  const [previewFile, setPreviewFile] = useState<FileReadResult | null>(null)
  const [openFileTabs, setOpenFileTabs] = useState<OpenFileTabItem[]>([])
  const sessionFileDiffs = useMemo(() => {
    const map: Record<string, string> = {}
    for (const turn of p.turns) {
      if (turn.role !== "assistant") continue
      for (const item of extractTurnChangedFiles(turn)) {
        const key = normPath(item.path)
        map[key] = map[key] ? `${map[key].trimEnd()}\n${item.patch}` : item.patch
      }
    }
    return map
  }, [p.turns])
  useEffect(() => {
    setOpenFileTabs([])
    latest.current.onWorkspaceReset?.()
    latest.current.setRightDockTab((cur) => (cur.startsWith("file:") ? "overview" : cur))
  }, [p.activeWorkspacePath, latest])

  const patchTab = useCallback((norm: string, fn: (tab: OpenFileTabItem) => OpenFileTabItem) =>
    setOpenFileTabs((prev) => prev.map((tab) => (normPath(tab.path) === norm ? fn(tab) : tab))), [])
  const loadFileIntoTab = useCallback(async (rawPath: string, norm: string, opts?: { matchedDiff?: string, preferDiff?: boolean, toastOnError?: boolean }) => {
    try {
      const [res, gitDiff] = await Promise.all([
        latest.current.client.readWorkspaceFile(rawPath),
        opts?.matchedDiff ? Promise.resolve(null) : latest.current.client.readWorkspaceFileDiff(rawPath).catch(() => null),
      ])
      const diff = opts?.matchedDiff || (gitDiff?.hasDiff ? gitDiff.patch : undefined)
      setPreviewFile(res)
      patchTab(norm, (tab) => ({ ...tab, content: res.content, size: res.size, truncated: res.truncated, diffPatch: diff ?? tab.diffPatch, viewMode: opts?.preferDiff && diff ? "diff" : tab.viewMode, loading: false, error: null }))
    } catch (err) {
      const msg = toErrMsg(err)
      patchTab(norm, (tab) => ({ ...tab, loading: false, error: msg }))
      if (opts?.toastOnError && !opts.matchedDiff) latest.current.showToast(msg)
    }
  }, [latest, patchTab])
  const handleOpenInApp = useCallback(async (filePath: string, app: ExternalAppTarget, line?: number) => {
    const cur = latest.current
    if (!cur.connected) return cur.showToast(cur.t("appWave3.daemonDisconnectedExternal"))
    const res = await cur.client.openInApp(filePath, app, line)
    const label = EXTERNAL_APP_LABELS[app]
    cur.showToast(res.opened ? cur.t("appWave3.openedInApp", { app: label, path: filePath }) : res.error || cur.t("appWave3.openInAppFailed", { app: label, path: filePath }))
  }, [latest])
  const handleOpenWorkspaceFile = useCallback(async (filePath: string, opts?: OpenWorkspaceFileOptions) => {
    const cur = latest.current
    const parsed = parseFileRef(filePath)
    const matched = findMatchingDeliverable(parsed.path, cur.deliverables)
    if (matched || isBinaryDeliverablePath(parsed.path) || opts?.preferDownload) {
      const target = matched ?? buildSyntheticDeliverable(parsed.path, parsed.basename)
      cur.setSelectedDeliverable(target)
      cur.setRightDockTab("deliverables")
      cur.setRightDockOpen(true)
      if (opts?.preferDownload && target.path) {
        const outcome = await downloadFileUrl(cur.client.resolveRawFileUrl(target.path, true), target.path || target.title)
        if (outcome === "saved" || outcome === "failed") cur.showToast(cur.t(outcome === "saved" ? "appWave3.savedDeliverable" : "appWave3.downloadDeliverableFailed", { title: target.title }))
      }
      return
    }
    const norm = normPath(parsed.path)
    const matchedDiff = opts?.diffPatch || sessionFileDiffs[norm]
    const initialViewMode: "code" | "diff" = opts?.preferDiff && matchedDiff ? "diff" : "code"
    cur.setSelectedDeliverable(null)
    cur.setRightDockOpen(true)
    cur.setRightDockTab(`file:${norm}`)
    cur.setRightDockWidth((w) => Math.max(Math.min(w, cur.maxRightDockWidth), Math.min(540, cur.maxRightDockWidth)))
    setOpenFileTabs((prev) => {
      const idx = prev.findIndex((tab) => normPath(tab.path) === norm)
      const base = { startLine: opts?.startLine ?? parsed.startLine, endLine: opts?.endLine ?? parsed.endLine, diffPatch: matchedDiff, error: null }
      if (idx >= 0) return prev.map((tab, i) => (i !== idx ? tab : { ...tab, startLine: base.startLine ?? tab.startLine, endLine: base.endLine ?? tab.endLine, diffPatch: matchedDiff ?? tab.diffPatch, viewMode: opts?.preferDiff !== undefined ? initialViewMode : tab.viewMode, loading: !tab.content, error: null }))
      return [...prev, { path: parsed.path, basename: parsed.basename, content: "", size: 0, loading: true, viewMode: initialViewMode, ...base }]
    })
    await loadFileIntoTab(parsed.path, norm, { matchedDiff, preferDiff: opts?.preferDiff, toastOnError: true })
  }, [latest, loadFileIntoTab, sessionFileDiffs])

  const preloadFileDiff = useCallback(async (filePath: string) => {
    const parsed = parseFileRef(filePath)
    const norm = normPath(parsed.path)
    const matchedDiff = sessionFileDiffs[norm]
    setOpenFileTabs((prev) => {
      const idx = prev.findIndex((tab) => normPath(tab.path) === norm)
      if (idx >= 0) return prev.map((tab, i) => (i !== idx ? tab : { ...tab, diffPatch: matchedDiff ?? tab.diffPatch, viewMode: "diff", loading: !tab.content, error: null }))
      return [...prev, { path: parsed.path, basename: parsed.basename, content: "", size: 0, loading: true, viewMode: "diff", diffPatch: matchedDiff, error: null }]
    })
    await loadFileIntoTab(parsed.path, norm, { matchedDiff, preferDiff: true, toastOnError: false })
  }, [loadFileIntoTab, sessionFileDiffs])

  const tabActions = useMemo(() => ({
    handleOpenWorkspaceFileCb: (filePath: string, opts?: OpenWorkspaceFileOptions) => void handleOpenWorkspaceFile(filePath, opts),
    handleOpenInAppCb: (filePath: string, app: ExternalAppTarget, line?: number) => void handleOpenInApp(filePath, app, line),
    handleCloseFileTab: (targetPath: string) => {
      const norm = normPath(targetPath)
      setOpenFileTabs((prev) => {
        const idx = prev.findIndex((tab) => normPath(tab.path) === norm)
        const next = prev.filter((tab) => normPath(tab.path) !== norm)
        if (latest.current.rightDockTab === `file:${norm}`) {
          const fb = next[Math.max(0, idx - 1)]
          latest.current.setRightDockTab(fb ? `file:${normPath(fb.path)}` : "overview")
        }
        return next
      })
    },
    handleToggleFileTabMode: (targetPath: string, viewMode: "code" | "diff") => patchTab(normPath(targetPath), (tab) => ({ ...tab, viewMode })),
    handleRefreshFileTab: (targetPath: string) => {
      const norm = normPath(targetPath)
      patchTab(norm, (tab) => ({ ...tab, loading: true, error: null }))
      void loadFileIntoTab(targetPath, norm)
    },
    resolveRawFileUrl: (filePath: string, dl?: boolean) => latest.current.client.resolveRawFileUrl(filePath, dl),
  }), [handleOpenInApp, handleOpenWorkspaceFile, latest, loadFileIntoTab, patchTab])
  return { previewFile, setPreviewFile, openFileTabs, sessionFileDiffs, handleOpenWorkspaceFile, handleOpenInApp, preloadFileDiff, ...tabActions }
}

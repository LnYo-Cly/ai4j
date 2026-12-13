import { useCallback, useEffect, useMemo, type Dispatch, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { AgentActivityItem, ChatTurn, NavPage, WorkbenchTab } from "@/types"
import { createPaneStore, usePaneLayout, type PaneStore } from "./paneStore"
import { PRIMARY_CHAT_PANE_ID, type OpenPaneInput } from "./paneTypes"

export function hasSessionGoalInteraction(turns: ReadonlyArray<ChatTurn>, editingGoal: boolean): boolean {
  if (editingGoal) return true
  return turns.some((turn) =>
    (turn.role === "user" && /^\s*\/goal\b/i.test(turn.text)) ||
    (turn.role === "assistant" && [...(turn.tools || []), ...(turn.timeline || []).filter((i) => i.kind === "tool").map((i) => i.tool)].some((tl) => {
      const v = (tl.verb || "").toLowerCase()
      const r = (tl.rawName || "").toLowerCase()
      return v === "goal" || v === "harnessgoal" || r === "goal_manage" || r === "harness_goal_manage"
    })),
  )
}

export function buildSyncConflictMessages(t: TFunction) {
  return {
    branchCreated: (b: string) => t("overviewPanel.conflictBranchCreated", { branch: b }),
    branchFallback: t("overviewPanel.conflictBranchFallback"),
    adoptedRemote: t("overviewPanel.conflictAdoptedRemote"),
    keptLocal: t("overviewPanel.conflictKeptLocal"),
    acceptedSyncing: t("overviewPanel.conflictAcceptedSyncing"),
    fieldsMerged: t("overviewPanel.conflictFieldsMerged"),
    resolutionFailed: (error: string) => t("overviewPanel.conflictResolutionFailed", { error }),
  }
}

export function resolveNavPaneDescriptor(
  page: NavPage,
  tab: WorkbenchTab | undefined,
  t: TFunction,
  workspacePath: string | null,
): OpenPaneInput | null {
  if (page === "workbench") {
    if (tab === "trajectory") {
      return { id: "trajectory", kind: "trajectory", title: t("header.trajectoryTitle"), workspacePath }
    }
    if (tab && tab.startsWith("plugin:")) {
      const pluginId = tab.slice(7)
      return {
        id: `conv-plugin:${pluginId}`,
        kind: "sandbox-plugin",
        title: pluginId,
        pluginId,
        workspacePath,
        meta: { slotId: "conversation.view" },
      }
    }
    return { id: PRIMARY_CHAT_PANE_ID, kind: "chat", title: t("panes.chatTab"), closable: false, workspacePath }
  }
  if (page === "inbox") return { id: "needs-you", kind: "needs-you", title: t("panes.needsYou"), workspacePath }
  if (page === "knowledge") return { id: "knowledge", kind: "knowledge", title: t("knowledge.navTitle"), workspacePath }
  if (page === "plugins") return { id: "sandbox-plugin", kind: "sandbox-plugin", title: t("iceberg.navCapabilities"), workspacePath }
  if (page === "harness") return { id: "fleet", kind: "fleet", title: t("iceberg.openControlPlane"), workspacePath }
  if (page === "memory") return { id: "memory", kind: "memory", title: t("sidebar.memoryExplorer"), workspacePath }
  if (page === "settings") return { id: "settings", kind: "settings", title: t("sidebar.settings"), workspacePath }
  if (page.startsWith("plugin:")) {
    const pluginId = page.slice(7)
    return { id: `plugin:${pluginId}`, kind: "sandbox-plugin", title: pluginId, pluginId, workspacePath }
  }
  return null
}

/**
 * Transitions non-modal navPage changes into PaneStore.
 * Explicitly avoids focusing PRIMARY_CHAT_PANE_ID on `resolved === "workbench"` so
 * right-dock toggles and secondary pane transitions never clobber an active non-chat pane.
 */
export function applyWorkbenchNavPage(
  resolved: NavPage,
  opts: {
    paneStore: PaneStore
    t: TFunction
    workspacePath: string | null
    split: boolean
    setRawNavPage: Dispatch<SetStateAction<NavPage>>
    setRawWorkbenchTab: Dispatch<SetStateAction<WorkbenchTab>>
  },
): void {
  const desc = resolveNavPaneDescriptor(resolved, undefined, opts.t, opts.workspacePath)
  if (desc && desc.id !== PRIMARY_CHAT_PANE_ID) {
    opts.paneStore.openPane(desc, { split: opts.split })
    opts.setRawNavPage("workbench")
    opts.setRawWorkbenchTab("chat")
    return
  }
  opts.setRawNavPage("workbench")
}

export function buildDiffPaneDescriptor(
  filePath: string,
  workspacePath: string | null,
  diffPatch?: string,
): OpenPaneInput {
  const norm = filePath.replace(/\\/g, "/")
  const title = norm.split("/").pop() || norm
  return {
    id: `diff:${norm}`,
    kind: "diff",
    title,
    workspacePath,
    resourceId: norm,
    meta: { path: norm, ...(diffPatch ? { diffPatch } : {}) },
  }
}

export function buildWorkerPaneDescriptor(
  worker: Pick<AgentActivityItem, "id" | "label" | "role" | "primarySessionId">,
  workspacePath: string | null,
  fallbackSessionId?: string | null,
): OpenPaneInput {
  return {
    id: `worker:${worker.id}`,
    kind: "worker",
    title: worker.label || worker.role || worker.id,
    sessionId: worker.primarySessionId ?? fallbackSessionId ?? null,
    workspacePath,
    resourceId: worker.id,
  }
}

export interface UseAppPaneControllerParams {
  store?: PaneStore
  t: TFunction
  activeWorkspacePath: string | null
  turnsCount: number
  isCompactViewport: boolean
  setNavPage: (next: NavPage | ((prev: NavPage) => NavPage)) => void
  setWorkbenchTab: Dispatch<SetStateAction<WorkbenchTab>>
  setSettingsModalOpen: Dispatch<SetStateAction<boolean>>
  closePalette: () => void
  closeMobile: () => void
  onRefreshHarnessOverview: () => Promise<void> | void
  onRefreshGlobalInbox: () => Promise<void> | void
  onRefreshDatasets: () => Promise<void> | void
}

export function useAppPaneController(p: UseAppPaneControllerParams) {
  const internalStore = useMemo(() => createPaneStore(), [])
  const paneStore = p.store ?? internalStore
  const paneLayout = usePaneLayout(paneStore)
  useEffect(() => paneStore.setPrimaryChatTitle(p.t("panes.chatTab")), [paneStore, p.t])
  useEffect(() => paneStore.resetForWorkspace(p.activeWorkspacePath), [paneStore, p.activeWorkspacePath])

  const canSplitBesideChat = !p.isCompactViewport && p.turnsCount > 0

  const focusPrimaryChat = useCallback(() => {
    paneStore.focusPane(PRIMARY_CHAT_PANE_ID)
  }, [paneStore])

  const handleNavigate = useCallback((page: NavPage, tab?: WorkbenchTab) => {
    p.closePalette()
    if (page === "settings") {
      p.setSettingsModalOpen((v) => !v)
      return p.closeMobile()
    }
    if (page === "models") {
      p.setNavPage("models")
      return p.closeMobile()
    }
    if (page === "harness") void p.onRefreshHarnessOverview()
    if (page === "inbox") void p.onRefreshGlobalInbox()
    if (page === "knowledge") void p.onRefreshDatasets()
    const desc = resolveNavPaneDescriptor(page, tab, p.t, p.activeWorkspacePath)
    if (desc && desc.id === PRIMARY_CHAT_PANE_ID) {
      p.setSettingsModalOpen(false)
      p.setNavPage("workbench")
      p.setWorkbenchTab("chat")
      paneStore.focusPane(PRIMARY_CHAT_PANE_ID)
    } else if (desc) {
      // Always host secondary views inside PaneManager (split beside chat when room + turns exist,
      // full-width tab inside PaneManager on empty sessions or compact viewports — zero unmount).
      p.setSettingsModalOpen(false)
      p.setNavPage("workbench")
      p.setWorkbenchTab("chat")
      paneStore.openPane(desc, { split: canSplitBesideChat })
    } else {
      p.setNavPage(page)
      if (tab) p.setWorkbenchTab(tab)
      else if (page === "workbench") p.setWorkbenchTab("chat")
    }
    p.closeMobile()
  }, [canSplitBesideChat, p, paneStore])

  const handleOpenProjectArchive = useCallback(() => {
    p.closePalette()
    p.setSettingsModalOpen(false)
    p.setNavPage("workbench")
    void p.onRefreshHarnessOverview()
    paneStore.openPane(
      { id: "archive", kind: "archive", title: p.t("panes.projectArchive"), workspacePath: p.activeWorkspacePath },
      { split: canSplitBesideChat },
    )
    p.closeMobile()
  }, [canSplitBesideChat, p, paneStore])

  const activePaneKind = paneLayout.tabs.find((tab) => tab.id === paneLayout.activePaneId)?.kind ?? "chat"
  const splitPaneKind = !p.isCompactViewport && paneLayout.splitPaneId
    ? (paneLayout.tabs.find((tab) => tab.id === paneLayout.splitPaneId)?.kind ?? null)
    : null

  return { paneStore, paneLayout, activePaneKind, splitPaneKind, focusPrimaryChat, handleNavigate, handleOpenProjectArchive }
}

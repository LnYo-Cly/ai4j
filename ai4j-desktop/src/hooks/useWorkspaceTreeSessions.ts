import { useCallback, useEffect, useRef, useState } from "react"
import type { HttpTransport } from "@/api/http"
import { listWorkspaceSessionsPeek } from "@/api/workspaceSessions"
import { isNoProjectWorkspace, NO_PROJECT_WORKSPACE_ID } from "@/lib/sessionTitle"
import type { SessionListItem } from "@/types"

const EXPANDED_STORAGE_KEY = "ai4j:sidebar:expanded-workspaces:v1"

export function normalizeTreeWorkspaceKey(workspacePath?: string | null): string {
  const raw = (workspacePath || "").trim()
  if (!raw) return ""
  if (isNoProjectWorkspace(raw)) return NO_PROJECT_WORKSPACE_ID
  return raw.replace(/\\/g, "/").replace(/\/+$/, "").toLowerCase()
}

function readStoredExpandedMap(): Record<string, boolean> {
  if (typeof window === "undefined") return {}
  try {
    const raw = window.localStorage?.getItem(EXPANDED_STORAGE_KEY)
    if (!raw) return {}
    const parsed = JSON.parse(raw) as unknown
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return {}
    const out: Record<string, boolean> = {}
    for (const [k, v] of Object.entries(parsed as Record<string, unknown>)) {
      if (typeof v === "boolean" && k) out[k] = v
    }
    return out
  } catch {
    return {}
  }
}

function writeStoredExpandedMap(map: Record<string, boolean>): void {
  if (typeof window === "undefined") return
  try {
    window.localStorage?.setItem(EXPANDED_STORAGE_KEY, JSON.stringify(map))
  } catch {
    /* ignore storage quota or private mode */
  }
}

export interface UseWorkspaceTreeSessionsParams {
  daemonClient: HttpTransport | null
  connected: boolean
  activeWorkspacePath?: string | null
  activeSessions: SessionListItem[]
  activeSessionsLoading: boolean
  workspacePaths: string[]
}

export function useWorkspaceTreeSessions({
  daemonClient,
  connected,
  activeWorkspacePath,
  activeSessions,
  activeSessionsLoading,
  workspacePaths,
}: UseWorkspaceTreeSessionsParams) {
  const activeKey = normalizeTreeWorkspaceKey(activeWorkspacePath)
  const [expandedMap, setExpandedMap] = useState<Record<string, boolean>>(() => readStoredExpandedMap())
  const [generalExpanded, setGeneralExpanded] = useState(true)
  const [sessionsByKey, setSessionsByKey] = useState<Record<string, SessionListItem[]>>({})
  const [loadingByKey, setLoadingByKey] = useState<Record<string, boolean>>({})
  const [visibleLimits, setVisibleLimits] = useState<Record<string, number>>({})
  const fetchedKeysRef = useRef<Set<string>>(new Set())
  const inFlightKeysRef = useRef<Set<string>>(new Set())
  const prevActiveKeyRef = useRef<string>(activeKey)
  const mountedRef = useRef(true)

  useEffect(() => {
    mountedRef.current = true
    return () => {
      mountedRef.current = false
    }
  }, [])

  // Mirror active workspace sessions into cache so collapsing/switching away retains instant display
  useEffect(() => {
    if (!activeKey) return
    fetchedKeysRef.current.add(activeKey)
    setSessionsByKey((prev) => (prev[activeKey] === activeSessions ? prev : { ...prev, [activeKey]: activeSessions }))
  }, [activeKey, activeSessions])

  // Auto-expand a newly activated workspace when activeWorkspacePath changes (without closing others)
  useEffect(() => {
    if (!activeKey || activeKey === prevActiveKeyRef.current) return
    prevActiveKeyRef.current = activeKey
    if (activeKey === NO_PROJECT_WORKSPACE_ID) {
      setGeneralExpanded(true)
      return
    }
    setExpandedMap((prev) => {
      if (prev[activeKey] === true) return prev
      const next = { ...prev, [activeKey]: true }
      writeStoredExpandedMap(next)
      return next
    })
  }, [activeKey])

  const fetchWorkspaceSessions = useCallback(
    async (rawWorkspacePath: string, force = false) => {
      if (!daemonClient || !connected) return
      const key = normalizeTreeWorkspaceKey(rawWorkspacePath)
      if (!key) return
      if (!force && (fetchedKeysRef.current.has(key) || inFlightKeysRef.current.has(key))) return
      inFlightKeysRef.current.add(key)
      setLoadingByKey((prev) => (prev[key] ? prev : { ...prev, [key]: true }))
      try {
        const list = await listWorkspaceSessionsPeek(daemonClient, rawWorkspacePath)
        if (!mountedRef.current) return
        fetchedKeysRef.current.add(key)
        setSessionsByKey((prev) => ({ ...prev, [key]: list }))
      } catch {
        /* non-fatal: keep existing cached list or empty */
      } finally {
        inFlightKeysRef.current.delete(key)
        if (mountedRef.current) {
          setLoadingByKey((prev) => (prev[key] ? { ...prev, [key]: false } : prev))
        }
      }
    },
    [connected, daemonClient],
  )

  const isExpanded = useCallback(
    (rawWorkspacePath?: string | null): boolean => {
      const key = normalizeTreeWorkspaceKey(rawWorkspacePath)
      if (!key) return false
      if (expandedMap[key] !== undefined) return expandedMap[key]
      return key === activeKey
    },
    [activeKey, expandedMap],
  )

  const toggleWorkspace = useCallback(
    (rawWorkspacePath: string) => {
      const key = normalizeTreeWorkspaceKey(rawWorkspacePath)
      if (!key) return
      const currentlyExpanded = expandedMap[key] !== undefined ? expandedMap[key] : key === activeKey
      const nextExpanded = !currentlyExpanded
      setExpandedMap((prev) => {
        const next = { ...prev, [key]: nextExpanded }
        writeStoredExpandedMap(next)
        return next
      })
      if (nextExpanded && key !== activeKey) {
        void fetchWorkspaceSessions(rawWorkspacePath)
      }
    },
    [activeKey, expandedMap, fetchWorkspaceSessions],
  )

  // Hydrate persisted expanded non-active workspaces and general chats once connected
  useEffect(() => {
    if (!connected || !daemonClient) return
    if (activeKey !== NO_PROJECT_WORKSPACE_ID) {
      void fetchWorkspaceSessions(NO_PROJECT_WORKSPACE_ID)
    }
    for (const wsPath of workspacePaths) {
      const key = normalizeTreeWorkspaceKey(wsPath)
      if (!key || key === activeKey || key === NO_PROJECT_WORKSPACE_ID) continue
      if (expandedMap[key] === true) {
        void fetchWorkspaceSessions(wsPath)
      }
    }
  }, [activeKey, connected, daemonClient, expandedMap, fetchWorkspaceSessions, workspacePaths])

  const getSessions = useCallback(
    (rawWorkspacePath?: string | null): SessionListItem[] => {
      const key = normalizeTreeWorkspaceKey(rawWorkspacePath)
      if (!key) return []
      if (key === activeKey) return activeSessions
      return sessionsByKey[key] ?? []
    },
    [activeKey, activeSessions, sessionsByKey],
  )

  const isLoading = useCallback(
    (rawWorkspacePath?: string | null): boolean => {
      const key = normalizeTreeWorkspaceKey(rawWorkspacePath)
      if (!key) return false
      if (key === activeKey) return activeSessionsLoading
      return Boolean(loadingByKey[key])
    },
    [activeKey, activeSessionsLoading, loadingByKey],
  )

  const getVisibleLimit = useCallback(
    (rawWorkspacePath?: string | null): number => {
      const key = normalizeTreeWorkspaceKey(rawWorkspacePath)
      return visibleLimits[key] ?? 6
    },
    [visibleLimits],
  )

  const setVisibleLimit = useCallback((rawWorkspacePath: string, nextLimit: number) => {
    const key = normalizeTreeWorkspaceKey(rawWorkspacePath)
    if (!key) return
    setVisibleLimits((prev) => ({ ...prev, [key]: nextLimit }))
  }, [])

  const setCachedSessions = useCallback(
    (rawWorkspacePath: string, updater: SessionListItem[] | ((prev: SessionListItem[]) => SessionListItem[])) => {
      const key = normalizeTreeWorkspaceKey(rawWorkspacePath)
      if (!key) return
      fetchedKeysRef.current.add(key)
      setSessionsByKey((prev) => {
        const cur = prev[key] ?? []
        const next = typeof updater === "function" ? updater(cur) : updater
        return { ...prev, [key]: next }
      })
    },
    [],
  )

  const refreshAllVisible = useCallback(() => {
    if (!connected || !daemonClient) return
    if (activeKey !== NO_PROJECT_WORKSPACE_ID) {
      void fetchWorkspaceSessions(NO_PROJECT_WORKSPACE_ID, true)
    }
    for (const wsPath of workspacePaths) {
      const key = normalizeTreeWorkspaceKey(wsPath)
      if (!key || key === activeKey || key === NO_PROJECT_WORKSPACE_ID) continue
      const expanded = expandedMap[key] !== undefined ? expandedMap[key] : false
      if (expanded) {
        void fetchWorkspaceSessions(wsPath, true)
      }
    }
  }, [activeKey, connected, daemonClient, expandedMap, fetchWorkspaceSessions, workspacePaths])

  return {
    activeKey,
    generalExpanded,
    setGeneralExpanded,
    isExpanded,
    toggleWorkspace,
    getSessions,
    isLoading,
    getVisibleLimit,
    setVisibleLimit,
    setCachedSessions,
    refreshAllVisible,
  }
}

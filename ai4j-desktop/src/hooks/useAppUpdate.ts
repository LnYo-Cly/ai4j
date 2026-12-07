import { useEffect, useSyncExternalStore } from "react"
import { openExternalUrl } from "@/lib/externalLinks"
import type {
  InstallUpdateOutcome,
  UpdateCheckResult,
  UpdateProgressEvent,
} from "@/lib/updateNotes"

interface TauriGlobal {
  core?: {
    invoke?: <T = unknown>(cmd: string, args?: Record<string, unknown>) => Promise<T>
  }
  event?: {
    listen?: <T = unknown>(
      event: string,
      handler: (payload: { payload?: T }) => void,
    ) => Promise<() => void>
  }
}

export interface AppUpdateStoreState {
  currentVersion: string
  checking: boolean
  update: UpdateCheckResult | null
  error: string | null
  lastCheckedAt: number | null
  modalOpen: boolean
  installing: boolean
  progress: UpdateProgressEvent | null
  installError: string | null
  installOutcome: InstallUpdateOutcome | null
  isDesktopApp: boolean
  pendingTrayCheckToken: number
}

const STARTUP_CHECK_DELAY_MS = 5_000
const PERIODIC_CHECK_INTERVAL_MS = 60 * 60 * 1000
const FALLBACK_VERSION = "0.1.1"
const RELEASES_PAGE_URL = "https://github.com/LnYo-Cly/ai4j/releases"

function getTauriGlobal(): TauriGlobal | undefined {
  if (typeof window === "undefined") return undefined
  return (window as unknown as { __TAURI__?: TauriGlobal }).__TAURI__
}

function getTauriInvoke() {
  return getTauriGlobal()?.core?.invoke
}

function detectDesktopApp(): boolean {
  return typeof getTauriInvoke() === "function"
}

function createInitialState(): AppUpdateStoreState {
  return {
    currentVersion: FALLBACK_VERSION,
    checking: false,
    update: null,
    error: null,
    lastCheckedAt: null,
    modalOpen: false,
    installing: false,
    progress: null,
    installError: null,
    installOutcome: null,
    isDesktopApp: detectDesktopApp(),
    pendingTrayCheckToken: 0,
  }
}

let state: AppUpdateStoreState = createInitialState()
const listeners = new Set<() => void>()
let activeCheckPromise: Promise<UpdateCheckResult | null> | null = null
let activeInstallAttemptId = 0
let backgroundStarted = false

function emitChange() {
  for (const listener of listeners) {
    listener()
  }
}

function setState(patch: Partial<AppUpdateStoreState>) {
  state = { ...state, ...patch }
  emitChange()
}

function subscribe(listener: () => void) {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

function getSnapshot(): AppUpdateStoreState {
  return state
}

function ensureBackgroundUpdaterStarted() {
  if (backgroundStarted || typeof window === "undefined") return
  const invoke = getTauriInvoke()
  if (typeof invoke !== "function") return
  backgroundStarted = true

  setState({ isDesktopApp: true })

  void invoke<string>("get_app_version")
    .then((ver) => {
      if (typeof ver === "string" && ver.trim()) {
        setState({ currentVersion: ver.trim() })
      }
    })
    .catch(() => {})

  const listen = getTauriGlobal()?.event?.listen
  if (typeof listen === "function") {
    void listen<UpdateProgressEvent>("studio://update-progress", (evt) => {
      const payload = evt?.payload
      if (state.installing && payload && typeof payload === "object") {
        setState({ progress: payload })
      }
    }).catch(() => {})
  }

  window.setTimeout(() => {
    void checkAppUpdateNow({ silent: true })
  }, STARTUP_CHECK_DELAY_MS)

  window.setInterval(() => {
    void checkAppUpdateNow({ silent: true })
  }, PERIODIC_CHECK_INTERVAL_MS)
}

export async function checkAppUpdateNow(options?: {
  silent?: boolean
  openModalIfUpdate?: boolean
}): Promise<UpdateCheckResult | null> {
  const silent = options?.silent ?? false
  const openModalIfUpdate = options?.openModalIfUpdate ?? false

  if (activeCheckPromise) {
    const existing = await activeCheckPromise
    if (openModalIfUpdate && existing?.hasUpdate) {
      setState({ modalOpen: true })
    }
    return existing
  }

  const invoke = getTauriInvoke()
  if (typeof invoke !== "function") {
    if (!silent) {
      const previewResult: UpdateCheckResult = {
        currentVersion: state.currentVersion,
        latestVersion: state.currentVersion,
        hasUpdate: false,
        releaseName: "AI4J Studio",
        releaseNotes: "",
        releaseUrl: RELEASES_PAGE_URL,
        downloadUrl: RELEASES_PAGE_URL,
        source: "web-preview",
        releases: [],
        canAutoInstall: false,
      }
      setState({
        update: previewResult,
        error: null,
        lastCheckedAt: Date.now(),
        isDesktopApp: false,
      })
      return previewResult
    }
    return null
  }

  setState({
    checking: true,
    isDesktopApp: true,
    ...(silent ? {} : { error: null }),
  })

  const run = (async (): Promise<UpdateCheckResult | null> => {
    try {
      const res = await invoke<UpdateCheckResult>("check_app_update")
      setState({
        currentVersion: res.currentVersion || state.currentVersion,
        update: res,
        error: null,
        lastCheckedAt: Date.now(),
        ...(openModalIfUpdate && res.hasUpdate ? { modalOpen: true } : {}),
      })
      return res
    } catch (err) {
      if (!silent) {
        setState({ error: err instanceof Error ? err.message : String(err) })
      }
      return null
    } finally {
      setState({ checking: false })
      activeCheckPromise = null
    }
  })()

  activeCheckPromise = run
  return run
}

export async function installAvailableUpdate(): Promise<InstallUpdateOutcome | null> {
  if (state.installing) return null
  const currentUpdate = state.update
  if (!currentUpdate?.hasUpdate) return null

  const invoke = getTauriInvoke()
  if (typeof invoke !== "function" || !(currentUpdate.canAutoInstall || currentUpdate.seamlessUpdaterReady)) {
    await openExternalUrl(currentUpdate.downloadUrl || currentUpdate.releaseUrl || RELEASES_PAGE_URL)
    return null
  }

  const attemptId = ++activeInstallAttemptId
  setState({
    installing: true,
    installError: null,
    installOutcome: null,
    progress: {
      stage: "downloading",
      downloadedBytes: 0,
      totalBytes: null,
      percent: 0,
    },
  })

  try {
    const outcome = await invoke<InstallUpdateOutcome>("download_and_install_update", {
      downloadUrl: currentUpdate.downloadUrl,
      version: currentUpdate.latestVersion,
      sha256SumsUrl: currentUpdate.sha256SumsUrl ?? null,
    })
    if (attemptId !== activeInstallAttemptId) {
      return null
    }
    if (outcome.action === "cancelled") {
      setState({
        installing: false,
        progress: null,
        installError: null,
        installOutcome: null,
      })
      return null
    }
    setState({
      installing: outcome.action === "restarting",
      installOutcome: outcome,
    })
    return outcome
  } catch (err) {
    if (attemptId !== activeInstallAttemptId) {
      return null
    }
    setState({
      installing: false,
      progress: null,
      installError: err instanceof Error ? err.message : String(err),
    })
    return null
  }
}

export async function cancelAvailableUpdate(): Promise<boolean> {
  if (!state.installing || state.progress?.stage === "installing") {
    return false
  }
  const invoke = getTauriInvoke()
  if (typeof invoke === "function") {
    try {
      const cancelled = await invoke<boolean>("cancel_update_download")
      if (cancelled === false && state.progress?.stage === "installing") {
        return false
      }
    } catch {
      // Best-effort backend abort; still reset UI state so the user is never trapped in downloading
    }
  }
  activeInstallAttemptId += 1
  setState({
    installing: false,
    progress: null,
    installError: null,
    installOutcome: null,
  })
  return true
}

export function setUpdateModalOpen(open: boolean) {
  setState({ modalOpen: open })
}

export function openUpdateModal() {
  setState({ modalOpen: true, installError: null })
}

export function closeUpdateModal() {
  setState({ modalOpen: false })
}

export function requestTrayUpdateCheck() {
  setState({ pendingTrayCheckToken: state.pendingTrayCheckToken + 1 })
}

export function consumeTrayUpdateCheck(): boolean {
  if (state.pendingTrayCheckToken <= 0) return false
  setState({ pendingTrayCheckToken: 0 })
  return true
}

export async function openUpdateReleasePage() {
  await openExternalUrl(state.update?.releaseUrl || RELEASES_PAGE_URL)
}

export function setAppUpdateStateForTests(patch: Partial<AppUpdateStoreState>) {
  state = { ...state, ...patch }
  emitChange()
}

export function resetAppUpdateStoreForTests() {
  activeCheckPromise = null
  activeInstallAttemptId = 0
  backgroundStarted = false
  state = createInitialState()
  emitChange()
}

export function useAppUpdate() {
  const snapshot = useSyncExternalStore(subscribe, getSnapshot, getSnapshot)

  useEffect(() => {
    ensureBackgroundUpdaterStarted()
  }, [])

  return {
    ...snapshot,
    checkNow: checkAppUpdateNow,
    installAndRestart: installAvailableUpdate,
    cancelInstall: cancelAvailableUpdate,
    openModal: openUpdateModal,
    closeModal: closeUpdateModal,
    setModalOpen: setUpdateModalOpen,
    openReleasePage: openUpdateReleasePage,
  }
}

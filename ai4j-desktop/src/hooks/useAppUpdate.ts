import { useEffect, useSyncExternalStore } from "react"
import { getTauriInvoke, toErrMsg } from "@/hooks/hookUtils"
import { openExternalUrl } from "@/lib/externalLinks"
import { getTauriEventListen } from "@/lib/tauriDragDrop"
import type { InstallUpdateOutcome, UpdateCheckResult, UpdateProgressEvent } from "@/lib/updateNotes"

export interface AppUpdateStoreState {
  currentVersion: string, checking: boolean, update: UpdateCheckResult | null, error: string | null
  lastCheckedAt: number | null, modalOpen: boolean, installing: boolean, progress: UpdateProgressEvent | null
  installError: string | null, installOutcome: InstallUpdateOutcome | null, isDesktopApp: boolean, pendingTrayCheckToken: number
}

const RELEASES_PAGE_URL = "https://github.com/LnYo-Cly/ai4j/releases"
const IDLE_INSTALL: Partial<AppUpdateStoreState> = { installing: false, progress: null, installError: null, installOutcome: null }
const createInitialState = (): AppUpdateStoreState => ({
  currentVersion: "0.1.1", checking: false, update: null, error: null, lastCheckedAt: null,
  modalOpen: false, installing: false, progress: null, installError: null, installOutcome: null,
  isDesktopApp: Boolean(getTauriInvoke()), pendingTrayCheckToken: 0,
})
const listeners = new Set<() => void>()
const store = { state: createInitialState(), checkPromise: null as Promise<UpdateCheckResult | null> | null, installAttemptId: 0, backgroundStarted: false }

const emitChange = () => { for (const fn of listeners) fn() }
const setState = (patch: Partial<AppUpdateStoreState>) => {
  store.state = { ...store.state, ...patch }
  emitChange()
}
const subscribe = (listener: () => void) => {
  listeners.add(listener)
  return () => { listeners.delete(listener) }
}
const getSnapshot = () => store.state

function ensureBackgroundUpdaterStarted() {
  const invoke = typeof window === "undefined" ? undefined : getTauriInvoke()
  if (store.backgroundStarted || !invoke) return
  store.backgroundStarted = true
  setState({ isDesktopApp: true })
  void invoke<string>("get_app_version").then((v) => { if (typeof v === "string" && v.trim()) setState({ currentVersion: v.trim() }) }).catch(() => {})
  const listen = getTauriEventListen()
  if (listen) void Promise.resolve(listen<UpdateProgressEvent>("studio://update-progress", (evt) => {
    if (store.state.installing && evt?.payload && typeof evt.payload === "object") setState({ progress: evt.payload })
  })).catch(() => {})
  window.setTimeout(() => void checkAppUpdateNow({ silent: true }), 5_000)
  window.setInterval(() => void checkAppUpdateNow({ silent: true }), 60 * 60 * 1000)
}

export async function checkAppUpdateNow(options?: { silent?: boolean, openModalIfUpdate?: boolean }): Promise<UpdateCheckResult | null> {
  const { silent = false, openModalIfUpdate = false } = options ?? {}
  if (store.checkPromise) {
    const existing = await store.checkPromise
    if (openModalIfUpdate && existing?.hasUpdate) setState({ modalOpen: true })
    return existing
  }
  const invoke = getTauriInvoke()
  if (!invoke) {
    if (silent) return null
    const preview: UpdateCheckResult = {
      currentVersion: store.state.currentVersion, latestVersion: store.state.currentVersion, hasUpdate: false,
      releaseName: "AI4J Studio", releaseNotes: "", releaseUrl: RELEASES_PAGE_URL,
      downloadUrl: RELEASES_PAGE_URL, source: "web-preview", releases: [], canAutoInstall: false,
    }
    setState({ update: preview, error: null, lastCheckedAt: Date.now(), isDesktopApp: false })
    return preview
  }
  setState({ checking: true, isDesktopApp: true, ...(silent ? {} : { error: null }) })
  store.checkPromise = invoke<UpdateCheckResult>("check_app_update")
    .then((res) => {
      setState({ currentVersion: res.currentVersion || store.state.currentVersion, update: res, error: null, lastCheckedAt: Date.now(), ...(openModalIfUpdate && res.hasUpdate ? { modalOpen: true } : {}) })
      return res
    })
    .catch((err) => {
      if (!silent) setState({ error: toErrMsg(err) })
      return null
    })
    .finally(() => {
      setState({ checking: false })
      store.checkPromise = null
    })
  return store.checkPromise
}

export async function installAvailableUpdate(): Promise<InstallUpdateOutcome | null> {
  const cur = store.state.update
  if (store.state.installing || !cur?.hasUpdate) return null
  const invoke = getTauriInvoke()
  if (!invoke || !(cur.canAutoInstall || cur.seamlessUpdaterReady)) {
    await openExternalUrl(cur.downloadUrl || cur.releaseUrl || RELEASES_PAGE_URL)
    return null
  }
  const attemptId = ++store.installAttemptId
  setState({ installing: true, installError: null, installOutcome: null, progress: { stage: "downloading", downloadedBytes: 0, totalBytes: null, percent: 0 } })
  try {
    const outcome = await invoke<InstallUpdateOutcome>("download_and_install_update", {
      downloadUrl: cur.downloadUrl, version: cur.latestVersion, sha256SumsUrl: cur.sha256SumsUrl ?? null,
    })
    if (attemptId !== store.installAttemptId) return null
    if (outcome.action === "cancelled") {
      setState(IDLE_INSTALL)
      return null
    }
    setState({ installing: outcome.action === "restarting", installOutcome: outcome })
    return outcome
  } catch (err) {
    if (attemptId === store.installAttemptId) setState({ installing: false, progress: null, installError: toErrMsg(err) })
    return null
  }
}

export async function cancelAvailableUpdate(): Promise<boolean> {
  if (!store.state.installing || store.state.progress?.stage === "installing") return false
  const invoke = getTauriInvoke()
  if (invoke) {
    try {
      const cancelled = await invoke<boolean>("cancel_update_download")
      if (cancelled === false && store.state.progress?.stage === "installing") return false
    } catch { /* best-effort */ }
  }
  store.installAttemptId += 1
  setState(IDLE_INSTALL)
  return true
}

export const setUpdateModalOpen = (open: boolean) => setState({ modalOpen: open })
export const openUpdateModal = () => setState({ modalOpen: true, installError: null })
export const closeUpdateModal = () => setState({ modalOpen: false })
export const requestTrayUpdateCheck = () => setState({ pendingTrayCheckToken: store.state.pendingTrayCheckToken + 1 })
export function consumeTrayUpdateCheck(): boolean {
  if (store.state.pendingTrayCheckToken <= 0) return false
  setState({ pendingTrayCheckToken: 0 })
  return true
}
export const openUpdateReleasePage = () => openExternalUrl(store.state.update?.releaseUrl || RELEASES_PAGE_URL)
export const setAppUpdateStateForTests = (patch: Partial<AppUpdateStoreState>) => setState(patch)
export function resetAppUpdateStoreForTests() {
  Object.assign(store, { state: createInitialState(), checkPromise: null, installAttemptId: 0, backgroundStarted: false })
  emitChange()
}
export function useTrayCheckUpdateListener(onTrigger: () => void) {
  useEffect(() => {
    const listen = getTauriEventListen()
    if (typeof listen !== "function") return
    let unlisten: (() => void) | null = null
    let disposed = false
    void Promise.resolve(
      listen("studio://check-update", () => {
        if (disposed) return
        requestTrayUpdateCheck()
        onTrigger()
      }),
    ).then((fn) => {
      if (typeof fn !== "function") return
      if (disposed) fn()
      else unlisten = fn
    })
    return () => {
      disposed = true
      unlisten?.()
    }
  }, [onTrigger])
}

export function useAppUpdate() {
  const snapshot = useSyncExternalStore(subscribe, getSnapshot, getSnapshot)
  useEffect(() => { ensureBackgroundUpdaterStarted() }, [])
  return {
    ...snapshot, checkNow: checkAppUpdateNow, installAndRestart: installAvailableUpdate, cancelInstall: cancelAvailableUpdate,
    openModal: openUpdateModal, closeModal: closeUpdateModal, setModalOpen: setUpdateModalOpen, openReleasePage: openUpdateReleasePage,
  }
}

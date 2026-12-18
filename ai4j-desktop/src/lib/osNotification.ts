import { getTauriInvoke } from "@/lib/tauriBridge"

export interface OsNotificationPayload {
  title: string
  body: string
  onlyWhenHidden?: boolean
  desktopEnabled?: boolean
  browserPermission?: NotificationPermission | "unsupported"
  documentHidden?: boolean
}

export interface OsNotificationResult {
  channel: "tauri" | "browser" | "skipped"
  reason?: string
}

/**
 * Sends a high-priority blocker notification through the Tauri native notification bridge when the
 * desktop shell exposes it, falling back to the Web Notification API (only while the window is
 * hidden) for browser-hosted Studio.
 */
export async function dispatchOsNotification(payload: OsNotificationPayload): Promise<OsNotificationResult> {
  if (payload.desktopEnabled === false) return { channel: "skipped", reason: "disabled" }
  const title = (payload.title || "").trim()
  const body = (payload.body || "").trim().slice(0, 180)
  if (!title) return { channel: "skipped", reason: "emptyTitle" }
  const invoke = getTauriInvoke()
  if (invoke) {
    try {
      await invoke("plugin:notification|notify", { title, body })
      return { channel: "tauri" }
    } catch { /* plugin absent: fall through to web notification */ }
  }
  const hidden = payload.documentHidden ?? (typeof document !== "undefined" ? document.hidden : false)
  if (payload.onlyWhenHidden !== false && !hidden) return { channel: "skipped", reason: "visible" }
  const permission = payload.browserPermission ?? (typeof Notification === "undefined" ? "unsupported" : Notification.permission)
  if (permission !== "granted") return { channel: "skipped", reason: permission === "unsupported" ? "unsupported" : "permission" }
  if (typeof Notification === "undefined") return { channel: "skipped", reason: "unsupported" }
  try {
    const notif = new Notification(title, { body, icon: "/logo.svg" })
    notif.onclick = () => { window.focus(); notif.close() }
    return { channel: "browser" }
  } catch {
    return { channel: "skipped", reason: "error" }
  }
}

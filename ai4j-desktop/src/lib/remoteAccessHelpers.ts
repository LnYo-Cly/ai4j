import type { RemoteAccessStatus, RemotePairingCreateResponse } from "@/types"

export interface RemotePairingClient {
  getRemoteStatus: () => Promise<RemoteAccessStatus>
  updateRemoteConfig: (payload: { enabled?: boolean; publicUrl?: string; allowedHosts?: string[] }) => Promise<RemoteAccessStatus>
  createRemotePairing: (payload?: { ttlSeconds?: number; label?: string }) => Promise<RemotePairingCreateResponse>
}

export const DEFAULT_REMOTE_STATUS: RemoteAccessStatus = {
  enabled: false,
  bindHost: "127.0.0.1",
  port: 0,
  lanUrls: [],
  allowedHosts: [],
  pairingActive: false,
  pairedDeviceCount: 0,
}

export const REMOTE_STATUS_EVENT = "ai4j:remote-status-changed"

export function emitRemoteStatusChanged(status: RemoteAccessStatus): void {
  if (typeof window === "undefined" || typeof window.dispatchEvent !== "function") return
  try {
    const ev = typeof CustomEvent === "function"
      ? new CustomEvent<RemoteAccessStatus>(REMOTE_STATUS_EVENT, { detail: status })
      : typeof Event === "function"
        ? Object.assign(new Event(REMOTE_STATUS_EVENT), { detail: status })
        : null
    if (ev) window.dispatchEvent(ev)
  } catch {
    // Ignore non-browser test environments without CustomEvent/Event constructors
  }
}

export function isRemotePairingClient(candidate: unknown): candidate is RemotePairingClient {
  if (!candidate || typeof candidate !== "object") return false
  const c = candidate as Record<string, unknown>
  return (
    typeof c.getRemoteStatus === "function" &&
    typeof c.updateRemoteConfig === "function" &&
    typeof c.createRemotePairing === "function"
  )
}

export function formatPairingCountdown(ms: number): string {
  const s = Math.max(0, Math.ceil(ms / 1000))
  return `${String(Math.floor(s / 60)).padStart(2, "0")}:${String(s % 60).padStart(2, "0")}`
}

export function extractHostLabel(url?: string | null): string {
  const raw = (url || "").trim()
  if (!raw) return ""
  try {
    const parsed = new URL(raw)
    return parsed.host || raw.replace(/^https?:\/\//i, "").replace(/\/+$/, "")
  } catch {
    return raw.replace(/^https?:\/\//i, "").replace(/\/+$/, "")
  }
}

export function resolveActiveEndpoint(status: RemoteAccessStatus): {
  kind: "tunnel" | "lan" | "default"
  url: string | null
  host: string | null
} {
  const pub = (status.publicUrl || "").trim()
  if (pub) {
    return { kind: "tunnel", url: pub, host: extractHostLabel(pub) }
  }
  const primaryLan = status.lanUrls?.[0]?.trim()
  if (primaryLan) {
    return { kind: "lan", url: primaryLan, host: extractHostLabel(primaryLan) }
  }
  return { kind: "default", url: null, host: null }
}

export function describeImChannel(channelId: string): {
  nameKey: string | null
  fallbackName: string
  protocol: string | null
} {
  const lower = (channelId || "").toLowerCase()
  if (lower.includes("feishu") || lower.includes("lark")) {
    return { nameKey: "settingsView.remote.channelNameFeishu", fallbackName: channelId, protocol: "WS" }
  }
  if (lower.includes("dingtalk") || lower.includes("ding")) {
    return { nameKey: "settingsView.remote.channelNameDingtalk", fallbackName: channelId, protocol: "Stream" }
  }
  if (lower.includes("telegram") || lower.includes("tg")) {
    return { nameKey: "settingsView.remote.channelNameTelegram", fallbackName: channelId, protocol: "Polling" }
  }
  return { nameKey: null, fallbackName: channelId, protocol: null }
}

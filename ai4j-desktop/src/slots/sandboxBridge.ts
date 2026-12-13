import type { GuiPluginBundle, SessionSnapshot } from "@/types"

export const SANDBOX_BRIDGE_PROTOCOL = "ai4j.plugin.sandbox.v1"
export const SANDBOX_IFRAME_ATTR = "allow-scripts"

export const SUPPORTED_SANDBOX_CAPABILITIES = [
  "theme.read",
  "session.read",
  "ui.notify",
  "ui.resize",
  "shortcut.forward",
  "plugin.action",
] as const

export type SandboxCapability = (typeof SUPPORTED_SANDBOX_CAPABILITIES)[number]

const SUPPORTED_CAPABILITY_SET = new Set<string>(SUPPORTED_SANDBOX_CAPABILITIES)

export const FORBIDDEN_SANDBOX_CAPABILITIES = new Set<string>([
  "tauri.invoke",
  "tauri.ipc",
  "tauri.event",
  "host.token",
  "host.auth",
  "host.storage",
  "host.cookies",
  "host.eval",
  "host.dom",
  "shell.exec",
  "fs.read",
  "fs.write",
])

const SENSITIVE_QUERY_KEYS = new Set<string>([
  "token",
  "access_token",
  "auth",
  "authorization",
  "apikey",
  "api_key",
  "secret",
  "bearer",
  "session_token",
])

const LOOPBACK_HOSTS = new Set<string>(["127.0.0.1", "localhost", "::1", "[::1]"])

export const THEME_SYNC_CSS_TOKENS = [
  "--ai4j-surface-0",
  "--ai4j-surface-1",
  "--ai4j-surface-2",
  "--ai4j-surface-elevated",
  "--ai4j-text-primary",
  "--ai4j-text-secondary",
  "--ai4j-text-muted",
  "--ai4j-text-dim",
  "--ai4j-border-subtle",
  "--ai4j-border-default",
  "--ai4j-border-strong",
  "--ai4j-accent",
  "--ai4j-accent-soft",
  "--ai4j-accent-fg",
  "--ai4j-danger",
  "--ai4j-success",
  "--ai4j-warning",
  "--ai4j-font-sans",
  "--ai4j-font-mono",
  "--ai4j-radius-sm",
  "--ai4j-radius-md",
  "--ai4j-radius-lg",
] as const

const DEFAULT_LIGHT_TOKENS: Record<string, string> = {
  "--ai4j-surface-0": "#fafafa",
  "--ai4j-surface-1": "#f4f4f5",
  "--ai4j-surface-2": "#ebebee",
  "--ai4j-surface-elevated": "#ffffff",
  "--ai4j-text-primary": "#171717",
  "--ai4j-text-secondary": "#38383d",
  "--ai4j-text-muted": "#55555c",
  "--ai4j-text-dim": "#66666e",
  "--ai4j-border-subtle": "rgba(0, 0, 0, 0.055)",
  "--ai4j-border-default": "rgba(0, 0, 0, 0.09)",
  "--ai4j-border-strong": "rgba(0, 0, 0, 0.16)",
  "--ai4j-accent": "#0b69bd",
  "--ai4j-accent-soft": "#e6f4fe",
  "--ai4j-accent-fg": "#ffffff",
  "--ai4j-danger": "#ce2c31",
  "--ai4j-success": "#1c744d",
  "--ai4j-warning": "#985700",
}

const DEFAULT_DARK_TOKENS: Record<string, string> = {
  "--ai4j-surface-0": "#141415",
  "--ai4j-surface-1": "#19191b",
  "--ai4j-surface-2": "#202023",
  "--ai4j-surface-elevated": "#1c1c1f",
  "--ai4j-text-primary": "#ededed",
  "--ai4j-text-secondary": "#d0d0d6",
  "--ai4j-text-muted": "#a4a4ad",
  "--ai4j-text-dim": "#8d8d96",
  "--ai4j-border-subtle": "rgba(255, 255, 255, 0.06)",
  "--ai4j-border-default": "rgba(255, 255, 255, 0.10)",
  "--ai4j-border-strong": "rgba(255, 255, 255, 0.18)",
  "--ai4j-accent": "#3b9eff",
  "--ai4j-accent-soft": "#0d2847",
  "--ai4j-accent-fg": "#09090b",
  "--ai4j-danger": "#ff9592",
  "--ai4j-success": "#3dd68c",
  "--ai4j-warning": "#ffca16",
}

export interface SandboxThemePayload {
  mode: "light" | "dark"
  density: "compact" | "comfortable"
  reduceMotion: boolean
  tokens: Record<string, string>
}

export interface ForwardedSandboxShortcut {
  kind: "command-palette" | "escape"
  key: "k" | "Escape"
  ctrlKey: boolean
  metaKey: boolean
}

export type HostToSandboxMessage =
  | {
      protocol: typeof SANDBOX_BRIDGE_PROTOCOL
      type: "host.init"
      pluginId: string
      slotId: string
      allowedCapabilities: SandboxCapability[]
      theme: SandboxThemePayload
    }
  | {
      protocol: typeof SANDBOX_BRIDGE_PROTOCOL
      type: "theme.sync"
      pluginId: string
      theme: SandboxThemePayload
    }
  | {
      protocol: typeof SANDBOX_BRIDGE_PROTOCOL
      type: "capability.response"
      pluginId: string
      requestId: string
      ok: boolean
      result?: unknown
      error?: { code: string; message: string }
    }

export type SandboxToHostMessage =
  | { protocol: typeof SANDBOX_BRIDGE_PROTOCOL; type: "plugin.ready"; pluginId: string }
  | {
      protocol: typeof SANDBOX_BRIDGE_PROTOCOL
      type: "capability.request"
      pluginId: string
      requestId: string
      capability: string
      payload?: Record<string, unknown>
    }
  | {
      protocol: typeof SANDBOX_BRIDGE_PROTOCOL
      type: "shortcut.keydown"
      pluginId: string
      key: string
      metaKey?: boolean
      ctrlKey?: boolean
      shiftKey?: boolean
      altKey?: boolean
    }

export interface CapabilityCheckResult {
  allowed: boolean
  code?: "FORBIDDEN_CAPABILITY" | "UNSUPPORTED_CAPABILITY" | "CAPABILITY_DENIED"
  reason?: string
}

export interface SandboxBridgeContext {
  pluginId: string
  slotId: string
  allowedCapabilities: ReadonlySet<SandboxCapability>
  expectedSource?: unknown
  postToFrame: (message: HostToSandboxMessage) => void
  getTheme: () => SandboxThemePayload
  getSession?: () => SessionSnapshot | null | undefined
  onNotify?: (message: string) => void
  onResize?: (heightPx: number) => void
  onAction?: (action: string, payload?: Record<string, unknown>) => unknown
  onShortcut?: (shortcut: ForwardedSandboxShortcut) => void
  targetWindow?: EventTarget | null
}

export interface SandboxBridgeDispatchResult {
  handled: boolean
  accepted: boolean
  code?: string
  forwardedShortcut?: ForwardedSandboxShortcut
  response?: HostToSandboxMessage
}

export function resolveAllowedCapabilities(
  input?:
    | readonly string[]
    | Pick<GuiPluginBundle, "capabilities" | "permissions" | "manifest">
    | null,
): SandboxCapability[] {
  if (!input) return []
  let rawList: unknown[]
  if (Array.isArray(input)) {
    rawList = [...input]
  } else {
    const bundle = input as Pick<GuiPluginBundle, "capabilities" | "permissions" | "manifest">
    rawList = [
      ...(Array.isArray(bundle.capabilities) ? bundle.capabilities : []),
      ...(Array.isArray(bundle.permissions) ? bundle.permissions : []),
      ...(Array.isArray(bundle.manifest?.capabilities) ? bundle.manifest.capabilities : []),
      ...(Array.isArray(bundle.manifest?.permissions) ? bundle.manifest.permissions : []),
    ]
  }

  const out: SandboxCapability[] = []
  const seen = new Set<string>()
  for (const item of rawList) {
    if (typeof item !== "string") continue
    const normalized = item.trim().toLowerCase()
    if (!normalized || seen.has(normalized)) continue
    if (FORBIDDEN_SANDBOX_CAPABILITIES.has(normalized)) continue
    if (!SUPPORTED_CAPABILITY_SET.has(normalized)) continue
    seen.add(normalized)
    out.push(normalized as SandboxCapability)
  }
  return out
}

export function isCapabilityAllowed(
  capability: string,
  allowed: ReadonlySet<string> | readonly string[],
): CapabilityCheckResult {
  const normalized = (capability || "").trim().toLowerCase()
  if (!normalized) {
    return { allowed: false, code: "CAPABILITY_DENIED", reason: "Empty capability name" }
  }
  if (FORBIDDEN_SANDBOX_CAPABILITIES.has(normalized)) {
    return {
      allowed: false,
      code: "FORBIDDEN_CAPABILITY",
      reason: `Capability '${normalized}' is permanently forbidden inside plugin sandboxes`,
    }
  }
  if (!SUPPORTED_CAPABILITY_SET.has(normalized)) {
    return {
      allowed: false,
      code: "UNSUPPORTED_CAPABILITY",
      reason: `Capability '${normalized}' is not a supported sandbox capability`,
    }
  }
  const has = Array.isArray(allowed) ? allowed.includes(normalized) : (allowed as ReadonlySet<string>).has(normalized)
  if (!has) {
    return {
      allowed: false,
      code: "CAPABILITY_DENIED",
      reason: `Capability '${normalized}' is not declared in plugin manifest allowlist`,
    }
  }
  return { allowed: true }
}

export function sanitizeSandboxPluginUrl(rawUrl: string, updatedAt?: number): string | null {
  const trimmed = (rawUrl || "").trim()
  if (!trimmed || /[\u0000-\u001F\u007F]/.test(trimmed)) return null
  if (trimmed.startsWith("//")) return null

  const isRelative = trimmed.startsWith("/")
  if (!isRelative && !/^http:\/\//i.test(trimmed)) {
    return null
  }

  let parsed: URL
  try {
    parsed = isRelative ? new URL(trimmed, "http://127.0.0.1") : new URL(trimmed)
  } catch {
    return null
  }

  if (parsed.protocol !== "http:") return null
  if (!isRelative && !LOOPBACK_HOSTS.has(parsed.hostname.toLowerCase())) {
    return null
  }

  const keysToStrip: string[] = []
  parsed.searchParams.forEach((_val, key) => {
    if (SENSITIVE_QUERY_KEYS.has(key.trim().toLowerCase())) {
      keysToStrip.push(key)
    }
  })
  for (const key of keysToStrip) {
    parsed.searchParams.delete(key)
  }

  if (typeof updatedAt === "number" && Number.isFinite(updatedAt) && updatedAt > 0) {
    parsed.searchParams.set("v", String(Math.floor(updatedAt)))
  }

  const query = parsed.searchParams.toString()
  const suffix = `${parsed.pathname}${query ? `?${query}` : ""}${parsed.hash}`
  return isRelative ? suffix : `${parsed.origin}${suffix}`
}

const PLUGIN_ASSET_PATH_RE = /^(?:\/api)?\/plugins\/[^/]+\/assets\//i

function parseSafeSandboxUrl(rawUrl: string, updatedAt?: number): { parsed: URL; isRelative: boolean } | null {
  const safe = sanitizeSandboxPluginUrl(rawUrl, updatedAt)
  if (!safe) return null
  const isRelative = safe.startsWith("/")
  try { return { parsed: isRelative ? new URL(safe, "http://127.0.0.1") : new URL(safe), isRelative } } catch { return null }
}

export function isPluginAssetUrl(rawUrl: string): boolean {
  const info = parseSafeSandboxUrl(rawUrl)
  return Boolean(info && PLUGIN_ASSET_PATH_RE.test(info.parsed.pathname))
}

export function hasSandboxAssetTicket(rawUrl: string): boolean {
  const info = parseSafeSandboxUrl(rawUrl)
  return Boolean(info && (info.parsed.searchParams.get("assetTicket") || "").trim())
}

export function appendSandboxAssetTicket(rawUrl: string, assetTicket: string, updatedAt?: number): string | null {
  const cleaned = (assetTicket || "").trim()
  if (!cleaned || /[\u0000-\u001F\u007F\s]/.test(cleaned)) return null
  const info = parseSafeSandboxUrl(rawUrl, updatedAt)
  if (!info) return null
  info.parsed.searchParams.set("assetTicket", cleaned)
  const query = info.parsed.searchParams.toString()
  const suffix = `${info.parsed.pathname}${query ? `?${query}` : ""}${info.parsed.hash}`
  return info.isRelative ? suffix : `${info.parsed.origin}${suffix}`
}

export function collectHostThemePayload(doc?: Document | null): SandboxThemePayload {
  const targetDoc = doc !== undefined ? doc : typeof document !== "undefined" ? document : null
  const root = targetDoc?.documentElement ?? null
  const mode: "light" | "dark" =
    root?.dataset?.mode === "dark" || root?.classList?.contains("dark") ? "dark" : "light"
  const density: "compact" | "comfortable" =
    root?.dataset?.density === "comfortable" ? "comfortable" : "compact"
  const reduceMotion = root?.dataset?.reduceMotion === "true"

  const defaults = mode === "dark" ? DEFAULT_DARK_TOKENS : DEFAULT_LIGHT_TOKENS
  const computed =
    root && typeof window !== "undefined" && typeof window.getComputedStyle === "function"
      ? window.getComputedStyle(root)
      : null

  const tokens: Record<string, string> = {}
  for (const name of THEME_SYNC_CSS_TOKENS) {
    const inlineVal = root?.style?.getPropertyValue?.(name)?.trim() || ""
    const computedVal = computed?.getPropertyValue?.(name)?.trim() || ""
    const resolved = inlineVal || computedVal || defaults[name] || ""
    if (resolved) tokens[name] = resolved
  }

  return { mode, density, reduceMotion, tokens }
}

export function buildHostInitMessage(
  pluginId: string,
  slotId: string,
  allowedCapabilities: readonly SandboxCapability[],
  theme: SandboxThemePayload,
): HostToSandboxMessage {
  return {
    protocol: SANDBOX_BRIDGE_PROTOCOL,
    type: "host.init",
    pluginId,
    slotId,
    allowedCapabilities: [...allowedCapabilities],
    theme,
  }
}

export function buildThemeSyncMessage(
  pluginId: string,
  theme: SandboxThemePayload,
): HostToSandboxMessage {
  return {
    protocol: SANDBOX_BRIDGE_PROTOCOL,
    type: "theme.sync",
    pluginId,
    theme,
  }
}

export function parseForwardedShortcut(input: {
  key?: unknown
  metaKey?: unknown
  ctrlKey?: unknown
  shiftKey?: unknown
  altKey?: unknown
}): ForwardedSandboxShortcut | null {
  if (typeof input.key !== "string") return null
  const key = input.key
  const metaKey = Boolean(input.metaKey)
  const ctrlKey = Boolean(input.ctrlKey)
  const altKey = Boolean(input.altKey)
  const shiftKey = Boolean(input.shiftKey)

  if (key.toLowerCase() === "k" && (metaKey || ctrlKey) && !altKey && !shiftKey) {
    return { kind: "command-palette", key: "k", ctrlKey, metaKey }
  }
  if (key === "Escape" && !metaKey && !ctrlKey && !altKey) {
    return { kind: "escape", key: "Escape", ctrlKey: false, metaKey: false }
  }
  return null
}

export function dispatchForwardedHostShortcut(
  shortcut: ForwardedSandboxShortcut,
  targetWindow?: EventTarget | null,
): boolean {
  const win = targetWindow !== undefined ? targetWindow : typeof window !== "undefined" ? window : null
  if (!win || typeof win.dispatchEvent !== "function") return false
  const EventCtor =
    typeof KeyboardEvent === "function"
      ? KeyboardEvent
      : typeof CustomEvent === "function"
        ? null
        : null
  if (EventCtor) {
    win.dispatchEvent(
      new EventCtor("keydown", {
        key: shortcut.key,
        ctrlKey: shortcut.ctrlKey,
        metaKey: shortcut.metaKey,
        bubbles: true,
        cancelable: true,
      }),
    )
    return true
  }
  const synthetic = Object.assign(new Event("keydown", { bubbles: true, cancelable: true }), {
    key: shortcut.key,
    ctrlKey: shortcut.ctrlKey,
    metaKey: shortcut.metaKey,
    altKey: false,
    shiftKey: false,
  })
  win.dispatchEvent(synthetic)
  return true
}

export function sanitizeSessionForSandbox(session?: SessionSnapshot | null): Record<string, unknown> {
  if (!session) return { connected: false }
  return {
    connected: Boolean(session.configured),
    workspaceName: session.workspaceName || "",
    mode: session.mode || "standard",
    planMode: Boolean(session.planMode),
    busy: Boolean(session.busy),
    model: session.model || "",
    modifiedFileCount: Array.isArray(session.modifiedFiles) ? session.modifiedFiles.length : 0,
  }
}

function isPlainRecord(val: unknown): val is Record<string, unknown> {
  return typeof val === "object" && val !== null && !Array.isArray(val)
}

function clampFrameHeight(raw: unknown): number | null {
  if (typeof raw !== "number" || !Number.isFinite(raw)) return null
  return Math.max(120, Math.min(2000, Math.round(raw)))
}

export function handleSandboxBridgeMessage(
  ctx: SandboxBridgeContext,
  rawData: unknown,
  eventSource?: unknown,
): SandboxBridgeDispatchResult {
  if (ctx.expectedSource !== undefined && eventSource !== ctx.expectedSource) {
    return { handled: false, accepted: false, code: "SOURCE_MISMATCH" }
  }
  if (!isPlainRecord(rawData) || rawData.protocol !== SANDBOX_BRIDGE_PROTOCOL) {
    return { handled: false, accepted: false, code: "INVALID_PROTOCOL" }
  }
  if (typeof rawData.pluginId !== "string" || rawData.pluginId !== ctx.pluginId) {
    return { handled: false, accepted: false, code: "PLUGIN_MISMATCH" }
  }

  const type = typeof rawData.type === "string" ? rawData.type : ""

  if (type === "plugin.ready") {
    const theme = ctx.getTheme()
    const initMsg = buildHostInitMessage(
      ctx.pluginId,
      ctx.slotId,
      Array.from(ctx.allowedCapabilities),
      theme,
    )
    ctx.postToFrame(initMsg)
    return { handled: true, accepted: true, response: initMsg }
  }

  if (type === "shortcut.keydown") {
    const shortcut = parseForwardedShortcut(rawData)
    if (!shortcut) {
      return { handled: true, accepted: false, code: "SHORTCUT_DENIED" }
    }
    ctx.onShortcut?.(shortcut)
    dispatchForwardedHostShortcut(shortcut, ctx.targetWindow)
    return { handled: true, accepted: true, forwardedShortcut: shortcut }
  }

  if (type !== "capability.request") {
    return { handled: true, accepted: false, code: "UNKNOWN_MESSAGE_TYPE" }
  }

  const requestId = typeof rawData.requestId === "string" ? rawData.requestId.trim() : ""
  const capability = typeof rawData.capability === "string" ? rawData.capability.trim() : ""
  const payload = isPlainRecord(rawData.payload) ? rawData.payload : {}

  const reply = (
    ok: boolean,
    body: { result?: unknown; error?: { code: string; message: string } },
  ): SandboxBridgeDispatchResult => {
    const response: HostToSandboxMessage = {
      protocol: SANDBOX_BRIDGE_PROTOCOL,
      type: "capability.response",
      pluginId: ctx.pluginId,
      requestId: requestId || "invalid",
      ok,
      ...body,
    }
    ctx.postToFrame(response)
    return { handled: true, accepted: ok, code: body.error?.code, response }
  }

  if (!requestId) {
    return reply(false, { error: { code: "INVALID_REQUEST", message: "Missing requestId" } })
  }

  const check = isCapabilityAllowed(capability, ctx.allowedCapabilities)
  if (!check.allowed) {
    return reply(false, {
      error: {
        code: check.code ?? "CAPABILITY_DENIED",
        message: check.reason ?? `Capability '${capability}' denied`,
      },
    })
  }

  const cap = capability.toLowerCase() as SandboxCapability
  if (cap === "theme.read") {
    return reply(true, { result: ctx.getTheme() })
  }
  if (cap === "session.read") {
    return reply(true, { result: sanitizeSessionForSandbox(ctx.getSession?.()) })
  }
  if (cap === "ui.notify") {
    const message = typeof payload.message === "string" ? payload.message.trim().slice(0, 240) : ""
    if (!message) {
      return reply(false, { error: { code: "INVALID_PAYLOAD", message: "Notification message is required" } })
    }
    ctx.onNotify?.(message)
    return reply(true, { result: { notified: true } })
  }
  if (cap === "ui.resize") {
    const height = clampFrameHeight(payload.height)
    if (height === null) {
      return reply(false, { error: { code: "INVALID_PAYLOAD", message: "Numeric height is required" } })
    }
    ctx.onResize?.(height)
    return reply(true, { result: { height } })
  }
  if (cap === "shortcut.forward") {
    const shortcut = parseForwardedShortcut(payload)
    if (!shortcut) {
      return reply(false, { error: { code: "SHORTCUT_DENIED", message: "Shortcut is not allowlisted" } })
    }
    ctx.onShortcut?.(shortcut)
    dispatchForwardedHostShortcut(shortcut, ctx.targetWindow)
    return reply(true, { result: { forwarded: shortcut.kind } })
  }
  if (cap === "plugin.action") {
    const action = typeof payload.action === "string" ? payload.action.trim() : ""
    if (!action) {
      return reply(false, { error: { code: "INVALID_PAYLOAD", message: "Action name is required" } })
    }
    const actionData = isPlainRecord(payload.data) ? payload.data : undefined
    const res = ctx.onAction ? ctx.onAction(action, actionData) : { accepted: true, action }
    return reply(true, { result: res ?? { accepted: true, action } })
  }

  return reply(false, { error: { code: "CAPABILITY_DENIED", message: `Unhandled capability '${capability}'` } })
}

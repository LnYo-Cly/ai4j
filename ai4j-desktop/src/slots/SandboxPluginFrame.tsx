import { AlertTriangle, PauseCircle, Play, Shield } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from "react"
import { cn } from "@/lib/utils"
import {
  buildHostInitMessage,
  buildThemeSyncMessage,
  collectHostThemePayload,
  handleSandboxBridgeMessage,
  resolveAllowedCapabilities,
  SANDBOX_IFRAME_ATTR,
  sanitizeSandboxPluginUrl,
  type ForwardedSandboxShortcut,
  type HostToSandboxMessage,
  type SandboxCapability,
} from "@/slots/sandboxBridge"
import { sandboxIframeLru, type SandboxIframeLruManager } from "@/slots/sandboxLru"
import type { SessionSnapshot } from "@/types"

export interface SandboxPluginFrameProps {
  pluginId: string
  slotId: string
  frameKey?: string
  title: string
  entryUrl: string
  updatedAt?: number
  allowedCapabilities?: readonly string[]
  session?: SessionSnapshot | null
  lruManager?: SandboxIframeLruManager
  initialHeight?: number
  onNotify?: (message: string) => void
  onAction?: (action: string, payload?: Record<string, unknown>) => unknown
  onShortcut?: (shortcut: ForwardedSandboxShortcut) => void
  onDisablePlugin?: (pluginId: string) => void
  className?: string
}

export function SandboxPluginFrame({
  pluginId,
  slotId,
  frameKey,
  title,
  entryUrl,
  updatedAt,
  allowedCapabilities,
  session,
  lruManager = sandboxIframeLru,
  initialHeight = 360,
  onNotify,
  onAction,
  onShortcut,
  onDisablePlugin,
  className,
}: SandboxPluginFrameProps) {
  const effectiveKey = frameKey || `${pluginId}:${slotId}`
  const iframeRef = useRef<HTMLIFrameElement | null>(null)
  const [frameHeight, setFrameHeight] = useState(initialHeight)

  const safeUrl = useMemo(() => sanitizeSandboxPluginUrl(entryUrl, updatedAt), [entryUrl, updatedAt])
  const resolvedCaps = useMemo<SandboxCapability[]>(
    () => resolveAllowedCapabilities(allowedCapabilities),
    [allowedCapabilities],
  )
  const allowedSet = useMemo(() => new Set<SandboxCapability>(resolvedCaps), [resolvedCaps])

  const lruSnapshot = useSyncExternalStore(lruManager.subscribe, lruManager.getSnapshot, lruManager.getSnapshot)
  const lruEntry = lruSnapshot.entries[effectiveKey]
  const isHibernated = lruEntry?.state === "hibernated"

  useEffect(() => {
    if (!safeUrl) return
    if (lruManager.getStatus(effectiveKey) !== "hibernated") {
      lruManager.touch(effectiveKey, { pluginId, title })
    }
  }, [effectiveKey, lruManager, pluginId, safeUrl, title])

  const latestRef = useRef({ session, onNotify, onAction, onShortcut, allowedSet })
  latestRef.current = { session, onNotify, onAction, onShortcut, allowedSet }

  const postToFrame = useCallback((message: HostToSandboxMessage) => {
    const win = iframeRef.current?.contentWindow
    if (!win || typeof win.postMessage !== "function") return
    try {
      // Sandboxed iframe without allow-same-origin has an opaque ("null") origin.
      // Never send secrets/tokens over this bridge — only theme tokens & allowlisted results.
      win.postMessage(message, "*")
    } catch {
      // ignore detached iframe errors
    }
  }, [])

  const pushInitAndTheme = useCallback(() => {
    const theme = collectHostThemePayload()
    postToFrame(buildHostInitMessage(pluginId, slotId, resolvedCaps, theme))
  }, [pluginId, postToFrame, resolvedCaps, slotId])

  const pushThemeSync = useCallback(() => {
    const theme = collectHostThemePayload()
    postToFrame(buildThemeSyncMessage(pluginId, theme))
  }, [pluginId, postToFrame])

  useEffect(() => {
    if (!safeUrl || isHibernated || typeof window === "undefined") return
    const onMessage = (event: MessageEvent) => {
      const targetWin = iframeRef.current?.contentWindow
      if (!targetWin || event.source !== targetWin) return
      handleSandboxBridgeMessage(
        {
          pluginId,
          slotId,
          allowedCapabilities: latestRef.current.allowedSet,
          expectedSource: targetWin,
          postToFrame,
          getTheme: () => collectHostThemePayload(),
          getSession: () => latestRef.current.session,
          onNotify: (msg) => latestRef.current.onNotify?.(msg),
          onResize: (h) => setFrameHeight(h),
          onAction: (action, payload) => latestRef.current.onAction?.(action, payload),
          onShortcut: (shortcut) => latestRef.current.onShortcut?.(shortcut),
        },
        event.data,
        event.source,
      )
    }
    window.addEventListener("message", onMessage)
    return () => window.removeEventListener("message", onMessage)
  }, [isHibernated, pluginId, postToFrame, safeUrl, slotId])

  useEffect(() => {
    if (!safeUrl || isHibernated || typeof document === "undefined" || typeof MutationObserver === "undefined") {
      return
    }
    const observer = new MutationObserver(() => {
      pushThemeSync()
    })
    observer.observe(document.documentElement, {
      attributes: true,
      attributeFilter: ["class", "data-mode", "data-density", "data-reduce-motion", "style"],
    })
    return () => observer.disconnect()
  }, [isHibernated, pushThemeSync, safeUrl])

  if (!safeUrl) {
    return (
      <div
        data-testid="sandbox-plugin-blocked"
        data-plugin-id={pluginId}
        className={cn(
          "flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-200/80 bg-rose-50/70 px-3 py-2.5 text-[13px] text-rose-800 dark:border-rose-900/70 dark:bg-rose-500/12 dark:text-rose-200",
          className,
        )}
      >
        <div className="flex min-w-0 items-center gap-2">
          <AlertTriangle className="h-4 w-4 shrink-0 text-rose-500" />
          <div className="min-w-0">
            <div className="truncate font-medium">{title}</div>
            <div className="truncate opacity-80">Blocked unsafe plugin entry URL ({pluginId})</div>
          </div>
        </div>
        {onDisablePlugin && (
          <button
            type="button"
            onClick={() => onDisablePlugin(pluginId)}
            className="shrink-0 cursor-pointer rounded-md bg-rose-600 px-2.5 py-1 text-[13px] font-medium text-white hover:bg-rose-700"
          >
            停用插件
          </button>
        )}
      </div>
    )
  }

  if (isHibernated) {
    return (
      <div
        data-testid="sandbox-plugin-hibernated"
        data-plugin-id={pluginId}
        data-frame-key={effectiveKey}
        className={cn(
          "flex flex-col items-center justify-center gap-3 rounded-xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-4 py-8 text-center",
          className,
        )}
      >
        <PauseCircle className="h-6 w-6 text-[var(--ai4j-text-dim)]" />
        <div className="space-y-1">
          <div className="text-sm font-medium text-[var(--ai4j-text-primary)]">{title}</div>
          <div className="text-[13px] text-[var(--ai4j-text-muted)]">
            已休眠释放内存（活跃沙箱上限 {lruSnapshot.maxActive}）
          </div>
        </div>
        <button
          type="button"
          data-testid="sandbox-plugin-wake-btn"
          onClick={() => lruManager.wake(effectiveKey, { pluginId, title })}
          className="inline-flex cursor-pointer items-center gap-1.5 rounded-lg bg-[var(--ai4j-accent)] px-3 py-1.5 text-[13px] font-medium text-[var(--ai4j-accent-fg)] shadow-xs transition-opacity hover:opacity-90"
        >
          <Play className="h-3.5 w-3.5" />
          <span>唤醒插件</span>
        </button>
      </div>
    )
  }

  return (
    <div
      data-testid="sandbox-plugin-frame"
      data-plugin-id={pluginId}
      data-frame-key={effectiveKey}
      className={cn("flex min-h-0 flex-col gap-1.5", className)}
    >
      <div className="flex items-center justify-between gap-2 px-1 text-[13px] text-[var(--ai4j-text-muted)]">
        <div className="flex min-w-0 items-center gap-1.5">
          <Shield className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
          <span className="truncate font-medium text-[var(--ai4j-text-secondary)]">{title}</span>
        </div>
        <button
          type="button"
          data-testid="sandbox-plugin-hibernate-btn"
          onClick={() => lruManager.hibernate(effectiveKey)}
          className="shrink-0 cursor-pointer rounded px-1.5 py-0.5 text-[13px] text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
        >
          休眠
        </button>
      </div>
      <iframe
        ref={iframeRef}
        data-testid="sandbox-plugin-iframe"
        data-plugin-id={pluginId}
        data-slot-id={slotId}
        title={title}
        src={safeUrl}
        sandbox={SANDBOX_IFRAME_ATTR}
        referrerPolicy="no-referrer"
        loading="lazy"
        style={{ height: `${frameHeight}px` }}
        className="w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)]"
        onLoad={pushInitAndTheme}
      />
    </div>
  )
}

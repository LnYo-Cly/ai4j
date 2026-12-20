import { Download, Hand, Play, RefreshCw, Send } from "lucide-react"
import type React from "react"
import { useCallback, useEffect, useMemo, useState } from "react"
import {
  createDaSessionClient,
  readDaSessionError,
  type DaSessionInputEvent,
  type DaSessionStatus,
  type DaSessionSummary,
  type DaSessionTransportClient,
} from "@/api/daSessionClient"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogTitle } from "@/components/ui/dialog"
import i18n from "@/i18n"
import { getDaSessionCopy, type DaSessionLocale } from "@/i18n/daSessionLocales"
import { subscribeDaSessionFocus, takePendingDaSessionFocus } from "@/lib/daSessionFocus"
import { cn } from "@/lib/utils"

const LIST_POLL_MS = 5000
const STATUS_POLL_MS = 2000
const FRAME_POLL_MS = 1500
const MAX_STEPS = 50

export interface DaLiveSessionPaneProps {
  /** Daemon transport (`DesktopDaemonClient`); the preview-bridge token never reaches this surface. */
  client: DaSessionTransportClient
}

interface DaSessionStep {
  label: string
  status?: string
}

function isAbortError(err: unknown): boolean {
  return err instanceof Error && err.name === "AbortError"
}

function extractSteps(meta: Record<string, unknown> | null | undefined): DaSessionStep[] {
  const raw = meta?.steps ?? meta?.step_list
  if (!Array.isArray(raw)) return []
  return raw.slice(0, MAX_STEPS).map((item, idx) => {
    if (typeof item === "string") return { label: item }
    const rec = (item ?? {}) as Record<string, unknown>
    const label = String(rec.title ?? rec.name ?? rec.action ?? rec.step ?? `step ${idx + 1}`)
    const status = typeof rec.status === "string" ? rec.status : undefined
    return status ? { label, status } : { label }
  })
}

export function DaLiveSessionPane({ client }: DaLiveSessionPaneProps) {
  const api = useMemo(() => createDaSessionClient(client), [client])
  const locale: DaSessionLocale = (i18n.language || "").toLowerCase().startsWith("en") ? "en" : "zh-CN"
  const copy = getDaSessionCopy(locale)

  const [sessions, setSessions] = useState<DaSessionSummary[]>([])
  const [selectedId, setSelectedId] = useState<string | null>(() => takePendingDaSessionFocus())
  const [status, setStatus] = useState<DaSessionStatus | null>(null)
  const [frameSrc, setFrameSrc] = useState<string | null>(null)
  const [frameMeta, setFrameMeta] = useState<Record<string, unknown> | null>(null)
  const [frameMissing, setFrameMissing] = useState(false)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const [notice, setNotice] = useState<string | null>(null)
  const [busy, setBusy] = useState<string | null>(null)
  const [exportPath, setExportPath] = useState("")
  const [keyText, setKeyText] = useState("")
  const [stepsOpen, setStepsOpen] = useState(false)
  const [takeoverConfirmOpen, setTakeoverConfirmOpen] = useState(false)
  const [overwriteConfirmOpen, setOverwriteConfirmOpen] = useState(false)

  useEffect(
    () =>
      subscribeDaSessionFocus((id) => {
        setSelectedId(id)
        takePendingDaSessionFocus()
      }),
    [],
  )

  const refreshList = useCallback(
    async (signal?: AbortSignal) => {
      try {
        const res = await api.list(signal)
        const list = Array.isArray(res.sessions) ? res.sessions.filter((s) => Boolean(s?.session_id)) : []
        setSessions(list)
        setError(null)
        setSelectedId((prev) => prev ?? list[0]?.session_id ?? null)
      } catch (err) {
        if (!isAbortError(err)) setError(readDaSessionError(err).message)
      } finally {
        setLoading(false)
      }
    },
    [api],
  )

  useEffect(() => {
    const controller = new AbortController()
    void refreshList(controller.signal)
    if (typeof window === "undefined") return () => controller.abort()
    const timer = window.setInterval(() => void refreshList(controller.signal), LIST_POLL_MS)
    return () => {
      controller.abort()
      window.clearInterval(timer)
    }
  }, [refreshList])

  useEffect(() => {
    if (!selectedId) {
      setStatus(null)
      return
    }
    const controller = new AbortController()
    let cancelled = false
    const load = async () => {
      try {
        const res = await api.status(selectedId, controller.signal)
        if (!cancelled) setStatus(res)
      } catch (err) {
        if (!cancelled && !isAbortError(err)) setError(readDaSessionError(err).message)
      }
    }
    void load()
    if (typeof window === "undefined") return () => { cancelled = true; controller.abort() }
    const timer = window.setInterval(() => void load(), STATUS_POLL_MS)
    return () => {
      cancelled = true
      controller.abort()
      window.clearInterval(timer)
    }
  }, [api, selectedId])

  useEffect(() => {
    if (!selectedId) {
      setFrameSrc(null)
      setFrameMeta(null)
      setFrameMissing(false)
      return
    }
    const controller = new AbortController()
    let cancelled = false
    const load = async () => {
      try {
        const res = await api.frame(selectedId, controller.signal)
        if (cancelled) return
        const b64 = res.png_base64 || ""
        setFrameSrc(b64 ? `data:${res.content_type || "image/png"};base64,${b64}` : null)
        setFrameMeta(res.meta ?? null)
        setFrameMissing(false)
      } catch (err) {
        if (cancelled || isAbortError(err)) return
        setFrameSrc(null)
        setFrameMissing(true)
        try {
          const preview = await api.preview(selectedId, controller.signal)
          if (!cancelled) setFrameMeta(preview.meta ?? null)
        } catch {
          // preview metadata is best-effort once the frame is unavailable
        }
      }
    }
    void load()
    if (typeof window === "undefined") return () => { cancelled = true; controller.abort() }
    const timer = window.setInterval(() => void load(), FRAME_POLL_MS)
    return () => {
      cancelled = true
      controller.abort()
      window.clearInterval(timer)
    }
  }, [api, selectedId])

  const runAction = useCallback(async (key: string, fn: () => Promise<void>) => {
    setBusy(key)
    try {
      await fn()
      setError(null)
    } catch (err) {
      setError(readDaSessionError(err).message)
    } finally {
      setBusy(null)
    }
  }, [])

  const paused = status?.paused_for_human === true
  const attached = status?.bridge_attached === true
  const steps = useMemo(() => extractSteps(frameMeta), [frameMeta])

  const forwardInput = useCallback(
    (event: DaSessionInputEvent) => {
      if (!selectedId) return
      if (!paused) {
        setNotice(copy.inputLockedHint)
        return
      }
      void runAction("input", async () => {
        await api.forwardInput(selectedId, event)
      })
    },
    [api, copy.inputLockedHint, paused, runAction, selectedId],
  )

  const handleFrameClick = (ev: React.MouseEvent<HTMLImageElement>) => {
    if (!paused) {
      setNotice(copy.inputLockedHint)
      return
    }
    const rect = ev.currentTarget.getBoundingClientRect()
    const naturalWidth = ev.currentTarget.naturalWidth || rect.width || 1
    const naturalHeight = ev.currentTarget.naturalHeight || rect.height || 1
    const scaleX = naturalWidth / (rect.width || naturalWidth)
    const scaleY = naturalHeight / (rect.height || naturalHeight)
    forwardInput({
      type: "mouse",
      x: Math.round((ev.clientX - rect.left) * scaleX),
      y: Math.round((ev.clientY - rect.top) * scaleY),
    })
  }

  const handleSendKey = () => {
    const key = keyText.trim()
    if (!key) return
    setKeyText("")
    forwardInput({ type: "key", key })
  }

  const handleStartBridge = () => {
    if (!selectedId) return
    void runAction("start", async () => {
      const res = await api.startBridge(selectedId)
      setStatus(res)
      setNotice(copy.bridgeStarted)
    })
  }

  const handleTakeover = () => {
    if (!selectedId) return
    void runAction("pause", async () => {
      const res = await api.pause(selectedId)
      setStatus(res)
      setTakeoverConfirmOpen(false)
      setNotice(copy.takeoverNotice)
    })
  }

  const handleHandBack = () => {
    if (!selectedId) return
    void runAction("resume", async () => {
      const res = await api.resume(selectedId)
      setStatus(res)
      setNotice(copy.handBackNotice)
    })
  }

  const handleExport = (overwrite: boolean) => {
    if (!selectedId) return
    void runAction("export", async () => {
      try {
        const res = await api.exportSession(selectedId, { path: exportPath, overwrite })
        setOverwriteConfirmOpen(false)
        setNotice(copy.exportDone(res.path ?? exportPath))
      } catch (err) {
        const info = readDaSessionError(err)
        if (info.status === 409 && info.errorCode === "EXPORT_TARGET_EXISTS") {
          setOverwriteConfirmOpen(true)
          return
        }
        throw err
      }
    })
  }

  const connectionLabel = attached ? copy.statusAttached : copy.statusDetached
  const driveLabel = paused ? copy.statusPaused : copy.statusAgentDriving

  return (
    <div data-testid="da-live-session-pane" className="flex h-full min-h-0 flex-col overflow-hidden text-[13px] text-[var(--ai4j-text-secondary)]">
      <div className="flex flex-wrap items-center gap-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
        <span data-testid="da-session-connection" className={cn("inline-flex items-center gap-1.5 rounded-full px-2 py-0.5 text-xs", attached ? "bg-[var(--ai4j-success)]/12 text-[var(--ai4j-success)]" : "bg-[var(--ai4j-alpha-subtle)] text-[var(--ai4j-text-muted)]")}>
          <span className="h-1.5 w-1.5 rounded-full bg-current" />
          {connectionLabel}
        </span>
        <span data-testid="da-session-drive" className={cn("rounded-full px-2 py-0.5 text-xs", paused ? "bg-amber-500/12 text-[var(--ai4j-warning)]" : "bg-[var(--ai4j-alpha-subtle)] text-[var(--ai4j-text-muted)]")}>
          {driveLabel}
        </span>
        <button type="button" data-testid="da-session-refresh" onClick={() => void refreshList()} title={copy.refresh} aria-label={copy.refresh} className="ml-auto cursor-pointer rounded-lg p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
          <RefreshCw className="h-3.5 w-3.5" />
        </button>
      </div>

      <div className="min-h-0 flex-1 space-y-2 overflow-y-auto px-3 py-2">
        <div className="space-y-1">
          <div className="text-xs text-[var(--ai4j-text-muted)]">{copy.sessionsLabel}</div>
          {loading && sessions.length === 0 && <div className="text-xs text-[var(--ai4j-text-muted)]">{copy.loading}</div>}
          {!loading && sessions.length === 0 && <div data-testid="da-session-empty" className="text-xs text-[var(--ai4j-text-muted)]">{copy.emptySessions}</div>}
          <div data-testid="da-session-list" className="flex flex-col gap-1">
            {sessions.map((s) => (
              <button
                key={s.session_id}
                type="button"
                data-testid={`da-session-option-${s.session_id}`}
                aria-pressed={s.session_id === selectedId}
                onClick={() => setSelectedId(s.session_id)}
                className={cn(
                  "flex cursor-pointer items-center gap-2 rounded-lg border px-2 py-1 text-left",
                  s.session_id === selectedId
                    ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-text-primary)]"
                    : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] hover:border-[var(--ai4j-border-default)]",
                )}
              >
                <span className="truncate font-mono text-xs">{s.session_id}</span>
                {s.paused_for_human === true && <span className="shrink-0 rounded-full bg-amber-500/12 px-1.5 py-0.5 text-xs text-[var(--ai4j-warning)]">{copy.statusPaused}</span>}
              </button>
            ))}
          </div>
        </div>

        {!selectedId && <div className="text-xs text-[var(--ai4j-text-muted)]">{copy.noSelection}</div>}

        {selectedId && (
          <>
            {status?.known === false && <div data-testid="da-session-unknown" className="text-xs text-[var(--ai4j-warning)]">{copy.unknownSession}</div>}
            {status?.url && (
              <div className="truncate text-xs text-[var(--ai4j-text-muted)]">
                {copy.urlLabel}: <span className="font-mono">{status.url}</span>
              </div>
            )}

            <div className="flex flex-wrap items-center gap-2">
              {!attached && (
                <Button size="sm" variant="outline" data-testid="da-session-start-bridge" disabled={busy !== null} onClick={handleStartBridge}>
                  <Play className="h-3.5 w-3.5" />
                  {copy.startBridge}
                </Button>
              )}
              {paused ? (
                <Button size="sm" variant="outline" data-testid="da-session-handback" disabled={busy !== null} onClick={handleHandBack}>
                  <Play className="h-3.5 w-3.5" />
                  {copy.handBack}
                </Button>
              ) : (
                <Button size="sm" variant="primary" data-testid="da-session-takeover" disabled={busy !== null || !attached} onClick={() => setTakeoverConfirmOpen(true)}>
                  <Hand className="h-3.5 w-3.5" />
                  {copy.takeover}
                </Button>
              )}
              <Button size="sm" variant="outline" data-testid="da-session-export" disabled={busy !== null} onClick={() => handleExport(false)}>
                <Download className="h-3.5 w-3.5" />
                {copy.exportBtn}
              </Button>
            </div>

            {paused && (
              <div data-testid="da-session-takeover-banner" className="rounded-lg border border-amber-500/35 bg-amber-500/12 px-2.5 py-1.5 text-xs text-[var(--ai4j-warning)]">
                {copy.takeoverBanner}
              </div>
            )}

            {frameSrc ? (
              <img
                data-testid="da-session-frame"
                src={frameSrc}
                alt=""
                onClick={handleFrameClick}
                className={cn("w-full rounded-lg border border-[var(--ai4j-border-subtle)]", paused ? "cursor-crosshair" : "cursor-not-allowed")}
              />
            ) : (
              <div data-testid="da-session-frame-fallback" className="rounded-lg border border-dashed border-[var(--ai4j-border-default)] px-3 py-6 text-center text-xs text-[var(--ai4j-text-muted)]">
                {frameMissing ? copy.frameFallback : copy.loading}
              </div>
            )}
            {paused && <div className="text-xs text-[var(--ai4j-text-muted)]">{copy.frameHintPaused}</div>}

            <div className="flex items-center gap-2">
              <label className="shrink-0 text-xs text-[var(--ai4j-text-muted)]" htmlFor="da-session-key">{copy.keyLabel}</label>
              <input
                id="da-session-key"
                data-testid="da-session-key-input"
                value={keyText}
                placeholder={copy.keyPlaceholder}
                onChange={(ev) => setKeyText(ev.target.value)}
                className="min-w-0 flex-1 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2 py-1 text-xs"
              />
              <Button size="sm" variant="outline" data-testid="da-session-key-send" disabled={busy !== null} onClick={handleSendKey}>
                <Send className="h-3.5 w-3.5" />
                {copy.keySend}
              </Button>
            </div>

            <div className="space-y-1">
              <div className="flex items-center gap-2">
                <span className="text-xs text-[var(--ai4j-text-muted)]">{copy.stepsTitle}</span>
                <button type="button" data-testid="da-session-steps-toggle" onClick={() => setStepsOpen((v) => !v)} className="cursor-pointer text-xs text-[var(--ai4j-accent)]">
                  {stepsOpen ? copy.stepsHide : copy.stepsShow}
                </button>
              </div>
              {stepsOpen && (
                <ol data-testid="da-session-steps" className="space-y-1 rounded-lg border border-[var(--ai4j-border-subtle)] px-2.5 py-2">
                  {steps.length === 0 && <li className="text-xs text-[var(--ai4j-text-muted)]">{copy.stepsEmpty}</li>}
                  {steps.map((step, idx) => (
                    <li key={`${step.label}-${idx}`} className="flex items-center gap-2 text-xs">
                      <span className="font-mono text-[var(--ai4j-text-dim)]">{idx + 1}</span>
                      <span className="truncate">{step.label}</span>
                      {step.status && <span className="ml-auto shrink-0 text-[var(--ai4j-text-muted)]">{step.status}</span>}
                    </li>
                  ))}
                </ol>
              )}
            </div>

            <div className="flex items-center gap-2">
              <label className="shrink-0 text-xs text-[var(--ai4j-text-muted)]" htmlFor="da-session-export-path">{copy.exportPathLabel}</label>
              <input
                id="da-session-export-path"
                data-testid="da-session-export-path"
                value={exportPath}
                placeholder={copy.exportPathPlaceholder}
                onChange={(ev) => setExportPath(ev.target.value)}
                className="min-w-0 flex-1 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2 py-1 font-mono text-xs"
              />
            </div>
          </>
        )}

        {notice && <div data-testid="da-session-notice" className="rounded-lg bg-[var(--ai4j-alpha-subtle)] px-2.5 py-1.5 text-xs text-[var(--ai4j-text-secondary)]">{notice}</div>}
        {error && <div data-testid="da-session-error" className="rounded-lg bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-xs text-[var(--ai4j-danger)]">{error}</div>}
      </div>

      <Dialog open={takeoverConfirmOpen} onOpenChange={setTakeoverConfirmOpen}>
        <DialogContent data-testid="da-session-takeover-dialog">
          <DialogTitle>{copy.takeoverConfirmTitle}</DialogTitle>
          <DialogDescription>{copy.takeoverConfirmDesc}</DialogDescription>
          <DialogFooter>
            <Button variant="ghost" data-testid="da-session-takeover-cancel" onClick={() => setTakeoverConfirmOpen(false)}>{copy.cancel}</Button>
            <Button variant="primary" data-testid="da-session-takeover-confirm" disabled={busy !== null} onClick={handleTakeover}>{copy.takeoverConfirm}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={overwriteConfirmOpen} onOpenChange={setOverwriteConfirmOpen}>
        <DialogContent data-testid="da-session-export-overwrite-dialog">
          <DialogTitle>{copy.exportOverwriteTitle}</DialogTitle>
          <DialogDescription>{copy.exportOverwriteDesc}</DialogDescription>
          <DialogFooter>
            <Button variant="ghost" data-testid="da-session-export-overwrite-cancel" onClick={() => setOverwriteConfirmOpen(false)}>{copy.cancel}</Button>
            <Button variant="primary" data-testid="da-session-export-overwrite-confirm" disabled={busy !== null} onClick={() => handleExport(true)}>{copy.exportOverwriteConfirm}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}

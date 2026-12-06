import {
  AlertCircle,
  Check,
  Code2,
  Copy,
  Download,
  Eye,
  GitBranch,
  Image as ImageIcon,
  Loader2,
  Maximize2,
  X,
} from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { createPortal } from "react-dom"
import { useTranslation } from "react-i18next"
import type { Mounted, RenderResult } from "pele/lazy"
import { cn } from "@/lib/utils"

interface MermaidDiagramBlockProps {
  source: string
  title?: string
  className?: string
}

const DIAGRAM_TYPE_LABELS: Record<string, string> = {
  flowchart: "Flowchart",
  sequence: "Sequence",
  class: "Class",
  state: "State",
  er: "ER Diagram",
  gantt: "Gantt",
  pie: "Pie",
  quadrant: "Quadrant",
  requirement: "Requirement",
  gitGraph: "Git Graph",
  c4: "C4",
  mindmap: "Mindmap",
  timeline: "Timeline",
  zenuml: "ZenUML",
  sankey: "Sankey",
  xyChart: "XY Chart",
  block: "Block",
  packet: "Packet",
  kanban: "Kanban",
  architecture: "Architecture",
  radar: "Radar",
  treemap: "Treemap",
  journey: "Journey",
}

function formatErrorMessage(err: unknown, fallback: string): string {
  if (err instanceof Error) return err.message
  if (typeof err === "string") return err
  return fallback
}

export function MermaidDiagramBlock({ source, title, className }: MermaidDiagramBlockProps) {
  const { t } = useTranslation()
  const trimmedSource = source.trim()
  const [viewMode, setViewMode] = useState<"diagram" | "code">("diagram")
  const [copied, setCopied] = useState(false)
  const [maximized, setMaximized] = useState(false)
  const [rendering, setRendering] = useState(true)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [diagramType, setDiagramType] = useState<string | null>(null)
  const [svgMarkup, setSvgMarkup] = useState<string | null>(null)

  const inlineHostRef = useRef<HTMLDivElement | null>(null)
  const modalHostRef = useRef<HTMLDivElement | null>(null)
  const inlineMountedRef = useRef<Mounted | null>(null)
  const modalMountedRef = useRef<Mounted | null>(null)

  useEffect(() => {
    if (viewMode !== "diagram") return
    const host = inlineHostRef.current
    if (!host) return

    if (!trimmedSource) {
      setRendering(false)
      setErrorMsg(null)
      return
    }

    let cancelled = false
    setRendering(true)
    const fallbackErr = t("mermaidWave3.parseFailed")

    const timer = window.setTimeout(() => {
      void import("pele/lazy")
        .then(async ({ mountAsync }) => {
          if (cancelled || !inlineHostRef.current) return
          inlineMountedRef.current?.destroy()
          inlineMountedRef.current = null

          const mounted = await mountAsync(inlineHostRef.current, trimmedSource, {
            zoom: "auto",
            onRender: (res: RenderResult) => {
              if (cancelled) return
              setDiagramType(res.type || null)
              setSvgMarkup(res.svg || null)
              setErrorMsg(null)
              setRendering(false)
            },
            onError: (err: unknown) => {
              if (cancelled) return
              setErrorMsg(formatErrorMessage(err, fallbackErr))
              setRendering(false)
            },
          })

          if (cancelled) {
            mounted.destroy()
            return
          }
          inlineMountedRef.current = mounted
          if (mounted.result) {
            setDiagramType(mounted.result.type || null)
            setSvgMarkup(mounted.result.svg || null)
            setErrorMsg(null)
          } else if (mounted.error) {
            setErrorMsg(formatErrorMessage(mounted.error, fallbackErr))
          }
          setRendering(false)
        })
        .catch((err: unknown) => {
          if (cancelled) return
          setErrorMsg(formatErrorMessage(err, fallbackErr))
          setRendering(false)
        })
    }, 60)

    return () => {
      cancelled = true
      window.clearTimeout(timer)
      inlineMountedRef.current?.destroy()
      inlineMountedRef.current = null
    }
  }, [trimmedSource, viewMode, t])

  useEffect(() => {
    if (!maximized) return
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") setMaximized(false)
    }
    window.addEventListener("keydown", onKeyDown)

    let cancelled = false
    const host = modalHostRef.current
    if (host && trimmedSource) {
      void import("pele/lazy").then(async ({ mountAsync }) => {
        if (cancelled || !modalHostRef.current) return
        modalMountedRef.current?.destroy()
        modalMountedRef.current = null
        const mounted = await mountAsync(modalHostRef.current, trimmedSource, {
          zoom: {
            always: true,
            controls: true,
            maxScale: 6,
            labels: {
              zoomIn: t("mermaidWave3.zoomIn"),
              zoomOut: t("mermaidWave3.zoomOut"),
              reset: t("mermaidWave3.resetView"),
            },
          },
        })
        if (cancelled) {
          mounted.destroy()
          return
        }
        modalMountedRef.current = mounted
      })
    }

    return () => {
      cancelled = true
      window.removeEventListener("keydown", onKeyDown)
      modalMountedRef.current?.destroy()
      modalMountedRef.current = null
    }
  }, [maximized, trimmedSource, t])

  const handleCopySource = () => {
    void navigator.clipboard?.writeText(trimmedSource)
    setCopied(true)
    window.setTimeout(() => setCopied(false), 1600)
  }

  const handleDownloadSvg = () => {
    const svg = svgMarkup || inlineHostRef.current?.querySelector("svg")?.outerHTML
    if (!svg) return
    const blob = new Blob([svg], { type: "image/svg+xml;charset=utf-8" })
    const url = URL.createObjectURL(blob)
    const link = document.createElement("a")
    link.href = url
    link.download = `${(title || diagramType || "mermaid-diagram").replace(/[^a-zA-Z0-9._-]+/g, "-")}.svg`
    document.body.appendChild(link)
    link.click()
    link.remove()
    URL.revokeObjectURL(url)
  }

  const handleDownloadPng = () => {
    const svgEl = inlineHostRef.current?.querySelector("svg")
    const svg = svgMarkup || svgEl?.outerHTML
    if (!svg) return
    const box = svgEl?.getBoundingClientRect()
    const width = Math.max(320, Math.round(box?.width || 960))
    const height = Math.max(200, Math.round(box?.height || 640))
    const scale = 2
    const blob = new Blob([svg], { type: "image/svg+xml;charset=utf-8" })
    const url = URL.createObjectURL(blob)
    const img = new Image()
    img.onload = () => {
      try {
        const canvas = document.createElement("canvas")
        canvas.width = width * scale
        canvas.height = height * scale
        const ctx = canvas.getContext("2d")
        if (ctx) {
          const surfaceBg =
            getComputedStyle(document.documentElement).getPropertyValue("--ai4j-surface-0").trim() ||
            "white"
          ctx.fillStyle = surfaceBg
          ctx.fillRect(0, 0, canvas.width, canvas.height)
          ctx.scale(scale, scale)
          ctx.drawImage(img, 0, 0, width, height)
          const pngUrl = canvas.toDataURL("image/png")
          const link = document.createElement("a")
          link.href = pngUrl
          link.download = `${(title || diagramType || "mermaid-diagram").replace(/[^a-zA-Z0-9._-]+/g, "-")}.png`
          document.body.appendChild(link)
          link.click()
          link.remove()
        }
      } finally {
        URL.revokeObjectURL(url)
      }
    }
    img.onerror = () => URL.revokeObjectURL(url)
    img.src = url
  }

  const typeLabel = diagramType ? DIAGRAM_TYPE_LABELS[diagramType] || diagramType : null

  return (
    <>
      <div
        data-mermaid-block="pele"
        className={cn(
          "my-3 overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] shadow-[var(--ai4j-shadow-xs)]",
          className,
        )}
      >
        <div className="flex flex-wrap items-center justify-between gap-x-2 gap-y-1 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[11px] text-[var(--ai4j-text-muted)]">
          <div className="flex min-w-0 flex-1 items-center gap-1.5 overflow-hidden">
            <GitBranch className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
            <span
              title={title || "mermaid"}
              className="min-w-0 truncate font-mono font-medium lowercase text-[var(--ai4j-text-primary)]"
            >
              {title || "mermaid"}
            </span>
            {typeLabel && (
              <span className="shrink-0 rounded-full bg-[var(--ai4j-surface-2)] px-1.5 py-0 text-[10px] font-medium text-[var(--ai4j-text-secondary)]">
                {typeLabel}
              </span>
            )}
          </div>

          <div className="flex shrink-0 items-center gap-1">
            <div className="inline-flex shrink-0 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-0.5">
              <button
                type="button"
                onClick={() => setViewMode("diagram")}
                className={cn(
                  "inline-flex items-center gap-1 whitespace-nowrap rounded-md px-1.5 py-0.5 text-[10.5px] transition-colors cursor-pointer",
                  viewMode === "diagram"
                    ? "bg-[var(--ai4j-surface-2)] font-medium text-[var(--ai4j-text-primary)]"
                    : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                )}
                title={t("mermaidWave3.diagramViewTip")}
              >
                <Eye className="h-3 w-3 shrink-0" />
                <span>{t("mermaidWave3.diagramLabel")}</span>
              </button>
              <button
                type="button"
                onClick={() => setViewMode("code")}
                className={cn(
                  "inline-flex items-center gap-1 whitespace-nowrap rounded-md px-1.5 py-0.5 text-[10.5px] transition-colors cursor-pointer",
                  viewMode === "code"
                    ? "bg-[var(--ai4j-surface-2)] font-medium text-[var(--ai4j-text-primary)]"
                    : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                )}
                title={t("mermaidWave3.sourceViewTip")}
              >
                <Code2 className="h-3 w-3 shrink-0" />
                <span>{t("mermaidWave3.sourceLabel")}</span>
              </button>
            </div>

            <button
              type="button"
              onClick={handleCopySource}
              className="inline-flex shrink-0 items-center justify-center rounded-md p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              title={copied ? t("chatModern.copied") : t("mermaidWave3.copySourceTip")}
              aria-label={t("mermaidWave3.copySourceTip")}
            >
              {copied ? <Check className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" /> : <Copy className="h-3.5 w-3.5" />}
            </button>

            {svgMarkup && !errorMsg && (
              <>
                <button
                  type="button"
                  onClick={handleDownloadPng}
                  className="inline-flex shrink-0 items-center justify-center rounded-md p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  title={t("chatModern.exportPng")}
                  aria-label={t("chatModern.exportPng")}
                >
                  <ImageIcon className="h-3.5 w-3.5" />
                </button>
                <button
                  type="button"
                  onClick={handleDownloadSvg}
                  className="inline-flex shrink-0 items-center justify-center rounded-md p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  title={t("mermaidWave3.exportSvgTip")}
                  aria-label={t("mermaidWave3.exportSvgTip")}
                >
                  <Download className="h-3.5 w-3.5" />
                </button>
                <button
                  type="button"
                  onClick={() => setMaximized(true)}
                  className="inline-flex shrink-0 items-center justify-center rounded-md p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  title={t("mermaidWave3.fullscreenTip")}
                  aria-label={t("mermaidWave3.fullscreenTip")}
                >
                  <Maximize2 className="h-3.5 w-3.5" />
                </button>
              </>
            )}
          </div>
        </div>

        {viewMode === "code" ? (
          <div className="overflow-x-auto bg-[var(--ai4j-surface-code)] p-3.5 text-[12.5px] leading-relaxed">
            <pre className="m-0 font-mono text-[var(--ai4j-text-primary)]">{trimmedSource}</pre>
          </div>
        ) : (
          <div className="relative bg-[var(--ai4j-surface-0)] p-4">
            {rendering && !svgMarkup && !errorMsg && (
              <div className="flex h-24 items-center justify-center gap-2 text-[12px] text-[var(--ai4j-text-muted)]">
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
                <span>{t("mermaidWave3.rendering")}</span>
              </div>
            )}

            <div
              ref={inlineHostRef}
              className={cn(
                "ai4j-pele flex w-full items-center justify-center overflow-x-auto",
                errorMsg && "hidden",
              )}
            />

            {errorMsg && (
              <div className="space-y-2">
                <div className="flex items-start gap-2 rounded-lg border border-amber-500/30 bg-amber-500/10 px-3 py-2 text-[12px] text-amber-800 dark:text-amber-200">
                  <AlertCircle className="mt-0.5 h-3.5 w-3.5 shrink-0" />
                  <div className="min-w-0 flex-1">
                    <div className="font-medium">{t("mermaidWave3.syntaxPending")}</div>
                    <div className="mt-0.5 break-all font-mono text-[11px] opacity-85">{errorMsg}</div>
                  </div>
                </div>
                <pre className="max-h-56 overflow-auto rounded-lg bg-[var(--ai4j-surface-code)] p-3 font-mono text-[11.5px] leading-relaxed text-[var(--ai4j-text-secondary)]">
                  {trimmedSource}
                </pre>
              </div>
            )}
          </div>
        )}
      </div>

      {maximized &&
        typeof document !== "undefined" &&
        createPortal(
          <div
            role="dialog"
            aria-modal="true"
            aria-label={title || t("mermaidWave3.fullscreenTitle")}
            data-lightbox="mermaid"
            onClick={() => setMaximized(false)}
            className="fixed inset-0 z-[var(--ai4j-z-lightbox,130)] flex items-center justify-center bg-black/50 p-6 backdrop-blur-[2px]"
          >
            <div
              onClick={(e) => e.stopPropagation()}
              className="flex h-[84vh] w-full max-w-[92vw] flex-col overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] shadow-2xl"
            >
              <div className="flex shrink-0 items-center justify-between border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-2.5">
                <div className="flex items-center gap-2 text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">
                  <GitBranch className="h-4 w-4 text-[var(--ai4j-accent)]" />
                  <span>{title || t("mermaidWave3.fullscreenTitle")}</span>
                  {typeLabel && (
                    <span className="rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-[10.5px] text-[var(--ai4j-text-secondary)]">
                      {typeLabel}
                    </span>
                  )}
                  <span className="text-[11px] font-normal text-[var(--ai4j-text-dim)]">
                    {t("mermaidWave3.panZoomHint")}
                  </span>
                </div>
                <div className="flex items-center gap-1.5">
                  <button
                    type="button"
                    onClick={handleCopySource}
                    className="inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-1 text-[11.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  >
                    {copied ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3" />}
                    <span>{copied ? t("chatModern.copied") : t("mermaidWave3.copySourceLabel")}</span>
                  </button>
                  <button
                    type="button"
                    onClick={handleDownloadPng}
                    className="inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-1 text-[11.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  >
                    <ImageIcon className="h-3 w-3" />
                    <span>{t("chatModern.exportPng")}</span>
                  </button>
                  <button
                    type="button"
                    onClick={handleDownloadSvg}
                    className="inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-1 text-[11.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  >
                    <Download className="h-3 w-3" />
                    <span>{t("mermaidWave3.exportSvgLabel")}</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => setMaximized(false)}
                    title={t("mermaidWave3.closeEsc")}
                    aria-label={t("mermaidWave3.closeEsc")}
                    className="ml-1 rounded-lg p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  >
                    <X className="h-4 w-4" />
                  </button>
                </div>
              </div>
              <div className="relative min-h-0 flex-1 overflow-hidden bg-[var(--ai4j-surface-0)] p-4">
                <div
                  ref={modalHostRef}
                  className="ai4j-pele ai4j-pele-fullscreen flex h-full w-full items-center justify-center"
                />
              </div>
            </div>
          </div>,
          document.body,
        )}
    </>
  )
}

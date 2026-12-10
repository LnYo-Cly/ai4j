import {
  AlertCircle, Check, Code2, Copy, Download, Eye, GitBranch, Image as ImageIcon, Loader2, Maximize2,
} from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { Mounted, RenderResult } from "pele/lazy"
import {
  LightboxPortal, triggerBlobDownload, triggerDownloadUrl, useCopyAction, useEscapeKey,
} from "@/components/ai/markdown/markdownUiPrimitives"
import { cn } from "@/lib/utils"

const DIAGRAM_TYPE_LABELS: Record<string, string> = {
  flowchart: "Flowchart", sequence: "Sequence", class: "Class", state: "State", er: "ER Diagram",
  gantt: "Gantt", pie: "Pie", quadrant: "Quadrant", requirement: "Requirement", gitGraph: "Git Graph",
  c4: "C4", mindmap: "Mindmap", timeline: "Timeline", zenuml: "ZenUML", sankey: "Sankey",
  xyChart: "XY Chart", block: "Block", packet: "Packet", kanban: "Kanban",
  architecture: "Architecture", radar: "Radar", treemap: "Treemap", journey: "Journey",
}
const ICON_BTN = "inline-flex shrink-0 items-center justify-center rounded-md p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
const MODAL_BTN = "inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-1 text-[11.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"

function formatErr(err: unknown, fallback: string): string {
  return err instanceof Error ? err.message : typeof err === "string" ? err : fallback
}

async function mountPele(
  hostRef: React.RefObject<HTMLDivElement | null>,
  mountedRef: React.MutableRefObject<Mounted | null>,
  source: string,
  options: Parameters<typeof import("pele/lazy").mountAsync>[2],
  isCancelled: () => boolean,
): Promise<Mounted | null> {
  const { mountAsync } = await import("pele/lazy")
  if (isCancelled() || !hostRef.current) return null
  mountedRef.current?.destroy()
  mountedRef.current = null
  const mounted = await mountAsync(hostRef.current, source, options)
  if (isCancelled()) {
    mounted.destroy()
    return null
  }
  mountedRef.current = mounted
  return mounted
}

function exportSvgAsPng(svg: string, svgEl: SVGElement | null, filename: string) {
  const box = svgEl?.getBoundingClientRect()
  const w = Math.max(320, Math.round(box?.width || 960))
  const h = Math.max(200, Math.round(box?.height || 640))
  const url = URL.createObjectURL(new Blob([svg], { type: "image/svg+xml;charset=utf-8" }))
  const img = new Image()
  img.onload = () => {
    try {
      const canvas = document.createElement("canvas")
      canvas.width = w * 2
      canvas.height = h * 2
      const ctx = canvas.getContext("2d")
      if (ctx) {
        ctx.fillStyle = getComputedStyle(document.documentElement).getPropertyValue("--ai4j-surface-0").trim() || "white"
        ctx.fillRect(0, 0, canvas.width, canvas.height)
        ctx.scale(2, 2)
        ctx.drawImage(img, 0, 0, w, h)
        triggerDownloadUrl(canvas.toDataURL("image/png"), filename)
      }
    } finally {
      URL.revokeObjectURL(url)
    }
  }
  img.onerror = () => URL.revokeObjectURL(url)
  img.src = url
}

export function MermaidDiagramBlock({ source, title, className }: { source: string; title?: string; className?: string }) {
  const { t } = useTranslation()
  const trimmedSource = source.trim()
  const [viewMode, setViewMode] = useState<"diagram" | "code">("diagram")
  const [copied, copySource] = useCopyAction()
  const [maximized, setMaximized] = useState(false)
  const [rendering, setRendering] = useState(true)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [diagramType, setDiagramType] = useState<string | null>(null)
  const [svgMarkup, setSvgMarkup] = useState<string | null>(null)
  const inlineHostRef = useRef<HTMLDivElement | null>(null)
  const modalHostRef = useRef<HTMLDivElement | null>(null)
  const inlineMountedRef = useRef<Mounted | null>(null)
  const modalMountedRef = useRef<Mounted | null>(null)
  useEscapeKey(maximized, () => setMaximized(false))

  useEffect(() => {
    if (viewMode !== "diagram" || !inlineHostRef.current) return
    if (!trimmedSource) {
      setRendering(false)
      setErrorMsg(null)
      return
    }
    let cancelled = false
    setRendering(true)
    const fallbackErr = t("mermaidWave3.parseFailed")
    const applyRes = (res: RenderResult) => {
      setDiagramType(res.type || null)
      setSvgMarkup(res.svg || null)
      setErrorMsg(null)
      setRendering(false)
    }
    const fail = (err: unknown) => {
      if (cancelled) return
      setErrorMsg(formatErr(err, fallbackErr))
      setRendering(false)
    }
    const timer = window.setTimeout(() => {
      void mountPele(inlineHostRef, inlineMountedRef, trimmedSource, {
        zoom: "auto",
        onRender: (res) => { if (!cancelled) applyRes(res) },
        onError: fail,
      }, () => cancelled)
        .then((mounted) => {
          if (!mounted) return
          if (mounted.result) applyRes(mounted.result)
          else if (mounted.error) fail(mounted.error)
          else setRendering(false)
        })
        .catch(fail)
    }, 60)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
      inlineMountedRef.current?.destroy()
      inlineMountedRef.current = null
    }
  }, [trimmedSource, viewMode, t])

  useEffect(() => {
    if (!maximized || !modalHostRef.current || !trimmedSource) return
    let cancelled = false
    void mountPele(modalHostRef, modalMountedRef, trimmedSource, {
      zoom: {
        always: true, controls: true, maxScale: 6,
        labels: { zoomIn: t("mermaidWave3.zoomIn"), zoomOut: t("mermaidWave3.zoomOut"), reset: t("mermaidWave3.resetView") },
      },
    }, () => cancelled)
    return () => {
      cancelled = true
      modalMountedRef.current?.destroy()
      modalMountedRef.current = null
    }
  }, [maximized, trimmedSource, t])

  const baseFileName = (title || diagramType || "mermaid-diagram").replace(/[^a-zA-Z0-9._-]+/g, "-")
  const handleDownloadSvg = () => {
    const svg = svgMarkup || inlineHostRef.current?.querySelector("svg")?.outerHTML
    if (svg) triggerBlobDownload(svg, "image/svg+xml;charset=utf-8", `${baseFileName}.svg`)
  }
  const handleDownloadPng = () => {
    const svgEl = inlineHostRef.current?.querySelector("svg") ?? null
    const svg = svgMarkup || svgEl?.outerHTML
    if (svg) exportSvgAsPng(svg, svgEl, `${baseFileName}.png`)
  }
  const typeLabel = diagramType ? DIAGRAM_TYPE_LABELS[diagramType] || diagramType : null
  const modeTabs = [
    { id: "diagram" as const, icon: Eye, label: t("mermaidWave3.diagramLabel"), tip: t("mermaidWave3.diagramViewTip") },
    { id: "code" as const, icon: Code2, label: t("mermaidWave3.sourceLabel"), tip: t("mermaidWave3.sourceViewTip") },
  ]
  const svgTools = [
    { key: "png", icon: ImageIcon, tip: t("chatModern.exportPng"), onClick: handleDownloadPng },
    { key: "svg", icon: Download, tip: t("mermaidWave3.exportSvgTip"), onClick: handleDownloadSvg },
    { key: "max", icon: Maximize2, tip: t("mermaidWave3.fullscreenTip"), onClick: () => setMaximized(true) },
  ]

  return (
    <>
      <div data-mermaid-block="pele" className={cn("my-3 overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] shadow-[var(--ai4j-shadow-sm)]", className)}>
        <div className="flex flex-wrap items-center justify-between gap-x-2 gap-y-1 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[11px] text-[var(--ai4j-text-muted)]">
          <div className="flex min-w-0 flex-1 items-center gap-1.5 overflow-hidden">
            <GitBranch className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
            <span title={title || "mermaid"} className="min-w-0 truncate font-mono font-medium lowercase text-[var(--ai4j-text-primary)]">{title || "mermaid"}</span>
            {typeLabel && <span className="shrink-0 rounded-full bg-[var(--ai4j-surface-2)] px-1.5 py-0 text-[10px] font-medium text-[var(--ai4j-text-secondary)]">{typeLabel}</span>}
          </div>
          <div className="flex shrink-0 items-center gap-1">
            <div className="inline-flex shrink-0 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-0.5">
              {modeTabs.map(({ id, icon: Icon, label, tip }) => (
                <button key={id} type="button" onClick={() => setViewMode(id)} title={tip} className={cn("inline-flex items-center gap-1 whitespace-nowrap rounded-md px-1.5 py-0.5 text-[10.5px] transition-colors cursor-pointer", viewMode === id ? "bg-[var(--ai4j-surface-2)] font-medium text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]")}>
                  <Icon className="h-3 w-3 shrink-0" /><span>{label}</span>
                </button>
              ))}
            </div>
            <button type="button" onClick={() => copySource(trimmedSource)} className={ICON_BTN} title={copied ? t("chatModern.copied") : t("mermaidWave3.copySourceTip")} aria-label={t("mermaidWave3.copySourceTip")}>
              {copied ? <Check className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" /> : <Copy className="h-3.5 w-3.5" />}
            </button>
            {svgMarkup && !errorMsg && svgTools.map(({ key, icon: Icon, tip, onClick }) => (
              <button key={key} type="button" onClick={onClick} className={ICON_BTN} title={tip} aria-label={tip}><Icon className="h-3.5 w-3.5" /></button>
            ))}
          </div>
        </div>
        {viewMode === "code" ? (
          <div className="overflow-x-auto bg-[var(--ai4j-surface-2)] p-3.5 text-[12.5px] leading-relaxed"><pre className="m-0 font-mono text-[var(--ai4j-text-primary)]">{trimmedSource}</pre></div>
        ) : (
          <div className="relative bg-[var(--ai4j-surface-0)] p-4">
            {rendering && !svgMarkup && !errorMsg && <div className="flex h-24 items-center justify-center gap-2 text-[12px] text-[var(--ai4j-text-muted)]"><Loader2 className="h-3.5 w-3.5 animate-spin" /><span>{t("mermaidWave3.rendering")}</span></div>}
            <div ref={inlineHostRef} className={cn("ai4j-pele flex w-full items-center justify-center overflow-x-auto", errorMsg && "hidden")} />
            {errorMsg && (
              <div className="space-y-2">
                <div className="flex items-start gap-2 rounded-lg border border-amber-500/30 bg-amber-500/10 px-3 py-2 text-[12px] text-amber-800 dark:text-amber-200">
                  <AlertCircle className="mt-0.5 h-3.5 w-3.5 shrink-0" />
                  <div className="min-w-0 flex-1"><div className="font-medium">{t("mermaidWave3.syntaxPending")}</div><div className="mt-0.5 break-all font-mono text-[11px] opacity-85">{errorMsg}</div></div>
                </div>
                <pre className="max-h-56 overflow-auto rounded-lg bg-[var(--ai4j-surface-2)] p-3 font-mono text-[11.5px] leading-relaxed text-[var(--ai4j-text-secondary)]">{trimmedSource}</pre>
              </div>
            )}
          </div>
        )}
      </div>
      {maximized && (
        <LightboxPortal
          onClose={() => setMaximized(false)} ariaLabel={title || t("mermaidWave3.fullscreenTitle")} dataLightbox="mermaid"
          closeTitle={t("mermaidWave3.closeEsc")} closeAriaLabel={t("mermaidWave3.closeEsc")} panelClassName="h-[84vh] bg-[var(--ai4j-surface-0)]"
          title={<><GitBranch className="h-4 w-4 text-[var(--ai4j-accent)]" /><span>{title || t("mermaidWave3.fullscreenTitle")}</span>{typeLabel && <span className="rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-[10.5px] text-[var(--ai4j-text-secondary)]">{typeLabel}</span>}<span className="text-[11px] font-normal text-[var(--ai4j-text-dim)]">{t("mermaidWave3.panZoomHint")}</span></>}
          actions={
            <>
              <button type="button" onClick={() => copySource(trimmedSource)} className={MODAL_BTN}>{copied ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3" />}<span>{copied ? t("chatModern.copied") : t("mermaidWave3.copySourceLabel")}</span></button>
              <button type="button" onClick={handleDownloadPng} className={MODAL_BTN}><ImageIcon className="h-3 w-3" /><span>{t("chatModern.exportPng")}</span></button>
              <button type="button" onClick={handleDownloadSvg} className={MODAL_BTN}><Download className="h-3 w-3" /><span>{t("mermaidWave3.exportSvgLabel")}</span></button>
            </>
          }
        >
          <div className="relative min-h-0 flex-1 overflow-hidden bg-[var(--ai4j-surface-0)] p-4">
            <div ref={modalHostRef} className="ai4j-pele ai4j-pele-fullscreen flex h-full w-full items-center justify-center" />
          </div>
        </LightboxPortal>
      )}
    </>
  )
}

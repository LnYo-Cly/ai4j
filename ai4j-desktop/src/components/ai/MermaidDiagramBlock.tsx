import {
  AlertCircle,
  Check,
  Code2,
  Copy,
  Download,
  Eye,
  GitBranch,
  Loader2,
  Maximize2,
  X,
} from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { createPortal } from "react-dom"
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

function formatErrorMessage(err: unknown): string {
  if (err instanceof Error) return err.message
  if (typeof err === "string") return err
  return "Mermaid 语法解析失败"
}

export function MermaidDiagramBlock({ source, title, className }: MermaidDiagramBlockProps) {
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

  // Render inline diagram asynchronously via pele/lazy (loads only the active diagram engine on demand)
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

    const timer = window.setTimeout(() => {
      void import("pele/lazy")
        .then(async ({ mountAsync }) => {
          if (cancelled || !inlineHostRef.current) return
          // Destroy previous instance cleanly before mounting fresh source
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
              setErrorMsg(formatErrorMessage(err))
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
            setErrorMsg(formatErrorMessage(mounted.error))
          }
          setRendering(false)
        })
        .catch((err: unknown) => {
          if (cancelled) return
          setErrorMsg(formatErrorMessage(err))
          setRendering(false)
        })
    }, 60)

    return () => {
      cancelled = true
      window.clearTimeout(timer)
      inlineMountedRef.current?.destroy()
      inlineMountedRef.current = null
    }
  }, [trimmedSource, viewMode])

  // Render maximized lightbox with pele interactive zoom controls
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
              zoomIn: "放大",
              zoomOut: "缩小",
              reset: "重置视图",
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
  }, [maximized, trimmedSource])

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

  const typeLabel = diagramType ? DIAGRAM_TYPE_LABELS[diagramType] || diagramType : null

  return (
    <>
      <div
        data-mermaid-block="pele"
        className={cn(
          "my-3 overflow-hidden rounded-xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.025)] dark:border-zinc-800 dark:bg-[#161619]",
          className,
        )}
      >
        {/* Header Bar — responsive zero-overlap layout for both Chat & narrow Right Dock */}
        <div className="flex flex-wrap items-center justify-between gap-x-2 gap-y-1 border-b border-zinc-200/75 bg-[#FAFAFB] px-3 py-1.5 text-[11px] text-zinc-500 dark:border-zinc-800/90 dark:bg-[#111113] dark:text-zinc-400">
          <div className="flex min-w-0 flex-1 items-center gap-1.5 overflow-hidden">
            <GitBranch className="h-3.5 w-3.5 shrink-0 text-blue-500/85 dark:text-blue-400" />
            <span
              title={title || "mermaid"}
              className="min-w-0 truncate font-mono font-medium lowercase text-zinc-700 dark:text-zinc-200"
            >
              {title || "mermaid"}
            </span>
            {typeLabel && (
              <span className="shrink-0 rounded-full bg-zinc-200/75 px-1.5 py-0 text-[10px] font-medium text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
                {typeLabel}
              </span>
            )}
          </div>

          <div className="flex shrink-0 items-center gap-1">
            {/* Diagram / Source segmented switch */}
            <div className="inline-flex shrink-0 rounded-lg border border-zinc-200/85 bg-white p-0.5 dark:border-zinc-700/80 dark:bg-zinc-900">
              <button
                type="button"
                onClick={() => setViewMode("diagram")}
                className={cn(
                  "inline-flex items-center gap-1 whitespace-nowrap rounded-md px-1.5 py-0.5 text-[10.5px] transition-colors cursor-pointer",
                  viewMode === "diagram"
                    ? "bg-zinc-100 font-medium text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                    : "text-zinc-500 hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200",
                )}
                title="查看渲染图表"
              >
                <Eye className="h-3 w-3 shrink-0" />
                <span>图表</span>
              </button>
              <button
                type="button"
                onClick={() => setViewMode("code")}
                className={cn(
                  "inline-flex items-center gap-1 whitespace-nowrap rounded-md px-1.5 py-0.5 text-[10.5px] transition-colors cursor-pointer",
                  viewMode === "code"
                    ? "bg-zinc-100 font-medium text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                    : "text-zinc-500 hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200",
                )}
                title="查看 Mermaid 源码"
              >
                <Code2 className="h-3 w-3 shrink-0" />
                <span>源码</span>
              </button>
            </div>

            <button
              type="button"
              onClick={handleCopySource}
              className="inline-flex shrink-0 items-center justify-center rounded-md p-1 text-zinc-500 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
              title={copied ? "已复制 Mermaid 源码" : "复制 Mermaid 源码"}
              aria-label="复制 Mermaid 源码"
            >
              {copied ? <Check className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" /> : <Copy className="h-3.5 w-3.5" />}
            </button>

            {svgMarkup && !errorMsg && (
              <>
                <button
                  type="button"
                  onClick={handleDownloadSvg}
                  className="inline-flex shrink-0 items-center justify-center rounded-md p-1 text-zinc-500 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                  title="导出 SVG 矢量图"
                  aria-label="导出 SVG 矢量图"
                >
                  <Download className="h-3.5 w-3.5" />
                </button>
                <button
                  type="button"
                  onClick={() => setMaximized(true)}
                  className="inline-flex shrink-0 items-center justify-center rounded-md p-1 text-zinc-500 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                  title="全屏交互缩放查看"
                  aria-label="全屏交互缩放查看"
                >
                  <Maximize2 className="h-3.5 w-3.5" />
                </button>
              </>
            )}
          </div>
        </div>

        {/* Body */}
        {viewMode === "code" ? (
          <div className="overflow-x-auto bg-[#F8F9FB] p-3.5 text-[12.5px] leading-relaxed dark:bg-[#161619]">
            <pre className="m-0 font-mono text-zinc-800 dark:text-zinc-200">{trimmedSource}</pre>
          </div>
        ) : (
          <div className="relative bg-white p-4 dark:bg-[#161619]">
            {rendering && !svgMarkup && !errorMsg && (
              <div className="flex h-24 items-center justify-center gap-2 text-[12px] text-zinc-400">
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
                <span>正在渲染 Mermaid 图表...</span>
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
                <div className="flex items-start gap-2 rounded-lg border border-amber-200/80 bg-amber-50/70 px-3 py-2 text-[12px] text-amber-800 dark:border-amber-900/60 dark:bg-amber-500/12 dark:text-amber-200">
                  <AlertCircle className="mt-0.5 h-3.5 w-3.5 shrink-0" />
                  <div className="min-w-0 flex-1">
                    <div className="font-medium">Mermaid 语法暂未解析（流式生成中或语法错误）</div>
                    <div className="mt-0.5 break-all font-mono text-[11px] opacity-85">{errorMsg}</div>
                  </div>
                </div>
                <pre className="max-h-56 overflow-auto rounded-lg bg-zinc-50 p-3 font-mono text-[11.5px] leading-relaxed text-zinc-700 dark:bg-zinc-900 dark:text-zinc-300">
                  {trimmedSource}
                </pre>
              </div>
            )}
          </div>
        )}
      </div>

      {/* Fullscreen Interactive Zoom Lightbox (portaled to document.body to escape scroll-fade stacking contexts) */}
      {maximized &&
        typeof document !== "undefined" &&
        createPortal(
          <div
            role="dialog"
            aria-modal="true"
            aria-label={title || "Mermaid 图表全屏视图"}
            data-lightbox="mermaid"
            onClick={() => setMaximized(false)}
            className="fixed inset-0 z-[var(--ai4j-z-lightbox,130)] flex items-center justify-center bg-black/50 p-6 backdrop-blur-[2px]"
          >
            <div
              onClick={(e) => e.stopPropagation()}
              className="flex h-[84vh] w-full max-w-[92vw] flex-col overflow-hidden rounded-2xl border border-zinc-200/90 bg-white shadow-2xl dark:border-zinc-800 dark:bg-[#161619]"
            >
              <div className="flex shrink-0 items-center justify-between border-b border-zinc-200/80 bg-[#FAFAFB] px-4 py-2.5 dark:border-zinc-800 dark:bg-[#111113]">
                <div className="flex items-center gap-2 text-[12.5px] font-medium text-zinc-700 dark:text-zinc-200">
                  <GitBranch className="h-4 w-4 text-blue-500" />
                  <span>{title || "Mermaid 图表全屏视图"}</span>
                  {typeLabel && (
                    <span className="rounded-full bg-zinc-200/80 px-2 py-0.5 text-[10.5px] text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
                      {typeLabel}
                    </span>
                  )}
                  <span className="text-[11px] font-normal text-zinc-400">
                    支持滚轮/按钮缩放与拖拽平移
                  </span>
                </div>
                <div className="flex items-center gap-1.5">
                  <button
                    type="button"
                    onClick={handleCopySource}
                    className="inline-flex items-center gap-1 rounded-lg border border-zinc-200/85 bg-white px-2.5 py-1 text-[11.5px] text-zinc-600 transition-colors hover:bg-zinc-50 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                  >
                    {copied ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3" />}
                    <span>{copied ? "已复制源码" : "复制源码"}</span>
                  </button>
                  <button
                    type="button"
                    onClick={handleDownloadSvg}
                    className="inline-flex items-center gap-1 rounded-lg border border-zinc-200/85 bg-white px-2.5 py-1 text-[11.5px] text-zinc-600 transition-colors hover:bg-zinc-50 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                  >
                    <Download className="h-3 w-3" />
                    <span>导出 SVG</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => setMaximized(false)}
                    title="关闭 (Esc)"
                    aria-label="关闭全屏视图"
                    className="ml-1 rounded-lg p-1 text-zinc-400 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
                  >
                    <X className="h-4 w-4" />
                  </button>
                </div>
              </div>
              <div className="relative min-h-0 flex-1 overflow-hidden bg-white p-4 dark:bg-[#161619]">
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

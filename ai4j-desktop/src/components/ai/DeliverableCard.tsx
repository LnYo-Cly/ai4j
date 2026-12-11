import {
  Download, ExternalLink, FileCode2, FileSpreadsheet, FileText, Globe,
  Image as ImageIcon, Maximize2, Presentation, X,
} from "lucide-react"
import { type MouseEvent, type ReactNode, useEffect } from "react"
import { createPortal } from "react-dom"
import { downloadFileUrl } from "@/lib/externalLinks"
import { cn } from "@/lib/utils"
import type { DeliverableItem, TurnMediaItem } from "@/types"

export function formatFileSize(bytes?: number): string {
  if (bytes === undefined || bytes === null || bytes < 0) return ""
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

const KIND_SPECS: Record<string, [string, string, ReactNode, string, string]> = {
  pdf: ["text-rose-700 bg-rose-50 border-rose-200/80 dark:text-rose-300 dark:bg-rose-500/16 dark:border-rose-900/70", "bg-rose-50 text-rose-600 dark:bg-rose-500/16 dark:text-rose-400", <FileText className="h-4 w-4" />, "PDF", "pdf"],
  ppt: ["text-orange-700 bg-orange-50 border-orange-200/80 dark:text-orange-300 dark:bg-orange-500/16 dark:border-orange-900/70", "bg-orange-50 text-orange-600 dark:bg-orange-500/16 dark:text-orange-400", <Presentation className="h-4 w-4" />, "PPT", "pptx"],
  sheet: ["text-emerald-700 bg-emerald-50 border-emerald-200/80 dark:text-emerald-300 dark:bg-emerald-500/16 dark:border-emerald-900/70", "bg-emerald-50 text-emerald-600 dark:bg-emerald-500/16 dark:text-emerald-400", <FileSpreadsheet className="h-4 w-4" />, "SHEET", "xlsx"],
  doc: ["text-blue-700 bg-blue-50 border-blue-200/80 dark:text-blue-300 dark:bg-blue-500/16 dark:border-blue-900/70", "bg-blue-50 text-blue-600 dark:bg-blue-500/16 dark:text-blue-400", <FileText className="h-4 w-4" />, "DOC", "docx"],
  html: ["text-violet-700 bg-violet-50 border-violet-200/80 dark:text-violet-300 dark:bg-violet-500/16 dark:border-violet-900/70", "bg-violet-50 text-violet-600 dark:bg-violet-500/16 dark:text-violet-400", <Globe className="h-4 w-4" />, "HTML", "html"],
  image: ["text-teal-700 bg-teal-50 border-teal-200/80 dark:text-teal-300 dark:bg-teal-500/16 dark:border-teal-900/70", "bg-teal-50 text-teal-600 dark:bg-teal-500/16 dark:text-teal-400", <ImageIcon className="h-4 w-4" />, "IMG", "png"],
  plan: ["text-indigo-700 bg-indigo-50 border-indigo-200/80 dark:text-indigo-300 dark:bg-indigo-500/16 dark:border-indigo-900/70", "bg-indigo-50 text-indigo-600 dark:bg-indigo-500/16 dark:text-indigo-400", <FileText className="h-4 w-4" />, "计划", "md"],
  code: ["text-zinc-700 bg-zinc-100 border-zinc-200 dark:text-zinc-300 dark:bg-zinc-800 dark:border-zinc-700", "bg-zinc-100 text-zinc-700 dark:bg-zinc-800 dark:text-zinc-300", <FileCode2 className="h-4 w-4" />, "CODE", ""],
}
const EXT_KIND: Record<string, string> = { pdf: "pdf", pptx: "ppt", ppt: "ppt", key: "ppt", xlsx: "sheet", xls: "sheet", csv: "sheet", docx: "doc", doc: "doc", html: "html", htm: "html", png: "image", jpg: "image", jpeg: "image", webp: "image", gif: "image", svg: "image" }
const triggerDownload = (url: string, name: string) => (e: MouseEvent) => {
  e.preventDefault()
  void downloadFileUrl(url, name)
}

export function resolveArtifactMeta(d: DeliverableItem): { kind: string; badge: string; ext: string; accentClass: string; iconBgClass: string; icon: ReactNode } {
  const path = d.path || ""
  const ext = (d.extension || (path.includes(".") ? path.split(".").pop()! : "") || "").toLowerCase()
  const raw = (d.kind || "").toLowerCase()
  const key = raw === "diff" ? "code" : KIND_SPECS[raw] ? raw : EXT_KIND[ext] ?? "doc"
  const [accentClass, iconBgClass, icon, fallbackBadge, fallbackExt] = KIND_SPECS[key]
  return {
    kind: key === "doc" ? (raw && raw !== "doc" ? raw : "document") : key,
    badge: key === "pdf" || key === "html" || key === "plan" ? fallbackBadge : ext ? ext.toUpperCase() : fallbackBadge,
    ext: ext || fallbackExt,
    accentClass,
    iconBgClass,
    icon,
  }
}

export function TurnImageGallery({ items, resolveRawFileUrl, onZoomImage }: { items: TurnMediaItem[]; resolveRawFileUrl: (path: string, download?: boolean) => string; onZoomImage: (img: { src: string; name: string; path?: string; downloadUrl?: string }) => void }) {
  if (!items?.length) return null
  return (
    <div className="my-2 flex flex-wrap gap-2.5">
      {items.map((item) => {
        const src = item.dataUrl || (item.path ? resolveRawFileUrl(item.path, false) : "")
        if (!src) return null
        const downloadUrl = item.path ? resolveRawFileUrl(item.path, true) : item.dataUrl
        const sizeLabel = formatFileSize(item.sizeBytes)
        return (
          <button key={item.id} type="button" onClick={() => onZoomImage({ src, name: item.name, path: item.path, downloadUrl })} className="group relative cursor-pointer overflow-hidden rounded-xl border border-zinc-200/90 bg-zinc-50 text-left shadow-2xs transition-[border-color,box-shadow] duration-150 hover:border-blue-300 hover:shadow-sm dark:border-zinc-800 dark:bg-zinc-900/70 dark:hover:border-blue-800">
            <div className="relative flex max-h-48 min-h-[96px] max-w-[260px] items-center justify-center overflow-hidden bg-zinc-100/70 dark:bg-zinc-950/60">
              <img src={src} alt={item.name} loading="lazy" className="max-h-48 w-auto max-w-[260px] object-contain transition-transform duration-200 group-hover:scale-[1.02]" />
              <span className="pointer-events-none absolute top-1.5 right-1.5 rounded-md bg-black/55 p-1 text-white opacity-0 transition-opacity group-hover:opacity-100"><Maximize2 className="h-3 w-3" /></span>
            </div>
            <div className="flex items-center justify-between gap-2 border-t border-zinc-200/70 bg-white/95 px-2.5 py-1.5 text-[12px] dark:border-zinc-800 dark:bg-zinc-900/90">
              <span className="max-w-[180px] truncate font-medium text-zinc-700 dark:text-zinc-200">{item.name}</span>
              {sizeLabel && <span className="shrink-0 font-mono text-[12px] text-zinc-400">{sizeLabel}</span>}
            </div>
          </button>
        )
      })}
    </div>
  )
}

export function ArtifactDeliverableCard({ deliverable, resolveRawFileUrl, onPreview }: { deliverable: DeliverableItem; resolveRawFileUrl: (path: string, download?: boolean) => string; onPreview: (d: DeliverableItem) => void }) {
  const meta = resolveArtifactMeta(deliverable)
  const sizeLabel = formatFileSize(deliverable.sizeBytes)
  const path = deliverable.path?.trim() || ""
  const thumbUrl = meta.kind === "image" && path ? resolveRawFileUrl(path, false) : null
  const downloadUrl = path ? resolveRawFileUrl(path, true) : null
  return (
    <div className="group flex w-full max-w-[420px] items-center gap-3 rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] p-2.5 transition-colors duration-250 ease-out hover:border-[var(--ai4j-border-strong)]">
      <button type="button" onClick={() => onPreview(deliverable)} className={thumbUrl ? "h-12 w-12 shrink-0 cursor-pointer overflow-hidden rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-2)]" : cn("flex h-11 w-11 shrink-0 cursor-pointer flex-col items-center justify-center rounded-[var(--ai4j-radius-md)]", meta.iconBgClass)}>
        {thumbUrl ? <img src={thumbUrl} alt={deliverable.title} className="h-full w-full object-cover" /> : <>{meta.icon}<span className="mt-0.5 text-[12px] font-semibold tracking-tight">{meta.badge}</span></>}
      </button>
      <button type="button" onClick={() => onPreview(deliverable)} className="min-w-0 flex-1 cursor-pointer text-left">
        <div className="flex items-center gap-1.5"><span className="truncate text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{deliverable.title}</span><span className={cn("shrink-0 rounded-[var(--ai4j-radius-xs)] border px-1.5 py-0 text-[12px] font-medium leading-4", meta.accentClass)}>{meta.badge}</span></div>
        <div className="mt-0.5 flex items-center gap-2 text-[12px] text-[var(--ai4j-text-muted)]">{sizeLabel && <span className="shrink-0 font-mono">{sizeLabel}</span>}<span className="truncate">{deliverable.summary || deliverable.path || "点击查看交付物"}</span></div>
      </button>
      <div className="flex shrink-0 items-center gap-1">
        <button type="button" onClick={() => onPreview(deliverable)} title="在右侧预览" className="inline-flex cursor-pointer items-center gap-1 rounded-[var(--ai4j-radius-md)] bg-[var(--radix-gray-3)] px-2.5 py-1.5 text-[12px] font-medium text-[var(--ai4j-text-primary)] transition-colors duration-250 ease-out hover:bg-[var(--radix-blue-3)] hover:text-[var(--radix-blue-11)]"><ExternalLink className="h-3.5 w-3.5" /><span>预览</span></button>
        {downloadUrl && <a href={downloadUrl} download={deliverable.title} title="下载产物文件" onClick={triggerDownload(downloadUrl, deliverable.path || deliverable.title)} className="inline-flex items-center justify-center rounded-[var(--ai4j-radius-md)] p-1.5 text-[var(--ai4j-text-muted)] transition-colors duration-250 ease-out hover:bg-[var(--radix-gray-3)] hover:text-[var(--ai4j-text-primary)]"><Download className="h-3.5 w-3.5" /></a>}
      </div>
    </div>
  )
}

export function ImageLightboxModal({ image, onClose }: { image: { src: string; name: string; path?: string; downloadUrl?: string } | null; onClose: () => void }) {
  useEffect(() => {
    if (!image) return
    const onKey = (e: KeyboardEvent) => { if (e.key === "Escape") onClose() }
    window.addEventListener("keydown", onKey)
    return () => window.removeEventListener("keydown", onKey)
  }, [image, onClose])
  if (!image) return null
  const lightbox = (
    <div role="dialog" aria-modal="true" aria-label={image.name} data-lightbox="image" onClick={onClose} className="fixed inset-0 z-[var(--ai4j-z-lightbox,130)] flex items-center justify-center bg-black/75 p-6 backdrop-blur-xs">
      <div onClick={(e) => e.stopPropagation()} className="flex max-h-[90vh] max-w-[90vw] flex-col overflow-hidden rounded-2xl border border-zinc-700/80 bg-zinc-950 shadow-2xl">
        <div className="flex items-center justify-between gap-4 border-b border-zinc-800 px-4 py-2.5 text-xs text-zinc-200">
          <div className="min-w-0"><div className="truncate font-medium">{image.name}</div>{image.path && <div className="truncate font-mono text-[12px] text-zinc-400">{image.path}</div>}</div>
          <div className="flex shrink-0 items-center gap-2">
            {image.downloadUrl && <a href={image.downloadUrl} download={image.name} onClick={triggerDownload(image.downloadUrl, image.path || image.name)} className="inline-flex items-center gap-1 rounded-lg bg-zinc-800 px-2.5 py-1 text-[12px] text-zinc-200 hover:bg-zinc-700"><Download className="h-3.5 w-3.5" /><span>下载</span></a>}
            <button type="button" onClick={onClose} aria-label="关闭" className="cursor-pointer rounded-lg p-1 text-zinc-400 hover:bg-zinc-800 hover:text-white"><X className="h-4 w-4" /></button>
          </div>
        </div>
        <div className="flex flex-1 items-center justify-center overflow-auto bg-zinc-950 p-4"><img src={image.src} alt={image.name} className="max-h-[78vh] max-w-[84vw] rounded-lg object-contain" /></div>
      </div>
    </div>
  )
  return typeof document !== "undefined" ? createPortal(lightbox, document.body) : lightbox
}

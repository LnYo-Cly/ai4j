import {
  Download,
  ExternalLink,
  FileCode2,
  FileSpreadsheet,
  FileText,
  Globe,
  Image as ImageIcon,
  Maximize2,
  Presentation,
  X,
} from "lucide-react"
import { useEffect } from "react"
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

export function resolveArtifactMeta(d: DeliverableItem): {
  kind: string
  badge: string
  ext: string
  accentClass: string
  iconBgClass: string
  icon: React.ReactNode
} {
  const path = d.path || ""
  const extFromPath = path.includes(".") ? path.split(".").pop()!.toLowerCase() : ""
  const ext = (d.extension || extFromPath || "").toLowerCase()
  const rawKind = (d.kind || "").toLowerCase()

  if (rawKind === "pdf" || ext === "pdf") {
    return {
      kind: "pdf",
      badge: "PDF",
      ext: ext || "pdf",
      accentClass: "text-rose-700 bg-rose-50 border-rose-200/80 dark:text-rose-300 dark:bg-rose-500/16 dark:border-rose-900/70",
      iconBgClass: "bg-rose-50 text-rose-600 dark:bg-rose-500/16 dark:text-rose-400",
      icon: <FileText className="h-4 w-4" />,
    }
  }
  if (rawKind === "ppt" || ext === "pptx" || ext === "ppt" || ext === "key") {
    return {
      kind: "ppt",
      badge: ext ? ext.toUpperCase() : "PPT",
      ext: ext || "pptx",
      accentClass: "text-orange-700 bg-orange-50 border-orange-200/80 dark:text-orange-300 dark:bg-orange-500/16 dark:border-orange-900/70",
      iconBgClass: "bg-orange-50 text-orange-600 dark:bg-orange-500/16 dark:text-orange-400",
      icon: <Presentation className="h-4 w-4" />,
    }
  }
  if (rawKind === "sheet" || ext === "xlsx" || ext === "xls" || ext === "csv") {
    return {
      kind: "sheet",
      badge: ext ? ext.toUpperCase() : "SHEET",
      ext: ext || "xlsx",
      accentClass: "text-emerald-700 bg-emerald-50 border-emerald-200/80 dark:text-emerald-300 dark:bg-emerald-500/16 dark:border-emerald-900/70",
      iconBgClass: "bg-emerald-50 text-emerald-600 dark:bg-emerald-500/16 dark:text-emerald-400",
      icon: <FileSpreadsheet className="h-4 w-4" />,
    }
  }
  if (rawKind === "doc" || ext === "docx" || ext === "doc") {
    return {
      kind: "doc",
      badge: ext ? ext.toUpperCase() : "DOC",
      ext: ext || "docx",
      accentClass: "text-blue-700 bg-blue-50 border-blue-200/80 dark:text-blue-300 dark:bg-blue-500/16 dark:border-blue-900/70",
      iconBgClass: "bg-blue-50 text-blue-600 dark:bg-blue-500/16 dark:text-blue-400",
      icon: <FileText className="h-4 w-4" />,
    }
  }
  if (rawKind === "html" || ext === "html" || ext === "htm") {
    return {
      kind: "html",
      badge: "HTML",
      ext: ext || "html",
      accentClass: "text-violet-700 bg-violet-50 border-violet-200/80 dark:text-violet-300 dark:bg-violet-500/16 dark:border-violet-900/70",
      iconBgClass: "bg-violet-50 text-violet-600 dark:bg-violet-500/16 dark:text-violet-400",
      icon: <Globe className="h-4 w-4" />,
    }
  }
  if (
    rawKind === "image" ||
    ["png", "jpg", "jpeg", "webp", "gif", "svg"].includes(ext)
  ) {
    return {
      kind: "image",
      badge: ext ? ext.toUpperCase() : "IMG",
      ext: ext || "png",
      accentClass: "text-teal-700 bg-teal-50 border-teal-200/80 dark:text-teal-300 dark:bg-teal-500/16 dark:border-teal-900/70",
      iconBgClass: "bg-teal-50 text-teal-600 dark:bg-teal-500/16 dark:text-teal-400",
      icon: <ImageIcon className="h-4 w-4" />,
    }
  }
  if (rawKind === "plan") {
    return {
      kind: "plan",
      badge: "计划",
      ext: ext || "md",
      accentClass: "text-indigo-700 bg-indigo-50 border-indigo-200/80 dark:text-indigo-300 dark:bg-indigo-500/16 dark:border-indigo-900/70",
      iconBgClass: "bg-indigo-50 text-indigo-600 dark:bg-indigo-500/16 dark:text-indigo-400",
      icon: <FileText className="h-4 w-4" />,
    }
  }
  if (rawKind === "code" || rawKind === "diff") {
    return {
      kind: "code",
      badge: ext ? ext.toUpperCase() : "CODE",
      ext,
      accentClass: "text-zinc-700 bg-zinc-100 border-zinc-200 dark:text-zinc-300 dark:bg-zinc-800 dark:border-zinc-700",
      iconBgClass: "bg-zinc-100 text-zinc-700 dark:bg-zinc-800 dark:text-zinc-300",
      icon: <FileCode2 className="h-4 w-4" />,
    }
  }
  return {
    kind: rawKind || "document",
    badge: ext ? ext.toUpperCase() : "DOC",
    ext,
    accentClass: "text-blue-700 bg-blue-50 border-blue-200/80 dark:text-blue-300 dark:bg-blue-500/16 dark:border-blue-900/70",
    iconBgClass: "bg-blue-50 text-blue-600 dark:bg-blue-500/16 dark:text-blue-400",
    icon: <FileText className="h-4 w-4" />,
  }
}

export function TurnImageGallery({
  items,
  resolveRawFileUrl,
  onZoomImage,
}: {
  items: TurnMediaItem[]
  resolveRawFileUrl: (path: string, download?: boolean) => string
  onZoomImage: (img: { src: string; name: string; path?: string; downloadUrl?: string }) => void
}) {
  if (!items || items.length === 0) return null
  return (
    <div className="my-2 flex flex-wrap gap-2.5">
      {items.map((item) => {
        const src = item.dataUrl || (item.path ? resolveRawFileUrl(item.path, false) : "")
        if (!src) return null
        const downloadUrl = item.path ? resolveRawFileUrl(item.path, true) : item.dataUrl
        const sizeLabel = formatFileSize(item.sizeBytes)
        return (
          <button
            key={item.id}
            type="button"
            onClick={() => onZoomImage({ src, name: item.name, path: item.path, downloadUrl })}
            className="group relative overflow-hidden rounded-xl border border-zinc-200/90 bg-zinc-50 text-left shadow-2xs transition-all hover:border-blue-300 hover:shadow-sm dark:border-zinc-800 dark:bg-zinc-900/70 dark:hover:border-blue-800 cursor-pointer"
          >
            <div className="relative flex max-h-48 min-h-[96px] max-w-[260px] items-center justify-center overflow-hidden bg-zinc-100/70 dark:bg-zinc-950/60">
              <img
                src={src}
                alt={item.name}
                loading="lazy"
                className="max-h-48 w-auto max-w-[260px] object-contain transition-transform duration-200 group-hover:scale-[1.02]"
              />
              <span className="pointer-events-none absolute top-1.5 right-1.5 rounded-md bg-black/55 p-1 text-white opacity-0 transition-opacity group-hover:opacity-100">
                <Maximize2 className="h-3 w-3" />
              </span>
            </div>
            <div className="flex items-center justify-between gap-2 border-t border-zinc-200/70 bg-white/95 px-2.5 py-1.5 text-[11px] dark:border-zinc-800 dark:bg-zinc-900/90">
              <span className="max-w-[180px] truncate font-medium text-zinc-700 dark:text-zinc-200">
                {item.name}
              </span>
              {sizeLabel && <span className="shrink-0 font-mono text-[10px] text-zinc-400">{sizeLabel}</span>}
            </div>
          </button>
        )
      })}
    </div>
  )
}

export function ArtifactDeliverableCard({
  deliverable,
  resolveRawFileUrl,
  onPreview,
}: {
  deliverable: DeliverableItem
  resolveRawFileUrl: (path: string, download?: boolean) => string
  onPreview: (d: DeliverableItem) => void
}) {
  const meta = resolveArtifactMeta(deliverable)
  const sizeLabel = formatFileSize(deliverable.sizeBytes)
  const hasPath = Boolean(deliverable.path && deliverable.path.trim())
  const thumbUrl = meta.kind === "image" && hasPath ? resolveRawFileUrl(deliverable.path!, false) : null
  const downloadUrl = hasPath ? resolveRawFileUrl(deliverable.path!, true) : null

  return (
    <div className="group flex w-full max-w-[420px] items-center gap-3 rounded-2xl border border-zinc-200/90 bg-white p-2.5 shadow-2xs transition-all hover:border-blue-300/90 hover:shadow-xs dark:border-zinc-800 dark:bg-zinc-900/80 dark:hover:border-blue-800">
      {/* File Type Icon or Live Image Thumbnail */}
      {thumbUrl ? (
        <button
          type="button"
          onClick={() => onPreview(deliverable)}
          className="h-12 w-12 shrink-0 overflow-hidden rounded-xl border border-zinc-200/80 bg-zinc-100 dark:border-zinc-700 dark:bg-zinc-950 cursor-pointer"
        >
          <img src={thumbUrl} alt={deliverable.title} className="h-full w-full object-cover" />
        </button>
      ) : (
        <button
          type="button"
          onClick={() => onPreview(deliverable)}
          className={cn(
            "flex h-11 w-11 shrink-0 flex-col items-center justify-center rounded-xl transition-transform group-hover:scale-[1.03] cursor-pointer",
            meta.iconBgClass,
          )}
        >
          {meta.icon}
          <span className="mt-0.5 text-[9px] font-bold tracking-tight">{meta.badge}</span>
        </button>
      )}

      {/* Title, Metadata, Summary */}
      <button
        type="button"
        onClick={() => onPreview(deliverable)}
        className="min-w-0 flex-1 text-left cursor-pointer"
      >
        <div className="flex items-center gap-1.5">
          <span className="truncate text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">
            {deliverable.title}
          </span>
          <span
            className={cn(
              "shrink-0 rounded border px-1.5 py-0 text-[10px] font-semibold leading-4",
              meta.accentClass,
            )}
          >
            {meta.badge}
          </span>
        </div>
        <div className="mt-0.5 flex items-center gap-1.5 text-[11px] text-zinc-400">
          {sizeLabel && <span className="shrink-0 font-mono">{sizeLabel}</span>}
          {sizeLabel && (deliverable.summary || deliverable.path) && <span>·</span>}
          <span className="truncate">{deliverable.summary || deliverable.path || "点击查看交付物"}</span>
        </div>
      </button>

      {/* Actions */}
      <div className="flex shrink-0 items-center gap-1">
        <button
          type="button"
          onClick={() => onPreview(deliverable)}
          title="在右侧预览"
          className="inline-flex items-center gap-1 rounded-lg bg-zinc-100 px-2.5 py-1.5 text-[11.5px] font-medium text-zinc-700 transition-colors hover:bg-blue-50 hover:text-blue-700 dark:bg-zinc-800 dark:text-zinc-200 dark:hover:bg-blue-500/16 dark:hover:text-blue-300 cursor-pointer"
        >
          <ExternalLink className="h-3 w-3" />
          <span>预览</span>
        </button>
        {downloadUrl && (
          <a
            href={downloadUrl}
            download={deliverable.title}
            title="下载产物文件"
            onClick={(e) => {
              e.preventDefault()
              void downloadFileUrl(downloadUrl, deliverable.path || deliverable.title)
            }}
            className="inline-flex items-center justify-center rounded-lg p-1.5 text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-100"
          >
            <Download className="h-3.5 w-3.5" />
          </a>
        )}
      </div>
    </div>
  )
}

export function ImageLightboxModal({
  image,
  onClose,
}: {
  image: { src: string; name: string; path?: string; downloadUrl?: string } | null
  onClose: () => void
}) {
  useEffect(() => {
    if (!image) return
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose()
    }
    window.addEventListener("keydown", onKey)
    return () => window.removeEventListener("keydown", onKey)
  }, [image, onClose])

  if (!image) return null
  const lightbox = (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={image.name}
      data-lightbox="image"
      onClick={onClose}
      className="fixed inset-0 z-[var(--ai4j-z-lightbox,130)] flex items-center justify-center bg-black/75 p-6 backdrop-blur-xs"
    >
      <div
        onClick={(e) => e.stopPropagation()}
        className="flex max-h-[90vh] max-w-[90vw] flex-col overflow-hidden rounded-2xl border border-zinc-700/80 bg-zinc-950 shadow-2xl"
      >
        <div className="flex items-center justify-between gap-4 border-b border-zinc-800 px-4 py-2.5 text-xs text-zinc-200">
          <div className="min-w-0">
            <div className="truncate font-medium">{image.name}</div>
            {image.path && <div className="truncate font-mono text-[11px] text-zinc-400">{image.path}</div>}
          </div>
          <div className="flex shrink-0 items-center gap-2">
            {image.downloadUrl && (
              <a
                href={image.downloadUrl}
                download={image.name}
                onClick={(e) => {
                  e.preventDefault()
                  if (image.downloadUrl) {
                    void downloadFileUrl(image.downloadUrl, image.path || image.name)
                  }
                }}
                className="inline-flex items-center gap-1 rounded-lg bg-zinc-800 px-2.5 py-1 text-[11.5px] text-zinc-200 hover:bg-zinc-700"
              >
                <Download className="h-3.5 w-3.5" />
                <span>下载</span>
              </a>
            )}
            <button
              type="button"
              onClick={onClose}
              aria-label="关闭"
              className="rounded-lg p-1 text-zinc-400 hover:bg-zinc-800 hover:text-white cursor-pointer"
            >
              <X className="h-4 w-4" />
            </button>
          </div>
        </div>
        <div className="flex flex-1 items-center justify-center overflow-auto bg-zinc-950 p-4">
          <img
            src={image.src}
            alt={image.name}
            className="max-h-[78vh] max-w-[84vw] rounded-lg object-contain"
          />
        </div>
      </div>
    </div>
  )
  return typeof document !== "undefined" ? createPortal(lightbox, document.body) : lightbox
}

import {
  AlertTriangle, CheckCircle2, ChevronRight, Cloud, Copy, Download, ExternalLink, FileCode2,
  FileSpreadsheet, FileText, GitCommit, Globe, HardDrive, Image as ImageIcon,
  Maximize2, Presentation, Terminal, X,
} from "lucide-react"
import { type MouseEvent, type ReactNode, useEffect } from "react"
import { createPortal } from "react-dom"
import { useTranslation } from "react-i18next"
import {
  buildLocalOnlyExportPatchHint,
  normalizeDeliverableItem,
  type NormalizedDeliverableView,
} from "@/lib/deliverableHonesty"
import { downloadFileUrl } from "@/lib/externalLinks"
import { cn, formatFileSize } from "@/lib/utils"
import type { DeliverableAvailabilityScope, DeliverableItem, TurnMediaItem } from "@/types"

export { formatFileSize }

const KIND_SPECS: Record<string, [string, string, ReactNode, string, string]> = {
  pdf: ["text-[var(--radix-red-11)] bg-[var(--radix-red-3)] border-[var(--radix-red-6)]", "bg-[var(--radix-red-3)] text-[var(--radix-red-11)]", <FileText className="h-4 w-4" />, "PDF", "pdf"],
  ppt: ["text-[var(--radix-amber-11)] bg-[var(--radix-amber-3)] border-[var(--radix-amber-6)]", "bg-[var(--radix-amber-3)] text-[var(--radix-amber-11)]", <Presentation className="h-4 w-4" />, "PPT", "pptx"],
  sheet: ["text-[var(--radix-green-11)] bg-[var(--radix-green-3)] border-[var(--radix-green-6)]", "bg-[var(--radix-green-3)] text-[var(--radix-green-11)]", <FileSpreadsheet className="h-4 w-4" />, "SHEET", "xlsx"],
  doc: ["text-[var(--radix-blue-11)] bg-[var(--radix-blue-3)] border-[var(--radix-blue-6)]", "bg-[var(--radix-blue-3)] text-[var(--radix-blue-11)]", <FileText className="h-4 w-4" />, "DOC", "docx"],
  html: ["text-[var(--radix-violet-11)] bg-[var(--radix-violet-3)] border-[var(--radix-violet-6)]", "bg-[var(--radix-violet-3)] text-[var(--radix-violet-11)]", <Globe className="h-4 w-4" />, "HTML", "html"],
  image: ["text-[var(--radix-teal-11)] bg-[var(--radix-teal-3)] border-[var(--radix-teal-6)]", "bg-[var(--radix-teal-3)] text-[var(--radix-teal-11)]", <ImageIcon className="h-4 w-4" />, "IMG", "png"],
  plan: ["text-[var(--radix-blue-11)] bg-[var(--radix-blue-3)] border-[var(--radix-blue-6)]", "bg-[var(--radix-blue-3)] text-[var(--radix-blue-11)]", <FileText className="h-4 w-4" />, "PLAN", "md"],
  code: ["text-[var(--ai4j-text-secondary)] bg-[var(--ai4j-surface-2)] border-[var(--ai4j-border-default)]", "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-secondary)]", <FileCode2 className="h-4 w-4" />, "CODE", ""],
}
const EXT_KIND: Record<string, string> = { pdf: "pdf", pptx: "ppt", ppt: "ppt", key: "ppt", xlsx: "sheet", xls: "sheet", csv: "sheet", docx: "doc", doc: "doc", html: "html", htm: "html", png: "image", jpg: "image", jpeg: "image", webp: "image", gif: "image", svg: "image" }
const triggerDownload = (url: string, name: string) => (e: MouseEvent) => {
  e.preventDefault()
  void downloadFileUrl(url, name)
}

export function resolveArtifactMeta(d: Pick<DeliverableItem, "path" | "extension" | "kind">): { kind: string; badge: string; ext: string; accentClass: string; iconBgClass: string; icon: ReactNode } {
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

const SCOPE_PILL_BASE = "inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-[var(--ai4j-radius-xs)] border px-1.5 py-0.5 text-xs font-medium leading-tight select-none"

export function DeliverableScopeBadge({ scope, compact = false }: { scope: DeliverableAvailabilityScope; compact?: boolean }) {
  const { t } = useTranslation()
  if (scope === "CENTER_PUBLISHED") {
    return (
      <span
        data-testid="deliverable-scope-badge"
        data-availability-scope="CENTER_PUBLISHED"
        className={cn(SCOPE_PILL_BASE, "border-[var(--ai4j-success-border)] bg-[var(--ai4j-success-soft)]/50 text-[var(--ai4j-success)]")}
      >
        <Cloud className="h-3 w-3 shrink-0" />
        <span>{t(compact ? "overviewPanel.scopeCenterPublished" : "rightDock.deliverables.scopeCenterPublished")}</span>
      </span>
    )
  }
  if (scope === "REPO_REF") {
    return (
      <span
        data-testid="deliverable-scope-badge"
        data-availability-scope="REPO_REF"
        className={cn(SCOPE_PILL_BASE, "border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)]/50 text-[var(--ai4j-accent-text)]")}
      >
        <GitCommit className="h-3 w-3 shrink-0" />
        <span>{t(compact ? "overviewPanel.scopeRepoRef" : "rightDock.deliverables.scopeRepoRef")}</span>
      </span>
    )
  }
  return (
    <span
      data-testid="deliverable-scope-badge"
      data-availability-scope="LOCAL_ONLY"
      className={cn(SCOPE_PILL_BASE, "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)]")}
    >
      <HardDrive className="h-3 w-3 shrink-0" />
      <span>{t(compact ? "overviewPanel.scopeLocalOnly" : "rightDock.deliverables.scopeLocalOnly")}</span>
    </span>
  )
}

function copyTextSafe(text: string, onToast?: (msg: string) => void, toastMsg?: string) {
  if (typeof navigator !== "undefined" && navigator.clipboard?.writeText) {
    void navigator.clipboard.writeText(text)
  }
  if (toastMsg) onToast?.(toastMsg)
}

export function DeliverableHonestMetadata({
  view,
  compact = false,
  collapsible = false,
  onToast,
}: {
  view: NormalizedDeliverableView
  compact?: boolean
  collapsible?: boolean
  onToast?: (msg: string) => void
}) {
  const { t } = useTranslation()
  const hasDetails = Boolean(
    view.producer
    || view.accessibleLocation
    || view.isLocalOnly
    || view.verificationSummary
    || view.uncoveredItems.length > 0,
  )
  if (!hasDetails) return null

  const patchCmd = view.isLocalOnly ? buildLocalOnlyExportPatchHint(view) : ""
  const actionBtnCls = "inline-flex cursor-pointer items-center gap-1 rounded-[var(--ai4j-radius-xs)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 py-0.5 text-xs font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:text-[var(--ai4j-text-primary)]"

  const detailsBody = (
    <div className={cn("flex flex-col", compact ? "gap-1.5" : "gap-2")}>
      {(view.producer || view.accessibleLocation) && (
        <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1 text-xs text-[var(--ai4j-text-muted)]">
          {view.producer && (
            <span data-testid="deliverable-producer" className="inline-flex items-center gap-1 font-mono">
              <span>{t("rightDock.deliverables.producerLabel")}:</span>
              <span className="text-[var(--ai4j-text-secondary)]">{view.producer}</span>
            </span>
          )}
          {view.accessibleLocation && (
            view.isShareableUrl ? (
              <a
                href={view.accessibleLocation}
                target="_blank"
                rel="noopener noreferrer"
                data-testid="deliverable-remote-link"
                className="inline-flex min-w-0 max-w-full items-center gap-1 truncate font-mono text-[var(--ai4j-accent-text)] underline-offset-2 hover:underline"
              >
                <ExternalLink className="h-3 w-3 shrink-0" />
                <span className="truncate">{view.accessibleLocation}</span>
              </a>
            ) : (
              <span data-testid="deliverable-location-text" className="min-w-0 max-w-full truncate font-mono text-[var(--ai4j-text-secondary)]">
                {view.accessibleLocation}
              </span>
            )
          )}
        </div>
      )}

      {view.isLocalOnly && (
        <div
          data-testid="deliverable-local-only-hint"
          className="flex flex-col gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-2 text-xs text-[var(--ai4j-text-secondary)]"
        >
          <span className="leading-relaxed text-[var(--ai4j-text-muted)]">{t("rightDock.deliverables.localOnlyHint")}</span>
          <div className="flex flex-wrap items-center gap-1.5">
            {view.accessibleLocation && (
              <button
                type="button"
                data-testid="deliverable-copy-local-path"
                onClick={() => copyTextSafe(view.accessibleLocation!, onToast, t("rightDock.deliverables.copiedPathToast"))}
                className={actionBtnCls}
              >
                <Copy className="h-3 w-3" />
                <span>{t("rightDock.deliverables.copyLocalPath")}</span>
              </button>
            )}
            <button
              type="button"
              data-testid="deliverable-copy-patch-cmd"
              onClick={() => copyTextSafe(patchCmd, onToast, t("rightDock.deliverables.copiedPatchToast"))}
              className={actionBtnCls}
            >
              <Terminal className="h-3 w-3" />
              <span>{t("rightDock.deliverables.copyExportPatch")}</span>
            </button>
          </div>
        </div>
      )}

      {!view.isLocalOnly && view.accessibleLocation && !view.isShareableUrl && (
        <div className="flex items-center gap-1.5">
          <button
            type="button"
            data-testid="deliverable-copy-ref"
            onClick={() => copyTextSafe(view.accessibleLocation!, onToast, t("rightDock.deliverables.copiedRefToast"))}
            className={actionBtnCls}
          >
            <Copy className="h-3 w-3" />
            <span>{t("rightDock.deliverables.copyLocation")}</span>
          </button>
        </div>
      )}

      {view.verificationSummary && (
        <div data-testid="deliverable-verification-summary" className="flex items-start gap-1.5 text-xs text-[var(--ai4j-text-secondary)]">
          <CheckCircle2 className="mt-0.5 h-3.5 w-3.5 shrink-0 text-[var(--ai4j-success)]" />
          <span className="min-w-0 flex-1 leading-snug">{view.verificationSummary}</span>
        </div>
      )}

      {view.uncoveredItems.length > 0 && (
        <div
          data-testid="deliverable-uncovered-items"
          className="flex flex-col gap-1 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1.5 text-xs"
        >
          <div className="flex items-center gap-1.5 font-medium text-[var(--ai4j-warning)]">
            <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
            <span>{t("rightDock.deliverables.uncoveredLabel")}</span>
            <span className="font-mono tabular-nums text-[var(--ai4j-text-dim)]">{view.uncoveredItems.length}</span>
          </div>
          <ul className="list-disc pl-4 text-[var(--ai4j-text-secondary)]">
            {view.uncoveredItems.map((item) => <li key={item} className="leading-snug">{item}</li>)}
          </ul>
        </div>
      )}
    </div>
  )

  if (!collapsible) return detailsBody

  const gapCount = view.uncoveredItems.length
  const summaryLabel = view.verificationSummary && gapCount > 0
    ? `${t("rightDock.deliverables.detailsVerified")} · ${t("rightDock.deliverables.detailsGaps", { count: gapCount })}`
    : view.verificationSummary
      ? `${t("rightDock.deliverables.detailsVerified")} · ${t("rightDock.deliverables.detailsSource")}`
      : gapCount > 0
        ? `${t("rightDock.deliverables.detailsGaps", { count: gapCount })} · ${t("rightDock.deliverables.detailsSource")}`
        : view.isLocalOnly
          ? t("rightDock.deliverables.detailsLocalPath")
          : t("rightDock.deliverables.detailsSource")

  return (
    <details
      data-testid="deliverable-details-disclosure"
      className="group/details border-t border-[var(--ai4j-border-subtle)] pt-1.5"
    >
      <summary className="flex cursor-pointer list-none items-center justify-between gap-2 rounded-[var(--ai4j-radius-sm)] py-0.5 text-xs text-[var(--ai4j-text-muted)] transition-colors hover:text-[var(--ai4j-text-primary)] [&::-webkit-details-marker]:hidden">
        <span className="flex min-w-0 items-center gap-1.5">
          {gapCount > 0 ? (
            <AlertTriangle className="h-3 w-3 shrink-0 text-[var(--ai4j-warning)]" />
          ) : view.verificationSummary ? (
            <CheckCircle2 className="h-3 w-3 shrink-0 text-[var(--ai4j-success)]" />
          ) : null}
          <span className="truncate">{summaryLabel}</span>
        </span>
        <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)] transition-transform duration-150 group-open/details:rotate-90" />
      </summary>
      <div className="mt-2">{detailsBody}</div>
    </details>
  )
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
          <button key={item.id} type="button" onClick={() => onZoomImage({ src, name: item.name, path: item.path, downloadUrl })} className="group relative cursor-pointer overflow-hidden rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-left shadow-[var(--ai4j-shadow-sm)] transition-[border-color,box-shadow] duration-150 hover:border-[var(--ai4j-accent-border)]">
            <div className="relative flex max-h-48 min-h-[96px] max-w-[260px] items-center justify-center overflow-hidden bg-[var(--ai4j-surface-2)]">
              <img src={src} alt={item.name} loading="lazy" className="max-h-48 w-auto max-w-[260px] object-contain" />
              <span className="pointer-events-none absolute top-1.5 right-1.5 rounded-[var(--ai4j-radius-sm)] bg-black/60 p-1 text-white opacity-0 transition-opacity group-hover:opacity-100"><Maximize2 className="h-3 w-3" /></span>
            </div>
            <div className="flex items-center justify-between gap-2 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1.5 text-xs">
              <span className="max-w-[180px] truncate font-medium text-[var(--ai4j-text-primary)]">{item.name}</span>
              {sizeLabel && <span className="shrink-0 font-mono tabular-nums text-xs text-[var(--ai4j-text-dim)]">{sizeLabel}</span>}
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
  onToast,
}: {
  deliverable: DeliverableItem
  resolveRawFileUrl?: (path: string, download?: boolean) => string
  onPreview?: (d: DeliverableItem) => void
  onToast?: (msg: string) => void
}) {
  const { t } = useTranslation()
  const view = normalizeDeliverableItem(deliverable)
  const meta = resolveArtifactMeta(deliverable)
  const sizeLabel = formatFileSize(deliverable.sizeBytes)
  const path = view.path || ""
  const thumbUrl = meta.kind === "image" && path && resolveRawFileUrl ? resolveRawFileUrl(path, false) : null
  const downloadUrl = view.isLocalOnly && path && resolveRawFileUrl ? resolveRawFileUrl(path, true) : null

  return (
    <div
      data-testid={`deliverable-card-${view.id}`}
      data-availability-scope={view.availabilityScope}
      className="group flex w-full max-w-[460px] flex-col gap-2 rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3 transition-colors duration-150 hover:border-[var(--ai4j-border-strong)]"
    >
      <div className="flex items-center gap-2.5">
        <button
          type="button"
          onClick={() => onPreview?.(deliverable)}
          aria-label={view.title}
          className={thumbUrl ? "h-9 w-9 shrink-0 cursor-pointer overflow-hidden rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-2)]" : cn("flex h-9 w-9 shrink-0 cursor-pointer items-center justify-center rounded-[var(--ai4j-radius-md)]", meta.iconBgClass)}
        >
          {thumbUrl ? <img src={thumbUrl} alt={view.title} className="h-full w-full object-cover" /> : meta.icon}
        </button>
        <div className="min-w-0 flex-1">
          <button
            type="button"
            onClick={() => onPreview?.(deliverable)}
            className="block w-full cursor-pointer truncate text-left text-[14px] font-semibold leading-snug text-[var(--ai4j-text-primary)] hover:text-[var(--ai4j-accent-text)]"
          >
            {view.title}
          </button>
          <div className="mt-0.5 flex flex-wrap items-center gap-1.5 text-xs text-[var(--ai4j-text-muted)]">
            {view.submissionVersion && (
              <span data-testid="deliverable-version-badge" className="shrink-0 font-mono text-xs text-[var(--ai4j-text-dim)]">
                {view.submissionVersion}
              </span>
            )}
            {sizeLabel && <span className="shrink-0 font-mono tabular-nums text-[var(--ai4j-text-dim)]">{sizeLabel}</span>}
            <DeliverableScopeBadge scope={view.availabilityScope} />
          </div>
        </div>
        <div className="flex shrink-0 items-center gap-1">
          {view.isShareableUrl && view.accessibleLocation ? (
            <a
              href={view.accessibleLocation}
              target="_blank"
              rel="noopener noreferrer"
              title={t("rightDock.deliverables.openPublishedLink")}
              className="inline-flex items-center gap-1 rounded-[var(--ai4j-radius-md)] bg-[var(--ai4j-surface-2)] px-2.5 py-1.5 text-xs font-medium text-[var(--ai4j-text-primary)] transition-colors hover:bg-[var(--ai4j-accent-soft)] hover:text-[var(--ai4j-accent-text)]"
            >
              <ExternalLink className="h-3.5 w-3.5" />
              <span>{t("rightDock.deliverables.openPublishedLink")}</span>
            </a>
          ) : onPreview ? (
            <button
              type="button"
              onClick={() => onPreview(deliverable)}
              title={t("rightDock.deliverables.previewTip")}
              className="inline-flex cursor-pointer items-center gap-1 rounded-[var(--ai4j-radius-md)] bg-[var(--ai4j-surface-2)] px-2.5 py-1.5 text-xs font-medium text-[var(--ai4j-text-primary)] transition-colors hover:bg-[var(--ai4j-accent-soft)] hover:text-[var(--ai4j-accent-text)]"
            >
              <ExternalLink className="h-3.5 w-3.5" />
              <span>{t("rightDock.deliverables.previewAction")}</span>
            </button>
          ) : null}
          {downloadUrl && (
            <button
              type="button"
              title={t("rightDock.deliverables.downloadTip")}
              aria-label={t("rightDock.deliverables.downloadTip")}
              onClick={triggerDownload(downloadUrl, path || view.title)}
              className="inline-flex cursor-pointer items-center justify-center rounded-[var(--ai4j-radius-md)] p-1.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]"
            >
              <Download className="h-3.5 w-3.5" />
            </button>
          )}
        </div>
      </div>

      {view.summary && (
        <p className="truncate text-xs leading-relaxed text-[var(--ai4j-text-secondary)]">{view.summary}</p>
      )}

      <DeliverableHonestMetadata view={view} compact collapsible onToast={onToast} />
    </div>
  )
}

export function ImageLightboxModal({ image, onClose }: { image: { src: string; name: string; path?: string; downloadUrl?: string } | null; onClose: () => void }) {
  const { t } = useTranslation()
  useEffect(() => {
    if (!image) return
    const onKey = (e: KeyboardEvent) => { if (e.key === "Escape") onClose() }
    window.addEventListener("keydown", onKey)
    return () => window.removeEventListener("keydown", onKey)
  }, [image, onClose])
  if (!image) return null
  const lightbox = (
    <div role="dialog" aria-modal="true" aria-label={image.name} data-lightbox="image" onClick={onClose} className="fixed inset-0 z-[var(--ai4j-z-lightbox,130)] flex items-center justify-center bg-black/75 p-6 backdrop-blur-xs">
      <div onClick={(e) => e.stopPropagation()} className="flex max-h-[90vh] max-w-[90vw] flex-col overflow-hidden rounded-[var(--ai4j-radius-xl)] border border-[var(--ai4j-border-strong)] bg-[var(--ai4j-surface-0)] shadow-[var(--ai4j-shadow-lg)]">
        <div className="flex items-center justify-between gap-4 border-b border-[var(--ai4j-border-default)] px-4 py-2.5 text-xs text-[var(--ai4j-text-primary)]">
          <div className="min-w-0">
            <div className="truncate font-medium">{image.name}</div>
            {image.path && <div className="truncate font-mono text-xs text-[var(--ai4j-text-muted)]">{image.path}</div>}
          </div>
          <div className="flex shrink-0 items-center gap-2">
            {image.downloadUrl && (
              <button type="button" onClick={triggerDownload(image.downloadUrl, image.path || image.name)} className="inline-flex cursor-pointer items-center gap-1 rounded-[var(--ai4j-radius-md)] bg-[var(--ai4j-surface-2)] px-2.5 py-1 text-xs text-[var(--ai4j-text-primary)] transition-colors hover:bg-[var(--ai4j-surface-3)]">
                <Download className="h-3.5 w-3.5" />
                <span>{t("rightDock.deliverables.download")}</span>
              </button>
            )}
            <button type="button" onClick={onClose} aria-label={t("common.close")} className="cursor-pointer rounded-[var(--ai4j-radius-md)] p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]">
              <X className="h-4 w-4" />
            </button>
          </div>
        </div>
        <div className="flex flex-1 items-center justify-center overflow-auto bg-[var(--ai4j-surface-1)] p-4">
          <img src={image.src} alt={image.name} className="max-h-[78vh] max-w-[84vw] rounded-[var(--ai4j-radius-md)] object-contain" />
        </div>
      </div>
    </div>
  )
  return typeof document !== "undefined" ? createPortal(lightbox, document.body) : lightbox
}

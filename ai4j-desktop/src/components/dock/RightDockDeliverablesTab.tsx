import {
  AlertTriangle, Check, CheckCircle2, ChevronLeft, ChevronRight, Copy, Download, ExternalLink, FileCode2, FileText, Globe, Loader2,
} from "lucide-react"
import { type MouseEvent, useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  DeliverableHonestMetadata,
  DeliverableScopeBadge,
  resolveArtifactMeta,
} from "@/components/ai/DeliverableCard"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { MermaidDiagramBlock } from "@/components/ai/MermaidDiagramBlock"
import { PierreCodeSurface } from "@/components/ai/PierreCodeViewer"
import { normalizeDeliverableItem } from "@/lib/deliverableHonesty"
import { downloadFileUrl } from "@/lib/externalLinks"
import { cn, formatFileSize } from "@/lib/utils"
import type { DeliverableItem, DocumentPreviewPayload, FileReadResult } from "@/types"

const HEADER_ACTION_BTN = "inline-flex h-7 shrink-0 cursor-pointer items-center gap-1 rounded-md px-2 text-xs font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
const HEADER_ICON_BTN = "inline-flex h-7 w-7 shrink-0 cursor-pointer items-center justify-center rounded-md text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"

export interface RightDockDeliverablesTabProps {
  client: DesktopDaemonClient
  deliverables: DeliverableItem[]
  selectedDeliverable: DeliverableItem | null
  previewFile: FileReadResult | null
  onSelectDeliverable: (d: DeliverableItem | null) => void
  onOpenFile: (path: string) => void
  onOpenInLivePreview: (target: string) => void
  onZoomImage?: (img: { src: string; name: string; path?: string; downloadUrl?: string }) => void
  onToast?: (msg: string) => void
}

const onDownload = (url: string, name: string) => (e: MouseEvent) => {
  e.preventDefault()
  void downloadFileUrl(url, name)
}

const SimpleTable = ({ rows, sticky, nowrap }: { rows: string[][]; sticky?: boolean; nowrap?: boolean }) => (
  <table className="w-full border-collapse text-[13px]">
    <tbody>
      {rows.map((row, ri) => (
        <tr key={ri} className={ri === 0 ? cn(sticky && "sticky top-0", "bg-[var(--ai4j-surface-2)]", sticky ? "font-semibold" : "font-medium") : "border-t border-[var(--ai4j-border-subtle)]"}>
          {row.map((cell, ci) => <td key={ci} className={cn("px-2 py-1 text-[var(--ai4j-text-secondary)]", nowrap && "whitespace-nowrap")}>{cell}</td>)}
        </tr>
      ))}
    </tbody>
  </table>
)

const LivePreviewBtn = ({ label, compact, onClick }: { label: string; compact?: boolean; onClick: () => void }) => (
  <button type="button" onClick={onClick} className={cn("inline-flex cursor-pointer items-center gap-1 rounded border border-[var(--ai4j-accent)]/35 bg-[var(--ai4j-accent-soft)] text-[13px] font-medium text-[var(--ai4j-accent)] transition-opacity hover:opacity-85", compact ? "px-1.5 py-0.5" : "px-2 py-0.5")}>
    <Globe className="h-3 w-3" /><span>{label}</span>
  </button>
)

const DeliverableMd = ({ content, client, onZoomImage }: { content: string; client: DesktopDaemonClient; onZoomImage?: RightDockDeliverablesTabProps["onZoomImage"] }) => (
  <div className="prose prose-xs max-w-none dark:prose-invert">
    <MarkdownRenderer
      content={content}
      resolveImageUrl={(src) => client.resolveRawFileUrl(src, false)}
      onImageClick={onZoomImage ? (info) => onZoomImage({ ...info, downloadUrl: info.path ? client.resolveRawFileUrl(info.path, true) : undefined }) : undefined}
    />
  </div>
)

export function RightDockDeliverablesTab({
  client, deliverables, selectedDeliverable, previewFile,
  onSelectDeliverable, onOpenFile, onOpenInLivePreview, onZoomImage, onToast,
}: RightDockDeliverablesTabProps) {
  const { t } = useTranslation()
  const [docPreview, setDocPreview] = useState<DocumentPreviewPayload | null>(null)
  const [docLoading, setDocLoading] = useState(false)
  const [slideIdx, setSlideIdx] = useState(0)
  const [sheetIdx, setSheetIdx] = useState(0)
  const [copiedId, setCopiedId] = useState<string | null>(null)

  const handleCopyDeliverable = (d: DeliverableItem) => {
    const text = (docPreview?.content || d.content || d.summary || d.path || d.title || "").trim()
    if (!text) return
    void navigator.clipboard?.writeText(text)
    setCopiedId(d.id)
    onToast?.(t("chatModern.copied"))
    window.setTimeout(() => setCopiedId((cur) => (cur === d.id ? null : cur)), 1400)
  }

  useEffect(() => {
    const p = selectedDeliverable?.path?.trim()
    setSlideIdx(0)
    setSheetIdx(0)
    if (!p) {
      setDocPreview(null)
      setDocLoading(false)
      return
    }
    let cancelled = false
    setDocLoading(true)
    void client.previewWorkspaceFile(p)
      .then((res) => { if (!cancelled) setDocPreview(res) })
      .catch(() => { if (!cancelled) setDocPreview(null) })
      .finally(() => { if (!cancelled) setDocLoading(false) })
    return () => { cancelled = true }
  }, [client, selectedDeliverable?.id, selectedDeliverable?.path])

  const renderPreview = (d: DeliverableItem, meta: ReturnType<typeof resolveArtifactMeta>, rawUrl: string | null, downloadUrl: string | null) => {
    if (docLoading) return <div className="flex h-40 items-center justify-center gap-2 text-[13px] text-[var(--ai4j-text-dim)]"><Loader2 className="h-4 w-4 animate-spin" /><span>{t("rightDock.deliverables.parsingPreview")}</span></div>
    if (docPreview?.kind === "pptx" && docPreview.slides?.length) {
      const slides = docPreview.slides
      const safe = Math.min(slideIdx, slides.length - 1)
      const cur = slides[safe]
      const navCls = "cursor-pointer rounded border border-[var(--ai4j-border-default)] p-1 text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] disabled:opacity-35"
      return (
        <div className="space-y-2.5 text-[13px]">
          <div className="flex items-center justify-between text-[var(--ai4j-text-muted)]">
            <span>{t("rightDock.deliverables.slideCounter", { current: safe + 1, total: slides.length })}</span>
            <div className="flex items-center gap-1">
              <button type="button" disabled={safe <= 0} onClick={() => setSlideIdx((i) => Math.max(0, i - 1))} className={navCls}><ChevronLeft className="h-3.5 w-3.5" /></button>
              <button type="button" disabled={safe >= slides.length - 1} onClick={() => setSlideIdx((i) => Math.min(slides.length - 1, i + 1))} className={navCls}><ChevronRight className="h-3.5 w-3.5" /></button>
            </div>
          </div>
          <div className="min-h-[210px] rounded-xl border border-[var(--radix-amber-6)] bg-[var(--ai4j-surface-elevated)] p-4 shadow-xs">
            <div className="mb-2"><span className="rounded bg-[var(--radix-amber-3)] px-1.5 py-0.5 font-mono font-semibold text-[var(--radix-amber-11)]">{t("dockWave3.slideLabel", { index: cur.index })}</span></div>
            <div className="text-[14px] font-semibold leading-snug text-[var(--ai4j-text-primary)]">{cur.title}</div>
            {cur.bullets.length > 0 && (
              <ul className="mt-2.5 space-y-1.5 leading-relaxed text-[var(--ai4j-text-secondary)]">
                {cur.bullets.map((b, bi) => <li key={bi} className="flex items-start gap-1.5"><span className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--radix-amber-9)]" /><span>{b}</span></li>)}
              </ul>
            )}
          </div>
          {cur.notes && <div className="rounded-lg bg-[var(--ai4j-surface-2)] px-2.5 py-2 text-[var(--ai4j-text-muted)]"><span className="font-medium text-[var(--ai4j-text-secondary)]">{t("rightDock.deliverables.speakerNotes")}</span>{cur.notes}</div>}
          {slides.length > 1 && (
            <div className="flex gap-1.5 overflow-x-auto pb-1">
              {slides.map((s, si) => (
                <button key={s.index} type="button" onClick={() => setSlideIdx(si)} className={cn("w-28 shrink-0 cursor-pointer rounded-lg border p-1.5 text-left transition-colors", si === safe ? "border-[var(--radix-amber-6)] bg-[var(--radix-amber-3)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] hover:border-[var(--ai4j-border-strong)]")}>
                  <div className="font-mono text-[var(--ai4j-text-dim)]">#{s.index}</div>
                  <div className="truncate font-medium text-[var(--ai4j-text-primary)]">{s.title}</div>
                </button>
              ))}
            </div>
          )}
        </div>
      )
    }
    if (docPreview?.kind === "docx" && docPreview.blocks?.length) {
      return (
        <div className="space-y-2.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3.5 text-[13px] leading-relaxed">
          {docPreview.blocks.map((blk, bi) =>
            blk.type === "heading" ? <div key={bi} className="pt-1 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{blk.text}</div>
              : blk.type === "table" && blk.rows ? <div key={bi} className="overflow-x-auto rounded-lg border border-[var(--ai4j-border-default)]"><SimpleTable rows={blk.rows} /></div>
              : <p key={bi} className="text-[var(--ai4j-text-secondary)]">{blk.text}</p>,
          )}
        </div>
      )
    }
    if ((docPreview?.kind === "xlsx" || docPreview?.kind === "csv") && docPreview.sheets?.length) {
      const sheets = docPreview.sheets
      const safe = Math.min(sheetIdx, sheets.length - 1)
      return (
        <div className="space-y-2">
          {sheets.length > 1 && (
            <div className="flex gap-1 overflow-x-auto [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
              {sheets.map((s, si) => <button key={s.name} type="button" onClick={() => setSheetIdx(si)} className={cn("shrink-0 cursor-pointer rounded-md px-2 py-1 text-xs", si === safe ? "bg-emerald-500/15 font-medium text-emerald-700 dark:text-emerald-300" : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-secondary)]")}>{s.name}</button>)}
            </div>
          )}
          <div className="max-h-[500px] overflow-auto rounded-lg border border-[var(--ai4j-border-default)]"><SimpleTable rows={sheets[safe].rows} sticky nowrap /></div>
        </div>
      )
    }
    if ((docPreview?.kind === "pdf" || (meta.kind === "pdf" && (d.path || "").toLowerCase().endsWith(".pdf"))) && rawUrl) {
      return <iframe src={rawUrl} title={d.title} className="h-[580px] w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]" />
    }
    if ((docPreview?.kind === "image" || meta.kind === "image") && rawUrl) {
      return (
        <div className="flex flex-col items-center gap-2">
          <img src={rawUrl} alt={d.title} onClick={() => onZoomImage?.({ src: rawUrl, name: d.title, path: d.path, downloadUrl: downloadUrl ?? undefined })} className="max-h-[480px] w-auto max-w-full cursor-zoom-in rounded-xl border border-[var(--ai4j-border-default)] object-contain shadow-2xs" />
          {d.summary && <div className="text-[13px] text-[var(--ai4j-text-muted)]">{d.summary}</div>}
        </div>
      )
    }
    if ((docPreview?.kind === "html" || meta.kind === "html") && rawUrl) {
      return <iframe src={rawUrl} sandbox="allow-scripts" title={d.title} className="h-[540px] w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)]" />
    }
    if (((d.path && /\.(mmd|mermaid)$/i.test(d.path)) || d.kind === "diagram") && (docPreview?.content || d.content)) {
      return <MermaidDiagramBlock source={docPreview?.content || d.content || ""} title={d.title} />
    }
    if (docPreview?.content) return <DeliverableMd content={docPreview.content} client={client} onZoomImage={onZoomImage} />
    if (["ppt", "doc", "sheet"].includes(meta.kind)) {
      return (
        <div className="space-y-3">
          <div className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4 text-center text-[13px]">
            <div className={cn("mx-auto mb-2 flex h-12 w-12 items-center justify-center rounded-2xl", meta.iconBgClass)}>{meta.icon}</div>
            <div className="font-semibold text-[var(--ai4j-text-primary)]">{d.title}</div>
            {d.summary && <div className="mt-1 text-[var(--ai4j-text-muted)]">{d.summary}</div>}
            {downloadUrl && (
              <button type="button" onClick={onDownload(downloadUrl, d.path || d.title)} className="mt-3 inline-flex cursor-pointer items-center gap-1.5 rounded-lg bg-[var(--ai4j-accent)] px-3 py-1.5 font-medium text-[var(--ai4j-accent-fg)] transition-opacity hover:opacity-90">
                <Download className="h-3.5 w-3.5" /><span>{t("rightDock.deliverables.downloadBadgeFile", { badge: meta.badge })}</span>
              </button>
            )}
          </div>
          {d.content && <DeliverableMd content={d.content} client={client} />}
        </div>
      )
    }
    return <DeliverableMd content={d.content || d.summary || ""} client={client} onZoomImage={onZoomImage} />
  }

  const sel = selectedDeliverable
  const selView = sel ? normalizeDeliverableItem(sel) : null
  const selMeta = sel ? resolveArtifactMeta(sel) : null
  const selRaw = selView?.path ? client.resolveRawFileUrl(selView.path, false) : null
  const selDl = selView?.isLocalOnly && selView?.path ? client.resolveRawFileUrl(selView.path, true) : null
  const selSize = sel ? formatFileSize(sel.sizeBytes) : ""
  const selIsHtml = Boolean(selView?.path && (/\.(html?|xhtml)$/i.test(selView.path) || docPreview?.kind === "html" || selMeta?.kind === "html"))
  const selGapCount = selView?.uncoveredItems.length ?? 0
  const selSummaryLabel = selView
    ? selView.verificationSummary && selGapCount > 0
      ? `${t("rightDock.deliverables.detailsVerified")} · ${t("rightDock.deliverables.detailsGaps", { count: selGapCount })}`
      : selView.verificationSummary
        ? t("rightDock.deliverables.detailsVerified")
        : selGapCount > 0
          ? t("rightDock.deliverables.detailsGaps", { count: selGapCount })
          : t("rightDock.deliverables.detailsSource")
    : ""

  return (
    <div className="flex h-full min-h-0 flex-col">
      {deliverables.length > 1 && (
        <div
          role="tablist"
          data-testid="right-dock-deliverable-switcher"
          className="flex shrink-0 items-center gap-1 overflow-x-auto border-b border-[var(--ai4j-border-subtle)] px-3 py-1.5 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
        >
          {deliverables.map((d) => {
            const dv = normalizeDeliverableItem(d)
            const active = sel?.id === d.id
            return (
              <button
                key={d.id}
                type="button"
                role="tab"
                aria-selected={active}
                title={d.title}
                onClick={() => onSelectDeliverable(d)}
                className={cn(
                  "inline-flex shrink-0 cursor-pointer items-center gap-1 whitespace-nowrap rounded-md px-2 py-1 text-xs transition-colors",
                  active
                    ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent-text)]"
                    : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                <span className="max-w-[160px] truncate">{d.kind === "plan" ? t("rightDock.deliverables.planPrefix") : ""}{d.title}</span>
                {dv.submissionVersion && <span className="font-mono tabular-nums opacity-75">{dv.submissionVersion}</span>}
              </button>
            )
          })}
        </div>
      )}
      {sel && selMeta && selView ? (
        <div className="flex min-h-0 flex-1 flex-col" data-testid="deliverables-detail-pane" data-availability-scope={selView.availabilityScope}>
          <div
            data-testid="right-dock-deliverable-header"
            className="flex shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2"
          >
            <div className="flex min-w-0 flex-1 items-center gap-1.5">
              <span className={cn("shrink-0 rounded border px-1.5 py-0.5 text-xs font-semibold leading-none", selMeta.accentClass)}>
                {selMeta.badge}
              </span>
              <span title={selView.title} className="min-w-0 flex-1 truncate text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
                {selView.title}
              </span>
            </div>
            <div className="flex shrink-0 items-center gap-0.5">
              {selIsHtml && selView.path && (
                <button
                  type="button"
                  onClick={() => onOpenInLivePreview(selView.path!)}
                  title={t("rightDock.deliverables.openInPreview")}
                  aria-label={t("rightDock.deliverables.openInPreview")}
                  className="inline-flex h-7 w-7 shrink-0 cursor-pointer items-center justify-center rounded-md bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent-text)] transition-opacity hover:opacity-85"
                >
                  <Globe className="h-3.5 w-3.5" />
                </button>
              )}
              {selView.isShareableUrl && selView.accessibleLocation && (
                <a
                  href={selView.accessibleLocation}
                  target="_blank"
                  rel="noopener noreferrer"
                  data-testid="deliverable-header-remote-link"
                  title={t("rightDock.deliverables.openPublishedLink")}
                  className="inline-flex h-7 shrink-0 items-center gap-1 rounded-md bg-[var(--ai4j-accent-soft)] px-2 text-xs font-medium text-[var(--ai4j-accent-text)] transition-opacity hover:opacity-85"
                >
                  <ExternalLink className="h-3.5 w-3.5" />
                  <span>{t("rightDock.deliverables.openRemoteShort")}</span>
                </a>
              )}
              <button
                type="button"
                data-testid="deliverable-copy-btn"
                onClick={() => handleCopyDeliverable(sel)}
                title={t(copiedId === sel.id ? "turnActions.copied" : "turnActions.copy")}
                className={HEADER_ACTION_BTN}
              >
                {copiedId === sel.id ? <Check className="h-3.5 w-3.5 text-[var(--ai4j-success)]" /> : <Copy className="h-3.5 w-3.5" />}
                <span>{t(copiedId === sel.id ? "turnActions.copied" : "turnActions.copy")}</span>
              </button>
              {selView.path && !["pdf", "ppt", "doc", "sheet", "image"].includes(selMeta.kind) && (
                <button
                  type="button"
                  onClick={() => onOpenFile(selView.path!)}
                  title={t("dock.viewCode")}
                  className={HEADER_ACTION_BTN}
                >
                  <FileCode2 className="h-3.5 w-3.5" />
                  <span>{t("dock.viewCode")}</span>
                </button>
              )}
              {selDl && (
                <button
                  type="button"
                  onClick={onDownload(selDl, selView.path || selView.title)}
                  title={t("rightDock.deliverables.download")}
                  aria-label={t("rightDock.deliverables.download")}
                  className={HEADER_ICON_BTN}
                >
                  <Download className="h-3.5 w-3.5" />
                </button>
              )}
            </div>
          </div>
          <div className="min-h-0 flex-1 overflow-y-auto">
            <details
              key={selView.id}
              data-testid="right-dock-deliverable-details"
              className="group/details border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/40 px-3 py-1.5"
            >
              <summary className="flex cursor-pointer list-none items-center justify-between gap-2 rounded-[var(--ai4j-radius-sm)] py-0.5 text-xs text-[var(--ai4j-text-muted)] transition-colors hover:text-[var(--ai4j-text-primary)] [&::-webkit-details-marker]:hidden">
                <span className="flex min-w-0 items-center gap-1.5">
                  {selGapCount > 0 ? (
                    <AlertTriangle className="h-3 w-3 shrink-0 text-[var(--ai4j-warning)]" />
                  ) : selView.verificationSummary ? (
                    <CheckCircle2 className="h-3 w-3 shrink-0 text-[var(--ai4j-success)]" />
                  ) : null}
                  <span className="truncate">{selSummaryLabel}</span>
                </span>
                <span className="flex shrink-0 items-center gap-1.5">
                  {selView.submissionVersion && (
                    <span data-testid="deliverable-version-badge" className="font-mono tabular-nums text-[var(--ai4j-text-dim)]">
                      {selView.submissionVersion}
                    </span>
                  )}
                  {selSize && (
                    <span className="font-mono tabular-nums text-[var(--ai4j-text-dim)]">{selSize}</span>
                  )}
                  <DeliverableScopeBadge scope={selView.availabilityScope} compact />
                  <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)] transition-transform duration-150 group-open/details:rotate-90" />
                </span>
              </summary>
              <div className="mt-2 pb-1">
                <DeliverableHonestMetadata view={selView} compact onToast={onToast} />
              </div>
            </details>
            <div className="p-3 text-[13px]">
              {renderPreview(sel, selMeta, selRaw, selDl)}
            </div>
          </div>
        </div>
      ) : (
        <div className="min-h-0 flex-1 overflow-y-auto p-3 text-[13px]">
          {previewFile ? (
            <div className="space-y-2">
              <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] pb-1.5">
                <span className="truncate font-mono font-medium text-[var(--ai4j-text-primary)]">{previewFile.path}</span>
                <div className="flex shrink-0 items-center gap-1.5">
                  {/\.(html?|xhtml)$/i.test(previewFile.path) && <LivePreviewBtn compact label={t("rightDock.deliverables.openInPreview")} onClick={() => onOpenInLivePreview(previewFile.path)} />}
                  <span className="text-[var(--ai4j-text-dim)]">{(previewFile.size / 1024).toFixed(1)} KB</span>
                </div>
              </div>
              {/\.(mmd|mermaid)$/i.test(previewFile.path) ? (
                <MermaidDiagramBlock source={previewFile.content} title={previewFile.path.split(/[\\/]/).pop() || previewFile.path} />
              ) : (
                <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)]"><PierreCodeSurface code={previewFile.content} fileName={previewFile.path} showLineNumbers /></div>
              )}
            </div>
          ) : (
            <div className="flex h-40 flex-col items-center justify-center text-center text-[var(--ai4j-text-dim)]">
              <FileText className="mb-2 h-5 w-5 opacity-50" />
              <div>{t("rightDock.deliverables.emptyTitle")}</div>
            </div>
          )}
        </div>
      )}
    </div>
  )
}

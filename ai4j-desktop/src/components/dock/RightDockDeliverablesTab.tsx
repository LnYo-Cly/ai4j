import { ChevronLeft, ChevronRight, Download, FileText, Globe, Loader2 } from "lucide-react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { formatFileSize, resolveArtifactMeta } from "@/components/ai/DeliverableCard"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { MermaidDiagramBlock } from "@/components/ai/MermaidDiagramBlock"
import { PierreCodeSurface } from "@/components/ai/PierreCodeViewer"
import { downloadFileUrl } from "@/lib/externalLinks"
import { cn } from "@/lib/utils"
import type { DeliverableItem, DocumentPreviewPayload, FileReadResult } from "@/types"

export interface RightDockDeliverablesTabProps {
  client: DesktopDaemonClient
  deliverables: DeliverableItem[]
  selectedDeliverable: DeliverableItem | null
  previewFile: FileReadResult | null
  onSelectDeliverable: (d: DeliverableItem | null) => void
  onOpenFile: (path: string) => void
  onOpenInLivePreview: (target: string) => void
  onZoomImage?: (img: { src: string; name: string; path?: string; downloadUrl?: string }) => void
}

export function RightDockDeliverablesTab({
  client,
  deliverables,
  selectedDeliverable,
  previewFile,
  onSelectDeliverable,
  onOpenFile,
  onOpenInLivePreview,
  onZoomImage,
}: RightDockDeliverablesTabProps) {
  const { t } = useTranslation()
  const [docPreview, setDocPreview] = useState<DocumentPreviewPayload | null>(null)
  const [docPreviewLoading, setDocPreviewLoading] = useState(false)
  const [activeSlideIdx, setActiveSlideIdx] = useState(0)
  const [activeSheetIdx, setActiveSheetIdx] = useState(0)

  useEffect(() => {
    const p = selectedDeliverable?.path?.trim()
    setActiveSlideIdx(0)
    setActiveSheetIdx(0)
    if (!p) {
      setDocPreview(null)
      setDocPreviewLoading(false)
      return
    }
    let cancelled = false
    setDocPreviewLoading(true)
    void client
      .previewWorkspaceFile(p)
      .then((res) => {
        if (!cancelled) setDocPreview(res)
      })
      .catch(() => {
        if (!cancelled) setDocPreview(null)
      })
      .finally(() => {
        if (!cancelled) setDocPreviewLoading(false)
      })
    return () => {
      cancelled = true
    }
  }, [client, selectedDeliverable?.id, selectedDeliverable?.path])

  return (
    <div className="flex h-full flex-col">
      {deliverables.length > 0 && (
        <div className="flex items-center gap-1 overflow-x-auto border-b border-[var(--ai4j-border-subtle)] px-2.5 py-1.5">
          {deliverables.map((d) => (
            <button
              key={d.id}
              type="button"
              onClick={() => onSelectDeliverable(d)}
              className={cn(
                "rounded-md px-2 py-0.5 text-[11px] whitespace-nowrap transition-colors cursor-pointer",
                selectedDeliverable?.id === d.id
                  ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]"
                  : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              {d.kind === "plan" ? t("rightDock.deliverables.planPrefix") : ""}
              {d.title}
            </button>
          ))}
        </div>
      )}

      <div className="flex-1 overflow-y-auto p-3">
        {selectedDeliverable ? (
          (() => {
            const meta = resolveArtifactMeta(selectedDeliverable)
            const rawUrl = selectedDeliverable.path
              ? client.resolveRawFileUrl(selectedDeliverable.path, false)
              : null
            const downloadUrl = selectedDeliverable.path
              ? client.resolveRawFileUrl(selectedDeliverable.path, true)
              : null
            const sizeLabel = formatFileSize(selectedDeliverable.sizeBytes)
            const isHtmlDeliverable = Boolean(
              selectedDeliverable.path &&
                (/\.(html?|xhtml)$/i.test(selectedDeliverable.path) ||
                  docPreview?.kind === "html" ||
                  meta.kind === "html"),
            )

            return (
              <div className="space-y-3">
                <div className="flex items-start justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] pb-2.5">
                  <div className="min-w-0">
                    <div className="flex items-center gap-1.5">
                      <span
                        className={cn(
                          "shrink-0 rounded border px-1.5 py-0 text-[10px] font-semibold leading-4",
                          meta.accentClass,
                        )}
                      >
                        {meta.badge}
                      </span>
                      <span className="truncate text-xs font-semibold text-[var(--ai4j-text-primary)]">
                        {selectedDeliverable.title}
                      </span>
                    </div>
                    <div className="mt-1 flex items-center gap-1.5 text-[11px] text-[var(--ai4j-text-muted)]">
                      {sizeLabel && <span className="font-mono">{sizeLabel}</span>}
                      {sizeLabel && selectedDeliverable.path && <span>·</span>}
                      {selectedDeliverable.path && (
                        <span className="truncate font-mono">{selectedDeliverable.path}</span>
                      )}
                    </div>
                  </div>

                  <div className="flex shrink-0 items-center gap-1">
                    {isHtmlDeliverable && selectedDeliverable.path && (
                      <button
                        type="button"
                        onClick={() => onOpenInLivePreview(selectedDeliverable.path!)}
                        className="inline-flex items-center gap-1 rounded border border-[var(--ai4j-accent)]/35 bg-[var(--ai4j-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ai4j-accent)] transition-opacity hover:opacity-85 cursor-pointer"
                      >
                        <Globe className="h-3 w-3" />
                        <span>{t("rightDock.deliverables.openInPreview")}</span>
                      </button>
                    )}
                    {downloadUrl && (
                      <a
                        href={downloadUrl}
                        download={selectedDeliverable.title}
                        onClick={(e) => {
                          e.preventDefault()
                          void downloadFileUrl(
                            downloadUrl,
                            selectedDeliverable.path || selectedDeliverable.title,
                          )
                        }}
                        className="inline-flex items-center gap-1 rounded border border-[var(--ai4j-border-default)] px-2 py-0.5 text-[11px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
                      >
                        <Download className="h-3 w-3" />
                        <span>{t("rightDock.deliverables.download")}</span>
                      </a>
                    )}
                    {selectedDeliverable.path &&
                      !["pdf", "ppt", "doc", "sheet", "image"].includes(meta.kind) && (
                        <button
                          type="button"
                          onClick={() => onOpenFile(selectedDeliverable.path!)}
                          className="rounded border border-[var(--ai4j-border-default)] px-2 py-0.5 text-[11px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                        >
                          {t("dock.viewCode")}
                        </button>
                      )}
                  </div>
                </div>

                {docPreviewLoading ? (
                  <div className="flex h-40 items-center justify-center gap-2 text-xs text-[var(--ai4j-text-dim)]">
                    <Loader2 className="h-4 w-4 animate-spin" />
                    <span>{t("rightDock.deliverables.parsingPreview")}</span>
                  </div>
                ) : docPreview?.kind === "pptx" &&
                  docPreview.slides &&
                  docPreview.slides.length > 0 ? (
                  (() => {
                    const slides = docPreview.slides
                    const safeIdx = Math.min(activeSlideIdx, slides.length - 1)
                    const cur = slides[safeIdx]
                    return (
                      <div className="space-y-2.5">
                        <div className="flex items-center justify-between text-[11px] text-[var(--ai4j-text-muted)]">
                          <span>
                            {t("rightDock.deliverables.slideCounter", {
                              current: safeIdx + 1,
                              total: slides.length,
                            })}
                          </span>
                          <div className="flex items-center gap-1">
                            <button
                              type="button"
                              disabled={safeIdx <= 0}
                              onClick={() => setActiveSlideIdx((i) => Math.max(0, i - 1))}
                              className="rounded border border-[var(--ai4j-border-default)] p-1 text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] disabled:opacity-35 cursor-pointer"
                            >
                              <ChevronLeft className="h-3.5 w-3.5" />
                            </button>
                            <button
                              type="button"
                              disabled={safeIdx >= slides.length - 1}
                              onClick={() =>
                                setActiveSlideIdx((i) => Math.min(slides.length - 1, i + 1))
                              }
                              className="rounded border border-[var(--ai4j-border-default)] p-1 text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] disabled:opacity-35 cursor-pointer"
                            >
                              <ChevronRight className="h-3.5 w-3.5" />
                            </button>
                          </div>
                        </div>

                        <div className="min-h-[210px] rounded-xl border border-orange-500/30 bg-[var(--ai4j-surface-elevated)] p-4 shadow-xs">
                          <div className="mb-2 flex items-center justify-between">
                            <span className="rounded bg-orange-500/15 px-1.5 py-0.5 font-mono text-[10px] font-semibold text-orange-600 dark:text-orange-300">
                              {t("dockWave3.slideLabel", { index: cur.index })}
                            </span>
                          </div>
                          <div className="text-[14px] font-semibold leading-snug text-[var(--ai4j-text-primary)]">
                            {cur.title}
                          </div>
                          {cur.bullets.length > 0 && (
                            <ul className="mt-2.5 space-y-1.5 text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)]">
                              {cur.bullets.map((b, bi) => (
                                <li key={bi} className="flex items-start gap-1.5">
                                  <span className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-orange-400" />
                                  <span>{b}</span>
                                </li>
                              ))}
                            </ul>
                          )}
                        </div>

                        {cur.notes && (
                          <div className="rounded-lg bg-[var(--ai4j-surface-2)] px-2.5 py-2 text-[11px] text-[var(--ai4j-text-muted)]">
                            <span className="font-medium text-[var(--ai4j-text-secondary)]">
                              {t("rightDock.deliverables.speakerNotes")}
                            </span>
                            {cur.notes}
                          </div>
                        )}

                        {slides.length > 1 && (
                          <div className="flex gap-1.5 overflow-x-auto pb-1">
                            {slides.map((s, si) => (
                              <button
                                key={s.index}
                                type="button"
                                onClick={() => setActiveSlideIdx(si)}
                                className={cn(
                                  "w-28 shrink-0 rounded-lg border p-1.5 text-left transition-colors cursor-pointer",
                                  si === safeIdx
                                    ? "border-orange-500/60 bg-orange-500/10"
                                    : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] hover:border-[var(--ai4j-border-strong)]",
                                )}
                              >
                                <div className="font-mono text-[9.5px] text-[var(--ai4j-text-dim)]">
                                  #{s.index}
                                </div>
                                <div className="truncate text-[11px] font-medium text-[var(--ai4j-text-primary)]">
                                  {s.title}
                                </div>
                              </button>
                            ))}
                          </div>
                        )}
                      </div>
                    )
                  })()
                ) : docPreview?.kind === "docx" &&
                  docPreview.blocks &&
                  docPreview.blocks.length > 0 ? (
                  <div className="space-y-2.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3.5 text-[12.5px] leading-relaxed">
                    {docPreview.blocks.map((blk, bi) =>
                      blk.type === "heading" ? (
                        <div
                          key={bi}
                          className="pt-1 text-[13.5px] font-semibold text-[var(--ai4j-text-primary)]"
                        >
                          {blk.text}
                        </div>
                      ) : blk.type === "table" && blk.rows ? (
                        <div
                          key={bi}
                          className="overflow-x-auto rounded-lg border border-[var(--ai4j-border-default)]"
                        >
                          <table className="w-full border-collapse text-[11px]">
                            <tbody>
                              {blk.rows.map((row, ri) => (
                                <tr
                                  key={ri}
                                  className={
                                    ri === 0
                                      ? "bg-[var(--ai4j-surface-2)] font-medium"
                                      : "border-t border-[var(--ai4j-border-subtle)]"
                                  }
                                >
                                  {row.map((cell, ci) => (
                                    <td
                                      key={ci}
                                      className="px-2 py-1 text-[var(--ai4j-text-secondary)]"
                                    >
                                      {cell}
                                    </td>
                                  ))}
                                </tr>
                              ))}
                            </tbody>
                          </table>
                        </div>
                      ) : (
                        <p key={bi} className="text-[var(--ai4j-text-secondary)]">
                          {blk.text}
                        </p>
                      ),
                    )}
                  </div>
                ) : (docPreview?.kind === "xlsx" || docPreview?.kind === "csv") &&
                  docPreview.sheets &&
                  docPreview.sheets.length > 0 ? (
                  (() => {
                    const sheets = docPreview.sheets
                    const safeIdx = Math.min(activeSheetIdx, sheets.length - 1)
                    const sheet = sheets[safeIdx]
                    return (
                      <div className="space-y-2">
                        {sheets.length > 1 && (
                          <div className="flex gap-1 overflow-x-auto">
                            {sheets.map((s, si) => (
                              <button
                                key={s.name}
                                type="button"
                                onClick={() => setActiveSheetIdx(si)}
                                className={cn(
                                  "rounded-md px-2 py-0.5 text-[11px] cursor-pointer",
                                  si === safeIdx
                                    ? "bg-emerald-500/15 font-medium text-emerald-700 dark:text-emerald-300"
                                    : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-secondary)]",
                                )}
                              >
                                {s.name}
                              </button>
                            ))}
                          </div>
                        )}
                        <div className="max-h-[500px] overflow-auto rounded-lg border border-[var(--ai4j-border-default)]">
                          <table className="w-full border-collapse text-[11px]">
                            <tbody>
                              {sheet.rows.map((row, ri) => (
                                <tr
                                  key={ri}
                                  className={
                                    ri === 0
                                      ? "sticky top-0 bg-[var(--ai4j-surface-2)] font-semibold"
                                      : "border-t border-[var(--ai4j-border-subtle)]"
                                  }
                                >
                                  {row.map((cell, ci) => (
                                    <td
                                      key={ci}
                                      className="whitespace-nowrap px-2 py-1 text-[var(--ai4j-text-secondary)]"
                                    >
                                      {cell}
                                    </td>
                                  ))}
                                </tr>
                              ))}
                            </tbody>
                          </table>
                        </div>
                      </div>
                    )
                  })()
                ) : (docPreview?.kind === "pdf" ||
                    (meta.kind === "pdf" &&
                      (selectedDeliverable.path || "").toLowerCase().endsWith(".pdf"))) &&
                  rawUrl ? (
                  <iframe
                    src={rawUrl}
                    title={selectedDeliverable.title}
                    className="h-[580px] w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]"
                  />
                ) : (docPreview?.kind === "image" || meta.kind === "image") && rawUrl ? (
                  <div className="flex flex-col items-center gap-2">
                    <img
                      src={rawUrl}
                      alt={selectedDeliverable.title}
                      onClick={() =>
                        onZoomImage?.({
                          src: rawUrl,
                          name: selectedDeliverable.title,
                          path: selectedDeliverable.path,
                          downloadUrl: downloadUrl ?? undefined,
                        })
                      }
                      className="max-h-[480px] w-auto max-w-full cursor-zoom-in rounded-xl border border-[var(--ai4j-border-default)] object-contain shadow-2xs"
                    />
                    {selectedDeliverable.summary && (
                      <div className="text-[11.5px] text-[var(--ai4j-text-muted)]">
                        {selectedDeliverable.summary}
                      </div>
                    )}
                  </div>
                ) : (docPreview?.kind === "html" || meta.kind === "html") && rawUrl ? (
                  <iframe
                    src={rawUrl}
                    sandbox="allow-scripts"
                    title={selectedDeliverable.title}
                    className="h-[540px] w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)]"
                  />
                ) : ((selectedDeliverable.path &&
                    /\.(mmd|mermaid)$/i.test(selectedDeliverable.path)) ||
                    selectedDeliverable.kind === "diagram") &&
                  (docPreview?.content || selectedDeliverable.content) ? (
                  <MermaidDiagramBlock
                    source={docPreview?.content || selectedDeliverable.content || ""}
                    title={selectedDeliverable.title}
                  />
                ) : docPreview?.content ? (
                  <div className="prose prose-xs max-w-none dark:prose-invert">
                    <MarkdownRenderer
                      content={docPreview.content}
                      resolveImageUrl={(src) => client.resolveRawFileUrl(src, false)}
                      onImageClick={(info) =>
                        onZoomImage?.({
                          ...info,
                          downloadUrl: info.path
                            ? client.resolveRawFileUrl(info.path, true)
                            : undefined,
                        })
                      }
                    />
                  </div>
                ) : ["ppt", "doc", "sheet"].includes(meta.kind) ? (
                  <div className="space-y-3">
                    <div className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4 text-center">
                      <div
                        className={cn(
                          "mx-auto mb-2 flex h-12 w-12 items-center justify-center rounded-2xl",
                          meta.iconBgClass,
                        )}
                      >
                        {meta.icon}
                      </div>
                      <div className="text-xs font-semibold text-[var(--ai4j-text-primary)]">
                        {selectedDeliverable.title}
                      </div>
                      <div className="mt-1 text-[11px] text-[var(--ai4j-text-muted)]">
                        {selectedDeliverable.summary ||
                          t("rightDock.deliverables.generatedArtifact", { badge: meta.badge })}
                      </div>
                      {downloadUrl && (
                        <a
                          href={downloadUrl}
                          download={selectedDeliverable.title}
                          onClick={(e) => {
                            e.preventDefault()
                            void downloadFileUrl(
                              downloadUrl,
                              selectedDeliverable.path || selectedDeliverable.title,
                            )
                          }}
                          className="mt-3 inline-flex items-center gap-1.5 rounded-lg bg-[var(--ai4j-accent)] px-3 py-1.5 text-xs font-medium text-[var(--ai4j-accent-fg)] transition-opacity hover:opacity-90"
                        >
                          <Download className="h-3.5 w-3.5" />
                          <span>
                            {t("rightDock.deliverables.downloadBadgeFile", { badge: meta.badge })}
                          </span>
                        </a>
                      )}
                    </div>
                    {selectedDeliverable.content && (
                      <div className="prose prose-xs max-w-none dark:prose-invert">
                        <MarkdownRenderer
                          content={selectedDeliverable.content}
                          resolveImageUrl={(src) => client.resolveRawFileUrl(src, false)}
                        />
                      </div>
                    )}
                  </div>
                ) : (
                  <div className="prose prose-xs max-w-none dark:prose-invert">
                    <MarkdownRenderer
                      content={selectedDeliverable.content || selectedDeliverable.summary || ""}
                      resolveImageUrl={(src) => client.resolveRawFileUrl(src, false)}
                      onImageClick={(info) =>
                        onZoomImage?.({
                          ...info,
                          downloadUrl: info.path
                            ? client.resolveRawFileUrl(info.path, true)
                            : undefined,
                        })
                      }
                    />
                  </div>
                )}
              </div>
            )
          })()
        ) : previewFile ? (
          <div className="space-y-2">
            <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] pb-1.5">
              <span className="truncate font-mono text-[11px] font-medium text-[var(--ai4j-text-primary)]">
                {previewFile.path}
              </span>
              <div className="flex shrink-0 items-center gap-1.5">
                {/\.(html?|xhtml)$/i.test(previewFile.path) && (
                  <button
                    type="button"
                    onClick={() => onOpenInLivePreview(previewFile.path)}
                    className="inline-flex items-center gap-1 rounded border border-[var(--ai4j-accent)]/35 bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-accent)] transition-opacity hover:opacity-85 cursor-pointer"
                  >
                    <Globe className="h-3 w-3" />
                    <span>{t("rightDock.deliverables.openInPreview")}</span>
                  </button>
                )}
                <span className="text-[10px] text-[var(--ai4j-text-dim)]">
                  {(previewFile.size / 1024).toFixed(1)} KB
                </span>
              </div>
            </div>
            {/\.(mmd|mermaid)$/i.test(previewFile.path) ? (
              <MermaidDiagramBlock
                source={previewFile.content}
                title={previewFile.path.split(/[\\/]/).pop() || previewFile.path}
              />
            ) : (
              <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)]">
                <PierreCodeSurface
                  code={previewFile.content}
                  fileName={previewFile.path}
                  showLineNumbers
                />
              </div>
            )}
          </div>
        ) : (
          <div className="flex h-40 flex-col items-center justify-center text-center text-xs text-[var(--ai4j-text-dim)]">
            <FileText className="mb-2 h-5 w-5 opacity-50" />
            <div>{t("rightDock.deliverables.emptyTitle")}</div>
            <div className="mt-1 text-[11px]">{t("rightDock.deliverables.emptyHint")}</div>
          </div>
        )}
      </div>
    </div>
  )
}

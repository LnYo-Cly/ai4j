import { Image as ImageIcon, Table as TableIcon } from "lucide-react"
import { useTranslation } from "react-i18next"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import type { KnowledgeDocumentDetail } from "@/types/knowledge"

export interface KnowledgeDocAssetsTabProps {
  document: KnowledgeDocumentDetail
  resolveMediaUrl: (url: string) => string
  onZoomImage?: (img: { src: string; name: string }) => void
}

export function KnowledgeDocAssetsTab({
  document,
  resolveMediaUrl,
  onZoomImage,
}: KnowledgeDocAssetsTabProps) {
  const { t } = useTranslation()

  return (
    <div className="mx-auto max-w-3xl space-y-6">
      <div>
        <div className="mb-2.5 flex items-center gap-2 text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
          <TableIcon className="h-4 w-4 text-[var(--ai4j-accent)]" />
          <span>
            {t("knowledge.canvas.tablesHeading", { count: document.tables?.length || 0 })}
          </span>
        </div>
        {document.tables && document.tables.length > 0 ? (
          <div className="space-y-3">
            {document.tables.map((tbl) => (
              <div
                key={tbl.chunkId}
                className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3.5"
              >
                {tbl.sectionTitle && (
                  <div className="mb-2 text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
                    {tbl.sectionTitle}
                  </div>
                )}
                <MarkdownRenderer content={tbl.content} resolveImageUrl={resolveMediaUrl} />
              </div>
            ))}
          </div>
        ) : (
          <p className="text-[12.5px] text-[var(--ai4j-text-muted)]">
            {t("knowledge.canvas.noTables")}
          </p>
        )}
      </div>

      <div>
        <div className="mb-2.5 flex items-center gap-2 text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
          <ImageIcon className="h-4 w-4 text-[var(--ai4j-accent)]" />
          <span>
            {t("knowledge.canvas.imagesHeading", {
              count: document.mediaAssets?.length || 0,
            })}
          </span>
        </div>
        {document.mediaAssets && document.mediaAssets.length > 0 ? (
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            {document.mediaAssets.map((asset) => {
              const src = resolveMediaUrl(asset.url || "")
              const label = asset.caption || asset.assetId
              return (
                <div
                  key={asset.assetId}
                  className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]"
                >
                  {src && (
                    <button
                      type="button"
                      onClick={() => onZoomImage?.({ src, name: label })}
                      className="block w-full bg-[var(--ai4j-surface-2)] p-2 cursor-zoom-in"
                    >
                      <img
                        src={src}
                        alt={label}
                        className="mx-auto max-h-48 object-contain"
                      />
                    </button>
                  )}
                  <div className="p-2.5 text-[11.5px]">
                    <div className="font-medium text-[var(--ai4j-text-primary)]">{label}</div>
                    {asset.visualDescription && (
                      <p className="mt-1 line-clamp-3 text-[var(--ai4j-text-muted)]">
                        {asset.visualDescription}
                      </p>
                    )}
                  </div>
                </div>
              )
            })}
          </div>
        ) : (
          <p className="text-[12.5px] text-[var(--ai4j-text-muted)]">
            {t("knowledge.canvas.noImages")}
          </p>
        )}
      </div>
    </div>
  )
}

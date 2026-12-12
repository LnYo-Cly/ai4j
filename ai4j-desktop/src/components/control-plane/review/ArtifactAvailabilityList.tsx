import { AlertTriangle, Download, FileCode2, GitBranch, HardDrive, PackageCheck } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import {
  type ArtifactMetaRecord,
  type ArtifactReviewClient,
  ArtifactReviewApiError,
  type SubmissionDiffResponse,
  formatShortDigest,
  isHostLocalPath,
} from "@/api/artifactReviewClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"

export interface ArtifactAvailabilityListProps {
  client: ArtifactReviewClient
  artifacts: ArtifactMetaRecord[]
  diff: SubmissionDiffResponse | null
  onToast: (msg: string) => void
  onError: (err: unknown) => void
}

function formatBytes(size: number): string {
  if (!Number.isFinite(size) || size <= 0) return "0 B"
  if (size < 1024) return `${size} B`
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`
  return `${(size / (1024 * 1024)).toFixed(1)} MB`
}

export function ArtifactAvailabilityList({
  client,
  artifacts,
  diff,
  onToast,
  onError,
}: ArtifactAvailabilityListProps) {
  const { t } = useTranslation()
  const [downloadingId, setDownloadingId] = useState<string | null>(null)
  const [localErrorById, setLocalErrorById] = useState<Record<string, string>>({})

  const handleDownload = async (artifact: ArtifactMetaRecord) => {
    setDownloadingId(artifact.artifactId)
    setLocalErrorById((prev) => {
      if (!(artifact.artifactId in prev)) return prev
      const next = { ...prev }
      delete next[artifact.artifactId]
      return next
    })
    try {
      const result = await client.downloadArtifactContent(artifact.artifactId)
      triggerBrowserDownload(artifact.name || artifact.artifactId, result.bytes, result.contentType)
      onToast(t("artifactReview.artifacts.downloadedToast", { name: artifact.name, bytes: result.bytes.byteLength }))
    } catch (err) {
      if (err instanceof ArtifactReviewApiError && err.isArtifactLocalOnly()) {
        setLocalErrorById((prev) => ({
          ...prev,
          [artifact.artifactId]: err.remediationHint || t("artifactReview.artifacts.localOnlyWarning"),
        }))
      } else {
        onError(err)
      }
    } finally {
      setDownloadingId(null)
    }
  }

  return (
    <section
      data-testid="w10-artifacts-panel"
      className="flex flex-col gap-3 rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4"
    >
      <div className="flex items-center justify-between gap-2">
        <h4 className="flex items-center gap-1.5 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
          <PackageCheck className="h-4 w-4 text-[var(--ai4j-text-secondary)]" />
          <span>{t("artifactReview.artifacts.title")}</span>
        </h4>
        <Badge variant="default" className="tabular-nums">
          {artifacts.length}
        </Badge>
      </div>

      {artifacts.length === 0 ? (
        <div className="rounded-[var(--ai4j-radius-md)] border border-dashed border-[var(--ai4j-border-default)] px-3 py-4 text-[12px] text-[var(--ai4j-text-muted)]">
          {t("artifactReview.artifacts.empty")}
        </div>
      ) : (
        <div className="flex flex-col gap-2">
          {artifacts.map((art) => {
            const scope = art.availabilityScope || "LOCAL_ONLY"
            const safeDownloadable = scope === "CENTER_PUBLISHED" && art.downloadable && !isHostLocalPath(art.blobUri)
            const localWarning = localErrorById[art.artifactId] || art.remediationHint || t("artifactReview.artifacts.localOnlyWarning")
            return (
              <div
                key={art.artifactId}
                data-testid={`w10-artifact-row-${art.artifactId}`}
                className="flex flex-col gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2.5"
              >
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="truncate font-mono text-[14px] font-medium text-[var(--ai4j-text-primary)]">
                        {art.name}
                      </span>
                      <ScopeBadge scope={scope} artifactId={art.artifactId} />
                    </div>
                    <div className="mt-1 flex flex-wrap items-center gap-3 font-mono text-[12px] text-[var(--ai4j-text-muted)] tabular-nums">
                      <span>{formatBytes(art.sizeBytes)}</span>
                      {art.sha256 && <span>sha256:{formatShortDigest(art.sha256)}</span>}
                      {art.repoRef && !isHostLocalPath(art.repoRef) && (
                        <span className="inline-flex items-center gap-1 text-[var(--ai4j-text-secondary)]">
                          <GitBranch className="h-3 w-3" />
                          {art.repoRef}
                        </span>
                      )}
                    </div>
                  </div>
                  {safeDownloadable && (
                    <Button
                      size="sm"
                      variant="outline"
                      data-testid={`w10-artifact-download-${art.artifactId}`}
                      disabled={downloadingId === art.artifactId}
                      onClick={() => void handleDownload(art)}
                    >
                      <Download className="h-3.5 w-3.5" />
                      <span>
                        {downloadingId === art.artifactId
                          ? t("artifactReview.artifacts.downloading")
                          : t("artifactReview.artifacts.downloadBtn")}
                      </span>
                    </Button>
                  )}
                </div>

                {(scope === "LOCAL_ONLY" || Boolean(localErrorById[art.artifactId])) && (
                  <div
                    data-testid={`w10-artifact-local-guidance-${art.artifactId}`}
                    role="status"
                    className="flex flex-col gap-1.5 rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] px-2.5 py-2 text-[12px] text-[var(--ai4j-warning)]"
                  >
                    <div className="flex items-center gap-1.5 font-medium">
                      <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                      <span>{localWarning}</span>
                    </div>
                    <div className="flex flex-wrap items-center gap-1.5">
                      <Badge variant="amber">{t("artifactReview.artifacts.actionUpload")}</Badge>
                      <Badge variant="amber">{t("artifactReview.artifacts.actionPush")}</Badge>
                      <Badge variant="amber">{t("artifactReview.artifacts.actionExportPatch")}</Badge>
                    </div>
                  </div>
                )}
              </div>
            )
          })}
        </div>
      )}

      {diff && (
        <div
          data-testid="w10-diff-panel"
          className="flex flex-col gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3"
        >
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-1.5 text-[14px] font-medium text-[var(--ai4j-text-primary)]">
              <FileCode2 className="h-3.5 w-3.5 text-[var(--ai4j-text-secondary)]" />
              <span>{t("artifactReview.artifacts.diffTitle")}</span>
              {diff.fromVersion > 0 && (
                <Badge variant="outline" className="font-mono tabular-nums">
                  {t("artifactReview.artifacts.diffRange", { from: diff.fromVersion, to: diff.toVersion })}
                </Badge>
              )}
            </div>
            <div className="flex flex-wrap items-center gap-1.5 tabular-nums">
              {diff.addedArtifacts.length > 0 && (
                <Badge variant="emerald">{t("artifactReview.artifacts.added", { count: diff.addedArtifacts.length })}</Badge>
              )}
              {diff.changedArtifacts.length > 0 && (
                <Badge variant="blue">{t("artifactReview.artifacts.changed", { count: diff.changedArtifacts.length })}</Badge>
              )}
              {diff.removedArtifacts.length > 0 && (
                <Badge variant="rose">{t("artifactReview.artifacts.removed", { count: diff.removedArtifacts.length })}</Badge>
              )}
            </div>
          </div>
          {diff.diffText ? (
            <pre className="max-h-48 overflow-auto rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] p-2 font-mono text-[12px] leading-relaxed">
              {diff.diffText.split("\n").map((line, idx) => {
                const lineCls = line.startsWith("+") && !line.startsWith("+++")
                  ? "bg-[var(--ai4j-diff-added-bg)] text-[var(--ai4j-diff-added)]"
                  : line.startsWith("-") && !line.startsWith("---")
                    ? "bg-[var(--ai4j-diff-removed-bg)] text-[var(--ai4j-diff-removed)]"
                    : "text-[var(--ai4j-text-secondary)]"
                return (
                  <div key={idx} className={`px-1 ${lineCls}`}>
                    {line || " "}
                  </div>
                )
              })}
            </pre>
          ) : (
            <div className="text-[12px] text-[var(--ai4j-text-muted)]">{t("artifactReview.artifacts.diffEmpty")}</div>
          )}
        </div>
      )}
    </section>
  )
}

function ScopeBadge({ scope, artifactId }: { scope: string; artifactId: string }) {
  const { t } = useTranslation()
  if (scope === "CENTER_PUBLISHED") {
    return (
      <Badge data-testid={`w10-artifact-scope-${artifactId}`} variant="emerald">
        {t("artifactReview.artifacts.scopeCenter")}
      </Badge>
    )
  }
  if (scope === "REPO_REF") {
    return (
      <Badge data-testid={`w10-artifact-scope-${artifactId}`} variant="blue">
        <GitBranch className="h-3 w-3" />
        <span>{t("artifactReview.artifacts.scopeRepo")}</span>
      </Badge>
    )
  }
  return (
    <Badge data-testid={`w10-artifact-scope-${artifactId}`} variant="amber">
      <HardDrive className="h-3 w-3" />
      <span>{t("artifactReview.artifacts.scopeLocal")}</span>
    </Badge>
  )
}

function triggerBrowserDownload(filename: string, bytes: Uint8Array, contentType: string) {
  if (typeof window === "undefined" || typeof document === "undefined" || typeof URL.createObjectURL !== "function") {
    return
  }
  const copy = new Uint8Array(bytes.byteLength)
  copy.set(bytes)
  const blob = new Blob([copy.buffer], { type: contentType })
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement("a")
  anchor.href = url
  anchor.download = filename
  document.body.appendChild(anchor)
  anchor.click()
  anchor.remove()
  URL.revokeObjectURL(url)
}

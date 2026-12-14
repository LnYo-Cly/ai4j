import { Check, CheckCircle2, Copy, Download, FileCode, FileText, Loader2, ShieldAlert, ShieldCheck, ShieldQuestion } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { createNativeHaClient, type AuditVerificationResult, type DeliveryCertificateRecord, type NativeHaClient } from "@/api/nativeHaClient"
import { DeliverableHonestMetadata, DeliverableScopeBadge, resolveArtifactMeta } from "@/components/ai/DeliverableCard"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { normalizeDeliverableItem } from "@/lib/deliverableHonesty"
import { buildOfflineDeliverableHtml, sanitizeOfflineFileName } from "@/lib/deliverableOfflineHtml"
import { cn, formatFileSize } from "@/lib/utils"
import type { DeliverableItem, DocumentPreviewPayload, HarnessTask } from "@/types"

export interface DeliverablePackPaneProps {
  client?: DesktopDaemonClient
  haClient?: NativeHaClient
  workspaceName?: string
  deliverables: DeliverableItem[]
  selectedDeliverable: DeliverableItem | null
  tasks?: HarnessTask[]
  taskId?: string | null
  initialCertificate?: DeliveryCertificateRecord | null
  initialVerification?: AuditVerificationResult | null
  onSelectDeliverable: (d: DeliverableItem | null) => void
  onOpenFile?: (path: string) => void
  onExportHtml?: (html: string, fileName: string) => void
  onToast?: (msg: string) => void
}

function resolveDeliverableTaskId(
  active: DeliverableItem | null,
  tasks: HarnessTask[],
  explicitTaskId?: string | null,
): string | null {
  if (!active) return null
  const direct = active.taskId?.trim()
  if (direct) return direct
  const linked = tasks.find((tk) => tk.deliverableItems?.some((di) => di.id === active.id))?.taskId?.trim()
  if (linked) return linked
  const fallback = explicitTaskId?.trim()
  return fallback || null
}

function triggerHtmlDownload(html: string, fileName: string) {
  const blob = new Blob([html], { type: "text/html;charset=utf-8" })
  const url = URL.createObjectURL(blob)
  const link = Object.assign(document.createElement("a"), { href: url, download: fileName })
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  URL.revokeObjectURL(url)
}

function shortHash(hash?: string | null): string {
  const clean = (hash || "").trim()
  if (!clean) return "—"
  return clean.length > 18 ? `${clean.slice(0, 10)}…${clean.slice(-6)}` : clean
}

export function DeliverablePackPane({
  client,
  haClient: injectedHaClient,
  workspaceName,
  deliverables,
  selectedDeliverable,
  tasks = [],
  taskId = null,
  initialCertificate = null,
  initialVerification = null,
  onSelectDeliverable,
  onOpenFile,
  onExportHtml,
  onToast,
}: DeliverablePackPaneProps) {
  const { t } = useTranslation()
  const ha = useMemo(
    () => injectedHaClient ?? (client && typeof (client as { request?: unknown }).request === "function" ? createNativeHaClient(client) : null),
    [client, injectedHaClient],
  )
  const active = selectedDeliverable ?? deliverables[0] ?? null
  const activeDeliverableId = active?.id ?? null
  const activeView = active ? normalizeDeliverableItem(active) : null
  const activeMeta = active ? resolveArtifactMeta(active) : null

  const activeTaskId = useMemo(
    () => resolveDeliverableTaskId(active, tasks, taskId),
    [active, taskId, tasks],
  )

  const [initialSeedDeliverableId] = useState<string | null>(activeDeliverableId)
  const [docPreview, setDocPreview] = useState<DocumentPreviewPayload | null>(null)
  const [docLoading, setDocLoading] = useState(false)
  const [certificates, setCertificates] = useState<DeliveryCertificateRecord[]>(initialCertificate ? [initialCertificate] : [])
  const [verificationByDeliverableId, setVerificationByDeliverableId] = useState<
    Record<string, AuditVerificationResult | null>
  >(() => {
    if (!initialVerification || !activeDeliverableId) return {}
    if (initialCertificate && activeTaskId && initialCertificate.taskId !== activeTaskId) return {}
    return { [activeDeliverableId]: initialVerification }
  })
  const [verifyErrorByDeliverableId, setVerifyErrorByDeliverableId] = useState<Record<string, string | null>>({})
  const [verifyingDeliverableId, setVerifyingDeliverableId] = useState<string | null>(null)
  const [issuingDeliverableId, setIssuingDeliverableId] = useState<string | null>(null)
  const [copiedId, setCopiedId] = useState<string | null>(null)

  const matchedCertificate = useMemo(() => {
    if (!active) return null
    if (activeTaskId) {
      return (
        certificates.find((c) => c.taskId === activeTaskId) ??
        (initialCertificate && initialCertificate.taskId === activeTaskId ? initialCertificate : null)
      )
    }
    if (initialCertificate && initialSeedDeliverableId && active.id === initialSeedDeliverableId) {
      return initialCertificate
    }
    return null
  }, [active, activeTaskId, certificates, initialCertificate, initialSeedDeliverableId])

  const activeVerification = activeDeliverableId ? (verificationByDeliverableId[activeDeliverableId] ?? null) : null
  const activeVerifyError = activeDeliverableId ? (verifyErrorByDeliverableId[activeDeliverableId] ?? null) : null
  const verifying = activeDeliverableId !== null && verifyingDeliverableId === activeDeliverableId
  const issuing = activeDeliverableId !== null && issuingDeliverableId === activeDeliverableId

  useEffect(() => {
    if (!ha || initialCertificate) return
    let cancelled = false
    void ha.listAuditCertificates().then((list) => {
      if (!cancelled) setCertificates(list)
    }).catch(() => {})
    return () => { cancelled = true }
  }, [ha, initialCertificate])

  useEffect(() => {
    const filePath = active?.path?.trim()
    if (!client || !filePath) {
      setDocPreview(null)
      setDocLoading(false)
      return
    }
    let cancelled = false
    setDocPreview(null)
    setDocLoading(true)
    void client.previewWorkspaceFile(filePath)
      .then((res) => { if (!cancelled) setDocPreview(res) })
      .catch(() => { if (!cancelled) setDocPreview(null) })
      .finally(() => { if (!cancelled) setDocLoading(false) })
    return () => { cancelled = true }
  }, [client, active?.id, active?.path])

  const isHtmlArtifact = Boolean(
    active &&
      (activeMeta?.kind === "html" ||
        docPreview?.kind === "html" ||
        /\.(html?|xhtml)$/i.test(active.path || "") ||
        /^\s*<!doctype html|^\s*<html/i.test(active.content || "")),
  )

  const resolvedTextContent = docPreview?.content ?? active?.content ?? active?.summary ?? ""

  const canVerifyOffline = Boolean(ha && (matchedCertificate || activeTaskId))
  const verifyDisabledHint = ha && !matchedCertificate && !activeTaskId ? t("ade.auditVerifyRequiresCertHint") : undefined

  const handleVerifyOffline = async () => {
    if (!ha || !active || verifying || (!matchedCertificate && !activeTaskId)) return
    const targetDeliverableId = active.id
    const targetTaskId = activeTaskId
    let cert = matchedCertificate
    setVerifyingDeliverableId(targetDeliverableId)
    setVerifyErrorByDeliverableId((prev) => ({ ...prev, [targetDeliverableId]: null }))
    try {
      if (!cert && targetTaskId) {
        const issued = await ha.issueAuditCertificate({ taskId: targetTaskId })
        if (issued.certificate) {
          cert = issued.certificate
          setCertificates((prev) => [issued.certificate!, ...prev.filter((c) => c.certificateId !== issued.certificate!.certificateId)])
        }
        if (issued.verification) {
          setVerificationByDeliverableId((prev) => ({ ...prev, [targetDeliverableId]: issued.verification }))
          return
        }
      }
      const res = await ha.verifyAuditOffline(cert ? { certificate: cert } : {})
      setVerificationByDeliverableId((prev) => ({ ...prev, [targetDeliverableId]: res.verification }))
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err)
      setVerifyErrorByDeliverableId((prev) => ({ ...prev, [targetDeliverableId]: msg }))
    } finally {
      setVerifyingDeliverableId((cur) => (cur === targetDeliverableId ? null : cur))
    }
  }

  const handleIssueCertificate = async () => {
    if (!ha || !active || !activeTaskId || issuing) return
    const targetDeliverableId = active.id
    const targetTaskId = activeTaskId
    setIssuingDeliverableId(targetDeliverableId)
    setVerifyErrorByDeliverableId((prev) => ({ ...prev, [targetDeliverableId]: null }))
    try {
      const res = await ha.issueAuditCertificate({ taskId: targetTaskId })
      if (res.certificate) {
        setCertificates((prev) => [res.certificate!, ...prev.filter((c) => c.certificateId !== res.certificate!.certificateId)])
      }
      if (res.verification) {
        setVerificationByDeliverableId((prev) => ({ ...prev, [targetDeliverableId]: res.verification }))
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err)
      setVerifyErrorByDeliverableId((prev) => ({ ...prev, [targetDeliverableId]: msg }))
    } finally {
      setIssuingDeliverableId((cur) => (cur === targetDeliverableId ? null : cur))
    }
  }

  const handleCopyDeliverable = () => {
    if (!active) return
    const text = (resolvedTextContent || active.path || active.title || "").trim()
    if (!text) return
    void navigator.clipboard?.writeText(text)
    setCopiedId(active.id)
    onToast?.(t("chatModern.copied"))
    window.setTimeout(() => setCopiedId((cur) => (cur === active.id ? null : cur)), 1400)
  }

  const handleExportOfflineHtml = () => {
    if (!active) return
    const html = buildOfflineDeliverableHtml({
      deliverable: active,
      bodyContent: resolvedTextContent,
      workspaceName,
      certificate: matchedCertificate,
      verification: activeVerification,
    })
    const fileName = sanitizeOfflineFileName(active.title || active.path || active.id)
    if (onExportHtml) onExportHtml(html, fileName)
    else triggerHtmlDownload(html, fileName)
    onToast?.(t("ade.exportedOfflineHtml"))
  }

  const auditState: "verified" | "tampered" | "unverified" = activeVerification
    ? activeVerification.valid ? "verified" : "tampered"
    : "unverified"

  return (
    <div data-testid="deliverable-pack-pane" className="flex h-full min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      {deliverables.length > 0 && (
        <div className="flex h-11 shrink-0 items-center gap-1.5 overflow-x-auto border-b border-[var(--ai4j-border-subtle)] px-4 text-xs [scrollbar-width:none]">
          {deliverables.map((d) => {
            const dv = normalizeDeliverableItem(d)
            const selected = active?.id === d.id
            return (
              <button
                key={d.id}
                type="button"
                data-testid={`deliverable-pack-tab-${d.id}`}
                onClick={() => onSelectDeliverable(d)}
                className={cn(
                  "inline-flex shrink-0 cursor-pointer items-center gap-1.5 rounded-lg px-2.5 py-1 transition-colors",
                  selected
                    ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent-text)]"
                    : "bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                <FileText className="h-3.5 w-3.5 shrink-0" />
                <span className="max-w-[180px] truncate">{d.title || d.path}</span>
                {dv.submissionVersion && <span className="font-mono tabular-nums opacity-75">{dv.submissionVersion}</span>}
              </button>
            )
          })}
        </div>
      )}

      {!active || !activeView || !activeMeta ? (
        <div className="flex flex-1 flex-col items-center justify-center gap-2 p-8 text-center text-xs text-[var(--ai4j-text-dim)]">
          <FileText className="h-5 w-5 opacity-60" />
          <span>{t("ade.deliverableNoSelection")}</span>
        </div>
      ) : (
        <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-4">
          <header className="flex flex-wrap items-start justify-between gap-3 border-b border-[var(--ai4j-border-subtle)] pb-3">
            <div className="min-w-0 flex-1 space-y-1">
              <div className="flex flex-wrap items-center gap-2">
                <Badge variant="outline" className="font-mono">{activeMeta.badge}</Badge>
                <h2 className="truncate text-[15px] font-semibold text-[var(--ai4j-text-primary)]">{activeView.title}</h2>
                {activeView.submissionVersion && <Badge variant="outline" className="font-mono tabular-nums">{activeView.submissionVersion}</Badge>}
                <DeliverableScopeBadge scope={activeView.availabilityScope} />
              </div>
              <div className="flex flex-wrap items-center gap-2 font-mono text-xs tabular-nums text-[var(--ai4j-text-dim)]">
                {activeView.path && <span className="truncate">{activeView.path}</span>}
                {formatFileSize(active.sizeBytes) && <span>{formatFileSize(active.sizeBytes)}</span>}
              </div>
              <DeliverableHonestMetadata view={activeView} onToast={onToast} />
            </div>

            <div className="flex shrink-0 flex-wrap items-center gap-1.5">
              <Button size="sm" variant="outline" data-testid="deliverable-copy-btn" onClick={handleCopyDeliverable}>
                {copiedId === active.id ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <Copy className="h-3.5 w-3.5" />}
                <span>{t(copiedId === active.id ? "turnActions.copied" : "turnActions.copy")}</span>
              </Button>
              <Button size="sm" variant="outline" data-testid="deliverable-export-offline-html" onClick={handleExportOfflineHtml}>
                <Download className="h-3.5 w-3.5" />
                <span>{t("ade.exportOfflineHtml")}</span>
              </Button>
              {activeView.path && onOpenFile && (
                <Button size="sm" variant="ghost" onClick={() => onOpenFile(activeView.path!)}>
                  <FileCode className="h-3.5 w-3.5" />
                  <span>{t("dock.viewCode")}</span>
                </Button>
              )}
            </div>
          </header>

          <section
            data-testid="deliverable-audit-bar"
            data-audit-state={auditState}
            className={cn(
              "rounded-xl border p-3 text-xs",
              auditState === "verified"
                ? "border-[var(--ai4j-success-border)] bg-[var(--ai4j-success-soft)]/50"
                : auditState === "tampered"
                  ? "border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)]/60"
                  : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]",
            )}
          >
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex min-w-0 items-center gap-2">
                {auditState === "verified" ? (
                  <ShieldCheck className="h-4 w-4 shrink-0 text-[var(--ai4j-success)]" />
                ) : auditState === "tampered" ? (
                  <ShieldAlert className="h-4 w-4 shrink-0 text-[var(--ai4j-danger)]" />
                ) : (
                  <ShieldQuestion className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
                )}
                <span data-testid="deliverable-audit-status" className="font-semibold text-[var(--ai4j-text-primary)]">
                  {t(auditState === "verified" ? "ade.auditVerified" : auditState === "tampered" ? "ade.auditTampered" : "ade.auditUnverified")}
                </span>
                {activeVerification && activeVerification.valid && (
                  <span className="font-mono tabular-nums text-[var(--ai4j-text-muted)]">
                    {t("ade.auditEntriesChecked", { count: activeVerification.verifiedEntryCount })}
                  </span>
                )}
              </div>
              <div className="flex items-center gap-1.5">
                {!matchedCertificate && activeTaskId && ha && (
                  <Button size="sm" variant="outline" disabled={issuing} onClick={() => void handleIssueCertificate()}>
                    {issuing && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                    <span>{t("ade.auditIssueCert")}</span>
                  </Button>
                )}
                <Button
                  size="sm"
                  variant={auditState === "verified" ? "outline" : "primary"}
                  data-testid="deliverable-audit-verify-btn"
                  disabled={!canVerifyOffline || verifying}
                  title={verifyDisabledHint}
                  onClick={() => void handleVerifyOffline()}
                >
                  {verifying ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <CheckCircle2 className="h-3.5 w-3.5" />}
                  <span>{t(verifying ? "ade.auditVerifying" : "ade.auditVerifyBtn")}</span>
                </Button>
              </div>
            </div>

            {matchedCertificate ? (
              <div className="mt-2.5 grid grid-cols-1 gap-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5 font-mono tabular-nums sm:grid-cols-2">
                <div className="flex items-center justify-between gap-2 rounded-lg bg-[var(--ai4j-surface-0)]/80 px-2.5 py-1.5">
                  <span className="text-[var(--ai4j-text-muted)]">{t("ade.auditRootHash")}</span>
                  <span data-testid="deliverable-cert-root-hash" title={matchedCertificate.auditRootHash || undefined} className="truncate text-[var(--ai4j-text-primary)]">
                    {shortHash(matchedCertificate.auditRootHash || activeVerification?.latestRootHash)}
                  </span>
                </div>
                <div className="flex items-center justify-between gap-2 rounded-lg bg-[var(--ai4j-surface-0)]/80 px-2.5 py-1.5">
                  <span className="text-[var(--ai4j-text-muted)]">{t("ade.auditCompletionDigest")}</span>
                  <span title={matchedCertificate.completionDigest || undefined} className="truncate text-[var(--ai4j-text-primary)]">
                    {shortHash(matchedCertificate.completionDigest)}
                  </span>
                </div>
              </div>
            ) : (
              <div className="mt-2 text-[var(--ai4j-text-muted)]">{t("ade.auditNoCertificate")}</div>
            )}

            {activeVerifyError && (
              <div role="alert" data-testid="deliverable-audit-error" className="mt-2 rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-[var(--ai4j-danger)]">
                {activeVerifyError}
              </div>
            )}
            {activeVerification && activeVerification.failures.length > 0 && (
              <ul data-testid="deliverable-audit-failures" className="mt-2 list-disc space-y-1 pl-4 text-[var(--ai4j-danger)]">
                {activeVerification.failures.map((f, idx) => (
                  <li key={idx}>{f}</li>
                ))}
              </ul>
            )}
          </section>

          <section className="space-y-2">
            {docLoading ? (
              <div className="flex h-40 items-center justify-center gap-2 text-xs text-[var(--ai4j-text-muted)]">
                <Loader2 className="h-4 w-4 animate-spin" />
                <span>{t("common.loading")}</span>
              </div>
            ) : isHtmlArtifact ? (
              <div className="space-y-1.5">
                <div className="flex items-center justify-between text-xs text-[var(--ai4j-text-muted)]">
                  <span>{t("ade.sandboxHtmlNotice")}</span>
                  <span className="font-mono">sandbox=&quot;&quot;</span>
                </div>
                <iframe
                  data-testid="deliverable-sandbox-iframe"
                  sandbox=""
                  title={activeView.title}
                  srcDoc={resolvedTextContent}
                  className="h-[460px] w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]"
                />
              </div>
            ) : (
              <div className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4 text-[13px] leading-relaxed">
                <MarkdownRenderer content={resolvedTextContent || activeView.title} />
              </div>
            )}
          </section>
        </div>
      )}
    </div>
  )
}

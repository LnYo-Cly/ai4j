import type { AuditVerificationResult, DeliveryCertificateRecord } from "../api/nativeHaTypes"
import type { DeliverableItem } from "../types"

export interface OfflineDeliverableHtmlInput {
  deliverable: DeliverableItem
  bodyContent?: string | null
  workspaceName?: string
  certificate?: DeliveryCertificateRecord | null
  verification?: AuditVerificationResult | null
  exportedAtIso?: string
}

export function escapeHtml(raw: string): string {
  return raw
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;")
}

/**
 * Generates a fully self-contained, zero-script, zero-external-CDN standalone HTML document
 * embedding styles, deliverable metadata, content, and cryptographic DeliveryCertificate proofs.
 */
export function buildOfflineDeliverableHtml(input: OfflineDeliverableHtmlInput): string {
  const { deliverable, workspaceName, certificate, verification } = input
  const title = deliverable.title || deliverable.path || deliverable.id || "Deliverable"
  const exportedAt = input.exportedAtIso || new Date().toISOString()
  const rawBody = (input.bodyContent ?? deliverable.content ?? deliverable.summary ?? "").trim()

  const metaRows: Array<[string, string]> = [
    ["Deliverable ID", deliverable.id || "-"],
    ["Kind", deliverable.kind || "file"],
    ...(deliverable.path ? [["Path", deliverable.path] as [string, string]] : []),
    ...(workspaceName ? [["Workspace", workspaceName] as [string, string]] : []),
    ...(deliverable.submissionVersion ? [["Version", deliverable.submissionVersion] as [string, string]] : []),
    ["Exported", exportedAt],
  ]

  const certRows: Array<[string, string]> = certificate
    ? [
        ["Certificate ID", certificate.certificateId],
        ["Task", `${certificate.taskId}${certificate.taskTitle ? ` — ${certificate.taskTitle}` : ""}`],
        ["Audit Root Hash", certificate.auditRootHash || "-"],
        ["Chain Tip Hash", certificate.auditChainTipHash || "-"],
        ["Completion Digest", certificate.completionDigest || "-"],
        ["Submission Digest", certificate.submissionDigest || "-"],
        ["Issued By", certificate.issuedBy || "-"],
        ["Gates Passed", certificate.allGatesPassed ? "PASS" : "INCOMPLETE"],
      ]
    : []

  const verifyBadge = verification
    ? verification.valid
      ? `<span class="badge ok">AUDIT VERIFIED (${verification.verifiedEntryCount} entries)</span>`
      : `<span class="badge fail">AUDIT FAILED (${verification.failures.length} issues)</span>`
    : `<span class="badge muted">UNVERIFIED</span>`

  const renderRows = (rows: Array<[string, string]>) =>
    rows
      .map(
        ([k, v]) =>
          `<tr><th>${escapeHtml(k)}</th><td class="mono">${escapeHtml(v)}</td></tr>`,
      )
      .join("\n")

  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; img-src data:;">
<title>${escapeHtml(title)} — AI4J Deliverable Pack</title>
<style>
  :root { color-scheme: light dark; --bg: #fafafa; --card: #ffffff; --ink: #171717; --muted: #55555c; --line: #e4e4e7; --ok-bg: #e6f6eb; --ok-ink: #1c744d; --fail-bg: #feebec; --fail-ink: #ce2c31; --muted-bg: #f0f0f0; }
  @media (prefers-color-scheme: dark) { :root { --bg: #141415; --card: #1c1c1f; --ink: #ededed; --muted: #a4a4ad; --line: #2e2e33; --ok-bg: #132d21; --ok-ink: #3dd68c; --fail-bg: #3b1219; --fail-ink: #ff9592; --muted-bg: #26262a; } }
  * { box-sizing: border-box; }
  body { margin: 0; padding: 32px 20px; background: var(--bg); color: var(--ink); font: 14px/1.6 -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; }
  main { max-width: 880px; margin: 0 auto; display: flex; flex-direction: column; gap: 20px; }
  header { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 12px; border-bottom: 1px solid var(--line); padding-bottom: 16px; }
  h1 { margin: 0; font-size: 20px; font-weight: 600; letter-spacing: -0.01em; }
  h2 { margin: 0 0 12px; font-size: 13px; font-weight: 600; color: var(--muted); }
  section { background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 16px 20px; }
  table { width: 100%; border-collapse: collapse; font-size: 13px; }
  th { text-align: left; color: var(--muted); font-weight: 500; padding: 6px 12px 6px 0; width: 180px; vertical-align: top; }
  td { padding: 6px 0; word-break: break-all; }
  tr + tr { border-top: 1px solid var(--line); }
  .mono { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-variant-numeric: tabular-nums; font-size: 12px; }
  .badge { display: inline-block; padding: 4px 10px; border-radius: 6px; font-size: 12px; font-weight: 600; font-variant-numeric: tabular-nums; }
  .badge.ok { background: var(--ok-bg); color: var(--ok-ink); }
  .badge.fail { background: var(--fail-bg); color: var(--fail-ink); }
  .badge.muted { background: var(--muted-bg); color: var(--muted); }
  pre { margin: 0; white-space: pre-wrap; word-break: break-word; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 13px; line-height: 1.55; }
</style>
</head>
<body>
<main>
  <header>
    <h1>${escapeHtml(title)}</h1>
    ${verifyBadge}
  </header>
  <section>
    <h2>Deliverable Metadata</h2>
    <table><tbody>${renderRows(metaRows)}</tbody></table>
  </section>
  ${
    certRows.length > 0
      ? `<section><h2>Delivery Certificate</h2><table><tbody>${renderRows(certRows)}</tbody></table></section>`
      : ""
  }
  ${
    verification && verification.failures.length > 0
      ? `<section><h2>Verification Failures</h2><ul>${verification.failures.map((f) => `<li>${escapeHtml(f)}</li>`).join("")}</ul></section>`
      : ""
  }
  <section>
    <h2>Content</h2>
    <pre>${escapeHtml(rawBody || "(empty)")}</pre>
  </section>
</main>
</body>
</html>
`
}

export function sanitizeOfflineFileName(title: string): string {
  const base = (title || "deliverable-pack")
    .replace(/[^a-zA-Z0-9._-]+/g, "-")
    .replace(/^-+|-+$/g, "")
    .slice(0, 64)
  return `${base || "deliverable-pack"}.offline.html`
}

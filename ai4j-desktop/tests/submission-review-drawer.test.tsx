import { describe, expect, test } from "bun:test"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import {
  ArtifactReviewClient, type SubmissionDetailResponse, type SubmissionDiffResponse,
} from "@/api/artifactReviewClient"
import { SubmissionReviewDrawer } from "@/components/control-plane/review/SubmissionReviewDrawer"
import i18n from "@/i18n"
import type { CenterControlReceipt } from "@/lib/centerControlReceipts"
import {
  buildFullDiffUrl, deriveConsentAvailability, formatDiffByteCount, parseUnifiedDiffFiles,
  partitionReviewDiffFiles, resolveMergeStateGuidance, resolveReviewDiffTruncation,
} from "@/lib/reviewDiffModel"

const MULTI_FILE_DIFF = [
  "diff --git a/src/app.ts b/src/app.ts",
  "--- a/src/app.ts",
  "+++ b/src/app.ts",
  "@@ -1,2 +1,2 @@",
  " const a = 1",
  "-const b = 2",
  "+const b = 3",
  "diff --git a/package-lock.json b/package-lock.json",
  "--- a/package-lock.json",
  "+++ b/package-lock.json",
  "@@ -1 +1 @@",
  "-old-lock",
  "+new-lock",
  "diff --git a/assets/logo.png b/assets/logo.png",
  "Binary files a/assets/logo.png and b/assets/logo.png differ",
].join("\n")

function makeDetail(overrides: Partial<SubmissionDetailResponse> = {}): SubmissionDetailResponse {
  return {
    submissionId: "sub-2", taskId: "task-1", submissionVersion: 2,
    submissionDigest: "sha256:abcdef1234567890abcdef1234567890",
    submitter: { type: "AGENT", id: "agent-exec-1" },
    completionClaim: "Implemented transparent routing",
    verificationNotes: "bun test passed",
    commitSha: "abc123", prUrl: "https://github.com/acme/repo/pull/42",
    headCommitSha: "deadbeef1234567890", baseCommitSha: "base001", ciStatus: "SUCCESS", mergeStateStatus: "BEHIND",
    status: "SUBMITTED", taskStatus: "IN_REVIEW", isCurrentSubmission: true,
    currentSubmissionId: "sub-2", currentSubmissionVersion: 2,
    reviews: [{ reviewId: "rev-1", type: "EXECUTION_REVIEW", submissionId: "sub-2", reviewer: { type: "AGENT", id: "reviewer-bot", displayName: "Reviewer Bot" }, verdict: "APPROVED", findingsSummary: "No blocking findings" }],
    consents: [], gateSummary: { ready: false, requiredCount: 2, satisfiedCount: 1, missingGates: ["owner_consent"], failedGates: [], gates: [] },
    artifacts: [{ artifactId: "art-1", name: "verification-report.md", contentType: "text/markdown", sizeBytes: 2048, availabilityScope: "CENTER_PUBLISHED", downloadable: true }],
    versions: [{ submissionId: "sub-2", submissionVersion: 2, isCurrentSubmission: true, status: "SUBMITTED" }],
    completed: false, autoMerged: false, autoPublished: false,
    ...overrides,
  }
}

function makeDiff(overrides: Partial<SubmissionDiffResponse> = {}): SubmissionDiffResponse {
  return {
    fromSubmissionId: "sub-1", toSubmissionId: "sub-2", fromVersion: 1, toVersion: 2,
    addedArtifacts: [], removedArtifacts: [], changedArtifacts: [],
    diffText: MULTI_FILE_DIFF, diffDigest: "sha256:diff",
    truncated: false, truncationReasons: [], originalLineCount: 15, returnedLineCount: 15,
    maxDiffLines: 2000, maxDiffBytes: 2 * 1024 * 1024, binaryArtifactsSkipped: [], binarySkipped: false,
    ...overrides,
  }
}

function renderDrawer(props: Partial<React.ComponentProps<typeof SubmissionReviewDrawer>> = {}) {
  return renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <SubmissionReviewDrawer
        open taskId="task-1" submissionId="sub-2" taskTitle="Transparent routing" profileName="Hub A"
        reviewClient={null} initialDetail={makeDetail()} initialDiff={makeDiff()}
        onClose={() => {}}
        {...props}
      />
    </I18nextProvider>,
  )
}

describe("Review diff model", () => {
  test("parses multi-file unified diff, detects binary & lockfiles and computes stats", () => {
    const files = parseUnifiedDiffFiles(MULTI_FILE_DIFF)
    expect(files.map((f) => f.path)).toEqual(["src/app.ts", "package-lock.json", "assets/logo.png"])
    expect(files[0]).toMatchObject({ added: 1, removed: 1, binary: false, lockfile: false, collapsedByDefault: false })
    expect(files[1]).toMatchObject({ lockfile: true, collapsedByDefault: true, added: 1, removed: 1 })
    expect(files[2]).toMatchObject({ binary: true, collapsedByDefault: true })
    const partitioned = partitionReviewDiffFiles(files)
    expect(partitioned.primary.map((f) => f.path)).toEqual(["src/app.ts"])
    expect(partitioned.collapsed.map((f) => f.path)).toEqual(["package-lock.json", "assets/logo.png"])
    expect(partitioned.binaryCount).toBe(1)
    expect(partitioned.lockfileCount).toBe(1)
  })

  test("resolves backend 2000 lines / 2MB truncation flag and marker fallback", () => {
    const fromServer = resolveReviewDiffTruncation(makeDiff({ truncated: true, truncationReasons: ["LINES", "BYTES"], originalLineCount: 5000, returnedLineCount: 1999, binarySkipped: true }))
    expect(fromServer).toMatchObject({ truncated: true, reasons: ["LINES", "BYTES"], originalLineCount: 5000, maxDiffLines: 2000, maxDiffBytes: 2097152, binarySkipped: true })
    const fromMarker = resolveReviewDiffTruncation(makeDiff({ truncated: false, diffText: "... [diff truncated by Hub at 2000 lines / 2097152 bytes]" }))
    expect(fromMarker.truncated).toBe(true)
    expect(fromMarker.reasons).toEqual(["LINES"])
    expect(buildFullDiffUrl("https://github.com/acme/repo/pull/42")).toBe("https://github.com/acme/repo/pull/42/files")
    expect(buildFullDiffUrl("")).toBeNull()
    expect(formatDiffByteCount(2048)).toBe("2.0 KB")
  })

  test("mergeStateStatus BEHIND requires rebase; clean states do not", () => {
    expect(resolveMergeStateGuidance("BEHIND")).toMatchObject({ requiresRebase: true, variant: "amber" })
    expect(resolveMergeStateGuidance("DIRTY")).toMatchObject({ requiresRebase: true, variant: "rose" })
    expect(resolveMergeStateGuidance("CLEAN")).toMatchObject({ requiresRebase: false, variant: "emerald" })
    expect(resolveMergeStateGuidance("BLOCKED")).toMatchObject({ requiresRebase: false, variant: "rose" })
  })

  test("Owner ContentPinned Consent stays blocked until an independent review is APPROVED", () => {
    const pending = deriveConsentAvailability(makeDetail({ reviews: [] }))
    expect(pending).toMatchObject({ canConsent: false, reasonKey: "transparentHub.consent.reasonReviewPending" })
    const changes = deriveConsentAvailability(makeDetail({ reviews: [
      { reviewId: "r1", submissionId: "sub-2", reviewer: "rev", verdict: "APPROVED" },
      { reviewId: "r2", submissionId: "sub-2", reviewer: "rev", verdict: "CHANGES_REQUESTED" },
    ] }))
    expect(changes).toMatchObject({ canConsent: false, latestVerdict: "CHANGES_REQUESTED", reasonKey: "transparentHub.consent.reasonChangesRequested" })
    const approved = deriveConsentAvailability(makeDetail())
    expect(approved).toMatchObject({ canConsent: true, alreadyConsented: false, latestVerdict: "APPROVED" })
    const stale = deriveConsentAvailability(makeDetail({ isCurrentSubmission: false }))
    expect(stale).toMatchObject({ canConsent: false, reasonKey: "transparentHub.consent.reasonStale" })
    const consented = deriveConsentAvailability(makeDetail({ consents: [{ consentId: "c1", submissionId: "sub-2", approved: true }] }))
    expect(consented).toMatchObject({ canConsent: false, alreadyConsented: true })
  })
})

describe("SubmissionReviewDrawer rendering and receipts", () => {
  test("shows PR/CI/mergeStateStatus with BEHIND rebase hint and readable identity card", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const html = renderDrawer()
      expect(html).toContain('data-testid="review-pr-link"')
      expect(html).toContain("https://github.com/acme/repo/pull/42")
      expect(html).toContain("deadbeef1234567890")
      expect(html).toContain("SUCCESS")
      expect(html).toContain("BEHIND")
      expect(html).toContain('data-testid="review-rebase-hint"')
      expect(html).toContain("落后主干")
      expect(html).toContain("Reviewer Bot")
      expect(html).toContain('data-testid="review-independent-section"')
      expect(html).toContain('data-testid="review-owner-consent-section"')
      expect(html).toContain('data-testid="review-evidence-section"')
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })

  test("renders truncation banner + GitHub full-diff link and collapses lockfile/binary files by default", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const html = renderDrawer({
        initialDiff: makeDiff({
          truncated: true, truncationReasons: ["LINES"], originalLineCount: 5200, returnedLineCount: 1999,
          binarySkipped: true, binaryArtifactsSkipped: [{ name: "logo.png", reason: "BINARY" }],
        }),
      })
      expect(html).toContain('data-testid="review-diff-truncated"')
      expect(html).toContain("2000")
      expect(html).toContain('data-testid="review-diff-truncated-detail"')
      expect(html).toContain("5200")
      expect(html).toContain('data-testid="review-full-diff-link"')
      expect(html).toContain('href="https://github.com/acme/repo/pull/42/files"')
      expect(html).toContain('data-testid="review-binary-skipped"')
      expect(html).toContain('data-testid="review-collapsed-toggle"')
      expect(html).toContain("已折叠 2 个二进制 / lockfile 文件")
      expect(html).not.toContain('data-testid="review-file-package-lock.json"')
      expect(html).not.toContain('data-testid="review-file-assets/logo.png"')
      expect(html).toContain('data-testid="review-file-src/app.ts"')
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })

  test("Consent button availability follows independent review verdict and already-consented state", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const pendingHtml = renderDrawer({ initialDetail: makeDetail({ reviews: [] }) })
      expect(pendingHtml).toContain('data-testid="review-consent-blocked-reason"')
      expect(pendingHtml).toMatch(/data-testid="review-consent-btn"[^>]*disabled/)
      expect(pendingHtml).toMatch(/data-testid="review-complete-btn"[^>]*disabled/)

      const approvedHtml = renderDrawer()
      expect(approvedHtml).not.toMatch(/data-testid="review-consent-btn"[^>]*disabled/)
      expect(approvedHtml).toMatch(/data-testid="review-complete-btn"[^>]*disabled/)

      const consentedHtml = renderDrawer({ initialDetail: makeDetail({ consents: [{ consentId: "c1", submissionId: "sub-2", approved: true }] }) })
      expect(consentedHtml).toContain('data-testid="review-consented-badge"')
      expect(consentedHtml).not.toMatch(/data-testid="review-complete-btn"[^>]*disabled/)
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })

  test("Steer/Cancel receipts render queued -> applied -> rejected honestly with rejection reason", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const receipts: CenterControlReceipt[] = [
        { id: "steer-1", kind: "steer", executionId: "e1", status: "queued", updatedAtEpochMs: 1 },
        { id: "steer-2", kind: "steer", executionId: "e1", status: "applied", step: 3, updatedAtEpochMs: 2 },
        { id: "cancel-1", kind: "cancel", executionId: "e1", status: "rejected", reason: "execution already terminal", updatedAtEpochMs: 3 },
      ]
      const html = renderDrawer({ receipts })
      expect(html).toContain('data-testid="review-receipts-section"')
      expect(html).toMatch(/data-testid="review-receipt-steer-1"[^>]*data-status="queued"/)
      expect(html).toMatch(/data-testid="review-receipt-steer-2"[^>]*data-status="applied"/)
      expect(html).toMatch(/data-testid="review-receipt-cancel-1"[^>]*data-status="rejected"/)
      expect(html).toContain("步骤 3")
      expect(html).toContain("execution already terminal")
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })
})

describe("ArtifactReviewClient git metadata, truncation normalization and latest-commit resubmit", () => {
  test("normalizes Hub gitMetadata + 2000-line truncation fields from raw responses", async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = []
    const client = new ArtifactReviewClient({
      baseUrl: "https://hub-a.test", basePath: "/api/harness", accessToken: "tok", tenantId: "t1",
      fetchImpl: (async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input)
        calls.push({ url, init })
        const body = url.includes("/diff")
          ? {
              toSubmissionId: "sub-2", fromVersion: 1, toVersion: 2, addedArtifacts: [], removedArtifacts: [], changedArtifacts: [],
              diffText: "--- a/x\n+++ b/x\n@@ -1 +1 @@\n-a\n+b\n", truncated: true, truncationReasons: ["LINES"],
              originalLineCount: 4200, returnedLineCount: 1999, maxDiffLines: 2000, maxDiffBytes: 2097152,
              binaryArtifactsSkipped: [{ name: "bin.dat", reason: "BINARY" }], binarySkipped: true,
            }
          : {
              submissionId: "sub-2", taskId: "task-1", submissionVersion: 2, isCurrentSubmission: true,
              reviews: [], consents: [], artifacts: [], versions: [], completed: false,
              prUrl: "https://github.com/acme/repo/pull/9", headCommitSha: "cafe1234", baseCommitSha: "babe0000",
              ciStatus: "SUCCESS", mergeStateStatus: "BEHIND", gitMetadata: { prUrl: "https://github.com/acme/repo/pull/9", headCommitSha: "cafe1234" },
            }
        return new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } })
      }) as typeof fetch,
    })
    const detail = await client.getSubmission("sub-2")
    expect(detail).toMatchObject({ prUrl: "https://github.com/acme/repo/pull/9", headCommitSha: "cafe1234", baseCommitSha: "babe0000", ciStatus: "SUCCESS", mergeStateStatus: "BEHIND" })
    expect(detail.gitMetadata).toMatchObject({ prUrl: "https://github.com/acme/repo/pull/9", headCommitSha: "cafe1234" })
    const diff = await client.getSubmissionDiff("sub-2")
    expect(diff).toMatchObject({ truncated: true, maxDiffLines: 2000, maxDiffBytes: 2097152, originalLineCount: 4200, returnedLineCount: 1999, binarySkipped: true })
    expect(diff.truncationReasons).toEqual(["LINES"])
    expect(diff.binaryArtifactsSkipped?.[0]).toMatchObject({ name: "bin.dat", reason: "BINARY" })
    expect(calls[0].init?.headers).toMatchObject({ Authorization: "Bearer tok", "X-Ai4j-Tenant-Id": "t1" })
  })

  test("syncLatestCommitAndResubmit reads latest Hub submission then dispatches independent review with idempotency key", async () => {
    const calls: Array<{ url: string; method: string; body?: unknown; headers: Record<string, string> }> = []
    const client = new ArtifactReviewClient({
      baseUrl: "https://hub-a.test", basePath: "/api/harness", accessToken: "tok", tenantId: "t1",
      fetchImpl: (async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input)
        const headers = (init?.headers ?? {}) as Record<string, string>
        const method = init?.method ?? "GET"
        calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined, headers })
        const body = url.endsWith("/tasks/task-1/submissions")
          ? { taskId: "task-1", currentSubmissionId: "sub-3", submissions: [
              { submissionId: "sub-2", submissionVersion: 2, isCurrentSubmission: false, status: "CHANGES_REQUESTED" },
              { submissionId: "sub-3", submissionVersion: 3, isCurrentSubmission: true, status: "SUBMITTED" },
            ] }
          : { reviewDispatch: { executionId: "exec-review" }, alreadyDispatched: false }
        return new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } })
      }) as typeof fetch,
    })
    const res = await client.syncLatestCommitAndResubmit("task-1", { currentSubmissionId: "sub-2" })
    expect(res).toMatchObject({ submissionId: "sub-3", submissionVersion: 3, alreadyDispatched: false, switchedVersion: true })
    const dispatchCall = calls.find((c) => c.url.endsWith("/tasks/task-1/dispatch-review"))
    expect(dispatchCall?.method).toBe("POST")
    expect(dispatchCall?.body).toMatchObject({ submissionId: "sub-3" })
    expect(dispatchCall?.headers["Idempotency-Key"]).toBeTruthy()
  })
})

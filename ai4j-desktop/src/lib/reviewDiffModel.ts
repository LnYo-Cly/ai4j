import type { SubmissionDetailResponse, SubmissionDiffResponse, SubmissionReviewItem } from "@/api/artifactReviewClient"

export interface ReviewDiffFile {
  path: string
  patch: string
  added: number
  removed: number
  lineCount: number
  binary: boolean
  lockfile: boolean
  collapsedByDefault: boolean
}

const LOCKFILE_BASENAMES = [
  "package-lock.json", "npm-shrinkwrap.json", "pnpm-lock.yaml", "yarn.lock", "bun.lock", "bun.lockb",
  "cargo.lock", "poetry.lock", "uv.lock", "pipfile.lock", "composer.lock", "gemfile.lock",
  "go.sum", "gradle.lockfile", "packages.lock.json", "mix.lock", "pubspec.lock", "flake.lock",
]
const BINARY_EXT_RE = /\.(png|jpe?g|gif|webp|ico|pdf|zip|gz|tgz|jar|class|bin|exe|dll|so|dylib|wasm|mp3|mp4|mov|woff2?|ttf|otf)$/i
const DIFF_TRUNCATION_MARKER = "[diff truncated by Hub"

export function isLockfilePath(path?: string | null): boolean {
  const base = (path || "").replace(/\\/g, "/").split("/").pop()?.toLowerCase() || ""
  return LOCKFILE_BASENAMES.includes(base) || base.endsWith(".lock")
}

export function isBinaryDiffPath(path?: string | null, patch?: string | null): boolean {
  if (BINARY_EXT_RE.test((path || "").trim())) return true
  const body = patch || ""
  return body.includes("GIT binary patch") || /^Binary files .* differ$/m.test(body) || body.indexOf("\u0000") >= 0
}

function extractDiffPath(section: string, index: number): string {
  const gitMatch = /^diff --git a\/(.+?) b\/(.+)$/m.exec(section)
  if (gitMatch) return gitMatch[2].trim()
  const plusMatch = /^\+\+\+ b\/(.+)$/m.exec(section)
  if (plusMatch) return plusMatch[1].trim()
  const minusMatch = /^--- a\/(.+)$/m.exec(section)
  if (minusMatch) return minusMatch[1].trim()
  return `diff-${index + 1}`
}

export function parseUnifiedDiffFiles(diffText?: string | null): ReviewDiffFile[] {
  const raw = (diffText || "").replace(/\r\n?/g, "\n")
  if (!raw.trim()) return []
  const sections: string[] = []
  const gitStarts = Array.from(raw.matchAll(/^diff --git /gm)).map((m) => m.index ?? 0)
  if (gitStarts.length > 0) {
    for (let i = 0; i < gitStarts.length; i++) {
      const start = gitStarts[i]
      const end = i + 1 < gitStarts.length ? gitStarts[i + 1] : raw.length
      sections.push(raw.slice(start, end).replace(/\n+$/, "") + "\n")
    }
  } else if (/^--- /m.test(raw) && /^\+\+\+ /m.test(raw)) {
    const headerRe = /^--- /gm
    const starts = Array.from(raw.matchAll(headerRe)).map((m) => m.index ?? 0)
    for (let i = 0; i < starts.length; i++) {
      const start = starts[i]
      const end = i + 1 < starts.length ? starts[i + 1] : raw.length
      sections.push(raw.slice(start, end).replace(/\n+$/, "") + "\n")
    }
  } else {
    sections.push(raw.endsWith("\n") ? raw : `${raw}\n`)
  }
  return sections.map((section, idx) => {
    const path = extractDiffPath(section, idx)
    let added = 0
    let removed = 0
    let lineCount = 0
    for (const line of section.split("\n")) {
      if (!line) continue
      lineCount += 1
      if (line.startsWith("+") && !line.startsWith("+++")) added += 1
      else if (line.startsWith("-") && !line.startsWith("---")) removed += 1
    }
    const binary = isBinaryDiffPath(path, section)
    const lockfile = isLockfilePath(path)
    return { path, patch: section, added, removed, lineCount, binary, lockfile, collapsedByDefault: binary || lockfile }
  })
}

export function partitionReviewDiffFiles(files: ReviewDiffFile[]): {
  primary: ReviewDiffFile[]
  collapsed: ReviewDiffFile[]
  binaryCount: number
  lockfileCount: number
} {
  const primary: ReviewDiffFile[] = []
  const collapsed: ReviewDiffFile[] = []
  let binaryCount = 0
  let lockfileCount = 0
  for (const file of files) {
    if (file.binary) binaryCount += 1
    if (file.lockfile) lockfileCount += 1
    if (file.collapsedByDefault) collapsed.push(file)
    else primary.push(file)
  }
  return { primary, collapsed, binaryCount, lockfileCount }
}

export interface ReviewDiffTruncationInfo {
  truncated: boolean
  reasons: string[]
  originalLineCount?: number
  originalByteCount?: number
  maxDiffLines: number
  maxDiffBytes: number
  binarySkipped: boolean
}

export function resolveReviewDiffTruncation(diff?: SubmissionDiffResponse | null): ReviewDiffTruncationInfo {
  const text = diff?.diffText || ""
  const markerHit = text.includes(DIFF_TRUNCATION_MARKER)
  const truncated = Boolean(diff?.truncated) || markerHit
  const reasons = diff?.truncationReasons?.length ? [...diff.truncationReasons] : (markerHit ? ["LINES"] : [])
  return {
    truncated,
    reasons,
    originalLineCount: diff?.originalLineCount,
    originalByteCount: diff?.originalByteCount,
    maxDiffLines: diff?.maxDiffLines ?? 2000,
    maxDiffBytes: diff?.maxDiffBytes ?? 2 * 1024 * 1024,
    binarySkipped: Boolean(diff?.binarySkipped || (diff?.binaryArtifactsSkipped?.length ?? 0) > 0),
  }
}

export function buildFullDiffUrl(prUrl?: string | null): string | null {
  const clean = (prUrl || "").trim()
  if (!clean) return null
  if (/github\.com\/[^/]+\/[^/]+\/pull\/\d+/i.test(clean)) return `${clean.replace(/\/+$/, "")}/files`
  return clean
}

export interface MergeStateGuidance {
  state: string
  variant: "emerald" | "amber" | "rose" | "default"
  labelKey: string
  requiresRebase: boolean
}

export function resolveMergeStateGuidance(mergeStateStatus?: string | null): MergeStateGuidance {
  const state = (mergeStateStatus || "").trim().toUpperCase()
  if (state === "BEHIND") return { state, variant: "amber", labelKey: "transparentHub.review.mergeBehind", requiresRebase: true }
  if (state === "DIRTY" || state === "CONFLICTING") return { state, variant: "rose", labelKey: "transparentHub.review.mergeConflict", requiresRebase: true }
  if (state === "BLOCKED") return { state, variant: "rose", labelKey: "transparentHub.review.mergeBlocked", requiresRebase: false }
  if (state === "UNSTABLE") return { state, variant: "amber", labelKey: "transparentHub.review.mergeUnstable", requiresRebase: false }
  if (state === "CLEAN" || state === "HAS_HOOKS") return { state, variant: "emerald", labelKey: "transparentHub.review.mergeClean", requiresRebase: false }
  if (state === "DRAFT") return { state, variant: "default", labelKey: "transparentHub.review.mergeDraft", requiresRebase: false }
  return { state: state || "UNKNOWN", variant: "default", labelKey: "transparentHub.review.mergeUnknown", requiresRebase: false }
}

export interface ConsentAvailability {
  canConsent: boolean
  alreadyConsented: boolean
  latestVerdict: string | null
  reasonKey: string | null
}

function sortReviews(reviews: SubmissionReviewItem[]): SubmissionReviewItem[] {
  return [...reviews].sort((a, b) => (a.createdAtEpochMs ?? 0) - (b.createdAtEpochMs ?? 0))
}

export function deriveConsentAvailability(detail?: SubmissionDetailResponse | null): ConsentAvailability {
  if (!detail) return { canConsent: false, alreadyConsented: false, latestVerdict: null, reasonKey: "transparentHub.consent.reasonNoSubmission" }
  const approvedConsent = detail.consents.find((c) => c.approved)
  if (approvedConsent) return { canConsent: false, alreadyConsented: true, latestVerdict: latestVerdictOf(detail.reviews), reasonKey: null }
  if (!detail.isCurrentSubmission) return { canConsent: false, alreadyConsented: false, latestVerdict: latestVerdictOf(detail.reviews), reasonKey: "transparentHub.consent.reasonStale" }
  if (detail.completed) return { canConsent: false, alreadyConsented: false, latestVerdict: latestVerdictOf(detail.reviews), reasonKey: "transparentHub.consent.reasonCompleted" }
  const ordered = sortReviews(detail.reviews)
  const latest = ordered[ordered.length - 1]
  const verdict = latest ? String(latest.verdict || "").toUpperCase() : null
  if (verdict !== "APPROVED") {
    return {
      canConsent: false,
      alreadyConsented: false,
      latestVerdict: verdict,
      reasonKey: verdict === "CHANGES_REQUESTED" ? "transparentHub.consent.reasonChangesRequested" : "transparentHub.consent.reasonReviewPending",
    }
  }
  return { canConsent: true, alreadyConsented: false, latestVerdict: verdict, reasonKey: null }
}

function latestVerdictOf(reviews: SubmissionReviewItem[] | undefined): string | null {
  const ordered = sortReviews(reviews ?? [])
  const latest = ordered[ordered.length - 1]
  return latest ? String(latest.verdict || "").toUpperCase() : null
}

export function formatDiffByteCount(bytes?: number | null): string {
  if (typeof bytes !== "number" || !Number.isFinite(bytes) || bytes < 0) return ""
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}

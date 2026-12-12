import type { DeliverableAvailabilityScope, DeliverableItem, HarnessActorInfo, HarnessSubmission } from "@/types"

const WINDOWS_DRIVE_RE = /^[A-Za-z]:[\\/]/
const GIT_HOST_REF_URL_RE = /^https?:\/\/(?:www\.)?(?:github\.com|gitlab\.com|bitbucket\.org|gitee\.com)\/.+\/(?:commit|commits|pull|pulls|merge_requests|tree|blob)\/.+/i
const SHORT_COMMIT_SHA_RE = /^[0-9a-fA-F]{7,40}$/

export interface NormalizedDeliverableView {
  id: string
  title: string
  kind: string
  path?: string
  extension?: string
  sizeBytes?: number
  summary?: string
  content?: string
  createdAtMs: number
  submissionId?: string
  submissionVersion?: string
  availabilityScope: DeliverableAvailabilityScope
  producer?: string
  accessibleLocation?: string
  verificationSummary?: string
  uncoveredItems: string[]
  isShareableUrl: boolean
  isLocalOnly: boolean
  isRepoRef: boolean
  isCenterPublished: boolean
}

function trimToUndefined(raw: unknown): string | undefined {
  if (typeof raw !== "string") return undefined
  const t = raw.trim()
  return t.length > 0 ? t : undefined
}

export function isLoopbackHttpUrl(raw?: string | null): boolean {
  const clean = trimToUndefined(raw)
  if (!clean || !/^https?:\/\//i.test(clean)) return false
  try {
    const host = new URL(clean).hostname.toLowerCase()
    return host === "localhost" || host === "127.0.0.1" || host === "0.0.0.0" || host === "::1" || host === "[::1]"
  } catch {
    return false
  }
}

export function isCenterPublishedRef(raw?: string | null): boolean {
  const clean = trimToUndefined(raw)
  if (!clean || GIT_HOST_REF_URL_RE.test(clean)) return false
  const lower = clean.toLowerCase()
  if (
    lower.startsWith("center://")
    || lower.startsWith("artifact://")
    || lower.startsWith("blob://")
    || lower.startsWith("s3://")
    || lower.startsWith("oss://")
    || lower.startsWith("gcs://")
    || lower.startsWith("/api/center/artifacts/")
  ) {
    return true
  }
  return /^https?:\/\//i.test(clean) && !isLoopbackHttpUrl(clean)
}

export function isRepoRef(raw?: string | null): boolean {
  const clean = trimToUndefined(raw)
  if (!clean) return false
  if (GIT_HOST_REF_URL_RE.test(clean)) return true
  const lower = clean.toLowerCase()
  return (
    lower.startsWith("git:")
    || lower.startsWith("git://")
    || lower.startsWith("commit:")
    || lower.startsWith("branch:")
    || lower.startsWith("pr:")
    || lower.startsWith("pr#")
    || lower.startsWith("repo:")
    || lower.startsWith("refs/heads/")
    || lower.startsWith("refs/tags/")
    || lower.startsWith("origin/")
    || SHORT_COMMIT_SHA_RE.test(clean)
  )
}

export function isLocalDiskOrWorkspacePath(raw?: string | null): boolean {
  const clean = trimToUndefined(raw)
  if (!clean) return true
  if (isCenterPublishedRef(clean) || isRepoRef(clean)) return false
  const lower = clean.toLowerCase()
  return (
    WINDOWS_DRIVE_RE.test(clean)
    || clean.startsWith("\\\\")
    || clean.startsWith("/")
    || lower.startsWith("file://")
    || lower.startsWith("sandbox:")
    || isLoopbackHttpUrl(clean)
    || !clean.includes("://")
  )
}

export function normalizeSubmissionVersion(raw: unknown): string | undefined {
  if (typeof raw === "number" && Number.isFinite(raw) && raw > 0) {
    return `v${Math.floor(raw)}`
  }
  const clean = trimToUndefined(raw)
  if (!clean) return undefined
  if (/^\d+$/.test(clean)) return `v${clean}`
  if (/^[vV]\d+/.test(clean)) return `v${clean.slice(1)}`
  return clean
}

export function formatActorString(raw?: string | HarnessActorInfo | null): string | undefined {
  if (!raw) return undefined
  if (typeof raw === "string") return trimToUndefined(raw)
  const kind = trimToUndefined(raw.kind)?.toLowerCase()
  const id = trimToUndefined(raw.id)
  if (kind && id) return `${kind}:${id}`
  return id || kind
}

export function resolveDeliverableAvailabilityScope(input: {
  availabilityScope?: string | null
  path?: string | null
  accessibleLocation?: string | null
  commitSha?: string | null
}): DeliverableAvailabilityScope {
  const path = trimToUndefined(input.path)
  const accessible = trimToUndefined(input.accessibleLocation)
  const commitSha = trimToUndefined(input.commitSha)
  const hasCenter = isCenterPublishedRef(accessible) || isCenterPublishedRef(path)
  const hasRepo = isRepoRef(accessible) || isRepoRef(path) || Boolean(commitSha && !path && !accessible)

  const rawScope = trimToUndefined(input.availabilityScope)?.toUpperCase()
  if (rawScope === "LOCAL_ONLY") return "LOCAL_ONLY"
  if (rawScope === "CENTER_PUBLISHED") return hasCenter ? "CENTER_PUBLISHED" : "LOCAL_ONLY"
  if (rawScope === "REPO_REF") return hasRepo || Boolean(commitSha) ? "REPO_REF" : "LOCAL_ONLY"

  if (hasCenter) return "CENTER_PUBLISHED"
  if (hasRepo) return "REPO_REF"
  return "LOCAL_ONLY"
}

export function isSafeRemoteHttpUrl(raw?: string | null): boolean {
  const clean = trimToUndefined(raw)
  if (!clean || !/^https?:\/\//i.test(clean)) return false
  return !isLoopbackHttpUrl(clean)
}

export function normalizeDeliverableItem(item: DeliverableItem): NormalizedDeliverableView {
  const path = trimToUndefined(item.path)
  const rawAccessible = trimToUndefined(item.accessibleLocation)
  const scope = resolveDeliverableAvailabilityScope({
    availabilityScope: item.availabilityScope,
    path,
    accessibleLocation: rawAccessible,
    commitSha: item.commitSha,
  })
  let accessibleLocation: string | undefined
  if (scope === "CENTER_PUBLISHED") {
    accessibleLocation = isCenterPublishedRef(rawAccessible) ? rawAccessible : isCenterPublishedRef(path) ? path : undefined
  } else if (scope === "REPO_REF") {
    accessibleLocation = isRepoRef(rawAccessible)
      ? rawAccessible
      : isRepoRef(path)
        ? path
        : item.commitSha
          ? (item.commitSha.startsWith("commit:") ? item.commitSha : `commit:${item.commitSha}`)
          : undefined
  } else {
    accessibleLocation = path || (rawAccessible && !isLoopbackHttpUrl(rawAccessible) ? rawAccessible : rawAccessible)
  }

  const uncovered = Array.from(
    new Set(
      (item.uncoveredItems || [])
        .map((v) => trimToUndefined(v))
        .filter((v): v is string => Boolean(v)),
    ),
  )
  const submissionVersion = normalizeSubmissionVersion(item.submissionVersion)
    || (trimToUndefined(item.submissionId) ? "v1" : undefined)

  return {
    id: item.id,
    title: item.title,
    kind: item.kind || "document",
    path,
    extension: trimToUndefined(item.extension),
    sizeBytes: item.sizeBytes,
    summary: trimToUndefined(item.summary),
    content: item.content,
    createdAtMs: item.createdAtMs || 0,
    submissionId: trimToUndefined(item.submissionId),
    submissionVersion,
    availabilityScope: scope,
    producer: formatActorString(item.producer),
    accessibleLocation,
    verificationSummary: trimToUndefined(item.verificationSummary),
    uncoveredItems: uncovered,
    isShareableUrl: scope !== "LOCAL_ONLY" && isSafeRemoteHttpUrl(accessibleLocation),
    isLocalOnly: scope === "LOCAL_ONLY",
    isRepoRef: scope === "REPO_REF",
    isCenterPublished: scope === "CENTER_PUBLISHED",
  }
}

function inferKindFromLocation(rawRef: string, scope: DeliverableAvailabilityScope): { kind: string; extension?: string; title: string } {
  if (scope === "REPO_REF") {
    return { kind: "diff", title: rawRef }
  }
  const clean = rawRef.replace(/\\/g, "/").split("?")[0]
  const base = clean.split("/").filter(Boolean).pop() || rawRef
  const dot = base.lastIndexOf(".")
  const ext = dot > 0 && dot < base.length - 1 ? base.slice(dot + 1).toLowerCase() : ""
  const extMap: Record<string, string> = {
    html: "html", htm: "html", pdf: "pdf", png: "image", jpg: "image", jpeg: "image", webp: "image", svg: "image",
    pptx: "ppt", ppt: "ppt", docx: "doc", doc: "doc", xlsx: "sheet", xls: "sheet", csv: "sheet", md: "markdown",
    mmd: "diagram", mermaid: "diagram", ts: "code", tsx: "code", js: "code", java: "code", py: "code",
  }
  return {
    kind: extMap[ext] || (scope === "CENTER_PUBLISHED" ? "report" : "document"),
    extension: ext || undefined,
    title: base,
  }
}

export function deriveSubmissionDeliverables(submission: HarnessSubmission, fallbackVersion?: string): NormalizedDeliverableView[] {
  const version = normalizeSubmissionVersion(submission.submissionVersion) || normalizeSubmissionVersion(fallbackVersion) || "v1"
  const producer = formatActorString(submission.producer) || formatActorString(submission.submitter)
  const verificationSummary = trimToUndefined(submission.verificationSummary) || trimToUndefined(submission.verificationNotes)
  const uncovered = Array.from(
    new Set(
      [...(submission.uncoveredItems || []), ...(submission.knownGaps || []), ...(submission.residualRisks || [])]
        .map((v) => trimToUndefined(v))
        .filter((v): v is string => Boolean(v)),
    ),
  )

  if (Array.isArray(submission.deliverableItems) && submission.deliverableItems.length > 0) {
    return submission.deliverableItems.map((raw, idx) =>
      normalizeDeliverableItem({
        ...raw,
        id: raw.id || `${submission.submissionId}-d-${idx}`,
        submissionId: raw.submissionId || submission.submissionId,
        submissionVersion: raw.submissionVersion || version,
        producer: raw.producer || producer,
        verificationSummary: raw.verificationSummary || verificationSummary,
        uncoveredItems: raw.uncoveredItems?.length ? raw.uncoveredItems : uncovered,
        createdAtMs: raw.createdAtMs || submission.createdAtEpochMs || 0,
      }),
    )
  }

  const rawList = submission.deliverables || []
  const items: NormalizedDeliverableView[] = []
  rawList.forEach((rawRef, idx) => {
    const clean = trimToUndefined(rawRef)
    if (!clean) return
    const scope = resolveDeliverableAvailabilityScope({ path: clean, accessibleLocation: clean })
    const meta = inferKindFromLocation(clean, scope)
    items.push(
      normalizeDeliverableItem({
        id: `${submission.submissionId}-d-${idx}`,
        title: meta.title,
        kind: meta.kind,
        extension: meta.extension,
        path: scope === "LOCAL_ONLY" ? clean : undefined,
        accessibleLocation: clean,
        availabilityScope: scope,
        submissionId: submission.submissionId,
        submissionVersion: version,
        producer,
        verificationSummary,
        uncoveredItems: uncovered,
        createdAtMs: submission.createdAtEpochMs || 0,
      }),
    )
  })
  return items
}

export function buildLocalOnlyExportPatchHint(item: NormalizedDeliverableView): string {
  const loc = item.path || item.accessibleLocation || item.title
  return `git diff -- "${loc.replace(/"/g, '\\"')}"`
}

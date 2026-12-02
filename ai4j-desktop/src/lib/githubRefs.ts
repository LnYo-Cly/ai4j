export type GitHubRefKind = "pull" | "issue" | "auto"
export type GitHubRefState = "open" | "merged" | "closed" | "draft"

export interface GitHubWorkspaceRepo {
  owner: string
  repo: string
  fullName: string
}

export interface GitHubRefDescriptor {
  owner: string
  repo: string
  fullName: string
  number: number
  kind: GitHubRefKind
  url: string
}

export interface GitHubRefPreview {
  found: boolean
  kind: "pull" | "issue"
  owner: string
  repo: string
  fullName: string
  number: number
  url: string
  state?: GitHubRefState
  title?: string
  headRef?: string | null
  baseRef?: string | null
  author?: string | null
  bodyPreview?: string
  labels?: string[]
  updatedAt?: string | null
  error?: string
  status?: number
}

const GITHUB_URL_RE =
  /^https?:\/\/(?:www\.)?github\.com\/([A-Za-z0-9_.-]{1,100})\/([A-Za-z0-9_.-]{1,100})\/(pull|issues)\/([1-9]\d{0,7})(?:[/?#].*)?$/i

const GITHUB_INTERNAL_RE =
  /^ghref:\/\/([A-Za-z0-9_.-]{1,100})\/([A-Za-z0-9_.-]{1,100})\/(pull|issue|auto)\/([1-9]\d{0,7})$/i

const PROTECTED_MD_RE = /(!?\[[^\]]*\]\([^)\n]+\)|https?:\/\/[^\s<>()]+)/g

const CROSS_REPO_SHORTHAND_RE =
  /(^|[\s([{\u3000-\u303F\u4E00-\u9FFF\uFF00-\uFFEF,;:])([A-Za-z0-9](?:[A-Za-z0-9-]{0,38}))\/([A-Za-z0-9_.-]{1,100})#([1-9]\d{0,6})(?![A-Za-z0-9_/-])/g

const CONTEXT_PULL_RE =
  /(^|[\s([{\u3000-\u303F\u4E00-\u9FFF\uFF00-\uFFEF,;:])((?:PR|Pull\s+Request|拉取请求|合并请求)\s*)(#([1-9]\d{0,6}))(?![A-Za-z0-9_/-])/gi

const CONTEXT_ISSUE_RE =
  /(^|[\s([{\u3000-\u303F\u4E00-\u9FFF\uFF00-\uFFEF,;:])((?:Issues?)\s*)(#([1-9]\d{0,6}))(?![A-Za-z0-9_/-])/gi

const CONTEXT_AUTO_RE =
  /(^|[\s([{\u3000-\u303F\u4E00-\u9FFF\uFF00-\uFFEF,;:])((?:Fixes|Fixed|Closes|Closed|Resolves|Resolved|Refs?|修复|关联|合并)\s*)(#([1-9]\d{0,6}))(?![A-Za-z0-9_/-])/gi

const CONTEXT_PAREN_RE = /(\()(#([1-9]\d{0,6}))(\))/g

function isValidSegment(segment: string): boolean {
  return Boolean(segment && segment !== "." && segment !== ".." && /^[A-Za-z0-9_.-]{1,100}$/.test(segment))
}

export function buildGitHubWebUrl(owner: string, repo: string, kind: GitHubRefKind, number: number): string {
  const pathPart = kind === "issue" ? "issues" : "pull"
  return `https://github.com/${owner}/${repo}/${pathPart}/${number}`
}

export function buildGitHubInternalHref(ref: {
  owner: string
  repo: string
  kind: GitHubRefKind
  number: number
}): string {
  return `ghref://${ref.owner}/${ref.repo}/${ref.kind}/${ref.number}`
}

/**
 * Parses an external GitHub PR or Issue URL into a normalized descriptor.
 */
export function parseGitHubRefUrl(rawHref: string): GitHubRefDescriptor | null {
  const trimmed = (rawHref || "").trim()
  const match = GITHUB_URL_RE.exec(trimmed)
  if (!match) return null
  const owner = match[1]
  const repo = match[2]
  if (!isValidSegment(owner) || !isValidSegment(repo)) return null
  const kind: GitHubRefKind = match[3].toLowerCase() === "pull" ? "pull" : "issue"
  const number = Number(match[4])
  if (!Number.isSafeInteger(number) || number <= 0) return null
  return {
    owner,
    repo,
    fullName: `${owner}/${repo}`,
    number,
    kind,
    url: trimmed,
  }
}

/**
 * Parses an internal `ghref://owner/repo/kind/number` link emitted by markdown preprocessing.
 */
export function parseGitHubInternalHref(rawHref: string): GitHubRefDescriptor | null {
  const trimmed = (rawHref || "").trim()
  const match = GITHUB_INTERNAL_RE.exec(trimmed)
  if (!match) return null
  const owner = match[1]
  const repo = match[2]
  if (!isValidSegment(owner) || !isValidSegment(repo)) return null
  const kind = match[3].toLowerCase() as GitHubRefKind
  const number = Number(match[4])
  if (!Number.isSafeInteger(number) || number <= 0) return null
  return {
    owner,
    repo,
    fullName: `${owner}/${repo}`,
    number,
    kind,
    url: buildGitHubWebUrl(owner, repo, kind, number),
  }
}

/**
 * Rewrites `owner/repo#123` and workspace-contextual `PR #123` / `Issue #123` / `(#123)`
 * references in a plain prose markdown segment (already outside code fences/inline code)
 * into `ghref://` links while skipping existing markdown links and raw URLs.
 */
export function rewriteGitHubShorthands(
  proseSegment: string,
  defaultRepo?: GitHubWorkspaceRepo | null,
): string {
  if (!proseSegment || !proseSegment.includes("#")) return proseSegment
  const hasDefault = Boolean(defaultRepo && isValidSegment(defaultRepo.owner) && isValidSegment(defaultRepo.repo))

  const parts = proseSegment.split(PROTECTED_MD_RE)
  return parts
    .map((chunk, idx) => {
      if (idx % 2 === 1 || !chunk || !chunk.includes("#")) return chunk

      // 1. Explicit owner/repo#123
      let out = chunk.replace(
        CROSS_REPO_SHORTHAND_RE,
        (full, prefix: string, owner: string, repo: string, numStr: string) => {
          if (!isValidSegment(owner) || !isValidSegment(repo)) return full
          const num = Number(numStr)
          if (!Number.isSafeInteger(num) || num <= 0) return full
          const href = buildGitHubInternalHref({ owner, repo, kind: "auto", number: num })
          const label =
            hasDefault &&
            defaultRepo &&
            owner.toLowerCase() === defaultRepo.owner.toLowerCase() &&
            repo.toLowerCase() === defaultRepo.repo.toLowerCase()
              ? `#${num}`
              : `${owner}/${repo}#${num}`
          return `${prefix}[${label}](${href})`
        },
      )

      if (!hasDefault || !defaultRepo) return out

      // Split again so newly generated ghref links are never double-matched below
      const subParts = out.split(PROTECTED_MD_RE)
      out = subParts
        .map((sub, subIdx) => {
          if (subIdx % 2 === 1 || !sub || !sub.includes("#")) return sub
          let next = sub.replace(
            CONTEXT_PULL_RE,
            (_m, prefix: string, keyword: string, hashNum: string, numStr: string) => {
              const href = buildGitHubInternalHref({
                owner: defaultRepo.owner,
                repo: defaultRepo.repo,
                kind: "pull",
                number: Number(numStr),
              })
              return `${prefix}${keyword}[${hashNum}](${href})`
            },
          )
          next = next.replace(
            CONTEXT_ISSUE_RE,
            (_m, prefix: string, keyword: string, hashNum: string, numStr: string) => {
              const href = buildGitHubInternalHref({
                owner: defaultRepo.owner,
                repo: defaultRepo.repo,
                kind: "issue",
                number: Number(numStr),
              })
              return `${prefix}${keyword}[${hashNum}](${href})`
            },
          )
          next = next.replace(
            CONTEXT_AUTO_RE,
            (_m, prefix: string, keyword: string, hashNum: string, numStr: string) => {
              const href = buildGitHubInternalHref({
                owner: defaultRepo.owner,
                repo: defaultRepo.repo,
                kind: "auto",
                number: Number(numStr),
              })
              return `${prefix}${keyword}[${hashNum}](${href})`
            },
          )
          next = next.replace(
            CONTEXT_PAREN_RE,
            (_m, open: string, hashNum: string, numStr: string, close: string) => {
              const href = buildGitHubInternalHref({
                owner: defaultRepo.owner,
                repo: defaultRepo.repo,
                kind: "auto",
                number: Number(numStr),
              })
              return `${open}[${hashNum}](${href})${close}`
            },
          )
          return next
        })
        .join("")

      return out
    })
    .join("")
}

/**
 * Computes the concise inline pill label for a GitHub PR/Issue link.
 */
export function formatGitHubPillLabel(
  ref: GitHubRefDescriptor,
  rawLinkText: string,
  defaultRepo?: GitHubWorkspaceRepo | null,
): string {
  const text = (rawLinkText || "").trim()
  const sameAsWorkspace = Boolean(
    defaultRepo && defaultRepo.fullName.toLowerCase() === ref.fullName.toLowerCase(),
  )
  const isCanonicalLinkText =
    !text ||
    text === ref.url ||
    /^https?:\/\/(?:www\.)?github\.com\//i.test(text) ||
    text === `#${ref.number}` ||
    text.toLowerCase() === `${ref.fullName}#${ref.number}`.toLowerCase() ||
    new RegExp(`^(?:pr|pull\\s*request|issue)\\s*#${ref.number}$`, "i").test(text)

  if (!isCanonicalLinkText) {
    return text
  }
  if (sameAsWorkspace || text === `#${ref.number}`) {
    return `#${ref.number}`
  }
  return `${ref.fullName}#${ref.number}`
}

export function gitHubRefCacheKey(ref: Pick<GitHubRefDescriptor, "owner" | "repo" | "number">): string {
  return `${ref.owner}/${ref.repo}#${ref.number}`.toLowerCase()
}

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

const GITHUB_URL_RE = /^https?:\/\/(?:www\.)?github\.com\/([A-Za-z0-9_.-]{1,100})\/([A-Za-z0-9_.-]{1,100})\/(pull|issues)\/([1-9]\d{0,7})(?:[/?#].*)?$/i
const GITHUB_INTERNAL_RE = /^ghref:\/\/([A-Za-z0-9_.-]{1,100})\/([A-Za-z0-9_.-]{1,100})\/(pull|issue|auto)\/([1-9]\d{0,7})$/i
const PROTECTED_MD_RE = /(!?\[[^\]]*\]\([^)\n]+\)|https?:\/\/[^\s<>()]+)/g
const BOUNDARY = String.raw`(^|[\s([{\u3000-\u303F\u4E00-\u9FFF\uFF00-\uFFEF,;:])`
const NUM_TAIL = String.raw`(#([1-9]\d{0,6}))(?![A-Za-z0-9_/-])`
const CROSS_REPO_RE = new RegExp(`${BOUNDARY}([A-Za-z0-9](?:[A-Za-z0-9-]{0,38}))/([A-Za-z0-9_.-]{1,100})#([1-9]\\d{0,6})(?![A-Za-z0-9_/-])`, "g")
const CONTEXT_RULES: ReadonlyArray<[RegExp, GitHubRefKind]> = [
  [new RegExp(`${BOUNDARY}((?:PR|Pull\\s+Request|拉取请求|合并请求)\\s*)${NUM_TAIL}`, "gi"), "pull"],
  [new RegExp(`${BOUNDARY}((?:Issues?)\\s*)${NUM_TAIL}`, "gi"), "issue"],
  [new RegExp(`${BOUNDARY}((?:Fixes|Fixed|Closes|Closed|Resolves|Resolved|Refs?|修复|关联|合并)\\s*)${NUM_TAIL}`, "gi"), "auto"],
]
const CONTEXT_PAREN_RE = /(\()(#([1-9]\d{0,6}))(\))/g

const isValidSegment = (s: string): boolean => Boolean(s && s !== "." && s !== ".." && /^[A-Za-z0-9_.-]{1,100}$/.test(s))

export const buildGitHubWebUrl = (owner: string, repo: string, kind: GitHubRefKind, number: number): string =>
  `https://github.com/${owner}/${repo}/${kind === "issue" ? "issues" : "pull"}/${number}`

export const buildGitHubInternalHref = (ref: { owner: string; repo: string; kind: GitHubRefKind; number: number }): string =>
  `ghref://${ref.owner}/${ref.repo}/${ref.kind}/${ref.number}`

function parseDescriptor(
  rawHref: string,
  re: RegExp,
  resolveKind: (raw: string) => GitHubRefKind,
  resolveUrl?: (owner: string, repo: string, kind: GitHubRefKind, number: number) => string,
): GitHubRefDescriptor | null {
  const trimmed = (rawHref || "").trim()
  const match = re.exec(trimmed)
  if (!match) return null
  const [, owner, repo, rawKind, numStr] = match
  const number = Number(numStr)
  if (!isValidSegment(owner) || !isValidSegment(repo) || !Number.isSafeInteger(number) || number <= 0) return null
  const kind = resolveKind(rawKind)
  return { owner, repo, fullName: `${owner}/${repo}`, number, kind, url: resolveUrl ? resolveUrl(owner, repo, kind, number) : trimmed }
}

export const parseGitHubRefUrl = (rawHref: string): GitHubRefDescriptor | null =>
  parseDescriptor(rawHref, GITHUB_URL_RE, (raw) => (raw.toLowerCase() === "pull" ? "pull" : "issue"))

export const parseGitHubInternalHref = (rawHref: string): GitHubRefDescriptor | null =>
  parseDescriptor(rawHref, GITHUB_INTERNAL_RE, (raw) => raw.toLowerCase() as GitHubRefKind, buildGitHubWebUrl)

const mapUnprotected = (text: string, fn: (chunk: string) => string): string =>
  text.split(PROTECTED_MD_RE).map((chunk, i) => (i % 2 === 1 || !chunk.includes("#") ? chunk : fn(chunk))).join("")

export function rewriteGitHubShorthands(proseSegment: string, defaultRepo?: GitHubWorkspaceRepo | null): string {
  if (!proseSegment || !proseSegment.includes("#")) return proseSegment
  const validDefault = defaultRepo && isValidSegment(defaultRepo.owner) && isValidSegment(defaultRepo.repo) ? defaultRepo : null

  return mapUnprotected(proseSegment, (chunk) => {
    const out = chunk.replace(CROSS_REPO_RE, (full, prefix: string, owner: string, repo: string, numStr: string) => {
      const number = Number(numStr)
      if (!isValidSegment(owner) || !isValidSegment(repo) || !Number.isSafeInteger(number) || number <= 0) return full
      const sameRepo =
        validDefault &&
        owner.toLowerCase() === validDefault.owner.toLowerCase() &&
        repo.toLowerCase() === validDefault.repo.toLowerCase()
      return `${prefix}[${sameRepo ? `#${number}` : `${owner}/${repo}#${number}`}](${buildGitHubInternalHref({ owner, repo, kind: "auto", number })})`
    })
    if (!validDefault) return out
    const { owner, repo } = validDefault
    return mapUnprotected(out, (sub) => {
      let next = sub
      for (const [re, kind] of CONTEXT_RULES) {
        next = next.replace(re, (_m, prefix: string, keyword: string, hashNum: string, numStr: string) =>
          `${prefix}${keyword}[${hashNum}](${buildGitHubInternalHref({ owner, repo, kind, number: Number(numStr) })})`,
        )
      }
      return next.replace(CONTEXT_PAREN_RE, (_m, open: string, hashNum: string, numStr: string, close: string) =>
        `${open}[${hashNum}](${buildGitHubInternalHref({ owner, repo, kind: "auto", number: Number(numStr) })})${close}`,
      )
    })
  })
}

export function formatGitHubPillLabel(
  ref: GitHubRefDescriptor,
  rawLinkText: string,
  defaultRepo?: GitHubWorkspaceRepo | null,
): string {
  const text = (rawLinkText || "").trim()
  const sameAsWorkspace = Boolean(defaultRepo && defaultRepo.fullName.toLowerCase() === ref.fullName.toLowerCase())
  const isCanonical =
    !text ||
    text === ref.url ||
    /^https?:\/\/(?:www\.)?github\.com\//i.test(text) ||
    text === `#${ref.number}` ||
    text.toLowerCase() === `${ref.fullName}#${ref.number}`.toLowerCase() ||
    new RegExp(`^(?:pr|pull\\s*request|issue)\\s*#${ref.number}$`, "i").test(text)
  if (!isCanonical) return text
  return sameAsWorkspace || text === `#${ref.number}` ? `#${ref.number}` : `${ref.fullName}#${ref.number}`
}

export const gitHubRefCacheKey = (ref: Pick<GitHubRefDescriptor, "owner" | "repo" | "number">): string =>
  `${ref.owner}/${ref.repo}#${ref.number}`.toLowerCase()

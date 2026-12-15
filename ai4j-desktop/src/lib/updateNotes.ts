export interface ReleaseEntry {
  version: string
  tagName: string
  name: string
  body: string
  htmlUrl: string
  downloadUrl?: string | null
  publishedAt?: string | null
}

export interface UpdateCheckResult {
  currentVersion: string
  latestVersion: string
  hasUpdate: boolean
  releaseName: string
  releaseNotes: string
  releaseUrl: string
  downloadUrl: string
  publishedAt?: string | null
  source: string
  releases?: ReleaseEntry[]
  sha256SumsUrl?: string | null
  canAutoInstall?: boolean
  seamlessUpdaterReady?: boolean
}

export type UpdateProgressStage = "downloading" | "verifying" | "extracting" | "installing" | "opened"
export type ChangelogCategory = "features" | "improvements" | "fixes"

export interface UpdateProgressEvent {
  stage: UpdateProgressStage | string
  downloadedBytes: number
  totalBytes?: number | null
  percent?: number | null
  message?: string | null
}

export interface InstallUpdateOutcome { action: string; filePath: string; sha256: string; verified: boolean }
export interface ChangelogItem { text: string; version: string }
export interface AggregatedChangelog {
  versionCount: number
  oldestVersion: string | null
  newestVersion: string | null
  features: ChangelogItem[]
  improvements: ChangelogItem[]
  fixes: ChangelogItem[]
  rawFallback: string
}

const ZH_MARKER_RE = /<!--\s*lang\s*:\s*zh\s*-->/i
const HEADING_RE = /^#{1,6}\s+(.+)$/
const BULLET_RE = /^\s*[-*•]\s+(.+)$/
const CONVENTIONAL_PREFIX_RE = /^(feat|fix|perf|refactor|chore|docs|style|test|build|ci)(\(([^)]+)\))?(!)?:\s*(.+)$/i
const TRAILING_SHA_RE = /\s*\(`?[0-9a-f]{7,12}`?\)\s*$/i
const GITHUB_PR_SUFFIX_RE = /\s+by\s+@[\w-]+\s+in\s+https?:\/\/github\.com\/[^\s]+\/pull\/(\d+)\s*$/i

export function extractLocalizedReleaseBody(body: string, locale: string): string {
  const raw = (body || "").trim()
  if (!raw) return ""
  const match = ZH_MARKER_RE.exec(raw)
  if (!match || match.index === undefined) return raw
  const enPart = raw.slice(0, match.index).trim()
  const zhPart = raw.slice(match.index + match[0].length).trim()
  return locale.toLowerCase().startsWith("zh") ? zhPart || enPart : enPart || zhPart
}

function classifyHeading(heading: string): ChangelogCategory | "auto" | "ignore" {
  const norm = heading.trim().toLowerCase()
  if (/new feature|^features$|新功能|新增功能|特性/.test(norm)) return "features"
  if (/bug ?fix|^fixes$|错误修复|问题修复|修复/.test(norm)) return "fixes"
  if (/improvement|enhancement|other change|^changes$|改进|优化|变更/.test(norm)) return "improvements"
  if (/what'?s changed/.test(norm)) return "auto"
  return /^studio-v|^v?\d+\.\d+\.\d+|checksum|full changelog|download/.test(norm) ? "ignore" : "auto"
}

function cleanBulletText(raw: string): { text: string; inferredCategory: ChangelogCategory | null } {
  let text = raw.trim()
  const prMatch = GITHUB_PR_SUFFIX_RE.exec(text)
  const prNumber = prMatch ? prMatch[1] : null
  if (prMatch) text = text.slice(0, prMatch.index).trim()
  text = text.replace(TRAILING_SHA_RE, "").trim().replace(/^\*\*([^*]+)\*\*:\s*/, "$1: ")

  let inferredCategory: ChangelogCategory | null = null
  const conv = CONVENTIONAL_PREFIX_RE.exec(text)
  if (conv) {
    const type = conv[1].toLowerCase()
    const scope = conv[3]?.trim()
    inferredCategory = type === "feat" ? "features" : type === "fix" ? "fixes" : "improvements"
    text = scope ? `${scope}: ${conv[5].trim()}` : conv[5].trim()
  }
  if (prNumber && !text.includes(`#${prNumber}`)) text = `${text} (#${prNumber})`
  return { text: text.trim(), inferredCategory }
}

function parseSingleRelease(body: string, version: string, locale: string): Record<ChangelogCategory, ChangelogItem[]> {
  const result: Record<ChangelogCategory, ChangelogItem[]> = { features: [], improvements: [], fixes: [] }
  const localized = extractLocalizedReleaseBody(body, locale)
  if (!localized) return result

  let section: ChangelogCategory | "auto" | "ignore" = "auto"
  for (const rawLine of localized.split(/\r?\n/)) {
    const line = rawLine.trim()
    if (!line || line.startsWith("**Full Changelog**") || line.startsWith("<!--")) continue
    const headingMatch = HEADING_RE.exec(line)
    if (headingMatch) {
      section = classifyHeading(headingMatch[1])
      continue
    }
    if (section === "ignore") continue
    const bulletMatch = BULLET_RE.exec(rawLine)
    if (!bulletMatch) continue
    const { text, inferredCategory } = cleanBulletText(bulletMatch[1])
    if (text) result[section === "auto" ? inferredCategory ?? "improvements" : section].push({ text, version })
  }
  return result
}

export function aggregateReleaseNotes(
  releases: ReleaseEntry[] | undefined,
  options: { locale: string; fallbackReleaseNotes?: string; latestVersion?: string },
): AggregatedChangelog {
  const entries: ReleaseEntry[] = releases?.length
    ? releases
    : options.latestVersion
      ? [{
          version: options.latestVersion, tagName: `studio-v${options.latestVersion}`,
          name: `AI4J Studio v${options.latestVersion}`, body: options.fallbackReleaseNotes ?? "", htmlUrl: "",
        }]
      : []

  const buckets: Record<ChangelogCategory, ChangelogItem[]> = { features: [], improvements: [], fixes: [] }
  const seen = new Set<string>()
  for (const entry of entries) {
    const parsed = parseSingleRelease(entry.body, entry.version, options.locale)
    for (const cat of ["features", "improvements", "fixes"] as const) {
      for (const item of parsed[cat]) {
        const key = `${cat}::${item.text.toLowerCase()}`
        if (seen.has(key)) continue
        seen.add(key)
        buckets[cat].push(item)
      }
    }
  }

  const newestVersion = entries[0]?.version ?? options.latestVersion ?? null
  const oldestVersion = entries.length > 0 ? entries[entries.length - 1].version : newestVersion
  const rawFallback =
    buckets.features.length + buckets.improvements.length + buckets.fixes.length === 0
      ? extractLocalizedReleaseBody(entries[0]?.body || options.fallbackReleaseNotes || "", options.locale)
      : ""
  return { versionCount: entries.length, oldestVersion, newestVersion, ...buckets, rawFallback }
}

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return "0 B"
  const units = ["B", "KB", "MB", "GB"]
  let value = bytes
  let idx = 0
  while (value >= 1024 && idx < units.length - 1) {
    value /= 1024
    idx += 1
  }
  return idx === 0 ? `${Math.round(value)} B` : `${value.toFixed(1)} ${units[idx]}`
}

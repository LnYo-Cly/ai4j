import type { SurfaceOverlapAdvisory } from "@/types/surfaceOverlap"

export interface OverlapPreviewTaskCandidate {
  taskId: string
  title: string
  status: string
  goal?: string | null
  nodeId?: string | null
  paths?: string[]
  projectId?: string | null
}

const HOTSPOT_BASENAMES = new Set([
  "pom.xml",
  "package.json",
  "package-lock.json",
  "pnpm-lock.yaml",
  "yarn.lock",
  "cargo.toml",
  "go.mod",
  "agents.md",
  "readme.md",
  "index.ts",
  "index.tsx",
])

function normalizePath(raw: string): string {
  return raw.trim().replace(/\\/g, "/").replace(/^\.\//, "").replace(/^\/+/, "")
}

function isHotspot(path: string): boolean {
  const base = path.split("/").pop()?.toLowerCase() ?? ""
  return HOTSPOT_BASENAMES.has(base)
}

function extractTokens(text: string): Set<string> {
  const tokens = new Set<string>()
  const cleaned = text.toLowerCase()
  for (const m of cleaned.matchAll(/[a-z0-9_]{3,}/g)) {
    tokens.add(m[0])
  }
  const cjk = cleaned.match(/[\u4e00-\u9fff]+/g) ?? []
  for (const run of cjk) {
    if (run.length === 1) continue
    for (let i = 0; i < run.length - 1; i++) {
      tokens.add(run.slice(i, i + 2))
    }
  }
  return tokens
}

export function parseDraftSurfacePaths(raw: string): string[] {
  return raw
    .split(/[\n,;]+/)
    .map(normalizePath)
    .filter((p) => p.length > 0 && (p.includes("/") || p.includes(".")))
}

/**
 * Pure client-side mirror of TaskSurfaceOverlapEngine.previewCreateOverlaps
 * used for instant pre-create hints while daemon RPC is offline or debouncing.
 */
export function matchLocalPreCreateOverlaps(
  candidates: OverlapPreviewTaskCandidate[],
  projectId: string | null | undefined,
  draftTitle: string,
  draftGoal: string,
  draftPathsRaw: string,
): SurfaceOverlapAdvisory[] {
  const title = draftTitle.trim()
  const paths = parseDraftSurfacePaths(draftPathsRaw)
  if (!title && paths.length === 0) return []

  const draftTokens = extractTokens(`${title} ${draftGoal}`)
  const hits: SurfaceOverlapAdvisory[] = []

  for (const task of candidates) {
    if (projectId && task.projectId && task.projectId !== projectId) continue
    const normStatus = (task.status || "").toUpperCase()
    if (normStatus === "DONE" || normStatus === "CANCELLED") continue

    const taskPaths = (task.paths ?? []).map(normalizePath)
    const matchedBusiness: string[] = []
    const matchedMedium: string[] = []
    const matchedHotspot: string[] = []

    for (const dp of paths) {
      const isDir = dp.endsWith("/") || dp.endsWith("/**") || dp.endsWith("/*")
      const prefix = dp.replace(/\/\*\*?$/, "/").replace(/\/+$/, "/")
      for (const tp of taskPaths) {
        if (!isDir && tp.toLowerCase() === dp.toLowerCase()) {
          if (isHotspot(tp)) matchedHotspot.push(tp)
          else matchedBusiness.push(tp)
        } else if (isDir && tp.toLowerCase().startsWith(prefix.toLowerCase())) {
          matchedMedium.push(tp)
        } else if (!isDir && tp.toLowerCase().endsWith(`/${dp.toLowerCase()}`)) {
          if (isHotspot(tp)) matchedHotspot.push(tp)
          else matchedBusiness.push(tp)
        }
      }
    }

    const taskTokens = extractTokens(`${task.title} ${task.goal ?? ""}`)
    let tokenScore = 0
    for (const tok of draftTokens) {
      if (taskTokens.has(tok)) tokenScore++
    }

    if (matchedBusiness.length === 0 && matchedMedium.length === 0 && tokenScore < 2) {
      continue
    }

    const allMatched = [...new Set([...matchedBusiness, ...matchedMedium, ...matchedHotspot])]
    const confidence =
      matchedBusiness.length > 0 ? "high" : matchedMedium.length > 0 || tokenScore >= 3 ? "medium" : "low"
    hits.push({
      taskId: "__draft__",
      title,
      status: "PLANNED",
      targetTaskId: task.taskId,
      targetTitle: task.title,
      targetStatus: normStatus || "ACTIVE",
      targetNodeId: task.nodeId ?? null,
      paths: allMatched,
      confidence,
      source: allMatched.length > 0 ? "active_plan" : "token_hint",
      tokenOverlapScore: tokenScore,
      projectId: task.projectId ?? undefined,
    })
  }

  return hits
    .sort((a, b) => {
      const rank = { high: 3, medium: 2, low: 1 }
      return rank[b.confidence] - rank[a.confidence] || (b.tokenOverlapScore ?? 0) - (a.tokenOverlapScore ?? 0)
    })
    .slice(0, 3)
}

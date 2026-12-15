import { readdirSync, readFileSync } from "node:fs"
import { join, resolve } from "node:path"

const SKIP_DIRS = new Set(["node_modules", "dist", ".da", "target", "runtime", ".git", "gen", "build"])
const fileListCache = new Map<string, string[]>()
const fileTextCache = new Map<string, string>()

function walk(dir: string, extRe: RegExp, out: string[]): void {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    if (entry.isDirectory()) {
      if (SKIP_DIRS.has(entry.name)) continue
      walk(join(dir, entry.name), extRe, out)
    } else if (entry.isFile() && extRe.test(entry.name)) {
      out.push(join(dir, entry.name))
    }
  }
}

export function listCachedFiles(dir: string, extRe: RegExp = /\.(ts|tsx)$/): string[] {
  const key = `${resolve(dir)}::${extRe.source}`
  const cached = fileListCache.get(key)
  if (cached) return cached
  const out: string[] = []
  walk(resolve(dir), extRe, out)
  fileListCache.set(key, out)
  return out
}

export function readCachedText(filePath: string): string {
  const key = resolve(filePath)
  const cached = fileTextCache.get(key)
  if (cached !== undefined) return cached
  const text = readFileSync(key, "utf8")
  fileTextCache.set(key, text)
  return text
}

#!/usr/bin/env node
/**
 * AI4J SDK Anti-Corruption & Agent-Friendly Code Health Guard
 *
 * Enforces:
 * 1. File-size ceilings for all new files (TS/TSX <= 600 lines, Java main <= 800 lines)
 * 2. Strict Ratchet Baseline for grandfathered large files (can shrink, NEVER grow!)
 * 3. Direct `.getStore()` call ratchet in Java main files (no new callers, existing files never grow!)
 * 4. Desktop `text-[12px]` density ratchet in `ai4j-desktop/src/` TS/TSX files (never grows!)
 * 5. Frontend layering boundaries (`src/lib`, `src/api` & `src/a2ui` cannot import `@/components` or `@/App`)
 * 6. Hygiene rules (no hardcoded developer local paths, no hardcoded API secrets, no console.log spam)
 * 7. Domain-only filename hygiene (no temporary plan/wave/work-package/milestone/priority/test-ID tags
 *    under all ai4j module `src/` trees, `ai4j-desktop/tests/`, `e2e/`, and `scripts/`)
 *
 * Usage:
 *   node scripts/check-code-health.mjs                  # Verify (CI / pre-commit gate)
 *   node scripts/check-code-health.mjs --update-baseline # Ratchet baseline downward after refactors
 */

import { execFileSync } from "node:child_process"
import fs from "node:fs"
import path from "node:path"
import { fileURLToPath } from "node:url"

const __filename = fileURLToPath(import.meta.url)
const __dirname = path.dirname(__filename)
const REPO_ROOT = path.resolve(__dirname, "..")
const BASELINE_PATH = path.join(__dirname, "code-health-baseline.json")

const ARGS = new Set(process.argv.slice(2))
const UPDATE_BASELINE = ARGS.has("--update-baseline")
const ALLOW_RAISE = ARGS.has("--allow-raise")
const IS_GH = process.env.GITHUB_ACTIONS === "true"

const LIMITS = {
  ts: 600,
  java: 800,
}

// Directories skipped ONLY at repository root (never skip nested packages like `.../io/.../harness/`)
const ROOT_SKIP_DIRS = new Set([
  ".harness",
  ".worktrees",
  "harness",
  "docs-site",
  "ai4j-flowgram-webapp-demo",
  "archify",
])

// Build/dependency/VCS directories skipped at any depth
const SKIP_DIRS = new Set([
  ".git",
  "node_modules",
  "target",
  "dist",
  "build",
  "runtime",
  ".docusaurus",
])

const GET_STORE_CALL_RE = /\.getStore\s*\(\s*\)/g
const DESKTOP_TEXT_12_RE = /text-\[12px\]/g

const SECRET_PATTERNS = [
  { name: "OpenAI/Anthropic-like key", re: /\bsk-(?:proj-|ant-)?[A-Za-z0-9_-]{24,}\b/ },
  { name: "Google API key", re: /\bAIza[0-9A-Za-z_-]{30,}\b/ },
  { name: "GitHub PAT", re: /\b(?:ghp|gho|ghu|ghs)_[A-Za-z0-9]{30,}\b/ },
  { name: "Slack token", re: /\bxox[baprs]-[A-Za-z0-9-]{20,}\b/ },
]

const LOCAL_PATH_PATTERNS = [
  { name: "Windows developer home path", re: /[A-Za-z]:\\Users\\[^\\/\s"']+\\/ },
  { name: "Hardcoded local repo path", re: /[A-Za-z]:\\My_Project\\/ },
]

// Domain-only filename hygiene patterns:
// 1. Separator-bounded (case-insensitive): start of segment or after `-`, `_`, `.`
// 2. CamelCase-bounded (uppercase token start after lowercase/digit)
// Avoids false positives on legitimate domain identifiers like `FeishuPbbp2Frame.java`,
// `Bm25Retriever.java`, `knowledgeLayout80x24.test.tsx`, `a2uiDataHelpers.ts`, `v2`, `Mcp`, `S3`, `Sha256`, `Http2`, `Rfc`.
const FORBIDDEN_FILENAME_TAG_PATTERNS = [
  /(^|[-_.])(?:[wW]\d{1,2}[a-zA-Z]?|[wW]ave\d+|[pP][0-3]|[mM][1-4]|[tT]\d{2}|[pP]hase\d+|[sS]print\d+)(?=$|[-_.A-Z])/,
  /(?<=[a-z0-9])(?:W\d{1,2}[a-zA-Z]?|Wave\d+|P[0-3]|M[1-4]|T\d{2}|Phase\d+|Sprint\d+)(?=$|[-_.A-Z])/,
]

export function isFilenameHygieneTarget(rel) {
  return (
    /^ai4j[^/]*\/src\//.test(rel) ||
    rel.startsWith("ai4j-desktop/tests/") ||
    rel.startsWith("e2e/") ||
    rel.startsWith("scripts/")
  )
}

export function findForbiddenFilenameTag(rel) {
  for (const segment of rel.split("/")) {
    for (const pattern of FORBIDDEN_FILENAME_TAG_PATTERNS) {
      const match = pattern.exec(segment)
      if (match) {
        const token = match[0].replace(/^[-_.]/, "")
        return { segment, token }
      }
    }
  }
  return null
}

function walkFiles(dir, out = [], isRoot = true) {
  if (!fs.existsSync(dir)) return out
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    if (SKIP_DIRS.has(entry.name)) continue
    if (isRoot && entry.isDirectory() && ROOT_SKIP_DIRS.has(entry.name)) continue
    const full = path.join(dir, entry.name)
    if (entry.isDirectory()) {
      walkFiles(full, out, false)
    } else if (entry.isFile()) {
      out.push(full)
    }
  }
  return out
}

function shouldSkipRelPath(rel) {
  if (!rel) return true
  const parts = rel.split("/")
  if (parts.length > 1 && ROOT_SKIP_DIRS.has(parts[0])) return true
  for (let i = 0; i < parts.length - 1; i++) {
    if (SKIP_DIRS.has(parts[i])) return true
  }
  return false
}

function walkTargetedRoots(rootDir) {
  const out = []
  if (!fs.existsSync(rootDir)) return out
  for (const entry of fs.readdirSync(rootDir, { withFileTypes: true })) {
    if (!entry.isDirectory() || SKIP_DIRS.has(entry.name) || ROOT_SKIP_DIRS.has(entry.name)) continue
    const full = path.join(rootDir, entry.name)
    if (entry.name === "scripts" || entry.name === "e2e") {
      walkFiles(full, out, false)
    } else if (entry.name.startsWith("ai4j")) {
      const srcDir = path.join(full, "src")
      if (fs.existsSync(srcDir)) walkFiles(srcDir, out, false)
      if (entry.name === "ai4j-desktop") {
        const testsDir = path.join(full, "tests")
        if (fs.existsSync(testsDir)) walkFiles(testsDir, out, false)
      }
    }
  }
  return out
}

function collectCandidateFiles(rootDir) {
  try {
    const raw = execFileSync("git", ["ls-files", "-z", "-c", "-o", "--exclude-standard"], {
      cwd: rootDir,
      encoding: "utf8",
      maxBuffer: 64 * 1024 * 1024,
      stdio: ["ignore", "pipe", "ignore"],
    })
    const seen = new Set()
    const out = []
    for (const rel of raw.split("\0")) {
      if (!rel || seen.has(rel) || shouldSkipRelPath(rel)) continue
      seen.add(rel)
      const full = path.join(rootDir, rel)
      if (fs.existsSync(full)) out.push(full)
    }
    if (out.length > 0) return out
  } catch {
    // Fallback to targeted directory walk when git is unavailable
  }
  return walkTargetedRoots(rootDir)
}
function countMatches(content, regex) {
  if (!content) return 0
  const matches = content.match(regex)
  return matches ? matches.length : 0
}

function toRel(fullPath) {
  return path.relative(REPO_ROOT, fullPath).replace(/\\/g, "/")
}

function countLines(content) {
  if (!content) return 0
  return content.split(/\r?\n/).length
}

function loadBaseline() {
  if (!fs.existsSync(BASELINE_PATH)) {
    return { version: 2, limits: LIMITS, files: {}, getStoreCalls: {}, desktopText12Count: 0 }
  }
  return JSON.parse(fs.readFileSync(BASELINE_PATH, "utf8"))
}

function emitError(file, message) {
  if (IS_GH) {
    console.error(`::error file=${file}::${message}`)
  } else {
    console.error(`  [FAIL] ${file}: ${message}`)
  }
}

function emitNotice(file, message) {
  if (IS_GH) {
    console.log(`::notice file=${file}::${message}`)
  } else {
    console.log(`  [TIP]  ${file}: ${message}`)
  }
}

function main() {
  const baseline = loadBaseline()
  const baselineFiles = baseline.files || {}
  const baselineGetStoreCalls = baseline.getStoreCalls || {}
  const baselineDesktopText12 = baseline.desktopText12Count
  const violations = []
  const ratchetTips = []
  const currentLargeFiles = {}
  const currentGetStoreCalls = {}
  let currentDesktopText12Count = 0

  const allFiles = collectCandidateFiles(REPO_ROOT)
  let checkedTs = 0
  let checkedJava = 0
  let checkedFilenames = 0

  for (const fullPath of allFiles) {
    const rel = toRel(fullPath)

    // 0. Domain-only filename hygiene guard across source, test, E2E, and script paths
    if (isFilenameHygieneTarget(rel)) {
      checkedFilenames++
      const badTag = findForbiddenFilenameTag(rel)
      if (badTag) {
        violations.push({
          file: rel,
          message: `Forbidden temporary plan/wave/milestone/priority/test-ID tag \`${badTag.token}\` in path segment \`${badTag.segment}\`. Use a clear domain-descriptive filename (AGENTS.md Hard Rule 9).`,
        })
      }
    }

    const isDesktopSrcTs =
      rel.startsWith("ai4j-desktop/src/") &&
      (rel.endsWith(".ts") || rel.endsWith(".tsx")) &&
      !rel.endsWith(".d.ts")
    const isDesktopTs =
      (isDesktopSrcTs ||
        (rel.startsWith("ai4j-tui/src/") &&
          (rel.endsWith(".ts") || rel.endsWith(".tsx")) &&
          !rel.endsWith(".d.ts")))
    const isJavaMain = rel.includes("/src/main/java/") && rel.endsWith(".java")

    if (!isDesktopTs && !isJavaMain) continue

    const content = fs.readFileSync(fullPath, "utf8")
    const lines = countLines(content)
    const limit = isDesktopTs ? LIMITS.ts : LIMITS.java

    if (isDesktopTs) checkedTs++
    if (isJavaMain) checkedJava++

    // 1. File-size ceiling & ratchet check
    if (lines > limit) {
      currentLargeFiles[rel] = lines
      const allowed = baselineFiles[rel]
      if (allowed === undefined) {
        violations.push({
          file: rel,
          message: `New/unlisted file has ${lines} lines (limit ${limit}). Split into smaller focused modules for human & AI agent maintainability.`,
        })
      } else if (lines > allowed) {
        violations.push({
          file: rel,
          message: `Grandfathered file grew from ${allowed} -> ${lines} lines (+${lines - allowed}). Ratchet rule forbids growing large files; extract new logic into a separate module.`,
        })
      } else if (allowed - lines >= 20) {
        ratchetTips.push({
          file: rel,
          message: `Shrank from ${allowed} -> ${lines} lines (-${allowed - lines})! Run \`node scripts/check-code-health.mjs --update-baseline\` to lock in the lower ceiling.`,
        })
      }
    } else if (baselineFiles[rel] !== undefined) {
      ratchetTips.push({
        file: rel,
        message: `Now ${lines} lines (under ${limit} limit)! Run \`--update-baseline\` to graduate it off the legacy list.`,
      })
    }

    // 1b. Direct `.getStore()` call ratchet in Java main files (no new callers, listed files never grow)
    if (isJavaMain) {
      const storeCalls = countMatches(content, GET_STORE_CALL_RE)
      if (storeCalls > 0) {
        currentGetStoreCalls[rel] = storeCalls
        const allowedCalls = baselineGetStoreCalls[rel]
        if (allowedCalls === undefined) {
          violations.push({
            file: rel,
            message: `New/unlisted file calls \`.getStore()\` (${storeCalls}x). Direct store access is banned; route through typed command/query APIs.`,
          })
        } else if (storeCalls > allowedCalls) {
          violations.push({
            file: rel,
            message: `Direct \`.getStore()\` calls grew from ${allowedCalls} -> ${storeCalls} (+${storeCalls - allowedCalls}). Ratchet rule forbids adding \`.getStore()\` calls.`,
          })
        } else if (storeCalls < allowedCalls) {
          ratchetTips.push({
            file: rel,
            message: `Reduced \`.getStore()\` calls from ${allowedCalls} -> ${storeCalls} (-${allowedCalls - storeCalls})! Run \`--update-baseline\` to lock in the lower ceiling.`,
          })
        }
      } else if (baselineGetStoreCalls[rel] !== undefined) {
        ratchetTips.push({
          file: rel,
          message: `Eliminated all \`.getStore()\` calls! Run \`--update-baseline\` to remove it from the legacy list.`,
        })
      }
    }

    // 1c. Desktop `text-[12px]` density count accumulator
    if (isDesktopSrcTs) {
      currentDesktopText12Count += countMatches(content, DESKTOP_TEXT_12_RE)
    }

    // 2. Frontend layering boundary guard: src/lib, src/api & src/a2ui must never import UI components or App
    if (
      rel.startsWith("ai4j-desktop/src/lib/") ||
      rel.startsWith("ai4j-desktop/src/api/") ||
      rel.startsWith("ai4j-desktop/src/a2ui/")
    ) {
      const badImport = /from\s+["'](?:@\/components\/|@\/App|\.\.\/components\/|\.\.\/App)/.exec(
        content,
      )
      if (badImport) {
        violations.push({
          file: rel,
          message: `Layering violation: pure \`lib/\`, \`api/\`, or \`a2ui/\` module must not import UI components (${badImport[0]}).`,
        })
      }
    }

    // 3. No console.log spam in desktop UI production code
    if (rel.startsWith("ai4j-desktop/src/")) {
      const logMatch = /\bconsole\.log\s*\(/.exec(content)
      if (logMatch) {
        violations.push({
          file: rel,
          message: `Avoid \`console.log()\` in production UI code; use toast/UI telemetry or \`console.warn/error\`.`,
        })
      }
    }

    // 4. Hardcoded secret & local developer path hygiene
    for (const pat of SECRET_PATTERNS) {
      if (pat.re.test(content)) {
        violations.push({
          file: rel,
          message: `Potential hardcoded secret detected (${pat.name}). Move credentials to env vars or local config.`,
        })
      }
    }
    for (const pat of LOCAL_PATH_PATTERNS) {
      if (pat.re.test(content)) {
        violations.push({
          file: rel,
          message: `Hardcoded local developer path detected (${pat.name}). Use relative paths or runtime home directory APIs.`,
        })
      }
    }
  }

  // 1d. Desktop `text-[12px]` total density ratchet check
  if (typeof baselineDesktopText12 !== "number") {
    violations.push({
      file: "scripts/code-health-baseline.json",
      message: `Missing numeric \`desktopText12Count\` baseline (current count: ${currentDesktopText12Count}).`,
    })
  } else if (currentDesktopText12Count > baselineDesktopText12) {
    violations.push({
      file: "ai4j-desktop/src/",
      message: `Total \`text-[12px]\` count grew from ${baselineDesktopText12} -> ${currentDesktopText12Count} (+${currentDesktopText12Count - baselineDesktopText12}). Ratchet rule forbids increasing \`text-[12px]\` density.`,
    })
  } else if (baselineDesktopText12 - currentDesktopText12Count >= 10) {
    ratchetTips.push({
      file: "ai4j-desktop/src/",
      message: `Total \`text-[12px]\` count shrank from ${baselineDesktopText12} -> ${currentDesktopText12Count} (-${baselineDesktopText12 - currentDesktopText12Count})! Run \`--update-baseline\` to lock in the lower ceiling.`,
    })
  }

  if (UPDATE_BASELINE) {
    const nextFiles = {}
    const sortedKeys = Object.keys(currentLargeFiles).sort()
    for (const key of sortedKeys) {
      const cur = currentLargeFiles[key]
      const prev = baselineFiles[key]
      if (!ALLOW_RAISE && (prev === undefined || cur > prev)) {
        console.error(
          `Refusing to raise/add file-size baseline for ${key} (${prev ?? "unlisted"} -> ${cur}). Pass --allow-raise only if explicitly justified.`,
        )
        process.exit(1)
      }
      nextFiles[key] = cur
    }
    const nextGetStoreCalls = {}
    const sortedStoreKeys = Object.keys(currentGetStoreCalls).sort()
    for (const key of sortedStoreKeys) {
      const cur = currentGetStoreCalls[key]
      const prev = baselineGetStoreCalls[key]
      if (!ALLOW_RAISE && (prev === undefined || cur > prev)) {
        console.error(
          `Refusing to raise/add getStoreCalls baseline for ${key} (${prev ?? "unlisted"} -> ${cur}). Pass --allow-raise only if explicitly justified.`,
        )
        process.exit(1)
      }
      nextGetStoreCalls[key] = cur
    }
    if (
      !ALLOW_RAISE &&
      typeof baselineDesktopText12 === "number" &&
      currentDesktopText12Count > baselineDesktopText12
    ) {
      console.error(
        `Refusing to raise desktopText12Count baseline (${baselineDesktopText12} -> ${currentDesktopText12Count}). Pass --allow-raise only if explicitly justified.`,
      )
      process.exit(1)
    }
    const nextBaseline = {
      version: 2,
      description:
        "Ratchet baseline for legacy large files, direct .getStore() calls, and Desktop text-[12px] density. Values may shrink or be removed, NEVER grow. New files must stay <= limits and must not call .getStore().",
      limits: LIMITS,
      desktopText12Count: currentDesktopText12Count,
      getStoreCalls: nextGetStoreCalls,
      files: nextFiles,
    }
    fs.writeFileSync(BASELINE_PATH, JSON.stringify(nextBaseline, null, 2) + "\n", "utf8")
    const totalGetStore = Object.values(nextGetStoreCalls).reduce((a, b) => a + b, 0)
    console.log(
      `[code-health] Updated ${toRel(BASELINE_PATH)} (${sortedKeys.length} tracked legacy files, ${totalGetStore} .getStore() calls across ${sortedStoreKeys.length} files, ${currentDesktopText12Count} desktop text-[12px]; checked ${checkedTs} TS/TSX + ${checkedJava} Java main files).`,
    )
    return
  }

  const totalGetStore = Object.values(currentGetStoreCalls).reduce((a, b) => a + b, 0)
  console.log(
    `[code-health] Checked ${checkedTs} TS/TSX files (limit <= ${LIMITS.ts}), ${checkedJava} Java main files (limit <= ${LIMITS.java}), ${checkedFilenames} filename-hygiene paths, ${totalGetStore} .getStore() calls (${Object.keys(currentGetStoreCalls).length} files), and ${currentDesktopText12Count} desktop text-[12px].`,
  )

  if (ratchetTips.length > 0) {
    console.log(`\nRatchet opportunities (${ratchetTips.length}):`)
    for (const tip of ratchetTips) {
      emitNotice(tip.file, tip.message)
    }
  }

  if (violations.length > 0) {
    console.error(`\nCode health check FAILED with ${violations.length} violation(s):`)
    for (const v of violations) {
      emitError(v.file, v.message)
    }
    process.exit(1)
  }

  console.log(
    `[code-health] PASS (0 violations, ${Object.keys(baselineFiles).length} ratcheted legacy files, ${Object.keys(baselineGetStoreCalls).length} .getStore() files, desktop text-[12px] <= ${baselineDesktopText12}).`,
  )
}

const isDirectExecution =
  process.argv[1] && path.resolve(process.argv[1]) === path.resolve(__filename)

if (isDirectExecution) {
  main()
}

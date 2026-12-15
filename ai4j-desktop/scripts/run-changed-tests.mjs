#!/usr/bin/env node
/**
 * Runs only ai4j-desktop Bun tests impacted by current git changes (plus modified test files).
 *
 * Usage:
 *   node scripts/run-changed-tests.mjs                 # Working tree changes vs HEAD
 *   node scripts/run-changed-tests.mjs --base main     # Diff against a git ref
 *   node scripts/run-changed-tests.mjs --list          # Print matched test files without running
 *   node scripts/run-changed-tests.mjs --all           # Force full suite
 */
import { execFileSync, spawnSync } from "node:child_process"
import fs from "node:fs"
import os from "node:os"
import path from "node:path"
import { fileURLToPath } from "node:url"

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const DESKTOP_ROOT = path.resolve(__dirname, "..")
const REPO_ROOT = path.resolve(DESKTOP_ROOT, "..")
const SRC_ROOT = path.join(DESKTOP_ROOT, "src")
const TESTS_ROOT = path.join(DESKTOP_ROOT, "tests")

const ARGS = process.argv.slice(2)
const LIST_ONLY = ARGS.includes("--list")
const FORCE_ALL = ARGS.includes("--all")
const baseIdx = ARGS.indexOf("--base")
const BASE_REF = baseIdx >= 0 ? ARGS[baseIdx + 1] : null
const filesIdx = ARGS.indexOf("--files")
const EXPLICIT_FILES = filesIdx >= 0 && ARGS[filesIdx + 1] ? ARGS[filesIdx + 1].split(",").map((s) => s.trim()).filter(Boolean) : null

const CODE_EXTS = [".ts", ".tsx", ".js", ".jsx", ".mjs"]
const IMPORT_RE = /(?:import|export)\s+(?:[^"'`]*?\s+from\s+)?["']([^"']+)["']|import\(\s*["']([^"']+)["']\s*\)/g
const FULL_SUITE_TRIGGERS = new Set(["package.json", "tsconfig.json", "vite.config.ts"])

function norm(p) {
  return path.resolve(p).replace(/\\/g, "/").toLowerCase()
}

function walkCodeFiles(dir, out = []) {
  if (!fs.existsSync(dir)) return out
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    if (entry.isDirectory()) {
      if (entry.name === "node_modules" || entry.name === "dist" || entry.name === ".da") continue
      walkCodeFiles(path.join(dir, entry.name), out)
    } else if (entry.isFile() && CODE_EXTS.some((ext) => entry.name.endsWith(ext))) {
      out.push(path.join(dir, entry.name))
    }
  }
  return out
}

function resolveImport(fromFile, spec, knownFiles) {
  let base = null
  if (spec.startsWith("@/")) {
    base = path.join(SRC_ROOT, spec.slice(2))
  } else if (spec.startsWith(".")) {
    base = path.resolve(path.dirname(fromFile), spec)
  } else {
    return null
  }
  const candidates = [base, ...CODE_EXTS.map((ext) => `${base}${ext}`), ...CODE_EXTS.map((ext) => path.join(base, `index${ext}`))]
  for (const cand of candidates) {
    const key = norm(cand)
    if (knownFiles.has(key)) return key
  }
  return null
}

function getChangedDesktopFiles() {
  const files = new Set()
  const addRel = (rel) => {
    const clean = rel.trim().replace(/^"|"$/g, "")
    if (!clean.startsWith("ai4j-desktop/")) return
    const sub = clean.slice("ai4j-desktop/".length)
    files.add(sub)
  }
  if (BASE_REF) {
    const diffOut = execFileSync("git", ["diff", "--name-only", BASE_REF, "--", "ai4j-desktop"], {
      cwd: REPO_ROOT,
      encoding: "utf8",
    })
    for (const line of diffOut.split(/\r?\n/)) if (line.trim()) addRel(line)
  } else {
    const statusOut = execFileSync("git", ["status", "--porcelain", "-uall", "--", "ai4j-desktop"], {
      cwd: REPO_ROOT,
      encoding: "utf8",
    })
    for (const line of statusOut.split(/\r?\n/)) {
      if (!line || line.length < 4) continue
      const payload = line.slice(3)
      const target = payload.includes(" -> ") ? payload.split(" -> ").pop() : payload
      if (target) addRel(target)
    }
  }
  return Array.from(files)
}

function resolveBunBinary() {
  const candidates = [
    process.platform === "win32" ? "bun.exe" : "bun",
    path.join(os.homedir(), ".bun", "bin", process.platform === "win32" ? "bun.exe" : "bun"),
  ]
  for (const cand of candidates) {
    if (cand.includes(path.sep) && !fs.existsSync(cand)) continue
    const probe = spawnSync(cand, ["--version"], { stdio: "ignore" })
    if (probe.status === 0) return cand
  }
  throw new Error("Could not find `bun` on PATH or under ~/.bun/bin")
}

function main() {
  const allSrcFiles = walkCodeFiles(SRC_ROOT)
  const allTestFiles = walkCodeFiles(TESTS_ROOT)
  const allFiles = [...allSrcFiles, ...allTestFiles]
  const knownFiles = new Map(allFiles.map((f) => [norm(f), f]))
  const testFileKeys = new Set(
    allTestFiles.filter((f) => /\.test\.(ts|tsx|js|jsx|mjs)$/.test(f)).map((f) => norm(f)),
  )

  const changedRel = FORCE_ALL ? ["package.json"] : (EXPLICIT_FILES ?? getChangedDesktopFiles())
  if (changedRel.length === 0) {
    console.log("[test:changed] No changed files under ai4j-desktop/; nothing to run.")
    return
  }

  const runFull = FORCE_ALL || changedRel.some((rel) => FULL_SUITE_TRIGGERS.has(rel))
  let selectedTests
  if (runFull) {
    selectedTests = ["tests/"]
  } else {
    // Build reverse dependency graph: depKey -> Set<importerKey>
    const reverseDeps = new Map()
    for (const file of allFiles) {
      const fromKey = norm(file)
      const content = fs.readFileSync(file, "utf8")
      IMPORT_RE.lastIndex = 0
      let m
      while ((m = IMPORT_RE.exec(content)) !== null) {
        const spec = m[1] || m[2]
        if (!spec) continue
        const depKey = resolveImport(file, spec, knownFiles)
        if (!depKey) continue
        let set = reverseDeps.get(depKey)
        if (!set) {
          set = new Set()
          reverseDeps.set(depKey, set)
        }
        set.add(fromKey)
      }
    }

    const queue = []
    const visited = new Set()
    for (const rel of changedRel) {
      const key = norm(path.join(DESKTOP_ROOT, rel))
      if (knownFiles.has(key) && !visited.has(key)) {
        visited.add(key)
        queue.push(key)
      }
    }

    const matchedTests = new Set()
    while (queue.length > 0) {
      const cur = queue.shift()
      if (testFileKeys.has(cur)) matchedTests.add(cur)
      const importers = reverseDeps.get(cur)
      if (!importers) continue
      for (const imp of importers) {
        if (!visited.has(imp)) {
          visited.add(imp)
          queue.push(imp)
        }
      }
    }

    selectedTests = Array.from(matchedTests)
      .map((k) => path.relative(DESKTOP_ROOT, knownFiles.get(k)).replace(/\\/g, "/"))
      .sort()
  }

  if (selectedTests.length === 0) {
    console.log(`[test:changed] ${changedRel.length} changed file(s) matched 0 desktop tests.`)
    return
  }

  console.log(
    `[test:changed] ${changedRel.length} changed file(s) -> running ${selectedTests[0] === "tests/" ? "ALL tests" : `${selectedTests.length} test file(s)`}:`,
  )
  for (const t of selectedTests) console.log(`  - ${t}`)
  if (LIST_ONLY) return

  const bunBin = resolveBunBinary()
  const res = spawnSync(bunBin, ["test", ...selectedTests], {
    cwd: DESKTOP_ROOT,
    stdio: "inherit",
  })
  process.exit(res.status ?? 1)
}

main()

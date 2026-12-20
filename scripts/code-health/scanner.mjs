import { execFileSync } from "node:child_process"
import fs from "node:fs"
import path from "node:path"
import { matchImportPattern, matchPathPattern, matchTarget, toPosixPath } from "./config.mjs"
import { computeBaselineUpdate, loadBaseline } from "./baseline.mjs"
import {
  collectJavaSourceRoots,
  extractImports,
  isImportCapableSource,
  lineNumberAt,
  matchesModuleRoot,
  pathPrefixMatches,
  resolveImportCandidates,
} from "./importScan.mjs"

export function interpolate(template, vars) {
  return String(template ?? "").replace(/\{(\w+)\}/g, (match, key) =>
    key in vars ? String(vars[key]) : match,
  )
}

function shouldSkipRelPath(rel, skipDirs) {
  if (!rel) return true
  const parts = rel.split("/")
  const rootSkip = new Set(skipDirs.root)
  const anySkip = new Set(skipDirs.anyDepth)
  if (parts.length > 1 && rootSkip.has(parts[0])) return true
  for (let i = 0; i < parts.length - 1; i++) {
    if (anySkip.has(parts[i])) return true
  }
  return false
}

function walkAll(root, skipDirs, out = [], isRoot = true) {
  if (!fs.existsSync(root)) return out
  const rootSkip = new Set(skipDirs.root)
  const anySkip = new Set(skipDirs.anyDepth)
  const entries = fs.readdirSync(root, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name))
  for (const entry of entries) {
    if (anySkip.has(entry.name)) continue
    if (isRoot && entry.isDirectory() && rootSkip.has(entry.name)) continue
    const full = path.join(root, entry.name)
    if (entry.isDirectory()) {
      walkAll(full, skipDirs, out, false)
    } else if (entry.isFile()) {
      out.push(full)
    }
  }
  return out
}

export function collectCandidateFiles(root, skipDirs) {
  const rels = []
  try {
    const raw = execFileSync("git", ["ls-files", "-z", "-c", "-o", "--exclude-standard"], {
      cwd: root,
      encoding: "utf8",
      maxBuffer: 64 * 1024 * 1024,
      stdio: ["ignore", "pipe", "ignore"],
    })
    const seen = new Set()
    for (const entry of raw.split("\0")) {
      const rel = toPosixPath(entry)
      if (!rel || seen.has(rel) || shouldSkipRelPath(rel, skipDirs)) continue
      seen.add(rel)
      if (fs.existsSync(path.join(root, rel))) rels.push(rel)
    }
    if (rels.length > 0) return rels.sort()
  } catch {
    // Fall back to a deterministic directory walk when git is unavailable.
  }
  const walked = walkAll(root, skipDirs).map((full) => toPosixPath(path.relative(root, full)))
  return walked.filter((rel) => !shouldSkipRelPath(rel, skipDirs)).sort()
}

function countMatches(content, regex) {
  regex.lastIndex = 0
  const matches = content.match(regex)
  return matches ? matches.length : 0
}

function findForbiddenFilenameTagInSegment(segment, patterns) {
  for (const pattern of patterns) {
    const match = pattern.exec(segment)
    if (match) return match[0].replace(/^[-_.]/, "")
  }
  return null
}

function emptyStats(config) {
  const targetCounts = {}
  for (const target of config.scanTargets) targetCounts[target.id] = 0
  const ratchets = {}
  for (const ratchet of config.ratchets) {
    ratchets[ratchet.id] = { total: 0, files: 0, baselineTotal: 0, baselineFiles: 0 }
  }
  return { targetCounts, ratchets, checkedFiles: 0, checkedSizeFiles: 0, filenameHygienePaths: 0 }
}

export function runCodeHealth(config, options = {}) {
  const baselineInfo = loadBaseline(config)
  const baseline = baselineInfo.baseline
  const baselineFiles = baseline.files || {}
  const violations = []
  const ratchetTips = []
  const currentLargeFiles = {}
  const currentRatchets = new Map()
  const ratchetMatchedFiles = new Map()
  for (const ratchet of config.ratchets) {
    currentRatchets.set(ratchet.id, ratchet.kind === "per-file-count" ? {} : 0)
    ratchetMatchedFiles.set(ratchet.id, new Set())
  }
  const stats = emptyStats(config)
  const contentCache = new Map()
  const importsCache = new Map()
  const readFile = (rel) => {
    if (!contentCache.has(rel)) {
      contentCache.set(rel, fs.readFileSync(path.join(config.root, rel), "utf8"))
    }
    return contentCache.get(rel)
  }
  const getImports = (rel) => {
    if (!importsCache.has(rel)) importsCache.set(rel, extractImports(rel, readFile(rel)))
    return importsCache.get(rel)
  }
  const pushViolation = (violation) => {
    violations.push({
      ruleId: violation.ruleId,
      file: violation.file,
      line: violation.line ?? null,
      message: violation.message,
      target: violation.target ?? null,
      hint: violation.hint ?? null,
      severity: "error",
    })
  }
  const pushTip = (ruleId, file, message) => {
    ratchetTips.push({ ruleId, file, message })
  }

  const allRels = collectCandidateFiles(config.root, config.skipDirs)
  const javaSourceRoots = collectJavaSourceRoots(config)
  const needsGlobalBoundaryScan = config.moduleBoundaries.some(
    (module) => module.internalPaths.length > 0 || module.privateByDefault,
  )

  stats.checkedFiles = allRels.length

  for (const rel of allRels) {
    if (config.filenameHygieneTargets.some((pattern) => matchPathPattern(rel, pattern))) {
      stats.filenameHygienePaths++
      for (const segment of rel.split("/")) {
        const token = findForbiddenFilenameTagInSegment(segment, config.filenameHygienePatterns)
        if (token) {
          pushViolation({
            ruleId: "filename-hygiene",
            file: rel,
            message: `Forbidden temporary plan/wave/milestone/priority/test-ID tag \`${token}\` in path segment \`${segment}\`. Use a clear domain-descriptive filename (AGENTS.md Hard Rule 9).`,
            target: token,
            hint: "Use a clear domain-descriptive filename without plan/wave/milestone/priority/test-ID tags.",
          })
          break
        }
      }
    }

    const matchedTargets = config.scanTargets.filter((target) => matchTarget(rel, target))
    if (matchedTargets.length > 0) {
      for (const target of matchedTargets) stats.targetCounts[target.id] = (stats.targetCounts[target.id] || 0) + 1
      const content = readFile(rel)
      const lower = rel.toLowerCase()
      const extension = lower.slice(lower.lastIndexOf(".") + 1)
      let limit = config.limits[extension]
      if (limit === undefined && extension === "tsx") limit = config.limits.ts
      if (limit !== undefined) {
        stats.checkedSizeFiles++
        const lines = content.split(/\r?\n/).length
        if (lines > limit) {
          currentLargeFiles[rel] = lines
          const allowed = baselineFiles[rel]
          if (allowed === undefined) {
            pushViolation({
              ruleId: "file-size-new",
              file: rel,
              message: `New/unlisted file has ${lines} lines (limit ${limit}). Split into smaller focused modules for human & AI agent maintainability.`,
              hint: `Extract logic so the file stays at or below ${limit} lines.`,
            })
          } else if (lines > allowed) {
            pushViolation({
              ruleId: "file-size-ratchet",
              file: rel,
              message: `Grandfathered file grew from ${allowed} -> ${lines} lines (+${lines - allowed}). Ratchet rule forbids growing large files; extract new logic into a separate module.`,
              hint: "Move new logic into a separate focused module instead of growing a grandfathered file.",
            })
          } else if (allowed - lines >= 20) {
            pushTip(
              "file-size-ratchet",
              rel,
              `Shrank from ${allowed} -> ${lines} lines (-${allowed - lines})! Run \`node scripts/check-code-health.mjs --update-baseline\` to lock in the lower ceiling.`,
            )
          }
        } else if (baselineFiles[rel] !== undefined) {
          pushTip(
            "file-size-ratchet",
            rel,
            `Now ${lines} lines (under ${limit} limit)! Run \`--update-baseline\` to graduate it off the legacy list.`,
          )
        }
      }

      for (const pat of config.secretPatterns) {
        const match = pat.regex.exec(content)
        if (match) {
          pushViolation({
            ruleId: pat.id,
            file: rel,
            line: lineNumberAt(content, match.index),
            message: `Potential hardcoded secret detected (${pat.name}). Move credentials to env vars or local config.`,
            hint: "Move credentials to env vars or local config.",
          })
        }
      }
      for (const pat of config.localPathPatterns) {
        const match = pat.regex.exec(content)
        if (match) {
          pushViolation({
            ruleId: pat.id,
            file: rel,
            line: lineNumberAt(content, match.index),
            message: `Hardcoded local developer path detected (${pat.name}). Use relative paths or runtime home directory APIs.`,
            hint: "Use relative paths or runtime home directory APIs.",
          })
        }
      }
    }

    for (const ratchet of config.ratchets) {
      if (!matchTarget(rel, ratchet.targets)) continue
      const content = readFile(rel)
      const count = countMatches(content, ratchet.regex)
      if (ratchet.kind === "per-file-count") {
        const currentMap = currentRatchets.get(ratchet.id)
        const baselineSection = baseline[ratchet.baselineSection] || {}
        const allowed = baselineSection[rel]
        const messages = ratchet.messages || {}
        if (count > 0) {
          currentMap[rel] = count
          ratchetMatchedFiles.get(ratchet.id).add(rel)
          if (allowed === undefined) {
            pushViolation({
              ruleId: ratchet.id,
              file: rel,
              message: interpolate(messages.new || `${ratchet.id} count grew to {count} in {file}.`, {
                file: rel,
                count,
                allowed: "unlisted",
                delta: count,
              }),
              hint: ratchet.hint,
            })
          } else if (count > allowed) {
            pushViolation({
              ruleId: ratchet.id,
              file: rel,
              message: interpolate(messages.grow || `${ratchet.id} grew from {allowed} -> {count}.`, {
                file: rel,
                count,
                allowed,
                delta: count - allowed,
              }),
              hint: ratchet.hint,
            })
          } else if (count < allowed) {
            pushTip(
              ratchet.id,
              rel,
              interpolate(messages.shrink || `${ratchet.id} reduced from {allowed} -> {count}.`, {
                file: rel,
                count,
                allowed,
                delta: allowed - count,
              }),
            )
          }
        } else if (allowed !== undefined) {
          pushTip(
            ratchet.id,
            rel,
            interpolate(messages.eliminated || `${ratchet.id} eliminated in {file}.`, { file: rel }),
          )
        }
      } else {
        currentRatchets.set(ratchet.id, currentRatchets.get(ratchet.id) + count)
        if (count > 0) ratchetMatchedFiles.get(ratchet.id).add(rel)
      }
    }

    for (const rule of config.contentRules) {
      if (!matchTarget(rel, rule.targets)) continue
      const content = readFile(rel)
      const match = rule.regex.exec(content)
      if (match) {
        pushViolation({
          ruleId: rule.id,
          file: rel,
          line: lineNumberAt(content, match.index),
          message: rule.message,
          hint: rule.hint,
        })
      }
    }

    const matchedLayerRules = config.layerRules.filter((rule) =>
      rule.fromPatterns.some((matcher) => matcher.test(rel)),
    )
    const boundaryRelevant =
      config.moduleBoundaries.length > 0 &&
      (needsGlobalBoundaryScan
        ? isImportCapableSource(rel)
        : config.moduleBoundaries.some((module) => matchesModuleRoot(rel, module)))
    if (matchedLayerRules.length > 0 || boundaryRelevant) {
      const imports = getImports(rel)
      for (const rule of matchedLayerRules) {
        for (const imported of imports) {
          const matchedPattern = rule.forbidImports.find((pattern) =>
            matchImportPattern(imported.spec, pattern),
          )
          if (!matchedPattern) continue
          pushViolation({
            ruleId: rule.id,
            file: rel,
            line: imported.line,
            target: imported.spec,
            message: interpolate(rule.message, {
              file: rel,
              target: imported.spec,
              pattern: matchedPattern.raw,
            }),
            hint: rule.hint,
          })
        }
      }
      for (const module of config.moduleBoundaries) {
        const inside = module.roots.some((root) => pathPrefixMatches(rel, root))
        if (inside) {
          if (!matchesModuleRoot(rel, module)) continue
          for (const imported of imports) {
            let matchedPattern = module.forbidImports.find((pattern) =>
              matchImportPattern(imported.spec, pattern),
            )
            let resolvedHit = null
            if (!matchedPattern) {
              const candidates = resolveImportCandidates(rel, imported.spec, config, javaSourceRoots)
              for (const candidate of candidates) {
                const pattern = module.forbidImports.find((item) =>
                  matchImportPattern(candidate, item),
                )
                if (pattern) {
                  matchedPattern = pattern
                  resolvedHit = candidate
                  break
                }
              }
            }
            if (!matchedPattern) continue
            pushViolation({
              ruleId: `module-boundary/${module.id}/forbidden-import`,
              file: rel,
              line: imported.line,
              target: imported.spec,
              message:
                `Forbidden import "${imported.spec}" in module "${module.id}" (matched ${matchedPattern.raw}${resolvedHit ? ` via ${resolvedHit}` : ""}). ` +
                `${module.description ? `${module.description} ` : ""}Fix: ${module.hint}`,
              hint: module.hint,
            })
          }
        } else if (module.internalPaths.length > 0 || module.privateByDefault) {
          for (const imported of imports) {
            const candidates = resolveImportCandidates(rel, imported.spec, config, javaSourceRoots)
            for (const candidate of candidates) {
              const internalHit = module.internalPaths.find((prefix) =>
                pathPrefixMatches(candidate, prefix),
              )
              const publicHit = module.publicPaths.find((prefix) =>
                pathPrefixMatches(candidate, prefix),
              )
              if (internalHit && !publicHit) {
                pushViolation({
                  ruleId: `module-boundary/${module.id}/internal-path`,
                  file: rel,
                  line: imported.line,
                  target: imported.spec,
                  message:
                    `Cross-module import "${imported.spec}" resolves to protected internal path "${internalHit}" of module "${module.id}". ` +
                    `Import the module's public contract instead. Fix: ${module.hint}`,
                  hint: module.hint,
                })
                break
              }
              if (
                module.privateByDefault &&
                !publicHit &&
                module.roots.some((root) => pathPrefixMatches(candidate, root))
              ) {
                pushViolation({
                  ruleId: `module-boundary/${module.id}/private-module-import`,
                  file: rel,
                  line: imported.line,
                  target: imported.spec,
                  message:
                    `Cross-module import "${imported.spec}" reaches into private module "${module.id}". ` +
                    `Import one of its declared public paths. Fix: ${module.hint}`,
                  hint: module.hint,
                })
                break
              }
            }
          }
        }
      }
    }
  }

  for (const ratchet of config.ratchets) {
    const messages = ratchet.messages || {}
    const current = currentRatchets.get(ratchet.id)
    if (ratchet.kind === "per-file-count") {
      const section = baseline[ratchet.baselineSection] || {}
      const entry = stats.ratchets[ratchet.id]
      entry.total = Object.values(current).reduce((sum, value) => sum + value, 0)
      entry.files = ratchetMatchedFiles.get(ratchet.id).size
      entry.baselineTotal = Object.values(section).reduce((sum, value) => sum + value, 0)
      entry.baselineFiles = Object.keys(section).length
    } else {
      const baselineValue = baseline[ratchet.baselineKey]
      const entry = stats.ratchets[ratchet.id]
      entry.total = current
      entry.files = ratchetMatchedFiles.get(ratchet.id).size
      entry.baselineTotal = typeof baselineValue === "number" ? baselineValue : null
      entry.baselineFiles = typeof baselineValue === "number" ? 1 : 0
      const reportFile =
        ratchet.reportFile || ratchet.targets.includePrefixes[0] || ratchet.id
      if (typeof baselineValue !== "number") {
        pushViolation({
          ruleId: ratchet.id,
          file: baselineInfo.relPath || config.baselinePath || "code-health-baseline.json",
          message: `Missing numeric \`${ratchet.baselineKey}\` baseline (current count: ${current}).`,
          hint: ratchet.hint,
        })
      } else if (current > baselineValue) {
        pushViolation({
          ruleId: ratchet.id,
          file: reportFile,
          message: interpolate(
            messages.grow || `${ratchet.id} grew from {allowed} -> {count} (+{delta}).`,
            { count: current, allowed: baselineValue, delta: current - baselineValue },
          ),
          hint: ratchet.hint,
        })
      } else if (baselineValue - current >= ratchet.tipThreshold) {
        pushTip(
          ratchet.id,
          reportFile,
          interpolate(
            messages.shrink || `${ratchet.id} shrank from {allowed} -> {count} (-{delta})!`,
            { count: current, allowed: baselineValue, delta: baselineValue - current },
          ),
        )
      }
    }
  }

  const deduped = dedupeViolations(violations)
  deduped.sort(
    (a, b) =>
      a.file.localeCompare(b.file) ||
      (a.line ?? -1) - (b.line ?? -1) ||
      a.ruleId.localeCompare(b.ruleId) ||
      (a.target || "").localeCompare(b.target || "") ||
      a.message.localeCompare(b.message),
  )
  ratchetTips.sort((a, b) => a.file.localeCompare(b.file) || a.message.localeCompare(b.message))

  let update = null
  if (options.updateBaseline) {
    update = computeBaselineUpdate(config, baselineInfo, {
      allowRaise: options.allowRaise === true,
      currentLargeFiles,
      currentRatchets,
      stats,
    })
  }

  return {
    violations: deduped,
    ratchetTips,
    summary: {
      checkedFiles: stats.checkedFiles,
      checkedSizeFiles: stats.checkedSizeFiles,
      checkedTargets: stats.targetCounts,
      filenameHygienePaths: stats.filenameHygienePaths,
      ratchets: stats.ratchets,
      limits: { ...config.limits },
      baseline: {
        path: baselineInfo.relPath,
        exists: baselineInfo.exists,
        filesCount: Object.keys(baselineFiles).length,
      },
    },
    baselineInfo,
    update,
  }
}

function dedupeViolations(violations) {
  const seen = new Set()
  const output = []
  for (const violation of violations) {
    const key = [
      violation.ruleId,
      violation.file,
      violation.line ?? "",
      violation.target ?? "",
      violation.message,
    ].join("|")
    if (seen.has(key)) continue
    seen.add(key)
    output.push(violation)
  }
  return output
}

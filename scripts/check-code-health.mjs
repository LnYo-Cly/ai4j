#!/usr/bin/env node
/**
 * AI4J SDK Anti-Corruption & Agent-Friendly Code Health Guard
 *
 * Enforces configurable code-health rules from `code-health.config.json`
 * (auto-probed at the repository root) or an explicit `--config <path>`:
 * 1. File-size ceilings and ratchet baseline for grandfathered large files
 * 2. Legacy direct `.getStore()` and Desktop `text-[12px]` density ratchets
 * 3. Frontend layering boundaries and cross-module import boundaries
 *    (TS/JS import/require and Java import static scanning)
 * 4. Hygiene rules (secrets, hardcoded local paths, console.log spam)
 * 5. Domain-only filename hygiene
 *
 * Zero external npm dependencies (Node built-ins only). Paths are normalized to `/`.
 * When no config file exists, the built-in ai4j-sdk defaults preserve the original
 * guard behavior 100%.
 *
 * Usage:
 *   node scripts/check-code-health.mjs                    # Verify (CI / pre-commit gate)
 *   node scripts/check-code-health.mjs --config <path>    # Verify with an explicit config
 *   node scripts/check-code-health.mjs --json             # Deterministic JSON diagnostics
 *   node scripts/check-code-health.mjs --update-baseline  # Ratchet baseline downward after refactors
 */

import path from "node:path"
import { fileURLToPath } from "node:url"
import { compileRegExp, loadConfig, matchPathPattern } from "./code-health/config.mjs"
import { DEFAULT_CONFIG } from "./code-health/defaultConfig.mjs"
import { runCodeHealth } from "./code-health/scanner.mjs"
import { ConfigError } from "./code-health/config.mjs"
import {
  buildJsonError,
  buildJsonReport,
  printBaselineUpdate,
  printPass,
  printSummary,
  printTips,
  printViolations,
} from "./code-health/report.mjs"

const __filename = fileURLToPath(import.meta.url)
const __dirname = path.dirname(__filename)
const REPO_ROOT = path.resolve(__dirname, "..")
const IS_GITHUB_ACTIONS = process.env.GITHUB_ACTIONS === "true"

const DEFAULT_TAG_PATTERNS = DEFAULT_CONFIG.filenameHygienePatterns.map((pattern) =>
  compileRegExp(pattern, "default filenameHygienePatterns"),
)

export function isFilenameHygieneTarget(rel) {
  return DEFAULT_CONFIG.filenameHygieneTargets.some((pattern) => matchPathPattern(rel, pattern))
}

export function findForbiddenFilenameTag(rel) {
  for (const segment of String(rel).split("/")) {
    for (const pattern of DEFAULT_TAG_PATTERNS) {
      const match = pattern.exec(segment)
      if (match) {
        return { segment, token: match[0].replace(/^[-_.]/, "") }
      }
    }
  }
  return null
}

function parseArgs(argv) {
  const options = {
    configArg: null,
    json: false,
    updateBaseline: false,
    allowRaise: false,
  }
  for (let index = 0; index < argv.length; index++) {
    const arg = argv[index]
    if (arg === "--config") {
      const value = argv[++index]
      if (!value) throw new ConfigError("--config requires a path")
      options.configArg = value
    } else if (arg.startsWith("--config=")) {
      const value = arg.slice("--config=".length)
      if (!value) throw new ConfigError("--config requires a path")
      options.configArg = value
    } else if (arg === "--json") {
      options.json = true
    } else if (arg === "--update-baseline") {
      options.updateBaseline = true
    } else if (arg === "--allow-raise") {
      options.allowRaise = true
    }
  }
  return options
}

function main() {
  let options
  try {
    options = parseArgs(process.argv.slice(2))
    const config = loadConfig({
      configArg: options.configArg,
      cwd: process.cwd(),
      repoRoot: REPO_ROOT,
    })
    const result = runCodeHealth(config, {
      updateBaseline: options.updateBaseline,
      allowRaise: options.allowRaise,
    })

    if (options.updateBaseline) {
      if (!result.update.ok) {
        if (options.json) {
          console.log(JSON.stringify(buildJsonError(result.update.error), null, 2))
        } else {
          console.error(result.update.error)
        }
        process.exit(1)
      }
      if (options.json) {
        console.log(
          JSON.stringify(
            {
              ...buildJsonReport(config, result),
              update: { ok: true, path: result.update.path },
            },
            null,
            2,
          ),
        )
      } else {
        printBaselineUpdate(config, result)
      }
      process.exit(0)
    }

    if (options.json) {
      console.log(JSON.stringify(buildJsonReport(config, result), null, 2))
      process.exit(result.violations.length > 0 ? 1 : 0)
    }

    printSummary(config, result)
    printTips(result, IS_GITHUB_ACTIONS)
    if (result.violations.length > 0) {
      printViolations(result, IS_GITHUB_ACTIONS)
      process.exit(1)
    }
    printPass(config, result)
  } catch (error) {
    const message = error instanceof ConfigError ? error.message : String(error && error.stack ? error.stack : error)
    if (options?.json) {
      console.log(JSON.stringify(buildJsonError(message), null, 2))
    } else {
      console.error(`[code-health] ERROR: ${message}`)
    }
    process.exit(1)
  }
}

const isDirectExecution =
  process.argv[1] && path.resolve(process.argv[1]) === path.resolve(__filename)

if (isDirectExecution) {
  main()
}

import fs from "node:fs"
import path from "node:path"
import { DEFAULT_CONFIG } from "./defaultConfig.mjs"

export class ConfigError extends Error {
  constructor(message) {
    super(message)
    this.name = "ConfigError"
  }
}

export function toPosixPath(value) {
  return String(value ?? "").replace(/\\/g, "/")
}

export function relativePosix(root, fullPath) {
  return toPosixPath(path.relative(root, fullPath))
}

function asArray(value, label) {
  if (value === undefined || value === null) return []
  if (!Array.isArray(value)) throw new ConfigError(`${label} must be an array`)
  return value
}

function normalizeExtension(ext) {
  const trimmed = String(ext).trim().toLowerCase()
  if (!trimmed) throw new ConfigError("Extension entries must be non-empty")
  return trimmed.startsWith(".") ? trimmed : `.${trimmed}`
}

function normalizeTargets(raw, context) {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    throw new ConfigError(`${context} must be an object`)
  }
  return {
    extensions: asArray(raw.extensions, `${context}.extensions`).map(normalizeExtension),
    includePrefixes: asArray(raw.includePrefixes, `${context}.includePrefixes`).map((p) => toPosixPath(p)),
    includePathSegments: asArray(raw.includePathSegments, `${context}.includePathSegments`).map((p) => toPosixPath(p)),
    excludeSuffixes: asArray(raw.excludeSuffixes, `${context}.excludeSuffixes`).map((s) => s.toLowerCase()),
  }
}

export function matchTarget(rel, target) {
  if (!target) return false
  if (target.extensions?.length && !target.extensions.some((ext) => rel.toLowerCase().endsWith(ext))) {
    return false
  }
  if (target.excludeSuffixes?.length && target.excludeSuffixes.some((suffix) => rel.toLowerCase().endsWith(suffix))) {
    return false
  }
  if (
    target.includePrefixes?.length &&
    !target.includePrefixes.some((prefix) => prefix === "" || rel.startsWith(prefix))
  ) {
    return false
  }
  if (
    target.includePathSegments?.length &&
    !target.includePathSegments.some((segment) => `/${rel}`.includes(segment))
  ) {
    return false
  }
  return true
}

export function compilePathMatcher(pattern) {
  const raw = toPosixPath(pattern)
  if (raw.length > 2 && raw.startsWith("/") && raw.endsWith("/")) {
    return new RegExp(raw.slice(1, -1))
  }
  const escaped = raw.replace(/[.+?^${}()|[\]\\]/g, "\\$&").replace(/\*/g, "[^/]*")
  const suffix = raw.endsWith("/") ? ".*" : "$"
  return new RegExp(`^${escaped}${suffix}`)
}

export function matchPathPattern(rel, pattern) {
  return compilePathMatcher(pattern).test(rel)
}

export function compileRegExp(entry, context, options = {}) {
  let source
  let flags = ""
  if (entry instanceof RegExp) {
    source = entry.source
    flags = entry.flags
  } else if (typeof entry === "string") {
    source = entry
  } else if (entry && typeof entry === "object") {
    source = entry.pattern ?? entry.regex ?? entry.source
    flags = entry.flags ?? ""
  }
  if (typeof source !== "string" || source.length === 0) {
    throw new ConfigError(`${context} is missing a regex pattern`)
  }
  let finalFlags = flags.replace(/[gy]/g, "")
  if (options.global) finalFlags += "g"
  try {
    return new RegExp(source, finalFlags)
  } catch (error) {
    throw new ConfigError(`${context} has invalid regex: ${error.message}`)
  }
}

export function compileImportPattern(entry, context) {
  if (entry instanceof RegExp) return { raw: entry.toString(), regex: entry }
  if (typeof entry !== "string" || entry.length === 0) {
    throw new ConfigError(`${context} must be a non-empty string`)
  }
  if (entry.length > 2 && entry.startsWith("/")) {
    const lastSlash = entry.lastIndexOf("/")
    if (lastSlash > 0) {
      const source = entry.slice(1, lastSlash)
      const flags = entry.slice(lastSlash + 1)
      try {
        return { raw: entry, regex: new RegExp(source, flags.replace(/[gy]/g, "")) }
      } catch (error) {
        throw new ConfigError(`${context} has invalid regex: ${error.message}`)
      }
    }
  }
  return { raw: entry, prefix: entry }
}

export function matchImportPattern(candidate, compiled) {
  if (typeof candidate !== "string") return false
  if (compiled.regex) return compiled.regex.test(candidate)
  return candidate.startsWith(compiled.prefix)
}

function slugify(value) {
  return String(value)
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-+|-+$/g, "") || "pattern"
}

function normalizeRegexEntries(entries, label, buildDefaultId) {
  return asArray(entries, label).map((entry, index) => {
    if (typeof entry === "string") {
      return {
        id: buildDefaultId(entry, index),
        name: `pattern-${index + 1}`,
        regex: compileRegExp(entry, `${label}[${index}]`),
      }
    }
    if (!entry || typeof entry !== "object") {
      throw new ConfigError(`${label}[${index}] must be a string or object`)
    }
    const name = entry.name || entry.id || `pattern-${index + 1}`
    const id = entry.id || slugify(name)
    return {
      id,
      name,
      regex: compileRegExp(entry, `${label}[${index}]`),
    }
  })
}

function normalizeLimits(raw) {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    throw new ConfigError("limits must be an object mapping suffix to max lines")
  }
  const limits = {}
  for (const [key, value] of Object.entries(raw)) {
    if (typeof value !== "number" || !Number.isFinite(value) || value <= 0) {
      throw new ConfigError(`limits.${key} must be a positive number`)
    }
    limits[key.replace(/^\./, "").toLowerCase()] = value
  }
  return limits
}

function normalizeSkipDirs(raw) {
  if (raw === undefined || raw === null) return { root: [], anyDepth: [] }
  if (Array.isArray(raw)) {
    return { root: [], anyDepth: raw.map(String) }
  }
  if (typeof raw !== "object") throw new ConfigError("skipDirs must be an array or object")
  return {
    root: asArray(raw.root ?? raw.rootOnly, "skipDirs.root").map(String),
    anyDepth: asArray(raw.anyDepth ?? raw.any ?? raw.all, "skipDirs.anyDepth").map(String),
  }
}

function normalizeImportAliases(raw) {
  if (raw === undefined || raw === null) return []
  if (Array.isArray(raw)) {
    return raw.map((entry, index) => {
      if (!entry || typeof entry !== "object" || !entry.prefix || !entry.target) {
        throw new ConfigError(`importAliases[${index}] must have prefix and target`)
      }
      return { prefix: toPosixPath(entry.prefix), target: toPosixPath(entry.target) }
    })
  }
  if (typeof raw === "object") {
    return Object.entries(raw).map(([prefix, target]) => ({
      prefix: toPosixPath(prefix),
      target: toPosixPath(String(target)),
    }))
  }
  throw new ConfigError("importAliases must be an object or array")
}

function normalizeFilenameHygienePatterns(raw) {
  return asArray(raw ?? DEFAULT_CONFIG.filenameHygienePatterns, "filenameHygienePatterns").map((entry, index) =>
    compileRegExp(entry, `filenameHygienePatterns[${index}]`),
  )
}

function normalizeLayerRules(raw) {
  return asArray(raw, "layerRules").map((rule, index) => {
    if (!rule || typeof rule !== "object") throw new ConfigError(`layerRules[${index}] must be an object`)
    const id = rule.id || `layer-rule-${index + 1}`
    const from = asArray(rule.from, `layerRules[${index}].from`)
    if (from.length === 0) throw new ConfigError(`layerRules[${index}].from must not be empty`)
    const forbidImports = asArray(rule.forbidImports, `layerRules[${index}].forbidImports`)
    if (forbidImports.length === 0) {
      throw new ConfigError(`layerRules[${index}].forbidImports must not be empty`)
    }
    return {
      id,
      description: rule.description || "",
      fromPatterns: from.map((item) => compilePathMatcher(item)),
      fromRaw: from.map((item) => toPosixPath(item)),
      forbidImports: forbidImports.map((item, i) =>
        compileImportPattern(item, `layerRules[${index}].forbidImports[${i}]`),
      ),
      message:
        rule.message ||
        "Layering violation: `{file}` must not import forbidden target `{target}`.",
      hint: rule.hint || "Invert the dependency or move shared code into an allowed module.",
    }
  })
}

function normalizeModuleBoundaries(raw) {
  return asArray(raw, "moduleBoundaries").map((module, index) => {
    if (!module || typeof module !== "object") {
      throw new ConfigError(`moduleBoundaries[${index}] must be an object`)
    }
    const id = module.id || `module-${index + 1}`
    const rootsRaw = module.roots ?? (module.root ? [module.root] : [])
    const roots = asArray(rootsRaw, `moduleBoundaries[${index}].roots`).map((p) => toPosixPath(p))
    if (roots.length === 0) throw new ConfigError(`moduleBoundaries[${index}].roots must not be empty`)
    const extensions = module.extensions
      ? asArray(module.extensions, `moduleBoundaries[${index}].extensions`).map(normalizeExtension)
      : [".java", ".ts", ".tsx", ".js", ".jsx", ".mjs", ".cjs"]
    const publicPaths = asArray(module.publicPaths, `moduleBoundaries[${index}].publicPaths`).map(toPosixPath)
    const internalPaths = asArray(module.internalPaths, `moduleBoundaries[${index}].internalPaths`).map(toPosixPath)
    const forbidImports = asArray(module.forbidImports, `moduleBoundaries[${index}].forbidImports`).map((item, i) =>
      compileImportPattern(item, `moduleBoundaries[${index}].forbidImports[${i}]`),
    )
    return {
      id,
      description: module.description || "",
      roots,
      extensions,
      publicPaths,
      internalPaths,
      forbidImports,
      privateByDefault: module.privateByDefault === true,
      hint: module.hint || "Import only the module's public contract; do not reach into internal paths.",
    }
  })
}

function normalizeRatchets(raw) {
  return asArray(raw, "ratchets").map((ratchet, index) => {
    if (!ratchet || typeof ratchet !== "object") {
      throw new ConfigError(`ratchets[${index}] must be an object`)
    }
    const id = ratchet.id || `ratchet-${index + 1}`
    const kind = ratchet.kind || "per-file-count"
    if (kind !== "per-file-count" && kind !== "total-count") {
      throw new ConfigError(`ratchets[${index}].kind must be "per-file-count" or "total-count"`)
    }
    if (kind === "per-file-count" && !ratchet.baselineSection) {
      throw new ConfigError(`ratchets[${index}].baselineSection is required for per-file-count`)
    }
    if (kind === "total-count" && !ratchet.baselineKey) {
      throw new ConfigError(`ratchets[${index}].baselineKey is required for total-count`)
    }
    return {
      id,
      kind,
      baselineSection: ratchet.baselineSection,
      baselineKey: ratchet.baselineKey,
      reportFile: ratchet.reportFile || null,
      tipThreshold: typeof ratchet.tipThreshold === "number" ? ratchet.tipThreshold : 10,
      regex: compileRegExp(ratchet, `ratchets[${index}]`, { global: true }),
      targets: normalizeTargets(ratchet.targets ?? {}, `ratchets[${index}].targets`),
      messages: ratchet.messages || {},
      hint: ratchet.hint || "Reduce the count and run --update-baseline to lock in the lower ceiling.",
    }
  })
}

function normalizeContentRules(raw) {
  return asArray(raw, "contentRules").map((rule, index) => {
    if (!rule || typeof rule !== "object") throw new ConfigError(`contentRules[${index}] must be an object`)
    const id = rule.id || `content-rule-${index + 1}`
    return {
      id,
      description: rule.description || "",
      targets: normalizeTargets(rule.targets ?? {}, `contentRules[${index}].targets`),
      regex: compileRegExp(rule, `contentRules[${index}]`),
      message: rule.message || `Forbidden pattern matched for rule \`${id}\`.`,
      hint: rule.hint || "Remove or relocate the forbidden code pattern.",
    }
  })
}

export function normalizeConfig(raw, options = {}) {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    throw new ConfigError("Config root must be a JSON object")
  }
  const configDir = options.configDir
  const root = path.resolve(configDir, raw.root || ".")
  const baselinePath =
    raw.baselinePath === null
      ? null
      : path.resolve(root, raw.baselinePath ?? "scripts/code-health-baseline.json")
  const limits = normalizeLimits(raw.limits ?? {})
  let scanTargets = asArray(raw.scanTargets, "scanTargets").map((target, index) => {
    if (!target || typeof target !== "object") throw new ConfigError(`scanTargets[${index}] must be an object`)
    return {
      id: target.id || `target-${index + 1}`,
      ...normalizeTargets(target, `scanTargets[${index}]`),
    }
  })
  if (scanTargets.length === 0 && Object.keys(limits).length > 0) {
    scanTargets = Object.keys(limits).map((ext) => ({
      id: `${ext}-target`,
      extensions: [`.${ext}`],
      includePrefixes: [],
      includePathSegments: [],
      excludeSuffixes: [],
    }))
  }
  const secretPatterns = normalizeRegexEntries(
    raw.secretPatterns ?? DEFAULT_CONFIG.secretPatterns,
    "secretPatterns",
    (pattern, index) => `secret-pattern-${index + 1}`,
  ).map((entry) => ({ ...entry, id: entry.id.startsWith("secret-") ? entry.id : `secret-${entry.id}` }))
  const localPathPatterns = normalizeRegexEntries(
    raw.localPathPatterns ?? DEFAULT_CONFIG.localPathPatterns,
    "localPathPatterns",
    (pattern, index) => `local-pattern-${index + 1}`,
  ).map((entry) => ({ ...entry, id: entry.id.startsWith("local-path-") ? entry.id : `local-path-${entry.id}` }))

  return {
    version: raw.version ?? 1,
    root,
    configDir,
    source: options.source || "config-file",
    configFile: options.configFile || null,
    baselinePath,
    limits,
    scanTargets,
    skipDirs: normalizeSkipDirs(raw.skipDirs),
    filenameHygieneTargets: asArray(raw.filenameHygieneTargets, "filenameHygieneTargets").map(toPosixPath),
    filenameHygienePatterns: normalizeFilenameHygienePatterns(raw.filenameHygienePatterns),
    layerRules: normalizeLayerRules(raw.layerRules),
    moduleBoundaries: normalizeModuleBoundaries(raw.moduleBoundaries),
    ratchets: normalizeRatchets(raw.ratchets),
    contentRules: normalizeContentRules(raw.contentRules),
    secretPatterns,
    localPathPatterns,
    importAliases: normalizeImportAliases(raw.importAliases),
    javaSourceRoots: asArray(raw.javaSourceRoots, "javaSourceRoots").map(toPosixPath),
  }
}

export function loadConfig(options = {}) {
  const cwd = options.cwd || process.cwd()
  const repoRoot = options.repoRoot || cwd
  let configFile = null
  if (options.configArg) {
    configFile = path.resolve(cwd, options.configArg)
    if (!fs.existsSync(configFile)) {
      throw new ConfigError(`Config file not found: ${options.configArg}`)
    }
  } else {
    const candidate = path.join(repoRoot, "code-health.config.json")
    if (fs.existsSync(candidate)) configFile = candidate
  }
  if (!configFile) {
    return normalizeConfig(DEFAULT_CONFIG, {
      configDir: repoRoot,
      source: "builtin-default",
      configFile: null,
    })
  }
  let raw
  try {
    raw = JSON.parse(fs.readFileSync(configFile, "utf8"))
  } catch (error) {
    throw new ConfigError(`Failed to parse config ${relativePosix(cwd, configFile)}: ${error.message}`)
  }
  const config = normalizeConfig(raw, {
    configDir: path.dirname(configFile),
    source: "config-file",
    configFile,
  })
  if (!fs.existsSync(config.root)) {
    throw new ConfigError(`Configured root directory does not exist: ${config.root}`)
  }
  return config
}

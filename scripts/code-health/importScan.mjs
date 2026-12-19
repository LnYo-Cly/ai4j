import path from "node:path"
import { toPosixPath } from "./config.mjs"

const JS_EXTENSIONS = [".ts", ".tsx", ".js", ".jsx", ".mjs", ".cjs"]

const JS_IMPORT_PATTERNS = [
  {
    kind: "import",
    regex: /\bimport\s+(?:type\s+)?(?:[^"';]*?\s+from\s+)?["']([^"']+)["']/g,
  },
  {
    kind: "export-from",
    regex: /\bexport\s+(?:type\s+)?(?:\*|\{[^}]*\})\s+from\s+["']([^"']+)["']/g,
  },
  {
    kind: "require",
    regex: /\brequire\s*\(\s*["']([^"']+)["']\s*\)/g,
  },
  {
    kind: "dynamic-import",
    regex: /\bimport\s*\(\s*["']([^"']+)["']\s*\)/g,
  },
]

export function lineNumberAt(content, index) {
  if (index <= 0) return 1
  let line = 1
  for (let i = 0; i < index && i < content.length; i++) {
    if (content.charCodeAt(i) === 10) line++
  }
  return line
}

export function isJsSource(rel) {
  const lower = rel.toLowerCase()
  return JS_EXTENSIONS.some((ext) => lower.endsWith(ext))
}

export function isJavaSource(rel) {
  return rel.toLowerCase().endsWith(".java")
}

export function isImportCapableSource(rel) {
  return isJsSource(rel) || isJavaSource(rel)
}

export function extractImports(rel, content) {
  const imports = []
  const seen = new Set()
  const push = (kind, spec, index) => {
    const line = lineNumberAt(content, index)
    const key = `${line}:${spec}`
    if (seen.has(key)) return
    seen.add(key)
    imports.push({ kind, spec, line })
  }

  if (isJsSource(rel)) {
    for (const pattern of JS_IMPORT_PATTERNS) {
      pattern.regex.lastIndex = 0
      let match
      while ((match = pattern.regex.exec(content)) !== null) {
        push(pattern.kind, match[1], match.index)
      }
    }
  } else if (isJavaSource(rel)) {
    const javaImport = /^[ \t]*import\s+(?:static\s+)?([\w.*]+)\s*;/gm
    let match
    while ((match = javaImport.exec(content)) !== null) {
      push("java-import", match[1], match.index)
    }
  }

  imports.sort((a, b) => a.line - b.line || a.spec.localeCompare(b.spec))
  return imports
}

function stripImportQuery(spec) {
  const queryIndex = spec.search(/[?#]/)
  return queryIndex === -1 ? spec : spec.slice(0, queryIndex)
}

export function collectJavaSourceRoots(config) {
  const roots = new Set(config.javaSourceRoots || [])
  for (const module of config.moduleBoundaries || []) {
    for (const root of module.roots || []) {
      const normalized = toPosixPath(root)
      if (/(^|\/)java\/$/.test(normalized) || normalized.includes("/src/main/java") || normalized.includes("/src/test/java")) {
        roots.add(normalized)
      }
    }
  }
  return [...roots]
}

export function resolveImportCandidates(rel, spec, config, javaSourceRoots = collectJavaSourceRoots(config)) {
  const candidates = []
  if (isJavaSource(rel)) {
    const normalized = spec.endsWith(".*") ? `${spec.slice(0, -2).replace(/\./g, "/")}/` : `${spec.replace(/\./g, "/")}.java`
    for (const root of javaSourceRoots) {
      candidates.push(toPosixPath(path.posix.normalize(`${root}${normalized}`)))
    }
    return candidates
  }

  const cleanSpec = stripImportQuery(spec)
  if (cleanSpec.startsWith(".")) {
    const joined = path.posix.join(path.posix.dirname(rel), cleanSpec)
    const normalized = path.posix.normalize(joined)
    candidates.push(normalized.startsWith("./") ? normalized.slice(2) : normalized)
    return candidates
  }
  for (const alias of config.importAliases || []) {
    if (cleanSpec.startsWith(alias.prefix)) {
      const remainder = cleanSpec.slice(alias.prefix.length)
      candidates.push(path.posix.normalize(`${alias.target}${remainder}`))
    }
  }
  return candidates
}

export function pathPrefixMatches(rel, prefix) {
  const normalized = toPosixPath(prefix)
  if (!normalized) return false
  if (normalized.endsWith("/")) return rel.startsWith(normalized)
  return rel === normalized || rel.startsWith(`${normalized}/`) || rel.startsWith(`${normalized}.`)
}

export function matchesModuleRoot(rel, module) {
  if (!module.extensions.some((ext) => rel.toLowerCase().endsWith(ext))) return false
  return module.roots.some((root) => pathPrefixMatches(rel, root))
}

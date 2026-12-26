import { spawn } from "node:child_process"
import { existsSync, readdirSync, readFileSync } from "node:fs"
import http from "node:http"
import { homedir } from "node:os"
import { dirname, join, resolve } from "node:path"
import { fileURLToPath } from "node:url"
import tailwindcss from "@tailwindcss/vite"
import react from "@vitejs/plugin-react"
import { build as esbuildBundle } from "esbuild"
import { defineConfig, type Plugin } from "vite"

interface DaemonDiscovery {
  url: string
  token?: string
  workspace?: string
}

const HERE = dirname(fileURLToPath(import.meta.url))
const DEFAULT_WORKSPACE = resolve(HERE, "..")

function readLocalDaemonInfo(): DaemonDiscovery | null {
  try {
    const file = join(homedir(), ".ai4j", "daemon.json")
    if (!existsSync(file)) return null
    const parsed = JSON.parse(readFileSync(file, "utf8")) as DaemonDiscovery
    if (!parsed.url) return null
    return { ...parsed, url: parsed.url.replace(/\/+$/, "") }
  } catch {
    return null
  }
}

function findJavaExecutable(): string {
  const exe = process.platform === "win32" ? "java.exe" : "java"
  const javaHome = process.env.JAVA_HOME
  if (javaHome) {
    const candidate = join(javaHome, "bin", exe)
    if (existsSync(candidate)) return candidate
  }
  return exe
}

function findFatJarInDir(dir: string): string | null {
  if (!existsSync(dir)) return null
  try {
    const entries = readdirSync(dir)
    const preferred = entries.find(
      (f) => f.startsWith("ai4j-cli-") && f.endsWith("-jar-with-dependencies.jar"),
    )
    if (preferred) return join(dir, preferred)
    const fallback = entries.find((f) => f === "ai4j-cli.jar")
    if (fallback) return join(dir, fallback)
  } catch {
    return null
  }
  return null
}

function locateAi4jCliJar(): string | null {
  const envJar = process.env.AI4J_CLI_JAR?.trim()
  if (envJar && existsSync(envJar)) return resolve(envJar)

  const candidates = [
    resolve(HERE, "..", "ai4j-cli", "target"),
    resolve(process.cwd(), "ai4j-cli", "target"),
    resolve(HERE, "lib"),
    join(homedir(), ".ai4j", "lib"),
  ]
  for (const dir of candidates) {
    const found = findFatJarInDir(dir)
    if (found) return found
  }
  return null
}

function probeDaemon(info: DaemonDiscovery): Promise<boolean> {
  return new Promise((done) => {
    try {
      const targetUrl = new URL("/config", info.url)
      const headers: Record<string, string> = {}
      if (info.token) headers.authorization = `Bearer ${info.token}`
      const req = http.request(
        {
          hostname: targetUrl.hostname,
          port: Number(targetUrl.port) || 80,
          path: targetUrl.pathname,
          method: "GET",
          headers,
          timeout: 1200,
        },
        (res) => {
          res.resume()
          done(res.statusCode === 200)
        },
      )
      req.on("error", () => done(false))
      req.on("timeout", () => {
        req.destroy()
        done(false)
      })
      req.end()
    } catch {
      done(false)
    }
  })
}

let cachedDaemon: DaemonDiscovery | null = null
let pendingEnsure: Promise<DaemonDiscovery | null> | null = null

async function spawnSharedDaemon(): Promise<DaemonDiscovery | null> {
  const jarPath = locateAi4jCliJar()
  if (!jarPath) {
    console.warn(
      "[ai4j-desktop] Could not locate ai4j-cli fat JAR for auto-start. Run `mvn -pl ai4j-cli -DskipTests package` first.",
    )
    return null
  }
  const javaExe = findJavaExecutable()
  const workspace = process.env.AI4J_WORKSPACE?.trim() || DEFAULT_WORKSPACE
  const args = [
    "-Dfile.encoding=UTF-8",
    "-Dai4j.terminal.encoding=UTF-8",
    "-Djava.net.useSystemProxies=true",
    "-jar",
    jarPath,
    "serve",
    "--host",
    "127.0.0.1",
    "--port",
    "0",
    "--workspace",
    workspace,
  ]

  console.log(`[ai4j-desktop] Starting shared ai4j-cli daemon in background (${workspace})...`)
  return new Promise((resolveDaemon) => {
    let settled = false
    let stdoutBuf = ""
    let stderrBuf = ""
    const child = spawn(javaExe, args, {
      cwd: workspace,
      detached: true,
      stdio: ["ignore", "pipe", "pipe"],
      windowsHide: true,
      env: {
        ...process.env,
        NO_PROXY: "127.0.0.1,localhost",
        no_proxy: "127.0.0.1,localhost",
      },
    })

    const finish = (result: DaemonDiscovery | null) => {
      if (settled) return
      settled = true
      clearTimeout(timer)
      if (result) {
        child.stdout?.removeAllListeners()
        child.stderr?.removeAllListeners()
        child.unref()
      }
      resolveDaemon(result)
    }

    const timer = setTimeout(() => {
      console.warn(
        `[ai4j-desktop] Timed out waiting for ai4j-cli daemon ready banner${stderrBuf ? `: ${stderrBuf.trim()}` : ""}`,
      )
      finish(null)
    }, 20000)

    child.stdout?.setEncoding("utf8")
    child.stdout?.on("data", (chunk: string) => {
      stdoutBuf += chunk
      const lines = stdoutBuf.split(/\r?\n/)
      stdoutBuf = lines.pop() ?? ""
      for (const line of lines) {
        const trimmed = line.trim()
        if (!trimmed.startsWith("{")) continue
        try {
          const msg = JSON.parse(trimmed) as { type?: string; url?: string; token?: string }
          if (msg.type === "ready" && msg.url) {
            const ready: DaemonDiscovery = {
              url: msg.url.replace(/\/+$/, ""),
              token: msg.token,
              workspace,
            }
            console.log(`[ai4j-desktop] Shared daemon ready at ${ready.url}`)
            finish(ready)
            return
          }
        } catch {
          // ignore non-JSON output
        }
      }
    })

    child.stderr?.setEncoding("utf8")
    child.stderr?.on("data", (chunk: string) => {
      if (stderrBuf.length < 1024) stderrBuf += chunk
    })

    child.on("error", (err) => {
      console.warn(`[ai4j-desktop] Failed to start ai4j-cli daemon: ${err.message}`)
      finish(null)
    })

    child.on("exit", (code) => {
      if (!settled) {
        console.warn(`[ai4j-desktop] ai4j-cli daemon exited early (code=${code}): ${stderrBuf.trim()}`)
        finish(null)
      }
    })
  })
}

async function ensureLiveDaemon(): Promise<DaemonDiscovery | null> {
  if (cachedDaemon && (await probeDaemon(cachedDaemon))) {
    return cachedDaemon
  }
  const disk = readLocalDaemonInfo()
  if (disk && (await probeDaemon(disk))) {
    cachedDaemon = disk
    return disk
  }
  if (!pendingEnsure) {
    pendingEnsure = spawnSharedDaemon().finally(() => {
      pendingEnsure = null
    })
  }
  const started = await pendingEnsure
  if (started) {
    cachedDaemon = started
  }
  return started
}

/**
 * One-step dev proxy: automatically discovers or spawns the shared `ai4j-cli serve` JVM daemon
 * and forwards `/api/*` (including SSE `/api/event`) with Bearer auth injected automatically.
 */
function ai4jDaemonProxyPlugin(): Plugin {
  return {
    name: "ai4j-daemon-proxy",
    configureServer(server) {
      // Warm up or reuse the shared JVM daemon immediately on `bun run dev`
      void ensureLiveDaemon()

      server.middlewares.use((req, res, next) => {
        if (!req.url || !req.url.startsWith("/api/")) {
          next()
          return
        }
        const rawUrl = req.url
        void (async () => {
          const info = cachedDaemon ?? (await ensureLiveDaemon())
          if (!info) {
            res.statusCode = 503
            res.setHeader("Content-Type", "application/json")
            res.end(
              JSON.stringify({
                error: "Unable to connect to or auto-start ai4j-cli serve daemon",
              }),
            )
            return
          }
          const targetPath = rawUrl.slice("/api".length) || "/"
          const targetUrl = new URL(targetPath, info.url)
          const headers: Record<string, string | string[] | undefined> = { ...req.headers }
          delete headers.host
          if (info.token) {
            headers.authorization = `Bearer ${info.token}`
          }

          const proxyReq = http.request(
            {
              hostname: targetUrl.hostname,
              port: Number(targetUrl.port) || 80,
              path: targetUrl.pathname + targetUrl.search,
              method: req.method,
              headers,
            },
            (proxyRes) => {
              res.statusCode = proxyRes.statusCode ?? 502
              for (const [k, v] of Object.entries(proxyRes.headers)) {
                if (v !== undefined) res.setHeader(k, v)
              }
              proxyRes.pipe(res)
            },
          )
          proxyReq.on("error", (err) => {
            cachedDaemon = null
            if (!res.headersSent) {
              res.statusCode = 502
              res.setHeader("Content-Type", "application/json")
              res.end(JSON.stringify({ error: `Daemon connection error: ${err.message}` }))
            }
          })
          req.pipe(proxyReq)
        })()
      })
    },
  }
}

const CURATED_SHIKI_LANGS: ReadonlyArray<readonly [id: string, aliases: readonly string[]]> = [
  ["javascript", ["js", "cjs", "mjs"]],
  ["typescript", ["ts", "cts", "mts"]],
  ["tsx", []],
  ["jsx", []],
  ["java", []],
  ["python", ["py"]],
  ["rust", ["rs"]],
  ["go", []],
  ["json", []],
  ["jsonc", []],
  ["yaml", ["yml"]],
  ["toml", []],
  ["markdown", ["md"]],
  ["html", []],
  ["css", []],
  ["sql", []],
  ["shellscript", ["bash", "sh", "shell", "zsh"]],
  ["powershell", ["ps", "ps1", "pwsh"]],
  ["docker", ["dockerfile"]],
  ["xml", []],
  ["diff", []],
  ["c", []],
  ["cpp", ["c++"]],
  ["kotlin", ["kt", "kts"]],
  ["swift", []],
  ["ruby", ["rb"]],
  ["php", []],
  ["graphql", ["gql"]],
  ["ini", ["properties"]],
  ["csharp", ["c#", "cs"]],
  ["bat", ["batch", "cmd"]],
]

const SHIKI_DIET_VIRTUAL_IDS = {
  langs: "\0ai4j:shiki-langs",
  themingThemes: "\0ai4j:pierre-theming-themes",
  highlightsThemesLoader: "\0ai4j:pierre-highlights-themes-loader",
  highlightsCore: "\0ai4j:pierre-highlights-stub",
  oniguruma: "\0ai4j:shiki-oniguruma-stub",
  wasm: "\0ai4j:shiki-wasm-stub",
} as const

function buildCuratedShikiLangsModule(): string {
  const baseEntries = CURATED_SHIKI_LANGS.map(
    ([id]) => `  ${JSON.stringify(id)}: () => import(${JSON.stringify(`@shikijs/langs/${id}`)}),`,
  ).join("\n")
  const aliasEntries = CURATED_SHIKI_LANGS.flatMap(([id, aliases]) =>
    aliases.map((alias) => `  ${JSON.stringify(alias)}: bundledLanguagesBase[${JSON.stringify(id)}],`),
  ).join("\n")
  const infoEntries = CURATED_SHIKI_LANGS.map(
    ([id, aliases]) =>
      `  { id: ${JSON.stringify(id)}, name: ${JSON.stringify(id)}, aliases: ${JSON.stringify(aliases)}, import: bundledLanguagesBase[${JSON.stringify(id)}] },`,
  ).join("\n")
  return `export const bundledLanguagesBase = {
${baseEntries}
};
export const bundledLanguagesAlias = {
${aliasEntries}
};
export const bundledLanguagesInfo = [
${infoEntries}
];
const knownLanguages = { ...bundledLanguagesBase, ...bundledLanguagesAlias };
const IGNORED_KEYS = new Set([
  "__esModule", "then", "default", "prototype", "constructor",
  "toString", "valueOf", "toJSON", "hasOwnProperty", "isPrototypeOf",
  "propertyIsEnumerable", "toLocaleString", "__proto__",
]);
const isFallbackLangKey = (prop) => typeof prop === "string" && prop.length > 0 && !IGNORED_KEYS.has(prop);
const createPlainTextGrammarLoader = (lang) => async () => ({
  default: [{ name: lang, scopeName: "text." + lang, patterns: [], repository: {} }],
});
export const bundledLanguages = new Proxy(knownLanguages, {
  has(target, prop) {
    return Object.prototype.hasOwnProperty.call(target, prop) || isFallbackLangKey(prop);
  },
  getOwnPropertyDescriptor(target, prop) {
    if (Object.prototype.hasOwnProperty.call(target, prop)) {
      return Reflect.getOwnPropertyDescriptor(target, prop);
    }
    if (!isFallbackLangKey(prop)) return undefined;
    return { configurable: true, enumerable: true, writable: false, value: createPlainTextGrammarLoader(prop) };
  },
  get(target, prop, receiver) {
    if (Object.prototype.hasOwnProperty.call(target, prop)) {
      return Reflect.get(target, prop, receiver);
    }
    if (!isFallbackLangKey(prop)) return Reflect.get(target, prop, receiver);
    return createPlainTextGrammarLoader(prop);
  },
});
`
}

function buildCuratedPierreThemesModule(): string {
  return `import { createThemeCollection } from "@pierre/theming";
export const createTheme = (descriptor) => descriptor;
export const shikiThemes = createThemeCollection({
  themes: [
    { name: "github-light", collection: "shiki", colorScheme: "light", load: () => import("@shikijs/themes/github-light") },
    { name: "github-dark", collection: "shiki", colorScheme: "dark", load: () => import("@shikijs/themes/github-dark") },
  ],
});
export const pierreThemes = createThemeCollection({
  themes: [
    { name: "pierre-light", collection: "pierre", colorScheme: "light", load: () => import("@pierre/theme/pierre-light") },
    { name: "pierre-dark", collection: "pierre", colorScheme: "dark", load: () => import("@pierre/theme/pierre-dark") },
  ],
});
export const themes = createThemeCollection({ themes: [pierreThemes, shikiThemes] });
`
}

/**
 * Restricts `@pierre/diffs` Shiki grammars and themes to Studio's curated software-engineering set
 * and prunes unused Highlights/WASM backends, falling back gracefully to plain text for unknown languages.
 */
function ai4jShikiDietPlugin(): Plugin {
  const langsCode = buildCuratedShikiLangsModule()
  const themesCode = buildCuratedPierreThemesModule()
  return {
    name: "ai4j-shiki-diet",
    enforce: "pre",
    resolveId(source) {
      if (source === "shiki/langs") return SHIKI_DIET_VIRTUAL_IDS.langs
      if (source === "@pierre/theming/themes") return SHIKI_DIET_VIRTUAL_IDS.themingThemes
      if (source === "@pierre/highlights/themes/loader") return SHIKI_DIET_VIRTUAL_IDS.highlightsThemesLoader
      if (source === "@pierre/highlights") return SHIKI_DIET_VIRTUAL_IDS.highlightsCore
      if (source === "shiki/engine/oniguruma") return SHIKI_DIET_VIRTUAL_IDS.oniguruma
      if (source === "shiki/wasm") return SHIKI_DIET_VIRTUAL_IDS.wasm
      return null
    },
    load(id) {
      if (id === SHIKI_DIET_VIRTUAL_IDS.langs) return langsCode
      if (id === SHIKI_DIET_VIRTUAL_IDS.themingThemes) return themesCode
      if (id === SHIKI_DIET_VIRTUAL_IDS.highlightsThemesLoader) return "export const themes = {};\n"
      if (id === SHIKI_DIET_VIRTUAL_IDS.highlightsCore) {
        return `export const isSupportedLanguage = () => false;
export const registerLanguages = () => {};
export const codeToTokens = () => { throw new Error("Highlights backend is not bundled; use shiki-js."); };
export class LiveTokenizer { constructor() { throw new Error("Highlights backend is not bundled; use shiki-js."); } }
`
      }
      if (id === SHIKI_DIET_VIRTUAL_IDS.oniguruma) {
        return `export const createOnigurumaEngine = () => { throw new Error("Oniguruma WASM backend is not bundled; use shiki-js."); };\n`
      }
      if (id === SHIKI_DIET_VIRTUAL_IDS.wasm) return "export default null;\n"
      return null
    },
  }
}

function normalizeComparablePath(id: string): string {
  const clean = id.split("?")[0].replace(/\\/g, "/")
  return process.platform === "win32" ? clean.toLowerCase() : clean
}

/**
 * Removes eager `katex.min.css` import from `src/styles.css` during Vite dev/build so KaTeX CSS
 * is emitted as a lazy chunk loaded by `MarkdownRenderer.tsx` only when math delimiters appear,
 * and drops legacy `.woff`/`.ttf` font fallbacks where `.woff2` is already declared (ES2022 WebViews).
 */
function ai4jKatexCssDietPlugin(): Plugin {
  const stylesKey = normalizeComparablePath(resolve(HERE, "src/styles.css"))
  return {
    name: "ai4j-katex-css-diet",
    enforce: "pre",
    transform(code, id) {
      const normalized = normalizeComparablePath(id)
      if (normalized === stylesKey) {
        const next = code.replace(/^\s*@import\s+["']katex\/dist\/katex\.min\.css["'];?\s*$/m, "")
        return next === code ? null : { code: next, map: null }
      }
      if (normalized.endsWith("/katex/dist/katex.min.css")) {
        const next = code.replace(
          /(url\([^)]+\.woff2\)\s*format\(["']woff2["']\))(?:,\s*url\([^)]+\.(?:woff|ttf)\)\s*format\(["'](?:woff|truetype)["']\))+/g,
          "$1",
        )
        return next === code ? null : { code: next, map: null }
      }
      return null
    },
  }
}

/**
 * Pre-expands `zhLocaleBundle.ts` and `enLocaleBundle.ts` at production build time so paired
 * `[zh, en]` source modules never leak inactive-locale strings into the eager entry chunk.
 */
function ai4jLocaleSplitPlugin(): Plugin {
  const zhPath = resolve(HERE, "src/i18n/zhLocaleBundle.ts").replace(/\\/g, "/")
  const enPath = resolve(HERE, "src/i18n/enLocaleBundle.ts").replace(/\\/g, "/")
  const zhKey = normalizeComparablePath(zhPath)
  const enKey = normalizeComparablePath(enPath)
  const tsconfigPath = resolve(HERE, "tsconfig.json")

  async function evaluateLocaleBundle(entryPath: string, exportName: string): Promise<string> {
    const result = await esbuildBundle({
      entryPoints: [entryPath],
      bundle: true,
      write: false,
      format: "cjs",
      platform: "node",
      tsconfig: tsconfigPath,
      logLevel: "silent",
    })
    const compiled = result.outputFiles[0]?.text ?? ""
    const mod: { exports: Record<string, unknown> } = { exports: {} }
    const runner = new Function("exports", "module", compiled)
    runner(mod.exports, mod)
    const payload = mod.exports[exportName]
    if (!payload || typeof payload !== "object") {
      throw new Error(`[ai4j-locale-split] Expected object export "${exportName}" from ${entryPath}`)
    }
    return `export const ${exportName} = ${JSON.stringify(payload)};\n`
  }

  return {
    name: "ai4j-locale-split",
    apply: "build",
    enforce: "pre",
    async load(id) {
      const normalized = normalizeComparablePath(id)
      if (normalized === zhKey) return evaluateLocaleBundle(zhPath, "zhLocaleBundle")
      if (normalized === enKey) return evaluateLocaleBundle(enPath, "enLocaleBundle")
      return null
    },
  }
}

export default defineConfig({
  plugins: [
    ai4jShikiDietPlugin(),
    ai4jKatexCssDietPlugin(),
    ai4jLocaleSplitPlugin(),
    react(),
    tailwindcss(),
    ai4jDaemonProxyPlugin(),
  ],
  resolve: {
    alias: {
      "@": resolve(HERE, "src"),
    },
  },
  server: {
    host: "127.0.0.1",
    port: 5173,
    strictPort: true,
    open: true,
  },
  build: {
    target: "es2022",
    outDir: "dist",
    rollupOptions: {
      output: {
        manualChunks(id) {
          const normalized = id.replace(/\\/g, "/")
          if (!normalized.includes("/node_modules/")) return undefined
          if (/\/node_modules\/(react|react-dom|scheduler)\//.test(normalized)) {
            return "vendor-react"
          }
          if (/\/node_modules\/lucide-react\//.test(normalized)) {
            return "vendor-icons"
          }
          if (/\/node_modules\/@react-symbols\/icons\//.test(normalized)) {
            return "vendor-file-icons"
          }
          if (/\/node_modules\/(highlight\.js|lowlight)\//.test(normalized)) {
            return "vendor-highlight"
          }
          if (/\/node_modules\/(@xyflow|d3-)/.test(normalized)) {
            return "vendor-xyflow"
          }
          if (/\/node_modules\/(recharts|victory-vendor)\//.test(normalized)) {
            return "vendor-charts"
          }
          if (normalized.includes("/node_modules/sonner/")) return "vendor-sonner"
          if (/\/node_modules\/(@radix-ui|i18next|react-i18next)\//.test(normalized)) {
            return "vendor-ui"
          }
          if (/\/node_modules\/(katex|rehype-katex|remark-math)\//.test(normalized)) {
            return "vendor-katex"
          }
          if (
            /\/node_modules\/(react-markdown|remark-|rehype-|unified|mdast-|hast-|micromark|unist-|vfile|property-information|space-separated-tokens|comma-separated-tokens|decode-named-character-reference|character-entities|zwitch|bail|trough|trim-lines|devlop|html-url-attributes|ccount|markdown-table|longest-streak|is-plain-obj)/.test(
              normalized,
            )
          ) {
            return "vendor-markdown"
          }
          return undefined
        },
      },
    },
  },
})

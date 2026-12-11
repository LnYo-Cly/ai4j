import { spawn } from "node:child_process"
import { existsSync, readdirSync, readFileSync } from "node:fs"
import http from "node:http"
import { homedir } from "node:os"
import { dirname, join, resolve } from "node:path"
import { fileURLToPath } from "node:url"
import tailwindcss from "@tailwindcss/vite"
import react from "@vitejs/plugin-react"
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

export default defineConfig({
  plugins: [react(), tailwindcss(), ai4jDaemonProxyPlugin()],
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

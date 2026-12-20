#!/usr/bin/env node
/**
 * Deterministic stub of the `ai4j-cli serve` HTTP surface used by the Desktop workbench E2E journeys.
 *
 * Hosts the compiled `ai4j-desktop/dist` on the same origin and answers the handful of `/api/*`
 * endpoints the workbench needs to boot a session, list changed files, and read a file plus its diff.
 * No JVM daemon and no model calls are involved, so the UI journeys stay offline and repeatable.
 *
 * Usage:
 *   npm run build                                       # produces ai4j-desktop/dist
 *   node tests/e2e/desktop-workbench-stub-daemon.mjs --port 4188
 */
import fs from "node:fs"
import http from "node:http"
import path from "node:path"
import { fileURLToPath } from "node:url"

const HERE = path.dirname(fileURLToPath(import.meta.url))
const DIST = path.resolve(HERE, "..", "..", "dist")
const argv = process.argv.slice(2)
const portArg = argv.indexOf("--port")
const PORT = Number(portArg >= 0 ? argv[portArg + 1] : process.env.AI4J_DESKTOP_E2E_PORT || 4188)
/** Optional request log (`AI4J_DESKTOP_E2E_LOG=<file>`) so a run can prove which endpoints the UI called. */
const LOG_FILE = process.env.AI4J_DESKTOP_E2E_LOG || ""

const WORKSPACE = "/stub-workspace"
const WORKSPACE_NAME = "ai4j-desktop-e2e"
const FILE_PATH = "src/HarnessCenterPeerRequestHandler.java"
const FILE_BASENAME = FILE_PATH.split("/").pop()
const FILE_LINES = [
  "package io.github.lnyocly.ai4j.center;",
  "",
  "import java.util.Objects;",
  "",
  "public final class HarnessCenterPeerRequestHandler {",
  "    private static final int TIMEOUT_MS = 1500;",
  "",
  "    public void handle(PeerRequest request) {",
  "        Objects.requireNonNull(request, \"request\");",
  "        if (request.isExpired()) {",
  "            throw new IllegalStateException(\"expired peer request\");",
  "        }",
  "        dispatch(request);",
  "    }",
]
const PATCH_ADDED = [
  "    private void dispatch(PeerRequest request) {",
  "        // TODO: route to the peer transport",
]
const FILE_CONTENT = `${FILE_LINES.join("\n")}\n`
const FILE_PATCH = [
  `diff --git a/${FILE_PATH} b/${FILE_PATH}`,
  `--- a/${FILE_PATH}`,
  `+++ b/${FILE_PATH}`,
  `@@ -1,${FILE_LINES.length} +1,${FILE_LINES.length + PATCH_ADDED.length} @@`,
  ...FILE_LINES.map((line) => ` ${line}`),
  ...PATCH_ADDED.map((line) => `+${line}`),
  "",
].join("\n")

const SESSION = {
  sessionId: null,
  workspace: WORKSPACE,
  workspaceName: WORKSPACE_NAME,
  mode: "standard",
  approvalMode: "auto",
  planMode: false,
  busy: false,
  configured: true,
  provider: "stub",
  protocol: "openai",
  model: "stub-model",
  contextTokens: 0,
  contextLimit: 128000,
  modifiedFiles: [{ path: FILE_PATH, added: PATCH_ADDED.length, removed: 0 }],
  todos: [],
  mcpServers: [],
  pendingApprovals: [],
  pendingQuestions: [],
}
const CONFIG = {
  configured: true,
  workspace: WORKSPACE,
  provider: "stub",
  protocol: "openai",
  model: "stub-model",
  baseUrl: null,
  apiKeyConfigured: true,
  apiKeyMasked: "***",
  activeProfile: "stub",
  profiles: [],
}

const ROUTES = {
  "GET /api/initialize": () => ({ workspace: WORKSPACE, workspaceName: WORKSPACE_NAME, configured: true, config: CONFIG, session: SESSION }),
  "GET /api/session/current": () => SESSION,
  "GET /api/sessions": () => ({ sessions: [] }),
  "GET /api/workspaces": () => ({ workspaces: [] }),
  "GET /api/settings": () => ({ values: {} }),
  "GET /api/session/trajectory": () => ({ entries: [] }),
  "GET /api/session/checkpoints": () => ({ checkpoints: [], canRedo: false }),
  "GET /api/files/tree": () => ({ dir: "", root: WORKSPACE, entries: [{ name: FILE_BASENAME, path: FILE_PATH, isDir: false, size: FILE_CONTENT.length }] }),
  "GET /api/files/read": () => ({ path: FILE_PATH, size: FILE_CONTENT.length, truncated: false, content: FILE_CONTENT }),
  "GET /api/files/diff": () => ({ path: FILE_PATH, hasDiff: true, patch: FILE_PATCH, source: "stub" }),
  "GET /api/events/ticket": () => ({ ticket: "stub-ticket" }),
  "GET /api/plugins": () => ({ plugins: [], commands: [], guiBundles: [] }),
  "GET /api/plugins/registries": () => ({ sources: [], catalog: [] }),
  "GET /api/skills": () => ({ skills: [] }),
  "GET /api/mcp/gateway": () => ({ toolMode: "gateway", cachePreserving: false, pooledServers: 0, connectedCount: 0, enabledCount: 0, circuitOpenCount: 0, reuseHits: 0, servers: [] }),
  "GET /api/jobs": () => ({ jobs: [], runningCount: 0, totalCount: 0 }),
  "POST /api/session/clear": () => SESSION,
  "POST /api/session/prompt": () => ({ accepted: true, status: "queued", turnId: "stub-turn" }),
}

const MIME = {
  ".css": "text/css; charset=utf-8",
  ".html": "text/html; charset=utf-8",
  ".ico": "image/x-icon",
  ".js": "text/javascript; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".png": "image/png",
  ".svg": "image/svg+xml",
  ".woff2": "font/woff2",
}

function sendJson(res, status, payload) {
  const body = JSON.stringify(payload)
  res.writeHead(status, { "content-type": "application/json; charset=utf-8", "content-length": Buffer.byteLength(body) })
  res.end(body)
}

function streamEvents(req, res) {
  res.writeHead(200, { "content-type": "text/event-stream", "cache-control": "no-cache", connection: "keep-alive" })
  res.write(": stub\n\n")
  const timer = setInterval(() => res.write(": ping\n\n"), 10000)
  req.on("close", () => {
    clearInterval(timer)
    res.end()
  })
}

function handleApi(req, res, url) {
  if (LOG_FILE) fs.appendFileSync(LOG_FILE, `${req.method} ${url.pathname}${url.search}\n`)
  if (url.pathname === "/api/event") {
    streamEvents(req, res)
    return
  }
  req.resume()
  const handler = ROUTES[`${req.method} ${url.pathname}`]
  if (!handler) {
    sendJson(res, 404, { error: `stub daemon does not implement ${req.method} ${url.pathname}` })
    return
  }
  sendJson(res, 200, handler(url.searchParams))
}

function serveStatic(res, pathname) {
  const rel = pathname === "/" ? "index.html" : decodeURIComponent(pathname).replace(/^\/+/, "")
  const file = path.resolve(DIST, rel)
  const inside = file === DIST || file.startsWith(`${DIST}${path.sep}`)
  if (inside && fs.existsSync(file) && fs.statSync(file).isFile()) {
    const body = fs.readFileSync(file)
    res.writeHead(200, { "content-type": MIME[path.extname(file)] || "application/octet-stream", "content-length": body.length })
    res.end(body)
    return
  }
  if (rel.startsWith("assets/")) {
    sendJson(res, 404, { error: `missing asset ${rel}` })
    return
  }
  const index = fs.readFileSync(path.join(DIST, "index.html"))
  res.writeHead(200, { "content-type": MIME[".html"], "content-length": index.length })
  res.end(index)
}

if (!fs.existsSync(path.join(DIST, "index.html"))) {
  process.stderr.write(`stub daemon: ${DIST} is not built; run \`npm run build\` first\n`)
  process.exit(1)
}

const server = http.createServer((req, res) => {
  const url = new URL(req.url || "/", `http://${req.headers.host || "127.0.0.1"}`)
  if (url.pathname.startsWith("/api/")) {
    handleApi(req, res, url)
    return
  }
  serveStatic(res, url.pathname)
})

server.listen(PORT, "127.0.0.1", () => {
  process.stdout.write(`desktop workbench stub daemon ready at http://127.0.0.1:${PORT} (dist ${DIST})\n`)
})

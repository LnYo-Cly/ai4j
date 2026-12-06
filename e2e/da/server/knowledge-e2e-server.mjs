#!/usr/bin/env node
/**
 * Self-contained Node ESM server for AI4J Studio Knowledge Wave 1 `da` browser E2E (`--mode knowledge`).
 *
 * - Serves the compiled `ai4j-desktop/dist` production bundle on an ephemeral `127.0.0.1:0` port
 * - Implements the Studio Desktop Daemon bootstrap + Knowledge V1/V2/V3 HTTP & SSE endpoints
 *   so `ai4j-desktop/dist` boots directly into the full connected local workspace UI
 * - Creates real temporary filesystem fixtures (Obsidian vault dir, plain dir, `.md` file,
 *   unsupported `.exe` file, missing path) for real `POST /knowledge/paths/inspect` classification
 * - Zero external npm dependencies
 */

import fs from "node:fs"
import http from "node:http"
import os from "node:os"
import path from "node:path"
import { fileURLToPath } from "node:url"

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const REPO_ROOT = path.resolve(__dirname, "../../..")

const DIST_DIR = process.env.AI4J_DA_DIST_DIR || path.join(REPO_ROOT, "ai4j-desktop", "dist")
const HOST = process.env.AI4J_DA_HOST || "127.0.0.1"
const PORT = Number(process.env.AI4J_DA_PORT || "0")
const SESSION_ID = "sess-kb-e2e"
const WORKSPACE_PATH = "/e2e-knowledge-workspace"
const WORKSPACE_NAME = "ai4j-knowledge-e2e"

const SUPPORTED_EXTS = new Set([
  "txt", "md", "markdown", "csv", "tsv", "json", "yaml", "yml",
  "xml", "log", "html", "htm", "rst", "adoc", "properties", "ini", "toml",
  "pdf", "docx", "pptx", "xlsx",
])
const MAX_UPLOAD_BYTES = 20 * 1024 * 1024

const MIME_TYPES = {
  ".html": "text/html; charset=utf-8",
  ".js": "application/javascript; charset=utf-8",
  ".mjs": "application/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".webp": "image/webp",
  ".ico": "image/x-icon",
  ".woff": "font/woff",
  ".woff2": "font/woff2",
  ".ttf": "font/ttf",
}

function sendJson(res, status, payload) {
  const body = Buffer.from(JSON.stringify(payload), "utf8")
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": body.length,
    "Cache-Control": "no-store",
  })
  res.end(body)
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = []
    req.on("data", (chunk) => chunks.push(chunk))
    req.on("end", () => {
      const raw = Buffer.concat(chunks).toString("utf8").trim()
      if (!raw) return resolve({})
      try {
        resolve(JSON.parse(raw))
      } catch (err) {
        reject(err)
      }
    })
    req.on("error", reject)
  })
}

function serveStatic(res, pathname) {
  const cleanRel = pathname === "/" ? "index.html" : pathname.replace(/^\/+/, "")
  let candidate = path.resolve(DIST_DIR, cleanRel)
  if (!candidate.startsWith(path.resolve(DIST_DIR))) {
    res.writeHead(403)
    res.end("Forbidden")
    return
  }
  if (!fs.existsSync(candidate) || fs.statSync(candidate).isDirectory()) {
    candidate = path.join(DIST_DIR, "index.html")
  }
  if (!fs.existsSync(candidate)) {
    sendJson(res, 500, { error: `Desktop dist missing at ${DIST_DIR}` })
    return
  }
  const ext = path.extname(candidate).toLowerCase()
  const contentType = MIME_TYPES[ext] || "application/octet-stream"
  const bytes = fs.readFileSync(candidate)
  res.writeHead(200, {
    "Content-Type": contentType,
    "Content-Length": bytes.length,
    "Cache-Control": "no-store",
  })
  res.end(bytes)
}

function extractExtension(fileName) {
  const base = path.basename(String(fileName || "").trim())
  const dot = base.lastIndexOf(".")
  if (dot <= 0 || dot + 1 >= base.length) return ""
  return base.slice(dot + 1).toLowerCase()
}

function inspectSingleLocalPath(rawPath) {
  const trimmed = String(rawPath || "").trim()
  if (!trimmed) {
    return {
      path: "",
      name: "",
      exists: false,
      isDir: false,
      isObsidianVault: false,
      sizeBytes: 0,
      supported: false,
      reason: "Empty path",
    }
  }
  const normalized = path.resolve(trimmed)
  const name = path.basename(normalized) || normalized
  if (!fs.existsSync(normalized)) {
    return {
      path: normalized,
      name,
      exists: false,
      isDir: false,
      isObsidianVault: false,
      sizeBytes: 0,
      supported: false,
      reason: "Path does not exist",
    }
  }
  const stat = fs.statSync(normalized)
  if (stat.isDirectory()) {
    const obsidianDir = path.join(normalized, ".obsidian")
    const isVault = fs.existsSync(obsidianDir) && fs.statSync(obsidianDir).isDirectory()
    return {
      path: normalized,
      name,
      exists: true,
      isDir: true,
      isObsidianVault: isVault,
      sizeBytes: 0,
      supported: true,
    }
  }
  if (stat.isFile()) {
    const sizeBytes = stat.size
    if (sizeBytes > MAX_UPLOAD_BYTES) {
      return {
        path: normalized,
        name,
        exists: true,
        isDir: false,
        isObsidianVault: false,
        sizeBytes,
        supported: false,
        reason: "File exceeds 20 MiB limit",
      }
    }
    if (sizeBytes <= 0) {
      return {
        path: normalized,
        name,
        exists: true,
        isDir: false,
        isObsidianVault: false,
        sizeBytes: 0,
        supported: false,
        reason: "File is empty",
      }
    }
    const ext = extractExtension(name)
    if (!SUPPORTED_EXTS.has(ext)) {
      return {
        path: normalized,
        name,
        exists: true,
        isDir: false,
        isObsidianVault: false,
        sizeBytes,
        supported: false,
        reason: ext ? `Unsupported file type: .${ext}` : "Unsupported file without extension",
      }
    }
    return {
      path: normalized,
      name,
      exists: true,
      isDir: false,
      isObsidianVault: false,
      sizeBytes,
      supported: true,
    }
  }
  return {
    path: normalized,
    name,
    exists: true,
    isDir: false,
    isObsidianVault: false,
    sizeBytes: 0,
    supported: false,
    reason: "Not a regular file or directory",
  }
}

function createRealFixtures() {
  const ownedTmp = !process.env.AI4J_DA_FIXTURE_DIR
  const root = process.env.AI4J_DA_FIXTURE_DIR
    ? path.resolve(process.env.AI4J_DA_FIXTURE_DIR)
    : fs.mkdtempSync(path.join(os.tmpdir(), "ai4j-kb-da-fixtures-"))
  fs.mkdirSync(root, { recursive: true })

  const obsidianVault = path.join(root, "obsidian-vault")
  fs.mkdirSync(path.join(obsidianVault, ".obsidian"), { recursive: true })
  fs.writeFileSync(path.join(obsidianVault, "Welcome.md"), "# Vault Welcome\n\nLinked notes.\n", "utf8")

  const plainDir = path.join(root, "plain-folder")
  fs.mkdirSync(plainDir, { recursive: true })

  const validMd = path.join(root, "wave1-guide.md")
  fs.writeFileSync(validMd, "# Wave 1 Guide\n\nSupported markdown document.\n", "utf8")

  const unsupportedBin = path.join(root, "installer.exe")
  fs.writeFileSync(unsupportedBin, Buffer.from([0x4d, 0x5a, 0x00, 0x01, 0x02, 0x03]))

  const missingPath = path.join(root, "missing-doc.md")

  return {
    root,
    ownedTmp,
    obsidianVault,
    plainDir,
    validMd,
    unsupportedBin,
    missingPath,
  }
}

function defaultProfile(overrides = {}) {
  return {
    schemaVersion: 1,
    preset: "AUTO_ROUTING",
    chunker: "AUTO_ROUTING",
    chunkSize: 1000,
    chunkOverlap: 150,
    enableVisionDescription: false,
    enableRedactor: false,
    retrievalMode: "HYBRID",
    topK: 5,
    searchTopK: 20,
    hybridVectorWeight: 0.6,
    enableQueryPlanner: false,
    enableReranker: false,
    confidenceThreshold: 0.25,
    autoAbstain: false,
    ...overrides,
  }
}

function createInitialState() {
  const now = Date.now()
  const archContent =
    "# Architecture Spec\n\n" +
    "## Shadow Rebuild\n" +
    "The shadow rebuild pipeline swaps lexical, chunk, vector, and media stores atomically without downtime.\n\n" +
    "## Failover Policy\n" +
    "The circuit breaker opens after 5 consecutive timeouts and cools down for 30 seconds.\n"

  const failoverStart = archContent.indexOf("## Failover Policy")
  const failoverEnd = archContent.length

  const runbookContent =
    "# Resilience Runbook\n\n" +
    "## Operations Summary\n" +
    "Always inspect active health probes before draining.\n\n" +
    "## Circuit Breaker Policy\n" +
    "The circuit breaker opens after 5 consecutive timeouts and cools down for 30 seconds.\n"

  const runbookStart = runbookContent.indexOf("The circuit breaker")
  const runbookEnd = runbookContent.length

  const archiveContent = "# Archive Policy\n\nImmutable archived records for read-only compliance verification.\n"

  const datasets = [
    {
      id: "kb-wiki",
      name: "Wiki Architecture KB",
      description: "Primary workspace dataset with GFM Wiki, wikilinks, and citations",
      scope: "WORKSPACE",
      sourceType: "UPLOAD",
      profile: defaultProfile(),
      indexedProfile: defaultProfile(),
      persistToManifest: false,
      autoSync: false,
      readOnly: false,
      reindexRequired: false,
      obsidianVault: true,
      autoMountWorkspace: false,
      totalChars: archContent.length,
      hasWiki: true,
      wikiRevision: 1,
      wikiPageCount: 2,
      recommendedStrategy: "WIKI_INDEX",
      starterQuestions: ["What is the failover cooldown?"],
      dirtyCount: 0,
      documentCount: 1,
      chunkCount: 2,
      vectorCount: 0,
      effectiveRetrievalMode: "LEXICAL_ONLY",
      createdAt: now - 60000,
      updatedAt: now - 10000,
    },
    {
      id: "kb-readonly",
      name: "Readonly Archive KB",
      description: "Read-only local archive used to verify Auto-Tune guard isolation",
      scope: "WORKSPACE",
      sourceType: "UPLOAD",
      profile: defaultProfile(),
      indexedProfile: defaultProfile(),
      persistToManifest: false,
      autoSync: false,
      readOnly: true,
      reindexRequired: false,
      obsidianVault: false,
      autoMountWorkspace: false,
      totalChars: archiveContent.length,
      hasWiki: false,
      wikiRevision: 0,
      wikiPageCount: 0,
      recommendedStrategy: "HYBRID_OR_BM25",
      starterQuestions: [],
      dirtyCount: 0,
      documentCount: 1,
      chunkCount: 1,
      vectorCount: 0,
      effectiveRetrievalMode: "LEXICAL_ONLY",
      createdAt: now - 50000,
      updatedAt: now - 9000,
    },
    {
      id: "kb-secondary",
      name: "Runbook Secondary KB",
      description: "Secondary personal runbook dataset targeted by chat [S1] citation jump",
      scope: "PERSONAL",
      sourceType: "UPLOAD",
      profile: defaultProfile(),
      indexedProfile: defaultProfile(),
      persistToManifest: false,
      autoSync: false,
      readOnly: false,
      reindexRequired: false,
      obsidianVault: false,
      autoMountWorkspace: false,
      totalChars: runbookContent.length,
      hasWiki: false,
      wikiRevision: 0,
      wikiPageCount: 0,
      recommendedStrategy: "HYBRID_OR_BM25",
      starterQuestions: [],
      dirtyCount: 0,
      documentCount: 1,
      chunkCount: 2,
      vectorCount: 0,
      effectiveRetrievalMode: "LEXICAL_ONLY",
      createdAt: now - 40000,
      updatedAt: now - 8000,
    },
  ]

  const documentsByDataset = {
    "kb-wiki": [
      {
        datasetId: "kb-wiki",
        documentId: "doc-arch",
        title: "Architecture Spec",
        sourceName: "arch.md",
        sourcePath: "arch.md",
        normalizedContent: archContent,
        metadata: { sourceKind: "upload" },
        updatedAt: now - 10000,
        chunks: [
          {
            chunkId: "doc-arch#c0",
            documentId: "doc-arch",
            chunkRole: "STANDALONE",
            chunkIndex: 0,
            sectionTitle: "Shadow Rebuild",
            startOffset: 0,
            endOffset: failoverStart,
            charStart: 0,
            charEnd: failoverStart,
            content: archContent.slice(0, failoverStart),
            displayContent: archContent.slice(0, failoverStart),
          },
          {
            chunkId: "doc-arch#c1",
            documentId: "doc-arch",
            chunkRole: "STANDALONE",
            chunkIndex: 1,
            sectionTitle: "Failover Policy",
            startOffset: failoverStart,
            endOffset: failoverEnd,
            charStart: failoverStart,
            charEnd: failoverEnd,
            content: archContent.slice(failoverStart, failoverEnd),
            displayContent: archContent.slice(failoverStart, failoverEnd),
          },
        ],
        mediaAssets: [],
        tables: [],
      },
    ],
    "kb-readonly": [
      {
        datasetId: "kb-readonly",
        documentId: "doc-archive",
        title: "Archive Policy",
        sourceName: "archive.md",
        sourcePath: "archive.md",
        normalizedContent: archiveContent,
        metadata: { sourceKind: "upload" },
        updatedAt: now - 9000,
        chunks: [
          {
            chunkId: "doc-archive#c0",
            documentId: "doc-archive",
            chunkRole: "STANDALONE",
            chunkIndex: 0,
            sectionTitle: "Archive Policy",
            startOffset: 0,
            endOffset: archiveContent.length,
            charStart: 0,
            charEnd: archiveContent.length,
            content: archiveContent,
            displayContent: archiveContent,
          },
        ],
        mediaAssets: [],
        tables: [],
      },
    ],
    "kb-secondary": [
      {
        datasetId: "kb-secondary",
        documentId: "doc-runbook",
        title: "Resilience Runbook",
        sourceName: "runbook.md",
        sourcePath: "runbook.md",
        normalizedContent: runbookContent,
        metadata: { sourceKind: "upload" },
        updatedAt: now - 8000,
        chunks: [
          {
            chunkId: "doc-runbook#c0",
            documentId: "doc-runbook",
            chunkRole: "STANDALONE",
            chunkIndex: 0,
            sectionTitle: "Operations Summary",
            startOffset: 0,
            endOffset: runbookStart,
            charStart: 0,
            charEnd: runbookStart,
            content: runbookContent.slice(0, runbookStart),
            displayContent: runbookContent.slice(0, runbookStart),
          },
          {
            chunkId: "doc-runbook#c1",
            documentId: "doc-runbook",
            chunkRole: "STANDALONE",
            chunkIndex: 1,
            sectionTitle: "Circuit Breaker Policy",
            startOffset: runbookStart,
            endOffset: runbookEnd,
            charStart: runbookStart,
            charEnd: runbookEnd,
            content: runbookContent.slice(runbookStart, runbookEnd),
            displayContent: runbookContent.slice(runbookStart, runbookEnd),
          },
        ],
        mediaAssets: [],
        tables: [],
      },
    ],
  }

  const wikiPages = {
    "architecture-overview": {
      datasetId: "kb-wiki",
      wikiRevision: 1,
      slug: "architecture-overview",
      title: "Architecture Overview",
      aliases: ["Arch Overview"],
      tags: ["architecture", "wave1"],
      summary: "Shadow rebuild pipeline and grounded citation topology",
      markdownBody:
        "# Architecture Overview\n\n" +
        "| Subsystem | Guarantee | Status |\n" +
        "| --- | --- | --- |\n" +
        "| Shadow Rebuild | Atomic Media Swap | Verified |\n" +
        "| Wiki Compiler | Lifted SSE Stream | Verified |\n\n" +
        "Review [[failover-runbook]] for retry limits and verify source offsets in [S1].\n",
      renderedMarkdown: "",
      humanEdited: false,
      conflicts: [],
      citations: [
        {
          citationId: "S1",
          documentId: "doc-arch",
          sourceName: "arch.md",
          startOffset: failoverStart,
          endOffset: failoverEnd,
          excerpt: "The circuit breaker opens after 5 consecutive timeouts and cools down for 30 seconds.",
        },
      ],
      sourceDocIds: ["doc-arch"],
      outboundLinks: ["failover-runbook"],
      backlinks: ["failover-runbook"],
      updatedAt: now - 10000,
      neighbors: [
        {
          slug: "failover-runbook",
          title: "Failover Runbook",
          summary: "Circuit breaker thresholds and cooldown policy",
          relation: "bidirectional",
        },
      ],
    },
    "failover-runbook": {
      datasetId: "kb-wiki",
      wikiRevision: 1,
      slug: "failover-runbook",
      title: "Failover Runbook",
      aliases: ["Failover"],
      tags: ["resilience"],
      summary: "Circuit breaker thresholds and cooldown policy",
      markdownBody:
        "# Failover Runbook\n\n" +
        "| Metric | Value |\n" +
        "| --- | --- |\n" +
        "| Max Consecutive Timeouts | 5 |\n" +
        "| Cooldown Window | 30 seconds |\n\n" +
        "The circuit breaker opens after 5 consecutive timeouts and cools down for 30 seconds [S1].\n\n" +
        "Back to [[architecture-overview]].\n",
      renderedMarkdown: "",
      humanEdited: false,
      conflicts: [],
      citations: [
        {
          citationId: "S1",
          documentId: "doc-arch",
          sourceName: "arch.md",
          startOffset: failoverStart,
          endOffset: failoverEnd,
          excerpt: "The circuit breaker opens after 5 consecutive timeouts and cools down for 30 seconds.",
        },
      ],
      sourceDocIds: ["doc-arch"],
      outboundLinks: ["architecture-overview"],
      backlinks: ["architecture-overview"],
      updatedAt: now - 10000,
      neighbors: [
        {
          slug: "architecture-overview",
          title: "Architecture Overview",
          summary: "Shadow rebuild pipeline and grounded citation topology",
          relation: "bidirectional",
        },
      ],
    },
  }

  const sessionMount = {
    sessionId: SESSION_ID,
    mountedDatasetIds: [],
    retrievalMode: "TOOL_AUTO",
    updatedAt: now,
  }

  const userText = "What is the circuit breaker cooldown?"
  const assistantText =
    "According to the resilience runbook [S1], the circuit breaker opens after 5 consecutive timeouts and cools down for 30 seconds."
  const trajectoryEntries = [
    {
      id: "traj-u1",
      kind: "user",
      turnId: "turn-w1",
      rawContent: userText,
      preview: userText,
      summary: userText,
      timestampMs: now - 5000,
    },
    {
      id: "traj-a1",
      kind: "assistant",
      turnId: "turn-w1",
      rawContent: assistantText,
      preview: assistantText,
      summary: assistantText,
      timestampMs: now - 4000,
      sourceMeta: {
        citations: [
          {
            citationId: "S1",
            datasetId: "kb-secondary",
            datasetName: "Runbook Secondary KB",
            scope: "PERSONAL",
            documentId: "doc-runbook",
            chunkId: "doc-runbook#c1",
            sourceName: "runbook.md",
            sectionTitle: "Circuit Breaker Policy",
            startOffset: runbookStart,
            endOffset: runbookEnd,
            score: 0.96,
            snippet:
              "The circuit breaker opens after 5 consecutive timeouts and cools down for 30 seconds.",
          },
        ],
      },
    },
  ]

  const metrics = {
    previewCallCount: 0,
    lastPreviewChunkSize: null,
    wikiCompileStartedCount: 0,
    wikiCompileCompletedCount: 0,
    wikiCompileCancelCount: 0,
    wikiCompileAbortedCount: 0,
  }

  return {
    now,
    datasets,
    documentsByDataset,
    wikiPages,
    sessionMount,
    trajectoryEntries,
    metrics,
  }
}

function buildWikiIndex(state, datasetId) {
  const ds = state.datasets.find((d) => d.id === datasetId)
  if (!ds || datasetId !== "kb-wiki") {
    return {
      datasetId,
      datasetName: ds?.name || datasetId,
      hasWiki: false,
      wikiRevision: 0,
      pageCount: 0,
      totalChars: ds?.totalChars || 0,
      recommendedStrategy: "HYBRID_OR_BM25",
      obsidianVault: Boolean(ds?.obsidianVault),
      starterQuestions: [],
      pages: [],
      indexMarkdown: "",
    }
  }
  const pages = Object.values(state.wikiPages).map((p) => ({
    slug: p.slug,
    title: p.title,
    aliases: p.aliases,
    tags: p.tags,
    summary: p.summary,
    humanEdited: p.humanEdited,
    conflictCount: p.conflicts.length,
    outboundLinks: p.outboundLinks,
    backlinks: p.backlinks,
    sourceDocIds: p.sourceDocIds,
    updatedAt: p.updatedAt,
  }))
  const indexMarkdown =
    `# Knowledge Index (v${ds.wikiRevision})\n\n` +
    `| Page | Summary | Status |\n` +
    `| --- | --- | --- |\n` +
    `| [[architecture-overview]] | Shadow rebuild & citation pipeline | Verified |\n` +
    `| [[failover-runbook]] | Circuit breaker thresholds | Verified |\n\n` +
    `Start with [[architecture-overview]] or jump straight to [[failover-runbook]].\n`

  return {
    datasetId: ds.id,
    datasetName: ds.name,
    hasWiki: true,
    wikiRevision: ds.wikiRevision,
    pageCount: pages.length,
    totalChars: ds.totalChars,
    recommendedStrategy: "WIKI_INDEX",
    obsidianVault: Boolean(ds.obsidianVault),
    starterQuestions: ds.starterQuestions,
    pages,
    indexMarkdown,
  }
}

function slicePreviewChunks(doc, profile) {
  const text = doc.normalizedContent || ""
  const chunkSize = Math.max(80, Math.min(4000, Number(profile?.chunkSize || 1000)))
  const chunks = []
  let start = 0
  let idx = 0
  while (start < text.length) {
    const end = Math.min(text.length, start + chunkSize)
    const piece = text.slice(start, end)
    chunks.push({
      chunkId: `${doc.documentId}#preview-${idx}`,
      documentId: doc.documentId,
      chunkRole: "STANDALONE",
      chunkIndex: idx,
      sectionTitle: `Preview Slice ${idx + 1} (size=${chunkSize})`,
      startOffset: start,
      endOffset: end,
      charStart: start,
      charEnd: end,
      content: piece,
      displayContent: piece,
    })
    start = end
    idx += 1
  }
  return {
    datasetId: doc.datasetId,
    documentId: doc.documentId,
    profile: defaultProfile(profile || {}),
    normalizedContent: text,
    chunkCount: chunks.length,
    parentChunkCount: 0,
    chunks,
  }
}

function normalizeKnowledgePath(pathname) {
  if (pathname.startsWith("/api/knowledge")) {
    return pathname.slice("/api".length)
  }
  if (pathname.startsWith("/knowledge")) {
    return pathname
  }
  return null
}

function main() {
  const fixtures = createRealFixtures()
  const state = createInitialState()
  const activeTimers = new Set()
  const sseClients = new Set()

  const server = http.createServer(async (req, res) => {
    const urlObj = new URL(req.url || "/", `http://${req.headers.host || "127.0.0.1"}`)
    const pathname = urlObj.pathname
    const method = (req.method || "GET").toUpperCase()

    try {
      // ---- Health & E2E Introspection ----
      if (method === "GET" && (pathname === "/health" || pathname === "/api/health")) {
        return sendJson(res, 200, { ok: true, status: "UP", mode: "knowledge-e2e" })
      }
      if (method === "GET" && pathname === "/api/e2e/metrics") {
        const wikiDs = state.datasets.find((d) => d.id === "kb-wiki")
        return sendJson(res, 200, {
          mount: state.sessionMount,
          wikiRevision: wikiDs?.wikiRevision ?? 0,
          wikiPageCount: Object.keys(state.wikiPages).length,
          ...state.metrics,
        })
      }
      if (method === "GET" && pathname === "/api/e2e/fixtures") {
        return sendJson(res, 200, {
          obsidianVault: fixtures.obsidianVault,
          plainDir: fixtures.plainDir,
          validMd: fixtures.validMd,
          unsupportedBin: fixtures.unsupportedBin,
          missingPath: fixtures.missingPath,
        })
      }

      // ---- Disable WebHostedHubShell so AppEntryGate opens full Studio Workbench ----
      if (pathname === "/api/auth/methods" || pathname === "/api/public/harness/board") {
        return sendJson(res, 404, { error: "Local daemon mode" })
      }

      // ---- Studio Desktop Bootstrap Routes ----
      if (method === "GET" && pathname === "/api/initialize") {
        return sendJson(res, 200, {
          workspace: WORKSPACE_PATH,
          workspaceName: WORKSPACE_NAME,
          configured: true,
          config: { provider: "openai", model: "e2e-mock", baseUrl: "" },
          session: {
            sessionId: SESSION_ID,
            workspace: WORKSPACE_PATH,
            workspaceName: WORKSPACE_NAME,
            mode: "standard",
            model: "e2e-mock",
            provider: "openai",
            busy: false,
            configured: true,
            contextTokens: 320,
            contextLimit: 128000,
            modifiedFiles: [],
            mcpServers: [],
            pendingApprovals: [],
          },
          interruptedTurn: null,
        })
      }
      if (method === "GET" && pathname === "/api/session/current") {
        return sendJson(res, 200, {
          sessionId: SESSION_ID,
          workspace: WORKSPACE_PATH,
          workspaceName: WORKSPACE_NAME,
          mode: "standard",
          model: "e2e-mock",
          provider: "openai",
          busy: false,
          configured: true,
        })
      }
      if (method === "GET" && pathname === "/api/sessions") {
        return sendJson(res, 200, {
          sessions: [
            {
              sessionId: SESSION_ID,
              summary: "Wave 1 Knowledge E2E Session",
              model: "e2e-mock",
              provider: "openai",
              updatedAt: state.now,
              messageCount: 2,
              pinned: false,
              archived: false,
            },
          ],
        })
      }
      if (method === "POST" && pathname === "/api/session/clear") {
        return sendJson(res, 200, {
          sessionId: SESSION_ID,
          workspace: WORKSPACE_PATH,
          workspaceName: WORKSPACE_NAME,
          mode: "standard",
          model: "e2e-mock",
          provider: "openai",
          busy: false,
          configured: true,
        })
      }
      if (method === "POST" && pathname === "/api/session/resume") {
        return sendJson(res, 200, {
          session: {
            sessionId: SESSION_ID,
            workspace: WORKSPACE_PATH,
            workspaceName: WORKSPACE_NAME,
            mode: "standard",
            model: "e2e-mock",
            provider: "openai",
            busy: false,
            configured: true,
          },
          turns: [],
        })
      }
      if (method === "GET" && pathname === "/api/workspaces") {
        return sendJson(res, 200, {
          workspaces: [
            {
              workspace: WORKSPACE_PATH,
              workspaceName: WORKSPACE_NAME,
              mode: "standard",
              busy: false,
              configured: true,
            },
          ],
        })
      }
      if (method === "GET" && pathname === "/api/session/trajectory") {
        return sendJson(res, 200, {
          entries: state.trajectoryEntries,
          stats: { inputTokens: 210, outputTokens: 86, contextTokens: 320, contextLimit: 128000 },
        })
      }
      if (method === "GET" && pathname === "/api/settings") {
        return sendJson(res, 200, { values: { general: { autoOpenRightbar: false } } })
      }
      if (method === "GET" && pathname === "/api/plugins") {
        return sendJson(res, 200, { plugins: [], pluginsDir: "" })
      }
      if (method === "GET" && pathname === "/api/plugins/registries") {
        return sendJson(res, 200, { sources: [], catalog: [] })
      }
      if (method === "GET" && pathname === "/api/mcp/gateway") {
        return sendJson(res, 200, { servers: [], tools: [] })
      }
      if (method === "GET" && pathname === "/api/skills") {
        return sendJson(res, 200, { skills: [] })
      }
      if (method === "GET" && pathname === "/api/session/checkpoints") {
        return sendJson(res, 200, { checkpoints: [], canRedo: false })
      }
      if (method === "GET" && pathname === "/api/harness/overview") {
        return sendJson(res, 200, {
          tasks: [],
          decisions: [],
          facts: [],
          runtimes: [],
          fleetNodes: [],
          remoteNodes: [],
          agentBlueprints: [],
          squadRuns: [],
          presets: [],
          verticalCatalog: [],
          stats: { awaitingRuling: 0 },
        })
      }
      if (method === "GET" && (pathname === "/api/event" || pathname === "/api/events")) {
        res.writeHead(200, {
          "Content-Type": "text/event-stream; charset=utf-8",
          "Cache-Control": "no-cache",
          Connection: "keep-alive",
        })
        res.write(": knowledge-e2e-connected\n\n")
        sseClients.add(res)
        req.on("close", () => sseClients.delete(res))
        return
      }

      // ---- Knowledge V1 / V2 / V3 Routes ----
      const kbPath = normalizeKnowledgePath(pathname)
      if (kbPath) {
        if (method === "POST" && kbPath === "/knowledge/paths/inspect") {
          const body = await readJsonBody(req)
          if (!Array.isArray(body.paths)) {
            return sendJson(res, 400, { error: "paths array is required" })
          }
          return sendJson(res, 200, {
            items: body.paths.map((p) => inspectSingleLocalPath(p)),
          })
        }

        if (method === "GET" && kbPath === "/knowledge/models/discover") {
          return sendJson(res, 200, {
            workspacePath: WORKSPACE_PATH,
            reusableProviders: [],
            ollama: {
              reachable: false,
              baseUrl: "http://127.0.0.1:11434",
              probeMs: 2,
              installedModels: [],
              allModelCount: 0,
              suggestedPullModels: ["nomic-embed-text"],
              recommendedModel: "nomic-embed-text",
            },
            hasReusableOption: false,
            current: {
              embedding: {
                provider: "",
                model: "",
                baseUrl: "",
                apiKeyRef: "",
                reuseProviderProfile: "",
                dimensions: null,
                apiKeyConfigured: false,
                secretMasked: "",
              },
              reranker: {
                enabled: false,
                provider: "",
                model: "",
                baseUrl: "",
                apiKeyRef: "",
                apiKeyConfigured: false,
                secretMasked: "",
              },
              wikiCompilerModel: "e2e-mock",
            },
          })
        }

        if (method === "GET" && kbPath === "/knowledge/datasets") {
          return sendJson(res, 200, { datasets: state.datasets })
        }

        // Session mount routes (canonical `/knowledge/sessions/{sid}/mount` + alias `/knowledge/session-mount`)
        const sessionMountMatch = kbPath.match(/^\/knowledge\/sessions\/([^/]+)\/mount$/)
        if (sessionMountMatch || kbPath === "/knowledge/session-mount") {
          const sid = sessionMountMatch ? decodeURIComponent(sessionMountMatch[1]) : SESSION_ID
          if (method === "GET") {
            return sendJson(res, 200, { ...state.sessionMount, sessionId: sid })
          }
          if (method === "PUT" || method === "POST") {
            const body = await readJsonBody(req)
            const nextIds = Array.isArray(body.mountedDatasetIds)
              ? body.mountedDatasetIds.map(String)
              : state.sessionMount.mountedDatasetIds
            const nextMode =
              body.retrievalMode === "PRE_RETRIEVE" || body.retrievalMode === "TOOL_AUTO"
                ? body.retrievalMode
                : state.sessionMount.retrievalMode
            state.sessionMount = {
              sessionId: sid,
              mountedDatasetIds: nextIds,
              retrievalMode: nextMode,
              updatedAt: Date.now(),
            }
            return sendJson(res, 200, state.sessionMount)
          }
        }

        // Dataset-scoped routes
        const dsMatch = kbPath.match(/^\/knowledge\/datasets\/([^/]+)(?:\/(.*))?$/)
        if (dsMatch) {
          const datasetId = decodeURIComponent(dsMatch[1])
          const sub = dsMatch[2] || ""
          const dataset = state.datasets.find((d) => d.id === datasetId)
          if (!dataset) {
            return sendJson(res, 404, { error: `Dataset not found: ${datasetId}` })
          }

          if (!sub && method === "GET") {
            return sendJson(res, 200, dataset)
          }

          if (sub === "documents" && method === "GET") {
            const docs = (state.documentsByDataset[datasetId] || []).map((d) => ({
              dataset: datasetId,
              documentId: d.documentId,
              title: d.title,
              sourceName: d.sourceName,
              sourcePath: d.sourcePath,
              chunkCount: d.chunks.length,
              contentLength: d.normalizedContent.length,
              updatedAt: d.updatedAt,
              metadata: d.metadata,
            }))
            return sendJson(res, 200, { datasetId, documents: docs })
          }

          const docDetailMatch = sub.match(/^documents\/([^/]+)$/)
          if (docDetailMatch && method === "GET") {
            const docId = decodeURIComponent(docDetailMatch[1])
            const doc = (state.documentsByDataset[datasetId] || []).find((d) => d.documentId === docId)
            if (!doc) {
              return sendJson(res, 404, { error: `Document not found: ${docId}` })
            }
            return sendJson(res, 200, doc)
          }

          // Pipeline preview (canonical `/preview` + alias `/pipeline/preview`)
          if ((sub === "preview" || sub === "pipeline/preview") && method === "POST") {
            const body = await readJsonBody(req)
            const docs = state.documentsByDataset[datasetId] || []
            const doc =
              (body.documentId && docs.find((d) => d.documentId === body.documentId)) || docs[0]
            if (!doc) {
              return sendJson(res, 404, { error: "No document available for preview" })
            }
            state.metrics.previewCallCount += 1
            state.metrics.lastPreviewChunkSize = body.profile?.chunkSize ?? null
            return sendJson(res, 200, slicePreviewChunks(doc, body.profile))
          }

          // Wiki V3 routes
          if (sub === "wiki/index" && method === "GET") {
            return sendJson(res, 200, buildWikiIndex(state, datasetId))
          }
          if (sub === "wiki/pages" && method === "GET") {
            const idx = buildWikiIndex(state, datasetId)
            return sendJson(res, 200, {
              datasetId: idx.datasetId,
              datasetName: idx.datasetName,
              hasWiki: idx.hasWiki,
              wikiRevision: idx.wikiRevision,
              pageCount: idx.pageCount,
              pages: idx.pages,
            })
          }
          const wikiPageMatch = sub.match(/^wiki\/pages\/([^/]+)$/)
          if (wikiPageMatch && method === "GET") {
            const slug = decodeURIComponent(wikiPageMatch[1])
            const page = datasetId === "kb-wiki" ? state.wikiPages[slug] : null
            if (!page) {
              return sendJson(res, 404, { error: `Wiki page not found: ${slug}` })
            }
            return sendJson(res, 200, { ...page, wikiRevision: dataset.wikiRevision })
          }
          if (sub === "wiki/estimate" && method === "POST") {
            return sendJson(res, 200, {
              datasetId,
              totalDocs: dataset.documentCount,
              docsToProcess: dataset.documentCount,
              docsSkipped: 0,
              estimatedLlmCalls: 2,
              estimatedInputTokens: 1200,
              estimatedOutputTokens: 640,
              incremental: true,
              totalSourceChars: dataset.totalChars || 256,
              recommendedStrategy: "WIKI_INDEX",
              compilerModel: "e2e-mock",
              llmAvailable: true,
            })
          }
          if ((sub === "wiki/compile" || sub === "wiki/compile/stream") && method === "POST") {
            const runId = `wiki-run-${state.metrics.wikiCompileStartedCount + 1}`
            state.metrics.wikiCompileStartedCount += 1
            res.writeHead(200, {
              "Content-Type": "text/event-stream; charset=utf-8",
              "Cache-Control": "no-cache",
              Connection: "keep-alive",
            })
            let finished = false
            let clientClosed = false
            const writeEvent = (name, data) => {
              if (clientClosed || res.writableEnded) return
              res.write(`event: ${name}\ndata: ${JSON.stringify(data)}\n\n`)
            }
            req.on("close", () => {
              if (!finished) {
                clientClosed = true
                state.metrics.wikiCompileAbortedCount += 1
              }
            })

            writeEvent("progress", {
              runId,
              datasetId,
              phase: "PLANNING",
              processedDocs: 0,
              totalDocs: 1,
              skippedDocs: 0,
              compiledPages: 2,
              preservedHumanPages: 0,
              progressPercent: 25,
              message: "Planning incremental Wiki graph...",
            })

            const schedule = (ms, fn) => {
              const t = setTimeout(() => {
                activeTimers.delete(t)
                fn()
              }, ms)
              activeTimers.add(t)
            }

            schedule(500, () => {
              writeEvent("progress", {
                runId,
                datasetId,
                phase: "SYNTHESIZING",
                processedDocs: 1,
                totalDocs: 1,
                skippedDocs: 0,
                compiledPages: 3,
                preservedHumanPages: 0,
                progressPercent: 65,
                message: "Synthesizing cross-linked Wiki pages...",
              })
            })

            schedule(1400, () => {
              if (clientClosed) return
              dataset.wikiRevision = (dataset.wikiRevision || 1) + 1
              dataset.wikiPageCount = 3
              dataset.updatedAt = Date.now()
              state.wikiPages["compiled-summary"] = {
                datasetId: "kb-wiki",
                wikiRevision: dataset.wikiRevision,
                slug: "compiled-summary",
                title: "Compiled Summary",
                aliases: ["Summary"],
                tags: ["compiled"],
                summary: "Freshly synthesized Wiki page completed without tab-switch cancellation",
                markdownBody:
                  "# Compiled Summary\n\nWiki compilation survived tab navigation cleanly and links back to [[architecture-overview]].\n",
                renderedMarkdown: "",
                humanEdited: false,
                conflicts: [],
                citations: [],
                sourceDocIds: ["doc-arch"],
                outboundLinks: ["architecture-overview"],
                backlinks: [],
                updatedAt: Date.now(),
                neighbors: [],
              }
              finished = true
              state.metrics.wikiCompileCompletedCount += 1
              writeEvent("done", {
                phase: "DONE",
                progressPercent: 100,
                result: {
                  runId,
                  datasetId,
                  compilerModel: "e2e-mock",
                  wikiRevision: dataset.wikiRevision,
                  pageCount: Object.keys(state.wikiPages).length,
                  processedDocCount: 1,
                  skippedDocCount: 0,
                  createdPageCount: 1,
                  updatedPageCount: 2,
                  preservedHumanPageCount: 0,
                  cancelled: false,
                  warnings: [],
                  mirrorSynced: false,
                },
              })
              res.end()
            })
            return
          }

          const wikiCancelMatch = sub.match(/^wiki\/([^/]+)\/cancel$/)
          if (wikiCancelMatch && method === "POST") {
            state.metrics.wikiCompileCancelCount += 1
            return sendJson(res, 200, {
              datasetId,
              runId: decodeURIComponent(wikiCancelMatch[1]),
              cancelled: true,
            })
          }

          // V2 Eval & Auto-Tune routes
          if (sub === "eval-dataset" && method === "GET") {
            return sendJson(res, 200, {
              datasetId,
              name: `${dataset.name} Golden Set`,
              version: "1.0",
              cases: [
                {
                  caseId: "eval-1",
                  query: "What is the circuit breaker cooldown?",
                  expectedDocIds: ["doc-arch"],
                  mustContain: ["30 seconds"],
                  difficulty: "medium",
                },
              ],
              updatedAt: state.now,
            })
          }
          if (sub === "auto-tune/last" && method === "GET") {
            return sendJson(res, 200, { datasetId, hasReport: false, report: null })
          }
          if (sub === "auto-tune/estimate" && method === "POST") {
            if (dataset.readOnly) {
              return sendJson(res, 400, { error: "Dataset is read-only" })
            }
            return sendJson(res, 200, {
              datasetId,
              datasetName: dataset.name,
              mode: "FAST_RETRIEVAL",
              useLlmJudge: false,
              caseCount: 1,
              documentCount: dataset.documentCount,
              variantCount: 4,
              reindexedVariantCount: 0,
              estimatedEmbeddingCalls: 0,
              estimatedLlmCalls: 0,
              estimatedJudgeCalls: 0,
              embeddingConfigured: false,
              rerankerConfigured: false,
              llmConfigured: true,
              restrictedToLexicalOnly: true,
              candidateVariantNames: ["baseline", "bm25-top6", "bm25-top8", "bm25-strict"],
              warnings: [],
            })
          }
          if (sub === "autotune/estimate" && method === "POST") {
            return sendJson(res, dataset.readOnly ? 400 : 200, {
              datasetId,
              readOnly: Boolean(dataset.readOnly),
            })
          }
        }

        return sendJson(res, 404, { error: `Unknown knowledge route: ${method} ${kbPath}` })
      }

      // ---- Static Compiled AI4J Studio Web Bundle ----
      if (method === "GET" || method === "HEAD") {
        return serveStatic(res, pathname)
      }

      return sendJson(res, 404, { error: `No handler for ${method} ${pathname}` })
    } catch (err) {
      return sendJson(res, 500, { error: err instanceof Error ? err.message : String(err) })
    }
  })

  const shutdown = () => {
    for (const timer of activeTimers) {
      clearTimeout(timer)
    }
    activeTimers.clear()
    for (const clientRes of sseClients) {
      try {
        clientRes.end()
      } catch {
        // ignore
      }
    }
    sseClients.clear()
    if (fixtures.ownedTmp) {
      try {
        fs.rmSync(fixtures.root, { recursive: true, force: true })
      } catch {
        // best-effort temp cleanup
      }
    }
    server.close(() => process.exit(0))
    setTimeout(() => process.exit(0), 1200).unref()
  }

  process.on("SIGINT", shutdown)
  process.on("SIGTERM", shutdown)

  server.listen(PORT, HOST, () => {
    const addr = server.address()
    const boundPort = typeof addr === "object" && addr ? addr.port : PORT
    const url = `http://${HOST}:${boundPort}`
    process.stdout.write(
      JSON.stringify({
        ready: true,
        url,
        port: boundPort,
        fixtures: {
          obsidianVault: fixtures.obsidianVault,
          plainDir: fixtures.plainDir,
          validMd: fixtures.validMd,
          unsupportedBin: fixtures.unsupportedBin,
          missingPath: fixtures.missingPath,
        },
      }) + "\n",
    )
  })
}

main()

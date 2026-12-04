import type { KnowledgeApiClient } from "./client/knowledgeClient.js"
import type { Ai4jBackendClient, BackendEvent, InitializeResult, SessionSnapshot } from "./client/types.js"

export interface FakeAppHarnessOptions {
  initialSessionId?: string
  clearSessionId?: string
  resumeSessions?: Record<string, SessionSnapshot>
}

export function makeFakeAppHarness(kbClient?: KnowledgeApiClient, opts: FakeAppHarnessOptions = {}) {
  const listeners = new Set<(ev: BackendEvent) => void>()
  const emit = (event: string, data: Record<string, unknown>) => {
    for (const l of listeners) l({ event, data })
  }
  const baseSession: SessionSnapshot = {
    sessionId: opts.initialSessionId ?? "sess-kb-1",
    workspace: process.cwd(),
    workspaceName: "ai4j-sdk",
    mode: "standard",
    busy: false,
    configured: true,
    provider: "openai",
    protocol: "chat",
    model: "gpt-4o",
    contextTokens: 1200,
    contextLimit: 128000,
    modifiedFiles: [],
    mcpServers: [],
    pendingApprovals: [],
  }
  const initResult: InitializeResult = {
    workspace: process.cwd(),
    workspaceName: "ai4j-sdk",
    configured: true,
    config: {
      configured: true,
      workspace: process.cwd(),
      provider: "openai",
      protocol: "chat",
      model: "gpt-4o",
      baseUrl: "http://127.0.0.1:4096/",
      apiKeyConfigured: true,
      apiKeyMasked: "sk-***",
      profiles: [],
      presets: [],
    },
    session: baseSession,
    presets: [],
  }
  const client: Ai4jBackendClient = {
    transportLabel: "Mock Daemon",
    knowledgeClient: kbClient,
    connect: async () => initResult,
    disconnect: async () => {},
    onEvent: (fn) => {
      listeners.add(fn)
      return () => listeners.delete(fn)
    },
    saveProvider: async () => ({ configured: true, config: initResult.config, session: baseSession }),
    fetchModels: async () => ({ url: "http://127.0.0.1/v1/models", count: 0, models: [], items: [] }),
    searchFiles: async () => [],
    listSessions: async () => [],
    resumeSession: async (sessionId: string) => ({
      session: opts.resumeSessions?.[sessionId] ?? { ...baseSession, sessionId },
      turns: [],
    }),
    deleteSession: async () => {},
    compactSession: async () => ({ beforeTokens: 0, afterTokens: 0, session: baseSession }),
    sendPrompt: async () => ({ accepted: true }),
    abort: async () => ({ aborted: true }),
    setMode: async () => baseSession,
    approve: async () => {},
    clearSession: async () => ({ ...baseSession, sessionId: opts.clearSessionId ?? "" }),
  }
  return { client, emit, initResult, baseSession }
}

export function makeFakeKnowledgeHttpFetch() {
  const calls: Array<{ method: string; url: string; body?: string }> = []
  const fakeFetch = (async (input: string | URL | Request, init?: RequestInit) => {
    const url = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url
    const method = init?.method ?? "GET"
    calls.push({ method, url, body: typeof init?.body === "string" ? init.body : undefined })

    if (url.endsWith("/api/knowledge/datasets") && method === "GET") {
      return new Response(
        JSON.stringify({
          datasets: [
            {
              id: "kb-1",
              name: "Docs",
              scope: "WORKSPACE",
              sourceType: "LINKED_FOLDER",
              dirtyCount: 1,
              documentCount: 2,
              chunkCount: 8,
              vectorCount: 0,
            },
          ],
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      )
    }
    if (url.includes("/api/knowledge/datasets/kb-1/sync?stream=true")) {
      const enc = new TextEncoder()
      const stream = new ReadableStream<Uint8Array>({
        start(controller) {
          controller.enqueue(
            enc.encode(
              `event: progress\ndata: ${JSON.stringify({ datasetId: "kb-1", operation: "sync", stage: "indexing", current: 1, total: 2, currentItem: "a.md" })}\n\n`,
            ),
          )
          controller.enqueue(
            enc.encode(
              `event: done\ndata: ${JSON.stringify({ datasetId: "kb-1", indexedCount: 2, deletedCount: 0, unchangedCount: 1, skippedCount: 0 })}\n\n`,
            ),
          )
          controller.close()
        },
      })
      return new Response(stream, {
        status: 200,
        headers: { "Content-Type": "text/event-stream; charset=UTF-8" },
      })
    }
    if (url.includes("/api/knowledge/datasets/bad-sse/sync?stream=true")) {
      const enc = new TextEncoder()
      const stream = new ReadableStream<Uint8Array>({
        start(controller) {
          controller.enqueue(enc.encode(`event: error\ndata: ${JSON.stringify({ error: "Disk full" })}\n\n`))
          controller.close()
        },
      })
      return new Response(stream, { status: 200, headers: { "Content-Type": "text/event-stream" } })
    }
    if (url.endsWith("/api/knowledge/sessions/sess-1/mount") && method === "PUT") {
      return new Response(
        JSON.stringify({ sessionId: "sess-1", mountedDatasetIds: ["kb-1"], retrievalMode: "PRE_RETRIEVE" }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      )
    }
    return new Response(JSON.stringify({ error: "Not found" }), { status: 404 })
  }) as typeof fetch
  return { calls, fakeFetch }
}

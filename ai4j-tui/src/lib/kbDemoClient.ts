import type {
  CreateKnowledgeDatasetRequest,
  KnowledgeApiClient,
  KnowledgeDatasetView,
  KnowledgeDocumentSummary,
  KnowledgePresetItem,
  KnowledgeSearchRequest,
  KnowledgeSearchResponse,
  KnowledgeSessionMount,
  KnowledgeSyncStatus,
  ReindexKnowledgeResult,
  SyncKnowledgeResult,
  UploadKnowledgeDocumentRequest,
} from "../client/knowledgeClient.js"
import { isDatasetReadOnly, normalizeSessionKey } from "./kbFormat.js"

const DEMO_DATASETS: KnowledgeDatasetView[] = [
  {
    id: "personal-notes",
    name: "Personal Notes",
    scope: "PERSONAL",
    sourceType: "UPLOAD",
    dirtyCount: 0,
    documentCount: 4,
    chunkCount: 28,
    vectorCount: 0,
    totalChars: 14200,
    hasWiki: false,
    wikiRevision: 0,
    wikiPageCount: 0,
    obsidianVault: false,
    autoMountWorkspace: false,
    recommendedStrategy: "DIRECT_CONTEXT",
    effectiveRetrievalMode: "LEXICAL_ONLY",
    profile: { preset: "AUTO_ROUTING", chunker: "AUTO_ROUTING", topK: 5, retrievalMode: "HYBRID" },
  },
  {
    id: "project-docs",
    name: "Architecture Docs",
    scope: "WORKSPACE",
    sourceType: "LINKED_FOLDER",
    linkedFolderPath: "docs/architecture",
    dirtyCount: 2,
    documentCount: 12,
    chunkCount: 94,
    vectorCount: 94,
    totalChars: 42800,
    hasWiki: true,
    wikiRevision: 3,
    wikiPageCount: 3,
    obsidianVault: true,
    wikiMirrorDir: "docs/architecture-docs-wiki",
    autoMountWorkspace: true,
    recommendedStrategy: "WIKI_INDEX",
    effectiveRetrievalMode: "HYBRID",
    profile: {
      preset: "TECH_DOC",
      chunker: "PARENT_CHILD",
      topK: 6,
      retrievalMode: "HYBRID",
      enableReranker: true,
    },
  },
  {
    id: "corp-wiki",
    name: "Enterprise Shared Wiki",
    scope: "REMOTE",
    sourceType: "REMOTE",
    readOnly: true,
    dirtyCount: 0,
    documentCount: 148,
    chunkCount: 0,
    vectorCount: 0,
    effectiveRetrievalMode: "REMOTE",
    remote: { endpointUrl: "https://rag.internal/api/rag", remoteDataset: "corp-wiki", readOnly: true },
  },
]

const DEMO_DOCS: Record<string, KnowledgeDocumentSummary[]> = {
  "personal-notes": [
    { documentId: "doc-1", sourceName: "jvm-tuning.md", title: "JVM Tuning", chunkCount: 12 },
    { documentId: "doc-2", sourceName: "rag-checklist.md", title: "RAG Checklist", chunkCount: 16 },
  ],
  "project-docs": [
    { documentId: "doc-3", sourceName: "rag-pipeline.md", title: "RAG Pipeline", chunkCount: 42 },
    { documentId: "doc-4", sourceName: "daemon-rpc.md", title: "Daemon RPC", chunkCount: 52 },
  ],
}

export function createDemoKnowledgeClient(): KnowledgeApiClient {
  let datasets = DEMO_DATASETS.map((d) => ({ ...d }))
  const mounts = new Map<string, KnowledgeSessionMount>()
  return {
    listPresets: async (): Promise<KnowledgePresetItem[]> => [],
    listDatasets: async (scope) =>
      scope ? datasets.filter((d) => d.scope === scope) : datasets.map((d) => ({ ...d })),
    getDataset: async (id) => {
      const found = datasets.find((d) => d.id === id)
      if (!found) throw new Error(`Dataset not found: ${id}`)
      return { ...found }
    },
    createDataset: async (req: CreateKnowledgeDatasetRequest) => {
      const created: KnowledgeDatasetView = {
        id: req.id || `kb-${Date.now().toString(36)}`,
        name: req.name,
        scope: req.scope ?? "PERSONAL",
        sourceType: req.sourceType ?? "UPLOAD",
        linkedFolderPath: req.linkedFolderPath,
        readOnly: req.readOnly,
        dirtyCount: 0,
        documentCount: 0,
        chunkCount: 0,
        vectorCount: 0,
        effectiveRetrievalMode: "LEXICAL_ONLY",
        profile: req.profile ?? { preset: req.preset ?? "AUTO_ROUTING", topK: 5 },
      }
      datasets = [...datasets, created]
      return created
    },
    deleteDataset: async (datasetId: string) => {
      const exists = datasets.some((d) => d.id === datasetId)
      if (!exists) return { datasetId, deleted: false }
      datasets = datasets.filter((d) => d.id !== datasetId)
      for (const [key, m] of mounts.entries()) {
        if (m.mountedDatasetIds.includes(datasetId)) {
          mounts.set(key, {
            ...m,
            mountedDatasetIds: m.mountedDatasetIds.filter((id) => id !== datasetId),
          })
        }
      }
      return { datasetId, deleted: true }
    },
    listDocuments: async (datasetId) => DEMO_DOCS[datasetId] ?? [],
    uploadDocument: async (datasetId: string, req: UploadKnowledgeDocumentRequest) => {
      const ds = datasets.find((d) => d.id === datasetId)
      if (!ds) throw new Error(`Dataset not found: ${datasetId}`)
      if (isDatasetReadOnly(ds)) throw new Error(`Dataset is read-only: ${datasetId}`)
      ds.documentCount += 1
      return { documentId: `doc-${Date.now().toString(36)}`, fileName: req.fileName }
    },
    getSyncStatus: async (datasetId): Promise<KnowledgeSyncStatus> => ({
      datasetId,
      dirtyCount: datasets.find((d) => d.id === datasetId)?.dirtyCount ?? 0,
      addedCount: 0,
      modifiedCount: 0,
      deletedCount: 0,
      unchangedCount: 0,
      skippedCount: 0,
      added: [],
      modified: [],
      deleted: [],
    }),
    syncDataset: async (datasetId, onProgress): Promise<SyncKnowledgeResult> => {
      const ds = datasets.find((d) => d.id === datasetId)
      if (!ds) throw new Error(`Dataset not found: ${datasetId}`)
      if (isDatasetReadOnly(ds)) throw new Error(`Dataset is read-only: ${datasetId}`)
      const count = Math.max(1, ds.dirtyCount)
      onProgress?.({
        datasetId,
        operation: "sync",
        stage: "indexing",
        current: count,
        total: count,
        currentItem: "rag-pipeline.md",
      })
      ds.dirtyCount = 0
      return { datasetId, indexedCount: count, deletedCount: 0, unchangedCount: ds.documentCount, skippedCount: 0 }
    },
    reindexDataset: async (datasetId, onProgress): Promise<ReindexKnowledgeResult> => {
      const ds = datasets.find((d) => d.id === datasetId)
      if (!ds) throw new Error(`Dataset not found: ${datasetId}`)
      if (isDatasetReadOnly(ds)) throw new Error(`Dataset is read-only: ${datasetId}`)
      const total = Math.max(1, ds.documentCount)
      onProgress?.({
        datasetId,
        operation: "reindex",
        stage: "reindexing",
        current: total,
        total,
        message: "Shadow rebuild complete",
      })
      ds.reindexRequired = false
      ds.vectorCount = Math.max(ds.vectorCount, ds.chunkCount)
      return {
        datasetId,
        documentCount: ds.documentCount,
        chunkCount: ds.chunkCount,
        hasVectors: ds.vectorCount > 0,
        reindexRequired: false,
      }
    },
    search: async (req: KnowledgeSearchRequest): Promise<KnowledgeSearchResponse> => ({
      query: req.query,
      searchedDatasetIds: req.datasetIds ?? datasets.map((d) => d.id),
      degradedToLexical: false,
      elapsedMs: 18,
      hits: [
        {
          citationId: "S1",
          datasetId: "project-docs",
          datasetName: "Architecture Docs",
          scope: "WORKSPACE",
          documentId: "doc-3",
          sourceName: "rag-pipeline.md",
          sectionTitle: "Hybrid Retrieval",
          score: 0.91,
          retrieverSource: "hybrid",
          displayContent: `Matched "${req.query}" via LocalBM25 + Hybrid vector fusion with shadow atomic swap.`,
        },
      ],
    }),
    getSessionMount: async (sessionId) => {
      const key = normalizeSessionKey(sessionId)
      const found = mounts.get(key) ?? (key !== "_default" ? mounts.get("_default") : undefined)
      if (!found) {
        return {
          sessionId: key,
          mountedDatasetIds: [],
          retrievalMode: "TOOL_AUTO",
        }
      }
      return {
        ...found,
        sessionId: key,
        mountedDatasetIds: [...found.mountedDatasetIds],
      }
    },
    setSessionMount: async (sessionId, mountedDatasetIds, retrievalMode = "TOOL_AUTO") => {
      const key = normalizeSessionKey(sessionId)
      const next: KnowledgeSessionMount = {
        sessionId: key,
        mountedDatasetIds: [...mountedDatasetIds],
        retrievalMode,
        updatedAt: Date.now(),
      }
      mounts.set(key, next)
      return { ...next, mountedDatasetIds: [...next.mountedDatasetIds] }
    },
  }
}

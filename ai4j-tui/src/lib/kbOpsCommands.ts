import type {
  KnowledgeApiClient,
  KnowledgeDatasetView,
  KnowledgeSessionMount,
} from "../client/knowledgeClient.js"
import {
  formatDatasetV3Badges,
  formatPipelineChain,
  isDatasetReadOnly,
  resolveDatasetByRef,
} from "./kbFormat.js"

export interface KbOpsExecContext {
  client: KnowledgeApiClient
  sessionId?: string | null
  datasets: KnowledgeDatasetView[]
  mount: KnowledgeSessionMount
}

export interface KbOpsExecResult {
  ok: boolean
  message: string
  datasets?: KnowledgeDatasetView[]
  mount?: KnowledgeSessionMount
  lines?: string[]
}

export async function executeKbInspect(
  datasetRef: string | undefined,
  ctx: KbOpsExecContext,
): Promise<KbOpsExecResult> {
  const { datasets, mount } = ctx
  let target: KnowledgeDatasetView | null = null
  if (datasetRef) {
    target = resolveDatasetByRef(datasets, datasetRef)
    if (!target) {
      const available = datasets.map((d) => d.id).slice(0, 5).join(", ")
      return {
        ok: false,
        message: `Knowledge dataset not found: "${datasetRef}"${available ? ` (available: ${available})` : ""}`,
      }
    }
  } else {
    const firstMounted = mount.mountedDatasetIds
      .map((id) => datasets.find((d) => d.id === id))
      .find((d): d is KnowledgeDatasetView => Boolean(d))
    target = firstMounted ?? (datasets.length === 1 ? datasets[0] : null)
    if (!target) {
      const available = datasets.map((d) => d.id).slice(0, 5).join(", ")
      return {
        ok: false,
        message: `Usage: /kb inspect <dataset-id-or-name>${available ? ` (available: ${available})` : ""}`,
      }
    }
  }

  const detail = await ctx.client.getDataset(target.id).catch(() => target!)
  const docs =
    detail.scope === "REMOTE"
      ? []
      : await ctx.client.listDocuments(detail.id).catch(() => [])
  const badges = formatDatasetV3Badges(detail)
  if (detail.reindexRequired) badges.push("reindexRequired")
  if (isDatasetReadOnly(detail)) badges.push("readOnly")

  const lines: string[] = [
    `Dataset: ${detail.name} (${detail.id}) · scope=${detail.scope} · source=${detail.sourceType}`,
    `Badges: ${badges.join(" · ")}`,
    `Pipeline: ${formatPipelineChain(detail)}`,
    `Counts: ${detail.documentCount} docs · ${detail.chunkCount} chunks · ${detail.vectorCount} vectors · ${detail.dirtyCount} dirty${detail.totalChars != null ? ` · ${detail.totalChars} chars` : ""}`,
  ]
  if (detail.linkedFolderPath) {
    lines.push(`Linked folder: ${detail.linkedFolderPath}`)
  } else if (detail.remote?.endpointUrl) {
    lines.push(`Remote endpoint: ${detail.remote.endpointUrl}`)
  }
  if (detail.wikiMirrorDir) {
    lines.push(`Wiki mirror: ${detail.wikiMirrorDir}`)
  }
  if (docs.length > 0) {
    const preview = docs
      .slice(0, 4)
      .map((d) => `${d.sourceName || d.title || d.documentId} (${d.chunkCount}c)`)
      .join(", ")
    lines.push(`Documents (${docs.length}): ${preview}${docs.length > 4 ? ` +${docs.length - 4} more` : ""}`)
  }

  return {
    ok: true,
    message: `KB Inspect "${detail.name}" (${detail.id}): ${detail.documentCount}d/${detail.chunkCount}c · ${badges.join(" · ")}`,
    lines,
    datasets,
  }
}

export async function executeKbDelete(
  datasetRef: string,
  ctx: KbOpsExecContext,
): Promise<KbOpsExecResult> {
  const { datasets, mount } = ctx
  const target = resolveDatasetByRef(datasets, datasetRef)
  if (!target) {
    const available = datasets.map((d) => d.id).slice(0, 5).join(", ")
    return {
      ok: false,
      message: `Knowledge dataset not found: "${datasetRef}"${available ? ` (available: ${available})` : ""}`,
    }
  }
  if (!ctx.client.deleteDataset) {
    return {
      ok: false,
      message: `Delete is not supported by the current knowledge client for "${target.name}" (${target.id}).`,
    }
  }
  const res = await ctx.client.deleteDataset(target.id)
  if (!res.deleted) {
    return {
      ok: false,
      message: `Dataset "${target.name}" (${target.id}) could not be deleted (not found on server).`,
    }
  }

  let nextMount: KnowledgeSessionMount | undefined
  if (mount.mountedDatasetIds.includes(target.id)) {
    const remaining = mount.mountedDatasetIds.filter((id) => id !== target.id)
    nextMount = await ctx.client
      .setSessionMount(ctx.sessionId, remaining, mount.retrievalMode)
      .catch(() => ({ ...mount, mountedDatasetIds: remaining }))
  }
  const refreshed = await ctx.client
    .listDatasets()
    .catch(() => datasets.filter((d) => d.id !== target.id))
  const actionVerb =
    target.scope === "REMOTE" ? "Removed remote KB registration" : "Deleted knowledge dataset"
  return {
    ok: true,
    message: `${actionVerb} "${target.name}" (${target.id})`,
    datasets: refreshed,
    ...(nextMount ? { mount: nextMount } : {}),
  }
}

export interface KbPaletteOption {
  name: string
  description: string
  value: string
}

export function buildKbSecondaryPaletteOptions(): KbPaletteOption[] {
  return [
    {
      name: "Knowledge Wiki (INDEX & Pages)",
      description: "Browse compiled Knowledge Wiki pages, compile estimates & Obsidian mirror (/kb wiki)",
      value: "kb:/kb wiki",
    },
    {
      name: "Knowledge Models & Semantic Upgrade",
      description: "Discover reusable Chat Providers & local Ollama embedding models (/kb models)",
      value: "kb:/kb models",
    },
    {
      name: "Knowledge AI Auto-Tune",
      description: "Benchmark FAST_RETRIEVAL / DEEP_PIPELINE variants with cost estimate (/kb tune)",
      value: "kb:/kb tune",
    },
    {
      name: "Knowledge Session Distill",
      description: "Extract Q&A cards with OFFICIAL_DOC conflict review & Wiki merge (/kb distill)",
      value: "kb:/kb distill",
    },
    {
      name: "Knowledge MCP Server (7 Read-Only Tools)",
      description: "Inspect loopback MCP endpoint & copy Claude/Codex/Cursor HTTP/Stdio configs (/kb mcp)",
      value: "kb:/kb mcp",
    },
  ]
}

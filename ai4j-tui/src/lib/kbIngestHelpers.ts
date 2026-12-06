import { existsSync, readFileSync, statSync } from "node:fs"
import { basename, isAbsolute, resolve } from "node:path"
import type {
  KnowledgeApiClient,
  KnowledgeDatasetView,
  KnowledgeProgressEvent,
  KnowledgeSessionMount,
} from "../client/knowledgeClient.js"
import { isDatasetReadOnly, resolveDatasetByRef, type KbProgressState } from "./kbFormat.js"

export const MAX_UPLOAD_FILE_BYTES = 20 * 1024 * 1024

export function isBinaryDocument(filePath: string): boolean {
  const lower = filePath.toLowerCase()
  return (
    lower.endsWith(".pdf") ||
    lower.endsWith(".docx") ||
    lower.endsWith(".pptx") ||
    lower.endsWith(".xlsx") ||
    lower.endsWith(".png") ||
    lower.endsWith(".jpg") ||
    lower.endsWith(".jpeg") ||
    lower.endsWith(".webp") ||
    lower.endsWith(".gif") ||
    lower.endsWith(".bmp")
  )
}

export function progressFromEvent(
  datasetLabel: string,
  ev: KnowledgeProgressEvent,
  defaultOperation = "sync",
): KbProgressState {
  return {
    operation: ev.operation || defaultOperation,
    datasetLabel,
    stage: ev.stage || "indexing",
    current: ev.current ?? 0,
    total: ev.total ?? 0,
    item: ev.currentItem ?? undefined,
    message: ev.message ?? undefined,
  }
}

function normalizeComparablePath(rawPath: string, workspacePath: string): string {
  const resolved = isAbsolute(rawPath) ? resolve(rawPath) : resolve(workspacePath, rawPath)
  const stripped = resolved.replace(/[\\/]+$/, "") || resolved
  return process.platform === "win32" ? stripped.toLowerCase() : stripped
}

function getEffectivePreset(ds: KnowledgeDatasetView): string {
  return (ds.profile?.preset ?? ds.indexedProfile?.preset ?? "").trim().toUpperCase()
}

export interface KbIngestExecContext {
  client: KnowledgeApiClient
  workspacePath: string
  datasets: KnowledgeDatasetView[]
  mount: KnowledgeSessionMount
  onProgress?: (state: KbProgressState | null) => void
}

export interface KbIngestExecResult {
  ok: boolean
  message: string
  datasets?: KnowledgeDatasetView[]
  lines?: string[]
}

export async function executeKbReindex(
  datasetRef: string | undefined,
  ctx: KbIngestExecContext,
): Promise<KbIngestExecResult> {
  const { datasets } = ctx
  const targets: KnowledgeDatasetView[] = []
  if (datasetRef) {
    const ds = resolveDatasetByRef(datasets, datasetRef)
    if (!ds) {
      return { ok: false, message: `Knowledge dataset not found: "${datasetRef}"` }
    }
    if (isDatasetReadOnly(ds)) {
      return {
        ok: false,
        message: `Read-only remote dataset "${ds.name}" cannot be reindexed locally.`,
      }
    }
    targets.push(ds)
  } else {
    const requiring = datasets.filter((d) => !isDatasetReadOnly(d) && d.reindexRequired === true)
    if (requiring.length === 0) {
      return {
        ok: true,
        message: "No datasets currently require reindexing. Specify `/kb reindex <dataset>` to force shadow rebuild.",
        datasets,
      }
    }
    targets.push(...requiring)
  }

  let totalDocs = 0
  let totalChunks = 0
  const lines: string[] = []
  try {
    for (const ds of targets) {
      ctx.onProgress?.({
        operation: "reindex",
        datasetLabel: ds.name,
        stage: "reindexing",
        current: 0,
        total: Math.max(1, ds.documentCount),
        message: "Shadow rebuilding index...",
      })
      const res = await ctx.client.reindexDataset(ds.id, (ev) => {
        ctx.onProgress?.(progressFromEvent(ds.name, ev, "reindex"))
      })
      const docCount = res.documentCount ?? ds.documentCount
      const chunkCount = res.chunkCount ?? ds.chunkCount
      totalDocs += docCount
      totalChunks += chunkCount
      lines.push(
        `${ds.name} (${ds.id}): ${docCount} docs · ${chunkCount} chunks${res.hasVectors ? " · vectors ready" : ""}`,
      )
    }
  } finally {
    ctx.onProgress?.(null)
  }

  const refreshed = await ctx.client.listDatasets().catch(() => datasets)
  const label = targets.length === 1 ? `"${targets[0].name}"` : `${targets.length} dataset(s)`
  return {
    ok: true,
    message: `Reindexed ${label}: ${totalDocs} docs, ${totalChunks} chunks`,
    datasets: refreshed,
    lines,
  }
}

export async function executeKbAdd(
  parsed: { path: string; datasetRef?: string; preset?: string },
  ctx: KbIngestExecContext,
): Promise<KbIngestExecResult> {
  const { datasets, mount } = ctx
  const absPath = isAbsolute(parsed.path) ? resolve(parsed.path) : resolve(ctx.workspacePath, parsed.path)
  if (!existsSync(absPath)) {
    return { ok: false, message: `Path not found: ${parsed.path}` }
  }
  const st = statSync(absPath)
  const existingTarget = parsed.datasetRef ? resolveDatasetByRef(datasets, parsed.datasetRef) : null
  if (existingTarget && isDatasetReadOnly(existingTarget)) {
    return {
      ok: false,
      message: `Dataset "${existingTarget.name}" is read-only (remote shared knowledge base); write blocked.`,
    }
  }

  if (st.isDirectory()) {
    if (existingTarget) {
      const existingLinked = existingTarget.linkedFolderPath?.trim()
      if (existingTarget.sourceType !== "LINKED_FOLDER" || !existingLinked) {
        return {
          ok: false,
          message: `Cannot link directory "${parsed.path}" into existing ${existingTarget.sourceType} dataset "${existingTarget.name}" (${existingTarget.id}); omit --dataset or specify a new dataset name.`,
        }
      }
      const existingNorm = normalizeComparablePath(existingLinked, ctx.workspacePath)
      const targetNorm = normalizeComparablePath(absPath, ctx.workspacePath)
      if (existingNorm !== targetNorm) {
        return {
          ok: false,
          message: `Dataset "${existingTarget.name}" (${existingTarget.id}) is already linked to "${existingLinked}", not "${parsed.path}"; omit --dataset or specify a new dataset name.`,
        }
      }
      const existingPreset = getEffectivePreset(existingTarget)
      if (parsed.preset && existingPreset !== parsed.preset) {
        return {
          ok: false,
          message: `Dataset "${existingTarget.name}" (${existingTarget.id}) already uses preset ${existingPreset || "custom"} (requested ${parsed.preset}); omit --preset to sync it or specify a new dataset name.`,
        }
      }
    }
    const dsName = existingTarget?.name ?? parsed.datasetRef ?? (basename(absPath) || "linked-docs")
    ctx.onProgress?.({
      operation: "add",
      datasetLabel: dsName,
      stage: "preparing",
      current: 0,
      total: 1,
      item: absPath,
    })
    try {
      const targetDs =
        existingTarget ??
        (await ctx.client.createDataset({
          name: dsName,
          scope: "WORKSPACE",
          sourceType: "LINKED_FOLDER",
          linkedFolderPath: absPath,
          preset: parsed.preset,
        }))
      const syncRes = await ctx.client.syncDataset(targetDs.id, (ev) => {
        ctx.onProgress?.(progressFromEvent(targetDs.name, ev))
      })
      const refreshed = await ctx.client.listDatasets().catch(() => datasets)
      return {
        ok: true,
        message: existingTarget
          ? `Synced linked folder "${targetDs.name}" (${syncRes.indexedCount ?? 0} docs indexed)`
          : `Linked & indexed "${targetDs.name}" (${syncRes.indexedCount ?? 0} docs indexed)`,
        datasets: refreshed,
      }
    } finally {
      ctx.onProgress?.(null)
    }
  }

  // Single file ingestion: enforce 20 MiB cap BEFORE reading into memory
  const fileName = basename(absPath)
  if (st.size > MAX_UPLOAD_FILE_BYTES) {
    const sizeMiB = (st.size / (1024 * 1024)).toFixed(1)
    return {
      ok: false,
      message: `File "${fileName}" (${sizeMiB} MiB) exceeds the 20 MiB single-file upload limit.`,
    }
  }

  let targetDs = existingTarget
  let reusedExisting = Boolean(existingTarget)
  if (!targetDs && parsed.datasetRef) {
    targetDs = await ctx.client.createDataset({
      name: parsed.datasetRef,
      scope: "PERSONAL",
      sourceType: "UPLOAD",
      preset: parsed.preset,
    })
    reusedExisting = false
  } else if (!targetDs) {
    const mountedTargets = mount.mountedDatasetIds
      .map((id) => datasets.find((d) => d.id === id))
      .filter((d): d is KnowledgeDatasetView => Boolean(d))
    if (mountedTargets.length > 0) {
      const writableMounted = mountedTargets.find((d) => !isDatasetReadOnly(d))
      if (!writableMounted) {
        return {
          ok: false,
          message: `Mounted dataset "${mountedTargets[0].name}" is read-only (remote shared); specify --dataset <local-id> to ingest.`,
        }
      }
      targetDs = writableMounted
      reusedExisting = true
    } else {
      const existingUpload = datasets.find((d) => !isDatasetReadOnly(d) && d.sourceType === "UPLOAD")
      if (existingUpload) {
        targetDs = existingUpload
        reusedExisting = true
      } else {
        targetDs = await ctx.client.createDataset({
          name: "Local Notes",
          scope: "PERSONAL",
          sourceType: "UPLOAD",
          preset: parsed.preset,
        })
        reusedExisting = false
      }
    }
  }

  if (reusedExisting && parsed.preset) {
    const existingPreset = getEffectivePreset(targetDs)
    if (existingPreset !== parsed.preset) {
      return {
        ok: false,
        message: `Dataset "${targetDs.name}" (${targetDs.id}) already uses preset ${existingPreset || "custom"} (requested ${parsed.preset}); omit --preset to upload into it or specify a new --dataset <name>.`,
      }
    }
  }

  ctx.onProgress?.({
    operation: "add",
    datasetLabel: targetDs.name,
    stage: "indexing",
    current: 1,
    total: 2,
    item: fileName,
  })
  try {
    const buf = readFileSync(absPath)
    const binary = isBinaryDocument(absPath)
    await ctx.client.uploadDocument(targetDs.id, {
      fileName,
      title: fileName,
      ...(binary ? { contentBase64: buf.toString("base64") } : { content: buf.toString("utf8") }),
    })
    ctx.onProgress?.({
      operation: "add",
      datasetLabel: targetDs.name,
      stage: "completed",
      current: 2,
      total: 2,
      item: fileName,
    })
    const refreshed = await ctx.client.listDatasets().catch(() => datasets)
    return {
      ok: true,
      message: `Ingested "${fileName}" into "${targetDs.name}"`,
      datasets: refreshed,
    }
  } finally {
    ctx.onProgress?.(null)
  }
}

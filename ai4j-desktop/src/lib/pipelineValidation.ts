import type { RagPipelineProfile } from "../types/knowledge"

export const PIPELINE_PREVIEW_DEBOUNCE_MS = 300

export interface PipelineNumericDrafts {
  chunkSize: string
  chunkOverlap: string
  topK: string
  searchTopK: string
}

export function buildPipelineNumericDrafts(profile: RagPipelineProfile): PipelineNumericDrafts {
  return {
    chunkSize: String(profile.chunkSize ?? 1000),
    chunkOverlap: String(profile.chunkOverlap ?? 150),
    topK: String(profile.topK ?? 5),
    searchTopK: String(profile.searchTopK ?? 20),
  }
}

export function validatePipelineNumericInput(
  field: keyof PipelineNumericDrafts,
  raw: string,
  currentProfile: RagPipelineProfile,
): { valid: boolean; value?: number; errorKind?: "range" | "overlap"; min: number; max: number } {
  const bounds: Record<keyof PipelineNumericDrafts, { min: number; max: number }> = {
    chunkSize: { min: 100, max: 8000 },
    chunkOverlap: { min: 0, max: 2000 },
    topK: { min: 1, max: 30 },
    searchTopK: { min: 5, max: 100 },
  }
  const { min, max } = bounds[field]
  const trimmed = raw.trim()
  if (!/^\d+$/.test(trimmed)) {
    return { valid: false, errorKind: "range", min, max }
  }
  const parsed = Number(trimmed)
  if (!Number.isFinite(parsed) || parsed < min || parsed > max) {
    return { valid: false, errorKind: "range", min, max }
  }
  if (field === "chunkOverlap") {
    const size = currentProfile.chunkSize ?? 1000
    if (parsed >= size) {
      return { valid: false, errorKind: "overlap", min, max: Math.min(max, Math.max(0, size - 1)) }
    }
  }
  return { valid: true, value: Math.floor(parsed), min, max }
}

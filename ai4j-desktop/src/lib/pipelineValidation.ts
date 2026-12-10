import type { RagPipelineProfile } from "../types/knowledge"

export const PIPELINE_PREVIEW_DEBOUNCE_MS = 300
export type PipelineNumericDrafts = Record<"chunkSize" | "chunkOverlap" | "topK" | "searchTopK", string>

const PIPELINE_BOUNDS: Record<keyof PipelineNumericDrafts, { min: number; max: number }> = {
  chunkSize: { min: 100, max: 8000 }, chunkOverlap: { min: 0, max: 2000 },
  topK: { min: 1, max: 30 }, searchTopK: { min: 5, max: 100 },
}

export const buildPipelineNumericDrafts = (profile: RagPipelineProfile): PipelineNumericDrafts => ({
  chunkSize: String(profile.chunkSize ?? 1000),
  chunkOverlap: String(profile.chunkOverlap ?? 150),
  topK: String(profile.topK ?? 5),
  searchTopK: String(profile.searchTopK ?? 20),
})

export function validatePipelineNumericInput(
  field: keyof PipelineNumericDrafts, raw: string, currentProfile: RagPipelineProfile,
): { valid: boolean; value?: number; errorKind?: "range" | "overlap"; min: number; max: number } {
  const { min, max } = PIPELINE_BOUNDS[field]
  const trimmed = raw.trim()
  const parsed = /^\d+$/.test(trimmed) ? Number(trimmed) : Number.NaN
  if (!Number.isFinite(parsed) || parsed < min || parsed > max) return { valid: false, errorKind: "range", min, max }
  if (field === "chunkOverlap") {
    const size = currentProfile.chunkSize ?? 1000
    if (parsed >= size) return { valid: false, errorKind: "overlap", min, max: Math.min(max, Math.max(0, size - 1)) }
  }
  return { valid: true, value: Math.floor(parsed), min, max }
}

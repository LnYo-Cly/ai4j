export type SurfaceOverlapConfidence = "high" | "medium" | "low"
export type SurfaceOverlapSource = "worktree_dirty" | "submit_bundle" | "branch_diff" | "active_plan" | "token_hint" | string

export interface SurfaceOverlapAdvisory {
  taskId: string; title?: string | null; status?: string | null; nodeId?: string | null
  targetTaskId: string; targetTitle?: string | null; targetStatus?: string | null; targetNodeId?: string | null
  paths: string[]; confidence: SurfaceOverlapConfidence; source: SurfaceOverlapSource
  tokenOverlapScore?: number; projectId?: string
}

export interface SurfaceOverlapReport {
  overlaps: SurfaceOverlapAdvisory[]; truncated: boolean; candidateCount: number; cap: number
}

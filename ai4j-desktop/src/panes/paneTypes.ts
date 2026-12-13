export type PaneKind =
  | "chat"
  | "worker"
  | "diff"
  | "deliverable"
  | "archive"
  | "knowledge"
  | "fleet"
  | "fleet-topology"
  | "docsync"
  | "duty"
  | "sandbox-plugin"
  | "settings"
  | "needs-you"
  | "memory"
  | "trajectory"

export interface PaneDescriptor {
  id: string
  kind: PaneKind
  title: string
  closable: boolean
  sessionId?: string | null
  workspacePath?: string | null
  resourceId?: string | null
  pluginId?: string | null
  meta?: Record<string, unknown>
}

export interface OpenPaneInput {
  id: string
  kind: PaneKind
  title: string
  closable?: boolean
  sessionId?: string | null
  workspacePath?: string | null
  resourceId?: string | null
  pluginId?: string | null
  meta?: Record<string, unknown>
}

export interface OpenPaneOptions {
  split?: boolean
  focus?: boolean
}

export interface PaneStreamPayload {
  paneId: string
  sessionId: string | null
  revision: number
  text: string
  status: "idle" | "streaming" | "done" | "error"
  updatedAtMs: number
  meta?: Record<string, unknown>
}

export interface SplitLayoutSnapshot {
  tabs: ReadonlyArray<PaneDescriptor>
  activePaneId: string
  splitPaneId: string | null
  splitRatio: number
  layoutVersion: number
}

export const PRIMARY_CHAT_PANE_ID = "chat"
export const DEFAULT_SPLIT_RATIO = 0.56
export const MIN_SPLIT_RATIO = 0.32
export const MAX_SPLIT_RATIO = 0.72
export const PANE_SPLIT_RATIO_STORAGE_KEY = "ai4j:panes:splitRatio:v1"

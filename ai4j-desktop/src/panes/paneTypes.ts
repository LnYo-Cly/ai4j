export type PaneKind =
  | "chat"
  | "worker"
  | "diff"
  | "deliverable"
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

export const VALID_PANE_KINDS: ReadonlySet<PaneKind> = new Set<PaneKind>([
  "chat",
  "worker",
  "diff",
  "deliverable",
  "knowledge",
  "fleet",
  "fleet-topology",
  "docsync",
  "duty",
  "sandbox-plugin",
  "settings",
  "needs-you",
  "memory",
  "trajectory",
])

export function isValidPaneKind(kind: unknown): kind is PaneKind {
  return typeof kind === "string" && VALID_PANE_KINDS.has(kind as PaneKind)
}

export function isPrimaryNavPane(
  pane: Pick<PaneDescriptor, "kind" | "meta"> | null | undefined,
): boolean {
  if (!pane) return false
  return (
    pane.kind === "needs-you" ||
    pane.kind === "knowledge" ||
    pane.kind === "fleet" ||
    pane.kind === "memory" ||
    (pane.kind === "sandbox-plugin" && pane.meta?.slotId !== "conversation.view")
  )
}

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
export const PANE_LAYOUT_STORAGE_KEY = "ai4j:panes:layout:v1"

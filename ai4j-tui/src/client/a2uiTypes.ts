/**
 * A2UI v1.0 wire protocol and Studio SurfaceStore types for OpenTUI.
 */

export const A2UI_VERSION_V1 = "1.0" as const
export const A2UI_BASIC_CATALOG_ID = "https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json"
export const A2UI_STUDIO_CATALOG_ID = "https://ai4j.dev/a2ui/catalogs/studio/v1.0"

export type A2uiLifecycleState = "streaming" | "active" | "submitted" | "expired" | "archived"

export interface A2uiPathDirective {
  "@path": string
}

export interface A2uiCallDescriptor {
  name: string
  catalogId?: string
  args?: Record<string, unknown>
}

export interface A2uiCallDirective {
  "@call": A2uiCallDescriptor
}

export interface A2uiCheckRule {
  rule?: string
  call?: string
  path?: string
  regex?: string
  min?: number
  max?: number
  message?: string
}

export interface A2uiComponent {
  id: string
  component: string
  child?: string
  children?: string[]
  "@catalogId"?: string
  "@accessibility"?: Record<string, unknown>
  "@metadata"?: Record<string, unknown>
  "@checks"?: A2uiCheckRule[]
  [prop: string]: unknown
}

export interface CreateSurfaceOp {
  surfaceId: string
  catalogId?: string
  rootId?: string
  sendDataModel?: boolean
  blocking?: boolean
  title?: string
  components?: A2uiComponent[]
  dataModel?: Record<string, unknown>
  theme?: Record<string, unknown>
}

export interface UpdateComponentsOp {
  surfaceId: string
  components: A2uiComponent[]
}

export interface UpdateDataModelOp {
  surfaceId: string
  path?: string
  value?: unknown
  /** Lenient inbound compatibility alias accepted alongside `value` (D5). */
  contents?: unknown
}

export interface DeleteSurfaceOp {
  surfaceId: string
}

export interface A2uiActionEvent {
  surfaceId: string
  name: string
  sourceComponentId?: string
  timestamp?: string
  context?: Record<string, unknown>
  dataModel?: Record<string, unknown>
}

export interface CallAgentFunctionOp {
  callId: string
  surfaceId?: string
  catalogId?: string
  sourceComponentId?: string
  name: string
  args?: Record<string, unknown>
  dataModel?: Record<string, unknown>
}

export interface FunctionResponseOp {
  callId: string
  surfaceId?: string
  ok: boolean
  result?: unknown
  errorCode?: string
  errorMessage?: string
  dataModelUpdates?: UpdateDataModelOp[] | Record<string, unknown>
}

export interface A2uiEnvelope {
  version: string
  createSurface?: CreateSurfaceOp
  updateComponents?: UpdateComponentsOp
  updateDataModel?: UpdateDataModelOp
  deleteSurface?: DeleteSurfaceOp
  action?: A2uiActionEvent
  callAgentFunction?: CallAgentFunctionOp
  agentFunctionResponse?: FunctionResponseOp
}

export interface A2uiSurfaceState {
  surfaceId: string
  catalogId: string
  rootId: string
  title?: string
  blocking: boolean
  sendDataModel: boolean
  state: A2uiLifecycleState
  turnId?: string
  callId?: string
  components: Record<string, A2uiComponent>
  componentOrder: string[]
  dataModel: Record<string, unknown>
  theme?: Record<string, unknown>
  validationErrors: Record<string, string>
  updatedAt: number
}

export interface A2uiStoreState {
  surfaces: Record<string, A2uiSurfaceState>
  order: string[]
}

export interface A2uiSurfaceEventMeta {
  turnId?: string
  callId?: string
  state?: A2uiLifecycleState
  blocking?: boolean
}

export interface A2uiSurfaceRecord {
  surfaceId: string
  catalogId?: string
  rootId?: string
  title?: string
  blocking?: boolean
  state?: A2uiLifecycleState
  turnId?: string
  callId?: string
  envelope?: A2uiEnvelope
}

export interface A2uiSurfacesListResponse {
  version: string
  surfaces: A2uiSurfaceRecord[]
}

export interface A2uiActionResponse {
  ok: boolean
  surfaceId?: string
  state?: A2uiLifecycleState
  actionName?: string
  dataModel?: Record<string, unknown>
  followupMessage?: string
  errorCode?: string
  errorMessage?: string
}

export interface A2uiRpcResponse {
  ok: boolean
  callId?: string
  surfaceId?: string
  result?: unknown
  errorCode?: string
  errorMessage?: string
  dataModelUpdates?: UpdateDataModelOp[] | Record<string, unknown>
  envelope?: A2uiEnvelope
}

import { AlertTriangle } from "lucide-react"
import { Component, type ErrorInfo, type ReactNode } from "react"
import type { A2uiEnvelope } from "@/a2ui/types"
import { cn } from "@/lib/utils"
import { A2uiSlotNode } from "@/slots/a2uiSlotNode"
import { resolveAllowedCapabilities, sanitizeSandboxPluginUrl } from "@/slots/sandboxBridge"
import { sandboxIframeLru } from "@/slots/sandboxLru"
import { SandboxPluginFrame } from "@/slots/SandboxPluginFrame"
import type { GuiPluginBundle, SessionSnapshot, SessionStats } from "@/types"

export type DeclarativeSlotNode =
  | { kind: "pill"; text: string; title?: string; tone?: "neutral" | "blue" | "emerald" | "amber" }
  | { kind: "text"; text: string }
  | { kind: "cards"; heading?: string; subtitle?: string; items: Array<{ label: string; value: string; hint?: string }> }
  | { kind: "markdown"; content: string }
  | { kind: "list"; heading?: string; items: Array<{ title: string; subtitle?: string; badge?: string }> }
  | { kind: "a2ui"; envelope: A2uiEnvelope }
  | {
      kind: "sandbox"
      pluginId: string
      slotId: string
      frameKey?: string
      title: string
      entryUrl: string
      updatedAt?: number
      capabilities?: string[]
    }

export interface SlotRenderProps {
  session?: SessionSnapshot | null
  stats?: SessionStats | null
  settings?: Record<string, Record<string, unknown>>
  [key: string]: unknown
}

export type SlotRenderer = (props: SlotRenderProps) => ReactNode | DeclarativeSlotNode | null
export type SlotHocRenderer = (children: ReactNode, props: SlotRenderProps) => ReactNode
export interface SingleSlotEntry { ownerId: string; priority: number; render: SlotRenderer }
export interface ListSlotEntry { id: string; ownerId: string; order: number; title?: string; icon?: string; render: SlotRenderer }
export interface KeyedSlotEntry { key: string; ownerId: string; title: string; icon?: string; order: number; render: SlotRenderer }
export interface ChainSlotEntry { id: string; ownerId: string; priority: number; match: (props: SlotRenderProps) => boolean; render: SlotRenderer }
export interface HocSlotEntry { id: string; ownerId: string; priority: number; wrap: SlotHocRenderer }

export interface PluginSlotApi {
  registerSingle(slotId: string, entry: { priority?: number; render: SlotRenderer }): () => void
  registerList(slotId: string, entry: { id: string; order?: number; title?: string; icon?: string; render: SlotRenderer }): () => void
  registerKeyed(slotId: string, key: string, entry: { title: string; icon?: string; order?: number; render: SlotRenderer }): () => void
  registerChain(slotId: string, entry: { id: string; priority?: number; match: (props: SlotRenderProps) => boolean; render: SlotRenderer }): () => void
  registerHoc(slotId: string, entry: { id: string; priority?: number; wrap: SlotHocRenderer }): () => void
}

const KEYED_SLOTS = new Set(["rightbar.tab", "rightdock.tab", "main.panel", "conversation.view"])
const PILL_TONES: Record<string, string> = {
  blue: "text-blue-600 dark:text-blue-400",
  emerald: "text-emerald-600 dark:text-emerald-400",
  amber: "text-amber-600 dark:text-amber-400",
}

/** Composable 5-kind GUI slot registry (`single`, `list`, `keyed`, `chain`, `hoc`) with scoped plugin disposal. */
export class UiSlotRegistry {
  private singles = new Map<string, SingleSlotEntry[]>()
  private lists = new Map<string, ListSlotEntry[]>()
  private keyed = new Map<string, Map<string, KeyedSlotEntry>>()
  private chains = new Map<string, ChainSlotEntry[]>()
  private hocs = new Map<string, HocSlotEntry[]>()
  private listeners = new Set<() => void>()
  private loadedBundleVersions = new Map<string, string>()

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  private notify() {
    for (const fn of this.listeners) {
      try { fn() } catch { /* isolate subscriber errors */ }
    }
  }

  private addSorted<T extends { ownerId: string }>(store: Map<string, T[]>, slotId: string, item: T, rank: (e: T) => number, replacePred?: (e: T) => boolean, pruneEmpty = false): () => void {
    const base = store.get(slotId) ?? []
    const next = [...(replacePred ? base.filter((x) => !replacePred(x)) : base), item].sort((a, b) => rank(a) - rank(b))
    store.set(slotId, next)
    this.notify()
    return () => {
      const curr = store.get(slotId)
      if (!curr) return
      const filtered = curr.filter((x) => x !== item)
      if (pruneEmpty && filtered.length === 0) store.delete(slotId)
      else store.set(slotId, filtered)
      this.notify()
    }
  }

  createScopedApi(ownerId: string): PluginSlotApi {
    return {
      registerSingle: (slotId, entry) =>
        this.addSorted(this.singles, slotId, { ownerId, priority: entry.priority ?? 100, render: entry.render }, (x) => x.priority, undefined, true),
      registerList: (slotId, entry) =>
        this.addSorted(this.lists, slotId, { id: entry.id, ownerId, order: entry.order ?? 100, title: entry.title, icon: entry.icon, render: entry.render }, (x) => x.order, (x) => x.ownerId === ownerId && x.id === entry.id),
      registerKeyed: (slotId, key, entry) => {
        const map = this.keyed.get(slotId) ?? new Map<string, KeyedSlotEntry>()
        const item: KeyedSlotEntry = { key, ownerId, title: entry.title, icon: entry.icon, order: entry.order ?? 100, render: entry.render }
        map.set(key, item)
        this.keyed.set(slotId, map)
        this.notify()
        return () => {
          const curr = this.keyed.get(slotId)
          if (curr?.get(key) === item) {
            curr.delete(key)
            this.notify()
          }
        }
      },
      registerChain: (slotId, entry) =>
        this.addSorted(this.chains, slotId, { id: entry.id, ownerId, priority: entry.priority ?? 100, match: entry.match, render: entry.render }, (x) => x.priority),
      registerHoc: (slotId, entry) =>
        this.addSorted(this.hocs, slotId, { id: entry.id, ownerId, priority: entry.priority ?? 100, wrap: entry.wrap }, (x) => x.priority),
    }
  }

  disposeOwner(ownerId: string) {
    const stores: Array<[Map<string, Array<{ ownerId: string }>>, boolean]> = [[this.singles, true], [this.lists, false], [this.chains, false], [this.hocs, false]]
    for (const [store, pruneEmpty] of stores) {
      for (const [k, list] of store) {
        const next = list.filter((x) => x.ownerId !== ownerId)
        if (pruneEmpty && next.length === 0) store.delete(k)
        else store.set(k, next)
      }
    }
    for (const map of this.keyed.values()) {
      for (const [key, entry] of map) if (entry.ownerId === ownerId) map.delete(key)
    }
    if (ownerId.startsWith("plugin:")) {
      sandboxIframeLru.removeByPlugin(ownerId.slice(7))
    }
    this.notify()
  }

  getSingle = (slotId: string): SingleSlotEntry | null => this.singles.get(slotId)?.[0] ?? null
  getList = (slotId: string): ListSlotEntry[] => [...(this.lists.get(slotId) ?? [])]
  getKeyedEntries = (slotId: string): KeyedSlotEntry[] => Array.from(this.keyed.get(slotId)?.values() ?? []).sort((a, b) => a.order - b.order)
  getKeyed = (slotId: string, key: string): KeyedSlotEntry | null => this.keyed.get(slotId)?.get(key) ?? null
  getHocs = (slotId: string): HocSlotEntry[] => [...(this.hocs.get(slotId) ?? [])]

  resolveChain(slotId: string, props: SlotRenderProps): ChainSlotEntry | null {
    for (const entry of this.chains.get(slotId) ?? []) {
      try { if (entry.match(props)) return entry } catch { /* ignore faulty matcher */ }
    }
    return null
  }

  applyHocs(slotId: string, children: ReactNode, props: SlotRenderProps): ReactNode {
    return (this.hocs.get(slotId) ?? []).reduce<ReactNode>((acc, entry) => {
      try { return entry.wrap(acc, props) } catch { return acc }
    }, children)
  }

  async syncPluginBundles(bundles: GuiPluginBundle[], resolveUrl: (entryUrl: string) => string): Promise<void> {
    const activeIds = new Set(bundles.map((b) => `plugin:${b.pluginId}`))
    for (const loadedOwner of Array.from(this.loadedBundleVersions.keys())) {
      if (!activeIds.has(loadedOwner)) {
        this.disposeOwner(loadedOwner)
        this.loadedBundleVersions.delete(loadedOwner)
      }
    }
    for (const bundle of bundles) {
      const ownerId = `plugin:${bundle.pluginId}`
      const allowedCapabilities = resolveAllowedCapabilities(bundle)
      const versionKey = `${bundle.entryUrl ?? ""}:${bundle.updatedAt ?? 0}:${JSON.stringify(bundle.guiSlots ?? [])}:${allowedCapabilities.join(",")}`
      if (this.loadedBundleVersions.get(ownerId) === versionKey) continue
      this.disposeOwner(ownerId)
      const scopedSlots = this.createScopedApi(ownerId)

      let hasExplicitSandboxSlot = false
      for (const raw of Array.isArray(bundle.guiSlots) ? bundle.guiSlots : []) {
        const slotName = String(raw.slot ?? "")
        if (!slotName) continue
        const id = String(raw.id ?? `${bundle.pluginId}-slot`)
        const title = String(raw.title ?? bundle.name)
        const order = typeof raw.order === "number" ? raw.order : 100
        const rawKind = typeof raw.kind === "string" ? raw.kind.toLowerCase() : ""
        const rawEntryUrl = typeof raw.entryUrl === "string" ? raw.entryUrl : ""
        if (rawKind === "a2ui" && raw.envelope && typeof raw.envelope === "object") {
          const envelope = raw.envelope as A2uiEnvelope
          if (KEYED_SLOTS.has(slotName)) {
            scopedSlots.registerKeyed(slotName, id, { title, order, render: () => ({ kind: "a2ui", envelope }) })
          } else {
            scopedSlots.registerList(slotName, { id, title, order, render: () => ({ kind: "a2ui", envelope }) })
          }
          continue
        }
        if ((rawKind === "sandbox" || rawEntryUrl) && KEYED_SLOTS.has(slotName)) {
          const targetUrl = sanitizeSandboxPluginUrl(resolveUrl(rawEntryUrl || bundle.entryUrl || ""), bundle.updatedAt)
          if (targetUrl) {
            hasExplicitSandboxSlot = true
            scopedSlots.registerKeyed(slotName, id, {
              title,
              order,
              render: () => ({
                kind: "sandbox",
                pluginId: bundle.pluginId,
                slotId: `${slotName}:${id}`,
                frameKey: `${bundle.pluginId}:${slotName}:${id}`,
                title,
                entryUrl: targetUrl,
                updatedAt: bundle.updatedAt,
                capabilities: allowedCapabilities,
              }),
            })
            continue
          }
        }
        const content = String(raw.content ?? raw.text ?? "")
        if (KEYED_SLOTS.has(slotName)) {
          scopedSlots.registerKeyed(slotName, id, { title, order, render: () => ({ kind: "markdown", content }) })
        } else {
          scopedSlots.registerList(slotName, { id, title, order, render: () => ({ kind: "pill", text: content || title }) })
        }
      }

      // Third-party entryUrl bundles are NEVER executed as same-origin ESM in the host window.
      // They are strictly isolated inside a credential-free sandbox iframe pane.
      if (bundle.entryUrl && !hasExplicitSandboxSlot) {
        const resolved = resolveUrl(bundle.entryUrl)
        const safeUrl = sanitizeSandboxPluginUrl(resolved, bundle.updatedAt)
        if (safeUrl) {
          const manifestSlot = typeof bundle.manifest?.slot === "string" && KEYED_SLOTS.has(bundle.manifest.slot)
            ? bundle.manifest.slot
            : "rightdock.tab"
          const slotKey = `sandbox-${bundle.pluginId}`
          const title = bundle.manifest?.title || bundle.name || bundle.pluginId
          const order = typeof bundle.manifest?.order === "number" ? bundle.manifest.order : 100
          scopedSlots.registerKeyed(manifestSlot, slotKey, {
            title,
            order,
            render: () => ({
              kind: "sandbox",
              pluginId: bundle.pluginId,
              slotId: `${manifestSlot}:${slotKey}`,
              frameKey: `${bundle.pluginId}:${manifestSlot}:${slotKey}`,
              title,
              entryUrl: safeUrl,
              updatedAt: bundle.updatedAt,
              capabilities: allowedCapabilities,
            }),
          })
        } else {
          console.warn(`[ai4j-desktop] Blocked unsafe GUI plugin entryUrl for '${bundle.pluginId}'`)
        }
      }
      this.loadedBundleVersions.set(ownerId, versionKey)
    }
  }
}

export const isDeclarativeSlotNode = (val: unknown): val is DeclarativeSlotNode =>
  typeof val === "object" && val !== null && "kind" in val && typeof (val as { kind: unknown }).kind === "string"

export function renderSlotOutput(
  raw: ReactNode | DeclarativeSlotNode | null | undefined,
  slotProps?: SlotRenderProps,
  onDisablePlugin?: (pluginId: string) => void,
): ReactNode {
  if (raw == null) return null
  if (!isDeclarativeSlotNode(raw)) return raw as ReactNode
  if (raw.kind === "pill") {
    const cls = cn("inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[12px] font-medium bg-zinc-100/80 dark:bg-zinc-800/80", PILL_TONES[raw.tone ?? ""] ?? "text-zinc-500 dark:text-zinc-400")
    return <span title={raw.title} className={cls}>{raw.text}</span>
  }
  if (raw.kind === "text") return <span className="text-xs text-zinc-600 dark:text-zinc-300">{raw.text}</span>
  if (raw.kind === "markdown") return <div className="whitespace-pre-wrap p-3 text-xs leading-relaxed text-zinc-700 dark:text-zinc-300">{raw.content}</div>
  if (raw.kind === "a2ui") return raw.envelope ? <A2uiSlotNode envelope={raw.envelope} /> : null
  if (raw.kind === "sandbox") {
    return (
      <SandboxPluginFrame
        pluginId={raw.pluginId}
        slotId={raw.slotId}
        frameKey={raw.frameKey}
        title={raw.title}
        entryUrl={raw.entryUrl}
        updatedAt={raw.updatedAt}
        allowedCapabilities={raw.capabilities}
        session={slotProps?.session}
        onDisablePlugin={onDisablePlugin}
      />
    )
  }
  if (raw.kind === "cards") {
    return (
      <div className="space-y-3 p-3">
        {raw.heading && (
          <div>
            <div className="text-xs font-semibold text-zinc-800 dark:text-zinc-100">{raw.heading}</div>
            {raw.subtitle && <div className="mt-0.5 text-[12px] text-zinc-500">{raw.subtitle}</div>}
          </div>
        )}
        <div className="grid grid-cols-1 gap-2">
          {raw.items.map((item, idx) => (
            <div key={`${item.label}-${idx}`} className="flex items-center justify-between rounded-lg border border-zinc-200/80 bg-zinc-50/70 px-3 py-2 dark:border-zinc-800 dark:bg-zinc-900/60">
              <span className="text-[12px] text-zinc-500">{item.label}</span>
              <span className="font-mono text-xs font-medium text-zinc-800 dark:text-zinc-100">{item.value}</span>
            </div>
          ))}
        </div>
      </div>
    )
  }
  if (raw.kind === "list") {
    return (
      <div className="space-y-2 p-3">
        {raw.heading && <div className="text-xs font-semibold text-zinc-800 dark:text-zinc-100">{raw.heading}</div>}
        <div className="space-y-1.5">
          {raw.items.map((item, idx) => (
            <div key={`${item.title}-${idx}`} className="flex items-center justify-between rounded-lg border border-zinc-200/80 px-2.5 py-1.5 text-xs dark:border-zinc-800">
              <div className="min-w-0">
                <div className="truncate font-medium text-zinc-800 dark:text-zinc-100">{item.title}</div>
                {item.subtitle && <div className="truncate text-[12px] text-zinc-500">{item.subtitle}</div>}
              </div>
              {item.badge && <span className="ml-2 shrink-0 rounded bg-zinc-100 px-1.5 py-0.5 text-[12px] text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">{item.badge}</span>}
            </div>
          ))}
        </div>
      </div>
    )
  }
  return null
}

type SlotBoundaryProps = { slotId: string; ownerId: string; compact?: boolean; fallback?: ReactNode; onDisablePlugin?: (pluginId: string) => void; children: ReactNode }

export class SlotErrorBoundary extends Component<SlotBoundaryProps, { hasError: boolean; errorMessage: string }> {
  state = { hasError: false, errorMessage: "" }

  static getDerivedStateFromError(error: Error) {
    return { hasError: true, errorMessage: error?.message || "Plugin render error" }
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.warn(`[AI4J Studio] Slot '${this.props.slotId}' owned by '${this.props.ownerId}' crashed:`, error, info.componentStack)
  }

  render() {
    if (!this.state.hasError) return this.props.children
    const { slotId, ownerId, compact, fallback, onDisablePlugin } = this.props
    const pluginId = ownerId.startsWith("plugin:") ? ownerId.slice(7) : null
    if (compact) {
      return (
        <span title={`${slotId} (${ownerId}): ${this.state.errorMessage}`} className="inline-flex items-center gap-1 rounded-md border border-rose-200/80 bg-rose-50/80 px-1.5 py-0.5 text-[12px] text-rose-700 dark:border-rose-900/70 dark:bg-rose-500/15 dark:text-rose-300">
          <AlertTriangle className="h-3 w-3 shrink-0" />
          <span className="max-w-[120px] truncate">{pluginId || ownerId}</span>
          {pluginId && onDisablePlugin && <button type="button" onClick={() => onDisablePlugin(pluginId)} className="ml-0.5 underline hover:text-rose-900 dark:hover:text-rose-100 cursor-pointer">停用</button>}
        </span>
      )
    }
    return (
      <div className="space-y-2">
        <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-200/85 bg-rose-50/70 px-3 py-2 text-[12px] text-rose-800 dark:border-rose-900/70 dark:bg-rose-500/12 dark:text-rose-200">
          <div className="flex min-w-0 items-center gap-2">
            <AlertTriangle className="h-3.5 w-3.5 shrink-0 text-rose-500" />
            <div className="min-w-0">
              <div className="truncate font-medium">插件插槽异常 <span className="font-mono">{slotId}</span></div>
              <div className="truncate text-[12px] opacity-80">{pluginId || ownerId}: {this.state.errorMessage}</div>
            </div>
          </div>
          <div className="flex shrink-0 items-center gap-1.5">
            <button type="button" onClick={() => this.setState({ hasError: false, errorMessage: "" })} className="rounded-md border border-rose-200 bg-white px-2 py-0.5 text-[12px] font-medium text-rose-700 hover:bg-rose-50 dark:border-rose-800 dark:bg-zinc-900 dark:text-rose-300 cursor-pointer">重试</button>
            {pluginId && onDisablePlugin && <button type="button" onClick={() => onDisablePlugin(pluginId)} className="rounded-md bg-rose-600 px-2 py-0.5 text-[12px] font-medium text-white hover:bg-rose-700 cursor-pointer">停用插件</button>}
          </div>
        </div>
        {fallback ?? null}
      </div>
    )
  }
}

type CommonSlotProps = { slotId: string; props: SlotRenderProps; compact?: boolean; fallback?: ReactNode; onDisablePlugin?: (pluginId: string) => void }
const SlotRenderInvoker = ({ render, props, onDisablePlugin }: { render: SlotRenderer; props: SlotRenderProps; onDisablePlugin?: (pluginId: string) => void }) => (
  <>{renderSlotOutput(render(props), props, onDisablePlugin)}</>
)
const HocWrapperInvoker = ({ entry, props, children }: { entry: HocSlotEntry; props: SlotRenderProps; children: ReactNode }) => <>{entry.wrap(children, props)}</>

function BoundSlot({ entry, slotId, props, compact = false, fallback, onDisablePlugin }: CommonSlotProps & { entry: { ownerId: string; render: SlotRenderer } | null | undefined }) {
  if (!entry) return <>{fallback ?? null}</>
  return (
    <SlotErrorBoundary slotId={slotId} ownerId={entry.ownerId} compact={compact} fallback={fallback} onDisablePlugin={onDisablePlugin}>
      <SlotRenderInvoker render={entry.render} props={props} onDisablePlugin={onDisablePlugin} />
    </SlotErrorBoundary>
  )
}

export const SlotSingleView = ({ registry, slotId, ...rest }: CommonSlotProps & { registry: UiSlotRegistry }) => (
  <BoundSlot entry={registry.getSingle(slotId)} slotId={slotId} {...rest} />
)

export function SlotListView({ registry, slotId, props, compact = true, itemClassName, onDisablePlugin }: Omit<CommonSlotProps, "fallback"> & { registry: UiSlotRegistry; itemClassName?: string }) {
  const entries = registry.getList(slotId)
  if (entries.length === 0) return null
  return (
    <>
      {entries.map((entry) => (
        <span key={`${entry.ownerId}:${entry.id}`} className={cn("inline-flex items-center", itemClassName)}>
          <BoundSlot entry={entry} slotId={`${slotId}:${entry.id}`} props={props} compact={compact} onDisablePlugin={onDisablePlugin} />
        </span>
      ))}
    </>
  )
}

export const SlotKeyedView = ({ entry, slotId, ...rest }: CommonSlotProps & { entry: KeyedSlotEntry | null | undefined }) => (
  <BoundSlot entry={entry} slotId={entry ? `${slotId}:${entry.key}` : slotId} {...rest} />
)

export function SlotChainView({ registry, slotId, props, ...rest }: Omit<CommonSlotProps, "compact"> & { registry: UiSlotRegistry }) {
  const matched = registry.resolveChain(slotId, props)
  return <BoundSlot entry={matched} slotId={matched ? `${slotId}:${matched.id}` : slotId} props={props} {...rest} />
}

export function SlotHocView({ registry, slotId, props, children, onDisablePlugin }: { registry: UiSlotRegistry; slotId: string; props: SlotRenderProps; children: ReactNode; onDisablePlugin?: (pluginId: string) => void }) {
  const entries = registry.getHocs(slotId)
  if (entries.length === 0) return <>{children}</>
  return entries.reduce<ReactNode>(
    (acc, entry) => (
      <SlotErrorBoundary key={`${entry.ownerId}:${entry.id}`} slotId={`${slotId}:${entry.id}`} ownerId={entry.ownerId} fallback={acc} onDisablePlugin={onDisablePlugin}>
        <HocWrapperInvoker entry={entry} props={props}>{acc}</HocWrapperInvoker>
      </SlotErrorBoundary>
    ),
    children,
  )
}

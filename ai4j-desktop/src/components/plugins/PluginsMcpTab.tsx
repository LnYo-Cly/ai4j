import type { TFunction } from "i18next"
import { ChevronDown, ChevronRight, Edit3, Plug, Plus, Trash2 } from "lucide-react"
import { useTranslation } from "react-i18next"
import { EmptyStateCard, FLAT_LIST_CLS, ListRow, ModalCloseButton, ModalFooterButtons, ROW_ICON_CLS, RowActionMenu } from "@/components/modals/modalFormPrimitives"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { DropdownMenuItem } from "@/components/ui/dropdown-menu"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Switch } from "@/components/ui/switch"
import { cn } from "@/lib/utils"
import type { McpGatewayServerItem, McpGatewaySnapshot } from "@/types"

export interface ParsedSmartMcp {
  kind: "json" | "url" | "command" | "empty"; name: string; type: "stdio" | "sse" | "streamable_http"
  url?: string; command?: string; args?: string[]; json?: string; summary: string
}

export function parseSmartMcpInput(raw: string, t: TFunction): ParsedSmartMcp {
  const trimmed = raw.trim()
  if (!trimmed) return { kind: "empty", name: "", type: "stdio", summary: "" }
  if (trimmed.startsWith("{")) {
    try {
      const obj = JSON.parse(trimmed) as Record<string, unknown>
      const names = Object.keys(obj.mcpServers && typeof obj.mcpServers === "object" ? (obj.mcpServers as Record<string, unknown>) : obj)
      return { kind: "json", name: names[0] || "mcp-server", type: "stdio", json: trimmed, summary: t("pluginsView.smartMcp.jsonSummary", { count: names.length }) }
    } catch {
      return { kind: "json", name: "", type: "stdio", json: trimmed, summary: t("pluginsView.smartMcp.jsonIncomplete") }
    }
  }
  if (/^https?:\/\//i.test(trimmed)) {
    const isSse = /\/sse(\?|$)/i.test(trimmed)
    let derived = "remote-mcp"
    try {
      const u = new URL(trimmed)
      const tail = u.pathname.split("/").filter(Boolean).pop()
      derived = (tail && tail !== "mcp" && tail !== "sse" ? tail : u.hostname.split(".")[0]).replace(/[^a-zA-Z0-9_-]/g, "-").slice(0, 24)
    } catch { /* fallback name */ }
    return { kind: "url", name: derived || "remote-mcp", type: isSse ? "sse" : "streamable_http", url: trimmed, summary: `${isSse ? "SSE" : "HTTP"} ${derived}` }
  }
  const [cmd = "", ...args] = trimmed.split(/\s+/).filter(Boolean)
  if (cmd.toLowerCase() === "da" && args[0]?.toLowerCase() === "mcp") return { kind: "command", name: "do-anything", type: "stdio", command: cmd, args, summary: "stdio do-anything" }
  const pkgBase = (args[args.length - 1] || cmd).replace(/^@[^/]+\//, "").replace(/@[^@]+$/, "").replace(/^(mcp-server-|server-)/, "").replace(/[^a-zA-Z0-9_-]/g, "-").replace(/^-+|-+$/g, "")
  const name = (pkgBase && pkgBase !== "." ? pkgBase.slice(0, 24) : cmd.replace(/[^a-zA-Z0-9_-]/g, "-")) || "local-mcp"
  return { kind: "command", name, type: "stdio", command: cmd, args, summary: `stdio ${name}` }
}

export interface PluginsMcpTabProps {
  mcpGateway?: McpGatewaySnapshot | null; servers: McpGatewayServerItem[]; filteredServers: McpGatewayServerItem[]
  searchQuery: string; mcpBusy: string | null; snapFetchedAt: number; nowMs: number; hideToolbar?: boolean
  onClearSearch: () => void; onOpenAddServer?: () => void; onChangeMcpMode?: (mode: "gateway" | "eager") => Promise<void>
  onToggleMcp?: (server: string, enabled: boolean) => Promise<void>; onDeleteMcpServer?: (server: string) => Promise<void>
  onOpenEditMcp: (srv: McpGatewayServerItem) => void; onMcpAction: (key: string, fn: () => Promise<void>) => Promise<void>
}

export function PluginsMcpTab({
  mcpGateway, servers, filteredServers, searchQuery, mcpBusy, snapFetchedAt, nowMs, hideToolbar = false,
  onClearSearch, onOpenAddServer, onChangeMcpMode, onToggleMcp, onDeleteMcpServer, onOpenEditMcp, onMcpAction,
}: PluginsMcpTabProps) {
  const { t } = useTranslation()
  return (
    <div className="space-y-3">
      {!hideToolbar && (
        <div className="flex flex-wrap items-center justify-between gap-3 text-xs text-[var(--ai4j-text-muted)]">
          <div className="flex flex-wrap items-center gap-2">
            <span>{t("pluginsView.mcp.enabledSummary", { enabled: mcpGateway?.enabledCount ?? 0, total: servers.length })}</span>
            <span>{t("pluginsView.mcp.connectedSummary", { count: mcpGateway?.connectedCount ?? 0 })}</span>
            {(mcpGateway?.reuseHits ?? 0) > 0 && <span>{t("pluginsView.mcp.reuseHits", { count: mcpGateway?.reuseHits ?? 0 })}</span>}
          </div>
          <div className="inline-flex items-center gap-2">
            <span className="text-xs text-[var(--ai4j-text-dim)]">{t("pluginsView.mcp.exposureMode")}</span>
            <SegmentedControl<"gateway" | "eager"> size="xs" disabled={mcpBusy !== null} value={mcpGateway?.toolMode === "eager" ? "eager" : "gateway"}
              onValueChange={(mode) => { if (onChangeMcpMode) void onMcpAction(`mode:${mode}`, () => onChangeMcpMode(mode)) }}
              options={[{ value: "gateway", label: t("pluginsView.mcp.modeGateway") }, { value: "eager", label: t("pluginsView.mcp.modeEager") }]} />
          </div>
        </div>
      )}

      {servers.length === 0 ? (
        <EmptyStateCard
          variant="flat"
          testId="capabilities-empty-mcp"
          stateKind="missing"
          icon={<Plug className="h-5 w-5" />}
          title={t("pluginsView.mcp.emptyTitle")}
          description={t("capabilities.emptyMcpDesc")}
          action={onOpenAddServer ? <Button variant="primary" size="sm" data-testid="capabilities-empty-mcp-cta" onClick={onOpenAddServer}><Plus className="h-3.5 w-3.5" /><span>{t("pluginsView.actions.addServer")}</span></Button> : undefined}
          className="py-10"
        />
      ) : filteredServers.length === 0 ? (
        <EmptyStateCard variant="flat" title={t("pluginsView.mcp.noMatch", { query: searchQuery })} clearLabel={t("pluginsView.search.clearFilter")} onClear={onClearSearch} />
      ) : (
        <div className={FLAT_LIST_CLS}>
          {filteredServers.map((srv) => {
            const liveRetryMs = srv.circuitOpen ? Math.max(0, (srv.retryAfterMs ?? 0) - Math.max(0, nowMs - snapFetchedAt)) : 0
            const liveCircuit = Boolean(srv.circuitOpen && liveRetryMs > 0)
            const endpoint = srv.url || (srv.command ? `${srv.command}${srv.args?.length ? ` ${srv.args.join(" ")}` : ""}` : "")
            const statusLabel = !srv.enabled ? t("pluginsView.mcp.statusDisabled") : srv.connected ? t("pluginsView.mcp.statusTools", { count: srv.toolCount }) : liveCircuit ? t("pluginsView.mcp.statusCooldown", { seconds: Math.ceil(liveRetryMs / 1000) }) : t("pluginsView.mcp.statusDisconnected")
            return (
              <ListRow
                key={srv.name}
                className="px-3 py-3.5 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
                leading={<div className={ROW_ICON_CLS}><Plug className="h-4 w-4" /></div>}
                title={<>
                  <span className="truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{srv.name}</span>
                  <span className="font-mono text-xs text-[var(--ai4j-text-dim)]">{srv.transport}</span>
                  <span className={cn("inline-flex items-center gap-1 text-xs", !srv.enabled ? "text-[var(--ai4j-text-dim)]" : srv.connected ? "text-emerald-600 dark:text-emerald-400" : liveCircuit ? "text-amber-600 dark:text-amber-400" : "text-[var(--ai4j-danger)]")}>
                    <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", !srv.enabled ? "bg-[var(--ai4j-border-strong)]" : srv.connected ? "bg-emerald-500" : liveCircuit ? "bg-amber-400" : "bg-rose-500")} />
                    {statusLabel}
                  </span>
                </>}
                sub={srv.enabled && srv.lastError && !srv.connected
                  ? <p className="mt-0.5 truncate text-xs text-[var(--ai4j-danger)]">{srv.lastError}</p>
                  : endpoint
                    ? <p className="mt-0.5 truncate font-mono text-xs text-[var(--ai4j-text-muted)]">{endpoint}</p>
                    : undefined}
                right={<>
                  <Switch checked={srv.enabled} disabled={mcpBusy !== null} aria-label={t("pluginsView.mcp.toggleAria", { name: srv.name })} onCheckedChange={() => onToggleMcp && void onMcpAction(`toggle:${srv.name}`, () => onToggleMcp(srv.name, !srv.enabled))} />
                  <RowActionMenu title={t("pluginsView.actions.moreActions")}>
                    <DropdownMenuItem onSelect={() => onOpenEditMcp(srv)}><Edit3 className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("pluginsView.actions.edit")}</span></DropdownMenuItem>
                    {onDeleteMcpServer && <DropdownMenuItem variant="destructive" onSelect={() => void onMcpAction(`delete:${srv.name}`, () => onDeleteMcpServer(srv.name))}><Trash2 className="h-3.5 w-3.5" /><span>{t("pluginsView.actions.delete")}</span></DropdownMenuItem>}
                  </RowActionMenu>
                </>}
              />
            )
          })}
        </div>
      )}
    </div>
  )
}

export interface SmartMcpModalProps {
  open: boolean; onOpenChange: (v: boolean) => void; editingServerName: string | null
  smartInput: string; onSmartInputChange: (v: string) => void; parsedSmart: ParsedSmartMcp
  customOpen: boolean; onToggleCustomOpen: () => void; overrideName: string; onOverrideNameChange: (v: string) => void
  overrideTransport: "auto" | "stdio" | "streamable_http" | "sse"; onOverrideTransportChange: (v: "auto" | "stdio" | "streamable_http" | "sse") => void
  mcpFormError: string | null; onClearError: () => void; saving: boolean; onSave: () => Promise<void>
}

export function SmartMcpModal({
  open, onOpenChange, editingServerName, smartInput, onSmartInputChange, parsedSmart,
  customOpen, onToggleCustomOpen, overrideName, onOverrideNameChange, overrideTransport, onOverrideTransportChange,
  mcpFormError, onClearError, saving, onSave,
}: SmartMcpModalProps) {
  const { t } = useTranslation()
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent hideClose placement="top" className="max-w-lg overflow-hidden p-0">
        <div className="border-b border-[var(--ai4j-border-subtle)] px-4 py-3.5">
          <div className="flex items-center justify-between gap-2">
            <DialogTitle className="text-[14px]">{editingServerName ? t("pluginsView.mcpModal.editTitle", { name: editingServerName }) : t("pluginsView.mcpModal.addTitle")}</DialogTitle>
            <ModalCloseButton ariaLabel={t("common.close")} onClick={() => onOpenChange(false)} />
          </div>
          <textarea autoFocus rows={parsedSmart.kind === "json" ? 5 : 2} value={smartInput} onChange={(e) => onSmartInputChange(e.target.value)} placeholder={t("pluginsView.mcpModal.inputPlaceholder")}
            onKeyDown={(e) => {
              if (e.key === "Escape") onOpenChange(false)
              if ((e.metaKey || e.ctrlKey) && e.key === "Enter") void onSave()
            }}
            className="mt-2.5 w-full resize-none rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2.5 font-mono text-xs text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] outline-none focus:border-[var(--ai4j-accent)] focus:bg-[var(--ai4j-surface-0)]" />
          <div className="mt-2.5 flex flex-wrap items-center gap-1.5">
            <span className="text-xs text-[var(--ai4j-text-dim)]">{t("pluginsView.mcpModal.presetsLabel")}</span>
            <button type="button" onClick={() => {
              onSmartInputChange("da mcp")
              onOverrideNameChange("")
              onOverrideTransportChange("auto")
              onClearError()
            }} className={cn("inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-xs transition-colors cursor-pointer", smartInput.trim() === "da mcp" ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)]")}>
              <Plug className="h-3 w-3 text-[var(--ai4j-accent)]" /><span className="font-mono">da mcp</span><span className="text-[var(--ai4j-text-dim)]">{t("pluginsView.mcpModal.presetDoAnything")}</span>
            </button>
          </div>
          <p className="mt-1.5 text-xs text-[var(--ai4j-text-dim)]">{t("pluginsView.mcpModal.inputHintPrefix")}<code className="font-mono">mcpServers</code>{t("pluginsView.mcpModal.inputHintSuffix")}</p>
          {parsedSmart.summary && (
            <div className="mt-2 flex items-center justify-between text-xs text-[var(--ai4j-text-muted)]">
              <span>{t("pluginsView.mcpModal.detected", { summary: parsedSmart.summary })}</span>
              {parsedSmart.kind !== "json" && <button type="button" onClick={onToggleCustomOpen} className="inline-flex items-center gap-0.5 text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">{customOpen ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}<span>{t("pluginsView.mcpModal.customToggle")}</span></button>}
            </div>
          )}
          {customOpen && parsedSmart.kind !== "json" && (
            <div className="mt-2.5 flex flex-wrap items-center gap-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5">
              <Input value={overrideName} onChange={(e) => onOverrideNameChange(e.target.value)} placeholder={parsedSmart.name || t("pluginsView.mcpModal.namePlaceholder")} className="h-8 min-w-[140px] flex-1 text-xs" />
              <SegmentedControl<"auto" | "stdio" | "streamable_http" | "sse"> size="xs" value={overrideTransport} onValueChange={onOverrideTransportChange}
                options={[{ value: "auto", label: t("pluginsView.mcpModal.transportAuto") }, { value: "stdio", label: "stdio" }, { value: "streamable_http", label: "HTTP" }, { value: "sse", label: "sse" }]} />
            </div>
          )}
          {mcpFormError && <p className="mt-2 text-xs text-[var(--ai4j-danger)]">{mcpFormError}</p>}
        </div>
        <div className="flex items-center justify-end gap-2 bg-[var(--ai4j-surface-1)] px-4 py-2.5">
          <ModalFooterButtons cancelLabel={t("pluginsView.actions.cancel")} submitLabel={t(saving ? "pluginsView.actions.saving" : "pluginsView.actions.save")} onCancel={() => onOpenChange(false)} onSubmit={() => void onSave()} submitDisabled={parsedSmart.kind === "empty" || saving} />
        </div>
      </DialogContent>
    </Dialog>
  )
}

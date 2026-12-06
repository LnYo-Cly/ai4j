import type { TFunction } from "i18next"
import { ChevronDown, ChevronRight, Edit3, MoreHorizontal, Plug, Trash2, X } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Switch } from "@/components/ui/switch"
import { cn } from "@/lib/utils"
import type { McpGatewayServerItem, McpGatewaySnapshot } from "@/types"

export interface ParsedSmartMcp {
  kind: "json" | "url" | "command" | "empty"
  name: string
  type: "stdio" | "sse" | "streamable_http"
  url?: string
  command?: string
  args?: string[]
  json?: string
  summary: string
}

export function parseSmartMcpInput(raw: string, t: TFunction): ParsedSmartMcp {
  const trimmed = raw.trim()
  if (!trimmed) {
    return { kind: "empty", name: "", type: "stdio", summary: "" }
  }
  if (trimmed.startsWith("{")) {
    try {
      const obj = JSON.parse(trimmed) as Record<string, unknown>
      const map =
        obj.mcpServers && typeof obj.mcpServers === "object"
          ? (obj.mcpServers as Record<string, unknown>)
          : obj
      const names = Object.keys(map)
      return {
        kind: "json",
        name: names[0] || "mcp-server",
        type: "stdio",
        json: trimmed,
        summary: t("pluginsView.smartMcp.jsonSummary", { count: names.length }),
      }
    } catch {
      return {
        kind: "json",
        name: "",
        type: "stdio",
        json: trimmed,
        summary: t("pluginsView.smartMcp.jsonIncomplete"),
      }
    }
  }
  if (/^https?:\/\//i.test(trimmed)) {
    const isSse = /\/sse(\?|$)/i.test(trimmed)
    let derived = "remote-mcp"
    try {
      const u = new URL(trimmed)
      const segs = u.pathname.split("/").filter(Boolean)
      const tail = segs[segs.length - 1]
      derived =
        tail && tail !== "mcp" && tail !== "sse"
          ? tail.replace(/[^a-zA-Z0-9_-]/g, "-").slice(0, 24)
          : u.hostname.split(".")[0].replace(/[^a-zA-Z0-9_-]/g, "-")
    } catch {
      // fallback name
    }
    return {
      kind: "url",
      name: derived || "remote-mcp",
      type: isSse ? "sse" : "streamable_http",
      url: trimmed,
      summary: `${isSse ? "SSE" : "HTTP"} · ${derived}`,
    }
  }
  const tokens = trimmed.split(/\s+/).filter(Boolean)
  const cmd = tokens[0] || ""
  const args = tokens.slice(1)
  if (cmd.toLowerCase() === "da" && args[0]?.toLowerCase() === "mcp") {
    return {
      kind: "command",
      name: "do-anything",
      type: "stdio",
      command: cmd,
      args,
      summary: "stdio · do-anything",
    }
  }
  const lastArg = args[args.length - 1] || cmd
  const pkgBase = lastArg
    .replace(/^@[^/]+\//, "")
    .replace(/@[^@]+$/, "")
    .replace(/^mcp-server-/, "")
    .replace(/^server-/, "")
    .replace(/[^a-zA-Z0-9_-]/g, "-")
    .replace(/^-+|-+$/g, "")
  const derivedName =
    pkgBase && pkgBase !== "." ? pkgBase.slice(0, 24) : cmd.replace(/[^a-zA-Z0-9_-]/g, "-")
  return {
    kind: "command",
    name: derivedName || "local-mcp",
    type: "stdio",
    command: cmd,
    args,
    summary: `stdio · ${derivedName || cmd}`,
  }
}

export interface PluginsMcpTabProps {
  mcpGateway?: McpGatewaySnapshot | null
  servers: McpGatewayServerItem[]
  filteredServers: McpGatewayServerItem[]
  searchQuery: string
  mcpBusy: string | null
  snapFetchedAt: number
  nowMs: number
  onClearSearch: () => void
  onChangeMcpMode?: (mode: "gateway" | "eager") => Promise<void>
  onToggleMcp?: (server: string, enabled: boolean) => Promise<void>
  onDeleteMcpServer?: (server: string) => Promise<void>
  onOpenEditMcp: (srv: McpGatewayServerItem) => void
  onMcpAction: (key: string, fn: () => Promise<void>) => Promise<void>
}

export function PluginsMcpTab({
  mcpGateway,
  servers,
  filteredServers,
  searchQuery,
  mcpBusy,
  snapFetchedAt,
  nowMs,
  onClearSearch,
  onChangeMcpMode,
  onToggleMcp,
  onDeleteMcpServer,
  onOpenEditMcp,
  onMcpAction,
}: PluginsMcpTabProps) {
  const { t } = useTranslation()

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-3 px-1 text-[12px] text-[var(--ai4j-text-muted)]">
        <div className="flex flex-wrap items-center gap-2">
          <span>
            {t("pluginsView.mcp.enabledSummary", {
              enabled: mcpGateway?.enabledCount ?? 0,
              total: servers.length,
            })}
          </span>
          <span className="text-[var(--ai4j-border-strong)]">·</span>
          <span>
            {t("pluginsView.mcp.connectedSummary", { count: mcpGateway?.connectedCount ?? 0 })}
          </span>
          {(mcpGateway?.reuseHits ?? 0) > 0 && (
            <>
              <span className="text-[var(--ai4j-border-strong)]">·</span>
              <span>{t("pluginsView.mcp.reuseHits", { count: mcpGateway?.reuseHits ?? 0 })}</span>
            </>
          )}
        </div>

        <div className="inline-flex items-center gap-2">
          <span className="text-[11.5px] text-[var(--ai4j-text-dim)]">
            {t("pluginsView.mcp.exposureMode")}
          </span>
          <SegmentedControl<"gateway" | "eager">
            size="xs"
            disabled={mcpBusy !== null}
            value={mcpGateway?.toolMode === "eager" ? "eager" : "gateway"}
            onValueChange={(mode) => {
              if (onChangeMcpMode) void onMcpAction(`mode:${mode}`, () => onChangeMcpMode(mode))
            }}
            options={[
              { value: "gateway", label: t("pluginsView.mcp.modeGateway") },
              { value: "eager", label: t("pluginsView.mcp.modeEager") },
            ]}
          />
        </div>
      </div>

      {servers.length === 0 ? (
        <div className="rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-6 py-14 text-center">
          <Plug className="mx-auto h-6 w-6 text-[var(--ai4j-text-dim)]" />
          <p className="mt-2.5 text-[13.5px] font-medium text-[var(--ai4j-text-primary)]">
            {t("pluginsView.mcp.emptyTitle")}
          </p>
          <p className="mt-1 text-[12px] text-[var(--ai4j-text-muted)]">
            {t("pluginsView.mcp.emptyDesc")}
          </p>
        </div>
      ) : filteredServers.length === 0 ? (
        <div className="rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-6 py-12 text-center">
          <p className="text-[13px] text-[var(--ai4j-text-muted)]">
            {t("pluginsView.mcp.noMatch", { query: searchQuery })}
          </p>
          <button
            type="button"
            onClick={onClearSearch}
            className="mt-2 text-[12px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
          >
            {t("pluginsView.search.clearFilter")}
          </button>
        </div>
      ) : (
        <div className="divide-y divide-[var(--ai4j-border-subtle)] overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
          {filteredServers.map((srv) => {
            const elapsedMs = Math.max(0, nowMs - snapFetchedAt)
            const liveRetryMs = srv.circuitOpen ? Math.max(0, (srv.retryAfterMs ?? 0) - elapsedMs) : 0
            const retrySec = liveRetryMs > 0 ? Math.ceil(liveRetryMs / 1000) : 0
            const liveCircuitOpen = Boolean(srv.circuitOpen && liveRetryMs > 0)
            const endpointPreview = srv.url
              ? srv.url
              : srv.command
                ? `${srv.command}${srv.args && srv.args.length > 0 ? ` ${srv.args.join(" ")}` : ""}`
                : ""

            const statusLabel = !srv.enabled
              ? t("pluginsView.mcp.statusDisabled")
              : srv.connected
                ? t("pluginsView.mcp.statusTools", { count: srv.toolCount })
                : liveCircuitOpen
                  ? t("pluginsView.mcp.statusCooldown", { seconds: retrySec })
                  : t("pluginsView.mcp.statusDisconnected")

            return (
              <div
                key={srv.name}
                className="group flex items-center justify-between gap-4 px-5 py-3.5 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
              >
                <div className="min-w-0 flex-1">
                  <div className="flex items-center gap-2">
                    <span
                      className={cn(
                        "h-2 w-2 shrink-0 rounded-full",
                        !srv.enabled
                          ? "bg-[var(--ai4j-border-strong)]"
                          : srv.connected
                            ? "bg-emerald-500"
                            : liveCircuitOpen
                              ? "bg-amber-400"
                              : "bg-rose-500",
                      )}
                    />
                    <span className="truncate text-[13.5px] font-medium text-[var(--ai4j-text-primary)]">
                      {srv.name}
                    </span>
                    <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                      {srv.transport}
                    </span>
                    <span
                      className={cn(
                        "text-[11.5px]",
                        !srv.enabled
                          ? "text-[var(--ai4j-text-dim)]"
                          : srv.connected
                            ? "text-emerald-600 dark:text-emerald-400"
                            : liveCircuitOpen
                              ? "text-amber-600 dark:text-amber-400"
                              : "text-[var(--ai4j-danger)]",
                      )}
                    >
                      {statusLabel}
                    </span>
                  </div>

                  {endpointPreview && (
                    <p className="mt-0.5 truncate pl-4 font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">
                      {endpointPreview}
                    </p>
                  )}
                  {srv.enabled && srv.lastError && !srv.connected && (
                    <p className="mt-0.5 truncate pl-4 text-[11.5px] text-[var(--ai4j-danger)]">
                      {srv.lastError}
                    </p>
                  )}
                </div>

                <div className="flex shrink-0 items-center gap-2.5">
                  <Switch
                    checked={srv.enabled}
                    disabled={mcpBusy !== null}
                    aria-label={t("pluginsView.mcp.toggleAria", { name: srv.name })}
                    onCheckedChange={() =>
                      onToggleMcp &&
                      void onMcpAction(`toggle:${srv.name}`, () => onToggleMcp(srv.name, !srv.enabled))
                    }
                  />
                  <DropdownMenu>
                    <DropdownMenuTrigger asChild>
                      <button
                        type="button"
                        className="rounded-lg p-1.5 text-[var(--ai4j-text-dim)] opacity-60 transition-opacity hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:opacity-100 data-[state=open]:opacity-100 cursor-pointer"
                        title={t("pluginsView.actions.moreActions")}
                      >
                        <MoreHorizontal className="h-4 w-4" />
                      </button>
                    </DropdownMenuTrigger>
                    <DropdownMenuContent align="end" className="w-36">
                      <DropdownMenuItem onSelect={() => onOpenEditMcp(srv)}>
                        <Edit3 className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                        <span>{t("pluginsView.actions.edit")}</span>
                      </DropdownMenuItem>
                      {onDeleteMcpServer && (
                        <DropdownMenuItem
                          variant="destructive"
                          onSelect={() =>
                            void onMcpAction(`delete:${srv.name}`, () => onDeleteMcpServer(srv.name))
                          }
                        >
                          <Trash2 className="h-3.5 w-3.5" />
                          <span>{t("pluginsView.actions.delete")}</span>
                        </DropdownMenuItem>
                      )}
                    </DropdownMenuContent>
                  </DropdownMenu>
                </div>
              </div>
            )
          })}
        </div>
      )}
    </div>
  )
}

export interface SmartMcpModalProps {
  open: boolean
  onOpenChange: (v: boolean) => void
  editingServerName: string | null
  smartInput: string
  onSmartInputChange: (v: string) => void
  parsedSmart: ParsedSmartMcp
  customOpen: boolean
  onToggleCustomOpen: () => void
  overrideName: string
  onOverrideNameChange: (v: string) => void
  overrideTransport: "auto" | "stdio" | "streamable_http" | "sse"
  onOverrideTransportChange: (v: "auto" | "stdio" | "streamable_http" | "sse") => void
  mcpFormError: string | null
  onClearError: () => void
  saving: boolean
  onSave: () => Promise<void>
}

export function SmartMcpModal({
  open,
  onOpenChange,
  editingServerName,
  smartInput,
  onSmartInputChange,
  parsedSmart,
  customOpen,
  onToggleCustomOpen,
  overrideName,
  onOverrideNameChange,
  overrideTransport,
  onOverrideTransportChange,
  mcpFormError,
  onClearError,
  saving,
  onSave,
}: SmartMcpModalProps) {
  const { t } = useTranslation()

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent hideClose placement="top" className="max-w-lg overflow-hidden p-0">
        <div className="border-b border-[var(--ai4j-border-subtle)] px-4 py-3.5">
          <div className="flex items-center justify-between gap-2">
            <DialogTitle className="text-[13.5px]">
              {editingServerName
                ? t("pluginsView.mcpModal.editTitle", { name: editingServerName })
                : t("pluginsView.mcpModal.addTitle")}
            </DialogTitle>
            <button
              type="button"
              onClick={() => onOpenChange(false)}
              className="rounded-lg p-1 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <X className="h-4 w-4" />
            </button>
          </div>
          <textarea
            autoFocus
            rows={parsedSmart.kind === "json" ? 5 : 2}
            value={smartInput}
            onChange={(e) => onSmartInputChange(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Escape") onOpenChange(false)
              if ((e.metaKey || e.ctrlKey) && e.key === "Enter") void onSave()
            }}
            placeholder={t("pluginsView.mcpModal.inputPlaceholder")}
            className="mt-2.5 w-full resize-none rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2.5 font-mono text-[12.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] outline-none focus:border-[var(--ai4j-accent)] focus:bg-[var(--ai4j-surface-0)]"
          />
          <div className="mt-2.5 flex flex-wrap items-center gap-1.5">
            <span className="text-[11px] text-[var(--ai4j-text-dim)]">
              {t("pluginsView.mcpModal.presetsLabel")}
            </span>
            <button
              type="button"
              onClick={() => {
                onSmartInputChange("da mcp")
                onOverrideNameChange("")
                onOverrideTransportChange("auto")
                onClearError()
              }}
              className={cn(
                "inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-[11px] transition-colors cursor-pointer",
                smartInput.trim() === "da mcp"
                  ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]"
                  : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)]",
              )}
            >
              <Plug className="h-3 w-3 text-[var(--ai4j-accent)]" />
              <span className="font-mono">da mcp</span>
              <span className="text-[var(--ai4j-text-dim)]">
                {t("pluginsView.mcpModal.presetDoAnything")}
              </span>
            </button>
          </div>
          <p className="mt-1.5 text-[11px] text-[var(--ai4j-text-dim)]">
            {t("pluginsView.mcpModal.inputHintPrefix")}
            <code className="font-mono">mcpServers</code>
            {t("pluginsView.mcpModal.inputHintSuffix")}
          </p>
          {parsedSmart.summary && (
            <div className="mt-2 flex items-center justify-between text-[11.5px] text-[var(--ai4j-text-muted)]">
              <span>{t("pluginsView.mcpModal.detected", { summary: parsedSmart.summary })}</span>
              {parsedSmart.kind !== "json" && (
                <button
                  type="button"
                  onClick={onToggleCustomOpen}
                  className="inline-flex items-center gap-0.5 text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  {customOpen ? (
                    <ChevronDown className="h-3.5 w-3.5" />
                  ) : (
                    <ChevronRight className="h-3.5 w-3.5" />
                  )}
                  <span>{t("pluginsView.mcpModal.customToggle")}</span>
                </button>
              )}
            </div>
          )}
          {customOpen && parsedSmart.kind !== "json" && (
            <div className="mt-2.5 flex flex-wrap items-center gap-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5">
              <Input
                value={overrideName}
                onChange={(e) => onOverrideNameChange(e.target.value)}
                placeholder={parsedSmart.name || t("pluginsView.mcpModal.namePlaceholder")}
                className="h-8 min-w-[140px] flex-1 text-[12px]"
              />
              <SegmentedControl<"auto" | "stdio" | "streamable_http" | "sse">
                size="xs"
                value={overrideTransport}
                onValueChange={onOverrideTransportChange}
                options={[
                  { value: "auto", label: t("pluginsView.mcpModal.transportAuto") },
                  { value: "stdio", label: "stdio" },
                  { value: "streamable_http", label: "HTTP" },
                  { value: "sse", label: "sse" },
                ]}
              />
            </div>
          )}
          {mcpFormError && <p className="mt-2 text-[11.5px] text-[var(--ai4j-danger)]">{mcpFormError}</p>}
        </div>

        <div className="flex items-center justify-end gap-2 bg-[var(--ai4j-surface-1)] px-4 py-2.5">
          <Button variant="ghost" size="sm" onClick={() => onOpenChange(false)}>
            {t("pluginsView.actions.cancel")}
          </Button>
          <Button
            variant="primary"
            size="sm"
            disabled={parsedSmart.kind === "empty" || saving}
            onClick={() => void onSave()}
          >
            {saving ? t("pluginsView.actions.saving") : t("pluginsView.actions.save")}
          </Button>
        </div>
      </DialogContent>
    </Dialog>
  )
}

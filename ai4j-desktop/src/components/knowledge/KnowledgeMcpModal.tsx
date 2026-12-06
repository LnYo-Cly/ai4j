import {
  Check,
  Copy,
  Loader2,
  Lock,
  Plug,
  RefreshCw,
  ShieldCheck,
  Terminal,
} from "lucide-react"
import { useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeV2ApiClient } from "@/api/knowledgeV2Client"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { cn } from "@/lib/utils"
import type { McpClientConfigPayload } from "@/types/knowledgeV2"

export type McpClientTab = "claudeCode" | "codex" | "cursor"
export type McpTransportTab = "http" | "stdio"

async function copyTextToClipboard(text: string): Promise<boolean> {
  if (typeof navigator !== "undefined" && navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text)
      return true
    } catch {
      // fall through
    }
  }
  if (typeof document !== "undefined") {
    try {
      const ta = document.createElement("textarea")
      ta.value = text
      ta.style.position = "fixed"
      ta.style.opacity = "0"
      document.body.appendChild(ta)
      ta.select()
      const ok = document.execCommand("copy")
      document.body.removeChild(ta)
      return ok
    } catch {
      return false
    }
  }
  return false
}

export interface KnowledgeMcpBodyProps {
  kbV2Client: KnowledgeV2ApiClient
  sessionId?: string | null
  initialConfig?: McpClientConfigPayload | null
  initialClientTab?: McpClientTab
  initialTransportTab?: McpTransportTab
  initialCopiedKey?: string | null
  onCopy?: (text: string) => Promise<boolean> | boolean
  onToast?: (msg: string) => void
  onClose: () => void
}

export function KnowledgeMcpBody({
  kbV2Client,
  sessionId,
  initialConfig = null,
  initialClientTab = "claudeCode",
  initialTransportTab = "http",
  initialCopiedKey = null,
  onCopy,
  onToast,
  onClose,
}: KnowledgeMcpBodyProps) {
  const { t } = useTranslation()
  const [config, setConfig] = useState<McpClientConfigPayload | null>(initialConfig)
  const [loading, setLoading] = useState(!initialConfig)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [copyError, setCopyError] = useState<string | null>(null)
  const [clientTab, setClientTab] = useState<McpClientTab>(initialClientTab)
  const [transportTab, setTransportTab] = useState<McpTransportTab>(initialTransportTab)
  const [copiedKey, setCopiedKey] = useState<string | null>(initialCopiedKey)
  const copyTimerRef = useRef<number | null>(null)

  useEffect(() => {
    return () => {
      if (copyTimerRef.current !== null) {
        window.clearTimeout(copyTimerRef.current)
      }
    }
  }, [])

  const loadConfig = useCallback(async () => {
    setLoading(true)
    setErrorMsg(null)
    try {
      const res = await kbV2Client.getMcpConfig(sessionId)
      setConfig(res)
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setLoading(false)
    }
  }, [kbV2Client, sessionId])

  useEffect(() => {
    if (initialConfig) return
    void loadConfig()
  }, [initialConfig, loadConfig])

  const handleCopy = async (key: string, text: string) => {
    const ok = onCopy ? await onCopy(text) : await copyTextToClipboard(text)
    if (ok) {
      setCopyError(null)
      setCopiedKey(key)
      if (copyTimerRef.current !== null) {
        window.clearTimeout(copyTimerRef.current)
      }
      copyTimerRef.current = window.setTimeout(() => {
        setCopiedKey((prev) => (prev === key ? null : prev))
        copyTimerRef.current = null
      }, 2200)
    } else {
      const msg = t("knowledgeV2.mcp.copyFailed")
      setCopyError(msg)
      onToast?.(msg)
    }
  }

  const activeClientEntry = config?.clients?.[clientTab]?.[transportTab]
  const jsonSnippet = activeClientEntry ? JSON.stringify(activeClientEntry.config, null, 2) : ""

  return (
    <div className="mt-3 space-y-3.5" data-testid="kb-mcp-body">
      {loading && (
        <div className="flex items-center justify-center gap-2 py-8 text-[12px] text-[var(--ai4j-text-muted)]">
          <Loader2 className="h-4 w-4 animate-spin" />
          <span>{t("knowledgeV2.mcp.loading")}</span>
        </div>
      )}

      {errorMsg && !loading && (
        <div
          role="alert"
          className="flex items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
        >
          <span>{errorMsg}</span>
          <Button variant="ghost" size="sm" onClick={() => void loadConfig()}>
            <RefreshCw className="h-3.5 w-3.5" />
            <span>{t("knowledgeV2.mcp.retryBtn")}</span>
          </Button>
        </div>
      )}

      {config && !loading && (
        <>
          {/* Read-only Guarantee & Endpoint Header */}
          <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2.5">
            <div className="min-w-0 space-y-0.5">
              <div className="text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
                {t("knowledgeV2.mcp.endpointLabel")}
              </div>
              <div className="truncate font-mono text-[12px] text-[var(--ai4j-text-primary)]">
                {config.endpointUrl}
              </div>
            </div>
            <span
              data-testid="kb-mcp-readonly-badge"
              className="inline-flex shrink-0 items-center gap-1 rounded-full bg-[var(--ai4j-surface-2)] px-2.5 py-1 text-[10.5px] font-semibold text-[var(--ai4j-success)]"
            >
              <ShieldCheck className="h-3.5 w-3.5" />
              {t("knowledgeV3.mcp.readOnlyBadgeDynamic", { count: config.tools.length })}
            </span>
          </div>

          {/* KV-Cache-Safe Notice (V3 7-tool Read-Only MCP) */}
          <div
            data-testid="kb-mcp-kv-cache-note"
            className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[11px] space-y-0.5"
          >
            <div className="font-semibold text-[var(--ai4j-text-primary)]">
              {t("knowledgeV3.mcp.kvCacheSafeTitle")}
            </div>
            <p className="leading-relaxed text-[var(--ai4j-text-muted)]">
              {t("knowledgeV3.mcp.kvCacheSafeDesc")}
            </p>
          </div>

          {/* Read-Only Tools Grid (dynamically renders all exposed tools from /mcp/config) */}
          <div className="space-y-1.5" data-testid="kb-mcp-tools">
            <div className="text-[11.5px] font-semibold text-[var(--ai4j-text-secondary)]">
              {t("knowledgeV2.mcp.toolsHeading")}
            </div>
            <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
              {config.tools.map((tool) => (
                <div
                  key={tool.name}
                  data-testid={`kb-mcp-tool-${tool.name}`}
                  className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-2.5 space-y-1"
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="font-mono text-[11.5px] font-semibold text-[var(--ai4j-accent)]">
                      {tool.name}
                    </span>
                    <span className="inline-flex items-center gap-0.5 rounded-full bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[9.5px] text-[var(--ai4j-text-muted)]">
                      <Lock className="h-2.5 w-2.5" />
                      RO
                    </span>
                  </div>
                  <p className="text-[11px] leading-relaxed text-[var(--ai4j-text-muted)]">
                    {tool.description}
                  </p>
                </div>
              ))}
            </div>
          </div>

          {/* Client & Transport Tabs */}
          <div className="space-y-2.5">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <span className="text-[11.5px] font-semibold text-[var(--ai4j-text-secondary)]">
                {t("knowledgeV2.mcp.clientTabsHeading")}
              </span>
              <div className="inline-flex rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-0.5">
                {(
                  [
                    ["http", t("knowledgeV2.mcp.transportHttp")],
                    ["stdio", t("knowledgeV2.mcp.transportStdio")],
                  ] as const
                ).map(([tid, label]) => (
                  <button
                    key={tid}
                    type="button"
                    data-testid={`kb-mcp-transport-${tid}`}
                    onClick={() => setTransportTab(tid)}
                    className={cn(
                      "rounded-md px-2 py-1 text-[11px] font-medium transition-colors cursor-pointer",
                      transportTab === tid
                        ? "bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)]"
                        : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                    )}
                  >
                    {label}
                  </button>
                ))}
              </div>
            </div>

            <div className="flex items-center gap-1.5">
              {(
                [
                  ["claudeCode", "Claude Code"],
                  ["codex", "Codex"],
                  ["cursor", "Cursor"],
                ] as const
              ).map(([cid, label]) => (
                <button
                  key={cid}
                  type="button"
                  data-testid={`kb-mcp-client-${cid}`}
                  onClick={() => setClientTab(cid)}
                  className={cn(
                    "rounded-lg border px-3 py-1.5 text-[11.5px] font-semibold transition-colors cursor-pointer",
                    clientTab === cid
                      ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                      : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)]",
                  )}
                >
                  {label}
                </button>
              ))}
            </div>

            {/* Snippets */}
            {copyError && (
              <div
                role="alert"
                data-testid="kb-mcp-copy-error"
                className="rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[11.5px] text-[var(--ai4j-danger)]"
              >
                {copyError}
              </div>
            )}
            <div className="space-y-2.5" data-testid="kb-mcp-snippets">
              {activeClientEntry?.cliCommand && (
                <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5 space-y-1.5">
                  <div className="flex items-center justify-between gap-2">
                    <span className="inline-flex items-center gap-1 text-[11px] font-medium text-[var(--ai4j-text-secondary)]">
                      <Terminal className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                      {t("knowledgeV2.mcp.cliCommandLabel")}
                    </span>
                    <Button
                      variant="ghost"
                      size="sm"
                      data-testid="kb-mcp-copy-cli"
                      onClick={() => void handleCopy("cli", activeClientEntry.cliCommand || "")}
                    >
                      {copiedKey === "cli" ? (
                        <Check className="h-3.5 w-3.5 text-[var(--ai4j-success)]" />
                      ) : (
                        <Copy className="h-3.5 w-3.5" />
                      )}
                      <span>
                        {copiedKey === "cli"
                          ? t("knowledgeV2.mcp.copiedBtn")
                          : t("knowledgeV2.mcp.copyBtn")}
                      </span>
                    </Button>
                  </div>
                  <pre className="overflow-x-auto rounded-lg bg-[var(--ai4j-surface-0)] p-2 font-mono text-[11px] text-[var(--ai4j-text-primary)]">
                    {activeClientEntry.cliCommand}
                  </pre>
                </div>
              )}

              {activeClientEntry?.toml && (
                <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5 space-y-1.5">
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-[11px] font-medium text-[var(--ai4j-text-secondary)]">
                      {t("knowledgeV2.mcp.tomlConfigLabel")}
                    </span>
                    <Button
                      variant="ghost"
                      size="sm"
                      data-testid="kb-mcp-copy-toml"
                      onClick={() => void handleCopy("toml", activeClientEntry.toml || "")}
                    >
                      {copiedKey === "toml" ? (
                        <Check className="h-3.5 w-3.5 text-[var(--ai4j-success)]" />
                      ) : (
                        <Copy className="h-3.5 w-3.5" />
                      )}
                      <span>
                        {copiedKey === "toml"
                          ? t("knowledgeV2.mcp.copiedBtn")
                          : t("knowledgeV2.mcp.copyBtn")}
                      </span>
                    </Button>
                  </div>
                  <pre className="overflow-x-auto rounded-lg bg-[var(--ai4j-surface-0)] p-2 font-mono text-[11px] text-[var(--ai4j-text-primary)]">
                    {activeClientEntry.toml}
                  </pre>
                </div>
              )}

              {jsonSnippet && (
                <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5 space-y-1.5">
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-[11px] font-medium text-[var(--ai4j-text-secondary)]">
                      {t("knowledgeV2.mcp.jsonConfigLabel")}
                    </span>
                    <Button
                      variant="ghost"
                      size="sm"
                      data-testid="kb-mcp-copy-json"
                      onClick={() => void handleCopy("json", jsonSnippet)}
                    >
                      {copiedKey === "json" ? (
                        <Check className="h-3.5 w-3.5 text-[var(--ai4j-success)]" />
                      ) : (
                        <Copy className="h-3.5 w-3.5" />
                      )}
                      <span>
                        {copiedKey === "json"
                          ? t("knowledgeV2.mcp.copiedBtn")
                          : t("knowledgeV2.mcp.copyBtn")}
                      </span>
                    </Button>
                  </div>
                  <pre className="max-h-48 overflow-auto rounded-lg bg-[var(--ai4j-surface-0)] p-2 font-mono text-[11px] text-[var(--ai4j-text-primary)]">
                    {jsonSnippet}
                  </pre>
                </div>
              )}
            </div>
          </div>

          {/* Loopback Token Safety Notice */}
          <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-2)] px-3 py-2.5 text-[11px] space-y-1">
            <div className="font-semibold text-[var(--ai4j-text-primary)]">
              {t("knowledgeV2.mcp.securityTitle")}
            </div>
            <p className="leading-relaxed text-[var(--ai4j-text-muted)]">
              {t("knowledgeV2.mcp.securityDesc", {
                tokenVar: config.tokenEnvVar || "AI4J_DAEMON_TOKEN",
                tokenHeader: config.tokenHeader || "X-AI4J-Token",
              })}
            </p>
          </div>
        </>
      )}

      <DialogFooter className="mt-4">
        <Button variant="primary" size="sm" onClick={onClose}>
          {t("common.close")}
        </Button>
      </DialogFooter>
    </div>
  )
}

export interface KnowledgeMcpModalProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  kbV2Client: KnowledgeV2ApiClient
  sessionId?: string | null
  onToast?: (msg: string) => void
}

export function KnowledgeMcpModal({
  open,
  onOpenChange,
  kbV2Client,
  sessionId,
  onToast,
}: KnowledgeMcpModalProps) {
  const { t } = useTranslation()

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-2xl max-h-[88vh] overflow-y-auto">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <Plug className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{t("knowledgeV2.mcp.title")}</span>
          </DialogTitle>
          <DialogDescription>{t("knowledgeV2.mcp.subtitle")}</DialogDescription>
        </DialogHeader>

        {open && (
          <KnowledgeMcpBody
            kbV2Client={kbV2Client}
            sessionId={sessionId}
            onToast={onToast}
            onClose={() => onOpenChange(false)}
          />
        )}
      </DialogContent>
    </Dialog>
  )
}

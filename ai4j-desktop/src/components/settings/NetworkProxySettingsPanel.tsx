import { CheckCircle2, Loader2, Plus, RefreshCw, Trash2, XCircle } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import type { DesktopDaemonClient } from "@/api/client"
import { fetchNetworkProxyStatus, normalizeNetworkProxyConfig, testNetworkProxy, type GlobalProxyMode, type NetworkProxyConfig, type NetworkProxyStatusSnapshot, type NetworkProxyTestResult, type ScopeProxyMode } from "@/api/networkProxyApi"
import { SETTINGS_DIVIDE_CARD_CLS, SETTINGS_INPUT_CLS, SettingsRow, SettingsSectionHeader, toErrMsg } from "@/components/settings/settingsPrimitives"
import { SegmentedControl } from "@/components/ui/segmented-control"
import type { AppLocale } from "@/i18n"
import { cn } from "@/lib/utils"
import type { SettingsSnapshot } from "@/types"

interface NetworkProxySettingsPanelProps {
  client: DesktopDaemonClient; connected: boolean; settings: SettingsSnapshot | null; activeLocale: AppLocale
  onUpdateSection: (namespace: string, patch: Record<string, unknown>) => Promise<void>; onToast?: (message: string) => void
}

export function formatSystemProxyLabel({ status, statusError, refreshing, connected, isEn }: { status: NetworkProxyStatusSnapshot | null; statusError: string | null; refreshing: boolean; connected: boolean; isEn: boolean }): string {
  if (status?.detectedSystemProxy) return isEn ? `Following system proxy: ${status.detectedSystemProxy}` : `跟随系统代理: ${status.detectedSystemProxy}`
  if (status) return isEn ? "Following system proxy: none detected (direct)" : "跟随系统代理: 当前未检测到系统代理（直连）"
  if (statusError) return isEn ? "Following system proxy: detection failed (click refresh to retry)" : "跟随系统代理: 系统代理探测失败（点击刷新重试）"
  if (connected && refreshing) return isEn ? "Following system proxy: detecting..." : "跟随系统代理: 正在检测系统代理…"
  return isEn ? "Following system proxy: waiting for daemon..." : "跟随系统代理: 等待检测系统代理…"
}

const EMPTY_DRAFT = { name: "", protocol: "http" as "http" | "socks5", address: "127.0.0.1:7890" }
const GHOST_BTN = "inline-flex h-7 items-center gap-1 rounded-lg px-2 text-[11.5px] font-medium text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-45 cursor-pointer"

export function NetworkProxySettingsPanel({ client, connected, settings, activeLocale, onUpdateSection, onToast }: NetworkProxySettingsPanelProps) {
  const isEn = activeLocale === "en"
  const L = (en: string, zh: string) => (isEn ? en : zh)
  const config: NetworkProxyConfig = useMemo(() => normalizeNetworkProxyConfig(settings?.values?.network), [settings?.values?.network])
  const [st, setSt] = useState({ status: null as NetworkProxyStatusSnapshot | null, statusError: null as string | null, refreshing: false, saving: false, testingKey: null as string | null, testResult: null as NetworkProxyTestResult | null, addingOpen: false })
  const [draft, setDraft] = useState(EMPTY_DRAFT)
  const [draftNoProxy, setDraftNoProxy] = useState(config.noProxy)
  const patchSt = useCallback((p: Partial<typeof st>) => setSt((prev) => ({ ...prev, ...p })), [])

  useEffect(() => { setDraftNoProxy(config.noProxy) }, [config.noProxy])

  const loadStatus = useCallback(async () => {
    if (!connected) return
    patchSt({ refreshing: true })
    try { patchSt({ status: await fetchNetworkProxyStatus(client.getTarget().baseUrl, client.getAuthToken()), statusError: null }) }
    catch (err) { patchSt({ statusError: toErrMsg(err) }) }
    finally { patchSt({ refreshing: false }) }
  }, [client, connected, patchSt])

  useEffect(() => { void loadStatus() }, [loadStatus, settings?.revision])
  useEffect(() => {
    if (!connected || typeof window === "undefined") return
    const onFocus = () => void loadStatus()
    window.addEventListener("focus", onFocus)
    return () => window.removeEventListener("focus", onFocus)
  }, [connected, loadStatus])

  const patchNetwork = async (patch: Partial<NetworkProxyConfig>) => {
    patchSt({ saving: true })
    try {
      await onUpdateSection("network", patch as Record<string, unknown>)
      void loadStatus()
    } catch (err) { onToast?.(toErrMsg(err)) } finally { patchSt({ saving: false }) }
  }

  const runProxyTest = async (key: string, payload: { mode?: string; proxyUrl?: string }) => {
    if (!connected) return
    patchSt({ testingKey: key, testResult: null })
    try { patchSt({ testResult: await testNetworkProxy(client.getTarget().baseUrl, payload, client.getAuthToken()) }) }
    catch (err) { patchSt({ testResult: { ok: false, message: toErrMsg(err) } }) }
    finally {
      patchSt({ testingKey: null })
      if (key === "global" || config.mode === "auto") void loadStatus()
    }
  }

  const handleAddProxy = async () => {
    const addr = draft.address.trim()
    if (!addr) return
    const url = addr.includes("://") ? addr : `${draft.protocol}://${addr}`
    const name = draft.name.trim() || url
    const entry = { id: `proxy-${Date.now().toString(36)}`, name, url }
    await patchNetwork({ savedProxies: [...config.savedProxies, entry], ...(config.mode === "custom" && !config.customProxyId ? { customProxyId: entry.id } : {}) })
    setDraft(EMPTY_DRAFT)
    patchSt({ addingOpen: false })
    onToast?.(L(`Added proxy ${name}`, `已添加代理：${name}`))
  }

  const handleDeleteProxy = (id: string) => {
    const savedProxies = config.savedProxies.filter((p) => p.id !== id)
    const fb = savedProxies[0]?.id ?? ""
    return patchNetwork({ savedProxies, ...(config.customProxyId === id ? { customProxyId: fb } : {}), ...(config.pluginDownloadProxyId === id ? { pluginDownloadProxyId: fb } : {}), ...(config.appUpdateProxyId === id ? { appUpdateProxyId: fb } : {}) })
  }

  const activeCustomUrl = config.savedProxies.find((p) => p.id === config.customProxyId)?.url || config.customProxyUrl || config.savedProxies[0]?.url || ""
  const scopeOpts: { value: ScopeProxyMode; label: string }[] = [{ value: "inherit", label: L("Same as above", "同上") }, { value: "direct", label: L("Direct", "直连") }, { value: "custom", label: L("Custom", "自定义") }]
  const scopes = [
    { label: L("Plugin Downloads", "插件下载"), mode: config.pluginDownloadMode, proxyId: config.pluginDownloadProxyId, modeKey: "pluginDownloadMode" as const, proxyKey: "pluginDownloadProxyId" as const },
    { label: L("App Updates", "应用更新"), mode: config.appUpdateMode, proxyId: config.appUpdateProxyId, modeKey: "appUpdateMode" as const, proxyKey: "appUpdateProxyId" as const },
  ]
  const renderCustomSelect = (selectedId: string, onChangeId: (id: string) => void) => config.savedProxies.length === 0
    ? <div className="mt-2 text-[11.5px] text-[var(--ai4j-text-muted)]">{L("Add a saved proxy below to select it here.", "请先在下方代理列表点击「添加代理」。")}</div>
    : <select value={selectedId || config.savedProxies[0]?.id || ""} disabled={st.saving} onChange={(e) => onChangeId(e.target.value)} className={cn(SETTINGS_INPUT_CLS, "mt-2 font-mono")}>{config.savedProxies.map((p) => <option key={p.id} value={p.id}>{p.name === p.url ? p.url : `${p.name} (${p.url})`}</option>)}</select>

  const proxyStatusText = config.mode === "auto" ? formatSystemProxyLabel({ status: st.status, statusError: st.statusError, refreshing: st.refreshing, connected, isEn }) : config.mode === "off" ? L("Direct connection (proxy disabled)", "已关闭代理（直连）") : activeCustomUrl ? L(`Custom proxy: ${activeCustomUrl}`, `自定义代理: ${activeCustomUrl}`) : L("Custom proxy (not selected)", "自定义代理（未选择）")

  return (
    <div className="mx-auto max-w-2xl space-y-5">
      <SettingsSectionHeader title={L("Network & Proxy", "网络与代理")} subtitle={L("Automatically tracks OS proxy toggles and evicts stale connections on retry. Configure independent policies for plugins and updates.", "自动跟随系统代理变化，关闭/切换代理后重试将自动刷新网络环境与连接池；支持为插件下载与应用更新独立指定策略。")} />
      <div className={SETTINGS_DIVIDE_CARD_CLS}>
        <SettingsRow title={L("Proxy", "代理")} description={
          <div className="flex items-center gap-1.5">
            <span data-testid="network-proxy-system-status" className="font-mono text-[11.5px]">{proxyStatusText}</span>
            {config.mode === "auto" && <button type="button" data-testid="network-proxy-refresh-btn" disabled={st.refreshing || !connected} onClick={() => void loadStatus()} title={L("Re-detect system proxy", "重新探测系统代理")} className="rounded p-0.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"><RefreshCw className={cn("h-3 w-3", st.refreshing && "animate-spin")} /></button>}
          </div>
        } control={
          <>
            <button type="button" data-testid="network-proxy-test-btn" disabled={!connected || st.testingKey !== null} onClick={() => void runProxyTest("global", { mode: config.mode, proxyUrl: config.mode === "custom" ? activeCustomUrl : undefined })} className={GHOST_BTN}>{st.testingKey === "global" && <Loader2 className="h-3 w-3 animate-spin" />}<span>{L("Test", "测试")}</span></button>
            <SegmentedControl<GlobalProxyMode> size="sm" disabled={st.saving} value={config.mode} onValueChange={(mode) => void patchNetwork({ mode })} options={[{ value: "auto", label: L("Auto", "自动") }, { value: "off", label: L("Off", "关闭") }, { value: "custom", label: L("Custom", "自定义") }]} />
          </>
        }>
          {config.mode === "custom" && renderCustomSelect(config.customProxyId, (customProxyId) => void patchNetwork({ customProxyId }))}
          {st.testResult && (
            <div data-testid="network-proxy-test-result" className={cn("mt-2.5 flex items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-[11.5px]", st.testResult.ok ? "bg-emerald-500/10 text-emerald-700 dark:text-emerald-300" : "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]")}>
              {st.testResult.ok ? <CheckCircle2 className="h-3.5 w-3.5 shrink-0" /> : <XCircle className="h-3.5 w-3.5 shrink-0" />}
              <span className="truncate font-mono">{st.testResult.message}{st.testResult.effectiveProxy ? ` · ${st.testResult.effectiveProxy}` : ""}</span>
            </div>
          )}
        </SettingsRow>
        {scopes.map((sc) => (
          <SettingsRow key={sc.modeKey} title={sc.label} control={<SegmentedControl<ScopeProxyMode> size="sm" disabled={st.saving} value={sc.mode} onValueChange={(next) => void patchNetwork({ [sc.modeKey]: next })} options={scopeOpts} />}>
            {sc.mode === "custom" && renderCustomSelect(sc.proxyId, (id) => void patchNetwork({ [sc.proxyKey]: id }))}
          </SettingsRow>
        ))}
        <SettingsRow title={L("Bypass Hosts (NO_PROXY)", "直连白名单 (NO_PROXY)")} description={L("Comma-separated domains/IPs that always connect directly", "逗号分隔，本地服务与内网地址始终直连")} control={
          <input type="text" value={draftNoProxy} onChange={(e) => setDraftNoProxy(e.target.value)} onBlur={() => { if (draftNoProxy !== config.noProxy) void patchNetwork({ noProxy: draftNoProxy }) }} onKeyDown={(e) => {
            if (e.key !== "Enter") return
            e.preventDefault()
            e.currentTarget.blur()
          }} className={cn(SETTINGS_INPUT_CLS, "w-60 font-mono text-[11.5px]")} />
        } />
      </div>

      <div className="space-y-2">
        <div className="px-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]">{L("Saved Proxies", "代理")}</div>
        <div className={SETTINGS_DIVIDE_CARD_CLS}>
          {config.savedProxies.map((entry) => (
            <div key={entry.id} className="flex flex-wrap items-center justify-between gap-3 px-[var(--ai4j-panel-px)] py-3">
              <div className="min-w-0 flex-1"><div className="truncate text-[13px] font-medium text-[var(--ai4j-text-primary)]">{entry.name}</div><div className="truncate font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">{entry.url}</div></div>
              <div className="flex shrink-0 items-center gap-1.5">
                <button type="button" disabled={!connected || st.testingKey !== null} onClick={() => void runProxyTest(entry.id, { proxyUrl: entry.url })} className={GHOST_BTN}>{st.testingKey === entry.id && <Loader2 className="h-3 w-3 animate-spin" />}<span>{L("Test", "测试")}</span></button>
                <button type="button" disabled={st.saving} onClick={() => void handleDeleteProxy(entry.id)} title={L("Remove proxy", "删除代理")} className="inline-flex h-7 w-7 items-center justify-center rounded-lg text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-danger-soft)] hover:text-[var(--ai4j-danger)] cursor-pointer"><Trash2 className="h-3.5 w-3.5" /></button>
              </div>
            </div>
          ))}
          {st.addingOpen ? (
            <div className="space-y-2.5 px-[var(--ai4j-panel-px)] py-3.5">
              <div className="flex flex-wrap items-center gap-2">
                <select value={draft.protocol} onChange={(e) => setDraft((p) => ({ ...p, protocol: e.target.value as "http" | "socks5" }))} className={SETTINGS_INPUT_CLS}><option value="http">HTTP</option><option value="socks5">SOCKS5</option></select>
                <input type="text" value={draft.name} onChange={(e) => setDraft((p) => ({ ...p, name: e.target.value }))} placeholder={L("Label (e.g. Clash)", "名称（如 Clash）")} className={cn(SETTINGS_INPUT_CLS, "w-36")} />
                <input type="text" value={draft.address} onChange={(e) => setDraft((p) => ({ ...p, address: e.target.value }))} placeholder="127.0.0.1:7890" className={cn(SETTINGS_INPUT_CLS, "min-w-[180px] flex-1 font-mono")} />
              </div>
              <div className="flex items-center justify-end gap-2">
                <button type="button" onClick={() => patchSt({ addingOpen: false })} className="h-7 rounded-lg px-2.5 text-[12px] text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer">{L("Cancel", "取消")}</button>
                <button type="button" disabled={st.saving || !draft.address.trim()} onClick={() => void handleAddProxy()} className="h-7 rounded-lg bg-[var(--ai4j-accent)] px-3 text-[12px] font-medium text-[var(--ai4j-accent-fg)] disabled:opacity-45 cursor-pointer">{L("Save", "保存")}</button>
              </div>
            </div>
          ) : (
            <div className="flex items-center justify-between px-[var(--ai4j-panel-px)] py-3">
              <span className="text-[12px] text-[var(--ai4j-text-dim)]">{config.savedProxies.length === 0 ? L("No custom proxies saved yet", "暂未添加自定义代理") : L(`${config.savedProxies.length} saved proxy(ies)`, `已保存 ${config.savedProxies.length} 个代理`)}</span>
              <button type="button" onClick={() => patchSt({ addingOpen: true })} className={GHOST_BTN}><Plus className="h-3.5 w-3.5" /><span>{L("Add Proxy", "添加代理")}</span></button>
            </div>
          )}
        </div>
      </div>
    </div>
  )
}

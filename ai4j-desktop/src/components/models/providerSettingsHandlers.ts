import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { findModelDescriptor } from "@/lib/trajectoryHydrator"
import type { ModelDescriptor, ProviderConfigSnapshot, SessionSnapshot } from "@/types"

export interface ProviderSettingsHandlerCtx {
  client: DesktopDaemonClient
  session: {
    config: ProviderConfigSnapshot | null
    modelCatalog: ModelDescriptor[]
    set: {
      setConfig: (c: ProviderConfigSnapshot) => void
      setModelCatalog: (items: ModelDescriptor[]) => void
      setActiveModelMeta: (m: ModelDescriptor | null) => void
    }
    applySnapshot: (snap: SessionSnapshot, opts?: { syncBusy?: boolean }) => void
  }
  showToast: (msg: string) => void
  t: TFunction
}

export async function handleSettingsFetchModels(
  ctx: ProviderSettingsHandlerCtx,
  inp: { profileName?: string; provider?: string; baseUrl: string; apiKey?: string },
) {
  const res = await ctx.client.fetchModels(inp)
  const activeProf = (ctx.session.config?.activeProfile || "").trim()
  const isActiveTarget = inp.profileName
    ? (!activeProf || inp.profileName.trim().toLowerCase() === activeProf.toLowerCase())
    : (!activeProf && (!ctx.session.config?.baseUrl || ctx.session.config.baseUrl === inp.baseUrl))
  if (isActiveTarget && Array.isArray(res.items) && res.items.length > 0) ctx.session.set.setModelCatalog(res.items)
  return res
}

export async function handleSettingsSaveProvider(
  ctx: ProviderSettingsHandlerCtx,
  inp: Parameters<DesktopDaemonClient["saveProvider"]>[0],
) {
  const res = await ctx.client.saveProvider(inp)
  ctx.session.set.setConfig(res.config)
  ctx.session.applySnapshot(res.session, { syncBusy: false })
  if (inp.enabledModels !== undefined && inp.customModels === undefined && !inp.createNew && !inp.model) {
    return
  }
  if (inp.activate === false) {
    const name = inp.profileName || res.config.profiles[res.config.profiles.length - 1]?.name || inp.provider
    ctx.showToast(ctx.t(inp.createNew ? "modelsView.addedProviderToast" : "modelsView.savedProviderToast", { name }))
  } else if (inp.customModels !== undefined) {
    ctx.showToast(ctx.t("modelsView.savedProviderToast", { name: inp.profileName || res.config.activeProfile || inp.provider }))
  } else if (inp.model) {
    const matched = findModelDescriptor(ctx.session.modelCatalog, inp.model)
    if (matched) ctx.session.set.setActiveModelMeta(matched)
    ctx.showToast(ctx.t("appWave3.modelSwitched", { model: inp.model }))
  }
}

export async function handleSettingsDeleteProvider(ctx: ProviderSettingsHandlerCtx, profileName: string) {
  const prevActive = (ctx.session.config?.activeProfile || "").trim()
  const res = await ctx.client.deleteProvider(profileName)
  ctx.session.set.setConfig(res.config)
  ctx.session.applySnapshot(res.session, { syncBusy: false })
  const noProvidersLeft = res.configured === false || (res.config?.profiles?.length ?? 0) === 0
  if (noProvidersLeft || (prevActive && prevActive.toLowerCase() === profileName.trim().toLowerCase())) {
    ctx.session.set.setModelCatalog([])
    ctx.session.set.setActiveModelMeta(null)
  }
  ctx.showToast(ctx.t("modelsView.deletedToast", { name: res.deletedProfile || profileName }))
}

export const SETTINGS_GENERAL_ID = "general"
export const SETTINGS_APPEARANCE_ID = "appearance"
export const SETTINGS_MODELS_ID = "__models__"
export const SETTINGS_AGENTS_ID = "__agents__"
export const SETTINGS_COMPUTE_POOL_ID = "__compute_pool__"
export const SETTINGS_MEMORY_ID = "__memory__"
export const SETTINGS_KNOWLEDGE_SEARCH_ID = "__knowledge_search__"
export const SETTINGS_CENTER_ID = "__center__"
export const SETTINGS_REMOTE_ID = "__remote_access__"
export const SETTINGS_SYSTEM_ID = "__system__"
export const SETTINGS_DOCTOR_ID = "__doctor__"
export const SETTINGS_HOST_ID = "__host__"
export const SETTINGS_NETWORK_ID = "__network__"
export const SETTINGS_ABOUT_ID = "__about__"
export const SETTINGS_USAGE_ID = "__usage__"

export type SettingsSectionId =
  | typeof SETTINGS_GENERAL_ID
  | typeof SETTINGS_APPEARANCE_ID
  | typeof SETTINGS_MODELS_ID
  | typeof SETTINGS_AGENTS_ID
  | typeof SETTINGS_MEMORY_ID
  | typeof SETTINGS_KNOWLEDGE_SEARCH_ID
  | typeof SETTINGS_CENTER_ID
  | typeof SETTINGS_REMOTE_ID
  | typeof SETTINGS_DOCTOR_ID
  | typeof SETTINGS_HOST_ID
  | typeof SETTINGS_NETWORK_ID
  | typeof SETTINGS_USAGE_ID
  | typeof SETTINGS_ABOUT_ID

export type SettingsGroupId = SettingsSectionId

const SECTION_MAP: Record<string, SettingsSectionId> = {
  [SETTINGS_GENERAL_ID]: SETTINGS_GENERAL_ID,
  [SETTINGS_APPEARANCE_ID]: SETTINGS_APPEARANCE_ID,
  [SETTINGS_MODELS_ID]: SETTINGS_MODELS_ID,
  [SETTINGS_AGENTS_ID]: SETTINGS_AGENTS_ID,
  agents: SETTINGS_AGENTS_ID,
  [SETTINGS_COMPUTE_POOL_ID]: SETTINGS_MODELS_ID,
  [SETTINGS_MEMORY_ID]: SETTINGS_MEMORY_ID,
  [SETTINGS_KNOWLEDGE_SEARCH_ID]: SETTINGS_KNOWLEDGE_SEARCH_ID,
  knowledge: SETTINGS_KNOWLEDGE_SEARCH_ID,
  webSearch: SETTINGS_KNOWLEDGE_SEARCH_ID,
  docParser: SETTINGS_KNOWLEDGE_SEARCH_ID,
  [SETTINGS_CENTER_ID]: SETTINGS_CENTER_ID,
  [SETTINGS_REMOTE_ID]: SETTINGS_REMOTE_ID,
  [SETTINGS_SYSTEM_ID]: SETTINGS_DOCTOR_ID,
  [SETTINGS_DOCTOR_ID]: SETTINGS_DOCTOR_ID,
  doctor: SETTINGS_DOCTOR_ID,
  [SETTINGS_HOST_ID]: SETTINGS_HOST_ID,
  host: SETTINGS_HOST_ID,
  [SETTINGS_NETWORK_ID]: SETTINGS_NETWORK_ID,
  network: SETTINGS_NETWORK_ID,
  [SETTINGS_USAGE_ID]: SETTINGS_USAGE_ID,
  usage: SETTINGS_USAGE_ID,
  [SETTINGS_ABOUT_ID]: SETTINGS_ABOUT_ID,
  about: SETTINGS_ABOUT_ID,
}

export const resolveSettingsSection = (sectionId?: string | null): SettingsSectionId =>
  (sectionId && SECTION_MAP[sectionId]) || SETTINGS_GENERAL_ID

export const resolveSettingsGroup = resolveSettingsSection

export const isSystemSettingsSection = (sectionId: SettingsSectionId): boolean =>
  sectionId === SETTINGS_DOCTOR_ID
  || sectionId === SETTINGS_HOST_ID
  || sectionId === SETTINGS_NETWORK_ID
  || sectionId === SETTINGS_USAGE_ID
  || sectionId === SETTINGS_ABOUT_ID

export type SettingsRailGroupKey = "app" | "data" | "system"

const RAIL_GROUP_LABELS: Record<SettingsRailGroupKey, readonly [zh: string, en: string]> = {
  app: ["应用", "App"],
  data: ["数据与协作", "Data & Sync"],
  system: ["系统", "System"],
}

const SECTION_LABELS: Record<SettingsSectionId, readonly [zh: string, en: string]> = {
  [SETTINGS_GENERAL_ID]: ["常规", "General"],
  [SETTINGS_APPEARANCE_ID]: ["外观", "Appearance"],
  [SETTINGS_MODELS_ID]: ["模型与供应商", "Models & Providers"],
  [SETTINGS_AGENTS_ID]: ["Agent", "Agent"],
  [SETTINGS_MEMORY_ID]: ["记忆", "Memory"],
  [SETTINGS_KNOWLEDGE_SEARCH_ID]: ["知识与搜索", "Knowledge & Search"],
  [SETTINGS_CENTER_ID]: ["中心与同步", "Center & Sync"],
  [SETTINGS_REMOTE_ID]: ["手机与渠道", "Mobile & Channels"],
  [SETTINGS_DOCTOR_ID]: ["环境自检", "Doctor"],
  [SETTINGS_HOST_ID]: ["后台运行", "Background Service"],
  [SETTINGS_NETWORK_ID]: ["网络与代理", "Network & Proxy"],
  [SETTINGS_USAGE_ID]: ["用量与统计", "Usage & Cost"],
  [SETTINGS_ABOUT_ID]: ["更新与关于", "Updates & About"],
}

const isEnglishLocale = (locale?: string | null): boolean =>
  Boolean(locale && locale.toLowerCase().startsWith("en"))

export const getSettingsRailGroupLabel = (group: SettingsRailGroupKey, locale?: string | null): string =>
  RAIL_GROUP_LABELS[group][isEnglishLocale(locale) ? 1 : 0]

export const getSettingsSectionLabel = (sectionId: SettingsSectionId, locale?: string | null): string =>
  SECTION_LABELS[sectionId][isEnglishLocale(locale) ? 1 : 0]

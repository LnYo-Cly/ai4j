import i18n from "i18next"
import { initReactI18next } from "react-i18next"
import { artifactReviewEn, artifactReviewZh } from "./artifactReviewLocales"
import { a2aEn, a2aZh } from "./a2aLocales"
import { centerM2En, centerM2Zh } from "./centerDispatchLocales"
import { localHubEn, localHubZh } from "./localHubLocales"
import { en } from "./locales/en"
import { centerW08En, centerW08Zh } from "./locales/centerMembers"
import { appearanceEn, appearanceZh } from "./locales/viewsAppearance"
import { chatAiEn, chatAiZh } from "./locales/viewsChatAi"
import { viewsKnowledgeEn, viewsKnowledgeZh } from "./locales/viewsKnowledge"
import { viewsKnowledgeV2En, viewsKnowledgeV2Zh } from "./locales/viewsKnowledgeV2"
import { viewsKnowledgeV3En, viewsKnowledgeV3Zh } from "./locales/viewsKnowledgeV3"
import { m105En, m105Zh } from "./locales/viewsM105"
import { modernUiEn, modernUiZh } from "./locales/viewsModernUi"
import { overviewPanelEn, overviewPanelZh } from "./locales/viewsOverviewPanel"
import { wave2UiEn, wave2UiZh } from "./locales/viewsCollaborationUi"
import { wave3UiEn, wave3UiZh } from "./locales/viewsAdeUi"
import { zhCN } from "./locales/zh-CN"
import { meshEn, meshZh } from "./meshLocales"

export type AppLocale = "zh-CN" | "en"

const STORAGE_KEY = "ai4j-desktop-lang"

function detectInitialLocale(): AppLocale {
  try {
    const saved = window.localStorage.getItem(STORAGE_KEY)
    if (saved === "zh-CN" || saved === "en") return saved
    if ((window.navigator.language || "").toLowerCase().startsWith("en")) return "en"
  } catch {
    // ignore storage errors
  }
  return "zh-CN"
}

const BUNDLES: ReadonlyArray<readonly [Record<string, unknown>, Record<string, unknown>]> = [
  [artifactReviewZh, artifactReviewEn],
  [zhCN, en],
  [chatAiZh, chatAiEn],
  [appearanceZh, appearanceEn],
  [modernUiZh, modernUiEn],
  [m105Zh, m105En],
  [overviewPanelZh, overviewPanelEn],
  [wave2UiZh, wave2UiEn],
  [wave3UiZh, wave3UiEn],
  [{ palette: { ...zhCN.palette, ...modernUiZh.palette } }, { palette: { ...en.palette, ...modernUiEn.palette } }],
  [viewsKnowledgeZh, viewsKnowledgeEn],
  [viewsKnowledgeV2Zh, viewsKnowledgeV2En],
  [viewsKnowledgeV3Zh, viewsKnowledgeV3En],
  [meshZh, meshEn],
  [localHubZh, localHubEn],
  [a2aZh, a2aEn],
  [centerM2Zh, centerM2En],
  [centerW08Zh, centerW08En],
]

const mergeLocale = (idx: 0 | 1) => Object.assign({}, ...BUNDLES.map((pair) => pair[idx]))

const initialLocale = typeof window !== "undefined" ? detectInitialLocale() : "zh-CN"

void i18n.use(initReactI18next).init({
  resources: {
    "zh-CN": { translation: mergeLocale(0) },
    en: { translation: mergeLocale(1) },
  },
  lng: initialLocale,
  fallbackLng: "zh-CN",
  interpolation: { escapeValue: false },
})

const toHtmlLang = (loc: AppLocale) => (loc === "en" ? "en" : "zh-Hans")

if (typeof document !== "undefined") {
  document.documentElement.lang = toHtmlLang(initialLocale)
}

i18n.on("languageChanged", (lng) => {
  const normalized: AppLocale = lng.startsWith("en") ? "en" : "zh-CN"
  if (typeof document !== "undefined") document.documentElement.lang = toHtmlLang(normalized)
  try {
    window.localStorage.setItem(STORAGE_KEY, normalized)
  } catch {
    // ignore
  }
})

export function getAppLocale(): AppLocale {
  return i18n.language?.startsWith("en") ? "en" : "zh-CN"
}

export function setAppLanguage(locale: AppLocale) {
  void i18n.changeLanguage(locale)
}

export function toggleAppLanguage(): AppLocale {
  const next: AppLocale = getAppLocale() === "zh-CN" ? "en" : "zh-CN"
  void i18n.changeLanguage(next)
  return next
}

export default i18n

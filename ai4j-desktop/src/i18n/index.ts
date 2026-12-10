import i18n from "i18next"
import { initReactI18next } from "react-i18next"
import { a2aEn, a2aZh } from "./a2aLocales"
import { centerM2En, centerM2Zh } from "./centerM2Locales"
import { en } from "./locales/en"
import { appearanceEn, appearanceZh } from "./locales/viewsAppearance"
import { chatAiEn, chatAiZh } from "./locales/viewsChatAi"
import { modernUiEn, modernUiZh } from "./locales/viewsModernUi"
import { m105En, m105Zh } from "./locales/viewsM105"
import { overviewPanelEn, overviewPanelZh } from "./locales/viewsOverviewPanel"
import { wave2UiEn, wave2UiZh } from "./locales/viewsWave2Ui"
import { wave3UiEn, wave3UiZh } from "./locales/viewsWave3Ui"
import { viewsKnowledgeEn } from "./locales/viewsKnowledgeEn"
import { viewsKnowledgeV2En } from "./locales/viewsKnowledgeV2En"
import { viewsKnowledgeV2Zh } from "./locales/viewsKnowledgeV2Zh"
import { viewsKnowledgeV3En } from "./locales/viewsKnowledgeV3En"
import { viewsKnowledgeV3Zh } from "./locales/viewsKnowledgeV3Zh"
import { viewsKnowledgeZh } from "./locales/viewsKnowledgeZh"
import { zhCN } from "./locales/zh-CN"
import { localHubEn, localHubZh } from "./localHubLocales"
import { meshEn, meshZh } from "./meshLocales"

export type AppLocale = "zh-CN" | "en"

const STORAGE_KEY = "ai4j-desktop-lang"

function detectInitialLocale(): AppLocale {
  try {
    const saved = window.localStorage.getItem(STORAGE_KEY)
    if (saved === "zh-CN" || saved === "en") return saved
    const navLang = (window.navigator.language || "").toLowerCase()
    if (navLang.startsWith("en")) return "en"
  } catch {
    // ignore storage errors
  }
  return "zh-CN"
}

const initialLocale = typeof window !== "undefined" ? detectInitialLocale() : "zh-CN"

void i18n.use(initReactI18next).init({
  resources: {
    "zh-CN": {
      translation: {
        ...zhCN,
        ...chatAiZh,
        ...appearanceZh,
        ...modernUiZh,
        ...m105Zh,
        ...overviewPanelZh,
        ...wave2UiZh,
        ...wave3UiZh,
        palette: { ...zhCN.palette, ...modernUiZh.palette },
        ...viewsKnowledgeZh,
        ...viewsKnowledgeV2Zh,
        ...viewsKnowledgeV3Zh,
        ...meshZh,
        ...localHubZh,
        ...a2aZh,
        ...centerM2Zh,
      },
    },
    en: {
      translation: {
        ...en,
        ...chatAiEn,
        ...appearanceEn,
        ...modernUiEn,
        ...m105En,
        ...overviewPanelEn,
        ...wave2UiEn,
        ...wave3UiEn,
        palette: { ...en.palette, ...modernUiEn.palette },
        ...viewsKnowledgeEn,
        ...viewsKnowledgeV2En,
        ...viewsKnowledgeV3En,
        ...meshEn,
        ...localHubEn,
        ...a2aEn,
        ...centerM2En,
      },
    },
  },
  lng: initialLocale,
  fallbackLng: "zh-CN",
  interpolation: {
    escapeValue: false,
  },
})

if (typeof document !== "undefined") {
  document.documentElement.lang = initialLocale
}

i18n.on("languageChanged", (lng) => {
  const normalized: AppLocale = lng.startsWith("en") ? "en" : "zh-CN"
  if (typeof document !== "undefined") {
    document.documentElement.lang = normalized
  }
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

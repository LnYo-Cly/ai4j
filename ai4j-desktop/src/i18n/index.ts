import i18n, { type Callback } from "i18next"
import { initReactI18next } from "react-i18next"
import { zhLocaleBundle } from "./zhLocaleBundle"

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

const initialLocale: AppLocale = typeof window !== "undefined" ? detectInitialLocale() : "zh-CN"

void i18n.use(initReactI18next).init({
  resources: {
    "zh-CN": { translation: zhLocaleBundle },
  },
  lng: "zh-CN",
  fallbackLng: "zh-CN",
  interpolation: { escapeValue: false },
})

let enLoadPromise: Promise<void> | null = null

/** Lazily loads and attaches the inactive locale bundle on demand. */
export async function ensureLocaleLoaded(locale: AppLocale): Promise<void> {
  if (locale === "zh-CN" || i18n.hasResourceBundle("en", "translation")) return
  if (!enLoadPromise) {
    enLoadPromise = import("./enLocaleBundle")
      .then(({ enLocaleBundle }) => {
        if (!i18n.hasResourceBundle("en", "translation")) {
          i18n.addResourceBundle("en", "translation", enLocaleBundle, true, true)
        }
      })
      .catch((err) => {
        enLoadPromise = null
        throw err
      })
  }
  await enLoadPromise
}

const rawChangeLanguage = i18n.changeLanguage.bind(i18n)
let changeSeq = 0

i18n.changeLanguage = (async (lng?: string, callback?: Callback) => {
  const seq = ++changeSeq
  const normalized: AppLocale = lng?.startsWith("en") ? "en" : "zh-CN"
  if (normalized === "en") {
    await ensureLocaleLoaded("en")
  }
  if (seq !== changeSeq) {
    const t = i18n.getFixedT(i18n.language)
    callback?.(null, t)
    return t
  }
  return rawChangeLanguage(lng, callback)
}) as typeof i18n.changeLanguage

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

if (initialLocale === "en") {
  void i18n.changeLanguage("en")
}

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

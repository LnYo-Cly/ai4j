import fs from "node:fs"
import path from "node:path"
import { ConfigError, toPosixPath } from "./config.mjs"

export function buildFallbackBaseline(config) {
  const baseline = { version: 2, limits: { ...config.limits }, files: {} }
  for (const ratchet of config.ratchets) {
    if (ratchet.kind === "per-file-count") baseline[ratchet.baselineSection] = {}
    else baseline[ratchet.baselineKey] = 0
  }
  return baseline
}

export function loadBaseline(config) {
  if (!config.baselinePath) {
    return { baseline: buildFallbackBaseline(config), exists: false, relPath: null }
  }
  const relPath = toPosixPath(path.relative(config.root, config.baselinePath))
  if (!fs.existsSync(config.baselinePath)) {
    return { baseline: buildFallbackBaseline(config), exists: false, relPath }
  }
  let parsed
  try {
    parsed = JSON.parse(fs.readFileSync(config.baselinePath, "utf8"))
  } catch (error) {
    throw new ConfigError(`Failed to parse baseline ${relPath}: ${error.message}`)
  }
  return { baseline: parsed, exists: true, relPath }
}

export function computeBaselineUpdate(config, baselineInfo, state) {
  const baseline = baselineInfo.baseline
  const { allowRaise, currentLargeFiles, currentRatchets } = state
  const nextFiles = {}
  for (const key of Object.keys(currentLargeFiles).sort()) {
    const current = currentLargeFiles[key]
    const previous = (baseline.files || {})[key]
    if (!allowRaise && (previous === undefined || current > previous)) {
      return {
        ok: false,
        error: `Refusing to raise/add file-size baseline for ${key} (${previous ?? "unlisted"} -> ${current}). Pass --allow-raise only if explicitly justified.`,
      }
    }
    nextFiles[key] = current
  }
  const nextBaseline = { ...baseline }
  nextBaseline.version = baseline.version ?? 2
  nextBaseline.description =
    baseline.description ||
    "Ratchet baseline for legacy large files, direct .getStore() calls, and Desktop text-[12px] density. Values may shrink or be removed, NEVER grow. New files must stay <= limits and must not call .getStore()."
  nextBaseline.limits = { ...config.limits }
  for (const ratchet of config.ratchets) {
    if (ratchet.kind === "per-file-count") {
      const currentMap = currentRatchets.get(ratchet.id)
      const previousSection = baseline[ratchet.baselineSection] || {}
      const nextSection = {}
      for (const key of Object.keys(currentMap).sort()) {
        const current = currentMap[key]
        const previous = previousSection[key]
        if (!allowRaise && (previous === undefined || current > previous)) {
          return {
            ok: false,
            error: `Refusing to raise/add ${ratchet.baselineSection} baseline for ${key} (${previous ?? "unlisted"} -> ${current}). Pass --allow-raise only if explicitly justified.`,
          }
        }
        nextSection[key] = current
      }
      nextBaseline[ratchet.baselineSection] = nextSection
    } else {
      const current = currentRatchets.get(ratchet.id)
      const previous = baseline[ratchet.baselineKey]
      if (!allowRaise && typeof previous === "number" && current > previous) {
        return {
          ok: false,
          error: `Refusing to raise ${ratchet.baselineKey} baseline (${previous} -> ${current}). Pass --allow-raise only if explicitly justified.`,
        }
      }
      nextBaseline[ratchet.baselineKey] = current
    }
  }
  nextBaseline.files = nextFiles
  if (!config.baselinePath) {
    return { ok: false, error: "No baselinePath configured; cannot update baseline." }
  }
  fs.writeFileSync(config.baselinePath, JSON.stringify(nextBaseline, null, 2) + "\n", "utf8")
  return { ok: true, path: baselineInfo.relPath, baseline: nextBaseline }
}

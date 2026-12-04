export interface WorkspaceFolderDraft {
  path: string
  alias?: string
  writable?: boolean
}

export function normalizeFolderPath(raw: string): string {
  const trimmed = (raw || "").trim()
  if (!trimmed) return ""
  // Preserve bare root paths like "/" or "C:\"
  if (trimmed === "/" || /^[a-zA-Z]:[\\/]?$/.test(trimmed)) {
    return trimmed
  }
  return trimmed.replace(/[\\/]+$/, "")
}

export function folderPathKey(raw: string): string {
  return normalizeFolderPath(raw).replace(/\\/g, "/").toLowerCase()
}

export function folderBasename(raw: string): string {
  const norm = normalizeFolderPath(raw).replace(/\\/g, "/")
  if (!norm) return ""
  const parts = norm.split("/").filter(Boolean)
  return parts[parts.length - 1] || norm
}

export function normalizeAdditionalFolders(
  primaryPath: string,
  folders: WorkspaceFolderDraft[] | undefined | null,
): WorkspaceFolderDraft[] {
  const primaryKey = folderPathKey(primaryPath)
  const seen = new Set<string>()
  const out: WorkspaceFolderDraft[] = []
  for (const item of folders ?? []) {
    const clean = normalizeFolderPath(item?.path ?? "")
    if (!clean) continue
    const key = folderPathKey(clean)
    if (!key || key === primaryKey || seen.has(key)) continue
    seen.add(key)
    out.push({
      path: clean,
      ...(item.alias?.trim() ? { alias: item.alias.trim() } : {}),
      writable: Boolean(item.writable),
    })
  }
  return out
}

export function addAdditionalFolder(
  primaryPath: string,
  additionalFolders: WorkspaceFolderDraft[],
  incomingPath: string,
  writable = false,
): WorkspaceFolderDraft[] {
  const clean = normalizeFolderPath(incomingPath)
  if (!clean) return additionalFolders
  return normalizeAdditionalFolders(primaryPath, [
    ...additionalFolders,
    { path: clean, writable: Boolean(writable) },
  ])
}

export function removeAdditionalFolder(
  additionalFolders: WorkspaceFolderDraft[],
  targetPath: string,
): WorkspaceFolderDraft[] {
  const targetKey = folderPathKey(targetPath)
  return additionalFolders.filter((f) => folderPathKey(f.path) !== targetKey)
}

export function toggleAdditionalFolderWritable(
  additionalFolders: WorkspaceFolderDraft[],
  targetPath: string,
): WorkspaceFolderDraft[] {
  const targetKey = folderPathKey(targetPath)
  return additionalFolders.map((f) =>
    folderPathKey(f.path) === targetKey ? { ...f, writable: !f.writable } : f,
  )
}

export function promoteFolderToPrimary(
  currentPrimaryPath: string,
  additionalFolders: WorkspaceFolderDraft[],
  newPrimaryPath: string,
): { primaryPath: string; additionalFolders: WorkspaceFolderDraft[] } {
  const cleanCurrent = normalizeFolderPath(currentPrimaryPath)
  const cleanNext = normalizeFolderPath(newPrimaryPath)
  if (!cleanNext || folderPathKey(cleanNext) === folderPathKey(cleanCurrent)) {
    return {
      primaryPath: cleanCurrent,
      additionalFolders: normalizeAdditionalFolders(cleanCurrent, additionalFolders),
    }
  }
  const remaining = additionalFolders.filter((f) => folderPathKey(f.path) !== folderPathKey(cleanNext))
  // Preserve the previous primary folder in additionalFolders unless user explicitly removes it later.
  const nextAdditional = cleanCurrent
    ? [{ path: cleanCurrent, writable: false }, ...remaining]
    : remaining
  return {
    primaryPath: cleanNext,
    additionalFolders: normalizeAdditionalFolders(cleanNext, nextAdditional),
  }
}

export function removePrimaryFolder(
  currentPrimaryPath: string,
  additionalFolders: WorkspaceFolderDraft[],
): { primaryPath: string; additionalFolders: WorkspaceFolderDraft[] } | null {
  const normalized = normalizeAdditionalFolders(currentPrimaryPath, additionalFolders)
  if (normalized.length === 0) {
    return null
  }
  const [promoted, ...rest] = normalized
  return {
    primaryPath: promoted.path,
    additionalFolders: rest,
  }
}

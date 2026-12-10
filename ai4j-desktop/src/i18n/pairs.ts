export type LocalePair = readonly [zh: string, en: string]
export type LocalePairDict = Readonly<Record<string, LocalePair>>
export type LocalePairTree = { readonly [key: string]: LocalePair | LocalePairTree }

export type ExpandedLocale<T> = {
  readonly [K in keyof T]: T[K] extends LocalePair
    ? string
    : T[K] extends LocalePairTree
      ? ExpandedLocale<T[K]>
      : never
}

function assignPath(target: Record<string, unknown>, key: string, value: string): void {
  if (!key.includes(".")) {
    target[key] = value
    return
  }
  const parts = key.split(".")
  let cursor = target
  for (let i = 0; i < parts.length - 1; i++) {
    const seg = parts[i]
    const next = cursor[seg]
    if (!next || typeof next !== "object" || Array.isArray(next)) {
      cursor[seg] = {}
    }
    cursor = cursor[seg] as Record<string, unknown>
  }
  cursor[parts[parts.length - 1]] = value
}

function expandBranch(input: LocalePairTree): { zh: Record<string, unknown>; en: Record<string, unknown> } {
  const zh: Record<string, unknown> = {}
  const en: Record<string, unknown> = {}
  for (const [key, value] of Object.entries(input)) {
    if (Array.isArray(value)) {
      assignPath(zh, key, value[0])
      assignPath(en, key, value[1])
    } else {
      const child = expandBranch(value as LocalePairTree)
      zh[key] = child.zh
      en[key] = child.en
    }
  }
  return { zh, en }
}

/** Expand a flat or nested `[zh, en]` pair tree into strictly typed `{ zh, en }` locale objects. */
export function expandLocalePairs<const T extends LocalePairTree>(
  tree: T,
): { zh: ExpandedLocale<T>; en: ExpandedLocale<T> } {
  return expandBranch(tree) as { zh: ExpandedLocale<T>; en: ExpandedLocale<T> }
}

/** Expand top-level namespaces containing dot-path `[zh, en]` entries into nested `{ zh, en }` objects. */
export function expandDotNamespaces<const K extends string>(
  namespaces: Readonly<Record<K, LocalePairDict>>,
): { zh: Record<K, Record<string, any>>; en: Record<K, Record<string, any>> } {
  const zh = {} as Record<K, Record<string, any>>
  const en = {} as Record<K, Record<string, any>>
  for (const [ns, pairs] of Object.entries(namespaces) as Array<[K, LocalePairDict]>) {
    const built = expandBranch(pairs)
    zh[ns] = built.zh
    en[ns] = built.en
  }
  return { zh, en }
}

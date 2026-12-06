/**
 * Zero-dependency terminal display width utilities for East Asian wide characters,
 * fullwidth punctuation, combining marks, and astral-plane emoji.
 */

export function isZeroWidthCodePoint(cp: number): boolean {
  if (cp === 0 || cp < 0x20 || (cp >= 0x7f && cp < 0xa0)) return true
  if (
    (cp >= 0x0300 && cp <= 0x036f) || // Combining Diacritical Marks
    (cp >= 0x1ab0 && cp <= 0x1aff) || // Combining Diacritical Marks Extended
    (cp >= 0x1dc0 && cp <= 0x1dff) || // Combining Diacritical Marks Supplement
    (cp >= 0x200b && cp <= 0x200f) || // Zero-width space / joiners / directional marks
    (cp >= 0x202a && cp <= 0x202e) || // Bidi formatting
    (cp >= 0x2060 && cp <= 0x206f) || // Word joiner / invisible operators
    (cp >= 0x20d0 && cp <= 0x20ff) || // Combining Diacritical Marks for Symbols
    (cp >= 0xfe00 && cp <= 0xfe0f) || // Variation Selectors
    (cp >= 0xfe20 && cp <= 0xfe2f) || // Combining Half Marks
    cp === 0xfeff || // BOM / ZWNBSP
    (cp >= 0xe0100 && cp <= 0xe01ef) // Variation Selectors Supplement
  ) {
    return true
  }
  return false
}

export function isWideCodePoint(cp: number): boolean {
  if (cp < 0x1100) return false
  return (
    (cp >= 0x1100 && cp <= 0x115f) || // Hangul Jamo init. consonants
    cp === 0x2329 ||
    cp === 0x232a ||
    (cp >= 0x2e80 && cp <= 0x303e) || // CJK Radicals, Kangxi, Symbols & Punctuation
    (cp >= 0x3041 && cp <= 0x33ff) || // Hiragana, Katakana, Bopomofo, CJK Compat
    (cp >= 0x3400 && cp <= 0x4dbf) || // CJK Unified Ideographs Ext A
    (cp >= 0x4e00 && cp <= 0xa4cf) || // CJK Unified Ideographs, Yi
    (cp >= 0xa960 && cp <= 0xa97f) || // Hangul Jamo Extended-A
    (cp >= 0xac00 && cp <= 0xd7a3) || // Hangul Syllables
    (cp >= 0xf900 && cp <= 0xfaff) || // CJK Compatibility Ideographs
    (cp >= 0xfe10 && cp <= 0xfe19) || // Vertical forms
    (cp >= 0xfe30 && cp <= 0xfe6f) || // CJK Compatibility Forms
    (cp >= 0xff01 && cp <= 0xff60) || // Fullwidth Forms
    (cp >= 0xffe0 && cp <= 0xffe6) || // Fullwidth Symbols
    (cp >= 0x1b000 && cp <= 0x1b0ff) || // Kana Supplement
    cp === 0x1f004 ||
    cp === 0x1f0cf ||
    (cp >= 0x1f170 && cp <= 0x1f251) || // Enclosed Ideographic / Alphanumeric Supplement
    (cp >= 0x1f300 && cp <= 0x1f64f) || // Misc Symbols & Pictographs, Emoticons
    (cp >= 0x1f680 && cp <= 0x1f6ff) || // Transport & Map Symbols
    (cp >= 0x1f900 && cp <= 0x1f9ff) || // Supplemental Symbols & Pictographs
    (cp >= 0x1fa70 && cp <= 0x1faff) || // Symbols & Pictographs Extended-A
    (cp >= 0x20000 && cp <= 0x3fffd) // CJK Unified Ideographs Ext B..H
  )
}

export function charDisplayWidth(codePoint: number): number {
  if (isZeroWidthCodePoint(codePoint)) return 0
  return isWideCodePoint(codePoint) ? 2 : 1
}

export function stringDisplayWidth(text: string): number {
  let width = 0
  for (const ch of text) {
    const cp = ch.codePointAt(0)
    if (cp !== undefined) {
      width += charDisplayWidth(cp)
    }
  }
  return width
}

/**
 * Clips text so its terminal cell width never exceeds `maxCols`.
 * Preserves surrogate pairs and avoids splitting CJK/wide glyphs.
 */
export function clipDisplayWidth(
  text: string,
  maxCols: number,
  options: { collapseWhitespace?: boolean } = {},
): string {
  const collapse = options.collapseWhitespace !== false
  const clean = collapse ? text.replace(/\s+/g, " ").trim() : text.replace(/\t/g, "  ")
  if (maxCols <= 0 || !clean) return ""
  if (stringDisplayWidth(clean) <= maxCols) return clean
  if (maxCols === 1) return "…"

  const limit = maxCols - 1
  let out = ""
  let used = 0
  for (const ch of clean) {
    const cp = ch.codePointAt(0)
    const w = cp !== undefined ? charDisplayWidth(cp) : 1
    if (used + w > limit) break
    out += ch
    used += w
  }
  return `${out}…`
}

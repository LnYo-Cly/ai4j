/** ISO/IEC 18004 QR Code encoder (Byte mode, Versions 1-10, ECC L/M) with local SVG output. */
export type QrErrorCorrectionLevel = "L" | "M"

// [ecPerBlock, g1Blocks, g1DataCw, g2Blocks, g2DataCw] for versions 1..10
type EcTuple = readonly [number, number, number, number, number]
const SPECS: Record<QrErrorCorrectionLevel, readonly EcTuple[]> = {
  L: [
    [7, 1, 19, 0, 0], [10, 1, 34, 0, 0], [15, 1, 55, 0, 0], [20, 1, 80, 0, 0], [26, 1, 108, 0, 0],
    [18, 2, 68, 0, 0], [20, 2, 78, 0, 0], [24, 2, 97, 0, 0], [30, 2, 116, 0, 0], [18, 2, 68, 2, 69],
  ],
  M: [
    [10, 1, 16, 0, 0], [16, 1, 28, 0, 0], [26, 1, 44, 0, 0], [18, 2, 32, 0, 0], [24, 2, 43, 0, 0],
    [16, 4, 27, 0, 0], [18, 4, 31, 0, 0], [22, 2, 38, 2, 39], [22, 3, 36, 2, 37], [26, 4, 43, 1, 44],
  ],
}
const ALIGN: readonly (readonly number[])[] = [
  [], [], [6, 18], [6, 22], [6, 26], [6, 30], [6, 34], [6, 22, 38], [6, 24, 42], [6, 26, 46], [6, 28, 50],
]
const MASKS: ReadonlyArray<(r: number, c: number) => boolean> = [
  (r, c) => (r + c) % 2 === 0, (r) => r % 2 === 0, (_, c) => c % 3 === 0, (r, c) => (r + c) % 3 === 0,
  (r, c) => (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0, (r, c) => ((r * c) % 2) + ((r * c) % 3) === 0,
  (r, c) => (((r * c) % 2) + ((r * c) % 3)) % 2 === 0, (r, c) => (((r + c) % 2) + ((r * c) % 3)) % 2 === 0,
]

const GF_EXP = new Uint8Array(512)
const GF_LOG = new Uint8Array(256)
for (let i = 0, x = 1; i < 255; i++) {
  GF_EXP[i] = x
  GF_LOG[x] = i
  x = (x << 1) ^ (x & 0x80 ? 0x11d : 0)
}
for (let i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255]
const gfMul = (a: number, b: number) => (a && b ? GF_EXP[GF_LOG[a] + GF_LOG[b]] : 0)

function rsRemainder(data: Uint8Array, ecCount: number): Uint8Array {
  let gen = new Uint8Array([1])
  for (let i = 0; i < ecCount; i++) {
    const next = new Uint8Array(gen.length + 1)
    for (let j = 0; j < gen.length; j++) {
      next[j] ^= gen[j]
      next[j + 1] ^= gfMul(gen[j], GF_EXP[i])
    }
    gen = next
  }
  const rem = new Uint8Array(ecCount)
  for (const byte of data) {
    const factor = byte ^ rem[0]
    rem.copyWithin(0, 1)
    rem[ecCount - 1] = 0
    if (factor) for (let j = 0; j < ecCount; j++) rem[j] ^= gfMul(gen[j + 1], factor)
  }
  return rem
}

function bchEncode(data: number, shift: number, poly: number, xorMask = 0): number {
  let rem = data << shift
  for (let i = shift + 5; i >= shift; i--) if ((rem >>> i) & 1) rem ^= poly << (i - shift)
  return ((data << shift) | rem) ^ xorMask
}

function selectSpec(byteLength: number, preferred: QrErrorCorrectionLevel) {
  for (const ecLevel of (preferred === "M" ? ["M", "L"] : ["L"]) as QrErrorCorrectionLevel[]) {
    for (let idx = 0; idx < SPECS[ecLevel].length; idx++) {
      const [ecPerBlock, g1Blocks, g1DataCw, g2Blocks, g2DataCw] = SPECS[ecLevel][idx]
      const version = idx + 1
      const dataCw = g1Blocks * g1DataCw + g2Blocks * g2DataCw
      if (4 + (version <= 9 ? 8 : 16) + byteLength * 8 <= dataCw * 8) {
        return { version, dataCw, ecPerBlock, g1Blocks, g1DataCw, g2Blocks, g2DataCw, ecLevel }
      }
    }
  }
  throw new Error(`QR payload too large (${byteLength} bytes; max 271 bytes for version 10-L)`)
}

function buildCodewords(bytes: Uint8Array, s: ReturnType<typeof selectSpec>): Uint8Array {
  const dataCw = new Uint8Array(s.dataCw)
  let bitPos = 0
  const writeBits = (val: number, len: number) => {
    for (let i = len - 1; i >= 0; i--, bitPos++) {
      if ((val >>> i) & 1) dataCw[bitPos >>> 3] |= 1 << (7 - (bitPos & 7))
    }
  }
  writeBits(0b0100, 4)
  writeBits(bytes.length, s.version <= 9 ? 8 : 16)
  for (const b of bytes) writeBits(b, 8)
  bitPos = Math.min(s.dataCw * 8, bitPos + 4)
  for (let i = Math.ceil(bitPos / 8), p = 0; i < s.dataCw; i++, p ^= 1) dataCw[i] = p ? 0x11 : 0xec

  const dataBlocks: Uint8Array[] = []
  const ecBlocks: Uint8Array[] = []
  let off = 0
  for (const [count, size] of [[s.g1Blocks, s.g1DataCw], [s.g2Blocks, s.g2DataCw]] as const) {
    for (let i = 0; i < count; i++, off += size) {
      const blk = dataCw.subarray(off, off + size)
      dataBlocks.push(blk)
      ecBlocks.push(rsRemainder(blk, s.ecPerBlock))
    }
  }
  const out = new Uint8Array(s.dataCw + (s.g1Blocks + s.g2Blocks) * s.ecPerBlock)
  let outIdx = 0
  for (let c = 0; c < Math.max(s.g1DataCw, s.g2DataCw); c++) for (const blk of dataBlocks) if (c < blk.length) out[outIdx++] = blk[c]
  for (let c = 0; c < s.ecPerBlock; c++) for (const blk of ecBlocks) out[outIdx++] = blk[c]
  return out
}
function evaluatePenalty(grid: boolean[][]): number {
  const n = grid.length
  let penalty = 0
  let dark = 0
  const scanLine = (get: (i: number) => boolean) => {
    let runColor = get(0)
    let runLen = 1
    let win = runColor ? 1 : 0
    for (let i = 1; i < n; i++) {
      const v = get(i)
      win = ((win << 1) | (v ? 1 : 0)) & 0x7ff
      if (i >= 10 && (win === 0b10111010000 || win === 0b00001011101)) penalty += 40
      if (v === runColor) runLen++
      else {
        if (runLen >= 5) penalty += runLen - 2
        runColor = v
        runLen = 1
      }
    }
    if (runLen >= 5) penalty += runLen - 2
  }
  for (let r = 0; r < n; r++) {
    scanLine((c) => grid[r][c])
    scanLine((c) => grid[c][r])
    for (let c = 0; c < n; c++) {
      const v = grid[r][c]
      if (v) dark++
      if (r < n - 1 && c < n - 1 && v === grid[r][c + 1] && v === grid[r + 1][c] && v === grid[r + 1][c + 1]) penalty += 3
    }
  }
  return penalty + Math.floor(Math.abs((dark * 100) / (n * n) - 50) / 5) * 10
}
export function encodeQrMatrix(text: string, preferredEcLevel: QrErrorCorrectionLevel = "M"): boolean[][] {
  const bytes = typeof TextEncoder !== "undefined"
    ? new TextEncoder().encode(text)
    : Uint8Array.from(unescape(encodeURIComponent(text)), (ch) => ch.charCodeAt(0))
  const spec = selectSpec(bytes.length, preferredEcLevel)
  const { version, ecLevel } = spec
  const size = 17 + 4 * version
  const modules = Array.from({ length: size }, () => Array<boolean>(size).fill(false))
  const isFn = Array.from({ length: size }, () => Array<boolean>(size).fill(false))
  const setFn = (r: number, c: number, dark: boolean) => {
    if (r < 0 || r >= size || c < 0 || c >= size) return
    modules[r][c] = dark
    isFn[r][c] = true
  }
  for (const [top, left] of [[0, 0], [0, size - 7], [size - 7, 0]] as const) {
    for (let dr = -1; dr <= 7; dr++) for (let dc = -1; dc <= 7; dc++) {
      const inBox = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6
      setFn(top + dr, left + dc, inBox && (dr === 0 || dr === 6 || dc === 0 || dc === 6 || (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4)))
    }
  }
  const centers = ALIGN[version] ?? []
  for (let i = 0; i < centers.length; i++) {
    for (let j = 0; j < centers.length; j++) {
      if ((i === 0 && (j === 0 || j === centers.length - 1)) || (i === centers.length - 1 && j === 0)) continue
      for (let dr = -2; dr <= 2; dr++) for (let dc = -2; dc <= 2; dc++) setFn(centers[i] + dr, centers[j] + dc, Math.max(Math.abs(dr), Math.abs(dc)) !== 1)
    }
  }
  for (let i = 0; i < size; i++) {
    if (i >= 8 && i < size - 8) {
      if (!isFn[6][i]) setFn(6, i, i % 2 === 0)
      if (!isFn[i][6]) setFn(i, 6, i % 2 === 0)
    }
    if ((i <= 8 || i >= size - 8) && i !== 6) {
      if (!isFn[8][i]) setFn(8, i, false)
      if (!isFn[i][8]) setFn(i, 8, false)
    }
  }
  setFn(4 * version + 9, 8, true)
  if (version >= 7) {
    const vBits = bchEncode(version, 12, 0x1f25)
    for (let i = 0; i < 18; i++) {
      const dark = Boolean((vBits >>> i) & 1)
      setFn(size - 11 + (i % 3), Math.floor(i / 3), dark)
      setFn(Math.floor(i / 3), size - 11 + (i % 3), dark)
    }
  }
  const codewords = buildCodewords(bytes, spec)
  for (let right = size - 1, bitIdx = 0, upward = true; right >= 1; right -= 2, upward = !upward) {
    if (right === 6) right = 5
    for (let step = 0; step < size; step++) {
      const row = upward ? size - 1 - step : step
      for (let dx = 0; dx < 2; dx++) {
        const col = right - dx
        if (!isFn[row][col]) {
          modules[row][col] = bitIdx < codewords.length * 8 && Boolean((codewords[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1)
          bitIdx++
        }
      }
    }
  }
  let bestPenalty = Infinity
  let bestGrid = modules
  for (let mask = 0; mask < 8; mask++) {
    const fn = MASKS[mask]
    const cand = modules.map((row, r) => row.map((v, c) => (isFn[r][c] ? v : fn(r, c) ? !v : v)))
    const bits = bchEncode(((ecLevel === "L" ? 0b01 : 0b00) << 3) | mask, 10, 0x537, 0x5412)
    const bit = (idx: number) => Boolean((bits >>> idx) & 1)
    for (let i = 0; i <= 5; i++) {
      cand[8][i] = bit(14 - i)
      cand[5 - i][8] = bit(5 - i)
    }
    cand[8][7] = bit(8)
    cand[8][8] = bit(7)
    cand[7][8] = bit(6)
    for (let i = 0; i < 7; i++) cand[size - 1 - i][8] = bit(14 - i)
    for (let i = 0; i < 8; i++) cand[8][size - 8 + i] = bit(7 - i)
    const p = evaluatePenalty(cand)
    if (p < bestPenalty) {
      bestPenalty = p
      bestGrid = cand
    }
  }
  return bestGrid
}
export function qrMatrixToSvgPath(matrix: boolean[][], margin = 4): { viewBoxSize: number; path: string } {
  const n = matrix.length
  const parts: string[] = []
  for (let r = 0; r < n; r++) {
    for (let c = 0; c < n; c++) {
      if (!matrix[r][c]) continue
      const start = c
      while (c + 1 < n && matrix[r][c + 1]) c++
      parts.push(`M${start + margin} ${r + margin}h${c - start + 1}v1h-${c - start + 1}z`)
    }
  }
  return { viewBoxSize: n + margin * 2, path: parts.join("") }
}
export const qrToSvgData = (text: string, options?: { margin?: number; ecLevel?: QrErrorCorrectionLevel }): { viewBoxSize: number; path: string; moduleCount: number } => {
  const matrix = encodeQrMatrix(text, options?.ecLevel ?? "M")
  return { ...qrMatrixToSvgPath(matrix, options?.margin ?? 4), moduleCount: matrix.length }
}
export function qrToSvgString(
  text: string,
  options?: { size?: number; margin?: number; fgColor?: string; bgColor?: string; ecLevel?: QrErrorCorrectionLevel },
): string {
  const size = options?.size ?? 200
  const { viewBoxSize, path } = qrToSvgData(text, { margin: options?.margin ?? 4, ecLevel: options?.ecLevel ?? "M" })
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 ${viewBoxSize} ${viewBoxSize}" shape-rendering="crispEdges"><rect width="${viewBoxSize}" height="${viewBoxSize}" fill="${options?.bgColor ?? "#FFFFFF"}"/><path d="${path}" fill="${options?.fgColor ?? "#111827"}"/></svg>`
}

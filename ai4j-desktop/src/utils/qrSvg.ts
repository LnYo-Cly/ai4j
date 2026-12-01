/**
 * Standards-compliant ISO/IEC 18004 QR Code encoder (Byte mode, Versions 1–10, ECC L/M)
 * with pure local SVG path/markup generation and zero external dependencies.
 */

export type QrErrorCorrectionLevel = "L" | "M"

interface VersionEcSpec {
  version: number
  dataCodewords: number
  ecPerBlock: number
  g1Blocks: number
  g1DataCw: number
  g2Blocks: number
  g2DataCw: number
}

// ISO/IEC 18004 Table 9 — Versions 1..10 for ECC Level L and M
const VERSION_SPECS: Record<QrErrorCorrectionLevel, VersionEcSpec[]> = {
  L: [
    { version: 1, dataCodewords: 19, ecPerBlock: 7, g1Blocks: 1, g1DataCw: 19, g2Blocks: 0, g2DataCw: 0 },
    { version: 2, dataCodewords: 34, ecPerBlock: 10, g1Blocks: 1, g1DataCw: 34, g2Blocks: 0, g2DataCw: 0 },
    { version: 3, dataCodewords: 55, ecPerBlock: 15, g1Blocks: 1, g1DataCw: 55, g2Blocks: 0, g2DataCw: 0 },
    { version: 4, dataCodewords: 80, ecPerBlock: 20, g1Blocks: 1, g1DataCw: 80, g2Blocks: 0, g2DataCw: 0 },
    { version: 5, dataCodewords: 108, ecPerBlock: 26, g1Blocks: 1, g1DataCw: 108, g2Blocks: 0, g2DataCw: 0 },
    { version: 6, dataCodewords: 136, ecPerBlock: 18, g1Blocks: 2, g1DataCw: 68, g2Blocks: 0, g2DataCw: 0 },
    { version: 7, dataCodewords: 156, ecPerBlock: 20, g1Blocks: 2, g1DataCw: 78, g2Blocks: 0, g2DataCw: 0 },
    { version: 8, dataCodewords: 194, ecPerBlock: 24, g1Blocks: 2, g1DataCw: 97, g2Blocks: 0, g2DataCw: 0 },
    { version: 9, dataCodewords: 232, ecPerBlock: 30, g1Blocks: 2, g1DataCw: 116, g2Blocks: 0, g2DataCw: 0 },
    { version: 10, dataCodewords: 274, ecPerBlock: 18, g1Blocks: 2, g1DataCw: 68, g2Blocks: 2, g2DataCw: 69 },
  ],
  M: [
    { version: 1, dataCodewords: 16, ecPerBlock: 10, g1Blocks: 1, g1DataCw: 16, g2Blocks: 0, g2DataCw: 0 },
    { version: 2, dataCodewords: 28, ecPerBlock: 16, g1Blocks: 1, g1DataCw: 28, g2Blocks: 0, g2DataCw: 0 },
    { version: 3, dataCodewords: 44, ecPerBlock: 26, g1Blocks: 1, g1DataCw: 44, g2Blocks: 0, g2DataCw: 0 },
    { version: 4, dataCodewords: 64, ecPerBlock: 18, g1Blocks: 2, g1DataCw: 32, g2Blocks: 0, g2DataCw: 0 },
    { version: 5, dataCodewords: 86, ecPerBlock: 24, g1Blocks: 2, g1DataCw: 43, g2Blocks: 0, g2DataCw: 0 },
    { version: 6, dataCodewords: 108, ecPerBlock: 16, g1Blocks: 4, g1DataCw: 27, g2Blocks: 0, g2DataCw: 0 },
    { version: 7, dataCodewords: 124, ecPerBlock: 18, g1Blocks: 4, g1DataCw: 31, g2Blocks: 0, g2DataCw: 0 },
    { version: 8, dataCodewords: 154, ecPerBlock: 22, g1Blocks: 2, g1DataCw: 38, g2Blocks: 2, g2DataCw: 39 },
    { version: 9, dataCodewords: 182, ecPerBlock: 22, g1Blocks: 3, g1DataCw: 36, g2Blocks: 2, g2DataCw: 37 },
    { version: 10, dataCodewords: 216, ecPerBlock: 26, g1Blocks: 4, g1DataCw: 43, g2Blocks: 1, g2DataCw: 44 },
  ],
}

// Alignment pattern center coordinates for versions 1..10
const ALIGNMENT_CENTERS: number[][] = [
  [], // unused 0
  [], // v1
  [6, 18],
  [6, 22],
  [6, 26],
  [6, 30],
  [6, 34],
  [6, 22, 38],
  [6, 24, 42],
  [6, 26, 46],
  [6, 28, 50],
]

// GF(256) with primitive polynomial x^8 + x^4 + x^3 + x^2 + 1 (0x11d)
const GF_EXP = new Uint8Array(512)
const GF_LOG = new Uint8Array(256)
;(function initGaloisField() {
  let x = 1
  for (let i = 0; i < 255; i++) {
    GF_EXP[i] = x
    GF_LOG[x] = i
    x <<= 1
    if (x & 0x100) x ^= 0x11d
  }
  for (let i = 255; i < 512; i++) {
    GF_EXP[i] = GF_EXP[i - 255]
  }
})()

function gfMul(a: number, b: number): number {
  if (a === 0 || b === 0) return 0
  return GF_EXP[GF_LOG[a] + GF_LOG[b]]
}

function rsGeneratorPoly(degree: number): Uint8Array {
  let poly = new Uint8Array([1])
  for (let i = 0; i < degree; i++) {
    const next = new Uint8Array(poly.length + 1)
    const factor = GF_EXP[i]
    for (let j = 0; j < poly.length; j++) {
      next[j] ^= poly[j]
      next[j + 1] ^= gfMul(poly[j], factor)
    }
    poly = next
  }
  return poly
}

function rsComputeRemainder(data: Uint8Array, ecCount: number): Uint8Array {
  const gen = rsGeneratorPoly(ecCount)
  const rem = new Uint8Array(ecCount)
  for (let i = 0; i < data.length; i++) {
    const factor = data[i] ^ rem[0]
    for (let j = 0; j < ecCount - 1; j++) {
      rem[j] = rem[j + 1]
    }
    rem[ecCount - 1] = 0
    if (factor !== 0) {
      for (let j = 0; j < ecCount; j++) {
        rem[j] ^= gfMul(gen[j + 1], factor)
      }
    }
  }
  return rem
}

function encodeUtf8Bytes(text: string): Uint8Array {
  if (typeof TextEncoder !== "undefined") {
    return new TextEncoder().encode(text)
  }
  const encoded = unescape(encodeURIComponent(text))
  const out = new Uint8Array(encoded.length)
  for (let i = 0; i < encoded.length; i++) {
    out[i] = encoded.charCodeAt(i)
  }
  return out
}

function selectSpec(
  byteLength: number,
  preferredLevel: QrErrorCorrectionLevel,
): { spec: VersionEcSpec; ecLevel: QrErrorCorrectionLevel } {
  const tryOrder: QrErrorCorrectionLevel[] = preferredLevel === "M" ? ["M", "L"] : ["L"]
  for (const level of tryOrder) {
    for (const spec of VERSION_SPECS[level]) {
      const countBits = spec.version <= 9 ? 8 : 16
      const neededBits = 4 + countBits + byteLength * 8
      if (neededBits <= spec.dataCodewords * 8) {
        return { spec, ecLevel: level }
      }
    }
  }
  throw new Error(`QR payload too large (${byteLength} bytes; max 271 bytes for version 10-L)`)
}

function buildCodewords(bytes: Uint8Array, spec: VersionEcSpec): Uint8Array {
  const bits: number[] = []
  const pushBits = (val: number, len: number) => {
    for (let i = len - 1; i >= 0; i--) {
      bits.push((val >>> i) & 1)
    }
  }

  // Mode indicator: Byte mode (0100)
  pushBits(0b0100, 4)
  // Character count indicator
  const countBits = spec.version <= 9 ? 8 : 16
  pushBits(bytes.length, countBits)
  // Data bytes
  for (let i = 0; i < bytes.length; i++) {
    pushBits(bytes[i], 8)
  }

  const maxDataBits = spec.dataCodewords * 8
  // Terminator (up to 4 zero bits)
  const termLen = Math.min(4, maxDataBits - bits.length)
  for (let i = 0; i < termLen; i++) bits.push(0)
  // Pad to byte boundary
  while (bits.length % 8 !== 0) bits.push(0)

  const dataCw = new Uint8Array(spec.dataCodewords)
  const byteCount = bits.length / 8
  for (let i = 0; i < byteCount; i++) {
    let b = 0
    for (let k = 0; k < 8; k++) {
      b = (b << 1) | bits[i * 8 + k]
    }
    dataCw[i] = b
  }

  // Pad codewords alternating 0xEC, 0x11
  const padBytes = [0xec, 0x11]
  for (let i = byteCount, p = 0; i < spec.dataCodewords; i++, p ^= 1) {
    dataCw[i] = padBytes[p]
  }

  // Split into RS blocks
  const dataBlocks: Uint8Array[] = []
  const ecBlocks: Uint8Array[] = []
  let offset = 0
  for (let i = 0; i < spec.g1Blocks; i++) {
    const block = dataCw.subarray(offset, offset + spec.g1DataCw)
    dataBlocks.push(block)
    ecBlocks.push(rsComputeRemainder(block, spec.ecPerBlock))
    offset += spec.g1DataCw
  }
  for (let i = 0; i < spec.g2Blocks; i++) {
    const block = dataCw.subarray(offset, offset + spec.g2DataCw)
    dataBlocks.push(block)
    ecBlocks.push(rsComputeRemainder(block, spec.ecPerBlock))
    offset += spec.g2DataCw
  }

  const totalBlocks = spec.g1Blocks + spec.g2Blocks
  const out = new Uint8Array(spec.dataCodewords + totalBlocks * spec.ecPerBlock)
  let outIdx = 0
  const maxBlockData = Math.max(spec.g1DataCw, spec.g2DataCw)

  // Interleave data codewords
  for (let col = 0; col < maxBlockData; col++) {
    for (let b = 0; b < dataBlocks.length; b++) {
      if (col < dataBlocks[b].length) {
        out[outIdx++] = dataBlocks[b][col]
      }
    }
  }
  // Interleave EC codewords
  for (let col = 0; col < spec.ecPerBlock; col++) {
    for (let b = 0; b < ecBlocks.length; b++) {
      out[outIdx++] = ecBlocks[b][col]
    }
  }

  return out
}

function computeFormatBits(ecLevel: QrErrorCorrectionLevel, mask: number): number {
  // L = 01, M = 00
  const ecBits = ecLevel === "L" ? 0b01 : 0b00
  const data = (ecBits << 3) | (mask & 0b111)
  let rem = data << 10
  for (let i = 14; i >= 10; i--) {
    if ((rem >>> i) & 1) {
      rem ^= 0x537 << (i - 10)
    }
  }
  return ((data << 10) | rem) ^ 0x5412
}

function computeVersionBits(version: number): number {
  let rem = version << 12
  for (let i = 17; i >= 12; i--) {
    if ((rem >>> i) & 1) {
      rem ^= 0x1f25 << (i - 12)
    }
  }
  return (version << 12) | rem
}

function maskCondition(mask: number, row: number, col: number): boolean {
  switch (mask) {
    case 0:
      return (row + col) % 2 === 0
    case 1:
      return row % 2 === 0
    case 2:
      return col % 3 === 0
    case 3:
      return (row + col) % 3 === 0
    case 4:
      return (Math.floor(row / 2) + Math.floor(col / 3)) % 2 === 0
    case 5:
      return ((row * col) % 2) + ((row * col) % 3) === 0
    case 6:
      return (((row * col) % 2) + ((row * col) % 3)) % 2 === 0
    case 7:
      return (((row + col) % 2) + ((row * col) % 3)) % 2 === 0
    default:
      return false
  }
}

function evaluatePenalty(grid: boolean[][]): number {
  const n = grid.length
  let penalty = 0

  // Rule 1: runs of >= 5 same-colored modules in rows and columns
  for (let r = 0; r < n; r++) {
    let runColor = grid[r][0]
    let runLen = 1
    for (let c = 1; c < n; c++) {
      if (grid[r][c] === runColor) {
        runLen++
      } else {
        if (runLen >= 5) penalty += 3 + (runLen - 5)
        runColor = grid[r][c]
        runLen = 1
      }
    }
    if (runLen >= 5) penalty += 3 + (runLen - 5)
  }
  for (let c = 0; c < n; c++) {
    let runColor = grid[0][c]
    let runLen = 1
    for (let r = 1; r < n; r++) {
      if (grid[r][c] === runColor) {
        runLen++
      } else {
        if (runLen >= 5) penalty += 3 + (runLen - 5)
        runColor = grid[r][c]
        runLen = 1
      }
    }
    if (runLen >= 5) penalty += 3 + (runLen - 5)
  }

  // Rule 2: 2x2 blocks of same color
  for (let r = 0; r < n - 1; r++) {
    for (let c = 0; c < n - 1; c++) {
      const v = grid[r][c]
      if (v === grid[r][c + 1] && v === grid[r + 1][c] && v === grid[r + 1][c + 1]) {
        penalty += 3
      }
    }
  }

  // Rule 3: finder-like 1:1:3:1:1 patterns with 4 light modules on either side
  const isPatA = (arr: boolean[], i: number) =>
    arr[i] &&
    !arr[i + 1] &&
    arr[i + 2] &&
    arr[i + 3] &&
    arr[i + 4] &&
    !arr[i + 5] &&
    arr[i + 6] &&
    !arr[i + 7] &&
    !arr[i + 8] &&
    !arr[i + 9] &&
    !arr[i + 10]
  const isPatB = (arr: boolean[], i: number) =>
    !arr[i] &&
    !arr[i + 1] &&
    !arr[i + 2] &&
    !arr[i + 3] &&
    arr[i + 4] &&
    !arr[i + 5] &&
    arr[i + 6] &&
    arr[i + 7] &&
    arr[i + 8] &&
    !arr[i + 9] &&
    arr[i + 10]

  for (let r = 0; r < n; r++) {
    for (let c = 0; c <= n - 11; c++) {
      if (isPatA(grid[r], c) || isPatB(grid[r], c)) penalty += 40
    }
  }
  const colBuf: boolean[] = new Array(n)
  for (let c = 0; c < n; c++) {
    for (let r = 0; r < n; r++) colBuf[r] = grid[r][c]
    for (let r = 0; r <= n - 11; r++) {
      if (isPatA(colBuf, r) || isPatB(colBuf, r)) penalty += 40
    }
  }

  // Rule 4: dark module balance
  let dark = 0
  for (let r = 0; r < n; r++) {
    for (let c = 0; c < n; c++) {
      if (grid[r][c]) dark++
    }
  }
  const pct = (dark * 100) / (n * n)
  const dev = Math.floor(Math.abs(pct - 50) / 5)
  penalty += dev * 10

  return penalty
}

function writeFormatInfo(grid: boolean[][], ecLevel: QrErrorCorrectionLevel, mask: number) {
  const n = grid.length
  const bits = computeFormatBits(ecLevel, mask)
  const bitAt = (idx: number) => Boolean((bits >>> idx) & 1)

  // Top-left around finder
  for (let c = 0; c <= 5; c++) grid[8][c] = bitAt(14 - c)
  grid[8][7] = bitAt(8)
  grid[8][8] = bitAt(7)
  grid[7][8] = bitAt(6)
  for (let r = 5; r >= 0; r--) grid[r][8] = bitAt(r)

  // Bottom-left and top-right split
  for (let i = 0; i < 7; i++) {
    grid[n - 1 - i][8] = bitAt(14 - i)
  }
  for (let i = 0; i < 8; i++) {
    grid[8][n - 8 + i] = bitAt(7 - i)
  }
}

export function encodeQrMatrix(
  text: string,
  preferredEcLevel: QrErrorCorrectionLevel = "M",
): boolean[][] {
  const bytes = encodeUtf8Bytes(text)
  const { spec, ecLevel } = selectSpec(bytes.length, preferredEcLevel)
  const version = spec.version
  const size = 17 + 4 * version

  const modules: boolean[][] = Array.from({ length: size }, () => Array<boolean>(size).fill(false))
  const isFunction: boolean[][] = Array.from({ length: size }, () => Array<boolean>(size).fill(false))

  const setFn = (r: number, c: number, dark: boolean) => {
    if (r < 0 || r >= size || c < 0 || c >= size) return
    modules[r][c] = dark
    isFunction[r][c] = true
  }

  // 1. Finder patterns + 1-module light separator
  const placeFinder = (top: number, left: number) => {
    for (let dr = -1; dr <= 7; dr++) {
      for (let dc = -1; dc <= 7; dc++) {
        const r = top + dr
        const c = left + dc
        if (r < 0 || r >= size || c < 0 || c >= size) continue
        const inOuter = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6
        const dark =
          inOuter &&
          (dr === 0 || dr === 6 || dc === 0 || dc === 6 || (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4))
        setFn(r, c, dark)
      }
    }
  }
  placeFinder(0, 0)
  placeFinder(0, size - 7)
  placeFinder(size - 7, 0)

  // 2. Alignment patterns (v2..v10)
  const centers = ALIGNMENT_CENTERS[version] ?? []
  for (let i = 0; i < centers.length; i++) {
    for (let j = 0; j < centers.length; j++) {
      const cr = centers[i]
      const cc = centers[j]
      // Skip if overlapping any finder
      if ((i === 0 && j === 0) || (i === 0 && j === centers.length - 1) || (i === centers.length - 1 && j === 0)) {
        continue
      }
      for (let dr = -2; dr <= 2; dr++) {
        for (let dc = -2; dc <= 2; dc++) {
          const dist = Math.max(Math.abs(dr), Math.abs(dc))
          setFn(cr + dr, cc + dc, dist !== 1)
        }
      }
    }
  }

  // 3. Timing patterns
  for (let i = 8; i < size - 8; i++) {
    if (!isFunction[6][i]) setFn(6, i, i % 2 === 0)
    if (!isFunction[i][6]) setFn(i, 6, i % 2 === 0)
  }

  // 4. Dark module & reserve format info strips
  setFn(4 * version + 9, 8, true)
  for (let i = 0; i <= 8; i++) {
    if (!isFunction[8][i]) setFn(8, i, false)
    if (!isFunction[i][8]) setFn(i, 8, false)
  }
  for (let i = size - 8; i < size; i++) {
    if (!isFunction[8][i]) setFn(8, i, false)
    if (!isFunction[i][8]) setFn(i, 8, false)
  }

  // 5. Version info (versions 7..10)
  if (version >= 7) {
    const vBits = computeVersionBits(version)
    for (let i = 0; i < 18; i++) {
      const dark = Boolean((vBits >>> i) & 1)
      const a = size - 11 + (i % 3)
      const b = Math.floor(i / 3)
      setFn(a, b, dark)
      setFn(b, a, dark)
    }
  }

  // 6. Place codeword bits in zigzag order
  const codewords = buildCodewords(bytes, spec)
  let bitIndex = 0
  const totalBits = codewords.length * 8
  let upward = true

  for (let right = size - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5
    for (let step = 0; step < size; step++) {
      const row = upward ? size - 1 - step : step
      for (let dx = 0; dx < 2; dx++) {
        const col = right - dx
        if (isFunction[row][col]) continue
        let dark = false
        if (bitIndex < totalBits) {
          const byteVal = codewords[bitIndex >>> 3]
          dark = Boolean((byteVal >>> (7 - (bitIndex & 7))) & 1)
          bitIndex++
        }
        modules[row][col] = dark
      }
    }
    upward = !upward
  }

  // 7. Pick optimal mask (0..7)
  let bestMask = 0
  let bestPenalty = Number.POSITIVE_INFINITY
  let bestGrid: boolean[][] | null = null

  for (let mask = 0; mask < 8; mask++) {
    const candidate = modules.map((rowArr, r) =>
      rowArr.map((val, c) => (isFunction[r][c] ? val : maskCondition(mask, r, c) ? !val : val)),
    )
    writeFormatInfo(candidate, ecLevel, mask)
    const p = evaluatePenalty(candidate)
    if (p < bestPenalty) {
      bestPenalty = p
      bestMask = mask
      bestGrid = candidate
    }
  }

  if (bestGrid) return bestGrid
  writeFormatInfo(modules, ecLevel, bestMask)
  return modules
}

export function qrMatrixToSvgPath(
  matrix: boolean[][],
  margin = 4,
): { viewBoxSize: number; path: string } {
  const n = matrix.length
  const viewBoxSize = n + margin * 2
  const parts: string[] = []
  for (let r = 0; r < n; r++) {
    let c = 0
    while (c < n) {
      if (!matrix[r][c]) {
        c++
        continue
      }
      const start = c
      while (c < n && matrix[r][c]) c++
      const width = c - start
      parts.push(`M${start + margin} ${r + margin}h${width}v1h-${width}z`)
    }
  }
  return { viewBoxSize, path: parts.join("") }
}

export function qrToSvgData(
  text: string,
  options?: { margin?: number; ecLevel?: QrErrorCorrectionLevel },
): { viewBoxSize: number; path: string; moduleCount: number } {
  const margin = options?.margin ?? 4
  const matrix = encodeQrMatrix(text, options?.ecLevel ?? "M")
  const { viewBoxSize, path } = qrMatrixToSvgPath(matrix, margin)
  return { viewBoxSize, path, moduleCount: matrix.length }
}

export function qrToSvgString(
  text: string,
  options?: {
    size?: number
    margin?: number
    fgColor?: string
    bgColor?: string
    ecLevel?: QrErrorCorrectionLevel
  },
): string {
  const size = options?.size ?? 200
  const fgColor = options?.fgColor ?? "#111827"
  const bgColor = options?.bgColor ?? "#FFFFFF"
  const { viewBoxSize, path } = qrToSvgData(text, {
    margin: options?.margin ?? 4,
    ecLevel: options?.ecLevel ?? "M",
  })
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 ${viewBoxSize} ${viewBoxSize}" shape-rendering="crispEdges"><rect width="${viewBoxSize}" height="${viewBoxSize}" fill="${bgColor}"/><path d="${path}" fill="${fgColor}"/></svg>`
}

import type { HarnessEvidence } from "../types/harness"
import { parseDoAnythingAssertionRows } from "./doAnythingA2ui"

export interface DaAssertionFailure { step: string; check: string; expected: string; actual: string }
export type DaExitTone = "pass" | "fail" | "warn"

export interface DaEvidenceView {
  exitCode: number | null
  exitLabel: string
  exitTone: DaExitTone
  target: string | null
  passedCases: number | null
  totalCases: number | null
  coverageScope: string | null
  coveredModules: string[]
  coverageExplanation: string | null
  reportPath: string | null
  compareRegressed: boolean
  lintFailed: boolean
  failures: DaAssertionFailure[]
}

/** `da` verdict exit codes: 0 passed, 1 failed, 2 usage, 3 invalid case, 4 environment, 5 timeout. */
const EXIT_SEMANTICS: Record<number, [string, DaExitTone]> = {
  0: ["PASS", "pass"],
  1: ["FAIL", "fail"],
  2: ["USAGE", "warn"],
  3: ["INVALID", "warn"],
  4: ["ENV", "fail"],
  5: ["TIMEOUT", "fail"],
}

const str = (v: unknown): string => (typeof v === "string" ? v.trim() : "")
const num = (v: unknown): number | null => {
  if (typeof v === "number" && Number.isFinite(v)) return v
  if (typeof v === "string" && v.trim() && Number.isFinite(Number(v))) return Number(v)
  return null
}

/** A `da` witness gate run, or any evidence whose summary reports a `da` verdict. */
export function isDaEvidence(evidence: HarnessEvidence): boolean {
  if (str(evidence.kind).toLowerCase().includes("witness")) return true
  const summary = str(evidence.summary)
  return /^(?:da|do-anything)\b/i.test(summary) || /\bda (?:witness|lint|run)\b/i.test(summary)
}

export function resolveDaExitSemantics(exitCode: number | null): { label: string; tone: DaExitTone } {
  if (exitCode === null) return { label: "", tone: "warn" }
  const hit = EXIT_SEMANTICS[exitCode]
  return hit ? { label: hit[0], tone: hit[1] } : { label: `EXIT ${exitCode}`, tone: "fail" }
}

/**
 * Reads the optional structured `da` details when a projection emits them, and otherwise
 * recovers the same facts from the witness summary text the daemon already records.
 */
export function resolveDaEvidenceView(evidence: HarnessEvidence): DaEvidenceView | null {
  if (!isDaEvidence(evidence)) return null
  const summary = str(evidence.summary)
  const da = evidence.da ?? null
  const exitCode = num(da?.exitCode) ?? num(summary.match(/exit(?:code)?\s*[=:]?\s*(-?\d+)/i)?.[1])
  const cases = summary.match(/(\d+)\s*\/\s*(\d+)\s+cases/i)
  const rawModules = Array.isArray(da?.coveredModules) ? da?.coveredModules ?? [] : []
  const rawFailures = Array.isArray(da?.failures) ? da?.failures ?? [] : []
  const structured = rawFailures
    .map((row) => ({ step: str(row?.step), check: str(row?.check), expected: str(row?.expected), actual: str(row?.actual) }))
    .filter((row) => row.check || row.expected || row.actual)
  const parsed = structured.length
    ? []
    : parseDoAnythingAssertionRows(summary.split("\n").map((line) => line.trim())).map((row) => ({ step: str(row.step), check: str(row.check), expected: str(row.expected), actual: str(row.actual) }))
  const { label, tone } = resolveDaExitSemantics(exitCode)
  return {
    exitCode,
    exitLabel: label,
    exitTone: tone,
    target: summary.match(/`([^`]+)`/)?.[1]?.trim() || null,
    passedCases: cases ? Number(cases[1]) : null,
    totalCases: cases ? Number(cases[2]) : null,
    coverageScope: str(da?.coverageScope).toUpperCase() || null,
    coveredModules: rawModules.map(str).filter(Boolean),
    coverageExplanation: str(da?.coverageExplanation) || null,
    reportPath: str(da?.reportPath) || summary.match(/report=(\S+)/i)?.[1]?.trim() || null,
    compareRegressed: typeof da?.compareRegressed === "boolean" ? da.compareRegressed : /compare regressed/i.test(summary),
    lintFailed: /da lint failed/i.test(summary),
    failures: structured.length ? structured : parsed,
  }
}

/** Single-line quote handed back to the composer so a failed assertion can be discussed verbatim. */
export function formatDaFailureQuote(row: DaAssertionFailure, target?: string | null): string {
  return [target ? `da ${target}` : "da", row.step, row.check, `expected ${row.expected}`, `actual ${row.actual}`]
    .filter(Boolean)
    .join(" · ")
}

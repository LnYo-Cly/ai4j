import { expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { KnowledgeV2ApiClient } from "../src/api/knowledgeV2Client"
import { KnowledgeDistillBody } from "../src/components/knowledge/KnowledgeDistillModal"
import { getPresetDefaultProfile } from "../src/lib/knowledgeUtils"
import {
  applyDistillEntitiesDrafts,
  buildDistillEntitiesDraftMap,
  createAutoTuneDatasetGuard,
  draftRowsToEvalCases,
  filterSelectedDistillCandidates,
  toEvalDraftRows,
} from "../src/lib/knowledgeV2Utils"

const DATASET_A = {
  id: "kb-a",
  name: "Dataset A",
  scope: "WORKSPACE",
  sourceType: "UPLOAD",
  profile: getPresetDefaultProfile("AUTO_ROUTING"),
  indexedProfile: getPresetDefaultProfile("AUTO_ROUTING"),
  persistToManifest: false,
  autoSync: false,
  readOnly: false,
  reindexRequired: false,
  dirtyCount: 0,
  documentCount: 2,
  chunkCount: 10,
  vectorCount: 10,
  effectiveRetrievalMode: "HYBRID",
  createdAt: 1700000000000,
  updatedAt: 1700000000000,
}

test("F-01: KnowledgeEvalEditor round-trip save preserves expectedChunkIds, targetEntities, mustNotContain, tags, metadata, and raw comma drafts", () => {
  const originalCase = {
    caseId: "synth-01",
    query: "How does shadow reindex swap indexes?",
    dataset: "kb-a",
    referenceAnswer: "It builds in staging and swaps atomically.",
    expectedDocIds: ["doc-arch"],
    expectedChunkIds: ["doc-arch#chunk-3", "doc-arch#chunk-4"],
    targetEntities: ["ShadowReindex", "KnowledgeBaseService"],
    mustContain: ["atomic swap"],
    mustNotContain: ["in-place mutation", "downtime"],
    tags: ["synthetic", "v1-core"],
    difficulty: "hard",
    metadata: { generator: "SyntheticQaGenerator", seedScore: 0.94 },
    extraServerField: "keep-me",
  }

  const draftRows = toEvalDraftRows([originalCase])
  expect(draftRows).toHaveLength(1)
  expect(draftRows[0].expectedDocIdsText).toBe("doc-arch")
  expect(draftRows[0].mustContainText).toBe("atomic swap")

  // Simulate user editing query, answer, and typing trailing/Chinese commas + spaces in raw draft strings
  const editedRows = [
    {
      ...draftRows[0],
      query: "  How does atomic shadow reindex avoid downtime?  ",
      referenceAnswer: "Uses isolated staging directory then atomic swap.",
      expectedDocIdsText: "doc-arch, doc-ops， ",
      mustContainText: "staging directory, atomic swap，",
    },
  ]
  expect(editedRows[0].expectedDocIdsText).toBe("doc-arch, doc-ops， ")
  expect(editedRows[0].mustContainText).toBe("staging directory, atomic swap，")

  const savedCases = draftRowsToEvalCases(editedRows, "kb-a")
  expect(savedCases).toHaveLength(1)
  expect(savedCases[0]).toEqual({
    caseId: "synth-01",
    query: "How does atomic shadow reindex avoid downtime?",
    dataset: "kb-a",
    referenceAnswer: "Uses isolated staging directory then atomic swap.",
    expectedDocIds: ["doc-arch", "doc-ops"],
    expectedChunkIds: ["doc-arch#chunk-3", "doc-arch#chunk-4"],
    targetEntities: ["ShadowReindex", "KnowledgeBaseService"],
    mustContain: ["staging directory", "atomic swap"],
    mustNotContain: ["in-place mutation", "downtime"],
    tags: ["synthetic", "v1-core"],
    difficulty: "hard",
    metadata: { generator: "SyntheticQaGenerator", seedScore: 0.94 },
    extraServerField: "keep-me",
  })

  const editorSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeEvalEditor.tsx"),
    "utf8",
  )
  expect(editorSrc).toContain("toEvalDraftRows")
  expect(editorSrc).toContain("draftRowsToEvalCases")
})

test("F-02: KnowledgeDistillModal raw entities draft preserves trailing commas, Chinese commas, and multi-word spaces until blur/commit", () => {
  const candidates = [
    {
      candidateId: "kc-1",
      title: "Spring Boot Config",
      question: "Which Java baseline is required?",
      canonicalAnswer: "Java 8 with Spring Boot starter.",
      applicabilityEntities: ["Spring Boot"],
      layer: "EXPERIENCE",
      confidence: 0.9,
      version: "1.0",
      conflictStatus: "NONE",
      conflictScore: 0.05,
      selected: true,
    },
  ]

  const drafts = buildDistillEntitiesDraftMap(candidates)
  expect(drafts["kc-1"]).toBe("Spring Boot")

  // Simulate user typing trailing comma + space + Chinese comma + multi-word entities without mangling mid-edit
  drafts["kc-1"] = "Spring Boot, "
  expect(drafts["kc-1"]).toBe("Spring Boot, ")
  drafts["kc-1"] = "Spring Boot, Java 8，AI4J SDK, "
  expect(drafts["kc-1"]).toBe("Spring Boot, Java 8，AI4J SDK, ")

  // On commit (even without blur), raw draft parses cleanly into multi-word entity tokens
  const committed = filterSelectedDistillCandidates(applyDistillEntitiesDrafts(candidates, drafts))
  expect(committed).toHaveLength(1)
  expect(committed[0].applicabilityEntities).toEqual(["Spring Boot", "Java 8", "AI4J SDK"])

  const modalSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeDistillModal.tsx"),
    "utf8",
  )
  expect(modalSrc).toContain("entitiesDrafts")
  expect(modalSrc).toContain("applyDistillEntitiesDrafts")
  expect(modalSrc).not.toContain("applicabilityEntities: parseCommaList(e.target.value)")

  const dummyClient = new KnowledgeV2ApiClient({
    request: async () => ({}),
    getTarget: () => ({ baseUrl: "http://127.0.0.1:41234/api", isLocal: true }),
    getWorkspace: () => null,
    getAuthToken: () => "",
  })
  const html = renderToStaticMarkup(
    <KnowledgeDistillBody
      kbV2Client={dummyClient}
      datasets={[DATASET_A]}
      defaultDatasetId="kb-a"
      sessionId="sess-1"
      turns={[]}
      initialPreview={{
        sessionId: "sess-1",
        datasetId: "kb-a",
        datasetName: "Dataset A",
        analyzedTurnCount: 1,
        usedLlm: true,
        candidates,
        generatedAt: 1700000000000,
      }}
      onCommitted={async () => {}}
      onClose={() => {}}
    />,
  )
  expect(html).toContain('data-testid="distill-entities-kc-1"')
  expect(html).toContain('value="Spring Boot"')
})

test("F-03: KnowledgeAutoTuneDrawer isolates per-dataset state, ignores stale out-of-order responses, and aborts/cancels active runs on switch or unmount", () => {
  const cancelledRuns = []
  const onCancelServerRun = (datasetId, runId) => cancelledRuns.push({ datasetId, runId })

  const guard = createAutoTuneDatasetGuard("kb-a")
  const loadA = guard.beginLoad("kb-a")
  const estA1 = guard.beginEstimate("kb-a")
  const estA2 = guard.beginEstimate("kb-a")

  // Rapid mode toggle invalidates earlier out-of-order estimate for the same dataset
  expect(estA1.isCurrent()).toBe(false)
  expect(estA2.isCurrent()).toBe(true)

  // Active SSE run for Dataset A registers its server runId
  const runA = guard.beginRun("kb-a")
  runA.setRunId("run-a-01")
  expect(runA.isCurrent()).toBe(true)
  expect(runA.signal.aborted).toBe(false)

  // Switching to Dataset B aborts Dataset A's SSE controller, cancels server run, and invalidates all A tokens
  guard.switchDataset("kb-b", onCancelServerRun)
  expect(guard.getDatasetId()).toBe("kb-b")
  expect(runA.signal.aborted).toBe(true)
  expect(cancelledRuns).toEqual([{ datasetId: "kb-a", runId: "run-a-01" }])
  expect(loadA.isCurrent()).toBe(false)
  expect(estA2.isCurrent()).toBe(false)
  expect(runA.isCurrent()).toBe(false)

  // Dataset B requests work cleanly while stale Dataset A callbacks remain rejected
  const estB = guard.beginEstimate("kb-b")
  const runB = guard.beginRun("kb-b")
  runB.setRunId("run-b-02")
  expect(estB.isCurrent()).toBe(true)
  expect(runB.isCurrent()).toBe(true)

  // Unmount dispose aborts Dataset B's active run and cancels server run
  guard.dispose(onCancelServerRun)
  expect(runB.signal.aborted).toBe(true)
  expect(cancelledRuns).toEqual([
    { datasetId: "kb-a", runId: "run-a-01" },
    { datasetId: "kb-b", runId: "run-b-02" },
  ])
  expect(estB.isCurrent()).toBe(false)
  expect(runB.isCurrent()).toBe(false)

  // Verify host passes key={activeDataset.id} and drawer guards cross-dataset apply
  const hostSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeRightDrawerHost.tsx"),
    "utf8",
  )
  expect(hostSrc).toMatch(/<KnowledgeAutoTuneDrawer[\s\S]*?key=\{activeDataset\.id\}/)

  const drawerSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeAutoTuneDrawer.tsx"),
    "utf8",
  )
  expect(drawerSrc).toContain("createAutoTuneDatasetGuard")
  expect(drawerSrc).toContain("report.datasetId !== dataset.id")
})

test("F-04: readAutoTuneSseStream handles pre-header AbortError and already-aborted signal as cancelled without hiding real network errors", async () => {
  const origFetch = globalThis.fetch
  const client = new KnowledgeV2ApiClient({
    request: async () => ({}),
    getTarget: () => ({ baseUrl: "http://127.0.0.1:41234/api", isLocal: true }),
    getWorkspace: () => null,
    getAuthToken: () => "tok-123",
  })

  try {
    // (a) Already-aborted signal before fetch starts
    globalThis.fetch = async () => {
      const err = new Error("The operation was aborted.")
      err.name = "AbortError"
      throw err
    }
    const alreadyAborted = new AbortController()
    alreadyAborted.abort()
    expect(
      await client.runAutoTuneStream("kb-a", { mode: "FAST_RETRIEVAL" }, undefined, alreadyAborted.signal),
    ).toEqual({ status: "cancelled", message: "Auto-tune cancelled" })

    // (b) Negative control: non-abort network failure still throws
    globalThis.fetch = async () => {
      throw new TypeError("Failed to fetch")
    }
    await expect(
      client.runAutoTuneStream("kb-a", { mode: "FAST_RETRIEVAL" }),
    ).rejects.toThrow("Failed to fetch")
  } finally {
    globalThis.fetch = origFetch
  }
})

import { expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import "../../i18n"
import { KnowledgeV2ApiClient } from "../../api/knowledgeV2Client"
import {
  getPresetDefaultProfile,
  resolveDocumentIdForDatasetSwitch,
  shouldFetchDocumentDetail,
} from "../../lib/knowledgeUtils"
import { KnowledgeDistillBody, shouldShowDistillEmptyHint } from "./KnowledgeDistillModal"

const DOC_A = { documentId: "doc-a", title: "Alpha.md", chunkCount: 3, updatedAt: 1 }
const DOC_B1 = { documentId: "doc-b", title: "Beta.md", chunkCount: 4, updatedAt: 2 }
const DOC_B2 = { documentId: "doc-b2", title: "Beta2.md", chunkCount: 2, updatedAt: 3 }

const WRITABLE_DATASET = {
  id: "kb-local",
  name: "Local Docs",
  scope: "WORKSPACE",
  sourceType: "UPLOAD",
  profile: getPresetDefaultProfile("AUTO_ROUTING"),
  indexedProfile: getPresetDefaultProfile("AUTO_ROUTING"),
  persistToManifest: false,
  autoSync: false,
  readOnly: false,
  reindexRequired: false,
  dirtyCount: 0,
  documentCount: 1,
  chunkCount: 4,
  vectorCount: 4,
  effectiveRetrievalMode: "HYBRID",
  createdAt: 1700000000000,
  updatedAt: 1700000000000,
}

const READONLY_REMOTE_DATASET = {
  ...WRITABLE_DATASET,
  id: "kb-remote",
  name: "Corp Shared KB",
  scope: "REMOTE",
  sourceType: "REMOTE",
  readOnly: true,
  remote: {
    endpointUrl: "https://rag.corp.internal/api/rag",
    remoteDataset: "shared",
    readOnly: true,
  },
}

const makeDummyV2Client = () =>
  new KnowledgeV2ApiClient({
    request: async () => ({}),
    getTarget: () => ({ baseUrl: "http://127.0.0.1:41234/api", isLocal: true }),
    getWorkspace: () => null,
    getAuthToken: () => "",
  })

test("resolveDocumentIdForDatasetSwitch clears or re-resolves stale documentId across dataset switches", () => {
  const cacheWithOnlyA = { "kb-a": [DOC_A] }
  const cacheWithAB = { "kb-a": [DOC_A], "kb-b": [DOC_B1, DOC_B2], "kb-empty": [] }

  // Same dataset click preserves currently selected document
  expect(resolveDocumentIdForDatasetSwitch("kb-a", "kb-a", "doc-a", cacheWithOnlyA)).toBe("doc-a")

  // Switching from A (doc-a) to uncached B resets documentId to null instead of keeping doc-a
  expect(resolveDocumentIdForDatasetSwitch("kb-a", "kb-b", "doc-a", cacheWithOnlyA)).toBeNull()

  // Switching from A (doc-a) to cached B synchronously selects B's first document
  expect(resolveDocumentIdForDatasetSwitch("kb-a", "kb-b", "doc-a", cacheWithAB)).toBe("doc-b")

  // Switching to cached empty dataset resolves to null
  expect(resolveDocumentIdForDatasetSwitch("kb-a", "kb-empty", "doc-a", cacheWithAB)).toBeNull()
})

test("shouldFetchDocumentDetail blocks stale (B, doc-a) 404 fetches while preserving [S1] deep-link (B, doc-b)", () => {
  const cacheWithOnlyA = { "kb-a": [DOC_A] }
  const cacheWithAB = { "kb-a": [DOC_A], "kb-b": [DOC_B1] }

  // Negative controls: never request getDocumentDetail("kb-b", "doc-a")
  expect(shouldFetchDocumentDetail("kb-b", "doc-a", "WORKSPACE", cacheWithAB)).toBe(false)
  expect(shouldFetchDocumentDetail("kb-b", "doc-a", "WORKSPACE", cacheWithOnlyA)).toBe(false)
  expect(shouldFetchDocumentDetail("kb-b", null, "WORKSPACE", cacheWithOnlyA)).toBe(false)
  expect(shouldFetchDocumentDetail("kb-b", "doc-b", "REMOTE", cacheWithAB)).toBe(false)

  // Negative control: stale initial deep-link from dataset A does not leak into dataset B
  expect(
    shouldFetchDocumentDetail("kb-b", "doc-a", "WORKSPACE", cacheWithAB, "kb-a", "doc-a"),
  ).toBe(false)

  // Positive control: [S1] deep-link (kb-b, doc-b) loads immediately even before listDocuments hydrates
  expect(
    shouldFetchDocumentDetail("kb-b", "doc-b", "WORKSPACE", {}, "kb-b", "doc-b"),
  ).toBe(true)
  expect(
    shouldFetchDocumentDetail("kb-b", "doc-b", "WORKSPACE", cacheWithOnlyA, "kb-b", "doc-b"),
  ).toBe(true)

  // Positive control: once loadDocuments populates kb-b, (kb-b, doc-b) fetches normally
  expect(shouldFetchDocumentDetail("kb-b", "doc-b", "WORKSPACE", cacheWithAB)).toBe(true)

  // Positive control: X-Ray cross-dataset hit (kb-b, doc-b) fetches when kb-b is uncached
  expect(shouldFetchDocumentDetail("kb-b", "doc-b", "WORKSPACE", cacheWithOnlyA)).toBe(true)

  // Verify KnowledgeView wires the synchronous switch handler, stale-load ref guard, and detail fetch guard
  const viewSrc = readFileSync(join(import.meta.dir, "KnowledgeView.tsx"), "utf8")
  expect(viewSrc).toContain("resolveDocumentIdForDatasetSwitch")
  expect(viewSrc).toContain("shouldFetchDocumentDetail")
  expect(viewSrc).toContain("onSelectDataset={handleSelectDataset}")
  expect(viewSrc).toContain("applySelectDataset(created.id)")
  expect(viewSrc).toContain("guardUnsaved(canvasDirty || evalDirty, () => applySelectDataset(nextDatasetId))")
  expect(viewSrc).toContain("activeDatasetIdRef.current === datasetId")
})

test("KnowledgeDistillModal hides emptyCandidates extract hint when no writable dataset exists", () => {
  expect(shouldShowDistillEmptyHint(0, 0)).toBe(false)
  expect(shouldShowDistillEmptyHint(1, 0)).toBe(true)
  expect(shouldShowDistillEmptyHint(1, 2)).toBe(false)

  // Zero datasets: amber alert shown, extract button & emptyCandidates dashed box both hidden
  const emptyDatasetsHtml = renderToStaticMarkup(
    <KnowledgeDistillBody
      kbV2Client={makeDummyV2Client()}
      datasets={[]}
      sessionId="sess-1"
      turns={[{ id: "u1", role: "user", timestamp: "1", text: "Hello" }]}
      onCommitted={async () => {}}
      onClose={() => {}}
    />,
  )
  expect(emptyDatasetsHtml).toContain('role="alert"')
  expect(emptyDatasetsHtml).not.toContain('data-testid="distill-extract-btn"')
  expect(emptyDatasetsHtml).not.toContain('data-testid="distill-empty-candidates"')

  // Only read-only REMOTE dataset: still zero writable datasets -> emptyCandidates hidden
  const remoteOnlyHtml = renderToStaticMarkup(
    <KnowledgeDistillBody
      kbV2Client={makeDummyV2Client()}
      datasets={[READONLY_REMOTE_DATASET]}
      sessionId="sess-1"
      turns={[{ id: "u1", role: "user", timestamp: "1", text: "Hello" }]}
      onCommitted={async () => {}}
      onClose={() => {}}
    />,
  )
  expect(remoteOnlyHtml).toContain('role="alert"')
  expect(remoteOnlyHtml).not.toContain('data-testid="distill-extract-btn"')
  expect(remoteOnlyHtml).not.toContain('data-testid="distill-empty-candidates"')

  // Positive control: writable dataset present + 0 candidates -> extract button & emptyCandidates both shown
  const writableHtml = renderToStaticMarkup(
    <KnowledgeDistillBody
      kbV2Client={makeDummyV2Client()}
      datasets={[WRITABLE_DATASET]}
      defaultDatasetId="kb-local"
      sessionId="sess-1"
      turns={[{ id: "u1", role: "user", timestamp: "1", text: "Hello" }]}
      onCommitted={async () => {}}
      onClose={() => {}}
    />,
  )
  expect(writableHtml).toContain('data-testid="distill-extract-btn"')
  expect(writableHtml).toContain('data-testid="distill-empty-candidates"')
})

import test from "node:test"
import assert from "node:assert/strict"
import {
  addAdditionalFolder,
  folderBasename,
  promoteFolderToPrimary,
  removeAdditionalFolder,
  removePrimaryFolder,
  toggleAdditionalFolderWritable,
} from "./workspaceFolders.ts"

test("addAdditionalFolder defaults to read-only and deduplicates primary & repeats", () => {
  const primary = "G:\\projects\\earlywarning\\"
  let list = addAdditionalFolder(primary, [], "G:/projects/smart-cloud-risk/")
  assert.equal(list.length, 1)
  assert.equal(list[0].path, "G:/projects/smart-cloud-risk")
  assert.equal(list[0].writable, false)

  // Duplicate with different slash casing should be ignored
  list = addAdditionalFolder(primary, list, "g:\\PROJECTS\\smart-cloud-risk", true)
  assert.equal(list.length, 1)
  assert.equal(list[0].writable, false)

  // Adding primary path as additional folder should be ignored
  list = addAdditionalFolder(primary, list, "g:/projects/earlywarning")
  assert.equal(list.length, 1)

  // Adding a distinct folder succeeds
  list = addAdditionalFolder(primary, list, "G:/projects/algo")
  assert.equal(list.length, 2)
  assert.equal(folderBasename(list[1].path), "algo")
})

test("toggleAdditionalFolderWritable flips only targeted folder", () => {
  const initial = [
    { path: "/work/ref-a", writable: false },
    { path: "/work/ref-b", writable: false },
  ]
  const toggled = toggleAdditionalFolderWritable(initial, "/work/ref-b/")
  assert.equal(toggled[0].writable, false)
  assert.equal(toggled[1].writable, true)
  const toggledBack = toggleAdditionalFolderWritable(toggled, "/work/ref-b")
  assert.equal(toggledBack[1].writable, false)
})

test("promoteFolderToPrimary preserves previous primary in additionalFolders", () => {
  const promoted = promoteFolderToPrimary(
    "/work/earlywarning",
    [
      { path: "/work/smart-cloud-risk", writable: false },
      { path: "/work/algo", writable: true },
    ],
    "/work/smart-cloud-risk",
  )
  assert.equal(promoted.primaryPath, "/work/smart-cloud-risk")
  assert.equal(promoted.additionalFolders.length, 2)
  assert.equal(promoted.additionalFolders[0].path, "/work/earlywarning")
  assert.equal(promoted.additionalFolders[0].writable, false)
  assert.equal(promoted.additionalFolders[1].path, "/work/algo")
  assert.equal(promoted.additionalFolders[1].writable, true)
})

test("removeAdditionalFolder and removePrimaryFolder handle remaining folders cleanly", () => {
  const remaining = removeAdditionalFolder(
    [
      { path: "/work/ref-a", writable: false },
      { path: "/work/ref-b", writable: true },
    ],
    "/work/ref-a",
  )
  assert.equal(remaining.length, 1)
  assert.equal(remaining[0].path, "/work/ref-b")

  const next = removePrimaryFolder("/work/main", remaining)
  assert.ok(next)
  assert.equal(next.primaryPath, "/work/ref-b")
  assert.equal(next.additionalFolders.length, 0)

  // Cannot remove last remaining folder
  assert.equal(removePrimaryFolder("/work/ref-b", []), null)
})

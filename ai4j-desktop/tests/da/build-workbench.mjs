import { copyFile } from "node:fs/promises"
import { resolve } from "node:path"
import { build } from "vite"

// Keep controlled state inputs outside the production entry and build directory.
const outDir = resolve(".da/workbench")
await build({
  build: { outDir, rollupOptions: { input: resolve("tests/da/workbench.html") } },
})
await copyFile(resolve(outDir, "tests/da/workbench.html"), resolve(outDir, "index.html"))

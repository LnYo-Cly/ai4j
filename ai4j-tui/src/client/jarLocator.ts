import { existsSync, readdirSync } from "node:fs"
import { homedir } from "node:os"
import { dirname, join, resolve } from "node:path"
import { fileURLToPath } from "node:url"

export function findJavaExecutable(): string {
  const isWin = process.platform === "win32"
  const exe = isWin ? "java.exe" : "java"
  const javaHome = process.env.JAVA_HOME
  if (javaHome) {
    const candidate = join(javaHome, "bin", exe)
    if (existsSync(candidate)) {
      return candidate
    }
  }
  return exe
}

function findFatJarInDir(dir: string): string | null {
  if (!existsSync(dir)) return null
  try {
    const entries = readdirSync(dir)
    const preferred = entries.find(
      (f) => f.startsWith("ai4j-cli-") && f.endsWith("-jar-with-dependencies.jar"),
    )
    if (preferred) return join(dir, preferred)
    const fallback = entries.find((f) => f === "ai4j-cli.jar")
    if (fallback) return join(dir, fallback)
  } catch {
    return null
  }
  return null
}

export function locateAi4jCliJar(): string {
  const envJar = process.env.AI4J_CLI_JAR?.trim()
  if (envJar && existsSync(envJar)) {
    return resolve(envJar)
  }

  const here = dirname(fileURLToPath(import.meta.url))
  const candidates = [
    // Monorepo dev layout: ai4j-tui/src/client -> ../../../ai4j-cli/target
    resolve(here, "..", "..", "..", "ai4j-cli", "target"),
    // Repo cwd layout
    resolve(process.cwd(), "ai4j-cli", "target"),
    // Bundled package layout: ai4j-tui/lib
    resolve(here, "..", "..", "lib"),
    // User home install layout: ~/.ai4j/lib
    join(homedir(), ".ai4j", "lib"),
  ]

  for (const dir of candidates) {
    const found = findFatJarInDir(dir)
    if (found) {
      return found
    }
  }

  throw new Error(
    `Could not locate ai4j-cli fat JAR. Set AI4J_CLI_JAR or run \`mvn -pl ai4j-cli -DskipTests package\`. Searched: ${candidates.join(", ")}`,
  )
}

export function defaultDaemonInfoPath(): string {
  return join(homedir(), ".ai4j", "daemon.json")
}

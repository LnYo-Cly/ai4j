export interface ClipboardCommandResult {
  ok: boolean
  exitCode?: number
  error?: string
}

export type ClipboardRunner = (cmd: string[], input: string) => Promise<ClipboardCommandResult>

export interface CopyClipboardOptions {
  platform?: NodeJS.Platform
  runner?: ClipboardRunner
}

export interface CopyClipboardResult {
  ok: boolean
  command?: string
  chars: number
  error?: string
}

export function getClipboardCommands(platform: NodeJS.Platform = process.platform): string[][] {
  if (platform === "win32") {
    return [["clip"]]
  }
  if (platform === "darwin") {
    return [["pbcopy"]]
  }
  return [
    ["wl-copy"],
    ["xclip", "-selection", "clipboard"],
    ["xsel", "--clipboard", "--input"],
  ]
}

export async function defaultClipboardRunner(
  cmd: string[],
  input: string,
): Promise<ClipboardCommandResult> {
  try {
    const proc = Bun.spawn(cmd, {
      stdin: "pipe",
      stdout: "ignore",
      stderr: "pipe",
    })
    if (proc.stdin) {
      proc.stdin.write(input)
      await proc.stdin.end()
    }
    const exitCode = await proc.exited
    if (exitCode === 0) {
      return { ok: true, exitCode: 0 }
    }
    let stderrText = ""
    if (proc.stderr) {
      try {
        stderrText = (await new Response(proc.stderr).text()).trim()
      } catch {
        // ignore stderr read failures
      }
    }
    return {
      ok: false,
      exitCode,
      error: stderrText || `${cmd[0]} exited with code ${exitCode}`,
    }
  } catch (err) {
    return {
      ok: false,
      error: err instanceof Error ? err.message : String(err),
    }
  }
}

export function getLatestAssistantText(
  turns: ReadonlyArray<{ role: string; text?: string }>,
): string | null {
  for (let i = turns.length - 1; i >= 0; i--) {
    const turn = turns[i]
    if (turn && turn.role === "assistant" && typeof turn.text === "string" && turn.text.trim().length > 0) {
      return turn.text
    }
  }
  return null
}

export async function copyTextToClipboard(
  text: string,
  options: CopyClipboardOptions = {},
): Promise<CopyClipboardResult> {
  if (!text || text.length === 0) {
    return { ok: false, chars: 0, error: "Nothing to copy" }
  }
  const platform = options.platform ?? process.platform
  const runner = options.runner ?? defaultClipboardRunner
  const candidates = getClipboardCommands(platform)

  let lastError = "No clipboard utility available"
  for (const cmd of candidates) {
    try {
      const res = await runner(cmd, text)
      if (res.ok) {
        return {
          ok: true,
          command: cmd[0],
          chars: text.length,
        }
      }
      if (res.error) {
        lastError = res.error
      }
    } catch (err) {
      lastError = err instanceof Error ? err.message : String(err)
    }
  }

  return {
    ok: false,
    chars: text.length,
    error: lastError,
  }
}

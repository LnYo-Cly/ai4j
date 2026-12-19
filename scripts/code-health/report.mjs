function legacyView(config, result) {
  const tsCount = result.summary.checkedTargets["desktop-tui-ts"]
  const javaCount = result.summary.checkedTargets["java-main"]
  const store = result.summary.ratchets["get-store-calls"]
  const text = result.summary.ratchets["desktop-text-12px"]
  const hasLegacyShape =
    tsCount !== undefined &&
    javaCount !== undefined &&
    config.limits.ts !== undefined &&
    config.limits.java !== undefined
  return { tsCount, javaCount, store, text, hasLegacyShape }
}

export function printSummary(config, result) {
  const view = legacyView(config, result)
  if (view.hasLegacyShape) {
    console.log(
      `[code-health] Checked ${view.tsCount} TS/TSX files (limit <= ${config.limits.ts}), ` +
        `${view.javaCount} Java main files (limit <= ${config.limits.java}), ` +
        `${result.summary.filenameHygienePaths} filename-hygiene paths, ` +
        `${view.store?.total ?? 0} .getStore() calls (${view.store?.files ?? 0} files), ` +
        `and ${view.text?.total ?? 0} desktop text-[12px].`,
    )
    return
  }
  const ratchetParts = Object.entries(result.summary.ratchets).map(
    ([id, entry]) => `${id}=${entry.total}`,
  )
  const ratchetSuffix = ratchetParts.length > 0 ? `, ratchets (${ratchetParts.join(", ")})` : ""
  console.log(
    `[code-health] Checked ${result.summary.checkedFiles} candidate files ` +
      `(${result.summary.checkedSizeFiles} size-guarded), ` +
      `${result.summary.filenameHygienePaths} filename-hygiene paths${ratchetSuffix}.`,
  )
}

export function printTips(result, isGitHubActions) {
  if (result.ratchetTips.length === 0) return
  console.log(`\nRatchet opportunities (${result.ratchetTips.length}):`)
  for (const tip of result.ratchetTips) {
    if (isGitHubActions) console.log(`::notice file=${tip.file}::${tip.message}`)
    else console.log(`  [TIP]  ${tip.file}: ${tip.message}`)
  }
}

export function printViolations(result, isGitHubActions) {
  if (result.violations.length === 0) return
  console.error(`\nCode health check FAILED with ${result.violations.length} violation(s):`)
  for (const violation of result.violations) {
    if (isGitHubActions) {
      const lineSuffix = violation.line != null ? `,line=${violation.line}` : ""
      console.error(`::error file=${violation.file}${lineSuffix}::[${violation.ruleId}] ${violation.message}`)
    } else {
      const lineSuffix = violation.line != null ? `:${violation.line}` : ""
      console.error(`  [FAIL] ${violation.file}${lineSuffix} [${violation.ruleId}]: ${violation.message}`)
    }
  }
}

export function printPass(config, result) {
  const view = legacyView(config, result)
  if (view.hasLegacyShape) {
    console.log(
      `[code-health] PASS (0 violations, ${result.summary.baseline.filesCount} ratcheted legacy files, ` +
        `${view.store?.baselineFiles ?? 0} .getStore() files, ` +
        `desktop text-[12px] <= ${view.text?.baselineTotal ?? "unset"}).`,
    )
    return
  }
  console.log(`[code-health] PASS (0 violations).`)
}

export function printBaselineUpdate(config, result) {
  const update = result.update
  const view = legacyView(config, result)
  const trackedFiles = Object.keys(update.baseline.files || {}).length
  if (view.hasLegacyShape) {
    const nextStore = update.baseline.getStoreCalls || {}
    const storeTotal = Object.values(nextStore).reduce((sum, value) => sum + value, 0)
    const nextText = update.baseline.desktopText12Count
    console.log(
      `[code-health] Updated ${update.path} (${trackedFiles} tracked legacy files, ` +
        `${storeTotal} .getStore() calls across ${Object.keys(nextStore).length} files, ` +
        `${nextText} desktop text-[12px]; checked ${view.tsCount} TS/TSX + ${view.javaCount} Java main files).`,
    )
    return
  }
  console.log(
    `[code-health] Updated ${update.path} (${trackedFiles} tracked legacy files; ` +
      `checked ${result.summary.checkedFiles} candidate files).`,
  )
}

export function buildJsonReport(config, result) {
  return {
    schema: "code-health-report/v1",
    ok: result.violations.length === 0,
    configSource: config.source,
    summary: result.summary,
    violations: result.violations,
    ratchetTips: result.ratchetTips,
  }
}

export function buildJsonError(message) {
  return {
    schema: "code-health-report/v1",
    ok: false,
    error: { message },
  }
}

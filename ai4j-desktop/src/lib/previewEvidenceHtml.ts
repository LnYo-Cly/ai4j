export function buildPreviewExplainerHtml(opts: {
  taskId: string
  title: string
  submissionDigest: string
  reviewer: string
  checksPassed: string
  summary: string
}): string {
  return `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>${opts.taskId} · Harness Acceptance Evidence</title>
<style>
  :root { color-scheme: light dark; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif; }
  body { margin: 0; padding: 20px; background: #0d1016; color: #e5e7eb; line-height: 1.55; font-size: 13px; }
  @media (prefers-color-scheme: light) {
    body { background: #fafafa; color: #18181b; }
    .card { background: #ffffff !important; border-color: #e4e4e7 !important; }
    .muted { color: #52525b !important; }
    .pill { background: #f4f4f5 !important; color: #27272a !important; }
  }
  .header { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px; margin-bottom: 16px; }
  .title { font-size: 16px; font-weight: 700; margin: 0 0 4px; }
  .muted { color: #9ca3af; font-size: 12px; }
  .badge { display: inline-flex; align-items: center; gap: 6px; padding: 3px 10px; border-radius: 999px; font-size: 11px; font-weight: 600; background: rgba(16,185,129,0.16); color: #34d399; border: 1px solid rgba(16,185,129,0.35); }
  .grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; margin-bottom: 14px; }
  .card { background: #141923; border: 1px solid #262e3d; border-radius: 12px; padding: 12px 14px; margin-bottom: 12px; }
  .kpi-label { font-size: 11px; text-transform: uppercase; letter-spacing: .04em; color: #9ca3af; }
  .kpi-val { font-size: 16px; font-weight: 700; margin-top: 4px; }
  .step { display: flex; gap: 10px; padding: 8px 0; border-bottom: 1px dashed rgba(148,163,184,0.2); }
  .step:last-child { border-bottom: none; }
  .ok { color: #34d399; font-weight: 700; }
  .pill { display: inline-block; padding: 2px 8px; border-radius: 6px; background: #1f2735; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 11px; }
</style>
</head>
<body>
  <div class="header">
    <div>
      <h1 class="title">${opts.title}</h1>
      <div class="muted">${opts.taskId} · Content-Pinned Digest <span class="pill">${opts.submissionDigest}</span></div>
    </div>
    <span class="badge">VERIFIED · READY FOR CEO</span>
  </div>
  <div class="grid">
    <div class="card"><div class="kpi-label">Contract Adherence</div><div class="kpi-val">100% In-Scope</div></div>
    <div class="card"><div class="kpi-label">Independent Review</div><div class="kpi-val">${opts.reviewer}</div></div>
    <div class="card"><div class="kpi-label">Verification Gates</div><div class="kpi-val">${opts.checksPassed}</div></div>
  </div>
  <div class="card">
    <div class="kpi-label" style="margin-bottom:6px">Delivery Summary</div>
    <div>${opts.summary}</div>
  </div>
  <div class="card">
    <div class="kpi-label" style="margin-bottom:6px">Process Trust Chain (Non-Self Attested)</div>
    <div class="step"><span class="ok">✓</span><div><strong>Contract & Scope Lock</strong><div class="muted">All modified files remain within declared execution surface; zero unapproved schema drift.</div></div></div>
    <div class="step"><span class="ok">✓</span><div><strong>Independent Reviewer Verdict</strong><div class="muted">${opts.reviewer} audited commit digest ${opts.submissionDigest} and found 0 blocking defects.</div></div></div>
    <div class="step"><span class="ok">✓</span><div><strong>Reproducible Verification Commands</strong><div class="muted">Guard, typecheck, unit tests, and production bundle passed on clean worktree.</div></div></div>
  </div>
</body>
</html>`
}

export function buildPreviewDaReportHtml(opts: {
  caseName: string
  passedSteps: number
  totalSteps: number
  durationMs: number
  targetUrl: string
}): string {
  return `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>da E2E Report · ${opts.caseName}</title>
<style>
  :root { color-scheme: light dark; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif; }
  body { margin: 0; padding: 20px; background: #0d1016; color: #e5e7eb; font-size: 13px; line-height: 1.5; }
  @media (prefers-color-scheme: light) {
    body { background: #fafafa; color: #18181b; }
    .card { background: #ffffff !important; border-color: #e4e4e7 !important; }
    .muted { color: #52525b !important; }
  }
  .card { background: #141923; border: 1px solid #262e3d; border-radius: 12px; padding: 12px 14px; margin-bottom: 12px; }
  .muted { color: #9ca3af; font-size: 12px; }
  .pass { color: #34d399; font-weight: 700; }
  table { width: 100%; border-collapse: collapse; font-size: 12px; }
  th, td { text-align: left; padding: 7px 6px; border-bottom: 1px solid rgba(148,163,184,0.18); }
  th { color: #9ca3af; font-weight: 600; }
  code { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 11px; }
</style>
</head>
<body>
  <div class="card">
    <div style="display:flex;justify-content:space-between;align-items:center">
      <div><strong>do-anything (da) Real Browser E2E Report</strong><div class="muted">${opts.caseName} · ${opts.targetUrl}</div></div>
      <span class="pass">PASS ${opts.passedSteps}/${opts.totalSteps} (${opts.durationMs}ms)</span>
    </div>
  </div>
  <div class="card">
    <table>
      <thead><tr><th>#</th><th>Step</th><th>Layer</th><th>Status</th></tr></thead>
      <tbody>
        <tr><td>1</td><td>Open target page & assert zero console/page errors</td><td><code>browser.open</code></td><td class="pass">PASS</td></tr>
        <tr><td>2</td><td>Assert payment retry timeout banner & idempotency key</td><td><code>browser.assert</code></td><td class="pass">PASS</td></tr>
        <tr><td>3</td><td>Verify REST settlement API returns 200 & single ledger row</td><td><code>http.request</code></td><td class="pass">PASS</td></tr>
        <tr><td>4</td><td>Verify no duplicate debit row in read-only SQL check</td><td><code>db.query</code></td><td class="pass">PASS</td></tr>
      </tbody>
    </table>
  </div>
</body>
</html>`
}

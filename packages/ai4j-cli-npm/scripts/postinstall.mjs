#!/usr/bin/env node
import { createHash } from 'node:crypto';
import { createWriteStream, existsSync, mkdirSync, readFileSync, chmodSync, renameSync, unlinkSync } from 'node:fs';
import { homedir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';

if (process.env.AI4J_SKIP_POSTINSTALL === '1') {
  console.log('[ai4j] Skipping postinstall download (AI4J_SKIP_POSTINSTALL=1).');
  process.exit(0);
}

const __dirname = dirname(fileURLToPath(import.meta.url));
const pkg = JSON.parse(readFileSync(join(__dirname, '..', 'package.json'), 'utf8'));
const repo = process.env.AI4J_RELEASE_REPO || 'LnYo-Cly/ai4j';
const installDir = process.env.AI4J_INSTALL_DIR || join(homedir(), '.ai4j');
const runtimeDir = join(installDir, 'runtime');
const binDir = join(installDir, 'bin');

function resolveTuiAssetName() {
  const p = process.platform;
  const a = process.arch;
  if (p === 'win32' && a === 'x64') return 'ai4j-tui-windows-x64.exe';
  if (p === 'darwin' && a === 'arm64') return 'ai4j-tui-darwin-arm64';
  if (p === 'linux' && a === 'x64') return 'ai4j-tui-linux-x64';
  return null;
}

async function fetchJson(url) {
  const res = await fetch(url, {
    headers: { 'User-Agent': `ai4j-npm/${pkg.version}`, Accept: 'application/vnd.github+json' },
  });
  if (!res.ok) throw new Error(`HTTP ${res.status} for ${url}`);
  return res.json();
}

async function resolveBaseUrl() {
  const pinned = process.env.AI4J_VERSION;
  if (pinned && pinned !== 'latest') {
    return `https://github.com/${repo}/releases/download/${pinned}`;
  }
  const exactTag = `studio-v${pkg.version}`;
  try {
    const releases = await fetchJson(`https://api.github.com/repos/${repo}/releases?per_page=15`);
    const match =
      releases.find((r) => !r.draft && r.tag_name === exactTag) ||
      releases.find((r) => !r.draft && typeof r.tag_name === 'string' && r.tag_name.startsWith('studio-v'));
    if (match?.tag_name) {
      return `https://github.com/${repo}/releases/download/${match.tag_name}`;
    }
  } catch {
    // Fall back directly to exact tag URL
  }
  return `https://github.com/${repo}/releases/download/${exactTag}`;
}

async function downloadFile(url, dest) {
  const res = await fetch(url, { headers: { 'User-Agent': `ai4j-npm/${pkg.version}` } });
  if (!res.ok || !res.body) throw new Error(`HTTP ${res.status} downloading ${url}`);
  const tmp = `${dest}.tmp-${Date.now()}`;
  await pipeline(Readable.fromWeb(res.body), createWriteStream(tmp));
  renameSync(tmp, dest);
}

function sha256File(filePath) {
  return createHash('sha256').update(readFileSync(filePath)).digest('hex');
}

function parseChecksums(text) {
  const map = new Map();
  for (const line of text.split(/\r?\n/)) {
    const m = line.trim().match(/^([0-9a-fA-F]{64})\s+\*?(.+)$/);
    if (m) map.set(m[2].trim(), m[1].toLowerCase());
  }
  return map;
}

async function verifyAndDownload(baseUrl, assetName, destPath, checksums) {
  if (existsSync(destPath) && checksums.has(assetName)) {
    if (sha256File(destPath) === checksums.get(assetName)) {
      console.log(`[ai4j] Reusing verified ${assetName}`);
      return;
    }
  }
  console.log(`[ai4j] Downloading ${assetName}...`);
  await downloadFile(`${baseUrl}/${encodeURIComponent(assetName)}`, destPath);
  const expected = checksums.get(assetName);
  if (expected) {
    const actual = sha256File(destPath);
    if (actual !== expected) {
      try { unlinkSync(destPath); } catch {}
      throw new Error(`SHA-256 mismatch for ${assetName}: expected ${expected}, got ${actual}`);
    }
    console.log(`[ai4j] Verified SHA-256 for ${assetName}`);
  }
}

async function main() {
  mkdirSync(runtimeDir, { recursive: true });
  mkdirSync(binDir, { recursive: true });

  const baseUrl = await resolveBaseUrl();
  let checksums = new Map();
  try {
    const res = await fetch(`${baseUrl}/SHA256SUMS.txt`, {
      headers: { 'User-Agent': `ai4j-npm/${pkg.version}` },
    });
    if (res.ok) checksums = parseChecksums(await res.text());
  } catch {
    // Continue without checksums if manifest unavailable
  }

  await verifyAndDownload(baseUrl, 'ai4j-cli.jar', join(runtimeDir, 'ai4j-cli.jar'), checksums);

  const tuiAsset = resolveTuiAssetName();
  if (tuiAsset) {
    const tuiDest = join(binDir, process.platform === 'win32' ? 'ai4j-tui.exe' : 'ai4j-tui');
    try {
      await verifyAndDownload(baseUrl, tuiAsset, tuiDest, checksums);
      if (process.platform !== 'win32') chmodSync(tuiDest, 0o755);
    } catch (err) {
      console.warn(`[ai4j] Native TUI binary skipped (${err.message}); CLI JAR mode still works.`);
    }
  }

  console.log('[ai4j] Installation ready. Run `ai4j` or `ai4j doctor` to get started.');
}

main().catch((err) => {
  console.warn(`[ai4j] Postinstall download deferred: ${err.message}`);
  console.warn('[ai4j] You can retry later or run the platform installer from https://github.com/LnYo-Cly/ai4j/releases');
});

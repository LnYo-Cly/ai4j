#!/usr/bin/env node
import { spawn, spawnSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join, dirname } from 'node:path';

const installDir = process.env.AI4J_INSTALL_DIR || join(homedir(), '.ai4j');
const runtimeDir = join(installDir, 'runtime');
const binDir = join(installDir, 'bin');
const cliJar = process.env.AI4J_CLI_JAR || join(runtimeDir, 'ai4j-cli.jar');
const tuiBin = process.env.AI4J_TUI_BIN || join(binDir, process.platform === 'win32' ? 'ai4j-tui.exe' : 'ai4j-tui');

function resolveJavaBin() {
  const exe = process.platform === 'win32' ? 'java.exe' : 'java';
  const portable = join(runtimeDir, 'jre', 'bin', exe);
  if (existsSync(portable)) return portable;
  if (process.env.JAVA_HOME) {
    const fromEnv = join(process.env.JAVA_HOME, 'bin', exe);
    if (existsSync(fromEnv)) return fromEnv;
  }
  return exe;
}

function detectJavaMajor(javaBin) {
  try {
    const releaseFile = join(dirname(dirname(javaBin)), 'release');
    if (existsSync(releaseFile)) {
      const m = readFileSync(releaseFile, 'utf8').match(/^JAVA_VERSION="([^"]+)"/m);
      if (m) {
        const v = m[1];
        if (v.startsWith('1.')) return parseInt(v.split('.')[1], 10) || 0;
        return parseInt(v.split('.')[0], 10) || 0;
      }
    }
  } catch {
    // Fall back to -version
  }
  const probe = spawnSync(javaBin, ['-version'], { encoding: 'utf8' });
  const text = `${probe.stdout || ''}\n${probe.stderr || ''}`;
  const m = text.match(/"(1\.)?(\d+)/);
  return m ? parseInt(m[2], 10) : 0;
}

function run() {
  const args = process.argv.slice(2);
  const wantsTui = args.length === 0 || args[0] === 'tui';

  if (wantsTui && process.env.AI4J_TUI_BIN && existsSync(tuiBin)) {
    const tuiArgs = args[0] === 'tui' ? args.slice(1) : args;
    const child = spawn(tuiBin, tuiArgs, {
      stdio: 'inherit',
      env: { ...process.env, AI4J_CLI_JAR: cliJar },
    });
    child.on('exit', (code) => process.exit(code ?? 0));
    return;
  }

  if (!existsSync(cliJar)) {
    console.error(`[ai4j] Missing ${cliJar}. Re-run \`npm i -g @lnyocly/ai4j\` or download from https://github.com/LnYo-Cly/ai4j/releases`);
    process.exit(1);
  }

  const javaBin = resolveJavaBin();
  const major = detectJavaMajor(javaBin);
  const jvmArgs = ['-Dfile.encoding=UTF-8'];
  if (major >= 25) {
    jvmArgs.push('-XX:+UseCompactObjectHeaders', '-XX:G1PeriodicGCInterval=60000', '--enable-native-access=ALL-UNNAMED');
    const aotCache = join(runtimeDir, 'ai4j-cli.aot');
    if (existsSync(aotCache)) jvmArgs.push(`-XX:AOTCache=${aotCache}`);
  }
  if (process.env.AI4J_JVM_OPTS) {
    jvmArgs.push(...process.env.AI4J_JVM_OPTS.trim().split(/\s+/));
  }

  const cliArgs = args.length === 0 ? ['tui'] : args;
  const child = spawn(javaBin, [...jvmArgs, '-jar', cliJar, ...cliArgs], { stdio: 'inherit' });
  child.on('error', (err) => {
    console.error(`[ai4j] Failed to start Java (${javaBin}): ${err.message}`);
    console.error('[ai4j] Install Java 8+ (JDK 25 LTS recommended) or run the zero-dependency installer from https://github.com/LnYo-Cly/ai4j');
    process.exit(1);
  });
  child.on('exit', (code) => process.exit(code ?? 0));
}

run();

#!/usr/bin/env bash
set -euo pipefail

# Build a minimal (~40 MB) jlink Java runtime image for AI4J Studio / CLI.
# Recommended: JDK 25 LTS (supports JDK 17 or newer).

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

MODULES="java.base,java.logging,java.naming,java.net.http,java.sql,java.xml,java.management,java.instrument,java.desktop,jdk.crypto.ec,jdk.httpserver,jdk.unsupported,jdk.zipfs"
OUTPUT_DIR="${REPO_ROOT}/ai4j-desktop/src-tauri/runtime/jre"
JDK_HOME="${JAVA_HOME:-}"
CLI_JAR=""
COPY_CLI_JAR=0
BUILD_AOT_CACHE=0
REUSE_JRE=0
DRY_RUN=0

usage() {
  cat <<'EOF'
Usage: build-jlink-jre.sh [OPTIONS]

Build a slim jlink JRE image for AI4J Studio zero-dependency packaging.

Options:
  --output, -o <dir>   Output JRE directory (default: ai4j-desktop/src-tauri/runtime/jre)
  --jdk-home <dir>     Explicit JDK 25+ home directory (JDK 17+ supported; defaults to JAVA_HOME or PATH)
  --cli-jar <path>     Copy specified ai4j-cli shaded JAR next to JRE as runtime/ai4j-cli.jar
  --copy-cli-jar       Auto-locate ai4j-cli/target/ai4j-cli-*-jar-with-dependencies.jar and copy it
  --build-aot-cache    On JDK 25+, generate runtime/ai4j-cli.aot via -XX:AOTCacheOutput for faster startup
  --reuse-jre          Reuse existing valid JRE image at --output when present (skip jlink, still refresh AOT)
  --dry-run            Validate jlink and print planned arguments without generating output
  -h, --help           Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --output|-o)
      OUTPUT_DIR="$2"
      shift 2
      ;;
    --jdk-home)
      JDK_HOME="$2"
      shift 2
      ;;
    --cli-jar)
      CLI_JAR="$2"
      COPY_CLI_JAR=1
      shift 2
      ;;
    --copy-cli-jar)
      COPY_CLI_JAR=1
      shift
      ;;
    --build-aot-cache)
      BUILD_AOT_CACHE=1
      shift
      ;;
    --reuse-jre)
      REUSE_JRE=1
      shift
      ;;
    --dry-run)
      DRY_RUN=1
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      usage >&2
      exit 1
      ;;
  esac
done

resolve_jlink() {
  if [[ -n "${JDK_HOME}" && -x "${JDK_HOME}/bin/jlink" ]]; then
    echo "${JDK_HOME}/bin/jlink"
    return 0
  fi
  if command -v jlink >/dev/null 2>&1; then
    command -v jlink
    return 0
  fi
  echo "ERROR: jlink not found. Install JDK 17+ and set JAVA_HOME or pass --jdk-home." >&2
  exit 1
}

JLINK_BIN="$(resolve_jlink)"
JLINK_VERSION_RAW="$("${JLINK_BIN}" --version 2>&1 | head -n 1 | tr -d '\r')"
JDK_MAJOR="$(echo "${JLINK_VERSION_RAW}" | sed -E 's/^[^0-9]*([0-9]+).*/\1/')"

if [[ -z "${JDK_MAJOR}" || ! "${JDK_MAJOR}" =~ ^[0-9]+$ ]]; then
  echo "ERROR: Could not parse JDK major version from jlink --version output: '${JLINK_VERSION_RAW}'" >&2
  exit 1
fi

if (( JDK_MAJOR < 17 )); then
  echo "ERROR: JDK 17+ is required for jlink packaging (found JDK ${JDK_MAJOR}: ${JLINK_VERSION_RAW})." >&2
  exit 1
fi

if (( JDK_MAJOR >= 21 )); then
  COMPRESS_FLAG="--compress=zip-6"
else
  COMPRESS_FLAG="--compress=2"
fi

echo "==> jlink binary : ${JLINK_BIN}"
echo "==> JDK version  : ${JLINK_VERSION_RAW} (major ${JDK_MAJOR})"
echo "==> Compression  : ${COMPRESS_FLAG}"
echo "==> Output dir   : ${OUTPUT_DIR}"
echo "==> Modules      : ${MODULES}"

if (( DRY_RUN == 1 )); then
  echo "==> [dry-run] Command:"
  echo "    \"${JLINK_BIN}\" --add-modules \"${MODULES}\" --strip-debug --no-man-pages --no-header-files \"${COMPRESS_FLAG}\" --output \"${OUTPUT_DIR}\""
  exit 0
fi

mkdir -p "$(dirname "${OUTPUT_DIR}")"
REUSED_OK=0
if (( REUSE_JRE == 1 )) && [[ -x "${OUTPUT_DIR}/bin/java" ]]; then
  if "${OUTPUT_DIR}/bin/java" -version >/dev/null 2>&1; then
    echo "==> Reusing cached slim JRE at ${OUTPUT_DIR} (skipping jlink)"
    chmod -R u+w "${OUTPUT_DIR}"
    REUSED_OK=1
  else
    echo "==> Cached JRE failed health check; rebuilding via jlink"
  fi
fi

if (( REUSED_OK == 0 )); then
  if [[ -e "${OUTPUT_DIR}" ]]; then
    echo "==> Removing existing runtime image at ${OUTPUT_DIR}"
    rm -rf "${OUTPUT_DIR}"
  fi

  "${JLINK_BIN}" \
    --add-modules "${MODULES}" \
    --strip-debug \
    --no-man-pages \
    --no-header-files \
    "${COMPRESS_FLAG}" \
    --output "${OUTPUT_DIR}"

  # Ensure bundled JRE files are owner-writable so incremental Tauri/Cargo resource
  # copies never fail with EACCES when refreshing cached build directories on Unix.
  chmod -R u+w "${OUTPUT_DIR}"
fi

if [[ ! -x "${OUTPUT_DIR}/bin/java" ]]; then
  echo "ERROR: jlink succeeded but ${OUTPUT_DIR}/bin/java was not produced." >&2
  exit 1
fi

echo "==> Verifying bundled runtime:"
if (( JDK_MAJOR >= 25 )); then
  "${OUTPUT_DIR}/bin/java" -XX:+UseCompactObjectHeaders -XX:G1PeriodicGCInterval=60000 --enable-native-access=ALL-UNNAMED -version 2>&1 | sed 's/^/    /'
else
  "${OUTPUT_DIR}/bin/java" -version 2>&1 | sed 's/^/    /'
fi

SIZE_KB="$(du -sk "${OUTPUT_DIR}" | awk '{print $1}')"
SIZE_MB="$(awk "BEGIN {printf \"%.2f\", ${SIZE_KB} / 1024}")"
echo "==> Final JRE image size: ${SIZE_MB} MB (${SIZE_KB} KB)"

if (( COPY_CLI_JAR == 1 )); then
  if [[ -z "${CLI_JAR}" ]]; then
    CLI_JAR="$(find "${REPO_ROOT}/ai4j-cli/target" -maxdepth 1 -name 'ai4j-cli-*-jar-with-dependencies.jar' 2>/dev/null | sort | tail -n 1 || true)"
  fi
  if [[ -z "${CLI_JAR}" || ! -f "${CLI_JAR}" ]]; then
    echo "ERROR: Could not locate shaded ai4j-cli JAR. Build it first with: mvn -pl ai4j-cli -am -DskipTests package" >&2
    exit 1
  fi
  TARGET_JAR="$(dirname "${OUTPUT_DIR}")/ai4j-cli.jar"
  cp -f "${CLI_JAR}" "${TARGET_JAR}"
  JAR_SIZE_KB="$(du -sk "${TARGET_JAR}" | awk '{print $1}')"
  JAR_SIZE_MB="$(awk "BEGIN {printf \"%.2f\", ${JAR_SIZE_KB} / 1024}")"
  echo "==> Copied CLI JAR -> ${TARGET_JAR} (${JAR_SIZE_MB} MB)"
fi

align_file_mtime_even_second_utc() {
  local target_file="$1"
  local required="${2:-0}"
  if [[ ! -f "${target_file}" ]]; then
    if (( required == 1 )); then
      echo "ERROR: Required file missing for even-second UTC mtime alignment: ${target_file}" >&2
      exit 1
    fi
    return 0
  fi
  if [[ ! -w "${target_file}" ]]; then
    if (( required == 1 )); then
      echo "ERROR: Required file is not writable for even-second UTC mtime alignment: ${target_file}" >&2
      exit 1
    fi
    return 0
  fi

  local py_bin=""
  if command -v python3 >/dev/null 2>&1; then
    py_bin="python3"
  elif command -v python >/dev/null 2>&1; then
    py_bin="python"
  fi

  if [[ -n "${py_bin}" ]]; then
    "${py_bin}" - "${target_file}" <<'PY'
import os
import sys

p = sys.argv[1]
st = os.stat(p)
even = int(st.st_mtime) - (int(st.st_mtime) % 2)
even_ns = even * 1_000_000_000
os.utime(p, ns=(even_ns, even_ns))
st2 = os.stat(p)
if st2.st_mtime_ns != even_ns or (int(st2.st_mtime) % 2) != 0:
    sys.stderr.write(
        f"ERROR: Even-second UTC mtime alignment failed for {p} (st_mtime_ns={st2.st_mtime_ns})\n"
    )
    sys.exit(1)
PY
    return 0
  fi

  # Portable fallback when python3/python is unavailable (GNU stat/date on Linux, BSD stat/date on macOS).
  local mtime_sec=""
  if mtime_sec="$(stat -c %Y "${target_file}" 2>/dev/null)"; then
    :
  elif mtime_sec="$(stat -f %m "${target_file}" 2>/dev/null)"; then
    :
  else
    echo "ERROR: Neither python3/python nor stat is available to align mtime of ${target_file}" >&2
    exit 1
  fi

  local even_sec=$(( mtime_sec - (mtime_sec % 2) ))
  local stamp=""
  if stamp="$(TZ=UTC date -d "@${even_sec}" '+%Y%m%d%H%M.%S' 2>/dev/null)"; then
    TZ=UTC touch -t "${stamp}" "${target_file}"
  elif stamp="$(TZ=UTC date -r "${even_sec}" '+%Y%m%d%H%M.%S' 2>/dev/null)"; then
    TZ=UTC touch -t "${stamp}" "${target_file}"
  else
    echo "ERROR: Could not format even-second UTC timestamp for touch fallback on ${target_file}" >&2
    exit 1
  fi

  local verify_sec=""
  if verify_sec="$(stat -c %Y "${target_file}" 2>/dev/null)"; then
    :
  else
    verify_sec="$(stat -f %m "${target_file}")"
  fi
  if (( verify_sec % 2 != 0 )); then
    echo "ERROR: Even-second UTC mtime alignment failed for ${target_file} (mtime=${verify_sec})" >&2
    exit 1
  fi
}

if (( BUILD_AOT_CACHE == 1 )); then
  ABS_OUTPUT_DIR="$(cd "${OUTPUT_DIR}" && pwd)"
  RUNTIME_DIR="$(dirname "${ABS_OUTPUT_DIR}")"
  JAVA_BIN="${ABS_OUTPUT_DIR}/bin/java"
  RUNTIME_JAR="${RUNTIME_DIR}/ai4j-cli.jar"
  AOT_CACHE_FILE="${RUNTIME_DIR}/ai4j-cli.aot"
  if (( JDK_MAJOR < 25 )); then
    echo "==> Skipping AOT cache generation (requires JDK 25+, found JDK ${JDK_MAJOR})."
  elif [[ ! -f "${RUNTIME_JAR}" ]]; then
    echo "==> Skipping AOT cache generation (${RUNTIME_JAR} not found)."
  else
    # Snap JAR and modules image timestamps to exact even UTC seconds (.000000000Z)
    # so archive/installer timestamp truncation (tar/cpio/HFS+/ZIP/DOS 2s) never invalidates AOT.
    align_file_mtime_even_second_utc "${RUNTIME_JAR}" 1
    for extra_jar in "${RUNTIME_DIR}"/*.jar; do
      if [[ -f "${extra_jar}" && "${extra_jar}" != "${RUNTIME_JAR}" ]]; then
        align_file_mtime_even_second_utc "${extra_jar}" 0
      fi
    done
    align_file_mtime_even_second_utc "${ABS_OUTPUT_DIR}/lib/modules" 0
    echo "==> Aligned mtime to even UTC second: ${RUNTIME_JAR}"

    echo "==> Generating JDK ${JDK_MAJOR} Leyden AOT startup cache -> ${AOT_CACHE_FILE}"
    rm -f "${AOT_CACHE_FILE}"
    WARMUP_WS="$(mktemp -d)"
    trap 'rm -rf "${WARMUP_WS}"' EXIT
    # Keep an explicit directory prefix on -jar (${RUNTIME_JAR}) so HotSpot JDK 25 computes
    # a non-empty dumptime Longest Common Prefix and relocates cleanly to any install path.
    (
      cd "${RUNTIME_DIR}"
      "${JAVA_BIN}" \
        -Dfile.encoding=UTF-8 \
        -XX:+UseCompactObjectHeaders \
        -XX:G1PeriodicGCInterval=60000 \
        --enable-native-access=ALL-UNNAMED \
        "-XX:AOTCacheOutput=${AOT_CACHE_FILE}" \
        -jar "${RUNTIME_JAR}" \
        serve --host 127.0.0.1 --port 0 --no-auth --no-daemon-file --no-session --workspace "${WARMUP_WS}" --warmup-exit >/dev/null
    )
    if [[ ! -f "${AOT_CACHE_FILE}" ]]; then
      echo "ERROR: AOT cache file ${AOT_CACHE_FILE} was not generated." >&2
      exit 1
    fi
    AOT_SIZE_KB="$(du -sk "${AOT_CACHE_FILE}" | awk '{print $1}')"
    AOT_SIZE_MB="$(awk "BEGIN {printf \"%.2f\", ${AOT_SIZE_KB} / 1024}")"
    echo "==> Generated AOT cache: ${AOT_CACHE_FILE} (${AOT_SIZE_MB} MB)"

    # Verify from an external working directory that AOT cache maps with zero [error][aot] lines.
    echo "==> Smoke-checking AOT cache load -> ${AOT_CACHE_FILE}"
    SMOKE_OUTPUT=""
    if ! SMOKE_OUTPUT="$(
      cd "${WARMUP_WS}"
      "${JAVA_BIN}" \
        -Dfile.encoding=UTF-8 \
        -XX:+UseCompactObjectHeaders \
        -XX:G1PeriodicGCInterval=60000 \
        --enable-native-access=ALL-UNNAMED \
        "-XX:AOTCache=${AOT_CACHE_FILE}" \
        -Xlog:aot=error \
        -jar "${RUNTIME_JAR}" \
        --help 2>&1
    )"; then
      echo "ERROR: AOT cache smoke check exited non-zero:" >&2
      echo "${SMOKE_OUTPUT}" >&2
      exit 1
    fi
    if printf '%s\n' "${SMOKE_OUTPUT}" | grep -Eq '\[error[[:space:]]*\]\[aot'; then
      echo "ERROR: AOT cache smoke check reported [error][aot]:" >&2
      printf '%s\n' "${SMOKE_OUTPUT}" | grep -E '\[error[[:space:]]*\]\[aot' >&2
      exit 1
    fi
    echo "==> AOT cache smoke check PASSED (0 [error][aot] lines)."
    rm -rf "${WARMUP_WS}"
    trap - EXIT
  fi
fi

echo "==> Done."

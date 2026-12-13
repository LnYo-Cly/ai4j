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

if (( BUILD_AOT_CACHE == 1 )); then
  RUNTIME_DIR="$(dirname "${OUTPUT_DIR}")"
  RUNTIME_JAR="${RUNTIME_DIR}/ai4j-cli.jar"
  AOT_CACHE_FILE="${RUNTIME_DIR}/ai4j-cli.aot"
  if (( JDK_MAJOR < 25 )); then
    echo "==> Skipping AOT cache generation (requires JDK 25+, found JDK ${JDK_MAJOR})."
  elif [[ ! -f "${RUNTIME_JAR}" ]]; then
    echo "==> Skipping AOT cache generation (${RUNTIME_JAR} not found)."
  else
    echo "==> Generating JDK ${JDK_MAJOR} Leyden AOT startup cache -> ${AOT_CACHE_FILE}"
    rm -f "${AOT_CACHE_FILE}"
    WARMUP_WS="$(mktemp -d)"
    trap 'rm -rf "${WARMUP_WS}"' EXIT
    "${OUTPUT_DIR}/bin/java" \
      -Dfile.encoding=UTF-8 \
      -XX:+UseCompactObjectHeaders \
      -XX:G1PeriodicGCInterval=60000 \
      --enable-native-access=ALL-UNNAMED \
      "-XX:AOTCacheOutput=${AOT_CACHE_FILE}" \
      -jar "${RUNTIME_JAR}" \
      serve --host 127.0.0.1 --port 0 --no-auth --no-daemon-file --no-session --workspace "${WARMUP_WS}" --warmup-exit >/dev/null
    rm -rf "${WARMUP_WS}"
    trap - EXIT
    if [[ ! -f "${AOT_CACHE_FILE}" ]]; then
      echo "ERROR: AOT cache file ${AOT_CACHE_FILE} was not generated." >&2
      exit 1
    fi
    AOT_SIZE_KB="$(du -sk "${AOT_CACHE_FILE}" | awk '{print $1}')"
    AOT_SIZE_MB="$(awk "BEGIN {printf \"%.2f\", ${AOT_SIZE_KB} / 1024}")"
    echo "==> Generated AOT cache: ${AOT_CACHE_FILE} (${AOT_SIZE_MB} MB)"
  fi
fi

echo "==> Done."

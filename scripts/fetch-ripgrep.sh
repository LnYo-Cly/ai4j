#!/usr/bin/env bash
set -euo pipefail

# Fetches and SHA-256 verifies a pinned official BurntSushi/ripgrep static binary
# into <output-dir>/rg for bundling into AI4J Studio Desktop or ~/.ai4j/bin.

RG_VERSION="${AI4J_RG_VERSION:-15.1.0}"
OUTPUT_DIR="ai4j-desktop/src-tauri/runtime/bin"
TARGET_PLATFORM=""
FORCE=0

usage() {
  cat <<'EOF'
Usage: scripts/fetch-ripgrep.sh [--output <dir>] [--platform <os-arch>] [--force]

Options:
  --output <dir>        Destination directory for the rg binary (default: ai4j-desktop/src-tauri/runtime/bin)
  --platform <os-arch>  Override auto-detected target: macos-arm64, macos-x64, linux-x64, linux-arm64
  --force               Re-download even if rg already exists in output directory
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --output)
      OUTPUT_DIR="$2"
      shift 2
      ;;
    --platform)
      TARGET_PLATFORM="$2"
      shift 2
      ;;
    --force)
      FORCE=1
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

detect_platform() {
  local os arch
  case "$(uname -s)" in
    Darwin) os="macos" ;;
    Linux)  os="linux" ;;
    *)
      echo "Unsupported OS for fetch-ripgrep.sh: $(uname -s)" >&2
      exit 1
      ;;
  esac
  case "$(uname -m)" in
    x86_64|amd64)  arch="x64" ;;
    arm64|aarch64) arch="arm64" ;;
    *)
      echo "Unsupported CPU architecture: $(uname -m)" >&2
      exit 1
      ;;
  esac
  echo "${os}-${arch}"
}

PLATFORM="${TARGET_PLATFORM:-$(detect_platform)}"

case "${PLATFORM}" in
  macos-arm64)
    TRIPLE="aarch64-apple-darwin"
    EXPECTED_SHA256="378e973289176ca0c6054054ee7f631a065874a352bf43f0fa60ef079b6ba715"
    ;;
  macos-x64)
    TRIPLE="x86_64-apple-darwin"
    EXPECTED_SHA256="64811cb24e77cac3057d6c40b63ac9becf9082eedd54ca411b475b755d334882"
    ;;
  linux-x64)
    TRIPLE="x86_64-unknown-linux-musl"
    EXPECTED_SHA256="1c9297be4a084eea7ecaedf93eb03d058d6faae29bbc57ecdaf5063921491599"
    ;;
  linux-arm64)
    TRIPLE="aarch64-unknown-linux-gnu"
    EXPECTED_SHA256="2b661c6ef508e902f388e9098d9c4c5aca72c87b55922d94abdba830b4dc885e"
    ;;
  *)
    echo "Unsupported platform: ${PLATFORM}" >&2
    exit 1
    ;;
esac

mkdir -p "${OUTPUT_DIR}"
DEST_BIN="${OUTPUT_DIR}/rg"

if [[ "${FORCE}" -eq 0 && -x "${DEST_BIN}" ]]; then
  if "${DEST_BIN}" --version >/dev/null 2>&1; then
    echo "[fetch-ripgrep] Existing rg ready at ${DEST_BIN} ($("${DEST_BIN}" --version | head -n 1))"
    exit 0
  fi
fi

ARCHIVE="ripgrep-${RG_VERSION}-${TRIPLE}.tar.gz"
URL="https://github.com/BurntSushi/ripgrep/releases/download/${RG_VERSION}/${ARCHIVE}"

TMP_DIR="$(mktemp -d 2>/dev/null || mktemp -d -t ai4j-rg)"
trap 'rm -rf "${TMP_DIR}"' EXIT

ARCHIVE_PATH="${TMP_DIR}/${ARCHIVE}"
echo "[fetch-ripgrep] Downloading ${URL}..."
if command -v curl >/dev/null 2>&1; then
  curl -fsSL --retry 3 --retry-delay 2 -o "${ARCHIVE_PATH}" "${URL}"
elif command -v wget >/dev/null 2>&1; then
  wget -qO "${ARCHIVE_PATH}" "${URL}"
else
  echo "Neither curl nor wget is available" >&2
  exit 1
fi

compute_sha256() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | awk '{print $1}'
  else
    echo "Neither sha256sum nor shasum is available" >&2
    exit 1
  fi
}

ACTUAL_SHA256="$(compute_sha256 "${ARCHIVE_PATH}")"
if [[ "${RG_VERSION}" == "15.1.0" && "${ACTUAL_SHA256}" != "${EXPECTED_SHA256}" ]]; then
  echo "[fetch-ripgrep] SHA-256 mismatch for ${ARCHIVE}: expected ${EXPECTED_SHA256}, got ${ACTUAL_SHA256}" >&2
  exit 1
fi

tar -xzf "${ARCHIVE_PATH}" -C "${TMP_DIR}"
EXTRACTED_BIN="${TMP_DIR}/ripgrep-${RG_VERSION}-${TRIPLE}/rg"
if [[ ! -f "${EXTRACTED_BIN}" ]]; then
  EXTRACTED_BIN="$(find "${TMP_DIR}" -type f -name rg | head -n 1)"
fi
if [[ -z "${EXTRACTED_BIN}" || ! -f "${EXTRACTED_BIN}" ]]; then
  echo "[fetch-ripgrep] Could not locate rg binary inside ${ARCHIVE}" >&2
  exit 1
fi

cp -f "${EXTRACTED_BIN}" "${DEST_BIN}"
chmod +x "${DEST_BIN}"
echo "[fetch-ripgrep] Installed ${DEST_BIN} ($("${DEST_BIN}" --version | head -n 1))"

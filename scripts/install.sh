#!/usr/bin/env bash
set -euo pipefail

# AI4J Zero-Dependency Installer (macOS / Linux)
# Usage:
#   curl -fsSL https://raw.githubusercontent.com/LnYo-Cly/ai4j/main/scripts/install.sh | bash
#
# Environment overrides:
#   AI4J_RELEASE_REPO       GitHub repo slug (default: LnYo-Cly/ai4j)
#   AI4J_VERSION            Release tag such as studio-v0.1.0 or 'latest' (default: latest)
#   AI4J_INSTALL_DIR        Install root (default: $HOME/.ai4j)
#   AI4J_FORCE_PORTABLE_JRE Set to 1 to always download portable JRE into ~/.ai4j/runtime/jre
#   AI4J_SKIP_DOCTOR        Set to 1 to skip running 'ai4j doctor' after install
#   AI4J_SKIP_RIPGREP       Set to 1 to skip installing bundled ripgrep into ~/.ai4j/bin/rg

AI4J_RELEASE_REPO="${AI4J_RELEASE_REPO:-LnYo-Cly/ai4j}"
AI4J_VERSION="${AI4J_VERSION:-latest}"
AI4J_INSTALL_DIR="${AI4J_INSTALL_DIR:-$HOME/.ai4j}"
AI4J_FORCE_PORTABLE_JRE="${AI4J_FORCE_PORTABLE_JRE:-0}"
AI4J_SKIP_DOCTOR="${AI4J_SKIP_DOCTOR:-0}"
AI4J_SKIP_RIPGREP="${AI4J_SKIP_RIPGREP:-0}"

BIN_DIR="${AI4J_INSTALL_DIR}/bin"
RUNTIME_DIR="${AI4J_INSTALL_DIR}/runtime"
JRE_DIR="${RUNTIME_DIR}/jre"

log()  { printf '[ai4j-install] %s\n' "$*"; }
warn() { printf '[ai4j-install] WARNING: %s\n' "$*" >&2; }
fail() { printf '[ai4j-install] ERROR: %s\n' "$*" >&2; exit 1; }

need_cmd() {
  if ! command -v "$1" >/dev/null 2>&1; then
    fail "Required command '$1' is not installed."
  fi
}

detect_os() {
  local uname_s
  uname_s="$(uname -s | tr '[:upper:]' '[:lower:]')"
  case "${uname_s}" in
    linux*)  echo "linux" ;;
    darwin*) echo "darwin" ;;
    msys*|mingw*|cygwin*)
      fail "Windows detected. Please use PowerShell installer: irm https://raw.githubusercontent.com/${AI4J_RELEASE_REPO}/main/scripts/install.ps1 | iex"
      ;;
    *)
      fail "Unsupported operating system: ${uname_s}"
      ;;
  esac
}

detect_arch() {
  local uname_m
  uname_m="$(uname -m)"
  case "${uname_m}" in
    x86_64|amd64) echo "x64" ;;
    aarch64|arm64) echo "arm64" ;;
    *)
      fail "Unsupported CPU architecture: ${uname_m}"
      ;;
  esac
}

download_file() {
  local url="$1"
  local dest="$2"
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL --retry 3 --retry-delay 1 -o "${dest}" "${url}"
  elif command -v wget >/dev/null 2>&1; then
    wget -qO "${dest}" "${url}"
  else
    fail "Either 'curl' or 'wget' is required to download artifacts."
  fi
}

compute_sha256() {
  local file="$1"
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "${file}" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "${file}" | awk '{print $1}'
  else
    fail "Neither 'sha256sum' nor 'shasum' is available for SHA-256 verification."
  fi
}

verify_sha256() {
  local file="$1"
  local asset_name="$2"
  local sums_file="$3"

  if [[ ! -f "${sums_file}" ]]; then
    warn "SHA256SUMS.txt not found; skipping checksum verification for ${asset_name}."
    return 0
  fi

  local expected
  expected="$(awk -v target="${asset_name}" '$2 == target || $2 == ("*" target) {print $1; exit}' "${sums_file}")"
  if [[ -z "${expected}" ]]; then
    warn "No checksum entry for ${asset_name} in SHA256SUMS.txt; skipping verification."
    return 0
  fi

  local actual
  actual="$(compute_sha256 "${file}")"
  if [[ "${actual}" != "${expected}" ]]; then
    fail "SHA-256 mismatch for ${asset_name}: expected ${expected}, got ${actual}"
  fi
  log "Verified SHA-256 for ${asset_name}"
}

detect_java_major() {
  local java_bin="$1"
  if [[ ! -x "${java_bin}" ]]; then
    echo "0"
    return 0
  fi
  local version_line
  version_line="$("${java_bin}" -version 2>&1 | head -n 1 || true)"
  if [[ "${version_line}" =~ \"1\.([0-9]+)\. ]]; then
    echo "${BASH_REMATCH[1]}"
  elif [[ "${version_line}" =~ \"([0-9]+) ]]; then
    echo "${BASH_REMATCH[1]}"
  else
    echo "0"
  fi
}

has_host_java8_plus() {
  if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/java" ]]; then
    local major
    major="$(detect_java_major "${JAVA_HOME}/bin/java")"
    if (( major >= 8 )); then
      log "Detected host Java ${major} at ${JAVA_HOME}/bin/java"
      return 0
    fi
  fi
  if command -v java >/dev/null 2>&1; then
    local java_path major
    java_path="$(command -v java)"
    major="$(detect_java_major "${java_path}")"
    if (( major >= 8 )); then
      log "Detected host Java ${major} at ${java_path}"
      return 0
    fi
  fi
  return 1
}

install_portable_jre() {
  local os="$1"
  local arch="$2"
  local base_url="$3"
  local sums_file="$4"
  local tmp_dir="$5"

  if [[ -x "${JRE_DIR}/bin/java" ]]; then
    local cached_major
    cached_major="$(detect_java_major "${JRE_DIR}/bin/java")"
    if (( cached_major >= 8 )) && [[ "${AI4J_FORCE_PORTABLE_JRE}" != "1" ]]; then
      log "Using cached portable JRE ${cached_major} at ${JRE_DIR}"
      return 0
    fi
  fi

  local jre_archive="${tmp_dir}/jre.tar.gz"
  local release_jre_asset="ai4j-jre-${os}-${arch}.tar.gz"

  if [[ -f "${sums_file}" ]] && grep -Fq "${release_jre_asset}" "${sums_file}"; then
    log "Downloading bundled JRE archive (${release_jre_asset})..."
    download_file "${base_url}/${release_jre_asset}" "${jre_archive}"
    verify_sha256 "${jre_archive}" "${release_jre_asset}" "${sums_file}"
  else
    local adoptium_os="${os}"
    if [[ "${os}" == "darwin" ]]; then
      adoptium_os="mac"
    fi
    local adoptium_arch="${arch}"
    if [[ "${arch}" == "arm64" ]]; then
      adoptium_arch="aarch64"
    fi
    local adoptium_url="https://api.adoptium.net/v3/binary/latest/25/ga/${adoptium_os}/${adoptium_arch}/jre/hotspot/normal/eclipse"
    log "No host Java 8+ found. Downloading portable Temurin 25 LTS JRE (${adoptium_os}/${adoptium_arch})..."
    download_file "${adoptium_url}" "${jre_archive}"
  fi

  local extract_dir="${tmp_dir}/jre-extract"
  mkdir -p "${extract_dir}"
  tar -xzf "${jre_archive}" -C "${extract_dir}"

  local found_java
  found_java="$(find "${extract_dir}" -type f -path '*/bin/java' | head -n 1 || true)"
  if [[ -z "${found_java}" ]]; then
    fail "Downloaded JRE archive did not contain bin/java."
  fi

  local jre_root
  jre_root="$(cd "$(dirname "${found_java}")/.." && pwd)"
  rm -rf "${JRE_DIR}"
  mkdir -p "${RUNTIME_DIR}"
  mv "${jre_root}" "${JRE_DIR}"
  chmod +x "${JRE_DIR}/bin/java"
  log "Installed portable JRE to ${JRE_DIR}"
}

write_launcher() {
  local launcher="${BIN_DIR}/ai4j"
  cat > "${launcher}" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail

AI4J_HOME="${AI4J_INSTALL_DIR:-$HOME/.ai4j}"
AI4J_JAR="${AI4J_CLI_JAR:-${AI4J_HOME}/runtime/ai4j-cli.jar}"

if [[ "${1:-}" == "tui" && -x "${AI4J_HOME}/bin/ai4j-tui" ]]; then
  shift
  exec "${AI4J_HOME}/bin/ai4j-tui" "$@"
fi

if [[ -x "${AI4J_HOME}/runtime/jre/bin/java" ]]; then
  JAVA_BIN="${AI4J_HOME}/runtime/jre/bin/java"
elif [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/java" ]]; then
  JAVA_BIN="${JAVA_HOME}/bin/java"
elif command -v java >/dev/null 2>&1; then
  JAVA_BIN="$(command -v java)"
else
  echo "ai4j: unable to locate Java runtime. Re-run scripts/install.sh to install a portable JRE." >&2
  exit 1
fi

if [[ ! -f "${AI4J_JAR}" ]]; then
  echo "ai4j: runtime JAR not found at ${AI4J_JAR}" >&2
  exit 1
fi

exec "${JAVA_BIN}" -Dfile.encoding=UTF-8 -jar "${AI4J_JAR}" "$@"
EOF
  chmod +x "${launcher}"
}

print_path_guidance() {
  case ":${PATH}:" in
    *":${BIN_DIR}:"*)
      log "${BIN_DIR} is already in your PATH."
      ;;
    *)
      local shell_name rc_file
      shell_name="$(basename "${SHELL:-sh}")"
      case "${shell_name}" in
        zsh)  rc_file="~/.zshrc" ;;
        bash) rc_file="~/.bashrc" ;;
        fish) rc_file="~/.config/fish/config.fish" ;;
        *)    rc_file="your shell profile" ;;
      esac
      echo ""
      echo "Add AI4J to your PATH by adding this line to ${rc_file}:"
      if [[ "${shell_name}" == "fish" ]]; then
        echo "  fish_add_path \"${BIN_DIR}\""
      else
        echo "  export PATH=\"${BIN_DIR}:\$PATH\""
      fi
      echo ""
      ;;
  esac
}

main() {
  need_cmd tar
  local os arch base_url tmp_dir sums_file

  os="$(detect_os)"
  arch="$(detect_arch)"
  log "Target platform: ${os}-${arch}"
  log "Release source : ${AI4J_RELEASE_REPO} (${AI4J_VERSION})"

  local resolved_version="${AI4J_VERSION}"
  if [[ "${AI4J_VERSION}" == "latest" ]]; then
    local api_tag=""
    if command -v curl >/dev/null 2>&1; then
      api_tag="$(curl -fsSL -H 'Accept: application/vnd.github+json' "https://api.github.com/repos/${AI4J_RELEASE_REPO}/releases?per_page=15" 2>/dev/null \
        | grep -oE '"tag_name"[[:space:]]*:[[:space:]]*"studio-v[^"]+"' | head -n 1 | sed -E 's/.*"([^"]+)"/\1/' || true)"
    fi
    if [[ -n "${api_tag}" ]]; then
      resolved_version="${api_tag}"
      log "Resolved latest AI4J Studio release: ${resolved_version}"
    fi
  fi

  if [[ "${resolved_version}" == "latest" ]]; then
    base_url="https://github.com/${AI4J_RELEASE_REPO}/releases/latest/download"
  else
    base_url="https://github.com/${AI4J_RELEASE_REPO}/releases/download/${resolved_version}"
  fi

  tmp_dir="$(mktemp -d 2>/dev/null || mktemp -d -t ai4j-install)"
  trap 'rm -rf "${tmp_dir}"' EXIT

  mkdir -p "${BIN_DIR}" "${RUNTIME_DIR}"

  sums_file="${tmp_dir}/SHA256SUMS.txt"
  if ! download_file "${base_url}/SHA256SUMS.txt" "${sums_file}" 2>/dev/null; then
    warn "Could not download SHA256SUMS.txt from ${base_url}; continuing without manifest checksum."
    rm -f "${sums_file}"
  fi

  # 1. Install portable JRE if host lacks Java 8+
  if [[ "${AI4J_FORCE_PORTABLE_JRE}" == "1" ]] || ! has_host_java8_plus; then
    install_portable_jre "${os}" "${arch}" "${base_url}" "${sums_file}" "${tmp_dir}"
  fi

  # 2. Download & verify ai4j-cli.jar
  local cli_tmp="${tmp_dir}/ai4j-cli.jar"
  log "Downloading ai4j-cli.jar..."
  download_file "${base_url}/ai4j-cli.jar" "${cli_tmp}"
  verify_sha256 "${cli_tmp}" "ai4j-cli.jar" "${sums_file}"
  mv -f "${cli_tmp}" "${RUNTIME_DIR}/ai4j-cli.jar"

  # 3. Download & verify native ai4j-tui binary (if published for this target)
  local tui_asset="ai4j-tui-${os}-${arch}"
  local tui_tmp="${tmp_dir}/${tui_asset}"
  if download_file "${base_url}/${tui_asset}" "${tui_tmp}" 2>/dev/null; then
    verify_sha256 "${tui_tmp}" "${tui_asset}" "${sums_file}"
    mv -f "${tui_tmp}" "${BIN_DIR}/ai4j-tui"
    chmod +x "${BIN_DIR}/ai4j-tui"
    log "Installed native TUI binary to ${BIN_DIR}/ai4j-tui"
  else
    warn "Native TUI asset (${tui_asset}) not found in release; CLI launcher will still work."
  fi

  # 3b. Install bundled ripgrep (rg) into ~/.ai4j/bin for fast native grep/glob
  if [[ "${AI4J_SKIP_RIPGREP}" != "1" && ! -x "${BIN_DIR}/rg" ]]; then
    local rg_version="15.1.0"
    local rg_triple="" rg_expected_sha=""
    case "${os}-${arch}" in
      darwin-arm64) rg_triple="aarch64-apple-darwin"; rg_expected_sha="378e973289176ca0c6054054ee7f631a065874a352bf43f0fa60ef079b6ba715" ;;
      darwin-x64)   rg_triple="x86_64-apple-darwin"; rg_expected_sha="64811cb24e77cac3057d6c40b63ac9becf9082eedd54ca411b475b755d334882" ;;
      linux-x64)    rg_triple="x86_64-unknown-linux-musl"; rg_expected_sha="1c9297be4a084eea7ecaedf93eb03d058d6faae29bbc57ecdaf5063921491599" ;;
      linux-arm64)  rg_triple="aarch64-unknown-linux-gnu"; rg_expected_sha="2b661c6ef508e902f388e9098d9c4c5aca72c87b55922d94abdba830b4dc885e" ;;
    esac
    if [[ -n "${rg_triple}" ]]; then
      local rg_archive="ripgrep-${rg_version}-${rg_triple}.tar.gz"
      local rg_tar="${tmp_dir}/${rg_archive}"
      log "Downloading ripgrep ${rg_version} (${rg_triple})..."
      if download_file "https://github.com/BurntSushi/ripgrep/releases/download/${rg_version}/${rg_archive}" "${rg_tar}" 2>/dev/null; then
        local rg_actual_sha=""
        if command -v sha256sum >/dev/null 2>&1; then
          rg_actual_sha="$(sha256sum "${rg_tar}" | awk '{print $1}')"
        elif command -v shasum >/dev/null 2>&1; then
          rg_actual_sha="$(shasum -a 256 "${rg_tar}" | awk '{print $1}')"
        fi
        if [[ -z "${rg_actual_sha}" || "${rg_actual_sha}" == "${rg_expected_sha}" ]]; then
          mkdir -p "${tmp_dir}/rg-extract"
          if tar -xzf "${rg_tar}" -C "${tmp_dir}/rg-extract" 2>/dev/null; then
            local rg_bin
            rg_bin="$(find "${tmp_dir}/rg-extract" -type f -name rg | head -n 1 || true)"
            if [[ -n "${rg_bin}" && -f "${rg_bin}" ]]; then
              cp -f "${rg_bin}" "${BIN_DIR}/rg"
              chmod +x "${BIN_DIR}/rg"
              log "Installed ripgrep to ${BIN_DIR}/rg"
            fi
          fi
        else
          warn "SHA-256 mismatch for ${rg_archive}; skipping ripgrep install (Java fallback remains available)."
        fi
      else
        warn "Could not download ripgrep (${rg_archive}); AI4J will use built-in Java grep fallback."
      fi
    fi
  fi

  # 4. Write ai4j launcher wrapper
  write_launcher
  log "Installed ai4j launcher to ${BIN_DIR}/ai4j"

  print_path_guidance

  # 5. Run sanity check
  if [[ "${AI4J_SKIP_DOCTOR}" != "1" ]]; then
    log "Running 'ai4j doctor' sanity check..."
    if ! "${BIN_DIR}/ai4j" doctor; then
      warn "'ai4j doctor' reported warnings or non-zero exit. Run '${BIN_DIR}/ai4j doctor' to inspect."
    fi
  fi

  log "AI4J installation complete!"
}

main "$@"

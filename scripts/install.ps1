<#
.SYNOPSIS
    AI4J Zero-Dependency Installer for Windows.

.DESCRIPTION
    Downloads AI4J CLI JAR and native Windows TUI binary from GitHub Releases with SHA-256
    verification, caches a portable Java 25 LTS JRE into ~/.ai4j/runtime/jre if no Java 8+ is
    installed on the host, creates ai4j.cmd / ai4j.ps1 launchers in ~/.ai4j/bin, updates the
    User PATH, and runs 'ai4j doctor'.

.EXAMPLE
    irm https://raw.githubusercontent.com/LnYo-Cly/ai4j/main/scripts/install.ps1 | iex
#>
[CmdletBinding()]
param(
    [string]$Version = $(if ($env:AI4J_VERSION) { $env:AI4J_VERSION } else { 'latest' }),
    [string]$Repo = $(if ($env:AI4J_RELEASE_REPO) { $env:AI4J_RELEASE_REPO } else { 'LnYo-Cly/ai4j' }),
    [string]$InstallDir = $(if ($env:AI4J_INSTALL_DIR) { $env:AI4J_INSTALL_DIR } else { Join-Path $HOME '.ai4j' }),
    [switch]$ForcePortableJre,
    [switch]$NoModifyPath,
    [switch]$SkipDoctor,
    [switch]$SkipRipgrep
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# Ensure TLS 1.2+ on Windows PowerShell 5.1
try {
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
} catch {
    # Ignore on platforms where SecurityProtocol is managed automatically
}

$BinDir = Join-Path $InstallDir 'bin'
$RuntimeDir = Join-Path $InstallDir 'runtime'
$JreDir = Join-Path $RuntimeDir 'jre'

function Write-Info {
    param([string]$Message)
    Write-Host "[ai4j-install] $Message"
}

function Write-Warn {
    param([string]$Message)
    Write-Warning "[ai4j-install] $Message"
}

function Get-WindowsArch {
    try {
        $arch = [System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString().ToLowerInvariant()
        switch ($arch) {
            'x64'   { return 'x64' }
            'arm64' { return 'arm64' }
        }
    } catch {
        # Fallback for older .NET Framework
    }

    switch ($env:PROCESSOR_ARCHITECTURE) {
        'AMD64' { return 'x64' }
        'ARM64' { return 'arm64' }
        default { throw "Unsupported Windows architecture: $($env:PROCESSOR_ARCHITECTURE)" }
    }
}

function Get-JavaMajorVersion {
    param([string]$JavaExe)

    if ([string]::IsNullOrWhiteSpace($JavaExe) -or -not (Test-Path -LiteralPath $JavaExe -PathType Leaf)) {
        return 0
    }

    try {
        $output = (& $JavaExe -version 2>&1 | Select-Object -First 1).ToString()
        if ($output -match '"1\.(\d+)\.') {
            return [int]$Matches[1]
        }
        if ($output -match '"(\d+)') {
            return [int]$Matches[1]
        }
    } catch {
        return 0
    }
    return 0
}

function Test-HostJava8Plus {
    if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
        $candidate = Join-Path $env:JAVA_HOME 'bin\java.exe'
        $major = Get-JavaMajorVersion -JavaExe $candidate
        if ($major -ge 8) {
            Write-Info "Detected host Java $major at $candidate"
            return $true
        }
    }

    $cmd = Get-Command java -ErrorAction SilentlyContinue
    if ($null -ne $cmd) {
        $major = Get-JavaMajorVersion -JavaExe $cmd.Source
        if ($major -ge 8) {
            Write-Info "Detected host Java $major at $($cmd.Source)"
            return $true
        }
    }

    return $false
}

function Invoke-DownloadFile {
    param(
        [string]$Uri,
        [string]$OutFile
    )
    Invoke-WebRequest -Uri $Uri -OutFile $OutFile -UseBasicParsing
}

function Assert-Sha256 {
    param(
        [string]$FilePath,
        [string]$AssetName,
        [hashtable]$Checksums
    )

    if ($null -eq $Checksums -or $Checksums.Count -eq 0) {
        Write-Warn "SHA256SUMS.txt unavailable; skipping checksum verification for $AssetName."
        return
    }

    if (-not $Checksums.ContainsKey($AssetName)) {
        Write-Warn "No checksum entry for $AssetName in SHA256SUMS.txt; skipping verification."
        return
    }

    $expected = $Checksums[$AssetName].ToLowerInvariant()
    $actual = (Get-FileHash -LiteralPath $FilePath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actual -ne $expected) {
        throw "SHA-256 mismatch for ${AssetName}: expected $expected, got $actual"
    }
    Write-Info "Verified SHA-256 for $AssetName"
}

function Parse-ChecksumManifest {
    param([string]$Path)

    $map = @{}
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        return $map
    }

    foreach ($line in Get-Content -LiteralPath $Path) {
        $trimmed = $line.Trim()
        if ([string]::IsNullOrWhiteSpace($trimmed) -or $trimmed.StartsWith('#')) {
            continue
        }
        if ($trimmed -match '^([0-9a-fA-F]{64})\s+\*?(.+)$') {
            $hash = $Matches[1].ToLowerInvariant()
            $name = $Matches[2].Trim()
            $map[$name] = $hash
        }
    }
    return $map
}

function Install-PortableJre {
    param(
        [string]$Arch,
        [string]$BaseUrl,
        [hashtable]$Checksums,
        [string]$TempDir
    )

    $cachedJava = Join-Path $JreDir 'bin\java.exe'
    if (-not $ForcePortableJre -and (Get-JavaMajorVersion -JavaExe $cachedJava) -ge 8) {
        Write-Info "Using cached portable JRE at $JreDir"
        return
    }

    $jreZip = Join-Path $TempDir 'jre.zip'
    $releaseAsset = "ai4j-jre-windows-$Arch.zip"

    if ($Checksums.ContainsKey($releaseAsset)) {
        Write-Info "Downloading bundled JRE archive ($releaseAsset)..."
        Invoke-DownloadFile -Uri "$BaseUrl/$releaseAsset" -OutFile $jreZip
        Assert-Sha256 -FilePath $jreZip -AssetName $releaseAsset -Checksums $Checksums
    } else {
        $adoptiumArch = if ($Arch -eq 'arm64') { 'aarch64' } else { 'x64' }
        $adoptiumUrl = "https://api.adoptium.net/v3/binary/latest/25/ga/windows/$adoptiumArch/jre/hotspot/normal/eclipse"
        Write-Info "No host Java 8+ found. Downloading portable Temurin 25 LTS JRE (windows/$adoptiumArch)..."
        Invoke-DownloadFile -Uri $adoptiumUrl -OutFile $jreZip
    }

    $extractDir = Join-Path $TempDir 'jre-extract'
    Expand-Archive -LiteralPath $jreZip -DestinationPath $extractDir -Force

    $javaBinary = Get-ChildItem -LiteralPath $extractDir -Recurse -Filter 'java.exe' -File |
        Where-Object { $_.Directory.Name -eq 'bin' } |
        Select-Object -First 1

    if ($null -eq $javaBinary) {
        throw 'Downloaded JRE archive did not contain bin\java.exe.'
    }

    $extractedRoot = Split-Path -Parent (Split-Path -Parent $javaBinary.FullName)
    if (Test-Path -LiteralPath $JreDir) {
        Remove-Item -LiteralPath $JreDir -Recurse -Force
    }
    New-Item -ItemType Directory -Path $RuntimeDir -Force | Out-Null
    Move-Item -LiteralPath $extractedRoot -Destination $JreDir
    Write-Info "Installed portable JRE to $JreDir"
}

function Write-Launchers {
    $cmdPath = Join-Path $BinDir 'ai4j.cmd'
    $cmdContent = @'
@echo off
setlocal
set "AI4J_HOME=%USERPROFILE%\.ai4j"
if defined AI4J_INSTALL_DIR set "AI4J_HOME=%AI4J_INSTALL_DIR%"
set "AI4J_JAR=%AI4J_HOME%\runtime\ai4j-cli.jar"
if defined AI4J_CLI_JAR set "AI4J_JAR=%AI4J_CLI_JAR%"

if /I "%~1"=="tui" (
  if exist "%AI4J_HOME%\bin\ai4j-tui.exe" (
    shift
    "%AI4J_HOME%\bin\ai4j-tui.exe" %2 %3 %4 %5 %6 %7 %8 %9
    exit /b %ERRORLEVEL%
  )
)

set "JAVA_BIN="
if exist "%AI4J_HOME%\runtime\jre\bin\java.exe" (
  set "JAVA_BIN=%AI4J_HOME%\runtime\jre\bin\java.exe"
) else if defined JAVA_HOME (
  if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_BIN=%JAVA_HOME%\bin\java.exe"
)
if not defined JAVA_BIN set "JAVA_BIN=java"

if not exist "%AI4J_JAR%" (
  echo ai4j: runtime JAR not found at %AI4J_JAR% 1>&2
  exit /b 1
)

"%JAVA_BIN%" -Dfile.encoding=UTF-8 -jar "%AI4J_JAR%" %*
exit /b %ERRORLEVEL%
'@
    Set-Content -LiteralPath $cmdPath -Value $cmdContent -Encoding Ascii

    $ps1Path = Join-Path $BinDir 'ai4j.ps1'
    $ps1Content = @'
$Ai4jHome = if ($env:AI4J_INSTALL_DIR) { $env:AI4J_INSTALL_DIR } else { Join-Path $HOME '.ai4j' }
$Ai4jJar = if ($env:AI4J_CLI_JAR) { $env:AI4J_CLI_JAR } else { Join-Path $Ai4jHome 'runtime\ai4j-cli.jar' }
$TuiExe = Join-Path $Ai4jHome 'bin\ai4j-tui.exe'

if ($args.Length -gt 0 -and $args[0] -eq 'tui' -and (Test-Path -LiteralPath $TuiExe -PathType Leaf)) {
    $rest = if ($args.Length -gt 1) { $args[1..($args.Length - 1)] } else { @() }
    & $TuiExe @rest
    exit $LASTEXITCODE
}

$JavaBin = Join-Path $Ai4jHome 'runtime\jre\bin\java.exe'
if (-not (Test-Path -LiteralPath $JavaBin -PathType Leaf)) {
    if ($env:JAVA_HOME -and (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe') -PathType Leaf)) {
        $JavaBin = Join-Path $env:JAVA_HOME 'bin\java.exe'
    } else {
        $JavaBin = 'java'
    }
}

& $JavaBin '-Dfile.encoding=UTF-8' '-jar' $Ai4jJar @args
exit $LASTEXITCODE
'@
    Set-Content -LiteralPath $ps1Path -Value $ps1Content -Encoding UTF8
}

function Update-UserPath {
    param([string]$TargetBinDir)

    if ($NoModifyPath) {
        Write-Info "Skipped PATH modification (-NoModifyPath). Add $TargetBinDir to your PATH manually."
        return
    }

    $userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
    $entries = @()
    if (-not [string]::IsNullOrWhiteSpace($userPath)) {
        $entries = $userPath -split ';' | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }
    }

    $normalizedTarget = $TargetBinDir.TrimEnd('\').ToLowerInvariant()
    $alreadyPresent = $false
    foreach ($entry in $entries) {
        if ($entry.TrimEnd('\').ToLowerInvariant() -eq $normalizedTarget) {
            $alreadyPresent = $true
            break
        }
    }

    if (-not $alreadyPresent) {
        $newUserPath = if ([string]::IsNullOrWhiteSpace($userPath)) {
            $TargetBinDir
        } else {
            "$TargetBinDir;$userPath"
        }
        [Environment]::SetEnvironmentVariable('Path', $newUserPath, 'User')
        Write-Info "Added $TargetBinDir to your User PATH. Restart your terminal to pick up PATH changes."
    } else {
        Write-Info "$TargetBinDir is already in your User PATH."
    }

    if (($env:Path -split ';') -notcontains $TargetBinDir) {
        $env:Path = "$TargetBinDir;$env:Path"
    }
}

# --- Main ---
$Arch = Get-WindowsArch
Write-Info "Target platform: windows-$Arch"
Write-Info "Release source : $Repo ($Version)"

$ResolvedVersion = $Version
if ($Version -eq 'latest') {
    try {
        $releases = Invoke-RestMethod -Uri "https://api.github.com/repos/$Repo/releases?per_page=15" -Headers @{ 'User-Agent' = 'ai4j-installer'; 'Accept' = 'application/vnd.github+json' } -TimeoutSec 10
        $studioRel = $releases | Where-Object { -not $_.draft -and $_.tag_name -like 'studio-v*' } | Select-Object -First 1
        if ($null -ne $studioRel -and -not [string]::IsNullOrWhiteSpace($studioRel.tag_name)) {
            $ResolvedVersion = $studioRel.tag_name
            Write-Info "Resolved latest AI4J Studio release: $ResolvedVersion"
        }
    } catch {
        Write-Warn "Could not query latest studio-v* tag via GitHub API; falling back to /releases/latest/download"
    }
}

$BaseUrl = if ($ResolvedVersion -eq 'latest') {
    "https://github.com/$Repo/releases/latest/download"
} else {
    "https://github.com/$Repo/releases/download/$ResolvedVersion"
}

$TempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("ai4j-install-" + [System.Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $TempDir -Force | Out-Null

try {
    New-Item -ItemType Directory -Path $BinDir -Force | Out-Null
    New-Item -ItemType Directory -Path $RuntimeDir -Force | Out-Null

    $sumsPath = Join-Path $TempDir 'SHA256SUMS.txt'
    $checksums = @{}
    try {
        Invoke-DownloadFile -Uri "$BaseUrl/SHA256SUMS.txt" -OutFile $sumsPath
        $checksums = Parse-ChecksumManifest -Path $sumsPath
    } catch {
        Write-Warn "Could not download SHA256SUMS.txt from ${BaseUrl}: $($_.Exception.Message)"
    }

    # 1. Ensure Java 8+ (install portable JRE if missing)
    if ($ForcePortableJre -or -not (Test-HostJava8Plus)) {
        Install-PortableJre -Arch $Arch -BaseUrl $BaseUrl -Checksums $checksums -TempDir $TempDir
    }

    # 2. Download & verify ai4j-cli.jar
    $cliTmp = Join-Path $TempDir 'ai4j-cli.jar'
    Write-Info 'Downloading ai4j-cli.jar...'
    Invoke-DownloadFile -Uri "$BaseUrl/ai4j-cli.jar" -OutFile $cliTmp
    Assert-Sha256 -FilePath $cliTmp -AssetName 'ai4j-cli.jar' -Checksums $checksums
    Move-Item -LiteralPath $cliTmp -Destination (Join-Path $RuntimeDir 'ai4j-cli.jar') -Force

    # 3. Download & verify native ai4j-tui binary (if published)
    $tuiAsset = "ai4j-tui-windows-$Arch.exe"
    $tuiTmp = Join-Path $TempDir $tuiAsset
    try {
        Invoke-DownloadFile -Uri "$BaseUrl/$tuiAsset" -OutFile $tuiTmp
        Assert-Sha256 -FilePath $tuiTmp -AssetName $tuiAsset -Checksums $checksums
        Move-Item -LiteralPath $tuiTmp -Destination (Join-Path $BinDir 'ai4j-tui.exe') -Force
        Write-Info "Installed native TUI binary to $(Join-Path $BinDir 'ai4j-tui.exe')"
    } catch {
        Write-Warn "Native TUI asset ($tuiAsset) not available in release; CLI launcher will still work."
    }

    # 3b. Install bundled ripgrep (rg.exe) into ~/.ai4j/bin for fast native grep/glob
    if (-not $SkipRipgrep) {
        $rgDest = Join-Path $BinDir 'rg.exe'
        if (-not (Test-Path -LiteralPath $rgDest -PathType Leaf)) {
            $rgVersion = '15.1.0'
            $rgTriple = if ($Arch -eq 'arm64') { 'aarch64-pc-windows-msvc' } else { 'x86_64-pc-windows-msvc' }
            $rgExpectedSha = if ($Arch -eq 'arm64') {
                '00d931fbcf9c3f46f3661878d6b9ce0533b664052f6f26487e35b2e52df02f8e'
            } else {
                '124510b94b6baa3380d051fdf4650eaa80a302c876d611e9dba0b2e18d87493a'
            }
            $rgArchive = "ripgrep-$rgVersion-$rgTriple.zip"
            $rgZip = Join-Path $TempDir $rgArchive
            try {
                Write-Info "Downloading ripgrep $rgVersion ($rgTriple)..."
                Invoke-DownloadFile -Uri "https://github.com/BurntSushi/ripgrep/releases/download/$rgVersion/$rgArchive" -OutFile $rgZip
                $rgActualSha = (Get-FileHash -LiteralPath $rgZip -Algorithm SHA256).Hash.ToLowerInvariant()
                if ($rgActualSha -ne $rgExpectedSha) {
                    throw "SHA-256 mismatch for ${rgArchive}: expected $rgExpectedSha, got $rgActualSha"
                }
                $rgExtract = Join-Path $TempDir 'rg-extract'
                Expand-Archive -LiteralPath $rgZip -DestinationPath $rgExtract -Force
                $rgExe = Get-ChildItem -Path $rgExtract -Recurse -Filter 'rg.exe' -File | Select-Object -First 1
                if ($null -ne $rgExe) {
                    Copy-Item -LiteralPath $rgExe.FullName -Destination $rgDest -Force
                    Write-Info "Installed ripgrep to $rgDest"
                }
            } catch {
                Write-Warn "Could not install ripgrep ($($_.Exception.Message)); AI4J will use built-in Java grep fallback."
            }
        }
    }

    # 4. Write launcher scripts & update PATH
    Write-Launchers
    Write-Info "Installed ai4j launchers to $BinDir"
    Update-UserPath -TargetBinDir $BinDir

    # 5. Sanity check
    if (-not $SkipDoctor) {
        Write-Info "Running 'ai4j doctor' sanity check..."
        & (Join-Path $BinDir 'ai4j.cmd') doctor
        if ($LASTEXITCODE -ne 0) {
            Write-Warn "'ai4j doctor' exited with code $LASTEXITCODE. Run 'ai4j doctor' to inspect."
        }
    }

    Write-Info 'AI4J installation complete!'
} finally {
    if (Test-Path -LiteralPath $TempDir) {
        Remove-Item -LiteralPath $TempDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}

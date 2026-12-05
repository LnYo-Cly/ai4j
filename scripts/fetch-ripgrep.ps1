<#
.SYNOPSIS
    Downloads and SHA-256 verifies a pinned official BurntSushi/ripgrep Windows binary
    into <OutputDir>\rg.exe for bundling into AI4J Studio Desktop or ~/.ai4j/bin.
#>
[CmdletBinding()]
param(
    [string]$OutputDir = 'ai4j-desktop\src-tauri\runtime\bin',
    [string]$Version = $(if ($env:AI4J_RG_VERSION) { $env:AI4J_RG_VERSION } else { '15.1.0' }),
    [ValidateSet('', 'x64', 'arm64')]
    [string]$Arch = '',
    [switch]$Force
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

try {
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
} catch {
}

if ([string]::IsNullOrWhiteSpace($Arch)) {
    try {
        $detected = [System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString().ToLowerInvariant()
        if ($detected -eq 'arm64') { $Arch = 'arm64' } else { $Arch = 'x64' }
    } catch {
        if ($env:PROCESSOR_ARCHITECTURE -eq 'ARM64') { $Arch = 'arm64' } else { $Arch = 'x64' }
    }
}

$Triple = if ($Arch -eq 'arm64') { 'aarch64-pc-windows-msvc' } else { 'x86_64-pc-windows-msvc' }
$ExpectedSha256 = if ($Arch -eq 'arm64') {
    '00d931fbcf9c3f46f3661878d6b9ce0533b664052f6f26487e35b2e52df02f8e'
} else {
    '124510b94b6baa3380d051fdf4650eaa80a302c876d611e9dba0b2e18d87493a'
}

New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
$DestBin = Join-Path $OutputDir 'rg.exe'

if (-not $Force -and (Test-Path -LiteralPath $DestBin -PathType Leaf)) {
    try {
        $ver = (& $DestBin --version 2>$null | Select-Object -First 1)
        if ($LASTEXITCODE -eq 0 -and -not [string]::IsNullOrWhiteSpace($ver)) {
            Write-Host "[fetch-ripgrep] Existing rg.exe ready at $DestBin ($ver)"
            exit 0
        }
    } catch {
    }
}

$Archive = "ripgrep-$Version-$Triple.zip"
$Url = "https://github.com/BurntSushi/ripgrep/releases/download/$Version/$Archive"
$TempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("ai4j-rg-" + [System.Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $TempDir -Force | Out-Null

try {
    $ArchivePath = Join-Path $TempDir $Archive
    Write-Host "[fetch-ripgrep] Downloading $Url..."
    Invoke-WebRequest -Uri $Url -OutFile $ArchivePath -UseBasicParsing

    $ActualSha256 = (Get-FileHash -LiteralPath $ArchivePath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($Version -eq '15.1.0' -and $ActualSha256 -ne $ExpectedSha256) {
        throw "SHA-256 mismatch for ${Archive}: expected $ExpectedSha256, got $ActualSha256"
    }

    $ExtractDir = Join-Path $TempDir 'extract'
    Expand-Archive -LiteralPath $ArchivePath -DestinationPath $ExtractDir -Force

    $RgExe = Get-ChildItem -Path $ExtractDir -Recurse -Filter 'rg.exe' -File | Select-Object -First 1
    if ($null -eq $RgExe) {
        throw "Could not locate rg.exe inside $Archive"
    }

    Copy-Item -LiteralPath $RgExe.FullName -Destination $DestBin -Force
    $ver = (& $DestBin --version | Select-Object -First 1)
    Write-Host "[fetch-ripgrep] Installed $DestBin ($ver)"
} finally {
    if (Test-Path -LiteralPath $TempDir) {
        Remove-Item -LiteralPath $TempDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}

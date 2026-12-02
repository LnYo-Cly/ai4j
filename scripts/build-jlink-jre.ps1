<#
.SYNOPSIS
    Build a minimal (~40 MB) jlink Java runtime image for AI4J Studio / CLI.

.DESCRIPTION
    Uses jlink from JDK 25 LTS (recommended; JDK 17+ supported) to assemble the exact Java modules
    required by ai4j-cli, OkHttp, Jackson, TLS/SSL, SQLite/JDBC, XML, and logging. Automatically
    selects --compress=zip-6 on JDK 21+ and --compress=2 on JDK 17-20.

.PARAMETER OutputDir
    Target directory for the jlink JRE image.
    Defaults to ai4j-desktop\src-tauri\runtime\jre.

.PARAMETER JdkHome
    Optional explicit path to a JDK 17+ installation directory.

.PARAMETER CliJar
    Optional explicit path to the shaded ai4j-cli JAR to copy next to the JRE as ai4j-cli.jar.

.PARAMETER CopyCliJar
    Auto-locate ai4j-cli\target\ai4j-cli-*-jar-with-dependencies.jar and copy it next to the JRE.

.PARAMETER DryRun
    Validate jlink and print the resolved command without writing files.
#>
[CmdletBinding()]
param(
    [string]$OutputDir,
    [string]$JdkHome,
    [string]$CliJar,
    [switch]$CopyCliJar,
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $ScriptDir

if ([string]::IsNullOrWhiteSpace($OutputDir)) {
    $OutputDir = Join-Path $RepoRoot 'ai4j-desktop\src-tauri\runtime\jre'
}

$Modules = 'java.base,java.logging,java.naming,java.net.http,java.sql,java.xml,java.management,java.instrument,java.desktop,jdk.crypto.ec,jdk.unsupported,jdk.zipfs'

function Resolve-JlinkBinary {
    param([string]$ExplicitJdkHome)

    if (-not [string]::IsNullOrWhiteSpace($ExplicitJdkHome)) {
        $candidate = Join-Path $ExplicitJdkHome 'bin\jlink.exe'
        if (Test-Path -LiteralPath $candidate -PathType Leaf) {
            return $candidate
        }
        throw "jlink.exe not found under specified JdkHome: $ExplicitJdkHome"
    }

    if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
        $candidate = Join-Path $env:JAVA_HOME 'bin\jlink.exe'
        if (Test-Path -LiteralPath $candidate -PathType Leaf) {
            return $candidate
        }
    }

    $cmd = Get-Command jlink -ErrorAction SilentlyContinue
    if ($null -ne $cmd) {
        return $cmd.Source
    }

    $searchRoots = @(
        'C:\Program Files\Eclipse Adoptium',
        'C:\Program Files\Java',
        'C:\Program Files\Microsoft'
    )
    foreach ($root in $searchRoots) {
        if (Test-Path -LiteralPath $root -PathType Container) {
            $found = Get-ChildItem -LiteralPath $root -Directory -ErrorAction SilentlyContinue |
                Sort-Object Name -Descending |
                ForEach-Object { Join-Path $_.FullName 'bin\jlink.exe' } |
                Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } |
                Select-Object -First 1
            if ($null -ne $found) {
                return $found
            }
        }
    }

    throw 'jlink.exe not found. Install JDK 17+ and set JAVA_HOME or pass -JdkHome.'
}

$JlinkBin = Resolve-JlinkBinary -ExplicitJdkHome $JdkHome
$VersionRaw = (& $JlinkBin --version 2>&1 | Select-Object -First 1).ToString().Trim()

if ($VersionRaw -notmatch '(\d+)') {
    throw "Could not parse JDK major version from jlink --version output: '$VersionRaw'"
}
$JdkMajor = [int]$Matches[1]

if ($JdkMajor -lt 17) {
    throw "JDK 17+ is required for jlink packaging (found JDK $JdkMajor from '$VersionRaw')."
}

$CompressFlag = if ($JdkMajor -ge 21) { '--compress=zip-6' } else { '--compress=2' }

Write-Host "==> jlink binary : $JlinkBin"
Write-Host "==> JDK version  : $VersionRaw (major $JdkMajor)"
Write-Host "==> Compression  : $CompressFlag"
Write-Host "==> Output dir   : $OutputDir"
Write-Host "==> Modules      : $Modules"

$JlinkArgs = @(
    '--add-modules', $Modules,
    '--strip-debug',
    '--no-man-pages',
    '--no-header-files',
    $CompressFlag,
    '--output', $OutputDir
)

if ($DryRun) {
    Write-Host "==> [dry-run] Command:"
    Write-Host ("    `"{0}`" {1}" -f $JlinkBin, ($JlinkArgs -join ' '))
    exit 0
}

$ParentDir = Split-Path -Parent $OutputDir
if (-not [string]::IsNullOrWhiteSpace($ParentDir) -and -not (Test-Path -LiteralPath $ParentDir)) {
    New-Item -ItemType Directory -Path $ParentDir -Force | Out-Null
}

if (Test-Path -LiteralPath $OutputDir) {
    Write-Host "==> Removing existing runtime image at $OutputDir"
    Remove-Item -LiteralPath $OutputDir -Recurse -Force
}

& $JlinkBin @JlinkArgs
if ($LASTEXITCODE -ne 0) {
    throw "jlink failed with exit code $LASTEXITCODE"
}

$JavaExe = Join-Path $OutputDir 'bin\java.exe'
if (-not (Test-Path -LiteralPath $JavaExe -PathType Leaf)) {
    throw "jlink completed but $JavaExe was not produced."
}

Write-Host '==> Verifying bundled runtime:'
if ($JdkMajor -ge 25) {
    & $JavaExe -XX:+UseZGC -XX:+UseCompactObjectHeaders -XX:ZUncommitDelay=30 -version 2>&1 | ForEach-Object { Write-Host "    $_" }
    if ($LASTEXITCODE -ne 0) {
        throw "Bundled JDK $JdkMajor failed ZGC + CompactObjectHeaders verification."
    }
} else {
    & $JavaExe -version 2>&1 | ForEach-Object { Write-Host "    $_" }
}

$TotalBytes = (Get-ChildItem -LiteralPath $OutputDir -Recurse -File | Measure-Object -Property Length -Sum).Sum
$SizeMB = [Math]::Round($TotalBytes / 1MB, 2)
Write-Host "==> Final JRE image size: $SizeMB MB ($TotalBytes bytes)"

if ($CopyCliJar -or -not [string]::IsNullOrWhiteSpace($CliJar)) {
    $SourceJar = $CliJar
    if ([string]::IsNullOrWhiteSpace($SourceJar)) {
        $TargetDir = Join-Path $RepoRoot 'ai4j-cli\target'
        if (Test-Path -LiteralPath $TargetDir -PathType Container) {
            $JarFile = Get-ChildItem -LiteralPath $TargetDir -Filter 'ai4j-cli-*-jar-with-dependencies.jar' -File |
                Sort-Object LastWriteTime -Descending |
                Select-Object -First 1
            if ($null -ne $JarFile) {
                $SourceJar = $JarFile.FullName
            }
        }
    }

    if ([string]::IsNullOrWhiteSpace($SourceJar) -or -not (Test-Path -LiteralPath $SourceJar -PathType Leaf)) {
        throw 'Could not locate shaded ai4j-cli JAR. Build it first with: mvn -pl ai4j-cli -am -DskipTests package'
    }

    $DestJar = Join-Path $ParentDir 'ai4j-cli.jar'
    Copy-Item -LiteralPath $SourceJar -Destination $DestJar -Force
    $JarMB = [Math]::Round((Get-Item -LiteralPath $DestJar).Length / 1MB, 2)
    Write-Host "==> Copied CLI JAR -> $DestJar ($JarMB MB)"
}

Write-Host '==> Done.'

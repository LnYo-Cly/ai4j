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

.PARAMETER BuildAotCache
    On JDK 25+, perform a short local training run against runtime\ai4j-cli.jar using JEP 514
    (-XX:AOTCacheOutput) to generate runtime\ai4j-cli.aot for ~2x faster desktop cold startup.

.PARAMETER DryRun
    Validate jlink and print the resolved command without writing files.
#>
[CmdletBinding()]
param(
    [string]$OutputDir,
    [string]$JdkHome,
    [string]$CliJar,
    [switch]$CopyCliJar,
    [switch]$BuildAotCache,
    [switch]$ReuseJre,
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $ScriptDir

if ([string]::IsNullOrWhiteSpace($OutputDir)) {
    $OutputDir = Join-Path $RepoRoot 'ai4j-desktop\src-tauri\runtime\jre'
}

$Modules = 'java.base,java.logging,java.naming,java.net.http,java.sql,java.xml,java.management,java.instrument,java.desktop,jdk.crypto.ec,jdk.httpserver,jdk.unsupported,jdk.zipfs'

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

$JavaExe = Join-Path $OutputDir 'bin\java.exe'
$ReusedOk = $false
if ($ReuseJre -and (Test-Path -LiteralPath $JavaExe -PathType Leaf)) {
    try {
        & $JavaExe -version 2>&1 | Out-Null
        if ($LASTEXITCODE -eq 0) {
            Write-Host "==> Reusing cached slim JRE at $OutputDir (skipping jlink)"
            $ReusedOk = $true
        }
    } catch {
    }
}

if (-not $ReusedOk) {
    if (Test-Path -LiteralPath $OutputDir) {
        Write-Host "==> Removing existing runtime image at $OutputDir"
        Remove-Item -LiteralPath $OutputDir -Recurse -Force
    }

    & $JlinkBin @JlinkArgs
    if ($LASTEXITCODE -ne 0) {
        throw "jlink failed with exit code $LASTEXITCODE"
    }
}

if (-not (Test-Path -LiteralPath $JavaExe -PathType Leaf)) {
    throw "jlink completed but $JavaExe was not produced."
}

Write-Host '==> Verifying bundled runtime:'
if ($JdkMajor -ge 25) {
    & $JavaExe -XX:+UseCompactObjectHeaders -XX:G1PeriodicGCInterval=60000 --enable-native-access=ALL-UNNAMED -version 2>&1 | ForEach-Object { Write-Host "    $_" }
    if ($LASTEXITCODE -ne 0) {
        throw "Bundled JDK $JdkMajor failed CompactObjectHeaders verification."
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

function Align-FileMtimeEvenSecondUtc {
    param(
        [Parameter(Mandatory = $true)]
        [string]$FilePath,
        [switch]$Required
    )

    if (-not (Test-Path -LiteralPath $FilePath -PathType Leaf)) {
        if ($Required) {
            throw "Required file missing for even-second UTC mtime alignment: $FilePath"
        }
        return
    }

    $item = Get-Item -LiteralPath $FilePath
    if ($item.IsReadOnly) {
        if ($Required) {
            throw "Required file is read-only and cannot be mtime-aligned: $FilePath"
        }
        return
    }

    # NSIS/ZIP/DOS store timestamps at 2-second UTC granularity (FILETIME % 20,000,000 == 0).
    # Snap mtime to an exact even UTC second (.0000000Z) before AOT creation so HotSpot's
    # exact FILETIME validation succeeds after packaging and installation.
    $ft = $item.LastWriteTimeUtc.ToFileTimeUtc()
    $evenFt = $ft - ($ft % 20000000L)
    $item.LastWriteTimeUtc = [DateTime]::FromFileTimeUtc($evenFt)

    $verifiedFt = (Get-Item -LiteralPath $FilePath).LastWriteTimeUtc.ToFileTimeUtc()
    if (($verifiedFt % 20000000L) -ne 0L) {
        throw "Even-second UTC mtime alignment failed for $FilePath (FILETIME=$verifiedFt)."
    }
}

if ($BuildAotCache) {
    $ResolvedOutputDir = (Resolve-Path -LiteralPath $OutputDir).Path
    $RuntimeDir = Split-Path -Parent $ResolvedOutputDir
    $ResolvedJavaExe = Join-Path $ResolvedOutputDir 'bin\java.exe'
    $RuntimeJar = Join-Path $RuntimeDir 'ai4j-cli.jar'
    $AotCacheFile = Join-Path $RuntimeDir 'ai4j-cli.aot'
    if ($JdkMajor -lt 25) {
        Write-Host "==> Skipping AOT cache generation (requires JDK 25+, found JDK $JdkMajor)."
    } elseif (-not (Test-Path -LiteralPath $RuntimeJar -PathType Leaf)) {
        Write-Host "==> Skipping AOT cache generation ($RuntimeJar not found)."
    } else {
        Align-FileMtimeEvenSecondUtc -FilePath $RuntimeJar -Required
        Get-ChildItem -LiteralPath $RuntimeDir -Filter '*.jar' -File -ErrorAction SilentlyContinue |
            Where-Object { $_.FullName -ne $RuntimeJar } |
            ForEach-Object { Align-FileMtimeEvenSecondUtc -FilePath $_.FullName }
        $ModulesFile = Join-Path $ResolvedOutputDir 'lib\modules'
        Align-FileMtimeEvenSecondUtc -FilePath $ModulesFile
        $AlignedIso = (Get-Item -LiteralPath $RuntimeJar).LastWriteTimeUtc.ToString('yyyy-MM-ddTHH:mm:ss.fffffffZ')
        Write-Host "==> Aligned mtime to even UTC second: $RuntimeJar ($AlignedIso)"

        Write-Host "==> Generating JDK $JdkMajor Leyden AOT startup cache -> $AotCacheFile"
        if (Test-Path -LiteralPath $AotCacheFile) {
            Remove-Item -LiteralPath $AotCacheFile -Force
        }
        $WarmupWs = Join-Path ([System.IO.Path]::GetTempPath()) ("ai4j-aot-warmup-" + [Guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory -Path $WarmupWs -Force | Out-Null
        try {
            # Keep an explicit directory prefix on -jar ($RuntimeJar) so HotSpot JDK 25 computes
            # a non-empty dumptime Longest Common Prefix and relocates cleanly to any install path.
            Push-Location -LiteralPath $RuntimeDir
            try {
                & $ResolvedJavaExe `
                    '-Dfile.encoding=UTF-8' `
                    '-XX:+UseCompactObjectHeaders' `
                    '-XX:G1PeriodicGCInterval=60000' `
                    '--enable-native-access=ALL-UNNAMED' `
                    "-XX:AOTCacheOutput=$AotCacheFile" `
                    '-jar' $RuntimeJar `
                    'serve' '--host' '127.0.0.1' '--port' '0' '--no-auth' '--no-daemon-file' '--no-session' '--workspace' $WarmupWs '--warmup-exit' | Out-Null
                if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $AotCacheFile -PathType Leaf)) {
                    throw "AOT cache generation failed (exit code $LASTEXITCODE)."
                }
            } finally {
                Pop-Location
            }
            $AotSizeMB = [Math]::Round((Get-Item -LiteralPath $AotCacheFile).Length / 1MB, 2)
            Write-Host "==> Generated AOT cache: $AotCacheFile ($AotSizeMB MB)"

            # Verify from an external working directory that AOT cache maps with zero [error][aot] lines.
            Write-Host "==> Smoke-checking AOT cache load -> $AotCacheFile"
            Push-Location -LiteralPath $WarmupWs
            $PrevEap = $ErrorActionPreference
            try {
                $ErrorActionPreference = 'Continue'
                $SmokeOutput = & $ResolvedJavaExe `
                    '-Dfile.encoding=UTF-8' `
                    '-XX:+UseCompactObjectHeaders' `
                    '-XX:G1PeriodicGCInterval=60000' `
                    '--enable-native-access=ALL-UNNAMED' `
                    "-XX:AOTCache=$AotCacheFile" `
                    '-Xlog:aot=error' `
                    '-jar' $RuntimeJar `
                    '--help' 2>&1
                $SmokeExit = $LASTEXITCODE
            } finally {
                $ErrorActionPreference = $PrevEap
                Pop-Location
            }
            $SmokeLines = @($SmokeOutput | ForEach-Object { $_.ToString() })
            if ($SmokeExit -ne 0) {
                throw "AOT cache smoke check failed (exit code $SmokeExit):`n$($SmokeLines -join "`n")"
            }
            $AotErrorLines = @($SmokeLines | Where-Object { $_ -match '\[error\s*\]\[aot' })
            if ($AotErrorLines.Count -gt 0) {
                throw "AOT cache smoke check reported [error][aot]:`n$($AotErrorLines -join "`n")"
            }
            Write-Host '==> AOT cache smoke check PASSED (0 [error][aot] lines).'
        } finally {
            Remove-Item -LiteralPath $WarmupWs -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
}

Write-Host '==> Done.'

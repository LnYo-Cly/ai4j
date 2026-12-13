#Requires -Version 5.1
<#
.SYNOPSIS
  Production PostgreSQL + HarnessBlobStore backup script (T28).
  Strictly environment-variable driven — zero hardcoded secrets or passwords.

.DESCRIPTION
  Required environment variables:
    PGHOST, PGUSER, PGDATABASE (plus PGPASSWORD or ~/.pgpass, optional PGPORT=5432)
    AI4J_HARNESS_BLOB_DIR   LocalHarnessBlobStore root directory
    AI4J_BACKUP_DIR         Output directory for the versioned backup bundle
#>
[CmdletBinding()]
param(
    [string]$PgHost = $env:PGHOST,
    [string]$PgPort = $(if ($env:PGPORT) { $env:PGPORT } else { "5432" }),
    [string]$PgUser = $env:PGUSER,
    [string]$PgDatabase = $env:PGDATABASE,
    [string]$PgSchema = $(if ($env:AI4J_PG_SCHEMA) { $env:AI4J_PG_SCHEMA } else { "public" }),
    [string]$BlobDir = $env:AI4J_HARNESS_BLOB_DIR,
    [string]$BackupRoot = $env:AI4J_BACKUP_DIR,
    [string]$TenantId = $(if ($env:AI4J_TENANT_ID) { $env:AI4J_TENANT_ID } else { "all" })
)

$ErrorActionPreference = "Stop"

foreach ($pair in @(
    @{ Name = "PGHOST"; Value = $PgHost },
    @{ Name = "PGUSER"; Value = $PgUser },
    @{ Name = "PGDATABASE"; Value = $PgDatabase },
    @{ Name = "AI4J_HARNESS_BLOB_DIR"; Value = $BlobDir },
    @{ Name = "AI4J_BACKUP_DIR"; Value = $BackupRoot }
)) {
    if ([string]::IsNullOrWhiteSpace($pair.Value)) {
        throw "Required parameter / env var missing: $($pair.Name)"
    }
}

if (-not (Get-Command pg_dump -ErrorAction SilentlyContinue)) {
    throw "pg_dump not found in PATH"
}
if (-not (Test-Path -LiteralPath $BlobDir -PathType Container)) {
    throw "Blob directory does not exist: $BlobDir"
}

$stamp = (Get-Date).ToUniversalTime().ToString("yyyyMMddTHHmmssZ")
$backupId = "pgbkp_$stamp"
$bundleDir = Join-Path $BackupRoot $backupId
New-Item -ItemType Directory -Path $bundleDir -Force | Out-Null
$bundleDir = (Resolve-Path -LiteralPath $bundleDir).Path

$pgDumpFile = Join-Path $bundleDir "harness-ledger.pgdump"
$blobArchiveFile = Join-Path $bundleDir "harness-blobs.zip"
$blobChecksumsFile = Join-Path $bundleDir "blobs.sha256"
$manifestFile = Join-Path $bundleDir "backup-manifest.json"

Write-Host "[backup] Dumping PostgreSQL '$PgDatabase' (schema=$PgSchema) -> $pgDumpFile"
& pg_dump `
    --format=custom `
    --no-owner `
    --no-privileges `
    "--schema=$PgSchema" `
    "--host=$PgHost" `
    "--port=$PgPort" `
    "--username=$PgUser" `
    "--file=$pgDumpFile" `
    $PgDatabase
if ($LASTEXITCODE -ne 0) {
    throw "pg_dump failed with exit code $LASTEXITCODE"
}

Write-Host "[backup] Checksumming & archiving HarnessBlobStore from '$BlobDir'"
$resolvedBlobDir = (Resolve-Path -LiteralPath $BlobDir).Path
$blobFiles = Get-ChildItem -LiteralPath $resolvedBlobDir -Recurse -File |
    Where-Object { -not $_.Name.StartsWith(".tmp-") } |
    Sort-Object FullName

$checksumLines = New-Object System.Collections.Generic.List[string]
foreach ($file in $blobFiles) {
    $hash = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    $rel = $file.FullName.Substring($resolvedBlobDir.Length).TrimStart('\', '/').Replace('\', '/')
    $checksumLines.Add("$hash  $rel")
}
[System.IO.File]::WriteAllLines($blobChecksumsFile, $checksumLines, [System.Text.UTF8Encoding]::new($false))

if (Test-Path -LiteralPath $blobArchiveFile) { Remove-Item -LiteralPath $blobArchiveFile -Force }
if ($blobFiles.Count -eq 0) {
    # Empty blob dir: create an empty zip archive explicitly
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::Open($blobArchiveFile, [System.IO.Compression.ZipArchiveMode]::Create)
    $zip.Dispose()
} else {
    Compress-Archive -Path (Join-Path $resolvedBlobDir "*") -DestinationPath $blobArchiveFile -Force -ErrorAction Stop
}

$prevEpoch = 0
if (Get-Command psql -ErrorAction SilentlyContinue) {
    $rawEpoch = & psql --tuples-only --no-align "--host=$PgHost" "--port=$PgPort" "--username=$PgUser" "--dbname=$PgDatabase" `
        -c "SELECT COALESCE(MAX(writer_epoch), 0) FROM $PgSchema.ai4j_harness_heads;" 2>$null
    if ($LASTEXITCODE -eq 0 -and -not [string]::IsNullOrWhiteSpace($rawEpoch)) {
        [long]::TryParse($rawEpoch.Trim(), [ref]$prevEpoch) | Out-Null
    }
}

$manifest = [ordered]@{
    schemaVersion          = "ai4j-harness-backup/v1"
    backupId               = $backupId
    createdAtUtc           = $stamp
    sourceDialect          = "POSTGRESQL"
    pgSchema               = $PgSchema
    tenantFilter           = $TenantId
    previousAuthorityEpoch = $prevEpoch
    pgDumpFile             = "harness-ledger.pgdump"
    pgDumpSha256           = (Get-FileHash -LiteralPath $pgDumpFile -Algorithm SHA256).Hash.ToLowerInvariant()
    blobArchiveFile        = "harness-blobs.zip"
    blobArchiveSha256      = (Get-FileHash -LiteralPath $blobArchiveFile -Algorithm SHA256).Hash.ToLowerInvariant()
    blobChecksumsFile      = "blobs.sha256"
    blobChecksumsSha256    = (Get-FileHash -LiteralPath $blobChecksumsFile -Algorithm SHA256).Hash.ToLowerInvariant()
    blobCount              = $checksumLines.Count
}
$manifestJson = $manifest | ConvertTo-Json -Depth 4
[System.IO.File]::WriteAllText($manifestFile, $manifestJson, [System.Text.UTF8Encoding]::new($false))

Write-Host "[backup] Completed $backupId (blobs=$($checksumLines.Count), prevEpoch=$prevEpoch) at $bundleDir"

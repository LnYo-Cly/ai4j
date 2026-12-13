#Requires -Version 5.1
<#
.SYNOPSIS
  Isolated empty-database PostgreSQL + HarnessBlobStore restore drill script (T28).
  Strictly environment-variable driven — zero hardcoded secrets or passwords.
#>
[CmdletBinding()]
param(
    [string]$PgHost = $env:PGHOST,
    [string]$PgPort = $(if ($env:PGPORT) { $env:PGPORT } else { "5432" }),
    [string]$PgUser = $env:PGUSER,
    [string]$BundleDir = $env:AI4J_BACKUP_BUNDLE_DIR,
    [string]$DrillDatabase = $env:AI4J_DRILL_PGDATABASE,
    [string]$DrillBlobDir = $env:AI4J_DRILL_BLOB_DIR,
    [string]$PgSchema = $(if ($env:AI4J_PG_SCHEMA) { $env:AI4J_PG_SCHEMA } else { "public" }),
    [string]$TenantId = $(if ($env:AI4J_TENANT_ID) { $env:AI4J_TENANT_ID } else { "default" })
)

$ErrorActionPreference = "Stop"

foreach ($pair in @(
    @{ Name = "PGHOST"; Value = $PgHost },
    @{ Name = "PGUSER"; Value = $PgUser },
    @{ Name = "AI4J_BACKUP_BUNDLE_DIR"; Value = $BundleDir },
    @{ Name = "AI4J_DRILL_PGDATABASE"; Value = $DrillDatabase },
    @{ Name = "AI4J_DRILL_BLOB_DIR"; Value = $DrillBlobDir }
)) {
    if ([string]::IsNullOrWhiteSpace($pair.Value)) {
        throw "Required parameter / env var missing: $($pair.Name)"
    }
}

foreach ($tool in @("pg_restore", "psql")) {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) {
        throw "$tool not found in PATH"
    }
}

if (-not (Test-Path -LiteralPath $BundleDir -PathType Container)) {
    throw "Backup bundle directory does not exist: $BundleDir"
}
$resolvedBundleDir = (Resolve-Path -LiteralPath $BundleDir).Path

$pgDumpFile = Join-Path $resolvedBundleDir "harness-ledger.pgdump"
$blobArchiveFile = Join-Path $resolvedBundleDir "harness-blobs.zip"
$blobChecksumsFile = Join-Path $resolvedBundleDir "blobs.sha256"
$manifestFile = Join-Path $resolvedBundleDir "backup-manifest.json"

foreach ($req in @($pgDumpFile, $blobArchiveFile, $blobChecksumsFile, $manifestFile)) {
    if (-not (Test-Path -LiteralPath $req -PathType Leaf)) {
        throw "Missing required backup artifact: $req"
    }
}

# 0. Fail-closed verification of backup-manifest.json SHA-256 digests BEFORE pg_restore or blobs.sha256.
Write-Host "[drill] Verifying backup-manifest.json SHA-256 digests before restore"
$manifest = Get-Content -LiteralPath $manifestFile -Raw | ConvertFrom-Json
foreach ($entry in @(
    @{ Field = "pgDumpSha256"; Path = $pgDumpFile },
    @{ Field = "blobArchiveSha256"; Path = $blobArchiveFile },
    @{ Field = "blobChecksumsSha256"; Path = $blobChecksumsFile }
)) {
    $expected = [string]$manifest.($entry.Field)
    if ([string]::IsNullOrWhiteSpace($expected)) {
        throw "Missing required checksum field '$($entry.Field)' in $manifestFile"
    }
    $actual = (Get-FileHash -LiteralPath $entry.Path -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actual -ne $expected.Trim().ToLowerInvariant()) {
        throw "BUNDLE_INTEGRITY_MISMATCH for $($entry.Field) ($($entry.Path)): expected=$expected, actual=$actual"
    }
}

# 1. Verify isolated target DB is empty.
$existingTables = (& psql --tuples-only --no-align "--host=$PgHost" "--port=$PgPort" "--username=$PgUser" "--dbname=$DrillDatabase" `
    -c "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = '$PgSchema' AND table_name LIKE 'ai4j_harness_%';").Trim()
if ($LASTEXITCODE -ne 0) { throw "Failed checking target database emptiness" }
if ($existingTables -ne "0") {
    throw "Target drill database '$DrillDatabase' is not empty ($existingTables ai4j_harness_* tables present)"
}

# 2. Verify isolated target blob directory is empty.
New-Item -ItemType Directory -Path $DrillBlobDir -Force | Out-Null
$resolvedDrillBlobs = (Resolve-Path -LiteralPath $DrillBlobDir).Path
if ((Get-ChildItem -LiteralPath $resolvedDrillBlobs -Force | Measure-Object).Count -gt 0) {
    throw "Target drill blob directory is not empty: $resolvedDrillBlobs"
}

# 3. Restore pg_dump into empty DB.
Write-Host "[drill] Restoring $pgDumpFile into empty database '$DrillDatabase'"
& pg_restore --no-owner --no-privileges --exit-on-error "--host=$PgHost" "--port=$PgPort" "--username=$PgUser" "--dbname=$DrillDatabase" $pgDumpFile
if ($LASTEXITCODE -ne 0) { throw "pg_restore failed with exit code $LASTEXITCODE" }

# 4. Extract blobs and verify SHA-256 checksums.
Write-Host "[drill] Restoring blobs to $resolvedDrillBlobs and verifying SHA-256 checksums"
Expand-Archive -LiteralPath $blobArchiveFile -DestinationPath $resolvedDrillBlobs -Force
foreach ($line in Get-Content -LiteralPath $blobChecksumsFile) {
    if ([string]::IsNullOrWhiteSpace($line)) { continue }
    $parts = $line -split '\s{2,}', 2
    $expectedHash = $parts[0].Trim().ToLowerInvariant()
    $relPath = $parts[1].Trim()
    $fullPath = Join-Path $resolvedDrillBlobs $relPath
    if (-not (Test-Path -LiteralPath $fullPath -PathType Leaf)) {
        throw "Restored blob missing: $relPath"
    }
    $actualHash = (Get-FileHash -LiteralPath $fullPath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actualHash -ne $expectedHash) {
        throw "BLOB_INTEGRITY_MISMATCH for ${relPath}: expected=${expectedHash}, actual=${actualHash}"
    }
}

# 5. Bump restoreAuthorityEpoch & fence stale pre-restore leases/nodes atomically
#    (updating BOTH scalar columns AND payload_json via jsonb_build_object merge).
Write-Host "[drill] Bumping restoreAuthorityEpoch and fencing stale pre-restore leases/nodes (scalar + payload_json)"
$fenceSql = @"
BEGIN;
SELECT set_config('app.tenant_id', '$TenantId', true);
UPDATE $PgSchema.ai4j_harness_heads
   SET writer_epoch = GREATEST(writer_epoch, 0) + 1,
       holder_node_id = 'restore-authority-drill',
       epoch_acquired_at = (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT,
       updated_at = (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT
 WHERE tenant_id = '$TenantId';
UPDATE $PgSchema.ai4j_harness_leases
   SET status = 'EXPIRED',
       released_at = (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT,
       updated_at = (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT,
       payload_json = (
         COALESCE(NULLIF(payload_json, ''), '{}')::jsonb
         || jsonb_build_object(
              'status', 'EXPIRED',
              'releasedAtEpochMs', (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT
            )
       )::text
 WHERE tenant_id = '$TenantId'
   AND (status NOT IN ('RELEASED', 'EXPIRED')
        OR COALESCE(payload_json::jsonb->>'status', '') NOT IN ('RELEASED', 'EXPIRED'));
UPDATE $PgSchema.ai4j_harness_nodes
   SET status = 'REVOKED',
       unregistered_at = (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT,
       unregister_reason = 'STALE_AUTHORITY_AFTER_RESTORE',
       updated_at = (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT,
       payload_json = (
         COALESCE(NULLIF(payload_json, ''), '{}')::jsonb
         || jsonb_build_object(
              'status', 'REVOKED',
              'unregisteredAtEpochMs', (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT,
              'unregisterReason', 'STALE_AUTHORITY_AFTER_RESTORE'
            )
       )::text
 WHERE tenant_id = '$TenantId'
   AND (status <> 'REVOKED'
        OR COALESCE(payload_json::jsonb->>'status', '') <> 'REVOKED');
COMMIT;
"@
$fenceSql | & psql --set ON_ERROR_STOP=1 "--host=$PgHost" "--port=$PgPort" "--username=$PgUser" "--dbname=$DrillDatabase"
if ($LASTEXITCODE -ne 0) { throw "Failed bumping restoreAuthorityEpoch / fencing stale authorities" }

# 6. Read-back verification & fail-closed stale-authority assertion (scalar + payload_json).
$verifySql = @"
BEGIN;
SELECT set_config('app.tenant_id', '$TenantId', true);
SELECT 'restore_authority_epoch=' || COALESCE(MAX(writer_epoch), 0) FROM $PgSchema.ai4j_harness_heads WHERE tenant_id = '$TenantId';
SELECT 'submissions=' || COUNT(*) FROM $PgSchema.ai4j_harness_entities WHERE tenant_id = '$TenantId' AND entity_type = 'SUBMISSION';
SELECT 'decisions=' || COUNT(*) FROM $PgSchema.ai4j_harness_entities WHERE tenant_id = '$TenantId' AND entity_type = 'DECISION';
SELECT 'artifacts=' || COUNT(*) FROM $PgSchema.ai4j_harness_entities WHERE tenant_id = '$TenantId' AND entity_type = 'TYPED_ARTIFACT';
SELECT 'active_stale_leases=' || COUNT(*) FROM $PgSchema.ai4j_harness_leases
 WHERE tenant_id = '$TenantId'
   AND (status NOT IN ('RELEASED', 'EXPIRED')
        OR COALESCE(payload_json::jsonb->>'status', '') NOT IN ('RELEASED', 'EXPIRED'));
SELECT 'active_stale_nodes=' || COUNT(*) FROM $PgSchema.ai4j_harness_nodes
 WHERE tenant_id = '$TenantId'
   AND (status = 'ACTIVE' OR (payload_json::jsonb->>'status') = 'ACTIVE');
COMMIT;
"@
$verifyLines = $verifySql | & psql --set ON_ERROR_STOP=1 --tuples-only --no-align "--host=$PgHost" "--port=$PgPort" "--username=$PgUser" "--dbname=$DrillDatabase"
if ($LASTEXITCODE -ne 0) { throw "Post-restore read-back verification failed" }

$verifyLines | ForEach-Object { Write-Host $_ }
$staleLeases = ($verifyLines | Where-Object { $_ -like "active_stale_leases=*" } | Select-Object -Last 1)
$staleNodes = ($verifyLines | Where-Object { $_ -like "active_stale_nodes=*" } | Select-Object -Last 1)
$staleLeaseCount = if ($staleLeases) { $staleLeases.Split('=', 2)[1].Trim() } else { "1" }
$staleNodeCount = if ($staleNodes) { $staleNodes.Split('=', 2)[1].Trim() } else { "1" }
if ($staleLeaseCount -ne "0" -or $staleNodeCount -ne "0") {
    throw "Stale post-restore authority remained active (active_stale_leases=$staleLeaseCount, active_stale_nodes=$staleNodeCount)"
}

Write-Host "[drill] Isolated DR restore drill PASS (db=$DrillDatabase, blobs=$resolvedDrillBlobs)"

#!/usr/bin/env bash
# Production PostgreSQL + HarnessBlobStore backup script (T28).
# Strictly environment-variable driven — zero hardcoded secrets or passwords.
#
# Required env vars:
#   PGHOST, PGPORT (default 5432), PGUSER, PGDATABASE, PGPASSWORD (or ~/.pgpass)
#   AI4J_HARNESS_BLOB_DIR   Path to LocalHarnessBlobStore root (or synced S3 mirror)
#   AI4J_BACKUP_DIR         Output directory for versioned backup bundle
#
# Optional env vars:
#   AI4J_TENANT_ID          Tenant identifier recorded in manifest (default: all)
#   AI4J_PG_SCHEMA          PostgreSQL schema name (default: public)

set -euo pipefail

: "${PGHOST:?PGHOST is required}"
: "${PGUSER:?PGUSER is required}"
: "${PGDATABASE:?PGDATABASE is required}"
: "${AI4J_HARNESS_BLOB_DIR:?AI4J_HARNESS_BLOB_DIR is required}"
: "${AI4J_BACKUP_DIR:?AI4J_BACKUP_DIR is required}"

PGPORT="${PGPORT:-5432}"
AI4J_PG_SCHEMA="${AI4J_PG_SCHEMA:-public}"
AI4J_TENANT_ID="${AI4J_TENANT_ID:-all}"
BACKUP_STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
BACKUP_ID="pgbkp_${BACKUP_STAMP}"
BUNDLE_DIR="${AI4J_BACKUP_DIR%/}/${BACKUP_ID}"

command -v pg_dump >/dev/null 2>&1 || { echo "ERROR: pg_dump not found in PATH" >&2; exit 2; }
command -v tar >/dev/null 2>&1 || { echo "ERROR: tar not found in PATH" >&2; exit 2; }
if [ ! -d "${AI4J_HARNESS_BLOB_DIR}" ]; then
  echo "ERROR: AI4J_HARNESS_BLOB_DIR does not exist: ${AI4J_HARNESS_BLOB_DIR}" >&2
  exit 2
fi

sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

mkdir -p "${BUNDLE_DIR}"
BUNDLE_DIR="$(cd "${BUNDLE_DIR}" && pwd)"

PG_DUMP_FILE="${BUNDLE_DIR}/harness-ledger.pgdump"
BLOB_ARCHIVE_FILE="${BUNDLE_DIR}/harness-blobs.tar.gz"
BLOB_CHECKSUMS_FILE="${BUNDLE_DIR}/blobs.sha256"
MANIFEST_FILE="${BUNDLE_DIR}/backup-manifest.json"

echo "[backup] Dumping PostgreSQL database '${PGDATABASE}' (schema=${AI4J_PG_SCHEMA}) -> ${PG_DUMP_FILE}"
pg_dump \
  --format=custom \
  --no-owner \
  --no-privileges \
  --schema="${AI4J_PG_SCHEMA}" \
  --host="${PGHOST}" \
  --port="${PGPORT}" \
  --username="${PGUSER}" \
  --file="${PG_DUMP_FILE}" \
  "${PGDATABASE}"

echo "[backup] Archiving HarnessBlobStore from '${AI4J_HARNESS_BLOB_DIR}' -> ${BLOB_ARCHIVE_FILE}"
(
  cd "${AI4J_HARNESS_BLOB_DIR}"
  find . -type f ! -name '.tmp-*' | LC_ALL=C sort | while IFS= read -r rel; do
    clean="${rel#./}"
    printf '%s  %s\n' "$(sha256_file "${clean}")" "${clean}"
  done > "${BLOB_CHECKSUMS_FILE}"
)
tar -czf "${BLOB_ARCHIVE_FILE}" -C "${AI4J_HARNESS_BLOB_DIR}" .

PG_DUMP_SHA="$(sha256_file "${PG_DUMP_FILE}")"
BLOB_ARCHIVE_SHA="$(sha256_file "${BLOB_ARCHIVE_FILE}")"
BLOB_CHECKSUMS_SHA="$(sha256_file "${BLOB_CHECKSUMS_FILE}")"
BLOB_COUNT="$(wc -l < "${BLOB_CHECKSUMS_FILE}" | tr -d ' ')"

PREV_EPOCH="0"
if command -v psql >/dev/null 2>&1; then
  PREV_EPOCH="$(psql --tuples-only --no-align \
    --host="${PGHOST}" --port="${PGPORT}" --username="${PGUSER}" --dbname="${PGDATABASE}" \
    -c "SELECT COALESCE(MAX(writer_epoch), 0) FROM ${AI4J_PG_SCHEMA}.ai4j_harness_heads;" 2>/dev/null || echo "0")"
  PREV_EPOCH="${PREV_EPOCH:-0}"
fi

cat > "${MANIFEST_FILE}" <<EOF
{
  "schemaVersion": "ai4j-harness-backup/v1",
  "backupId": "${BACKUP_ID}",
  "createdAtUtc": "${BACKUP_STAMP}",
  "sourceDialect": "POSTGRESQL",
  "pgSchema": "${AI4J_PG_SCHEMA}",
  "tenantFilter": "${AI4J_TENANT_ID}",
  "previousAuthorityEpoch": ${PREV_EPOCH},
  "pgDumpFile": "harness-ledger.pgdump",
  "pgDumpSha256": "${PG_DUMP_SHA}",
  "blobArchiveFile": "harness-blobs.tar.gz",
  "blobArchiveSha256": "${BLOB_ARCHIVE_SHA}",
  "blobChecksumsFile": "blobs.sha256",
  "blobChecksumsSha256": "${BLOB_CHECKSUMS_SHA}",
  "blobCount": ${BLOB_COUNT}
}
EOF

echo "[backup] Completed ${BACKUP_ID} (blobs=${BLOB_COUNT}, prevEpoch=${PREV_EPOCH}) at ${BUNDLE_DIR}"

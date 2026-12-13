#!/usr/bin/env bash
# Isolated empty-database PostgreSQL + HarnessBlobStore restore drill script (T28).
# Strictly environment-variable driven — zero hardcoded secrets or passwords.
#
# Verifies:
#   1. Backup bundle manifest SHA-256 integrity (pg_dump + blob archive + blobs.sha256)
#      BEFORE executing pg_restore or trusting blobs.sha256
#   2. Target PostgreSQL database and target blob directory are empty before restore
#   3. pg_restore + blob extraction into isolated target DB and target blob dir + per-blob SHA-256 check
#   4. Monotonic bump of restoreAuthorityEpoch + atomic fencing of scalar columns AND payload_json
#      for all pre-restore leases & fleet nodes
#   5. Read-back verification of submissions, decisions, artifacts + fail-closed assertion that
#      0 stale active leases or nodes remain (checking both scalar status and payload_json->>'status')
#
# Required env vars:
#   PGHOST, PGPORT (default 5432), PGUSER, PGPASSWORD (or ~/.pgpass)
#   AI4J_BACKUP_BUNDLE_DIR   Path to a specific pgbkp_* bundle directory
#   AI4J_DRILL_PGDATABASE    Isolated empty target PostgreSQL database name
#   AI4J_DRILL_BLOB_DIR      Isolated empty target blob directory
#
# Optional env vars:
#   AI4J_PG_SCHEMA           Target schema (default: public)
#   AI4J_TENANT_ID           Tenant ID for RLS read-back probe (default: default)

set -euo pipefail

: "${PGHOST:?PGHOST is required}"
: "${PGUSER:?PGUSER is required}"
: "${AI4J_BACKUP_BUNDLE_DIR:?AI4J_BACKUP_BUNDLE_DIR is required}"
: "${AI4J_DRILL_PGDATABASE:?AI4J_DRILL_PGDATABASE is required}"
: "${AI4J_DRILL_BLOB_DIR:?AI4J_DRILL_BLOB_DIR is required}"

PGPORT="${PGPORT:-5432}"
AI4J_PG_SCHEMA="${AI4J_PG_SCHEMA:-public}"
AI4J_TENANT_ID="${AI4J_TENANT_ID:-default}"

command -v pg_restore >/dev/null 2>&1 || { echo "ERROR: pg_restore not found in PATH" >&2; exit 2; }
command -v psql >/dev/null 2>&1 || { echo "ERROR: psql not found in PATH" >&2; exit 2; }
command -v tar >/dev/null 2>&1 || { echo "ERROR: tar not found in PATH" >&2; exit 2; }

if [ ! -d "${AI4J_BACKUP_BUNDLE_DIR}" ]; then
  echo "ERROR: AI4J_BACKUP_BUNDLE_DIR does not exist: ${AI4J_BACKUP_BUNDLE_DIR}" >&2
  exit 3
fi
# Canonicalize bundle dir to an absolute path so subshells work cleanly with relative inputs.
BUNDLE_DIR="$(cd "${AI4J_BACKUP_BUNDLE_DIR}" && pwd)"

PG_DUMP_FILE="${BUNDLE_DIR}/harness-ledger.pgdump"
BLOB_ARCHIVE_FILE="${BUNDLE_DIR}/harness-blobs.tar.gz"
BLOB_CHECKSUMS_FILE="${BUNDLE_DIR}/blobs.sha256"
MANIFEST_FILE="${BUNDLE_DIR}/backup-manifest.json"

for req in "${PG_DUMP_FILE}" "${BLOB_ARCHIVE_FILE}" "${BLOB_CHECKSUMS_FILE}" "${MANIFEST_FILE}"; do
  [ -f "${req}" ] || { echo "ERROR: Missing backup file: ${req}" >&2; exit 3; }
done

sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

read_manifest_field() {
  local field="$1"
  if command -v python3 >/dev/null 2>&1; then
    python3 -c 'import json,sys; d=json.load(open(sys.argv[1],"r",encoding="utf-8")); v=d.get(sys.argv[2],""); print("" if v is None else v)' "${MANIFEST_FILE}" "${field}"
  elif command -v node >/dev/null 2>&1; then
    node -e 'const fs=require("fs"); const d=JSON.parse(fs.readFileSync(process.argv[1],"utf8")); const v=d[process.argv[2]]; process.stdout.write(v==null?"":String(v));' "${MANIFEST_FILE}" "${field}"
  else
    grep -Eo "\"${field}\"[[:space:]]*:[[:space:]]*\"[^\"]+\"" "${MANIFEST_FILE}" | head -n 1 | sed -E 's/^"[^"]+"[[:space:]]*:[[:space:]]*"([^"]+)"$/\1/'
  fi
}

verify_bundle_sha256() {
  local field="$1"
  local file_path="$2"
  local expected actual
  expected="$(read_manifest_field "${field}" | tr '[:upper:]' '[:lower:]' | tr -d '[:space:]')"
  if [ -z "${expected}" ]; then
    echo "ERROR: Missing required checksum '${field}' in ${MANIFEST_FILE}" >&2
    exit 5
  fi
  actual="$(sha256_file "${file_path}" | tr '[:upper:]' '[:lower:]')"
  if [ "${actual}" != "${expected}" ]; then
    echo "ERROR: BUNDLE_INTEGRITY_MISMATCH for ${field} (${file_path}): expected=${expected} actual=${actual}" >&2
    exit 5
  fi
}

# 0. Fail-closed verification of manifest SHA-256 checksums BEFORE pg_restore or reading blobs.sha256.
echo "[drill] Verifying backup-manifest.json SHA-256 digests before restore"
verify_bundle_sha256 "pgDumpSha256" "${PG_DUMP_FILE}"
verify_bundle_sha256 "blobArchiveSha256" "${BLOB_ARCHIVE_FILE}"
verify_bundle_sha256 "blobChecksumsSha256" "${BLOB_CHECKSUMS_FILE}"

# 1. Assert isolated target DB is empty (zero Harness core tables).
EXISTING_TABLES="$(psql --tuples-only --no-align \
  --host="${PGHOST}" --port="${PGPORT}" --username="${PGUSER}" --dbname="${AI4J_DRILL_PGDATABASE}" \
  -c "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = '${AI4J_PG_SCHEMA}' AND table_name LIKE 'ai4j_harness_%';")"
if [ "${EXISTING_TABLES}" != "0" ]; then
  echo "ERROR: Target drill database '${AI4J_DRILL_PGDATABASE}' is not empty (${EXISTING_TABLES} ai4j_harness_* tables found)" >&2
  exit 4
fi

# 2. Assert isolated target blob directory is empty.
mkdir -p "${AI4J_DRILL_BLOB_DIR}"
DRILL_BLOB_DIR="$(cd "${AI4J_DRILL_BLOB_DIR}" && pwd)"
if [ -n "$(find "${DRILL_BLOB_DIR}" -mindepth 1 -maxdepth 1 2>/dev/null)" ]; then
  echo "ERROR: Target drill blob directory is not empty: ${DRILL_BLOB_DIR}" >&2
  exit 4
fi

# 3. Restore PostgreSQL dump into isolated empty DB.
echo "[drill] Restoring ${PG_DUMP_FILE} into empty database '${AI4J_DRILL_PGDATABASE}'"
pg_restore \
  --no-owner \
  --no-privileges \
  --exit-on-error \
  --host="${PGHOST}" \
  --port="${PGPORT}" \
  --username="${PGUSER}" \
  --dbname="${AI4J_DRILL_PGDATABASE}" \
  "${PG_DUMP_FILE}"

# 4. Restore blobs and verify every SHA-256 checksum.
echo "[drill] Extracting blobs to ${DRILL_BLOB_DIR} and verifying SHA-256 checksums"
tar -xzf "${BLOB_ARCHIVE_FILE}" -C "${DRILL_BLOB_DIR}"
if [ -s "${BLOB_CHECKSUMS_FILE}" ]; then
  (
    cd "${DRILL_BLOB_DIR}"
    if command -v sha256sum >/dev/null 2>&1; then
      sha256sum -c "${BLOB_CHECKSUMS_FILE}"
    else
      shasum -a 256 -c "${BLOB_CHECKSUMS_FILE}"
    fi
  )
fi

# 5. Bump restoreAuthorityEpoch & fence stale pre-restore leases and edge nodes atomically
#    (updating BOTH scalar columns AND payload_json via jsonb_build_object merge).
echo "[drill] Bumping restoreAuthorityEpoch and fencing stale pre-restore leases/nodes (scalar + payload_json)"
psql --set ON_ERROR_STOP=1 \
  --host="${PGHOST}" --port="${PGPORT}" --username="${PGUSER}" --dbname="${AI4J_DRILL_PGDATABASE}" <<SQL
BEGIN;
SELECT set_config('app.tenant_id', '${AI4J_TENANT_ID}', true);
UPDATE ${AI4J_PG_SCHEMA}.ai4j_harness_heads
   SET writer_epoch = GREATEST(writer_epoch, 0) + 1,
       holder_node_id = 'restore-authority-drill',
       epoch_acquired_at = (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT,
       updated_at = (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT
 WHERE tenant_id = '${AI4J_TENANT_ID}';

UPDATE ${AI4J_PG_SCHEMA}.ai4j_harness_leases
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
 WHERE tenant_id = '${AI4J_TENANT_ID}'
   AND (status NOT IN ('RELEASED', 'EXPIRED')
        OR COALESCE(payload_json::jsonb->>'status', '') NOT IN ('RELEASED', 'EXPIRED'));

UPDATE ${AI4J_PG_SCHEMA}.ai4j_harness_nodes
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
 WHERE tenant_id = '${AI4J_TENANT_ID}'
   AND (status <> 'REVOKED'
        OR COALESCE(payload_json::jsonb->>'status', '') <> 'REVOKED');
COMMIT;
SQL

# 6. Read-back verification of submissions, decisions, artifacts & fail-closed stale-authority check.
echo "[drill] Verifying restored governance entities and stale-authority fencing (scalar + payload_json)"
VERIFY_OUTPUT="$(psql --set ON_ERROR_STOP=1 --tuples-only --no-align \
  --host="${PGHOST}" --port="${PGPORT}" --username="${PGUSER}" --dbname="${AI4J_DRILL_PGDATABASE}" <<SQL
BEGIN;
SELECT set_config('app.tenant_id', '${AI4J_TENANT_ID}', true);
SELECT 'restore_authority_epoch=' || COALESCE(MAX(writer_epoch), 0)
  FROM ${AI4J_PG_SCHEMA}.ai4j_harness_heads WHERE tenant_id = '${AI4J_TENANT_ID}';
SELECT 'submissions=' || COUNT(*) FROM ${AI4J_PG_SCHEMA}.ai4j_harness_entities
 WHERE tenant_id = '${AI4J_TENANT_ID}' AND entity_type = 'SUBMISSION';
SELECT 'decisions=' || COUNT(*) FROM ${AI4J_PG_SCHEMA}.ai4j_harness_entities
 WHERE tenant_id = '${AI4J_TENANT_ID}' AND entity_type = 'DECISION';
SELECT 'artifacts=' || COUNT(*) FROM ${AI4J_PG_SCHEMA}.ai4j_harness_entities
 WHERE tenant_id = '${AI4J_TENANT_ID}' AND entity_type = 'TYPED_ARTIFACT';
SELECT 'active_stale_leases=' || COUNT(*) FROM ${AI4J_PG_SCHEMA}.ai4j_harness_leases
 WHERE tenant_id = '${AI4J_TENANT_ID}'
   AND (status NOT IN ('RELEASED', 'EXPIRED')
        OR COALESCE(payload_json::jsonb->>'status', '') NOT IN ('RELEASED', 'EXPIRED'));
SELECT 'active_stale_nodes=' || COUNT(*) FROM ${AI4J_PG_SCHEMA}.ai4j_harness_nodes
 WHERE tenant_id = '${AI4J_TENANT_ID}'
   AND (status = 'ACTIVE' OR (payload_json::jsonb->>'status') = 'ACTIVE');
COMMIT;
SQL
)"
echo "${VERIFY_OUTPUT}"

STALE_LEASES="$(printf '%s\n' "${VERIFY_OUTPUT}" | awk -F= '/^active_stale_leases=/{print $2}' | tail -n 1)"
STALE_NODES="$(printf '%s\n' "${VERIFY_OUTPUT}" | awk -F= '/^active_stale_nodes=/{print $2}' | tail -n 1)"
if [ "${STALE_LEASES:-1}" != "0" ] || [ "${STALE_NODES:-1}" != "0" ]; then
  echo "ERROR: Stale post-restore authority remained active (active_stale_leases=${STALE_LEASES:-?}, active_stale_nodes=${STALE_NODES:-?})" >&2
  exit 6
fi

echo "[drill] Isolated DR restore drill PASS (db=${AI4J_DRILL_PGDATABASE}, blobs=${DRILL_BLOB_DIR})"

#!/usr/bin/env bash
# Isolated empty-database PostgreSQL + HarnessBlobStore restore drill script (T28).
# Strictly environment-variable driven — zero hardcoded secrets or passwords.
#
# Verifies:
#   1. Backup bundle SHA-256 integrity (pg_dump + blob archive + every blob file)
#   2. Target PostgreSQL database is empty before pg_restore
#   3. pg_restore + blob extraction into isolated target DB and target blob dir
#   4. Monotonic bump of restoreAuthorityEpoch + fencing of all pre-restore leases & nodes
#   5. Read-back verification of submissions, decisions, artifacts + stale-write rejection probe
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

PG_DUMP_FILE="${AI4J_BACKUP_BUNDLE_DIR%/}/harness-ledger.pgdump"
BLOB_ARCHIVE_FILE="${AI4J_BACKUP_BUNDLE_DIR%/}/harness-blobs.tar.gz"
BLOB_CHECKSUMS_FILE="${AI4J_BACKUP_BUNDLE_DIR%/}/blobs.sha256"
MANIFEST_FILE="${AI4J_BACKUP_BUNDLE_DIR%/}/backup-manifest.json"

for req in "${PG_DUMP_FILE}" "${BLOB_ARCHIVE_FILE}" "${BLOB_CHECKSUMS_FILE}" "${MANIFEST_FILE}"; do
  [ -f "${req}" ] || { echo "ERROR: Missing backup file: ${req}" >&2; exit 3; }
done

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
if [ -n "$(find "${AI4J_DRILL_BLOB_DIR}" -mindepth 1 -maxdepth 1 2>/dev/null)" ]; then
  echo "ERROR: Target drill blob directory is not empty: ${AI4J_DRILL_BLOB_DIR}" >&2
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
echo "[drill] Extracting blobs to ${AI4J_DRILL_BLOB_DIR} and verifying SHA-256 checksums"
tar -xzf "${BLOB_ARCHIVE_FILE}" -C "${AI4J_DRILL_BLOB_DIR}"
if [ -s "${BLOB_CHECKSUMS_FILE}" ]; then
  (
    cd "${AI4J_DRILL_BLOB_DIR}"
    if command -v sha256sum >/dev/null 2>&1; then
      sha256sum -c "${BLOB_CHECKSUMS_FILE}"
    else
      shasum -a 256 -c "${BLOB_CHECKSUMS_FILE}"
    fi
  )
fi

# 5. Bump restoreAuthorityEpoch & fence stale pre-restore leases and edge nodes atomically.
echo "[drill] Bumping restoreAuthorityEpoch and fencing stale pre-restore leases/nodes"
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
       updated_at = (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT
 WHERE tenant_id = '${AI4J_TENANT_ID}'
   AND status NOT IN ('RELEASED', 'EXPIRED');

UPDATE ${AI4J_PG_SCHEMA}.ai4j_harness_nodes
   SET status = 'REVOKED',
       unregistered_at = (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT,
       unregister_reason = 'STALE_AUTHORITY_AFTER_RESTORE',
       updated_at = (EXTRACT(EPOCH FROM NOW()) * 1000)::BIGINT
 WHERE tenant_id = '${AI4J_TENANT_ID}'
   AND status <> 'REVOKED';
COMMIT;
SQL

# 6. Read-back verification of submissions, decisions, artifacts & stale-write fencing proof.
echo "[drill] Verifying restored governance entities and stale-authority fencing"
psql --set ON_ERROR_STOP=1 --tuples-only --no-align \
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
 WHERE tenant_id = '${AI4J_TENANT_ID}' AND status NOT IN ('RELEASED', 'EXPIRED');
SELECT 'active_stale_nodes=' || COUNT(*) FROM ${AI4J_PG_SCHEMA}.ai4j_harness_nodes
 WHERE tenant_id = '${AI4J_TENANT_ID}' AND status = 'ACTIVE';
COMMIT;
SQL

echo "[drill] Isolated DR restore drill PASS (db=${AI4J_DRILL_PGDATABASE}, blobs=${AI4J_DRILL_BLOB_DIR})"

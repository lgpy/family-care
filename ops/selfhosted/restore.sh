#!/usr/bin/env bash
#
# Family Care — true self-hosted Slice 1 — restore drill / disaster restore.
#
# Adapted from ops/backup/restore-test.sh. Decrypts one backup, verifies the
# manifest checksums, restores missing roles + schema + data (auth.users
# included) into a NEW BLANK TARGET DATABASE, preserves existing platform
# roles, recreates the bucket/login, aligns both PowerSync passwords with the
# target secrets, tests both logins, and runs mandatory post-restore checks.
# The pg_cron retention job is normally dumped by the pinned extension; it is
# still verified/recreated rather than assumed portable.
#
#   ops/selfhosted/restore.sh <backup.tar.gz.age> <age-identity-file> [--secrets-file <path>]
#
# SECRETS — NONE in argv. Process arguments are world-readable via ps and
# /proc/<pid>/cmdline on Linux. This script takes NO connection-string flag
# and NO password flag. The TARGET database credentials come from the
# RESTORE_PG* variables in the chmod-600 secrets file (loaded by lib.sh),
# which this script maps onto libpq's PGHOST/PGPORT/PGUSER/PGDATABASE/
# PGPASSWORD only for the duration of the restore. The source and target are
# never confused because they use different variable names. psql is invoked
# with no connection argument; libpq resolves the target from the environment.
# The age identity file path is a argv argument, but it is a PATH to a
# chmod-600 file, not a secret — the key itself is never read into argv.
#
# The age private key comes from the password manager (plus offline copy) and
# is never in this repository. Decrypted dumps live in a umask 077 temp dir
# removed by an EXIT trap.
#
# SAFETY: use a new blank DB in a fresh scratch/replacement cluster, never a
# database holding data you need. The guard refuses app/Auth tables, existing
# bucket/app roles, and a cron.database_name different from RESTORE_PGDATABASE.
# On the official image use RESTORE_PGUSER=supabase_admin (superuser); see
# README.md "Restore" for the blank-DB and pg_cron commands. Existing platform
# roles keep their target passwords/settings; missing roles are restored.
#
# After this script: run the row-count comparison (README.md "Restore"), then
# re-point PowerSync at the restored source and confirm a test sync returns
# rows. A backup that has never been restored is not a backup (D15).
set -euo pipefail

umask 077

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
. "$script_dir/lib.sh"

usage() {
  cat <<'EOF'
Usage: restore.sh <backup-file.tar.gz.age> <age-identity-file> [--secrets-file <path>]

Decrypts the backup, verifies manifest sha256 sums, restores missing roles,
schema and data (including auth.users) into a NEW BLANK TARGET DATABASE,
preserves existing platform roles, recreates bucket/login credentials, tests
both PowerSync logins, and runs sql/03-restore-post.sql assertions.

  <age-identity-file>  PATH to the chmod-600 age private key file (a path, not
                       the key itself — the key is never read into argv).
  --secrets-file       Path to the chmod-600 secrets file.
                       Default: $SELFHOSTED_SECRETS_FILE or <script_dir>/secrets.env

TARGET DATABASE CREDENTIALS: never on the command line. Set RESTORE_PGHOST/
RESTORE_PGPORT/RESTORE_PGUSER/RESTORE_PGDATABASE and RESTORE_PGPASSWORD (or
RESTORE_PGPASSFILE) in the secrets file — see secrets.env.example. The script
maps them onto libpq's PG* variables for the restore only. Use a new blank DB
whose name equals cron.database_name; official-image admin: supabase_admin.
EOF
}

[[ $# -ge 2 ]] || { usage >&2; exit 2; }
backup_file="$1"; identity_file="$2"; shift 2

secrets_file="${SELFHOSTED_SECRETS_FILE:-}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --secrets-file) [[ $# -ge 2 ]] || selfhosted_die "--secrets-file needs a value"; secrets_file="$2"; shift 2 ;;
    -h|--help)      usage; exit 0 ;;
    *)              usage >&2; selfhosted_die "unknown argument: $1" ;;
  esac
done

[[ -f "$backup_file" ]]   || selfhosted_die "no such backup file: $backup_file"
[[ -f "$identity_file" ]] || selfhosted_die "no such age identity file: $identity_file"
# The identity file holds the age PRIVATE key — it must not be world-readable.
require_perms_600 "$identity_file" || selfhosted_die "refusing the age identity file with unsafe permissions"

role_sql="$script_dir/sql/01-replication-role.sql"
bucket_sql="$script_dir/sql/02-bucket-storage.sql"
post_sql="$script_dir/sql/03-restore-post.sql"
filter_roles_py="$script_dir/filter_roles.py"
counts_sql="$script_dir/../backup/compare-counts.sql"
[[ -f "$filter_roles_py" ]] || selfhosted_die "missing $filter_roles_py"
[[ -f "$role_sql" ]] || selfhosted_die "missing $role_sql"
[[ -f "$bucket_sql" ]] || selfhosted_die "missing $bucket_sql"
[[ -f "$post_sql" ]] || selfhosted_die "missing $post_sql"
# compare-counts.sql is shared with ops/backup/ to avoid drift; the repo
# layout ops/selfhosted/ + ops/backup/ is required (see README.md).
[[ -f "$counts_sql" ]] || selfhosted_die "missing $counts_sql (expected the full repo layout)"

command -v age       >/dev/null 2>&1 || selfhosted_die "age not found"
command -v tar       >/dev/null 2>&1 || selfhosted_die "tar not found"
command -v sha256sum >/dev/null 2>&1 || selfhosted_die "sha256sum not found"
command -v psql      >/dev/null 2>&1 || selfhosted_die "psql not found: install PostgreSQL client tools"
if command -v python3 >/dev/null 2>&1; then PYTHON=python3; elif command -v python >/dev/null 2>&1; then PYTHON=python; else selfhosted_die "Python 3 is required for the role-restore filter"; fi
# Fail instead of prompting for a password on an unattended restore.
psql() { command psql --no-password "$@"; }

# Load secrets (chmod-600 enforced), then map the RESTORE_PG* target
# variables onto libpq's PG* variables for the duration of this script only.
# The source database's PG* variables (used by backup.sh) are deliberately
# different names so the two are never confused.
if [[ -n "$secrets_file" ]]; then
  load_secrets "$secrets_file" || selfhosted_die "could not load secrets safely"
else
  load_secrets || selfhosted_die "could not load secrets safely"
fi

: "${RESTORE_PGHOST:?RESTORE_PGHOST not set — add it to the secrets file (secrets.env.example)}"
: "${RESTORE_PGUSER:?RESTORE_PGUSER not set — add it to the secrets file}"
: "${RESTORE_PGDATABASE:?RESTORE_PGDATABASE not set — add it to the secrets file}"
if [[ -z "${RESTORE_PGPASSWORD:-}" && -z "${RESTORE_PGPASSFILE:-}" ]]; then
  selfhosted_die "neither RESTORE_PGPASSWORD nor RESTORE_PGPASSFILE is set — add one to the secrets file"
fi
# These are required before any restore writes: 01/02 use them to align the
# restored roles with the replacement stack's secrets, then login tests prove
# the alignment. Never pass either value as a psql variable or command flag.
: "${POWERSYNC_ROLE_PASSWORD:?POWERSYNC_ROLE_PASSWORD not set — add it to the secrets file}"
: "${POWERSYNC_STORAGE_PASSWORD:?POWERSYNC_STORAGE_PASSWORD not set — add it to the secrets file}"

export PGHOST="$RESTORE_PGHOST"
export PGPORT="${RESTORE_PGPORT:-5432}"
export PGUSER="$RESTORE_PGUSER"
export PGDATABASE="$RESTORE_PGDATABASE"
if [[ -n "${RESTORE_PGPASSFILE:-}" ]]; then
  export PGPASSFILE="$RESTORE_PGPASSFILE"
  require_perms_600 "$PGPASSFILE" || selfhosted_die "refusing the pgpass file with unsafe permissions"
  unset PGPASSWORD
else
  export PGPASSWORD="$RESTORE_PGPASSWORD"
fi

selfhosted_log "restore target: host=$PGHOST port=$PGPORT db=$PGDATABASE user=$PGUSER (password via env/PGPASSFILE, not argv)"

work_dir="$(mktemp -d "${TMPDIR:-/tmp}/family-care-selfhosted-restore.XXXXXX")"
cleanup() { rm -rf -- "$work_dir"; }
trap cleanup EXIT

selfhosted_log "decrypting $(basename -- "$backup_file")"
age --decrypt --identity "$identity_file" --output "$work_dir/bundle.tar.gz" -- "$backup_file"

selfhosted_log "unpacking"
tar -xzf "$work_dir/bundle.tar.gz" -C "$work_dir"
rm -f -- "$work_dir/bundle.tar.gz"

for file in manifest.txt roles.sql schema.sql data.sql; do
  [[ -s "$work_dir/$file" ]] || selfhosted_die "the backup is missing $file"
done

grep -E '^[0-9a-f]{64}  ' "$work_dir/manifest.txt" >"$work_dir/SHA256SUMS"
[[ -s "$work_dir/SHA256SUMS" ]] || selfhosted_die "the manifest has no sha256 checksums"
selfhosted_log "verifying checksums"
(cd "$work_dir" && sha256sum -c SHA256SUMS)

selfhosted_log "manifest: $(grep -E '^(created_at|environment|git_sha|pg_dump)=' "$work_dir/manifest.txt" | tr '\n' ' ')"

# Preserve every role already present on the target, including its password
# verifier and role settings. Only missing roles are restored; membership
# statements remain, with the source-local GRANTED BY grantor removed. This is
# what makes a blank database inside a fresh official Supabase cluster safe:
# platform roles are not overwritten with source credentials. The helper is
# unit-tested for quoted identifiers, comments, dollar quotes and secret
# preservation; the original roles.sql remains checksum-verified above.
roles_restore="$work_dir/roles-restore.sql"
existing_roles="$work_dir/existing-roles.txt"
psql --no-align --tuples-only --command 'select rolname from pg_roles order by 1' >"$existing_roles"
"$PYTHON" "$filter_roles_py" \
  --input "$work_dir/roles.sql" --existing-roles "$existing_roles" --output "$roles_restore"

# Refuse a target that already holds objects the dump will recreate. The
# schema dump includes auth as well as the app schemas; an initialized GoTrue
# target therefore is NOT a valid restore target. The bucket is a separate
# database and is deliberately recreated after the role/data restore, so an
# existing one is refused rather than silently reused with unknown contents.
# psql is called with NO connection argument — libpq resolves the target from
# the PG* environment mapped above.
target_state="$(psql --no-align --tuples-only --command \
  "select (select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace where n.nspname in ('core','meds','appointments','info') and c.relkind in ('r','p')), (select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace where n.nspname = 'auth' and c.relkind in ('r','p')), (select count(*) from pg_database where datname = 'powersync_bucket'), (select count(*) from pg_roles where rolname in ('powersync_role','powersync_storage'))" \
  | tr -d '[:space:]')"
IFS='|' read -r app_tables auth_tables bucket_dbs app_roles <<<"$target_state"
if [[ "$app_tables" != "0" || "$auth_tables" != "0" ]]; then
  selfhosted_die "the target already has $app_tables app tables and $auth_tables auth tables; create a NEW blank database in the fresh cluster (not the initialized postgres database)"
fi
if [[ "$bucket_dbs" != "0" ]]; then
  selfhosted_die "powersync_bucket already exists on the target cluster; use a fresh cluster or remove it deliberately before restore"
fi
if [[ "$app_roles" != "0" ]]; then
  selfhosted_die "powersync_role/powersync_storage already exists on the target cluster; use a fresh cluster so no partial or stale identity is reused"
fi
# pg_cron executes jobs only from its configured database. Check this before
# restoring so a blank DB with a different name fails with an actionable
# precondition instead of a late extension error after a long dump.
if ! cron_database="$(psql --no-align --tuples-only --command 'show cron.database_name;' 2>/dev/null | tr -d '[:space:]')"; then
  selfhosted_die "could not read cron.database_name; the target must provide pg_cron before restore"
fi
if [[ "$cron_database" != "$PGDATABASE" ]]; then
  selfhosted_die "cron.database_name is '$cron_database' but restore target is '$PGDATABASE'; set cron.database_name to the target DB and restart Postgres first (see README.md)"
fi

selfhosted_log "restoring roles, schema and data into the target"
# Same ordering constraint as ops/backup/RESTORE.md: session_replication_role
# = replica between schema and data, because meds.dose_log has circular FKs.
# --variable ON_ERROR_STOP=1 carries no secret (it is a boolean), so it is
# safe in argv; no password-bearing --variable is ever used.
psql --single-transaction --variable ON_ERROR_STOP=1 \
  --file "$roles_restore" \
  --file "$work_dir/schema.sql" \
  --command 'SET session_replication_role = replica' \
  --file "$work_dir/data.sql"

selfhosted_log "repairing the replication role and exact publication grants"
# 01 reads POWERSYNC_ROLE_PASSWORD through psql \getenv. The reset flag is a
# non-secret, restore-only switch: roles.sql carried the source password
# verifier, while the replacement stack must use the new secrets.env value.
POWERSYNC_ROLE_RESET_PASSWORD=1 psql --variable ON_ERROR_STOP=1 \
  --file "$role_sql"

selfhosted_log "recreating the dedicated PowerSync bucket database and login"
# 02 must run outside a transaction and against an administrative database,
# because CREATE DATABASE cannot run inside the restored app transaction. Keep
# the target PGDATABASE unchanged in the parent shell; the subshell only
# selects RESTORE_PGADMINDATABASE (default postgres) for this one invocation.
(
  export PGDATABASE="${RESTORE_PGADMINDATABASE:-postgres}"
  POWERSYNC_STORAGE_RESET_PASSWORD=1 psql --variable ON_ERROR_STOP=1 \
    --file "$bucket_sql"
)

# Prove both restored logins with the operator's new secrets. These subshells
# override only child libpq variables; no password appears in argv or output.
if ! role_login="$(
  export PGUSER=powersync_role PGPASSWORD="$POWERSYNC_ROLE_PASSWORD" PGDATABASE="$RESTORE_PGDATABASE"
  unset PGPASSFILE
  psql --no-align --tuples-only --command 'select current_user' 2>/dev/null
)"; then
  selfhosted_die "powersync_role login failed with the restore secrets; check POWERSYNC_ROLE_PASSWORD and .env"
fi
[[ "$role_login" == "powersync_role" ]] || selfhosted_die "unexpected powersync_role login identity"
if ! storage_login="$(
  export PGUSER=powersync_storage PGPASSWORD="$POWERSYNC_STORAGE_PASSWORD" PGDATABASE=powersync_bucket
  unset PGPASSFILE
  psql --no-align --tuples-only --command 'select current_user' 2>/dev/null
)"; then
  selfhosted_die "powersync_storage login failed with the restore secrets; check POWERSYNC_STORAGE_PASSWORD and .env"
fi
[[ "$storage_login" == "powersync_storage" ]] || selfhosted_die "unexpected powersync_storage login identity"

selfhosted_log "running mandatory post-restore assertions (cron, exact publication, roles, bucket)"
# Migrations create cron jobs as postgres. Use that role for the post-restore
# step too: cron.schedule's named-job upsert is per username, so running as the
# bootstrap admin could otherwise create a second copy of a restored job.
psql --variable ON_ERROR_STOP=1 \
  --command 'SET SESSION AUTHORIZATION postgres' \
  --file "$post_sql"

selfhosted_log "row counts in the restored database (compare with the source):"
psql --variable ON_ERROR_STOP=1 --file "$counts_sql"

selfhosted_log "restore finished. Next: compare counts with the source, re-point PowerSync"
selfhosted_log "at the restored database, and confirm a test sync returns rows (README.md)."

#!/usr/bin/env bash
#
# Family Care — true self-hosted Slice 1 — restore drill / disaster restore.
#
# Adapted from ops/backup/restore-test.sh. Decrypts one backup, verifies the
# manifest checksums, restores roles + schema + data (auth.users included)
# into a TARGET Postgres, then runs sql/03-restore-post.sql to re-create what
# pg_dump does not carry (pg_cron jobs, publication check, replication-role
# verification).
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
# SAFETY: the target must NOT already hold app tables — a restore test starts
# from an empty database. The script refuses a non-empty target. For a drill,
# point RESTORE_PGHOST/RESTORE_PGPORT at a scratch stack (separate compose
# project/ports); for a real disaster restore, point them at the replacement
# production stack. Never point them at a database that holds data you need.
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

Decrypts the backup, verifies manifest sha256 sums, restores roles, schema
and data (including auth.users) into the TARGET database, then runs
sql/03-restore-post.sql (pg_cron jobs, publication, replication-role check).

  <age-identity-file>  PATH to the chmod-600 age private key file (a path, not
                       the key itself — the key is never read into argv).
  --secrets-file       Path to the chmod-600 secrets file.
                       Default: $SELFHOSTED_SECRETS_FILE or <script_dir>/secrets.env

TARGET DATABASE CREDENTIALS: never on the command line. Set RESTORE_PGHOST/
RESTORE_PGPORT/RESTORE_PGUSER/RESTORE_PGDATABASE and RESTORE_PGPASSWORD (or
RESTORE_PGPASSFILE) in the secrets file — see secrets.env.example. The script
maps them onto libpq's PG* variables for the restore only.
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
require_perms_600 "$identity_file"

post_sql="$script_dir/sql/03-restore-post.sql"
counts_sql="$script_dir/../backup/compare-counts.sql"
[[ -f "$post_sql" ]] || selfhosted_die "missing $post_sql"
# compare-counts.sql is shared with ops/backup/ to avoid drift; the repo
# layout ops/selfhosted/ + ops/backup/ is required (see README.md).
[[ -f "$counts_sql" ]] || selfhosted_die "missing $counts_sql (expected the full repo layout)"

command -v age       >/dev/null 2>&1 || selfhosted_die "age not found"
command -v tar       >/dev/null 2>&1 || selfhosted_die "tar not found"
command -v sha256sum >/dev/null 2>&1 || selfhosted_die "sha256sum not found"
command -v psql      >/dev/null 2>&1 || selfhosted_die "psql not found: install PostgreSQL client tools"

# Load secrets (chmod-600 enforced), then map the RESTORE_PG* target
# variables onto libpq's PG* variables for the duration of this script only.
# The source database's PG* variables (used by backup.sh) are deliberately
# different names so the two are never confused.
if [[ -n "$secrets_file" ]]; then
  load_secrets "$secrets_file"
else
  load_secrets
fi

: "${RESTORE_PGHOST:?RESTORE_PGHOST not set — add it to the secrets file (secrets.env.example)}"
: "${RESTORE_PGUSER:?RESTORE_PGUSER not set — add it to the secrets file}"
: "${RESTORE_PGDATABASE:?RESTORE_PGDATABASE not set — add it to the secrets file}"
if [[ -z "${RESTORE_PGPASSWORD:-}" && -z "${RESTORE_PGPASSFILE:-}" ]]; then
  selfhosted_die "neither RESTORE_PGPASSWORD nor RESTORE_PGPASSFILE is set — add one to the secrets file"
fi

export PGHOST="$RESTORE_PGHOST"
export PGPORT="${RESTORE_PGPORT:-5432}"
export PGUSER="$RESTORE_PGUSER"
export PGDATABASE="$RESTORE_PGDATABASE"
if [[ -n "${RESTORE_PGPASSFILE:-}" ]]; then
  export PGPASSFILE="$RESTORE_PGPASSFILE"
  require_perms_600 "$PGPASSFILE"
  unset PGPASSWORD
else
  export PGPASSWORD="$RESTORE_PGPASSWORD"
fi

selfhosted_log "restore target: host=$PGHOST port=$PGPORT db=$PGDATABASE user=$PGUSER (password via env/PGPASSFILE, not argv)"

work_dir="$(mktemp -d "${TMPDIR:-/tmp}/family-care-selfhosted-restore.XXXXXX")"
cleanup() { rm -rf -- "$work_dir"; }
trap cleanup EXIT

selfhosted_log "decrypting $(basename -- "$backup_file")"
age --decrypt --identity "$identity_file" --output "$work_dir/bundle.tar.gz" "$backup_file"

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

# pg_dumpall records the original grantor in GRANTED BY clauses. That grantor's
# admin-option chain is local to the source cluster and cannot be assumed on a
# replacement cluster; even switching session authorization to it fails when
# the chain is absent. Normalize only the recorded grantor to the restore
# bootstrap admin. Every membership and its ADMIN/INHERIT/SET options are
# unchanged, so this does not broaden privileges. (Supabase's dumped
# supabase_admin is itself a superuser.) The checksum above covers the original
# roles.sql; this derived file only removes the non-portable GRANTED BY clause.
roles_restore="$work_dir/roles-restore.sql"
awk '
  {
    gsub(/ GRANTED BY [A-Za-z_][A-Za-z0-9_]*/, "")
    print
  }
' "$work_dir/roles.sql" >"$roles_restore"

# Refuse a target that already holds app tables. psql is called with NO
# connection argument — libpq resolves the target from the PG* environment
# mapped above.
app_tables="$(psql --no-align --tuples-only --command \
  "select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace where n.nspname in ('core','meds','appointments','info') and c.relkind in ('r','p')" \
  | tr -d '[:space:]')"
if [[ "$app_tables" != "0" ]]; then
  selfhosted_die "the target already has $app_tables app tables; restore into an EMPTY database (scratch stack for a drill)"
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

selfhosted_log "running post-restore steps (pg_cron jobs, publication, replication-role check)"
# 03-restore-post.sql takes NO password: it verifies the replication role
# exists and instructs the operator to run 01-replication-role.sql separately
# if it is missing (that script reads the password via \getenv from the
# environment, never from a --variable argv flag).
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

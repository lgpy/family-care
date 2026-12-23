#!/usr/bin/env bash
#
# Family Care self-hosted migration runner with durable history.
#
#   bash ops/selfhosted/migrate.sh                         # read-only plan
#   bash ops/selfhosted/migrate.sh --apply                 # apply pending files
#   bash ops/selfhosted/migrate.sh --apply --adopt-through <file> --yes
#
# The default is a plan: no history table is created and no migration is run.
# --apply creates selfhosted.migration_history if needed, then applies each
# pending *.sql file in filename order. Each file and its history row commit in
# one transaction. Already-applied files are skipped and their SHA-256 is
# checked; editing an applied migration is refused (migrations are forward-only).
#
# libpq credentials come only from the environment loaded by lib.sh; no
# connection string or password is accepted in argv. The target is whatever
# PGHOST/PGPORT/PGUSER/PGDATABASE explicitly names — verify it before --apply.
#
# PRE-HISTORY ADOPTION: an existing stack created by the old raw-psql quick
# start has no history table. After verifying that its schema really matches
# the release through <file>, use --apply --adopt-through <file> --yes. The
# script refuses adoption when history is nonempty, records the files through
# that version with their current checksums, and applies only later files.
# It cannot infer schema state; --yes is an explicit operator attestation.
set -euo pipefail

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
repo_root="$(cd -- "$script_dir/../.." && pwd)"
# shellcheck source=lib.sh
. "$script_dir/lib.sh"

usage() {
  cat <<'EOF'
Usage: migrate.sh [--apply] [--adopt-through <migration-file> --yes]
                  [--migrations-dir <path>] [--secrets-file <path>]

Default: read-only plan; no table creation and no migration execution.
--apply: apply pending migrations and record filename + SHA-256 history.
--adopt-through: attest that all files through this version already exist on
                 a pre-history stack; requires --apply and --yes.
--migrations-dir: defaults to <repo>/backend/supabase/migrations.
--secrets-file: defaults to $SELFHOSTED_SECRETS_FILE or ops/selfhosted/secrets.env.
EOF
}

apply=0
adopt_through=""
yes=0
migrations_dir="$repo_root/backend/supabase/migrations"
secrets_file="${SELFHOSTED_SECRETS_FILE:-}"
while [[ $# -gt 0 ]]; do
  case "$1" in
    --apply) apply=1; shift ;;
    --adopt-through) [[ $# -ge 2 ]] || selfhosted_die "--adopt-through needs a migration filename"; adopt_through="$2"; shift 2 ;;
    --yes) yes=1; shift ;;
    --migrations-dir) [[ $# -ge 2 ]] || selfhosted_die "--migrations-dir needs a path"; migrations_dir="$2"; shift 2 ;;
    --secrets-file) [[ $# -ge 2 ]] || selfhosted_die "--secrets-file needs a path"; secrets_file="$2"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; selfhosted_die "unknown argument: $1" ;;
  esac
done
[[ -d "$migrations_dir" ]] || selfhosted_die "migrations directory not found: $migrations_dir"
# Absolute paths keep a caller-supplied leading '-' from becoming a find/psql option.
migrations_dir="$(cd -- "$migrations_dir" && pwd)"
if [[ -n "$adopt_through" && ( "$apply" -ne 1 || "$yes" -ne 1 ) ]]; then
  selfhosted_die "--adopt-through requires both --apply and --yes (an explicit schema attestation)"
fi
if [[ "$yes" -eq 1 && -z "$adopt_through" ]]; then
  selfhosted_die "--yes is only valid with --adopt-through"
fi

# Load the strict literal secrets file. No secret is ever placed in argv.
if [[ -n "$secrets_file" ]]; then
  load_secrets "$secrets_file" || selfhosted_die "could not load secrets safely"
else
  load_secrets || selfhosted_die "could not load secrets safely"
fi
: "${PGHOST:?PGHOST not set — load the self-hosted secrets file}"
: "${PGUSER:?PGUSER not set — load the self-hosted secrets file}"
: "${PGDATABASE:?PGDATABASE not set — load the self-hosted secrets file}"
if [[ -z "${PGPASSWORD:-}" && -z "${PGPASSFILE:-}" ]]; then
  selfhosted_die "neither PGPASSWORD nor PGPASSFILE is set"
fi
if [[ -n "${PGPASSFILE:-}" ]]; then
  require_perms_600 "$PGPASSFILE" || selfhosted_die "refusing the pgpass file with unsafe permissions"
fi
command -v psql >/dev/null 2>&1 || selfhosted_die "psql not found: install PostgreSQL client tools 16+"
command -v sha256sum >/dev/null 2>&1 || selfhosted_die "sha256sum not found"
# Never prompt for credentials during an unattended migration.
psql() { command psql --no-password "$@"; }

psql_read() {
  psql --no-align --tuples-only --quiet --variable ON_ERROR_STOP=1 "$@"
}

history_exists="$(psql_read --command "select case when to_regclass('selfhosted.migration_history') is null then 'f' else 't' end" | tr -d '[:space:]')"
[[ "$history_exists" == t || "$history_exists" == f ]] || selfhosted_die "could not determine migration history state"

# Read history into a temporary, non-secret file. Version/checksum values are
# identifiers and hashes, never credentials.
history_file="$(mktemp "${TMPDIR:-/tmp}/family-care-migration-history.XXXXXX")"
adopt_sql=""
cleanup() {
  rm -f -- "$history_file"
  [[ -z "$adopt_sql" ]] || rm -f -- "$adopt_sql"
}
trap cleanup EXIT
if [[ "$history_exists" == t ]]; then
  psql_read --command 'select version, checksum from selfhosted.migration_history order by version' >"$history_file"
else
  : >"$history_file"
fi

if [[ -n "$adopt_through" && -s "$history_file" ]]; then
  selfhosted_die "adoption requires an empty/nonexistent history; inspect the existing history instead of overwriting it"
fi

unexpected_migration="$(find "$migrations_dir" -maxdepth 1 -name '*.sql' ! -type f -print -quit)"
[[ -z "$unexpected_migration" ]] || selfhosted_die "migration entries must be regular files (no symlinks, directories or devices): $unexpected_migration"
files=()
while IFS= read -r file; do files+=("$file"); done < <(find "$migrations_dir" -maxdepth 1 -type f -name '*.sql' -print | sort)
[[ "${#files[@]}" -gt 0 ]] || selfhosted_die "no .sql migrations found in $migrations_dir"

# Validate names and locate the adoption boundary before making any changes.
adopt_found=0
for file in "${files[@]}"; do
  version="${file##*/}"
  [[ "$version" =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || selfhosted_die "unsafe migration filename: $version"
  if [[ -n "$adopt_through" && "$version" == "$adopt_through" ]]; then adopt_found=1; fi
done
if [[ -n "$adopt_through" && "$adopt_found" -ne 1 ]]; then
  selfhosted_die "--adopt-through does not name a migration in $migrations_dir: $adopt_through"
fi

# Only now, after every migration entry and the adoption boundary has passed
# validation, may --apply create history. A refused symlink/unsafe filename or
# bad adoption boundary must leave the target completely untouched.
if [[ "$apply" -eq 1 && "$history_exists" == f ]]; then
  psql --variable ON_ERROR_STOP=1 --command \
    'create schema if not exists selfhosted; create table selfhosted.migration_history (version text primary key, checksum text not null, applied_at timestamptz not null default now());'
  history_exists=t
fi

# Record the attested prefix in ONE transaction before applying any pending
# file. Filenames are validated above and checksums are hex, so these generated
# literals cannot inject SQL. A failure rolls back the whole adoption prefix.
if [[ -n "$adopt_through" ]]; then
  adopt_sql="$(mktemp "${TMPDIR:-/tmp}/family-care-migration-adopt.XXXXXX")"
  printf 'insert into selfhosted.migration_history (version, checksum) values\n' >"$adopt_sql"
  separator=""
  for file in "${files[@]}"; do
    version="${file##*/}"
    if [[ "$version" < "$adopt_through" || "$version" == "$adopt_through" ]]; then
      checksum="$(sha256sum -- "$file" | awk '{print $1}')"
      printf '  %s(%s, %s)\n' "$separator" "'$version'" "'$checksum'" >>"$adopt_sql"
      separator=","
    fi
  done
  printf ';\n' >>"$adopt_sql"
  psql --single-transaction --variable ON_ERROR_STOP=1 --file "$adopt_sql"
fi

applied_count=0
pending_count=0
for file in "${files[@]}"; do
  version="${file##*/}"
  checksum="$(sha256sum -- "$file" | awk '{print $1}')"
  stored="$(awk -F'|' -v v="$version" '$1 == v {print $2}' "$history_file")"
  if [[ -n "$stored" ]]; then
    [[ "$stored" == "$checksum" ]] || selfhosted_die "applied migration changed: $version (forward-only; add a new migration)"
    applied_count=$((applied_count + 1))
    printf 'applied  %s\n' "$version"
    continue
  fi
  if [[ -n "$adopt_through" && ( "$version" < "$adopt_through" || "$version" == "$adopt_through" ) ]]; then
    printf 'adopt    %s\n' "$version"
    applied_count=$((applied_count + 1))
    continue
  fi
  pending_count=$((pending_count + 1))
  printf 'pending  %s\n' "$version"
  if [[ "$apply" -eq 1 ]]; then
    selfhosted_log "applying $version to host=$PGHOST port=${PGPORT:-5432} db=$PGDATABASE user=$PGUSER"
    # version is restricted to [A-Za-z0-9_.-] above and checksum is SHA-256
    # hex, so these non-secret literals cannot inject SQL. psql does not
    # reliably expand :'variables' in this --command form.
    psql --single-transaction --variable ON_ERROR_STOP=1 \
      --file "$file" --command \
      "insert into selfhosted.migration_history (version, checksum) values ('$version', '$checksum');"
  fi
done

if [[ "$apply" -eq 0 ]]; then
  printf 'PLAN ONLY: %d applied/adopted, %d pending; no writes performed. Re-run with --apply to mutate the explicitly configured target.\n' "$applied_count" "$pending_count"
else
  printf 'Migration run complete: %d applied/adopted, %d pending files processed.\n' "$applied_count" "$pending_count"
fi

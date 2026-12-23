#!/usr/bin/env bash
#
# Family Care — true self-hosted Slice 1 — nightly backup.
#
# Adapted from ops/backup/backup.sh (which targets hosted Supabase via the
# Supabase CLI + GitHub Actions). This version targets an operator-owned
# Postgres directly with pg_dump. It keeps the original's safety properties:
#
#   - dumps roles, schema, and data (data INCLUDES the auth schema — user
#     accounts live in auth.users; see docs/security-and-privacy.md §6);
#   - writes a manifest (UTC time, git sha, sha256 of each dump);
#   - packs to tar.gz and encrypts with age to the operator's recipient;
#   - plaintext lives only in a umask 077 temp dir removed by an EXIT trap,
#     successful run or not; only the .age file leaves the machine;
#   - uploads to an off-site S3-compatible target with a Content-MD5 integrity
#     check, unless --no-upload.
#
# SECRETS — NONE in argv. Process arguments are world-readable via ps and
# /proc/<pid>/cmdline on Linux. This script takes NO connection-string flag
# and NO password flag. Database credentials come from libpq environment
# variables (PGHOST/PGPORT/PGUSER/PGDATABASE/PGPASSWORD or PGPASSFILE) loaded
# from a chmod-600 secrets file by lib.sh — see secrets.env.example. pg_dump
# and pg_dumpall are invoked with no connection argument at all; libpq resolves
# the target from the environment.
#
#   ops/selfhosted/backup.sh --env <dev|prod> --output-dir <dir> [--no-upload]
#
# NOT backed up (documented in README.md): PowerSync bucket storage
# (reconstructible from source), Vault secrets (none; server push was removed
# in D37), TLS certs (Caddy regenerates), and the secrets file itself (password
# manager is the backup). The pinned pg_cron extension registers its job tables
# for dumping; 03-restore-post.sql still verifies/recreates the one retention
# job so a different extension version or dump context cannot silently produce
# a schedule-less restore.
#
# A failed run MUST alert loudly — a backup that silently did not happen is
# the one failure mode that matters. Wire this script into the host's
# cron/systemd timer with failure alerting (see README.md "Monitoring").
set -euo pipefail

umask 077

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
. "$script_dir/lib.sh"

usage() {
  cat <<'EOF'
Usage: backup.sh --env <dev|prod> --output-dir <dir> [--no-upload] [--secrets-file <path>]

  --env           dev or prod; decides the object keys and the file name.
                  Default: $BACKUP_ENV
  --output-dir    Where the encrypted .age file is written (keep it outside
                  the repository). Default: $BACKUP_OUTPUT_DIR
  --no-upload     Stop after encryption; for local runs and restore drills.
  --secrets-file  Path to the chmod-600 secrets file.
                  Default: $SELFHOSTED_SECRETS_FILE or <script_dir>/secrets.env

DATABASE CREDENTIALS: never on the command line. Set PGHOST/PGPORT/PGUSER/
PGDATABASE and PGPASSWORD (or PGPASSFILE) in the secrets file — see
secrets.env.example. pg_dump and pg_dumpall read them from the environment via libpq.

Uploading needs BACKUP_S3_KEY_ID, BACKUP_S3_APPLICATION_KEY and optionally
BACKUP_S3_ENDPOINT / BACKUP_S3_BUCKET / BACKUP_S3_REGION (in the secrets file).
The age recipient comes from BACKUP_AGE_RECIPIENT (secrets file) or
recipients.txt next to this script.
EOF
}

backup_env="${BACKUP_ENV:-}"
output_dir="${BACKUP_OUTPUT_DIR:-}"
secrets_file="${SELFHOSTED_SECRETS_FILE:-}"
upload=1

while [[ $# -gt 0 ]]; do
  case "$1" in
    --env)          [[ $# -ge 2 ]] || selfhosted_die "--env needs a value"; backup_env="$2"; shift 2 ;;
    --output-dir)   [[ $# -ge 2 ]] || selfhosted_die "--output-dir needs a value"; output_dir="$2"; shift 2 ;;
    --secrets-file) [[ $# -ge 2 ]] || selfhosted_die "--secrets-file needs a value"; secrets_file="$2"; shift 2 ;;
    --no-upload)    upload=0; shift ;;
    -h|--help)      usage; exit 0 ;;
    *)              usage >&2; selfhosted_die "unknown argument: $1" ;;
  esac
done

[[ -n "$backup_env" ]] || selfhosted_die "no environment: pass --env or set BACKUP_ENV"
case "$backup_env" in dev|prod) ;; *) usage >&2; selfhosted_die "--env must be dev or prod (got '${backup_env}')" ;; esac
[[ -n "$output_dir" ]] || selfhosted_die "no output directory: pass --output-dir or set BACKUP_OUTPUT_DIR"

# Load secrets (chmod-600 enforced) — puts PGHOST/PGUSER/PGPASSWORD etc. and
# BACKUP_* into the environment. No secret ever appears in argv.
if [[ -n "$secrets_file" ]]; then
  load_secrets "$secrets_file" || selfhosted_die "could not load secrets safely"
else
  load_secrets || selfhosted_die "could not load secrets safely"
fi

# Verify libpq has what it needs. pg_dump is called with NO connection
# argument; libpq resolves host/port/user/db/password from the environment.
: "${PGHOST:?PGHOST not set — add it to the secrets file (secrets.env.example)}"
: "${PGUSER:?PGUSER not set — add it to the secrets file}"
: "${PGDATABASE:?PGDATABASE not set — add it to the secrets file}"
if [[ -z "${PGPASSWORD:-}" && -z "${PGPASSFILE:-}" ]]; then
  selfhosted_die "neither PGPASSWORD nor PGPASSFILE is set — add one to the secrets file (PGPASSFILE preferred; see secrets.env.example)"
fi
if [[ -n "${PGPASSFILE:-}" ]]; then
  require_perms_600 "$PGPASSFILE" || selfhosted_die "refusing the pgpass file with unsafe permissions"
fi

# age recipient: env var (from secrets file) wins, else recipients.txt next to
# this script (same pattern as ops/backup/backup.sh).
recipient="${BACKUP_AGE_RECIPIENT:-}"
if [[ -z "$recipient" && -r "$script_dir/recipients.txt" ]]; then
  recipient="$(grep -v -e '^[[:space:]]*#' -e '^[[:space:]]*$' "$script_dir/recipients.txt" | head -n 1 | tr -d '[:space:]')"
fi
[[ "$recipient" == age1* ]] || selfhosted_die "no age1... recipient: set BACKUP_AGE_RECIPIENT in the secrets file or add recipients.txt"

command -v psql       >/dev/null 2>&1 || selfhosted_die "psql not found: install PostgreSQL client tools"
command -v pg_dump    >/dev/null 2>&1 || selfhosted_die "pg_dump not found: install PostgreSQL client tools"
command -v pg_dumpall >/dev/null 2>&1 || selfhosted_die "pg_dumpall not found: install PostgreSQL client tools"
command -v age        >/dev/null 2>&1 || selfhosted_die "age not found: install it (https://age-encryption.org)"
command -v sha256sum >/dev/null 2>&1 || selfhosted_die "sha256sum not found"
command -v tar      >/dev/null 2>&1 || selfhosted_die "tar not found"

# Never let a missing/expired credential turn a cron backup into a tty prompt.
# These wrappers keep every existing call site noninteractive; `command` bypasses
# the function and invokes the real client binary.
psql()      { command psql --no-password "$@"; }
pg_dump()   { command pg_dump --no-password "$@"; }
pg_dumpall(){ command pg_dumpall --no-password "$@"; }

work_dir="$(mktemp -d "${TMPDIR:-/tmp}/family-care-selfhosted-backup.XXXXXX")"
cleanup() { rm -rf -- "$work_dir"; }
trap cleanup EXIT

mkdir -p -- "$output_dir"

# Three dumps, mirroring ops/backup/backup.sh. NO --dbname argument: libpq
# resolves the connection from PGHOST/PGPORT/PGUSER/PGDATABASE/PGPASSWORD (or
# PGPASSFILE) in the environment. The data dump uses --inserts (portable
# across Postgres majors) and includes EVERY schema, auth included.
# Verified with pg_dump/pg_dumpall 17.12 against Postgres 17.6.1.136 on
# 2026-12-22. On upgrades keep the client major match or exceed the server
# major; check `pg_dump --version` against `show server_version;` on the target.
selfhosted_log "dumping $backup_env: roles, schema, data (incl. auth schema) via libpq env (no connection arg in argv)"
pg_dumpall --roles-only --file="$work_dir/roles.sql"
pg_dump --schema-only --file="$work_dir/schema.sql"
pg_dump --data-only --inserts --file="$work_dir/data.sql"

for file in roles.sql schema.sql data.sql; do
  [[ -s "$work_dir/$file" ]] || selfhosted_die "the dump produced an empty $file"
done

# The auth schema must be in the dump — without auth.users the restore loses
# every account. Check the actual DDL and, when rows exist, actual COPY/INSERT
# statements; comments or incidental references never pass. pg_dump emits no
# data statement for an empty table, so an empty auth.users is accepted only
# after an independent source count proves it is genuinely empty.
grep -Eqi '^CREATE[[:space:]]+TABLE[[:space:]]+(auth\.users|"auth"\."users")[[:space:]]*\(' "$work_dir/schema.sql" \
  || selfhosted_die "schema.sql has no auth.users CREATE TABLE statement; refusing to back up without the account schema"
if ! grep -Eqi '^(COPY[[:space:]]+(auth\.users|"auth"\."users")([[:space:]]*\(|[[:space:]]+from[[:space:]]+stdin)|INSERT[[:space:]]+INTO[[:space:]]+(auth\.users|"auth"\."users")([[:space:]]*\(|[[:space:]]+values))' "$work_dir/data.sql"; then
  if ! auth_count="$(psql --no-align --tuples-only --command 'select count(*) from auth.users;' 2>/dev/null | tr -d '[:space:]')"; then
    selfhosted_die "could not verify auth.users on the source; refusing to back up without accounts"
  fi
  [[ "$auth_count" == "0" ]] || selfhosted_die "data.sql has no auth.users COPY/INSERT statement although the source has $auth_count accounts"
  selfhosted_log "auth.users is empty; DDL and independent source count verified (no data statement expected)"
fi

created_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
stamp="${created_at//[-:]/}"
git_sha="$(git -C "$script_dir" rev-parse --short HEAD 2>/dev/null || true)"
[[ -n "$git_sha" ]] || git_sha="unknown"

{
  printf '# family-care self-hosted backup manifest\n'
  printf 'created_at=%s\n' "$created_at"
  printf 'environment=%s\n' "$backup_env"
  printf 'git_sha=%s\n' "$git_sha"
  printf 'pg_dump=%s\n' "$(pg_dump --version | head -n 1)"
  printf 'sha256:\n'
  for file in roles.sql schema.sql data.sql; do
    printf '%s  %s\n' "$(sha256sum -- "$work_dir/$file" | cut -d' ' -f1)" "$file"
  done
} >"$work_dir/manifest.txt"

selfhosted_log "packing"
tar -czf "$work_dir/bundle.tar.gz" -C "$work_dir" roles.sql schema.sql data.sql manifest.txt
rm -f -- "$work_dir/roles.sql" "$work_dir/schema.sql" "$work_dir/data.sql"

encrypted="$output_dir/family-care-selfhosted-$backup_env-$stamp.tar.gz.age"
selfhosted_log "encrypting to $(basename -- "$encrypted")"
age --encrypt --recipient "$recipient" --output "$encrypted" "$work_dir/bundle.tar.gz"
rm -f -- "$work_dir/bundle.tar.gz"
[[ -s "$encrypted" ]] || selfhosted_die "encryption produced no output"

if [[ "$upload" -eq 0 ]]; then
  selfhosted_log "no upload requested (--no-upload)"
  printf '%s\n' "$encrypted"
  exit 0
fi

# --- Off-site upload (S3-compatible, write-only key) ---------------------------
# Credentials come from the environment (loaded from the secrets file), never
# from argv. The aws CLI reads AWS_ACCESS_KEY_ID/AWS_SECRET_ACCESS_KEY from
# the environment; they are not passed as command-line flags.
endpoint="${BACKUP_S3_ENDPOINT:-}"
bucket="${BACKUP_S3_BUCKET:-family-care-backups}"
key_id="${BACKUP_S3_KEY_ID:-}"
app_key="${BACKUP_S3_APPLICATION_KEY:-}"
region="${BACKUP_S3_REGION:-us-east-1}"
[[ -n "$endpoint" ]] || selfhosted_die "no BACKUP_S3_ENDPOINT in the secrets file"
[[ -n "$key_id" ]]   || selfhosted_die "no BACKUP_S3_KEY_ID in the secrets file"
[[ -n "$app_key" ]]  || selfhosted_die "no BACKUP_S3_APPLICATION_KEY in the secrets file"
command -v aws >/dev/null 2>&1 || selfhosted_die "AWS CLI not found (needed for the S3-compatible upload)"
command -v openssl >/dev/null 2>&1 || selfhosted_die "openssl not found (needed for Content-MD5)"

export AWS_ACCESS_KEY_ID="$key_id"
export AWS_SECRET_ACCESS_KEY="$app_key"
export AWS_DEFAULT_REGION="$region"
# Same checksum-compatibility guard as ops/backup/backup.sh.
export AWS_REQUEST_CHECKSUM_CALCULATION="${AWS_REQUEST_CHECKSUM_CALCULATION:-when_required}"
export AWS_RESPONSE_CHECKSUM_VALIDATION="${AWS_RESPONSE_CHECKSUM_VALIDATION:-when_required}"

content_md5="$(openssl dgst -md5 -binary "$encrypted" | openssl base64 -A)"
content_md5_hex="$(openssl dgst -md5 -r "$encrypted" | cut -d' ' -f1)"

upload_object() {
  local key="$1" etag
  selfhosted_log "uploading $key"
  etag="$(aws s3api put-object \
    --endpoint-url "$endpoint" \
    --bucket "$bucket" \
    --key "$key" \
    --content-md5 "$content_md5" \
    --body "$encrypted" \
    --query ETag --output text)"
  etag="${etag//\"/}"
  [[ "$etag" == "$content_md5_hex" ]] || selfhosted_die "$key: target returned ETag $etag, expected $content_md5_hex"
  selfhosted_log "verified $key (md5 $content_md5_hex)"
}

daily_key="$backup_env/daily/${created_at:0:4}/${created_at:5:2}/$(basename -- "$encrypted")"
upload_object "$daily_key"

if [[ "${created_at:8:2}" == "01" ]]; then
  monthly_key="$backup_env/monthly/${created_at:0:4}/family-care-selfhosted-$backup_env-${created_at:0:4}${created_at:5:2}.tar.gz.age"
  upload_object "$monthly_key"
fi

selfhosted_log "done"
printf '%s\n' "$encrypted"

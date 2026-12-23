#!/usr/bin/env bash
#
# Family Care — true self-hosted Slice 1 — shared helpers.
#
# Sourced by backup.sh, restore.sh, and the SQL-runner wrappers. Provides:
#
#   load_secrets [path]   Parse the chmod-600 secrets file (default:
#                         $script_dir/secrets.env) after verifying its
#                         permissions. Only documented KEY=VALUE entries are
#                         accepted and exported; the file is never executed.
#                         Secrets enter the environment, never argv.
#
#   require_perms_600 <file>
#                         Return nonzero if <file> is missing, unreadable by
#                         the owner, or readable by group/other. Callers must
#                         check the status; load_secrets does so explicitly.
#
# Security model: process arguments (argv) are world-readable via ps and
# /proc/<pid>/cmdline on Linux. Secrets must NEVER appear in argv. This
# helper loads them from a permission-checked file into the environment
# instead; libpq (pg_dump/psql) and psql \getenv read them from there.
# Environment variables are visible only to the same uid via
# /proc/<pid>/environ — strictly better than argv. For the libpq password,
# PGPASSFILE (a chmod-600 file libpq reads directly) is better still and
# keeps the password out of the environment entirely; see
# secrets.env.example.

# shellcheck shell=bash

selfhosted_log()  { printf '%s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*" >&2; }
selfhosted_die()  { printf 'error: %s\n' "$*" >&2; exit 1; }

# Refuse a file that group/other can read. Works on Linux (stat -c) and
# macOS/BSD (stat -f); skips the check with a warning on other platforms
# rather than silently passing.
require_perms_600() {
  local file="$1" perms
  [[ -f "$file" ]] || { printf 'error: no such file: %s\n' "$file" >&2; return 1; }
  if perms=$(stat -c '%a' -- "$file" 2>/dev/null); then
    :
  elif perms=$(stat -f '%Lp' -- "$file" 2>/dev/null); then
    :
  else
    printf 'error: cannot determine permissions of %s; refusing to load it (ensure it is chmod 600)\n' "$file" >&2
    return 1
  fi
  perms="$(printf '%s' "$perms" | sed 's/^0*//')"
  case "$perms" in
    600|400|200) ;;
    *) printf 'error: %s has permissions %s; secrets files must be chmod 600 (or stricter). Run: chmod 600 %s\n' "$file" "$perms" "$file" >&2; return 1 ;;
  esac
}

# Only variables consumed by the self-hosted scripts may be loaded. In
# particular, a secrets file must never be able to set PATH, BASH_ENV,
# LD_PRELOAD, or another shell/process control variable.
is_selfhosted_secret_key() {
  case "$1" in
    PGHOST|PGPORT|PGUSER|PGPASSWORD|PGDATABASE|PGPASSFILE|\
    RESTORE_PGHOST|RESTORE_PGPORT|RESTORE_PGUSER|RESTORE_PGPASSWORD|RESTORE_PGDATABASE|RESTORE_PGPASSFILE|RESTORE_PGADMINDATABASE|\
    POWERSYNC_ROLE_PASSWORD|POWERSYNC_STORAGE_PASSWORD|\
    BACKUP_AGE_RECIPIENT|BACKUP_S3_ENDPOINT|BACKUP_S3_BUCKET|BACKUP_S3_KEY_ID|BACKUP_S3_APPLICATION_KEY|BACKUP_S3_REGION|\
    BACKUP_ENV|BACKUP_OUTPUT_DIR)
      return 0
      ;;
    *) return 1 ;;
  esac
}

# Parse literal KEY=VALUE lines; do not source the file. Blank lines and
# comments (including indented comments) are ignored. Values are raw text after
# the first '=': quotes, dollar signs, backticks and shell metacharacters have
# no special meaning. 'export KEY=...', whitespace around '=', malformed lines,
# duplicate keys, and unknown keys are rejected with a line number but never
# with the value (which may be secret). Values are staged and exported only
# after the whole file validates, so failures cannot partially change env.
load_secrets() {
  local file="${1:-${SELFHOSTED_SECRETS_FILE:-}}"
  if [[ -z "$file" ]]; then
    local dir
    dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
    file="$dir/secrets.env"
  fi
  [[ -f "$file" && ! -L "$file" ]] || { printf 'error: secrets file not found or not a regular file: %s (copy secrets.env.example, fill it in, chmod 600)\n' "$file" >&2; return 1; }
  require_perms_600 "$file" || return 1
  [[ -r "$file" ]] || { printf 'error: secrets file is not readable: %s\n' "$file" >&2; return 1; }

  local line key value line_number=0 seen='|' i
  local -a parsed_keys=() parsed_values=()
  while IFS= read -r line || [[ -n "$line" ]]; do
    line_number=$((line_number + 1))
    line="${line%$'\r'}"
    [[ "$line" =~ ^[[:space:]]*$ ]] && continue
    [[ "$line" =~ ^[[:space:]]*# ]] && continue
    if [[ ! "$line" =~ ^([A-Za-z_][A-Za-z0-9_]*)=(.*)$ ]]; then
      printf 'error: %s:%d: expected literal KEY=VALUE (no export, quotes, or shell syntax)\n' "$file" "$line_number" >&2
      return 1
    fi
    key="${BASH_REMATCH[1]}"
    value="${BASH_REMATCH[2]}"
    if ! is_selfhosted_secret_key "$key"; then
      printf 'error: %s:%d: unknown or forbidden variable %s\n' "$file" "$line_number" "$key" >&2
      return 1
    fi
    case "$seen" in
      *"|$key|"*)
        printf 'error: %s:%d: duplicate variable %s\n' "$file" "$line_number" "$key" >&2
        return 1
        ;;
    esac
    seen+="$key|"
    parsed_keys+=("$key")
    parsed_values+=("$value")
  done < "$file"
  # Export only after every line has passed validation; a bad later line must
  # not leave a partially loaded environment behind.
  for ((i = 0; i < ${#parsed_keys[@]}; i++)); do
    key="${parsed_keys[i]}"
    value="${parsed_values[i]}"
    printf -v "$key" '%s' "$value"
    export "$key"
  done
  selfhosted_log "loaded secrets from $file (permissions and literal syntax verified)"
}

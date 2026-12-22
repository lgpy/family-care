#!/usr/bin/env bash
#
# Family Care — true self-hosted Slice 1 — shared helpers.
#
# Sourced by backup.sh, restore.sh, and the SQL-runner wrappers. Provides:
#
#   load_secrets [path]   Source the chmod-600 secrets file (default:
#                         $script_dir/secrets.env) after verifying its
#                         permissions. Refuses world/group-readable files.
#                         Secrets enter the environment, never argv.
#
#   require_perms_600 <file>
#                         Fail if <file> is readable by group/other.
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
  [[ -f "$file" ]] || selfhosted_die "no such file: $file"
  if perms=$(stat -c '%a' "$file" 2>/dev/null); then
    :
  elif perms=$(stat -f '%Lp' "$file" 2>/dev/null); then
    :
  else
    printf 'warning: cannot determine permissions of %s; ensure it is chmod 600\n' "$file" >&2
    return 0
  fi
  # Strip any leading zeros / special bits for comparison; accept 600, 400.
  perms="${perms##+(0)}" # bash extglob not guaranteed; do it manually:
  perms="$(printf '%s' "$perms" | sed 's/^0*//')"
  case "$perms" in
    600|400|200) ;;
    *) selfhosted_die "$file has permissions '$perms'; secrets files must be chmod 600 (or stricter). Run: chmod 600 $file" ;;
  esac
}

# Source the secrets file after a permission check. Default path:
# <script_dir>/secrets.env. The file is a plain KEY=VALUE shell fragment;
# it is git-ignored and must be chmod 600 (see secrets.env.example).
load_secrets() {
  local file="${1:-${SELFHOSTED_SECRETS_FILE:-}}"
  if [[ -z "$file" ]]; then
    local dir
    dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
    file="$dir/secrets.env"
  fi
  [[ -f "$file" ]] || selfhosted_die "secrets file not found: $file (copy secrets.env.example, fill it in, chmod 600)"
  require_perms_600 "$file"
  set -a
  # shellcheck disable=SC1090
  . "$file"
  set +a
  selfhosted_log "loaded secrets from $file (permissions verified)"
}

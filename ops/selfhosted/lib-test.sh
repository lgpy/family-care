#!/usr/bin/env bash
# Regression tests for lib.sh's literal, allowlisted secrets parser.
# Fake values only; no real credentials or network access.
set -euo pipefail
script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
. "$script_dir/lib.sh"

tmp="$(mktemp -d "${TMPDIR:-/tmp}/family-care-lib-test.XXXXXX")"
trap 'rm -rf -- "$tmp"' EXIT
failures=0
skips=0

fail() { printf 'FAIL %s\n' "$1" >&2; failures=$((failures + 1)); }
pass() { printf 'PASS %s\n' "$1"; }
skip() { printf 'SKIP %s\n' "$1"; skips=$((skips + 1)); }
expect_load_failure() {
  local label="$1" file="$2" output="$tmp/output"
  if ( . "$script_dir/lib.sh"; load_secrets "$file" ) >"$output" 2>&1; then
    fail "$label was accepted"
  else
    pass "$label rejected"
  fi
}
expect_failure_status_without_errexit() {
  local label="$1" file="$2"
  if ( set +e; . "$script_dir/lib.sh"; load_secrets "$file" >/dev/null 2>&1; [[ $? -ne 0 ]] ); then
    pass "$label returns nonzero without set -e"
  else
    fail "$label returned success without set -e"
  fi
}

# Valid raw values, including shell metacharacters, remain literal and are
# exported without evaluating them.
marker="$tmp/should-not-exist"
valid="$tmp/valid.env"
printf '%s\n' \
  'PGHOST=localhost' \
  'PGPORT=15432' \
  'PGUSER=postgres' \
  'PGDATABASE=postgres' \
  'POWERSYNC_ROLE_PASSWORD=fake $(touch '"$marker"') # literal' \
  'BACKUP_S3_ENDPOINT=https://example.invalid/path?a=b' \
  >"$valid"
chmod 600 "$valid"
# Git Bash on Windows reports mode 644 even after chmod 600. The real parser
# tests run on Linux/CI; do not disguise that platform limitation as a pass.
mode="$(stat -c '%a' "$valid" 2>/dev/null || stat -f '%Lp' "$valid" 2>/dev/null || true)"
if [[ "$mode" != 600 && "$mode" != 400 ]]; then
  printf 'SKIP lib.sh parser tests: platform cannot enforce chmod 600 (reported mode %s); tests NOT run\n' "${mode:-unknown}"
  exit 77
fi
if ( . "$script_dir/lib.sh"; load_secrets "$valid" >/dev/null 2>&1; \
     [[ "$PGHOST" == localhost && "$POWERSYNC_ROLE_PASSWORD" == 'fake $(touch '"$marker"') # literal' ]] && \
     [[ "$BACKUP_S3_ENDPOINT" == 'https://example.invalid/path?a=b' ]] && \
     [[ -z "${BASH_ENV:-}" ]] ); then
  pass 'literal KEY=VALUE parsing and export'
else
  fail 'literal KEY=VALUE parsing and export'
fi
[[ ! -e "$marker" ]] && pass 'shell metacharacters were not executed' || fail 'shell metacharacters were executed'

printf '%s\n' 'PGHOST=localhost' 'BASH_ENV=/tmp/attacker-controlled' >"$tmp/unknown.env"
chmod 600 "$tmp/unknown.env"
expect_load_failure 'unknown environment variable' "$tmp/unknown.env"
printf '%s\n' 'export PGHOST=localhost' >"$tmp/export.env"
chmod 600 "$tmp/export.env"
expect_load_failure 'shell export syntax' "$tmp/export.env"
printf '%s\n' 'PGHOST =localhost' >"$tmp/spaces.env"
chmod 600 "$tmp/spaces.env"
expect_load_failure 'whitespace around equals' "$tmp/spaces.env"
printf '%s\n' 'PGHOST=one' 'PGHOST=two' >"$tmp/duplicate.env"
chmod 600 "$tmp/duplicate.env"
expect_load_failure 'duplicate key' "$tmp/duplicate.env"
printf '%s\n' 'PGHOST=localhost' 'not an assignment' >"$tmp/malformed.env"
chmod 600 "$tmp/malformed.env"
expect_load_failure 'malformed line' "$tmp/malformed.env"
expect_failure_status_without_errexit 'malformed line' "$tmp/malformed.env"
printf '%s\n' 'PGHOST=after' 'UNKNOWN_KEY=value' >"$tmp/partial.env"
chmod 600 "$tmp/partial.env"
if ( set +e; . "$script_dir/lib.sh"; PGHOST=before; export PGHOST; load_secrets "$tmp/partial.env" >/dev/null 2>&1; status=$?; [[ "$status" -ne 0 && "$PGHOST" == before ]] ); then
  pass 'failed load does not partially export values'
else
  fail 'failed load partially exported values'
fi

# Error output must not echo a secret value.
secret='fake-secret-value-that-must-not-be-printed'
printf '%s\n' "POWERSYNC_ROLE_PASSWORD=$secret" 'UNKNOWN_KEY=value' >"$tmp/no-echo.env"
chmod 600 "$tmp/no-echo.env"
expect_load_failure 'unknown key after secret' "$tmp/no-echo.env"
if grep -qF "$secret" "$tmp/output"; then fail 'error output leaked a secret'; else pass 'error output does not echo secrets'; fi

# A symlink is not accepted as a secrets file, even when its target is 0600.
ln -s "$valid" "$tmp/link.env"
expect_load_failure 'symlink secrets file' "$tmp/link.env"

# Permission enforcement is testable on POSIX; Git Bash cannot reliably set
# Unix mode bits, so report that platform limitation instead of false failing.
if chmod 644 "$tmp/valid.env" 2>/dev/null && [[ "$(stat -c '%a' "$tmp/valid.env" 2>/dev/null || true)" == 644 ]]; then
  expect_load_failure 'group/other-readable secrets file' "$tmp/valid.env"
  expect_failure_status_without_errexit 'group/other-readable secrets file' "$tmp/valid.env"
else
  skip 'permission-bits test on this platform; rejection path NOT run'
fi

if [[ "$failures" -ne 0 ]]; then
  printf 'lib.sh tests failed: %d\n' "$failures" >&2
  exit 1
elif [[ "$skips" -ne 0 ]]; then
  printf 'lib.sh tests incomplete: %d skipped; overall result is NOT a pass\n' "$skips"
  exit 77
else
  printf 'lib.sh tests passed\n'
fi

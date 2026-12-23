#!/usr/bin/env bash
# Orchestration tests for migrate.sh using a fake psql; no database or network.
set -euo pipefail
script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/family-care-migrate-test.XXXXXX")"
trap 'rm -rf -- "$tmp"' EXIT
mkdir -p "$tmp/bin" "$tmp/migrations"
printf 'select 1;\n' >"$tmp/migrations/20260101000000_one.sql"
printf 'select 2;\n' >"$tmp/migrations/20260102000000_two.sql"
printf 'select 3;\n' >"$tmp/migrations/20260103000000_three.sql"
printf '%s\n' 'PGHOST=localhost' 'PGPORT=5432' 'PGUSER=postgres' 'PGDATABASE=postgres' 'PGPASSWORD=fake-test-password' >"$tmp/secrets.env"
chmod 600 "$tmp/secrets.env"
mode="$(stat -c '%a' "$tmp/secrets.env" 2>/dev/null || stat -f '%Lp' "$tmp/secrets.env" 2>/dev/null || true)"
if [[ "$mode" != 600 && "$mode" != 400 ]]; then
  printf 'SKIP migrate.sh tests: platform cannot enforce chmod 600 (reported mode %s); tests NOT run\n' "${mode:-unknown}"
  exit 77
fi

cat >"$tmp/bin/psql" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "$*" >>"$FAKE_LOG"
case "$*" in
  *to_regclass*) printf '%s\n' "${FAKE_HISTORY_EXISTS:-f}"; exit 0 ;;
  *'select version, checksum'*) cat "$FAKE_HISTORY"; exit 0 ;;
esac
exit 0
EOF
chmod +x "$tmp/bin/psql"
: >"$tmp/history"
: >"$tmp/log"
failures=0
skips=0
pass() { printf 'PASS %s\n' "$1"; }
fail() { printf 'FAIL %s\n' "$1" >&2; failures=$((failures + 1)); }
skip() { printf 'SKIP %s\n' "$1"; skips=$((skips + 1)); }
run_migrate() {
  local output="$1"; shift
  PATH="$tmp/bin:$PATH" FAKE_LOG="$tmp/log" FAKE_HISTORY="$tmp/history" \
    FAKE_HISTORY_EXISTS="${FAKE_HISTORY_EXISTS:-f}" \
    bash "$script_dir/migrate.sh" --migrations-dir "$tmp/migrations" --secrets-file "$tmp/secrets.env" "$@" >"$output" 2>&1
}

# Default is a plan and does not issue any mutation command.
if run_migrate "$tmp/plan.out" && grep -q 'PLAN ONLY' "$tmp/plan.out" && \
   grep -q 'pending  20260101000000_one.sql' "$tmp/plan.out" && \
   ! grep -q 'create schema' "$tmp/log"; then
  pass 'default read-only plan'
else
  fail 'default read-only plan'
fi

# Apply uses a transaction and records each file/hash through psql variables.
: >"$tmp/log"
if run_migrate "$tmp/apply.out" --apply && \
   grep -q 'create schema if not exists selfhosted' "$tmp/log" && \
   grep -q -- '--single-transaction' "$tmp/log" && \
   grep -q -- '--file .*/20260101000000_one.sql' "$tmp/log" && \
   grep -q 'insert into selfhosted.migration_history' "$tmp/log"; then
  pass 'apply transaction and history wiring'
else
  fail 'apply transaction and history wiring'
fi

# Existing history skips an unchanged file and refuses a changed applied file.
one_sum="$(sha256sum "$tmp/migrations/20260101000000_one.sql" | awk '{print $1}')"
printf '20260101000000_one.sql|%s\n' "$one_sum" >"$tmp/history"
: >"$tmp/log"
if FAKE_HISTORY_EXISTS=t run_migrate "$tmp/repeat.out" && \
   grep -q 'applied  20260101000000_one.sql' "$tmp/repeat.out" && \
   grep -q 'pending  20260102000000_two.sql' "$tmp/repeat.out"; then
  pass 'unchanged history is skipped'
else
  fail 'unchanged history is skipped'
fi
printf '20260101000000_one.sql|%s\n' '0000000000000000000000000000000000000000000000000000000000000000' >"$tmp/history"
if FAKE_HISTORY_EXISTS=t run_migrate "$tmp/changed.out"; then
  fail 'changed applied migration was accepted'
else
  pass 'changed applied migration refused'
fi

# Adoption marks only the attested prefix and applies later files.
: >"$tmp/history"
: >"$tmp/log"
if run_migrate "$tmp/adopt.out" --apply --adopt-through 20260102000000_two.sql --yes && \
   grep -q 'adopt    20260101000000_one.sql' "$tmp/adopt.out" && \
   grep -q 'adopt    20260102000000_two.sql' "$tmp/adopt.out" && \
   grep -q 'pending  20260103000000_three.sql' "$tmp/adopt.out" && \
   ! grep -q -- '--file .*/20260101000000_one.sql' "$tmp/log" && \
   grep -q -- '--file .*/20260103000000_three.sql' "$tmp/log"; then
  pass 'explicit pre-history adoption boundary'
else
  fail 'explicit pre-history adoption boundary'
fi
if run_migrate "$tmp/adopt-no-yes.out" --apply --adopt-through 20260102000000_two.sql; then
  fail 'adoption without --yes was accepted'
else
  pass 'adoption requires explicit --yes'
fi

# A symlinked migration must be refused rather than silently omitted, and an
# --apply refusal must not create the history table before validation finishes.
ln -s "$tmp/migrations/20260101000000_one.sql" "$tmp/migrations/20260104000000_link.sql" 2>/dev/null || true
if [[ -L "$tmp/migrations/20260104000000_link.sql" ]]; then
  : >"$tmp/log"
  if run_migrate "$tmp/symlink.out" --apply; then
    fail 'symlinked migration was accepted'
  elif grep -q 'create schema' "$tmp/log"; then
    fail 'refused symlinked apply created migration history before validation'
  else
    pass 'symlinked migration refused before any apply write'
  fi
  rm -f "$tmp/migrations/20260104000000_link.sql"
else
  skip 'symlink migration case on this platform; refusal path NOT run'
fi

if [[ "$failures" -ne 0 ]]; then
  printf 'migrate.sh tests failed: %d\n' "$failures" >&2
  exit 1
elif [[ "$skips" -ne 0 ]]; then
  printf 'migrate.sh tests incomplete: %d skipped; overall result is NOT a pass\n' "$skips"
  exit 77
else
  printf 'migrate.sh tests passed\n'
fi

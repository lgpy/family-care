#!/usr/bin/env bash
# Family Care self-hosted Slice 1 — local static verification.
#
#   verify-local.sh --static   (default; no Docker needed)
#   verify-local.sh --self-test (failure injection; proves checks can fail)
#   verify-local.sh --full      (prints the manual checklist pointer only)
#
# Exit 0 means the requested static checks passed. It NEVER proves a deployment
# works. Live evidence and the remaining public-DNS/TLS checks are in README.md
# and artifacts/swarm/self-host-simplification/docker-verification.md.
set -euo pipefail

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
repo_root="$(cd -- "$script_dir/../.." && pwd)"
mode="static"
case "${1:-}" in
  --full)      mode="full" ;;
  --self-test) mode="self-test" ;;
  --static|'') mode="static" ;;
  *)           printf 'unknown mode: %s\n' "$1" >&2; exit 2 ;;
esac

if [[ "$mode" == "full" ]]; then
  cat <<'EOF'
--full is a DELIBERATE operator action, not something this script automates.
Use the verification sequence and restore-test log in ops/selfhosted/README.md.
Record each result there. This script does not execute or imply execution of
any Docker, migration, emulator, backup, SMTP, or remote-deployment step.
EOF
  exit 0
fi

if command -v python >/dev/null 2>&1; then
  PYTHON=python
elif command -v python3 >/dev/null 2>&1; then
  PYTHON=python3
else
  printf 'Python 3 is required for YAML/JSON static checks\n' >&2
  exit 1
fi

log()  { printf '%s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*" >&2; }
pass() { printf 'PASS %s\n' "$*"; }
fail() { printf 'FAIL %s\n' "$*" >&2; FAILED=1; }
FAILED=0

check_files_present() {
  local dir="$1" f
  local required=(
    "docker-compose.yml" ".env.example" ".gitignore" "Caddyfile" "README.md"
    "backup.sh" "restore.sh" "verify-local.sh" "copy-sync-config.sh" "lib.sh"
    "secrets.env.example" "powersync/service.yaml" "powersync/service.local.yaml"
    "sql/01-replication-role.sql" "sql/02-bucket-storage.sql" "sql/03-restore-post.sql"
    "utils/generate-env.sh" "utils/generate-keys.js" "utils/generate-keys.test.js" "utils/README.md"
    "volumes/SHA256SUMS" "volumes/api/envoy/docker-entrypoint.sh"
  )
  for f in "${required[@]}"; do
    [[ -f "$dir/$f" ]] || { printf 'missing: %s\n' "$f" >&2; return 1; }
  done
}

check_yaml() {
  local dir="$1" y
  local loader='
import sys, yaml
class L(yaml.SafeLoader): pass
def _u(loader, suffix, node):
    if isinstance(node, yaml.ScalarNode): return loader.construct_scalar(node)
    if isinstance(node, yaml.SequenceNode): return loader.construct_sequence(node)
    return loader.construct_mapping(node)
L.add_multi_constructor("!", _u)
for p in sys.argv[1:]:
    with open(p, encoding="utf-8") as fh: yaml.load(fh, Loader=L)
'
  for y in docker-compose.yml powersync/service.yaml powersync/service.local.yaml; do
    "$PYTHON" -c "$loader" "$dir/$y" 2>/dev/null || {
      printf 'YAML does not parse: %s\n' "$y" >&2; return 1;
    }
  done
  if [[ -f "$dir/powersync/sync-config.yaml" ]]; then
    "$PYTHON" -c "$loader" "$dir/powersync/sync-config.yaml" 2>/dev/null || {
      printf 'YAML does not parse: powersync/sync-config.yaml\n' >&2; return 1;
    }
  fi
}

check_shell_syntax() {
  local dir="$1" s
  for s in backup.sh restore.sh verify-local.sh copy-sync-config.sh lib.sh utils/generate-env.sh; do
    bash -n "$dir/$s" 2>/dev/null || { printf 'shell syntax error: %s\n' "$s" >&2; return 1; }
  done
  sh -n "$dir/utils/generate-env.sh" 2>/dev/null || {
    printf 'POSIX sh syntax error: utils/generate-env.sh\n' >&2; return 1;
  }
  if command -v node >/dev/null 2>&1; then
    node --check "$dir/utils/generate-keys.js" 2>/dev/null || {
      printf 'JavaScript syntax error: utils/generate-keys.js\n' >&2; return 1;
    }
    node --check "$dir/utils/generate-keys.test.js" 2>/dev/null || {
      printf 'JavaScript syntax error: utils/generate-keys.test.js\n' >&2; return 1;
    }
  else
    printf 'node unavailable; JS syntax check skipped (Docker fallback remains available)\n' >&2
  fi
}

check_generator_tests() {
  local dir="$1"
  if command -v node >/dev/null 2>&1; then
    (cd "$dir" && node --test utils/generate-keys.test.js >/dev/null 2>&1) || {
      printf 'generator unit tests failed (including JWKS shape/signature checks)\n' >&2
      return 1
    }
  else
    printf 'node unavailable; generator unit tests skipped\n' >&2
  fi
}

check_env_keys() {
  local dir="$1" ref missing=0
  while IFS= read -r ref; do
    [[ -n "$ref" ]] || continue
    if ! grep -q "^${ref}=" "$dir/.env.example" 2>/dev/null; then
      printf 'compose variable missing from .env.example: %s\n' "$ref" >&2
      missing=1
    fi
  done < <(grep -oE '\$\{[A-Za-z_][A-Za-z0-9_]*' "$dir/docker-compose.yml" | sed 's/^\${//' | sort -u)
  for ref in SUPABASE_PUBLISHABLE_KEY SUPABASE_SECRET_KEY JWT_KEYS JWT_JWKS \
             PS_POWERSYNC_ROLE_PASSWORD PS_POWERSYNC_STORAGE_PASSWORD \
             PS_POWERSYNC_JWKS_URI POWERSYNC_SERVICE_CONFIG; do
    grep -q "^${ref}=" "$dir/.env.example" 2>/dev/null || {
      printf 'generator key missing from .env.example: %s\n' "$ref" >&2; missing=1;
    }
  done
  [[ "$missing" -eq 0 ]]
}

check_manifest() {
  local dir="$1"
  (cd "$dir" && sha256sum -c volumes/SHA256SUMS >/dev/null) 2>/dev/null || {
    printf 'checksum manifest mismatch; run sha256sum -c volumes/SHA256SUMS for details\n' >&2
    return 1
  }
}

check_sync_copy() {
  local dir="$1"
  grep -qF 'backend/powersync/check-sync-tests.sh' "$dir/copy-sync-config.sh" 2>/dev/null || {
    printf 'sync copy lost the drift check\n' >&2
    return 1
  }
  grep -qF 'chmod 0644 "$target_file"' "$dir/copy-sync-config.sh" 2>/dev/null || {
    printf 'sync copy does not enforce container-readable permissions\n' >&2
    return 1
  }
}

# Derive real environment values at scan time; never hardcode them here.
derive_real_markers() {
  local root="$1" env_file line value
  for env_file in "$root"/android/environments/*.properties; do
    [[ -f "$env_file" ]] || continue
    while IFS= read -r line; do
      case "$line" in ''|\#*) continue ;; esac
      value="${line#*=}"
      [[ -n "$value" && "$value" != *CHANGE_ME* && ${#value} -ge 8 ]] && printf '%s\n' "$value"
    done < "$env_file"
  done
  if [[ -f "$root/android/app/google-services.json" ]]; then
    "$PYTHON" -c '
import json, sys
with open(sys.argv[1]) as fh: data = json.load(fh)
pi = data.get("project_info", {})
for k in ("project_id", "project_number", "storage_bucket"):
    v = pi.get(k)
    if v: print(v)
for client in data.get("client", []):
    for api_key in client.get("api_key", []):
        ck = api_key.get("current_key")
        if ck: print(ck)
' "$root/android/app/google-services.json" 2>/dev/null
  fi
}

check_no_leaks() {
  local dir="$1" root="$2" m count=0 found=0
  while IFS= read -r m; do
    [[ -n "$m" ]] || continue
    count=$((count + 1))
    # Patterns arrive on stdin, never in grep's argv.
    if printf '%s\n' "$m" | grep -rqF \
         --exclude='verify-local.sh' --exclude='.env' --exclude='.env.old' \
         --exclude='secrets.env' --exclude-dir='backups' --exclude-dir='scratch' \
         -f - "$dir" 2>/dev/null; then
      printf 'leaked real environment value (length %d) found in templates\n' "${#m}" >&2
      found=1
    fi
  done < <(derive_real_markers "$root")
  [[ "$count" -eq 0 ]] && { printf 'no environment files to derive markers from\n' >&2; return 0; }
  printf '%d markers checked\n' "$count" >&2
  [[ "$found" -eq 0 ]]
}

check_no_credential_argv() {
  local dir="$1" hit=0 p
  local targets=(
    "$dir/backup.sh" "$dir/restore.sh" "$dir/sql/01-replication-role.sql"
    "$dir/sql/02-bucket-storage.sql" "$dir/sql/03-restore-post.sql"
    "$dir/utils/generate-env.sh" "$dir/utils/generate-keys.js"
    "$dir/volumes/api/envoy/docker-entrypoint.sh"
  )
  local patterns=(
    '--db-url' '--target-db-url' '--powersync-password' '--storage-password'
    '--dbname=' '--password' 'SELFHOSTED_DB_URL' 'SELFHOSTED_RESTORE_TARGET_DB_URL'
    '-hmac' 'process.argv'
  )
  for p in "${patterns[@]}"; do
    if grep -qF -- "$p" "${targets[@]}" 2>/dev/null; then
      printf 'credential-bearing argv pattern found: %s\n' "$p" >&2
      hit=1
    fi
  done
  if grep -qE -- '--variable[[:space:]]+[a-z_]*(password|secret|token|key)' "${targets[@]}" 2>/dev/null; then
    printf 'psql --variable carrying a secret found\n' >&2; hit=1
  fi
  if grep -qE -- '-e[[:space:]]+[A-Za-z_]*(PASSWORD|SECRET|TOKEN|KEY)=' "$dir/utils/generate-env.sh" 2>/dev/null; then
    printf 'secret environment assignment in Docker argv found\n' >&2; hit=1
  fi
  if grep -nE '^[[:space:]]*sed[[:space:]]' "$dir/volumes/api/envoy/docker-entrypoint.sh" 2>/dev/null | grep -q .; then
    printf 'active sed substitution in Envoy entrypoint can expose keys in argv\n' >&2
    hit=1
  fi
  local service
  for service in "$dir/powersync/service.yaml" "$dir/powersync/service.local.yaml"; do
    if grep -nE '://[^/[:space:]]+:[^@[:space:]]+@' "$service" 2>/dev/null \
         | grep -vE '^[0-9]+:[[:space:]]*#' | grep -q .; then
      printf 'password embedded in a URI in %s\n' "${service##*/}" >&2
      hit=1
    fi
  done
  [[ "$hit" -eq 0 ]]
}

check_no_hardcoded_secrets() {
  local dir="$1"
  if grep -rqiE '(password|secret|key)=[A-Za-z0-9+/]{32,}' \
       --include='*.sh' --include='*.js' --include='*.yml' --include='*.yaml' \
       --include='.env.example' --include='Caddyfile' \
       "$dir/utils" "$dir/powersync" "$dir/docker-compose.yml" "$dir/.env.example" "$dir/Caddyfile" 2>/dev/null; then
    printf 'possible hardcoded secret in a script/config file\n' >&2
    return 1
  fi
}

check_push_not_configured() {
  local dir="$1" hit=0
  if grep -qE '^[[:space:]]+[a-z_-]*functions[a-z_-]*:' "$dir/docker-compose.yml" 2>/dev/null; then
    printf 'compose defines a functions service\n' >&2; hit=1
  fi
  if grep -qE '^edge-runtime:' "$dir/docker-compose.yml" 2>/dev/null; then
    printf 'compose defines edge-runtime service\n' >&2; hit=1
  fi
  if grep -qE '^(FCM_SERVICE_ACCOUNT_JSON|ESCALATION_CRON_SECRET)=' "$dir/.env.example" 2>/dev/null; then
    printf '.env.example assigns FCM/cron secrets\n' >&2; hit=1
  fi
  grep -q 'NOT CONFIGURED' "$dir/.env.example" 2>/dev/null || {
    printf '.env.example missing NOT CONFIGURED statement\n' >&2; hit=1;
  }
  grep -qi 'sign-off recorded\|signoff recorded' "$dir/README.md" 2>/dev/null || {
    printf 'README.md missing recorded push-less sign-off\n' >&2; hit=1;
  }
  [[ "$hit" -eq 0 ]]
}

check_sql_hygiene() {
  local dir="$1" hit=0
  grep -q 'single-transaction' "$dir/sql/02-bucket-storage.sql" 2>/dev/null || {
    printf '02 missing no-transaction doc\n' >&2; hit=1;
  }
  grep -q 'pg_publication' "$dir/sql/01-replication-role.sql" 2>/dev/null || {
    printf '01 missing publication guard\n' >&2; hit=1;
  }
  grep -qF 'alter database powersync_bucket owner to current_user;' "$dir/sql/02-bucket-storage.sql" 2>/dev/null || {
    printf '02 missing administrator-ownership assertion\n' >&2; hit=1;
  }
  grep -qF 'grant connect, create on database powersync_bucket to powersync_storage;' "$dir/sql/02-bucket-storage.sql" 2>/dev/null || {
    printf '02 missing least-privilege bucket grant\n' >&2; hit=1;
  }
  if grep -qE '^[[:space:]]*#' "$dir"/sql/*.sql 2>/dev/null; then
    printf 'stray # comment in SQL files\n' >&2; hit=1
  fi
  [[ "$hit" -eq 0 ]]
}

check_unverified_markers() {
  local dir="$1" f hit=0
  # Only genuinely unresolved claims need markers; verified local files do not.
  for f in docker-compose.yml .env.example Caddyfile powersync/service.yaml README.md; do
    grep -qi 'UNVERIFIED' "$dir/$f" 2>/dev/null || {
      printf 'no UNVERIFIED marker for remaining limits in %s\n' "$f" >&2; hit=1;
    }
  done
  grep -qE '^[[:space:]]*block_local_jwks:[[:space:]]*true' "$dir/powersync/service.yaml" 2>/dev/null || {
    printf 'production PowerSync config must block local JWKS\n' >&2; hit=1;
  }
  grep -qE '^[[:space:]]*block_local_jwks:[[:space:]]*false' "$dir/powersync/service.local.yaml" 2>/dev/null || {
    printf 'local PowerSync config must explicitly allow local JWKS\n' >&2; hit=1;
  }
  grep -qi 'never use' "$dir/powersync/service.local.yaml" 2>/dev/null || {
    printf 'local PowerSync config lacks a never-use warning\n' >&2; hit=1;
  }
  [[ "$hit" -eq 0 ]]
}

run_check() {
  local name="$1" out
  shift
  if out=$("$@" 2>&1); then
    pass "$name${out:+ — $out}"
  else
    fail "$name: $out"
  fi
  return 0
}

run_self_test() {
  local fault_count=0 caught=0
  SELF_TEST_TMP="$(mktemp -d "${TMPDIR:-/tmp}/selfhosted-selftest.XXXXXX")"
  trap 'rm -rf -- "$SELF_TEST_TMP"' EXIT
  local tmp="$SELF_TEST_TMP"
  cp -r "$script_dir/." "$tmp/"
  rm -f "$tmp/.env" "$tmp/.env.old" "$tmp/secrets.env" "$tmp/docker-compose.yml.old"
  rm -rf "$tmp/backups" "$tmp/scratch"
  printf '%s\n' '=== failure-injection self-test ==='

  expect_failure() {
    local label="$1"; shift
    if "$@" >/dev/null 2>&1; then
      printf 'FAIL self-test: %s NOT detected\n' "$label" >&2
      fault_count=$((fault_count + 1))
    else
      printf 'PASS self-test: %s detected\n' "$label"
      caught=$((caught + 1))
    fi
  }

  local fake_marker='FAKE_leaked_publishable_key_12345678'
  printf 'supabase.publishableKey=%s\n' "$fake_marker" >> "$tmp/.env.example"
  mkdir -p "$tmp/fake-root/android/environments"
  printf 'supabase.publishableKey=%s\n' "$fake_marker" > "$tmp/fake-root/android/environments/fake.properties"
  expect_failure 'injected leak' check_no_leaks "$tmp" "$tmp/fake-root"
  rm -rf "$tmp/fake-root"
  cp "$script_dir/.env.example" "$tmp/.env.example"

  printf 'bad: [unclosed\n' >> "$tmp/docker-compose.yml"
  expect_failure 'injected YAML error' check_yaml "$tmp"
  cp "$script_dir/docker-compose.yml" "$tmp/docker-compose.yml"

  printf 'pg_dump --dbname="postgresql://u:pass@host/db"\n' >> "$tmp/backup.sh"
  expect_failure 'injected credential argv' check_no_credential_argv "$tmp"
  cp "$script_dir/backup.sh" "$tmp/backup.sh"

  printf '  uri: postgresql://user:secretpass@db:5432/db\n' >> "$tmp/powersync/service.yaml"
  expect_failure 'production password-in-URI' check_no_credential_argv "$tmp"
  cp "$script_dir/powersync/service.yaml" "$tmp/powersync/service.yaml"

  printf '  uri: postgresql://user:secretpass@db:5432/db\n' >> "$tmp/powersync/service.local.yaml"
  expect_failure 'local password-in-URI' check_no_credential_argv "$tmp"
  cp "$script_dir/powersync/service.local.yaml" "$tmp/powersync/service.local.yaml"

  sed -i 's/UNVERIFIED/VERIFIED/g; s/Unverified/Verified/g; s/unverified/verified/g' "$tmp/README.md"
  expect_failure 'removed UNVERIFIED markers' check_unverified_markers "$tmp"
  cp "$script_dir/README.md" "$tmp/README.md"

  printf '\nconst leaked = process.argv[1];\n' >> "$tmp/utils/generate-keys.js"
  expect_failure 'generator secret-argv regression' check_no_credential_argv "$tmp"
  cp "$script_dir/utils/generate-keys.js" "$tmp/utils/generate-keys.js"

  sed -i 's/JSON.stringify({ keys: \[publicEcKey, octKey\] })/JSON.stringify([publicEcKey, octKey])/' "$tmp/utils/generate-keys.js"
  expect_failure 'JWKS envelope regression' check_generator_tests "$tmp"
  cp "$script_dir/utils/generate-keys.js" "$tmp/utils/generate-keys.js"

  sed -i '/^PGRST_DB_SCHEMAS=/d' "$tmp/.env.example"
  expect_failure 'missing compose env key' check_env_keys "$tmp"
  cp "$script_dir/.env.example" "$tmp/.env.example"

  sed -i '/chmod 0644/d' "$tmp/copy-sync-config.sh"
  expect_failure 'container-unreadable sync config regression' check_sync_copy "$tmp"
  cp "$script_dir/copy-sync-config.sh" "$tmp/copy-sync-config.sh"

  printf '%s\n' 'sed -e "s|${ANON_KEY}|${ANON_KEY}|g"' >> "$tmp/volumes/api/envoy/docker-entrypoint.sh"
  expect_failure 'Envoy secret-argv regression' check_no_credential_argv "$tmp"
  cp "$script_dir/volumes/api/envoy/docker-entrypoint.sh" "$tmp/volumes/api/envoy/docker-entrypoint.sh"

  printf '\n// checksum fault\n' >> "$tmp/utils/generate-keys.js"
  expect_failure 'checksum manifest mismatch' check_manifest "$tmp"
  cp "$script_dir/utils/generate-keys.js" "$tmp/utils/generate-keys.js"

  local control_fail=0
  local check
  for check in check_files_present check_yaml check_shell_syntax check_generator_tests check_env_keys check_manifest check_sync_copy \
               check_no_credential_argv check_no_hardcoded_secrets check_push_not_configured \
               check_sql_hygiene check_unverified_markers; do
    "$check" "$tmp" >/dev/null 2>&1 || {
      printf 'FAIL self-test control: %s on clean set\n' "$check" >&2
      control_fail=1
    }
  done
  check_no_leaks "$tmp" "$repo_root" >/dev/null 2>&1 || {
    printf 'FAIL self-test control: check_no_leaks on clean set\n' >&2
    control_fail=1
  }
  if [[ "$control_fail" -eq 0 ]]; then
    printf 'PASS self-test: clean file set passes all checks (no false positives)\n'
    caught=$((caught + 1))
  else
    fault_count=$((fault_count + 1))
  fi

  printf '%s\n' "=== self-test: $caught passed, $fault_count failed ==="
  [[ "$fault_count" -eq 0 ]]
}

run_static() {
  local target_dir="$1"
  log "static verification of $target_dir"
  run_check 'required files' check_files_present "$target_dir"
  run_check 'YAML parses' check_yaml "$target_dir"
  run_check 'shell/JS syntax' check_shell_syntax "$target_dir"
  run_check 'generator crypto/JWKS unit tests' check_generator_tests "$target_dir"
  run_check 'compose/env key wiring' check_env_keys "$target_dir"
  run_check 'official-file and generator checksums' check_manifest "$target_dir"
  run_check 'sync drift check and container-readable copy' check_sync_copy "$target_dir"
  run_check 'no real environment values leaked' check_no_leaks "$target_dir" "$repo_root"
  run_check 'no credential-bearing argv or password URIs' check_no_credential_argv "$target_dir"
  run_check 'no hardcoded secret patterns' check_no_hardcoded_secrets "$target_dir"
  run_check 'push explicitly NOT CONFIGURED' check_push_not_configured "$target_dir"
  run_check 'SQL hygiene and bucket least privilege' check_sql_hygiene "$target_dir"
  run_check 'honest UNVERIFIED limits and safe JWKS profiles' check_unverified_markers "$target_dir"
  echo
  if [[ "$FAILED" -eq 0 ]]; then
    log 'static checks passed: internal consistency only, not deployment proof.'
    log 'See README.md for live evidence and remaining public-DNS/TLS/production checks.'
    return 0
  fi
  log 'static checks FAILED — fix before anything else'
  return 1
}

case "$mode" in
  self-test) run_self_test ;;
  static)    run_static "$script_dir" ;;
esac

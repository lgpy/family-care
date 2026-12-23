#!/usr/bin/env bash
# Family Care self-hosted Slice 1 — local static verification.
#
#   verify-local.sh --static   (default; no Docker needed)
#   verify-local.sh --self-test (failure injection; proves checks can fail)
#   verify-local.sh --full      (prints the manual checklist pointer; NO checks run, exit 2)
#
# Exit 0 means every requested static check ran and passed; exit 77 means one
# or more platform-dependent checks were SKIPPED and the result is incomplete,
# never a pass. Neither status proves a deployment works. Live evidence and the
# remaining public-DNS/TLS checks are in README.md and
# artifacts/swarm/self-host-simplification/docker-verification.md.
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
NO CHECKS RUN: --full is a DELIBERATE operator action, not something this
script automates. Use the verification sequence and restore-test log in
ops/selfhosted/README.md and record each result there. This script does not
execute or imply execution of any Docker, migration, emulator, backup, SMTP,
or remote-deployment step. Exit status 2 means no verification was performed.
EOF
  exit 2
fi

if command -v python >/dev/null 2>&1; then
  PYTHON=python
elif command -v python3 >/dev/null 2>&1; then
  PYTHON=python3
else
  printf 'Python 3 is required for YAML/JSON static checks\n' >&2
  exit 1
fi
if ! "$PYTHON" -c 'import yaml' >/dev/null 2>&1; then
  printf 'PyYAML is required for YAML static checks. Install it with: %s -m pip install --user PyYAML\n' "$PYTHON" >&2
  exit 1
fi

log()  { printf '%s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*" >&2; }
pass() { printf 'PASS %s\n' "$*"; }
fail() { printf 'FAIL %s\n' "$*" >&2; FAILED=1; }
skip() { printf 'SKIP %s\n' "$*"; SKIPPED=$((SKIPPED + 1)); }
FAILED=0
SKIPPED=0

check_files_present() {
  local dir="$1" f
  local required=(
    "docker-compose.yml" ".env.example" ".gitignore" ".gitattributes" "Caddyfile" "README.md"
    "backup.sh" "restore.sh" "verify-local.sh" "copy-sync-config.sh" "lib.sh" "lib-test.sh"
    "migrate.sh" "migrate-test.sh" "filter_roles.py" "filter_roles_test.py"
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
  for s in backup.sh restore.sh verify-local.sh copy-sync-config.sh lib.sh lib-test.sh migrate.sh migrate-test.sh utils/generate-env.sh; do
    bash -n "$dir/$s" 2>/dev/null || { printf 'shell syntax error: %s\n' "$s" >&2; return 1; }
  done
  sh -n "$dir/utils/generate-env.sh" 2>/dev/null || {
    printf 'POSIX sh syntax error: utils/generate-env.sh\n' >&2; return 1;
  }
  local py
  for py in filter_roles.py filter_roles_test.py; do
    "$PYTHON" -c 'import sys; compile(open(sys.argv[1], encoding="utf-8").read(), sys.argv[1], "exec")' "$dir/$py" 2>/dev/null || {
      printf 'Python syntax error: %s\n' "$py" >&2; return 1;
    }
  done
  if command -v node >/dev/null 2>&1; then
    node --check "$dir/utils/generate-keys.js" 2>/dev/null || {
      printf 'JavaScript syntax error: utils/generate-keys.js\n' >&2; return 1;
    }
    node --check "$dir/utils/generate-keys.test.js" 2>/dev/null || {
      printf 'JavaScript syntax error: utils/generate-keys.test.js\n' >&2; return 1;
    }
  else
    printf 'node unavailable; JS syntax check NOT run\n' >&2
    return 77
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
    printf 'node unavailable; generator unit tests NOT run\n' >&2
    return 77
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
  local dir="$1" f
  local required=(
    docker-compose.yml Caddyfile .env.example secrets.env.example .gitattributes
    powersync/service.yaml powersync/service.local.yaml
    sql/01-replication-role.sql sql/02-bucket-storage.sql sql/03-restore-post.sql
    backup.sh restore.sh lib.sh lib-test.sh migrate.sh migrate-test.sh filter_roles.py filter_roles_test.py copy-sync-config.sh verify-local.sh
  )
  for f in "${required[@]}"; do
    grep -qF "*$f" "$dir/volumes/SHA256SUMS" 2>/dev/null || {
      printf 'security-critical file missing from checksum manifest: %s\n' "$f" >&2
      return 1
    }
  done
  (cd "$dir" && sha256sum -c volumes/SHA256SUMS >/dev/null) 2>/dev/null || {
    printf 'checksum manifest mismatch; run sha256sum -c volumes/SHA256SUMS for details\n' >&2
    return 1
  }
  # A manifest generated over CRLF can pass on Windows and fail after Git's
  # text normalization on Linux. Reject that state even if hashes were
  # regenerated, and require the local checkout contract as well.
  "$PYTHON" -c '
from pathlib import Path
import sys
root = Path(sys.argv[1])
errors = []
attributes = (root / ".gitattributes").read_text(encoding="utf-8")
if "* text=auto eol=lf" not in attributes:
    errors.append("ops/selfhosted/.gitattributes must contain: * text=auto eol=lf")
for line in (root / "volumes/SHA256SUMS").read_text(encoding="utf-8").splitlines():
    if "*" not in line:
        continue
    name = line.split("*", 1)[1]
    if b"\r\n" in (root / name).read_bytes():
        errors.append("CRLF in manifest-covered file: " + name)
if errors:
    print("\n".join(errors), file=sys.stderr)
    sys.exit(1)
' "$dir" || {
    printf 'line-ending/checkout contract failed; normalize covered files to LF and regenerate the manifest\n' >&2
    return 1
  }
}

check_sync_copy() {
  local dir="$1"
  grep -qF 'backend/powersync/check-sync-tests.sh' "$dir/copy-sync-config.sh" 2>/dev/null || {
    printf 'sync copy lost the drift check\n' >&2
    return 1
  }
  grep -qF 'mandatory drift checker not found' "$dir/copy-sync-config.sh" 2>/dev/null || {
    printf 'sync copy can skip the mandatory drift checker\n' >&2
    return 1
  }
  grep -qF 'refusing non-regular/symlink sync-config target' "$dir/copy-sync-config.sh" 2>/dev/null || {
    printf 'sync copy lacks a non-regular/symlink target guard\n' >&2
    return 1
  }
  grep -qF 'chmod 0644 "$tmp_target"' "$dir/copy-sync-config.sh" 2>/dev/null || {
    printf 'sync copy does not enforce container-readable permissions\n' >&2
    return 1
  }
  grep -qF 'mv -fT -- "$tmp_target" "$target_file"' "$dir/copy-sync-config.sh" 2>/dev/null || {
    printf 'sync copy does not use a same-directory atomic rename\n' >&2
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
  local dir="$1" root="$2" markers count rc
  markers="$(derive_real_markers "$root")"
  count="$(printf '%s\n' "$markers" | sed '/^$/d' | wc -l | tr -d '[:space:]')"
  if [[ "$count" -eq 0 ]]; then
    printf 'no environment markers derived; leak scan NOT run\n' >&2
    return 77
  fi
  # Do not rely on GNU grep --exclude: BusyBox grep rejects those options and
  # an error in an `if` must never become a clean scan. Python is already a
  # required static-check dependency; markers arrive on stdin, never argv.
  if printf '%s\n' "$markers" | "$PYTHON" -c '
import os, sys
root = os.path.abspath(sys.argv[1])
markers = [line.rstrip("\r\n") for line in sys.stdin if line.rstrip("\r\n")]
excluded_files = {".env", ".env.old", "secrets.env"}
excluded_dirs = {"backups", "scratch"}
found = False
errors = []
for base, dirs, files in os.walk(root, followlinks=False):
    dirs[:] = [d for d in dirs if d not in excluded_dirs and not os.path.islink(os.path.join(base, d))]
    for name in files:
        if name in excluded_files:
            continue
        path = os.path.join(base, name)
        if os.path.islink(path):
            continue
        try:
            with open(path, "rb") as fh:
                data = fh.read()
        except OSError as exc:
            errors.append("%s: %s" % (os.path.relpath(path, root), exc.strerror or "read error"))
            continue
        for marker in markers:
            if marker.encode("utf-8") in data:
                print("leaked real environment value (length %d) found in %s" % (len(marker), os.path.relpath(path, root)), file=sys.stderr)
                found = True
for error in errors:
    print("leak scan read error: " + error, file=sys.stderr)
if errors:
    sys.exit(2)
sys.exit(1 if found else 0)
' "$dir"; then
    printf '%d markers checked\n' "$count" >&2
    return 0
  else
    rc=$?
    printf '%d markers checked\n' "$count" >&2
    return "$rc"
  fi
}

check_no_credential_argv() {
  local dir="$1" hit=0 p
  local targets=(
    "$dir/backup.sh" "$dir/restore.sh" "$dir/migrate.sh" "$dir/sql/01-replication-role.sql"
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
  grep -qF 'left join pg_roles r on r.rolname = j.username' "$dir/sql/03-restore-post.sql" 2>/dev/null || {
    printf '03 does not validate cron job owners against pg_roles\n' >&2; hit=1;
  }
  grep -qF "j.username <> 'postgres'" "$dir/sql/03-restore-post.sql" 2>/dev/null || {
    printf '03 does not require the documented postgres cron owner\n' >&2; hit=1;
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

check_loopback_ports() {
  local dir="$1"
  "$PYTHON" - "$dir/docker-compose.yml" <<'PY'
import sys, yaml
with open(sys.argv[1], encoding='utf-8') as fh:
    data = yaml.safe_load(fh)
services = data.get('services', {})
bad = []
for name in ('db', 'api-gw', 'powersync'):
    service = services.get(name)
    if not isinstance(service, dict):
        bad.append(name + ': service missing')
        continue
    for port in service.get('ports', []) or []:
        text = str(port.get('published', '')) if isinstance(port, dict) else str(port)
        if not (text.startswith('127.0.0.1:') or text.startswith('localhost:')):
            bad.append(name + ': non-loopback port ' + text)
if bad:
    print('\n'.join(bad), file=sys.stderr)
    sys.exit(1)
PY
}

check_replication_grants() {
  local dir="$1"
  "$PYTHON" - "$dir" "$repo_root" <<'PY'
from pathlib import Path
import re, sys
root = Path(sys.argv[1])
repo = Path(sys.argv[2])
one = (root / 'sql/01-replication-role.sql').read_text(encoding='utf-8')
three = (root / 'sql/03-restore-post.sql').read_text(encoding='utf-8')
expected = [
    'core.care_circles', 'core.memberships', 'core.profiles', 'core.patients',
    'meds.medications', 'meds.regimens', 'meds.dose_log', 'meds.stock_movements',
    'meds.pill_organizers', 'appointments.appointments', 'info.patient_info',
]
sensitive = [
    'core.invitations', 'core.audit_log', 'core.patient_access_overrides',
    'core.push_devices', 'core.member_removal_unlinks', 'meds.escalations',
    'meds.stock_alerts',
]
errors = []
for table in expected:
    needle = 'grant select on table ' + table + ' to powersync_role;'
    if one.count(needle) != 1:
        errors.append('01 must grant exactly once: ' + table)
    if table not in three:
        errors.append('03 exact publication set missing: ' + table)
for table in sensitive:
    if table not in one:
        errors.append('01 negative privilege check missing: ' + table)
for name, text in (('01', one), ('03', three)):
    if re.search(r'grant\s+select\s+on\s+all\s+tables', text, re.I):
        errors.append(name + ' contains a schema-wide SELECT grant')
    if re.search(r'alter\s+default\s+privileges[^;]*grant\s+select', text, re.I | re.S):
        errors.append(name + ' contains a broad default SELECT grant')
cloud = (repo / 'backend/setup_cloud.py').read_text(encoding='utf-8')
for table in expected:
    if table not in cloud:
        errors.append('setup_cloud.py exact table list missing: ' + table)
for relative in ('backend/powersync/README.md', 'docs/self-hosting.md'):
    text = (repo / relative).read_text(encoding='utf-8')
    for table in expected:
        if table not in text:
            errors.append(relative + ' exact grant list missing: ' + table)
    if re.search(r'grant\s+select\s+on\s+all\s+tables', text, re.I):
        errors.append(relative + ' contains a schema-wide SELECT grant')
    if re.search(r'alter\s+default\s+privileges[^;]*grant\s+select', text, re.I | re.S):
        errors.append(relative + ' contains a broad default SELECT grant')
restore_doc = (repo / 'ops/backup/RESTORE.md').read_text(encoding='utf-8')
if re.search(r'grant\s+select\s+on\s+all\s+tables', restore_doc, re.I):
    errors.append('ops/backup/RESTORE.md contains a schema-wide SELECT grant')
if '01-replication-role.sql' not in restore_doc or 'setup_cloud.py' not in restore_doc:
    errors.append('ops/backup/RESTORE.md does not point to the exact-grant procedures')
if 'powersync_bucket' not in three or 'powersync_storage' not in three:
    errors.append('03 does not assert bucket database and login')
if errors:
    print('\n'.join(errors), file=sys.stderr)
    sys.exit(1)
PY
}

check_backup_and_restore_guards() {
  local dir="$1" hit=0
  grep -qF "grep -Eqi '^(COPY" "$dir/backup.sh" 2>/dev/null || {
    printf 'backup auth.users guard is not anchored to COPY/INSERT\n' >&2; hit=1;
  }
  if grep -qE "grep -q ['\"][^'\"]*auth\\.users" "$dir/backup.sh" 2>/dev/null; then
    printf 'backup contains an unanchored auth.users guard\n' >&2; hit=1
  fi
  grep -qF 'pg_cron extension registers' "$dir/backup.sh" 2>/dev/null || {
    printf 'backup pg_cron wording is missing or contradictory\n' >&2; hit=1;
  }
  grep -qF 'POWERSYNC_ROLE_RESET_PASSWORD=1' "$dir/restore.sh" 2>/dev/null || {
    printf 'restore does not align the replication credential\n' >&2; hit=1;
  }
  grep -qF 'POWERSYNC_STORAGE_RESET_PASSWORD=1' "$dir/restore.sh" 2>/dev/null || {
    printf 'restore does not align the bucket credential\n' >&2; hit=1;
  }
  grep -qF 'powersync_role login failed' "$dir/restore.sh" 2>/dev/null || {
    printf 'restore does not test the replication login\n' >&2; hit=1;
  }
  grep -qF 'powersync_storage login failed' "$dir/restore.sh" 2>/dev/null || {
    printf 'restore does not test the bucket login\n' >&2; hit=1;
  }
  grep -qF "n.nspname = 'auth'" "$dir/restore.sh" 2>/dev/null || {
    printf 'restore target guard does not include auth tables\n' >&2; hit=1;
  }
  grep -qF 'filter_roles_py' "$dir/restore.sh" 2>/dev/null || {
    printf 'restore does not use the platform-role preservation filter\n' >&2; hit=1;
  }
  grep -qF 'cron.database_name' "$dir/restore.sh" 2>/dev/null || {
    printf 'restore does not precheck the pg_cron target database\n' >&2; hit=1;
  }
  [[ "$hit" -eq 0 ]]
}

check_noninteractive_and_file_guards() {
  local dir="$1" hit=0 f
  for f in backup.sh restore.sh migrate.sh; do
    grep -qF 'command psql --no-password' "$dir/$f" 2>/dev/null || {
      printf '%s can prompt for a database password\n' "$f" >&2; hit=1;
    }
    grep -qF 'require_perms_600 "$PGPASSFILE"' "$dir/$f" 2>/dev/null || {
      printf '%s does not permission-check PGPASSFILE\n' "$f" >&2; hit=1;
    }
  done
  grep -qF 'command pg_dump --no-password' "$dir/backup.sh" 2>/dev/null || {
    printf 'backup pg_dump can prompt for a password\n' >&2; hit=1;
  }
  grep -qF 'command pg_dumpall --no-password' "$dir/backup.sh" 2>/dev/null || {
    printf 'backup pg_dumpall can prompt for a password\n' >&2; hit=1;
  }
  grep -qF 'find "$migrations_dir" -maxdepth 1 -name' "$dir/migrate.sh" 2>/dev/null || {
    printf 'migration non-regular-file guard is missing\n' >&2; hit=1;
  }
  grep -qF '! -type f -print -quit' "$dir/migrate.sh" 2>/dev/null || {
    printf 'migration runner does not refuse symlinks/non-regular files\n' >&2; hit=1;
  }
  grep -qF -e '-- "$backup_file"' "$dir/restore.sh" 2>/dev/null || {
    printf 'restore age input lacks an option terminator\n' >&2; hit=1;
  }
  [[ "$hit" -eq 0 ]]
}

check_lib_tests() {
  local dir="$1" out rc
  if out=$(cd "$dir" && bash lib-test.sh 2>&1); then
    return 0
  else
    rc=$?
    printf '%s\n' "$out" >&2
    return "$rc"
  fi
}

check_migration_tests() {
  local dir="$1" out rc
  if out=$(cd "$dir" && bash migrate-test.sh 2>&1); then
    return 0
  else
    rc=$?
    printf '%s\n' "$out" >&2
    return "$rc"
  fi
}

check_role_filter_tests() {
  local dir="$1"
  (cd "$dir" && PYTHONDONTWRITEBYTECODE=1 "$PYTHON" -m unittest filter_roles_test.py >/dev/null 2>&1) || {
    printf 'role-restore filter tests failed (run python -m unittest filter_roles_test.py)\n' >&2
    return 1
  }
}

check_migration_wiring() {
  local dir="$1" hit=0
  grep -qF 'selfhosted.migration_history' "$dir/migrate.sh" 2>/dev/null || {
    printf 'migration runner has no durable history table\n' >&2; hit=1;
  }
  grep -qF -- '--single-transaction' "$dir/migrate.sh" 2>/dev/null || {
    printf 'migration runner does not use transactions\n' >&2; hit=1;
  }
  grep -qF 'bash migrate.sh --apply' "$dir/README.md" 2>/dev/null || {
    printf 'quick start does not use the history runner\n' >&2; hit=1;
  }
  grep -qF 'State.Health.Status' "$dir/README.md" 2>/dev/null || {
    printf 'quick start has no Auth/DB health wait\n' >&2; hit=1;
  }
  if grep -qF 'for file in ../../backend/supabase/migrations/*.sql' "$dir/README.md" 2>/dev/null; then
    printf 'quick start regressed to the raw all-migrations loop\n' >&2; hit=1
  fi
  grep -qF -- '--adopt-through' "$dir/README.md" 2>/dev/null || {
    printf 'pre-history adoption instructions are missing\n' >&2; hit=1;
  }
  [[ "$hit" -eq 0 ]]
}

# Exercise the copier against a disposable fake repository. Returns success
# only when a valid copy works and all three unsafe/missing-input cases fail.
check_copy_script_behavior() {
  local dir="$1" fake rc=0 skipped=0
  fake="$(mktemp -d "${TMPDIR:-/tmp}/family-care-copy-test.XXXXXX")"
  mkdir -p "$fake/ops" "$fake/backend/powersync"
  cp -r "$dir" "$fake/ops/selfhosted"
  printf 'streams: []\n' >"$fake/backend/powersync/sync-config.yaml"
  printf '#!/usr/bin/env bash\nexit 0\n' >"$fake/backend/powersync/check-sync-tests.sh"
  chmod +x "$fake/backend/powersync/check-sync-tests.sh"
  rm -f "$fake/ops/selfhosted/powersync/sync-config.yaml"
  if ! bash "$fake/ops/selfhosted/copy-sync-config.sh" >/dev/null 2>&1 || \
     ! cmp -s "$fake/backend/powersync/sync-config.yaml" "$fake/ops/selfhosted/powersync/sync-config.yaml"; then
    printf 'valid sync copy failed\n' >&2; rc=1
  fi
  rm -f "$fake/ops/selfhosted/powersync/sync-config.yaml"
  mkdir "$fake/ops/selfhosted/powersync/sync-config.yaml"
  if bash "$fake/ops/selfhosted/copy-sync-config.sh" >/dev/null 2>&1; then
    printf 'directory sync-config target was accepted\n' >&2; rc=1
  fi
  rmdir "$fake/ops/selfhosted/powersync/sync-config.yaml"
  ln -s "$fake/backend/powersync/sync-config.yaml" "$fake/ops/selfhosted/powersync/sync-config.yaml" 2>/dev/null || true
  if [[ -L "$fake/ops/selfhosted/powersync/sync-config.yaml" ]]; then
    if bash "$fake/ops/selfhosted/copy-sync-config.sh" >/dev/null 2>&1; then
      printf 'symlink sync-config target was accepted\n' >&2; rc=1
    fi
  else
    printf 'SKIP symlink copy case: platform did not create a real symlink; refusal path NOT run\n' >&2
    skipped=1
  fi
  rm -f "$fake/ops/selfhosted/powersync/sync-config.yaml"
  rm -f "$fake/backend/powersync/check-sync-tests.sh"
  if bash "$fake/ops/selfhosted/copy-sync-config.sh" >/dev/null 2>&1; then
    printf 'missing drift checker was accepted\n' >&2; rc=1
  fi
  rm -rf -- "$fake"
  if [[ "$rc" -eq 0 && "$skipped" -ne 0 ]]; then
    return 77
  fi
  return "$rc"
}

run_check() {
  local name="$1" out rc
  shift
  if out=$("$@" 2>&1); then
    pass "$name${out:+ — $out}"
  else
    rc=$?
    if [[ "$rc" -eq 77 ]]; then
      skip "$name — $out"
    else
      fail "$name: $out"
    fi
  fi
  return 0
}

run_self_test() {
  local fault_count=0 caught=0 skip_count=0
  SELF_TEST_TMP="$(mktemp -d "${TMPDIR:-/tmp}/selfhosted-selftest.XXXXXX")"
  SELF_TEST_MARKER_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/selfhosted-markers.XXXXXX")"
  trap 'rm -rf -- "$SELF_TEST_TMP" "$SELF_TEST_MARKER_ROOT"' EXIT
  local tmp="$SELF_TEST_TMP"
  local marker_root="$SELF_TEST_MARKER_ROOT"
  cp -r "$script_dir/." "$tmp/"
  rm -f "$tmp/.env" "$tmp/.env.old" "$tmp/secrets.env" "$tmp/docker-compose.yml.old"
  rm -rf "$tmp/backups" "$tmp/scratch"
  printf '%s\n' '=== failure-injection self-test ==='

  expect_failure() {
    local label="$1" rc; shift
    if "$@" >/dev/null 2>&1; then
      printf 'FAIL self-test: %s NOT detected\n' "$label" >&2
      fault_count=$((fault_count + 1))
    else
      rc=$?
      if [[ "$rc" -eq 77 ]]; then
        printf 'SKIP self-test: %s could not run on this platform\n' "$label"
        skip_count=$((skip_count + 1))
      else
        printf 'PASS self-test: %s detected\n' "$label"
        caught=$((caught + 1))
      fi
    fi
  }
  expect_success() {
    local label="$1" rc; shift
    if "$@" >/dev/null 2>&1; then
      printf 'PASS self-test: %s\n' "$label"
      caught=$((caught + 1))
    else
      rc=$?
      if [[ "$rc" -eq 77 ]]; then
        printf 'SKIP self-test: %s NOT run on this platform\n' "$label"
        skip_count=$((skip_count + 1))
      else
        printf 'FAIL self-test: %s\n' "$label" >&2
        fault_count=$((fault_count + 1))
      fi
    fi
  }

  local fake_marker='FAKE_leaked_''publishable_key_12345678'
  printf 'supabase.publishableKey=%s\n' "$fake_marker" >> "$tmp/.env.example"
  mkdir -p "$marker_root/android/environments"
  printf 'supabase.publishableKey=%s\n' "$fake_marker" > "$marker_root/android/environments/fake.properties"
  expect_failure 'injected leak' check_no_leaks "$tmp" "$marker_root"
  cp "$script_dir/.env.example" "$tmp/.env.example"
  printf '# %s\n' "$fake_marker" >> "$tmp/verify-local.sh"
  expect_failure 'leak inside scanner itself' check_no_leaks "$tmp" "$marker_root"
  cp "$script_dir/verify-local.sh" "$tmp/verify-local.sh"
  expect_success 'outside marker source alone is not a leak' check_no_leaks "$tmp" "$marker_root"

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

  # Rehash after CRLF conversion so only the explicit line-ending contract can
  # detect this fault; an ordinary checksum mismatch would not prove the check.
  "$PYTHON" -c '
from pathlib import Path
import hashlib, sys
path = Path(sys.argv[1])
path.write_bytes(path.read_bytes().replace(b"\n", b"\r\n"))
manifest = Path(sys.argv[2])
lines = manifest.read_text(encoding="utf-8").splitlines()
digest = hashlib.sha256(path.read_bytes()).hexdigest()
manifest.write_text("\n".join(digest + " *filter_roles.py" if line.endswith("*filter_roles.py") else line for line in lines) + "\n", encoding="utf-8")
' "$tmp/filter_roles.py" "$tmp/volumes/SHA256SUMS"
  expect_failure 'CRLF with regenerated checksum' check_manifest "$tmp"
  cp "$script_dir/filter_roles.py" "$tmp/filter_roles.py"
  cp "$script_dir/volumes/SHA256SUMS" "$tmp/volumes/SHA256SUMS"

  sed -i 's/127\.0\.0\.1:15432:5432/0.0.0.0:15432:5432/' "$tmp/docker-compose.yml"
  expect_failure 'non-loopback database port' check_loopback_ports "$tmp"
  cp "$script_dir/docker-compose.yml" "$tmp/docker-compose.yml"

  sed -i '/grant select on table core.care_circles to powersync_role;/d' "$tmp/sql/01-replication-role.sql"
  expect_failure 'missing exact replication grant' check_replication_grants "$tmp"
  cp "$script_dir/sql/01-replication-role.sql" "$tmp/sql/01-replication-role.sql"

  printf '\ngrep -q "auth.users" "$work_dir/data.sql"\n' >> "$tmp/backup.sh"
  expect_failure 'unanchored auth.users backup guard' check_backup_and_restore_guards "$tmp"
  cp "$script_dir/backup.sh" "$tmp/backup.sh"

  sed -i 's/command psql --no-password/command psql/' "$tmp/backup.sh"
  expect_failure 'interactive psql wrapper regression' check_noninteractive_and_file_guards "$tmp"
  cp "$script_dir/backup.sh" "$tmp/backup.sh"

  sed -i '/require_perms_600 "$PGPASSFILE"/d' "$tmp/backup.sh"
  expect_failure 'missing pgpass permission check' check_noninteractive_and_file_guards "$tmp"
  cp "$script_dir/backup.sh" "$tmp/backup.sh"

  sed -i 's/! -type f -print -quit/-type f -print -quit/' "$tmp/migrate.sh"
  expect_failure 'non-regular migration guard regression' check_noninteractive_and_file_guards "$tmp"
  cp "$script_dir/migrate.sh" "$tmp/migrate.sh"

  sed -i "/j.username <> 'postgres'/d" "$tmp/sql/03-restore-post.sql"
  expect_failure 'cron owner assertion regression' check_sql_hygiene "$tmp"
  cp "$script_dir/sql/03-restore-post.sql" "$tmp/sql/03-restore-post.sql"

  expect_success 'sync copy valid/directory/symlink/missing-checker behavior' check_copy_script_behavior "$tmp"
  expect_success 'strict secrets parser regression suite' check_lib_tests "$tmp"
  expect_success 'migration orchestration regression suite' check_migration_tests "$tmp"
  expect_success 'role-restore filter regression suite' check_role_filter_tests "$tmp"
  printf '\nfor file in ../../backend/supabase/migrations/*.sql; do\n' >>"$tmp/README.md"
  expect_failure 'raw all-migrations quick-start regression' check_migration_wiring "$tmp"
  cp "$script_dir/README.md" "$tmp/README.md"

  local control_fail=0 control_skip=0 rc
  local check
  for check in check_files_present check_yaml check_shell_syntax check_generator_tests check_env_keys check_manifest check_sync_copy \
               check_no_credential_argv check_no_hardcoded_secrets check_push_not_configured \
               check_sql_hygiene check_unverified_markers check_loopback_ports check_replication_grants \
               check_backup_and_restore_guards check_noninteractive_and_file_guards check_lib_tests check_migration_tests check_role_filter_tests check_migration_wiring; do
    if "$check" "$tmp" >/dev/null 2>&1; then
      :
    else
      rc=$?
      if [[ "$rc" -eq 77 ]]; then
        printf 'SKIP self-test control: %s NOT run on this platform\n' "$check"
        control_skip=1
      else
        printf 'FAIL self-test control: %s on clean set\n' "$check" >&2
        control_fail=1
      fi
    fi
  done
  if check_no_leaks "$tmp" "$repo_root" >/dev/null 2>&1; then
    :
  else
    rc=$?
    if [[ "$rc" -eq 77 ]]; then
      printf 'SKIP self-test control: check_no_leaks NOT run on this platform\n'
      control_skip=1
    else
      printf 'FAIL self-test control: check_no_leaks on clean set\n' >&2
      control_fail=1
    fi
  fi
  if [[ "$control_fail" -ne 0 ]]; then
    fault_count=$((fault_count + 1))
  elif [[ "$control_skip" -ne 0 ]]; then
    printf 'SKIP self-test: clean-set control incomplete on this platform\n'
    skip_count=$((skip_count + 1))
  else
    printf 'PASS self-test: clean file set passes all checks (no false positives)\n'
    caught=$((caught + 1))
  fi

  printf '%s\n' "=== self-test: $caught passed, $fault_count failed, $skip_count skipped ==="
  if [[ "$fault_count" -ne 0 ]]; then
    return 1
  elif [[ "$skip_count" -ne 0 ]]; then
    printf 'self-test INCOMPLETE: skipped cases are NOT passes\n'
    return 77
  fi
  return 0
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
  run_check 'loopback-only database/API/PowerSync ports' check_loopback_ports "$target_dir"
  run_check 'exact replication grants and restore assertions' check_replication_grants "$target_dir"
  run_check 'backup auth guard and restore credential wiring' check_backup_and_restore_guards "$target_dir"
  run_check 'noninteractive clients and permission/file guards' check_noninteractive_and_file_guards "$target_dir"
  run_check 'strict secrets parser regression tests' check_lib_tests "$target_dir"
  run_check 'migration history/adoption orchestration tests' check_migration_tests "$target_dir"
  run_check 'platform-role preservation filter tests' check_role_filter_tests "$target_dir"
  run_check 'health-ordered quick start and migration wiring' check_migration_wiring "$target_dir"
  echo
  if [[ "$FAILED" -ne 0 ]]; then
    log "static checks FAILED ($FAILED failed, $SKIPPED skipped) — fix before anything else"
    return 1
  elif [[ "$SKIPPED" -ne 0 ]]; then
    log "static checks INCOMPLETE: $SKIPPED check group(s) skipped; this is NOT a pass. Run on Linux/CI with Node installed."
    return 77
  fi
  log 'static checks passed: internal consistency only, not deployment proof.'
  log 'See README.md for live evidence and remaining public-DNS/TLS/production checks.'
  return 0
}

case "$mode" in
  self-test) run_self_test ;;
  static)    run_static "$script_dir" ;;
esac

#!/bin/sh
# Generate Family Care's local or production env files without printing secrets,
# putting secrets in argv, overwriting existing files, or editing docker-compose.yml.
#
# Usage (from any directory):
#   sh ops/selfhosted/utils/generate-env.sh --profile local
#   sh ops/selfhosted/utils/generate-env.sh --profile production
#
# local:       disposable loopback stack only; autoconfirm ON and the explicit
#              service.local.yaml JWKS policy are selected. Never use real data.
# production:  public-HTTPS placeholders and block_local_jwks=true remain;
#              edit .env URLs/SMTP/Caddy before starting anything.
#
# Creates chmod-600 .env and secrets.env in ops/selfhosted/. Both are
# git-ignored. Generation happens in a private temporary directory using
# Node.js >=16, or a network-disabled node:26-alpine container with only that
# directory mounted. No secret is passed in Node/Docker argv or printed.
# Nothing is started against the stack or any remote service; the Docker
# fallback may pull node:26-alpine if it is not already present.

set -eu
umask 077

usage() {
  echo 'usage: sh utils/generate-env.sh --profile local|production' >&2
}

profile=''
while [ "$#" -gt 0 ]; do
  case "$1" in
    --profile)
      [ "$#" -ge 2 ] || { usage; exit 2; }
      profile=$2
      shift 2
      ;;
    --profile=*)
      profile=${1#*=}
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      usage
      exit 2
      ;;
  esac
done
case "$profile" in
  local|production) ;;
  *) usage; exit 2 ;;
esac

script_dir=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$script_dir"
if [ -e .env ] || [ -e secrets.env ]; then
  echo 'error: .env or secrets.env already exists; refusing to overwrite either file' >&2
  exit 1
fi

for command_name in sed grep cp mktemp chmod head; do
  command -v "$command_name" >/dev/null 2>&1 || {
    echo "error: required command not found: $command_name" >&2
    exit 1
  }
done

node_ok() {
  command -v node >/dev/null 2>&1 || return 1
  node_version=$(node -v 2>/dev/null) || return 1
  node_major=${node_version#v}
  node_major=${node_major%%.*}
  case "$node_major" in ''|*[!0-9]*) return 1 ;; esac
  [ "$node_major" -ge 16 ] 2>/dev/null
}

value_of() {
  sed -n "s/^$2=//p" "$1" | head -n 1
}

tmpdir=$(mktemp -d "${TMPDIR:-/tmp}/family-care-env.XXXXXX")
trap 'rm -rf "$tmpdir"' 0 1 2 3 15
cp .env.example "$tmpdir/.env"
cp secrets.env.example "$tmpdir/secrets.env"
cp utils/generate-keys.js "$tmpdir/generate-keys.js"

printf 'Generating credentials for profile %s...\n' "$profile"
FAMILYCARE_PROFILE=$profile
export FAMILYCARE_PROFILE
if node_ok; then
  (cd "$tmpdir" && node generate-keys.js)
else
  command -v docker >/dev/null 2>&1 || {
    echo 'error: Node.js >=16 or Docker is required' >&2
    exit 1
  }
  docker info >/dev/null
  if ! docker image inspect node:26-alpine >/dev/null 2>&1; then
    docker pull node:26-alpine
  fi
  # Name-only -e passes the non-secret profile. The temp path is not a secret;
  # no generated credential exists in any command argument.
  docker run --rm --network none -e FAMILYCARE_PROFILE \
    -v "$tmpdir":/work:Z -w /work node:26-alpine node generate-keys.js
fi
unset FAMILYCARE_PROFILE

# Validate structure and cross-file consistency without printing any value.
grep -q '^SUPABASE_PUBLISHABLE_KEY=sb_publishable_' "$tmpdir/.env" >/dev/null
grep -q '^SUPABASE_SECRET_KEY=sb_secret_' "$tmpdir/.env" >/dev/null
if grep -q 'CHANGE_ME_GENERATED_BY' "$tmpdir/.env"; then
  echo 'error: generation left an ungenerated key placeholder' >&2
  exit 1
fi
[ "$(value_of "$tmpdir/.env" POSTGRES_PASSWORD)" = "$(value_of "$tmpdir/secrets.env" PGPASSWORD)" ]
[ "$(value_of "$tmpdir/.env" PS_POWERSYNC_ROLE_PASSWORD)" = "$(value_of "$tmpdir/secrets.env" POWERSYNC_ROLE_PASSWORD)" ]
[ "$(value_of "$tmpdir/.env" PS_POWERSYNC_STORAGE_PASSWORD)" = "$(value_of "$tmpdir/secrets.env" POWERSYNC_STORAGE_PASSWORD)" ]
[ "$(value_of "$tmpdir/secrets.env" PGPORT)" = '15432' ]
chmod 600 "$tmpdir/.env" "$tmpdir/secrets.env"

# Refuse again in case another process created a target while keys generated.
if [ -e .env ] || [ -e secrets.env ]; then
  echo 'error: an env target appeared during generation; nothing was copied' >&2
  exit 1
fi
cp "$tmpdir/.env" .env
cp "$tmpdir/secrets.env" secrets.env
chmod 600 .env secrets.env

printf 'Created chmod-600 .env and secrets.env; no existing file was overwritten.\n'
printf 'The Android publishable key is SUPABASE_PUBLISHABLE_KEY in .env; no other key goes in the app.\n'
if [ "$profile" = local ]; then
  printf 'LOCAL ONLY: autoconfirm is ON and local JWKS blocking is OFF. Use disposable data only.\n'
  printf 'Next: read README.md, run copy-sync-config.sh, apply migrations, then start the stack.\n'
  printf 'Password recovery still needs an explicitly configured SMTP sink/provider.\n'
else
  printf 'Before production start: replace every CHANGE_ME URL/SMTP/Caddy value in .env.\n'
  printf 'Fill restore/backup values in secrets.env; pin and test Caddy before enabling the tls profile.\n'
fi

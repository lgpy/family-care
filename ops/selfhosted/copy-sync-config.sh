#!/usr/bin/env bash
#
# Copy the single source of truth for the sync streams config into the
# self-hosted PowerSync mount point.
#
#   ops/selfhosted/copy-sync-config.sh
#
# backend/powersync/sync-config.yaml is the ONLY file that defines what each
# phone may download (Sync Streams, config edition 3). The self-hosted
# PowerSync container mounts ops/selfhosted/powersync/sync-config.yaml, which
# is git-ignored so a stale copy can never be committed. Re-run this script
# after every change to backend/powersync/sync-config.yaml and after every
# repo pull, before restarting the powersync container.
#
# This script is read-only with respect to the source: it never modifies
# backend/powersync/sync-config.yaml. It also runs the repo's own drift check
# (backend/powersync/check-sync-tests.sh) first when available, so a stream
# edit without its pgTAP test fails here before it reaches a deployment.
set -euo pipefail

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
repo_root="$(cd -- "$script_dir/../.." && pwd)"
source_file="$repo_root/backend/powersync/sync-config.yaml"
target_file="$script_dir/powersync/sync-config.yaml"

[[ -f "$source_file" ]] || { printf 'error: missing %s\n' "$source_file" >&2; exit 1; }

# Drift check: every stream query must appear verbatim in a pgTAP test.
# Run it when the script exists; warn (not fail) when it does not, so this
# helper still works from a partial checkout.
if [[ -f "$repo_root/backend/powersync/check-sync-tests.sh" ]]; then
  if ! (cd "$repo_root/backend" && bash powersync/check-sync-tests.sh); then
    printf 'error: sync-stream drift check failed; fix the stream/test mismatch before deploying\n' >&2
    exit 1
  fi
else
  printf 'warning: %s not found; skipping drift check\n' \
    "$repo_root/backend/powersync/check-sync-tests.sh" >&2
fi

# Refuse to copy over a differing existing file silently: show what changed.
if [[ -f "$target_file" ]] && ! cmp -s "$source_file" "$target_file"; then
  printf 'note: %s differs from source; updating\n' "$target_file" >&2
fi

cp -- "$source_file" "$target_file"
# The copy contains sync queries, not credentials. PowerSync runs as a
# non-root container user, so an operator's restrictive umask must not leave
# this file mode 0600 and cause EACCES while liveness still answers.
chmod 0644 "$target_file"
printf 'copied %s -> %s\n' "$source_file" "$target_file"
printf 'restart the powersync container for the change to take effect\n'

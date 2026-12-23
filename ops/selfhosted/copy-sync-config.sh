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
# The source is never modified. The repository drift check is mandatory: a
# partial checkout or a stream edit without its pgTAP test must not reach a
# deployment. The destination must be a regular file (or absent), never a
# directory, device, or symlink; Docker must not be allowed to turn a failed
# copy into a silently mounted directory.
set -euo pipefail

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
repo_root="$(cd -- "$script_dir/../.." && pwd)"
source_file="$repo_root/backend/powersync/sync-config.yaml"
target_file="$script_dir/powersync/sync-config.yaml"
target_dir="$script_dir/powersync"
drift_checker="$repo_root/backend/powersync/check-sync-tests.sh"

[[ -f "$source_file" && ! -L "$source_file" ]] || { printf 'error: missing or non-regular source %s\n' "$source_file" >&2; exit 1; }
[[ -d "$target_dir" && ! -L "$target_dir" ]] || { printf 'error: missing or symlinked target directory %s\n' "$target_dir" >&2; exit 1; }
[[ -f "$drift_checker" && ! -L "$drift_checker" ]] || { printf 'error: mandatory drift checker not found: %s\n' "$drift_checker" >&2; exit 1; }
if [[ -e "$target_file" || -L "$target_file" ]]; then
  [[ -f "$target_file" && ! -L "$target_file" ]] || {
    printf 'error: refusing non-regular/symlink sync-config target: %s\n' "$target_file" >&2
    exit 1
  }
fi

# Every stream query must appear verbatim in a pgTAP test. Do not degrade this
# to a warning: the full repo layout is a prerequisite for this deployment.
if ! (cd "$repo_root/backend" && bash powersync/check-sync-tests.sh); then
  printf 'error: sync-stream drift check failed; fix the stream/test mismatch before deploying\n' >&2
  exit 1
fi

# Refuse to copy over a differing existing file silently: show what changed.
if [[ -f "$target_file" ]] && ! cmp -s "$source_file" "$target_file"; then
  printf 'note: %s differs from source; updating\n' "$target_file" >&2
fi

# Install through a same-directory temporary file and rename. This avoids
# following a destination symlink and never leaves a partial config behind.
tmp_target="$(mktemp "$target_dir/.sync-config.yaml.XXXXXX")"
cleanup() { rm -f -- "$tmp_target"; }
trap cleanup EXIT
cp -- "$source_file" "$tmp_target"
# The copy contains sync queries, not credentials. PowerSync runs as a
# non-root container user, so an operator's restrictive umask must not leave
# this file mode 0600 and cause EACCES while liveness still answers.
chmod 0644 "$tmp_target"
mv -fT -- "$tmp_target" "$target_file"
trap - EXIT
printf 'copied %s -> %s\n' "$source_file" "$target_file"
printf 'restart the powersync container for the change to take effect\n'

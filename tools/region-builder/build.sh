#!/usr/bin/env bash
# Build the region builder image and run one of its subcommands with Docker on this machine.
set -euo pipefail

usage() {
  cat <<'USAGE'
Usage: tools/region-builder/build.sh [--no-build] [--dev] <subcommand> [args...]

  tools/region-builder/build.sh build --region mc-monaco
  tools/region-builder/build.sh --no-build build --region in-goa --java-heap 6g
  tools/region-builder/build.sh --no-build --dev test

Options:
  --no-build  reuse the existing image instead of rebuilding it
  --dev       mount this source tree over the image's copy, so code edits need no rebuild
  test        run the unit and smoke tests inside the image (extra args go to pytest)

Env:
  RIDEHUD_DATA_DIR  host dir mounted at /data (default <repo>/.tmp/region-builder)
  RIDEHUD_IMAGE     image tag (default ridehud-region-builder:dev)
  DOCKER         docker binary (default docker)
  RIDEHUD_THREADS, RIDEHUD_JAVA_HEAP and R2_* are passed through by name, never on a command line.
USAGE
}

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo="$(cd "$here/../.." && pwd)"
docker_bin="${DOCKER:-docker}"
image="${RIDEHUD_IMAGE:-ridehud-region-builder:dev}"
data_dir="${RIDEHUD_DATA_DIR:-$repo/.tmp/region-builder}"
do_build=1
dev_mount=()

while [[ $# -gt 0 ]]; do
  case "$1" in
    --no-build) do_build=0; shift ;;
    --dev) dev_mount=(-v "$here:/opt/region-builder"); shift ;;
    -h|--help) usage; exit 0 ;;
    *) break ;;
  esac
done
[[ $# -gt 0 ]] || { usage >&2; exit 2; }

commit="$(git -C "$repo" rev-parse --short=12 HEAD 2>/dev/null || echo unknown)"
if [[ "$commit" != unknown && -n "$(git -C "$repo" status --porcelain -- tools/region-builder 2>/dev/null)" ]]; then
  commit="$commit-dirty"
fi

if [[ $do_build -eq 1 ]]; then
  "$docker_bin" build -t "$image" "$here"
fi

mkdir -p "$data_dir"
env_args=(-e "RIDEHUD_GIT_COMMIT=$commit")
for name in RIDEHUD_THREADS RIDEHUD_JAVA_HEAP R2_ACCOUNT_ID R2_ACCESS_KEY_ID R2_SECRET_ACCESS_KEY R2_BUCKET R2_PREFIX; do
  if [[ -n "${!name:-}" ]]; then env_args+=(-e "$name"); fi
done

tty_args=()
if [[ -t 1 ]]; then tty_args=(-t); fi

# macOS bash 3.2 treats an empty array as unbound under set -u, so the optional ones expand through +.
run_args=(--rm ${tty_args[@]+"${tty_args[@]}"} "${env_args[@]}" ${dev_mount[@]+"${dev_mount[@]}"} -v "$data_dir:/data")

if [[ "$1" == test ]]; then
  shift
  exec "$docker_bin" run "${run_args[@]}" --entrypoint python3 "$image" -m pytest -q /opt/region-builder/tests "$@"
fi

exec "$docker_bin" run "${run_args[@]}" "$image" "$@"

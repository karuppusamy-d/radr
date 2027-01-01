#!/usr/bin/env bash
set -euo pipefail

repo="$(cd "$(dirname "$0")/../../../.." && pwd)"
cd "$repo"
case "${1:-}" in
    ""|--preflight) ;;
    *) echo "Usage: $0 [--preflight]" >&2; exit 2 ;;
esac

unset RIDEHUD_STAGING_DIR RIDEHUD_STAGING_PORT
for tool in node npm docker java; do
    command -v "$tool" >/dev/null || { echo "Missing $tool" >&2; exit 1; }
done
if [[ -z "${ANDROID_HOME:-}" && -d "$HOME/Library/Android/sdk" ]]; then
    export ANDROID_HOME="$HOME/Library/Android/sdk"
fi
if [[ ! -d "${ANDROID_HOME:-}/platforms" && ! -f local.properties ]]; then
    echo "Set ANDROID_HOME to the installed Android SDK" >&2
    exit 1
fi
# Gradle keys the wrapper cache by the distribution URL's unsigned base-36 MD5.
url="$(sed -n 's/^distributionUrl=//p' gradle/wrapper/gradle-wrapper.properties | sed 's/\\:/:/g')"
dist="${url##*/}"
if [[ ! "$dist" =~ ^(gradle-[0-9A-Za-z.-]+)-(bin|all)\.zip$ ]]; then
    echo "Unsupported Gradle distribution URL" >&2
    exit 1
fi
release="${BASH_REMATCH[1]}"
hash="$(node -e 'console.log(BigInt("0x" + require("node:crypto").createHash("md5").update(process.argv[1]).digest("hex")).toString(36))' "$url")"
home_dir="${GRADLE_USER_HOME:-$HOME/.gradle}"
if [[ "$home_dir" != /* ]]; then home_dir="$repo/$home_dir"; fi
cache="$home_dir/wrapper/dists/${dist%.zip}/$hash"
export RIDEHUD_STAGING_GRADLE="$cache/$release/bin/gradle"
if [[ ! -f "$cache/$dist.ok" || ! -f "$RIDEHUD_STAGING_GRADLE" || ! -x "$RIDEHUD_STAGING_GRADLE" ]]; then
    echo "Missing cached Gradle distribution or executable for $release" >&2
    exit 1
fi

# Resolve an explicit context even when DOCKER_HOST is set, then pin all calls to the checked socket.
endpoint="${DOCKER_HOST:-}"
if [[ -n "${DOCKER_CONTEXT:-}" || -z "$endpoint" ]]; then
    if ! endpoint="$(docker context inspect --format '{{.Endpoints.docker.Host}}' -- ${DOCKER_CONTEXT:+"$DOCKER_CONTEXT"})"; then
        echo "Cannot inspect Docker context" >&2
        exit 1
    fi
fi
case "$endpoint" in
    unix://*) ;;
    *) echo "Use a local Docker socket" >&2; exit 1 ;;
esac
unset DOCKER_CONTEXT
export DOCKER_HOST="$endpoint"
image="${RIDEHUD_IMAGE:-ridehud-region-builder:dev}"
docker image inspect --format 'Local builder {{.Id}}' "$image"
(
    cd backend/worker
    test -x node_modules/.bin/wrangler || { echo "Run npm ci in backend/worker first" >&2; exit 1; }
    npm run typecheck
    npm test -- test/staging.test.ts -t "keeps the staging signer"
    WRANGLER_SEND_METRICS=false WRANGLER_HIDE_BANNER=true CI=true \
        node_modules/.bin/wrangler deploy --config wrangler.staging.json --dry-run
)
echo "Local preflight passed. Live staging still needs approved bindings, secrets and a route."
if [[ "${1:-}" == --preflight ]]; then exit 0; fi

mkdir -p .tmp
RIDEHUD_STAGING_DIR="$(mktemp -d "$repo/.tmp/region-smoke.XXXXXXXX")"
export RIDEHUD_STAGING_DIR
trap 'rm -rf -- "$RIDEHUD_STAGING_DIR"' EXIT
run_fixture() {
    docker run --rm --pull=never --network none --user "$(id -u):$(id -g)" \
        -v "$repo/tools/region-builder:/opt/region-builder:ro" \
        -v "$repo/backend/worker/wrangler.staging.json:/staging.json:ro" \
        -v "$RIDEHUD_STAGING_DIR:/data" --entrypoint python3 "$image" \
        /opt/region-builder/infra/staging/fixture.py "$1"
}
run_fixture build
(cd backend/worker && npm test -- test/staging.test.ts)
run_fixture verify

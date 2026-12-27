#!/usr/bin/env bash
set -euo pipefail

# Provider-agnostic driver for monthly RideHud region builds: provisions an ephemeral VM via infra/<provider>/<provider>.sh, builds packs, merges and publishes to R2, and deletes the VM on exit.

SCRIPT_NAME="$(basename "$0")"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
INFRA_DIR="${RIDEHUD_INFRA_DIR:-${SCRIPT_DIR}/infra}"

PROVIDER="${RIDEHUD_PROVIDER:-}"
MACHINE_TYPE=""
DISK_GB=""
SPOT=0
GCP_PROJECT=""
GCP_ZONE=""
HETZNER_LOC=""

RIDEHUD_JAVA_HEAP="${RIDEHUD_JAVA_HEAP:-24g}"
RIDEHUD_THREADS="${RIDEHUD_THREADS:-}"
R2_PREFIX="${R2_PREFIX:-}"

DRY_RUN=0
KEEP_SERVER=0
SKIP_PUBLISH=0
ALL_ENABLED=0
ALLOW_DIRTY=0
REGIONS_CSV=""

RUN_ID="$(date -u +%Y%m%dT%H%M%SZ)"
RUN_ID_LOWER="$(printf '%s' "${RUN_ID}" | tr '[:upper:]' '[:lower:]')"
SERVER_NAME="ridehud-builder-${RUN_ID_LOWER}"
STATE_DIR=""
VM_CREATED=0
VM_READY=0
LOGS_COPIED=0
REMOTE_R2_ENV="/dev/shm/ridehud-r2-${RUN_ID}.env"
REMOTE_WORK_ROOT="/srv/ridehud"
LOCAL_OUT_DIR="${RIDEHUD_OUT_DIR:-${SCRIPT_DIR}/out/${RUN_ID}}"
DOCKER_IMAGE="ridehud-region-builder:${RUN_ID}"

PROVIDER_SCRIPT=""
PROVIDER_GLOBAL_FLAGS=()
VM_CREATE_FLAGS=()

usage() {
  cat <<EOF
Usage: ${SCRIPT_NAME} --provider gcp|hetzner (--regions a,b | --all-enabled) [options]

Build RideHud offline regional packs on an ephemeral cloud VM and publish them to Cloudflare R2.

Provider selection (required; falls back to env RIDEHUD_PROVIDER):
  --provider NAME      Cloud provider: gcp or hetzner (env: RIDEHUD_PROVIDER).

Region selection (choose exactly one):
  --regions id,id      Comma-separated list of region_id values to build.
  --all-enabled        Build every region with enabled=true in config/regions.json.

VM sizing and provider options:
  --machine-type TYPE  Override provider default machine/server type.
  --disk-gb N          Override provider default boot disk size in GB.
  --spot               Request a Spot/preemptible VM (supported on gcp; error on hetzner).
  --project P          GCP project ID (gcp only; env: RIDEHUD_GCP_PROJECT).
  --zone Z             GCP zone (gcp only; env: RIDEHUD_GCP_ZONE).
  --location L         Hetzner datacenter location (hetzner only; env: HETZNER_LOCATION).

Run control options:
  --skip-publish       Build and generate plain catalog.json without fetching/merging or uploading to R2.
  --keep-server        Do not delete the VM on exit (for debugging).
  --allow-dirty        Allow starting with uncommitted changes under tools/region-builder (still ships git HEAD).
  --dry-run            Validate flags and env vars, print the redacted plan via the provider CLI, and run nothing remote.
  --help               Show this help text and exit.

Environment variables:
  RIDEHUD_PROVIDER         Optional fallback for --provider (gcp or hetzner; no default).
  HCLOUD_TOKEN          Required for --provider hetzner. Hetzner Cloud Read & Write API token.
  R2_ACCOUNT_ID         Required unless --skip-publish. Cloudflare account ID.
  R2_ACCESS_KEY_ID      Required unless --skip-publish. Cloudflare R2 S3 access key ID.
  R2_SECRET_ACCESS_KEY  Required unless --skip-publish. Cloudflare R2 S3 secret access key.
  R2_BUCKET             Required unless --skip-publish. Target Cloudflare R2 bucket name.
  R2_PREFIX             Optional. Key prefix inside the R2 bucket (default: empty).
  RIDEHUD_JAVA_HEAP        Optional. JVM heap passed to Planetiler (default: 24g).
  RIDEHUD_THREADS          Optional. Worker threads passed to the builder (default: all VM vCPUs).

Orphan inspection and cleanup:
  sh tools/region-builder/infra/<provider>/<provider>.sh status
  sh tools/region-builder/infra/<provider>/<provider>.sh cleanup
EOF
}

log() {
  printf '[%s] %s\n' "$(date -u +%H:%M:%S)" "$*"
}

warn() {
  printf '[%s] WARNING: %s\n' "$(date -u +%H:%M:%S)" "$*" >&2
}

die() {
  printf 'error: %s\n' "$*" >&2
  exit 1
}

parse_args() {
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --help|-h)
        usage
        exit 0
        ;;
      --provider)
        [[ $# -ge 2 ]] || die "--provider requires a value (gcp or hetzner)"
        PROVIDER="$2"
        shift 2
        ;;
      --dry-run)
        DRY_RUN=1
        shift
        ;;
      --keep-server)
        KEEP_SERVER=1
        shift
        ;;
      --skip-publish)
        SKIP_PUBLISH=1
        shift
        ;;
      --all-enabled)
        ALL_ENABLED=1
        shift
        ;;
      --allow-dirty)
        ALLOW_DIRTY=1
        shift
        ;;
      --spot)
        SPOT=1
        shift
        ;;
      --regions)
        [[ $# -ge 2 ]] || die "--regions requires a comma-separated list of region IDs"
        REGIONS_CSV="$2"
        shift 2
        ;;
      --machine-type)
        [[ $# -ge 2 ]] || die "--machine-type requires a value"
        MACHINE_TYPE="$2"
        shift 2
        ;;
      --disk-gb)
        [[ $# -ge 2 ]] || die "--disk-gb requires a positive integer"
        DISK_GB="$2"
        shift 2
        ;;
      --project)
        [[ $# -ge 2 ]] || die "--project requires a value"
        GCP_PROJECT="$2"
        shift 2
        ;;
      --zone)
        [[ $# -ge 2 ]] || die "--zone requires a value"
        GCP_ZONE="$2"
        shift 2
        ;;
      --location)
        [[ $# -ge 2 ]] || die "--location requires a value"
        HETZNER_LOC="$2"
        shift 2
        ;;
      *)
        die "unknown argument: $1 (use --help)"
        ;;
    esac
  done

  if [[ -z "${PROVIDER}" ]]; then
    die "must specify --provider gcp|hetzner or set RIDEHUD_PROVIDER (use --help)"
  fi
  case "${PROVIDER}" in
    gcp|hetzner) ;;
    *) die "unsupported --provider '${PROVIDER}': expected gcp or hetzner" ;;
  esac

  if [[ "${PROVIDER}" == "gcp" && -n "${HETZNER_LOC}" ]]; then
    die "--location is only valid with --provider hetzner (use --zone for gcp)"
  fi
  if [[ "${PROVIDER}" == "hetzner" && ( -n "${GCP_PROJECT}" || -n "${GCP_ZONE}" ) ]]; then
    die "--project and --zone are only valid with --provider gcp (use --location for hetzner)"
  fi

  if [[ "${ALL_ENABLED}" -eq 1 && -n "${REGIONS_CSV}" ]]; then
    die "specify either --regions or --all-enabled, not both"
  fi
  if [[ "${ALL_ENABLED}" -eq 0 && -z "${REGIONS_CSV}" ]]; then
    die "must specify either --regions id,id or --all-enabled (use --help)"
  fi
  if [[ -n "${REGIONS_CSV}" ]]; then
    local -a _check_regions=()
    IFS=',' read -r -a _check_regions <<< "${REGIONS_CSV}"
    local r
    for r in ${_check_regions[@]+"${_check_regions[@]}"}; do
      [[ "${r}" =~ ^[a-z]{2}-[a-z0-9]+(-[a-z0-9]+)*$ ]] || die "invalid region_id in --regions: ${r}"
    done
  fi

  PROVIDER_SCRIPT="${INFRA_DIR}/${PROVIDER}/${PROVIDER}.sh"
  [[ -f "${PROVIDER_SCRIPT}" ]] || die "provider script not found: ${PROVIDER_SCRIPT}"

  PROVIDER_GLOBAL_FLAGS=()
  if [[ "${PROVIDER}" == "gcp" ]]; then
    if [[ -n "${GCP_PROJECT}" ]]; then
      PROVIDER_GLOBAL_FLAGS+=(--project "${GCP_PROJECT}")
    fi
    if [[ -n "${GCP_ZONE}" ]]; then
      PROVIDER_GLOBAL_FLAGS+=(--zone "${GCP_ZONE}")
    fi
  else
    if [[ -n "${HETZNER_LOC}" ]]; then
      PROVIDER_GLOBAL_FLAGS+=(--location "${HETZNER_LOC}")
    fi
  fi

  VM_CREATE_FLAGS=()
  if [[ -n "${MACHINE_TYPE}" ]]; then
    VM_CREATE_FLAGS+=(--machine-type "${MACHINE_TYPE}")
    # Propagate machine type to provider billing-note via its standard env override.
    if [[ "${PROVIDER}" == "hetzner" ]]; then
      export HETZNER_SERVER_TYPE="${MACHINE_TYPE}"
    else
      export RIDEHUD_GCP_MACHINE_TYPE="${MACHINE_TYPE}"
    fi
  fi
  if [[ -n "${DISK_GB}" ]]; then
    VM_CREATE_FLAGS+=(--disk-gb "${DISK_GB}")
  fi
  if [[ "${SPOT}" -eq 1 ]]; then
    VM_CREATE_FLAGS+=(--spot)
    if [[ "${PROVIDER}" == "gcp" ]]; then
      export RIDEHUD_GCP_SPOT=1
    fi
  fi
}

validate_env() {
  local -a missing=()
  if [[ "${PROVIDER}" == "hetzner" ]]; then
    [[ -n "${HCLOUD_TOKEN:-}" ]] || missing+=("HCLOUD_TOKEN")
  fi
  if [[ "${SKIP_PUBLISH}" -eq 0 ]]; then
    [[ -n "${R2_ACCOUNT_ID:-}" ]] || missing+=("R2_ACCOUNT_ID")
    [[ -n "${R2_ACCESS_KEY_ID:-}" ]] || missing+=("R2_ACCESS_KEY_ID")
    [[ -n "${R2_SECRET_ACCESS_KEY:-}" ]] || missing+=("R2_SECRET_ACCESS_KEY")
    [[ -n "${R2_BUCKET:-}" ]] || missing+=("R2_BUCKET")
  fi
  if [[ ${#missing[@]} -gt 0 ]]; then
    local hint=""
    # Publishing is the default, so a first run before R2 is set up lands here; name both ways out.
    if [[ "${SKIP_PUBLISH}" -eq 0 && "${missing[*]}" == *R2_* ]]; then
      hint=" (set up R2 as in tools/region-builder/infra/r2/README.md and export them, or pass --skip-publish to build without uploading)"
    fi
    die "missing required environment variables: ${missing[*]}${hint}"
  fi
}

require_local_tools() {
  local -a missing=()
  local tool
  for tool in git tar sh; do
    command -v "${tool}" >/dev/null 2>&1 || missing+=("${tool}")
  done
  if [[ ${#missing[@]} -gt 0 ]]; then
    die "missing required local tools: ${missing[*]}"
  fi
}

provider_call() {
  RIDEHUD_VM_STATE_DIR="${STATE_DIR}" sh "${PROVIDER_SCRIPT}" \
    ${PROVIDER_GLOBAL_FLAGS[@]+"${PROVIDER_GLOBAL_FLAGS[@]}"} \
    "$@"
}

remote_exec() {
  provider_call vm-exec "${SERVER_NAME}" -- "$1"
}

check_git_clean() {
  local dirty
  dirty="$(git -C "${REPO_ROOT}" status --porcelain -- tools/region-builder)"
  if [[ -n "${dirty}" ]]; then
    if [[ "${ALLOW_DIRTY}" -eq 1 ]]; then
      warn "uncommitted changes in tools/region-builder (--allow-dirty set; shipping committed HEAD anyway):"
      printf '%s\n' "${dirty}" >&2
    else
      die "uncommitted changes in tools/region-builder (git archive ships HEAD only); commit them or pass --allow-dirty"
    fi
  fi
}

warn_orphaned_vms() {
  local existing
  existing="$(provider_call vm-list 2>/dev/null || true)"
  if [[ -n "${existing}" ]]; then
    warn "EXISTING ridehud region-builder VM(s) found on ${PROVIDER} (leaked VMs incur ongoing charges):"
    printf '%s\n' "${existing}" >&2
    warn "Inspect and clean up with: sh tools/region-builder/infra/${PROVIDER}/${PROVIDER}.sh status && sh tools/region-builder/infra/${PROVIDER}/${PROVIDER}.sh cleanup"
  fi
}

copy_remote_logs_best_effort() {
  mkdir -p "${LOCAL_OUT_DIR}"
  if remote_exec "test -d '${REMOTE_WORK_ROOT}/data/out/logs' && tar -cz -C '${REMOTE_WORK_ROOT}/data/out' logs" \
      | tar -xz -C "${LOCAL_OUT_DIR}" 2>/dev/null; then
    log "Copied remote logs to ${LOCAL_OUT_DIR}/logs"
  fi
}

cleanup() {
  local status=$?
  set +e
  if [[ "${DRY_RUN}" -eq 1 ]]; then
    return "${status}"
  fi
  if [[ "${VM_READY}" -eq 1 ]]; then
    # Always remove tmpfs secrets and rescue failure logs before deleting the VM.
    remote_exec "rm -f '${REMOTE_R2_ENV}'" >/dev/null 2>&1 || true
    if [[ "${LOGS_COPIED}" -eq 0 ]]; then
      copy_remote_logs_best_effort
    fi
  fi
  if [[ "${KEEP_SERVER}" -eq 1 && "${VM_CREATED}" -eq 1 ]]; then
    # The state dir holds the per-run SSH key (hetzner), so it must outlive the run for ssh and vm-delete to work.
    local prov="RIDEHUD_VM_STATE_DIR='${STATE_DIR}' sh tools/region-builder/infra/${PROVIDER}/${PROVIDER}.sh${PROVIDER_GLOBAL_FLAGS[*]+ ${PROVIDER_GLOBAL_FLAGS[*]}}"
    log "--keep-server set; leaving VM ${SERVER_NAME} running on ${PROVIDER} (billed until deleted)."
    log "Log in:            ${prov} ssh ${SERVER_NAME}"
    log "Delete when done:  ${prov} vm-delete ${SERVER_NAME} && rm -rf '${STATE_DIR}'"
    return "${status}"
  fi
  if [[ "${VM_CREATED}" -eq 1 ]]; then
    log "Trap cleanup: deleting ${PROVIDER} VM ${SERVER_NAME}"
    if ! provider_call vm-delete "${SERVER_NAME}"; then
      warn "vm-delete failed for ${SERVER_NAME} on ${PROVIDER}. Check provider status and cleanup for billable resources."
      status=1
    fi
  fi
  if [[ -n "${STATE_DIR}" && -d "${STATE_DIR}" ]]; then
    rm -rf "${STATE_DIR}"
  fi
  exit "${status}"
}

print_dry_run_plan() {
  local git_head="<HEAD>"
  if command -v git >/dev/null 2>&1; then
    git_head="$(git -C "${REPO_ROOT}" rev-parse --short=12 HEAD 2>/dev/null || echo "<HEAD>")"
  fi

  local provider_plan
  provider_plan="$(provider_call plan "${SERVER_NAME}" ${VM_CREATE_FLAGS[@]+"${VM_CREATE_FLAGS[@]}"})"

  local region_desc=""
  local -a planned_regions=()
  if [[ "${ALL_ENABLED}" -eq 1 ]]; then
    region_desc="--all-enabled (resolved on VM via list-regions --enabled-only --format ids)"
  else
    IFS=',' read -r -a planned_regions <<< "${REGIONS_CSV}"
    region_desc="${REGIONS_CSV}"
  fi

  local threads_flag=""
  if [[ -n "${RIDEHUD_THREADS}" ]]; then
    threads_flag=" -e RIDEHUD_THREADS=${RIDEHUD_THREADS}"
  fi

  local cred_summary=""
  if [[ "${PROVIDER}" == "hetzner" ]]; then
    cred_summary="HCLOUD_TOKEN=<REDACTED>"
  else
    cred_summary="gcloud active account (no env secret)"
  fi
  if [[ "${SKIP_PUBLISH}" -eq 0 ]]; then
    cred_summary="${cred_summary}, R2_ACCOUNT_ID=<REDACTED>, R2_ACCESS_KEY_ID=<REDACTED>, R2_SECRET_ACCESS_KEY=<REDACTED>"
  fi

  local provider_cmd_preview="sh ${PROVIDER_SCRIPT}"
  local flag
  for flag in ${PROVIDER_GLOBAL_FLAGS[@]+"${PROVIDER_GLOBAL_FLAGS[@]}"}; do
    provider_cmd_preview="${provider_cmd_preview} ${flag}"
  done

  cat <<EOF
=== RideHud Monthly Region Build (DRY RUN) ===
Run ID:          ${RUN_ID}
Provider:        ${PROVIDER}
Git commit:      ${git_head} (dirty check: $([[ "${ALLOW_DIRTY}" -eq 1 ]] && echo "warn only (--allow-dirty)" || echo "refuse if tools/region-builder has uncommitted changes"))
VM name:         ${SERVER_NAME}
Regions:         ${region_desc}
Builder tuning:  RIDEHUD_JAVA_HEAP=${RIDEHUD_JAVA_HEAP}, RIDEHUD_THREADS=${RIDEHUD_THREADS:-<auto: all vCPUs>}
Publish to R2:   $([[ "${SKIP_PUBLISH}" -eq 1 ]] && echo "disabled (--skip-publish)" || echo "enabled (bucket=${R2_BUCKET}, prefix=${R2_PREFIX:-<none>})")
Keep server:     $([[ "${KEEP_SERVER}" -eq 1 ]] && echo "yes (--keep-server)" || echo "no (EXIT trap rescues logs and calls vm-delete)")
Credentials:     ${cred_summary}

Provider plan (${PROVIDER}):
${provider_plan}

Step 1: Check environment variables, local tools (git, tar, sh), clean git tree for tools/region-builder, and warn on orphaned VMs
  $ git -C "${REPO_ROOT}" status --porcelain -- tools/region-builder
  $ ${provider_cmd_preview} vm-list

Step 2: Create RIDEHUD_VM_STATE_DIR and register EXIT trap before provisioning
  On EXIT: remove remote ${REMOTE_R2_ENV}, rescue ${REMOTE_WORK_ROOT}/data/out/logs if not yet copied, and (unless --keep-server) run '${provider_cmd_preview} vm-delete ${SERVER_NAME}' and remove <RIDEHUD_VM_STATE_DIR>.

Step 3: Provision VM (VM_CREATED=1 before vm-create) and wait for Docker readiness
  $ ${provider_cmd_preview} vm-create ${SERVER_NAME}$([[ ${#VM_CREATE_FLAGS[@]} -gt 0 ]] && printf ' %s' "${VM_CREATE_FLAGS[@]}")
  $ ${provider_cmd_preview} vm-wait ${SERVER_NAME}

Step 4: Create remote directories, ship tools/region-builder from git archive HEAD on stdin, and build Docker image
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "mkdir -p ${REMOTE_WORK_ROOT}/src ${REMOTE_WORK_ROOT}/data/cache ${REMOTE_WORK_ROOT}/data/out/logs ${REMOTE_WORK_ROOT}/data/work"
  $ git -C "${REPO_ROOT}" archive --format=tar.gz HEAD tools/region-builder | ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "tar -xz -C ${REMOTE_WORK_ROOT}/src"
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "docker build -t ${DOCKER_IMAGE} ${REMOTE_WORK_ROOT}/src/tools/region-builder"

Step 5: Build all selected regions (keep going on individual region failure; record succeeded and failed regions)
EOF

  if [[ "${ALL_ENABLED}" -eq 1 ]]; then
    cat <<EOF
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "docker run --rm ${DOCKER_IMAGE} list-regions --enabled-only --format ids"
  For each enabled <region_id> (continue on failure):
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "docker run --rm -e RIDEHUD_GIT_COMMIT=${git_head} -e RIDEHUD_JAVA_HEAP=${RIDEHUD_JAVA_HEAP}${threads_flag} -v ${REMOTE_WORK_ROOT}/data:/data ${DOCKER_IMAGE} build --region <region_id> --out /data/out --cache /data/cache --work /data/work"
EOF
  else
    local rid
    for rid in ${planned_regions[@]+"${planned_regions[@]}"}; do
      cat <<EOF
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "docker run --rm -e RIDEHUD_GIT_COMMIT=${git_head} -e RIDEHUD_JAVA_HEAP=${RIDEHUD_JAVA_HEAP}${threads_flag} -v ${REMOTE_WORK_ROOT}/data:/data ${DOCKER_IMAGE} build --region ${rid} --out /data/out --cache /data/cache --work /data/work"
EOF
    done
  fi

  if [[ "${SKIP_PUBLISH}" -eq 0 ]]; then
    cat <<EOF

Step 6: Stream R2 secrets over stdin to tmpfs mode 600 env file, fetch published catalog, and build merged catalog.json
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "umask 077 && cat > ${REMOTE_R2_ENV} && chmod 600 ${REMOTE_R2_ENV}" <<< "R2_ACCOUNT_ID=<REDACTED>, R2_ACCESS_KEY_ID=<REDACTED>, R2_SECRET_ACCESS_KEY=<REDACTED>, R2_BUCKET=${R2_BUCKET}, R2_PREFIX=${R2_PREFIX}"
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "docker run --rm --env-file ${REMOTE_R2_ENV} -v ${REMOTE_WORK_ROOT}/data:/data ${DOCKER_IMAGE} fetch-catalog --output /data/out/published-catalog.json"
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "docker run --rm -v ${REMOTE_WORK_ROOT}/data:/data ${DOCKER_IMAGE} catalog --out /data/out --output /data/out/catalog.json --merge /data/out/published-catalog.json [--pack <successful_pack_dir> ...]"

Step 7: Publish successful packs and merged catalog to Cloudflare R2, then delete tmpfs env file
EOF
    if [[ "${ALL_ENABLED}" -eq 1 ]]; then
      cat <<EOF
  For each built <pack_dir>:
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "docker run --rm --env-file ${REMOTE_R2_ENV} -v ${REMOTE_WORK_ROOT}/data:/data ${DOCKER_IMAGE} publish --pack <pack_dir>"
EOF
    else
      local rid
      for rid in ${planned_regions[@]+"${planned_regions[@]}"}; do
        cat <<EOF
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "docker run --rm --env-file ${REMOTE_R2_ENV} -v ${REMOTE_WORK_ROOT}/data:/data ${DOCKER_IMAGE} publish --pack /data/out/${rid}/<build_id>"
EOF
      done
    fi
    cat <<EOF
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "docker run --rm --env-file ${REMOTE_R2_ENV} -v ${REMOTE_WORK_ROOT}/data:/data ${DOCKER_IMAGE} publish-catalog --catalog /data/out/catalog.json"
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "rm -f ${REMOTE_R2_ENV}"
EOF
  else
    cat <<EOF

Step 6: Generate plain catalog.json (--skip-publish)
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "docker run --rm -v ${REMOTE_WORK_ROOT}/data:/data ${DOCKER_IMAGE} catalog --out /data/out --output /data/out/catalog.json [--pack <successful_pack_dir> ...]"

Step 7: Publish skipped (--skip-publish)
EOF
  fi

  cat <<EOF

Step 8: Copy manifests, build reports, catalog.json, and logs to ${LOCAL_OUT_DIR}
  $ mkdir -p "${LOCAL_OUT_DIR}"
  $ ${provider_cmd_preview} vm-exec ${SERVER_NAME} -- "cd ${REMOTE_WORK_ROOT}/data/out && find . -maxdepth 3 \( -name 'catalog.json' -o -name 'manifest.json' -o -name 'build-report.json' -o -path './logs/*' \) -type f -print0 | tar --null -T - -czf -" | tar -xz -C "${LOCAL_OUT_DIR}"

Step 9: Print summary (commit ${git_head}, succeeded sizes, failed regions, elapsed hours, and provider billing-note), exit 1 if any region failed, then EXIT trap deletes VM unless --keep-server.
EOF
}

write_remote_r2_env() {
  # Stream secrets over stdin to tmpfs with mode 600 so they never appear in argv or on persistent disk.
  remote_exec "umask 077 && cat > '${REMOTE_R2_ENV}' && chmod 600 '${REMOTE_R2_ENV}'" <<EOF
R2_ACCOUNT_ID=${R2_ACCOUNT_ID}
R2_ACCESS_KEY_ID=${R2_ACCESS_KEY_ID}
R2_SECRET_ACCESS_KEY=${R2_SECRET_ACCESS_KEY}
R2_BUCKET=${R2_BUCKET}
R2_PREFIX=${R2_PREFIX}
EOF
}

main() {
  parse_args "$@"
  validate_env

  if [[ "${DRY_RUN}" -eq 1 ]]; then
    print_dry_run_plan
    exit 0
  fi

  require_local_tools
  check_git_clean

  local started_epoch
  started_epoch="$(date +%s)"

  local git_commit
  git_commit="$(git -C "${REPO_ROOT}" rev-parse HEAD)"
  log "Starting RideHud monthly build run ${RUN_ID} on ${PROVIDER} (commit ${git_commit:0:12})"

  STATE_DIR="$(mktemp -d)"
  trap cleanup EXIT

  warn_orphaned_vms

  log "Provisioning ${PROVIDER} VM ${SERVER_NAME}"
  # Set VM_CREATED before create so a half-failed create still triggers vm-delete on EXIT.
  VM_CREATED=1
  local create_out
  create_out="$(provider_call vm-create "${SERVER_NAME}" ${VM_CREATE_FLAGS[@]+"${VM_CREATE_FLAGS[@]}"} | tail -n 1)"
  [[ "${create_out}" == "created ${SERVER_NAME}" ]] || die "unexpected vm-create output: '${create_out}'"

  log "Waiting for Docker on ${SERVER_NAME}"
  provider_call vm-wait "${SERVER_NAME}"
  VM_READY=1

  log "Shipping tools/region-builder from git archive HEAD"
  remote_exec "mkdir -p '${REMOTE_WORK_ROOT}/src' '${REMOTE_WORK_ROOT}/data/cache' '${REMOTE_WORK_ROOT}/data/out/logs' '${REMOTE_WORK_ROOT}/data/work'"
  git -C "${REPO_ROOT}" archive --format=tar.gz HEAD tools/region-builder | remote_exec "tar -xz -C '${REMOTE_WORK_ROOT}/src'"

  log "Building Docker image ${DOCKER_IMAGE} on ${SERVER_NAME}"
  remote_exec "docker build -t '${DOCKER_IMAGE}' '${REMOTE_WORK_ROOT}/src/tools/region-builder'"

  local -a target_regions=()
  if [[ "${ALL_ENABLED}" -eq 1 ]]; then
    local rid_line enabled
    enabled="$(remote_exec "docker run --rm '${DOCKER_IMAGE}' list-regions --enabled-only --format ids")"
    while IFS= read -r rid_line; do
      [[ -n "${rid_line}" ]] && target_regions+=("${rid_line}")
    done <<< "${enabled}"
  else
    IFS=',' read -r -a target_regions <<< "${REGIONS_CSV}"
  fi
  [[ ${#target_regions[@]} -gt 0 ]] || die "no regions selected to build"

  local threads_env=""
  if [[ -n "${RIDEHUD_THREADS}" ]]; then
    threads_env="-e RIDEHUD_THREADS='${RIDEHUD_THREADS}'"
  fi

  local -a built_packs=()
  local -a succeeded_regions=()
  local -a failed_regions=()
  local rid pack_dir catalog_packs=""
  for rid in ${target_regions[@]+"${target_regions[@]}"}; do
    [[ "${rid}" =~ ^[a-z]{2}-[a-z0-9]+(-[a-z0-9]+)*$ ]] || die "invalid region_id: ${rid}"
    log "Building region ${rid}"
    pack_dir=""
    if pack_dir="$(
      remote_exec "set -o pipefail; docker run --rm \
        -e RIDEHUD_GIT_COMMIT='${git_commit}' \
        -e RIDEHUD_JAVA_HEAP='${RIDEHUD_JAVA_HEAP}' \
        ${threads_env} \
        -v '${REMOTE_WORK_ROOT}/data:/data' \
        '${DOCKER_IMAGE}' build --region '${rid}' --out /data/out --cache /data/cache --work /data/work \
        2> >(tee '${REMOTE_WORK_ROOT}/data/out/logs/${rid}.log' >&2)" | tail -n 1
    )" && [[ "${pack_dir}" =~ ^/data/out/${rid}/[0-9]{8}T[0-9]{6}Z$ ]]; then
      # A lost SSH response can leave a finished pack on disk that we will never upload.
      catalog_packs+=" --pack '${pack_dir}'"
      built_packs+=("${pack_dir}")
      succeeded_regions+=("${rid}")
      log "Built ${rid} -> ${pack_dir}"
    else
      warn "Region ${rid} failed (continuing with remaining regions; see logs/${rid}.log)"
      failed_regions+=("${rid}")
    fi
  done

  if [[ ${#built_packs[@]} -gt 0 ]]; then
    if [[ "${SKIP_PUBLISH}" -eq 0 ]]; then
      log "Fetching published catalog from R2 and generating merged catalog.json"
      write_remote_r2_env
      remote_exec "docker run --rm --env-file '${REMOTE_R2_ENV}' -v '${REMOTE_WORK_ROOT}/data:/data' '${DOCKER_IMAGE}' fetch-catalog --output /data/out/published-catalog.json"
      remote_exec "docker run --rm -v '${REMOTE_WORK_ROOT}/data:/data' '${DOCKER_IMAGE}' catalog --out /data/out --output /data/out/catalog.json --merge /data/out/published-catalog.json${catalog_packs}"

      log "Publishing ${#built_packs[@]} successful pack(s) and merged catalog to R2 bucket ${R2_BUCKET}"
      for pack_dir in ${built_packs[@]+"${built_packs[@]}"}; do
        remote_exec "docker run --rm --env-file '${REMOTE_R2_ENV}' -v '${REMOTE_WORK_ROOT}/data:/data' '${DOCKER_IMAGE}' publish --pack '${pack_dir}'"
      done
      remote_exec "docker run --rm --env-file '${REMOTE_R2_ENV}' -v '${REMOTE_WORK_ROOT}/data:/data' '${DOCKER_IMAGE}' publish-catalog --catalog /data/out/catalog.json"
      remote_exec "rm -f '${REMOTE_R2_ENV}'"
    else
      log "Generating plain catalog.json (--skip-publish)"
      remote_exec "docker run --rm -v '${REMOTE_WORK_ROOT}/data:/data' '${DOCKER_IMAGE}' catalog --out /data/out --output /data/out/catalog.json${catalog_packs}"
      log "Skipping R2 publish (--skip-publish)"
    fi
  else
    warn "All selected regions failed; skipping catalog and publish steps"
  fi

  log "Copying manifests, build reports, catalog.json, and logs to ${LOCAL_OUT_DIR}"
  mkdir -p "${LOCAL_OUT_DIR}"
  remote_exec "cd '${REMOTE_WORK_ROOT}/data/out' && find . -maxdepth 3 \\( -name 'catalog.json' -o -name 'manifest.json' -o -name 'build-report.json' -o -path './logs/*' \\) -type f -print0 | tar --null -T - -czf -" \
    | tar -xz -C "${LOCAL_OUT_DIR}"
  LOGS_COPIED=1

  local elapsed_sec elapsed_hours billing_note
  elapsed_sec=$(( $(date +%s) - started_epoch ))
  elapsed_hours="$(awk "BEGIN { printf \"%.2f\", ${elapsed_sec} / 3600 }")"
  billing_note="$(provider_call billing-note 2>/dev/null || true)"

  log "=== Build Summary (run ${RUN_ID}, provider ${PROVIDER}, commit ${git_commit:0:12}, ${elapsed_sec}s / ${elapsed_hours}h elapsed) ==="
  log "Succeeded (${#succeeded_regions[@]}): ${succeeded_regions[*]:-none}"
  if [[ ${#failed_regions[@]} -gt 0 ]]; then
    warn "Failed (${#failed_regions[@]}): ${failed_regions[*]}"
  else
    log "Failed (0): none"
  fi
  if [[ -f "${LOCAL_OUT_DIR}/catalog.json" ]] && command -v python3 >/dev/null 2>&1; then
    python3 - "${LOCAL_OUT_DIR}/catalog.json" <<'PY'
import json, sys
doc = json.load(open(sys.argv[1]))
for r in doc.get("regions", []):
    dl_mb = r["download_bytes"] / (1024 * 1024)
    inst_mb = r["install_bytes"] / (1024 * 1024)
    print(f"  {r['region_id']:<20} build={r['build_id']}  download={dl_mb:.1f} MiB  installed={inst_mb:.1f} MiB")
PY
  fi
  log "Artifacts saved locally in ${LOCAL_OUT_DIR}"
  if [[ -n "${billing_note}" ]]; then
    log "Elapsed ${elapsed_hours}h; ${billing_note}"
  fi

  if [[ ${#failed_regions[@]} -gt 0 ]]; then
    die "${#failed_regions[@]} region(s) failed: ${failed_regions[*]}"
  fi
}

main "$@"

#!/bin/sh
# Hetzner Cloud provider and init helper for RideHud monthly region builds (tools/region-builder/infra/hetzner/README.md).
# Run from the repository on the operator's machine with hcloud installed and HCLOUD_TOKEN set. Every init/cleanup command is safe to re-run.
#
#   sh tools/region-builder/infra/hetzner/hetzner.sh [--location L] <command> [args]
#
#   check                                       hcloud installed, HCLOUD_TOKEN works, server type offered at location
#   status                                      labelled builder servers and ridehud-builder-key-* SSH keys
#   cleanup [--yes]                             delete every labelled builder server and ridehud-builder-key-* SSH key
#   ssh NAME                                    interactive root shell on a --keep-server VM (needs that run's RIDEHUD_VM_STATE_DIR)
#   vm-create NAME [--machine-type T] [--disk-gb N]
#                                               create an ephemeral Docker-ready VM labelled app=ridehud,role=region-builder,run=NAME
#   vm-exec NAME -- COMMAND                     run arbitrary bash COMMAND as root on NAME (stdin/stdout/exit code preserved)
#   vm-wait NAME [--timeout-s N]                poll docker info on NAME until ready (default 600 s)
#   vm-delete NAME                              idempotently delete VM NAME and its ephemeral SSH key
#   vm-list                                     list labelled builder VMs (name, status, created)
#   plan NAME [--machine-type T] [--disk-gb N]  print planned commands and billing line without calling any API
#   billing-note [--machine-type T]             print one-line billing note for the server type and location
set -eu

location="${HETZNER_LOCATION:-fsn1}"
server_type="${HETZNER_SERVER_TYPE:-ccx43}"
# Hetzner's official docker-ce app image ships Ubuntu 24.04 with Docker preinstalled, avoiding cloud-init apt delays.
image="docker-ce"
pricing_url="https://docs.hetzner.com/general/infrastructure-and-availability/price-adjustment/"

usage() {
    sed -n '/^#   /s/^#   //p' "$0" >&2
    exit 2
}
fail() {
    echo "hetzner: $*" >&2
    exit 1
}
say() { printf '\n== %s\n' "$*" >&2; }

while [ "$#" -gt 0 ]; do
    case "$1" in
        --location)
            [ "$#" -ge 2 ] || {
                echo "hetzner: --location needs a value" >&2
                exit 2
            }
            location="$2"
            shift 2
            ;;
        -h | --help)
            usage
            ;;
        -*)
            usage
            ;;
        *)
            break
            ;;
    esac
done
[ "$#" -ge 1 ] || usage
cmd="$1"
shift

check_name() {
    case "$1" in
        '' | *[!a-z0-9-]* | -* | *-) fail "VM name must be lowercase letters, digits and dashes (ridehud-builder-...), not '$1'" ;;
        [!a-z]*) fail "VM name must start with a lowercase letter, not '$1'" ;;
    esac
    [ "${#1}" -le 63 ] || fail "VM name must be at most 63 characters, got ${#1}"
}

check_number() {
    case "$2" in
        '' | *[!0-9]* | 0) fail "$1 must be a positive integer, not '$2'" ;;
    esac
}

require_token() {
    [ -n "${HCLOUD_TOKEN:-}" ] || fail "HCLOUD_TOKEN is not set"
}

require_tool() {
    command -v "$1" >/dev/null 2>&1 || fail "required tool not found on PATH: $1"
}

key_name_of() {
    case "$1" in
        ridehud-builder-*) printf 'ridehud-builder-key-%s' "${1#ridehud-builder-}" ;;
        *) printf 'ridehud-builder-key-%s' "$1" ;;
    esac
}

billing_line() {
    t="$1"
    printf 'billing: %s in %s: see URL; %s\n' "$t" "$location" "$pricing_url"
}

state_dir_required() {
    [ -n "${RIDEHUD_VM_STATE_DIR:-}" ] || fail "RIDEHUD_VM_STATE_DIR is not set"
    [ -d "$RIDEHUD_VM_STATE_DIR" ] || fail "RIDEHUD_VM_STATE_DIR does not exist: $RIDEHUD_VM_STATE_DIR"
}

resolve_ip() {
    name="$1"
    if [ -n "${RIDEHUD_VM_STATE_DIR:-}" ] && [ -s "$RIDEHUD_VM_STATE_DIR/$name.ip" ]; then
        cat "$RIDEHUD_VM_STATE_DIR/$name.ip"
        return 0
    fi
    require_token
    require_tool hcloud
    ip="$(hcloud server ip "$name")"
    [ -n "$ip" ] || fail "could not resolve IP for server $name"
    if [ -n "${RIDEHUD_VM_STATE_DIR:-}" ] && [ -d "$RIDEHUD_VM_STATE_DIR" ]; then
        printf '%s\n' "$ip" >"$RIDEHUD_VM_STATE_DIR/$name.ip"
    fi
    printf '%s\n' "$ip"
}

do_vm_exec() {
    name="$1"
    command_str="$2"
    state_dir_required
    require_tool ssh
    require_tool base64
    key_file="$RIDEHUD_VM_STATE_DIR/id_ed25519"
    [ -f "$key_file" ] || fail "ephemeral SSH key missing: $key_file"
    known_hosts="$RIDEHUD_VM_STATE_DIR/known_hosts"
    ip="$(resolve_ip "$name")"
    # Base64-encode the command so arbitrary quotes, pipes and process substitutions survive SSH without touching stdin.
    b64="$(printf '%s' "$command_str" | base64 | tr -d '\r\n')"
    ssh \
        -T \
        -i "$key_file" \
        -o StrictHostKeyChecking=accept-new \
        -o UserKnownHostsFile="$known_hosts" \
        -o BatchMode=yes \
        -o ConnectTimeout=10 \
        -o ServerAliveInterval=30 \
        -o ServerAliveCountMax=6 \
        "root@$ip" \
        "bash -c \"\$(printf '%s' '$b64' | base64 -d)\""
}

builder_servers() {
    hcloud server list -l app=ridehud,role=region-builder -o noheader -o columns=name
}

builder_keys() {
    all_keys="$(hcloud ssh-key list -o noheader -o columns=name)" || return 1
    printf '%s\n' "$all_keys" | awk '/^ridehud-builder-key-[a-z0-9-]+[[:space:]]*$/ { print $1 }'
}

delete_resources() {
    failed=${1:-0}
    for s in $servers; do
        echo "deleting server $s" >&2
        hcloud server delete "$s" >&2 || failed=1
    done
    for k in $keys; do
        echo "deleting ssh-key $k" >&2
        hcloud ssh-key delete "$k" >&2 || failed=1
    done
    [ "$failed" = 0 ] || fail "could not delete all builder resources"
}

case "$cmd" in
    check)
        say "tools and credentials"
        require_tool hcloud
        require_tool ssh
        require_tool ssh-keygen
        require_tool python3
        require_token
        hcloud location describe "$location" >/dev/null || fail "HCLOUD_TOKEN failed or location '$location' is invalid"
        echo "hcloud: authenticated; location $location reachable"
        say "server type $server_type in $location"
        st_json="$(hcloud server-type describe "$server_type" -o json)" || fail "server type '$server_type' not found"
        printf '%s' "$st_json" | python3 -c '
import json, sys
loc = sys.argv[1]
data = json.load(sys.stdin)
locs = [p.get("location") for p in data.get("prices", []) if p.get("location")]
if loc not in locs:
    sys.stderr.write("hetzner: server type %s is not offered in %s (offered in: %s)\n" % (data.get("name", "?"), loc, ", ".join(locs)))
    sys.exit(1)
print("offered in %s (%s vCPU, %s GB RAM, %s GB disk)" % (loc, data.get("cores"), data.get("memory"), data.get("disk")))
' "$location"
        billing_line "$server_type"
        ;;

    status)
        require_tool hcloud
        require_token
        say "labelled builder servers (app=ridehud,role=region-builder)"
        hcloud server list -l app=ridehud,role=region-builder -o columns=name,status,server_type,datacenter,created
        say "builder SSH keys (ridehud-builder-key-*)"
        keys="$(hcloud ssh-key list -o noheader -o columns=name,fingerprint | grep '^ridehud-builder-key-' || true)"
        if [ -n "$keys" ]; then
            printf '%s\n' "$keys"
        else
            echo "(none)"
        fi
        ;;

    cleanup)
        yes_flag=0
        while [ "$#" -gt 0 ]; do
            case "$1" in
                --yes) yes_flag=1; shift ;;
                *) usage ;;
            esac
        done
        require_tool hcloud
        require_token
        servers="$(builder_servers)"
        keys="$(builder_keys)"
        if [ -z "$servers" ] && [ -z "$keys" ]; then
            echo "hetzner: no labelled builder servers or ridehud-builder-key-* keys found"
            exit 0
        fi
        if [ -n "$servers" ]; then
            echo "Servers to delete:"
            printf '%s\n' "$servers" | sed 's/^/  /'
        fi
        if [ -n "$keys" ]; then
            echo "SSH keys to delete:"
            printf '%s\n' "$keys" | sed 's/^/  /'
        fi
        if [ "$yes_flag" -eq 0 ]; then
            printf 'Delete these Hetzner resources? [y/N] ' >&2
            read -r answer || answer=""
            case "$answer" in
                y | Y | yes | YES) ;;
                *)
                    echo "hetzner: aborted" >&2
                    exit 1
                    ;;
            esac
        fi
        delete_resources
        ;;

    vm-create)
        [ "$#" -ge 1 ] || usage
        name="$1"
        shift
        check_name "$name"
        while [ "$#" -gt 0 ]; do
            case "$1" in
                --machine-type)
                    [ "$#" -ge 2 ] || fail "--machine-type needs a value"
                    server_type="$2"
                    shift 2
                    ;;
                --disk-gb)
                    [ "$#" -ge 2 ] || fail "--disk-gb needs a value"
                    check_number --disk-gb "$2"
                    echo "hetzner: ignoring --disk-gb $2 (Hetzner local NVMe size is fixed by server type $server_type)" >&2
                    shift 2
                    ;;
                --spot)
                    fail "--spot is not supported on Hetzner Cloud"
                    ;;
                *)
                    usage
                    ;;
            esac
        done
        require_tool hcloud
        require_tool ssh-keygen
        require_token
        state_dir_required

        key_name="$(key_name_of "$name")"
        key_file="$RIDEHUD_VM_STATE_DIR/id_ed25519"
        printf '%s\n' "$key_name" >"$RIDEHUD_VM_STATE_DIR/$name.key_name"

        if [ ! -f "$key_file" ]; then
            ssh-keygen -q -t ed25519 -N "" -C "$key_name" -f "$key_file" >&2
        fi
        hcloud ssh-key create --name "$key_name" --public-key-from-file "$key_file.pub" >&2
        hcloud server create \
            --name "$name" \
            --type "$server_type" \
            --image "$image" \
            --location "$location" \
            --ssh-key "$key_name" \
            --label "app=ridehud" \
            --label "role=region-builder" \
            --label "run=$name" >&2
        ip="$(hcloud server ip "$name")"
        [ -n "$ip" ] || fail "failed to resolve IP for created server $name"
        printf '%s\n' "$ip" >"$RIDEHUD_VM_STATE_DIR/$name.ip"
        printf 'created %s\n' "$name"
        ;;

    vm-exec)
        [ "$#" -ge 3 ] || usage
        name="$1"
        shift
        check_name "$name"
        [ "$1" = "--" ] || usage
        shift
        [ "$#" -eq 1 ] || usage
        do_vm_exec "$name" "$1"
        ;;

    ssh)
        [ "$#" -eq 1 ] || usage
        name="$1"
        check_name "$name"
        state_dir_required
        require_tool ssh
        [ -f "$RIDEHUD_VM_STATE_DIR/id_ed25519" ] || fail "no SSH key in $RIDEHUD_VM_STATE_DIR; use the RIDEHUD_VM_STATE_DIR that monthly-build.sh printed for --keep-server"
        ip="$(resolve_ip "$name")"
        exec ssh -i "$RIDEHUD_VM_STATE_DIR/id_ed25519" -o StrictHostKeyChecking=accept-new -o UserKnownHostsFile="$RIDEHUD_VM_STATE_DIR/known_hosts" "root@$ip"
        ;;

    vm-wait)
        [ "$#" -ge 1 ] || usage
        name="$1"
        shift
        check_name "$name"
        timeout_s=600
        while [ "$#" -gt 0 ]; do
            case "$1" in
                --timeout-s)
                    [ "$#" -ge 2 ] || fail "--timeout-s needs a value"
                    timeout_s="$2"
                    shift 2
                    ;;
                *)
                    usage
                    ;;
            esac
        done
        check_number --timeout-s "$timeout_s"
        require_tool python3
        # SSH connection and Docker startup both count against the same deadline.
        if python3 -c 'import os, signal, subprocess, sys, time
deadline = time.monotonic() + int(sys.argv[1])
interval = int(os.getenv("RIDEHUD_VM_WAIT_SLEEP", "5"))
while time.monotonic() < deadline:
    with subprocess.Popen(sys.argv[2:], start_new_session=True, stdin=subprocess.DEVNULL,
                          stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as p:
        try:
            if p.wait(timeout=deadline - time.monotonic()) == 0:
                sys.exit(0)
        except subprocess.TimeoutExpired:
            os.killpg(p.pid, signal.SIGKILL)
            break
    time.sleep(max(0, min(interval, deadline - time.monotonic())))
sys.exit(1)' "$timeout_s" sh "$0" vm-exec "$name" -- "docker info >/dev/null"; then
            exit 0
        fi
        fail "timed out after ${timeout_s}s waiting for SSH and Docker on $name"
        ;;

    vm-delete)
        [ "$#" -eq 1 ] || usage
        name="$1"
        check_name "$name"
        require_tool hcloud
        require_token
        # A failed create can mean the requested name already belongs to another server.
        servers="$(builder_servers)"
        key_error=0
        keys="$(builder_keys)" || key_error=1
        servers="$(printf '%s\n' "$servers" | awk -v name="$name" '$1 == name { print $1 }')"
        keys="$(printf '%s\n' "$keys" | awk -v name="$(key_name_of "$name")" '$1 == name { print $1 }')"
        delete_resources "$key_error"
        if [ -n "${RIDEHUD_VM_STATE_DIR:-}" ] && [ -d "$RIDEHUD_VM_STATE_DIR" ]; then
            rm -f "$RIDEHUD_VM_STATE_DIR/$name.ip" "$RIDEHUD_VM_STATE_DIR/$name.key_name"
        fi
        ;;

    vm-list)
        require_tool hcloud
        require_token
        hcloud server list -l app=ridehud,role=region-builder -o noheader -o columns=name,status,created
        ;;

    plan)
        [ "$#" -ge 1 ] || usage
        name="$1"
        shift
        check_name "$name"
        while [ "$#" -gt 0 ]; do
            case "$1" in
                --machine-type)
                    [ "$#" -ge 2 ] || fail "--machine-type needs a value"
                    server_type="$2"
                    shift 2
                    ;;
                --disk-gb)
                    [ "$#" -ge 2 ] || fail "--disk-gb needs a value"
                    check_number --disk-gb "$2"
                    shift 2
                    ;;
                --spot)
                    fail "--spot is not supported on Hetzner Cloud"
                    ;;
                *)
                    usage
                    ;;
            esac
        done
        key_name="$(key_name_of "$name")"
        cat <<EOF
provider: hetzner (location=$location, server_type=$server_type, image=$image, HCLOUD_TOKEN=<REDACTED>)
  vm-create:
    $ ssh-keygen -q -t ed25519 -N "" -C "$key_name" -f "<RIDEHUD_VM_STATE_DIR>/id_ed25519"
    $ hcloud ssh-key create --name "$key_name" --public-key-from-file "<RIDEHUD_VM_STATE_DIR>/id_ed25519.pub"
    $ hcloud server create --name "$name" --type "$server_type" --image "$image" --location "$location" --ssh-key "$key_name" --label "app=ridehud" --label "role=region-builder" --label "run=$name"
  vm-exec (example):
    $ ssh -T -i "<RIDEHUD_VM_STATE_DIR>/id_ed25519" -o StrictHostKeyChecking=accept-new -o BatchMode=yes root@<SERVER_IP> "bash -c \"\$(printf '%s' '<BASE64_COMMAND>' | base64 -d)\""
  vm-delete:
    $ hcloud server list -l app=ridehud,role=region-builder -o noheader -o columns=name
    $ hcloud ssh-key list -o noheader -o columns=name
    Only for matching names:
    $ hcloud server delete "$name"
    $ hcloud ssh-key delete "$key_name"
EOF
        billing_line "$server_type"
        ;;

    billing-note)
        while [ "$#" -gt 0 ]; do
            case "$1" in
                --machine-type)
                    [ "$#" -ge 2 ] || fail "--machine-type needs a value"
                    server_type="$2"
                    shift 2
                    ;;
                *)
                    usage
                    ;;
            esac
        done
        billing_line "$server_type"
        ;;

    *)
        usage
        ;;
esac

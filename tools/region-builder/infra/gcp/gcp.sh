#!/bin/sh
# Run from the operator's machine so neither gcloud credentials nor a service account need to reach the VM.
set -eu

project=${RIDEHUD_GCP_PROJECT:-}
zone=${RIDEHUD_GCP_ZONE:-us-central1-b}
machine_type=${RIDEHUD_GCP_MACHINE_TYPE:-c4a-highmem-8}
disk_gb=${RIDEHUD_GCP_DISK_GB:-200}
spot=${RIDEHUD_GCP_SPOT:-0}
network=ridehud-builder-vpc
subnet=ridehud-builder-subnet
firewall=ridehud-builder-allow-iap-ssh
builders='labels.app=ridehud AND labels.role=region-builder'

usage() {
    printf '%s\n' 'sh tools/region-builder/infra/gcp/gcp.sh [--project P] [--zone Z] <command> [args]
check                                       account, project, APIs, machine availability and regional quotas
network                                     custom VPC, subnet and SSH from IAP only
status                                      builder VMs across the project
ssh NAME                                    interactive IAP login
cleanup [--yes]                             delete all labelled builder VMs across the project
vm-create NAME [--machine-type T] [--disk-gb N] [--spot]
vm-exec NAME -- COMMAND                     run bash as root with stdin and stdout attached
vm-wait NAME [--timeout-s N]                wait for Docker (default 600 seconds)
vm-delete NAME                              delete the builder and its boot disk
vm-list                                     name, status and creation time of each builder
plan NAME [--machine-type T] [--disk-gb N] [--spot]
billing-note [--machine-type T] [--disk-gb N] [--spot]' >&2
    exit 2
}
fail() {
    printf 'gcp: %s\n' "$*" >&2
    exit 1
}
say() { printf '\n== %s\n' "$*" >&2; }

while [ "$#" -gt 0 ]; do
    case "$1" in
        --project | --zone)
            [ "$#" -ge 2 ] && [ -n "$2" ] || usage
            case "$1" in
                --project) project=$2 ;;
                --zone) zone=$2 ;;
            esac
            shift 2 ;;
        -*) usage ;;
        *) break ;;
    esac
done
[ "$#" -ge 1 ] || usage
cmd=$1
shift
region=${zone%-*}

check_name() {
    case "$1" in
        '' | [!a-z]* | *[!a-z0-9-]* | *-) fail "invalid $2" ;;
    esac
    [ "${#1}" -le 63 ] || fail "$2 exceeds 63 characters"
}
positive() {
    case "$2" in
        '' | *[!0-9]* | 0*) fail "$1 must be a positive integer" ;;
    esac
}
check_name "$zone" zone
case "$cmd" in
    vm-create | vm-exec | vm-wait | vm-delete | ssh | plan)
        [ "$#" -ge 1 ] || usage
        name=$1
        shift
        check_name "$name" "VM name" ;;
    billing-note | check | network | vm-list | status | cleanup) ;;
    *) usage ;;
esac
case "$cmd" in
    vm-create | plan | billing-note)
        while [ "$#" -gt 0 ]; do
            case "$1" in
                --machine-type) [ "$#" -ge 2 ] || usage; machine_type=$2; shift 2 ;;
                --disk-gb) [ "$#" -ge 2 ] || usage; disk_gb=$2; shift 2 ;;
                --spot) spot=1; shift ;;
                *) usage ;;
            esac
        done
        check_name "$machine_type" "machine type"
        positive --disk-gb "$disk_gb"
        case "$spot" in 0 | 1) ;; *) fail "RIDEHUD_GCP_SPOT must be 0 or 1" ;; esac ;;
    vm-exec) [ "$#" -eq 2 ] && [ "$1" = -- ] || usage ;;
    vm-wait)
        timeout_s=600
        if [ "$#" -gt 0 ]; then
            [ "$#" -eq 2 ] && [ "$1" = --timeout-s ] || usage
            timeout_s=$2
            positive --timeout-s "$timeout_s"
        fi ;;
    cleanup) [ "$#" -eq 0 ] || { [ "$#" -eq 1 ] && [ "$1" = --yes ]; } || usage ;;
    *) [ "$#" -eq 0 ] || usage ;;
esac

billing_line() {
    url=https://cloud.google.com/products/compute/pricing/general-purpose
    price='see URL'
    if [ "$spot" = 1 ]; then
        url=https://cloud.google.com/spot-vms/pricing
    fi
    printf 'billing: %s in %s: %s; %s\n' "$machine_type" "$zone" "$price" "$url"
}
if [ "$cmd" = billing-note ]; then
    billing_line
    exit 0
fi

if [ -z "$project" ]; then
    project=$(gcloud config get-value project </dev/null 2>/dev/null) || project=
fi
case "$project" in
    '' | '(unset)') fail "set --project P or RIDEHUD_GCP_PROJECT, or configure a gcloud project" ;;
    -* | *[!a-z0-9-]*) fail "invalid project ID" ;;
esac

g() {
    if [ "$cmd" = plan ]; then
        python3 -c 'import shlex, sys; print(shlex.join(sys.argv[1:]))' gcloud --project="$project" "$@"
    elif [ "$cmd" = vm-wait ]; then
        # A stalled IAP tunnel must not hold a billable VM beyond the wait deadline. macOS lacks timeout(1).
        python3 -c 'import os, signal, subprocess, sys
with subprocess.Popen(sys.argv[2:], start_new_session=True) as p:
    try:
        sys.exit(p.wait(timeout=int(sys.argv[1])))
    except subprocess.TimeoutExpired:
        os.killpg(p.pid, signal.SIGKILL)
        sys.exit(1)' "$left" gcloud --project="$project" "$@"
    else
        gcloud --project="$project" "$@"
    fi
}

# Ubuntu may hold the package lock while it applies boot updates.
startup='#!/bin/sh
set -eu
export DEBIAN_FRONTEND=noninteractive
apt-get -o Acquire::Retries=3 update
apt-get -o DPkg::Lock::Timeout=180 -o Acquire::Retries=3 install -y --no-install-recommends docker-buildx docker.io
systemctl enable --now docker'

create_vm() {
    case "$machine_type" in
        c4a-* | n4a-* | t2a-*) arch=arm64 ;;
        *) arch=amd64 ;;
    esac
    set -- compute instances create "$name" --zone="$zone" --quiet \
        --machine-type="$machine_type" --image-project=ubuntu-os-cloud --image-family="ubuntu-2404-lts-$arch" \
        --boot-disk-size="${disk_gb}GB" --boot-disk-auto-delete --subnet="$subnet" \
        --labels="app=ridehud,role=region-builder,run=$name" --no-service-account --no-scopes \
        --metadata="startup-script=$startup"
    case "$machine_type" in
        c4* | n4*)
            # The automatic IOPS and throughput grow with disk size and incur additional charges.
            set -- "$@" --boot-disk-type=hyperdisk-balanced --boot-disk-provisioned-iops=3000 --boot-disk-provisioned-throughput=140 ;;
        *) set -- "$@" --boot-disk-type=pd-balanced ;;
    esac
    if [ "$spot" = 1 ]; then
        set -- "$@" --provisioning-model=SPOT --instance-termination-action=DELETE
    fi
    g "$@"
}

check_ssh_key() {
    # Builds run ssh without a terminal, so a key passphrase can never be asked for; catch it before a VM is billed.
    key=${HOME:-}/.ssh/google_compute_engine
    [ -f "$key" ] || return 0
    ssh-keygen -y -P '' -f "$key" >/dev/null 2>&1 && return 0
    blob=$(cut -d ' ' -f 2 "$key.pub" 2>/dev/null) || blob=
    [ -n "$blob" ] && ssh-add -L 2>/dev/null | grep -qF "$blob" && return 0
    fail "$key has a passphrase and is not in ssh-agent, so the VM would refuse SSH. Run: ssh-add $key (macOS: ssh-add --apple-use-keychain $key)"
}

remote() {
    encoded=$(printf '%s' "$1" | base64) || fail "cannot encode command"
    encoded=$(printf '%s' "$encoded" | tr -d '\r\n')
    # A sentinel preserves terminal newlines through command substitution. Stdin belongs to the caller.
    script="code=\$(printf '%s' '$encoded' | base64 -d && printf .) && exec sudo -n bash -c \"\${code%.}\""
    g compute ssh "$name" --zone="$zone" --tunnel-through-iap --quiet --command="$script" -- -T
}

delete_vm() {
    # A failed create may mean the name was taken by an unrelated VM.
    set -- compute instances list --zones="$zone" --filter="$builders AND name=$name" '--format=value(name)'
    if [ "$cmd" = plan ]; then
        g "$@"
    else
        match=$(g "$@") || return 1
        [ -n "$match" ] || return 0
        [ "$match" = "$name" ] || fail "unexpected builder name during deletion"
    fi
    g compute instances delete "$name" --zone="$zone" --delete-disks=boot --quiet
}

check_ingress() {
    # Reusing an existing rule by name alone could expose SSH to the public internet.
    rules=$(g compute firewall-rules list --filter="network:$network" --format=json)
    printf '%s' "$rules" | python3 -c 'import json, sys
network, name = sys.argv[1:]
rules = [r for r in json.load(sys.stdin) if r["network"].split("/")[-1] == network
         and r.get("direction", "INGRESS") == "INGRESS" and not r.get("disabled")]
if len(rules) != 1:
    sys.exit("gcp: expected exactly one enabled ingress rule on " + network)
rule = rules[0]
if (rule["name"] != name or rule.get("sourceRanges") != ["35.235.240.0/20"]
        or rule.get("allowed") != [{"IPProtocol": "tcp", "ports": ["22"]}]
        or any(rule.get(k) for k in ("sourceTags", "sourceServiceAccounts", "targetTags", "targetServiceAccounts"))):
    sys.exit("gcp: review firewall rules on " + network + ", expected SSH from IAP only")
print(name, "35.235.240.0/20 tcp:22")' "$network" "$firewall"
}

case "$cmd" in
    check)
        say "account and project"
        account=$(gcloud auth list --filter=status:ACTIVE '--format=value(account)') || fail "install gcloud and run gcloud auth login"
        [ -n "$account" ] || fail "run gcloud auth login"
        printf 'gcloud: %s\n' "$account"
        check_ssh_key
        printf 'ssh key: usable without a prompt\n'
        g projects describe "$project" '--format=value(projectId,lifecycleState)' || fail "cannot access project $project"
        say "APIs"
        g services enable compute.googleapis.com iap.googleapis.com
        say "$machine_type in $zone"
        if ! g compute machine-types describe "$machine_type" --zone="$zone" '--format=value(name,guestCpus,memoryMb)'; then
            g compute machine-types list --filter="name=$machine_type" '--format=value(zone.basename())' >&2 || true
            fail "cannot use $machine_type in $zone"
        fi
        say "regional quota in $region (usage of limit)"
        quotas=$(g compute regions describe "$region" --format=json)
        printf '%s' "$quotas" | python3 -c 'import json, sys
for q in json.load(sys.stdin)["quotas"]:
    if q["metric"].endswith("CPUS") or q["metric"].startswith(("C4A", "HYPERDISK")):
        print("%s: %g of %g" % (q["metric"], q["usage"], q["limit"]))'
        ;;
    network)
        say "network $network"
        g compute networks describe "$network" >/dev/null 2>&1 || g compute networks create "$network" --subnet-mode=custom
        if parent=$(g compute networks subnets describe "$subnet" --region="$region" '--format=value(network.basename())' 2>/dev/null); then
            [ "$parent" = "$network" ] || fail "$subnet belongs to a different network"
        else
            g compute networks subnets create "$subnet" --network="$network" --region="$region" --range=10.42.0.0/24
        fi
        g compute firewall-rules describe "$firewall" >/dev/null 2>&1 \
            || g compute firewall-rules create "$firewall" --network="$network" --direction=INGRESS --source-ranges=35.235.240.0/20 --allow=tcp:22
        check_ingress
        ;;
    vm-create)
        check_ssh_key
        create_vm >&2
        printf 'created %s\n' "$name" ;;
    vm-exec) remote "$2" ;;
    ssh) g compute ssh "$name" --zone="$zone" --tunnel-through-iap ;;
    vm-wait)
        deadline=$(($(date +%s) + timeout_s))
        last=
        while :; do
            left=$((deadline - $(date +%s)))
            if [ "$left" -le 0 ]; then
                # Retries hide each failure, so show the last one or a refused key looks like a slow boot.
                printf '%s\n' "$last" | grep -v '^[[:space:]]*$' | tail -n 12 >&2 || true
                case "$last" in
                    *'Permission denied (publickey)'*) printf 'gcp: the VM refused the gcloud SSH key; if it has a passphrase, load it with ssh-add\n' >&2 ;;
                esac
                fail "Docker on $name was not ready after ${timeout_s}s"
            fi
            if last=$(remote 'docker info >/dev/null' </dev/null 2>&1 >/dev/null); then exit 0; fi
            left=$((deadline - $(date +%s)))
            [ "$left" -gt 0 ] || continue
            [ "$left" -le 5 ] || left=5
            sleep "$left"
        done ;;
    vm-list) g compute instances list --filter="$builders" '--format=value(name,status,creationTimestamp)' ;;
    status) g compute instances list --filter="$builders" '--format=table(name,zone.basename(),status,machineType.basename(),creationTimestamp)' ;;
    vm-delete) delete_vm ;;
    cleanup)
        rows=$(g compute instances list --filter="$builders" '--format=value(name,zone.basename())')
        [ -n "$rows" ] || exit 0
        printf '%s\n' "$rows" >&2
        if [ "${1:-}" != --yes ]; then
            printf 'Delete these builder VMs and boot disks in %s? [y/N] ' "$project" >&2
            read -r answer || exit 1
            case "$answer" in y | Y | yes | YES) ;; *) exit 1 ;; esac
        fi
        printf '%s\n' "$rows" | while read -r name zone; do
            check_name "$name" "VM name"
            check_name "$zone" zone
            delete_vm </dev/null
        done ;;
    plan)
        create_vm
        remote 'docker info >/dev/null'
        delete_vm
        billing_line ;;
esac

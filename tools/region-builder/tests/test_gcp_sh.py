import json
import os
import shlex
import subprocess
from pathlib import Path

import pytest


SCRIPT = Path(__file__).resolve().parents[1] / "infra/gcp/gcp.sh"
NAME = "ridehud-builder-20261220t010203z"
SECRET = "dummy-r2-secret-for-stdin"
FILTER = "labels.app=ridehud AND labels.role=region-builder"

FAKE = r'''#!/usr/bin/env python3
import json, os, sys
from pathlib import Path

args = sys.argv[1:]
env = os.environ
with open(env["CALLS"], "a") as log:
    print(json.dumps([Path(sys.argv[0]).name, *args]), file=log)

if Path(sys.argv[0]).name == "sudo":
    assert args[:3] == ["-n", "bash", "-c"]
    os.execvp("bash", args[1:])

if args[:2] == ["config", "get-value"]:
    print(env.get("PROJECT", "(unset)"))
elif args[:2] == ["auth", "list"]:
    print(env.get("ACCOUNT", "builder@example.test"))
elif args[1:3] == ["compute", "ssh"]:
    if "--command" in " ".join(args):
        if env.get("FAIL_SSH"):
            print("\nridehud@compute.1: Permission denied (publickey).\n", file=sys.stderr)
            sys.exit(255)
        if env.get("HANG"):
            import time
            time.sleep(60)
        if env.get("FAIL_ONCE") and not Path(env["READY"]).exists():
            Path(env["READY"]).touch()
            sys.exit(255)
        command = next(a.split("=", 1)[1] for a in args if a.startswith("--command="))
        os.execl("/bin/sh", "sh", "-c", command)
elif args[1:4] == ["compute", "instances", "list"]:
    if env.get("DENIED"):
        sys.exit(3)
    for row in env.get("ROWS", "").splitlines():
        name, zone, app, role = row.split()
        if app != "ridehud" or role != "region-builder":
            continue
        if "--format=value(name)" in args:
            if "--zones=" + zone in args and any(a.endswith("AND name=" + name) for a in args):
                print(name)
        elif "--format=value(name,zone.basename())" in args:
            print(name, zone, sep="\t")
        else:
            print(name, "RUNNING", "2026-12-20", sep="\t")
elif args[1:4] == ["compute", "instances", "create"]:
    print("gcloud status line")
    sys.exit(int(env.get("CREATE_RC", 0)))
elif args[1:4] == ["compute", "regions", "describe"]:
    print(json.dumps({"quotas": [{"metric": m, "usage": 0, "limit": 8}
        for m in ("CPUS", "C4A_CPUS", "HYPERDISK_BALANCED_TOTAL_GB", "DISKS_TOTAL_GB")]}))
elif args[1:4] == ["compute", "machine-types", "describe"]:
    sys.exit(int(env.get("TYPE_RC", 0)))
elif args[1:3] == ["projects", "describe"]:
    sys.exit(int(env.get("PROJECT_RC", 0)))
elif args[1:4] == ["compute", "firewall-rules", "list"]:
    print(json.dumps([dict(name="ridehud-builder-allow-iap-ssh", network="networks/ridehud-builder-vpc",
                           sourceRanges=[env.get("SOURCE", "35.235.240.0/20")],
                           allowed=[dict(IPProtocol="tcp", ports=["22"])])]))
elif args[1:5] == ["compute", "networks", "subnets", "describe"]:
    if not env.get("EXISTS"):
        sys.exit(1)
    print(env.get("NETWORK", "ridehud-builder-vpc"))
elif "describe" in args:
    sys.exit(0 if env.get("EXISTS") else 1)
'''


@pytest.fixture
def provider(tmp_path):
    for name, code in {
        "gcloud": FAKE,
        "sudo": FAKE,
        "docker": '#!/bin/sh\n[ "$1" = info ]\n',
        "sleep": "#!/bin/sh\nexit 0\n",
        # Stand-ins for the operator's key: LOCKED means it has a passphrase, AGENT lists what ssh-agent holds.
        "ssh-keygen": '#!/bin/sh\n[ -z "${LOCKED:-}" ]\n',
        "ssh-add": '#!/bin/sh\n[ "$1" = -L ] && printf "%s\\n" "${AGENT:-}"\n',
    }.items():
        f = tmp_path / name
        f.write_text(code)
        f.chmod(0o700)
    log = tmp_path / "calls"

    def run(*args, data=b"", **extra):
        env = {
            "PATH": f"{tmp_path}:{os.environ['PATH']}",
            "CALLS": str(log),
            "READY": str(tmp_path / "ready"),
            "RIDEHUD_GCP_PROJECT": "test-project",
            "R2_SECRET_ACCESS_KEY": SECRET,
            **extra,
        }
        log.unlink(missing_ok=True)
        r = subprocess.run([os.environ.get("RIDEHUD_TEST_BASH", "bash"), SCRIPT, *args],
                           env=env, capture_output=True, input=data, timeout=10)
        calls = log.read_text() if log.exists() else ""
        assert SECRET not in calls
        assert SECRET.encode() not in r.stdout + r.stderr
        run.calls = [json.loads(line) for line in calls.splitlines()]
        return r

    return run


def test_default_create(provider):
    r = provider("vm-create", NAME)
    assert r.returncode == 0 and r.stdout == f"created {NAME}\n".encode()
    assert b"gcloud status line" in r.stderr
    create, = provider.calls
    assert create[:6] == ["gcloud", "--project=test-project", "compute", "instances", "create", NAME]
    assert {
        "--machine-type=c4a-highmem-8", "--zone=us-central1-b", "--no-service-account", "--no-scopes",
        "--subnet=ridehud-builder-subnet", "--boot-disk-type=hyperdisk-balanced", "--boot-disk-size=200GB",
        "--boot-disk-provisioned-iops=3000", "--boot-disk-provisioned-throughput=140", "--boot-disk-auto-delete",
        "--image-family=ubuntu-2404-lts-arm64", "--image-project=ubuntu-os-cloud",
        f"--labels=app=ridehud,role=region-builder,run={NAME}",
    } <= set(create)
    assert "--provisioning-model=SPOT" not in create
    startup = next(a.split("=", 2)[2] for a in create if a.startswith("--metadata=startup-script="))
    assert "docker.io" in startup and "docker-buildx" in startup
    assert "systemctl enable --now docker" in startup
    subprocess.run(["sh", "-n"], input=startup.encode(), check=True)
    failed = provider("vm-create", NAME, CREATE_RC="5")
    assert failed.returncode != 0 and not failed.stdout


def test_overrides_and_spot(provider):
    env = dict(RIDEHUD_GCP_MACHINE_TYPE="c4a-highmem-4", RIDEHUD_GCP_DISK_GB="111",
               RIDEHUD_GCP_SPOT="1", RIDEHUD_GCP_ZONE="us-central1-a")
    assert provider("vm-create", NAME, **env).returncode == 0
    assert {"--machine-type=c4a-highmem-4", "--boot-disk-size=111GB", "--zone=us-central1-a",
            "--provisioning-model=SPOT", "--instance-termination-action=DELETE"} <= set(provider.calls[0])
    r = provider("--project", "new-project", "--zone", "asia-south1-a", "vm-create", NAME,
                 "--machine-type", "n2d-highmem-8", "--disk-gb", "300", **env)
    assert r.returncode == 0
    assert {"--project=new-project", "--zone=asia-south1-a", "--machine-type=n2d-highmem-8",
            "--boot-disk-size=300GB", "--image-family=ubuntu-2404-lts-amd64",
            "--boot-disk-type=pd-balanced"} <= set(provider.calls[0])


def test_project_fallback(provider):
    r = provider("vm-list", RIDEHUD_GCP_PROJECT="", PROJECT="active-project")
    assert r.returncode == 0 and not r.stdout
    assert provider.calls[0] == ["gcloud", "config", "get-value", "project"]
    assert "--project=active-project" in provider.calls[1]
    r = provider("vm-list", RIDEHUD_GCP_PROJECT="")
    assert r.returncode != 0 and b"RIDEHUD_GCP_PROJECT" in r.stderr
    assert len(provider.calls) == 1


@pytest.mark.parametrize("args", [
    ["vm-create", "A"], ["vm-exec", "a;id", "--", "true"], ["vm-delete", "abc-"],
    ["ssh", "9abc"], ["vm-wait", "-option"], ["plan", "x" * 64], ["cleanup", "yes"],
    ["vm-create", NAME, "--disk-gb", "0"], ["vm-wait", NAME, "--timeout-s", "-1"],
    ["vm-exec", NAME, "whoami"], ["vm-exec", NAME, "--", "echo", "err"], ["unknown"],
])
def test_bad_inputs_stop_before_gcloud(provider, args):
    assert provider(*args).returncode != 0 and not provider.calls


def test_remote_bash_bytes_and_exit_code(provider):
    command = """set -o pipefail
v="$(printf '%s' "it's working")"
printf '%s\\n' "$v" 'a "quote" and $HOME' | cat
printf '%s\\n' 'problem' 2> >(tee /dev/null >&2) >&2
cat
exit 37

"""
    payload = bytes(range(256)) * 128
    r = provider("vm-exec", NAME, "--", command, data=payload)
    assert r.returncode == 37, r.stderr
    assert r.stdout == b"it's working\na \"quote\" and $HOME\n" + payload
    assert r.stderr == b"problem\n"
    ssh, sudo = provider.calls
    assert ssh[2:5] == ["compute", "ssh", NAME]
    assert {"--tunnel-through-iap", "--quiet", "--zone=us-central1-b", "-T"} <= set(ssh)
    assert sudo == ["sudo", "-n", "bash", "-c", command]


def test_secret_only_on_stdin(provider):
    r = provider("vm-exec", NAME, "--", 'read -r s && test "$s" = "$R2_SECRET_ACCESS_KEY"',
                 data=(SECRET + "\n").encode())
    assert r.returncode == 0 and not r.stdout and not r.stderr


def test_wait_retries_and_times_out(provider):
    r = provider("vm-wait", NAME, FAIL_ONCE="1")
    assert r.returncode == 0 and not r.stdout
    assert len([c for c in provider.calls if c[0] == "gcloud"]) == 2
    assert provider.calls[-1][-1] == "docker info >/dev/null"
    r = provider("vm-wait", NAME, "--timeout-s", "1", HANG="1")
    assert r.returncode == 1 and b"Docker" in r.stderr and NAME.encode() in r.stderr
    r = provider("vm-wait", NAME, "--timeout-s", "1", FAIL_SSH="1")
    assert r.returncode == 1 and b"Permission denied (publickey)" in r.stderr and b"ssh-add" in r.stderr


def test_locked_ssh_key_stops_before_a_vm_is_billed(provider, tmp_path):
    ssh = tmp_path / "home/.ssh"
    ssh.mkdir(parents=True)
    (ssh / "google_compute_engine").write_text("private\n")
    (ssh / "google_compute_engine.pub").write_text("ssh-rsa AAAAkeyblob user@host\n")
    home = {"HOME": str(tmp_path / "home")}
    for args in (["vm-create", NAME], ["check"]):
        r = provider(*args, LOCKED="1", **home)
        assert r.returncode != 0 and b"ssh-add" in r.stderr
        assert not any("create" in c for c in provider.calls)
    assert provider("vm-create", NAME, LOCKED="1", AGENT="ssh-rsa AAAAkeyblob agent", **home).returncode == 0
    assert provider("vm-create", NAME, **home).returncode == 0


def test_plan_is_the_real_argv_without_calling_gcloud(provider):
    options = ["--machine-type", "c4a-highmem-4", "--disk-gb", "220", "--spot"]
    plan = provider("plan", NAME, *options)
    assert plan.returncode == 0 and not provider.calls
    bill = provider("billing-note", *options)
    assert not provider.calls and plan.stdout.endswith(bill.stdout)
    assert b"billing: c4a-highmem-4 in us-central1-b: see URL;" in bill.stdout
    commands = shlex.split(plan.stdout[:-len(bill.stdout)].decode())
    actual = []
    for args in (["vm-create", NAME, *options], ["vm-exec", NAME, "--", "docker info >/dev/null"], ["vm-delete", NAME]):
        assert provider(*args, ROWS=f"{NAME} us-central1-b ridehud region-builder").returncode == 0
        for call in provider.calls:
            if call[0] == "gcloud":
                actual.extend(call)
    assert commands == actual
    assert b"c4a-highmem-8 in us-central1-b: see URL;" in provider("billing-note").stdout


def test_account_apis_quota_and_machine(provider):
    r = provider("check")
    assert r.returncode == 0
    assert b"C4A_CPUS: 0 of 8" in r.stdout and b"HYPERDISK_BALANCED_TOTAL_GB" in r.stdout
    assert any(c[2:] == ["services", "enable", "compute.googleapis.com", "iap.googleapis.com"] for c in provider.calls)
    assert any(c[2:6] == ["compute", "machine-types", "describe", "c4a-highmem-8"] for c in provider.calls)
    assert any(c[2:6] == ["compute", "regions", "describe", "us-central1"] for c in provider.calls)
    for env in ({"ACCOUNT": ""}, {"PROJECT_RC": "1"}, {"TYPE_RC": "1"}):
        assert provider("check", **env).returncode != 0


def test_idempotent_network(provider):
    assert provider("network").returncode == 0
    vpc, subnet, firewall = [c for c in provider.calls if "create" in c]
    assert {"ridehud-builder-vpc", "--subnet-mode=custom"} <= set(vpc)
    assert {"ridehud-builder-subnet", "--network=ridehud-builder-vpc", "--region=us-central1"} <= set(subnet)
    assert {"--network=ridehud-builder-vpc", "--direction=INGRESS", "--source-ranges=35.235.240.0/20",
            "--allow=tcp:22"} <= set(firewall)
    assert provider("network", EXISTS="1").returncode == 0
    assert not any("create" in c for c in provider.calls)
    assert provider("network", EXISTS="1", SOURCE="0.0.0.0/0").returncode != 0
    assert provider("network", EXISTS="1", NETWORK="default").returncode != 0


ROWS = f"{NAME} us-central1-b ridehud region-builder\nother us-central1-a ridehud region-builder\nci us-central1-a pulse runner"


def test_list_login_and_delete(provider):
    r = provider("vm-list", ROWS=ROWS)
    assert r.stdout.splitlines() == [f"{n}\tRUNNING\t2026-12-20".encode() for n in (NAME, "other")]
    assert "--filter=" + FILTER in provider.calls[0]
    assert provider("status").returncode == 0 and "--filter=" + FILTER in provider.calls[0]
    assert provider("ssh", NAME).returncode == 0
    assert "--tunnel-through-iap" in provider.calls[0] and "--quiet" not in provider.calls[0]
    assert provider("vm-delete", NAME, ROWS=ROWS).returncode == 0
    assert provider.calls[-1][2:] == ["compute", "instances", "delete", NAME, "--zone=us-central1-b",
                                      "--delete-disks=boot", "--quiet"]
    assert provider("vm-delete", NAME).returncode == 0
    assert not any("delete" in c for c in provider.calls)
    assert provider("vm-delete", NAME, DENIED="1").returncode != 0
    assert not any("delete" in c for c in provider.calls)


def test_cleanup_needs_consent_and_covers_all_zones(provider):
    assert provider("cleanup", ROWS=ROWS, data=b"n\n").returncode != 0
    assert not any("delete" in c for c in provider.calls)
    for args in ([], ["--yes"]):
        r = provider("cleanup", *args, ROWS=ROWS, data=b"y\n" if not args else b"")
        assert r.returncode == 0
        deleted = [c[5:7] for c in provider.calls if "delete" in c]
        assert deleted == [[NAME, "--zone=us-central1-b"], ["other", "--zone=us-central1-a"]]
    assert provider("cleanup").returncode == 0 and len(provider.calls) == 1

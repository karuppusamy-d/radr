"""Unit tests for tools/region-builder/infra/hetzner/hetzner.sh against fake hcloud/ssh/ssh-keygen."""

from __future__ import annotations

import json
import os
import stat
import subprocess
from pathlib import Path

import pytest

TOOLS_DIR = Path(__file__).resolve().parent.parent
HETZNER_SH = TOOLS_DIR / "infra" / "hetzner" / "hetzner.sh"
SECRET_TOKEN = "hcloud_secret_token_9988776655"

FAKE_HCLOUD = """#!/bin/sh
echo "hcloud $*" >>"$FAKE_LOG"
case "$1 $2" in
    "location describe")
        exit "${FAKE_LOC_RC:-0}"
        ;;
    "server-type describe")
        if [ "${FAKE_ST_RC:-0}" -ne 0 ]; then
            exit "${FAKE_ST_RC}"
        fi
        if [ -n "${FAKE_ST_JSON:-}" ]; then
            printf '%s\n' "$FAKE_ST_JSON"
        else
            printf '%s\n' '{"name":"ccx43","cores":16,"memory":64,"disk":320,"prices":[{"location":"fsn1"},{"location":"nbg1"}]}'
        fi
        exit 0
        ;;
    "ssh-key create")
        exit "${FAKE_KEY_CREATE_RC:-0}"
        ;;
    "ssh-key delete")
        exit "${FAKE_KEY_DELETE_RC:-0}"
        ;;
    "ssh-key list")
        printf '%s' "${FAKE_KEYS_LIST:-}"
        exit "${FAKE_KEYS_RC:-0}"
        ;;
    "server create")
        exit "${FAKE_SERVER_CREATE_RC:-0}"
        ;;
    "server delete")
        exit "${FAKE_SERVER_DELETE_RC:-0}"
        ;;
    "server ip")
        printf '%s\n' "${FAKE_SERVER_IP:-203.0.113.42}"
        exit 0
        ;;
    "server list")
        printf '%s' "${FAKE_SERVERS_LIST:-}"
        exit "${FAKE_LIST_RC:-0}"
        ;;
esac
exit 0
"""

FAKE_SSH_KEYGEN = """#!/bin/sh
echo "ssh-keygen $*" >>"$FAKE_LOG"
out=""
while [ "$#" -gt 0 ]; do
    if [ "$1" = "-f" ]; then
        out="$2"
        shift 2
        continue
    fi
    shift
done
if [ -n "$out" ]; then
    printf 'PRIVATE-KEY\n' >"$out"
    printf 'ssh-ed25519 AAAA-FAKE-PUB\n' >"${out}.pub"
fi
exit 0
"""

FAKE_SSH = """#!/bin/sh
echo "ssh $*" >>"$FAKE_LOG"
if [ -n "${FAKE_SSH_COUNT_FILE:-}" ]; then
    n=0
    [ -f "$FAKE_SSH_COUNT_FILE" ] && n="$(cat "$FAKE_SSH_COUNT_FILE")"
    n=$((n + 1))
    printf '%s\n' "$n" >"$FAKE_SSH_COUNT_FILE"
    if [ -n "${FAKE_SSH_FAIL_FIRST:-}" ] && [ "$n" -le "$FAKE_SSH_FAIL_FIRST" ]; then
        exit 255
    fi
fi
if [ "${FAKE_SSH_EXEC_LOCAL:-0}" = "1" ]; then
    # Run the last argument locally through sh -c to verify base64 transport, stdin, stdout, and exit code.
    last=""
    for arg in "$@"; do
        last="$arg"
    done
    exec sh -c "$last"
fi
exit "${FAKE_SSH_RC:-0}"
"""


def _make_fake_env(tmp_path: Path, **extra: str) -> tuple[dict[str, str], Path, Path]:
    bin_dir = tmp_path / "bin"
    bin_dir.mkdir(exist_ok=True)
    log_file = tmp_path / "calls.log"
    state_dir = tmp_path / "state"
    state_dir.mkdir(exist_ok=True)
    for name, body in (("hcloud", FAKE_HCLOUD), ("ssh-keygen", FAKE_SSH_KEYGEN), ("ssh", FAKE_SSH)):
        script = bin_dir / name
        script.write_text(body, encoding="ascii")
        script.chmod(script.stat().st_mode | stat.S_IXUSR)

    env = {
        "PATH": f"{bin_dir}:{os.environ.get('PATH', '/usr/bin:/bin')}",
        "FAKE_LOG": str(log_file),
        "RIDEHUD_VM_STATE_DIR": str(state_dir),
        "HCLOUD_TOKEN": SECRET_TOKEN,
    }
    env.update(extra)
    return env, log_file, state_dir


def _run(args: list[str], env: dict[str, str], input_text: str | None = None) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        ["sh", str(HETZNER_SH), *args],
        env=env,
        input=input_text,
        capture_output=True,
        text=True,
        check=False,
    )


def test_vm_create_creates_key_and_labelled_server_and_redacts_token(tmp_path: Path) -> None:
    env, log_file, state_dir = _make_fake_env(tmp_path)
    res = _run(["--location", "nbg1", "vm-create", "ridehud-builder-20261220t000000z"], env)
    assert res.returncode == 0, res.stderr
    assert res.stdout.strip() == "created ridehud-builder-20261220t000000z"

    calls = log_file.read_text(encoding="ascii")
    assert SECRET_TOKEN not in calls
    assert SECRET_TOKEN not in res.stdout + res.stderr
    assert "ssh-keygen -q -t ed25519" in calls
    assert "hcloud ssh-key create --name ridehud-builder-key-20261220t000000z" in calls
    assert "hcloud server create --name ridehud-builder-20261220t000000z --type ccx43 --image docker-ce --location nbg1" in calls
    assert "--label app=ridehud --label role=region-builder --label run=ridehud-builder-20261220t000000z" in calls
    assert (state_dir / "ridehud-builder-20261220t000000z.ip").read_text(encoding="ascii").strip() == "203.0.113.42"
    assert (state_dir / "ridehud-builder-20261220t000000z.key_name").read_text(encoding="ascii").strip() == "ridehud-builder-key-20261220t000000z"


def test_vm_create_rejects_bad_names_and_spot(tmp_path: Path) -> None:
    env, log_file, _ = _make_fake_env(tmp_path)
    for bad in ("BadName", "ridehud;id", "-lead", "trail-", "1digit", "a" * 64):
        res = _run(["vm-create", bad], env)
        assert res.returncode != 0
    assert not log_file.exists()

    spot_res = _run(["vm-create", "ridehud-builder-test1", "--spot"], env)
    assert spot_res.returncode != 0
    assert "--spot" in spot_res.stderr
    assert not log_file.exists()

    # --disk-gb warns on stderr and still succeeds.
    disk_res = _run(["vm-create", "ridehud-builder-test2", "--machine-type", "ccx33", "--disk-gb", "200"], env)
    assert disk_res.returncode == 0, disk_res.stderr
    assert "ignoring --disk-gb 200" in disk_res.stderr
    assert "--type ccx33" in log_file.read_text(encoding="ascii")


def test_vm_exec_preserves_quoting_stdin_stdout_and_exit_code(tmp_path: Path) -> None:
    env, log_file, state_dir = _make_fake_env(tmp_path, FAKE_SSH_EXEC_LOCAL="1")
    (state_dir / "id_ed25519").write_text("KEY\n", encoding="ascii")
    (state_dir / "ridehud-builder-exec1.ip").write_text("203.0.113.42\n", encoding="ascii")

    # Arbitrary quotes, pipes, process substitution, and stdin passthrough.
    remote_cmd = """set -o pipefail; data="$(cat)"; printf '%s:%s\\n' "$data" "single'quote \\"double\\" $(echo ok)" 2> >(cat >&2)"""
    res = _run(["vm-exec", "ridehud-builder-exec1", "--", remote_cmd], env, input_text="stdin-payload")
    assert res.returncode == 0, res.stderr
    assert res.stdout.strip() == """stdin-payload:single'quote "double" ok"""
    assert SECRET_TOKEN not in log_file.read_text(encoding="ascii")

    # Exit code propagation.
    fail_res = _run(["vm-exec", "ridehud-builder-exec1", "--", "exit 42"], env)
    assert fail_res.returncode == 42


def test_vm_wait_polls_until_ready_and_times_out(tmp_path: Path) -> None:
    count_file = tmp_path / "ssh_count"
    env, _, state_dir = _make_fake_env(
        tmp_path,
        FAKE_SSH_COUNT_FILE=str(count_file),
        FAKE_SSH_FAIL_FIRST="2",
        RIDEHUD_VM_WAIT_SLEEP="0",
    )
    (state_dir / "id_ed25519").write_text("KEY\n", encoding="ascii")
    (state_dir / "ridehud-builder-wait1.ip").write_text("203.0.113.42\n", encoding="ascii")

    res = _run(["vm-wait", "ridehud-builder-wait1", "--timeout-s", "10"], env)
    assert res.returncode == 0, res.stderr
    assert int(count_file.read_text(encoding="ascii").strip()) == 3

    # Timeout case.
    env_to, _, _ = _make_fake_env(tmp_path, FAKE_SSH_RC="255", RIDEHUD_VM_WAIT_SLEEP="1")
    res_to = _run(["vm-wait", "ridehud-builder-wait1", "--timeout-s", "1"], env_to)
    assert res_to.returncode == 1
    assert "timed out" in res_to.stderr


def test_vm_delete_is_idempotent_and_cleans_state(tmp_path: Path) -> None:
    env, log_file, state_dir = _make_fake_env(tmp_path, FAKE_SERVER_DELETE_RC="1", FAKE_KEY_DELETE_RC="1")
    (state_dir / "ridehud-builder-del1.ip").write_text("203.0.113.42\n", encoding="ascii")
    (state_dir / "ridehud-builder-del1.key_name").write_text("ridehud-builder-key-del1\n", encoding="ascii")

    res = _run(["vm-delete", "ridehud-builder-del1"], env)
    assert res.returncode == 0
    calls = log_file.read_text(encoding="ascii")
    assert "server delete" not in calls
    assert "ssh-key delete" not in calls
    assert not (state_dir / "ridehud-builder-del1.ip").exists()
    assert not (state_dir / "ridehud-builder-del1.key_name").exists()


def test_plan_and_billing_note_need_no_token_or_api(tmp_path: Path) -> None:
    env, log_file, _ = _make_fake_env(tmp_path)
    del env["HCLOUD_TOKEN"]

    plan_res = _run(["--location", "fsn1", "plan", "ridehud-builder-20261220t000000z"], env)
    assert plan_res.returncode == 0, plan_res.stderr
    assert "HCLOUD_TOKEN=<REDACTED>" in plan_res.stdout
    assert "hcloud server create" in plan_res.stdout
    assert "hcloud server delete" in plan_res.stdout
    assert "billing: ccx43 in fsn1: see URL" in plan_res.stdout
    assert "price-adjustment" in plan_res.stdout
    assert not log_file.exists()

    note_res = _run(["--location", "fsn1", "billing-note"], env)
    assert note_res.returncode == 0
    assert note_res.stdout.strip().startswith("billing: ccx43 in fsn1: see URL")

    # Non-default type prints 'see URL' instead of a wrong rate.
    note_other = _run(["--location", "nbg1", "billing-note", "--machine-type", "ccx33"], env)
    assert note_other.returncode == 0
    assert "billing: ccx33 in nbg1: see URL;" in note_other.stdout

    # plan rejects --spot just like vm-create.
    assert _run(["plan", "ridehud-builder-test1", "--spot"], env).returncode != 0


def test_check_status_and_cleanup(tmp_path: Path) -> None:
    env, log_file, _ = _make_fake_env(tmp_path)
    chk = _run(["--location", "fsn1", "check"], env)
    assert chk.returncode == 0, chk.stderr
    assert "offered in fsn1" in chk.stdout
    assert "billing: ccx43 in fsn1:" in chk.stdout

    # Unavailable location fails clearly.
    bad_loc = _run(["--location", "ash", "check"], env)
    assert bad_loc.returncode != 0
    assert "not offered in ash" in bad_loc.stderr

    # Status lists labelled servers and only ridehud-builder-key-* SSH keys.
    env_st, _, _ = _make_fake_env(
        tmp_path,
        FAKE_SERVERS_LIST="ridehud-builder-old running ccx43 fsn1-dc14 2026-12-19\n",
        FAKE_KEYS_LIST="personal-laptop aa:bb\nridehud-builder-key-old cc:dd\n",
    )
    st = _run(["status"], env_st)
    assert st.returncode == 0, st.stderr
    assert "ridehud-builder-old" in st.stdout
    assert "ridehud-builder-key-old" in st.stdout
    assert "personal-laptop" not in st.stdout

    # Cleanup aborts on 'n'.
    env_cl, log_cl, _ = _make_fake_env(
        tmp_path,
        FAKE_SERVERS_LIST="ridehud-builder-old\n",
        FAKE_KEYS_LIST="personal-laptop\nridehud-builder-key-old\n",
    )
    log_cl.unlink(missing_ok=True)
    abort = _run(["cleanup"], env_cl, input_text="n\n")
    assert abort.returncode == 1
    assert "server delete" not in log_cl.read_text(encoding="ascii")

    # Cleanup --yes deletes only labelled servers and ridehud-builder-key-* keys.
    log_cl.unlink(missing_ok=True)
    yes = _run(["cleanup", "--yes"], env_cl)
    assert yes.returncode == 0, yes.stderr
    cl_calls = log_cl.read_text(encoding="ascii")
    assert "hcloud server delete ridehud-builder-old" in cl_calls
    assert "hcloud ssh-key delete ridehud-builder-key-old" in cl_calls
    assert "personal-laptop" not in cl_calls

    # Cleanup when nothing exists exits 0 without deleting.
    env_empty, log_empty, _ = _make_fake_env(tmp_path)
    log_empty.unlink(missing_ok=True)
    noop = _run(["cleanup", "--yes"], env_empty)
    assert noop.returncode == 0
    assert "no labelled builder servers" in noop.stdout
    assert "delete" not in log_empty.read_text(encoding="ascii")


def test_vm_delete_checks_builder_labels_and_name(tmp_path):
    env, log, _ = _make_fake_env(tmp_path, FAKE_SERVERS_LIST="ridehud-builder-other\n",
                                  FAKE_KEYS_LIST="ridehud-builder-key-mine\n")
    assert _run(["vm-delete", "ridehud-builder-mine"], env).returncode == 0
    calls = log.read_text()
    assert "server list -l app=ridehud,role=region-builder" in calls
    assert "server delete" not in calls
    assert "ssh-key delete ridehud-builder-key-mine" in calls


@pytest.mark.parametrize("command", [["vm-delete", "ridehud-builder-one"], ["cleanup", "--yes"]])
def test_hetzner_cleanup_propagates_deletion_errors(tmp_path, command):
    env, log, _ = _make_fake_env(tmp_path, FAKE_SERVERS_LIST="ridehud-builder-one\n",
                                  FAKE_KEYS_LIST="ridehud-builder-key-one\n", FAKE_SERVER_DELETE_RC="1")
    assert _run(command, env).returncode != 0
    calls = log.read_text()
    assert "server delete ridehud-builder-one" in calls
    assert "ssh-key delete ridehud-builder-key-one" in calls


@pytest.mark.parametrize("command", [["vm-delete", "ridehud-builder-one"], ["cleanup", "--yes"]])
def test_hetzner_cleanup_propagates_listing_errors(tmp_path, command):
    env, log, _ = _make_fake_env(tmp_path, FAKE_LIST_RC="1")
    assert _run(command, env).returncode != 0
    assert "server delete" not in log.read_text()


def test_vm_wait_limits_a_stalled_ssh_attempt(tmp_path):
    env, _, state = _make_fake_env(tmp_path)
    (state / "id_ed25519").touch()
    (state / "ridehud-builder-one.ip").write_text("203.0.113.42")
    (tmp_path / "bin" / "ssh").write_text("#!/bin/sh\nexec sleep 2\n")
    res = _run(["vm-wait", "ridehud-builder-one", "--timeout-s", "1"], env)
    assert res.returncode != 0 and "timed out" in res.stderr


def test_failed_key_listing_still_deletes_billable_vm(tmp_path):
    env, log, _ = _make_fake_env(tmp_path, FAKE_SERVERS_LIST="ridehud-builder-one\n", FAKE_KEYS_RC="1")
    assert _run(["vm-delete", "ridehud-builder-one"], env).returncode != 0
    assert "server delete ridehud-builder-one" in log.read_text()

"""Tests for tools/region-builder/monthly-build.sh across providers, dry runs, and full mocked runs."""

from __future__ import annotations

import json
import os
import re
import shutil
import stat
import subprocess
from pathlib import Path

import pytest

TOOLS_DIR = Path(__file__).resolve().parent.parent
DRIVER = TOOLS_DIR / "monthly-build.sh"
REAL_GCP = TOOLS_DIR / "infra" / "gcp" / "gcp.sh"
TEST_BASH = os.environ.get("RIDEHUD_TEST_BASH", "bash")

DUMMY_SECRETS = {
    "HCLOUD_TOKEN": "hcloud_dummy_token_9f8e7d6c5b4a",
    "R2_ACCOUNT_ID": "r2acct_dummy_112233445566",
    "R2_ACCESS_KEY_ID": "r2key_dummy_aabbccddeeff",
    "R2_SECRET_ACCESS_KEY": "r2secret_dummy_998877665544",
    "R2_BUCKET": "ridehud-packs-test",
}

STUB_GCP_SH = """#!/bin/sh
set -eu
project="${RIDEHUD_GCP_PROJECT:-test-proj}"
zone="${RIDEHUD_GCP_ZONE:-us-central1-b}"
mtype="${RIDEHUD_GCP_MACHINE_TYPE:-c4a-highmem-8}"
while [ "$#" -gt 0 ]; do
    case "$1" in
        --project) project="$2"; shift 2 ;;
        --zone) zone="$2"; shift 2 ;;
        *) break ;;
    esac
done
cmd="$1"; shift
case "$cmd" in
    plan)
        name="$1"; shift
        spot=0
        while [ "$#" -gt 0 ]; do
            case "$1" in
                --machine-type) mtype="$2"; shift 2 ;;
                --disk-gb) shift 2 ;;
                --spot) spot=1; shift ;;
                *) shift ;;
            esac
        done
        echo "provider: gcp (project=$project, zone=$zone, machine_type=$mtype, spot=$spot)"
        echo "  vm-create: gcloud --project=$project compute instances create $name --zone=$zone --machine-type=$mtype --no-service-account --no-scopes"
        echo "  vm-delete: gcloud --project=$project compute instances delete $name --zone=$zone --quiet"
        echo "billing: $mtype in $zone: see URL; https://cloud.google.com/compute/vm-instance-pricing"
        ;;
    billing-note)
        echo "billing: $mtype in $zone: see URL; https://cloud.google.com/compute/vm-instance-pricing"
        ;;
    *)
        echo "stub-gcp: unsupported $cmd" >&2
        exit 2
        ;;
esac
"""

FAKE_PROVIDER_FULL = """#!/bin/sh
set -eu
# Record every invocation's argv (never stdin) so tests can assert secrets never appear in argv.
while [ "$#" -gt 0 ]; do
    case "$1" in
        --location|--project|--zone) shift 2 ;;
        *) break ;;
    esac
done
cmd="$1"; shift
printf 'CALL %s %s\n' "$cmd" "$*" >>"$FAKE_PROV_LOG"

case "$cmd" in
    vm-list)
        printf '%s' "${FAKE_ORPHANS:-}"
        ;;
    vm-create)
        name="$1"
        printf 'created %s\n' "$name"
        ;;
    vm-wait)
        exit 0
        ;;
    vm-delete)
        exit "${FAKE_DELETE_RC:-0}"
        ;;
    billing-note)
        echo "billing: ccx43 in fsn1: see URL; https://docs.hetzner.com/general/infrastructure-and-availability/price-adjustment/"
        ;;
    vm-exec)
        name="$1"; shift
        [ "$1" = "--" ] && shift
        remote_cmd="$1"
        printf 'EXEC %s\n' "$remote_cmd" >>"$FAKE_PROV_LOG"
        # Persist simulated remote filesystem under FAKE_REMOTE_FS.
        mkdir -p "$FAKE_REMOTE_FS/data/out/logs" "$FAKE_REMOTE_FS/src"

        case "$remote_cmd" in
            *"tar -xz -C"*)
                cat >"$FAKE_REMOTE_FS/archive.tgz"
                exit 0
                ;;
            *"umask 077 && cat >"*)
                cat >"$FAKE_REMOTE_FS/r2.env"
                exit 0
                ;;
            *"rm -f '/dev/shm/ridehud-r2-"*)
                rm -f "$FAKE_REMOTE_FS/r2.env"
                exit 0
                ;;
            *"docker build"*)
                if [ "${FAKE_FAIL_DOCKER_BUILD:-0}" = "1" ]; then
                    echo "fake docker build error" >"$FAKE_REMOTE_FS/data/out/logs/docker-build.log"
                    exit 1
                fi
                exit 0
                ;;
            *"list-regions"*)
                echo "in-goa"
                echo "mc-monaco"
                exit "${FAKE_LIST_RC:-0}"
                ;;
            *"build --region "*)
                rid="$(printf '%s' "$remote_cmd" | sed -n "s/.*build --region '\\([^']*\\)'.*/\\1/p")"
                printf 'build log for %s\n' "$rid" >"$FAKE_REMOTE_FS/data/out/logs/${rid}.log"
                if [ "$rid" = "${FAKE_FAIL_REGION:-}" ]; then
                    printf 'FAILED %s\n' "$rid" >>"$FAKE_REMOTE_FS/data/out/logs/${rid}.log"
                    exit 1
                fi
                if [ "${FAKE_BAD_PACK:-0}" = "1" ]; then
                    echo "unexpected output"
                    exit 0
                fi
                pack_dir="/data/out/${rid}/20261220T031500Z"
                mkdir -p "$FAKE_REMOTE_FS/data/out/${rid}/20261220T031500Z"
                printf '{"region_id":"%s","build_id":"20261220T031500Z"}\n' "$rid" >"$FAKE_REMOTE_FS/data/out/${rid}/20261220T031500Z/manifest.json"
                printf '{"ok":true}\n' >"$FAKE_REMOTE_FS/data/out/${rid}/20261220T031500Z/build-report.json"
                printf '%s\n' "$pack_dir"
                exit 0
                ;;
            *"fetch-catalog"*)
                if [ "${FAKE_FAIL_FETCH:-0}" = "1" ]; then
                    exit 1
                fi
                printf '{"schema_version":1,"generated_at":"2026-12-19T00:00:00Z","regions":[]}\n' >"$FAKE_REMOTE_FS/data/out/published-catalog.json"
                exit 0
                ;;
            *" catalog --out "*)
                printf '{"schema_version":1,"generated_at":"2026-12-20T04:00:00Z","regions":[{"region_id":"in-goa","build_id":"20261220T031500Z","download_bytes":1048576,"install_bytes":2097152}]}\n' >"$FAKE_REMOTE_FS/data/out/catalog.json"
                exit 0
                ;;
            *"publish --pack "*|*"publish-catalog"*)
                exit 0
                ;;
            *"tar --null -T - -czf -"*)
                (cd "$FAKE_REMOTE_FS/data/out" && find . -maxdepth 3 \\( -name 'catalog.json' -o -name 'manifest.json' -o -name 'build-report.json' -o -path './logs/*' \\) -type f -print0 | tar --null -T - -czf -)
                exit 0
                ;;
            *"tar -cz -C"*"logs"*)
                (cd "$FAKE_REMOTE_FS/data/out" && tar -cz logs)
                exit 0
                ;;
            *)
                exit 0
                ;;
        esac
        ;;
    *)
        exit 2
        ;;
esac
"""


def _clean_env(extra: dict[str, str] | None = None) -> dict[str, str]:
    env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin")}
    if extra:
        env.update(extra)
    return env


def _run_driver(args: list[str], env: dict[str, str]) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [TEST_BASH, str(DRIVER), *args],
        env=env,
        text=True,
        capture_output=True,
        check=False,
    )


def _write_exec(path: Path, body: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(body, encoding="ascii")
    path.chmod(path.stat().st_mode | stat.S_IXUSR)


def test_missing_provider_and_mismatched_flags_fail() -> None:
    res = _run_driver(["--dry-run", "--regions", "mc-monaco"], _clean_env(DUMMY_SECRETS))
    assert res.returncode != 0
    assert "--provider" in res.stderr

    bad = _run_driver(["--provider", "aws", "--dry-run", "--regions", "mc-monaco"], _clean_env(DUMMY_SECRETS))
    assert bad.returncode != 0
    assert "unsupported --provider" in bad.stderr

    # Hetzner rejects --project / --zone; GCP rejects --location.
    h_proj = _run_driver(["--provider", "hetzner", "--project", "p", "--dry-run", "--regions", "mc-monaco"], _clean_env(DUMMY_SECRETS))
    assert h_proj.returncode != 0
    assert "--project" in h_proj.stderr

    g_loc = _run_driver(["--provider", "gcp", "--location", "fsn1", "--dry-run", "--regions", "mc-monaco"], _clean_env(DUMMY_SECRETS))
    assert g_loc.returncode != 0
    assert "--location" in g_loc.stderr


def test_help_and_missing_env_vars() -> None:
    res = _run_driver(["--help"], _clean_env())
    assert res.returncode == 0
    for token in ("--provider", "--regions", "--all-enabled", "--machine-type", "--disk-gb", "--spot", "--project", "--zone", "--location", "--keep-server", "--allow-dirty", "--skip-publish", "RIDEHUD_PROVIDER", "HCLOUD_TOKEN", "R2_BUCKET"):
        assert token in res.stdout

    # Missing HCLOUD_TOKEN on hetzner.
    no_hcloud = {k: v for k, v in DUMMY_SECRETS.items() if k != "HCLOUD_TOKEN"}
    r1 = _run_driver(["--provider", "hetzner", "--dry-run", "--regions", "mc-monaco"], _clean_env(no_hcloud))
    assert r1.returncode != 0
    assert "HCLOUD_TOKEN" in r1.stderr
    assert "--skip-publish" not in r1.stderr

    # Missing R2 secret when publishing on gcp; the error names the way out.
    no_r2 = {k: v for k, v in DUMMY_SECRETS.items() if k != "R2_SECRET_ACCESS_KEY"}
    r2 = _run_driver(["--provider", "gcp", "--dry-run", "--regions", "mc-monaco"], _clean_env(no_r2))
    assert r2.returncode != 0
    assert "R2_SECRET_ACCESS_KEY" in r2.stderr
    assert "--skip-publish" in r2.stderr
    assert "infra/r2/README.md" in r2.stderr


def test_dry_run_hetzner_provider_order_and_redaction() -> None:
    res = _run_driver(
        ["--provider", "hetzner", "--location", "fsn1", "--dry-run", "--regions", "in-goa,mc-monaco"],
        _clean_env(DUMMY_SECRETS),
    )
    assert res.returncode == 0, res.stderr
    combined = res.stdout + res.stderr

    for key in ("HCLOUD_TOKEN", "R2_ACCOUNT_ID", "R2_ACCESS_KEY_ID", "R2_SECRET_ACCESS_KEY"):
        assert DUMMY_SECRETS[key] not in combined, f"secret {key} leaked"

    markers = [
        "Provider plan (hetzner):",
        "billing: ccx43 in fsn1: see URL",
        "Step 1:",
        "status --porcelain -- tools/region-builder",
        "vm-list",
        "Step 2:",
        "vm-delete",
        "Step 3:",
        "vm-create",
        "vm-wait",
        "Step 4:",
        "archive --format=tar.gz HEAD tools/region-builder",
        "docker build",
        "Step 5:",
        "keep going on individual region failure",
        "build --region in-goa",
        "build --region mc-monaco",
        "Step 6:",
        "chmod 600",
        "fetch-catalog --output /data/out/published-catalog.json",
        "catalog --out /data/out --output /data/out/catalog.json --merge /data/out/published-catalog.json",
        "Step 7:",
        "publish --pack /data/out/in-goa/",
        "publish --pack /data/out/mc-monaco/",
        "publish-catalog --catalog /data/out/catalog.json",
        "Step 8:",
        "Step 9:",
        "exit 1 if any region failed",
    ]
    pos = -1
    for m in markers:
        nxt = res.stdout.find(m, pos + 1)
        assert nxt > pos, f"missing or out-of-order marker: {m!r}"
        pos = nxt


def test_dry_run_gcp_provider_real_or_stub(tmp_path: Path) -> None:
    env_vars = {k: v for k, v in DUMMY_SECRETS.items() if k != "HCLOUD_TOKEN"}
    env_vars["RIDEHUD_PROVIDER"] = "gcp"
    if not REAL_GCP.is_file():
        _write_exec(tmp_path / "infra" / "gcp" / "gcp.sh", STUB_GCP_SH)
        env_vars["RIDEHUD_INFRA_DIR"] = str(tmp_path / "infra")

    # Works via RIDEHUD_PROVIDER without HCLOUD_TOKEN and forwards --project, --zone, --spot.
    res = _run_driver(
        ["--project", "my-ridehud-proj", "--zone", "us-central1-b", "--spot", "--dry-run", "--regions", "in-goa,mc-monaco"],
        _clean_env(env_vars),
    )
    assert res.returncode == 0, res.stderr
    combined = res.stdout + res.stderr
    for key in ("R2_ACCOUNT_ID", "R2_ACCESS_KEY_ID", "R2_SECRET_ACCESS_KEY"):
        assert DUMMY_SECRETS[key] not in combined
    assert "Provider plan (gcp):" in res.stdout
    assert "billing:" in res.stdout
    assert "--project my-ridehud-proj --zone us-central1-b" in res.stdout
    assert "--spot" in res.stdout
    assert "fetch-catalog" in res.stdout
    assert "--merge /data/out/published-catalog.json" in res.stdout


def test_dry_run_skip_publish_omits_fetch_and_merge(tmp_path: Path) -> None:
    res = _run_driver(
        ["--provider", "hetzner", "--dry-run", "--all-enabled", "--skip-publish"],
        _clean_env({"HCLOUD_TOKEN": DUMMY_SECRETS["HCLOUD_TOKEN"]}),
    )
    assert res.returncode == 0, res.stderr
    assert "list-regions --enabled-only" in res.stdout
    assert "fetch-catalog" not in res.stdout
    assert "--merge" not in res.stdout
    assert "Publish skipped (--skip-publish)" in res.stdout


def _setup_full_run_sandbox(tmp_path: Path, *, dirty_git: bool = False) -> tuple[dict[str, str], Path, Path, Path]:
    infra_dir = tmp_path / "infra"
    _write_exec(infra_dir / "hetzner" / "hetzner.sh", FAKE_PROVIDER_FULL)

    bin_dir = tmp_path / "bin"
    dirty_out = " M tools/region-builder/monthly-build.sh\n" if dirty_git else ""
    fake_git = f"""#!/bin/sh
echo "git $*" >>"$FAKE_PROV_LOG"
case "$*" in
    *"status --porcelain"*)
        printf '%s' '{dirty_out}'
        ;;
    *"rev-parse HEAD"*)
        echo "abcdef1234567890abcdef1234567890abcdef12"
        ;;
    *"archive --format=tar.gz"*)
        # Emit a real tiny gzipped tar stream on stdout.
        tar -czf - -T /dev/null
        ;;
esac
exit 0
"""
    _write_exec(bin_dir / "git", fake_git)

    prov_log = tmp_path / "provider.log"
    remote_fs = tmp_path / "remote"
    out_dir = tmp_path / "local_out"

    env = _clean_env(DUMMY_SECRETS)
    env["PATH"] = f"{bin_dir}:{env['PATH']}"
    env["RIDEHUD_INFRA_DIR"] = str(infra_dir)
    env["RIDEHUD_OUT_DIR"] = str(out_dir)
    env["FAKE_PROV_LOG"] = str(prov_log)
    env["FAKE_REMOTE_FS"] = str(remote_fs)
    return env, prov_log, remote_fs, out_dir


def test_full_run_keep_going_publish_order_logs_delete_and_secret_hygiene(tmp_path: Path) -> None:
    env, prov_log, remote_fs, out_dir = _setup_full_run_sandbox(tmp_path)
    env["FAKE_ORPHANS"] = "ridehud-builder-stale running 2026-12-18\n"
    env["FAKE_FAIL_REGION"] = "mc-monaco"

    res = _run_driver(["--provider", "hetzner", "--regions", "in-goa,mc-monaco"], env)
    # Exits 1 because mc-monaco failed, after building and publishing in-goa.
    assert res.returncode == 1
    combined = res.stdout + res.stderr
    calls = prov_log.read_text(encoding="ascii")

    # Secrets never appear in any provider/git argv or console output.
    for key in ("HCLOUD_TOKEN", "R2_ACCOUNT_ID", "R2_ACCESS_KEY_ID", "R2_SECRET_ACCESS_KEY"):
        assert DUMMY_SECRETS[key] not in calls, f"{key} leaked into argv log"
        assert DUMMY_SECRETS[key] not in combined, f"{key} leaked into output"

    # Orphan warning appeared.
    assert "ridehud-builder-stale" in res.stderr

    # Exact lifecycle ordering: create -> wait -> archive -> docker build -> both region builds -> R2 env -> fetch -> merge -> publish pack -> publish catalog -> rm env -> vm-delete.
    order = [
        "CALL vm-list",
        "CALL vm-create ridehud-builder-",
        "CALL vm-wait ridehud-builder-",
        "tar -xz -C '/srv/ridehud/src'",
        "docker build -t",
        "build --region 'in-goa'",
        "build --region 'mc-monaco'",
        "umask 077 && cat > '/dev/shm/ridehud-r2-",
        "fetch-catalog --output /data/out/published-catalog.json",
        "catalog --out /data/out --output /data/out/catalog.json --merge /data/out/published-catalog.json",
        "publish --pack '/data/out/in-goa/20261220T031500Z'",
        "publish-catalog --catalog /data/out/catalog.json",
        "rm -f '/dev/shm/ridehud-r2-",
        "CALL vm-delete ridehud-builder-",
    ]
    pos = -1
    for item in order:
        nxt = calls.find(item, pos + 1)
        assert nxt > pos, f"missing or out-of-order call {item!r} in:\n{calls}"
        pos = nxt

    # Failed mc-monaco was never published.
    assert "publish --pack '/data/out/mc-monaco" not in calls
    # Remote tmpfs secret file was removed after publish.
    assert not (remote_fs / "r2.env").exists()
    # Logs for BOTH succeeded and failed regions, plus catalog.json, were copied back locally.
    assert (out_dir / "logs" / "in-goa.log").is_file()
    assert (out_dir / "logs" / "mc-monaco.log").is_file()
    assert (out_dir / "catalog.json").is_file()
    assert (out_dir / "in-goa" / "20261220T031500Z" / "manifest.json").is_file()
    # Summary contains commit, succeeded/failed breakdown, and billing note.
    assert "commit abcdef123456" in res.stdout
    assert "Succeeded (1): in-goa" in res.stdout
    assert "Failed (1): mc-monaco" in res.stderr
    assert "billing: ccx43 in fsn1:" in res.stdout


def test_full_run_keep_server_skips_vm_delete(tmp_path: Path) -> None:
    env, prov_log, _, out_dir = _setup_full_run_sandbox(tmp_path)
    res = _run_driver(["--provider", "hetzner", "--regions", "in-goa", "--keep-server"], env)
    assert res.returncode == 0, res.stderr
    calls = prov_log.read_text(encoding="ascii")
    assert "CALL vm-create " in calls
    assert "CALL vm-delete " not in calls
    assert "--keep-server set; leaving VM" in res.stdout
    assert (out_dir / "logs" / "in-goa.log").is_file()
    # The per-run state dir (the hetzner SSH key) must survive so the kept server stays reachable.
    state = re.search(r"RIDEHUD_VM_STATE_DIR='([^']+)' sh \S+hetzner\.sh ssh ridehud-builder-", res.stdout)
    assert state, res.stdout
    assert Path(state.group(1)).is_dir()
    shutil.rmtree(state.group(1))


def test_full_run_all_regions_failed_skips_publish_and_exits_1(tmp_path: Path) -> None:
    env, prov_log, _, out_dir = _setup_full_run_sandbox(tmp_path)
    env["FAKE_FAIL_REGION"] = "in-goa"
    res = _run_driver(["--provider", "hetzner", "--regions", "in-goa"], env)
    assert res.returncode == 1, res.stderr
    calls = prov_log.read_text(encoding="ascii")
    assert "All selected regions failed" in res.stderr
    assert "Succeeded (0): none" in res.stdout
    for step in ("umask 077", "fetch-catalog", "publish --pack", "publish-catalog"):
        assert step not in calls, step
    assert "CALL vm-delete " in calls
    assert (out_dir / "logs" / "in-goa.log").is_file()


def test_dirty_tree_refuses_and_allow_dirty_proceeds(tmp_path: Path) -> None:
    env, prov_log, _, _ = _setup_full_run_sandbox(tmp_path, dirty_git=True)
    refused = _run_driver(["--provider", "hetzner", "--regions", "in-goa"], env)
    assert refused.returncode != 0
    assert "uncommitted changes" in refused.stderr
    assert "CALL vm-create" not in (prov_log.read_text(encoding="ascii") if prov_log.exists() else "")

    prov_log.unlink(missing_ok=True)
    allowed = _run_driver(["--provider", "hetzner", "--regions", "in-goa", "--allow-dirty"], env)
    assert allowed.returncode == 0, allowed.stderr
    assert "WARNING: uncommitted changes" in allowed.stderr
    assert "CALL vm-create" in prov_log.read_text(encoding="ascii")


def test_exit_trap_rescues_logs_and_deletes_vm_on_early_failure(tmp_path: Path) -> None:
    env, prov_log, _, out_dir = _setup_full_run_sandbox(tmp_path)
    env["FAKE_FAIL_DOCKER_BUILD"] = "1"
    res = _run_driver(["--provider", "hetzner", "--regions", "in-goa"], env)
    assert res.returncode != 0
    calls = prov_log.read_text(encoding="ascii")
    assert "CALL vm-delete " in calls
    assert (out_dir / "logs" / "docker-build.log").is_file()


def test_partial_list_failure_aborts_before_any_build(tmp_path):
    env, log, _, _ = _setup_full_run_sandbox(tmp_path)
    env["FAKE_LIST_RC"] = "1"
    res = _run_driver(["--provider", "hetzner", "--all-enabled"], env)
    assert res.returncode != 0
    calls = log.read_text()
    assert "build --region" not in calls and "publish-catalog" not in calls
    assert "CALL vm-delete" in calls


def test_driver_catalog_includes_only_successful_packs(tmp_path):
    env, log, _, _ = _setup_full_run_sandbox(tmp_path)
    env["FAKE_FAIL_REGION"] = "mc-monaco"
    res = _run_driver(["--provider", "hetzner", "--regions", "in-goa,mc-monaco"], env)
    assert res.returncode == 1
    catalog = next(line for line in log.read_text().splitlines() if " catalog --out " in line)
    assert "--pack '/data/out/in-goa/20261220T031500Z'" in catalog and "mc-monaco" not in catalog


def test_driver_reports_failed_deletion(tmp_path):
    env, log, _, _ = _setup_full_run_sandbox(tmp_path)
    env["FAKE_DELETE_RC"] = "1"
    res = _run_driver(["--provider", "hetzner", "--regions", "in-goa"], env)
    assert "CALL vm-delete" in log.read_text()
    assert res.returncode != 0 and "vm-delete" in res.stderr and "ridehud-builder-" in res.stderr


def test_driver_rejects_invalid_pack_output(tmp_path):
    env, log, _, _ = _setup_full_run_sandbox(tmp_path)
    env["FAKE_BAD_PACK"] = "1"
    res = _run_driver(["--provider", "hetzner", "--all-enabled"], env)
    assert res.returncode != 0
    assert "publish --pack" not in log.read_text()


def test_all_enabled_builds_every_listed_region(tmp_path):
    env, log, _, _ = _setup_full_run_sandbox(tmp_path)
    res = _run_driver(["--provider", "hetzner", "--all-enabled", "--skip-publish"], env)
    assert res.returncode == 0, res.stderr
    calls = log.read_text()
    assert "build --region 'in-goa'" in calls and "build --region 'mc-monaco'" in calls
    assert "--pack '/data/out/mc-monaco/20261220T031500Z'" in calls

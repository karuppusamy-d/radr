"""publish.check_bucket and the check-r2 subcommand against a fake rclone that keeps objects in a directory and records its argv: the probe is written, stat'ed, read back, deleted and the prefix listed, failures land in the report and the exit code, and the S3 keys reach rclone through its environment only."""

from __future__ import annotations

import json
import os
import re
import stat
from pathlib import Path

import pytest

from ridehud_region_builder import cli, publish
from ridehud_region_builder.common import PipelineError

KEY_ID = "r2keyid_dummy_aabbccddeeff"
SECRET = "r2secret_dummy_998877665544"
ACCOUNT = "0123456789abcdef0123456789abcdef"

FAKE_RCLONE = r'''#!/usr/bin/env python3
import json, os, sys
from pathlib import Path
args = sys.argv[1:]
with open(os.environ["FAKE_LOG"], "a") as f:
    f.write(json.dumps(args) + "\n")
with open(os.environ["FAKE_LOG"] + ".env", "a") as f:
    f.write(json.dumps({k: v for k, v in os.environ.items() if k.startswith("RCLONE_CONFIG_R2_")}) + "\n")
verb = next(a for a in args if a in ("rcat", "lsjson", "cat", "deletefile"))
bucket, _, key = args[-1][len("r2:"):].partition("/")
path = Path(os.environ["FAKE_STORE"]) / bucket / key
if verb == "rcat" and os.environ.get("FAKE_PERSIST_WRITE_FAIL"):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(sys.stdin.buffer.read())
    sys.stderr.write("ERROR : NotImplemented: Not Implemented\n")
    sys.exit(1)
if verb in os.environ.get("FAKE_FAIL", "").split(","):
    sys.stderr.write("ERROR : AccessDenied: Access Denied\n")
    sys.exit(1)
if verb == "rcat":
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(sys.stdin.buffer.read())
elif verb == "lsjson" and "--stat" in args:
    if not path.is_file():
        sys.exit(3)
    size = int(os.environ.get("FAKE_SIZE") or path.stat().st_size)
    print(json.dumps({"Path": key, "Name": path.name, "Size": size, "IsDir": False}))
elif verb == "lsjson":
    if not path.is_dir():
        sys.exit(3)
    entries = [p for p in sorted(path.iterdir()) if "--files-only" not in args or not p.is_dir()]
    print(json.dumps([{"Path": p.name, "Name": p.name, "Size": -1 if p.is_dir() else p.stat().st_size, "IsDir": p.is_dir()}
                      for p in entries]))
elif verb == "cat":
    sys.stdout.write(os.environ.get("FAKE_CAT") or path.read_text())
elif verb == "deletefile":
    if not path.is_file():
        if os.environ.get("FAKE_DELETE_MISSING_RC1"):
            sys.stderr.write(f"Failed to deletefile: {args[-1]} is a directory or doesn't exist\n")
            sys.exit(1)
        sys.exit(4)
    path.unlink()
    # S3 has no directories: a prefix disappears with its last object
    root, parent = Path(os.environ["FAKE_STORE"]) / bucket, path.parent
    while parent != root and not any(parent.iterdir()):
        parent.rmdir()
        parent = parent.parent
'''


@pytest.fixture
def fake(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> dict:
    bin_dir = tmp_path / "bin"
    bin_dir.mkdir()
    rclone = bin_dir / "rclone"
    rclone.write_text(FAKE_RCLONE)
    rclone.chmod(rclone.stat().st_mode | stat.S_IXUSR)
    store = tmp_path / "store"
    (store / "ridehud-packs" / "catalog" / "v1").mkdir(parents=True)
    (store / "ridehud-packs" / "catalog" / "v1" / "catalog.json").write_text("{}")
    log = tmp_path / "rclone.jsonl"
    monkeypatch.setenv("PATH", f"{bin_dir}:{os.environ['PATH']}")
    monkeypatch.setenv("FAKE_LOG", str(log))
    monkeypatch.setenv("FAKE_STORE", str(store))
    monkeypatch.setenv("R2_ACCOUNT_ID", ACCOUNT)
    monkeypatch.setenv("R2_ACCESS_KEY_ID", KEY_ID)
    monkeypatch.setenv("R2_SECRET_ACCESS_KEY", SECRET)
    for name in ("FAKE_FAIL", "FAKE_SIZE", "FAKE_CAT", "FAKE_PERSIST_WRITE_FAIL", "FAKE_DELETE_MISSING_RC1",
                 "R2_BUCKET", "R2_PREFIX"):
        monkeypatch.delenv(name, raising=False)

    def calls() -> list[list[str]]:
        return [json.loads(line) for line in log.read_text().splitlines()] if log.exists() else []

    return {"store": store, "log": log, "calls": calls}


def verbs(calls: list[list[str]]) -> list[str]:
    return [next(a for a in c if a in ("rcat", "lsjson", "cat", "deletefile")) + (" --stat" if "--stat" in c else "")
            for c in calls]


def test_the_probe_is_written_checked_read_deleted_and_the_prefix_listed(fake: dict) -> None:
    report = publish.check_bucket("ridehud-packs")
    assert report["ok"] is True, report
    assert re.fullmatch(r"_ridehud-probe/\d{8}T\d{6}Z-[0-9a-f]{16}\.txt", report["key"])
    assert list(report["steps"]) == ["write", "stat", "read", "delete", "list"]
    assert all(step["ok"] is True for step in report["steps"].values())
    assert verbs(fake["calls"]()) == ["rcat", "lsjson --stat", "cat", "deletefile", "lsjson"]
    assert fake["calls"]()[0][-1] == f"r2:ridehud-packs/{report['key']}"
    assert fake["calls"]()[-1][-1] == "r2:ridehud-packs"
    assert report["steps"]["stat"]["bytes"] == report["steps"]["write"]["bytes"] > 0
    assert report["steps"]["list"]["names"] == ["catalog/"]
    assert not (fake["store"] / "ridehud-packs" / report["key"]).exists(), "the probe was left in the bucket"


def test_the_keys_reach_rclone_through_its_environment_only(fake: dict) -> None:
    publish.check_bucket("ridehud-packs")
    argv = fake["log"].read_text()
    assert KEY_ID not in argv and SECRET not in argv and ACCOUNT not in argv
    for env in map(json.loads, Path(f"{fake['log']}.env").read_text().splitlines()):
        assert env["RCLONE_CONFIG_R2_ACCESS_KEY_ID"] == KEY_ID
        assert env["RCLONE_CONFIG_R2_SECRET_ACCESS_KEY"] == SECRET
        assert env["RCLONE_CONFIG_R2_ENDPOINT"] == f"https://{ACCOUNT}.r2.cloudflarestorage.com"
        assert env["RCLONE_CONFIG_R2_PROVIDER"] == "Cloudflare"
    # --config /dev/null keeps a developer's own rclone.conf remotes out of the check
    assert all(call[:2] == ["--config", "/dev/null"] for call in fake["calls"]())


def test_a_prefix_moves_the_probe_and_the_listing(fake: dict) -> None:
    (fake["store"] / "ridehud-packs" / "staging" / "packs").mkdir(parents=True)
    report = publish.check_bucket("ridehud-packs", prefix="/staging/")
    assert report["ok"] is True, report
    assert report["key"].startswith("staging/_ridehud-probe/")
    assert fake["calls"]()[-1][-1] == "r2:ridehud-packs/staging"
    assert report["steps"]["list"] == {"ok": True, "prefix": "staging", "entries": 1, "names": ["packs/"]}


def test_an_empty_prefix_lists_as_empty_not_as_a_failure(fake: dict) -> None:
    report = publish.check_bucket("ridehud-packs", prefix="nothing-here")
    assert report["ok"] is True, report
    assert report["steps"]["list"]["entries"] == 0


@pytest.mark.parametrize("missing_rc1", [False, True], ids=["rc4-not-found", "rc1-doesnt-exist"])
def test_a_refused_write_attempts_delete_accepts_missing_and_still_lists(
    fake: dict, monkeypatch: pytest.MonkeyPatch, missing_rc1: bool
) -> None:
    monkeypatch.setenv("FAKE_FAIL", "rcat")
    if missing_rc1:
        monkeypatch.setenv("FAKE_DELETE_MISSING_RC1", "1")
    report = publish.check_bucket("ridehud-packs")
    assert report["ok"] is False
    assert "AccessDenied" in report["steps"]["write"]["error"]
    for name in ("stat", "read"):
        assert report["steps"][name] == {"ok": None, "skipped": "the write failed"}
    assert report["steps"]["delete"] == {"ok": None, "skipped": "probe not found after failed write"}
    assert report["steps"]["list"]["ok"] is True
    assert verbs(fake["calls"]()) == ["rcat", "deletefile", "lsjson"]


def test_a_failed_write_that_persisted_the_probe_still_cleans_it_up(fake: dict, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("FAKE_PERSIST_WRITE_FAIL", "1")
    report = publish.check_bucket("ridehud-packs")
    assert report["ok"] is False
    assert "NotImplemented" in report["steps"]["write"]["error"]
    for name in ("stat", "read"):
        assert report["steps"][name] == {"ok": None, "skipped": "the write failed"}
    assert report["steps"]["delete"] == {"ok": True, "cleaned_after_failed_write": True}
    assert report["steps"]["list"]["names"] == ["catalog/"]
    assert not (fake["store"] / "ridehud-packs" / "_ridehud-probe").exists()
    assert verbs(fake["calls"]()) == ["rcat", "deletefile", "lsjson"]


def test_a_failed_write_and_refused_delete_reports_delete_error(fake: dict, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("FAKE_PERSIST_WRITE_FAIL", "1")
    monkeypatch.setenv("FAKE_FAIL", "deletefile")
    report = publish.check_bucket("ridehud-packs")
    assert report["ok"] is False
    assert report["steps"]["delete"]["ok"] is False
    assert "AccessDenied" in report["steps"]["delete"]["error"]


def test_leftover_probes_from_earlier_runs_are_swept(fake: dict) -> None:
    probe_dir = fake["store"] / "ridehud-packs" / "_ridehud-probe"
    probe_dir.mkdir(parents=True)
    stale_a = probe_dir / "20001220T050102Z.txt"
    stale_b = probe_dir / "20001220T050203Z.txt"
    stale_a.write_text("stale a\n")
    stale_b.write_text("stale b\n")
    report = publish.check_bucket("ridehud-packs")
    assert report["ok"] is True, report
    assert not stale_a.exists() and not stale_b.exists()
    assert not probe_dir.exists()
    assert report["steps"]["delete"]["leftovers_deleted"] == [
        "_ridehud-probe/20001220T050102Z.txt",
        "_ridehud-probe/20001220T050203Z.txt",
    ]
    assert report["steps"]["list"]["names"] == ["catalog/"]


def test_non_probe_files_under_probe_prefix_are_not_deleted(fake: dict) -> None:
    probe_dir = fake["store"] / "ridehud-packs" / "_ridehud-probe"
    probe_dir.mkdir(parents=True)
    stale = probe_dir / "20001220T050102Z.txt"
    other = probe_dir / "notes.txt"
    stale.write_text("stale\n")
    other.write_text("keep\n")
    report = publish.check_bucket("ridehud-packs")
    assert report["ok"] is True, report
    assert not stale.exists()
    assert other.exists()
    assert report["steps"]["delete"]["leftovers_deleted"] == ["_ridehud-probe/20001220T050102Z.txt"]
    assert report["steps"]["list"]["names"] == ["_ridehud-probe/", "catalog/"]


def test_leftover_probes_under_a_prefix_are_swept_too(fake: dict) -> None:
    probe_dir = fake["store"] / "ridehud-packs" / "staging" / "_ridehud-probe"
    probe_dir.mkdir(parents=True)
    stale = probe_dir / "20001220T050102Z.txt"
    stale.write_text("stale\n")
    (fake["store"] / "ridehud-packs" / "staging" / "packs").mkdir(parents=True)
    report = publish.check_bucket("ridehud-packs", prefix="/staging/")
    assert report["ok"] is True, report
    assert not stale.exists()
    assert report["steps"]["delete"]["leftovers_deleted"] == ["staging/_ridehud-probe/20001220T050102Z.txt"]
    assert report["steps"]["list"]["names"] == ["packs/"]


@pytest.mark.parametrize("env, step", [({"FAKE_SIZE": "3"}, "stat"), ({"FAKE_CAT": "something else\n"}, "read"),
                                       ({"FAKE_FAIL": "lsjson"}, "stat"), ({"FAKE_FAIL": "cat"}, "read")])
def test_a_bad_stat_or_read_fails_the_check_and_still_deletes_the_probe(fake: dict, monkeypatch: pytest.MonkeyPatch,
                                                                       env: dict, step: str) -> None:
    for name, value in env.items():
        monkeypatch.setenv(name, value)
    report = publish.check_bucket("ridehud-packs")
    assert report["ok"] is False
    assert report["steps"][step]["ok"] is False and report["steps"][step]["error"]
    assert report["steps"]["delete"]["ok"] is True
    assert not (fake["store"] / "ridehud-packs" / "_ridehud-probe").exists()


def test_a_refused_delete_fails_the_check(fake: dict, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("FAKE_FAIL", "deletefile")
    report = publish.check_bucket("ridehud-packs")
    assert report["ok"] is False
    assert "AccessDenied" in report["steps"]["delete"]["error"]


def test_dry_run_calls_nothing_and_needs_no_keys(fake: dict, monkeypatch: pytest.MonkeyPatch) -> None:
    for name in ("R2_ACCOUNT_ID", "R2_ACCESS_KEY_ID", "R2_SECRET_ACCESS_KEY"):
        monkeypatch.delenv(name)
    report = publish.check_bucket("ridehud-packs", prefix="staging", dry_run=True)
    assert report["dry_run"] is True and report["ok"] is True
    assert fake["calls"]() == []
    assert report["steps"]["write"]["cmd"].endswith(f"rcat --s3-no-check-bucket r2:ridehud-packs/{report['key']}")
    assert report["steps"]["list"]["cmd"].endswith("r2:ridehud-packs/staging")


def test_missing_keys_or_bucket_are_errors(fake: dict, monkeypatch: pytest.MonkeyPatch) -> None:
    with pytest.raises(PipelineError, match="bucket"):
        publish.check_bucket(" ")
    monkeypatch.delenv("R2_SECRET_ACCESS_KEY")
    with pytest.raises(PipelineError, match="R2_SECRET_ACCESS_KEY"):
        publish.check_bucket("ridehud-packs")
    assert fake["calls"]() == []


def test_check_r2_prints_the_report_and_exits_0(fake: dict, monkeypatch: pytest.MonkeyPatch,
                                                capsys: pytest.CaptureFixture[str]) -> None:
    monkeypatch.setenv("R2_BUCKET", "ridehud-packs")
    assert cli.main(["check-r2"]) == 0
    out = capsys.readouterr()
    report = json.loads(out.out)
    assert report["ok"] is True and report["bucket"] == "ridehud-packs"
    assert "passed" in out.err
    assert SECRET not in out.out + out.err


def test_check_r2_exits_1_on_any_failed_step(fake: dict, monkeypatch: pytest.MonkeyPatch,
                                             capsys: pytest.CaptureFixture[str]) -> None:
    monkeypatch.setenv("FAKE_FAIL", "cat")
    assert cli.main(["check-r2", "--bucket", "ridehud-packs", "--prefix", "staging"]) == 1
    out = capsys.readouterr()
    assert json.loads(out.out)["key"].startswith("staging/_ridehud-probe/")
    assert "FAILED" in out.err


def test_check_r2_exits_1_without_a_bucket_or_keys(fake: dict, monkeypatch: pytest.MonkeyPatch) -> None:
    assert cli.main(["check-r2"]) == 1
    monkeypatch.delenv("R2_ACCESS_KEY_ID")
    assert cli.main(["check-r2", "--bucket", "ridehud-packs"]) == 1
    assert fake["calls"]() == []


def test_check_r2_dry_run(fake: dict, capsys: pytest.CaptureFixture[str]) -> None:
    assert cli.main(["check-r2", "--bucket", "ridehud-packs", "--dry-run"]) == 0
    assert json.loads(capsys.readouterr().out)["dry_run"] is True
    assert fake["calls"]() == []


def test_simultaneous_probe_names_are_distinct(monkeypatch: pytest.MonkeyPatch) -> None:
    class Frozen(publish.dt.datetime):
        @classmethod
        def now(cls, tz):
            return cls(2026, 12, 22, tzinfo=tz)

    monkeypatch.setattr(publish.dt, "datetime", Frozen)
    assert publish.check_bucket("ridehud-packs", dry_run=True)["key"] != publish.check_bucket("ridehud-packs", dry_run=True)["key"]


def test_running_probes_survive_sweep(fake: dict) -> None:
    folder = fake["store"] / "ridehud-packs" / "_ridehud-probe"
    folder.mkdir()
    now = publish.dt.datetime.now(publish.dt.timezone.utc)
    recent, old = ((now - publish.dt.timedelta(minutes=age)).strftime("%Y%m%dT%H%M%SZ") for age in (55, 65))
    keep = [f"{recent}.txt", f"{recent}-1234567890abcdef.txt", "20009999T999999Z.txt"]
    stale = f"{old}-1234567890abcdef.txt"
    for name in keep + [stale]:
        (folder / name).write_text("pending")
    report = publish.check_bucket("ridehud-packs")
    assert report["ok"] is True
    assert sorted(p.name for p in folder.iterdir()) == sorted(keep)
    assert report["steps"]["delete"]["leftovers_deleted"] == [f"_ridehud-probe/{stale}"]


def test_sweep_failure_preserves_successful_deletes(fake: dict, monkeypatch: pytest.MonkeyPatch) -> None:
    from subprocess import CompletedProcess

    folder = fake["store"] / "ridehud-packs" / "_ridehud-probe"
    folder.mkdir()
    for name in ["20000101T000000Z.txt", "20000102T000000Z.txt"]:
        (folder / name).write_text("stale")
    original = publish.run

    def deny_second(args, **kwargs):
        if "deletefile" in args and args[-1].endswith("20000102T000000Z.txt"):
            return CompletedProcess(args, 1, "", "backend configuration not found")
        return original(args, **kwargs)

    monkeypatch.setattr(publish, "run", deny_second)
    monkeypatch.setenv("FAKE_PERSIST_WRITE_FAIL", "1")
    deletion = publish.check_bucket("ridehud-packs")["steps"]["delete"]
    assert deletion["ok"] is False
    assert "configuration not found" in deletion["error"]
    assert deletion["cleaned_after_failed_write"] is True
    assert deletion["leftovers_deleted"] == ["_ridehud-probe/20000101T000000Z.txt"]

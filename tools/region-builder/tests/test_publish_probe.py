"""publish.check_bucket and the check-r2 subcommand against a fake rclone that keeps objects in a directory and records its argv: the probe is written, stat'ed, read back, deleted and the prefix listed, failures land in the report and the exit code, and the S3 keys reach rclone through its environment only."""

from __future__ import annotations

import json
import os
import re
import stat
from pathlib import Path

import pytest

from radr_region_builder import cli, publish
from radr_region_builder.common import PipelineError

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
if verb in os.environ.get("FAKE_FAIL", "").split(","):
    sys.stderr.write("ERROR : AccessDenied: Access Denied\n")
    sys.exit(1)
bucket, _, key = args[-1][len("r2:"):].partition("/")
path = Path(os.environ["FAKE_STORE"]) / bucket / key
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
    print(json.dumps([{"Path": p.name, "Name": p.name, "Size": -1 if p.is_dir() else p.stat().st_size, "IsDir": p.is_dir()}
                      for p in sorted(path.iterdir())]))
elif verb == "cat":
    sys.stdout.write(os.environ.get("FAKE_CAT") or path.read_text())
elif verb == "deletefile":
    if not path.is_file():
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
    (store / "radr-packs" / "catalog" / "v1").mkdir(parents=True)
    (store / "radr-packs" / "catalog" / "v1" / "catalog.json").write_text("{}")
    log = tmp_path / "rclone.jsonl"
    monkeypatch.setenv("PATH", f"{bin_dir}:{os.environ['PATH']}")
    monkeypatch.setenv("FAKE_LOG", str(log))
    monkeypatch.setenv("FAKE_STORE", str(store))
    monkeypatch.setenv("R2_ACCOUNT_ID", ACCOUNT)
    monkeypatch.setenv("R2_ACCESS_KEY_ID", KEY_ID)
    monkeypatch.setenv("R2_SECRET_ACCESS_KEY", SECRET)
    for name in ("FAKE_FAIL", "FAKE_SIZE", "FAKE_CAT", "R2_BUCKET", "R2_PREFIX"):
        monkeypatch.delenv(name, raising=False)

    def calls() -> list[list[str]]:
        return [json.loads(line) for line in log.read_text().splitlines()] if log.exists() else []

    return {"store": store, "log": log, "calls": calls}


def verbs(calls: list[list[str]]) -> list[str]:
    return [next(a for a in c if a in ("rcat", "lsjson", "cat", "deletefile")) + (" --stat" if "--stat" in c else "")
            for c in calls]


def test_the_probe_is_written_checked_read_deleted_and_the_prefix_listed(fake: dict) -> None:
    report = publish.check_bucket("radr-packs")
    assert report["ok"] is True, report
    assert re.fullmatch(r"_radr-probe/\d{8}T\d{6}Z\.txt", report["key"])
    assert list(report["steps"]) == ["write", "stat", "read", "delete", "list"]
    assert all(step["ok"] is True for step in report["steps"].values())
    assert verbs(fake["calls"]()) == ["rcat", "lsjson --stat", "cat", "deletefile", "lsjson"]
    assert fake["calls"]()[0][-1] == f"r2:radr-packs/{report['key']}"
    assert fake["calls"]()[-1][-1] == "r2:radr-packs"
    assert report["steps"]["stat"]["bytes"] == report["steps"]["write"]["bytes"] > 0
    assert report["steps"]["list"]["names"] == ["catalog/"]
    assert not (fake["store"] / "radr-packs" / report["key"]).exists(), "the probe was left in the bucket"


def test_the_keys_reach_rclone_through_its_environment_only(fake: dict) -> None:
    publish.check_bucket("radr-packs")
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
    (fake["store"] / "radr-packs" / "staging" / "packs").mkdir(parents=True)
    report = publish.check_bucket("radr-packs", prefix="/staging/")
    assert report["ok"] is True, report
    assert report["key"].startswith("staging/_radr-probe/")
    assert fake["calls"]()[-1][-1] == "r2:radr-packs/staging"
    assert report["steps"]["list"] == {"ok": True, "prefix": "staging", "entries": 1, "names": ["packs/"]}


def test_an_empty_prefix_lists_as_empty_not_as_a_failure(fake: dict) -> None:
    report = publish.check_bucket("radr-packs", prefix="nothing-here")
    assert report["ok"] is True, report
    assert report["steps"]["list"]["entries"] == 0


def test_a_refused_write_skips_the_rest_but_still_lists(fake: dict, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("FAKE_FAIL", "rcat")
    report = publish.check_bucket("radr-packs")
    assert report["ok"] is False
    assert "AccessDenied" in report["steps"]["write"]["error"]
    for name in ("stat", "read", "delete"):
        assert report["steps"][name] == {"ok": None, "skipped": "the write failed"}
    assert report["steps"]["list"]["ok"] is True
    assert verbs(fake["calls"]()) == ["rcat", "lsjson"]


@pytest.mark.parametrize("env, step", [({"FAKE_SIZE": "3"}, "stat"), ({"FAKE_CAT": "something else\n"}, "read"),
                                       ({"FAKE_FAIL": "lsjson"}, "stat"), ({"FAKE_FAIL": "cat"}, "read")])
def test_a_bad_stat_or_read_fails_the_check_and_still_deletes_the_probe(fake: dict, monkeypatch: pytest.MonkeyPatch,
                                                                       env: dict, step: str) -> None:
    for name, value in env.items():
        monkeypatch.setenv(name, value)
    report = publish.check_bucket("radr-packs")
    assert report["ok"] is False
    assert report["steps"][step]["ok"] is False and report["steps"][step]["error"]
    assert report["steps"]["delete"]["ok"] is True
    assert not (fake["store"] / "radr-packs" / "_radr-probe").exists()


def test_a_refused_delete_fails_the_check(fake: dict, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("FAKE_FAIL", "deletefile")
    report = publish.check_bucket("radr-packs")
    assert report["ok"] is False
    assert "AccessDenied" in report["steps"]["delete"]["error"]


def test_dry_run_calls_nothing_and_needs_no_keys(fake: dict, monkeypatch: pytest.MonkeyPatch) -> None:
    for name in ("R2_ACCOUNT_ID", "R2_ACCESS_KEY_ID", "R2_SECRET_ACCESS_KEY"):
        monkeypatch.delenv(name)
    report = publish.check_bucket("radr-packs", prefix="staging", dry_run=True)
    assert report["dry_run"] is True and report["ok"] is True
    assert fake["calls"]() == []
    assert report["steps"]["write"]["cmd"].endswith(f"rcat --s3-no-check-bucket r2:radr-packs/{report['key']}")
    assert report["steps"]["list"]["cmd"].endswith("r2:radr-packs/staging")


def test_missing_keys_or_bucket_are_errors(fake: dict, monkeypatch: pytest.MonkeyPatch) -> None:
    with pytest.raises(PipelineError, match="bucket"):
        publish.check_bucket(" ")
    monkeypatch.delenv("R2_SECRET_ACCESS_KEY")
    with pytest.raises(PipelineError, match="R2_SECRET_ACCESS_KEY"):
        publish.check_bucket("radr-packs")
    assert fake["calls"]() == []


def test_check_r2_prints_the_report_and_exits_0(fake: dict, monkeypatch: pytest.MonkeyPatch,
                                                capsys: pytest.CaptureFixture[str]) -> None:
    monkeypatch.setenv("R2_BUCKET", "radr-packs")
    assert cli.main(["check-r2"]) == 0
    out = capsys.readouterr()
    report = json.loads(out.out)
    assert report["ok"] is True and report["bucket"] == "radr-packs"
    assert "passed" in out.err
    assert SECRET not in out.out + out.err


def test_check_r2_exits_1_on_any_failed_step(fake: dict, monkeypatch: pytest.MonkeyPatch,
                                             capsys: pytest.CaptureFixture[str]) -> None:
    monkeypatch.setenv("FAKE_FAIL", "cat")
    assert cli.main(["check-r2", "--bucket", "radr-packs", "--prefix", "staging"]) == 1
    out = capsys.readouterr()
    assert json.loads(out.out)["key"].startswith("staging/_radr-probe/")
    assert "FAILED" in out.err


def test_check_r2_exits_1_without_a_bucket_or_keys(fake: dict, monkeypatch: pytest.MonkeyPatch) -> None:
    assert cli.main(["check-r2"]) == 1
    monkeypatch.delenv("R2_ACCESS_KEY_ID")
    assert cli.main(["check-r2", "--bucket", "radr-packs"]) == 1
    assert fake["calls"]() == []


def test_check_r2_dry_run(fake: dict, capsys: pytest.CaptureFixture[str]) -> None:
    assert cli.main(["check-r2", "--bucket", "radr-packs", "--dry-run"]) == 0
    assert json.loads(capsys.readouterr().out)["dry_run"] is True
    assert fake["calls"]() == []

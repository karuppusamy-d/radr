"""The R2 storage guard: arithmetic with fakes, and the workflow's whole publish sequence with real rclone."""

from __future__ import annotations

import json
import shutil
from pathlib import Path

import pytest

from ridehud_region_builder import cli, manifest, maptiles, storage
from ridehud_region_builder.common import PipelineError
from test_promote import _make_pack
from test_r2_rclone import FakeR2, r2  # noqa: F401 (fixture)

needs_rclone = pytest.mark.skipif(shutil.which("rclone") is None, reason="rclone not installed (run tests in the image)")
BUILD_ID = "20270105T000000Z"


@pytest.fixture
def packs(tmp_path: Path) -> Path:
    root = tmp_path / "packs"
    _make_pack(root / "in-goa" / BUILD_ID, "in-goa", "Goa", "IN-GA", BUILD_ID)
    # Every real build leaves this next to the pack, and publish never uploads it.
    (root / "in-goa" / BUILD_ID / "build-report.json").write_text("{}" * 100)
    return root


@pytest.fixture
def keys_used() -> dict[str, str]:
    return {}


@pytest.fixture
def sizes(monkeypatch: pytest.MonkeyPatch, keys_used: dict[str, str]) -> dict[str, int]:
    values = {"ridehud-packs-staging": 0, "ridehud-packs": 0}
    for name, value in {"R2_ACCOUNT_ID": "a" * 32, "R2_ACCESS_KEY_ID": "dst", "R2_SECRET_ACCESS_KEY": "dst-secret",
                        "SOURCE_R2_ACCESS_KEY_ID": "src", "SOURCE_R2_SECRET_ACCESS_KEY": "src-secret"}.items():
        monkeypatch.setenv(name, value)

    def fake_files(bucket: str, env: dict[str, str]) -> dict[str, int]:
        keys_used[bucket] = env["RCLONE_CONFIG_R2_ACCESS_KEY_ID"]
        assert env["RCLONE_CONFIG_R2_SECRET_ACCESS_KEY"] == f"{keys_used[bucket]}-secret"
        return {"packs/in-kerala/x/map.pmtiles": values[bucket]}

    monkeypatch.setattr(storage, "require_tools", lambda names: None)
    monkeypatch.setattr(storage, "_bucket_files", fake_files)
    return values


def test_counts_both_buckets_with_their_own_keys(packs: Path, sizes: dict[str, int],
                                                  keys_used: dict[str, str]) -> None:
    new = sum(f.stat().st_size for f in (packs / "in-goa" / BUILD_ID).iterdir() if f.name != "build-report.json")
    sizes.update({"ridehud-packs-staging": 4_000_000_000, "ridehud-packs": 5_000_000_000 - new})

    at_limit = storage.check_storage(packs, bucket="ridehud-packs-staging", also_bucket="ridehud-packs", limit_gb=9)
    sizes["ridehud-packs"] += 1
    over = storage.check_storage(packs, bucket="ridehud-packs-staging", also_bucket="ridehud-packs", limit_gb=9)

    assert (at_limit["ok"], at_limit["total_bytes"]) == (True, 9_000_000_000)
    assert over["ok"] is False
    assert keys_used == {"ridehud-packs-staging": "dst", "ridehud-packs": "src"}


def test_cli_exits_nonzero_over_the_limit(packs: Path, sizes: dict[str, int], capsys: pytest.CaptureFixture[str]) -> None:
    sizes["ridehud-packs"] = 9_000_000_000
    args = ["check-storage", "--out", str(packs), "--bucket", "ridehud-packs-staging", "--also-bucket", "ridehud-packs", "--limit-gb"]
    assert cli.main([*args, "9"]) == 1
    assert "over the 9 GB limit" in capsys.readouterr().err
    assert cli.main([*args, "10"]) == 0


@pytest.mark.parametrize("limit", [0, -1, float("nan"), float("inf")])
def test_rejects_a_limit_that_would_not_guard(packs: Path, sizes: dict[str, int], limit: float) -> None:
    with pytest.raises(PipelineError, match="positive number"):
        storage.check_storage(packs, bucket="ridehud-packs-staging", limit_gb=limit)


def test_missing_other_key_or_packs_stops_the_publish(packs: Path, sizes: dict[str, int], tmp_path: Path,
                                                      monkeypatch: pytest.MonkeyPatch) -> None:
    with pytest.raises(PipelineError, match="no packs"):
        storage.check_storage(tmp_path / "empty", bucket="ridehud-packs-staging", limit_gb=9)
    monkeypatch.delenv("SOURCE_R2_ACCESS_KEY_ID")
    with pytest.raises(PipelineError, match="SOURCE_R2_ACCESS_KEY_ID"):
        storage.check_storage(packs, bucket="ridehud-packs-staging", also_bucket="ridehud-packs", limit_gb=9)


@needs_rclone
def test_real_rclone_measures_buckets_and_publishes_the_run(r2: type[FakeR2], packs: Path, tmp_path: Path,  # noqa: F811
                                                            monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("SOURCE_R2_ACCESS_KEY_ID", "src")
    monkeypatch.setenv("SOURCE_R2_SECRET_ACCESS_KEY", "src-secret")
    monkeypatch.setenv("R2_BUCKET", "ridehud-packs-staging")
    monkeypatch.setenv("R2_PREFIX", "staging")
    r2.objects["ridehud-packs/packs/in-kerala/x/map.pmtiles"] = b"k" * 1000
    guard = ["check-storage", "--out", str(packs), "--also-bucket", "ridehud-packs", "--limit-gb"]

    empty_target = storage.check_storage(packs, bucket="ridehud-packs-staging", also_bucket="ridehud-packs", limit_gb=9)
    assert empty_target["stored_bytes"] == {"ridehud-packs-staging": 0, "ridehud-packs": 1000}
    assert cli.main([*guard, "0.000001"]) == 1

    old = _make_pack(tmp_path / "old", "in-kerala", "Kerala", "IN-KL", "20261222T000000Z")
    r2.objects["ridehud-packs-staging/staging/catalog/v1/catalog.json"] = json.dumps(
        manifest.build_catalog([old], generated_at="2026-12-22T00:00:00Z")).encode()
    published, catalog = tmp_path / "published.json", tmp_path / "catalog.json"
    assert cli.main([*guard, "9"]) == 0
    assert cli.main(["fetch-catalog", "--output", str(published)]) == 0
    assert cli.main(["catalog", "--out", str(packs), "--output", str(catalog), "--merge", str(published)]) == 0
    assert cli.main(["publish", "--pack", str(packs / "in-goa" / BUILD_ID)]) == 0
    assert cli.main(["publish-catalog", "--catalog", str(catalog)]) == 0

    live = json.loads(r2.objects["ridehud-packs-staging/staging/catalog/v1/catalog.json"])
    assert [r["region_id"] for r in live["regions"]] == ["in-goa", "in-kerala"]
    assert f"ridehud-packs-staging/staging/packs/in-goa/{BUILD_ID}/map.pmtiles" in r2.objects
    assert [k for k in r2.objects if k.startswith("ridehud-packs/")] == ["ridehud-packs/packs/in-kerala/x/map.pmtiles"]

    # A re-run publishes the same builds again, which replaces their objects instead of adding to them.
    stored = sum(len(body) for body in r2.objects.values())
    assert cli.main([*guard, f"{stored / 1e9:.12f}"]) == 0
    assert cli.main([*guard, f"{(stored - 1) / 1e9:.12f}"]) == 1


def test_fetch_sources_uses_the_build_layers_and_requires_every_file(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    jar = tmp_path / "basemap.jar"
    jar.write_bytes(b"jar")
    monkeypatch.setenv("RIDEHUD_PROTOMAPS_JAR", str(jar))
    monkeypatch.setattr(maptiles, "require_tools", lambda names: None)
    names = list(maptiles.GLOBAL_SOURCES)
    commands = []

    def fake_run(cmd: list, *, cwd: Path) -> None:
        commands.append([str(c) for c in cmd])
        (cwd / "data" / "sources").mkdir(parents=True, exist_ok=True)
        for name in names:
            (cwd / "data" / "sources" / name).write_bytes(b"x")

    monkeypatch.setattr(maptiles, "run", fake_run)
    assert cli.main(["fetch-sources", "--cache", str(tmp_path / "cache")]) == 0
    assert "--only_download" in commands[0]
    assert f"--layer={maptiles._planetiler_layers(maptiles.load_profile())}" in commands[0]

    names.remove("qrank.csv.gz")
    assert cli.main(["fetch-sources", "--cache", str(tmp_path / "cache2")]) == 1

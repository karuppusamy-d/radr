import json
import shutil
import sqlite3
import tarfile
import types
from pathlib import Path

import pytest

import ridehud_region_builder
from ridehud_region_builder import cli, common
from ridehud_region_builder.source import SourceResult

manifest = pytest.importorskip("ridehud_region_builder.manifest")
needs_zstd = pytest.mark.skipif(shutil.which("zstd") is None, reason="zstd not installed (run tests in the image)")

REGION = {
    "region_id": "xx-test-state",
    "display_name": "Test State",
    "country_code": "XX",
    "subdivision_codes": ["XX-AA"],
    "tier": "free",
    "enabled": True,
    "source": {"url": "https://download.geofabrik.de/europe/monaco/monaco-latest.osm.pbf"},
    "verify": {"route": {"from": [10.01, 50.01], "to": [10.09, 50.09], "expect_drive_on_right": True}, "search": ["Testville"]},
}


@pytest.fixture
def config(tmp_path):
    path = tmp_path / "regions.json"
    disabled = dict(REGION, region_id="xx-other", enabled=False)
    path.write_text(json.dumps({"schema_version": 1, "regions": [REGION, disabled]}))
    return path


@pytest.fixture
def fake_stages(monkeypatch, tmp_path):
    calls = []

    def prepare_source(region, *, cache_dir, work_dir, pbf_override=None, refresh=True):
        calls.append("source")
        pbf = tmp_path / "in.osm.pbf"
        pbf.write_bytes(b"pbf")
        return SourceResult(pbf=pbf, source_pbf=pbf, source_url=region["source"]["url"], source_sha256="0" * 64,
                            source_bytes=3, osm_timestamp="2026-12-18T21:21:19Z", bbox=(10.0, 50.0, 10.1, 50.1),
                            clip_geojson=None, clip={"mode": "none"})

    def build_map(pbf, out_path, work_dir, cache_dir, *, bbox, clip_geojson, threads, java_heap="4g"):
        calls.append("map")
        out_path.write_bytes(b"PMTiles\x03" + b"\x00" * 120)
        return {"format": "pmtiles", "maxzoom": 14}

    def build_routing(pbf, out_path, work_dir, *, threads, country_code=None, admin_fallback_pbf=None):
        calls.append("routing")
        work_dir.mkdir(parents=True, exist_ok=True)
        tile = work_dir / "0.gph"
        tile.write_bytes(b"tile" * 100)
        tar = work_dir / "valhalla_tiles.tar"
        with tarfile.open(tar, "w") as tf:
            tf.add(tile, arcname="2/000/000/0.gph")
        common.zstd_compress(tar, out_path)
        return {"format": "valhalla-tile-extract", "valhalla_version": "3.9.3"}

    def build_places(pbf, out_path, work_dir, *, region_id, osm_timestamp, build_id, clip_geojson=None):
        calls.append("search")
        work_dir.mkdir(parents=True, exist_ok=True)
        db = work_dir / "places.sqlite"
        with sqlite3.connect(db) as con:
            con.execute("create table meta(key text primary key, value text)")
            con.execute("insert into meta values ('region_id', ?)", (region_id,))
        common.zstd_compress(db, out_path)
        return {"format": "sqlite", "places_schema_version": 1}

    def verifier(name):
        def verify(path, *args, **kwargs):
            calls.append(f"verify-{name}")
            assert path.is_file()
            return {"ok": True, "kwargs": sorted(kwargs)}
        return verify

    fakes = {
        "source": types.SimpleNamespace(prepare_source=prepare_source),
        "maptiles": types.SimpleNamespace(build_map=build_map, verify_map=verifier("map")),
        "routing": types.SimpleNamespace(build_routing=build_routing, verify_routing=verifier("routing")),
        "places": types.SimpleNamespace(build_places=build_places, verify_places=verifier("search")),
    }
    for name, module in fakes.items():
        monkeypatch.setattr(ridehud_region_builder, name, module, raising=False)
        monkeypatch.setitem(__import__("sys").modules, f"ridehud_region_builder.{name}", module)
    monkeypatch.setattr(cli, "builder_versions", lambda: {"pipeline_version": "test", "valhalla_version": "3.9.3"})
    return calls


def build_args(tmp_path, config, build_id="20261220T000000Z"):
    return ["build", "--region", "xx-test-state", "--regions-config", str(config), "--out", str(tmp_path / "out"),
            "--work", str(tmp_path / "work"), "--cache", str(tmp_path / "cache"), "--build-id", build_id, "--threads", "2"]


@needs_zstd
def test_build_writes_a_valid_pack(tmp_path, config, fake_stages, capsys):
    assert cli.main(build_args(tmp_path, config)) == 0
    pack = tmp_path / "out" / "xx-test-state" / "20261220T000000Z"
    assert capsys.readouterr().out.strip().splitlines()[-1] == str(pack)
    assert sorted(p.name for p in pack.iterdir()) == ["build-report.json", "manifest.json", "map.pmtiles",
                                                       "places.sqlite.zst", "valhalla_tiles.tar.zst"]
    assert fake_stages[:4] == ["source", "map", "routing", "search"]
    assert {"verify-map", "verify-routing", "verify-search"} <= set(fake_stages)

    doc = json.loads((pack / "manifest.json").read_text())
    manifest.validate_manifest(doc)
    assert doc["region_id"] == "xx-test-state" and doc["build_id"] == "20261220T000000Z"
    assert doc["osm_timestamp"] == "2026-12-18T21:21:19Z"
    assert [f["role"] for f in doc["files"]] == ["map", "routing", "search"]
    for entry in doc["files"]:
        path = pack / entry["filename"]
        assert entry["sha256"] == common.sha256_file(path)
        assert entry["compressed_bytes"] == path.stat().st_size
        if entry["compression"] == "zstd":
            assert entry["uncompressed_bytes"] > 0 and len(entry["uncompressed_sha256"]) == 64
        else:
            assert entry["uncompressed_bytes"] == entry["compressed_bytes"]
    assert doc["files"][0]["content"]["maxzoom"] == 14
    assert not (tmp_path / "work" / "xx-test-state" / "20261220T000000Z").exists()

    report = json.loads((pack / "build-report.json").read_text())
    assert set(report["stage_seconds"]) >= {"source", "map", "routing", "search", "verify", "hash"}
    assert report["evidence"]["routing"]["kwargs"] == ["sample_route"]


@needs_zstd
def test_build_refuses_to_overwrite_and_verify_detects_tampering(tmp_path, config, fake_stages):
    assert cli.main(build_args(tmp_path, config)) == 0
    assert cli.main(build_args(tmp_path, config)) == 1
    pack = tmp_path / "out" / "xx-test-state" / "20261220T000000Z"
    verify = ["verify", "--pack", str(pack), "--regions-config", str(config), "--work", str(tmp_path / "work")]
    assert cli.main(verify) == 0
    with (pack / "map.pmtiles").open("ab") as fh:
        fh.write(b"x")
    assert cli.main(verify) == 1


@needs_zstd
def test_catalog_lists_newest_build_per_region(tmp_path, config, fake_stages):
    assert cli.main(build_args(tmp_path, config, "20261101T000000Z")) == 0
    assert cli.main(build_args(tmp_path, config, "20261201T000000Z")) == 0
    assert cli.main(["catalog", "--out", str(tmp_path / "out")]) == 0
    catalog = json.loads((tmp_path / "out" / "catalog.json").read_text())
    manifest.validate_catalog(catalog)
    assert [r["build_id"] for r in catalog["regions"]] == ["20261201T000000Z"]
    assert catalog["regions"][0]["manifest_key"] == "packs/xx-test-state/20261201T000000Z/manifest.json"


def test_catalog_with_no_packs_fails(tmp_path):
    assert cli.main(["catalog", "--out", str(tmp_path)]) == 1


def test_unknown_region_fails(tmp_path, config):
    assert cli.main(["build", "--region", "xx-nope", "--regions-config", str(config), "--out", str(tmp_path)]) == 1


def test_list_regions(config, capsys):
    assert cli.main(["list-regions", "--regions-config", str(config)]) == 0
    assert capsys.readouterr().out.split() == ["xx-test-state", "xx-other"]
    assert cli.main(["list-regions", "--regions-config", str(config), "--enabled-only", "--format", "json"]) == 0
    assert [r["region_id"] for r in json.loads(capsys.readouterr().out)] == ["xx-test-state"]


def test_publish_requires_a_bucket(tmp_path, monkeypatch):
    monkeypatch.delenv("R2_BUCKET", raising=False)
    catalog = tmp_path / "catalog.json"
    catalog.write_text("{}")
    assert cli.main(["publish-catalog", "--catalog", str(catalog)]) == 1


def test_latest_manifests_ignores_older_builds(tmp_path):
    for region, build in (("xx-a", "20261101T000000Z"), ("xx-a", "20261201T000000Z"), ("xx-b", "20261015T000000Z")):
        d = tmp_path / region / build
        d.mkdir(parents=True)
        (d / "manifest.json").write_text(json.dumps({"region_id": region, "build_id": build}))
    assert [(m["region_id"], m["build_id"]) for m in cli.latest_manifests(tmp_path)] == [
        ("xx-a", "20261201T000000Z"), ("xx-b", "20261015T000000Z")]


@pytest.mark.parametrize("build_id", ["../invalid", ""])
def test_build_rejects_invalid_id_before_starting_stages(tmp_path, config, fake_stages, build_id):
    assert cli.main(build_args(tmp_path, config, build_id)) == 1
    assert fake_stages == []
    assert not (tmp_path / "work").exists()


@needs_zstd
def test_build_report_is_present_at_atomic_rename(tmp_path, config, fake_stages, monkeypatch):
    rename = Path.rename

    def check_report(path, target):
        if path.name == "pack":
            assert (path / "build-report.json").is_file()
        return rename(path, target)

    monkeypatch.setattr(Path, "rename", check_report)
    assert cli.main(build_args(tmp_path, config)) == 0


@needs_zstd
def test_catalog_explicit_packs_exclude_unpublished_builds(tmp_path, config, fake_stages):
    assert cli.main(build_args(tmp_path, config, "20261101T000000Z")) == 0
    assert cli.main(build_args(tmp_path, config, "20261201T000000Z")) == 0
    out = tmp_path / "out"
    pack = out / "xx-test-state" / "20261101T000000Z"
    assert cli.main(["catalog", "--out", str(out), "--pack", str(pack)]) == 0
    catalog = json.loads((out / "catalog.json").read_text())
    assert [r["build_id"] for r in catalog["regions"]] == ["20261101T000000Z"]

"""Unit tests for manifest, catalog, schema validation, and dry-run publishing."""

from __future__ import annotations

import copy
import hashlib
import json
import subprocess
from pathlib import Path

import pytest

from ridehud_region_builder import common, manifest, publish


def _sample_region() -> dict:
    return {
        "region_id": "in-goa",
        "display_name": "Goa",
        "country_code": "IN",
        "subdivision_codes": ["IN-GA"],
        "tier": "free",
        "enabled": True,
    }


def _sample_files(tmp_path: Path) -> list[dict]:
    map_file = tmp_path / "map.pmtiles"
    map_file.write_bytes(b"PMTILES-DUMMY-DATA" * 10)

    routing_raw = tmp_path / "valhalla_tiles.tar"
    routing_raw.write_bytes(b"VALHALLA-TAR-DATA" * 30)
    routing_zst = tmp_path / "valhalla_tiles.tar.zst"
    routing_zst.write_bytes(b"ZSTD-ROUTING" * 8)

    search_raw = tmp_path / "places.sqlite"
    search_raw.write_bytes(b"SQLITE-DB-DATA" * 20)
    search_zst = tmp_path / "places.sqlite.zst"
    search_zst.write_bytes(b"ZSTD-SEARCH" * 6)

    # Deliberately pass out of order to verify build_manifest orders as map, routing, search.
    return [
        manifest.file_entry(search_zst, role="search", content={"places": 42}, uncompressed_path=search_raw),
        manifest.file_entry(map_file, role="map", content={"max_zoom": 14}),
        manifest.file_entry(routing_zst, role="routing", content={"tiles": 3}, uncompressed_path=routing_raw),
    ]


def _sample_manifest(tmp_path: Path, *, build_id: str = "20261220T031500Z", region: dict | None = None) -> dict:
    return manifest.build_manifest(
        region=region or _sample_region(),
        build_id=build_id,
        build_date="2026-12-20T03:15:00Z",
        osm_timestamp="2026-12-18T21:21:02Z",
        bbox=[73.67123456, 14.89765432, 74.33654321, 15.79876543],
        files=_sample_files(tmp_path),
        builder={
            "pipeline_version": "1.0.0",
            "git_commit": "abcdef123456",
            "valhalla_version": "3.9.3",
            "custom_extra": "allowed",
        },
        source={
            "url": "https://download.geofabrik.de/asia/india/western-zone/western-zone-latest.osm.pbf",
            "sha256": "a" * 64,
            "bytes": 1234567,
            "clip": {"mode": "iso3166_2", "codes": ["IN-GA"], "buffer_km": 10.0, "fill_holes": True},
            "extra_note": "allowed",
        },
    )


def test_file_entry_hashes_and_sizes(tmp_path: Path) -> None:
    raw = tmp_path / "places.sqlite"
    raw_bytes = b"hello sqlite content"
    raw.write_bytes(raw_bytes)

    zst = tmp_path / "places.sqlite.zst"
    zst_bytes = b"compressed payload"
    zst.write_bytes(zst_bytes)

    entry = manifest.file_entry(zst, role="search", content={"rows": 5}, uncompressed_path=raw)
    assert entry["filename"] == "places.sqlite.zst"
    assert entry["role"] == "search"
    assert entry["compression"] == "zstd"
    assert entry["compressed_bytes"] == len(zst_bytes)
    assert entry["uncompressed_bytes"] == len(raw_bytes)
    assert entry["sha256"] == hashlib.sha256(zst_bytes).hexdigest()
    assert entry["uncompressed_sha256"] == hashlib.sha256(raw_bytes).hexdigest()
    assert entry["content"] == {"rows": 5}

    pm = tmp_path / "map.pmtiles"
    pm_bytes = b"pmtiles-bytes"
    pm.write_bytes(pm_bytes)
    pm_entry = manifest.file_entry(pm, role="map", content={"max_zoom": 14})
    assert pm_entry["compression"] == "none"
    assert pm_entry["compressed_bytes"] == len(pm_bytes)
    assert pm_entry["uncompressed_bytes"] == len(pm_bytes)
    assert "uncompressed_sha256" not in pm_entry

    with pytest.raises(ValueError, match="uncompressed_path"):
        manifest.file_entry(zst, role="search", content={})


def test_build_and_validate_good_manifest(tmp_path: Path) -> None:
    doc = _sample_manifest(tmp_path)
    manifest.validate_manifest(doc)

    assert doc["schema_version"] == 1
    assert doc["bbox"] == [73.671235, 14.897654, 74.336543, 15.798765]
    assert [f["role"] for f in doc["files"]] == ["map", "routing", "search"]
    assert "OpenStreetMap" in doc["attribution"]
    assert "Protomaps" in doc["attribution"]
    assert "Natural Earth" in doc["attribution"]


def test_manifest_rejects_bad_sha256(tmp_path: Path) -> None:
    doc = _sample_manifest(tmp_path)
    doc["files"][0]["sha256"] = "ABCDEF" + "0" * 58
    with pytest.raises(ValueError, match="schema"):
        manifest.validate_manifest(doc)

    doc2 = _sample_manifest(tmp_path)
    doc2["files"][0]["sha256"] = "deadbeef"
    with pytest.raises(ValueError, match="schema"):
        manifest.validate_manifest(doc2)


def test_manifest_rejects_bad_bbox(tmp_path: Path) -> None:
    for bad_bbox in (
        [74.5, 14.9, 73.6, 15.8],
        [73.6, 15.8, 74.5, 14.9],
        [73.6, 15.0, 73.6, 15.8],
        [-181.0, 14.9, 74.5, 15.8],
        [73.6, -91.0, 74.5, 15.8],
    ):
        doc = _sample_manifest(tmp_path)
        doc["bbox"] = bad_bbox
        with pytest.raises(ValueError):
            manifest.validate_manifest(doc)


def test_manifest_rejects_missing_uncompressed_sha256_for_zstd(tmp_path: Path) -> None:
    doc = _sample_manifest(tmp_path)
    del doc["files"][1]["uncompressed_sha256"]
    with pytest.raises(ValueError, match="uncompressed_sha256"):
        manifest.validate_manifest(doc)


def test_manifest_rejects_duplicate_roles_and_filenames(tmp_path: Path) -> None:
    doc = _sample_manifest(tmp_path)
    doc["files"][1]["role"] = "map"
    with pytest.raises(ValueError, match="role"):
        manifest.validate_manifest(doc)

    doc2 = _sample_manifest(tmp_path)
    doc2["files"][1]["filename"] = doc2["files"][0]["filename"]
    with pytest.raises(ValueError, match="duplicate filename"):
        manifest.validate_manifest(doc2)


def test_manifest_rejects_bad_patterns_and_extra_fields(tmp_path: Path) -> None:
    for field, value in (
        ("region_id", "IN-Goa"),
        ("region_id", "india-goa"),
        ("build_id", "2026-12-20T03:15:00Z"),
        ("country_code", "in"),
        ("subdivision_codes", ["in-ga"]),
    ):
        doc = _sample_manifest(tmp_path)
        doc[field] = value
        with pytest.raises(ValueError):
            manifest.validate_manifest(doc)

    doc_extra = _sample_manifest(tmp_path)
    doc_extra["unexpected_top_field"] = True
    with pytest.raises(ValueError):
        manifest.validate_manifest(doc_extra)

    doc_file_extra = _sample_manifest(tmp_path)
    doc_file_extra["files"][0]["unexpected_file_field"] = 1
    with pytest.raises(ValueError):
        manifest.validate_manifest(doc_file_extra)


def test_build_and_validate_catalog_picks_newest_build(tmp_path: Path) -> None:
    older = _sample_manifest(tmp_path, build_id="20261101T000000Z")
    newer = _sample_manifest(tmp_path, build_id="20261220T031500Z")
    monaco_dir = tmp_path / "monaco"
    monaco_dir.mkdir()
    monaco = _sample_manifest(
        monaco_dir,
        build_id="20261219T120000Z",
        region={"region_id": "mc-monaco", "display_name": "Monaco", "country_code": "MC"},
    )
    monaco["bbox"] = [7.409, 43.724, 7.441, 43.752]

    catalog = manifest.build_catalog([older, monaco, newer], generated_at="2026-12-20T04:00:00Z")
    manifest.validate_catalog(catalog)

    assert [r["region_id"] for r in catalog["regions"]] == ["in-goa", "mc-monaco"]
    goa_entry = catalog["regions"][0]
    assert goa_entry["build_id"] == "20261220T031500Z"
    assert goa_entry["manifest_key"] == "packs/in-goa/20261220T031500Z/manifest.json"
    assert goa_entry["download_bytes"] == sum(f["compressed_bytes"] for f in newer["files"])
    assert goa_entry["install_bytes"] == sum(f["uncompressed_bytes"] for f in newer["files"])
    assert goa_entry["tier"] == "free"

    dup_catalog = copy.deepcopy(catalog)
    dup_catalog["regions"].append(copy.deepcopy(goa_entry))
    with pytest.raises(ValueError, match="duplicate region_id"):
        manifest.validate_catalog(dup_catalog)

    bad_key_catalog = copy.deepcopy(catalog)
    bad_key_catalog["regions"][0]["manifest_key"] = "packs/mc-monaco/20261220T031500Z/manifest.json"
    with pytest.raises(ValueError, match="manifest_key"):
        manifest.validate_catalog(bad_key_catalog)


def test_write_json_ascii_indent_and_trailing_newline(tmp_path: Path) -> None:
    out = tmp_path / "nested" / "sample.json"
    # Non-ASCII escape stays ASCII in source and must serialize as \uXXXX via ensure_ascii=True.
    doc = {"z_key": "Chennai \u0b9a", "a_key": 1}
    manifest.write_json(out, doc)

    raw = out.read_bytes()
    text = raw.decode("ascii")
    assert text.endswith("\n")
    assert "\\u0b9a" in text
    # Keys must stay in insertion order (sort_keys=False).
    assert text.index('"z_key"') < text.index('"a_key"')
    assert json.loads(text) == doc


def test_publish_dry_run_order_and_redaction(tmp_path: Path, monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]) -> None:
    pack_dir = tmp_path / "pack"
    pack_dir.mkdir()
    doc = _sample_manifest(pack_dir)
    manifest.write_json(pack_dir / "manifest.json", doc)

    secret_acct = "secret-account-9999"
    secret_key = "secret-access-key-8888"
    secret_val = "secret-r2-value-7777"
    monkeypatch.setenv("R2_ACCOUNT_ID", secret_acct)
    monkeypatch.setenv("R2_ACCESS_KEY_ID", secret_key)
    monkeypatch.setenv("R2_SECRET_ACCESS_KEY", secret_val)

    keys = publish.publish_pack(
        pack_dir,
        region_id="in-goa",
        build_id="20261220T031500Z",
        bucket="ridehud-packs",
        prefix="prod/",
        dry_run=True,
    )
    assert keys == [
        "prod/packs/in-goa/20261220T031500Z/map.pmtiles",
        "prod/packs/in-goa/20261220T031500Z/valhalla_tiles.tar.zst",
        "prod/packs/in-goa/20261220T031500Z/places.sqlite.zst",
        "prod/packs/in-goa/20261220T031500Z/manifest.json",
        "prod/packs/in-goa/latest.json",
    ]

    catalog_path = tmp_path / "catalog.json"
    catalog = manifest.build_catalog([doc], generated_at="2026-12-20T04:00:00Z")
    manifest.write_json(catalog_path, catalog)
    cat_keys = publish.publish_catalog(catalog_path, bucket="ridehud-packs", prefix="prod/", dry_run=True)
    assert cat_keys == ["prod/catalog/v1/catalog.json"]

    captured = capsys.readouterr()
    combined = captured.out + captured.err
    for secret in (secret_acct, secret_key, secret_val):
        assert secret not in combined
    for flag in ("--s3-chunk-size 64M", "--s3-upload-concurrency 8", "--retries 5", "--low-level-retries 10"):
        assert flag in combined


def test_merge_catalog_preserves_unrebuilt_and_never_downgrades(tmp_path: Path) -> None:
    goa_dir = tmp_path / "goa"
    monaco_dir = tmp_path / "monaco"
    andorra_dir = tmp_path / "andorra"
    for d in (goa_dir, monaco_dir, andorra_dir):
        d.mkdir()

    goa_old = _sample_manifest(goa_dir, build_id="20261101T000000Z")
    goa_new = _sample_manifest(goa_dir, build_id="20261220T031500Z")

    monaco_region = {"region_id": "mc-monaco", "display_name": "Monaco", "country_code": "MC"}
    monaco_old = _sample_manifest(monaco_dir, build_id="20261115T000000Z", region=monaco_region)
    monaco_old["bbox"] = [7.409, 43.724, 7.441, 43.752]
    monaco_new = _sample_manifest(monaco_dir, build_id="20261219T120000Z", region=monaco_region)
    monaco_new["bbox"] = [7.409, 43.724, 7.441, 43.752]

    andorra_region = {"region_id": "ad-andorra", "display_name": "Andorra", "country_code": "AD"}
    andorra_pub = _sample_manifest(andorra_dir, build_id="20261210T060000Z", region=andorra_region)
    andorra_pub["bbox"] = [1.41, 42.43, 1.79, 42.65]

    existing = manifest.build_catalog([goa_old, monaco_new, andorra_pub], generated_at="2026-12-19T12:30:00Z")
    # Fresh has newer Goa, older Monaco (must not replace newer published Monaco), and omits Andorra.
    fresh = manifest.build_catalog([goa_new, monaco_old], generated_at="2026-12-20T04:00:00Z")

    merged = manifest.merge_catalog(existing, fresh, generated_at="2026-12-20T04:05:00Z")
    manifest.validate_catalog(merged)

    assert merged["generated_at"] == "2026-12-20T04:05:00Z"
    assert [r["region_id"] for r in merged["regions"]] == ["ad-andorra", "in-goa", "mc-monaco"]
    by_id = {r["region_id"]: r for r in merged["regions"]}
    assert by_id["ad-andorra"]["build_id"] == "20261210T060000Z"
    assert by_id["in-goa"]["build_id"] == "20261220T031500Z"
    assert by_id["mc-monaco"]["build_id"] == "20261219T120000Z"


def test_fetch_catalog_absent_present_and_errors(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("R2_ACCOUNT_ID", "acct-test")
    monkeypatch.setenv("R2_ACCESS_KEY_ID", "key-test")
    monkeypatch.setenv("R2_SECRET_ACCESS_KEY", "secret-test")
    monkeypatch.setattr(publish, "require_tools", lambda names: None)

    # Absent catalog: rclone lsjson exits 3 or 4.
    for code in (3, 4):
        monkeypatch.setattr(
            publish,
            "run",
            lambda cmd, **kw: subprocess.CompletedProcess(cmd, code, stdout="", stderr="not found"),
        )
        out = tmp_path / f"absent-{code}.json"
        assert publish.fetch_catalog(out, bucket="ridehud-packs", prefix="prod") is False
        assert not out.exists()

    # Non-404 error (e.g. auth failure exit 1) raises PipelineError.
    monkeypatch.setattr(
        publish,
        "run",
        lambda cmd, **kw: subprocess.CompletedProcess(cmd, 1, stdout="", stderr="AccessDenied"),
    )
    with pytest.raises(common.PipelineError, match="AccessDenied"):
        publish.fetch_catalog(tmp_path / "err.json", bucket="ridehud-packs")

    # Present valid catalog: lsjson exits 0, copyto writes valid JSON, fetch_catalog returns True.
    sample_doc = _sample_manifest(tmp_path)
    sample_cat = manifest.build_catalog([sample_doc], generated_at="2026-12-20T04:00:00Z")
    calls: list[list[str]] = []

    def fake_run(cmd, *, env=None, capture=False, check=True, **kw):
        calls.append(list(cmd))
        assert env is not None and env["RCLONE_CONFIG_R2_PROVIDER"] == "Cloudflare"
        if "lsjson" in cmd:
            return subprocess.CompletedProcess(cmd, 0, stdout='[{"Name":"catalog.json","Size":100}]', stderr="")
        assert "copyto" in cmd
        Path(cmd[-1]).write_text(json.dumps(sample_cat) + "\n", encoding="ascii")
        return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

    monkeypatch.setattr(publish, "run", fake_run)
    dest = tmp_path / "fetched" / "published-catalog.json"
    assert publish.fetch_catalog(dest, bucket="ridehud-packs", prefix="prod/") is True
    assert dest.is_file()
    assert json.loads(dest.read_text(encoding="ascii")) == sample_cat
    assert any("r2:ridehud-packs/prod/catalog/v1/catalog.json" in c for c in calls)

    # Corrupt downloaded catalog raises PipelineError and leaves no partial file.
    def fake_run_corrupt(cmd, *, env=None, capture=False, check=True, **kw):
        if "lsjson" in cmd:
            return subprocess.CompletedProcess(cmd, 0, stdout='[{"Name":"catalog.json","Size":10}]', stderr="")
        Path(cmd[-1]).write_text('{"bad": true}\n', encoding="ascii")
        return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

    monkeypatch.setattr(publish, "run", fake_run_corrupt)
    bad_dest = tmp_path / "bad-catalog.json"
    with pytest.raises(common.PipelineError, match="invalid"):
        publish.fetch_catalog(bad_dest, bucket="ridehud-packs")
    assert not bad_dest.exists()
    assert not bad_dest.with_name(bad_dest.name + ".part").exists()


def test_fetch_catalog_empty_s3_prefix(tmp_path, monkeypatch):
    monkeypatch.setattr(publish, "require_tools", lambda names: None)
    monkeypatch.setattr(publish, "_r2_env", lambda: {})

    def empty_bucket(cmd, **kwargs):
        assert "lsjson" in cmd, "attempted to download a missing catalog"
        if "--stat" in cmd:
            return subprocess.CompletedProcess(cmd, 0, stdout='{"IsDir":true,"Size":-1}')
        assert cmd[-1].rstrip("/") == "r2:bucket/prod/catalog/v1"
        return subprocess.CompletedProcess(cmd, 0, stdout='[{"Name":"backup.json"}]')

    monkeypatch.setattr(publish, "run", empty_bucket)
    dest = tmp_path / "published.json"
    assert not publish.fetch_catalog(dest, bucket="bucket", prefix="/prod/")


def test_fetch_catalog_absent_rejects_stale_output(tmp_path, monkeypatch):
    monkeypatch.setattr(publish, "require_tools", lambda names: None)
    monkeypatch.setattr(publish, "_r2_env", lambda: {})
    monkeypatch.setattr(publish, "run", lambda cmd, **kw: subprocess.CompletedProcess(cmd, 3))
    dest = tmp_path / "published.json"
    dest.write_text("stale catalog")
    with pytest.raises(common.PipelineError, match="already exists"):
        publish.fetch_catalog(dest, bucket="bucket", prefix="/prod/")
    assert dest.read_text() == "stale catalog"


def test_publish_rejects_same_size_corruption_before_first_upload(tmp_path, monkeypatch):
    doc = _sample_manifest(tmp_path)
    manifest.write_json(tmp_path / "manifest.json", doc)
    artifact = tmp_path / "places.sqlite.zst"
    artifact.write_bytes(b"x" * artifact.stat().st_size)
    monkeypatch.setattr(publish, "_upload_one", lambda *a, **kw: pytest.fail("started upload"))
    with pytest.raises(common.PipelineError, match="places.sqlite.zst"):
        publish.publish_pack(tmp_path, region_id="in-goa", build_id=doc["build_id"], bucket="bucket", dry_run=True)

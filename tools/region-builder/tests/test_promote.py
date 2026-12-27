"""Unit and FakeR2 tests for ridehud_region_builder.promote."""

from __future__ import annotations

import hashlib
import json
import os
import shutil
import threading
from http.server import ThreadingHTTPServer
from pathlib import Path
from unittest import mock

import pytest

from ridehud_region_builder import manifest, promote, publish
from ridehud_region_builder.common import PipelineError


def _make_pack(pack_dir: Path, region_id: str, display_name: str, sub: str, build_id: str) -> dict:
    pack_dir.mkdir(parents=True, exist_ok=True)
    payloads = {
        "map.pmtiles": b"PMTiles-test-map-" + region_id.encode(),
        "valhalla_tiles.tar.zst": b"zstd-valhalla-" + region_id.encode(),
        "places.sqlite.zst": b"zstd-places-" + region_id.encode(),
    }
    files = []
    for filename, role in (("map.pmtiles", "map"), ("valhalla_tiles.tar.zst", "routing"), ("places.sqlite.zst", "search")):
        data = payloads[filename]
        p = pack_dir / filename
        p.write_bytes(data)
        entry = {
            "filename": filename,
            "role": role,
            "sha256": hashlib.sha256(data).hexdigest(),
            "compressed_bytes": len(data),
            "uncompressed_bytes": len(data) + (10 if filename.endswith(".zst") else 0),
            "compression": "zstd" if filename.endswith(".zst") else "none",
            "content": {"format": "test"},
        }
        if filename.endswith(".zst"):
            entry["uncompressed_sha256"] = hashlib.sha256(data + b"unpacked").hexdigest()
        files.append(entry)

    doc = {
        "schema_version": 1,
        "region_id": region_id,
        "display_name": display_name,
        "country_code": "IN",
        "subdivision_codes": [sub],
        "build_id": build_id,
        "build_date": "2026-12-22T23:00:00Z",
        "bbox": [76.0, 8.0, 80.5, 13.7],
        "osm_timestamp": "2026-12-21T21:22:51Z",
        "attribution": "OSM",
        "source": {"url": "https://example.invalid/source.osm.pbf", "sha256": "0" * 64, "bytes": 1024},
        "builder": {
            "pipeline_version": "1.0.0",
            "git_commit": "abcdef123456",
            "protomaps_commit": "11111111",
            "protomaps_tiles_version": "4.15.2",
            "planetiler_version": "0.10.2",
            "valhalla_version": "3.9.3",
            "pmtiles_version": "1.31.2",
        },
        "files": files,
    }
    manifest.validate_manifest(doc)
    manifest.write_json(pack_dir / "manifest.json", doc)
    return doc


def test_parse_region_specs_accepts_plain_and_pinned() -> None:
    assert promote.parse_region_specs("in-tamil-nadu, in-puducherry/20261222T231224Z") == [
        ("in-tamil-nadu", None),
        ("in-puducherry", "20261222T231224Z"),
    ]


@pytest.mark.parametrize(
    "raw",
    [
        "",
        " , ",
        "IN-TN",
        "in-tamil-nadu,in-tamil-nadu",
        "in-puducherry/not-a-build-id",
        "in-puducherry/20261222T231224Z/extra",
    ],
)
def test_parse_region_specs_rejects_bad_input(raw: str) -> None:
    with pytest.raises(PipelineError):
        promote.parse_region_specs(raw)


def test_validate_buckets_enforces_isolation() -> None:
    assert promote.validate_buckets(
        source_bucket="ridehud-packs",
        source_prefix="",
        target_bucket="ridehud-packs-staging",
        target_prefix="/staging/",
    ) == ("ridehud-packs", "", "ridehud-packs-staging", "staging")

    with pytest.raises(PipelineError, match="production bucket"):
        promote.validate_buckets(
            source_bucket="ridehud-packs-staging",
            source_prefix="staging",
            target_bucket="ridehud-packs",
            target_prefix="",
        )

    with pytest.raises(PipelineError, match="target_prefix"):
        promote.validate_buckets(
            source_bucket="ridehud-packs",
            source_prefix="",
            target_bucket="ridehud-packs-staging",
            target_prefix="",
        )

    with pytest.raises(PipelineError, match="different"):
        promote.validate_buckets(
            source_bucket="ridehud-packs-staging",
            source_prefix="staging",
            target_bucket="ridehud-packs-staging",
            target_prefix="staging",
        )


class _FakeBuckets:
    """In-memory source and target buckets that record which key each access used."""

    def __init__(self, monkeypatch: pytest.MonkeyPatch, root: Path) -> None:
        self.catalogs: dict[str, dict] = {}
        self.packs: dict[str, Path] = {}
        self.events: list[str] = []
        self.published_catalog: dict | None = None
        self.root = root
        for name, value in {
            "R2_ACCOUNT_ID": "a" * 32,
            "SOURCE_R2_ACCESS_KEY_ID": "src-key",
            "SOURCE_R2_SECRET_ACCESS_KEY": "src-secret",
            "TARGET_R2_ACCESS_KEY_ID": "dst-key",
            "TARGET_R2_SECRET_ACCESS_KEY": "dst-secret",
        }.items():
            monkeypatch.setenv(name, value)
        monkeypatch.setattr(promote, "require_tools", lambda names: None)
        monkeypatch.setattr(promote, "_download_object", self._download)
        monkeypatch.setattr(publish, "fetch_catalog", self._fetch_catalog)
        monkeypatch.setattr(publish, "publish_pack", self._publish_pack)
        monkeypatch.setattr(publish, "publish_catalog", self._publish_catalog)

    def add_pack(self, region_id: str, display_name: str, sub: str, build_id: str) -> dict:
        pack_dir = self.root / region_id / build_id
        self.packs[f"packs/{region_id}/{build_id}"] = pack_dir
        return _make_pack(pack_dir, region_id, display_name, sub, build_id)

    def _fetch_catalog(self, dest: Path, *, bucket: str, prefix: str = "") -> bool:
        self.events.append(f"catalog {bucket} {os.environ['R2_ACCESS_KEY_ID']}")
        if bucket in self.catalogs:
            manifest.write_json(dest, self.catalogs[bucket])
        return bucket in self.catalogs

    def _download(self, bucket: str, key: str, dest: Path, *, env: dict[str, str]) -> None:
        self.events.append(f"get {bucket} {env['RCLONE_CONFIG_R2_ACCESS_KEY_ID']} {key}")
        pack, name = key.rsplit("/", 1)
        if pack not in self.packs:
            raise PipelineError(f"object not found: {key}")
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(self.packs[pack] / name, dest)

    def _publish_pack(self, pack_dir: Path, *, region_id: str, build_id: str, **_: object) -> list[str]:
        self.events.append(f"publish {region_id}/{build_id}")
        return []

    def _publish_catalog(self, catalog_path: Path, **_: object) -> list[str]:
        self.published_catalog = json.loads(catalog_path.read_text(encoding="utf-8"))
        return []

    def promote(self, regions: str, work_dir: Path, **options: bool) -> dict:
        return promote.promote_regions(
            regions_raw=regions, source_bucket="ridehud-packs", source_prefix="",
            target_bucket="ridehud-packs-staging", target_prefix="staging", work_dir=work_dir, **options,
        )


def test_dry_run_checks_manifests_and_target_without_copying(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    fake = _FakeBuckets(monkeypatch, tmp_path / "src")
    tn = fake.add_pack("in-tamil-nadu", "Tamil Nadu", "IN-TN", "20261222T222810Z")
    py = fake.add_pack("in-puducherry", "Puducherry", "IN-PY", "20261222T231224Z")
    fake.catalogs["ridehud-packs"] = manifest.build_catalog([tn, py], generated_at="2026-12-22T23:15:05Z")

    report = fake.promote("in-tamil-nadu,in-puducherry", tmp_path / "work", dry_run=True)

    assert report["dry_run"] is True
    assert fake.published_catalog is None
    assert [(p["region_id"], p["build_id"]) for p in report["packs"]] == [
        ("in-tamil-nadu", "20261222T222810Z"),
        ("in-puducherry", "20261222T231224Z"),
    ]
    assert report["catalog_key"] == "staging/catalog/v1/catalog.json"
    assert fake.events == [
        "catalog ridehud-packs src-key",
        "get ridehud-packs src-key packs/in-tamil-nadu/20261222T222810Z/manifest.json",
        "get ridehud-packs src-key packs/in-puducherry/20261222T231224Z/manifest.json",
        "catalog ridehud-packs-staging dst-key",
    ]


def test_dry_run_rejects_a_pinned_build_that_does_not_exist(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    fake = _FakeBuckets(monkeypatch, tmp_path / "src")
    with pytest.raises(PipelineError, match="object not found"):
        fake.promote("in-puducherry/20261222T231225Z", tmp_path / "work", dry_run=True)


def test_merge_honors_an_older_pinned_build_and_keeps_other_regions(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    fake = _FakeBuckets(monkeypatch, tmp_path / "src")
    fake.add_pack("in-puducherry", "Puducherry", "IN-PY", "20261122T000000Z")
    newer = fake.add_pack("in-puducherry", "Puducherry", "IN-PY", "20261222T231224Z")
    goa = fake.add_pack("in-goa", "Goa", "IN-GA", "20261222T230859Z")
    fake.catalogs["ridehud-packs-staging"] = manifest.build_catalog([newer, goa], generated_at="2026-12-23T00:00:00Z")

    fake.promote("in-puducherry/20261122T000000Z", tmp_path / "work", merge=True)

    assert {r["region_id"]: r["build_id"] for r in fake.published_catalog["regions"]} == {
        "in-puducherry": "20261122T000000Z",
        "in-goa": "20261222T230859Z",
    }


def test_merge_can_replace_the_only_listed_region(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    fake = _FakeBuckets(monkeypatch, tmp_path / "src")
    fake.add_pack("in-puducherry", "Puducherry", "IN-PY", "20261122T000000Z")
    newer = fake.add_pack("in-puducherry", "Puducherry", "IN-PY", "20261222T231224Z")
    fake.catalogs["ridehud-packs-staging"] = manifest.build_catalog([newer], generated_at="2026-12-23T00:00:00Z")

    fake.promote("in-puducherry/20261122T000000Z", tmp_path / "work", merge=True)

    assert [r["build_id"] for r in fake.published_catalog["regions"]] == ["20261122T000000Z"]


def test_promote_separates_source_and_target_credentials_and_verifies_sha(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("R2_ACCOUNT_ID", "a" * 32)
    monkeypatch.setenv("SOURCE_R2_ACCESS_KEY_ID", "src-key")
    monkeypatch.setenv("SOURCE_R2_SECRET_ACCESS_KEY", "src-secret")
    monkeypatch.setenv("TARGET_R2_ACCESS_KEY_ID", "dst-key")
    monkeypatch.setenv("TARGET_R2_SECRET_ACCESS_KEY", "dst-secret")

    src_pack = tmp_path / "remote-src"
    py_doc = _make_pack(src_pack, "in-puducherry", "Puducherry", "IN-PY", "20261222T231224Z")
    src_catalog = manifest.build_catalog([py_doc], generated_at="2026-12-22T23:15:05Z")

    events: list[tuple[str, str]] = []

    def fake_fetch_catalog(dest: Path, *, bucket: str, prefix: str = "") -> bool:
        events.append(("fetch_catalog", f"{bucket}:{os.environ['R2_ACCESS_KEY_ID']}"))
        if bucket == "ridehud-packs":
            manifest.write_json(dest, src_catalog)
            return True
        return False

    def fake_download(bucket: str, key: str, dest: Path, *, env: dict[str, str]) -> None:
        events.append(("download", f"{bucket}:{env['RCLONE_CONFIG_R2_ACCESS_KEY_ID']}:{key}"))
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(src_pack / Path(key).name, dest)

    def fake_publish_pack(pack_dir: Path, *, region_id: str, build_id: str, bucket: str, prefix: str = "", dry_run: bool = False) -> list[str]:
        events.append(("publish_pack", f"{bucket}:{os.environ['R2_ACCESS_KEY_ID']}:{prefix}:{region_id}/{build_id}"))
        return [f"{prefix}/packs/{region_id}/{build_id}/manifest.json"]

    def fake_publish_catalog(catalog_path: Path, *, bucket: str, prefix: str = "", dry_run: bool = False) -> list[str]:
        events.append(("publish_catalog", f"{bucket}:{os.environ['R2_ACCESS_KEY_ID']}:{prefix}"))
        doc = json.loads(catalog_path.read_text(encoding="utf-8"))
        assert [r["region_id"] for r in doc["regions"]] == ["in-puducherry"]
        return [f"{prefix}/catalog/v1/catalog.json"]

    monkeypatch.setattr(promote, "require_tools", lambda names: None)
    monkeypatch.setattr(publish, "fetch_catalog", fake_fetch_catalog)
    monkeypatch.setattr(promote, "_download_object", fake_download)
    monkeypatch.setattr(publish, "publish_pack", fake_publish_pack)
    monkeypatch.setattr(publish, "publish_catalog", fake_publish_catalog)

    report = promote.promote_regions(
        regions_raw="in-puducherry",
        source_bucket="ridehud-packs",
        source_prefix="",
        target_bucket="ridehud-packs-staging",
        target_prefix="staging",
        work_dir=tmp_path / "work",
        merge=True,
        dry_run=False,
    )

    assert report["dry_run"] is False
    assert ("fetch_catalog", "ridehud-packs:src-key") in events
    assert ("fetch_catalog", "ridehud-packs-staging:dst-key") in events
    assert ("publish_pack", "ridehud-packs-staging:dst-key:staging:in-puducherry/20261222T231224Z") in events
    assert ("publish_catalog", "ridehud-packs-staging:dst-key:staging") in events
    for kind, detail in events:
        if kind == "download":
            assert detail.startswith("ridehud-packs:src-key:")


def test_promote_rejects_corrupt_downloaded_artifact(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("R2_ACCOUNT_ID", "a" * 32)
    monkeypatch.setenv("SOURCE_R2_ACCESS_KEY_ID", "src-key")
    monkeypatch.setenv("SOURCE_R2_SECRET_ACCESS_KEY", "src-secret")
    monkeypatch.setenv("TARGET_R2_ACCESS_KEY_ID", "dst-key")
    monkeypatch.setenv("TARGET_R2_SECRET_ACCESS_KEY", "dst-secret")

    src_pack = tmp_path / "remote-src"
    _make_pack(src_pack, "in-puducherry", "Puducherry", "IN-PY", "20261222T231224Z")

    def fake_download(bucket: str, key: str, dest: Path, *, env: dict[str, str]) -> None:
        dest.parent.mkdir(parents=True, exist_ok=True)
        raw = (src_pack / Path(key).name).read_bytes()
        if key.endswith("map.pmtiles"):
            raw = b"X" * len(raw)
        dest.write_bytes(raw)

    monkeypatch.setattr(promote, "require_tools", lambda names: None)
    monkeypatch.setattr(promote, "_download_object", fake_download)
    monkeypatch.setattr(publish, "publish_pack", mock.Mock(side_effect=AssertionError("must not publish corrupt pack")))

    with pytest.raises(PipelineError, match="sha256"):
        promote.promote_regions(
            regions_raw="in-puducherry/20261222T231224Z",
            source_bucket="ridehud-packs",
            source_prefix="",
            target_bucket="ridehud-packs-staging",
            target_prefix="staging",
            work_dir=tmp_path / "work",
            dry_run=False,
        )


@pytest.mark.skipif(shutil.which("rclone") is None, reason="rclone not installed on host")
def test_promote_end_to_end_against_fake_r2(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    from test_r2_rclone import FakeR2

    handler = type("Handler", (FakeR2,), {"objects": {}, "uploads": {}, "versioned": [], "deny_put": False})
    server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    endpoint = f"http://127.0.0.1:{server.server_port}"

    for name in [n for n in os.environ if n.startswith(("RCLONE_", "HTTP_PROXY", "HTTPS_PROXY", "http_proxy", "https_proxy"))]:
        monkeypatch.delenv(name)

    orig_r2_env = publish._r2_env

    def local_r2_env() -> dict[str, str]:
        return {**orig_r2_env(), "RCLONE_CONFIG_R2_ENDPOINT": endpoint}

    try:
        monkeypatch.setattr(publish, "_r2_env", local_r2_env)
        monkeypatch.setenv("R2_ACCOUNT_ID", "a" * 32)
        monkeypatch.setenv("R2_ACCESS_KEY_ID", "seed-src-key")
        monkeypatch.setenv("R2_SECRET_ACCESS_KEY", "seed-src-secret")

        tn_dir = tmp_path / "seed" / "in-tamil-nadu" / "20261222T222810Z"
        py_dir = tmp_path / "seed" / "in-puducherry" / "20261222T231224Z"
        tn_doc = _make_pack(tn_dir, "in-tamil-nadu", "Tamil Nadu", "IN-TN", "20261222T222810Z")
        py_doc = _make_pack(py_dir, "in-puducherry", "Puducherry", "IN-PY", "20261222T231224Z")
        src_cat_path = tmp_path / "seed" / "catalog.json"
        manifest.write_json(src_cat_path, manifest.build_catalog([tn_doc, py_doc], generated_at="2026-12-22T23:15:05Z"))

        publish.publish_pack(tn_dir, region_id="in-tamil-nadu", build_id="20261222T222810Z", bucket="ridehud-packs")
        publish.publish_pack(py_dir, region_id="in-puducherry", build_id="20261222T231224Z", bucket="ridehud-packs")
        publish.publish_catalog(src_cat_path, bucket="ridehud-packs")

        monkeypatch.setenv("SOURCE_R2_ACCESS_KEY_ID", "src-ro-key")
        monkeypatch.setenv("SOURCE_R2_SECRET_ACCESS_KEY", "src-ro-secret")
        monkeypatch.setenv("TARGET_R2_ACCESS_KEY_ID", "stg-rw-key")
        monkeypatch.setenv("TARGET_R2_SECRET_ACCESS_KEY", "stg-rw-secret")

        report = promote.promote_regions(
            regions_raw="in-tamil-nadu,in-puducherry",
            source_bucket="ridehud-packs",
            source_prefix="",
            target_bucket="ridehud-packs-staging",
            target_prefix="staging",
            work_dir=tmp_path / "promote-work",
            dry_run=False,
        )

        assert report["dry_run"] is False
        assert {r["region_id"] for r in report["catalog_regions"]} == {"in-tamil-nadu", "in-puducherry"}
        assert handler.versioned == []
        assert "ridehud-packs-staging/staging/catalog/v1/catalog.json" in handler.objects
        assert "ridehud-packs-staging/staging/packs/in-tamil-nadu/latest.json" in handler.objects
        assert "ridehud-packs-staging/staging/packs/in-puducherry/20261222T231224Z/map.pmtiles" in handler.objects
    finally:
        server.shutdown()
        server.server_close()

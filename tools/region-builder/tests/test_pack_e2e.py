"""End-to-end local fixture pack build, verification, catalog generation, and FakeR2 publish with real osmium, Valhalla, SQLite, zstd, pmtiles, and rclone (no network)."""

from __future__ import annotations

import json
import os
import shutil
import sqlite3
import threading
from contextlib import closing
from http.server import ThreadingHTTPServer
from pathlib import Path

import pytest

from conftest import FIXTURES, requires_osmium
from ridehud_region_builder import cli, common, manifest, maptiles, mvt, publish, rider_overlay
from test_r2_rclone import FakeR2

requires_pack_tools = pytest.mark.skipif(
    any(shutil.which(tool) is None for tool in ("osmium", "valhalla_build_tiles", "zstd", "pmtiles", "rclone"))
    or os.environ.get("RIDEHUD_SKIP_VALHALLA_E2E") == "1",
    reason="requires the builder container tools (osmium, valhalla, zstd, pmtiles, rclone)",
)

FIXTURE_REGION = {
    "region_id": "in-tiny-fixture",
    "display_name": "Tiny Fixture",
    "country_code": "IN",
    "subdivision_codes": ["IN-TN"],
    "tier": "free",
    "enabled": True,
    "source": {"url": "https://download.geofabrik.de/asia/india/southern-zone/southern-zone-latest.osm.pbf"},
    "clip": {"iso3166_2": ["IN-TN"], "buffer_km": 0, "fill_holes": True},
    "verify": {
        "route": {"from": [80.1975, 13.0030], "to": [80.2130, 13.0030], "expect_drive_on_right": False},
        "search": ["Thirumalai", "Chennai", "Gandhi Road"],
    },
}


def _offline_build_map(pbf: Path, out_path: Path, work_dir: Path, cache_dir: Path, *, bbox, clip_geojson,
                       threads: int, java_heap: str = "1g") -> dict:
    """Seed an MBTiles from the fixture bbox without Planetiler's 2.3 GB global downloads, then run the real overlay, filter and pmtiles conversion."""
    profile = maptiles.load_profile()
    work_dir.mkdir(parents=True, exist_ok=True)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    mbtiles = work_dir / "planetiler.mbtiles"
    z14_tile = next(tile for tile, _, _ in rider_overlay.tile_points(80.2030, 13.0030, 14))
    z, x, y_tms = maptiles._tms(z14_tile)

    road = mvt.Feature(
        2,
        bytes([9, 1, 2, 10, 3, 4]),
        {k: mvt.encode_value(v) for k, v in {"kind": "major_road", "name": "Market Street", "name:fr": "Drop", "oneway": "yes"}.items()},
        0,
    )
    transit = mvt.Layer("transit")
    transit.add_point(10, 10, {"kind": "rail"})
    raw_tile = mvt.encode({"roads": mvt.Layer("roads", [road]), "transit": transit})

    with closing(sqlite3.connect(mbtiles)) as db, db:
        db.executescript("""
            CREATE TABLE tiles_shallow(zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data_id INTEGER);
            CREATE TABLE tiles_data(tile_data_id INTEGER PRIMARY KEY, tile_data BLOB);
            CREATE VIEW tiles AS SELECT zoom_level, tile_column, tile_row, tile_data
                FROM tiles_shallow JOIN tiles_data USING(tile_data_id);
            CREATE TABLE metadata(name TEXT UNIQUE, value TEXT);
            INSERT INTO metadata VALUES ('format', 'pbf'), ('minzoom', '0'), ('maxzoom', '14'), ('json', '{}');
        """)
        db.execute("INSERT INTO tiles_data VALUES (1, ?)", (raw_tile,))
        db.execute("INSERT INTO tiles_shallow VALUES (0, 0, 0, 1), (?, ?, ?, 1)", (z, x, y_tms))
        overlay = rider_overlay.collect(pbf, profile["overlay"], bbox, clip_geojson)
        content = maptiles.rewrite(db, profile, overlay, bbox)

    common.run(["pmtiles", "convert", "--force", f"--tmpdir={work_dir}", mbtiles, out_path])
    return content


@requires_osmium
@requires_pack_tools
def test_fixture_pack_build_verify_catalog_and_publish(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    pbf = tmp_path / "tiny.osm.pbf"
    common.run(["osmium", "cat", "--overwrite", "-o", pbf, FIXTURES / "tiny.osm"])
    regions_cfg = tmp_path / "regions.json"
    regions_cfg.write_text(json.dumps({"schema_version": 1, "regions": [FIXTURE_REGION]}))
    monkeypatch.setattr(maptiles, "build_map", _offline_build_map)

    out_dir = tmp_path / "out"
    work_dir = tmp_path / "work"
    cache_dir = tmp_path / "cache"
    build_id = "20261222T000000Z"

    rc = cli.main([
        "build",
        "--region", "in-tiny-fixture",
        "--regions-config", str(regions_cfg),
        "--pbf", str(pbf),
        "--out", str(out_dir),
        "--work", str(work_dir),
        "--cache", str(cache_dir),
        "--build-id", build_id,
        "--threads", "2",
    ])
    assert rc == 0

    pack = out_dir / "in-tiny-fixture" / build_id
    assert sorted(p.name for p in pack.iterdir()) == [
        "build-report.json", "manifest.json", "map.pmtiles", "places.sqlite.zst", "valhalla_tiles.tar.zst",
    ]

    doc = json.loads((pack / "manifest.json").read_text())
    manifest.validate_manifest(doc)
    by_role = {f["role"]: f for f in doc["files"]}
    assert set(by_role) == {"map", "routing", "search"}
    assert by_role["routing"]["content"]["valhalla_version"] == "3.9.3"
    assert by_role["routing"]["content"]["admin_source"] == "osm"
    assert by_role["search"]["content"]["places_schema_version"] == 1
    assert by_role["search"]["content"]["row_count"] > 0
    assert "fuel" in by_role["map"]["content"]["overlay"]
    assert "restrictions" in by_role["map"]["content"]["layers"]

    # Re-verify the completed pack from scratch via the CLI.
    assert cli.main(["verify", "--pack", str(pack), "--regions-config", str(regions_cfg), "--work", str(work_dir)]) == 0

    # Generate and validate catalog.json.
    catalog_path = out_dir / "catalog.json"
    assert cli.main(["catalog", "--out", str(out_dir), "--output", str(catalog_path), "--pack", str(pack)]) == 0
    catalog_doc = json.loads(catalog_path.read_text())
    manifest.validate_catalog(catalog_doc)
    assert len(catalog_doc["regions"]) == 1
    assert catalog_doc["regions"][0]["manifest_key"] == f"packs/in-tiny-fixture/{build_id}/manifest.json"

    # Publish pack + catalog to a local FakeR2 with real rclone, then fetch the catalog back.
    handler = type("PackR2Handler", (FakeR2,), {"objects": {}, "uploads": {}, "versioned": [], "deny_put": False})
    server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        monkeypatch.setenv("R2_ACCOUNT_ID", "0123456789abcdef0123456789abcdef")
        monkeypatch.setenv("R2_ACCESS_KEY_ID", "r2keyid_dummy")
        monkeypatch.setenv("R2_SECRET_ACCESS_KEY", "r2secret_dummy")
        for name in [n for n in os.environ if n.startswith(("RCLONE_", "HTTP_PROXY", "HTTPS_PROXY", "http_proxy", "https_proxy"))]:
            monkeypatch.delenv(name)
        real_env = publish._r2_env
        monkeypatch.setattr(
            publish,
            "_r2_env",
            lambda: {**real_env(), "RCLONE_CONFIG_R2_ENDPOINT": f"http://127.0.0.1:{server.server_port}"},
        )

        keys = publish.publish_pack(pack, region_id="in-tiny-fixture", build_id=build_id, bucket="ridehud-packs")
        cat_keys = publish.publish_catalog(catalog_path, bucket="ridehud-packs")
        assert handler.versioned == []
        assert set(keys) == {
            f"packs/in-tiny-fixture/{build_id}/map.pmtiles",
            f"packs/in-tiny-fixture/{build_id}/valhalla_tiles.tar.zst",
            f"packs/in-tiny-fixture/{build_id}/places.sqlite.zst",
            f"packs/in-tiny-fixture/{build_id}/manifest.json",
            "packs/in-tiny-fixture/latest.json",
        }
        assert cat_keys == ["catalog/v1/catalog.json"]

        fetched = tmp_path / "fetched-catalog.json"
        assert publish.fetch_catalog(fetched, bucket="ridehud-packs") is True
        assert json.loads(fetched.read_text()) == catalog_doc
    finally:
        server.shutdown()
        server.server_close()

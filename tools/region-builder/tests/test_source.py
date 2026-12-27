import json
from pathlib import Path

import pytest

from conftest import requires_osmium
from ridehud_region_builder import cli, source
from ridehud_region_builder.common import PipelineError

shapely = pytest.importorskip("shapely")
from shapely.geometry import Point, Polygon, mapping  # noqa: E402


def feature(code, geom, boundary="administrative"):
    return {"type": "Feature", "properties": {"ISO3166-2": code, "boundary": boundary}, "geometry": mapping(geom)}


def square(x0, y0, size, hole=None):
    shell = [(x0, y0), (x0 + size, y0), (x0 + size, y0 + size), (x0, y0 + size)]
    return Polygon(shell, [hole] if hole else [])


def test_fill_holes_keeps_enclaves_inside_the_state():
    hole = [(80.4, 12.4), (80.6, 12.4), (80.6, 12.6), (80.4, 12.6)]
    state = square(80.0, 12.0, 1.0, hole=hole)
    kept = source.polygon_from_features([feature("IN-TN", state)], ["IN-TN"], buffer_km=0, fill_holes=True)
    open_hole = source.polygon_from_features([feature("IN-TN", state)], ["IN-TN"], buffer_km=0, fill_holes=False)
    assert kept.contains(Point(80.5, 12.5))
    assert not open_hole.contains(Point(80.5, 12.5))


def test_union_of_several_codes_and_buffer_in_kilometres():
    a = square(10.0, 50.0, 0.1)
    b = square(10.1, 50.0, 0.1)
    merged = source.polygon_from_features([feature("XX-A", a), feature("XX-B", b)], ["XX-A", "XX-B"], buffer_km=0, fill_holes=True)
    assert len(merged.geoms) == 1
    buffered = source.polygon_from_features([feature("XX-A", a)], ["XX-A"], buffer_km=5, fill_holes=False)
    # 5 km is about 0.045 degrees of latitude; the simplify step may shave up to 100 m.
    assert buffered.bounds[3] - a.bounds[3] == pytest.approx(0.045, abs=0.003)
    assert buffered.contains(Point(10.05, 50.13))


def test_missing_or_wrong_boundary_is_reported():
    with pytest.raises(PipelineError, match="XX-B"):
        source.polygon_from_features([feature("XX-A", square(0, 0, 1))], ["XX-A", "XX-B"], buffer_km=0, fill_holes=False)
    with pytest.raises(PipelineError):
        source.polygon_from_features([feature("XX-A", square(0, 0, 1), boundary="postal_code")], ["XX-A"], buffer_km=0, fill_holes=False)
    with pytest.raises(PipelineError):
        source.polygon_from_features([feature("XX-A", square(0, 0, 1))], ["XX-A"], buffer_km=500, fill_holes=False)


def test_bbox_helpers():
    assert source.round_bbox((1.0000004, 2.0000004, 3.0000004, 4.0000004)) == (1.0, 2.0, 3.000001, 4.000001)
    assert source.validate_bbox([1, 2, 3, 4]) == (1.0, 2.0, 3.0, 4.0)
    for bad in ([3, 2, 1, 4], [1, 2, 3], [-200, 0, 1, 1]):
        with pytest.raises(PipelineError):
            source.validate_bbox(bad)


def test_download_rejects_non_https_or_non_pbf(tmp_path):
    for url in ("http://example.com/a.osm.pbf", "https://example.com/a.zip"):
        with pytest.raises(PipelineError):
            source.download_pbf(url, tmp_path)


def write_boundary_osm(path: Path) -> None:
    # A 0.1 degree square boundary relation with one node inside and one well outside it.
    corners = [(1, 10.0, 50.0), (2, 10.1, 50.0), (3, 10.1, 50.1), (4, 10.0, 50.1)]
    nodes = [f'<node id="{i}" version="1" timestamp="2026-12-01T00:00:00Z" lat="{lat}" lon="{lon}"/>' for i, lon, lat in corners]
    nodes.append('<node id="10" version="1" timestamp="2026-12-02T03:04:05Z" lat="50.05" lon="10.05"><tag k="amenity" v="fuel"/></node>')
    nodes.append('<node id="11" version="1" timestamp="2026-12-01T00:00:00Z" lat="51.0" lon="11.0"><tag k="amenity" v="fuel"/></node>')
    ways = ['<way id="100" version="1" timestamp="2026-12-01T00:00:00Z"><nd ref="1"/><nd ref="2"/><nd ref="3"/></way>',
            '<way id="101" version="1" timestamp="2026-12-01T00:00:00Z"><nd ref="3"/><nd ref="4"/><nd ref="1"/></way>']
    relation = ('<relation id="1000" version="1" timestamp="2026-12-01T00:00:00Z">'
                '<member type="way" ref="100" role="outer"/><member type="way" ref="101" role="outer"/>'
                '<tag k="type" v="boundary"/><tag k="boundary" v="administrative"/><tag k="admin_level" v="4"/>'
                '<tag k="ISO3166-2" v="XX-AA"/><tag k="name" v="Test State"/></relation>')
    path.write_text('<?xml version="1.0" encoding="UTF-8"?>\n<osm version="0.6" generator="test">\n'
                    + "\n".join(nodes + ways + [relation]) + "\n</osm>\n")


@requires_osmium
def test_iso_clip_end_to_end(tmp_path):
    osm = tmp_path / "state.osm"
    write_boundary_osm(osm)
    region = {"region_id": "xx-test", "clip": {"iso3166_2": ["XX-AA"], "buffer_km": 1, "fill_holes": True}}
    result = source.prepare_source(region, cache_dir=tmp_path / "cache", work_dir=tmp_path / "work", pbf_override=osm)
    assert result.osm_timestamp == "2026-12-02T03:04:05Z"
    assert result.bbox[0] < 10.0 < 10.1 < result.bbox[2]
    assert result.clip["mode"] == "iso3166_2"
    assert result.manifest_source()["clip"]["codes"] == ["XX-AA"]
    clip = json.loads(result.clip_geojson.read_text())
    assert clip["features"][0]["geometry"]["type"] == "MultiPolygon"
    ids = source.run(["osmium", "cat", "-f", "opl", str(result.pbf)], capture=True).stdout
    assert "\nn10 " in "\n" + ids
    assert "\nn11 " not in "\n" + ids
    header = source.run(["osmium", "fileinfo", "-g", "header.option.osmosis_replication_timestamp", str(result.pbf)], capture=True).stdout
    assert header.strip() == "2026-12-02T03:04:05Z"


@requires_osmium
def test_bbox_clip_and_no_clip(tmp_path):
    osm = tmp_path / "state.osm"
    write_boundary_osm(osm)
    boxed = source.prepare_source({"region_id": "xx-box", "clip": {"bbox": [10.0, 50.0, 10.2, 50.2]}},
                                  cache_dir=tmp_path / "cache", work_dir=tmp_path / "box", pbf_override=osm)
    assert boxed.bbox == (10.0, 50.0, 10.2, 50.2)
    assert boxed.clip_geojson is not None
    whole = source.prepare_source({"region_id": "xx-all"}, cache_dir=tmp_path / "cache", work_dir=tmp_path / "all", pbf_override=osm)
    assert whole.pbf == osm and whole.clip_geojson is None
    assert whole.bbox[2] >= 11.0 and whole.bbox[3] >= 51.0


def write_split_boundary(path_a: Path, path_b: Path, stamp_b: str = "2026-12-02T03:04:05Z") -> None:
    # Each extract holds half of the boundary ring, as Geofabrik zone extracts do for a state on the zone edge.
    def node(i, lon, lat, ts="2026-12-01T00:00:00Z", tag=""):
        return f'<node id="{i}" version="1" timestamp="{ts}" lat="{lat}" lon="{lon}">{tag}</node>'
    relation = ('<relation id="1000" version="1" timestamp="2026-12-01T00:00:00Z">'
                '<member type="way" ref="100" role="outer"/><member type="way" ref="101" role="outer"/>'
                '<tag k="type" v="boundary"/><tag k="boundary" v="administrative"/><tag k="admin_level" v="4"/>'
                '<tag k="ISO3166-2" v="XX-AA"/></relation>')
    fuel = '<tag k="amenity" v="fuel"/>'
    a = [node(1, 10.0, 50.0), node(2, 10.1, 50.0), node(3, 10.1, 50.1), node(10, 10.05, 50.05, "2026-12-02T03:04:05Z", fuel),
         '<way id="100" version="1" timestamp="2026-12-01T00:00:00Z"><nd ref="1"/><nd ref="2"/><nd ref="3"/></way>', relation]
    b = [node(1, 10.0, 50.0), node(3, 10.1, 50.1), node(4, 10.0, 50.1), node(12, 9.995, 50.05, stamp_b, fuel),
         '<way id="101" version="1" timestamp="2026-12-01T00:00:00Z"><nd ref="3"/><nd ref="4"/><nd ref="1"/></way>', relation]
    for path, body in ((path_a, a), (path_b, b)):
        path.write_text('<?xml version="1.0" encoding="UTF-8"?>\n<osm version="0.6" generator="test">\n'
                        + "\n".join(body) + "\n</osm>\n")


@requires_osmium
def test_boundary_split_across_extracts_needs_and_uses_extra_source(tmp_path):
    west, south = tmp_path / "west.osm", tmp_path / "south.osm"
    write_split_boundary(west, south)
    region = {"region_id": "xx-test", "clip": {"iso3166_2": ["XX-AA"], "buffer_km": 1, "fill_holes": True}}
    with pytest.raises(PipelineError, match="extra_urls"):
        source.prepare_source(region, cache_dir=tmp_path / "cache", work_dir=tmp_path / "one", pbf_override=west)
    result = source.prepare_source(region, cache_dir=tmp_path / "cache", work_dir=tmp_path / "two", pbf_override=[west, south])
    opl = "\n" + source.run(["osmium", "cat", "-f", "opl", str(result.pbf)], capture=True).stdout
    # n12 lies only in the second extract, inside the 1 km buffer west of the boundary.
    assert "\nn10 " in opl and "\nn12 " in opl
    assert opl.count("\nr1000 ") == 1 and opl.count("\nn1 ") == 1
    multiple = source.run(["osmium", "fileinfo", "-e", "-g", "data.multiple_versions", str(result.pbf)], capture=True).stdout
    assert multiple.strip() == "no"
    header = source.run(["osmium", "fileinfo", "-g", "header.option.osmosis_replication_timestamp", str(result.pbf)], capture=True).stdout
    assert header.strip() == "2026-12-02T03:04:05Z"
    doc = result.manifest_source()
    assert len(doc["extra"]) == 1 and doc["extra"][0]["bytes"] == south.stat().st_size and "url" not in doc


@requires_osmium
def test_extracts_from_different_snapshots_are_rejected(tmp_path):
    west, south = tmp_path / "west.osm", tmp_path / "south.osm"
    write_split_boundary(west, south, stamp_b="2026-12-03T00:00:00Z")
    region = {"region_id": "xx-test", "clip": {"iso3166_2": ["XX-AA"], "buffer_km": 1, "fill_holes": True}}
    with pytest.raises(PipelineError, match="different OSM snapshots"):
        source.prepare_source(region, cache_dir=tmp_path / "cache", work_dir=tmp_path / "w", pbf_override=[west, south])


def add_country_relation(path: Path, driving_side: str | None) -> None:
    # The country relation sits in the extract with its far-away border ways missing, as in India's zone files.
    tags = '<tag k="type" v="boundary"/><tag k="boundary" v="administrative"/><tag k="admin_level" v="2"/>' \
           '<tag k="ISO3166-1" v="XX"/><tag k="name" v="Testland"/>'
    if driving_side:
        tags += f'<tag k="driving_side" v="{driving_side}"/>'
    rel = f'<relation id="2000" version="1" timestamp="2026-12-01T00:00:00Z"><member type="way" ref="999999" role="outer"/>{tags}</relation>'
    path.write_text(path.read_text().replace("\n</osm>", "\n" + rel + "\n</osm>"))


@requires_osmium
def test_admin_fallback_carries_country_tags_over_the_clip_polygon(tmp_path):
    osm = tmp_path / "state.osm"
    write_boundary_osm(osm)
    add_country_relation(osm, "left")
    region = {"region_id": "xx-test", "country_code": "XX", "clip": {"iso3166_2": ["XX-AA"], "buffer_km": 1, "fill_holes": True}}
    result = source.prepare_source(region, cache_dir=tmp_path / "cache", work_dir=tmp_path / "work", pbf_override=osm)
    exported = source.run(["osmium", "export", "-f", "geojsonseq", str(result.admin_fallback)], capture=True).stdout
    polygons = [json.loads(line.lstrip("\x1e")) for line in exported.splitlines() if line.strip()]
    polygons = [f for f in polygons if f["geometry"]["type"] == "MultiPolygon"]
    assert len(polygons) == 1
    props = polygons[0]["properties"]
    assert props["driving_side"] == "left" and props["ISO3166-1"] == "XX" and props["admin_level"] == "2"
    clip = shapely.geometry.shape(json.loads(result.clip_geojson.read_text())["features"][0]["geometry"])
    # The pad keeps Valhalla's ST_Covers(country, state) true despite coordinate rounding.
    assert shapely.geometry.shape(polygons[0]["geometry"]).covers(clip)


@requires_osmium
def test_admin_fallback_without_country_relation_defaults_to_iso_code(tmp_path):
    osm = tmp_path / "state.osm"
    write_boundary_osm(osm)
    tags = source.country_tags([osm], "XX", tmp_path)
    assert tags["ISO3166-1"] == "XX" and "driving_side" not in tags and tags["admin_level"] == "2"


@pytest.mark.skipif(not __import__("shutil").which("valhalla_build_admins"), reason="needs valhalla_build_admins")
def test_valhalla_reads_left_hand_traffic_from_admin_fallback(tmp_path):
    import sqlite3
    from shapely.geometry import box
    fallback = source.write_admin_fallback(box(10.0, 50.0, 10.1, 50.1), {"type": "boundary", "boundary": "administrative",
                                           "admin_level": "2", "ISO3166-1": "IN", "name": "India"},
                                           tmp_path / "admin-fallback.osm.pbf")
    config = source.run(["valhalla_build_config", "--mjolnir-admin", str(tmp_path / "admin.sqlite")], capture=True).stdout
    (tmp_path / "valhalla.json").write_text(config)
    source.run(["valhalla_build_admins", "-c", str(tmp_path / "valhalla.json"), str(fallback)])
    rows = sqlite3.connect(tmp_path / "admin.sqlite").execute("SELECT admin_level, iso_code, drive_on_right FROM admins").fetchall()
    # Valhalla 3.9.3 ignores driving_side and looks the country name up in its own left-hand traffic list.
    assert rows == [(2, "IN", 0)]


def test_download_not_modified_ignores_interrupted_part(tmp_path, monkeypatch):
    cached = tmp_path / "zone.osm.pbf"
    cached.write_bytes(b"complete")
    part = tmp_path / "zone.osm.pbf.part"
    part.write_bytes(b"partial")
    monkeypatch.setattr(source, "run", lambda cmd: None)
    assert source.download_pbf("https://example.org/zone.osm.pbf", tmp_path).read_bytes() == b"complete"
    assert not part.exists()


def failing_curl(cmd):
    raise PipelineError("command failed (22) after 3s: curl ... 404")


def test_download_falls_back_to_a_recent_cache_when_the_check_fails(tmp_path, monkeypatch):
    # Geofabrik 404ed the -z freshness check mid-run and two regions failed despite a good extract in the cache.
    cached = tmp_path / "zone.osm.pbf"
    cached.write_bytes(b"complete")
    (tmp_path / "zone.osm.pbf.part").write_bytes(b"partial")
    monkeypatch.setattr(source, "run", failing_curl)
    assert source.download_pbf("https://example.org/zone.osm.pbf", tmp_path).read_bytes() == b"complete"
    assert not (tmp_path / "zone.osm.pbf.part").exists()


def test_download_failure_still_raises_without_a_recent_cache(tmp_path, monkeypatch):
    import os
    import time
    monkeypatch.setattr(source, "run", failing_curl)
    with pytest.raises(PipelineError, match="404"):
        source.download_pbf("https://example.org/zone.osm.pbf", tmp_path)
    stale = tmp_path / "zone.osm.pbf"
    stale.write_bytes(b"old")
    old = time.time() - source.CACHED_EXTRACT_MAX_AGE_S - 60
    os.utime(stale, (old, old))
    with pytest.raises(PipelineError, match="404"):
        source.download_pbf("https://example.org/zone.osm.pbf", tmp_path)


def test_download_retries_transient_http_errors(tmp_path, monkeypatch):
    calls = []
    monkeypatch.setattr(source, "run", lambda cmd: calls.append(cmd))
    (tmp_path / "zone.osm.pbf").write_bytes(b"complete")
    source.download_pbf("https://example.org/zone.osm.pbf", tmp_path)
    assert "--retry-all-errors" in calls[0]


def test_cached_extract_is_used_without_contacting_the_server(tmp_path, monkeypatch):
    monkeypatch.setattr(source, "run", lambda *a, **k: pytest.fail("must not download"))
    with pytest.raises(PipelineError, match="fetch-extracts"):
        source.download_pbf("https://example.org/zone.osm.pbf", tmp_path, refresh=False)
    (tmp_path / "zone.osm.pbf").write_bytes(b"cached")
    assert source.download_pbf("https://example.org/zone.osm.pbf", tmp_path, refresh=False).read_bytes() == b"cached"


def test_fetch_extracts_downloads_a_shared_extract_once(tmp_path, monkeypatch):
    seen = []
    monkeypatch.setattr(source, "download_pbf", lambda url, dest, *, retries: seen.append((url.rsplit("/", 1)[1], retries)) or dest)
    assert cli.main(["fetch-extracts", "--regions", "in-goa,in-kerala,in-tamil-nadu", "--cache", str(tmp_path)]) == 0
    assert seen == [("western-zone-latest.osm.pbf", 30), ("southern-zone-latest.osm.pbf", 30)]
    assert cli.main(["fetch-extracts", "--regions", "in-nowhere", "--cache", str(tmp_path)]) == 1

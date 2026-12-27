"""Validation tests for the real config/regions.json region catalog."""

from __future__ import annotations

import json
from pathlib import Path

from ridehud_region_builder import manifest

TOOLS_DIR = Path(__file__).resolve().parent.parent
REGIONS_PATH = TOOLS_DIR / "config" / "regions.json"

# Conservative expected bounding boxes [minLon, minLat, maxLon, maxLat] for each configured region.
EXPECTED_BBOXES: dict[str, tuple[float, float, float, float]] = {
    "in-tamil-nadu": (76.2, 8.0, 80.4, 13.6),
    "in-kerala": (74.8, 8.2, 77.5, 12.9),
    "in-karnataka": (74.0, 11.5, 78.6, 18.5),
    "in-andhra-pradesh": (76.7, 12.6, 84.8, 19.2),
    "in-telangana": (77.2, 15.8, 81.4, 19.9),
    "in-goa": (73.6, 14.8, 74.4, 15.8),
    "in-puducherry": (79.7, 11.8, 79.9, 12.0),
    "mc-monaco": (7.40, 43.72, 7.45, 43.76),
    "ad-andorra": (1.40, 42.42, 1.80, 42.66),
    "lu-luxembourg": (5.72, 49.44, 6.54, 50.19),
    "de-berlin": (13.08, 52.33, 13.77, 52.68),
    "gb-greater-london": (-0.52, 51.28, 0.34, 51.70),
    "us-delaware": (-75.80, 38.45, -75.04, 39.85),
}


def _find_geofabrik_index() -> Path | None:
    candidates = [
        Path("/data/geofabrik-index-v1-nogeom.json"),
        TOOLS_DIR.parent.parent / ".tmp" / "region-builder" / "geofabrik-index-v1-nogeom.json",
    ]
    for path in candidates:
        if path.is_file():
            return path
    return None


def test_regions_config_validates_and_has_expected_regions() -> None:
    doc = manifest.load_regions(REGIONS_PATH)
    regions = doc["regions"]
    ids = [r["region_id"] for r in regions]
    assert len(ids) == len(set(ids))
    assert set(ids) == set(EXPECTED_BBOXES)


def test_region_urls_are_geofabrik_and_match_index_if_present() -> None:
    doc = manifest.load_regions(REGIONS_PATH)
    index_path = _find_geofabrik_index()
    known_urls: set[str] | None = None
    if index_path is not None:
        index = json.loads(index_path.read_text(encoding="utf-8"))
        known_urls = {
            feat.get("properties", {}).get("urls", {}).get("pbf")
            for feat in index.get("features", [])
        }

    for region in doc["regions"]:
        url = region["source"]["url"]
        assert url.startswith("https://download.geofabrik.de/")
        assert url.endswith(".osm.pbf")
        if known_urls is not None:
            assert url in known_urls, f"{region['region_id']} URL not found in Geofabrik index: {url}"

        rid = region["region_id"]
        if rid == "in-goa":
            assert "/western-zone/" in url
        elif rid.startswith("in-"):
            assert "/southern-zone/" in url


def test_region_clip_rules_and_verify_blocks() -> None:
    doc = manifest.load_regions(REGIONS_PATH)
    for region in doc["regions"]:
        rid = region["region_id"]
        verify = region["verify"]
        route = verify["route"]
        min_lon, min_lat, max_lon, max_lat = EXPECTED_BBOXES[rid]

        for end_name in ("from", "to"):
            lon, lat = route[end_name]
            assert min_lon <= lon <= max_lon, f"{rid} route.{end_name} lon {lon} outside [{min_lon}, {max_lon}]"
            assert min_lat <= lat <= max_lat, f"{rid} route.{end_name} lat {lat} outside [{min_lat}, {max_lat}]"
        assert route["from"] != route["to"]

        expected_right = region["country_code"] not in ("IN", "GB")
        assert route["expect_drive_on_right"] is expected_right

        queries = verify["search"]
        assert len(queries) >= 2
        for query in queries:
            assert query.isascii() and query.strip() == query

        if rid == "in-puducherry":
            assert region["clip"]["fill_holes"] is False
            assert 0 < region["clip"]["buffer_km"] <= 5
        elif rid.startswith("in-"):
            assert region["clip"]["fill_holes"] is True
            assert region["clip"]["buffer_km"] == 10
        else:
            assert "clip" not in region

        if rid == "in-telangana":
            assert region["subdivision_codes"] == ["IN-TS"]
            assert region["clip"]["iso3166_2"] == ["IN-TS"]
        elif rid == "in-goa":
            assert region["subdivision_codes"] == ["IN-GA"]
            assert region["clip"]["iso3166_2"] == ["IN-GA"]

import gzip
import json
import shutil
import sqlite3
import subprocess

import pytest
from shapely.geometry import Polygon

from ridehud_region_builder import maptiles, mvt, rider_overlay
from ridehud_region_builder.common import VerificationError


def test_profile_matches_hud():
    profile = maptiles.load_profile()
    assert profile["maxzoom"] == 14
    assert list(profile["layers"]) == [
        "boundaries", "buildings", "earth", "landuse", "places", "pois", "roads", "restrictions", "water"
    ]
    assert "restrictions" not in maptiles._planetiler_layers(profile).split(",")
    kinds = {kind for tags in profile["overlay"].values() for kind in tags.values()}
    assert kinds == {
        "fuel", "charging_station", "drinking_water", "motorcycle_repair", "bicycle", "bicycle_repair_station",
        "parking", "motorcycle_parking", "bicycle_parking", "speed_camera", "traffic_signals", "level_crossing",
        "railway_crossing", "hospital", "clinic", "pharmacy", "police", "toilets",
        "restaurant", "fast_food", "cafe", "food_court", "atm", "bank", "hotel", "motel", "guest_house", "hostel",
        "station", "bus_station", "aerodrome",
    }
    assert kinds <= set(profile["layers"]["pois"]["kinds"])


def test_e7_bounds_do_not_shrink_when_truncated():
    bbox = (-10.000001, -11.000001, 12.000001, 13.000001)
    bounds = [int(float(v) * 1e7) / 1e7 for v in maptiles._mbtiles_bounds(bbox).split(",")]
    assert bounds[0] <= bbox[0] and bounds[1] <= bbox[1]
    assert bounds[2] >= bbox[2] and bounds[3] >= bbox[3]


def _roads():
    attrs = {"name:de": "Weg", "name:en": "Road", "oneway": "yes", "kind": "major_road", "extra": True}
    line = mvt.Feature(2, bytes([9, 1, 2, 10, 3, 4]), {k: mvt.encode_value(v) for k, v in attrs.items()}, 0)
    return mvt.Layer("roads", [line])


def test_filter_keeps_geometry_and_removes_unused_table_entries():
    layers = {name: mvt.Layer(name) for name in ["landcover", "transit", "pois", "landuse", "buildings"]}
    for layer in layers.values():
        layer.add_point(10, 11, {"kind": "industrial", "name": "Remove"})
    layers["landuse"].add_point(12, 13, {"kind": "park", "name": "Remove"})
    layers["roads"] = _roads()
    filtered = maptiles.filter_layers(mvt.decode(mvt.encode(layers)), maptiles.load_profile())
    result = mvt.encode(filtered)
    for removed in (b"name:de", b"Weg", b"industrial", b"Remove", b"extra"):
        assert removed not in gzip.decompress(result)
    decoded = mvt.decode(result)
    assert set(decoded) == {"roads", "landuse", "buildings"}
    assert decoded["buildings"].features[0].attrs == {}
    assert decoded["landuse"].features[0].get("kind") == "park"
    line = decoded["roads"].features[0]
    assert line.id == 0 and line.geometry == layers["roads"].features[0].geometry
    assert set(line.attrs) == {"name:en", "kind", "oneway"}


@pytest.mark.parametrize("z", [13, 14])
def test_buffer_at_corner_and_inside(z):
    mid = 1 << (z - 1)
    points = list(rider_overlay.tile_points(0, 0, z))
    assert len(points) == 4
    assert ((z, mid, mid), 0, 0) in points
    assert ((z, mid - 1, mid - 1), 4096, 4096) in points
    near = list(rider_overlay.tile_points(0.0001, -0.0001, z))
    assert any(x > 4096 and y > 4096 for _, x, y in near)
    assert len(list(rider_overlay.tile_points(0.01, -0.01, z))) == 1


def test_duplicate_suppression_is_per_kind():
    layer = mvt.Layer("pois")
    layer.add_point(32, 33, {"kind": "fuel"})
    rider_overlay.append_markers(layer, (14, 8192, 8192), [
        rider_overlay.Marker(34, 33, "fuel", {}),
        rider_overlay.Marker(32, 33, "parking", {}),
        rider_overlay.Marker(40, 33, "fuel", {"name": "Fuel"}),
    ])
    assert [f.get("kind") for f in layer.features] == ["fuel", "parking", "fuel"]
    assert layer.features[2].get("name") == "Fuel"


def test_collect_nodes_and_closed_way_in_clip(tmp_path):
    source = tmp_path / "test.osm"
    source.write_text("""<osm version="0.6">
<node id="1" lat="1" lon="1"><tag k="railway" v="crossing"/></node>
<node id="2" lat="1" lon="2"/>
<node id="3" lat="2" lon="2"/>
<node id="4" lat="2" lon="1"/>
<node id="5" lat="3" lon="3"><tag k="amenity" v="parking"/></node>
<way id="10"><nd ref="1"/><nd ref="2"/><nd ref="3"/><nd ref="4"/><nd ref="1"/>
<tag k="amenity" v="fuel"/><tag k="name:en" v="Test"/></way>
</osm>""")
    clip = tmp_path / "clip.geojson"
    clip.write_text(json.dumps({"type": "Polygon", "coordinates": [[[0, 0], [2, 0], [2, 2], [0, 2], [0, 0]]]}))
    result = rider_overlay.collect(source, maptiles.load_profile()["overlay"], (0, 0, 4, 4), clip)
    assert result.counts == {"railway_crossing": 1, "fuel": 1}
    for z in (13, 14):
        for tile, x, y in rider_overlay.tile_points(1.5, 1.5, z):
            assert rider_overlay.Marker(x, y, "fuel", {"name:en": "Test"}) in result.tiles[tile]


def test_stations_halts_and_airports_get_markers(tmp_path):
    source = tmp_path / "test.osm"
    tags = [("railway", "station"), ("railway", "halt"), ("amenity", "bus_station"), ("aeroway", "aerodrome"), ("railway", "platform")]
    nodes = "".join(f'<node id="{i}" lat="{i}" lon="1"><tag k="{k}" v="{v}"/></node>' for i, (k, v) in enumerate(tags, start=1))
    source.write_text(f'<osm version="0.6">{nodes}</osm>')
    result = rider_overlay.collect(source, maptiles.load_profile()["overlay"], (0, 0, 9, 9), None)
    assert result.counts == {"station": 2, "bus_station": 1, "aerodrome": 1}


def test_area_marker_lies_inside_the_area_and_matches_protomaps(tmp_path):
    # An L-shaped hospital: its centroid falls in the yard outside the building.
    corners = [(0, 0), (0.004, 0), (0.004, 0.0004), (0.0004, 0.0004), (0.0004, 0.004), (0, 0.004)]
    nodes = "".join(f'<node id="{i}" lon="{lon}" lat="{lat}"/>' for i, (lon, lat) in enumerate(corners, start=1))
    refs = "".join(f'<nd ref="{i}"/>' for i in (1, 2, 3, 4, 5, 6, 1))
    source = tmp_path / "test.osm"
    source.write_text(f'<osm version="0.6">{nodes}<way id="10">{refs}<tag k="amenity" v="hospital"/></way></osm>')
    result = rider_overlay.collect(source, maptiles.load_profile()["overlay"], (-1, -1, 1, 1), None)
    point = Polygon(corners).representative_point()
    tile, x, y = next(p for p in rider_overlay.tile_points(point.x, point.y, 14) if p[0] == (14, 8192, 8191))
    markers = result.tiles[tile]
    assert [(m.x, m.y, m.kind) for m in markers] == [(x, y, "hospital")]

    layer = mvt.Layer("pois")
    layer.add_point(x, y, {"kind": "hospital"})
    rider_overlay.append_markers(layer, tile, markers)
    assert len(layer.features) == 1


@pytest.fixture
def mbtiles(tmp_path):
    path = tmp_path / "input.mbtiles"
    db = sqlite3.connect(path)
    db.executescript("""
        CREATE TABLE tiles_shallow(zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data_id INTEGER);
        CREATE TABLE tiles_data(tile_data_id INTEGER PRIMARY KEY, tile_data BLOB);
        CREATE VIEW tiles AS SELECT zoom_level, tile_column, tile_row, tile_data
            FROM tiles_shallow JOIN tiles_data USING(tile_data_id);
        CREATE TABLE metadata(name TEXT UNIQUE, value TEXT);
        INSERT INTO metadata VALUES ('format', 'pbf'), ('minzoom', '0'), ('maxzoom', '14'), ('json', '{}');
        INSERT INTO tiles_shallow VALUES (0,0,0,1), (14,8192,8191,1), (14,8193,8191,1);
    """)
    db.execute("INSERT INTO tiles_data VALUES (1,?)", (mvt.encode({"roads": _roads()}),))
    overlay = rider_overlay.Overlay(has_oneway=True)
    overlay.counts["fuel"] = 1
    for z in (13, 14):
        mid = 1 << (z - 1)
        overlay.tiles[z, mid, mid].append(rider_overlay.Marker(256, 256, "fuel", {}))
    # The second tile shares its background blob with the first and has no markers of its own.
    overlay.restrictions[14, 8193, 8192].append((300, 400, {"kind": "no", "from_bearing": 90, "to_bearing": 0}))
    maptiles.rewrite(db, maptiles.load_profile(), overlay, (-1, -1, 1, 1))
    db.commit()
    db.close()
    return path


def test_rewrite_metadata_and_isolation(mbtiles):
    db = sqlite3.connect(mbtiles)
    doc = json.loads(db.execute("SELECT value FROM metadata WHERE name='json'").fetchone()[0])
    assert doc["vector_layers"] == [
        {"id": "pois", "minzoom": 13, "maxzoom": 14, "fields": {"kind": "String", "min_zoom": "Number"}},
        {"id": "restrictions", "minzoom": 14, "maxzoom": 14,
         "fields": {"kind": "String", "from_bearing": "Number", "to_bearing": "Number"}},
        {"id": "roads", "minzoom": 0, "maxzoom": 14,
         "fields": {"kind": "String", "name:en": "String", "oneway": "String"}},
    ]
    tiles = {(z, x): mvt.decode(blob) for z, x, blob in db.execute("SELECT zoom_level,tile_column,tile_data FROM tiles")}
    db.close()
    assert set(tiles[14, 8192]) == {"pois", "roads"}
    assert set(tiles[14, 8193]) == {"roads", "restrictions"}
    ban = tiles[14, 8193]["restrictions"].features[0]
    assert (list(ban.points()), ban.get("kind"), ban.get("to_bearing")) == ([(300, 400)], "no", 0)
    assert set(tiles[13, 4096]) == {"pois"}
    assert set(tiles[0, 0]) == {"roads"}


@pytest.mark.skipif(not shutil.which("pmtiles"), reason="requires pmtiles CLI")
def test_tiny_clip_without_low_zoom_geometry(mbtiles, tmp_path):
    db = sqlite3.connect(mbtiles)
    db.execute("DELETE FROM tiles_shallow WHERE zoom_level=0")
    maptiles.rewrite(db, maptiles.load_profile(), rider_overlay.Overlay(), (-1, -1, 1, 1))
    db.commit()
    db.close()
    path = tmp_path / "tiny.pmtiles"
    subprocess.run(["pmtiles", "convert", mbtiles, path], check=True)
    assert maptiles.verify_map(path)["oneway_z14"] > 0
    assert maptiles._read_tile(path, (0, 0, 0)) == {}


@pytest.mark.skipif(not shutil.which("pmtiles"), reason="requires pmtiles CLI")
@pytest.mark.parametrize(("change", "message"), [
    ("oneway", "one-way"), ("kind", "road without kind"), ("translation", "attributes"),
    ("overlay", "missing overlay"), ("transit", "unexpected or empty"),
])
def test_verify_real_archive(mbtiles, tmp_path, monkeypatch, change, message):
    path = tmp_path / "map.pmtiles"
    subprocess.run(["pmtiles", "convert", mbtiles, path], check=True)
    evidence = maptiles.verify_map(path)
    assert evidence["overlay_z13_z14"] == ["fuel"]
    assert evidence["oneway_z14"] > 0
    original = maptiles._read_tile

    def corrupt(archive, tile):
        layers = original(archive, tile)
        if change == "overlay" and tile[0] == 13:
            layers.pop("pois")
        elif change == "transit":
            layers["transit"] = mvt.Layer("transit")
        elif "roads" in layers and change != "overlay":
            attrs = layers["roads"].features[0].attrs
            if change == "translation":
                attrs["name:fr"] = mvt.encode_value("Rue")
            else:
                attrs.pop(change)
        return layers

    monkeypatch.setattr(maptiles, "_read_tile", corrupt)
    with pytest.raises(VerificationError, match=message):
        maptiles.verify_map(path)
    bad = bytearray(path.read_bytes())
    bad[102:106] = bytes(4)
    path.write_bytes(bad)
    with pytest.raises(VerificationError, match="cover"):
        maptiles.verify_map(path)


def test_invalid_header(tmp_path):
    path = tmp_path / "broken.pmtiles"
    path.write_bytes(b"PMTiles\x02")
    with pytest.raises(VerificationError, match="v3"):
        maptiles.verify_map(path)

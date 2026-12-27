"""Build two local publications and verify the files installed by the JVM client."""

import json
import shutil
import sqlite3
import sys
from contextlib import closing
from pathlib import Path

from ridehud_region_builder import cli, manifest, maptiles, mvt, places, publish, rider_overlay, routing
from ridehud_region_builder.common import run, sha256_file

ROOT = Path("/data")
SOURCE = Path("/opt/region-builder/tests/fixtures/tiny.osm")
REGION = {
    "region_id": "in-fixture", "country_code": "IN", "display_name": "Fixture town",
    "verify": {
        "route": {"from": [80.1975, 13.003], "to": [80.213, 13.003], "expect_drive_on_right": False},
        "search": ["Gandhi Road", "Indian Oil"],
    },
}
BBOX = (80.18, 12.99, 80.29, 13.09)
DATES = ("2026-12-01T00:00:00Z", "2027-02-01T00:00:00Z")


def build_map(pbf, pack, label):
    # Planetiler needs global downloads. Supply a single z14 road and let the builder add fixture POIs.
    profile = maptiles.load_profile()
    overlay = rider_overlay.collect(pbf, profile["overlay"], BBOX, None)
    tile, x, y = next(rider_overlay.tile_points(80.206, 13.006, 14))
    attrs = {"kind": "minor_road", "oneway": "yes", "name": label}
    geometry = b"".join(map(mvt.varint, [9, mvt.zigzag(x), mvt.zigzag(y), 10, mvt.zigzag(-512), 0]))
    road = mvt.Feature(2, geometry, {k: mvt.encode_value(v) for k, v in attrs.items()})
    data = mvt.encode({"roads": mvt.Layer("roads", [road])})
    mb = pack.parent / "map.mbtiles"
    with closing(sqlite3.connect(mb)) as db, db:
        db.executescript("""
            CREATE TABLE tiles_shallow(zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data_id INTEGER);
            CREATE TABLE tiles_data(tile_data_id INTEGER PRIMARY KEY, tile_data BLOB);
            CREATE VIEW tiles AS SELECT zoom_level, tile_column, tile_row, tile_data
                FROM tiles_shallow JOIN tiles_data USING(tile_data_id);
            CREATE TABLE metadata(name TEXT UNIQUE, value TEXT);
            INSERT INTO metadata VALUES ('format', 'pbf'), ('minzoom', '0'), ('maxzoom', '14');
        """)
        db.execute("INSERT INTO tiles_data VALUES (1,?)", (data,))
        db.execute("INSERT INTO tiles_shallow VALUES (?,?,?,1)", maptiles._tms(tile))
        content = maptiles.rewrite(db, profile, overlay, BBOX)
    run(["pmtiles", "convert", mb, pack / "map.pmtiles"])
    return content


def build():
    config = json.loads(Path("/staging.json").read_text())["vars"]
    target = dict(bucket=config["R2_BUCKET_NAME"], prefix=config["R2_PREFIX"], dry_run=True)
    pbf = ROOT / "tiny.osm.pbf"
    run(["osmium", "cat", "-o", pbf, SOURCE])
    graph = ROOT / "valhalla_tiles.tar.zst"
    routing_info = routing.build_routing(pbf, graph, ROOT / "routing", threads=2, country_code="IN")
    for index, date in enumerate(DATES):
        build_id = date.replace("-", "").replace(":", "")
        snapshot = ROOT / str(index)
        pack = snapshot / "pack"
        pack.mkdir(parents=True)
        shutil.copyfile(graph, pack / graph.name)
        contents = {
            "map": build_map(pbf, pack, f"Market Street {index}"),
            "routing": routing_info,
            "search": places.build_places(pbf, pack / "places.sqlite.zst", snapshot / "search",
                                          region_id=REGION["region_id"], osm_timestamp=DATES[0], build_id=build_id),
        }
        cli.verify_artifacts(pack, REGION, snapshot / "verify")
        doc = manifest.build_manifest(
            region=REGION, build_id=build_id, build_date=date, osm_timestamp=DATES[0], bbox=list(BBOX),
            files=cli.file_entries(pack, contents, snapshot / "unpacked"),
            builder=cli.builder_versions(), source={"sha256": sha256_file(pbf)},
        )
        manifest.write_json(pack / "manifest.json", doc)
        catalog = snapshot / "catalog.json"
        manifest.write_json(catalog, manifest.build_catalog([doc], generated_at=date))
        keys = publish.publish_pack(pack, region_id=REGION["region_id"], build_id=build_id, **target)
        keys += publish.publish_catalog(catalog, **target)
        manifest.write_json(snapshot / "keys.json", keys)
        cli.summarize(doc, {})


def verify_install():
    import valhalla

    installed = ROOT / "regions" / REGION["region_id"]
    doc = json.loads((ROOT / "1/pack/manifest.json").read_text())
    for entry in doc["files"]:
        path = installed / entry["filename"].removesuffix(".zst")
        if path.stat().st_size != entry["uncompressed_bytes"] or sha256_file(path) != entry.get("uncompressed_sha256", entry["sha256"]):
            raise ValueError(f"installed bytes differ for {path.name}")
    maptiles.verify_map(installed / "map.pmtiles")
    with closing(sqlite3.connect(f"file:{installed}/places.sqlite?mode=ro", uri=True)) as db:
        for query in REGION["verify"]["search"]:
            if not places.search(db, query):
                raise ValueError(f"no results for {query}")
    actor = valhalla.Actor(routing.runtime_config(installed / "valhalla_tiles.tar"))
    route = REGION["verify"]["route"]
    for costing in routing.COSTINGS:
        trip = routing._route(actor, costing, route["from"], route["to"])["trip"]
        if trip["summary"]["length"] <= 0 or len(trip["legs"][0]["maneuvers"]) < 2:
            raise ValueError(f"empty installed {costing} route")
        print(costing, trip["summary"]["length"], "km")
    print("Installed hashes, PMTiles, search and routing passed")


if __name__ == "__main__":
    {"build": build, "verify": verify_install}[sys.argv[1]]()

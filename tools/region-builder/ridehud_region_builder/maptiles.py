import argparse
import gzip
import json
import math
import os
import sqlite3
import struct
import subprocess
import time
import zlib
from collections import Counter, defaultdict
from contextlib import closing
from pathlib import Path

from . import mvt, rider_overlay
from .common import BBox, PipelineError, VerificationError, log, require_tools, run
from .rider_overlay import Overlay, Tile


GLOBAL_SOURCES = ("water-polygons-split-3857.zip", "land-polygons-split-3857.zip", "natural_earth_vector.gpkg.zip",
                  "qrank.csv.gz", "pgf-encoding.zip")


def load_profile() -> dict:
    profile = json.loads((Path(__file__).resolve().parents[1] / "config/tile-profile.json").read_text())
    kinds = profile["layers"]["pois"]["kinds"]
    for mapping in profile["overlay"].values():
        kinds.extend(mapping.values())
    return profile


def _planetiler_layers(profile: dict) -> str:
    return ",".join(name for name, rule in profile["layers"].items() if not rule.get("added_by_ridehud"))


def filter_layers(layers: dict[str, mvt.Layer], profile: dict) -> dict[str, mvt.Layer]:
    kept = {}
    for name, layer in layers.items():
        if name not in profile["layers"]:
            continue
        rule = profile["layers"][name]
        if "kinds" in rule:
            layer.features = [f for f in layer.features if f.get("kind") in rule["kinds"]]
        if not layer.features:
            continue
        for feature in layer.features:
            feature.attrs = {k: v for k, v in feature.attrs.items() if k in rule["attributes"]}
        kept[name] = layer
    return kept


class _Stats:
    def __init__(self):
        self.before = Counter()
        self.after = Counter()
        self.layers = {}
        self.samples = {}
        self.oneway = None
        self.blobs = 0
        self.base_pois = Counter()

    def record(self, layers: dict[str, mvt.Layer], tiles: list[Tile]) -> bytes:
        zooms = [z for z, _, _ in tiles]
        count = zooms.count(14)
        data = bytearray()
        for name, layer in layers.items():
            encoded = layer.encode()
            data.extend(encoded)
            entry = self.layers.setdefault(name, {"id": name, "fields": {}, "minzoom": 14, "maxzoom": 0})
            entry["minzoom"] = min(entry["minzoom"], min(zooms))
            entry["maxzoom"] = max(entry["maxzoom"], max(zooms))
            if count:
                sample = tiles[zooms.index(14)]
                self.samples.setdefault(name, sample)
                self.after[name] += len(encoded) * count
                if name == "roads" and not self.oneway and any(_oneway(f) for f in layer.features):
                    self.oneway = sample
            fields = entry["fields"]
            for feature in layer.features:
                for key, value in feature.attrs.items():
                    if key not in fields:
                        fields[key] = {10: "String", 56: "Boolean"}.get(value[0], "Number")
        return gzip.compress(data, compresslevel=6, mtime=0)

    def metadata(self, bbox: BBox, overlay: Overlay, markers: dict) -> dict:
        return {
            "vector_layers": [self.layers[name] for name in sorted(self.layers)],
            # Verification runs without the PBF, including on machines that never built the archive.
            "ridehud": {
                "bbox": bbox,
                "z14": self.samples,
                "oneway": self.oneway,
                "expect_oneway": overlay.has_oneway,
                "overlay": overlay.counts,
                "markers": markers,
            },
        }


def _oneway(feature: mvt.Feature) -> bool:
    return feature.get("oneway") in ("yes", "true", "1", "-1", "reverse", True, -1)


def _tms(tile: Tile) -> Tile:
    z, x, y = tile
    return z, x, (1 << z) - 1 - y


def _mbtiles_bounds(bbox: BBox) -> str:
    # pmtiles convert truncates floating point products to E7. A roundoff at the outer edge can shrink the pack.
    bounds = []
    for value, direction in zip(bbox, (-1, -1, 1, 1)):
        if direction * (int(value * 1e7) / 1e7 - value) < 0:
            edge = direction * math.ceil(direction * value * 1e7) / 1e7
            value = math.nextafter(edge, direction * math.inf)
        bounds.append(str(value))
    return ",".join(bounds)


def _blobs(db: sqlite3.Connection):
    # Keyset batches let us replace data in place without re-reading new tile variants.
    last = db.execute("SELECT min(tile_data_id) FROM tiles_data").fetchone()[0]
    if last is None:
        raise PipelineError("Planetiler wrote no tiles")
    limit = db.execute("SELECT max(tile_data_id) FROM tiles_data").fetchone()[0]
    while rows := db.execute(
        "SELECT tile_data_id, tile_data FROM tiles_data WHERE tile_data_id BETWEEN ? AND ? "
        "ORDER BY tile_data_id LIMIT 128", (last, limit)
    ).fetchall():
        for key, data in rows:
            coords = db.execute(
                "SELECT zoom_level, tile_column, tile_row FROM tiles_shallow WHERE tile_data_id=?", (key,)
            )
            yield key, data, [_tms(tile) for tile in coords]
        last = rows[-1][0] + 1


def rewrite(db: sqlite3.Connection, profile: dict, overlay: Overlay, bbox: BBox) -> dict:
    stats = _Stats()
    pending = overlay.tiles.keys() | overlay.restrictions.keys()
    markers = defaultdict(dict)
    db.execute("CREATE INDEX IF NOT EXISTS by_blob ON tiles_shallow(tile_data_id)")

    def with_overlay(base, tile):
        layers = base.copy()
        pending.remove(tile)
        if points := overlay.tiles.get(tile):
            # One deduplicated background may be shared by several unrelated locations.
            pois = base.get("pois", mvt.Layer("pois"))
            layers["pois"] = mvt.Layer("pois", pois.features.copy(), pois.extent, pois.version)
            rider_overlay.append_markers(layers["pois"], tile, points)
            for point in points:
                markers[str(tile[0])].setdefault(point.kind, tile)
        if bans := overlay.restrictions.get(tile):
            layers["restrictions"] = mvt.Layer("restrictions")
            for x, y, attrs in bans:
                layers["restrictions"].add_point(x, y, attrs)
        return stats.record(layers, [tile])

    for key, data, coords in _blobs(db):
        stats.blobs += 1
        sizes = {}
        layers = filter_layers(mvt.decode(data, sizes), profile)
        count = sum(z == 14 for z, _, _ in coords)
        if count:
            for name, size in sizes.items():
                stats.before[name] += size * count
            if "pois" in layers:
                for feature in layers["pois"].features:
                    stats.base_pois[feature.get("kind")] += count
        plain = [tile for tile in coords if tile not in pending]
        extra = [tile for tile in coords if tile in pending]
        if plain:
            db.execute("UPDATE tiles_data SET tile_data=? WHERE tile_data_id=?", (stats.record(layers, plain), key))
        elif extra:
            db.execute("UPDATE tiles_data SET tile_data=? WHERE tile_data_id=?", (with_overlay(layers, extra.pop()), key))
        for tile in extra:
            row = db.execute("INSERT INTO tiles_data(tile_data) VALUES (?)", (with_overlay(layers, tile),))
            db.execute("UPDATE tiles_shallow SET tile_data_id=? WHERE zoom_level=? AND tile_column=? AND tile_row=?",
                       (row.lastrowid, *_tms(tile)))
    for tile in list(pending):
        row = db.execute("INSERT INTO tiles_data(tile_data) VALUES (?)", (with_overlay({}, tile),))
        db.execute("INSERT INTO tiles_shallow(zoom_level, tile_column, tile_row, tile_data_id) VALUES (?,?,?,?)",
                   (*_tms(tile), row.lastrowid))

    # A tiny clip can simplify away at z0. The converter derives minzoom from tile addresses.
    if not db.execute("SELECT 1 FROM tiles_shallow WHERE zoom_level=0").fetchone():
        row = db.execute("INSERT INTO tiles_data(tile_data) VALUES (?)", (mvt.encode({}),))
        db.execute("INSERT INTO tiles_shallow(zoom_level, tile_column, tile_row, tile_data_id) VALUES (0,0,0,?)",
                   (row.lastrowid,))

    metadata = stats.metadata(bbox, overlay, markers)
    db.executemany("INSERT OR REPLACE INTO metadata(name, value) VALUES (?,?)", [
        ("json", json.dumps(metadata, separators=(",", ":"))),
        ("bounds", _mbtiles_bounds(bbox)),
    ])
    log(f"filtered {stats.blobs} blobs, z14 layer bytes before={dict(stats.before)} after={dict(stats.after)}")
    log(f"z14 allowed POIs before overlay (including buffers)={dict(stats.base_pois)}")
    return {"minzoom": 0, "maxzoom": profile["maxzoom"], "layers": sorted(stats.layers),
            "overlay": dict(overlay.counts)}


def _protomaps_jar() -> Path:
    jar = Path(os.environ.get("RIDEHUD_PROTOMAPS_JAR", "/opt/protomaps/protomaps-basemap.jar")).resolve()
    if not jar.is_file():
        raise PipelineError(f"missing Protomaps jar {jar}")
    return jar


def fetch_sources(cache_dir: Path, *, java_heap: str = "4g") -> Path:
    require_tools(["java"])
    jar = _protomaps_jar()
    cwd = cache_dir.resolve() / "planetiler"
    cwd.mkdir(parents=True, exist_ok=True)
    # The layer list must match build_map, or Planetiler also downloads the unused landcover source.
    run(["java", f"-Xmx{java_heap}", "-jar", jar, "--only_download", "--download_osm_tile_weights=false",
         f"--layer={_planetiler_layers(load_profile())}"], cwd=cwd)
    sources = cwd / "data" / "sources"
    missing = [name for name in GLOBAL_SOURCES if not (sources / name).is_file()]
    if missing:
        raise PipelineError(f"Planetiler did not download {', '.join(missing)} into {sources}")
    return sources


def build_map(pbf: Path, out_path: Path, work_dir: Path, cache_dir: Path, *, bbox: BBox,
              clip_geojson: Path | None, threads: int, java_heap: str = "4g") -> dict:
    require_tools(["java", "pmtiles"])
    jar = _protomaps_jar()
    if not pbf.is_file():
        raise PipelineError(f"missing PBF {pbf}")
    if clip_geojson and not clip_geojson.is_file():
        raise PipelineError(f"missing clip polygon {clip_geojson}")
    profile = load_profile()
    cwd = cache_dir.resolve() / "planetiler"
    work = work_dir.resolve()
    temp = work / "tmp"
    temp.mkdir(parents=True, exist_ok=True)
    cwd.mkdir(parents=True, exist_ok=True)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    mbtiles = work / "planetiler.mbtiles"
    command = [
        "java", f"-Xmx{java_heap}", f"-Djava.io.tmpdir={temp}", "-jar", jar,
        f"--osm_path={pbf.resolve()}", f"--output={mbtiles}", "--force",
        f"--layer={_planetiler_layers(profile)}", f"--maxzoom={profile['maxzoom']}",
        "--download", "--download_osm_tile_weights=false", f"--bounds={','.join(map(str, bbox))}",
        f"--threads={threads}", f"--tmpdir={temp}",
    ]
    if clip_geojson:
        command.extend([f"--clip={clip_geojson.resolve()}", "--clip_buffer=0"])
    started = time.monotonic()
    run(command, cwd=cwd)
    log(f"Planetiler {time.monotonic() - started:.2f}s, {mbtiles.stat().st_size} bytes")
    started = time.monotonic()
    overlay = rider_overlay.collect(pbf, profile["overlay"], bbox, clip_geojson)
    log(f"overlay {time.monotonic() - started:.2f}s, {dict(overlay.counts)}, {sum(map(len, overlay.restrictions.values()))} turn restrictions")
    started = time.monotonic()
    with closing(sqlite3.connect(mbtiles)) as db, db:
        content = rewrite(db, profile, overlay, bbox)
    log(f"rewrite {time.monotonic() - started:.2f}s")
    started = time.monotonic()
    run(["pmtiles", "convert", "--force", f"--tmpdir={work}", mbtiles, out_path])
    log(f"convert {time.monotonic() - started:.2f}s, {out_path.stat().st_size} bytes")
    return content


def _read_tile(path: Path, tile: Tile) -> dict[str, mvt.Layer]:
    raw = subprocess.check_output(["pmtiles", "tile", str(path), *map(str, tile)])
    if not raw.startswith(b"\x1f\x8b"):
        raise VerificationError(f"missing or uncompressed tile {tile}")
    return mvt.decode(raw)


def _verify(path: Path) -> dict:
    with path.open("rb") as fh:
        header = fh.read(127)
    if len(header) != 127 or header[:8] != b"PMTiles\x03":
        raise VerificationError("expected a PMTiles v3 header")
    if tuple(header[98:102]) != (2, 1, 0, 14):
        raise VerificationError("expected gzip MVT at zoom 0-14")
    bounds = [v / 1e7 for v in struct.unpack_from("<iiii", header, 102)]
    metadata = json.loads(run(["pmtiles", "show", "--metadata", path], capture=True).stdout)
    info = metadata.get("ridehud") or metadata["radr"]
    west, south, east, north = info["bbox"]
    if not (bounds[0] <= west < east <= bounds[2] and bounds[1] <= south < north <= bounds[3]):
        raise VerificationError(f"archive {bounds} does not cover {info['bbox']}")

    rules = load_profile()["layers"]
    expected = set()
    for layer in metadata["vector_layers"]:
        name = layer["id"]
        if name not in rules or set(layer["fields"]) - set(rules[name]["attributes"]):
            raise VerificationError(f"unexpected layer or fields in {name} metadata")
        if layer["maxzoom"] == 14:
            expected.add(name)
    if "roads" not in expected or expected != set(info["z14"]):
        raise VerificationError("missing z14 road or layer samples")

    samples = {tuple(coord) for coord in info["z14"].values()}
    if info["oneway"]:
        samples.add(tuple(info["oneway"]))
    for z in rider_overlay.ZOOMS:
        markers = info["markers"].get(str(z), {})
        if set(markers) != set(info["overlay"]):
            raise VerificationError(f"incomplete z{z} overlay samples")
        samples.update(tuple(coord) for coord in markers.values())

    found = set()
    kinds = defaultdict(set)
    roads = oneways = 0
    for tile in sorted(samples):
        z, _, _ = tile
        layers = _read_tile(path, tile)
        for name, layer in layers.items():
            if name not in rules or not layer.features:
                raise VerificationError(f"unexpected or empty layer {name} in {tile}")
            if z == 14:
                found.add(name)
            rule = rules[name]
            for feature in layer.features:
                if feature.attrs.keys() - rule["attributes"]:
                    raise VerificationError(f"unexpected {name} attributes in {tile}")
                if "kinds" in rule and feature.get("kind") not in rule["kinds"]:
                    raise VerificationError(f"unexpected {name} kind in {tile}")
                if name == "roads" and z == 14:
                    if not feature.get("kind"):
                        raise VerificationError(f"road without kind in {tile}")
                    roads += 1
                    oneways += _oneway(feature)
                if name == "pois" and feature.type == 1 and feature.get("kind") in info["overlay"]:
                    kinds[z].add(feature.get("kind"))
    if found != expected or not roads:
        raise VerificationError(f"z14 layer mismatch: found {sorted(found)}, expected {sorted(expected)}")
    if (info["expect_oneway"] or info["oneway"]) and not oneways:
        raise VerificationError("no one-way roads at z14")
    for z in rider_overlay.ZOOMS:
        if missing := set(info["overlay"]) - kinds[z]:
            raise VerificationError(f"missing overlay at z{z}: {sorted(missing)}")
    return {"bounds": bounds, "layers_z14": sorted(found), "tiles_sampled": len(samples),
            "roads_z14": roads, "oneway_z14": oneways, "overlay_z13_z14": sorted(kinds[14])}


def verify_map(path: Path) -> dict:
    try:
        return _verify(path)
    except VerificationError:
        raise
    except (OSError, EOFError, ValueError, TypeError, KeyError, IndexError, AttributeError,
            zlib.error, subprocess.CalledProcessError, PipelineError) as exc:
        raise VerificationError(f"invalid map {path}: {exc}") from exc


if __name__ == "__main__":
    from .source import read_bbox

    parser = argparse.ArgumentParser(description="Build and check one regional map.")
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--pbf", type=Path)
    parser.add_argument("--bbox", type=float, nargs=4)
    parser.add_argument("--clip", type=Path)
    parser.add_argument("--work", type=Path, default=Path("/data/work/map"))
    parser.add_argument("--cache", type=Path, default=Path("/data/cache"))
    parser.add_argument("--threads", type=int, default=4)
    parser.add_argument("--java-heap", default="3g")
    args = parser.parse_args()
    if args.pbf:
        result = build_map(args.pbf, args.out, args.work, args.cache,
                           bbox=tuple(args.bbox) if args.bbox else read_bbox(args.pbf),
                           clip_geojson=args.clip, threads=args.threads, java_heap=args.java_heap)
        print(json.dumps(result))
    start = time.monotonic()
    print(json.dumps(verify_map(args.out)))
    log(f"verify {time.monotonic() - start:.2f}s")

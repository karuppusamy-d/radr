import json
import math
from collections import Counter, defaultdict
from collections.abc import Iterator
from dataclasses import dataclass, field
from pathlib import Path

import osmium
from shapely.geometry import LineString, Point, Polygon, shape
from shapely.ops import unary_union
from shapely.prepared import prep

from .common import BBox
from .mvt import EXTENT, Layer
from .turn_restrictions import Collector

Tile = tuple[int, int, int]
ZOOMS = (13, 14)
ROUTING_ZOOM = 14
BUFFER = 8 * EXTENT // 256
EARTH_CIRCUMFERENCE = 40075016.686


@dataclass(slots=True)
class Marker:
    x: int
    y: int
    kind: str
    names: dict[str, str]


@dataclass
class Overlay:
    tiles: dict[Tile, list[Marker]] = field(default_factory=lambda: defaultdict(list))
    counts: Counter = field(default_factory=Counter)
    has_oneway: bool = False
    # Points of the restrictions layer, at the zoom the app routes on.
    restrictions: dict[Tile, list[tuple[int, int, dict]]] = field(default_factory=lambda: defaultdict(list))


def tile_points(lon: float, lat: float, z: int) -> Iterator[tuple[Tile, int, int]]:
    n = 1 << z
    u = (lon + 180) / 360
    v = (1 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2
    gx, gy = round(u * n * EXTENT), round(v * n * EXTENT)
    for tx in range((gx - BUFFER) // EXTENT, (gx + BUFFER) // EXTENT + 1):
        for ty in range((gy - BUFFER) // EXTENT, (gy + BUFFER) // EXTENT + 1):
            if 0 <= ty < n:
                yield (z, tx % n, ty), gx - tx * EXTENT, gy - ty * EXTENT


def append_markers(layer: Layer, tile: Tile, markers: list[Marker]) -> None:
    z, _, ty = tile
    if layer.extent != EXTENT:
        raise ValueError(f"unexpected pois extent {layer.extent}")
    # Mercator stretches a metre by a factor of sec(latitude).
    scale = math.cosh(math.pi * (1 - 2 * (ty + 0.5) / (1 << z)))
    radius = 2 * EXTENT * (1 << z) * scale / EARTH_CIRCUMFERENCE
    seen = defaultdict(list)
    for feature in layer.features:
        seen[feature.get("kind")].extend(feature.points())
    for marker in markers:
        x, y = marker.x, marker.y
        points = seen[marker.kind]
        if any((x - a) ** 2 + (y - b) ** 2 <= radius ** 2 for a, b in points):
            continue
        layer.add_point(x, y, {"kind": marker.kind, "min_zoom": ZOOMS[0], **marker.names})
        points.append((x, y))


def collect(pbf: Path, mapping: dict, bbox: BBox, clip_geojson: Path | None) -> Overlay:
    clip = None
    if clip_geojson:
        doc = json.loads(clip_geojson.read_text())
        if doc["type"] == "FeatureCollection":
            clip = prep(unary_union([shape(f["geometry"]) for f in doc["features"]]))
        else:
            clip = prep(shape(doc.get("geometry", doc)))

    result = Overlay()
    turns = Collector(pbf)

    def inside(lon, lat):
        return (bbox[0] <= lon <= bbox[2] and bbox[1] <= lat <= bbox[3]
                and (clip is None or clip.covers(Point(lon, lat))))

    def kinds(tags):
        return [values[t.v] for t in tags if (values := mapping.get(t.k)) and t.v in values]

    def add(tags, matches, lon, lat):
        if not inside(lon, lat):
            return
        names = {k: tags[k] for k in ("name", "name:en") if k in tags}
        for kind in matches:
            result.counts[kind] += 1
            for z in ZOOMS:
                for tile, x, y in tile_points(lon, lat, z):
                    result.tiles[tile].append(Marker(x, y, kind, names))

    class Handler(osmium.SimpleHandler):
        def node(self, node):
            if node.tags and node.location.valid() and (matches := kinds(node.tags)):
                add(node.tags, matches, node.location.lon, node.location.lat)

        def way(self, way):
            turns.way(way)
            if not way.tags:
                return
            if (not result.has_oneway and "highway" in way.tags
                    and way.tags.get("oneway") in {"yes", "1", "true", "-1", "reverse"}):
                result.has_oneway = any(n.location.valid() and inside(n.lon, n.lat) for n in way.nodes)
            if not (matches := kinds(way.tags)):
                return
            coords = [(n.lon, n.lat) for n in way.nodes if n.location.valid()]
            if len(coords) < 2 or len(coords) != len(way.nodes):
                return
            # The area callback would force a second PBF scan. Closed ways already carry the ring.
            area = len(coords) >= 4 and coords[0] == coords[-1] and way.tags.get("area") != "no"
            # Protomaps marks areas at the same interior point, so append_markers can see that both are one hospital.
            center = Polygon(coords).representative_point() if area else LineString(coords).centroid
            add(way.tags, matches, center.x, center.y)

    Handler().apply_file(str(pbf), locations=True)
    for item in turns.restrictions(inside):
        for tile, x, y in tile_points(item.lon, item.lat, ROUTING_ZOOM):
            result.restrictions[tile].append((x, y, item.attrs))
    return result

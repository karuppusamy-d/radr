"""Search stage: places.sqlite (FTS5 names, R-Tree points) built from OSM with pyosmium, zstd-compressed."""

from __future__ import annotations

import argparse
import json
import math
import re
import sqlite3
import sys
import time
import unicodedata
from array import array
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Iterable, Iterator

from ridehud_region_builder import PIPELINE_VERSION
from ridehud_region_builder.common import (
    PipelineError,
    VerificationError,
    human_bytes,
    log,
    require_tools,
    run,
    zstd_compress,
    zstd_decompress,
)

PACKAGE_ROOT = Path(__file__).resolve().parent.parent
SCHEMA_PATH = PACKAGE_ROOT / "schemas" / "places.sql"
CATEGORIES_PATH = PACKAGE_ROOT / "config" / "place-categories.json"
ANY_VALUE = "*"
KIND_VALUE = re.compile(r"[a-z][a-z0-9_]*")
DB_FILENAME = "places.sqlite"
KM_PER_DEG = 111.32
# These tags describe the ground or the structure, so such a row gives way to a place of the same name on it.
GROUND_KEYS = ("building", "landuse")
GROUND_RADIUS_KM = 0.3
# These are named after the place beside them, so they must not replace it.
NAMED_AFTER_NEIGHBOUR = {"atm", "bus_stop", "gate", "junction", "parking", "taxi", "toll"}
MAX_ALT_NAMES = 12
# name:xx plus language-tagged alt keys such as alt_name:ta, which is how OSM spells Ooty in Tamil.
LOCAL_NAME_KEY = re.compile(r"^(name|alt_name|old_name|short_name|official_name|loc_name|int_name|reg_name|nat_name)"
                            r":([a-z]{2,3}(?:-[A-Za-z]{2,8})?)$")
REQUIRED_META = ("schema_version", "region_id", "build_id", "osm_timestamp", "generator", "tokenizer", "row_count")

SCHEMA_SQL = SCHEMA_PATH.read_text(encoding="ascii")
SCHEMA_VERSION = int(re.search(r"PRAGMA\s+user_version\s*=\s*(\d+)", SCHEMA_SQL).group(1))
TOKENIZER = re.search(r'tokenize\s*=\s*"([^"]+)"', SCHEMA_SQL).group(1)
APPLICATION_ID = int(re.search(r"PRAGMA\s+application_id\s*=\s*(\d+)", SCHEMA_SQL).group(1))

# Recipe 1: name_match (typed text equal to one whole name 1.0, its start 0.5) offsets bm25's whole-row length penalty, which buried multi-script towns such as Ooty under roads named after them.
# Street rows sharing name and kind are pieces of one road, so a page keeps the best; deduplicating only the top 200 gives the same page at a third of the cost.
SEARCH_SQL = """
WITH hits AS MATERIALIZED (
    SELECT rowid AS id, bm25(places_fts, 10.0, 10.0, 4.0) AS bm
    FROM places_fts WHERE places_fts MATCH :q
),
best AS (SELECT min(bm) AS bm FROM hits),
typed AS (SELECT lower(:name) AS key),
matched AS (
    SELECT p.id, p.name, p.name_en, p.category, p.kind, p.context, p.lat, p.lon, p.importance,
           hits.bm / best.bm AS bm_quality,
           CASE WHEN lower(p.name) = typed.key OR lower(p.name_en) = typed.key
                     OR instr(';' || lower(p.alt_names) || ';', ';' || typed.key || ';') > 0 THEN 1.0
                WHEN substr(lower(p.name), 1, length(typed.key)) = typed.key
                     OR substr(lower(p.name_en), 1, length(typed.key)) = typed.key
                     OR instr(';' || lower(p.alt_names), ';' || typed.key) > 0 THEN 0.5
                ELSE 0.0 END AS name_match,
           CASE WHEN :lat IS NULL THEN NULL ELSE
               111.32 * (max(abs(p.lat - :lat), abs(p.lon - :lon) * :coslat)
                         + 0.41 * min(abs(p.lat - :lat), abs(p.lon - :lon) * :coslat)) END AS dist_km
    FROM hits, best, typed JOIN places p ON p.id = hits.id
),
ranked AS (
    SELECT *, max(bm_quality, name_match) AS text_quality,
           0.30 * max(bm_quality, name_match) + 0.30 * name_match + 0.25 * importance
           + 0.15 * coalesce(10.0 / (dist_km + 10.0), 0.0) AS score
    FROM matched
),
pool AS (SELECT * FROM ranked ORDER BY score DESC, id LIMIT max(200, 4 * :limit)),
deduped AS (
    SELECT *, row_number() OVER (
               PARTITION BY CASE WHEN category = 'street' THEN lower(name) || '|' || kind ELSE id END
               ORDER BY score DESC, id) AS copy
    FROM pool
)
SELECT id, name, name_en, category, kind, context, lat, lon, importance, text_quality, name_match, dist_km, score
FROM deduped WHERE copy = 1
ORDER BY score DESC, id
LIMIT :limit
"""

# Recipe 2: exact name (primary or any alternative), through a phrase query so no extra index is needed.
EXACT_SQL = """
SELECT p.id, p.name, p.name_en, p.category, p.kind, p.context, p.lat, p.lon, p.importance
FROM places_fts JOIN places p ON p.id = places_fts.rowid
WHERE places_fts MATCH :phrase
  AND (p.name = :name COLLATE NOCASE OR p.name_en = :name COLLATE NOCASE
       OR instr(';' || lower(p.alt_names) || ';', ';' || lower(:name) || ';') > 0)
ORDER BY p.importance DESC, p.id
LIMIT :limit
"""

# Recipes 3 and 4: nearest within a radius, through the R-Tree or through the plain (lat, lon) index.
_NEARBY_SELECT = """
SELECT * FROM (
    SELECT p.id, p.name, p.name_en, p.category, p.kind, p.context, p.lat, p.lon, p.importance,
           111.32 * (max(abs(p.lat - :lat), abs(p.lon - :lon) * :coslat)
                     + 0.41 * min(abs(p.lat - :lat), abs(p.lon - :lon) * :coslat)) AS dist_km
    FROM {source}
    WHERE {box} AND (:category IS NULL OR p.category = :category)
) WHERE dist_km <= :radius_km
ORDER BY dist_km, id
LIMIT :limit
"""
NEARBY_RTREE_SQL = _NEARBY_SELECT.format(
    source="places_rtree r JOIN places p ON p.id = r.id",
    box="r.min_lat <= :lat + :dlat AND r.max_lat >= :lat - :dlat AND r.min_lon <= :lon + :dlon AND r.max_lon >= :lon - :dlon",
)
NEARBY_INDEX_SQL = _NEARBY_SELECT.format(
    source="places p",
    box="p.lat BETWEEN :lat - :dlat AND :lat + :dlat AND p.lon BETWEEN :lon - :dlon AND :lon + :dlon",
)


@dataclass(frozen=True)
class PoiRule:
    key: str
    value: str
    category: str
    kind: str
    importance: float
    unnamed: bool
    # Lower wins when several rules match one object.
    order: tuple[int, int]
    ignored: frozenset[str] = frozenset()
    kind_from_value: bool = False
    merge_km: float | None = None

    def kind_for(self, value: str) -> str:
        # The app shows the kind as the result's type, so keep "bakery" but not "yes" or "a;b".
        named = self.kind_from_value and value != "yes" and KIND_VALUE.fullmatch(value)
        return value if named else self.kind


@dataclass
class Config:
    raw: dict[str, Any]
    settlements: dict[str, dict[str, Any]]
    street_classes: dict[str, float]
    ref_only_classes: set[str]
    rules: dict[tuple[str, str], PoiRule]
    rule_keys: tuple[str, ...]
    alt_name_keys: tuple[str, ...]

    @classmethod
    def load(cls, path: Path = CATEGORIES_PATH) -> "Config":
        raw = json.loads(path.read_text(encoding="utf-8"))
        ignored = frozenset(raw["ignored_values"])
        rules: dict[tuple[str, str], PoiRule] = {}
        key_order: dict[str, int] = {}
        for category, spec in raw["pois"].items():
            for rule in spec["rules"]:
                key, value = rule["tag"].split("=", 1)
                any_value = value == ANY_VALUE
                # Main rules rank by tag key and before "key=*"; fallback rules rank as listed, after every main rule.
                if rule.get("fallback", spec.get("fallback", False)):
                    order = (2, len(rules))
                else:
                    order = (1 if any_value else 0, key_order.setdefault(key, len(key_order)))
                if (key, value) in rules:
                    raise PipelineError(f"{path.name} lists {rule['tag']} twice")
                rules[(key, value)] = PoiRule(
                    key, value, category, rule["kind"], float(rule["importance"]), bool(rule.get("unnamed", False)), order,
                    ignored=ignored | frozenset(rule.get("except", ())) if any_value else frozenset(),
                    kind_from_value=any_value and rule.get("kind_from_value", True), merge_km=rule.get("merge_km"))
        return cls(
            raw=raw,
            settlements=raw["settlements"],
            street_classes={k: float(v) for k, v in raw["streets"]["classes"].items()},
            ref_only_classes=set(raw["streets"]["ref_only_classes"]),
            rules=rules,
            rule_keys=tuple(dict.fromkeys(k for k, _ in rules)),
            alt_name_keys=tuple(raw["alt_name_keys"]),
        )

    def filter_passes(self) -> list[list[str]]:
        """Arguments for osmium tags-filter, one list per pass; an object must match every pass."""
        # Most buildings have no name, and dropping them first keeps the slow Python read short.
        unnamed = [f"nwr/{r.key}={r.value}" for r in self.rules.values() if r.unnamed]
        searchable = ["nwr/name,name:en,brand,addr:housenumber", "w/ref", *unnamed]
        exprs = ["nwr/place=" + ",".join(self.settlements), "w/highway=" + ",".join(self.street_classes),
                 "nwr/addr:housenumber"]
        by_key: dict[str, list[str]] = defaultdict(list)
        for key, value in self.rules:
            by_key[key].append(value)
        exprs += [f"nwr/{key}" if ANY_VALUE in values else f"nwr/{key}=" + ",".join(values)
                  for key, values in by_key.items()]
        return [searchable, exprs]

    def match(self, tags) -> tuple[PoiRule, str] | None:
        """The first rule for these tags and the kind to store."""
        best: tuple[PoiRule, str] | None = None
        for key in self.rule_keys:
            value = tags.get(key)
            if value is None:
                continue
            # OSM lists several values as "tyres;car_repair", and a rule for any of them beats the catch-all.
            for rule in (*(self.rules.get((key, part)) for part in split_multi(value)), self.rules.get((key, ANY_VALUE))):
                if rule is not None and value not in rule.ignored and (best is None or rule.order < best[0].order):
                    best = rule, value
        # A rule with a null kind leaves the object out.
        return (best[0], best[0].kind_for(best[1])) if best and best[0].kind else None


@dataclass(slots=True)
class Row:
    name: str
    category: str
    kind: str
    lat: float
    lon: float
    importance: float
    osm_type: str
    osm_id: int
    name_en: str | None = None
    alts: list[str] = field(default_factory=list)
    local_names: dict[str, list[str]] = field(default_factory=dict)
    is_generic: bool = False
    has_osm_name: bool = True
    context: str | None = None
    alt_names: str | None = None
    radius_km: float = 0.0
    merge_km: float | None = None
    is_ground: bool = False
    picks_languages: bool = True


@dataclass(slots=True)
class StreetWay:
    way_id: int
    name: str
    hw_class: str
    coords: array
    alts: list[str]
    local_names: dict[str, list[str]]
    name_en: str | None
    wikidata: bool
    length_km: float


def clean(value: str | None) -> str | None:
    if not value:
        return None
    text = " ".join(unicodedata.normalize("NFC", value).split())
    return text or None


def split_multi(value: str | None) -> list[str]:
    return [c for c in (clean(part) for part in (value or "").split(";")) if c]


def _strip_latin_accents(text: str) -> str:
    # Only Latin accents fold away; Indic vowel signs are also marks but change the word.
    out: list[str] = []
    for ch in unicodedata.normalize("NFD", text):
        if unicodedata.category(ch) == "Mn" and out and ord(out[-1]) < 0x250:
            continue
        out.append(ch)
    return unicodedata.normalize("NFC", "".join(out))


def query_tokens(text: str) -> list[str]:
    """Split text the way the FTS tokenizer does: runs of letters, numbers, marks and private-use characters."""
    tokens: list[str] = []
    current: list[str] = []
    for ch in unicodedata.normalize("NFC", text):
        cat = unicodedata.category(ch)
        if cat[0] in "LNM" or cat == "Co":
            current.append(ch)
        elif current:
            tokens.append("".join(current))
            current = []
    if current:
        tokens.append("".join(current))
    return tokens


def name_key(text: str) -> str:
    return " ".join(query_tokens(_strip_latin_accents(text).casefold()))


def fts_query(text: str, *, prefix: bool = True) -> str | None:
    tokens = query_tokens(text)
    if not tokens:
        return None
    star = "*" if prefix else ""
    return " ".join('"' + t.replace('"', '""') + '"' + star for t in tokens)


def fts_phrase(text: str) -> str | None:
    tokens = query_tokens(text)
    return " + ".join('"' + t.replace('"', '""') + '"' for t in tokens) if tokens else None


def dist_km(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    x = (lon2 - lon1) * math.cos(math.radians((lat1 + lat2) / 2)) * KM_PER_DEG
    y = (lat2 - lat1) * KM_PER_DEG
    return math.hypot(x, y)


def _line_length_km(coords: array) -> float:
    total = 0.0
    for i in range(2, len(coords), 2):
        total += dist_km(coords[i - 1], coords[i - 2], coords[i + 1], coords[i])
    return total


def _point_along(coords: array, fraction: float) -> tuple[float, float]:
    target = _line_length_km(coords) * fraction
    walked = 0.0
    for i in range(2, len(coords), 2):
        lon0, lat0, lon1, lat1 = coords[i - 2], coords[i - 1], coords[i], coords[i + 1]
        step = dist_km(lat0, lon0, lat1, lon1)
        if step > 0 and walked + step >= target:
            t = (target - walked) / step
            return lat0 + (lat1 - lat0) * t, lon0 + (lon1 - lon0) * t
        walked += step
    return coords[-1], coords[-2]


class _Collector:
    """pyosmium callbacks; kept apart from SimpleHandler so the module imports without osmium for tests of helpers."""

    def __init__(self, config: Config) -> None:
        self.config = config
        self.rows: list[Row] = []
        self.streets: dict[str, list[StreetWay]] = defaultdict(list)

    def _names(self, tags) -> tuple[str | None, str | None, list[str], dict[str, list[str]]]:
        name = clean(tags.get("name"))
        name_en = clean(tags.get("name:en"))
        alts: list[str] = []
        for key in self.config.alt_name_keys:
            alts += split_multi(tags.get(key))
        local: dict[str, list[str]] = {}
        # name:xx sorts first so it survives the alt-name cap ahead of that language's alt spellings.
        for _, lang, value in sorted((m.group(1) != "name", m.group(2), tag.v) for tag in tags
                                       if (m := LOCAL_NAME_KEY.match(tag.k)) and m.group(2) != "en"):
            local.setdefault(lang, []).extend(split_multi(value))
        return name, name_en, alts, local

    def _address(self, osm_type: str, osm_id: int, tags, lat: float, lon: float) -> None:
        number = clean(tags.get("addr:housenumber"))
        street = clean(tags.get("addr:street")) or clean(tags.get("addr:place"))
        if number and street:
            spec = self.config.raw["addresses"]
            self.rows.append(Row(f"{number} {street}", spec["category"], spec["kind"], lat, lon, float(spec["importance"]),
                                 osm_type, osm_id, has_osm_name=False))

    def feature(self, osm_type: str, osm_id: int, tags, lat: float, lon: float) -> None:
        self._address(osm_type, osm_id, tags, lat, lon)
        place = tags.get("place")
        spec = self.config.settlements.get(place) if place else None
        matched = self.config.match(tags)
        # A farm that is also a guest house was a guest house before farms were added, and must stay one.
        if spec is not None and not (spec.get("yields") and matched and matched[0].order[0] < 2):
            name, name_en, alts, local = self._names(tags)
            name = name or name_en
            if not name:
                return
            importance = float(spec["importance"]) + _population_bonus(self.config, tags.get("population"))
            if tags.get("capital") in ("yes", "2", "3", "4"):
                importance += self.config.raw["bonus"]["capital"]
            radius = float(spec.get("radius_km", 1.0))
            ref_pop = spec.get("ref_population")
            pop = _parse_population(tags.get("population"))
            if ref_pop and pop:
                radius *= min(3.0, max(1.0, math.sqrt(pop / ref_pop)))
            self._add(Row(name, "settlement", place, lat, lon, importance, osm_type, osm_id, name_en, alts, local,
                          radius_km=radius, picks_languages=not spec.get("yields")), tags)
            return
        if matched is None:
            return
        rule, kind = matched
        name, name_en, alts, local = self._names(tags)
        brand = clean(tags.get("brand"))
        has_name = bool(name or name_en)
        generic = False
        if not has_name:
            name = brand
            if name is None:
                if not rule.unnamed:
                    return
                name = clean(tags.get("operator"))
                generic = name is None
                name = name or self.config.raw["pois"][rule.category]["label"]
        name = name or name_en
        if brand:
            alts.append(brand)
        self._add(Row(name, rule.category, kind, lat, lon, rule.importance, osm_type, osm_id, name_en, alts,
                      local, is_generic=generic, has_osm_name=has_name, merge_km=rule.merge_km,
                      is_ground=rule.key in GROUND_KEYS, picks_languages=rule.order[0] == 0), tags)

    def _add(self, row: Row, tags) -> None:
        if tags.get("wikidata"):
            row.importance += self.config.raw["bonus"]["wikidata"]
        self.rows.append(row)

    def street(self, way_id: int, hw_class: str, tags, coords: array) -> None:
        name, name_en, alts, local = self._names(tags)
        refs = split_multi(tags.get("ref"))
        if not name:
            if hw_class not in self.config.ref_only_classes or not refs:
                return
            name, refs = refs[0], refs[1:]
            alts += _ref_variants(name)
        for ref in refs:
            alts.append(ref)
            alts += _ref_variants(ref)
        key = name_key(name)
        if not key or len(coords) < 4:
            return
        self.streets[key].append(StreetWay(way_id, name, hw_class, coords, alts, local, name_en,
                                           bool(tags.get("wikidata")), _line_length_km(coords)))


def _ref_variants(ref: str) -> list[str]:
    # Riders type "NH44" for "NH 44"; the tokenizer would otherwise see two different tokens.
    joined = re.sub(r"[\s\-]+", "", ref)
    return [joined] if joined != ref else []


def _parse_population(value: str | None) -> int | None:
    if not value or not re.fullmatch(r"\s*\d[\d,. ]*\s*", value):
        return None
    digits = re.sub(r"\D", "", value)
    return int(digits) if digits else None


def _population_bonus(config: Config, value: str | None) -> float:
    pop = _parse_population(value)
    if not pop:
        return 0.0
    scale = (math.log10(pop) - 3.0) / 4.0
    return config.raw["bonus"]["population_max"] * min(1.0, max(0.0, scale))


def _make_handler(collector: _Collector):
    import osmium
    from shapely.geometry import MultiPolygon, Polygon

    street_classes = collector.config.street_classes

    class Handler(osmium.SimpleHandler):
        def node(self, n) -> None:
            if len(n.tags) and n.location.valid():
                collector.feature("n", n.id, n.tags, n.location.lat, n.location.lon)

        def way(self, w) -> None:
            tags = w.tags
            hw = tags.get("highway")
            if hw is not None and hw in street_classes:
                if "name" in tags or "ref" in tags:
                    collector.street(w.id, hw, tags, _way_coords(w))
                return
            if not len(tags):
                return
            coords = _way_coords(w)
            if len(coords) < 2:
                return
            if w.is_closed() and len(coords) >= 8:
                try:
                    point = Polygon(list(zip(coords[0::2], coords[1::2]))).representative_point()
                    lat, lon = point.y, point.x
                except Exception:  # noqa: BLE001 - broken rings still get a usable point below
                    lat, lon = _point_along(coords, 0.5)
            else:
                lat, lon = _point_along(coords, 0.5)
            collector.feature("w", w.id, tags, lat, lon)

        def area(self, a) -> None:
            if a.from_way() or not len(a.tags):
                return
            polygons = []
            for outer in a.outer_rings():
                shell = [(nr.lon, nr.lat) for nr in outer]
                holes = [[(nr.lon, nr.lat) for nr in inner] for inner in a.inner_rings(outer)]
                if len(shell) >= 4:
                    polygons.append(Polygon(shell, holes))
            if not polygons:
                return
            point = MultiPolygon(polygons).representative_point() if len(polygons) > 1 else polygons[0].representative_point()
            collector.feature("r", a.orig_id(), a.tags, point.y, point.x)

    return Handler()


def _way_coords(w) -> array:
    coords = array("d")
    for nr in w.nodes:
        if nr.location.valid():
            coords.append(nr.lon)
            coords.append(nr.lat)
    return coords


def _cluster_streets(ways: list[StreetWay], merge_m: float) -> list[list[StreetWay]]:
    if len(ways) == 1:
        return [ways]
    cell = merge_m / 1000.0 / KM_PER_DEG
    lon_cell = cell / max(0.2, math.cos(math.radians(ways[0].coords[1])))
    parent = list(range(len(ways)))

    def find(i: int) -> int:
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i

    owner: dict[tuple[int, int], int] = {}
    for i, way in enumerate(ways):
        cells = set()
        c = way.coords
        for j in range(0, len(c), 2):
            cells.add((math.floor(c[j + 1] / cell), math.floor(c[j] / lon_cell)))
            if j + 3 < len(c):
                # Long straight segments need samples in between or parallel carriageways never meet.
                steps = int(max(abs(c[j + 3] - c[j + 1]) / cell, abs(c[j + 2] - c[j]) / lon_cell))
                for s in range(1, steps):
                    t = s / steps
                    cells.add((math.floor((c[j + 1] + (c[j + 3] - c[j + 1]) * t) / cell),
                               math.floor((c[j] + (c[j + 2] - c[j]) * t) / lon_cell)))
        for cy, cx in cells:
            for dy in (-1, 0, 1):
                for dx in (-1, 0, 1):
                    other = owner.get((cy + dy, cx + dx))
                    if other is not None:
                        a, b = find(i), find(other)
                        if a != b:
                            parent[a] = b
        for c_ in cells:
            owner.setdefault(c_, i)
    groups: dict[int, list[StreetWay]] = defaultdict(list)
    for i, way in enumerate(ways):
        groups[find(i)].append(way)
    return list(groups.values())


def _split_long(cluster: list[StreetWay], max_extent_km: float) -> list[list[StreetWay]]:
    lats = [w.coords[k] for w in cluster for k in range(1, len(w.coords), 2)]
    lons = [w.coords[k] for w in cluster for k in range(0, len(w.coords), 2)]
    if dist_km(min(lats), min(lons), max(lats), max(lons)) <= max_extent_km:
        return [cluster]
    # One row per chunk of a long road, so "NH 44" resolves to the stretch nearest the rider.
    step = max_extent_km / KM_PER_DEG / math.sqrt(2)
    lon_step = step / max(0.2, math.cos(math.radians(lats[0])))
    chunks: dict[tuple[int, int], list[StreetWay]] = defaultdict(list)
    for way in cluster:
        lat, lon = _point_along(way.coords, 0.5)
        chunks[(math.floor(lat / step), math.floor(lon / lon_step))].append(way)
    return list(chunks.values())


def _street_row(config: Config, ways: list[StreetWay]) -> Row:
    from shapely.geometry import LineString, MultiLineString
    from shapely.ops import linemerge

    ways = sorted(ways, key=lambda w: (-w.length_km, w.way_id))
    longest = ways[0]
    if len(ways) == 1:
        lat, lon = _point_along(longest.coords, 0.5)
    else:
        lines = [LineString(list(zip(w.coords[0::2], w.coords[1::2]))) for w in ways]
        merged = linemerge(MultiLineString(lines))
        parts = list(merged.geoms) if hasattr(merged, "geoms") else [merged]
        point = max(parts, key=lambda g: g.length).interpolate(0.5, normalized=True)
        lat, lon = point.y, point.x
    spelling = Counter()
    for w in ways:
        spelling[w.name] += w.length_km
    classes = config.street_classes
    kind = max((w.hw_class for w in ways), key=lambda c: classes[c])
    total_km = sum(w.length_km for w in ways)
    bonus = config.raw["bonus"]
    importance = classes[kind] + bonus["street_length_max"] * min(1.0, total_km / bonus["street_length_km"])
    if any(w.wikidata for w in ways):
        importance += bonus["wikidata"]
    alts: list[str] = []
    local: dict[str, str] = {}
    for w in ways:
        alts += w.alts
        for lang, values in w.local_names.items():
            local.setdefault(lang, [])
            local[lang] += [v for v in values if v not in local[lang]]
    name_en = next((w.name_en for w in ways if w.name_en), None)
    return Row(spelling.most_common(1)[0][0], "street", kind, lat, lon, importance, "w", longest.way_id, name_en,
               alts, local)


class _Grid:
    def __init__(self, rows: Iterable[Row], cell_deg: float) -> None:
        self.cell = cell_deg
        self.cells: dict[tuple[int, int], list[Row]] = defaultdict(list)
        for row in rows:
            self.cells[(math.floor(row.lat / cell_deg), math.floor(row.lon / cell_deg))].append(row)

    def near(self, lat: float, lon: float, radius_km: float) -> Iterator[Row]:
        dlat = radius_km / KM_PER_DEG
        dlon = dlat / max(0.1, math.cos(math.radians(lat)))
        for cy in range(math.floor((lat - dlat) / self.cell), math.floor((lat + dlat) / self.cell) + 1):
            for cx in range(math.floor((lon - dlon) / self.cell), math.floor((lon + dlon) / self.cell) + 1):
                yield from self.cells.get((cy, cx), ())


def _display(row: Row) -> str:
    return row.name_en or row.name


def _assign_context(config: Config, rows: list[Row]) -> None:
    levels = {kind: spec.get("level") for kind, spec in config.settlements.items()}
    base = {kind: float(spec["importance"]) for kind, spec in config.settlements.items()}
    majors = [r for r in rows if r.category == "settlement" and levels.get(r.kind) == "major"]
    locals_ = [r for r in rows if r.category == "settlement" and levels.get(r.kind) == "local"]
    major_grid, local_grid = _Grid(majors, 0.5), _Grid(locals_, 0.05)
    major_reach = max([r.radius_km for r in majors] + [config.raw["context"]["major_fallback_km"]])
    local_reach = max([r.radius_km for r in locals_] + [0.0])
    fallback_km = config.raw["context"]["major_fallback_km"]
    cache: dict[tuple[int, int], tuple[Row | None, Row | None]] = {}

    def best_major(row: Row, larger_than: float) -> Row | None:
        best, best_score, nearest, nearest_d = None, 1.0, None, fallback_km
        for cand in major_grid.near(row.lat, row.lon, major_reach):
            if cand is row or base[cand.kind] <= larger_than:
                continue
            d = dist_km(row.lat, row.lon, cand.lat, cand.lon)
            score = d / cand.radius_km
            if score <= best_score:
                best, best_score = cand, score
            if d <= nearest_d:
                nearest, nearest_d = cand, d
        return best or nearest

    def best_local(row: Row) -> Row | None:
        best, best_score = None, 1.0
        for cand in local_grid.near(row.lat, row.lon, local_reach):
            if cand is row:
                continue
            score = dist_km(row.lat, row.lon, cand.lat, cand.lon) / cand.radius_km
            if score <= best_score:
                best, best_score = cand, score
        return best

    for row in rows:
        if row.category == "settlement" and levels.get(row.kind) in ("major", "local"):
            major = best_major(row, base[row.kind])
            row.context = _display(major) if major else None
            continue
        key = (round(row.lat * 500), round(row.lon * 500))
        if key not in cache:
            cache[key] = (best_local(row), best_major(row, -1.0))
        local, major = cache[key]
        parts = [_display(p) for p in (local, major) if p is not None]
        if len(parts) == 2 and name_key(parts[0]) == name_key(parts[1]):
            parts = parts[1:]
        parts = [p for p in parts if name_key(p) != name_key(row.name)]
        row.context = ", ".join(parts) or None


def _dedupe(rows: list[Row], config: Config) -> list[Row]:
    order = {"n": 0, "w": 1, "r": 2}
    kept: list[Row] = []
    buckets: dict[tuple, list[Row]] = defaultdict(list)
    for row in sorted(rows, key=lambda r: (order[r.osm_type], -r.importance, r.osm_id)):
        if row.category == "street":
            kept.append(row)
            continue
        if row.category == "settlement":
            spec = config.settlements[row.kind]
            radius = max(0.0 if spec.get("yields") else 2.0, float(spec.get("radius_km", 2.0)))
        else:
            radius = row.merge_km or (0.06 if row.is_generic else 0.15)
        cell = radius / KM_PER_DEG
        key = (row.category, row.kind, name_key(row.name))
        cy, cx = math.floor(row.lat / cell), math.floor(row.lon / (cell / max(0.2, math.cos(math.radians(row.lat)))))
        duplicate = False
        for dy in (-1, 0, 1):
            for dx in (-1, 0, 1):
                for other in buckets.get((key, radius, cy + dy, cx + dx), ()):
                    if dist_km(row.lat, row.lon, other.lat, other.lon) <= radius:
                        duplicate = True
        if not duplicate:
            buckets[(key, radius, cy, cx)].append(row)
            kept.append(row)
    return _drop_covered_ground(kept)


def _drop_covered_ground(rows: list[Row]) -> list[Row]:
    wanted = {name_key(r.name) for r in rows if r.is_ground}
    places: dict[str, list[Row]] = defaultdict(list)
    for row in rows:
        if row.is_ground or row.category in ("street", "address") or not NAMED_AFTER_NEIGHBOUR.isdisjoint((row.category, row.kind)):
            continue
        if (key := name_key(row.name)) in wanted:
            places[key].append(row)
    return [r for r in rows if not (r.is_ground and any(
        dist_km(r.lat, r.lon, p.lat, p.lon) <= GROUND_RADIUS_KM for p in places.get(name_key(r.name), ())))]


def _select_languages(config: Config, rows: list[Row], region_id: str) -> list[str]:
    counts: Counter[str] = Counter()
    named = 0
    for row in rows:
        # Shops rarely carry name:xx. Counting them would push a local language under the share and drop it from every town.
        if row.has_osm_name and row.picks_languages:
            named += 1
            counts.update(row.local_names.keys())
    spec = config.raw["local_name_languages"]
    threshold = max(int(spec["min_rows"]), spec["min_share"] * named)
    # Country languages count even when rare overall: a state's many unnamed-in-Tamil streets dilute name:ta.
    country = set(spec.get("by_country", {}).get(region_id.split("-", 1)[0], ()))
    return sorted(lang for lang, n in counts.items() if n >= threshold or lang in country)


def _finish_names(rows: list[Row], languages: list[str]) -> None:
    for row in rows:
        own = name_key(row.name)
        if row.name_en and name_key(row.name_en) == own:
            row.name_en = None
        seen = {own, name_key(row.name_en)} if row.name_en else {own}
        out: list[str] = []
        for alt in row.alts + [v for lang in languages for v in row.local_names.get(lang, ())]:
            key = name_key(alt)
            if key and key not in seen and len(out) < MAX_ALT_NAMES:
                seen.add(key)
                out.append(alt.replace(";", ","))
        row.alt_names = ";".join(out) or None
        row.importance = round(min(1.0, max(0.0, row.importance)), 3)
        row.lat, row.lon = round(row.lat, 6), round(row.lon, 6)


def _clip_rows(rows: list[Row], clip_geojson: Path) -> list[Row]:
    from shapely import contains_xy, prepare
    from shapely.geometry import shape
    from shapely.ops import unary_union

    doc = json.loads(clip_geojson.read_text())
    features = doc.get("features") or [doc]
    area = unary_union([shape(f.get("geometry", f)) for f in features])
    prepare(area)
    inside = contains_xy(area, [r.lon for r in rows], [r.lat for r in rows])
    return [r for r, keep in zip(rows, inside) if keep]


def extract_rows(pbf: Path, work_dir: Path, config: Config, region_id: str,
                 clip_geojson: Path | None = None) -> tuple[list[Row], list[str], dict[str, float], int]:
    timings: dict[str, float] = {}
    started = time.monotonic()
    filtered = pbf
    for number, expressions in enumerate(config.filter_passes(), start=1):
        source, filtered = filtered, work_dir / f"places-input-{number}.osm.pbf"
        run(["osmium", "tags-filter", "--overwrite", "-o", filtered, source, *expressions])
    timings["filter_s"] = round(time.monotonic() - started, 2)

    started = time.monotonic()
    collector = _Collector(config)
    _make_handler(collector).apply_file(str(filtered), locations=True, idx="flex_mem")
    timings["read_s"] = round(time.monotonic() - started, 2)

    started = time.monotonic()
    streets_cfg = config.raw["streets"]
    rows = list(collector.rows)
    for ways in collector.streets.values():
        for cluster in _cluster_streets(ways, float(streets_cfg["merge_distance_m"])):
            for part in _split_long(cluster, float(streets_cfg["max_extent_km"])):
                rows.append(_street_row(config, part))
    street_ways = sum(len(w) for w in collector.streets.values())
    outside = 0
    if clip_geojson is not None:
        # Smart extracts complete boundary and multipolygon relations, so their far members (capitals, islands) leak in.
        kept = _clip_rows(rows, clip_geojson)
        outside, rows = len(rows) - len(kept), kept
    rows = _dedupe(rows, config)
    languages = _select_languages(config, rows, region_id)
    _finish_names(rows, languages)
    _assign_context(config, rows)
    timings["process_s"] = round(time.monotonic() - started, 2)
    log(f"places: {len(collector.rows)} features, {street_ways} named street ways -> {len(rows)} rows "
        f"({outside} outside the clip dropped), local name languages {languages or 'none'}")
    return rows, languages, timings, outside


def _create_db(path: Path, rows: list[Row], config: Config, meta: dict[str, str]) -> None:
    path.unlink(missing_ok=True)
    con = sqlite3.connect(path)
    try:
        con.execute("PRAGMA page_size = 4096")
        con.execute("PRAGMA journal_mode = OFF")
        con.execute("PRAGMA synchronous = OFF")
        con.executescript(SCHEMA_SQL)
        categories = [("settlement", "Place", " ".join(config.settlements)),
                      ("street", config.raw["streets"]["label"], " ".join(config.raw["streets"]["keywords"]))]
        address = config.raw["addresses"]
        categories.append((address["category"], address["label"], " ".join(address["keywords"])))
        categories += [(cat, spec["label"], " ".join(spec["keywords"])) for cat, spec in config.raw["pois"].items()]
        con.executemany("INSERT INTO categories (category, label, keywords) VALUES (?, ?, ?)", categories)
        # Similar rows next to each other compress better and make the file reproducible for one input.
        rows = sorted(rows, key=lambda r: (r.category, r.kind, name_key(r.name), r.lat, r.lon, r.osm_id))
        con.executemany(
            "INSERT INTO places (id, name, name_en, alt_names, category, kind, lat, lon, importance, context,"
            " is_generic_name, osm_type, osm_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            ((i, r.name, r.name_en, r.alt_names, r.category, r.kind, r.lat, r.lon, r.importance, r.context,
              int(r.is_generic), r.osm_type, r.osm_id) for i, r in enumerate(rows, start=1)))
        con.execute("INSERT INTO places_rtree (id, min_lat, max_lat, min_lon, max_lon) SELECT id, lat, lat, lon, lon FROM places")
        con.execute("INSERT INTO places_fts (places_fts) VALUES ('rebuild')")
        con.execute("INSERT INTO places_fts (places_fts, rank) VALUES ('rank', 'bm25(10.0, 10.0, 4.0)')")
        con.execute("INSERT INTO places_fts (places_fts) VALUES ('optimize')")
        con.executemany("INSERT INTO meta (key, value) VALUES (?, ?)", sorted(meta.items()))
        con.commit()
        con.execute("ANALYZE")
        con.commit()
        con.execute("VACUUM")
        con.execute("PRAGMA journal_mode = DELETE")
    finally:
        con.close()


def build_places(pbf: Path, out_path: Path, work_dir: Path, *, region_id: str, osm_timestamp: str,
                 build_id: str, clip_geojson: Path | None = None) -> dict:
    require_tools(["osmium"])
    if not pbf.is_file():
        raise PipelineError(f"input PBF not found: {pbf}")
    work_dir.mkdir(parents=True, exist_ok=True)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    config = Config.load()
    rows, languages, timings, outside = extract_rows(pbf, work_dir, config, region_id, clip_geojson)
    if not rows:
        raise PipelineError("no places, streets or POIs found in the PBF")

    lats = [r.lat for r in rows]
    lons = [r.lon for r in rows]
    bbox = [min(lons), min(lats), max(lons), max(lats)]
    by_category = dict(sorted(Counter(r.category for r in rows).items()))
    meta = {
        "schema_version": str(SCHEMA_VERSION),
        "region_id": region_id,
        "build_id": build_id,
        "osm_timestamp": osm_timestamp,
        "generator": f"ridehud-region-builder {PIPELINE_VERSION}",
        "tokenizer": TOKENIZER,
        "sqlite_version": sqlite3.sqlite_version,
        "row_count": str(len(rows)),
        "bbox": ",".join(f"{v:.6f}" for v in bbox),
        "name_languages": ",".join(languages),
        "categories_version": str(config.raw["version"]),
    }
    db_path = work_dir / DB_FILENAME
    started = time.monotonic()
    _create_db(db_path, rows, config, meta)
    timings["sqlite_s"] = round(time.monotonic() - started, 2)
    started = time.monotonic()
    zstd_compress(db_path, out_path)
    timings["compress_s"] = round(time.monotonic() - started, 2)
    log(f"places: {len(rows)} rows {by_category}, sqlite {human_bytes(db_path.stat().st_size)}, "
        f"zst {human_bytes(out_path.stat().st_size)}, kinds {dict(Counter(r.kind for r in rows).most_common())}")
    return {
        "format": "sqlite",
        "places_schema_version": SCHEMA_VERSION,
        "sqlite_version": sqlite3.sqlite_version,
        "tokenizer": TOKENIZER,
        "fts_table": "places_fts",
        "rtree_table": "places_rtree",
        "row_count": len(rows),
        "rows_by_category": by_category,
        "rows_outside_clip": outside if clip_geojson is not None else None,
        "name_languages": languages,
        "bbox": [round(v, 6) for v in bbox],
        "build_timings_s": timings,
    }


def _coslat(lat: float | None) -> float:
    return math.cos(math.radians(lat)) if lat is not None else 1.0


def search(con: sqlite3.Connection, text: str, *, lat: float | None = None, lon: float | None = None,
           limit: int = 10) -> list[dict[str, Any]]:
    q = fts_query(text)
    if q is None:
        return []
    typed = " ".join(unicodedata.normalize("NFC", text).split())
    cur = con.execute(SEARCH_SQL, {"q": q, "name": typed, "lat": lat, "lon": lon, "coslat": _coslat(lat),
                                   "limit": limit})
    cols = [c[0] for c in cur.description]
    return [dict(zip(cols, row)) for row in cur.fetchall()]


def exact(con: sqlite3.Connection, name: str, *, limit: int = 10) -> list[dict[str, Any]]:
    phrase = fts_phrase(name)
    if phrase is None:
        return []
    cur = con.execute(EXACT_SQL, {"phrase": phrase, "name": unicodedata.normalize("NFC", name.strip()), "limit": limit})
    cols = [c[0] for c in cur.description]
    return [dict(zip(cols, row)) for row in cur.fetchall()]


def nearby(con: sqlite3.Connection, lat: float, lon: float, radius_km: float, *, category: str | None = None,
           limit: int = 20, use_rtree: bool = True) -> list[dict[str, Any]]:
    dlat = radius_km / KM_PER_DEG
    params = {"lat": lat, "lon": lon, "coslat": _coslat(lat), "dlat": dlat, "dlon": dlat / max(0.01, _coslat(lat)),
              "radius_km": radius_km, "category": category, "limit": limit}
    cur = con.execute(NEARBY_RTREE_SQL if use_rtree else NEARBY_INDEX_SQL, params)
    cols = [c[0] for c in cur.description]
    return [dict(zip(cols, row)) for row in cur.fetchall()]


def _brief(rows: list[dict[str, Any]], n: int = 3) -> list[str]:
    out = []
    for r in rows[:n]:
        where = f", {r['context']}" if r.get("context") else ""
        out.append(f"{r['name']} [{r['kind']}{where}]".encode("ascii", "backslashreplace").decode("ascii"))
    return out


def verify_places(path: Path, work_dir: Path, *, queries: list[str] | None = None) -> dict:
    if not path.is_file():
        raise VerificationError(f"search file missing: {path}")
    work_dir.mkdir(parents=True, exist_ok=True)
    db_path = work_dir / DB_FILENAME
    zstd_decompress(path, db_path)
    con = sqlite3.connect(db_path)
    try:
        check = con.execute("PRAGMA integrity_check").fetchone()[0]
        if check != "ok":
            raise VerificationError(f"places.sqlite integrity_check: {check}")
        user_version = con.execute("PRAGMA user_version").fetchone()[0]
        app_id = con.execute("PRAGMA application_id").fetchone()[0]
        meta = dict(con.execute("SELECT key, value FROM meta"))
        missing = [k for k in REQUIRED_META if not meta.get(k)]
        if missing:
            raise VerificationError(f"meta is missing {missing}")
        if user_version != SCHEMA_VERSION or meta["schema_version"] != str(SCHEMA_VERSION) or app_id != APPLICATION_ID:
            raise VerificationError(f"schema version mismatch: user_version={user_version} meta={meta['schema_version']} "
                                    f"application_id={app_id}, expected {SCHEMA_VERSION}")
        if con.execute("PRAGMA journal_mode").fetchone()[0] != "delete":
            raise VerificationError("places.sqlite is not in rollback-journal (DELETE) mode")
        rows = con.execute("SELECT count(*) FROM places").fetchone()[0]
        rtree_rows = con.execute("SELECT count(*) FROM places_rtree").fetchone()[0]
        if rows == 0 or rows != rtree_rows or str(rows) != meta["row_count"]:
            raise VerificationError(f"row counts disagree: places={rows} rtree={rtree_rows} meta={meta['row_count']}")
        try:
            # Rank 1 also checks the external places rows against the indexed tokens.
            con.execute("INSERT INTO places_fts (places_fts, rank) VALUES ('integrity-check', 1)")
        except sqlite3.DatabaseError as exc:
            raise VerificationError(f"FTS index does not match places: {exc}") from exc
        rtree_check = con.execute("SELECT rtreecheck('places_rtree')").fetchone()[0]
        if rtree_check != "ok":
            raise VerificationError(f"R-Tree check: {rtree_check}")

        top = con.execute("SELECT name, lat, lon FROM places WHERE is_generic_name = 0 "
                          "ORDER BY importance DESC, id LIMIT 3").fetchall()
        probes = list(queries) if queries else [query_tokens(name)[0][:4] for name, _, _ in top if query_tokens(name)]
        results: dict[str, list[str]] = {}
        for text in probes:
            hits = search(con, text, lat=top[0][1], lon=top[0][2])
            if not hits:
                raise VerificationError(f"search for {text!r} returned nothing")
            results[text.encode("ascii", "backslashreplace").decode("ascii")] = _brief(hits)

        lat, lon = top[0][1], top[0][2]
        via_rtree = nearby(con, lat, lon, 2.0, limit=1000)
        via_index = nearby(con, lat, lon, 2.0, limit=1000, use_rtree=False)
        if not via_rtree or [r["id"] for r in via_rtree] != [r["id"] for r in via_index]:
            raise VerificationError(f"R-Tree and lat/lon index disagree near {lat},{lon}: "
                                    f"{len(via_rtree)} vs {len(via_index)} rows")
        by_category = dict(con.execute("SELECT category, count(*) FROM places GROUP BY category ORDER BY category"))
    finally:
        con.close()
    return {
        "sqlite_bytes": db_path.stat().st_size,
        "row_count": rows,
        "rows_by_category": by_category,
        "schema_version": user_version,
        "queries": results,
        "nearby_2km": {"center": [lon, lat], "rows": len(via_rtree), "first": _brief(via_rtree)},
    }


def _pbf_timestamp(pbf: Path) -> str:
    result = run(["osmium", "fileinfo", "-j", pbf], capture=True)
    header = json.loads(result.stdout).get("header", {})
    return header.get("option", {}).get("osmosis_replication_timestamp") or "1970-01-01T00:00:00Z"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Build or verify the places search file of a RideHud pack.")
    parser.add_argument("--pbf", type=Path, help="input .osm.pbf (omit with --verify-only)")
    parser.add_argument("--out", type=Path, required=True, help="output places.sqlite.zst")
    parser.add_argument("--work", type=Path, required=True, help="scratch directory")
    parser.add_argument("--region-id", default="xx-dev")
    parser.add_argument("--build-id", default=time.strftime("%Y%m%dT%H%M%SZ", time.gmtime()))
    parser.add_argument("--osm-timestamp", help="defaults to the PBF header replication timestamp")
    parser.add_argument("--clip-geojson", type=Path, help="region polygon; rows outside it are dropped")
    parser.add_argument("--query", action="append", help="search to run after building (repeatable)")
    parser.add_argument("--verify-only", action="store_true")
    args = parser.parse_args(argv)

    if not args.verify_only:
        if args.pbf is None:
            parser.error("--pbf is required unless --verify-only")
        content = build_places(args.pbf, args.out, args.work / "build", region_id=args.region_id,
                               osm_timestamp=args.osm_timestamp or _pbf_timestamp(args.pbf), build_id=args.build_id,
                               clip_geojson=args.clip_geojson)
        print(json.dumps(content, indent=2))
    evidence = verify_places(args.out, args.work / "verify", queries=args.query)
    print(json.dumps(evidence, indent=2, ensure_ascii=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())

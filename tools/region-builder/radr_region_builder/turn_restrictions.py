import math
from collections import defaultdict
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path

import osmium

# The app's router compares these against its own bearings, sampled over the same distance (OfflineRouter.TURN_SAMPLE_M).
SAMPLE_M = 15
METERS_PER_DEGREE = 111_320
PROFILES = {
    "motorcycle": (("restriction:motorcycle", "restriction:motor_vehicle"), {"motorcycle", "motor_vehicle", "vehicle"}),
    "bicycle": (("restriction:bicycle",), {"bicycle", "vehicle"}),
}


@dataclass(frozen=True, slots=True)
class Restriction:
    lon: float
    lat: float
    attrs: dict


@dataclass(slots=True)
class _Relation:
    kinds: dict[str, str]
    via: int
    from_ways: list[int]
    to_ways: list[int]


def rules(tags) -> dict[str, str]:
    """Kind ("no" or "only") per rider profile. Timed bans are left out, because the tiles cannot say when they apply."""
    if "hour_on" in tags or "day_on" in tags:
        return {}
    exempt = {v.strip() for v in tags.get("except", "").split(";")}
    result = {}
    for profile, (keys, names) in PROFILES.items():
        value = next((tags[k] for k in keys if k in tags), None)
        if value is None and not exempt & names:
            value = tags.get("restriction")
        kind = (value or "").partition("_")[0]
        if kind in ("no", "only"):
            result[profile] = kind
    return result


class Collector:
    """Reads the relations first, so the main pass only has to remember the few ways they name."""

    def __init__(self, pbf: Path):
        self.relations: list[_Relation] = []
        self.ways: dict[int, tuple[list[int], list[tuple[float, float]]]] = {}
        self.needed: set[int] = set()
        collector = self

        class Handler(osmium.SimpleHandler):
            def relation(self, relation):
                if relation.tags.get("type") != "restriction" or not (kinds := rules(relation.tags)):
                    return
                members = defaultdict(list)
                for member in relation.members:
                    members[member.role, member.type].append(member.ref)
                via = members["via", "n"]
                # Bans through a via way span several junctions, which one point cannot describe.
                if len(via) != 1 or members["via", "w"]:
                    return
                item = _Relation(kinds, via[0], members["from", "w"], members["to", "w"])
                collector.relations.append(item)
                collector.needed.update(item.from_ways, item.to_ways)

        reader = osmium.io.Reader(str(pbf), osmium.osm.osm_entity_bits.RELATION)
        try:
            osmium.apply(reader, Handler())
        finally:
            reader.close()

    def way(self, way) -> None:
        if way.id in self.needed and all(n.location.valid() for n in way.nodes):
            self.ways[way.id] = [n.ref for n in way.nodes], [(n.lon, n.lat) for n in way.nodes]

    def _leaving(self, way: int, via: int) -> tuple[tuple[float, float], int] | None:
        refs, coords = self.ways.get(way, ([], []))
        # A way that passes through or loops back to the junction does not say which arm is meant.
        if len(refs) < 2 or (refs[0] == via) == (refs[-1] == via) or via in refs[1:-1]:
            return None
        if refs[-1] == via:
            coords = coords[::-1]
        lon, lat = coords[0]
        scale = math.cos(math.radians(lat))
        travelled, dx, dy = 0.0, 0.0, 0.0
        for x, y in coords[1:]:
            nx, ny = (x - lon) * scale * METERS_PER_DEGREE, (y - lat) * METERS_PER_DEGREE
            travelled += math.hypot(nx - dx, ny - dy)
            dx, dy = nx, ny
            if travelled >= SAMPLE_M:
                break
        if not travelled:
            return None
        return coords[0], round(math.degrees(math.atan2(dx, dy))) % 360

    def restrictions(self, inside: Callable[[float, float], bool]) -> list[Restriction]:
        result = []
        for relation in self.relations:
            for from_way in relation.from_ways:
                for to_way in relation.to_ways:
                    arrival = self._leaving(from_way, relation.via)
                    departure = self._leaving(to_way, relation.via)
                    if not arrival or not departure or not inside(*arrival[0]):
                        continue
                    bearings = {"from_bearing": (arrival[1] + 180) % 360, "to_bearing": departure[1]}
                    kinds = relation.kinds
                    if len(kinds) == len(PROFILES) and len(set(kinds.values())) == 1:
                        result.append(Restriction(*arrival[0], {"kind": next(iter(kinds.values())), **bearings}))
                    else:
                        result.extend(Restriction(*arrival[0], {"kind": kind, "profile": profile, **bearings})
                                      for profile, kind in kinds.items())
        return result

import pytest

from ridehud_region_builder import maptiles, rider_overlay
from ridehud_region_builder.turn_restrictions import rules

# A crossroads: 10 arrives from the west, 11 leaves north, 12 leaves east.
WAYS = """
<node id="1" lat="13.000" lon="80.000"/><node id="2" lat="13.000" lon="80.001"/>
<node id="3" lat="13.001" lon="80.001"/><node id="4" lat="13.000" lon="80.002"/>
<way id="10"><nd ref="1"/><nd ref="2"/><tag k="highway" v="primary"/></way>
<way id="11"><nd ref="3"/><nd ref="2"/><tag k="highway" v="primary"/></way>
<way id="12"><nd ref="2"/><nd ref="4"/><tag k="highway" v="primary"/></way>
"""


def collect(tmp_path, *relations, ways=WAYS):
    items = []
    for i, (members, tags) in enumerate(relations, start=1):
        body = "".join(f'<member type="{t}" ref="{r}" role="{role}"/>' for t, r, role in members)
        body += "".join(f'<tag k="{k}" v="{v}"/>' for k, v in {"type": "restriction", **tags}.items())
        items.append(f'<relation id="{i}">{body}</relation>')
    source = tmp_path / "test.osm"
    source.write_text(f'<osm version="0.6">{ways}{"".join(items)}</osm>')
    result = rider_overlay.collect(source, maptiles.load_profile()["overlay"], (79, 12, 81, 14), None)
    return [attrs for points in result.restrictions.values() for _, _, attrs in points]


def turn(to, via=("node", 2, "via"), start=10):
    return [("way", start, "from"), via, ("way", to, "to")]


def test_bearings_follow_the_riders_direction_however_the_ways_were_drawn(tmp_path):
    found = collect(tmp_path, (turn(11), {"restriction": "no_left_turn"}), (turn(12), {"restriction": "only_straight_on"}))
    assert found == [
        {"kind": "no", "from_bearing": 90, "to_bearing": 0},
        {"kind": "only", "from_bearing": 90, "to_bearing": 90},
    ]


def test_u_turn_on_the_same_way(tmp_path):
    assert collect(tmp_path, (turn(10), {"restriction": "no_u_turn"})) == [{"kind": "no", "from_bearing": 90, "to_bearing": 270}]


def test_unclear_or_distant_restrictions_are_left_out(tmp_path):
    ways = WAYS + '<way id="13"><nd ref="3"/><nd ref="2"/><nd ref="4"/><tag k="highway" v="primary"/></way>'
    assert collect(
        tmp_path,
        (turn(11, via=("way", 12, "via")), {"restriction": "no_left_turn"}),
        (turn(13), {"restriction": "no_left_turn"}),
        (turn(99), {"restriction": "no_left_turn"}),
        ways=ways,
    ) == []


@pytest.mark.parametrize(("tags", "expected"), [
    ({"restriction": "no_left_turn"}, {"motorcycle": "no", "bicycle": "no"}),
    ({"restriction": "no_left_turn", "except": "bicycle; bus"}, {"motorcycle": "no"}),
    ({"restriction": "only_straight_on", "except": "motorcycle"}, {"bicycle": "only"}),
    ({"restriction:motorcycle": "no_entry"}, {"motorcycle": "no"}),
    ({"restriction:hgv": "no_left_turn"}, {}),
    ({"restriction:conditional": "no_left_turn @ (08:00-10:00)"}, {}),
    ({"restriction": "no_left_turn", "hour_on": "08:00", "hour_off": "10:00"}, {}),
    ({"restriction": "give_way"}, {}),
])
def test_rules_per_profile(tags, expected):
    assert rules(tags) == expected

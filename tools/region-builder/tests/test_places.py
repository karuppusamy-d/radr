import json
import sqlite3
import unicodedata
from types import SimpleNamespace

import pytest

from conftest import FIXTURES, requires_osmium
from ridehud_region_builder import places
from ridehud_region_builder.common import VerificationError

# Tamil strings from escapes so this file stays ASCII.
THIRU = "\u0ba4\u0bbf\u0bb0\u0bc1"
THIRUMALAI = "\u0ba4\u0bbf\u0bb0\u0bc1\u0bae\u0bb2\u0bc8"
PERUNG = "\u0baa\u0bc6\u0bb0\u0bc1\u0b99\u0bcd"
PERUNGUDI = "\u0baa\u0bc6\u0bb0\u0bc1\u0b99\u0bcd\u0b95\u0bc1\u0b9f\u0bbf"
CHEN = "\u0b9a\u0bc6\u0ba9"
CHENNAI = "\u0b9a\u0bc6\u0ba9\u0bcd\u0ba9\u0bc8"
CHIN = "\u0b9a\u0bbf\u0ba9"
CHINNA = "\u0b9a\u0bbf\u0ba9\u0bcd\u0ba9"
KOVI_COMPOSED = "\u0b95\u0bcb\u0bb5\u0bbf"
GANDHI_SALAI = "\u0b95\u0bbe\u0ba8\u0bcd\u0ba4\u0bbf \u0b9a\u0bbe\u0bb2\u0bc8"
ANNA_NAGAR_TA = "\u0b85\u0ba3\u0bcd\u0ba3\u0bbe \u0ba8\u0b95\u0bb0\u0bcd"
OOTY_TA = "\u0b8a\u0b9f\u0bcd\u0b9f\u0bbf"

# Rider standing on Gandhi Road in the fixture town.
HERE = (13.0030, 80.2010)


@pytest.fixture(scope="module")
def built(tmp_path_factory):
    work = tmp_path_factory.mktemp("places")
    out = work / "places.sqlite.zst"
    content = places.build_places(FIXTURES / "tiny.osm", out, work / "build", region_id="in-tiny",
                                  osm_timestamp="2026-12-01T00:00:00Z", build_id="20261220T000000Z")
    return out, work, content


@pytest.fixture(scope="module")
def con(built):
    con = sqlite3.connect(built[1] / "build" / places.DB_FILENAME)
    yield con
    con.close()


def rows_named(con, name):
    cur = con.execute("SELECT * FROM places WHERE name = ? ORDER BY id", (name,))
    cols = [c[0] for c in cur.description]
    return [dict(zip(cols, r)) for r in cur.fetchall()]


def names(results):
    return [r["name"] for r in results]


class OsmTags(dict):
    """osmium's tag list: get() works like a dict, but iterating yields tags with k and v."""

    def __iter__(self):
        return (SimpleNamespace(k=k, v=v) for k, v in self.items())


@requires_osmium
def test_schema_tables_and_versions(con):
    objects = {name for (name,) in con.execute("SELECT name FROM sqlite_master")}
    assert {"meta", "categories", "places", "places_fts", "places_rtree", "places_lat_lon"} <= objects
    assert con.execute("PRAGMA user_version").fetchone()[0] == places.SCHEMA_VERSION == 1
    assert con.execute("PRAGMA application_id").fetchone()[0] == places.APPLICATION_ID
    assert con.execute("PRAGMA journal_mode").fetchone()[0] == "delete"
    fts_sql = con.execute("SELECT sql FROM sqlite_master WHERE name = 'places_fts'").fetchone()[0]
    assert "categories 'L* N* Co M*'" in fts_sql and "content = 'places'" in fts_sql


@requires_osmium
def test_meta_table(con, built):
    meta = dict(con.execute("SELECT key, value FROM meta"))
    assert meta["schema_version"] == "1"
    assert meta["region_id"] == "in-tiny"
    assert meta["build_id"] == "20261220T000000Z"
    assert meta["osm_timestamp"] == "2026-12-01T00:00:00Z"
    assert meta["tokenizer"] == places.TOKENIZER
    # Country languages count once present at all: the Ooty town alone brings hi, kn, ml and te.
    assert meta["name_languages"] == "hi,kn,ml,ta,te"
    assert int(meta["row_count"]) == con.execute("SELECT count(*) FROM places").fetchone()[0]
    content = built[2]
    assert content["format"] == "sqlite"
    assert content["places_schema_version"] == 1
    assert sum(content["rows_by_category"].values()) == content["row_count"]


@requires_osmium
def test_street_split_into_ways_is_one_row_per_town(con):
    gandhi = rows_named(con, "Gandhi Road")
    assert len(gandhi) == 2
    near = next(r for r in gandhi if r["osm_id"] in (2011, 2012, 2013, 2014))
    far = next(r for r in gandhi if r["osm_id"] == 2036)
    # The representative point lies on the merged line, near its middle.
    assert near["lat"] == pytest.approx(13.0030, abs=1e-6)
    assert 80.200 < near["lon"] < 80.207
    assert near["kind"] == "tertiary"
    assert far["context"] == "Perungudi, Chennai"
    assert rows_named(con, "Temple Walk") == []


@requires_osmium
def test_ref_only_major_road_and_ref_variants(con):
    nh = rows_named(con, "NH 32")
    assert len(nh) == 2 and all(r["kind"] == "trunk" and r["alt_names"] == "NH32" for r in nh)
    # Both pieces match, but a result page shows one row per street name and kind.
    assert names(places.search(con, "nh32")) == ["NH 32"]
    assert names(places.search(con, "sh49"))[0] == "Beach Road"


@requires_osmium
def test_alt_names(con):
    anna = rows_named(con, "Anna Nagar")[0]
    assert anna["alt_names"].split(";") == ["Annanagar", ANNA_NAGAR_TA]
    town = rows_named(con, "Thirumalai")[0]
    assert town["name_en"] is None, "name:en equal to name is not repeated"
    assert town["alt_names"].split(";") == ["Tirumalai", THIRUMALAI]
    assert "Madras" in rows_named(con, "Chennai")[0]["alt_names"].split(";")
    village = rows_named(con, PERUNGUDI)[0]
    assert village["name_en"] == "Perungudi" and village["alt_names"] is None
    near_gandhi = next(r for r in rows_named(con, "Gandhi Road") if r["osm_id"] != 2036)
    assert near_gandhi["alt_names"] == GANDHI_SALAI, "name:ta of one split way covers the merged street"
    fuel = rows_named(con, "Indian Oil Gandhi Road")[0]
    assert fuel["alt_names"] == "Indian Oil"


@requires_osmium
def test_tamil_prefix_search(con):
    assert names(places.search(con, THIRU))[0] == "Thirumalai"
    assert names(places.search(con, PERUNG)) == [PERUNGUDI]
    # The fixture spells the long o as two code points; NFC at build time matches the composed form a keyboard sends.
    assert names(places.search(con, KOVI_COMPOSED)) == ["Chinna Kovil"]
    assert names(places.search(con, CHEN)) == ["Chennai"]
    assert names(places.search(con, CHIN)) == ["Chinna Kovil"]
    vocab = sqlite3.connect(":memory:")
    vocab.execute(f"CREATE VIRTUAL TABLE t USING fts5(x, tokenize=\"{places.TOKENIZER}\")")
    vocab.execute("CREATE VIRTUAL TABLE v USING fts5vocab(t, 'row')")
    vocab.execute("INSERT INTO t VALUES (?)", (f"{CHENNAI} {THIRUMALAI}",))
    assert sorted(t for (t,) in vocab.execute("SELECT term FROM v")) == sorted([CHENNAI, THIRUMALAI])


def test_default_unicode61_would_split_tamil_words():
    db = sqlite3.connect(":memory:")
    db.execute("CREATE VIRTUAL TABLE t USING fts5(x, tokenize='unicode61')")
    db.execute("INSERT INTO t VALUES (?)", (CHINNA,))
    # Vowel signs become separators, so a Chennai prefix wrongly matches Chinna.
    assert db.execute("SELECT count(*) FROM t WHERE t MATCH ?", (f'"{CHEN}"*',)).fetchone()[0] == 1
    db.execute(f"CREATE VIRTUAL TABLE m USING fts5(x, tokenize=\"{places.TOKENIZER}\")")
    db.execute("INSERT INTO m VALUES (?)", (CHINNA,))
    assert db.execute("SELECT count(*) FROM m WHERE m MATCH ?", (f'"{CHEN}"*',)).fetchone()[0] == 0


@requires_osmium
def test_diacritics_fold(con):
    assert names(places.search(con, "cafe rene")) == ["Caf\xe9 Ren\xe9"]


@requires_osmium
def test_rtree_and_index_fallback_agree(con):
    fuel = places.nearby(con, *HERE, 1.5, category="fuel")
    assert names(fuel) == ["Indian Oil Gandhi Road", "Bharat Petroleum"]
    assert fuel[0]["dist_km"] < fuel[1]["dist_km"] < 1.5
    for radius in (0.3, 1.0, 5.0, 50.0):
        via_rtree = places.nearby(con, *HERE, radius, limit=1000)
        via_index = places.nearby(con, *HERE, radius, limit=1000, use_rtree=False)
        assert [r["id"] for r in via_rtree] == [r["id"] for r in via_index]
    plan = " ".join(str(r) for r in con.execute("EXPLAIN QUERY PLAN " + places.NEARBY_INDEX_SQL, {
        "lat": 13.0, "lon": 80.2, "coslat": 0.97, "dlat": 0.01, "dlon": 0.01, "radius_km": 1.0,
        "category": None, "limit": 5}))
    assert "places_lat_lon" in plan


@requires_osmium
def test_importance_ordering(con):
    importance = {r["name"]: r["importance"] for r in
                  (dict(zip(("name", "importance"), row)) for row in con.execute("SELECT name, importance FROM places"))}
    assert importance["Chennai"] > importance["Thirumalai"] > importance["Anna Nagar"] > importance["Chinna Kovil"]
    assert importance["Thirumalai Junction"] > importance["Thirumalai Police Station"]
    assert names(places.search(con, "th", lat=HERE[0], lon=HERE[1]))[0] == "Thirumalai"
    assert names(places.search(con, "ch", lat=HERE[0], lon=HERE[1]))[0] == "Chennai"
    # Same text everywhere: the nearer Gandhi Road wins.
    assert places.search(con, "gandhi road", lat=HERE[0], lon=HERE[1])[0]["lat"] == pytest.approx(13.003)
    assert places.search(con, "gandhi road", lat=13.029, lon=80.240)[0]["lat"] == pytest.approx(13.029)


@requires_osmium
def test_unnamed_pois_and_context(con):
    charging = rows_named(con, "EV charging")
    assert len(charging) == 1 and charging[0]["is_generic_name"] == 1
    assert rows_named(con, "Bharat Petroleum")[0]["is_generic_name"] == 0
    assert con.execute("SELECT count(*) FROM places WHERE kind = 'parking'").fetchone()[0] == 1
    assert rows_named(con, "Ignored Bench") == []
    assert rows_named(con, "Government Hospital")[0]["osm_type"] == "w"
    assert rows_named(con, "Indian Oil Gandhi Road")[0]["context"] == "Anna Nagar, Thirumalai"
    assert rows_named(con, "Thirumalai")[0]["context"] == "Chennai"
    assert rows_named(con, "Chennai")[0]["context"] is None


@requires_osmium
def test_named_shops_of_any_type_are_searchable(con):
    bakery = rows_named(con, "Sri Ganesh Bakery")
    assert [(r["category"], r["kind"], r["context"]) for r in bakery] == [("shop", "bakery", "Anna Nagar, Thirumalai")]
    assert names(places.search(con, "ganesh bakery")) == ["Sri Ganesh Bakery"]
    assert rows_named(con, "Closed Silk House") == []
    assert con.execute("SELECT count(*) FROM places WHERE category = 'shop'").fetchone()[0] == 1


@requires_osmium
def test_other_named_places_are_searchable_without_mapping_leftovers(con):
    def kinds(name):
        return [(r["category"], r["kind"]) for r in rows_named(con, name)]

    assert kinds("Bharathi Matric School") == [("school", "school")]
    assert kinds("Market Stop") == [("bus_stop", "bus_stop")]
    assert [(r["kind"], r["is_generic_name"]) for r in rows_named(con, "ATM")] == [("atm", 1)]
    assert kinds("Unfinished Entry") == kinds("Platform 1") == kinds("Ignored Bench") == []


@requires_osmium
def test_house_numbers_are_searchable_beside_the_place_they_belong_to(con):
    house = rows_named(con, "12/3 Gandhi Road")
    assert [(r["category"], r["kind"], r["context"]) for r in house] == [("address", "house", "Anna Nagar, Thirumalai")]
    assert names(places.search(con, "12/3 gandhi"))[0] == "12/3 Gandhi Road"
    assert names(places.search(con, "gandhi road"))[0] == "Gandhi Road"
    # Keywords here would list every house for a search such as "street".
    assert con.execute("SELECT keywords FROM categories WHERE category = 'address'").fetchone() == ("",)


def test_fallback_rules_never_change_an_existing_match():
    config = places.Config.load()

    def match(**tags):
        found = config.match(tags)
        return found and (found[0].category, found[1])

    # A shop or a sight stays one, whatever else is tagged on it.
    assert match(shop="supermarket", amenity="atm", building="retail") == ("shop", "supermarket")
    assert match(tourism="attraction", amenity="school", historic="ruins") == ("landmark", "attraction")
    # The place comes before the ground or building it stands on.
    assert match(building="yes", landuse="industrial", amenity="bank") == ("bank", "bank")
    assert match(building="apartments") == ("apartments", "apartments")
    assert match(building="office") == match(building="yes") == ("building", "building")
    assert match(amenity="internet_cafe") == ("service", "internet_cafe")
    assert match(natural="water", water="lake") == ("water", "lake")
    assert match(natural="water", water="intermittent") == ("water", "water")
    assert match(natural="water", water="wastewater") is None
    for leftover in ({"amenity": "fixme"}, {"amenity": "bench"}, {"building": "construction"}, {"railway": "rail"},
                     {"landuse": "farmland"}, {"power": "substation"}, {"boundary": "administrative"},
                     {"public_transport": "stop_position"}, {"public_transport": "platform"}):
        assert match(**leftover) is None, leftover


def test_same_name_rows_that_describe_one_place_are_merged():
    config = places.Config.load()

    def row(name, category, kind, lat, osm_id, **extra):
        return places.Row(name, category, kind, lat, 80.0, 0.2, "w", osm_id, **extra)

    rows = [
        row("Apollo", "health", "hospital", 13.000, 1),
        row("Apollo", "building", "hospital_building", 13.001, 2, is_ground=True),
        row("Apollo", "building", "building", 13.100, 3, is_ground=True),
        row("Kaveri", "river", "river", 11.00, 4, merge_km=10),
        row("Kaveri", "river", "river", 11.05, 5, merge_km=10),
        row("Kaveri", "river", "river", 11.20, 6, merge_km=10),
    ]
    assert [r.osm_id for r in places._dedupe(rows, config)] == [1, 3, 4, 6]

    # A stop or a gate borrows the name of the building beside it.
    borrowed = [
        row("Tech Park", "building", "building", 13.000, 1, is_ground=True),
        row("Tech Park", "bus_stop", "bus_stop", 13.001, 2),
        row("Tech Park", "service", "gate", 13.001, 3),
    ]
    assert {r.osm_id for r in places._dedupe(borrowed, config)} == {1, 2, 3}

    squares = [row("Market Square", "settlement", "square", lat, i) for i, lat in enumerate((13.000, 13.001, 13.010))]
    assert [r.osm_id for r in places._dedupe(squares, config)] == [0, 2]


def test_added_settlement_kinds_give_way_to_existing_places():
    collector = places._Collector(places.Config.load())
    tags = [dict(place="farm", tourism="guest_house"), dict(place="square", tourism="attraction"),
            dict(place="square", amenity="school"), dict(place="village", tourism="attraction")]
    for i, extra in enumerate(tags):
        collector.feature("n", i, OsmTags(name=f"Place {i}", **extra), 13.0, 80.0)
    assert [(r.category, r.kind) for r in collector.rows] == [
        ("lodging", "guest_house"), ("landmark", "attraction"), ("settlement", "square"), ("settlement", "village")]


def test_shops_do_not_decide_the_local_languages():
    config = places.Config.load()
    collector = places._Collector(config)
    for i in range(40):
        local = {"name:it": f"Borgo {i}"} if i < 4 else {}
        collector.feature("n", i, OsmTags(place="hamlet", name=f"Hamlet {i}", **local), 43.7, 7.4)
    before = places._select_languages(config, collector.rows, "mc-monaco")
    for i in range(100, 200):
        collector.feature("n", i, OsmTags(shop="bakery", name=f"Bakery {i}"), 43.7, 7.4)
    assert before == places._select_languages(config, collector.rows, "mc-monaco") == ["it"]


def test_shop_rule_yields_to_specific_rules():
    config = places.Config.load()

    def match(**tags):
        found = config.match(tags)
        return found and (found[0].category, found[1])

    assert match(shop="tyres") == ("vehicle_service", "tyres")
    assert match(shop="mall") == ("landmark", "mall")
    assert match(shop="coffee", amenity="cafe") == ("food", "cafe")
    assert match(shop="gift", tourism="museum") == ("landmark", "museum")
    assert match(shop="mobile_phone") == ("shop", "mobile_phone")
    assert match(shop="yes") == match(shop="bakery;dairy") == ("shop", "shop")
    assert match(shop="tyres;car_repair") == ("vehicle_service", "tyres")
    assert match(shop="no") is None
    assert ["nwr/shop" in p for p in config.filter_passes()] == [False, True]


@requires_osmium
def test_exact_lookup(con):
    assert names(places.exact(con, "annanagar")) == ["Anna Nagar"]
    assert sorted(r["kind"] for r in places.exact(con, "Gandhi Road")) == ["residential", "tertiary"]
    assert places.exact(con, "Gandhi") == []


def test_fts_query_builder():
    assert places.fts_query("Anna nag") == '"Anna"* "nag"*'
    assert places.fts_query('say "hi"') == '"say"* "hi"*'
    assert places.fts_query("  -- ") is None
    assert places.fts_phrase("Anna Nagar") == '"Anna" + "Nagar"'
    assert places.query_tokens(unicodedata.normalize("NFD", "Caf\xe9")) == ["Caf\xe9"]
    assert places.name_key("Caf\xe9  Ren\xe9") == places.name_key("cafe rene")
    assert places.name_key(CHENNAI) != places.name_key(CHINNA)


@requires_osmium
def test_verify_places(built):
    out, work, _ = built
    evidence = places.verify_places(out, work / "verify", queries=["Thirumalai", THIRU, "gandhi road"])
    assert evidence["schema_version"] == 1
    assert evidence["queries"]["Thirumalai"][0].startswith("Thirumalai [town")
    with pytest.raises(VerificationError, match="returned nothing"):
        places.verify_places(out, work / "verify-miss", queries=["Atlantis"])


@requires_osmium
def test_clip_drops_rows_outside_the_region(built, tmp_path):
    assert built[2]["rows_outside_clip"] is None
    box = [[80.15, 12.98], [80.23, 12.98], [80.23, 13.02], [80.15, 13.02], [80.15, 12.98]]
    clip = tmp_path / "clip.geojson"
    clip.write_text(json.dumps({"type": "FeatureCollection", "features": [
        {"type": "Feature", "properties": {}, "geometry": {"type": "MultiPolygon", "coordinates": [[box]]}}]}))
    content = places.build_places(FIXTURES / "tiny.osm", tmp_path / "p.sqlite.zst", tmp_path / "build",
                                  region_id="in-tiny", osm_timestamp="2026-12-01T00:00:00Z", build_id="x",
                                  clip_geojson=clip)
    assert content["rows_outside_clip"] > 0 and content["bbox"][2] <= 80.23
    con = sqlite3.connect(tmp_path / "build" / places.DB_FILENAME)
    names = {n for (n,) in con.execute("SELECT name FROM places")}
    contexts = {c for (c,) in con.execute("SELECT context FROM places WHERE context IS NOT NULL")}
    con.close()
    # Chennai and Perungudi lie outside the box, so they are neither rows nor anyone's context.
    assert "Thirumalai" in names and "Chennai" not in names and PERUNGUDI not in names
    assert not any("Chennai" in c or "Perungudi" in c for c in contexts)


@requires_osmium
def test_whole_name_match_beats_longer_street_names(con):
    # The real Ooty case: bm25 alone put both trunk roads first, since alt_names weighs 4 against 10 and is long.
    for here in (HERE, (13.04, 80.245)):
        ooty = places.search(con, "ooty", lat=here[0], lon=here[1])
        assert [(r["name"], r["name_match"]) for r in ooty[:3]] == [
            ("Udhagamandalam", 1.0), ("Ooty-Coonoor Road", 0.5), ("Gudalur-Ooty Road", 0.0)]
    assert names(places.search(con, "Ootacamund"))[0] == "Udhagamandalam"
    # alt_name:ta is how OSM spells Ooty in Tamil; it follows the town's name:ta in alt_names.
    assert places.search(con, OOTY_TA)[0]["name"] == "Udhagamandalam"
    alts = rows_named(con, "Udhagamandalam")[0]["alt_names"].split(";")
    assert alts.index(OOTY_TA) == alts.index("\u0b89\u0ba4\u0b95\u0bae\u0ba3\u0bcd\u0b9f\u0bb2\u0bae\u0bcd") + 1
    assert names(places.search(con, "elliot"))[0] == "Elliot Beach"


@requires_osmium
def test_search_keeps_one_row_per_street_name_and_kind(con):
    near = places.search(con, "nh 32", lat=HERE[0], lon=HERE[1])
    assert [(r["name"], r["kind"]) for r in near].count(("NH 32", "trunk")) == 1 and near[0]["lat"] < 13.01
    far = places.search(con, "nh 32", lat=13.06, lon=80.249)
    assert far[0]["name"] == "NH 32" and far[0]["lat"] > 13.04
    # Same-named streets of other kinds are different roads and stay.
    assert sorted(r["kind"] for r in places.search(con, "gandhi road") if r["name"] == "Gandhi Road") == \
        ["residential", "tertiary"]


@requires_osmium
def test_verify_detects_out_of_sync_fts_content(built, tmp_path):
    out, _, _ = built
    db = tmp_path / places.DB_FILENAME
    places.zstd_decompress(out, db)
    with sqlite3.connect(db) as con:
        con.execute("UPDATE places SET name = 'Changed without reindexing' WHERE id = 1")
    con.close()
    damaged = tmp_path / "damaged.sqlite.zst"
    places.zstd_compress(db, damaged)
    with pytest.raises(VerificationError, match="FTS index"):
        places.verify_places(damaged, tmp_path / "verify", queries=["gandhi road"])

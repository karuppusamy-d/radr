import io
import os
import shutil
import tarfile

import pytest

from conftest import FIXTURES, requires_osmium
from ridehud_region_builder import routing
from ridehud_region_builder.common import PipelineError, VerificationError, run

requires_valhalla = pytest.mark.skipif(
    shutil.which("valhalla_build_tiles") is None or os.environ.get("RIDEHUD_SKIP_VALHALLA_E2E") == "1",
    reason="needs the Valhalla tools (run in the image); RIDEHUD_SKIP_VALHALLA_E2E=1 skips the end-to-end build",
)

# Points on the fixture's roads (lon, lat).
GANDHI_WEST = [80.1975, 13.0030]
BEACH_ROAD = [80.2130, 13.0030]


def arg_value(args, flag):
    return args[args.index(flag) + 1]


def test_config_args_set_rider_flags(tmp_path):
    args = routing.build_config_args(tmp_path, threads=3)
    assert arg_value(args, "--mjolnir-include-pedestrian") == "False"
    assert arg_value(args, "--mjolnir-include-platforms") == "False"
    assert arg_value(args, "--mjolnir-include-construction") == "False"
    assert arg_value(args, "--mjolnir-include-driving") == "True"
    assert arg_value(args, "--mjolnir-include-bicycle") == "True"
    assert arg_value(args, "--mjolnir-include-driveways") == "True"
    assert arg_value(args, "--mjolnir-hierarchy") == "True"
    assert arg_value(args, "--mjolnir-shortcuts") == "True"
    assert arg_value(args, "--mjolnir-data-processing-use-admin-db") == "True"
    assert arg_value(args, "--mjolnir-concurrency") == "3"
    assert arg_value(args, "--mjolnir-tile-extract") == str(tmp_path / "valhalla_tiles.tar")
    assert arg_value(args, "--logging-type") == "std_err"
    for unused in ("--mjolnir-timezone", "--mjolnir-landmarks", "--mjolnir-traffic-extract", "--mjolnir-transit-dir",
                   "--additional-data-elevation"):
        assert arg_value(args, unused) == ""
    assert arg_value(routing.build_config_args(tmp_path, threads=0), "--mjolnir-concurrency") == "1"
    assert arg_value(routing.build_config_args(tmp_path, threads=2, include_pedestrian=True),
                     "--mjolnir-include-pedestrian") == "True"


@pytest.mark.skipif(shutil.which("valhalla_build_config") is None, reason="needs valhalla_build_config")
def test_generated_config_has_flags(tmp_path):
    config = routing.valhalla_config(tmp_path, threads=2)
    mjolnir = config["mjolnir"]
    assert mjolnir["include_pedestrian"] is False and mjolnir["include_bicycle"] is True
    assert mjolnir["hierarchy"] is True and mjolnir["shortcuts"] is True
    assert mjolnir["data_processing"]["use_admin_db"] is True
    assert mjolnir["timezone"] == "" and mjolnir["traffic_extract"] == "" and mjolnir["landmarks"] == ""
    assert config["additional_data"]["elevation"] == ""
    assert config["logging"]["type"] == "std_err"


def test_config_hints_need_only_the_tar():
    hints = routing.config_hints()["mjolnir"]
    assert hints["tile_extract"] == "{pack_dir}/valhalla_tiles.tar"
    assert hints["tile_dir"] == "" and hints["admin"] == "" and hints["timezone"] == ""
    assert hints["hierarchy"] is True and hints["shortcuts"] is True


def make_tar(path, names):
    with tarfile.open(path, "w") as tar:
        for name in names:
            info = tarfile.TarInfo(name)
            data = b"x" * (64 if name.startswith("2/") else 8)
            info.size = len(data)
            tar.addfile(info, io.BytesIO(data))


def test_tar_summary_and_fallback_route_points(tmp_path):
    tar_path = tmp_path / "t.tar"
    make_tar(tar_path, ["index.bin", "0/002/315.gph", "1/037/340.gph", "2/000/594/320.gph"])
    summary = routing.tar_summary(tar_path)
    assert summary == {"tile_count": 3, "tiles_per_level": {"0": 1, "1": 1, "2": 1}, "hierarchy_levels": [0, 1, 2],
                       "has_index": True}
    start, end = routing._candidate_pairs(tar_path)[0]
    # Level-2 tile 594320 is the 0.25 degree square holding the fixture town (80.0-80.25 E, 13.0-13.25 N).
    assert 80.0 < start[0] < end[0] < 80.25 and 13.0 < start[1] and end[1] < 13.25


FALLBACK_OSM = """<?xml version="1.0" encoding="UTF-8"?>
<osm version="0.6" generator="test">
  <node id="8000000000000" version="1" lat="12.98" lon="80.17"/>
  <node id="8000000000001" version="1" lat="12.98" lon="80.30"/>
  <node id="8000000000002" version="1" lat="13.10" lon="80.30"/>
  <node id="8000000000003" version="1" lat="13.10" lon="80.17"/>
  <way id="8000000000000" version="1">
    <nd ref="8000000000000"/><nd ref="8000000000001"/><nd ref="8000000000002"/><nd ref="8000000000003"/>
    <nd ref="8000000000000"/>
  </way>
  <relation id="8000000000000" version="1">
    <member type="way" ref="8000000000000" role="outer"/>
    <tag k="type" v="boundary"/><tag k="boundary" v="administrative"/><tag k="admin_level" v="2"/>
    <tag k="name" v="India"/><tag k="ISO3166-1" v="IN"/>
  </relation>
</osm>
"""


@pytest.fixture(scope="module")
def pbfs(tmp_path_factory):
    work = tmp_path_factory.mktemp("pbfs")
    # Valhalla reads PBF only.
    full = work / "tiny.osm.pbf"
    run(["osmium", "cat", "--overwrite", "-o", full, FIXTURES / "tiny.osm"])
    # A clipped extract keeps the state but loses the country relation, as Goa does.
    no_country = work / "tiny-no-country.osm.pbf"
    run(["osmium", "removeid", "--overwrite", "-o", no_country, full, "r3001"])
    (work / "fallback.osm").write_text(FALLBACK_OSM)
    fallback = work / "fallback.osm.pbf"
    run(["osmium", "cat", "--overwrite", "-o", fallback, work / "fallback.osm"])
    return {"full": full, "no_country": no_country, "fallback": fallback}


@pytest.fixture(scope="module")
def built(pbfs, tmp_path_factory):
    work = tmp_path_factory.mktemp("routing")
    out = work / "valhalla_tiles.tar.zst"
    content = routing.build_routing(pbfs["full"], out, work / "build", threads=2, country_code="in",
                                    admin_fallback_pbf=pbfs["fallback"])
    return out, work, content


@requires_osmium
@requires_valhalla
def test_build_content(built):
    _, _, content = built
    assert content["format"] == "valhalla-tile-extract"
    assert content["valhalla_version"] == "3.9.3"
    assert content["tar_filename"] == "valhalla_tiles.tar"
    assert content["tile_count"] == 3 and content["hierarchy_levels"] == [0, 1, 2]
    assert content["include"]["include_pedestrian"] is False
    assert content["costing_models"] == ["motorcycle", "bicycle"]
    assert content["admins"] == [{"admin_level": 2, "iso_code": "IN", "drive_on_right": False}]
    # The OSM country was found, so the fallback PBF must not have been used.
    assert content["admin_source"] == "osm" and "build_admins_fallback_s" not in content["build_timings_s"]
    assert content["config_hints"]["mjolnir"]["tile_extract"] == "{pack_dir}/valhalla_tiles.tar"


@requires_osmium
@requires_valhalla
def test_verify_roundabout_names_and_left_hand_traffic(built):
    out, work, _ = built
    evidence = routing.verify_routing(out, work / "verify", sample_route={
        "from": GANDHI_WEST, "to": BEACH_ROAD, "expect_drive_on_right": False})
    for costing in ("motorcycle", "bicycle"):
        e = evidence["costings"][costing]
        assert e["length_km"] > 1.5 and e["maneuvers"] >= 3
        assert e["drive_sides"]["right"] == 0 and e["drive_sides"]["left"] > 0 and e["admins"] == ["IN/TN"]
        assert any("Gandhi Road" in i for i in e["instructions"])
        assert any("roundabout" in i and "2nd exit onto Beach Road" in i for i in e["roundabout_instructions"])
    with pytest.raises(VerificationError, match="drive side"):
        routing.verify_routing(out, work / "verify-rhd", sample_route={
            "from": GANDHI_WEST, "to": BEACH_ROAD, "expect_drive_on_right": True})


@requires_osmium
@requires_valhalla
def test_verify_without_sample_picks_its_own_route(built):
    out, work, _ = built
    evidence = routing.verify_routing(out, work / "verify-auto")
    assert evidence["costings"]["motorcycle"]["length_km"] > 0


@requires_osmium
@requires_valhalla
def test_restriction_oneway_and_footway_survive(built):
    import valhalla

    out, work, _ = built
    routing.verify_routing(out, work / "verify-rules", sample_route={"from": GANDHI_WEST, "to": BEACH_ROAD})
    actor = valhalla.Actor(routing.runtime_config(work / "verify-rules" / routing.TAR_FILENAME))

    def trip(costing, start, end):
        response = routing._route(actor, costing, start, end)["trip"]
        return response["summary"]["length"], [m["instruction"] for m in response["legs"][0]["maneuvers"]]

    for costing in routing.COSTINGS:
        # no_left_turn from Gandhi Road into Temple Street: the 0.44 km turn becomes a 1.3 km loop.
        length, steps = trip(costing, [80.2010, 13.0030], [80.2030, 13.0050])
        assert length > 1.0 and any("Kovil Lane" in s for s in steps)
        length, _ = trip(costing, [80.2050, 13.0030], [80.2030, 13.0050])
        assert length < 0.5
        # Market Street is oneway westbound.
        length, steps = trip(costing, [80.2010, 13.0060], [80.2050, 13.0060])
        assert length > 1.0
        assert trip(costing, [80.2050, 13.0060], [80.2010, 13.0060])[0] < 0.5
        # The footway shortcut is not in the graph.
        _, steps = trip(costing, [80.2005, 13.0035], [80.2025, 13.0055])
        assert not any("Temple Walk" in s for s in steps)


@requires_osmium
@requires_valhalla
def test_admin_fallback_restores_left_hand_traffic(pbfs, tmp_path):
    out = tmp_path / "fallback.tar.zst"
    content = routing.build_routing(pbfs["no_country"], out, tmp_path / "build", threads=2, country_code="IN",
                                    admin_fallback_pbf=pbfs["fallback"])
    assert content["admin_source"] == "fallback"
    assert content["admins"] == [{"admin_level": 2, "iso_code": "IN", "drive_on_right": False}]
    evidence = routing.verify_routing(out, tmp_path / "verify", sample_route={
        "from": GANDHI_WEST, "to": BEACH_ROAD, "expect_drive_on_right": False})
    assert evidence["costings"]["motorcycle"]["drive_sides"]["right"] == 0
    assert evidence["costings"]["motorcycle"]["admins"] == ["IN/TN"]


@requires_osmium
@requires_valhalla
def test_missing_country_without_fallback_is_reported(pbfs, tmp_path):
    out = tmp_path / "none.tar.zst"
    content = routing.build_routing(pbfs["no_country"], out, tmp_path / "build", threads=2, country_code="IN")
    assert content["admin_source"] == "none" and content["admins"] == []
    evidence = routing.verify_routing(out, tmp_path / "verify", sample_route={"from": GANDHI_WEST, "to": BEACH_ROAD})
    assert evidence["costings"]["motorcycle"]["admins"] == ["none"]
    # Valhalla 3.9.3 builds edges outside every country left-hand, so a right-hand region that lost its country fails.
    with pytest.raises(VerificationError, match="drive side"):
        routing.verify_routing(out, tmp_path / "verify-rhd", sample_route={
            "from": GANDHI_WEST, "to": BEACH_ROAD, "expect_drive_on_right": True})


def test_tile_build_runs_filter_single_threaded_and_retries_a_crash(tmp_path, monkeypatch):
    calls = []
    codes = iter([0, -11, 0, 0, 0])

    def fake_run(cmd, check=True, **_):
        calls.append([str(c) for c in cmd])
        return type("Result", (), {"returncode": next(codes)})()

    monkeypatch.setattr(routing, "run", fake_run)
    routing._build_tiles(tmp_path / "valhalla.json", tmp_path / "in.pbf", tmp_path / "tiles", threads=4)
    stages = [(arg_value(c, "-s"), arg_value(c, "-e"), arg_value(c, "-j")) for c in calls]
    assert stages == [("initialize", "enhance", "4"), ("filter", "filter", "1"),
                      ("initialize", "enhance", "1"), ("filter", "filter", "1"), ("transit", "cleanup", "1")]

    # A plain error is not retried, and neither is a second crash.
    for sequence, failing in (([0, 1], "filter..filter"), ([-11, 0, 0, -11], "transit..cleanup")):
        codes = iter(sequence)
        with pytest.raises(PipelineError, match=failing + " failed"):
            routing._build_tiles(tmp_path / "valhalla.json", tmp_path / "in.pbf", tmp_path / "tiles", threads=4)

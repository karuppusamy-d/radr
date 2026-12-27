import gzip
import struct

import pytest

from ridehud_region_builder import mvt


def test_round_trip_preserves_geometry_and_value_wire_types():
    attrs = {
        "name": mvt.encode_value("\u0b9a"),
        "float": b"\x15" + struct.pack("<f", 1.5),
        "double": mvt.encode_value(-0.5),
        "int": b"\x20" + mvt.varint(2**64 - 1),
        "uint": b"\x28" + mvt.varint(2**64 - 1),
        "sint": mvt.encode_value(-259),
        "bool": mvt.encode_value(True),
    }
    line = mvt.Feature(2, b"\x09\x00\x00\x0a\x80\x40\x01", attrs, 2**64 - 1)
    layers = {"roads": mvt.Layer("roads", [line], 8192), "pois": mvt.Layer("pois")}
    layers["pois"].add_point(-14, 4130, {"kind": "fuel"})
    layers["pois"].add_point(301, 201, {"kind": "fuel"})
    data = mvt.encode(layers)
    assert data == mvt.encode(layers)
    assert mvt.decode(data) == mvt.decode(gzip.decompress(data)) == layers
    assert list(mvt.decode(data)["pois"].features[0].points()) == [(-14, 4130)]
    assert [line.get(k) for k in attrs] == ["\u0b9a", 1.5, -0.5, -1, 2**64 - 1, -259, True]


def test_multipoint_uses_delta_coordinates():
    feature = mvt.Feature(1, bytes([17, 2, 6, 3, 8]), {})
    assert list(feature.points()) == [(1, 3), (-1, 7)]


@pytest.mark.parametrize("value", [-2**63, -5, -1, 0, 1, 2**63 - 1])
def test_signed(value):
    assert mvt.unzigzag(mvt.zigzag(value)) == value
    assert mvt.decode_value(mvt.encode_value(value)) == value


@pytest.mark.parametrize("bad", [b"\x80", b"\x1a\x04abc", b"\x00", b"\xff" * 11])
def test_malformed_protobuf(bad):
    with pytest.raises(ValueError):
        mvt.decode(bad)
